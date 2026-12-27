package com.ovo.sablestopnow.part;

import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationData;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchData;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import com.ovo.sablestopnow.sketch.TopoData;
import com.ovo.sablestopnow.sketch.TopoRef;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 零件定义的内容交换层（P6）：导入导出文件与蓝图 v2 共用同一套序列化/内容 hash/副本重映射。
 *
 * <p>定义内容标签（{@code definition tag}）布局：
 * <pre>
 * id           UUID       定义唯一编号
 * name         String     显示名（不参与内容 hash）
 * favorites    [ {id, name, features[]} ]
 * sketches     [ SketchData.writeSketch ]
 * solids       [ SolidData.writeSolid ]
 * animations   [ AnimationData.writeAnimation ]
 * topo         { refs: [...], fillets: [...] }
 * </pre>
 *
 * <p>内容 hash 忽略定义根 id / 名称，并剥离各子记录里的 owner {@code body} 字段；
 * 内部草图/特征/动画/拓扑/收藏夹 id 属于内容（复制定义后会换新 id，因此 hash 不同）。
 * 所有列表按内部 id 排序、NBT 键按字典序编码，保证同一内容不受保存顺序影响。
 */
public final class PartDefinitionCodec {

    public static final int FILE_FORMAT = 1;

    public static final String FORMAT_TAG = "format";
    public static final String HASH_TAG = "hash";
    public static final String ID_TAG = "id";
    public static final String NAME_TAG = "name";
    public static final String FAVORITES_TAG = "favorites";
    public static final String SKETCHES_TAG = "sketches";
    public static final String SOLIDS_TAG = "solids";
    public static final String TOPO_TAG = "topo";
    public static final String ANIMATIONS_TAG = "animations";
    public static final String TOPO_REFS_TAG = "refs";
    public static final String TOPO_FILLETS_TAG = "fillets";

    private PartDefinitionCodec() {
    }

    /** 复制重映射结果：新标签 + 新定义 id + 名称 + 旧 UUID → 新 UUID 映射。 */
    public record CopyResult(CompoundTag tag, UUID id, String name, Map<UUID, UUID> remap) {
    }

    /** 导入结果：新/复用的定义 id、最终名称、提示 key、是否复用/复制、内部 id 映射。 */
    public record ImportResult(UUID id, String name, String messageKey,
                               boolean reused, boolean copied,
                               Map<UUID, UUID> remap, boolean changed) {
    }

    // ================================================================
    // 抓取 / 写回
    // ================================================================

    /** 把一个定义的完整内容抓成可交换标签（导入导出文件与蓝图 v2 的定义项）。 */
    public static CompoundTag capture(final ServerLevel level, final UUID partId) {
        final CompoundTag out = new CompoundTag();
        if (level == null || partId == null) {
            return out;
        }
        final PartDefinition def = PartDefinitionData.get(level).byId(partId);
        if (def == null) {
            return out;
        }
        out.putUUID(ID_TAG, def.id());
        out.putString(NAME_TAG, def.name());
        final ListTag favorites = new ListTag();
        for (final PartFavorite favorite : def.favorites()) {
            favorites.add(favorite.save());
        }
        out.put(FAVORITES_TAG, favorites);

        final ListTag sketches = new ListTag();
        for (final Sketch sketch : SketchData.get(level).ofPart(partId)) {
            sketches.add(SketchData.writeSketch(sketch));
        }
        out.put(SKETCHES_TAG, sketches);

        final ListTag solids = new ListTag();
        final java.util.Set<UUID> solidIds = new java.util.HashSet<>();
        for (final Solid solid : SolidData.get(level).ofPart(partId)) {
            solids.add(SolidData.writeSolid(solid));
            solidIds.add(solid.id());
        }
        out.put(SOLIDS_TAG, solids);

        final ListTag animations = new ListTag();
        for (final Animation animation : AnimationData.get(level).ofPart(partId)) {
            animations.add(AnimationData.writeAnimation(animation));
        }
        out.put(ANIMATIONS_TAG, animations);
        out.put(TOPO_TAG, captureTopo(level, partId, solidIds));
        return out;
    }

    public static CompoundTag captureTopo(final ServerLevel level, final UUID partId,
                                          final java.util.Set<UUID> solidIds) {
        final ListTag topoRefs = new ListTag();
        final ListTag topoFillets = new ListTag();
        final TopoData topo = TopoData.get(level);
        for (final TopoRef ref : topo.refs().values()) {
            if (partId != null && partId.equals(ref.bodyId())) {
                topoRefs.add(writeTopoRef(ref));
            }
        }
        for (final Map.Entry<UUID, List<UUID>> entry : topo.filletEdges().entrySet()) {
            if (solidIds != null && solidIds.contains(entry.getKey())) {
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
        topoTag.put(TOPO_REFS_TAG, topoRefs);
        topoTag.put(TOPO_FILLETS_TAG, topoFillets);
        return topoTag;
    }

    /**
     * 把定义标签写回全局库。会先把所有子记录的 owner 字段强制改成 {@code targetId}。
     */
    public static boolean applyDefinitionTag(final ServerLevel level, final CompoundTag source,
                                             final UUID targetId, final String targetName) {
        if (level == null || source == null || source.isEmpty() || targetId == null) {
            return false;
        }
        final CompoundTag work = source.copy();
        forceOwner(work, targetId);
        work.putUUID(ID_TAG, targetId);
        if (targetName != null) {
            work.putString(NAME_TAG, targetName);
        }

        final List<PartFavorite> favorites = new ArrayList<>();
        final ListTag favTags = work.getList(FAVORITES_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < favTags.size(); i++) {
            final PartFavorite fav = PartFavorite.load(favTags.getCompound(i));
            if (fav != null) {
                favorites.add(fav);
            }
        }
        PartDefinitionData.get(level).put(new PartDefinition(targetId,
                targetName == null ? PartDefinition.defaultName(targetId) : targetName, favorites));

        final ListTag sketches = work.getList(SKETCHES_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < sketches.size(); i++) {
            final Sketch sketch = SketchData.readSketch(sketches.getCompound(i));
            if (sketch != null) {
                SketchData.get(level).put(sketch);
            }
        }
        final ListTag solids = work.getList(SOLIDS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < solids.size(); i++) {
            final Solid solid = SolidData.readSolid(solids.getCompound(i));
            if (solid != null) {
                SolidData.get(level).put(solid);
            }
        }
        final ListTag animations = work.getList(ANIMATIONS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < animations.size(); i++) {
            final Animation animation = AnimationData.readAnimation(animations.getCompound(i));
            if (animation != null) {
                AnimationData.get(level).put(animation);
            }
        }
        applyTopo(level, work.getCompound(TOPO_TAG));
        return true;
    }

    public static void applyTopo(final ServerLevel level, final CompoundTag topoTag) {
        if (topoTag == null || topoTag.isEmpty()) {
            return;
        }
        final TopoData topo = TopoData.get(level);
        final ListTag refs = topoTag.getList(TOPO_REFS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < refs.size(); i++) {
            final TopoRef ref = readTopoRef(refs.getCompound(i));
            if (ref != null) {
                topo.put(ref);
            }
        }
        final ListTag fillets = topoTag.getList(TOPO_FILLETS_TAG, Tag.TAG_COMPOUND);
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
            }
        }
    }

    // ================================================================
    // 内容 hash
    // ================================================================

    /** 计算定义内容的 SHA-256（忽略定义根 id/名称，并剥离子记录 owner body）。 */
    public static String contentHash(final CompoundTag source) {
        final CompoundTag canonical = canonicalContent(source);
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            digestTag(out, canonical);
        } catch (final IOException e) {
            // ByteArrayOutputStream 不会抛 IO；保留兜底
            return "";
        }
        try {
            final MessageDigest md = MessageDigest.getInstance("SHA-256");
            final byte[] digest = md.digest(bytes.toByteArray());
            final StringBuilder hex = new StringBuilder(digest.length * 2);
            for (final byte b : digest) {
                hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (final NoSuchAlgorithmException e) {
            return "";
        }
    }

    private static CompoundTag canonicalContent(final CompoundTag source) {
        final CompoundTag out = new CompoundTag();
        if (source == null) {
            return out;
        }
        out.put(FAVORITES_TAG, sortedList(source.getList(FAVORITES_TAG, Tag.TAG_COMPOUND), "id"));
        out.put(SKETCHES_TAG, sortedList(source.getList(SKETCHES_TAG, Tag.TAG_COMPOUND), "id"));
        out.put(SOLIDS_TAG, sortedList(source.getList(SOLIDS_TAG, Tag.TAG_COMPOUND), "id"));
        out.put(ANIMATIONS_TAG, sortedList(source.getList(ANIMATIONS_TAG, Tag.TAG_COMPOUND), "id"));
        final CompoundTag topo = source.getCompound(TOPO_TAG);
        final CompoundTag canonicalTopo = new CompoundTag();
        canonicalTopo.put(TOPO_REFS_TAG,
                sortedList(topo.getList(TOPO_REFS_TAG, Tag.TAG_COMPOUND), "id"));
        canonicalTopo.put(TOPO_FILLETS_TAG,
                sortedList(topo.getList(TOPO_FILLETS_TAG, Tag.TAG_COMPOUND), "fillet"));
        out.put(TOPO_TAG, canonicalTopo);
        return out;
    }

    private static ListTag sortedList(final ListTag source, final String idKey) {
        final List<CompoundTag> items = new ArrayList<>();
        for (int i = 0; i < source.size(); i++) {
            final CompoundTag entry = source.getCompound(i).copy();
            stripBodyDeep(entry);
            items.add(entry);
        }
        items.sort(Comparator.comparing(tag -> idKeyOf(tag, idKey)));
        final ListTag out = new ListTag();
        for (final CompoundTag item : items) {
            out.add(item);
        }
        return out;
    }

    private static String idKeyOf(final CompoundTag tag, final String key) {
        if (tag.hasUUID(key)) {
            final UUID id = tag.getUUID(key);
            if (id != null) {
                return id.toString();
            }
        }
        return tag.toString();
    }

    private static void stripBodyDeep(final Tag tag) {
        if (tag instanceof final CompoundTag compound) {
            compound.remove("body");
            for (final String key : new ArrayList<>(compound.getAllKeys())) {
                final Tag child = compound.get(key);
                if (child != null) {
                    stripBodyDeep(child);
                }
            }
        } else if (tag instanceof final ListTag list) {
            for (int i = 0; i < list.size(); i++) {
                stripBodyDeep(list.get(i));
            }
        }
    }

    private static void digestTag(final DataOutputStream out, final Tag tag) throws IOException {
        if (tag == null) {
            out.writeByte(0);
            return;
        }
        if (tag instanceof final CompoundTag compound) {
            out.writeByte(10);
            final List<String> keys = new ArrayList<>(compound.getAllKeys());
            keys.sort(String::compareTo);
            out.writeInt(keys.size());
            for (final String key : keys) {
                writeString(out, key);
                digestTag(out, compound.get(key));
            }
        } else if (tag instanceof final ListTag list) {
            out.writeByte(9);
            out.writeInt(list.size());
            for (int i = 0; i < list.size(); i++) {
                digestTag(out, list.get(i));
            }
        } else if (tag instanceof final ByteArrayTag array) {
            out.writeByte(7);
            final byte[] values = array.getAsByteArray();
            out.writeInt(values.length);
            out.write(values);
        } else if (tag instanceof final StringTag string) {
            out.writeByte(8);
            writeString(out, string.getAsString());
        } else if (tag instanceof final IntArrayTag array) {
            out.writeByte(11);
            final int[] values = array.getAsIntArray();
            out.writeInt(values.length);
            for (final int value : values) {
                out.writeInt(value);
            }
        } else if (tag instanceof final LongArrayTag array) {
            out.writeByte(12);
            final long[] values = array.getAsLongArray();
            out.writeInt(values.length);
            for (final long value : values) {
                out.writeLong(value);
            }
        } else if (tag instanceof final ByteTag value) {
            out.writeByte(1);
            out.writeByte(value.getAsByte());
        } else if (tag instanceof final ShortTag value) {
            out.writeByte(2);
            out.writeShort(value.getAsShort());
        } else if (tag instanceof final IntTag value) {
            out.writeByte(3);
            out.writeInt(value.getAsInt());
        } else if (tag instanceof final LongTag value) {
            out.writeByte(4);
            out.writeLong(value.getAsLong());
        } else if (tag instanceof final FloatTag value) {
            out.writeByte(5);
            out.writeInt(Float.floatToIntBits(value.getAsFloat()));
        } else if (tag instanceof final DoubleTag value) {
            out.writeByte(6);
            out.writeLong(Double.doubleToLongBits(value.getAsDouble()));
        } else {
            out.writeByte(0);
        }
    }

    private static void writeString(final DataOutputStream out, final String value) throws IOException {
        final byte[] bytes = (value == null ? "" : value).getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }

    // ================================================================
    // 复制 / 导入冲突规则
    // ================================================================

    /**
     * 把定义标签复制成新定义：根 id、所有内部 UUID、owner body 全部换新。
     * 名称由调用方决定（通常为 {@code <原名>-副本}）。
     */
    public static CopyResult copyForNewId(final CompoundTag source, final UUID oldId,
                                          final UUID newId, final String newName,
                                          final Supplier<UUID> allocator) {
        final CompoundTag out = source == null ? new CompoundTag() : source.copy();
        final Map<UUID, UUID> map = new LinkedHashMap<>();
        if (oldId != null) {
            map.put(oldId, newId);
        }
        collectInternalIds(out, map, allocator);
        PartNbtCopy.remapUuids(out, map);
        forceOwner(out, newId);
        out.putUUID(ID_TAG, newId);
        if (newName != null) {
            out.putString(NAME_TAG, newName);
        }
        return new CopyResult(out, newId, newName, map);
    }

    private static void collectInternalIds(final CompoundTag root,
                                           final Map<UUID, UUID> map,
                                           final Supplier<UUID> allocator) {
        final ListTag favorites = root.getList(FAVORITES_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < favorites.size(); i++) {
            final CompoundTag fav = favorites.getCompound(i);
            addId(map, allocator, fav, "id");
            addIdList(map, allocator, fav, "features");
        }
        final ListTag sketches = root.getList(SKETCHES_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < sketches.size(); i++) {
            addId(map, allocator, sketches.getCompound(i), "id");
        }
        final ListTag solids = root.getList(SOLIDS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < solids.size(); i++) {
            final CompoundTag solid = solids.getCompound(i);
            addId(map, allocator, solid, "id");
            addId(map, allocator, solid, "sketch");
            addId(map, allocator, solid, "srcSolid");
            addId(map, allocator, solid, "mirrorPlane");
            final ListTag edges = solid.getList("edges", Tag.TAG_COMPOUND);
            for (int k = 0; k < edges.size(); k++) {
                addId(map, allocator, edges.getCompound(k), "src");
            }
            addIdList(map, allocator, solid, "mirrorSources");
            addIdList(map, allocator, solid, "patternSources");
            addIdList(map, allocator, solid, "cloneSources");
        }
        final ListTag animations = root.getList(ANIMATIONS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < animations.size(); i++) {
            final CompoundTag animation = animations.getCompound(i);
            addId(map, allocator, animation, "id");
            final ListTag groups = animation.getList("groups", Tag.TAG_COMPOUND);
            for (int k = 0; k < groups.size(); k++) {
                addIdList(map, allocator, groups.getCompound(k), "features");
            }
            addIdList(map, allocator, animation, "triggers");
            addIdList(map, allocator, animation, "texts");
        }
        final CompoundTag topo = root.getCompound(TOPO_TAG);
        final ListTag refs = topo.getList(TOPO_REFS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < refs.size(); i++) {
            final CompoundTag ref = refs.getCompound(i);
            addId(map, allocator, ref, "id");
            addIdList(map, allocator, ref, "contrib");
        }
        final ListTag fillets = topo.getList(TOPO_FILLETS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < fillets.size(); i++) {
            final CompoundTag fillet = fillets.getCompound(i);
            addId(map, allocator, fillet, "fillet");
            addIdList(map, allocator, fillet, "edges");
        }
    }

    private static void addId(final Map<UUID, UUID> map, final Supplier<UUID> allocator,
                              final CompoundTag tag, final String key) {
        if (tag.hasUUID(key)) {
            final UUID old = tag.getUUID(key);
            if (old != null && !map.containsKey(old)) {
                map.put(old, allocator.get());
            }
        }
    }

    private static void addIdList(final Map<UUID, UUID> map, final Supplier<UUID> allocator,
                                  final CompoundTag tag, final String key) {
        final ListTag list = tag.getList(key, Tag.TAG_INT_ARRAY);
        for (int i = 0; i < list.size(); i++) {
            final UUID old = NbtUtils.loadUUID(list.get(i));
            if (old != null && !map.containsKey(old)) {
                map.put(old, allocator.get());
            }
        }
    }

    /** 强制所有子记录 owner 字段等于目标定义 id。 */
    public static void forceOwner(final CompoundTag tag, final UUID owner) {
        if (tag == null || owner == null) {
            return;
        }
        final ListTag sketches = tag.getList(SKETCHES_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < sketches.size(); i++) {
            sketches.getCompound(i).putUUID("body", owner);
        }
        final ListTag solids = tag.getList(SOLIDS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < solids.size(); i++) {
            solids.getCompound(i).putUUID("body", owner);
        }
        final ListTag animations = tag.getList(ANIMATIONS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < animations.size(); i++) {
            animations.getCompound(i).putUUID("body", owner);
        }
        final CompoundTag topo = tag.getCompound(TOPO_TAG);
        final ListTag refs = topo.getList(TOPO_REFS_TAG, Tag.TAG_COMPOUND);
        for (int i = 0; i < refs.size(); i++) {
            final CompoundTag ref = refs.getCompound(i);
            if (ref.contains("body")) {
                ref.putUUID("body", owner);
            }
        }
    }

    /**
     * 按 §7.1 的稳定编号 + hash/重名规则导入一个定义标签（文件导入或蓝图 v2）。
     *
     * @return null 表示标签无效；否则返回最终定义 id / 名称 / 状态 key
     */
    @Nullable
    public static ImportResult importDefinition(final ServerLevel level, final CompoundTag source) {
        if (level == null || source == null || source.isEmpty() || !source.hasUUID(ID_TAG)) {
            return null;
        }
        final UUID oldId = source.getUUID(ID_TAG);
        if (oldId == null) {
            return null;
        }
        final PartDefinitionData defs = PartDefinitionData.get(level);
        final String oldName = source.contains(NAME_TAG, Tag.TAG_STRING)
                && !source.getString(NAME_TAG).isBlank()
                ? source.getString(NAME_TAG).trim() : PartDefinition.defaultName(oldId);
        final String incomingHash = contentHash(source);
        final PartDefinition existing = defs.byId(oldId);
        if (existing != null) {
            final String existingHash = contentHash(capture(level, oldId));
            if (incomingHash.equals(existingHash)) {
                return new ImportResult(oldId, existing.name(), "part.file.import_reused",
                        true, false, Map.of(), false);
            }
            final UUID newId = UUID.randomUUID();
            final String newName = defs.copyName(oldName);
            final CopyResult copy = copyForNewId(source, oldId, newId, newName, UUID::randomUUID);
            applyDefinitionTag(level, copy.tag(), newId, newName);
            return new ImportResult(newId, newName, "part.file.import_copied",
                    false, true, copy.remap(), true);
        }
        final String finalName = defs.uniqueName(oldName, oldId);
        applyDefinitionTag(level, source, oldId, finalName);
        return new ImportResult(oldId, finalName, "part.file.imported",
                false, false, Map.of(), true);
    }

    // ================================================================
    // 拓扑引用 NBT
    // ================================================================

    public static CompoundTag writeTopoRef(final TopoRef ref) {
        final CompoundTag tag = new CompoundTag();
        tag.putUUID("id", ref.id());
        tag.putString("kind", ref.kind().name());
        if (ref.bodyId() != null) {
            tag.putUUID("body", ref.bodyId());
        }
        final ListTag geom = new ListTag();
        for (final double value : ref.geom()) {
            geom.add(DoubleTag.valueOf(value));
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
    public static TopoRef readTopoRef(final CompoundTag tag) {
        try {
            final UUID id = tag.getUUID("id");
            final TopoRef.Kind kind = TopoRef.Kind.valueOf(tag.getString("kind"));
            final UUID body = tag.hasUUID("body") ? tag.getUUID("body") : null;
            final ListTag geomTag = tag.getList("geom", Tag.TAG_DOUBLE);
            final double[] geom = new double[geomTag.size()];
            for (int i = 0; i < geomTag.size(); i++) {
                geom[i] = ((DoubleTag) geomTag.get(i)).getAsDouble();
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
