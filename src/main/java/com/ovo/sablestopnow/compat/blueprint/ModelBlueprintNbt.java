package com.ovo.sablestopnow.compat.blueprint;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 蓝图模型 sidecar 的纯 NBT 层。
 *
 * <p>这一层刻意只碰 {@link CompoundTag}，不碰 {@code Sketch}/{@code Solid}
 * 之类的运行期对象：蓝图读回来时最先出问题的不是几何计算，而是
 * <b>旧 UUID 没换干净</b>——副本的草图/实体/圆角引用还指着原件。
 * 把“收集所有被引用的 UUID → 统一换新 → 写回所有引用点”做成一个
 * 可离线测试的纯函数，比在 Photomancy/Toolgun 的回调里各写一遍可靠。
 *
 * <p>本类由 {@code ModelBlueprintCodec} 调用；不依赖 Sable/Photomancy/
 * Toolgun，因此也可以被离线 harness 单独编译。
 */
public final class ModelBlueprintNbt {

    /** sidecar 版本。以后格式变了就加，不要原地改语义。 */
    public static final int FORMAT = 1;
    public static final String FORMAT_TAG = "format";
    public static final String BODIES_TAG = "bodies";
    public static final String SABLE_ID_TAG = "sable_id";
    public static final String BLUEPRINT_TAG = "blueprint";
    public static final String SOURCE_TAG = "source";
    public static final String SKETCHES_TAG = "sketches";
    public static final String SOLIDS_TAG = "solids";
    public static final String TOPO_TAG = "topo";
    public static final String ANIMATIONS_TAG = "animations";

    private ModelBlueprintNbt() {
    }

    /**
     * 复制一份 body 快照，并把其中所有模型 UUID 换成新值。
     *
     * <p>规则：
     * <ul>
     *   <li>{@code body} 字段统一改成 {@code newBody}；</li>
     *   <li>草图/实体/拓扑引用/动画/圆角/镜像/阵列/克隆/触发点引用的
     *       UUID 统一从 {@code idMap} 取新值；</li>
     *   <li>引用了一个没被收集到的 UUID（例如蓝图里只保存了部分特征）
     *       时也分配新 UUID——宁可让这条引用失效，也<b>不能</b>让它
     *       继续指向原模型，否则放第二份蓝图会把原件改坏。</li>
     * </ul>
     *
     * @param source   原始 body 快照
     * @param newBody  蓝图放置后新子结构的 UUID
     * @param allocator 新 UUID 分配器（正式代码用 {@link UUID#randomUUID()}，
     *                  离线测试可注入确定性分配器）
     * @return 重映射后的新快照
     */
    public static CompoundTag remap(final CompoundTag source, final UUID newBody,
                                    final Supplier<UUID> allocator) {
        if (source == null || newBody == null || allocator == null) {
            throw new IllegalArgumentException("model blueprint remap args");
        }
        final CompoundTag out = source.copy();
        final Map<UUID, UUID> ids = new HashMap<>();
        collectIds(out, ids);

        final Map<UUID, UUID> assigned = new HashMap<>();
        for (final UUID old : ids.keySet()) {
            final UUID fresh = allocator.get();
            assigned.put(old, fresh == null || fresh.equals(old) ? UUID.randomUUID() : fresh);
        }

        rewriteSketches(out, newBody, assigned, allocator);
        rewriteSolids(out, newBody, assigned, allocator);
        rewriteTopology(out, newBody, assigned, allocator);
        rewriteAnimations(out, newBody, assigned, allocator);
        return out;
    }

    /** 收集一个 body 快照里所有“应该换新”的 UUID（不含 body 本身）。 */
    private static void collectIds(final CompoundTag body, final Map<UUID, UUID> ids) {
        final ListTag sketches = body.getList(SKETCHES_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < sketches.size(); i++) {
            add(ids, sketches.getCompound(i), "id");
        }

        final ListTag solids = body.getList(SOLIDS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < solids.size(); i++) {
            final CompoundTag solid = solids.getCompound(i);
            add(ids, solid, "id");
            add(ids, solid, "sketch");
            add(ids, solid, "srcSolid");
            add(ids, solid, "mirrorPlane");
            final ListTag edges = solid.getList("edges", Tag.TAG_COMPOUND);
            for (int k = 0; k < edges.size(); k++) {
                add(ids, edges.getCompound(k), "src");
            }
            addList(ids, solid, "mirrorSources");
            addList(ids, solid, "patternSources");
            addList(ids, solid, "cloneSources");
        }

        final CompoundTag topo = body.getCompound(TOPO_TAG);
        final ListTag refs = topo.getList("refs", Tag.TAG_COMPOUND);
        for (int i = 0; i < refs.size(); i++) {
            final CompoundTag ref = refs.getCompound(i);
            add(ids, ref, "id");
            addList(ids, ref, "contrib");
        }
        final ListTag fillets = topo.getList("fillets", Tag.TAG_COMPOUND);
        for (int i = 0; i < fillets.size(); i++) {
            final CompoundTag fillet = fillets.getCompound(i);
            add(ids, fillet, "fillet");
            addList(ids, fillet, "edges");
        }

        final ListTag animations = body.getList(ANIMATIONS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < animations.size(); i++) {
            final CompoundTag animation = animations.getCompound(i);
            add(ids, animation, "id");
            final ListTag groups = animation.getList("groups", Tag.TAG_COMPOUND);
            for (int k = 0; k < groups.size(); k++) {
                addList(ids, groups.getCompound(k), "features");
            }
            addList(ids, animation, "triggers");
            addList(ids, animation, "texts");
        }
    }

    private static void rewriteSketches(final CompoundTag body, final UUID newBody,
                                        final Map<UUID, UUID> ids,
                                        final Supplier<UUID> allocator) {
        final ListTag sketches = body.getList(SKETCHES_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < sketches.size(); i++) {
            final CompoundTag sketch = sketches.getCompound(i);
            rewrite(ids, allocator, sketch, "id");
            sketch.putUUID("body", newBody);
        }
    }

    private static void rewriteSolids(final CompoundTag body, final UUID newBody,
                                      final Map<UUID, UUID> ids,
                                      final Supplier<UUID> allocator) {
        final ListTag solids = body.getList(SOLIDS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < solids.size(); i++) {
            final CompoundTag solid = solids.getCompound(i);
            rewrite(ids, allocator, solid, "id");
            solid.putUUID("body", newBody);
            rewrite(ids, allocator, solid, "sketch");
            rewrite(ids, allocator, solid, "srcSolid");
            rewrite(ids, allocator, solid, "mirrorPlane");
            final ListTag edges = solid.getList("edges", Tag.TAG_COMPOUND);
            for (int k = 0; k < edges.size(); k++) {
                rewrite(ids, allocator, edges.getCompound(k), "src");
            }
            rewriteList(ids, allocator, solid, "mirrorSources");
            rewriteList(ids, allocator, solid, "patternSources");
            rewriteList(ids, allocator, solid, "cloneSources");
        }
    }

    private static void rewriteTopology(final CompoundTag body, final UUID newBody,
                                        final Map<UUID, UUID> ids,
                                        final Supplier<UUID> allocator) {
        final CompoundTag topo = body.getCompound(TOPO_TAG);
        final ListTag refs = topo.getList("refs", Tag.TAG_COMPOUND);
        for (int i = 0; i < refs.size(); i++) {
            final CompoundTag ref = refs.getCompound(i);
            rewrite(ids, allocator, ref, "id");
            if (ref.contains("body")) {
                ref.putUUID("body", newBody);
            }
            rewriteList(ids, allocator, ref, "contrib");
        }
        final ListTag fillets = topo.getList("fillets", Tag.TAG_COMPOUND);
        for (int i = 0; i < fillets.size(); i++) {
            final CompoundTag fillet = fillets.getCompound(i);
            rewrite(ids, allocator, fillet, "fillet");
            rewriteList(ids, allocator, fillet, "edges");
        }
    }

    private static void rewriteAnimations(final CompoundTag body, final UUID newBody,
                                          final Map<UUID, UUID> ids,
                                          final Supplier<UUID> allocator) {
        final ListTag animations = body.getList(ANIMATIONS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < animations.size(); i++) {
            final CompoundTag animation = animations.getCompound(i);
            rewrite(ids, allocator, animation, "id");
            animation.putUUID("body", newBody);
            final ListTag groups = animation.getList("groups", Tag.TAG_COMPOUND);
            for (int k = 0; k < groups.size(); k++) {
                rewriteList(ids, allocator, groups.getCompound(k), "features");
            }
            rewriteList(ids, allocator, animation, "triggers");
            rewriteList(ids, allocator, animation, "texts");
        }
    }

    private static void add(final Map<UUID, UUID> ids, final CompoundTag tag,
                            final String key) {
        if (tag.hasUUID(key)) {
            ids.putIfAbsent(tag.getUUID(key), null);
        }
    }

    private static void addList(final Map<UUID, UUID> ids, final CompoundTag tag,
                                final String key) {
        final ListTag list = tag.getList(key, Tag.TAG_INT_ARRAY);
        for (int i = 0; i < list.size(); i++) {
            final UUID uuid = NbtUtils.loadUUID(list.get(i));
            if (uuid != null) {
                ids.putIfAbsent(uuid, null);
            }
        }
    }

    private static void rewrite(final Map<UUID, UUID> ids, final Supplier<UUID> allocator,
                                final CompoundTag tag, final String key) {
        if (!tag.hasUUID(key)) {
            return;
        }
        final UUID old = tag.getUUID(key);
        UUID fresh = ids.get(old);
        if (fresh == null) {
            fresh = allocator.get();
            if (fresh == null || fresh.equals(old)) {
                fresh = UUID.randomUUID();
            }
            ids.put(old, fresh);
        }
        tag.putUUID(key, fresh);
    }

    private static void rewriteList(final Map<UUID, UUID> ids, final Supplier<UUID> allocator,
                                    final CompoundTag tag, final String key) {
        final ListTag list = tag.getList(key, Tag.TAG_INT_ARRAY);
        for (int i = 0; i < list.size(); i++) {
            final UUID old = NbtUtils.loadUUID(list.get(i));
            if (old == null) {
                continue;
            }
            UUID fresh = ids.get(old);
            if (fresh == null) {
                fresh = allocator.get();
                if (fresh == null || fresh.equals(old)) {
                    fresh = UUID.randomUUID();
                }
                ids.put(old, fresh);
            }
            list.set(i, NbtUtils.createUUID(fresh));
        }
    }
}
