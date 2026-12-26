package com.ovo.sablestopnow.part;

import com.ovo.sablestopnow.server.AssemblyMateData;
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
 * 客户端镜像：按维度的新装配配合表。
 *
 * <p>服务端每次修改后整表同步；不做本地乐观写入（应用后由服务端广播权威结果）。
 */
public final class AssemblyMateClientState {

    private static final Map<ResourceLocation, AssemblyMateData> BY_DIMENSION = new HashMap<>();
    private static String lastFeedbackKey = "";
    private static boolean lastFeedbackError;
    private static String lastFeedbackDetail = "";
    private static long feedbackSeq;

    private AssemblyMateClientState() {
    }

    public static void accept(final ResourceLocation dimension, final CompoundTag data) {
        if (dimension == null) {
            return;
        }
        BY_DIMENSION.put(dimension, AssemblyMateData.load(data, null));
    }

    public static void clear() {
        BY_DIMENSION.clear();
        lastFeedbackKey = "";
        lastFeedbackError = false;
        lastFeedbackDetail = "";
    }

    public static List<AssemblyMate> all(final ResourceLocation dimension) {
        final AssemblyMateData data = BY_DIMENSION.get(dimension);
        return data == null ? List.of() : new ArrayList<>(data.all().values());
    }

    public static List<AssemblyMate> ofBody(final ResourceLocation dimension, final UUID bodyId) {
        final AssemblyMateData data = BY_DIMENSION.get(dimension);
        return data == null ? List.of() : data.ofBody(bodyId);
    }

    public static List<AssemblyMate> ofInstance(final ResourceLocation dimension,
                                                final UUID instanceId) {
        final List<AssemblyMate> out = new ArrayList<>();
        if (instanceId == null) {
            return out;
        }
        for (final AssemblyMate mate : all(dimension)) {
            if (mate.referencesInstance(instanceId)) {
                out.add(mate);
            }
        }
        return out;
    }

    @Nullable
    public static AssemblyMate byId(final ResourceLocation dimension, final UUID id) {
        final AssemblyMateData data = BY_DIMENSION.get(dimension);
        return data == null ? null : data.byId(id);
    }

    /** 任何配合变化都会改变该签名，供左栏/树刷新指纹使用。 */
    public static String signature() {
        final StringBuilder sb = new StringBuilder();
        for (final Map.Entry<ResourceLocation, AssemblyMateData> entry : BY_DIMENSION.entrySet()) {
            sb.append(entry.getKey()).append('[');
            for (final AssemblyMate mate : entry.getValue().all().values()) {
                sb.append(mate.id()).append(':').append(mate.number()).append(':')
                        .append(mate.kind().id()).append(':')
                        .append(mate.value()).append(':').append(mate.flip()).append(':')
                        .append(mate.enabled()).append(':').append(mate.valid()).append(':')
                        .append(mate.a().geom().fingerprint()).append(':')
                        .append(mate.b().geom().fingerprint()).append(';');
            }
            sb.append(']');
        }
        return sb.toString();
    }

    public static void setFeedback(final String key, final boolean error, final String detail) {
        lastFeedbackKey = key == null ? "" : key;
        lastFeedbackError = error;
        lastFeedbackDetail = detail == null ? "" : detail;
        feedbackSeq++;
    }

    public static String feedbackKey() {
        return lastFeedbackKey;
    }

    public static boolean feedbackError() {
        return lastFeedbackError;
    }

    public static String feedbackDetail() {
        return lastFeedbackDetail;
    }

    public static long feedbackSeq() {
        return feedbackSeq;
    }
}
