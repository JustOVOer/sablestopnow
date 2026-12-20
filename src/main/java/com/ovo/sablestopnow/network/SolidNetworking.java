package com.ovo.sablestopnow.network;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchData;
import com.ovo.sablestopnow.sketch.Screen;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import com.ovo.sablestopnow.sketch.SolidData;

import foundry.veil.api.network.VeilPacketManager;
import foundry.veil.api.network.handler.PacketContext;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * 拉伸实体的网络：客户端提交/删除，服务端校验后广播全量。
 *
 * <p>结构照抄 {@link SketchNetworking}（它又照抄 {@code ForceNetworking}）：
 * 一个 {@code VeilPacketManager} 子通道、C2S 命令 + S2C 全量同步、
 * 包体直接传 {@link CompoundTag} 并复用存档的序列化器。
 *
 * <h2>服务端必须校验的三件事</h2>
 * <ol>
 *   <li><b>解码得出来</b>（坏包 / 旧客户端直接丢）；</li>
 *   <li><b>引用的草图确实存在，且属于同一个结构</b> —— 否则可以拿别人的草图拉出一个实体，
 *       或者伪造一个 {@code body} 把实体挂到不属于自己的结构上；</li>
 *   <li><b>已有实体的"所属结构 + 引用草图"不许改</b> —— 只允许改深度/方式。
 *       不然一次提交就能把实体挪到别的结构上。</li>
 * </ol>
 */
public final class SolidNetworking {

    private static final VeilPacketManager MANAGER =
            VeilPacketManager.create(SablestopNow.MOD_ID, "solid");

    private SolidNetworking() {
    }

    public static void init() {
        MANAGER.registerServerbound(SaveSolidPayload.TYPE, SaveSolidPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerServerbound(RemoveSolidPayload.TYPE, RemoveSolidPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerClientbound(SyncSolidsPayload.TYPE, SyncSolidsPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerClientbound(ScreenSyncPayload.TYPE, ScreenSyncPayload.CODEC,
                (payload, context) -> payload.handle(context));
    }

    // ============ 客户端 → 服务端 ============

    /** 提交一个实体（新建或改深度）。服务端会**重新解码**再存：客户端的字节流不可信。 */
    public record SaveSolidPayload(CompoundTag solid) implements CustomPacketPayload {

        public static final Type<SaveSolidPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "solid_save"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SaveSolidPayload> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.COMPOUND_TAG, SaveSolidPayload::solid,
                        SaveSolidPayload::new);

        private void handle(final PacketContext context) {
            if (!(context.player() instanceof final ServerPlayer player)
                    || !(context.level() instanceof final ServerLevel level)) {
                com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                        "[solid-reject] player/level missing");
                return;
            }
            final Solid solid = SolidData.readSolid(this.solid);
            if (solid == null) {
                // ⚠ 这里不能再访问 solid.id()：solid 已经是 null 了（以前会直接 NPE）
                com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                        "[solid-reject] solid-null (decode failed)");
                return;
            }
            final SolidData data = SolidData.get(level);
            final Solid existing = data.all().get(solid.id());
            // 已有实体：只允许改参数，不许换结构、不许换引用的草图
            if (existing != null && (!existing.body().equals(solid.body())
                    || !existing.sketchId().equals(solid.sketchId()))) {
                com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                        "[solid-reject] existing-mismatch body/sketch changed");
                return;
            }
            // 新数据禁止跨零件定义引用：草图与所有特征引用必须属于同一个 owner。
            // ⚠ 基准面/触发点/文字没有真草图（用占位 id），PartValidation 已跳过草图存在性检查。
            final com.ovo.sablestopnow.sketch.SketchData sketchData =
                    com.ovo.sablestopnow.sketch.SketchData.get(level);
            final String validation = com.ovo.sablestopnow.part.PartValidation.validateSolid(
                    solid, data.all(), sketchData.all());
            if (validation != null) {
                com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                        "[solid-reject] owner/ref invalid id={} reason={}",
                        solid.id().toString().substring(0, 8), validation);
                return;
            }
            data.put(solid);
            // P5：定义几何变化后严格重匹配新装配配合引用（不一致则失效标红）。
            // 配合刷新失败绝不能阻断特征保存/广播（否则一次失败会让后续保存全部失败）。
            try {
                com.ovo.sablestopnow.server.AssemblyMateService.refreshDefinitionMates(
                        level.getServer(), solid.body());
            } catch (final RuntimeException mateError) {
                com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                        "[solid] refreshDefinitionMates failed for {} (feature still saved)",
                        solid.body().toString().substring(0, 8), mateError);
            }
            com.ovo.sablestopnow.part.PartCompat.ensureOwner(level, solid.body());
            com.ovo.sablestopnow.part.PartNetworking.broadcastDefinitions(level);
            com.ovo.sablestopnow.part.PartNetworking.broadcastInstances(level);
              com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                      "[srv] save ACCEPTED id={} total={}",
                      solid.id().toString().substring(0, 8), data.all().size());
            // ★ 拓扑引用：**圆角 → 棱** 的依赖链在服务端落盘 ✓
            //   逻辑集中在 TopoRebuild（客户端会用同一份逻辑重建，保证 id 一致）
            try {
                final com.ovo.sablestopnow.sketch.TopoData topo =
                        com.ovo.sablestopnow.sketch.TopoData.get(level);
                final java.util.Map<java.util.UUID, java.util.List<java.util.UUID>> binds =
                        com.ovo.sablestopnow.sketch.TopoRebuild.collect(
                                data.all().values(), topo::put);
                for (final java.util.Map.Entry<java.util.UUID,
                        java.util.List<java.util.UUID>> en : binds.entrySet()) {
                    topo.bindFillet(en.getKey(), en.getValue());
                }
            } catch (final RuntimeException ignored) {
                // 拓扑引用失败不能影响实体保存本身 ✓
            }
            broadcast(level);
            // ⚠ 存档变了必须**重建碰撞**，否则物理还停在旧形状上 ——
            // 玩家会看到"模型变了但碰撞没变"，这是最难查的一类不一致。
            // ★ 但**派生特征**（克隆/镜像/阵列/基准面）不产生自己的碰撞：
            //   它们的新建/编辑/删除只需广播渲染数据。以前每建一个克隆都会
            //   把整个结构的碰撞、质量、凸分解全部重跑一遍 ⇒ 实例实测卡好几秒。
            if (needsCollisionRebuild(existing, solid)) {
                com.ovo.sablestopnow.part.PartInvalidation.markDirtyBodiesOfPart(
                        level.getServer(), solid.body());
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** 新建/更新前后只要有一边是"材料/切割/圆角"，碰撞就需要重建。 */
    private static boolean needsCollisionRebuild(
            @org.jetbrains.annotations.Nullable final Solid before, final Solid after) {
        if (before == null) {
            return !isDerivedOnly(after);
        }
        return !(isDerivedOnly(before) && isDerivedOnly(after));
    }

    /** 克隆/镜像/阵列/基准面：不产生自己的碰撞体。 */
    private static boolean isDerivedOnly(final Solid solid) {
        return solid.isClone() || solid.isMirror() || solid.isPattern()
                || solid.isPlane();
    }

    /** 删掉一个实体。 */
    public record RemoveSolidPayload(UUID solidId) implements CustomPacketPayload {

        public static final Type<RemoveSolidPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "solid_remove"));

        public static final StreamCodec<RegistryFriendlyByteBuf, RemoveSolidPayload> CODEC =
                StreamCodec.composite(
                        UUIDUtil.STREAM_CODEC, RemoveSolidPayload::solidId,
                        RemoveSolidPayload::new);

        private void handle(final PacketContext context) {
            if (!(context.level() instanceof final ServerLevel level)) {
                return;
            }
            // ⚠ 先记下它属于哪个结构 —— 删掉之后就查不到了，而重建需要这个 id
            final SolidData data = SolidData.get(level);
            final Solid existing = data.all().get(this.solidId);
            final java.util.UUID body = existing == null ? null : existing.body();
            if (data.remove(this.solidId)) {
                broadcast(level);
                if (body != null) {
                    // 收藏夹只含仍然有效的特征：特征删除后从定义级收藏夹中剔除并同步。
                    com.ovo.sablestopnow.server.PartAssemblyService.pruneFavoriteFeature(
                            level, body, this.solidId);
                    // P5：新装配配合引用重匹配（失效则标红）。
                    com.ovo.sablestopnow.server.AssemblyMateService.refreshDefinitionMates(
                            level.getServer(), body);
                }
                if (body != null && (existing == null || !isDerivedOnly(existing))) {
                    com.ovo.sablestopnow.part.PartInvalidation.markDirtyBodiesOfPart(
                            level.getServer(), body);
                }
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ============ 服务端 → 客户端 ============

    /** 某个维度的全部实体（整份 {@code SolidData} 的 NBT）。 */
    public record SyncSolidsPayload(ResourceLocation dimension, CompoundTag data)
            implements CustomPacketPayload {

        public static final Type<SyncSolidsPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "solid_sync"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncSolidsPayload> CODEC =
                StreamCodec.composite(
                        ResourceLocation.STREAM_CODEC, SyncSolidsPayload::dimension,
                        ByteBufCodecs.COMPOUND_TAG, SyncSolidsPayload::data,
                        SyncSolidsPayload::new);

        private void handle(final PacketContext context) {
            SolidClientState.accept(this.dimension, this.data);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * 屏幕增量同步：只发一个文字特征的画布，不发整份 {@code SolidData}。
     *
     * <p>HUD 刷新频率高；全量同步会让客户端重新解析所有 solids，贴图/CTM
     * 边框缓存被换掉，表现为每刷新一次文字边框闪一下。
     */
    public record ScreenSyncPayload(ResourceLocation dimension, UUID solidId, CompoundTag screen)
            implements CustomPacketPayload {

        public static final Type<ScreenSyncPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID,
                        "solid_screen_sync"));

        public static final StreamCodec<RegistryFriendlyByteBuf, ScreenSyncPayload> CODEC =
                StreamCodec.composite(
                        ResourceLocation.STREAM_CODEC, ScreenSyncPayload::dimension,
                        UUIDUtil.STREAM_CODEC, ScreenSyncPayload::solidId,
                        ByteBufCodecs.COMPOUND_TAG, ScreenSyncPayload::screen,
                        ScreenSyncPayload::new);

        private void handle(final PacketContext context) {
            SolidClientState.updateScreen(this.dimension, this.solidId, this.screen);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ============ 发送 ============

    /** 只广播一个屏幕的增量，避免全量 solids/CTM 重建。 */
    public static void broadcastScreen(final ServerLevel level, final UUID solidId,
                                       final Screen screen) {
        if (level == null || solidId == null || screen == null) {
            return;
        }
        final ScreenSyncPayload payload = new ScreenSyncPayload(
                level.dimension().location(), solidId, screen.save());
        for (final ServerPlayer player : level.players()) {
            VeilPacketManager.player(player).sendPacket(payload);
        }
    }

    /** 客户端提交一个实体（新建或改深度）。编码走 {@link SolidData#writeSolid}。 */
    public static void sendSave(final Solid solid) {
        VeilPacketManager.server().sendPacket(new SaveSolidPayload(SolidData.writeSolid(solid)));
    }

    /** 客户端请求删除一个实体。 */
    public static void sendRemove(final UUID solidId) {
        VeilPacketManager.server().sendPacket(new RemoveSolidPayload(solidId));
    }

    private static SyncSolidsPayload snapshot(final ServerLevel level, final ResourceLocation dimension) {
        return new SyncSolidsPayload(dimension,
                SolidData.get(level).save(new CompoundTag(), level.registryAccess()));
    }

    private static SyncSolidsPayload snapshot(final ServerLevel level) {
        return snapshot(level, level.dimension().location());
    }

    /** 实体已改为全局零件库：按每个玩家当前所在维度发送同一份全量。 */
    public static void broadcast(final ServerLevel level) {
        final var server = level.getServer();
        if (server == null) {
            final SyncSolidsPayload payload = snapshot(level);
            for (final ServerPlayer player : level.players()) {
                VeilPacketManager.player(player).sendPacket(payload);
            }
            return;
        }
        for (final ServerLevel target : server.getAllLevels()) {
            final SyncSolidsPayload payload = snapshot(level, target.dimension().location());
            for (final ServerPlayer player : target.players()) {
                VeilPacketManager.player(player).sendPacket(payload);
            }
        }
    }

    /** 玩家登录时把各维度的实体都发给他。 */
    public static void sendAllTo(final ServerPlayer player) {
        for (final ServerLevel level : player.server.getAllLevels()) {
            VeilPacketManager.player(player).sendPacket(snapshot(level));
        }
    }

    /** 玩家换维度时把当前维度的发一遍。 */
    public static void sendCurrentTo(final ServerPlayer player) {
        if (player.level() instanceof final ServerLevel level) {
            VeilPacketManager.player(player).sendPacket(snapshot(level));
        }
    }
}
