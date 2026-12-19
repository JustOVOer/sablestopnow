package com.ovo.sablestopnow.part;

import com.ovo.sablestopnow.SablestopNow;
import foundry.veil.api.network.VeilPacketManager;
import foundry.veil.api.network.handler.PacketContext;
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
