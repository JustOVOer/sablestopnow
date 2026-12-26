package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 配合求解结果返回时的平滑过渡动画。
 *
 * <p>创建配合后服务端立即把实例变换求解到约束位置并广播；客户端把广播前后的
 * 变换做短时缓动渲染（不改变权威数据），于是用户能看到零件“移动过去”的过程，
 * 而不是瞬间跳到位。只影响渲染层，下一帧/下一次同步仍以服务端数据为准。
 */
public final class PartMotionAnimator {

    /** 动画时长（纳秒）：0.45 秒，足够看清运动方向又不会拖沓。 */
    private static final long DURATION_NANOS = 450_000_000L;
    /** 等待服务端实例同步的超时（纳秒）。 */
    private static final long PENDING_NANOS = 1_800_000_000L;
    private static final double EPS = 1.0e-5;

    private record Motion(InstanceTransform from, InstanceTransform to, long startNanos) {
    }

    private record Pending(ResourceLocation dimension, UUID bodyId,
                           Map<UUID, InstanceTransform> before, long startNanos) {
    }

    private static final Map<UUID, Motion> ACTIVE = new HashMap<>();
    @Nullable
    private static Pending pending;

    private PartMotionAnimator() {
    }

    /** 提交配合前记录当前装配体全部实例位姿；服务端广播变化后开始缓动。 */
    public static void captureBeforeApply(final ResourceLocation dimension, final UUID bodyId) {
        if (dimension == null || bodyId == null) {
            return;
        }
        final Map<UUID, InstanceTransform> snapshot = new LinkedHashMap<>();
        for (final PartInstance instance : PartClientState.instancesOfBody(dimension, bodyId)) {
            snapshot.put(instance.id(), instance.transform());
        }
        pending = new Pending(dimension, bodyId, snapshot, System.nanoTime());
    }

    /** 每帧推进：检测服务端同步后的新位姿并启动动画。 */
    public static void tick(final Minecraft mc) {
        final long now = System.nanoTime();
        final Pending waiting = pending;
        if (waiting != null) {
            final List<PartInstance> live = PartClientState.instancesOfBody(
                    waiting.dimension(), waiting.bodyId());
            boolean changed = false;
            for (final PartInstance instance : live) {
                final InstanceTransform before = waiting.before().get(instance.id());
                if (before == null || before.approxEquals(instance.transform(), EPS)) {
                    continue;
                }
                ACTIVE.put(instance.id(), new Motion(before, instance.transform(), now));
                changed = true;
            }
            if (changed || now - waiting.startNanos() > PENDING_NANOS) {
                pending = null;
            }
        }
        if (!ACTIVE.isEmpty()) {
            ACTIVE.entrySet().removeIf(entry -> {
                final Motion motion = entry.getValue();
                return now - motion.startNanos() >= DURATION_NANOS;
            });
        }
    }

    /**
     * 渲染时使用的实例变换：若该实例正在播放配合移动动画，返回缓动后的中间变换；
     * 否则原样返回当前权威变换。
     */
    public static InstanceTransform override(final UUID instanceId,
                                             final InstanceTransform live) {
        if (instanceId == null || live == null || ACTIVE.isEmpty()) {
            return live;
        }
        final Motion motion = ACTIVE.get(instanceId);
        if (motion == null) {
            return live;
        }
        if (!motion.to().approxEquals(live, EPS)) {
            // 权威位姿又被更新了（例如拖动/再次求解）：立即结束旧动画。
            ACTIVE.remove(instanceId);
            return live;
        }
        final long now = System.nanoTime();
        final double t = Math.max(0.0, Math.min(1.0,
                (double) (now - motion.startNanos()) / DURATION_NANOS));
        if (t >= 1.0) {
            ACTIVE.remove(instanceId);
            return live;
        }
        final double eased = 1.0 - Math.pow(1.0 - t, 3.0);
        return interpolate(motion.from(), motion.to(), eased);
    }

    private static InstanceTransform interpolate(final InstanceTransform from,
                                                  final InstanceTransform to,
                                                  final double t) {
        final double x = from.x() + (to.x() - from.x()) * t;
        final double y = from.y() + (to.y() - from.y()) * t;
        final double z = from.z() + (to.z() - from.z()) * t;
        double ax = from.qx();
        double ay = from.qy();
        double az = from.qz();
        double aw = from.qw();
        double bx = to.qx();
        double by = to.qy();
        double bz = to.qz();
        double bw = to.qw();
        double dot = ax * bx + ay * by + az * bz + aw * bw;
        if (dot < 0.0) {
            bx = -bx;
            by = -by;
            bz = -bz;
            bw = -bw;
        }
        double qx = ax + (bx - ax) * t;
        double qy = ay + (by - ay) * t;
        double qz = az + (bz - az) * t;
        double qw = aw + (bw - aw) * t;
        final double len = Math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw);
        if (len > 1.0e-12) {
            qx /= len;
            qy /= len;
            qz /= len;
            qw /= len;
        } else {
            qx = to.qx();
            qy = to.qy();
            qz = to.qz();
            qw = to.qw();
        }
        final boolean mirrored = from.mirrored() == to.mirrored()
                ? to.mirrored() : (t >= 0.5 ? to.mirrored() : from.mirrored());
        return new InstanceTransform(x, y, z, qx, qy, qz, qw, mirrored);
    }

    /** 退出模型模式/断线时清理，避免残留动画覆盖下一次同步。 */
    public static void clear() {
        ACTIVE.clear();
        pending = null;
    }
}
