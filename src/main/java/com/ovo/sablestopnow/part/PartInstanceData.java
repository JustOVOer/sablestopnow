package com.ovo.sablestopnow.part;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

    /**
     * 删除操作并级联删除其全部结果实例（不动源实例与零件定义）。
     */
    public boolean removeOperationCascade(final UUID id) {
        final PartOperation op = id == null ? null : this.operations.remove(id);
        if (op == null) {
            return false;
        }
        for (final UUID resultId : op.resultInstanceIds()) {
            this.instances.remove(resultId);
            this.animationStates.remove(resultId);
        }
        // 若仍有实例错误地引用此 driver（旧数据），一并断开关联。
        for (final Map.Entry<UUID, PartInstance> en : new ArrayList<>(this.instances.entrySet())) {
            if (id.equals(en.getValue().driver())) {
                this.instances.put(en.getKey(), en.getValue().withDriver(null)
                        .withDraggable(true).withMateEnabled(true));
            }
        }
        this.setDirty(true);
        return true;
    }

    /**
     * 删除实例：若它是某操作的源/结果，则按约定级联处理（§5.6）。
     *
     * <p>源实例删除 → 整个操作与所有关联结果一起删除；
     * 结果实例删除 → 只移除对应绑定，最后一个结果删除时操作也移除。
     * 若删除的只是普通根实例，则行为与 {@link #removeInstance} 相同。
     */
    public boolean removeInstanceCascade(final UUID id) {
        final PartInstance target = id == null ? null : this.instances.get(id);
        if (target == null) {
            return false;
        }
        // 1) 作为源：级联删除整个操作及其结果。
        final List<UUID> opsBySource = new ArrayList<>();
        for (final PartOperation op : this.operations.values()) {
            if (op.sourceInstanceIds().contains(id)) {
                opsBySource.add(op.id());
            }
        }
        for (final UUID opId : opsBySource) {
            this.removeOperationCascade(opId);
        }
        if (this.instances.get(id) == null) {
            // 理论上源实例本身不一定是结果，但极端数据可能同时是结果；已删除则结束。
            return true;
        }
        // 2) 作为结果：移除其绑定；若操作没有剩余结果则连同操作移除。
        for (final UUID opId : new ArrayList<>(this.operations.keySet())) {
            final PartOperation op = this.operations.get(opId);
            if (op == null) {
                continue;
            }
            final List<PartOperationMath.Binding> bindings = new ArrayList<>(
                    PartOperationMath.bindings(op.params()));
            final boolean had = bindings.removeIf(b -> id.equals(b.instanceId()));
            if (!had) {
                continue;
            }
            final List<UUID> remaining = new ArrayList<>();
            for (final PartOperationMath.Binding b : bindings) {
                remaining.add(b.instanceId());
            }
            if (remaining.isEmpty()) {
                this.removeOperationCascade(opId);
            } else {
                final CompoundTag params = op.paramsCopy();
                PartOperationMath.setBindings(params, bindings);
                this.operations.put(opId, new PartOperation(op.id(), op.bodyId(), op.kind(),
                        op.sourceInstanceIds(), remaining, params));
            }
        }
        this.instances.remove(id);
        this.animationStates.remove(id);
        this.setDirty(true);
        this.recomputeDrivenTransforms();
        return true;
    }

    /**
     * 使关联实例独立：断开 driver、保留当前变换与镜像标志，恢复可拖动/参与配合；
     * 并从父操作的绑定中移除（之后父操作重算不会重新生成它）。
     */
    public PartInstance makeIndependent(final UUID id) {
        final PartInstance inst = id == null ? null : this.instances.get(id);
        if (inst == null || inst.driver() == null) {
            return inst;
        }
        if (inst.driver() != null) {
            final PartOperation op = this.operations.get(inst.driver());
            if (op != null) {
                final List<PartOperationMath.Binding> bindings = new ArrayList<>(
                        PartOperationMath.bindings(op.params()));
                if (bindings.removeIf(b -> id.equals(b.instanceId()))) {
                    final List<UUID> remaining = new ArrayList<>();
                    for (final PartOperationMath.Binding b : bindings) {
                        remaining.add(b.instanceId());
                    }
                    if (remaining.isEmpty()) {
                        this.operations.remove(op.id());
                    } else {
                        final CompoundTag params = op.paramsCopy();
                        PartOperationMath.setBindings(params, bindings);
                        this.operations.put(op.id(), new PartOperation(op.id(), op.bodyId(),
                                op.kind(), op.sourceInstanceIds(), remaining, params));
                    }
                }
            }
        }
        final PartInstance next = new PartInstance(inst.id(), inst.partId(), inst.bodyId(),
                inst.instanceNo(), inst.name(), inst.transform(), inst.visible(),
                inst.translucent(), true, true, null, inst.order());
        this.instances.put(id, next);
        this.setDirty(true);
        this.recomputeDrivenTransforms();
        return next;
    }

    /**
     * 依据操作参数增删结果实例并更新所有关联变换。
     * 保留已有绑定（按 source+slot 匹配），因此“使独立”移除的绑定不会被重建。
     */
    public boolean reconcileOperation(final UUID opId) {
        final PartOperation op = opId == null ? null : this.operations.get(opId);
        if (op == null) {
            return false;
        }
        final List<PartInstance> sources = new ArrayList<>();
        for (final UUID sourceId : op.sourceInstanceIds()) {
            final PartInstance src = this.instances.get(sourceId);
            if (src != null && src.bodyId().equals(op.bodyId())) {
                sources.add(src);
            }
        }
        if (sources.isEmpty()) {
            return false;
        }
        final CompoundTag params = op.paramsCopy();
        final List<PartOperationMath.Binding> existing = PartOperationMath.bindings(params);
        final List<Integer> desiredSlots = new ArrayList<>();
        if (op.kind() == PartOperation.Kind.PATTERN) {
            final int count = PartOperationMath.slotCount(op.kind(), params);
            for (int slot = 1; slot <= count; slot++) {
                desiredSlots.add(slot);
            }
        } else {
            desiredSlots.add(0);
        }
        final Vector3d centroid = centroid(sources);
        final Map<String, PartOperationMath.Binding> byKey = new LinkedHashMap<>();
        for (final PartOperationMath.Binding b : existing) {
            byKey.put(bindingKey(b.sourceId(), b.slot()), b);
        }
        final List<PartOperationMath.Binding> nextBindings = new ArrayList<>();
        final List<UUID> nextResults = new ArrayList<>();
        boolean changed = false;
        for (final PartInstance src : sources) {
            for (final int slot : desiredSlots) {
                final String key = bindingKey(src.id(), slot);
                PartOperationMath.Binding binding = byKey.remove(key);
                PartInstance result;
                if (binding != null && this.instances.get(binding.instanceId()) != null) {
                    result = this.instances.get(binding.instanceId());
                } else {
                    final UUID newId = UUID.randomUUID();
                    final InstanceTransform derived = PartOperationMath.resultTransform(
                            op.kind(), params, src.transform(), centroid, slot);
                    if (derived == null) {
                        continue;
                    }
                    final int no = this.allocateInstanceNo(op.bodyId());
                    final int order = this.nextOrder(op.bodyId());
                    result = new PartInstance(newId, src.partId(), op.bodyId(), no,
                            defaultResultName(src, op.kind()), derived, true, false,
                            false, false, op.id(), order);
                    this.instances.put(newId, result);
                    binding = new PartOperationMath.Binding(newId, src.id(), slot);
                    changed = true;
                }
                final InstanceTransform nextTransform = PartOperationMath.resultTransform(
                        op.kind(), params, src.transform(), centroid, slot);
                if (nextTransform != null) {
                    final PartInstance updated = new PartInstance(result.id(), src.partId(),
                            op.bodyId(), result.instanceNo(), result.name(), nextTransform,
                            result.visible(), result.translucent(), false, false, op.id(),
                            result.order());
                    if (!updated.transform().approxEquals(result.transform(), 1.0e-9)
                            || !updated.partId().equals(result.partId())
                            || !Objects.equals(updated.driver(), result.driver())
                            || updated.draggable() || updated.mateEnabled()) {
                        this.instances.put(updated.id(), updated);
                        changed = true;
                    }
                    result = updated;
                }
                nextBindings.add(binding);
                nextResults.add(result.id());
            }
        }
        // 不再需要的旧绑定：删除其结果实例。
        for (final PartOperationMath.Binding stale : byKey.values()) {
            this.instances.remove(stale.instanceId());
            this.animationStates.remove(stale.instanceId());
            changed = true;
        }
        PartOperationMath.setBindings(params, nextBindings);
        final PartOperation nextOp = new PartOperation(op.id(), op.bodyId(), op.kind(),
                op.sourceInstanceIds(), nextResults, params);
        if (!sameOperation(op, nextOp)) {
            changed = true;
        }
        this.operations.put(op.id(), nextOp);
        if (changed) {
            this.setDirty(true);
        }
        return changed;
    }

    /** 仅重算已有绑定的结果变换（源实例变化后调用；不增删结果）。 */
    public boolean recomputeDrivenTransforms() {
        boolean changed = false;
        for (final PartOperation op : new ArrayList<>(this.operations.values())) {
            final List<PartOperationMath.Binding> bindings = PartOperationMath.bindings(op.params());
            if (bindings.isEmpty()) {
                continue;
            }
            final List<PartInstance> sources = new ArrayList<>();
            for (final UUID sourceId : op.sourceInstanceIds()) {
                final PartInstance src = this.instances.get(sourceId);
                if (src != null) {
                    sources.add(src);
                }
            }
            final Vector3d centroid = centroid(sources);
            final List<UUID> results = new ArrayList<>();
            for (final PartOperationMath.Binding binding : bindings) {
                final PartInstance result = this.instances.get(binding.instanceId());
                if (result == null) {
                    continue;
                }
                final PartInstance src = this.instances.get(binding.sourceId());
                if (src != null) {
                    final InstanceTransform next = PartOperationMath.resultTransform(
                            op.kind(), op.params(), src.transform(), centroid, binding.slot());
                    if (next != null) {
                        final PartInstance updated = new PartInstance(result.id(), src.partId(),
                                op.bodyId(), result.instanceNo(), result.name(), next,
                                result.visible(), result.translucent(), false, false, op.id(),
                                result.order());
                        if (!updated.transform().approxEquals(result.transform(), 1.0e-9)
                                || !updated.partId().equals(result.partId())
                                || !Objects.equals(updated.driver(), result.driver())) {
                            this.instances.put(updated.id(), updated);
                            changed = true;
                        }
                    }
                }
                results.add(binding.instanceId());
            }
            if (!results.equals(op.resultInstanceIds())) {
                final CompoundTag params = op.paramsCopy();
                PartOperationMath.setBindings(params, bindings);
                this.operations.put(op.id(), new PartOperation(op.id(), op.bodyId(), op.kind(),
                        op.sourceInstanceIds(), results, params));
                changed = true;
            }
        }
        if (changed) {
            this.setDirty(true);
        }
        return changed;
    }

    private static Vector3d centroid(final List<PartInstance> sources) {
        if (sources == null || sources.isEmpty()) {
            return null;
        }
        final Vector3d out = new Vector3d();
        for (final PartInstance source : sources) {
            out.add(source.transform().x(), source.transform().y(), source.transform().z());
        }
        out.div(sources.size());
        return out;
    }

    private static String bindingKey(final UUID sourceId, final int slot) {
        return sourceId.toString() + ':' + slot;
    }

    private static String defaultResultName(final PartInstance source,
                                            final PartOperation.Kind kind) {
        final String suffix = switch (kind) {
            case CLONE -> "-克隆";
            case PATTERN -> "-阵列";
            case MIRROR -> "-镜像";
        };
        return source.name() + suffix;
    }

    private static boolean sameOperation(final PartOperation a, final PartOperation b) {
        return a.sourceInstanceIds().equals(b.sourceInstanceIds())
                && a.resultInstanceIds().equals(b.resultInstanceIds())
                && a.params().equals(b.params());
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
        // 重载后按当前源实例/参数校正关联实例缓存变换（不增删绑定）。
        data.recomputeDrivenTransforms();
        return data;
    }
}
