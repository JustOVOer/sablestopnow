package com.ovo.sablestopnow.anim;

import com.ovo.sablestopnow.SablestopNow;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.LevelAccessor;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 模型动画 ⇄ Create 无线红石（设计文档 §8.4/§8.5）。
 *
 * <p>为什么整个类都用反射拿 Create：Create 的链接接口引用 catnip 的
 * {@code Couple}，而 catnip 不在本项目的编译类路径上（build.gradle 对 Create
 * 是 {@code transitive = false}）。{@code IRedstoneLinkable} 用**动态代理**实现，
 * `Couple` 用反射构造 —— 这样编译期完全不依赖 catnip。
 *
 * <p>输入：每 tick 读频道网络里的最大 {@code getTransmittedStrength()}。
 * 输出：一个只发不收的代理，注册进 Create 网络；每 tick 调一次
 * {@code addToNetwork}（内部会 update），这样结构移动时距离也会重新算。
 */
public final class AnimationLink {

    private static final String HANDLER_CLASS =
            "com.simibubi.create.content.redstone.link.RedstoneLinkNetworkHandler";
    private static final String LINKABLE_CLASS =
            "com.simibubi.create.content.redstone.link.IRedstoneLinkable";
    private static final String FREQUENCY_CLASS = HANDLER_CLASS + "$Frequency";

    @Nullable
    private static Object handler;
    @Nullable
    private static Class<?> linkableClass;
    @Nullable
    private static Method addToNetwork;
    @Nullable
    private static Method removeFromNetwork;
    @Nullable
    private static Method networksIn;
    @Nullable
    private static Method frequencyOf;
    @Nullable
    private static Method coupleCreate;
    @Nullable
    private static Method getStrength;
    @Nullable
    private static Method isAlive;
    @Nullable
    private static Method getNetworkOf;
    @Nullable
    private static Method withinRangeMethod;
    @Nullable
    private static Method updateNetworkOfMethod;
    @Nullable
    private static Method isListeningMethod;
    @Nullable
    private static Method getLocationMethod;
    @Nullable
    private static Field connectionsField;
    private static boolean reflected;
    private static boolean warned;
    private static boolean warnedPoke;

    private static final Map<String, Object> COUPLES = new HashMap<>();
    /** key = 维度 + "|" + 动画 id（不同维度的同 id 不可能，但分开清理更稳）。 */
    private static final Map<String, Output> OUTPUTS = new HashMap<>();
    private static final Map<String, Integer> SIGNAL_CACHE = new HashMap<>();
    /** 诊断用：每个动画上次看到的输入强度。 */
    private static final Map<String, Integer> LAST_INPUT = new HashMap<>();
    private static final Map<String, Integer> LAST_DIRECT = new HashMap<>();
    private static long signalCacheTick = -1L;

    private AnimationLink() {
    }

    // ================================================================
    // 反射准备
    // ================================================================

    private static synchronized boolean ensure() {
        if (reflected) {
            return handler != null;
        }
        reflected = true;
        try {
            final Class<?> handlerClass = Class.forName(HANDLER_CLASS);
            linkableClass = Class.forName(LINKABLE_CLASS);
            final Class<?> frequency = Class.forName(FREQUENCY_CLASS);
            final Class<?> couple = Class.forName("net.createmod.catnip.data.Couple");
            handler = Class.forName("com.simibubi.create.Create")
                    .getField("REDSTONE_LINK_NETWORK_HANDLER").get(null);
            addToNetwork = handlerClass.getMethod("addToNetwork", LevelAccessor.class,
                    linkableClass);
            removeFromNetwork = handlerClass.getMethod("removeFromNetwork", LevelAccessor.class,
                    linkableClass);
            networksIn = handlerClass.getMethod("networksIn", LevelAccessor.class);
            frequencyOf = frequency.getMethod("of", ItemStack.class);
            coupleCreate = couple.getMethod("create", Object.class, Object.class);
            getStrength = linkableClass.getMethod("getTransmittedStrength");
            isAlive = linkableClass.getMethod("isAlive");
            getNetworkOf = handlerClass.getMethod("getNetworkOf",
                    LevelAccessor.class, linkableClass);
            withinRangeMethod = handlerClass.getMethod("withinRange",
                    linkableClass, linkableClass);
            updateNetworkOfMethod = handlerClass.getMethod("updateNetworkOf",
                    LevelAccessor.class, linkableClass);
            isListeningMethod = linkableClass.getMethod("isListening");
            getLocationMethod = linkableClass.getMethod("getLocation");
            try {
                connectionsField = handlerClass.getDeclaredField("connections");
                connectionsField.setAccessible(true);
            } catch (final Throwable ignored) {
                connectionsField = null;
            }
            SablestopNow.LOGGER.info("[anim-link] Create redstone-link API ready");
            return true;
        } catch (final Throwable t) {
            if (!warned) {
                warned = true;
                SablestopNow.LOGGER.info("[anim-link] Create link API unavailable: {}",
                        t.toString());
            }
            handler = null;
            return false;
        }
    }

    private static boolean worldReady(final ServerLevel level) {
        if (connectionsField == null) {
            return true;
        }
        try {
            final Object map = connectionsField.get(null);
            return map instanceof Map<?, ?> m && m.containsKey(level);
        } catch (final Throwable t) {
            return true;
        }
    }

    // ================================================================
    // 输入
    // ================================================================

    /** 频道当前强度 0–15（不可用时 0）。按实例有效频道名读取。 */
    public static int signal(final ServerLevel level, final com.ovo.sablestopnow.part.PartInstance instance,
                             final Animation animation) {
        if (instance == null || animation.input() != AnimationInput.LINK || !animation.valid()) {
            return 0;
        }
        final String effectiveChannel = AnimationNames.channelName(animation, instance);
        final int direct = directSignal(level, instance, animation, effectiveChannel);
        if (!ensure() || !worldReady(level)) {
            return direct;
        }
        final Object couple = coupleOf(animation, instance);
        if (couple == null || networksIn == null) {
            return 0;
        }
        final long now = level.getGameTime();
        if (now != signalCacheTick) {
            signalCacheTick = now;
            SIGNAL_CACHE.clear();
        }
        final String key = level.dimension().location() + "|" + animation.channelItem() + "|"
                + animation.channelItem2() + "|" + effectiveChannel;
        final Integer cached = SIGNAL_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        int value = 0;
        try {
            final Object networks = networksIn.invoke(handler, level);
            if (networks instanceof Map<?, ?> map) {
                final Object members = map.get(couple);
                if (members instanceof Set<?> set) {
                    for (final Object member : set) {
                        try {
                            final Object alive = isAlive.invoke(member);
                            if (Boolean.TRUE.equals(alive)) {
                                final Object strength = getStrength.invoke(member);
                                if (strength instanceof Integer i) {
                                    value = Math.max(value, i);
                                }
                            }
                        } catch (final Throwable ignored) {
                            // 单个成员坏了不影响其它
                        }
                    }
                }
            }
        } catch (final Throwable t) {
            value = 0;
        }
        // 同频道的手动输出动画直接联动（不依赖 Create 网络；网络出问题时
        // 两个动画之间也应该能互相驱动）。
        if (direct > value) {
            value = direct;
            final String directKey = level.dimension().location() + "|" + instance.id()
                    + "|" + animation.id();
            final Integer lastDirect = LAST_DIRECT.put(directKey, value);
            if (lastDirect == null || lastDirect != value) {
                SablestopNow.LOGGER.info(
                        "[anim-link] direct instance={} id={} ch={}/{} signal={}",
                        instance.id().toString().substring(0, 8),
                        animation.id().toString().substring(0, 8),
                        animation.channelItem(), animation.channelItem2(), value);
            }
        }
        SIGNAL_CACHE.put(key, value);
        final String idKey = level.dimension().location() + "|" + instance.id()
                + "|" + animation.id();
        final Integer previous = LAST_INPUT.put(idKey, value);
        if (previous == null || previous != value) {
            SablestopNow.LOGGER.info("[anim-link] in instance={} id={} ch={}/{} name='{}' signal={}",
                    instance.id().toString().substring(0, 8),
                    animation.id().toString().substring(0, 8),
                    animation.channelItem(), animation.channelItem2(),
                    effectiveChannel, value);
        }
        return value;
    }

    /** 同有效频道、手动 + 输出的动画之间直接取当前输出（Create 网络的兜底）。 */
    private static int directSignal(final ServerLevel level,
                                    final com.ovo.sablestopnow.part.PartInstance inputInstance,
                                    final Animation inputAnimation,
                                    final String inputEffectiveChannel) {
        int value = 0;
        for (final com.ovo.sablestopnow.part.PartInstance otherInstance
                : AnimationService.instancesInLevel(level)) {
            if (AnimationService.bodyOf(level, otherInstance.bodyId()) == null) {
                continue;
            }
            for (final Animation other : AnimationData.get(level).ofPart(otherInstance.partId())) {
                if (other.id().equals(inputAnimation.id())
                        && otherInstance.id().equals(inputInstance.id())) {
                    continue;
                }
                if (other.input() != AnimationInput.MANUAL
                        || !other.output() || !other.valid()) {
                    continue;
                }
                if (!other.channelItem().equals(inputAnimation.channelItem())
                        || !other.channelItem2().equals(inputAnimation.channelItem2())
                        || !AnimationNames.channelName(other, otherInstance)
                                .equals(inputEffectiveChannel)) {
                    continue;
                }
                final AnimationRuntime runtime = AnimationService.runtime(
                        level, otherInstance.id(), other.id());
                if (runtime != null) {
                    value = Math.max(value, runtime.output());
                }
            }
        }
        return value;
    }

    // ================================================================
    // 输出
    // ================================================================

    private static final class Output {
        final UUID instanceId;
        final UUID animationId;
        final Object couple;
        final Object proxy;
        final Handler handler;
        int strength;
        int lastSent = -1;
        int lastNetSize = -1;

        Output(final UUID instanceId, final UUID animationId, final Object couple,
               final Object proxy, final Handler handler) {
            this.instanceId = instanceId;
            this.animationId = animationId;
            this.couple = couple;
            this.proxy = proxy;
            this.handler = handler;
        }
    }

    private static final class Handler implements InvocationHandler {
        private final UUID instanceId;
        private final UUID animationId;
        private final Object couple;
        /** 世界坐标，随结构移动每 tick 刷新；Sable 的范围判定按世界距离。 */
        volatile BlockPos location;
        volatile int strength;
        volatile boolean alive = true;

        Handler(final UUID instanceId, final UUID animationId, final Object couple,
                final BlockPos location) {
            this.instanceId = instanceId;
            this.animationId = animationId;
            this.couple = couple;
            this.location = location;
        }

        @Override
        public Object invoke(final Object proxy, final Method method, final Object[] args) {
            return switch (method.getName()) {
                case "getTransmittedStrength" -> this.strength;
                case "setReceivedStrength" -> null;
                case "isListening" -> false;
                case "isAlive" -> this.alive;
                case "getNetworkKey" -> this.couple;
                case "getLocation" -> this.location;
                case "equals" -> proxy == (args == null || args.length == 0 ? null : args[0]);
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> "SableStopAnimLink[" + instanceId + "/" + animationId + "]";
                default -> null;
            };
        }
    }

    /** 每 tick：把输出启用/禁用的代理与强度同步到 Create 网络。 */
    public static void tick(final ServerLevel level) {
        if (!ensure()) {
            return;
        }
        if (OUTPUTS.isEmpty()) {
            // 仍然要处理“输入/输出”切换后的新连接
        }
        final AnimationData data = AnimationData.get(level);
        final String prefix = level.dimension().location() + "|";
        final java.util.Set<String> seen = new java.util.HashSet<>();
        for (final com.ovo.sablestopnow.part.PartInstance instance
                : AnimationService.instancesInLevel(level)) {
            if (AnimationService.bodyOf(level, instance.bodyId()) == null) {
                continue;
            }
            for (final Animation animation : data.ofPart(instance.partId())) {
                if (animation.input() != AnimationInput.MANUAL || !animation.output()
                        || !animation.valid() || animation.channelItem().isEmpty()) {
                    continue;
                }
                final AnimationRuntime runtime = AnimationService.runtime(
                        level, instance.id(), animation.id());
                if (runtime == null) {
                    continue;
                }
                final String key = prefix + instance.id() + "|" + animation.id();
                seen.add(key);
                final Object couple = coupleOf(animation, instance);
                if (couple == null) {
                    continue;
                }
                Output out = OUTPUTS.get(key);
                if (out == null || out.couple == null || !out.couple.equals(couple)) {
                    if (out != null) {
                        remove(level, out);
                    }
                    out = create(level, instance, animation, couple);
                    if (out == null) {
                        continue;
                    }
                    OUTPUTS.put(key, out);
                    SablestopNow.LOGGER.info(
                            "[anim-link] out create instance={} id={} ch={}/{} name='{}' loc={}",
                            instance.id().toString().substring(0, 8),
                            animation.id().toString().substring(0, 8),
                            animation.channelItem(), animation.channelItem2(),
                            AnimationNames.channelName(animation, instance), out.handler.location);
                }
                out.handler.strength = runtime.output();
                out.strength = out.handler.strength;
                out.handler.location = worldLocation(level, instance, animation);
            if (out.lastSent != out.strength) {
                SablestopNow.LOGGER.info(
                        "[anim-link] out id={} strength={} (last={})",
                        animation.id().toString().substring(0, 8),
                        out.strength, out.lastSent);
            }
            if (!worldReady(level)) {
                continue;
            }
            try {
                addToNetwork.invoke(handler, level, out.proxy);
                out.lastSent = out.strength;
                if (getNetworkOf != null) {
                    final Object net = getNetworkOf.invoke(handler, level, out.proxy);
                    if (net instanceof Set<?> netSet) {
                        final int size = netSet.size();
                        if (size != out.lastNetSize) {
                            out.lastNetSize = size;
                            SablestopNow.LOGGER.info(
                                    "[anim-link] net instance={} id={} size={} loc={}",
                                    instance.id().toString().substring(0, 8),
                                    animation.id().toString().substring(0, 8), size,
                                    out.handler.location);
                            for (final Object member : netSet) {
                                if (member == out.proxy) {
                                    continue;
                                }
                                boolean inRange = false;
                                boolean listening = false;
                                Object memberLoc = null;
                                int memberStrength = -1;
                                try {
                                    if (withinRangeMethod != null) {
                                        inRange = Boolean.TRUE.equals(
                                                withinRangeMethod.invoke(null, out.proxy, member));
                                    }
                                    if (isListeningMethod != null) {
                                        listening = Boolean.TRUE.equals(
                                                isListeningMethod.invoke(member));
                                    }
                                    if (getLocationMethod != null) {
                                        memberLoc = getLocationMethod.invoke(member);
                                    }
                                    if (getStrength != null) {
                                        final Object s = getStrength.invoke(member);
                                        if (s instanceof Integer i) {
                                            memberStrength = i;
                                        }
                                    }
                                } catch (final Throwable ignored) {
                                    // 只是诊断
                                }
                                SablestopNow.LOGGER.info(
                                        "[anim-link] member id={} class={} inRange={} listening={} "
                                                + "loc={} tx={}",
                                        animation.id().toString().substring(0, 8),
                                        member.getClass().getName(), inRange, listening,
                                        memberLoc, memberStrength);
                            }
                        }
                        // Create 的 LinkBehaviour.setReceivedStrength 只在
                        // newPosition=true 时生效，而 updateNetworkOf(proxy) 不会
                        // 给其他成员置这个标志。必须逐个对“接收端”再跑一次
                        // updateNetworkOf，它会把 newPosition 置 true 并写入强度。
                        for (final Object member : new java.util.ArrayList<>(netSet)) {
                            if (member == out.proxy) {
                                continue;
                            }
                            try {
                                if (isListeningMethod != null && updateNetworkOfMethod != null
                                        && Boolean.TRUE.equals(isListeningMethod.invoke(member))) {
                                    updateNetworkOfMethod.invoke(handler, level, member);
                                }
                            } catch (final Throwable t) {
                                if (!warnedPoke) {
                                    warnedPoke = true;
                                    SablestopNow.LOGGER.warn(
                                            "[anim-link] receiver poke failed: {}", t.toString());
                                }
                            }
                        }
                    }
                }
            } catch (final Throwable t) {
                // Create 世界还没准备好 / 版本不匹配：下 tick 再试
                if (!warned) {
                    warned = true;
                    SablestopNow.LOGGER.warn("[anim-link] addToNetwork failed: {}", t.toString());
                }
            }
            }
        }
        // 删除/关掉输出/改手动的动画：把旧代理摘掉（只清理当前维度）
        final java.util.Iterator<Map.Entry<String, Output>> it = OUTPUTS.entrySet().iterator();
        while (it.hasNext()) {
            final Map.Entry<String, Output> entry = it.next();
            if (!entry.getKey().startsWith(prefix)) {
                continue;
            }
            if (!seen.contains(entry.getKey())) {
                remove(level, entry.getValue());
                it.remove();
            }
        }
    }

    @Nullable
    private static Output create(final ServerLevel level,
                                 final com.ovo.sablestopnow.part.PartInstance instance,
                                 final Animation animation, final Object couple) {
        if (linkableClass == null || couple == null) {
            return null;
        }
        final Handler h = new Handler(instance.id(), animation.id(), couple,
                worldLocation(level, instance, animation));
        final Object proxy = Proxy.newProxyInstance(linkableClass.getClassLoader(),
                new Class<?>[] {linkableClass}, h);
        return new Output(instance.id(), animation.id(), couple, proxy, h);
    }

    /**
     * Create 的范围判定最终比的是世界坐标：定义枢轴 → 实例变换 → body 位姿。
     */
    private static BlockPos worldLocation(final ServerLevel level,
                                          final com.ovo.sablestopnow.part.PartInstance instance,
                                          final Animation animation) {
        final var point = AnimationService.instanceWorldPoint(
                level, instance, animation.px(), animation.py(), animation.pz());
        if (point != null && Double.isFinite(point.x) && Double.isFinite(point.y)
                && Double.isFinite(point.z)) {
            return BlockPos.containing(point.x, point.y, point.z);
        }
        final Vector3d local = new Vector3d(animation.px(), animation.py(), animation.pz());
        return BlockPos.containing(local.x, local.y, local.z);
    }

    private static void remove(final ServerLevel level, final Output out) {
        out.handler.alive = false;
        try {
            if (removeFromNetwork != null) {
                removeFromNetwork.invoke(handler, level, out.proxy);
            }
        } catch (final Throwable ignored) {
            // 世界已卸载等
        }
    }

    public static void clear() {
        OUTPUTS.clear();
        COUPLES.clear();
        SIGNAL_CACHE.clear();
    }

    // ================================================================
    // 频道
    // ================================================================

    @Nullable
    private static Object coupleOf(final Animation animation,
                                   final com.ovo.sablestopnow.part.PartInstance instance) {
        final String effectiveName = AnimationNames.channelName(animation, instance);
        final String key = animation.channelItem() + "|" + animation.channelItem2() + "|"
                + effectiveName;
        if (COUPLES.containsKey(key)) {
            return COUPLES.get(key);
        }
        final ItemStack first = stack(animation.channelItem(), effectiveName);
        if (first == null) {
            COUPLES.put(key, null);
            return null;
        }
        final ItemStack second = animation.channelItem2().isEmpty()
                ? first : stack(animation.channelItem2(), effectiveName);
        if (second == null) {
            COUPLES.put(key, null);
            return null;
        }
        try {
            final Object f1 = frequencyOf.invoke(null, first);
            final Object f2 = frequencyOf.invoke(null, second);
            final Object couple = coupleCreate.invoke(null, f1, f2);
            COUPLES.put(key, couple);
            return couple;
        } catch (final Throwable t) {
            COUPLES.put(key, null);
            return null;
        }
    }

    @Nullable
    private static ItemStack stack(@Nullable final String itemId, @Nullable final String name) {
        if (itemId == null || itemId.isEmpty()) {
            return null;
        }
        final ResourceLocation id = ResourceLocation.tryParse(itemId);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            return null;
        }
        final Item item = BuiltInRegistries.ITEM.get(id);
        if (item == null || item == net.minecraft.world.item.Items.AIR) {
            return null;
        }
        final ItemStack stack = new ItemStack(item);
        if (name != null && !name.isBlank()) {
            stack.set(DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal(name));
        }
        return stack;
    }

    /** 供 UI 的候选列表用（与施力点一致：常用命名空间优先）。 */
    public static java.util.List<String> itemSuggestions() {
        final java.util.List<String> preferred = new java.util.ArrayList<>();
        final java.util.List<String> rest = new java.util.ArrayList<>();
        for (final ResourceLocation id : BuiltInRegistries.ITEM.keySet()) {
            final String name = id.toString();
            if (id.getNamespace().equals("minecraft") || id.getNamespace().equals("create")) {
                preferred.add(name);
            } else {
                rest.add(name);
            }
        }
        preferred.sort(String::compareTo);
        rest.sort(String::compareTo);
        preferred.addAll(rest);
        return preferred;
    }
}
