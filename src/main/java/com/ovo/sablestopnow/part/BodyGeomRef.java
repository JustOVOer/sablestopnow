package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 物理结构（body）上的方块面参考（§6.2 的 BodyFaceRef 的纯数据形式）。
 *
 * <p>同时保留方块级描述（供诊断/重新定位）与解析后的 body plot 局部几何。
 */
public record BodyGeomRef(UUID bodyId, int blockX, int blockY, int blockZ,
                          String face, int feature,
                          double minX, double minY, double minZ,
                          double maxX, double maxY, double maxZ,
                          MateGeom geom) {

    public BodyGeomRef {
        Objects.requireNonNull(bodyId, "bodyId");
        Objects.requireNonNull(geom, "geom");
        face = face == null ? "" : face;
    }

    public CompoundTag save() {
        final CompoundTag tag = new CompoundTag();
        tag.put("body", NbtUtils.createUUID(bodyId));
        tag.putInt("bx", blockX);
        tag.putInt("by", blockY);
        tag.putInt("bz", blockZ);
        tag.putString("face", face);
        tag.putInt("feature", feature);
        tag.putDouble("minX", minX);
        tag.putDouble("minY", minY);
        tag.putDouble("minZ", minZ);
        tag.putDouble("maxX", maxX);
        tag.putDouble("maxY", maxY);
        tag.putDouble("maxZ", maxZ);
        tag.put("geom", geom.save());
        return tag;
    }

    @Nullable
    public static BodyGeomRef load(final CompoundTag tag) {
        if (tag == null) {
            return null;
        }
        try {
            final UUID body = NbtUtils.loadUUID(tag.get("body"));
            final MateGeom geom = MateGeom.load(tag.getCompound("geom"));
            if (body == null || geom == null) {
                return null;
            }
            return new BodyGeomRef(body, tag.getInt("bx"), tag.getInt("by"), tag.getInt("bz"),
                    tag.getString("face"), tag.getInt("feature"),
                    tag.getDouble("minX"), tag.getDouble("minY"), tag.getDouble("minZ"),
                    tag.getDouble("maxX"), tag.getDouble("maxY"), tag.getDouble("maxZ"),
                    geom);
        } catch (final RuntimeException ignored) {
            return null;
        }
    }

    public String describe() {
        return "body:" + bodyId.toString().substring(0, 8) + "/" + face
                + "@" + blockX + "," + blockY + "," + blockZ + " " + geom.describe();
    }
}
