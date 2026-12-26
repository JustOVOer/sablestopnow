package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.SketchClient;
import com.ovo.sablestopnow.client.model.BoxPick;
import com.ovo.sablestopnow.client.model.ModelCamera;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.model.ModelTools;
import com.ovo.sablestopnow.client.model.ModelUi;
import com.ovo.sablestopnow.geom.ModelPick;
import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartNetworking;
import com.ovo.sablestopnow.part.PartPlacementMath;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 零件库快捷放置 / 右键“创建实例”共用的客户端放置预览状态（P4）。
 *
 * <p>仅在客户端保存暂定变换，不写存档；左键确认时把变换发给服务端
 * {@code PartAssemblyService.place}，服务端仍会校验定义/结构/有限数值。
 * Q/E 绕命中面法线旋转 90°，R / Shift+R 绕面内两轴旋转 90°（§10.2）。
 */
public final class PartPlacement {

    private static final UUID PREVIEW_INSTANCE_ID =
            new UUID(0x504C4143454D454EL, 0x5052455649455757L);
    private static final double COLLIDER_RADIUS = 3.0;

    private static boolean active;
    @Nullable
    private static UUID definitionId;
    @Nullable
    private static UUID targetBodyId;
    @Nullable
    private static UUID hoverBodyId;
    @Nullable
    private static Vector3d localHit;
    @Nullable
    private static Vector3d localNormal;
    @Nullable
    private static InstanceTransform previewTransform;
    private static final Quaterniond RELATIVE = new Quaterniond();
    private static boolean blocked;
    private static double shift;
    @Nullable
    private static UUID colliderBody;
    @Nullable
    private static BlockPos colliderCell;
    @Nullable
    private static BlockPos anchorBlock;
    private static List<double[]> colliders = List.of();
    private static int colliderStamp;
    private static String statusKey = "part.placement.waiting";

    private PartPlacement() {
    }

    public static boolean active() {
        return active;
    }

    @Nullable
    public static UUID definitionId() {
        return definitionId;
    }

    @Nullable
    public static UUID targetBodyId() {
        return targetBodyId;
    }

    @Nullable
    public static UUID hoverBodyId() {
        return hoverBodyId;
    }

    @Nullable
    public static Vector3d localNormal() {
        return localNormal == null ? null : new Vector3d(localNormal);
    }

    @Nullable
    public static Vector3d localHit() {
        return localHit == null ? null : new Vector3d(localHit);
    }

    @Nullable
    public static InstanceTransform previewTransform() {
        return previewTransform;
    }

    public static boolean blocked() {
        return blocked;
    }

    public static double shift() {
        return shift;
    }

    public static String statusKey() {
        return statusKey;
    }

    public static boolean hasValidHit() {
        return active && hoverBodyId != null && previewTransform != null && !blocked;
    }

    public static boolean isPreviewInstance(@Nullable final UUID id) {
        return active && PREVIEW_INSTANCE_ID.equals(id);
    }

    /** 供渲染器使用的合成预览实例；未激活或还没有预览变换时返回 null。 */
    @Nullable
    public static PartInstance previewInstance() {
        if (!active || definitionId == null || previewTransform == null) {
            return null;
        }
        final UUID body = hoverBodyId != null ? hoverBodyId
                : targetBodyId != null ? targetBodyId : definitionId;
        return new PartInstance(PREVIEW_INSTANCE_ID, definitionId, body, 1,
                "placement-preview", previewTransform, true, false, false, false, null, 0);
    }

    /**
     * 进入放置预览。targetBody 非空时只允许放在该结构表面；否则鼠标指向任意物理结构均可。
     */
    public static void start(final UUID definition, @Nullable final UUID targetBody) {
        if (AssemblyMateUi.active()) {
            AssemblyMateUi.resetSilent();
        }
        definitionId = definition;
        // 目标结构已不在客户端时不要把自己锁死：退回“任意结构表面”。
        targetBodyId = targetBody != null && ModelPick.byId(targetBody) != null
                ? targetBody : null;
        active = definition != null;
        RELATIVE.identity();
        clearHit();
        statusKey = "part.placement.waiting";
        colliderBody = null;
        colliderCell = null;
        colliders = List.of();
        ModelMode.setTool(ModelTools.PLACE);
        ModelUi.forceRefreshTree();
        ModelUi.forceRefreshTop();
        ModelUi.forceRefreshLeft();
    }

    public static void rotateSpin(final int quarterTurns) {
        RELATIVE.set(PartPlacementMath.spin(RELATIVE, quarterTurns));
        refreshTransform();
    }

    public static void rotateTilt(final int axis, final int quarterTurns) {
        RELATIVE.set(PartPlacementMath.tilt(RELATIVE, axis, quarterTurns));
        refreshTransform();
    }

    /** 清空状态但不触发 UI 刷新（退出模型模式/切换上下文时用）。 */
    public static void resetSilent() {
        active = false;
        definitionId = null;
        targetBodyId = null;
        RELATIVE.identity();
        clearHit();
        colliderBody = null;
        colliderCell = null;
        colliders = List.of();
        statusKey = "part.placement.waiting";
    }

    /** 清零并关闭放置工具 + 刷新界面。 */
    public static void reset() {
        final boolean wasActive = active;
        resetSilent();
        if (wasActive && ModelTools.PLACE.equals(ModelMode.tool())) {
            ModelMode.setTool(ModelTools.NONE);
        }
        ModelUi.forceRefreshLeft();
    }

    public static void cancel() {
        if (!active) {
            return;
        }
        resetSilent();
        if (ModelTools.PLACE.equals(ModelMode.tool())) {
            ModelMode.setTool(ModelTools.NONE);
        }
        PartUi.resetFunction();
        AssemblyUi.resetFunction();
        ModelUi.forceRefreshTop();
        ModelUi.forceRefreshLeft();
        ModelUi.forceRefreshTree();
    }

    private static void clearHit() {
        hoverBodyId = null;
        localHit = null;
        localNormal = null;
        previewTransform = null;
        blocked = false;
        shift = 0.0;
    }

    /** 每帧由 ModelInput 调用：刷新命中面、贴合/避碰解算与预览变换。 */
    public static void tick(final Minecraft mc) {
        if (!active || mc == null || mc.level == null || mc.player == null) {
            return;
        }
        if (mc.screen != null || ModelUi.pointerOverPanel()) {
            return;
        }
        final Level level = mc.level;
        final Vec3 from = ModelCamera.rayOrigin(mc);
        final Vec3 dir = ModelCamera.rayDirection(mc);
        if (from == null || dir == null) {
            clearHit();
            statusKey = "part.placement.waiting";
            return;
        }
        final SurfaceHit hit = pickSurface(mc, level, from, dir);
        if (hit == null) {
            clearHit();
            statusKey = "part.placement.waiting";
            return;
        }
        hoverBodyId = hit.bodyId();
        localHit = hit.point();
        localNormal = hit.normal();
        anchorBlock = hit.anchorBlock();
        final UUID body = hoverBodyId;
        final int stamp = instanceStamp(level, body);
        final BlockPos cell = anchorBlock != null ? anchorBlock
                : BlockPos.containing(localHit.x, localHit.y, localHit.z);
        if (!body.equals(colliderBody) || !cell.equals(colliderCell) || stamp != colliderStamp) {
            colliderBody = body;
            colliderCell = cell;
            colliderStamp = stamp;
            colliders = collectColliders(level, body, cell);
        }
        refreshTransform();
    }

    private static void refreshTransform() {
        final Minecraft mc = Minecraft.getInstance();
        if (!active || mc == null || mc.level == null || localHit == null || localNormal == null) {
            return;
        }
        final double[] bounds = definitionBounds(mc.level, definitionId);
        final PartPlacementMath.FitResult result = PartPlacementMath.solve(localHit, localNormal,
                bounds, RELATIVE, colliders, PartPlacementMath.DEFAULT_STEP,
                PartPlacementMath.DEFAULT_MAX_SHIFT);
        previewTransform = result.transform();
        blocked = result.blocked();
        shift = result.shift();
        statusKey = blocked ? "part.placement.blocked"
                : previewTransform == null ? "part.placement.waiting" : "part.placement.ready";
    }

    /** 左键 / 完成：发送放置请求并退出预览。 */
    public static boolean confirm() {
        if (!active) {
            return false;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return false;
        }
        if (!hasValidHit()) {
            ModelMode.prompt(blocked ? "part.placement.blocked" : "part.placement.need_surface");
            return false;
        }
        final PartDefinition def = PartClientState.definition(definitionId);
        final String name = def == null ? "" : def.name();
        final CompoundTag data = new CompoundTag();
        data.put("transform", previewTransform.save());
        final UUID body = hoverBodyId;
        PartNetworking.sendInstanceAction("place", definitionId, body, name, data);
        resetSilent();
        if (ModelTools.PLACE.equals(ModelMode.tool())) {
            ModelMode.setTool(ModelTools.NONE);
        }
        ModelMode.prompt("part.placement.placed");
        PartUi.resetFunction();
        AssemblyUi.resetFunction();
        ModelUi.forceRefreshTop();
        ModelUi.forceRefreshTree();
        ModelUi.forceRefreshLeft();
        return true;
    }

    // ============ 命中 ============

    private record SurfaceHit(UUID bodyId, Vector3d point, Vector3d normal,
                              @Nullable BlockPos anchorBlock) {
    }

    @Nullable
    private static SurfaceHit pickSurface(final Minecraft mc, final Level level,
                                          final Vec3 from, final Vec3 dir) {
        SurfaceHit best = null;
        double bestDist = Double.MAX_VALUE;
        // 结构方块拾取结果：即使最终命中更近的零件特征面，也保留其方块坐标作为
        // 结构碰撞盒查询锚点（与 ModelPick 的坐标约定一致）。
        final ModelPick.BoxHit box = ModelPick.raycastFrom(from, dir, 128.0);
        BlockPos boxAnchor = null;
        if (box != null && (targetBodyId == null || targetBodyId.equals(box.body().getUniqueId()))) {
            boxAnchor = box.baseBlock();
        }

        // 1) 零件特征面（盒子级表面，近邻优先）：命中后换算回体局部系。
        final BoxPick.Hit partHit = BoxPick.nearest(mc);
        if (partHit != null && (targetBodyId == null || targetBodyId.equals(partHit.body()))) {
            final ClientSubLevel sub = BoxPick.sub(level, partHit.body());
            if (sub != null && sub.renderPose() != null) {
                final Pose3dc pose = sub.renderPose();
                final Vector3d worldPoint = new Vector3d(partHit.worldPoint());
                final Vector3d worldNormal = new Vector3d(partHit.worldNormal());
                final Vector3d p = pose.transformPositionInverse(worldPoint, new Vector3d());
                final Vector3d p2 = pose.transformPositionInverse(
                        new Vector3d(worldPoint).fma(1.0, worldNormal), new Vector3d());
                final Vector3d n = p2.sub(p, new Vector3d());
                if (n.lengthSquared() > 1.0e-12) {
                    final double dist = new Vector3d(partHit.worldPoint()).distanceSquared(
                            new Vector3d(from.x, from.y, from.z));
                    best = new SurfaceHit(partHit.body(), p, n.normalize(),
                            partHit.body().equals(box == null ? null : box.body().getUniqueId())
                                    ? boxAnchor : null);
                    bestDist = dist;
                }
            }
        }

        // 2) 结构方块面：最近者优先。
        if (box != null) {
            final SubLevel sub = box.body();
            final UUID bodyId = sub.getUniqueId();
            if (targetBodyId == null || targetBodyId.equals(bodyId)) {
                // ⚠ box.baseHit() 已经是**体 plot 局部坐标**（ModelPick 的约定）：
                // 以前把它当世界坐标再逆变换一次，导致预览/落下的实例跑到几千万格外，
                // 画面里看不到、也选不到，只有右树里有记录（用户实测反馈 #6）。
                final Vector3d p = new Vector3d(box.baseHit().x, box.baseHit().y,
                        box.baseHit().z);
                final Vector3d n = new Vector3d(box.baseFace().getStepX(),
                        box.baseFace().getStepY(), box.baseFace().getStepZ());
                final Vector3d worldHit = ModelPick.poseOf(sub).transformPosition(p,
                        new Vector3d());
                final double dist = worldHit.distanceSquared(
                        new Vector3d(from.x, from.y, from.z));
                if (dist < bestDist + 1.0e-12) {
                    best = new SurfaceHit(bodyId, p, n.normalize(), box.baseBlock());
                }
            }
        }
        return best;
    }

    // ============ 碰撞体 ============

    private static int instanceStamp(final Level level, final UUID bodyId) {
        int stamp = 0;
        for (final PartInstance inst : PartClientState.instancesOfBody(
                level.dimension().location(), bodyId)) {
            stamp = 31 * stamp + inst.id().hashCode();
            stamp = 31 * stamp + inst.partId().hashCode();
            stamp = 31 * stamp + inst.transform().hashCode();
        }
        return stamp;
    }

    @Nullable
    private static double[] definitionBounds(final Level level, @Nullable final UUID defId) {
        if (defId == null) {
            return null;
        }
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        for (final Solid.Placed placed : SolidClientState.placedOfPart(level, defId)) {
            for (final double[] b : placed.boxes()) {
                if (b == null || b.length < 6) {
                    continue;
                }
                minX = Math.min(minX, Math.min(b[0], b[3]));
                minY = Math.min(minY, Math.min(b[1], b[4]));
                minZ = Math.min(minZ, Math.min(b[2], b[5]));
                maxX = Math.max(maxX, Math.max(b[0], b[3]));
                maxY = Math.max(maxY, Math.max(b[1], b[4]));
                maxZ = Math.max(maxZ, Math.max(b[2], b[5]));
            }
        }
        if (!Double.isFinite(minX) || !Double.isFinite(maxX)) {
            return null; // 空定义：原点直接落在命中点
        }
        return new double[] {minX, minY, minZ, maxX, maxY, maxZ};
    }

    private static List<double[]> collectColliders(final Level level, final UUID bodyId,
                                                   final BlockPos center) {
        final List<double[]> out = new ArrayList<>();
        final var dim = level.dimension().location();
        // 已有零件实例的几何盒子（按实例变换转到体局部 AABB）。
        for (final PartInstance inst : PartClientState.instancesOfBody(dim, bodyId)) {
            for (final Solid.Placed placed : SolidClientState.placedOfPart(level, inst.partId())) {
                for (final double[] b : placed.boxes()) {
                    if (b == null || b.length < 6) {
                        continue;
                    }
                    out.add(transformedBox(inst.transform(), b));
                }
            }
        }
        // 命中点附近的结构方块碰撞盒（用与 ModelPick 相同的 boxesOf 查询）。
        final SubLevel sub = ModelPick.byId(bodyId);
        if (sub != null) {
            final int r = (int) Math.ceil(COLLIDER_RADIUS);
            for (int dx = -r; dx <= r; dx++) {
                for (int dy = -r; dy <= r; dy++) {
                    for (int dz = -r; dz <= r; dz++) {
                        final BlockPos pos = center.offset(dx, dy, dz);
                        final List<AABB> boxes = ModelPick.boxesOf(sub, pos);
                        for (final AABB b : boxes) {
                            out.add(new double[] {
                                    pos.getX() + b.minX, pos.getY() + b.minY, pos.getZ() + b.minZ,
                                    pos.getX() + b.maxX, pos.getY() + b.maxY, pos.getZ() + b.maxZ});
                        }
                    }
                }
            }
        }
        return out;
    }

    private static double[] transformedBox(final InstanceTransform transform, final double[] b) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 8; i++) {
            final double x = (i & 1) == 0 ? b[0] : b[3];
            final double y = (i & 2) == 0 ? b[1] : b[4];
            final double z = (i & 4) == 0 ? b[2] : b[5];
            final Vector3d p = transform.apply(new Vector3d(x, y, z));
            minX = Math.min(minX, p.x);
            minY = Math.min(minY, p.y);
            minZ = Math.min(minZ, p.z);
            maxX = Math.max(maxX, p.x);
            maxY = Math.max(maxY, p.y);
            maxZ = Math.max(maxZ, p.z);
        }
        return new double[] {minX, minY, minZ, maxX, maxY, maxZ};
    }

    /**
     * 左栏重建签名：只含放置会话本身，**不含**悬停结构/法线/阻塞/状态。
     *
     * <p>放置预览的法线、外移量和状态已有动态标签 supplier 实时读取；
     * 以前把 hoverBodyId/blocked/statusKey 放进来，鼠标扫过不同面时签名每帧变化，
     * 左栏反复重建并触发滑入动画（用户反馈 #6）。
     */
    public static String signature() {
        return active + "|" + definitionId + "|" + targetBodyId;
    }
}
