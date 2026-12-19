package com.ovo.sablestopnow.anim;

import com.ovo.sablestopnow.SablestopNow;
import foundry.veil.api.network.VeilPacketManager;
import foundry.veil.api.network.handler.PacketContext;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * 模型动画的网络：命令（增删改/排序）、手动动作、全量同步、运行期 t。
 *
 * <p>与 {@code SolidNetworking} 同一套模式：包体直接传 {@link CompoundTag}，
 * 服务端**重新解码**、校验后再落盘；运行期状态用轻量包（只含 t/输出/是否过渡）。
 */
public final class AnimationNetworking {

    public static final int CMD_CREATE = 0;
    public static final int CMD_UPDATE = 1;
    public static final int CMD_DELETE = 2;
    public static final int CMD_UP = 3;
    public static final int CMD_DOWN = 4;

    public static final int ACT_PULSE = 0;
    public static final int ACT_TOGGLE = 1;
    public static final int ACT_ANALOG = 2;

    private static final VeilPacketManager MANAGER =
            VeilPacketManager.create(SablestopNow.MOD_ID, "anim");

    private AnimationNetworking() {
    }

    public static void init() {
        MANAGER.registerServerbound(AnimCommandPayload.TYPE, AnimCommandPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerServerbound(AnimActionPayload.TYPE, AnimActionPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerClientbound(SyncAnimationsPayload.TYPE, SyncAnimationsPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerClientbound(AnimStatePayload.TYPE, AnimStatePayload.CODEC,
                (payload, context) -> payload.handle(context));
    }

    // ============ 客户端 → 服务端：命令 ============

    public record AnimCommandPayload(CompoundTag animation, int action, UUID id)
            implements CustomPacketPayload {

        public static final Type<AnimCommandPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "anim_command"));

        public static final StreamCodec<RegistryFriendlyByteBuf, AnimCommandPayload> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.COMPOUND_TAG, AnimCommandPayload::animation,
                        ByteBufCodecs.VAR_INT, AnimCommandPayload::action,
                        UUIDUtil.STREAM_CODEC, AnimCommandPayload::id,
                        AnimCommandPayload::new);

        private void handle(final PacketContext context) {
            if (!(context.player() instanceof final ServerPlayer player)
                    || !(context.level() instanceof final ServerLevel level)) {
                return;
            }
            AnimationService.command(level, player, this.action, this.id, this.animation);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ============ 客户端 → 服务端：手动动作 ============

    public record AnimActionPayload(UUID instanceId, UUID id, int action, double value)
            implements CustomPacketPayload {

        public static final Type<AnimActionPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "anim_action"));

        public static final StreamCodec<RegistryFriendlyByteBuf, AnimActionPayload> CODEC =
                StreamCodec.composite(
                        UUIDUtil.STREAM_CODEC, AnimActionPayload::instanceId,
                        UUIDUtil.STREAM_CODEC, AnimActionPayload::id,
                        ByteBufCodecs.VAR_INT, AnimActionPayload::action,
                        ByteBufCodecs.DOUBLE, AnimActionPayload::value,
                        AnimActionPayload::new);

        private void handle(final PacketContext context) {
            if (!(context.player() instanceof final ServerPlayer player)
                    || !(context.level() instanceof final ServerLevel level)) {
                return;
            }
            AnimationService.manual(level, player, this.instanceId, this.id, this.action, this.value);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ============ 服务端 → 客户端：全量 ============

    public record SyncAnimationsPayload(ResourceLocation dimension, CompoundTag data,
                                        CompoundTag states) implements CustomPacketPayload {

        public static final Type<SyncAnimationsPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "anim_sync"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SyncAnimationsPayload> CODEC =
                StreamCodec.composite(
                        ResourceLocation.STREAM_CODEC, SyncAnimationsPayload::dimension,
                        ByteBufCodecs.COMPOUND_TAG, SyncAnimationsPayload::data,
                        ByteBufCodecs.COMPOUND_TAG, SyncAnimationsPayload::states,
                        SyncAnimationsPayload::new);

        private void handle(final PacketContext context) {
            AnimationClientState.accept(this.dimension, this.data, this.states);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ============ 服务端 → 客户端：运行期 t ============

    public record AnimStatePayload(UUID instanceId, UUID id, double t, int output, boolean running,
                                   double rx, double ry, double rz,
                                   double tx, double ty, double tz)
            implements CustomPacketPayload {

        public static final Type<AnimStatePayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "anim_state"));

        // StreamCodec.composite 最多 6 个字段；这里 11 个，手写。
        public static final StreamCodec<RegistryFriendlyByteBuf, AnimStatePayload> CODEC =
                StreamCodec.of(
                        (buf, p) -> {
                            UUIDUtil.STREAM_CODEC.encode(buf, p.instanceId);
                            UUIDUtil.STREAM_CODEC.encode(buf, p.id);
                            buf.writeDouble(p.t);
                            buf.writeVarInt(p.output);
                            buf.writeBoolean(p.running);
                            buf.writeDouble(p.rx);
                            buf.writeDouble(p.ry);
                            buf.writeDouble(p.rz);
                            buf.writeDouble(p.tx);
                            buf.writeDouble(p.ty);
                            buf.writeDouble(p.tz);
                        },
                        buf -> new AnimStatePayload(
                                UUIDUtil.STREAM_CODEC.decode(buf),
                                UUIDUtil.STREAM_CODEC.decode(buf),
                                buf.readDouble(), buf.readVarInt(), buf.readBoolean(),
                                buf.readDouble(), buf.readDouble(), buf.readDouble(),
                                buf.readDouble(), buf.readDouble(), buf.readDouble()));

        private void handle(final PacketContext context) {
            AnimationClientState.setState(this.instanceId, this.id, this.t, this.output,
                    this.running, new AnimationPose(this.rx, this.ry, this.rz,
                            this.tx, this.ty, this.tz));
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ============ 客户端发送 ============

    public static void sendCreate(final Animation animation) {
        VeilPacketManager.server().sendPacket(new AnimCommandPayload(
                AnimationData.writeAnimation(animation), CMD_CREATE, animation.id()));
    }

    public static void sendUpdate(final Animation animation) {
        VeilPacketManager.server().sendPacket(new AnimCommandPayload(
                AnimationData.writeAnimation(animation), CMD_UPDATE, animation.id()));
    }

    public static void sendDelete(final UUID id) {
        VeilPacketManager.server().sendPacket(new AnimCommandPayload(
                new CompoundTag(), CMD_DELETE, id));
    }

    public static void sendMove(final UUID id, final boolean up) {
        VeilPacketManager.server().sendPacket(new AnimCommandPayload(
                new CompoundTag(), up ? CMD_UP : CMD_DOWN, id));
    }

    public static void sendAction(final UUID instanceId, final UUID id,
                                  final int action, final double value) {
        VeilPacketManager.server().sendPacket(new AnimActionPayload(instanceId, id, action, value));
    }

    // ============ 服务端广播 ============

    public static void broadcast(final ServerLevel level) {
        final var server = level.getServer();
        if (server == null) {
            final SyncAnimationsPayload payload = snapshot(level);
            for (final ServerPlayer player : level.players()) {
                VeilPacketManager.player(player).sendPacket(payload);
            }
            return;
        }
        for (final ServerLevel target : server.getAllLevels()) {
            // 定义是全局的；运行期状态按目标维度自己的实例表生成。
            final SyncAnimationsPayload payload = snapshot(target);
            for (final ServerPlayer player : target.players()) {
                VeilPacketManager.player(player).sendPacket(payload);
            }
        }
    }

    public static void sendAllTo(final ServerPlayer player) {
        if (player.level() instanceof final ServerLevel level) {
            VeilPacketManager.player(player).sendPacket(snapshot(level));
        }
    }

    public static void sendCurrentTo(final ServerPlayer player) {
        if (player.level() instanceof final ServerLevel level) {
            VeilPacketManager.player(player).sendPacket(snapshot(level));
        }
    }

    /** 运行期状态：只发给同维度玩家（按实例区分）。 */
    public static void broadcastState(final ServerLevel level,
                                      final com.ovo.sablestopnow.part.PartInstance instance,
                                      final Animation animation,
                                      final AnimationRuntime runtime) {
        final AnimationPose pose = runtime.pose();
        final AnimStatePayload payload = new AnimStatePayload(
                instance.id(), animation.id(), runtime.t(), runtime.output(), runtime.running(),
                pose.rx(), pose.ry(), pose.rz(), pose.tx(), pose.ty(), pose.tz());
        for (final ServerPlayer player : level.players()) {
            VeilPacketManager.player(player).sendPacket(payload);
        }
    }

    private static SyncAnimationsPayload snapshot(final ServerLevel level) {
        return new SyncAnimationsPayload(level.dimension().location(),
                snapshotData(level), snapshotStates(level));
    }

    private static CompoundTag snapshotData(final ServerLevel level) {
        return AnimationData.get(level).save(new CompoundTag(), level.registryAccess());
    }

    private static CompoundTag snapshotStates(final ServerLevel level) {
        final AnimationData data = AnimationData.get(level);
        final var instanceData = com.ovo.sablestopnow.part.PartInstanceData.get(level);
        final CompoundTag states = new CompoundTag();
        final ListTag list = new ListTag();
        for (final com.ovo.sablestopnow.part.PartInstance instance : instanceData.all().values()) {
            for (final Animation animation : data.ofPart(instance.partId())) {
                final AnimationRuntime runtime =
                        AnimationService.runtime(level, instance.id(), animation.id());
                final CompoundTag e = new CompoundTag();
                e.put("instance", NbtUtils.createUUID(instance.id()));
                e.put("id", NbtUtils.createUUID(animation.id()));
                e.putDouble("t", runtime == null
                        ? instanceData.animationState(instance.id(), animation.id(),
                                animation.savedT()) : runtime.t());
                final AnimationPose pose = runtime == null ? AnimationPose.ZERO : runtime.pose();
                e.putDouble("rx", pose.rx());
                e.putDouble("ry", pose.ry());
                e.putDouble("rz", pose.rz());
                e.putDouble("tx", pose.tx());
                e.putDouble("ty", pose.ty());
                e.putDouble("tz", pose.tz());
                list.add(e);
            }
        }
        states.put("states", list);
        return states;
    }
}
