package com.ovo.sablestopnow.geom;

import com.ovo.sablestopnow.part.BodyGeomRef;
import com.ovo.sablestopnow.part.MateGeom;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;

/**
 * 把物理结构方块面（{@link BodyFaceRef} / {@link ModelPick.BoxHit}）转成
 * 新配合使用的纯数据引用 {@link BodyGeomRef}。
 */
public final class BodyMateGeometry {

    private BodyMateGeometry() {
    }

    public static BodyGeomRef faceRef(final ModelPick.BoxHit hit) {
        if (hit == null || hit.body() == null) {
            return null;
        }
        final BlockPos block = hit.baseBlock();
        final Direction face = hit.baseFace();
        final AABB box = hit.baseBox() == null ? BodyFaceRef.FULL_BOX : hit.baseBox();
        final BodyFaceRef ref = BodyFaceRef.block(hit.body().getUniqueId(),
                BodyFaceKind.FACE, block, face, -1,
                box.equals(BodyFaceRef.FULL_BOX) ? null : box);
        final MateGeom geom = geomOf(ref);
        if (geom == null) {
            return null;
        }
        return new BodyGeomRef(hit.body().getUniqueId(), block.getX(), block.getY(), block.getZ(),
                face.getName(), -1, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ,
                geom);
    }

    public static MateGeom geomOf(final BodyFaceRef ref) {
        if (ref == null || ref.face() == null) {
            return null;
        }
        final AABB box = ref.boxOrDefault();
        final Direction face = ref.face();
        final Vector3d center = BodyFaceRef.faceCenter(ref.block(), face, box);
        final Vector3d normal = new Vector3d(face.getStepX(), face.getStepY(), face.getStepZ());
        final double halfU = BodyFaceRef.extentOf(box, BodyFaceRef.faceU(face)) * 0.5;
        final double halfV = BodyFaceRef.extentOf(box, BodyFaceRef.faceV(face)) * 0.5;
        final double half = Math.max(0.05, Math.max(halfU, halfV));
        return MateGeom.plane(center, normal, half);
    }
}
