package com.ovo.sablestopnow.server;

import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.part.PartDefinitionData;
import com.ovo.sablestopnow.part.PartFavorite;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartInstanceData;
import com.ovo.sablestopnow.part.PartNetworking;
import com.ovo.sablestopnow.part.PartOperation;
import com.ovo.sablestopnow.part.PartOperationMath;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 服务端权威的 P4 装配操作：放置实例、实例属性、零件级操作、收藏夹。
 *
 * <p>所有修改都只广播实例表或定义表；几何定义修改仍走原本的 Sketch/Solid/Animation 通道。
 */
public final class PartAssemblyService {

    private PartAssemblyService() {
    }

    // ============ 实例 ============

    @Nullable
    public static PartInstance place(final ServerLevel level, final UUID definitionId,
                                     final UUID bodyId, final String requestedName,
                                     @Nullable final InstanceTransform transform,
                                     @Nullable final ServerPlayer actor) {
        if (level == null || definitionId == null || bodyId == null) {
            return null;
        }
        final PartDefinition definition = PartDefinitionData.get(level).byId(definitionId);
        if (definition == null || !PartLibraryService.bodyPresent(level, bodyId)) {
            return null;
        }
        final String name = requestedName == null || requestedName.isBlank()
                ? definition.name() : requestedName.trim();
        final PartInstance instance = PartInstanceData.get(level).createRoot(bodyId,
                definitionId, name, transform == null ? InstanceTransform.IDENTITY : transform);
        SolidCollisionService.markDirty(level, bodyId);
        PartNetworking.broadcastInstances(level);
        if (actor != null) {
            PartNetworking.sendFocus(actor, "select", definitionId, instance.id(), bodyId);
        }
        return instance;
    }

    /** 实例属性：名称 / 可见 / 半透明 / 可拖动 / 参与配合。 */
    public static boolean setProperties(final ServerLevel level, final UUID instanceId,
                                        final CompoundTag data) {
        if (level == null || instanceId == null || data == null) {
            return false;
        }
        final PartInstanceData instances = PartInstanceData.get(level);
        final PartInstance inst = instances.byId(instanceId);
        if (inst == null) {
            return false;
        }
        final boolean wasMateEnabled = inst.mateEnabled();
        String name = inst.name();
        if (data.contains("name")) {
            final String requested = data.getString("name").trim();
            if (!requested.isEmpty()) {
                name = requested.length() > 64 ? requested.substring(0, 64) : requested;
            }
        }
        boolean visible = data.contains("visible") ? data.getBoolean("visible") : inst.visible();
        boolean translucent = data.contains("translucent")
                ? data.getBoolean("translucent") : inst.translucent();
        boolean draggable = data.contains("draggable")
                ? data.getBoolean("draggable") : inst.draggable();
        boolean mateEnabled = data.contains("mateEnabled")
                ? data.getBoolean("mateEnabled") : inst.mateEnabled();
        // 关联实例默认禁止拖动/参与配合；必须“使独立”后才能开启。
        if (inst.driver() != null) {
            draggable = false;
            mateEnabled = false;
        }
        instances.put(new PartInstance(inst.id(), inst.partId(), inst.bodyId(), inst.instanceNo(),
                name, inst.transform(), visible, translucent, draggable, mateEnabled,
                inst.driver(), inst.order()));
        // 重新启用“参与配合”时按现有活动配合重新求解（关闭时既有配合被抑制但保留）。
        if (!wasMateEnabled && mateEnabled) {
            AssemblyMateService.solveAndApply(level, inst.bodyId());
        }
        // 可见/半透明/名称/可拖动/配合参与都不影响碰撞（§4.6 仅渲染/控制状态）。
        PartNetworking.broadcastInstances(level);
        return true;
    }

    public static boolean setTransform(final ServerLevel level, final UUID instanceId,
                                       @Nullable final InstanceTransform transform) {
        if (level == null || instanceId == null || transform == null) {
            return false;
        }
        final PartInstanceData instances = PartInstanceData.get(level);
        final PartInstance inst = instances.byId(instanceId);
        if (inst == null || inst.driver() != null || !inst.draggable()) {
            return false;
        }
        // P5：实例拖动走新配合求解器投影（约束方向锁死、自由方向保留）。
        final AssemblyMateService.SolveApply solved =
                AssemblyMateService.projectDragAndApply(level, inst, transform);
        if (solved == null) {
            return false;
        }
        PartNetworking.broadcastInstances(level);
        return true;
    }

    public static boolean isolateInstance(final ServerLevel level, final UUID instanceId) {
        if (level == null || instanceId == null) {
            return false;
        }
        final PartInstanceData instances = PartInstanceData.get(level);
        final PartInstance target = instances.byId(instanceId);
        if (target == null) {
            return false;
        }
        boolean changed = false;
        for (final PartInstance inst : instances.instancesOfBody(target.bodyId())) {
            final boolean visible = inst.id().equals(instanceId);
            if (inst.visible() != visible) {
                instances.put(inst.withVisible(visible));
                changed = true;
            }
        }
        if (changed) {
            PartNetworking.broadcastInstances(level);
        }
        return true;
    }

    public static boolean deleteInstance(final ServerLevel level, final UUID instanceId) {
        if (level == null || instanceId == null) {
            return false;
        }
        final PartInstanceData instances = PartInstanceData.get(level);
        final PartInstance inst = instances.byId(instanceId);
        if (inst == null) {
            return false;
        }
        final UUID bodyId = inst.bodyId();
        if (!instances.removeInstanceCascade(instanceId)) {
            return false;
        }
        // P5：级联删除引用被删实例（以及被级联删除的操作结果）的配合。
        AssemblyMateService.pruneDangling(level, bodyId);
        SolidCollisionService.markDirty(level, bodyId);
        PartNetworking.broadcastInstances(level);
        return true;
    }

    public static boolean makeIndependent(final ServerLevel level, final UUID instanceId) {
        if (level == null || instanceId == null) {
            return false;
        }
        final PartInstanceData instances = PartInstanceData.get(level);
        final PartInstance next = instances.makeIndependent(instanceId);
        if (next == null) {
            return false;
        }
        PartNetworking.broadcastInstances(level);
        return true;
    }

    /** 复制定义并把该实例改为引用新定义、断开操作关联（保留当前变换与镜像）。 */
    public static boolean copyAsIndependentDefinition(final ServerLevel level, final UUID instanceId,
                                                       final UUID newDefinitionId) {
        if (level == null || instanceId == null || newDefinitionId == null) {
            return false;
        }
        final PartInstanceData instances = PartInstanceData.get(level);
        final PartInstance inst = instances.byId(instanceId);
        if (inst == null || inst.partId().equals(newDefinitionId)) {
            return false;
        }
        if (PartLibraryService.copy(level, inst.partId(), newDefinitionId, null) == null) {
            return false;
        }
        final PartInstance current = instances.byId(instanceId);
        if (current == null) {
            return false;
        }
        // 先断开驱动/父操作绑定，再把引用改到新定义。
        instances.makeIndependent(instanceId);
        final PartInstance after = instances.byId(instanceId);
        final PartInstance updated = new PartInstance(after.id(), newDefinitionId, after.bodyId(),
                after.instanceNo(), after.name(), after.transform(), after.visible(),
                after.translucent(), after.draggable(), after.mateEnabled(), null, after.order());
        instances.put(updated);
        instances.recomputeDrivenTransforms();
        // 定义已复制且特征 id 重映射，旧配合引用严格判定失效，等待重选端点。
        AssemblyMateService.invalidateMatesForInstance(level, instanceId);
        SolidCollisionService.markDirty(level, updated.bodyId());
        PartNetworking.broadcastInstances(level);
        return true;
    }

    // ============ 零件级操作 ============

    @Nullable
    public static PartOperation createOperation(final ServerLevel level, final UUID bodyId,
                                                @Nullable final UUID requestedOpId,
                                                final String kindName,
                                                final List<UUID> sourceIds,
                                                final CompoundTag incomingParams) {
        if (level == null || bodyId == null || sourceIds == null || sourceIds.isEmpty()) {
            return null;
        }
        final PartOperation.Kind kind;
        try {
            kind = PartOperation.Kind.valueOf(kindName == null ? "" : kindName.toUpperCase());
        } catch (final RuntimeException ignored) {
            return null;
        }
        final PartInstanceData data = PartInstanceData.get(level);
        final List<UUID> sources = new ArrayList<>(new LinkedHashSet<>(sourceIds));
        for (final UUID sourceId : sources) {
            final PartInstance src = data.byId(sourceId);
            if (src == null || !src.bodyId().equals(bodyId) || src.driver() != null) {
                return null;
            }
        }
        if (sources.isEmpty()) {
            return null;
        }
        UUID opId = requestedOpId;
        if (opId == null || data.operations().containsKey(opId)) {
            opId = UUID.randomUUID();
        }
        final CompoundTag params = incomingParams == null
                ? PartOperationMath.defaultParams(kind)
                : PartOperationMath.mergeParams(PartOperationMath.defaultParams(kind), incomingParams);
        PartOperationMath.setBindings(params, List.of());
        final PartOperation op = new PartOperation(opId, bodyId, kind, sources, List.of(), params);
        data.putOperation(op);
        data.reconcileOperation(opId);
        final PartOperation created = data.operations().get(opId);
        if (created == null || created.resultInstanceIds().isEmpty()) {
            data.operations().remove(opId);
            data.setDirty(true);
            return null;
        }
        SolidCollisionService.markDirty(level, bodyId);
        PartNetworking.broadcastInstances(level);
        return created;
    }

    public static boolean updateOperation(final ServerLevel level, final UUID opId,
                                          final CompoundTag incomingParams) {
        if (level == null || opId == null || incomingParams == null) {
            return false;
        }
        final PartInstanceData data = PartInstanceData.get(level);
        final PartOperation op = data.operations().get(opId);
        if (op == null) {
            return false;
        }
        final CompoundTag params = PartOperationMath.mergeParams(op.params(), incomingParams);
        data.putOperation(new PartOperation(op.id(), op.bodyId(), op.kind(),
                op.sourceInstanceIds(), op.resultInstanceIds(), params));
        data.reconcileOperation(opId);
        SolidCollisionService.markDirty(level, op.bodyId());
        PartNetworking.broadcastInstances(level);
        return true;
    }

    public static boolean deleteOperation(final ServerLevel level, final UUID opId) {
        if (level == null || opId == null) {
            return false;
        }
        final PartInstanceData data = PartInstanceData.get(level);
        final PartOperation op = data.operations().get(opId);
        if (op == null) {
            return false;
        }
        data.removeOperationCascade(opId);
        AssemblyMateService.pruneDangling(level, op.bodyId());
        SolidCollisionService.markDirty(level, op.bodyId());
        PartNetworking.broadcastInstances(level);
        return true;
    }

    // ============ 收藏夹（定义级、只含特征） ============

    public static boolean createFavorite(final ServerLevel level, final UUID definitionId,
                                         @Nullable final UUID requestedFavoriteId,
                                         final String requestedName,
                                         final List<UUID> featureIds) {
        if (level == null || definitionId == null) {
            return false;
        }
        final PartDefinitionData definitions = PartDefinitionData.get(level);
        final PartDefinition def = definitions.byId(definitionId);
        if (def == null) {
            return false;
        }
        UUID favId = requestedFavoriteId;
        if (favId == null || favorite(def, favId) != null) {
            favId = UUID.randomUUID();
        }
        final String name = uniqueFavoriteName(def, requestedName, null);
        final List<PartFavorite> favorites = new ArrayList<>(def.favorites());
        favorites.add(new PartFavorite(favId, name, validFeatureIds(level, definitionId, featureIds)));
        definitions.put(def.withFavorites(favorites));
        PartNetworking.broadcastDefinitions(level);
        return true;
    }

    public static boolean renameFavorite(final ServerLevel level, final UUID definitionId,
                                         final UUID favoriteId, final String requestedName) {
        if (level == null || definitionId == null || favoriteId == null
                || requestedName == null || requestedName.isBlank()) {
            return false;
        }
        final PartDefinitionData definitions = PartDefinitionData.get(level);
        final PartDefinition def = definitions.byId(definitionId);
        if (def == null) {
            return false;
        }
        final List<PartFavorite> favorites = new ArrayList<>(def.favorites());
        boolean changed = false;
        for (int i = 0; i < favorites.size(); i++) {
            if (favorites.get(i).id().equals(favoriteId)) {
                favorites.set(i, favorites.get(i).withName(
                        uniqueFavoriteName(def, requestedName, favoriteId)));
                changed = true;
                break;
            }
        }
        if (!changed) {
            return false;
        }
        definitions.put(def.withFavorites(favorites));
        PartNetworking.broadcastDefinitions(level);
        return true;
    }

    public static boolean deleteFavorite(final ServerLevel level, final UUID definitionId,
                                         final UUID favoriteId) {
        if (level == null || definitionId == null || favoriteId == null) {
            return false;
        }
        final PartDefinitionData definitions = PartDefinitionData.get(level);
        final PartDefinition def = definitions.byId(definitionId);
        if (def == null) {
            return false;
        }
        final List<PartFavorite> favorites = new ArrayList<>(def.favorites());
        if (!favorites.removeIf(f -> favoriteId.equals(f.id()))) {
            return false;
        }
        definitions.put(def.withFavorites(favorites));
        PartNetworking.broadcastDefinitions(level);
        return true;
    }

    public static boolean setFavoriteFeatures(final ServerLevel level, final UUID definitionId,
                                              final UUID favoriteId, final List<UUID> featureIds) {
        if (level == null || definitionId == null || favoriteId == null) {
            return false;
        }
        final PartDefinitionData definitions = PartDefinitionData.get(level);
        final PartDefinition def = definitions.byId(definitionId);
        if (def == null) {
            return false;
        }
        final List<PartFavorite> favorites = new ArrayList<>(def.favorites());
        boolean changed = false;
        for (int i = 0; i < favorites.size(); i++) {
            if (favorites.get(i).id().equals(favoriteId)) {
                favorites.set(i, favorites.get(i).withFeatureIds(
                        validFeatureIds(level, definitionId, featureIds)));
                changed = true;
                break;
            }
        }
        if (!changed) {
            return false;
        }
        definitions.put(def.withFavorites(favorites));
        PartNetworking.broadcastDefinitions(level);
        return true;
    }

    /** 特征被删除时清理所有定义收藏夹里的失效 id。 */
    public static void pruneFavoriteFeature(final ServerLevel level, final UUID definitionId,
                                            final UUID featureId) {
        if (level == null || definitionId == null || featureId == null) {
            return;
        }
        final PartDefinitionData definitions = PartDefinitionData.get(level);
        final PartDefinition def = definitions.byId(definitionId);
        if (def == null) {
            return;
        }
        final List<PartFavorite> favorites = new ArrayList<>(def.favorites());
        boolean changed = false;
        for (int i = 0; i < favorites.size(); i++) {
            final PartFavorite fav = favorites.get(i);
            if (fav.featureIds().contains(featureId)) {
                final List<UUID> next = new ArrayList<>(fav.featureIds());
                next.remove(featureId);
                favorites.set(i, fav.withFeatureIds(next));
                changed = true;
            }
        }
        if (changed) {
            definitions.put(def.withFavorites(favorites));
            PartNetworking.broadcastDefinitions(level);
        }
    }

    private static List<UUID> validFeatureIds(final ServerLevel level, final UUID definitionId,
                                              final List<UUID> requested) {
        final List<UUID> out = new ArrayList<>();
        if (requested == null) {
            return out;
        }
        final Set<UUID> valid = new HashSet<>();
        for (final Solid solid : SolidData.get(level).ofPart(definitionId)) {
            valid.add(solid.id());
        }
        for (final UUID id : requested) {
            if (id != null && valid.contains(id) && !out.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }

    private static PartFavorite favorite(final PartDefinition def, final UUID id) {
        for (final PartFavorite fav : def.favorites()) {
            if (fav.id().equals(id)) {
                return fav;
            }
        }
        return null;
    }

    private static String uniqueFavoriteName(final PartDefinition def, final String requested,
                                             @Nullable final UUID exceptId) {
        String base = requested == null ? "" : requested.trim();
        if (base.isEmpty()) {
            base = "收藏夹";
        }
        if (!favoriteNameUsed(def, base, exceptId)) {
            return base;
        }
        int suffix = 2;
        while (favoriteNameUsed(def, base + suffix, exceptId)) {
            suffix++;
        }
        return base + suffix;
    }

    private static boolean favoriteNameUsed(final PartDefinition def, final String name,
                                            @Nullable final UUID exceptId) {
        for (final PartFavorite fav : def.favorites()) {
            if (!fav.id().equals(exceptId) && fav.name().equals(name)) {
                return true;
            }
        }
        return false;
    }
}
