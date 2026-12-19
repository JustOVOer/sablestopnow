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
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 每维度的零件实例表：实例、零件级操作、逐实例动画持久状态。
 *
 * <p>删除 body 时只清本表里的实例/操作/状态，**绝不**删全局零件定义与几何。
 */
public class PartInstanceData extends SavedData {

    public static final String ID = "sablestopnow_part_instances";

    private final Map<UUID, PartInstance> instances = new LinkedHashMap<>();
    private final Map<UUID, PartOperation> operations = new LinkedHashMap<>();
    /** bodyId -> 下一个可用实例编号（删除后不复用）。 */
    private final Map<UUID, Integer> nextInstanceNo = new LinkedHashMap<>();
    /** instanceId -> (animationId -> savedT)。 */
    private final Map<UUID, Map<UUID, Double>> animationStates = new LinkedHashMap<>();
    private boolean legacyMigrated;

    public PartInstanceData() {
    }

    public static PartInstanceData get(final ServerLevel level) {
        return level.getChunkSource().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(PartInstanceData::new, PartInstanceData::load, null), ID);
    }

    public Map<UUID, PartInstance> all() {
        return this.instances;
    }

    public Map<UUID, PartOperation> operations() {
        return this.operations;
    }

    @Nullable
    public PartInstance byId(final UUID id) {
        return id == null ? null : this.instances.get(id);
    }

    public List<PartInstance> instancesOfBody(final UUID bodyId) {
        final List<PartInstance> out = new ArrayList<>();
        for (final PartInstance instance : this.instances.values()) {
            if (instance.bodyId().equals(bodyId)) {
                out.add(instance);
            }
        }
        out.sort(java.util.Comparator.comparingInt(PartInstance::order)
                .thenComparingInt(PartInstance::instanceNo));
        return out;
    }

    public List<PartInstance> instancesOfPart(final UUID partId) {
        final List<PartInstance> out = new ArrayList<>();
        for (final PartInstance instance : this.instances.values()) {
            if (instance.partId().equals(partId)) {
                out.add(instance);
            }
        }
        return out;
    }

    public List<PartOperation> operationsOfBody(final UUID bodyId) {
        final List<PartOperation> out = new ArrayList<>();
        for (final PartOperation operation : this.operations.values()) {
            if (operation.bodyId().equals(bodyId)) {
                out.add(operation);
            }
        }
        return out;
    }

    public int nextInstanceNo(final UUID bodyId) {
        return this.nextInstanceNo.getOrDefault(bodyId, 1);
    }

    public int nextOrder(final UUID bodyId) {
        int max = 0;
        for (final PartInstance instance : this.instances.values()) {
            if (instance.bodyId().equals(bodyId)) {
                max = Math.max(max, instance.order());
            }
        }
        return max + 1;
    }

    public PartInstance put(final PartInstance instance) {
        if (instance == null) {
            return null;
        }
        this.instances.put(instance.id(), instance);
        final int next = Math.max(this.nextInstanceNo.getOrDefault(instance.bodyId(), 1),
                instance.instanceNo() + 1);
        this.nextInstanceNo.put(instance.bodyId(), next);
        this.setDirty(true);
        return instance;
    }

    /** 分配同 body 内稳定且不复用的实例编号。 */
    public int allocateInstanceNo(final UUID bodyId) {
        final int no = nextInstanceNo(bodyId);
        this.nextInstanceNo.put(bodyId, no + 1);
        this.setDirty(true);
        return no;
    }

    /** 新建根实例（分配 instanceNo/order）。 */
    public PartInstance createRoot(final UUID bodyId, final UUID partId, final String name,
                                   final InstanceTransform transform) {
        final int no = allocateInstanceNo(bodyId);
        final int order = nextOrder(bodyId);
        final PartInstance instance = PartInstance.root(UUID.randomUUID(), partId, bodyId, no,
                name == null || name.isBlank() ? PartDefinition.defaultName(partId) : name,
                transform, order);
        return put(instance);
    }

    /** 旧数据迁移/旧 UI 兼容：若该 body 还没有引用该定义的实例，则补一个默认根实例。 */
    public PartInstance ensureDefaultInstance(final UUID bodyId, final UUID partId, final String name) {
        for (final PartInstance instance : this.instances.values()) {
            if (instance.bodyId().equals(bodyId) && instance.partId().equals(partId)) {
                return instance;
            }
        }
        return createRoot(bodyId, partId, name, InstanceTransform.IDENTITY);
    }

    public boolean removeInstance(final UUID id) {
        final PartInstance removed = this.instances.remove(id);
        if (removed == null) {
            return false;
        }
        this.animationStates.remove(id);
        this.setDirty(true);
        return true;
    }

    public PartOperation putOperation(final PartOperation operation) {
        if (operation == null) {
            return null;
        }
        this.operations.put(operation.id(), operation);
        this.setDirty(true);
        return operation;
    }

    public boolean removeOperation(final UUID id) {
        final boolean removed = this.operations.remove(id) != null;
        if (removed) {
            this.setDirty(true);
        }
        return removed;
    }

    public double animationState(final UUID instanceId, final UUID animationId,
                                 final double fallback) {
        final Map<UUID, Double> states = this.animationStates.get(instanceId);
        if (states == null) {
            return fallback;
        }
        return states.getOrDefault(animationId, fallback);
    }

    public void setAnimationState(final UUID instanceId, final UUID animationId, final double t) {
        if (instanceId == null || animationId == null || !this.instances.containsKey(instanceId)) {
            return;
        }
        this.animationStates.computeIfAbsent(instanceId, k -> new LinkedHashMap<>())
                .put(animationId, t);
        this.setDirty(true);
    }

    public Map<UUID, Double> animationStatesOf(final UUID instanceId) {
        return Map.copyOf(this.animationStates.getOrDefault(instanceId, Map.of()));
    }

    public boolean legacyMigrated() {
        return this.legacyMigrated;
    }

    public void setLegacyMigrated(final boolean value) {
        if (this.legacyMigrated != value) {
            this.legacyMigrated = value;
            this.setDirty(true);
        }
    }

    // ============ 清理（只清实例，不碰全局定义） ============

    /** 与旧 SolidData.staleBodies 相同的安全守卫：alive 为空视为还没加载好。 */
    public static Set<UUID> staleBodies(final Collection<UUID> referenced,
                                        final Collection<UUID> alive) {
        if (referenced == null || referenced.isEmpty()) {
            return Set.of();
        }
        if (alive == null || alive.isEmpty()) {
            return Set.of();
        }
        final Set<UUID> out = new LinkedHashSet<>();
        for (final UUID body : referenced) {
            if (body != null && !alive.contains(body)) {
                out.add(body);
            }
        }
        return out;
    }

    /** body 确实消失时调用：删除该 body 的实例/操作/状态，不删除任何零件定义。 */
    public int pruneBodies(final Collection<UUID> deadBodies) {
        if (deadBodies == null || deadBodies.isEmpty()) {
            return 0;
        }
        int removed = 0;
        final List<UUID> deadInstances = new ArrayList<>();
        for (final PartInstance instance : this.instances.values()) {
            if (deadBodies.contains(instance.bodyId())) {
                deadInstances.add(instance.id());
            }
        }
        for (final UUID id : deadInstances) {
            this.instances.remove(id);
            this.animationStates.remove(id);
            removed++;
        }
        final boolean opsRemoved = this.operations.values().removeIf(op -> deadBodies.contains(op.bodyId()));
        final boolean countersRemoved = this.nextInstanceNo.keySet().removeAll(deadBodies);
        if (removed > 0 || opsRemoved || countersRemoved) {
            this.setDirty(true);
        }
        return removed;
    }

    // ============ NBT ============

    @Override
    public CompoundTag save(final CompoundTag tag, final HolderLookup.Provider registries) {
        final ListTag instanceList = new ListTag();
        for (final PartInstance instance : this.instances.values()) {
            instanceList.add(instance.save());
        }
        tag.put("instances", instanceList);

        final ListTag operationList = new ListTag();
        for (final PartOperation operation : this.operations.values()) {
            operationList.add(operation.save());
        }
        tag.put("operations", operationList);

        final ListTag nextList = new ListTag();
        for (final Map.Entry<UUID, Integer> entry : this.nextInstanceNo.entrySet()) {
            final CompoundTag n = new CompoundTag();
            n.put("body", NbtUtils.createUUID(entry.getKey()));
            n.putInt("next", entry.getValue());
            nextList.add(n);
        }
        tag.put("nextInstanceNo", nextList);

        final ListTag stateList = new ListTag();
        for (final Map.Entry<UUID, Map<UUID, Double>> entry : this.animationStates.entrySet()) {
            final CompoundTag s = new CompoundTag();
            s.put("instance", NbtUtils.createUUID(entry.getKey()));
            final ListTag anims = new ListTag();
            for (final Map.Entry<UUID, Double> anim : entry.getValue().entrySet()) {
                final CompoundTag a = new CompoundTag();
                a.put("id", NbtUtils.createUUID(anim.getKey()));
                a.putDouble("t", anim.getValue());
                anims.add(a);
            }
            s.put("states", anims);
            stateList.add(s);
        }
        tag.put("animationStates", stateList);
        tag.putBoolean("legacyMigrated", this.legacyMigrated);
        return tag;
    }

    public static PartInstanceData load(final CompoundTag tag, final HolderLookup.Provider registries) {
        final PartInstanceData data = new PartInstanceData();
        if (tag == null) {
            return data;
        }
        final ListTag instanceList = tag.getList("instances", Tag.TAG_COMPOUND);
        for (int i = 0; i < instanceList.size(); i++) {
            final PartInstance instance = PartInstance.load(instanceList.getCompound(i));
            if (instance != null) {
                data.instances.put(instance.id(), instance);
                data.nextInstanceNo.merge(instance.bodyId(), instance.instanceNo() + 1, Math::max);
            }
        }
        final ListTag operationList = tag.getList("operations", Tag.TAG_COMPOUND);
        for (int i = 0; i < operationList.size(); i++) {
            final PartOperation operation = PartOperation.load(operationList.getCompound(i));
            if (operation != null) {
                data.operations.put(operation.id(), operation);
            }
        }
        final ListTag nextList = tag.getList("nextInstanceNo", Tag.TAG_COMPOUND);
        for (int i = 0; i < nextList.size(); i++) {
            final CompoundTag n = nextList.getCompound(i);
            try {
                final UUID body = NbtUtils.loadUUID(n.get("body"));
                if (body != null) {
                    data.nextInstanceNo.merge(body, Math.max(1, n.getInt("next")), Math::max);
                }
            } catch (final RuntimeException ignored) {
                // 跳过坏记录
            }
        }
        final ListTag stateList = tag.getList("animationStates", Tag.TAG_COMPOUND);
        for (int i = 0; i < stateList.size(); i++) {
            final CompoundTag s = stateList.getCompound(i);
            try {
                final UUID instanceId = NbtUtils.loadUUID(s.get("instance"));
                if (instanceId == null) {
                    continue;
                }
                final Map<UUID, Double> states = new LinkedHashMap<>();
                final ListTag anims = s.getList("states", Tag.TAG_COMPOUND);
                for (int k = 0; k < anims.size(); k++) {
                    final CompoundTag a = anims.getCompound(k);
                    final UUID animId = NbtUtils.loadUUID(a.get("id"));
                    if (animId != null) {
                        states.put(animId, a.getDouble("t"));
                    }
                }
                data.animationStates.put(instanceId, states);
            } catch (final RuntimeException ignored) {
                // 跳过坏记录
            }
        }
        data.legacyMigrated = tag.getBoolean("legacyMigrated");
        return data;
    }
}
