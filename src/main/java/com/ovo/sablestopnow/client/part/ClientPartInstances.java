package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartInstance;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.List;
import java.util.UUID;

/**
 * 客户端实例查找与位姿合成入口。
 *
 * <p>P1 迁移后的旧数据会有一个 identity 默认实例；若客户端尚未收到实例同步
 * （或单机调试环境），退回“bodyId 即定义 id”的 legacy 伪实例，保证旧行为不丢。
 */
public final class ClientPartInstances {

    private ClientPartInstances() {
    }

    public static List<PartInstance> ofBody(final Level level, final UUID bodyId) {
        if (level == null || bodyId == null) {
            return List.of();
        }
        final ResourceLocation dim = level.dimension().location();
        if (!PartClientState.hasInstances(dim)) {
            return List.of(legacy(bodyId));
        }
        return PartClientState.instancesOfBody(dim, bodyId);
    }

    public static List<PartInstance> renderableOfBody(final Level level, final UUID bodyId) {
        final List<PartInstance> all = ofBody(level, bodyId);
        final java.util.ArrayList<PartInstance> out = new java.util.ArrayList<>(all.size());
        for (final PartInstance instance : all) {
            if (instance.visible()) {
                out.add(instance);
            }
        }
        return out;
    }

    public static PartInstance legacy(final UUID bodyId) {
        return new PartInstance(bodyId, bodyId, bodyId, 1, "Legacy",
                InstanceTransform.IDENTITY, true, false, true, true, null, 0);
    }

    public static Pose3dc pose(final ClientSubLevel sub, final PartInstance instance) {
        return pose(sub == null ? null : sub.renderPose(), instance);
    }

    /**
     * 合成 {@code bodyPose * instanceTransform}。
     *
     * <p>Pose3dc 是密封接口（只允许 Pose3d），因此把合成结果仍表示为
     * {@code Pose3d}：位置/旋转相乘，镜像用负的 X 轴 scale 表示。
     * 结构缩放目前是等比缩放；非等比结构上的实例变换属于尚未支持的边界。
     *
     * <p>恒等实例直接返回原 bodyPose，保证既有单实例画面/精度逐字节不变。
     */
    public static Pose3dc pose(final Pose3dc bodyPose, final PartInstance instance) {
        if (bodyPose == null) {
            return null;
        }
        if (instance == null || instance.transform().isIdentity()) {
            return bodyPose;
        }
        final InstanceTransform t = instance.transform();
        // bodyPose(instance(0)) 就是合成后 pose 的位置（旋转/缩放作用在实例平移上）。
        final Vector3d pos = bodyPose.transformPosition(
                new Vector3d(t.x(), t.y(), t.z()), new Vector3d());
        final Quaterniond q = new Quaterniond(bodyPose.orientation())
                .mul(new Quaterniond(t.qx(), t.qy(), t.qz(), t.qw())).normalize();
        final Vector3d scale = new Vector3d(bodyPose.scale());
        if (t.mirrored()) {
            scale.x = -scale.x;
        }
        return new Pose3d(pos, q, new Vector3d(), scale);
    }

    /** 合成 pose 是否带反射（负 scale）或非恒等镜像实例。 */
    public static boolean mirrored(final Pose3dc pose) {
        if (pose == null) {
            return false;
        }
        final var s = pose.scale();
        return s.x() * s.y() * s.z() < 0.0;
    }
}
