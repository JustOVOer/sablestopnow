package com.ovo.sablestopnow.server;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.entity.SeatEntity;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/**
 * **功能触发点**的服务端执行：目前只有"坐下"。
 *
 * <p>校验顺序（服务端权威，不信客户端）：
 * <ol>
 *   <li>触发点特征存在；</li>
 *   <li>它的结构还在；</li>
 *   <li>玩家离触发点不超过可触及范围（留一点余量，避免客户端/服务端位置差一帧就失败）。</li>
 * </ol>
 * 通过后在触发点位置生成一个不可见的座位实体并让玩家骑上去 ——
 * 座位落在结构范围内，Sable 的 plot 吸附会自动让它跟着结构走。
 */
public final class TriggerService {

    private TriggerService() {
    }

    public static void use(final ServerLevel level, final ServerPlayer player,
                           final UUID instanceId, final UUID triggerId) {
        final Solid solid = SolidData.get(level).all().get(triggerId);
        final Solid.Shape.TriggerPoint tp = solid == null ? null : solid.trigger();
        if (tp == null) {
            return;
        }
        final var instanceData = com.ovo.sablestopnow.part.PartInstanceData.get(level);
        com.ovo.sablestopnow.part.PartInstance instance = instanceData.byId(instanceId);
        if (instance == null && !instanceData.legacyMigrated()
                && instanceId != null && instanceId.equals(solid.body())) {
            instance = com.ovo.sablestopnow.anim.AnimationService.legacyInstance(instanceId);
        }
        if (instance == null || !instance.partId().equals(solid.body())) {
            return;
        }
        final ServerSubLevel body = com.ovo.sablestopnow.anim.AnimationService
                .bodyOf(level, instance.bodyId());
        if (body == null) {
            return;
        }
        double px = tp.ox();
        double py = tp.oy();
        double pz = tp.oz();
        // 触发点随所属动画组移动 → 坐下位置也用动画后的局部点
        final org.joml.Matrix4d anim =
                com.ovo.sablestopnow.anim.AnimationService.triggerMatrix(level, instanceId, triggerId);
        if (anim != null) {
            final org.joml.Vector3d p = anim.transformPosition(
                    new org.joml.Vector3d(px, py, pz));
            px = p.x;
            py = p.y;
            pz = p.z;
        }
        // 定义局部 → 实例变换 → body plot 局部 → 世界
        final org.joml.Vector3d bodyLocal = instance.transform().apply(
                new org.joml.Vector3d(px, py, pz));
        final Vec3 center = body.logicalPose().transformPosition(
                new Vec3(bodyLocal.x, bodyLocal.y, bodyLocal.z));
        // 可触及范围校验（+2 格余量：座位在圆内、玩家可能够到边缘）
        final double reach = player.blockInteractionRange() + 2.0;
        if (player.position().distanceTo(center) > reach) {
            SablestopNow.LOGGER.debug("[trigger] reject use: too far ({})",
                    player.position().distanceTo(center));
            return;
        }
        if (!tp.isSit()) {
            return;
        }
        // 已经坐在别处 ⇒ 先下来，换到这个座位
        if (player.isPassenger()) {
            player.stopRiding();
        }
        final SeatEntity seat = new SeatEntity(SeatEntity.TYPE.get(), level);
        seat.setPos(center.x, center.y + 0.02, center.z);
        level.addFreshEntity(seat);
        player.startRiding(seat, true);
        SablestopNow.LOGGER.debug("[trigger] sit player={} trigger={} at={}",
                player.getGameProfile().getName(), triggerId,
                String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f",
                        center.x, center.y, center.z));
    }
}
