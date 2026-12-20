package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.Objects;
import java.util.UUID;

/**
 * 零件实例上的一个几何引用（§6.2）。
 *
 * <p>几何保存为定义局部描述，实例变换变化时自动跟随；{@code featureId} 指向来源
 * {@code Solid}，{@code fingerprint} 用于定义编辑后的严格重匹配：只有同 featureId
 * 且几何指纹一致才继续有效，否则标记失效等待重选，不按最近坐标静默换目标。
 */
public record PartGeomRef(UUID instanceId, UUID partId, UUID featureId,
                          MateGeom geom, String fingerprint, boolean valid) {

    public PartGeomRef {
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(partId, "partId");
        Objects.requireNonNull(featureId, "featureId");
        Objects.requireNonNull(geom, "geom");
        fingerprint = fingerprint == null || fingerprint.isBlank()
                ? geom.fingerprint() : fingerprint;
    }

    public PartGeomRef withValid(final boolean next) {
        return new PartGeomRef(instanceId, partId, featureId, geom, fingerprint, next);
    }

    public PartGeomRef withGeom(final MateGeom next, final boolean nextValid) {
        return new PartGeomRef(instanceId, partId, featureId, next, next.fingerprint(), nextValid);
    }

    public CompoundTag save() {
        final CompoundTag tag = new CompoundTag();
        tag.put("instance", NbtUtils.createUUID(instanceId));
        tag.put("part", NbtUtils.createUUID(partId));
        tag.put("feature", NbtUtils.createUUID(featureId));
        tag.put("geom", geom.save());
        tag.putString("fingerprint", fingerprint);
        tag.putBoolean("valid", valid);
        return tag;
    }

    @Nullable
    public static PartGeomRef load(final CompoundTag tag) {
        if (tag == null) {
            return null;
        }
        try {
            final UUID instance = NbtUtils.loadUUID(tag.get("instance"));
            final UUID part = NbtUtils.loadUUID(tag.get("part"));
            final UUID feature = NbtUtils.loadUUID(tag.get("feature"));
            final MateGeom geom = MateGeom.load(tag.getCompound("geom"));
            if (instance == null || part == null || feature == null || geom == null) {
                return null;
            }
            return new PartGeomRef(instance, part, feature, geom,
                    tag.getString("fingerprint"), !tag.contains("valid") || tag.getBoolean("valid"));
        } catch (final RuntimeException ignored) {
            return null;
        }
    }
}
