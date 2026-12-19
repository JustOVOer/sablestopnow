package com.ovo.sablestopnow.anim;

import com.ovo.sablestopnow.SablestopNow;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 动画的服务端运行期：每个维度一份 {@link AnimationRuntime}，每 tick 推进 + 广播。
 *
 * <p>服务端权威：手动动作、红石输入、触发点位置都以这里为准；客户端只做平滑显示。
 */
public final class AnimationService {

    private static final Map<net.minecraft.resources.ResourceLocation,
            Map<UUID, AnimationRuntime>> RUNTIMES = new HashMap<>();

    private AnimationService() {
    }

    // ================================================================
    // 运行期
    // ================================================================

    /** 取（必要时创建）某个动画的运行期状态；动画不存在返回 null。 */
    public static AnimationRuntime runtime(final ServerLevel level, final UUID id) {
        final Animation animation = AnimationData.get(level).byId(id);
        if (animation == null) {
            return null;
        }
        final Map<UUID, AnimationRuntime> map = RUNTIMES.computeIfAbsent(
                level.dimension().location(), k -> new HashMap<>());
        AnimationRuntime runtime = map.get(id);
        if (runtime == null) {
            runtime = new AnimationRuntime(animation);
            map.put(id, runtime);
        }
        return runtime;
    }

    /** 每 tick：推进 + 变化时广播 + 低频写回 savedT。 */
    public static void tick(final ServerLevel level) {
        final AnimationData data = AnimationData.get(level);
        if (data.all().isEmpty()) {
            // 删光动画后也要把 Create 网络里的输出代理摘掉
            AnimationLink.tick(level);
            return;
        }
        final Map<UUID, AnimationRuntime> map = RUNTIMES.computeIfAbsent(
                level.dimension().location(), k -> new HashMap<>());
        map.keySet().removeIf(id -> !data.all().containsKey(id));

        final long now = level.getGameTime();
        for (final Animation animation : data.all().values()) {
            // P1 全局库：定义在别的维度/未放置时不在本维度运行（旧数据 owner==body，仍保持旧行为）。
            if (bodyOf(level, animation.body()) == null) {
                continue;
            }
            AnimationRuntime runtime = map.get(animation.id());
            if (runtime == null) {
                runtime = new AnimationRuntime(animation);
                map.put(animation.id(), runtime);
            } else if (runtime.animation() != animation) {
                // 参数被更新：保留当前进度/CC 姿态，重建（不跳回状态1）
                runtime = new AnimationRuntime(animation, runtime.t(), runtime.pose());
                map.put(animation.id(), runtime);
            }
            if (!animation.valid()) {
                continue;
            }
            final double previousT = runtime.t();
            final AnimationRuntime.Phase previousPhase = runtime.phase();
            final long previousEnd = runtime.endTick();
            final AnimationPose previousPose = runtime.pose();
            final int signal = linkSignal(level, animation);
            runtime.tick(now, signal);
            final boolean changed = runtime.phase() != previousPhase
                    || runtime.endTick() != previousEnd
                    || !runtime.pose().equals(previousPose)
                    || Math.abs(runtime.t() - previousT) > 1.0e-9;
            if (changed) {
                AnimationNetworking.broadcastState(level, animation, runtime);
            }
        }

        // 切换/模拟的当前位置低频写回（脉冲恒为 0；运行中不写，避免打断）
        if (now % 20L == 0L) {
            for (final Animation animation : data.all().values()) {
                if (animation.mode() == AnimationMode.PULSE
                        || animation.mode() == AnimationMode.CC) {
                    continue;
                }
                if (bodyOf(level, animation.body()) == null) {
                    continue;
                }
                final AnimationRuntime runtime = map.get(animation.id());
                if (runtime == null || runtime.running()) {
                    continue;
                }
                if (Math.abs(runtime.t() - animation.savedT()) > 0.01) {
                    data.put(animation.withSavedT(runtime.t()));
                }
            }
        }
        // Create 无线红石输出（输入在 linkSignal 里按动画读取）
        AnimationLink.tick(level);
    }

    /** 数据变化（新建/改参数/删除）后调用：清掉不存在的运行期，广播全量。 */
    public static void onDataChanged(final ServerLevel level) {
        final AnimationData data = AnimationData.get(level);
        final Map<UUID, AnimationRuntime> map = RUNTIMES.get(level.dimension().location());
        if (map != null) {
            map.keySet().removeIf(id -> !data.all().containsKey(id));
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
                data.put(stored);
                com.ovo.sablestopnow.part.PartCompat.ensureOwner(level, stored.body());
                com.ovo.sablestopnow.part.PartNetworking.broadcastDefinitions(level);
                com.ovo.sablestopnow.part.PartNetworking.broadcastInstances(level);
                SablestopNow.LOGGER.info("[anim] save id={} body={} groups={} total={}",
                        shortId(stored.id()), shortId(stored.body()), stored.groups().size(),
                        data.all().size());
                onDataChanged(level);
            }
            case AnimationNetworking.CMD_DELETE -> {
                if (data.remove(id)) {
                    final Map<UUID, AnimationRuntime> map = RUNTIMES.get(level.dimension().location());
                    if (map != null) {
                        map.remove(id);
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
                              final UUID id, final int action, final double value) {
        final Animation animation = AnimationData.get(level).byId(id);
        if (animation == null || !animation.valid()) {
            SablestopNow.LOGGER.debug("[anim-reject] missing/invalid id={}", shortId(id));
            return;
        }
        if (animation.input() != AnimationInput.MANUAL) {
            SablestopNow.LOGGER.debug("[anim-reject] not manual id={}", shortId(id));
            return;
        }
        final ServerSubLevel sub = bodyOf(level, animation.body());
        if (sub == null) {
            SablestopNow.LOGGER.debug("[anim-reject] no body id={}", shortId(animation.body()));
            return;
        }
        final Vec3 pivot = sub.logicalPose().transformPosition(
                new Vec3(animation.px(), animation.py(), animation.pz()));
        final double reach = player.blockInteractionRange() + 8.0;
        if (player.position().distanceTo(pivot) > reach) {
            SablestopNow.LOGGER.debug("[anim-reject] too far d={}",
                    String.format(java.util.Locale.ROOT, "%.2f", player.position().distanceTo(pivot)));
            return;
        }
        final AnimationRuntime runtime = runtime(level, id);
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
        AnimationNetworking.broadcastState(level, animation, runtime);
    }

    // ================================================================
    // 工具
    // ================================================================

    /** 该动画的红石信号（Create 无线红石；不可用时 0）。 */
    public static int linkSignal(final ServerLevel level, final Animation animation) {
        return AnimationLink.signal(level, animation);
    }

    /**
     * 某个触发点被哪些有效动画引用 → 复合矩阵（按 order 从下往上应用）。
     * 服务端坐下位置用；不需要几何标注。
     */
    @Nullable
    public static org.joml.Matrix4d triggerMatrix(final ServerLevel level, final UUID triggerId) {
        final AnimationData data = AnimationData.get(level);
        final java.util.List<Animation> list = new java.util.ArrayList<>(data.all().values());
        list.sort(java.util.Comparator.comparingInt(Animation::order));
        org.joml.Matrix4d out = null;
        for (final Animation animation : list) {
            if (!animation.valid() || !animation.attachedTriggers().contains(triggerId)) {
                continue;
            }
            final AnimationRuntime runtime = runtime(level, animation.id());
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

    public static ServerSubLevel bodyOf(final ServerLevel level, final UUID body) {        if (body == null || !(SubLevelContainer.getContainer(level) instanceof final ServerSubLevelContainer container)) {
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
