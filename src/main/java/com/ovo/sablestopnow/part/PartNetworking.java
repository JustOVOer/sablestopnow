package com.ovo.sablestopnow.part;

import com.ovo.sablestopnow.SablestopNow;
import foundry.veil.api.network.VeilPacketManager;
import foundry.veil.api.network.handler.PacketContext;
import com.ovo.sablestopnow.server.PartAssemblyService;
import com.ovo.sablestopnow.server.PartLibraryService;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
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

import java.util.ArrayList;
import java.util.List;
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
        MANAGER.registerServerbound(PartInstanceActionPayload.TYPE, PartInstanceActionPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerServerbound(PartFileActionPayload.TYPE, PartFileActionPayload.CODEC,
                (payload, context) -> payload.handle(context));
        MANAGER.registerClientbound(PartFileListPayload.TYPE, PartFileListPayload.CODEC,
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
                        if (PartAssemblyService.place(level, defId, bodyId, this.name,
                                InstanceTransform.IDENTITY, player) == null) {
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

    /**
     * 客户端 → 服务端：P4 装配相关操作（放置、实例属性/变换、零件级操作、收藏夹）。
     *
     * <p>复杂的 UUID 列表/参数/变换统一放在 {@code data}（NBT）里，避免包体字段继续膨胀。
     */
    public record PartInstanceActionPayload(String action, UUID targetId, UUID secondaryId,
                                            String name, CompoundTag data)
            implements CustomPacketPayload {
        public static final Type<PartInstanceActionPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID,
                        "part_instance_action"));

        public static final StreamCodec<RegistryFriendlyByteBuf, PartInstanceActionPayload> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.stringUtf8(48), PartInstanceActionPayload::action,
                        UUIDUtil.STREAM_CODEC, PartInstanceActionPayload::targetId,
                        UUIDUtil.STREAM_CODEC, PartInstanceActionPayload::secondaryId,
                        ByteBufCodecs.stringUtf8(128), PartInstanceActionPayload::name,
                        ByteBufCodecs.COMPOUND_TAG, PartInstanceActionPayload::data,
                        PartInstanceActionPayload::new);

        private void handle(final PacketContext context) {
            if (!(context.player() instanceof final ServerPlayer player)
                    || !(context.level() instanceof final ServerLevel level)) {
                return;
            }
            final UUID target = ZERO.equals(this.targetId) ? null : this.targetId;
            final UUID secondary = ZERO.equals(this.secondaryId) ? null : this.secondaryId;
            final CompoundTag data = this.data == null ? new CompoundTag() : this.data;
            switch (this.action) {
                case "place" -> {
                    final InstanceTransform transform = data.contains("transform")
                            ? InstanceTransform.load(data.getCompound("transform"))
                            : InstanceTransform.IDENTITY;
                    if (PartAssemblyService.place(level, target, secondary, this.name,
                            transform, player) == null) {
                        player.displayClientMessage(net.minecraft.network.chat.Component
                                .translatable("part.placement.failed"), false);
                    }
                }
                case "set_props" -> PartAssemblyService.setProperties(level, target, data);
                case "set_transform" -> {
                    if (data.contains("transform")) {
                        PartAssemblyService.setTransform(level, target,
                                InstanceTransform.load(data.getCompound("transform")));
                    }
                }
                case "isolate_instance" -> PartAssemblyService.isolateInstance(level, target);
                case "delete_instance" -> PartAssemblyService.deleteInstance(level, target);
                case "make_independent" -> PartAssemblyService.makeIndependent(level, target);
                case "copy_instance_definition" -> PartAssemblyService.copyAsIndependentDefinition(
                        level, target, secondary);
                case "create_operation" -> {
                    final String kind = data.getString("kind");
                    final List<UUID> sources = readUuidList(data, "sources");
                    PartAssemblyService.createOperation(level, target, secondary, kind, sources,
                            data.contains("params") ? data.getCompound("params") : data);
                }
                case "update_operation" -> PartAssemblyService.updateOperation(level, target, data);
                case "delete_operation" -> PartAssemblyService.deleteOperation(level, target);
                case "favorite_create" -> PartAssemblyService.createFavorite(level, target,
                        secondary, this.name, readUuidList(data, "features"));
                case "favorite_rename" -> PartAssemblyService.renameFavorite(level, target,
                        secondary, this.name);
                case "favorite_delete" -> PartAssemblyService.deleteFavorite(level, target, secondary);
                case "favorite_set_features" -> PartAssemblyService.setFavoriteFeatures(level, target,
                        secondary, readUuidList(data, "features"));
                default -> {
                }
            }
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * 客户端 → 服务端：零件定义文件列表 / 导出 / 导入（P6）。
     *
     * <p>action = {@code list} / {@code export}（definitionId）/ {@code import}（name=文件名）。
     */
    public record PartFileActionPayload(String action, String name, UUID definitionId)
            implements CustomPacketPayload {
        public static final Type<PartFileActionPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID,
                        "part_file_action"));

        public static final StreamCodec<RegistryFriendlyByteBuf, PartFileActionPayload> CODEC =
                StreamCodec.composite(
                        ByteBufCodecs.stringUtf8(24), PartFileActionPayload::action,
                        ByteBufCodecs.stringUtf8(160), PartFileActionPayload::name,
                        UUIDUtil.STREAM_CODEC, PartFileActionPayload::definitionId,
                        PartFileActionPayload::new);

        private void handle(final PacketContext context) {
            if (!(context.player() instanceof final ServerPlayer player)
                    || !(context.level() instanceof final ServerLevel level)) {
                return;
            }
            final UUID defId = ZERO.equals(this.definitionId) ? null : this.definitionId;
            switch (this.action == null ? "" : this.action) {
                case "list" -> sendFileList(player, com.ovo.sablestopnow.server.PartFileService
                        .listFiles(level), "", "", false, null);
                case "export" -> {
                    final com.ovo.sablestopnow.server.PartFileService.FileResult result =
                            com.ovo.sablestopnow.server.PartFileService.exportDefinition(level, defId);
                    player.displayClientMessage(fileMessage(result.messageKey(), result.arg()),
                            !result.success());
                    sendFileList(player, com.ovo.sablestopnow.server.PartFileService.listFiles(level),
                            result.messageKey(), result.arg(), !result.success(), result.definitionId());
                }
                case "import" -> {
                    final com.ovo.sablestopnow.server.PartFileService.FileResult result =
                            com.ovo.sablestopnow.server.PartFileService.importFile(level, this.name);
                    player.displayClientMessage(fileMessage(result.messageKey(), result.arg()),
                            !result.success());
                    sendFileList(player, com.ovo.sablestopnow.server.PartFileService.listFiles(level),
                            result.messageKey(), result.arg(), !result.success(), result.definitionId());
                }
                default -> {
                }
            }
        }

        private static net.minecraft.network.chat.Component fileMessage(final String key,
                                                                       final String arg) {
            if (key == null || key.isEmpty()) {
                return net.minecraft.network.chat.Component.empty();
            }
            return arg == null || arg.isEmpty()
                    ? net.minecraft.network.chat.Component.translatable(key)
                    : net.minecraft.network.chat.Component.translatable(key, arg);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** 服务端 → 请求玩家：零件文件列表 + 最近一次导出/导入结果。 */
    public record PartFileListPayload(CompoundTag data) implements CustomPacketPayload {
        public static final Type<PartFileListPayload> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID,
                        "part_file_list"));

        public static final StreamCodec<RegistryFriendlyByteBuf, PartFileListPayload> CODEC =
                StreamCodec.composite(ByteBufCodecs.COMPOUND_TAG, PartFileListPayload::data,
                        PartFileListPayload::new);

        private void handle(final PacketContext context) {
            final List<String> files = new ArrayList<>();
            final ListTag list = this.data.getList("files", Tag.TAG_STRING);
            for (int i = 0; i < list.size(); i++) {
                files.add(list.getString(i));
            }
            final UUID defId = this.data.hasUUID("definition")
                    ? this.data.getUUID("definition") : null;
            PartClientState.acceptPartFiles(files,
                    this.data.getString("message"), this.data.getString("arg"),
                    this.data.getBoolean("error"), defId);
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

    public static void sendInstanceAction(final String action, @Nullable final UUID targetId,
                                          @Nullable final UUID secondaryId, final String name,
                                          @Nullable final CompoundTag data) {
        VeilPacketManager.server().sendPacket(new PartInstanceActionPayload(
                action == null ? "" : action,
                targetId == null ? ZERO : targetId,
                secondaryId == null ? ZERO : secondaryId,
                name == null ? "" : name,
                data == null ? new CompoundTag() : data));
    }

    /** 客户端请求服务端当前零件文件列表。 */
    public static void requestPartFiles() {
        VeilPacketManager.server().sendPacket(new PartFileActionPayload("list", "", ZERO));
    }

    /** 客户端请求导出定义到服务端零件目录。 */
    public static void exportDefinition(@Nullable final UUID definitionId) {
        VeilPacketManager.server().sendPacket(new PartFileActionPayload("export", "",
                definitionId == null ? ZERO : definitionId));
    }

    /** 客户端请求从服务端零件目录导入指定文件。 */
    public static void importPartFile(@Nullable final String fileName) {
        VeilPacketManager.server().sendPacket(new PartFileActionPayload("import",
                fileName == null ? "" : fileName, ZERO));
    }

    /** 服务端向指定玩家发送零件文件列表与结果提示。 */
    public static void sendFileList(final ServerPlayer player, final List<String> files,
                                    @Nullable final String messageKey, @Nullable final String arg,
                                    final boolean error, @Nullable final UUID definitionId) {
        if (player == null) {
            return;
        }
        final CompoundTag data = new CompoundTag();
        final ListTag list = new ListTag();
        if (files != null) {
            for (final String file : files) {
                if (file != null) {
                    list.add(net.minecraft.nbt.StringTag.valueOf(file));
                }
            }
        }
        data.put("files", list);
        data.putString("message", messageKey == null ? "" : messageKey);
        data.putString("arg", arg == null ? "" : arg);
        data.putBoolean("error", error);
        if (definitionId != null) {
            data.putUUID("definition", definitionId);
        }
        VeilPacketManager.player(player).sendPacket(new PartFileListPayload(data));
    }

    public static ListTag uuidList(final List<UUID> ids) {
        final ListTag list = new ListTag();
        if (ids != null) {
            for (final UUID id : ids) {
                if (id != null) {
                    list.add(NbtUtils.createUUID(id));
                }
            }
        }
        return list;
    }

    private static List<UUID> readUuidList(final CompoundTag data, final String key) {
        final List<UUID> out = new ArrayList<>();
        if (data == null) {
            return out;
        }
        final ListTag list = data.getList(key, Tag.TAG_INT_ARRAY);
        for (int i = 0; i < list.size(); i++) {
            try {
                final UUID id = NbtUtils.loadUUID(list.get(i));
                if (id != null && !out.contains(id)) {
                    out.add(id);
                }
            } catch (final RuntimeException ignored) {
                // 坏 uuid 跳过
            }
        }
        return out;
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
