package com.ovo.sablestopnow;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Vector3d;

import com.ovo.sablestopnow.network.StaffEnhanceNetworking;
import com.ovo.sablestopnow.server.StaffEnhanceServer;
import dev.ryanhcode.sable.platform.SableEventPlatform;

import java.util.ArrayList;
import java.util.List;

@Mod(SablestopNow.MOD_ID)
public class SablestopNow {
    public static final String MOD_ID = "sablestopnow";
    public static final Logger LOGGER = LogManager.getLogger(MOD_ID);

    private static final List<ForceRecord> currentRecords = new ArrayList<>();
    private static List<ForceRecord> displayRecords = new ArrayList<>();
    private static boolean hasNewForces = false;  // 标记上一次 finalizeTick 是否有新力

    public SablestopNow(IEventBus modEventBus, ModContainer container) {
        container.registerConfig(
                ModConfig.Type.COMMON,
                SablestopNowConfig.SPEC,
                MOD_ID + "-common.toml"
        );
        // ★ 启动标志：把自建原生库的构建号打进日志 ✓（必须在构造期调用，否则标志永远不出现 ✗）
        com.ovo.sablestopnow.physics.SablePhysicsExt.initNative();
        LOGGER.info("Sable Force Limiter initialized.");
        StaffEnhanceNetworking.init();
        // 模型模式拖动结构（从旧 MateNetworking 抽出，独立于旧配合）
        com.ovo.sablestopnow.network.ModelMoveNetworking.init();
        // P1：旧标准配合/比例/齿轮耦合已停用（不注册网络、不挂物理子步、不创建关节）。
        // 旧包保留到 P5 新配合上线后再删除。
        // 可控施力点：独立通道（服务端权威、全量同步）
        com.ovo.sablestopnow.network.ForceNetworking.init();
        // 2D 草图（SolidWorks 式建模的第一层）：服务端权威、按维度全量同步
        com.ovo.sablestopnow.network.SketchNetworking.init();
        com.ovo.sablestopnow.network.SolidNetworking.init();
        // 零件定义/实例全局库基础同步
        com.ovo.sablestopnow.part.PartNetworking.init();
        // P5：装配体内部新配合（独立通道，旧 MateNetworking 已删除）
        com.ovo.sablestopnow.part.AssemblyMateNetworking.init();
        // 功能触发点：座位实体 + 右键包（坐下）
        com.ovo.sablestopnow.entity.SeatEntity.register(modEventBus);
        com.ovo.sablestopnow.network.TriggerNetworking.init();
        // 模型动画：数据/状态机/同步（渲染与 UI 在后续阶段接入）
        com.ovo.sablestopnow.anim.AnimationNetworking.init();
        // 控制终端：方块/画布始终注册；CC 外设能力只在装了 CC 时注册。
        com.ovo.sablestopnow.terminal.ModTerminal.register(modEventBus);
        if (net.neoforged.fml.ModList.get().isLoaded("computercraft")) {
            com.ovo.sablestopnow.compat.computercraft.CCIntegration.register(modEventBus);
        }
        // 蓝图联动：Photomancy 走它的公共 SableBlueprintEvent。
        // ⚠ 只有 mod 已加载时才加载这个类：它直接引用 API 类型，未安装时
        //   类加载/常量池解析会失败。
        if (net.neoforged.fml.ModList.get().isLoaded("sable_schematic_api")) {
            com.ovo.sablestopnow.compat.blueprint.PhotomancyBlueprintCompat.register();
        }
        // 体素碰撞体实验的触发包（验证类功能，挂在 debug 标签页下）
        com.ovo.sablestopnow.network.VoxelColliderTestNetworking.init();
        // 模组列表里的“配置”按钮 → 本模组的自定义设置界面（仅客户端）
        if (net.neoforged.fml.loading.FMLEnvironment.dist.isClient()) {
            com.ovo.sablestopnow.client.ClientConfigScreens.register(container);
            // M5：默认关闭；-Dsablestopnow.sketchMcp=true 开启，只绑 127.0.0.1。
            com.ovo.sablestopnow.client.SketchDebugServer.startIfEnabled();
        }
        // 整组拖拽：每物理子步驱动（跨平台 API，同 Simulated.init() 用法）
        SableEventPlatform.INSTANCE.onPhysicsTick(StaffEnhanceServer::physicsTick);
        // P1：模型拖动/可控施力点直接挂物理子步，不再依赖旧配合的 MateRegistry.physicsTick
        SableEventPlatform.INSTANCE.onPhysicsTick(
                com.ovo.sablestopnow.server.ModelMoveService::physicsTick);
        SableEventPlatform.INSTANCE.onPhysicsTick(
                com.ovo.sablestopnow.server.ForcePointService::physicsTick);
        NeoForge.EVENT_BUS.addListener(this::registerCommands);
    }

    private void registerCommands(RegisterCommandsEvent event) {
        ForceCommand.register(event.getDispatcher());
    }

    public static synchronized void recordForce(double magnitude, Component displayName, String groupId,
                                                String targetId, boolean filtered, Vector3d position, ServerLevel level) {
        // 检查是否已存在完全相同的记录（避免重复）
        ForceRecord newRecord = new ForceRecord(magnitude, displayName, groupId, targetId, filtered, position);
        for (ForceRecord existing : currentRecords) {
            if (existing.getMagnitude() == newRecord.getMagnitude() &&
                    existing.getGroupId().equals(newRecord.getGroupId()) &&
                    existing.getTargetId().equals(newRecord.getTargetId()) &&
                    existing.isFiltered() == newRecord.isFiltered() &&
                    existing.getPosition().equals(newRecord.getPosition())) {
                return; // 已存在，忽略
            }
        }
        currentRecords.add(newRecord);
    }

    public static synchronized void finalizeTick() {
        if (!currentRecords.isEmpty()) {
            displayRecords = new ArrayList<>(currentRecords);
            hasNewForces = true;
            currentRecords.clear();
        } else {
            hasNewForces = false;
            // displayRecords 保持不变（保留上一刻记录）
        }
    }

    public static synchronized List<ForceRecord> getForceRecords() {
        return new ArrayList<>(displayRecords);
    }

    public static synchronized boolean hasNewForces() {
        return hasNewForces;
    }

    public static synchronized void clearRecords() {
        currentRecords.clear();
        displayRecords.clear();
        hasNewForces = false;
    }

    public static void saveConfig() {
        try {
            SablestopNowConfig.save();
            LOGGER.info("SablestopNow config saved.");
        } catch (Exception e) {
            LOGGER.error("Failed to save config", e);
        }
    }
}