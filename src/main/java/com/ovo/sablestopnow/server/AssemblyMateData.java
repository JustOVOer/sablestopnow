package com.ovo.sablestopnow.server;

import com.ovo.sablestopnow.part.AssemblyMate;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 每维度装配配合存储（§3.4 / §6.2）。
 *
 * <p>使用全新文件 id {@code sablestopnow_assembly_mates}；旧 {@code sablestopnow_mates}
 * 不读取、不迁移、不删除（磁盘备份保留）。
 */
public class AssemblyMateData extends SavedData {

    public static final String ID = "sablestopnow_assembly_mates";

    private final Map<UUID, AssemblyMate> mates = new LinkedHashMap<>();

    public AssemblyMateData() {
    }

    public static AssemblyMateData get(final ServerLevel level) {
        return level.getChunkSource().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(AssemblyMateData::new, AssemblyMateData::load, null), ID);
    }

    public Map<UUID, AssemblyMate> all() {
        return this.mates;
    }

    @Nullable
    public AssemblyMate byId(final UUID id) {
        return id == null ? null : this.mates.get(id);
    }

    public List<AssemblyMate> ofBody(final UUID bodyId) {
        final List<AssemblyMate> out = new ArrayList<>();
        if (bodyId == null) {
            return out;
        }
        for (final AssemblyMate mate : this.mates.values()) {
            if (mate.bodyId().equals(bodyId)) {
                out.add(mate);
            }
        }
        return out;
    }

    /** 该装配体下一个稳定配合编号（不从已删除的编号回填）。 */
    public int nextNumber(final UUID bodyId) {
        int max = 0;
        for (final AssemblyMate mate : ofBody(bodyId)) {
            max = Math.max(max, mate.number());
        }
        return max + 1;
    }

    /** 旧存档没有编号时按插入顺序补 1..n；已有编号保持不变。 */
    private void normalizeNumbers() {
        final Map<UUID, Integer> next = new LinkedHashMap<>();
        for (final AssemblyMate mate : this.mates.values()) {
            if (mate.number() > 0) {
                next.merge(mate.bodyId(), mate.number() + 1, Math::max);
            }
        }
        boolean changed = false;
        for (final AssemblyMate mate : new ArrayList<>(this.mates.values())) {
            if (mate.number() > 0) {
                continue;
            }
            final int assigned = next.getOrDefault(mate.bodyId(), 1);
            this.mates.put(mate.id(), mate.withNumber(assigned));
            next.put(mate.bodyId(), assigned + 1);
            changed = true;
        }
        if (changed) {
            this.setDirty(true);
        }
    }

    public void put(final AssemblyMate mate) {
        if (mate == null) {
            return;
        }
        this.mates.put(mate.id(), mate);
        this.setDirty(true);
    }

    public boolean remove(final UUID id) {
        final boolean removed = this.mates.remove(id) != null;
        if (removed) {
            this.setDirty(true);
        }
        return removed;
    }

    /** 删除实例时级联移除引用它的配合。 */
    public int removeForInstance(final UUID instanceId) {
        if (instanceId == null) {
            return 0;
        }
        final int before = this.mates.size();
        this.mates.values().removeIf(mate -> mate.referencesInstance(instanceId));
        final int removed = before - this.mates.size();
        if (removed > 0) {
            this.setDirty(true);
        }
        return removed;
    }

    /** 清理 body 下端点实例已不存在的配合。 */
    public int pruneDangling(final UUID bodyId, final Collection<UUID> aliveInstanceIds) {
        if (bodyId == null) {
            return 0;
        }
        final Set<UUID> alive = aliveInstanceIds == null ? Set.of()
                : new LinkedHashSet<>(aliveInstanceIds);
        final int before = this.mates.size();
        this.mates.values().removeIf(mate -> {
            if (!mate.bodyId().equals(bodyId)) {
                return false;
            }
            return referencesMissingInstance(mate, alive);
        });
        final int removed = before - this.mates.size();
        if (removed > 0) {
            this.setDirty(true);
        }
        return removed;
    }

    private static boolean referencesMissingInstance(final AssemblyMate mate,
                                                     final Set<UUID> alive) {
        if (mate.a().isPart() && !alive.contains(mate.a().part().instanceId())) {
            return true;
        }
        return mate.b().isPart() && !alive.contains(mate.b().part().instanceId());
    }

    public int removeForBody(final UUID bodyId) {
        if (bodyId == null) {
            return 0;
        }
        final int before = this.mates.size();
        this.mates.values().removeIf(mate -> mate.bodyId().equals(bodyId));
        final int removed = before - this.mates.size();
        if (removed > 0) {
            this.setDirty(true);
        }
        return removed;
    }

    public boolean replaceForBody(final UUID bodyId, final List<AssemblyMate> next) {
        if (bodyId == null || next == null) {
            return false;
        }
        final List<AssemblyMate> old = ofBody(bodyId);
        if (old.equals(next)) {
            return false;
        }
        int slot = 0;
        for (final AssemblyMate mate : next) {
            if (mate != null && mate.bodyId().equals(bodyId)) {
                this.mates.put(mate.id(), mate);
                slot++;
            }
        }
        final Set<UUID> keep = new LinkedHashSet<>();
        for (final AssemblyMate mate : next) {
            if (mate != null) {
                keep.add(mate.id());
            }
        }
        for (final AssemblyMate mate : old) {
            if (!keep.contains(mate.id())) {
                this.mates.remove(mate.id());
            }
        }
        this.setDirty(true);
        return true;
    }

    @Override
    public CompoundTag save(final CompoundTag tag, final HolderLookup.Provider registries) {
        final ListTag list = new ListTag();
        for (final AssemblyMate mate : this.mates.values()) {
            list.add(mate.save());
        }
        tag.put("mates", list);
        return tag;
    }

    public static AssemblyMateData load(final CompoundTag tag, final HolderLookup.Provider registries) {
        final AssemblyMateData data = new AssemblyMateData();
        if (tag == null) {
            return data;
        }
        final ListTag list = tag.getList("mates", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            final AssemblyMate mate = AssemblyMate.load(list.getCompound(i));
            if (mate != null) {
                data.mates.put(mate.id(), mate);
            }
        }
        data.normalizeNumbers();
        return data;
    }
}
