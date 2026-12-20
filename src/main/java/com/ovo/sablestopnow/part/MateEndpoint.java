package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * 配合的一个端点：零件实例上的几何，或所在物理结构上的方块面。
 *
 * <p>两端不能同时是结构面；实例-实例必须是同 body 内不同实例。
 */
public record MateEndpoint(@Nullable PartGeomRef part, @Nullable BodyGeomRef body) {

    public MateEndpoint {
        if ((part == null) == (body == null)) {
            throw new IllegalArgumentException("MateEndpoint needs exactly one of part/body");
        }
    }

    public static MateEndpoint ofPart(final PartGeomRef part) {
        return new MateEndpoint(Objects.requireNonNull(part), null);
    }

    public static MateEndpoint ofBody(final BodyGeomRef body) {
        return new MateEndpoint(null, Objects.requireNonNull(body));
    }

    public boolean isPart() {
        return part != null;
    }

    public boolean isBody() {
        return body != null;
    }

    public MateGeom geom() {
        return part != null ? part.geom() : body.geom();
    }

    public CompoundTag save() {
        final CompoundTag tag = new CompoundTag();
        tag.putString("source", isPart() ? "part" : "body");
        tag.put("value", isPart() ? part.save() : body.save());
        return tag;
    }

    @Nullable
    public static MateEndpoint load(final CompoundTag tag) {
        if (tag == null) {
            return null;
        }
        try {
            final boolean part = !"body".equals(tag.getString("source"));
            if (part) {
                final PartGeomRef ref = PartGeomRef.load(tag.getCompound("value"));
                return ref == null ? null : ofPart(ref);
            }
            final BodyGeomRef ref = BodyGeomRef.load(tag.getCompound("value"));
            return ref == null ? null : ofBody(ref);
        } catch (final RuntimeException ignored) {
            return null;
        }
    }
}
