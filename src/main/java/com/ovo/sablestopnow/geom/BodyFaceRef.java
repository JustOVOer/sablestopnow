package com.ovo.sablestopnow.geom;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.UUID;

/**
 * 物理结构上的通用方块面/棱/点参考（plot 局部描述）。
 *
 * <p>从旧配合参考中抽出，供模型拾取、草图选面、“正视此面”和新配合共用的
 * 基础几何类型；不包含任何配合类型/约束求解概念。
 */
public record BodyFaceRef(
        UUID body,
        BodyFaceKind kind,
        @Nullable BlockPos block,
        @Nullable Direction face,
        int feature,
        int axis,
        @Nullable AABB box) {

    public static final AABB FULL_BOX = new AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0);

    public static Vector3d faceU(final Direction face) {
        return switch (face.getAxis()) {
            case X -> new Vector3d(0, 0, 1);
            case Y -> new Vector3d(1, 0, 0);
            case Z -> new Vector3d(1, 0, 0);
        };
    }

    public static Vector3d faceV(final Direction face) {
        return switch (face.getAxis()) {
            case X -> new Vector3d(0, 1, 0);
            case Y -> new Vector3d(0, 0, 1);
            case Z -> new Vector3d(0, 1, 0);
        };
    }

    public static double extentOf(final AABB box, final Vector3d dir) {
        return Math.abs(dir.x) * box.getXsize() + Math.abs(dir.y) * box.getYsize()
                + Math.abs(dir.z) * box.getZsize();
    }

    public static Vector3d faceCenter(final BlockPos block, final Direction face) {
        return faceCenter(block, face, FULL_BOX);
    }

    public static Vector3d faceCenter(final BlockPos block, final Direction face, final AABB box) {
        return new Vector3d(
                block.getX() + axisCenter(box.minX, box.maxX, face.getStepX()),
                block.getY() + axisCenter(box.minY, box.maxY, face.getStepY()),
                block.getZ() + axisCenter(box.minZ, box.maxZ, face.getStepZ()));
    }

    private static double axisCenter(final double min, final double max, final int step) {
        if (step > 0) {
            return max;
        }
        if (step < 0) {
            return min;
        }
        return (min + max) * 0.5;
    }

    public static Vector3d faceCorner(final BlockPos block, final Direction face, final int index) {
        return faceCorner(block, face, index, FULL_BOX);
    }

    public static Vector3d faceCorner(final BlockPos block, final Direction face, final int index,
                                      final AABB box) {
        final Vector3d center = faceCenter(block, face, box);
        final Vector3d u = faceU(face);
        final Vector3d v = faceV(face);
        final double su = ((index & 1) == 0 ? -0.5 : 0.5) * extentOf(box, u);
        final double sv = ((index & 2) == 0 ? -0.5 : 0.5) * extentOf(box, v);
        return center.fma(su, u).fma(sv, v);
    }

    public static Vector3d faceEdgeMidpoint(final BlockPos block, final Direction face,
                                            final int index) {
        return faceEdgeMidpoint(block, face, index, FULL_BOX);
    }

    public static Vector3d faceEdgeMidpoint(final BlockPos block, final Direction face,
                                            final int index, final AABB box) {
        final int[] ring = {0, 1, 3, 2};
        final Vector3d a = faceCorner(block, face, ring[index & 3], box);
        final Vector3d b = faceCorner(block, face, ring[(index + 1) & 3], box);
        return a.add(b).mul(0.5);
    }

    public static Vector3d faceEdgeDirection(final Direction face, final int index) {
        final Vector3d u = faceU(face);
        final Vector3d v = faceV(face);
        return switch (index & 3) {
            case 0 -> new Vector3d(u);
            case 1 -> new Vector3d(v);
            case 2 -> new Vector3d(u).negate();
            default -> new Vector3d(v).negate();
        };
    }

    public static BodyFaceRef block(final UUID body, final BodyFaceKind kind, final BlockPos block,
                                    final Direction face, final int feature) {
        return block(body, kind, block, face, feature, null);
    }

    public static BodyFaceRef block(final UUID body, final BodyFaceKind kind, final BlockPos block,
                                    final Direction face, final int feature,
                                    @Nullable final AABB box) {
        return new BodyFaceRef(body, kind, block.immutable(), face, feature, -1, box);
    }

    public static BodyFaceRef center(final UUID body) {
        return new BodyFaceRef(body, BodyFaceKind.BODY_CENTER, null, null, -1, -1, null);
    }

    public static BodyFaceRef axis(final UUID body, final int axis) {
        return new BodyFaceRef(body, BodyFaceKind.BODY_AXIS, null, null, -1, axis, null);
    }

    public static BodyFaceRef plane(final UUID body, final int axis) {
        return new BodyFaceRef(body, BodyFaceKind.BODY_PLANE, null, null, -1, axis, null);
    }

    public AABB boxOrDefault() {
        return this.box == null ? FULL_BOX : this.box;
    }

    public boolean isWellFormed() {
        if (this.kind.isBlockLevel()) {
            return this.block != null && this.face != null;
        }
        return true;
    }

    public boolean hasDirection() {
        return this.kind.hasDirection();
    }

    public boolean sameBody(final BodyFaceRef other) {
        return this.body.equals(other.body);
    }

    public String describe() {
        return switch (this.kind) {
            case VERTEX -> "vertex@" + this.block + "#" + this.feature;
            case EDGE -> "edge@" + this.block + "#" + this.feature;
            case EDGE_CENTER -> "edgeCenter@" + this.block + "#" + this.feature;
            case FACE -> "face@" + this.block + "/" + (this.face == null ? "?" : this.face.getName());
            case FACE_CENTER -> "faceCenter@" + this.block + "/"
                    + (this.face == null ? "?" : this.face.getName());
            case BODY_CENTER -> "center";
            case BODY_AXIS -> "axis" + this.axis;
            case BODY_PLANE -> "plane" + this.axis;
        };
    }
}
