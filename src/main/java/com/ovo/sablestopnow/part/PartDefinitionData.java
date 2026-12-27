package com.ovo.sablestopnow.part;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 全局零件库（定义元数据 + 收藏夹），整个存档共享，落在 Overworld DataStorage。
 *
 * <p>定义内容（草图/特征/动画/拓扑）由同样全局的
 * {@code SketchData/SolidData/AnimationData/TopoData} 以 {@code owner = partId} 持有。
 */
public class PartDefinitionData extends SavedData {

    public static final String ID = "sablestopnow_part_definitions";

    private final Map<UUID, PartDefinition> definitions = new LinkedHashMap<>();

    public PartDefinitionData() {
    }

    public static PartDefinitionData get(final ServerLevel level) {
        return PartStorage.global(level,
                new SavedData.Factory<>(PartDefinitionData::new, PartDefinitionData::load, null), ID);
    }

    public Map<UUID, PartDefinition> all() {
        return this.definitions;
    }

    @Nullable
    public PartDefinition byId(final UUID id) {
        return id == null ? null : this.definitions.get(id);
    }

    public void put(final PartDefinition definition) {
        if (definition == null) {
            return;
        }
        this.definitions.put(definition.id(), definition);
        this.setDirty(true);
    }

    public boolean remove(final UUID id) {
        final boolean removed = this.definitions.remove(id) != null;
        if (removed) {
            this.setDirty(true);
        }
        return removed;
    }

    /** 不存在时才创建；返回已有或新建的定义。 */
    public PartDefinition computeIfAbsent(final UUID id, final String name) {
        final PartDefinition existing = this.definitions.get(id);
        if (existing != null) {
            return existing;
        }
        final PartDefinition created = PartDefinition.create(id, name);
        this.definitions.put(id, created);
        this.setDirty(true);
        return created;
    }

    /** 合并旧定义：同 id 已存在时保留先到者并返回 false。 */
    public boolean putIfAbsent(final PartDefinition definition) {
        if (definition == null || this.definitions.containsKey(definition.id())) {
            return false;
        }
        this.definitions.put(definition.id(), definition);
        this.setDirty(true);
        return true;
    }

    /** 名称是否已被其他定义占用。 */
    public boolean nameUsed(final String name, @Nullable final UUID exceptId) {
        for (final PartDefinition definition : this.definitions.values()) {
            if (!definition.id().equals(exceptId) && definition.name().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** 未被占用则用 requested；重名时顺延 {@code <name>-副本}、{@code -副本2}…。 */
    public String uniqueName(@Nullable final String requested, @Nullable final UUID exceptId) {
        String base = requested == null ? "" : requested.trim();
        if (base.isEmpty()) {
            base = "Part";
        }
        if (!nameUsed(base, exceptId)) {
            return base;
        }
        int suffix = 2;
        while (nameUsed(base + "-副本" + (suffix == 2 ? "" : suffix), exceptId)) {
            suffix++;
        }
        return base + "-副本" + (suffix == 2 ? "" : suffix);
    }

    /** 副本名称：{@code <sourceName>-副本}，重名继续顺延编号。 */
    public String copyName(final String sourceName) {
        final String base = sourceName == null || sourceName.isBlank()
                ? "Part" : sourceName.trim();
        String candidate = base + "-副本";
        if (!nameUsed(candidate, null)) {
            return candidate;
        }
        for (int i = 2; i < 10000; i++) {
            candidate = base + "-副本" + i;
            if (!nameUsed(candidate, null)) {
                return candidate;
            }
        }
        return base + "-副本-" + UUID.randomUUID().toString().substring(0, 4);
    }

    // ============ NBT ============

    @Override
    public CompoundTag save(final CompoundTag tag, final HolderLookup.Provider registries) {
        final ListTag list = new ListTag();
        for (final PartDefinition definition : this.definitions.values()) {
            final CompoundTag entry = new CompoundTag();
            entry.put("id", NbtUtils.createUUID(definition.id()));
            entry.putString("name", definition.name());
            final ListTag favorites = new ListTag();
            for (final PartFavorite favorite : definition.favorites()) {
                favorites.add(favorite.save());
            }
            entry.put("favorites", favorites);
            list.add(entry);
        }
        tag.put("definitions", list);
        return tag;
    }

    public static PartDefinitionData load(final CompoundTag tag, final HolderLookup.Provider registries) {
        final PartDefinitionData data = new PartDefinitionData();
        if (tag == null) {
            return data;
        }
        final ListTag list = tag.getList("definitions", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            try {
                final CompoundTag entry = list.getCompound(i);
                final UUID id = NbtUtils.loadUUID(entry.get("id"));
                if (id == null) {
                    continue;
                }
                final List<PartFavorite> favorites = new ArrayList<>();
                final ListTag favList = entry.getList("favorites", Tag.TAG_COMPOUND);
                for (int k = 0; k < favList.size(); k++) {
                    final PartFavorite favorite = PartFavorite.load(favList.getCompound(k));
                    if (favorite != null) {
                        favorites.add(favorite);
                    }
                }
                data.definitions.put(id,
                        new PartDefinition(id, entry.getString("name"), favorites));
            } catch (final RuntimeException ignored) {
                // 单条坏记录跳过
            }
        }
        return data;
    }
}
