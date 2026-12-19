package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** 定义级特征收藏夹（只含特征 id，随零件定义导出/复制）。 */
public record PartFavorite(UUID id, String name, List<UUID> featureIds) {

    public PartFavorite {
        Objects.requireNonNull(id, "favorite id");
        name = name == null || name.isBlank() ? "Favorite" : name.trim();
        final List<UUID> cleaned = new ArrayList<>();
        if (featureIds != null) {
            for (final UUID featureId : featureIds) {
                if (featureId != null && !cleaned.contains(featureId)) {
                    cleaned.add(featureId);
                }
            }
        }
        featureIds = List.copyOf(cleaned);
    }

    public PartFavorite withName(final String next) {
        return new PartFavorite(id, next, featureIds);
    }

    public PartFavorite withFeatureIds(final List<UUID> next) {
        return new PartFavorite(id, name, next);
    }

    public CompoundTag save() {
        final CompoundTag tag = new CompoundTag();
        tag.put("id", NbtUtils.createUUID(id));
        tag.putString("name", name);
        final ListTag features = new ListTag();
        for (final UUID featureId : featureIds) {
            features.add(NbtUtils.createUUID(featureId));
        }
        tag.put("features", features);
        return tag;
    }

    public static PartFavorite load(final CompoundTag tag) {
        if (tag == null || !tag.contains("id")) {
            return null;
        }
        final UUID id = NbtUtils.loadUUID(tag.get("id"));
        if (id == null) {
            return null;
        }
        final List<UUID> features = new ArrayList<>();
        final ListTag list = tag.getList("features", Tag.TAG_INT_ARRAY);
        for (int i = 0; i < list.size(); i++) {
            try {
                final UUID featureId = NbtUtils.loadUUID(list.get(i));
                if (featureId != null) {
                    features.add(featureId);
                }
            } catch (final RuntimeException ignored) {
                // 坏 uuid 跳过
            }
        }
        return new PartFavorite(id, tag.getString("name"), features);
    }
}
