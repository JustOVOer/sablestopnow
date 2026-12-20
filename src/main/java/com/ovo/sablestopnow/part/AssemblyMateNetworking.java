package com.ovo.sablestopnow.part;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.server.AssemblyMateData;
import com.ovo.sablestopnow.server.AssemblyMateService;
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
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * 新装配配合的独立网络通道（P5，§6）。
 *
 * <p>与旧 {@code MateNetworking} 完全无关：不注册旧通道、不读取旧文件；
 * 新旧系统是两套实现。
 */
public final class AssemblyMateNetworking {

    private static final VeilPacketManager MANAGER =
            VeilPacketManager.create(SablestopNow.MOD_ID, "assembly_mate");
    public static final UUID ZERO = new UUID(0L, 0L);

    private AssemblyMateNetworking() {
    }

    public static void init() {
        MANAGER.registerServerbound(ActionPayload.TYPE, ActionPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerClientbound(SyncMatesPayload.TYPE, SyncMatesPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerClientbound(FeedbackPayload.TYPE, FeedbackPayload.CODEC,
                (payload, context) -> payload.handle(context));
    }

    /** 客户端 → 服务端：应用（创建/更新）、启停、删除配合。 */
    public record ActionPayload(String action, UUID mateId, UUID bodyId, CompoundTag data)
            implements CustomPacketPayload {
        public static final Type<ActionPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID,
                        "assembly_mate_action"));

        public static final StreamCodec<RegistryFriendlyByteBuf, ActionPayload> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.stringUtf8(32), ActionPayload::action,
                        UUIDUtil.STREAM_CODEC, ActionPayload::mateId,
                        UUIDUtil.STREAM_CODEC, ActionPayload::bodyId,
                        ByteBufCodecs.COMPOUND_TAG, ActionPayload::data,
                        ActionPayload::new);

        private void handle(final PacketContext context) {
            if (!(context.player() instanceof final ServerPlayer player)
                    || !(context.level() instanceof final ServerLevel level)) {
                return;
            }
            final UUID mateId = ZERO.equals(this.mateId) ? null : this.mateId;
            final UUID bodyId = ZERO.equals(this.bodyId) ? null : this.bodyId;
            final CompoundTag data = this.data == null ? new CompoundTag() : this.data;
            switch (this.action) {
                case "apply" -> {
                    final AssemblyMate mate = AssemblyMate.load(data.getCompound("mate"));
                    if (mate == null) {
                        AssemblyMateNetworking.sendFeedback(player,
                                "part.mate.error.invalid_kind", true, "");
                        return;
                    }
                    AssemblyMateService.apply(level, player, mate);
                }
                case "set_enabled" -> AssemblyMateService.setEnabled(level, player, mateId,
                        data.getBoolean("enabled"));
                case "delete" -> AssemblyMateService.delete(level, player, mateId);
                default -> {
                }
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** 服务端 → 客户端：某维度整表配合。 */
    public record SyncMatesPayload(ResourceLocation dimension, CompoundTag data)
            implements CustomPacketPayload {
        public static final Type<SyncMatesPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID,
                        "assembly_mate_sync"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncMatesPayload> CODEC =
                StreamCodec.composite(
                        ResourceLocation.STREAM_CODEC, SyncMatesPayload::dimension,
                        ByteBufCodecs.COMPOUND_TAG, SyncMatesPayload::data,
                        SyncMatesPayload::new);

        private void handle(final PacketContext context) {
            AssemblyMateClientState.accept(this.dimension, this.data);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** 服务端 → 客户端：操作结果提示（由客户端 UI 显示，不依赖聊天栏）。 */
    public record FeedbackPayload(String key, boolean error, String detail)
            implements CustomPacketPayload {
        public static final Type<FeedbackPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID,
                        "assembly_mate_feedback"));

        public static final StreamCodec<RegistryFriendlyByteBuf, FeedbackPayload> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.stringUtf8(128), FeedbackPayload::key,
                        ByteBufCodecs.BOOL, FeedbackPayload::error,
                        ByteBufCodecs.stringUtf8(512), FeedbackPayload::detail,
                        FeedbackPayload::new);

        private void handle(final PacketContext context) {
            AssemblyMateClientState.setFeedback(this.key, this.error, this.detail);
            try {
                final Class<?> ui = Class.forName("com.ovo.sablestopnow.client.part.AssemblyMateUi");
                ui.getMethod("onFeedback", String.class, boolean.class, String.class)
                        .invoke(null, this.key, this.error, this.detail);
            } catch (final ReflectiveOperationException ignored) {
                // 专用服务端/无客户端 UI：状态已记录在 AssemblyMateClientState
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void sendApply(final AssemblyMate mate) {
        if (mate == null) {
            return;
        }
        final CompoundTag data = new CompoundTag();
        data.put("mate", mate.save());
        VeilPacketManager.server().sendPacket(new ActionPayload("apply", mate.id(),
                mate.bodyId(), data));
    }

    public static void sendSetEnabled(final UUID mateId, final UUID bodyId, final boolean enabled) {
        final CompoundTag data = new CompoundTag();
        data.putBoolean("enabled", enabled);
        VeilPacketManager.server().sendPacket(new ActionPayload("set_enabled",
                mateId == null ? ZERO : mateId, bodyId == null ? ZERO : bodyId, data));
    }

    public static void sendDelete(final UUID mateId, final UUID bodyId) {
        VeilPacketManager.server().sendPacket(new ActionPayload("delete",
                mateId == null ? ZERO : mateId, bodyId == null ? ZERO : bodyId,
                new CompoundTag()));
    }

    public static void sendFeedback(final ServerPlayer player, final String key,
                                    final boolean error, final String detail) {
        if (player == null) {
            return;
        }
        VeilPacketManager.player(player).sendPacket(new FeedbackPayload(
                key == null ? "" : key, error, detail == null ? "" : detail));
    }

    public static void broadcast(final ServerLevel level) {
        if (level == null) {
            return;
        }
        final SyncMatesPayload payload = snapshot(level);
        for (final ServerPlayer player : level.players()) {
            VeilPacketManager.player(player).sendPacket(payload);
        }
    }

    public static void sendAllTo(final ServerPlayer player) {
        if (player == null || player.server == null) {
            return;
        }
        for (final ServerLevel level : player.server.getAllLevels()) {
            VeilPacketManager.player(player).sendPacket(snapshot(level));
        }
    }

    public static void sendCurrentTo(final ServerPlayer player) {
        if (player != null && player.level() instanceof final ServerLevel level) {
            VeilPacketManager.player(player).sendPacket(snapshot(level));
        }
    }

    private static SyncMatesPayload snapshot(final ServerLevel level) {
        return new SyncMatesPayload(level.dimension().location(),
                AssemblyMateData.get(level).save(new CompoundTag(), level.registryAccess()));
    }
}
