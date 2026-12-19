package com.ovo.sablestopnow.network;

import com.ovo.sablestopnow.SablestopNow;
import foundry.veil.api.network.VeilPacketManager;
import foundry.veil.api.network.handler.PacketContext;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * **功能触发点**的右键包（客户端 → 服务端）。
 *
 * <p>为什么必须是包：坐下的动作在服务端（生成座位实体、`startRiding`），
 * 而"视线穿过圆 + 按右键"是客户端知道的事。
 */
public final class TriggerNetworking {

    private static final VeilPacketManager MANAGER =
            VeilPacketManager.create(SablestopNow.MOD_ID, "trigger_use");

    private TriggerNetworking() {
    }

    public static void init() {
        MANAGER.registerServerbound(TriggerUsePayload.TYPE, TriggerUsePayload.CODEC,
                (payload, context) -> payload.handle(context));
    }

    /** 客户端：请求对某个实例的触发点执行它的功能（服务端仍会校验距离/视线）。 */
    public static void send(final UUID instanceId, final UUID triggerId) {
        VeilPacketManager.server().sendPacket(new TriggerUsePayload(instanceId, triggerId));
    }

    public record TriggerUsePayload(UUID instanceId, UUID triggerId)
            implements CustomPacketPayload {

        public static final Type<TriggerUsePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID,
                        "trigger_use"));

        public static final StreamCodec<RegistryFriendlyByteBuf, TriggerUsePayload> CODEC =
                StreamCodec.composite(
                        UUIDUtil.STREAM_CODEC, TriggerUsePayload::instanceId,
                        UUIDUtil.STREAM_CODEC, TriggerUsePayload::triggerId,
                        TriggerUsePayload::new);

        private void handle(final PacketContext context) {
            if (!(context.player() instanceof final ServerPlayer player)
                    || !(context.level() instanceof final ServerLevel level)) {
                return;
            }
            com.ovo.sablestopnow.server.TriggerService.use(level, player,
                    this.instanceId, this.triggerId);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
