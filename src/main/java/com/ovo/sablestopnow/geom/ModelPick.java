package com.ovo.sablestopnow.geom;

import com.ovo.sablestopnow.client.model.ModelProperties;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.mixinterface.clip_overwrite.ClipContextExtension;
import dev.ryanhcode.sable.mixinterface.clip_overwrite.LevelPoseProviderExtension;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.List;
import java.util.UUID;

/**
 * 模型/草图通用的位姿感知方块面拾取与世界坐标换算。
 *
 * <p>从旧 {@code MateTargeting}/{@code MateFrames} 中抽出的非配合部分：
 * 只处理“射线命中物理结构的哪个方块/子碰撞盒/点棱面”，不包含配合类型、
 * 约束或关节。新代码应使用本类；旧配合包在 P5 删除。
 */
public final class ModelPick {

    private ModelPick() {
    }

    public static final double RAY_RANGE = 64.0;
    private static final double EDGE_ZONE = 0.375;
    private static final double CORNER_RADIUS = 0.28;
    private static final double CENTER_ZONE = 0.1875;
    private static final double MID_ZONE = 0.14;
    public static final int BODY_REF_COUNT = 7;

    public record Hit(SubLevel body, BlockPos baseBlock, Direction baseFace, Vec3 baseHit) {
    }

    public record BoxHit(SubLevel body, BlockPos baseBlock, Direction baseFace, Vec3 baseHit,
                         AABB baseBox) {
    }

    public record Resolved(Vector3d point, @Nullable Vector3d direction) {
    }

    public static List<AABB> boxesOf(final SubLevel body, final BlockPos pos) {
        final Level level = body.getLevel();
        if (level == null) {
            return List.of();
        }
        final net.minecraft.world.level.block.state.BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return List.of();
        }
        net.minecraft.world.phys.shapes.VoxelShape shape = state.getCollisionShape(level, pos);
        if (shape.isEmpty()) {
            shape = state.getShape(level, pos);
        }
        return shape.isEmpty() ? List.of() : shape.toAabbs();
    }

    public static AABB pickBox(final List<AABB> boxes, final Vec3 localHit) {
        AABB best = null;
        double bestDistance = Double.MAX_VALUE;
        for (final AABB box : boxes) {
            if (box.inflate(1.0e-3).contains(localHit)) {
                return box;
            }
            final double dx = localHit.x - Math.max(box.minX, Math.min(box.maxX, localHit.x));
            final double dy = localHit.y - Math.max(box.minY, Math.min(box.maxY, localHit.y));
            final double dz = localHit.z - Math.max(box.minZ, Math.min(box.maxZ, localHit.z));
            final double distance = dx * dx + dy * dy + dz * dz;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = box;
            }
        }
        return best == null ? BodyFaceRef.FULL_BOX : best;
    }

    public static BoxHit raycastFrom(final Vec3 from, final Vec3 direction, final double range) {
        Vec3 origin = from;
        double left = range;
        for (int attempt = 0; attempt < 12 && left > 0.05; attempt++) {
            final BlockHitResult hit = clipRaw(origin, origin.add(direction.scale(left)));
            if (hit == null || hit.getType() == HitResult.Type.MISS) {
                return null;
            }
            final SubLevel body = Sable.HELPER.getContainingClient(hit.getLocation());
            if (body != null && !body.isRemoved()) {
                if (ModelProperties.hidden(body.getUniqueId())) {
                    final Vec3 skip = hit.getLocation().add(direction.scale(0.01));
                    left -= skip.distanceTo(origin);
                    origin = skip;
                    continue;
                }
                return toBoxHit(body, hit);
            }
            final Vec3 next = hit.getLocation().add(direction.scale(0.01));
            left -= next.distanceTo(origin);
            origin = next;
        }
        return null;
    }

    public static BoxHit toBoxHit(final SubLevel body, final BlockHitResult hit) {
        final Direction face = hit.getDirection();
        final double eps = 1.0e-4;
        final BlockPos block = BlockPos.containing(hit.getLocation().subtract(
                face.getStepX() * eps, face.getStepY() * eps, face.getStepZ() * eps));
        final Vec3 local = hit.getLocation().subtract(block.getX(), block.getY(), block.getZ());
        final AABB box = pickBox(boxesOf(body, block), local);
        return new BoxHit(body, block, face, hit.getLocation(), box);
    }

    @Nullable
    public static BlockHitResult raycastWorld(final Vec3 from, final Vec3 direction,
                                              final double range) {
        if (from == null || direction == null || direction.lengthSqr() < 1.0e-12) {
            return null;
        }
        return clipRaw(from, from.add(direction.scale(range)));
    }

    @Nullable
    private static BlockHitResult clipRaw(final Vec3 from, final Vec3 to) {
        final Level level = Minecraft.getInstance().level;
        if (!(level instanceof final LevelPoseProviderExtension extension)) {
            return null;
        }
        final ClipContext context = new ClipContext(from, to, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, CollisionContext.empty());
        ((ClipContextExtension) (Object) context).sable$setIgnoredSubLevel(null);
        extension.sable$pushPoseSupplier(x -> ((ClientSubLevel) x).renderPose());
        try {
            return level.clip(context);
        } finally {
            extension.sable$popPoseSupplier();
        }
    }

    @Nullable
    public static Hit raycast() {
        final Minecraft mc = Minecraft.getInstance();
        final LocalPlayer player = mc.player;
        if (player == null || player.level() == null) {
            return null;
        }
        final Vec3 eye = player.getEyePosition(1.0f);
        final Vec3 dir = player.getLookAngle();
        final BlockHitResult hit = clip(player, eye, eye.add(dir.scale(RAY_RANGE)));
        if (hit == null || hit.getType() == HitResult.Type.MISS) {
            return null;
        }
        final SubLevel body = Sable.HELPER.getContainingClient(hit.getLocation());
        if (body == null || body.isRemoved()) {
            return null;
        }
        final Direction face = hit.getDirection();
        final double eps = 1.0e-4;
        final BlockPos block = BlockPos.containing(hit.getLocation().subtract(
                face.getStepX() * eps, face.getStepY() * eps, face.getStepZ() * eps));
        return new Hit(body, block, face, hit.getLocation());
    }

    @Nullable
    private static BlockHitResult clip(final LocalPlayer player, final Vec3 from, final Vec3 to) {
        final Level level = player.level();
        if (!(level instanceof final LevelPoseProviderExtension extension)) {
            return null;
        }
        final ClipContext context = new ClipContext(from, to, ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE, CollisionContext.of(player));
        ((ClipContextExtension) (Object) context).sable$setIgnoredSubLevel(null);
        extension.sable$pushPoseSupplier(x -> ((ClientSubLevel) x).renderPose());
        try {
            return level.clip(context);
        } finally {
            extension.sable$popPoseSupplier();
        }
    }

    public static BodyFaceRef blockCandidate(final SubLevel body, final Hit hit) {
        return classify(body, hit.baseBlock(), hit.baseFace(), hit.baseHit(),
                BodyFaceRef.FULL_BOX, true);
    }

    public static BodyFaceRef boxCandidate(final SubLevel body, final BoxHit hit) {
        return classify(body, hit.baseBlock(), hit.baseFace(), hit.baseHit(), hit.baseBox(),
                hit.baseBox().equals(BodyFaceRef.FULL_BOX));
    }

    private static BodyFaceRef classify(final SubLevel body, final BlockPos block,
                                        final Direction face, final Vec3 hitPoint,
                                        final AABB box, final boolean fullCube) {
        final Vector3d center = BodyFaceRef.faceCenter(block, face, box);
        final Vector3d u = BodyFaceRef.faceU(face);
        final Vector3d v = BodyFaceRef.faceV(face);

        final Vector3d offset = new Vector3d(hitPoint.x, hitPoint.y, hitPoint.z).sub(center);
        final double sizeU = fullCube ? 1.0 : Math.max(1.0e-4, BodyFaceRef.extentOf(box, u));
        final double sizeV = fullCube ? 1.0 : Math.max(1.0e-4, BodyFaceRef.extentOf(box, v));
        final double du = offset.dot(u) / sizeU;
        final double dv = offset.dot(v) / sizeV;
        final AABB stored = fullCube ? null : box;

        final double cornerDist = Math.hypot(0.5 - Math.abs(du), 0.5 - Math.abs(dv));
        if (cornerDist < CORNER_RADIUS) {
            final int index = (du > 0 ? 1 : 0) | (dv > 0 ? 2 : 0);
            return BodyFaceRef.block(body.getUniqueId(), BodyFaceKind.VERTEX, block, face, index, stored);
        }
        if (Math.max(Math.abs(du), Math.abs(dv)) > EDGE_ZONE) {
            final double[] closeness = { -dv, du, dv, -du };
            int best = 0;
            for (int i = 1; i < 4; i++) {
                if (closeness[i] > closeness[best]) {
                    best = i;
                }
            }
            final double along = (best == 0 || best == 2) ? du : dv;
            final BodyFaceKind kind = Math.abs(along) < MID_ZONE
                    ? BodyFaceKind.EDGE_CENTER : BodyFaceKind.EDGE;
            return BodyFaceRef.block(body.getUniqueId(), kind, block, face, best, stored);
        }
        if (Math.max(Math.abs(du), Math.abs(dv)) < CENTER_ZONE) {
            return BodyFaceRef.block(body.getUniqueId(), BodyFaceKind.FACE_CENTER, block, face,
                    -1, stored);
        }
        return BodyFaceRef.block(body.getUniqueId(), BodyFaceKind.FACE, block, face, -1, stored);
    }

    public static BodyFaceRef bodyCandidate(final SubLevel body, final int cycle) {
        final int index = Math.floorMod(cycle, BODY_REF_COUNT);
        return switch (index) {
            case 0 -> BodyFaceRef.center(body.getUniqueId());
            case 1, 2, 3 -> BodyFaceRef.axis(body.getUniqueId(), index - 1);
            default -> BodyFaceRef.plane(body.getUniqueId(), index - 4);
        };
    }

    // ============ 世界坐标换算 ============

    public static Pose3dc poseOf(final SubLevel body) {
        if (body instanceof final ClientSubLevel client) {
            return client.renderPose();
        }
        return body.logicalPose();
    }

    @Nullable
    public static SubLevel byId(@Nullable final UUID id) {
        if (id == null) {
            return null;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        final var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(mc.level);
        if (container == null) {
            return null;
        }
        final SubLevel sub = container.getSubLevel(id);
        return sub == null || sub.isRemoved() ? null : sub;
    }

    public static Vector3d worldAxis(final SubLevel body, final Vector3d local) {
        final Vector3d out = poseOf(body).orientation().transform(new Vector3d(local));
        return out.lengthSquared() < 1.0e-12 ? null : out.normalize();
    }

    public static Vector3d worldPoint(final SubLevel body, final BodyFaceRef ref) {
        return poseOf(body).transformPosition(resolveLocal(body, ref).point(), new Vector3d());
    }

    @Nullable
    public static Vector3d worldDirection(final SubLevel body, final BodyFaceRef ref) {
        final Vector3d local = resolveLocal(body, ref).direction();
        if (local == null) {
            return null;
        }
        return worldAxis(body, local);
    }

    public static Vector3d worldCenter(final SubLevel body) {
        return poseOf(body).transformPosition(resolveLocal(body, BodyFaceRef.center(body.getUniqueId())).point(),
                new Vector3d());
    }

    public static BoundingBox3ic bounds(final SubLevel sub) {
        return sub.getPlot().getBoundingBox();
    }

    public static Vector3d plotCenter(final BoundingBox3ic bounds) {
        return new Vector3d(
                (bounds.minX() + bounds.maxX() + 1) * 0.5,
                (bounds.minY() + bounds.maxY() + 1) * 0.5,
                (bounds.minZ() + bounds.maxZ() + 1) * 0.5);
    }

    public static Vector3d plotCenter(final SubLevel sub) {
        return plotCenter(bounds(sub));
    }

    public static Resolved resolveLocal(final SubLevel sub, final BodyFaceRef ref) {
        return resolveLocal(bounds(sub), ref);
    }

    public static Resolved resolveLocal(final BoundingBox3ic bounds, final BodyFaceRef ref) {
        final AABB box = ref.boxOrDefault();
        return switch (ref.kind()) {
            case VERTEX -> new Resolved(
                    BodyFaceRef.faceCorner(ref.block(), ref.face(), ref.feature(), box), null);
            case EDGE -> new Resolved(
                    BodyFaceRef.faceEdgeMidpoint(ref.block(), ref.face(), ref.feature(), box),
                    BodyFaceRef.faceEdgeDirection(ref.face(), ref.feature()));
            case FACE -> new Resolved(
                    BodyFaceRef.faceCenter(ref.block(), ref.face(), box),
                    new Vector3d(ref.face().getStepX(), ref.face().getStepY(), ref.face().getStepZ()));
            case FACE_CENTER -> new Resolved(
                    BodyFaceRef.faceCenter(ref.block(), ref.face(), box), null);
            case EDGE_CENTER -> new Resolved(
                    BodyFaceRef.faceEdgeMidpoint(ref.block(), ref.face(), ref.feature(), box), null);
            case BODY_CENTER -> new Resolved(plotCenter(bounds), null);
            case BODY_AXIS, BODY_PLANE -> new Resolved(plotCenter(bounds), unitAxis(ref.axis()));
        };
    }

    public static Vector3d worldPoint(final Pose3dc pose, final Resolved resolved) {
        return pose.transformPosition(resolved.point(), new Vector3d());
    }

    @Nullable
    public static Vector3d worldDirection(final Pose3dc pose, final Resolved resolved) {
        if (resolved.direction() == null) {
            return null;
        }
        final Vector3d out = pose.orientation().transform(new Vector3d(resolved.direction()));
        return out.lengthSquared() < 1.0e-12 ? null : out.normalize();
    }

    private static Vector3d unitAxis(final int axis) {
        return switch (axis) {
            case 0 -> new Vector3d(1, 0, 0);
            case 1 -> new Vector3d(0, 1, 0);
            default -> new Vector3d(0, 0, 1);
        };
    }
}
