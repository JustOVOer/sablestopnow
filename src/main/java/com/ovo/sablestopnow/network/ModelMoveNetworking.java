package com.ovo.sablestopnow.network;

import com.ovo.sablestopnow.SablestopNow;
import dev.simulated_team.simulated.content.physics_staff.PhysicsStaffItem;
import foundry.veil.api.network.VeilPacketManager;
import foundry.veil.api.network.handler.PacketContext;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;

import java.util.UUID;

/**
 * 模型模式左键拖动结构的网络载荷（从旧 MateNetworking 抽出，P5 删除旧配合后仍保留）。
 */
public final class ModelMoveNetworking {

    private static final VeilPacketManager MANAGER =
            VeilPacketManager.create(SablestopNow.MOD_ID, "model_move");

    private ModelMoveNetworking() {
    }

    public static void init() {
        MANAGER.registerServerbound(ModelMovePayload.TYPE, ModelMovePayload.CODEC,
                (payload, context) -> payload.handle(context));
    }

    private static final StreamCodec<ByteBuf, UUID> UUID_CODEC = StreamCodec.of(
            (buf, uuid) -> {
                buf.writeLong(uuid.getMostSignificantBits());
                buf.writeLong(uuid.getLeastSignificantBits());
            },
            buf -> new UUID(buf.readLong(), buf.readLong()));

    /**
     * C2S：模型模式左键拖动模型 —— 把结构“缓慢搬运”到目标世界位置。
     *
     * <p>发绝对目标位置而不是每帧增量：天然幂等，服务端直接做限速插值。
     * {@code stop = true} 表示松手。
     */
    public static final class ModelMovePayload implements CustomPacketPayload {
        public static final Type<ModelMovePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "model_move_request"));

        public static final StreamCodec<ByteBuf, ModelMovePayload> CODEC = StreamCodec.of(
                (buf, payload) -> {
                    UUID_CODEC.encode(buf, payload.body);
                    buf.writeDouble(payload.x);
                    buf.writeDouble(payload.y);
                    buf.writeDouble(payload.z);
                    buf.writeBoolean(payload.stop);
                },
                buf -> new ModelMovePayload(UUID_CODEC.decode(buf),
                        buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readBoolean()));

        private final UUID body;
        private final double x;
        private final double y;
        private final double z;
        private final boolean stop;

        public ModelMovePayload(final UUID body, final double x, final double y, final double z,
                                final boolean stop) {
            this.body = body;
            this.x = x;
            this.y = y;
            this.z = z;
            this.stop = stop;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        public void handle(final PacketContext context) {
            final Player player = context.player();
            if (!PhysicsStaffItem.isHolding(player)) {
                context.disconnect(net.minecraft.network.chat.Component.translatable("sablestopnow.net.invalid_packet"));
                return;
            }
            if (!(context.level() instanceof final ServerLevel level)) {
                return;
            }
            com.ovo.sablestopnow.server.ModelMoveService.request(level, this.body,
                    this.stop ? null : new org.joml.Vector3d(this.x, this.y, this.z));
        }
    }
}
