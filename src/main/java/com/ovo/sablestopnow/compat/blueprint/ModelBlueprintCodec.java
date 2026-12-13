package com.ovo.sablestopnow.compat.blueprint;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.anim.AnimGroupRef;
import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationData;
import com.ovo.sablestopnow.anim.AnimationNetworking;
import com.ovo.sablestopnow.anim.ModelGroups;
import com.ovo.sablestopnow.network.SketchNetworking;
import com.ovo.sablestopnow.network.SolidNetworking;
import com.ovo.sablestopnow.server.SolidCollisionService;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchData;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import com.ovo.sablestopnow.sketch.TopoData;
import com.ovo.sablestopnow.sketch.TopoRef;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 把本模组的参数化模型（草图 / 实体特征 / 拓扑引用 / 动画）装进蓝图，
 * 并在蓝图放置后挂到<b>新的</b>子结构 UUID 上。
 *
 * <h2>为什么蓝图 mod 原生带不走我们的模型</h2>
 * Photomancy 和 Toolgun 保存的是 Sable 子结构的<b>方块与方块实体</b>；
 * 我们的草图/实体是维度级 {@link SavedData}，按子结构 UUID 索引，
 * 不会出现在 plot NBT 里。没有 sidecar 时，蓝图打印出来只剩方块，
 * 模型树和碰撞全丢。
 *
 * <h2>为什么放置时必须换 UUID</h2>
 * 同一份蓝图可以打印很多次。若沿用原件 ID，第二份会覆盖第一份，
 * 或者更糟——副本里的圆角/镜像/阵列引用回原件，改一个副本会连带改原件。
 * {@link ModelBlueprintNbt#remap} 负责把所有引用换新；本类只负责
 * 从存档取数据、把重映射后的数据写回存档。
 *
 * <h2>sidecar 的边界</h2>
 * 只保存“模型”本身。配合（{@code MateData}）、耦合、施力点、所有权等
 * 是物理结构之间的关系，不是模型几何；它们由各自系统或蓝图 mod 处理，
 * 这里不复制，避免把外部结构的约束错误地复制到副本上。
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
     * 从源子结构抓取模型数据。
     *
     * @param level  源维度
     * @param frames 蓝图里选中的子结构帧
     * @return sidecar；没有任何模型数据时返回空 tag（调用方据此决定要不要写键）
     */
    public static CompoundTag capture(final ServerLevel level, final List<FrameRef> frames) {
        if (level == null || frames == null || frames.isEmpty()) {
            return new CompoundTag();
        }
        final ListTag bodies = new ListTag();
        final Set<UUID> seen = new HashSet<>();
        for (final FrameRef frame : frames) {
            if (frame == null || frame.sourceUuid() == null || !seen.add(frame.sourceUuid())) {
                continue;
            }
            try {
                final CompoundTag body = captureBody(level, frame);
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
        out.put(ModelBlueprintNbt.BODIES_TAG, bodies);
        return out;
    }

    @Nullable
    private static CompoundTag captureBody(final ServerLevel level, final FrameRef frame) {
        final UUID body = frame.sourceUuid();
        final ListTag sketches = new ListTag();
        for (final Sketch sketch : SketchData.get(level).ofBody(body)) {
            sketches.add(SketchData.writeSketch(sketch));
        }

        final ListTag solids = new ListTag();
        final Set<UUID> solidIds = new HashSet<>();
        for (final Solid solid : SolidData.get(level).ofBody(body)) {
            solids.add(SolidData.writeSolid(solid));
            solidIds.add(solid.id());
        }

        final ListTag topoRefs = new ListTag();
        final ListTag topoFillets = new ListTag();
        final TopoData topo = TopoData.get(level);
        for (final TopoRef ref : topo.refs().values()) {
            if (body.equals(ref.bodyId())) {
                topoRefs.add(writeTopoRef(ref));
            }
        }
        for (final Map.Entry<UUID, List<UUID>> entry : topo.filletEdges().entrySet()) {
            if (solidIds.contains(entry.getKey())) {
                final CompoundTag fillet = new CompoundTag();
                fillet.putUUID("fillet", entry.getKey());
                final ListTag edges = new ListTag();
                for (final UUID edge : entry.getValue()) {
                    edges.add(NbtUtils.createUUID(edge));
                }
                fillet.put("edges", edges);
                topoFillets.add(fillet);
            }
        }
        final CompoundTag topoTag = new CompoundTag();
        topoTag.put("refs", topoRefs);
        topoTag.put("fillets", topoFillets);

        final ListTag animations = new ListTag();
        for (final Animation animation : AnimationData.get(level).ofBody(body)) {
            animations.add(AnimationData.writeAnimation(animation));
        }

        if (sketches.isEmpty() && solids.isEmpty() && topoRefs.isEmpty()
                && animations.isEmpty()) {
            return null;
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
        out.put(ModelBlueprintNbt.SKETCHES_TAG, sketches);
        out.put(ModelBlueprintNbt.SOLIDS_TAG, solids);
        out.put(ModelBlueprintNbt.TOPO_TAG, topoTag);
        out.put(ModelBlueprintNbt.ANIMATIONS_TAG, animations);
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
        if (sidecar.getInt(ModelBlueprintNbt.FORMAT_TAG) != ModelBlueprintNbt.FORMAT) {
            SablestopNow.LOGGER.warn("[blueprint-model] unsupported sidecar format {}",
                    sidecar.getInt(ModelBlueprintNbt.FORMAT_TAG));
            return 0;
        }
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
                BlockPos sourceOrigin = readOrigin(bodyTag);
                if (sourceOrigin == null && bodyTag.hasUUID(ModelBlueprintNbt.SOURCE_TAG)) {
                    // 兼容 3a33d7c 之前保存的旧蓝图：它们还没有 origin 字段。
                    // 源结构若仍在当前维度，直接按它的 plot 原点补出来。
                    sourceOrigin = plotOrigin(findSubLevel(level,
                            bodyTag.getUUID(ModelBlueprintNbt.SOURCE_TAG)));
                    if (sourceOrigin != null) {
                        SablestopNow.LOGGER.info(
                                "[blueprint-model] legacy sidecar: recovered source origin {} for body {}",
                                sourceOrigin, placed.body());
                    }
                }
                final BlockPos placedOrigin = placed.origin();
                double dx = 0.0;
                double dy = 0.0;
                double dz = 0.0;
                if (sourceOrigin != null && placedOrigin != null) {
                    dx = placedOrigin.getX() - sourceOrigin.getX();
                    dy = placedOrigin.getY() - sourceOrigin.getY();
                    dz = placedOrigin.getZ() - sourceOrigin.getZ();
                } else {
                    SablestopNow.LOGGER.warn(
                            "[blueprint-model] body {} has no source/placed plot origin; model coordinates may be stale",
                            placed.body());
                }
                // 先平移到新 plot 的存储原点，再换新 UUID。顺序反了也不会错，
                // 但平移必须在写回存档之前。
                final CompoundTag translated = ModelBlueprintNbt.translate(bodyTag, dx, dy, dz);
                final CompoundTag remapped = ModelBlueprintNbt.remap(
                        translated, placed.body(), UUID::randomUUID);
                if (apply(level, remapped)) {
                    // 动画组引用存的是**几何指纹**（含 bbox/三角质心）。
                    // 模型整体平移后指纹必然变化；不重算的话客户端会判定
                    // “动画已失效”。这里按新几何重建并回写组引用。
                    try {
                        refreshAnimationGroups(level, placed.body());
                    } catch (final RuntimeException e) {
                        SablestopNow.LOGGER.warn(
                                "[blueprint-model] refresh animations for body {} failed: {}",
                                placed.body(), e.toString());
                    }
                    restored++;
                    // 蓝图先放方块、后补模型；模型碰撞必须在这里标记补建，
                    // 否则物理会停在“只有方块没有模型”的状态。
                    // 具体重建由服务端 tick 合并执行，避免一次放置多个 body 时卡 tick。
                    SolidCollisionService.markDirty(level, placed.body());
                }
            } catch (final RuntimeException e) {
                SablestopNow.LOGGER.warn("[blueprint-model] apply body {} failed: {}",
                        placed.body(), e.toString());
            }
        }
        if (restored > 0) {
            SketchNetworking.broadcast(level);
            SolidNetworking.broadcast(level);
            AnimationNetworking.broadcast(level);
            SablestopNow.LOGGER.info("[blueprint-model] restored {} model body(s) in {}",
                    restored, level.dimension().location());
        }
        return restored;
    }

    /** 把一个已重映射的 body 快照写入存档。返回是否写入了任何数据。 */
    private static boolean apply(final ServerLevel level, final CompoundTag bodyTag) {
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
        final ListTag refs = topoTag.getList("refs", Tag.TAG_COMPOUND);
        final TopoData topo = TopoData.get(level);
        for (int i = 0; i < refs.size(); i++) {
            final TopoRef ref = readTopoRef(refs.getCompound(i));
            if (ref != null) {
                topo.put(ref);
                changed = true;
            }
        }
        final ListTag fillets = topoTag.getList("fillets", Tag.TAG_COMPOUND);
        for (int i = 0; i < fillets.size(); i++) {
            final CompoundTag fillet = fillets.getCompound(i);
            if (!fillet.hasUUID("fillet")) {
                continue;
            }
            final List<UUID> edges = new ArrayList<>();
            final ListTag edgeTags = fillet.getList("edges", Tag.TAG_INT_ARRAY);
            for (int k = 0; k < edgeTags.size(); k++) {
                final UUID edge = NbtUtils.loadUUID(edgeTags.get(k));
                if (edge != null) {
                    edges.add(edge);
                }
            }
            if (!edges.isEmpty()) {
                topo.bindFillet(fillet.getUUID("fillet"), edges);
                changed = true;
            }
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
            final SubLevel sub = container.getSubLevel(body);
            return sub instanceof ServerSubLevel server ? server : null;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /**
     * 模型整体平移后，动画组引用的指纹/bbox/anchor 必须按新几何重算。
     *
     * <p>{@link AnimGroupRef#fingerprint()} 由「三角形数 + bbox + 三角质心」
     * 哈希得到；平移会让它变化，匹配不到就是 UI 上的“动画已失效”。
     * 这里用平移后的 bbox/tris/featureIds 把旧组重新对到新
     * {@link ModelGroups.Component}，再把指纹写回动画。
     */
    private static void refreshAnimationGroups(final ServerLevel level, final UUID body) {
        final List<Animation> animations = AnimationData.get(level).ofBody(body);
        if (animations.isEmpty()) {
            return;
        }
        final List<Solid> solids = SolidData.get(level).ofBody(body);
        if (solids.isEmpty()) {
            return;
        }
        final List<Sketch> sketches = new ArrayList<>(SketchData.get(level).all().values());
        final List<Solid.Placed> placed = Solid.placeAll(solids, sketches);
        if (placed.isEmpty()) {
            return;
        }
        final ModelGroups.Body groups = ModelGroups.build(placed);
        int changed = 0;
        for (final Animation animation : animations) {
            final List<AnimGroupRef> oldRefs = animation.groups();
            if (oldRefs.isEmpty()) {
                continue;
            }
            final List<AnimGroupRef> newRefs = new ArrayList<>(oldRefs.size());
            boolean dirty = false;
            for (final AnimGroupRef ref : oldRefs) {
                final ModelGroups.Component match = matchGroup(groups, ref);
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
                    "[blueprint-model] refreshed {} animation(s) after translating body {}",
                    changed, body);
        }
    }

    @Nullable
    private static ModelGroups.Component matchGroup(final ModelGroups.Body groups,
                                                    final AnimGroupRef ref) {
        ModelGroups.Component fallback = null;
        double best = Double.MAX_VALUE;
        for (final ModelGroups.Component component : groups.components()) {
            if (component.tris() != ref.tris()) {
                continue;
            }
            final double distance = bboxDistance(component.bbox(), ref.bbox());
            if (distance <= 0.02) {
                return component; // 平移后的 bbox 应当精确重合
            }
            // 同形组件可能有多个；用贡献特征 id 再确认一次。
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

    private static CompoundTag writeTopoRef(final TopoRef ref) {        final CompoundTag tag = new CompoundTag();
        tag.putUUID("id", ref.id());
        tag.putString("kind", ref.kind().name());
        if (ref.bodyId() != null) {
            tag.putUUID("body", ref.bodyId());
        }
        final ListTag geom = new ListTag();
        for (final double value : ref.geom()) {
            geom.add(net.minecraft.nbt.DoubleTag.valueOf(value));
        }
        tag.put("geom", geom);
        final ListTag contributors = new ListTag();
        for (final UUID contributor : ref.contributors()) {
            contributors.add(NbtUtils.createUUID(contributor));
        }
        tag.put("contrib", contributors);
        return tag;
    }

    @Nullable
    private static TopoRef readTopoRef(final CompoundTag tag) {
        try {
            final UUID id = tag.getUUID("id");
            final TopoRef.Kind kind = TopoRef.Kind.valueOf(tag.getString("kind"));
            final UUID body = tag.hasUUID("body") ? tag.getUUID("body") : null;
            final ListTag geomTag = tag.getList("geom", Tag.TAG_DOUBLE);
            final double[] geom = new double[geomTag.size()];
            for (int i = 0; i < geomTag.size(); i++) {
                geom[i] = ((net.minecraft.nbt.DoubleTag) geomTag.get(i)).getAsDouble();
            }
            final List<UUID> contributors = new ArrayList<>();
            final ListTag contribTag = tag.getList("contrib", Tag.TAG_INT_ARRAY);
            for (int i = 0; i < contribTag.size(); i++) {
                final UUID contributor = NbtUtils.loadUUID(contribTag.get(i));
                if (contributor != null) {
                    contributors.add(contributor);
                }
            }
            return new TopoRef(id, kind, body, contributors, geom);
        } catch (final RuntimeException e) {
            return null;
        }
    }
}
