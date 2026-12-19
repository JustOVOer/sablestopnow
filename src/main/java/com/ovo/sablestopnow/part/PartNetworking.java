package com.ovo.sablestopnow.part;

import com.ovo.sablestopnow.SablestopNow;
import foundry.veil.api.network.VeilPacketManager;
import foundry.veil.api.network.handler.PacketContext;
import com.ovo.sablestopnow.server.PartLibraryService;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * 零件定义/实例的全量同步基础通道（P1）。
 *
 * <p>定义是全存档共享的，只发一份；实例表按维度发。后续 P2 会在此之上增加轻量的
 * 实例变换增量包，但存档序列化始终复用 {@link PartInstanceData#save}。
 */
public final class PartNetworking {

    private static final VeilPacketManager MANAGER =
            VeilPacketManager.create(SablestopNow.MOD_ID, "part");

    private PartNetworking() {
    }

    public static void init() {
        MANAGER.registerClientbound(SyncPartDefinitionsPayload.TYPE, SyncPartDefinitionsPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerClientbound(SyncPartInstancesPayload.TYPE, SyncPartInstancesPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerServerbound(PartActionPayload.TYPE, PartActionPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerClientbound(PartFocusPayload.TYPE, PartFocusPayload.CODEC,
                (payload, context) -> payload.handle(context));
    }

    public static final UUID ZERO = new UUID(0L, 0L);

    /** 客户端 → 服务端：零件库 CRUD / 新建世界实例。 */
    public record PartActionPayload(String action, UUID definitionId, UUID targetId,
                                     String name, UUID bodyId) implements CustomPacketPayload {
        public static final Type<PartActionPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "part_action"));

        public static final StreamCodec<RegistryFriendlyByteBuf, PartActionPayload> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.stringUtf8(64), PartActionPayload::action,
                        UUIDUtil.STREAM_CODEC, PartActionPayload::definitionId,
                        UUIDUtil.STREAM_CODEC, PartActionPayload::targetId,
                        ByteBufCodecs.stringUtf8(128), PartActionPayload::name,
                        UUIDUtil.STREAM_CODEC, PartActionPayload::bodyId,
                        PartActionPayload::new);

        private void handle(final PacketContext context) {
            if (!(context.player() instanceof final ServerPlayer player)
                    || !(context.level() instanceof final ServerLevel level)) {
                return;
            }
            final UUID defId = ZERO.equals(this.definitionId) ? null : this.definitionId;
            final UUID targetId = ZERO.equals(this.targetId) ? null : this.targetId;
            final UUID bodyId = ZERO.equals(this.bodyId) ? null : this.bodyId;
            switch (this.action) {
                case "create_space" -> {
                    if (PartLibraryService.create(level, defId, this.name, null, player) == null) {
                        player.displayClientMessage(net.minecraft.network.chat.Component
                                .translatable("part.prompt.create_failed"), false);
                    }
                }
                case "create_world" -> {
                    if (PartLibraryService.create(level, defId, this.name, bodyId, player) == null) {
                        player.displayClientMessage(net.minecraft.network.chat.Component
                                .translatable("part.new.no_body"), false);
                    }
                }
                case "rename" -> PartLibraryService.rename(level, defId, this.name);
                case "copy" -> {
                    if (PartLibraryService.copy(level, defId, targetId, player) == null) {
                        player.displayClientMessage(net.minecraft.network.chat.Component
                                .translatable("part.prompt.create_failed"), false);
                    }
                }
                case "delete" -> {
                    if (!PartLibraryService.delete(level, defId)) {
                        player.displayClientMessage(net.minecraft.network.chat.Component
                                .translatable("part.library.delete_blocked"), false);
                    }
                }
                case "create_instance" -> {
                    if (defId != null && bodyId != null) {
                        final PartInstance instance = PartLibraryService.createWorldInstance(
                                level, defId, bodyId, this.name);
                        if (instance != null) {
                            sendFocus(player, "world_inplace", defId, instance.id(), bodyId);
                        } else {
                            player.displayClientMessage(net.minecraft.network.chat.Component
                                    .translatable("part.new.no_body"), false);
                        }
                    }
                }
                default -> {
                }
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** 服务端 → 创建者：新建/复制成功后直接进入对应编辑上下文。 */
    public record PartFocusPayload(String mode, UUID definitionId, UUID instanceId,
                                    UUID bodyId) implements CustomPacketPayload {
        public static final Type<PartFocusPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "part_focus"));

        public static final StreamCodec<RegistryFriendlyByteBuf, PartFocusPayload> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.stringUtf8(24), PartFocusPayload::mode,
                        UUIDUtil.STREAM_CODEC, PartFocusPayload::definitionId,
                        UUIDUtil.STREAM_CODEC, PartFocusPayload::instanceId,
                        UUIDUtil.STREAM_CODEC, PartFocusPayload::bodyId,
                        PartFocusPayload::new);

        private void handle(final PacketContext context) {
            // 反射调用客户端类：避免专用服务端在加载网络包类时解析客户端类。
            try {
                final Class<?> ctx = Class.forName(
                        "com.ovo.sablestopnow.client.part.ClientPartEditContext");
                ctx.getMethod("requestFocus", String.class, UUID.class, UUID.class, UUID.class)
                        .invoke(null, this.mode, this.definitionId,
                                ZERO.equals(this.instanceId) ? null : this.instanceId,
                                ZERO.equals(this.bodyId) ? null : this.bodyId);
            } catch (final ReflectiveOperationException ignored) {
                // 客户端类不在（专用服务端）或版本不匹配：忽略此聚焦请求
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public static void sendFocus(final ServerPlayer player, final String mode,
                                 final UUID definitionId, @Nullable final UUID instanceId,
                                 @Nullable final UUID bodyId) {
        if (player == null) {
            return;
        }
        VeilPacketManager.player(player).sendPacket(new PartFocusPayload(
                mode, definitionId == null ? ZERO : definitionId,
                instanceId == null ? ZERO : instanceId,
                bodyId == null ? ZERO : bodyId));
    }

    public static void sendAction(final String action, final UUID definitionId,
                                  final UUID targetId, final String name,
                                  @Nullable final UUID bodyId) {
        VeilPacketManager.server().sendPacket(new PartActionPayload(
                action == null ? "" : action,
                definitionId == null ? ZERO : definitionId,
                targetId == null ? ZERO : targetId,
                name == null ? "" : name,
                bodyId == null ? ZERO : bodyId));
    }

    public record SyncPartDefinitionsPayload(CompoundTag data) implements CustomPacketPayload {
        public static final Type<SyncPartDefinitionsPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "part_definitions"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncPartDefinitionsPayload> CODEC =
                StreamCodec.composite(ByteBufCodecs.COMPOUND_TAG, SyncPartDefinitionsPayload::data,
                        SyncPartDefinitionsPayload::new);

        private void handle(final PacketContext context) {
            PartClientState.acceptDefinitions(this.data);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record SyncPartInstancesPayload(ResourceLocation dimension, CompoundTag data)
            implements CustomPacketPayload {
        public static final Type<SyncPartInstancesPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "part_instances"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncPartInstancesPayload> CODEC =
                StreamCodec.composite(
                        ResourceLocation.STREAM_CODEC, SyncPartInstancesPayload::dimension,
                        ByteBufCodecs.COMPOUND_TAG, SyncPartInstancesPayload::data,
                        SyncPartInstancesPayload::new);

        private void handle(final PacketContext context) {
            PartClientState.acceptInstances(this.dimension, this.data);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static SyncPartDefinitionsPayload definitionsSnapshot(final ServerLevel level) {
        return new SyncPartDefinitionsPayload(
                PartDefinitionData.get(level).save(new CompoundTag(), level.registryAccess()));
    }

    private static SyncPartInstancesPayload instancesSnapshot(final ServerLevel level) {
        return new SyncPartInstancesPayload(level.dimension().location(),
                PartInstanceData.get(level).save(new CompoundTag(), level.registryAccess()));
    }

    /** 广播全局定义：所有在线玩家都收到（按各自当前维度存储同一份定义）。 */
    public static void broadcastDefinitions(final ServerLevel level) {
        final MinecraftServer server = level.getServer();
        if (server == null) {
            return;
        }
        final SyncPartDefinitionsPayload payload = definitionsSnapshot(level);
        for (final ServerPlayer player : server.getPlayerList().getPlayers()) {
            VeilPacketManager.player(player).sendPacket(payload);
        }
    }

    /** 广播某维度的实例表给该维度玩家。 */
    public static void broadcastInstances(final ServerLevel level) {
        final SyncPartInstancesPayload payload = instancesSnapshot(level);
        for (final ServerPlayer player : level.players()) {
            VeilPacketManager.player(player).sendPacket(payload);
        }
    }

    public static void sendAllTo(final ServerPlayer player) {
        if (player.server == null) {
            return;
        }
        VeilPacketManager.player(player).sendPacket(definitionsSnapshot(player.server.overworld()));
        if (player.level() instanceof final ServerLevel level) {
            VeilPacketManager.player(player).sendPacket(instancesSnapshot(level));
        }
    }

    public static void sendCurrentTo(final ServerPlayer player) {
        if (player.level() instanceof final ServerLevel level) {
            VeilPacketManager.player(player).sendPacket(instancesSnapshot(level));
        }
    }
}
