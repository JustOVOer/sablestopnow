package com.ovo.sablestopnow.server;

import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationData;
import com.ovo.sablestopnow.anim.AnimationNetworking;
import com.ovo.sablestopnow.network.SketchNetworking;
import com.ovo.sablestopnow.network.SolidNetworking;
import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.part.PartDefinitionData;
import com.ovo.sablestopnow.part.PartFavorite;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartInstanceData;
import com.ovo.sablestopnow.part.PartInvalidation;
import com.ovo.sablestopnow.part.PartNbtCopy;
import com.ovo.sablestopnow.part.PartNetworking;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchData;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import com.ovo.sablestopnow.sketch.TopoData;
import com.ovo.sablestopnow.sketch.TopoRef;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 全局零件库的服务端 CRUD（P3）。
 *
 * <p>定义本身只含名称/收藏夹；几何数据仍在全局 SketchData/SolidData/AnimationData/TopoData，
 * owner = partId。所有修改完成后统一广播并标脏引用实例。
 */
public final class PartLibraryService {

    private PartLibraryService() {
    }

    /**
     * 新建定义。id 由客户端生成（用于立刻进入零件空间），服务端校验未被占用。
     *
     * @param bodyId 非空表示“在世界中编辑”：在该结构下创建默认实例
     */
    @Nullable
    public static PartDefinition create(final ServerLevel level, final UUID id,
                                        final String requestedName,
                                        @Nullable final UUID bodyId,
                                        @Nullable final ServerPlayer actor) {
        if (level == null || id == null) {
            return null;
        }
        final PartDefinitionData definitions = PartDefinitionData.get(level);
        if (definitions.byId(id) != null) {
            return null;
        }
        final String name = uniqueName(definitions, requestedName, id);
        final PartDefinition definition = PartDefinition.create(id, name);
        definitions.put(definition);
        PartInstance instance = null;
        if (bodyId != null) {
            if (!bodyPresent(level, bodyId)) {
                definitions.remove(id);
                return null;
            }
            instance = PartInstanceData.get(level).createRoot(bodyId, id, name,
                    InstanceTransform.IDENTITY);
        }
        if (instance != null) {
            // 服务端 ensureOwner 不在新定义路径调用，避免给定义误建默认实例。
            PartInvalidation.markDirtyBodiesOfPart(level.getServer(), id);
        }
        broadcastAll(level);
        if (actor != null) {
            PartNetworking.sendFocus(actor, bodyId == null ? "part_space" : "world_inplace",
                    id, instance == null ? null : instance.id(), bodyId);
        }
        return definition;
    }

    public static boolean rename(final ServerLevel level, final UUID id,
                                 final String requestedName) {
        if (level == null || id == null || requestedName == null || requestedName.isBlank()) {
            return false;
        }
        final PartDefinitionData definitions = PartDefinitionData.get(level);
        final PartDefinition existing = definitions.byId(id);
        if (existing == null) {
            return false;
        }
        final String name = uniqueName(definitions, requestedName, id);
        definitions.put(existing.withName(name));
        PartNetworking.broadcastDefinitions(level);
        return true;
    }

    /**
     * 复制定义为独立新定义：深拷贝草图/特征/动画/收藏夹，全部内部 UUID 重映射；
     * 不复制实例。名称使用 {@code <原名>-副本}（重名顺延）。
     */
    @Nullable
    public static PartDefinition copy(final ServerLevel level, final UUID sourceId,
                                      final UUID newId, @Nullable final ServerPlayer actor) {
        if (level == null || sourceId == null || newId == null || sourceId.equals(newId)) {
            return null;
        }
        final PartDefinitionData definitions = PartDefinitionData.get(level);
        final PartDefinition source = definitions.byId(sourceId);
        if (source == null || definitions.byId(newId) != null) {
            return null;
        }

        final SketchData sketches = SketchData.get(level);
        final SolidData solids = SolidData.get(level);
        final AnimationData animations = AnimationData.get(level);
        final TopoData topo = TopoData.get(level);

        // 1) 收集要复制的对象并建立 old -> new UUID 表。
        final List<Sketch> srcSketches = sketches.ofPart(sourceId);
        final List<Solid> srcSolids = solids.ofPart(sourceId);
        final List<Animation> srcAnimations = animations.ofPart(sourceId);
        final List<TopoRef> srcRefs = new ArrayList<>();
        for (final TopoRef ref : topo.refs().values()) {
            if (sourceId.equals(ref.bodyId())) {
                srcRefs.add(ref);
            }
        }
        final Map<UUID, UUID> remap = new LinkedHashMap<>();
        remap.put(sourceId, newId);
        for (final Sketch sketch : srcSketches) {
            remap.put(sketch.id(), UUID.randomUUID());
        }
        for (final Solid solid : srcSolids) {
            remap.put(solid.id(), UUID.randomUUID());
        }
        for (final Animation animation : srcAnimations) {
            remap.put(animation.id(), UUID.randomUUID());
        }
        for (final TopoRef ref : srcRefs) {
            remap.put(ref.id(), UUID.randomUUID());
        }

        // 2) 画/特征/动画走自己的 NBT 往返 + 递归 UUID 重映射（与存档格式一致）。
        for (final Sketch sketch : srcSketches) {
            final CompoundTag entry = SketchData.writeSketch(sketch).copy();
            PartNbtCopy.remapUuids(entry, remap);
            final Sketch copied = SketchData.readSketch(entry);
            if (copied != null) {
                sketches.put(copied);
            }
        }
        for (final Solid solid : srcSolids) {
            final CompoundTag entry = SolidData.writeSolid(solid).copy();
            PartNbtCopy.remapUuids(entry, remap);
            final Solid copied = SolidData.readSolid(entry);
            if (copied != null) {
                solids.put(copied);
            }
        }
        for (final Animation animation : srcAnimations) {
            final CompoundTag entry = AnimationData.writeAnimation(animation).copy();
            PartNbtCopy.remapUuids(entry, remap);
            final Animation copied = AnimationData.readAnimation(entry);
            if (copied != null) {
                animations.put(copied);
            }
        }

        // 3) 拓扑引用：新 id / 新 contributors / 新 owner；圆角绑定按映射复制。
        for (final TopoRef ref : srcRefs) {
            final UUID mappedId = remap.get(ref.id());
            final List<UUID> contributors = new ArrayList<>();
            for (final UUID contributor : ref.contributors()) {
                contributors.add(remap.getOrDefault(contributor, contributor));
            }
            topo.put(new TopoRef(mappedId, ref.kind(), newId, contributors, ref.geom()));
        }
        // 圆角绑定：key 是圆角特征（source solid）id，value 是 TopoRef 棱 id。
        final List<Map.Entry<UUID, List<UUID>>> filletBinds = new ArrayList<>();
        for (final Map.Entry<UUID, List<UUID>> en : topo.filletEdges().entrySet()) {
            if (remap.containsKey(en.getKey())) {
                filletBinds.add(Map.entry(en.getKey(), new ArrayList<>(en.getValue())));
            }
        }
        for (final Map.Entry<UUID, List<UUID>> en : filletBinds) {
            final UUID mappedFillet = remap.get(en.getKey());
            final List<UUID> copiedEdges = new ArrayList<>();
            for (final UUID edge : en.getValue()) {
                final UUID mappedEdge = remap.get(edge);
                if (mappedEdge != null) {
                    copiedEdges.add(mappedEdge);
                }
            }
            topo.bindFillet(mappedFillet, copiedEdges);
        }

        // 4) 收藏夹：新收藏夹 UUID，featureIds 按映射替换（失效 id 保留由清理逻辑处理）。
        final List<PartFavorite> favorites = new ArrayList<>();
        for (final PartFavorite favorite : source.favorites()) {
            final List<UUID> features = new ArrayList<>();
            for (final UUID feature : favorite.featureIds()) {
                final UUID mapped = remap.get(feature);
                if (mapped != null) {
                    features.add(mapped);
                }
            }
            favorites.add(new PartFavorite(UUID.randomUUID(), favorite.name(), features));
        }

        final String name = copyName(definitions, source.name());
        final PartDefinition copiedDefinition = new PartDefinition(newId, name, favorites);
        definitions.put(copiedDefinition);
        broadcastAll(level);
        if (actor != null) {
            PartNetworking.sendFocus(actor, "part_space", newId, null, null);
        }
        return copiedDefinition;
    }

    /** 删除定义：仍需被任何维度实例引用时拒绝；成功后清掉其几何数据。 */
    public static boolean delete(final ServerLevel level, final UUID id) {
        if (level == null || id == null) {
            return false;
        }
        if (referencedAnywhere(level, id)) {
            return false;
        }
        final PartDefinitionData definitions = PartDefinitionData.get(level);
        if (definitions.byId(id) == null) {
            return false;
        }
        final SketchData sketches = SketchData.get(level);
        final SolidData solids = SolidData.get(level);
        final AnimationData animations = AnimationData.get(level);
        final TopoData topo = TopoData.get(level);

        final List<UUID> removedSolids = new ArrayList<>();
        for (final Solid solid : solids.ofPart(id)) {
            removedSolids.add(solid.id());
        }
        for (final Sketch sketch : sketches.ofPart(id)) {
            sketches.remove(sketch.id());
        }
        final List<UUID> removedAnimations = new ArrayList<>();
        for (final Animation animation : animations.ofPart(id)) {
            removedAnimations.add(animation.id());
        }
        for (final UUID animationId : removedAnimations) {
            animations.remove(animationId);
        }
        for (final UUID solidId : removedSolids) {
            solids.remove(solidId);
            topo.purgeContributor(solidId);
            topo.removeFillet(solidId);
        }
        topo.removeBodyRefs(id);
        definitions.remove(id);
        broadcastAll(level);
        return true;
    }

    /** 在指定结构下创建某定义的新根实例（P3 世界内编辑入口；放置预览在 P4）。 */
    @Nullable
    public static PartInstance createWorldInstance(final ServerLevel level, final UUID definitionId,
                                                    final UUID bodyId, final String instanceName) {
        if (level == null || definitionId == null || bodyId == null) {
            return null;
        }
        final PartDefinition definition = PartDefinitionData.get(level).byId(definitionId);
        if (definition == null || !bodyPresent(level, bodyId)) {
            return null;
        }
        final PartInstance instance = PartInstanceData.get(level).createRoot(bodyId, definitionId,
                instanceName == null || instanceName.isBlank() ? definition.name() : instanceName,
                InstanceTransform.IDENTITY);
        PartInvalidation.markDirtyBodiesOfPart(level.getServer(), definitionId);
        PartNetworking.broadcastInstances(level);
        PartNetworking.broadcastDefinitions(level);
        return instance;
    }

    public static boolean referencedAnywhere(final ServerLevel level, final UUID definitionId) {
        if (definitionId == null || level == null || level.getServer() == null) {
            return false;
        }
        for (final ServerLevel target : level.getServer().getAllLevels()) {
            if (!PartInstanceData.get(target).instancesOfPart(definitionId).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean bodyPresent(final ServerLevel level, final UUID bodyId) {
        final ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        return container != null && container.getSubLevel(bodyId) != null;
    }

    private static void broadcastAll(final ServerLevel level) {
        SketchNetworking.broadcast(level);
        SolidNetworking.broadcast(level);
        AnimationNetworking.broadcast(level);
        PartNetworking.broadcastDefinitions(level);
        PartNetworking.broadcastInstances(level);
    }

    private static String uniqueName(final PartDefinitionData definitions,
                                     @Nullable final String requested,
                                     @Nullable final UUID exceptId) {
        String base = requested == null ? "" : requested.trim();
        if (base.isEmpty()) {
            base = "Part";
        }
        if (!definitions.nameUsed(base, exceptId)) {
            return base;
        }
        int suffix = 2;
        while (definitions.nameUsed(base + "-副本" + (suffix == 2 ? "" : suffix), exceptId)) {
            suffix++;
        }
        return base + "-副本" + (suffix == 2 ? "" : suffix);
    }

    private static String copyName(final PartDefinitionData definitions, final String sourceName) {
        String candidate = sourceName + "-副本";
        if (!definitions.nameUsed(candidate, null)) {
            return candidate;
        }
        for (int i = 2; i < 10000; i++) {
            candidate = sourceName + "-副本" + i;
            if (!definitions.nameUsed(candidate, null)) {
                return candidate;
            }
        }
        return sourceName + "-副本-" + UUID.randomUUID().toString().substring(0, 4);
    }

}
