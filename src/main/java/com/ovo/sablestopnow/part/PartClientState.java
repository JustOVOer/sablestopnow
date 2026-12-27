package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 客户端投影：全局零件定义 + 当前维度（服务端按维度同步）的实例/操作。
 *
 * <p>P1 只建立数据镜像；P2 的渲染/拾取/P3 的 UI 统一从这里读取。
 */
public final class PartClientState {

    private static final Map<UUID, PartDefinition> DEFINITIONS = new LinkedHashMap<>();
    private static final Map<ResourceLocation, PartInstanceData> INSTANCES = new HashMap<>();
    private static final java.util.Set<ResourceLocation> KNOWN_DIMENSIONS = new java.util.HashSet<>();

    /** 服务端零件文件列表/最近一次文件操作结果（客户端 UI 用）。 */
    private static List<String> PART_FILES = List.of();
    private static String FILE_MESSAGE = "";
    private static String FILE_MESSAGE_ARG = "";
    private static boolean FILE_MESSAGE_ERROR;
    private static UUID LAST_IMPORTED_DEFINITION;
    private static long FILE_EPOCH;

    private PartClientState() {
    }

    public static void acceptDefinitions(final CompoundTag data) {
        final PartDefinitionData parsed = PartDefinitionData.load(data, null);
        DEFINITIONS.clear();
        DEFINITIONS.putAll(parsed.all());
    }

    public static void acceptInstances(final ResourceLocation dimension, final CompoundTag data) {
        if (dimension == null) {
            return;
        }
        final PartInstanceData parsed = PartInstanceData.load(data, null);
        INSTANCES.put(dimension, parsed);
        KNOWN_DIMENSIONS.add(dimension);
    }

    public static void clear() {
        DEFINITIONS.clear();
        INSTANCES.clear();
        KNOWN_DIMENSIONS.clear();
        PART_FILES = List.of();
        FILE_MESSAGE = "";
        FILE_MESSAGE_ARG = "";
        FILE_MESSAGE_ERROR = false;
        LAST_IMPORTED_DEFINITION = null;
        FILE_EPOCH = 0L;
    }

    /** 服务端文件列表响应：刷新文件列表并记录最近一次操作提示。 */
    public static void acceptPartFiles(final List<String> files, final String messageKey,
                                       final String arg, final boolean error,
                                       @Nullable final UUID importedDefinitionId) {
        PART_FILES = files == null ? List.of() : List.copyOf(files);
        FILE_MESSAGE = messageKey == null ? "" : messageKey;
        FILE_MESSAGE_ARG = arg == null ? "" : arg;
        FILE_MESSAGE_ERROR = error;
        if (importedDefinitionId != null) {
            LAST_IMPORTED_DEFINITION = importedDefinitionId;
        }
        FILE_EPOCH++;
    }

    public static List<String> partFiles() {
        return PART_FILES;
    }

    public static String fileMessage() {
        return FILE_MESSAGE;
    }

    public static String fileMessageArg() {
        return FILE_MESSAGE_ARG;
    }

    public static boolean fileMessageError() {
        return FILE_MESSAGE_ERROR;
    }

    @Nullable
    public static UUID lastImportedDefinition() {
        return LAST_IMPORTED_DEFINITION;
    }

    public static long fileEpoch() {
        return FILE_EPOCH;
    }

    /** 是否收到过该维度的实例表（用于区分“没有实例”和“还没同步”）。 */
    public static boolean hasInstances(final ResourceLocation dimension) {
        return dimension != null && KNOWN_DIMENSIONS.contains(dimension);
    }

    @Nullable
    public static PartInstanceData instanceData(final ResourceLocation dimension) {
        return dimension == null ? null : INSTANCES.get(dimension);
    }

    public static Map<UUID, PartDefinition> definitions() {
        return DEFINITIONS;
    }

    @Nullable
    public static PartDefinition definition(final UUID id) {
        return id == null ? null : DEFINITIONS.get(id);
    }

    public static List<PartInstance> instances(final ResourceLocation dimension) {
        final PartInstanceData data = INSTANCES.get(dimension);
        return data == null ? List.of() : new ArrayList<>(data.all().values());
    }

    public static List<PartInstance> instancesOfBody(final ResourceLocation dimension,
                                                     final UUID bodyId) {
        final List<PartInstance> out = new ArrayList<>();
        for (final PartInstance instance : instances(dimension)) {
            if (instance.bodyId().equals(bodyId)) {
                out.add(instance);
            }
        }
        return out;
    }

    @Nullable
    public static PartInstance instance(final ResourceLocation dimension, final UUID instanceId) {
        final PartInstanceData data = INSTANCES.get(dimension);
        return data == null ? null : data.byId(instanceId);
    }

    public static List<PartInstance> instancesOfPart(final ResourceLocation dimension,
                                                     final UUID partId) {
        final List<PartInstance> out = new ArrayList<>();
        for (final PartInstance instance : instances(dimension)) {
            if (instance.partId().equals(partId)) {
                out.add(instance);
            }
        }
        return out;
    }

    /** 一个实例引用（维度 + 实例）；用于零件库“引用实例/跨维度共享”展示。 */
    public record InstanceRef(ResourceLocation dimension, PartInstance instance) {
    }

    /** 已同步到的所有维度里的实例引用（用于查看定义被谁引用）。 */
    public static List<InstanceRef> instanceRefsOfPart(final UUID partId) {
        final List<InstanceRef> out = new ArrayList<>();
        if (partId == null) {
            return out;
        }
        for (final Map.Entry<ResourceLocation, PartInstanceData> entry : INSTANCES.entrySet()) {
            for (final PartInstance instance : entry.getValue().all().values()) {
                if (instance.partId().equals(partId)) {
                    out.add(new InstanceRef(entry.getKey(), instance));
                }
            }
        }
        return out;
    }

    /** 某定义在当前已同步各维度里的引用总数（不依赖当前维度）。 */
    public static int referenceCount(final UUID partId) {
        return instanceRefsOfPart(partId).size();
    }

    /** 只读快照：已同步实例表的维度。 */
    public static List<ResourceLocation> knownDimensions() {
        return new ArrayList<>(KNOWN_DIMENSIONS);
    }
}
