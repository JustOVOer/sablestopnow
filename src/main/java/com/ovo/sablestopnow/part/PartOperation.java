package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 零件级克隆/阵列/镜像操作。
 *
 * <p>P1 只建立持久化结构；真正的参数编辑与驱动求值在 P4 接入。
 * {@code params} 保留为原始 NBT，避免现在就把 P4 的参数格式锁死。
 */
public record PartOperation(
        UUID id,
        UUID bodyId,
        Kind kind,
        List<UUID> sourceInstanceIds,
        List<UUID> resultInstanceIds,
        CompoundTag params) {

    public enum Kind {
        CLONE,
        PATTERN,
        MIRROR
    }

    public PartOperation {
        Objects.requireNonNull(id, "operation id");
        Objects.requireNonNull(bodyId, "operation body");
        Objects.requireNonNull(kind, "operation kind");
        sourceInstanceIds = sourceInstanceIds == null ? List.of() : List.copyOf(sourceInstanceIds);
        resultInstanceIds = resultInstanceIds == null ? List.of() : List.copyOf(resultInstanceIds);
        params = params == null ? new CompoundTag() : params.copy();
    }

    public CompoundTag paramsCopy() {
        return params.copy();
    }

    public CompoundTag save() {
        final CompoundTag tag = new CompoundTag();
        tag.put("id", NbtUtils.createUUID(id));
        tag.put("body", NbtUtils.createUUID(bodyId));
        tag.putString("kind", kind.name());
        tag.put("sources", saveUuids(sourceInstanceIds));
        tag.put("results", saveUuids(resultInstanceIds));
        tag.put("params", params.copy());
        return tag;
    }

    public static PartOperation load(final CompoundTag tag) {
        if (tag == null || !tag.contains("id") || !tag.contains("body")) {
            return null;
        }
        try {
            final UUID id = NbtUtils.loadUUID(tag.get("id"));
            final UUID bodyId = NbtUtils.loadUUID(tag.get("body"));
            if (id == null || bodyId == null) {
                return null;
            }
            final Kind kind = Kind.valueOf(tag.getString("kind"));
            return new PartOperation(id, bodyId, kind,
                    loadUuids(tag, "sources"), loadUuids(tag, "results"),
                    tag.getCompound("params"));
        } catch (final RuntimeException ignored) {
            return null;
        }
    }

    private static ListTag saveUuids(final List<UUID> ids) {
        final ListTag list = new ListTag();
        for (final UUID id : ids) {
            if (id != null) {
                list.add(NbtUtils.createUUID(id));
            }
        }
        return list;
    }

    private static List<UUID> loadUuids(final CompoundTag tag, final String key) {
        final List<UUID> out = new ArrayList<>();
        final ListTag list = tag.getList(key, Tag.TAG_INT_ARRAY);
        for (int i = 0; i < list.size(); i++) {
            try {
                final UUID id = NbtUtils.loadUUID(list.get(i));
                if (id != null) {
                    out.add(id);
                }
            } catch (final RuntimeException ignored) {
                // 坏 uuid 跳过
            }
        }
        return out;
    }
}
