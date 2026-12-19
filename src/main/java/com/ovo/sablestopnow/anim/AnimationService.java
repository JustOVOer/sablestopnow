package com.ovo.sablestopnow.anim;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.part.PartDefinitionData;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartInstanceData;
import com.ovo.sablestopnow.sketch.SolidData;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 动画的服务端运行期：定义全局共享，运行期按 {@code (instanceId, animationId)} 独立。
 */
public final class AnimationService {

    private static final Map<net.minecraft.resources.ResourceLocation,
            Map<AnimationKey, AnimationRuntime>> RUNTIMES = new HashMap<>();

    private AnimationService() {
    }

    public static Map<AnimationKey, AnimationRuntime> runtimeMap(final ServerLevel level) {
        return RUNTIMES.computeIfAbsent(level.dimension().location(), k -> new HashMap<>());
    }

    /** 某维度里的全部实例（不要求 body 已加载）。 */
    public static List<PartInstance> instancesInLevel(final ServerLevel level) {
        return new ArrayList<>(PartInstanceData.get(level).all().values());
    }

    /** 某 body 的实例；兼容尚未迁移/测试环境的旧单实例解释。 */
    public static List<PartInstance> instancesOf(final ServerLevel level, final UUID bodyId) {
        if (level == null || bodyId == null) {
            return List.of();
        }
        final PartInstanceData data = PartInstanceData.get(level);
        final List<PartInstance> list = data.instancesOfBody(bodyId);
        if (!list.isEmpty()) {
            return list;
        }
        if (!data.legacyMigrated() && !SolidData.get(level).ofPart(bodyId).isEmpty()) {
            return List.of(legacyInstance(bodyId));
        }
        return List.of();
    }

    public static PartInstance legacyInstance(final UUID bodyId) {
        return PartInstance.root(bodyId, bodyId, bodyId, 1, "Legacy",
                com.ovo.sablestopnow.part.InstanceTransform.IDENTITY, 0);
    }

    /** 取（必要时创建）某个实例的某个动画运行期；不存在/不属于该定义返回 null。 */
    @Nullable
    public static AnimationRuntime runtime(final ServerLevel level, final UUID instanceId,
                                           final UUID animationId) {
        if (level == null || instanceId == null || animationId == null) {
            return null;
        }
        final Animation animation = AnimationData.get(level).byId(animationId);
        if (animation == null) {
            return null;
        }
        final PartInstanceData instanceData = PartInstanceData.get(level);
        PartInstance instance = instanceData.byId(instanceId);
        if (instance == null && !instanceData.legacyMigrated() && instanceId.equals(animation.body())) {
            instance = legacyInstance(instanceId);
        }
        if (instance == null || !instance.partId().equals(animation.body())) {
            return null;
        }
        final AnimationKey key = new AnimationKey(instanceId, animationId);
        final Map<AnimationKey, AnimationRuntime> map = runtimeMap(level);
        AnimationRuntime runtime = map.get(key);
        if (runtime == null) {
            double initialT = animation.savedT();
            if (animation.mode() != AnimationMode.PULSE
                    && animation.mode() != AnimationMode.CC) {
                initialT = instanceData.animationState(instanceId, animationId, animation.savedT());
            }
            runtime = new AnimationRuntime(animation, initialT);
            map.put(key, runtime);
        } else if (runtime.animation() != animation) {
            runtime = new AnimationRuntime(animation, runtime.t(), runtime.pose());
            map.put(key, runtime);
        }
        return runtime;
    }

    /** 旧单实例兼容入口（仅当该定义在当前维度恰好只有一个实例时返回）。 */
    @Nullable
    public static AnimationRuntime runtime(final ServerLevel level, final UUID animationId) {
        final Animation animation = AnimationData.get(level).byId(animationId);
        if (animation == null) {
            return null;
        }
        PartInstance found = null;
        int count = 0;
        for (final PartInstance instance : instancesInLevel(level)) {
            if (instance.partId().equals(animation.body())) {
                if (bodyOf(level, instance.bodyId()) == null) {
                    continue;
                }
                found = instance;
                count++;
            }
        }
        if (count != 1) {
            return null;
        }
        return runtime(level, found.id(), animationId);
    }

    /** 每 tick：按实例推进 + 变化时广播 + 低频写回各实例状态。 */
    public static void tick(final ServerLevel level) {
        final AnimationData data = AnimationData.get(level);
        final PartInstanceData instanceData = PartInstanceData.get(level);
        final Map<AnimationKey, AnimationRuntime> map = runtimeMap(level);
        map.keySet().removeIf(key -> {
            final Animation a = data.byId(key.animationId());
            final PartInstance inst = instanceData.byId(key.instanceId());
            if (a == null) {
                return true;
            }
            if (inst == null) {
                return !instanceData.legacyMigrated() && key.instanceId().equals(a.body());
            }
            return !inst.partId().equals(a.body());
        });
        if (data.all().isEmpty()) {
            AnimationLink.tick(level);
            return;
        }

        final long now = level.getGameTime();
        for (final PartInstance instance : instanceData.all().values()) {
            if (bodyOf(level, instance.bodyId()) == null) {
                continue;
            }
            for (final Animation animation : data.ofPart(instance.partId())) {
                final AnimationRuntime runtime = runtime(level, instance.id(), animation.id());
                if (runtime == null || !animation.valid()) {
                    continue;
                }
                final double previousT = runtime.t();
                final AnimationRuntime.Phase previousPhase = runtime.phase();
                final long previousEnd = runtime.endTick();
                final AnimationPose previousPose = runtime.pose();
                final int signal = linkSignal(level, instance, animation);
                runtime.tick(now, signal);
                final boolean changed = runtime.phase() != previousPhase
                        || runtime.endTick() != previousEnd
                        || !runtime.pose().equals(previousPose)
                        || Math.abs(runtime.t() - previousT) > 1.0e-9;
                if (changed) {
                    AnimationNetworking.broadcastState(level, instance, animation, runtime);
                }
            }
        }

        // 切换/模拟的当前位置低频写回实例状态（脉冲/CC 不写；运行中不写，避免打断）
        if (now % 20L == 0L) {
            for (final PartInstance instance : instanceData.all().values()) {
                if (bodyOf(level, instance.bodyId()) == null) {
                    continue;
                }
                for (final Animation animation : data.ofPart(instance.partId())) {
                    if (animation.mode() == AnimationMode.PULSE
                            || animation.mode() == AnimationMode.CC) {
                        continue;
                    }
                    final AnimationRuntime runtime =
                            map.get(new AnimationKey(instance.id(), animation.id()));
                    if (runtime == null || runtime.running()) {
                        continue;
                    }
                    final double stored = instanceData.animationState(
                            instance.id(), animation.id(), animation.savedT());
                    if (Math.abs(runtime.t() - stored) > 0.01) {
                        instanceData.setAnimationState(instance.id(), animation.id(), runtime.t());
                    }
                }
            }
        }
        // Create 无线红石输出（输入在 linkSignal 里按实例读取）
        AnimationLink.tick(level);
    }

    /** 数据变化（新建/改参数/删除）后调用：清掉不存在的运行期，广播全量。 */
    public static void onDataChanged(final ServerLevel level) {
        final AnimationData data = AnimationData.get(level);
        for (final Map<AnimationKey, AnimationRuntime> map : RUNTIMES.values()) {
            map.keySet().removeIf(key -> data.byId(key.animationId()) == null);
        }
        AnimationNetworking.broadcast(level);
    }

    public static void clear() {
        RUNTIMES.clear();
        AnimationLink.clear();
    }

    // ================================================================
    // 命令（客户端提交）
    // ================================================================

    public static void command(final ServerLevel level, final ServerPlayer player,
                               final int action, final UUID id, final CompoundTag tag) {
        final AnimationData data = AnimationData.get(level);
        switch (action) {
            case AnimationNetworking.CMD_CREATE, AnimationNetworking.CMD_UPDATE -> {
                final Animation decoded = AnimationData.readAnimation(tag);
                if (decoded == null || decoded.body() == null) {
                    SablestopNow.LOGGER.warn("[anim-reject] decode failed");
                    return;
                }
                final Animation existing = data.byId(decoded.id());
                final Animation stored;
                if (existing != null) {
                    if (!existing.body().equals(decoded.body())) {
                        SablestopNow.LOGGER.warn("[anim-reject] body changed id={}",
                                shortId(decoded.id()));
                        return;
                    }
                    stored = decoded.withNameNo(existing.nameNo()).withOrder(existing.order());
                } else {
                    stored = decoded.withNameNo(data.nextNameNo(decoded.body()))
                            .withOrder(data.nextOrder(decoded.body()));
                }
                final boolean hadDefinition = PartDefinitionData.get(level).byId(stored.body()) != null;
                data.put(stored);
                com.ovo.sablestopnow.part.PartCompat.ensureOwner(level, stored.body());
                if (!hadDefinition) {
                    com.ovo.sablestopnow.part.PartNetworking.broadcastDefinitions(level);
                    com.ovo.sablestopnow.part.PartNetworking.broadcastInstances(level);
                }
                SablestopNow.LOGGER.info("[anim] save id={} part={} groups={} total={}",
                        shortId(stored.id()), shortId(stored.body()), stored.groups().size(),
                        data.all().size());
                onDataChanged(level);
            }
            case AnimationNetworking.CMD_DELETE -> {
                if (data.remove(id)) {
                    for (final Map<AnimationKey, AnimationRuntime> map : RUNTIMES.values()) {
                        map.keySet().removeIf(key -> key.animationId().equals(id));
                    }
                    onDataChanged(level);
                    SablestopNow.LOGGER.info("[anim] delete id={} total={}",
                            shortId(id), data.all().size());
                }
            }
            case AnimationNetworking.CMD_UP, AnimationNetworking.CMD_DOWN -> {
                final Animation target = data.byId(id);
                if (target == null) {
                    return;
                }
                if (data.move(target.body(), id, action == AnimationNetworking.CMD_UP)) {
                    onDataChanged(level);
                }
            }
            default -> SablestopNow.LOGGER.warn("[anim-reject] unknown command {}", action);
        }
    }

    // ================================================================
    // 手动动作
    // ================================================================

    public static void manual(final ServerLevel level, final ServerPlayer player,
                              final UUID instanceId, final UUID animationId,
                              final int action, final double value) {
        final Animation animation = AnimationData.get(level).byId(animationId);
        if (animation == null || !animation.valid()) {
            SablestopNow.LOGGER.debug("[anim-reject] missing/invalid id={}", shortId(animationId));
            return;
        }
        if (animation.input() != AnimationInput.MANUAL) {
            SablestopNow.LOGGER.debug("[anim-reject] not manual id={}", shortId(animationId));
            return;
        }
        final PartInstance instance = instanceOf(level, instanceId);
        if (instance == null || !instance.partId().equals(animation.body())) {
            SablestopNow.LOGGER.debug("[anim-reject] missing instance id={}", shortId(instanceId));
            return;
        }
        final ServerSubLevel sub = bodyOf(level, instance.bodyId());
        if (sub == null) {
            SablestopNow.LOGGER.debug("[anim-reject] no body id={}", shortId(instance.bodyId()));
            return;
        }
        final Vec3 pivot = instanceWorldPoint(level, instance,
                animation.px(), animation.py(), animation.pz());
        if (pivot == null) {
            return;
        }
        final double reach = player.blockInteractionRange() + 8.0;
        if (player.position().distanceTo(pivot) > reach) {
            SablestopNow.LOGGER.debug("[anim-reject] too far d={}",
                    String.format(java.util.Locale.ROOT, "%.2f", player.position().distanceTo(pivot)));
            return;
        }
        final AnimationRuntime runtime = runtime(level, instanceId, animationId);
        if (runtime == null) {
            return;
        }
        final long now = level.getGameTime();
        switch (action) {
            case AnimationNetworking.ACT_PULSE -> runtime.manualPulse(now);
            case AnimationNetworking.ACT_TOGGLE -> runtime.manualToggle(now);
            case AnimationNetworking.ACT_ANALOG -> runtime.manualAnalog(value);
            default -> {
                return;
            }
        }
        AnimationNetworking.broadcastState(level, instance, animation, runtime);
    }

    // ================================================================
    // 工具
    // ================================================================

    /** 该实例该动画的红石信号（Create 无线红石；不可用时 0）。 */
    public static int linkSignal(final ServerLevel level, final PartInstance instance,
                                 final Animation animation) {
        return AnimationLink.signal(level, instance, animation);
    }

    /**
     * 某个实例的触发点被哪些有效动画引用 → 复合矩阵（定义局部，按 order 从下往上应用）。
     */
    @Nullable
    public static org.joml.Matrix4d triggerMatrix(final ServerLevel level, final UUID instanceId,
                                                  final UUID triggerId) {
        final PartInstance instance = instanceOf(level, instanceId);
        if (instance == null) {
            return null;
        }
        final AnimationData data = AnimationData.get(level);
        final List<Animation> list = new ArrayList<>(data.ofPart(instance.partId()));
        list.sort(java.util.Comparator.comparingInt(Animation::order));
        org.joml.Matrix4d out = null;
        for (final Animation animation : list) {
            if (!animation.valid() || !animation.attachedTriggers().contains(triggerId)) {
                continue;
            }
            final AnimationRuntime runtime = runtime(level, instanceId, animation.id());
            if (runtime == null) {
                continue;
            }
            final org.joml.Matrix4d m = animation.mode() == AnimationMode.CC
                    ? animation.matrixAtPose(runtime.pose())
                    : animation.matrixAt(runtime.t());
            out = out == null ? m : new org.joml.Matrix4d(m).mul(out);
        }
        return out;
    }

    @Nullable
    public static PartInstance instanceOf(final ServerLevel level, final UUID instanceId) {
        if (level == null || instanceId == null) {
            return null;
        }
        final PartInstance inst = PartInstanceData.get(level).byId(instanceId);
        if (inst != null) {
            return inst;
        }
        if (!PartInstanceData.get(level).legacyMigrated()) {
            return legacyInstance(instanceId);
        }
        return null;
    }

    /**
     * 定义局部点 → 世界坐标：先应用实例变换，再应用 body 位姿。
     */
    @Nullable
    public static Vec3 instanceWorldPoint(final ServerLevel level, final PartInstance instance,
                                          final double lx, final double ly, final double lz) {
        if (level == null || instance == null) {
            return null;
        }
        final ServerSubLevel sub = bodyOf(level, instance.bodyId());
        if (sub == null || sub.logicalPose() == null) {
            return null;
        }
        final org.joml.Vector3d bodyLocal = instance.transform().apply(
                new org.joml.Vector3d(lx, ly, lz));
        final org.joml.Vector3d world = sub.logicalPose().transformPosition(bodyLocal,
                new org.joml.Vector3d());
        return new Vec3(world.x, world.y, world.z);
    }

    public static ServerSubLevel bodyOf(final ServerLevel level, final UUID body) {
        if (body == null || !(SubLevelContainer.getContainer(level)
                instanceof final ServerSubLevelContainer container)) {
            return null;
        }
        for (final ServerSubLevel sub : container.getAllSubLevels()) {
            if (sub.getUniqueId().equals(body) && !sub.isRemoved()) {
                return sub;
            }
        }
        return null;
    }

    private static String shortId(final UUID id) {
        return id == null ? "null" : id.toString().substring(0, 8);
    }
}
