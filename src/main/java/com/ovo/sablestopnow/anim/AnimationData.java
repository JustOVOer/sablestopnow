package com.ovo.sablestopnow.anim;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 每个维度一份的**模型动画**存档（与 {@link com.ovo.sablestopnow.sketch.SolidData} 同模式）。
 *
 * <p>动画不是特征，不写进 `SolidData`；这里只存“怎么动 + 选中的组指纹 + 附件”。
 * 几何本身一律不存（每次现算），所以不会出现“存档里的形状和模型漂移”。
 */
public class AnimationData extends SavedData {

    /** 旧版按维度存储的文件 id，保留只读用于一次性迁移与备份。 */
    public static final String ID = "sablestopnow_animations";
    /** 全局零件库文件 id（Overworld DataStorage）。 */
    public static final String GLOBAL_ID = ID + "_global";

    private final Map<UUID, Animation> animations = new LinkedHashMap<>();

    public AnimationData() {
    }

    public static AnimationData get(final ServerLevel level) {
        return com.ovo.sablestopnow.part.PartStorage.global(level,
                new SavedData.Factory<>(AnimationData::new, AnimationData::load, null), GLOBAL_ID);
    }

    /** 旧数据迁移时按 id 合并：已存在则保留先到者。 */
    public boolean putIfAbsent(final Animation animation) {
        if (animation == null || this.animations.containsKey(animation.id())) {
            return false;
        }
        this.animations.put(animation.id(), animation);
        this.setDirty(true);
        return true;
    }

    public Map<UUID, Animation> all() {
        return this.animations;
    }

    public Animation byId(final UUID id) {
        return id == null ? null : this.animations.get(id);
    }

    public void put(final Animation animation) {
        if (animation != null) {
            this.animations.put(animation.id(), animation);
            this.setDirty(true);
        }
    }

    public boolean remove(final UUID id) {
        final boolean removed = this.animations.remove(id) != null;
        if (removed) {
            this.setDirty(true);
        }
        return removed;
    }

    /** 某个零件定义的动画，按显示顺序（order 升序）。 */
    public List<Animation> ofPart(final UUID partId) {
        final List<Animation> out = new ArrayList<>();
        for (final Animation animation : this.animations.values()) {
            if (animation.body().equals(partId)) {
                out.add(animation);
            }
        }
        out.sort(Comparator.comparingInt(Animation::order));
        return out;
    }

    /** 兼容旧调用名；新代码请用 {@link #ofPart(UUID)}。 */
    public List<Animation> ofBody(final UUID body) {
        return ofPart(body);
    }

    /** 下一個永久编号（删除不回收，避免“动画名跳号”）。 */
    public int nextNameNo(final UUID body) {
        int max = 0;
        for (final Animation animation : this.animations.values()) {
            if (animation.body().equals(body)) {
                max = Math.max(max, animation.nameNo());
            }
        }
        return max + 1;
    }

    /** 下一个显示顺序（追加到末尾）。 */
    public int nextOrder(final UUID body) {
        int max = 0;
        for (final Animation animation : this.animations.values()) {
            if (animation.body().equals(body)) {
                max = Math.max(max, animation.order());
            }
        }
        return max + 1;
    }

    /**
     * 上移/下移：只交换相邻两条的 `order`，`nameNo` 不动。
     *
     * @return true = 真的移动了
     */
    public boolean move(final UUID body, final UUID id, final boolean up) {
        final List<Animation> list = ofBody(body);
        final int index = indexOf(list, id);
        if (index < 0) {
            return false;
        }
        final int other = up ? index - 1 : index + 1;
        if (other < 0 || other >= list.size()) {
            return false;
        }
        final Animation a = list.get(index);
        final Animation b = list.get(other);
        this.animations.put(a.id(), a.withOrder(b.order()));
        this.animations.put(b.id(), b.withOrder(a.order()));
        this.setDirty(true);
        return true;
    }

    private static int indexOf(final List<Animation> list, final UUID id) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    // ================================================================
    // NBT
    // ================================================================

    @Override
    public CompoundTag save(final CompoundTag tag, final HolderLookup.Provider registries) {
        final ListTag list = new ListTag();
        for (final Animation animation : this.animations.values()) {
            list.add(writeAnimation(animation));
        }
        tag.put("animations", list);
        return tag;
    }

    public static AnimationData load(final CompoundTag tag, final HolderLookup.Provider registries) {
        final AnimationData data = new AnimationData();
        if (tag == null) {
            return data;
        }
        final ListTag list = tag.getList("animations", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            try {
                final Animation animation = readAnimation(list.getCompound(i));
                if (animation != null) {
                    data.animations.put(animation.id(), animation);
                }
            } catch (final Throwable ignored) {
                // 坏记录逐条跳过（与 SolidData 一致）
            }
        }
        return data;
    }

    /** 供网络层复用（与 {@code SolidData.writeSolid} 同一模式）。 */
    public static CompoundTag writeAnimation(final Animation a) {
        final CompoundTag e = new CompoundTag();
        e.put("id", NbtUtils.createUUID(a.id()));
        e.put("body", NbtUtils.createUUID(a.body()));
        e.putInt("nameNo", a.nameNo());
        e.putInt("order", a.order());
        e.putBoolean("valid", a.valid());
        e.putDouble("savedT", a.savedT());
        e.putString("ccName", a.ccName());

        final ListTag groups = new ListTag();
        for (final AnimGroupRef g : a.groups()) {
            final CompoundTag ge = new CompoundTag();
            ge.putLong("fp", g.fingerprint());
            ge.putInt("tris", g.tris());
            ge.put("bbox", doubles(g.bbox()));
            ge.put("anchor", doubles(g.anchor()));
            final ListTag features = new ListTag();
            for (final UUID feature : g.featureIds()) {
                features.add(NbtUtils.createUUID(feature));
            }
            ge.put("features", features);
            groups.add(ge);
        }
        e.put("groups", groups);

        e.put("frame", doubles(a.frame()));
        e.putDouble("frx", a.frx());
        e.putDouble("fry", a.fry());
        e.putDouble("frz", a.frz());
        e.putDouble("ftx", a.ftx());
        e.putDouble("fty", a.fty());
        e.putDouble("ftz", a.ftz());
        e.putDouble("px", a.px());
        e.putDouble("py", a.py());
        e.putDouble("pz", a.pz());
        e.putDouble("rx", a.rx());
        e.putDouble("ry", a.ry());
        e.putDouble("rz", a.rz());
        e.putDouble("tx", a.tx());
        e.putDouble("ty", a.ty());
        e.putDouble("tz", a.tz());
        e.putDouble("sx", a.sx());
        e.putDouble("sy", a.sy());
        e.putDouble("sz", a.sz());
        e.putDouble("time12", a.time12());
        e.putDouble("time21", a.time21());
        e.putDouble("bx1", a.bx1());
        e.putDouble("by1", a.by1());
        e.putDouble("bx2", a.bx2());
        e.putDouble("by2", a.by2());
        e.putString("mode", a.mode().id());
        e.putString("input", a.input().id());
        e.putBoolean("output", a.output());
        e.putString("ch1", a.channelItem());
        e.putString("ch2", a.channelItem2());
        e.putString("chName", a.channelName());
        e.put("triggers", uuids(a.attachedTriggers()));
        e.put("texts", uuids(a.attachedTexts()));
        return e;
    }

    /** 供网络层复用；坏包返回 null。 */
    public static Animation readAnimation(final CompoundTag e) {
        if (e == null || !e.contains("id") || !e.contains("body")) {
            return null;
        }
        final UUID id = NbtUtils.loadUUID(e.get("id"));
        final UUID body = NbtUtils.loadUUID(e.get("body"));
        if (id == null || body == null) {
            return null;
        }
        final List<AnimGroupRef> groups = new ArrayList<>();
        final ListTag groupTags = e.getList("groups", Tag.TAG_COMPOUND);
        for (int i = 0; i < groupTags.size(); i++) {
            final CompoundTag ge = groupTags.getCompound(i);
            final List<UUID> features = new ArrayList<>();
            final ListTag featureTags = ge.getList("features", Tag.TAG_INT_ARRAY);
            for (int k = 0; k < featureTags.size(); k++) {
                try {
                    final UUID f = NbtUtils.loadUUID(featureTags.get(k));
                    if (f != null) {
                        features.add(f);
                    }
                } catch (final Throwable ignored) {
                    // 跳过坏 uuid
                }
            }
            groups.add(new AnimGroupRef(
                    ge.getLong("fp"), ge.getInt("tris"),
                    getDoubles(ge, "bbox", new double[6]),
                    features,
                    getDoubles(ge, "anchor", new double[3])));
        }
        return new Animation(
                id, body, e.getInt("nameNo"), e.getInt("order"), groups,
                e.getDouble("px"), e.getDouble("py"), e.getDouble("pz"),
                getDoubles(e, "frame", AnimationMath.IDENTITY_FRAME),
                e.getDouble("frx"), e.getDouble("fry"), e.getDouble("frz"),
                e.getDouble("ftx"), e.getDouble("fty"), e.getDouble("ftz"),
                e.getDouble("rx"), e.getDouble("ry"), e.getDouble("rz"),
                e.getDouble("tx"), e.getDouble("ty"), e.getDouble("tz"),
                e.getDouble("sx"), e.getDouble("sy"), e.getDouble("sz"),
                e.getDouble("time12"), e.getDouble("time21"),
                e.getDouble("bx1"), e.getDouble("by1"), e.getDouble("bx2"), e.getDouble("by2"),
                AnimationMode.fromId(e.getString("mode")),
                AnimationInput.fromId(e.getString("input")),
                e.getBoolean("output"),
                e.getString("ch1"), e.getString("ch2"), e.getString("chName"),
                loadUuids(e, "triggers"), loadUuids(e, "texts"),
                e.getBoolean("valid"), e.getDouble("savedT"), e.getString("ccName"));
    }

    private static ListTag doubles(final double[] values) {
        final ListTag out = new ListTag();
        if (values != null) {
            for (final double v : values) {
                out.add(DoubleTag.valueOf(v));
            }
        }
        return out;
    }

    private static double[] getDoubles(final CompoundTag tag, final String key, final double[] def) {
        if (tag == null || !tag.contains(key, Tag.TAG_LIST)) {
            return def.clone();
        }
        final ListTag list = tag.getList(key, Tag.TAG_DOUBLE);
        final double[] out = new double[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = list.getDouble(i);
        }
        return out;
    }

    private static ListTag uuids(final List<UUID> ids) {
        final ListTag out = new ListTag();
        if (ids != null) {
            for (final UUID id : ids) {
                out.add(NbtUtils.createUUID(id));
            }
        }
        return out;
    }

    private static List<UUID> loadUuids(final CompoundTag tag, final String key) {
        final List<UUID> out = new ArrayList<>();
        if (tag == null || !tag.contains(key, Tag.TAG_LIST)) {
            return out;
        }
        final ListTag list = tag.getList(key, Tag.TAG_INT_ARRAY);
        for (int i = 0; i < list.size(); i++) {
            try {
                final UUID id = NbtUtils.loadUUID(list.get(i));
                if (id != null) {
                    out.add(id);
                }
            } catch (final Throwable ignored) {
                // 跳过
            }
        }
        return out;
    }
}
