package com.ovo.sablestopnow.compat.blueprint;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.anim.AnimGroupRef;
import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationData;
import com.ovo.sablestopnow.geometry.GeometryRuntime;
import com.ovo.sablestopnow.part.AssemblyMate;
import com.ovo.sablestopnow.part.AssemblyMateNetworking;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.part.PartDefinitionCodec;
import com.ovo.sablestopnow.part.PartDefinitionData;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartInstanceData;
import com.ovo.sablestopnow.part.PartMigration;
import com.ovo.sablestopnow.part.PartOperation;
import com.ovo.sablestopnow.server.AssemblyMateData;
import com.ovo.sablestopnow.server.AssemblyMateService;
import com.ovo.sablestopnow.server.PartLibraryService;
import com.ovo.sablestopnow.server.SolidCollisionService;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchData;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 把本模组的参数化模型装进蓝图，并在蓝图放置后挂到新的子结构上。
 *
 * <p>P6 起使用 <b>v2 sidecar</b>（{@link ModelBlueprintNbt#FORMAT}）：
 * 蓝图携带被引用实例的<b>零件定义</b>（稳定 id + 内容 hash 冲突副本规则）、
 * 该 body 的<b>实例</b>、<b>零件级操作</b>以及<b>装配体内部配合</b>。
 * 定义内部坐标不平移（保持共享），body 局部坐标（实例 transform、镜像操作平面、
 * 结构面配合端点）按蓝图前后的 plot 原点差平移。
 *
 * <p>旧 v1 sidecar 仍可读取：先按旧 {@link ModelBlueprintNbt#translate}/{@link ModelBlueprintNbt#remap}
 * 平移/换 UUID，再为每个 body 生成一个 legacy 定义 + 默认实例。
 */
public final class ModelBlueprintCodec {

    private ModelBlueprintCodec() {
    }

    /** 一张蓝图里的一个子结构。{@code sableId} 是蓝图局部 id，{@code blueprintUuid} 是 Toolgun 的局部 UUID。 */
    public record FrameRef(int sableId, @Nullable UUID blueprintUuid, UUID sourceUuid,
                           @Nullable BlockPos sourceOrigin) {
    }

    /** 蓝图放置后的子结构，以及它在新 plot 里的存储原点。 */
    public record PlacedBody(UUID body, @Nullable BlockPos origin) {
    }

    /** 把蓝图局部 id / UUID 解析成放置后的子结构；解析不到就返回 null。 */
    @FunctionalInterface
    public interface BodyResolver {
        @Nullable
        PlacedBody resolve(CompoundTag bodyTag);
    }

    /**
     * 从源子结构抓取模型数据（v2 sidecar）。
     *
     * @param level  源维度
     * @param frames 蓝图里选中的子结构帧
     * @return sidecar；没有任何零件实例数据时返回空 tag（调用方据此决定要不要写键）
     */
    public static CompoundTag capture(final ServerLevel level, final List<FrameRef> frames) {
        if (level == null || frames == null || frames.isEmpty()) {
            return new CompoundTag();
        }
        try {
            // 文档 §7.2：若 body 仍是未迁移旧数据，先走一次幂等迁移再捕获。
            PartMigration.ensureLevel(level);
        } catch (final RuntimeException e) {
            SablestopNow.LOGGER.warn("[blueprint-model] migration check before capture failed: {}",
                    e.toString());
        }
        final ListTag bodies = new ListTag();
        final Map<UUID, CompoundTag> definitions = new LinkedHashMap<>();
        final Set<UUID> seen = new HashSet<>();
        for (final FrameRef frame : frames) {
            if (frame == null || frame.sourceUuid() == null || !seen.add(frame.sourceUuid())) {
                continue;
            }
            try {
                final CompoundTag body = captureBodyV2(level, frame, definitions);
                if (body != null) {
                    bodies.add(body);
                }
            } catch (final RuntimeException e) {
                // 单个子结构坏数据不能拖垮整张蓝图。
                SablestopNow.LOGGER.warn(
                        "[blueprint-model] skip body {} while saving: {}",
                        frame.sourceUuid(), e.toString());
            }
        }
        if (bodies.isEmpty()) {
            return new CompoundTag();
        }
        final CompoundTag out = new CompoundTag();
        out.putInt(ModelBlueprintNbt.FORMAT_TAG, ModelBlueprintNbt.FORMAT);
        final ListTag defList = new ListTag();
        final List<UUID> defIds = new ArrayList<>(definitions.keySet());
        defIds.sort(Comparator.comparing(UUID::toString));
        for (final UUID defId : defIds) {
            final CompoundTag def = definitions.get(defId);
            if (def != null && !def.isEmpty()) {
                defList.add(def);
            }
        }
        out.put(ModelBlueprintNbt.DEFINITIONS_TAG, defList);
        out.put(ModelBlueprintNbt.BODIES_TAG, bodies);
        return out;
    }

    @Nullable
    private static CompoundTag captureBodyV2(final ServerLevel level, final FrameRef frame,
                                             final Map<UUID, CompoundTag> definitions) {
        final UUID body = frame.sourceUuid();
        final PartInstanceData instanceData = PartInstanceData.get(level);
        final List<PartInstance> instances = instanceData.instancesOfBody(body);
        final List<PartOperation> operations = instanceData.operationsOfBody(body);
        final List<AssemblyMate> mates = AssemblyMateData.get(level).ofBody(body);
        if (instances.isEmpty() && operations.isEmpty() && mates.isEmpty()) {
            return null;
        }
        for (final PartInstance instance : instances) {
            if (instance.partId() == null || definitions.containsKey(instance.partId())) {
                continue;
            }
            final CompoundTag def = PartDefinitionCodec.capture(level, instance.partId());
            if (!def.isEmpty()) {
                definitions.put(instance.partId(), def);
            }
        }
        final CompoundTag out = new CompoundTag();
        out.putInt(ModelBlueprintNbt.SABLE_ID_TAG, frame.sableId());
        if (frame.blueprintUuid() != null) {
            out.putUUID(ModelBlueprintNbt.BLUEPRINT_TAG, frame.blueprintUuid());
        }
        out.putUUID(ModelBlueprintNbt.SOURCE_TAG, body);
        final BlockPos sourceOrigin = frame.sourceOrigin() != null
                ? frame.sourceOrigin() : plotOrigin(findSubLevel(level, body));
        if (sourceOrigin != null) {
            out.putIntArray(ModelBlueprintNbt.ORIGIN_TAG,
                    new int[]{sourceOrigin.getX(), sourceOrigin.getY(), sourceOrigin.getZ()});
        }
        final ListTag instanceList = new ListTag();
        for (final PartInstance instance : instances) {
            instanceList.add(instance.save());
        }
        out.put(ModelBlueprintNbt.INSTANCES_TAG, instanceList);
        final ListTag operationList = new ListTag();
        for (final PartOperation operation : operations) {
            operationList.add(operation.save());
        }
        out.put(ModelBlueprintNbt.OPERATIONS_TAG, operationList);
        final ListTag mateList = new ListTag();
        for (final AssemblyMate mate : mates) {
            mateList.add(mate.save());
        }
        out.put(ModelBlueprintNbt.MATES_TAG, mateList);
        return out;
    }

    /**
     * 把蓝图 sidecar 挂到放置后的子结构上，并广播/重建碰撞。
     *
     * @return 成功恢复的 body 数
     */
    public static int restore(final ServerLevel level, final CompoundTag sidecar,
                              final BodyResolver resolver) {
        if (level == null || sidecar == null || sidecar.isEmpty() || resolver == null) {
            return 0;
        }
        final int format = sidecar.getInt(ModelBlueprintNbt.FORMAT_TAG);
        if (format == ModelBlueprintNbt.FORMAT_V1) {
            return restoreV1(level, sidecar, resolver);
        }
        if (format != ModelBlueprintNbt.FORMAT) {
            SablestopNow.LOGGER.warn("[blueprint-model] unsupported sidecar format {}", format);
            return 0;
        }
        return restoreV2(level, sidecar, resolver);
    }

    // ================================================================
    // v2
    // ================================================================

    private static int restoreV2(final ServerLevel level, final CompoundTag sidecar,
                                 final BodyResolver resolver) {
        // 1) 定义按稳定 id + 内容 hash 规则入库/复用/复制。
        final Map<UUID, UUID> defMap = new LinkedHashMap<>();
        final Map<UUID, UUID> internalIdMap = new LinkedHashMap<>();
        boolean defsChanged = false;
        final ListTag definitionTags = sidecar.getList(ModelBlueprintNbt.DEFINITIONS_TAG,
                Tag.TAG_COMPOUND);
        for (int i = 0; i < definitionTags.size(); i++) {
            final CompoundTag defTag = definitionTags.getCompound(i);
            final UUID oldId = defTag.hasUUID(PartDefinitionCodec.ID_TAG)
                    ? defTag.getUUID(PartDefinitionCodec.ID_TAG) : null;
            if (oldId == null || defMap.containsKey(oldId)) {
                continue;
            }
            try {
                final PartDefinitionCodec.ImportResult result =
                        PartDefinitionCodec.importDefinition(level, defTag);
                if (result == null) {
                    continue;
                }
                defMap.put(oldId, result.id());
                if (!result.remap().isEmpty()) {
                    internalIdMap.putAll(result.remap());
                }
                defsChanged |= result.changed();
            } catch (final RuntimeException e) {
                SablestopNow.LOGGER.warn("[blueprint-model] import definition {} failed: {}",
                        oldId, e.toString());
            }
        }

        // 2) 逐个 body：重映射实例/操作/配合并写回实例表/配合表。
        final ListTag bodies = sidecar.getList(ModelBlueprintNbt.BODIES_TAG, Tag.TAG_COMPOUND);
        int restored = 0;
        for (int i = 0; i < bodies.size(); i++) {
            final CompoundTag bodyTag = bodies.getCompound(i);
            PlacedBody placed = null;
            try {
                placed = resolver.resolve(bodyTag);
            } catch (final RuntimeException e) {
                SablestopNow.LOGGER.warn("[blueprint-model] body resolver failed: {}", e.toString());
            }
            if (placed == null || placed.body() == null) {
                continue;
            }
            try {
                final double[] delta = plotDelta(level, bodyTag, placed);
                final CompoundTag remapped = ModelBlueprintNbt.remapV2Body(
                        bodyTag, placed.body(), delta[0], delta[1], delta[2],
                        defMap, internalIdMap, UUID::randomUUID);
                if (applyV2Body(level, remapped, placed.body())) {
                    restored++;
                    SolidCollisionService.markDirty(level, placed.body());
                }
            } catch (final RuntimeException e) {
                SablestopNow.LOGGER.warn("[blueprint-model] apply v2 body {} failed: {}",
                        placed.body(), e.toString());
            }
        }
        if (restored > 0 || defsChanged) {
            PartLibraryService.broadcastAll(level);
            AssemblyMateNetworking.broadcast(level);
            SablestopNow.LOGGER.info(
                    "[blueprint-model] restored {} v2 body(s), {} definition(s) in {}",
                    restored, defMap.size(), level.dimension().location());
        }
        return restored;
    }

    private static boolean applyV2Body(final ServerLevel level, final CompoundTag bodyTag,
                                       final UUID bodyId) {
        final PartInstanceData data = PartInstanceData.get(level);
        boolean any = false;

        final ListTag instances = bodyTag.getList(ModelBlueprintNbt.INSTANCES_TAG,
                Tag.TAG_COMPOUND);
        for (int i = 0; i < instances.size(); i++) {
            final PartInstance instance = PartInstance.load(instances.getCompound(i));
            if (instance != null && bodyId.equals(instance.bodyId())) {
                data.put(instance);
                any = true;
            }
        }
        final ListTag operations = bodyTag.getList(ModelBlueprintNbt.OPERATIONS_TAG,
                Tag.TAG_COMPOUND);
        for (int i = 0; i < operations.size(); i++) {
            final PartOperation operation = PartOperation.load(operations.getCompound(i));
            if (operation != null && bodyId.equals(operation.bodyId())) {
                data.putOperation(operation);
                any = true;
            }
        }
        if (any) {
            data.recomputeDrivenTransforms();
        }

        final AssemblyMateData mateData = AssemblyMateData.get(level);
        final ListTag mates = bodyTag.getList(ModelBlueprintNbt.MATES_TAG, Tag.TAG_COMPOUND);
        int nextNo = mateData.nextNumber(bodyId);
        final List<AssemblyMate> loadedMates = new ArrayList<>();
        for (int i = 0; i < mates.size(); i++) {
            final AssemblyMate mate = AssemblyMate.load(mates.getCompound(i));
            if (mate == null || !bodyId.equals(mate.bodyId())) {
                continue;
            }
            // 端点实例必须真的属于该 body（防止坏数据/缺定义留下悬空配合）。
            if (mate.a().isPart() && data.byId(mate.a().part().instanceId()) == null) {
                continue;
            }
            if (mate.b().isPart() && data.byId(mate.b().part().instanceId()) == null) {
                continue;
            }
            final AssemblyMate numbered = mate.number() > 0
                    ? mate : mate.withNumber(nextNo++);
            loadedMates.add(numbered);
            any = true;
        }
        for (final AssemblyMate mate : loadedMates) {
            mateData.put(mate);
        }
        if (!loadedMates.isEmpty()) {
            AssemblyMateService.pruneDangling(level, bodyId);
            AssemblyMateService.solveAndApply(level, bodyId);
        }
        return any;
    }

    private static double[] plotDelta(final ServerLevel level, final CompoundTag bodyTag,
                                      final PlacedBody placed) {
        BlockPos sourceOrigin = readOrigin(bodyTag);
        if (sourceOrigin == null && bodyTag.hasUUID(ModelBlueprintNbt.SOURCE_TAG)) {
            sourceOrigin = plotOrigin(findSubLevel(level,
                    bodyTag.getUUID(ModelBlueprintNbt.SOURCE_TAG)));
            if (sourceOrigin != null) {
                SablestopNow.LOGGER.info(
                        "[blueprint-model] legacy sidecar: recovered source origin {} for body {}",
                        sourceOrigin, placed.body());
            }
        }
        final BlockPos placedOrigin = placed.origin();
        if (sourceOrigin == null || placedOrigin == null) {
            SablestopNow.LOGGER.warn(
                    "[blueprint-model] body {} has no source/placed plot origin; coordinates may be stale",
                    placed.body());
            return new double[]{0.0, 0.0, 0.0};
        }
        return new double[]{
                placedOrigin.getX() - sourceOrigin.getX(),
                placedOrigin.getY() - sourceOrigin.getY(),
                placedOrigin.getZ() - sourceOrigin.getZ()};
    }

    // ================================================================
    // v1 兼容
    // ================================================================

    private static int restoreV1(final ServerLevel level, final CompoundTag sidecar,
                                 final BodyResolver resolver) {
        final ListTag bodies = sidecar.getList(ModelBlueprintNbt.BODIES_TAG, Tag.TAG_COMPOUND);
        int restored = 0;
        for (int i = 0; i < bodies.size(); i++) {
            final CompoundTag bodyTag = bodies.getCompound(i);
            PlacedBody placed = null;
            try {
                placed = resolver.resolve(bodyTag);
            } catch (final RuntimeException e) {
                SablestopNow.LOGGER.warn("[blueprint-model] body resolver failed: {}", e.toString());
            }
            if (placed == null || placed.body() == null) {
                continue;
            }
            try {
                final double[] d = plotDelta(level, bodyTag, placed);
                // 老 v1 模型坐标是源 plot 的绝对局部坐标：先平移，再换新 UUID/owner。
                final CompoundTag translated = ModelBlueprintNbt.translate(bodyTag, d[0], d[1], d[2]);
                final UUID legacyDefId = UUID.randomUUID();
                final CompoundTag remapped = ModelBlueprintNbt.remap(
                        translated, legacyDefId, UUID::randomUUID);
                final String defName = PartDefinition.defaultName(legacyDefId);
                PartDefinitionData.get(level).put(PartDefinition.create(legacyDefId, defName));
                if (applyV1Content(level, remapped)) {
                    final PartInstance instance = PartInstanceData.get(level)
                            .ensureDefaultInstance(placed.body(), legacyDefId, defName);
                    if (instance != null) {
                        try {
                            refreshAnimationGroups(level, legacyDefId);
                        } catch (final RuntimeException e) {
                            SablestopNow.LOGGER.warn(
                                    "[blueprint-model] refresh animations for legacy definition {} failed: {}",
                                    legacyDefId, e.toString());
                        }
                        restored++;
                        SolidCollisionService.markDirty(level, placed.body());
                    }
                }
            } catch (final RuntimeException e) {
                SablestopNow.LOGGER.warn("[blueprint-model] apply v1 body {} failed: {}",
                        placed.body(), e.toString());
            }
        }
        if (restored > 0) {
            PartLibraryService.broadcastAll(level);
            SablestopNow.LOGGER.info("[blueprint-model] restored {} legacy v1 body(s) in {}",
                    restored, level.dimension().location());
        }
        return restored;
    }

    /** 把已重映射的 v1 body 快照写入全局数据表（owner 已是新的 legacy 定义 id）。 */
    private static boolean applyV1Content(final ServerLevel level, final CompoundTag bodyTag) {
        boolean changed = false;
        final ListTag sketches = bodyTag.getList(ModelBlueprintNbt.SKETCHES_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < sketches.size(); i++) {
            final Sketch sketch = SketchData.readSketch(sketches.getCompound(i));
            if (sketch != null) {
                SketchData.get(level).put(sketch);
                changed = true;
            }
        }
        final ListTag solids = bodyTag.getList(ModelBlueprintNbt.SOLIDS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < solids.size(); i++) {
            final Solid solid = SolidData.readSolid(solids.getCompound(i));
            if (solid != null) {
                SolidData.get(level).put(solid);
                changed = true;
            }
        }
        final CompoundTag topoTag = bodyTag.getCompound(ModelBlueprintNbt.TOPO_TAG);
        if (!topoTag.isEmpty()) {
            final CompoundTag converted = new CompoundTag();
            converted.put(PartDefinitionCodec.TOPO_REFS_TAG,
                    topoTag.getList("refs", Tag.TAG_COMPOUND));
            converted.put(PartDefinitionCodec.TOPO_FILLETS_TAG,
                    topoTag.getList("fillets", Tag.TAG_COMPOUND));
            PartDefinitionCodec.applyTopo(level, converted);
            changed = true;
        }
        final ListTag animations = bodyTag.getList(ModelBlueprintNbt.ANIMATIONS_TAG,
                Tag.TAG_COMPOUND);
        for (int i = 0; i < animations.size(); i++) {
            final Animation animation = AnimationData.readAnimation(animations.getCompound(i));
            if (animation != null) {
                AnimationData.get(level).put(animation);
                changed = true;
            }
        }
        return changed;
    }

    // ================================================================
    // 工具
    // ================================================================

    @Nullable
    private static BlockPos readOrigin(final CompoundTag bodyTag) {
        if (!bodyTag.contains(ModelBlueprintNbt.ORIGIN_TAG, Tag.TAG_INT_ARRAY)) {
            return null;
        }
        final int[] origin = bodyTag.getIntArray(ModelBlueprintNbt.ORIGIN_TAG);
        return origin.length >= 3 ? new BlockPos(origin[0], origin[1], origin[2]) : null;
    }

    /** 子结构 plot 的存储原点（block 最小坐标），用于蓝图放置后平移模型。 */
    @Nullable
    public static BlockPos plotOrigin(@Nullable final ServerSubLevel sub) {
        if (sub == null) {
            return null;
        }
        try {
            final var bounds = sub.getPlot().getBoundingBox();
            return new BlockPos(bounds.minX(), bounds.minY(), bounds.minZ());
        } catch (final RuntimeException e) {
            return null;
        }
    }

    @Nullable
    private static ServerSubLevel findSubLevel(final ServerLevel level, final UUID body) {
        try {
            final SubLevelContainer container = SubLevelContainer.getContainer(level);
            if (container == null) {
                return null;
            }
            final var sub = container.getSubLevel(body);
            return sub instanceof ServerSubLevel server ? server : null;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /**
     * v1 模型整体平移后，动画组引用的指纹/bbox/anchor 必须按新几何重算（v2 定义不平移，无需重算）。
     */
    private static void refreshAnimationGroups(final ServerLevel level, final UUID partId) {
        final List<Animation> animations = AnimationData.get(level).ofPart(partId);
        if (animations.isEmpty()) {
            return;
        }
        final List<Solid> solids = SolidData.get(level).ofPart(partId);
        if (solids.isEmpty()) {
            return;
        }
        final List<Sketch> sketches = SketchData.get(level).ofPart(partId);
        final List<Solid.Placed> placed = GeometryRuntime.backend().placeAll(solids, sketches);
        if (placed.isEmpty()) {
            return;
        }
        final com.ovo.sablestopnow.anim.ModelGroups.Body groups =
                com.ovo.sablestopnow.anim.ModelGroups.build(placed);
        int changed = 0;
        for (final Animation animation : animations) {
            final List<AnimGroupRef> oldRefs = animation.groups();
            if (oldRefs.isEmpty()) {
                continue;
            }
            final List<AnimGroupRef> newRefs = new ArrayList<>(oldRefs.size());
            boolean dirty = false;
            for (final AnimGroupRef ref : oldRefs) {
                final com.ovo.sablestopnow.anim.ModelGroups.Component match =
                        matchGroup(groups, ref);
                if (match == null) {
                    newRefs.add(ref);
                    continue;
                }
                newRefs.add(new AnimGroupRef(match.fingerprint(), match.tris(),
                        match.bbox(), match.featureIds(), match.centroid()));
                if (match.fingerprint() != ref.fingerprint()) {
                    dirty = true;
                }
            }
            if (dirty) {
                AnimationData.get(level).put(animation.withGroups(newRefs));
                changed++;
            }
        }
        if (changed > 0) {
            SablestopNow.LOGGER.info(
                    "[blueprint-model] refreshed {} animation(s) after translating definition {}",
                    changed, partId);
        }
    }

    @Nullable
    private static com.ovo.sablestopnow.anim.ModelGroups.Component matchGroup(
            final com.ovo.sablestopnow.anim.ModelGroups.Body groups, final AnimGroupRef ref) {
        com.ovo.sablestopnow.anim.ModelGroups.Component fallback = null;
        double best = Double.MAX_VALUE;
        for (final com.ovo.sablestopnow.anim.ModelGroups.Component component
                : groups.components()) {
            if (component.tris() != ref.tris()) {
                continue;
            }
            final double distance = bboxDistance(component.bbox(), ref.bbox());
            if (distance <= 0.02) {
                return component;
            }
            boolean sharesFeature = false;
            for (final UUID feature : ref.featureIds()) {
                if (component.featureIds().contains(feature)) {
                    sharesFeature = true;
                    break;
                }
            }
            if (sharesFeature && distance < best) {
                best = distance;
                fallback = component;
            }
        }
        return best <= 1.0 ? fallback : null;
    }

    private static double bboxDistance(final double[] a, final double[] b) {
        if (a == null || b == null || a.length < 6 || b.length < 6) {
            return Double.MAX_VALUE;
        }
        double d = 0.0;
        for (int i = 0; i < 6; i++) {
            d = Math.max(d, Math.abs(a[i] - b[i]));
        }
        return d;
    }
}
