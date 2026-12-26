package com.ovo.sablestopnow.server;

import com.ovo.sablestopnow.SablestopNow;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * 服务端事件接线：整组拖拽运行期清理、玩家加入时同步无碰撞状态、服务器停止时清空。
 * 每物理子步的马达驱动由 SablestopNow 构造里通过 SableEventPlatform.INSTANCE.onPhysicsTick 注册
 * （跨平台 API，见 Simulated.init() 同款做法）。
 */
@EventBusSubscriber(modid = SablestopNow.MOD_ID)
public final class StaffEnhanceServerEvents {

    private StaffEnhanceServerEvents() {
    }

    @SubscribeEvent
    public static void onServerStarted(final ServerStartedEvent event) {
        broadcastPartsIfMigrated(event.getServer());
        AssemblyMateService.sanitizeAll(event.getServer());
    }

    /** 迁移后把全局定义/当前实例推给在线玩家（启动时通常还没有玩家，无副作用）。 */
    private static void broadcastPartsIfMigrated(final net.minecraft.server.MinecraftServer server) {
        if (com.ovo.sablestopnow.part.PartMigration.ensureServer(server)) {
            for (final net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
                com.ovo.sablestopnow.part.PartNetworking.broadcastDefinitions(level);
                com.ovo.sablestopnow.part.PartNetworking.broadcastInstances(level);
            }
        }
    }

    @SubscribeEvent
    public static void onServerTick(final ServerTickEvent.Post event) {
        // 新加载的维度也要补一次旧模型数据迁移（幂等，已迁移时只读一个布尔标记）。
        if (event.getServer().getTickCount() % 20 == 0) {
            broadcastPartsIfMigrated(event.getServer());
        }
        // MSPT 观测：**只在超阈值时记一条**（带限流），正常情况一条都不打。
        // 这是我们判断"卡顿是不是物理造成的"的唯一客观依据 —— 以前只能靠用户报"十几万"。
        com.ovo.sablestopnow.server.PhysicsDiag.tick(event.getServer(),
                event.getServer().getAverageTickTimeNanos());
        StaffEnhanceServer.serverTick();
        // ★ P1.1：网络/草图/蓝图只标脏，这里按预算合并重建。
        //   不能放到 ensureCollisions 那个每秒分支里 —— 编辑后的碰撞最多只能晚 1 tick。
        SolidCollisionService.tick(event.getServer());
        // Strategy-A watch: log both bodies' Y (see VoxelCollisionService.logABodies)
        if (event.getServer().getTickCount() % 20 == 0) {
            com.ovo.sablestopnow.server.VoxelCollisionService.logABodies(event.getServer().overworld());
        }
        // ★ 碰撞**不会自己回来** ✗ —— 实体碰撞只在"玩家保存草图/实体"的网络包里建 ✓
        //   ⇒ 重开存档 / 重连之后，曲面实体**没有碰撞、也不贡献质量** ✗
        //   （实测：进世界后一条 `凸分解` 日志都没有 ✓，而用户看到的正是"质量不足"✗）。
        //   这里每秒自愈一次 ✓：结构一加载上就把它的实体碰撞补建 ✓（补过就跳过 ✓）。
        if (event.getServer().getTickCount() % 20 == 7) {
            for (final net.minecraft.server.level.ServerLevel level : event.getServer().getAllLevels()) {
                SolidCollisionService.ensureCollisions(level);
            }
        }
        // 暂停步进 / 超速锁定 / 幽灵关节统一在每 tick 收尾维护
        StaffEnhanceServer.serverFeatures(event.getServer());
        // 施力点的清理是「结构没了 → 记录也该没」：每秒扫一次就够（施力点是个位数级），
        // 不必塞进每物理子步的热路径里。
        if (event.getServer().getTickCount() % 20 == 0) {
            for (final net.minecraft.server.level.ServerLevel level : event.getServer().getAllLevels()) {
                if (com.ovo.sablestopnow.force.ForcePointData.get(level).all().isEmpty()) {
                    continue;
                }
                final var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(level);
                if (container instanceof final dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer server) {
                    ForcePointService.prune(server, level);
                }
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(final PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
            StaffEnhanceServer.sendAllData(player);
            StaffSelectionRegistry.sendAllTo(player);
            // 彩蛋开关状态补发
            foundry.veil.api.network.VeilPacketManager.player(player)
                    .sendPacket(new com.ovo.sablestopnow.network.StaffEnhanceNetworking.SyncSuperliminalPayload(
                            StaffSuperliminalState.isEnabled(player.getUUID())));
            // 「拖拽体对拖拽者幽灵化」的状态补发
            StaffEnhanceServer.sendGhostsTo(player);
            // P1：旧标准配合/耦合已停用并删除入口；不再向客户端补发旧配合表。
            // 可控施力点仍是「服务端权威 + 全量同步」。
            com.ovo.sablestopnow.network.ForceNetworking.sendAllTo(player);
            // 草图同理：不补发的话，重连之后设计树里那一栏会空着，直到玩家手动改一次才出现。
            com.ovo.sablestopnow.network.SketchNetworking.sendAllTo(player);
            // 拉伸实体同理。实体**引用**草图，所以必须在草图之后发 ——
            // 客户端要拿到草图才能把实体的盒子算出来。
            com.ovo.sablestopnow.network.SolidNetworking.sendAllTo(player);
            // 零件定义（全局）与当前维度实例表。
            com.ovo.sablestopnow.part.PartNetworking.sendAllTo(player);
            // P5：新装配体内部配合（按维度）。
            com.ovo.sablestopnow.part.AssemblyMateNetworking.sendAllTo(player);
        }
    }

    /**
     * 换维度时补发该维度的施力点/耦合。
     *
     * <p>配合表是「一次补发所有维度」，而施力点与耦合按维度存，
     * 玩家跨维度后如果不补发，客户端就还在显示上一个维度的东西。
     */
    @SubscribeEvent
    public static void onPlayerChangedDimension(final PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof final net.minecraft.server.level.ServerPlayer player) {
            com.ovo.sablestopnow.network.ForceNetworking.sendCurrentTo(player);
            com.ovo.sablestopnow.network.SketchNetworking.sendCurrentTo(player);
            com.ovo.sablestopnow.network.SolidNetworking.sendCurrentTo(player);
            com.ovo.sablestopnow.part.PartNetworking.sendCurrentTo(player);
            com.ovo.sablestopnow.part.AssemblyMateNetworking.sendCurrentTo(player);
        }
    }

    /** 玩家掉线：立刻释放他占用的多选结构并广播（功能2），并丢弃他的快照（功能9）。 */
    @SubscribeEvent
    public static void onPlayerLoggedOut(final PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player
                && player.getServer() != null) {
            final java.util.Set<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>> affected =
                    StaffSelectionRegistry.releaseAll(player.getUUID());
            StaffSelectionRegistry.broadcast(player.getServer(), affected);
        }
        if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
            StaffSnapshotRegistry.release(player.getUUID());
        }
    }

    @SubscribeEvent
    public static void onServerStopped(final ServerStoppedEvent event) {
        com.ovo.sablestopnow.server.HullTrace.close();
        StaffEnhanceServer.clearAll();
        SolidCollisionService.clearSelfHeal();
        StaffSelectionRegistry.clearAll();
        StaffSnapshotRegistry.clearAll();
        ModelMoveService.clear();
        KinematicMoveTracker.clear();
        // 实体碰撞的刚体：服务器停了就挨个维度拆掉。
        // ⚠ 不拆的话静态表里会留下已经失效的 handle，重开一个存档时
        // 下一次重建会拿着旧 handle 去 remove，后果不可预期。
        for (final net.minecraft.server.level.ServerLevel level
                : event.getServer().getAllLevels()) {
            SolidCollisionService.clearDimension(level);
        }
    }
}
