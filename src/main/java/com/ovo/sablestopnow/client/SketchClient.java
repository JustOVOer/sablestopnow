package com.ovo.sablestopnow.client;

import com.ovo.sablestopnow.client.model.ModelCamera;
import com.ovo.sablestopnow.network.SketchNetworking;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchMode;

import dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.UUID;

/**
 * 把 {@link SketchMode} 接到 Minecraft 上：鼠标 → 射线 → 局部坐标 → 模式。
 *
 * <h2>为什么单独一层</h2>
 * {@link SketchMode} 刻意只认 JOML 向量，好处是能脱离游戏整体验证；代价是总得有人
 * 把「鼠标在哪」翻译成「plot 局部系里的一条射线」。那一层翻译就是这里 ——
 * 全是 MC/Sable 的胶水，没有逻辑可测，所以薄薄一层。
 *
 * <h2>世界 → 局部：两个变换不一样</h2>
 * 子结构的正向变换是 {@code world = position + R · S · (local − rotationPoint)}，所以：
 * <ul>
 *   <li><b>点</b>用 {@code pose.transformPositionInverse}（Sable 自己提供，含 rotationPoint）；</li>
 *   <li><b>方向</b>不能用它 —— 方向没有平移，而且法线用的是逆转置（{@code S·R⁻¹}），
 *       方向要的是 {@code S⁻¹·R⁻¹}。所以这里显式写 {@code R⁻¹·dir} 再逐轴除以 scale。
 *       结构没被缩放时两者恰好相同，被缩放时用错就会"越缩放越偏"，
 *       和描边那边踩过的 scale 坑是同一类问题。</li>
 * </ul>
 */
public final class SketchClient {

    private static final SketchMode MODE = new SketchMode();

    private SketchClient() {
    }

    public static SketchMode mode() {
        return MODE;
    }

    /** 撤销（Ctrl+Z）✓ item 12 */
    public static boolean undo() {
        if (!MODE.active() || MODE.session() == null) {
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[sketch-undo] unavailable active={} session={}",
                    MODE.active(), MODE.session() == null ? "null" : "ok");
            return false;
        }
        final boolean ok = MODE.session().undo();
        if (ok) {
            // 6A：尺寸标签位置不进快照。撤销后约束下标可能整体变了，
            // 旧的标签覆盖位置会套到别的约束上 ⇒ 直接清掉，回到默认锚点。
            SketchHud.clearLabelOverrides();
            draggingEntity = false;
            dragCandidate = null;
            SketchRenderer.clearDragGhost();
            MODE.solve();
            com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch-undo] action=undo {}",
                    MODE.session().undoDiag());
        } else {
            com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch-undo] unavailable {}",
                    MODE.session().undoDiag());
        }
        return ok;
    }

    /** 重做（Ctrl+Y / Shift+Ctrl+Z）✓ item 12 */
    public static boolean redo() {
        if (!MODE.active() || MODE.session() == null) {
            return false;
        }
        final boolean ok = MODE.session().redo();
        if (ok) {
            SketchHud.clearLabelOverrides();
            draggingEntity = false;
            dragCandidate = null;
            SketchRenderer.clearDragGhost();
            MODE.solve();
            com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch-redo] action=redo {}",
                    MODE.session().undoDiag());
        } else {
            com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch-redo] unavailable {}",
                    MODE.session().undoDiag());
        }
        return ok;
    }

    /** 事件路径与轮询路径共用的去重窗口（ms）。 */
    private static final long HOTKEY_DEDUPE_MS = 100L;
    private static long lastUndoAt;
    private static long lastRedoAt;

    /**
     * 撤销一次，带 100ms 去重。
     *
     * <p>Ctrl+Z 现在有两条路径：键盘事件（{@code ModelInput.handleKey}）和每帧轮询
     * （{@code tickSketchHotkeys}）。事件路径先到、轮询在同一帧也会看到按键；
     * 没有去重就会一次按键撤两步。两边都走这里，保证只生效一次。
     */
    public static boolean undoOnce() {
        final long now = System.currentTimeMillis();
        if (now - lastUndoAt < HOTKEY_DEDUPE_MS) {
            return false;
        }
        lastUndoAt = now;
        return undo();
    }

    public static boolean redoOnce() {
        final long now = System.currentTimeMillis();
        if (now - lastRedoAt < HOTKEY_DEDUPE_MS) {
            return false;
        }
        lastRedoAt = now;
        return redo();
    }

    /** 退出/进入草图时清掉按键边沿与去重状态，避免“上次按着”卡住。 */
    public static void resetHotkeyEdges() {
        lastUndoAt = 0L;
        lastRedoAt = 0L;
    }

    // ================= 图元拖动（M4） =================

    @Nullable
    private static Sketch.Entity dragCandidate;
    private static double dragStartU;
    private static double dragStartV;
    private static double dragStartScreenX;
    private static double dragStartScreenY;
    private static boolean draggingEntity;
    private static long lastDragSolveAt;
    private static long lastDragSolveNanos;

    /** 单次 solve 超过 8ms 时降到约 30Hz，避免拖动把主线程拖卡。 */
    private static final long DRAG_SOLVE_SLOW_NANOS = 8_000_000L;
    private static final long DRAG_SOLVE_MIN_INTERVAL_NANOS = 16_000_000L;

    /**
     * 左键按下后登记拖动候选。真正的拖动要等鼠标移动超过 3px 才启动，
     * 这样单击仍然是选择，不会因为手抖把图元挪走。
     */
    public static boolean beginDragCandidate(final Minecraft mc) {
        final var session = MODE.session();
        if (session == null || !editing() || mc.screen != null
                || session.tool() != com.ovo.sablestopnow.sketch.SketchSession.Tool.SELECT
                || session.working() == null || lastCursorUv == null
                || session.selectionSize() != 1) {
            return false;
        }
        final Sketch.Entity entity = session.selectedEntity();
        if (entity == null || session.working().isReference(entity)
                || session.working().isConstruction(entity)) {
            return false;
        }
        dragCandidate = entity;
        dragStartU = lastCursorUv.x;
        dragStartV = lastCursorUv.y;
        dragStartScreenX = mc.mouseHandler.xpos();
        dragStartScreenY = mc.mouseHandler.ypos();
        draggingEntity = false;
        return true;
    }

    public static boolean hasDragCandidate() {
        return dragCandidate != null;
    }

    /**
     * MCP/CLI 用：在草图平面 uv 处点击（不依赖真实鼠标）。
     *
     * <p>SELECT 只做选择（不生成关键点图元，避免调试把草图改脏）；
     * 绘制工具走与正常点击相同的吸附 + 求解路径。
     */
    public static boolean debugClickUv(final double u, final double v) {
        final var session = MODE.session();
        if (session == null || session.working() == null) {
            return false;
        }
        if (session.tool() == com.ovo.sablestopnow.sketch.SketchSession.Tool.SELECT) {
            final var hit = session.pickEntity(u, v, MODE.pickTolerance(),
                    MODE.pointPickTolerance());
            session.selectEntity(hit);
            return true;
        }
        final double[] snapped = session.snap(u, v, MODE.pointPickTolerance());
        session.click(snapped[0], snapped[1]);
        MODE.solve();
        return true;
    }

    public static boolean isDraggingEntity() {
        return draggingEntity;
    }

    public static double dragStartScreenX() {
        return dragStartScreenX;
    }

    public static double dragStartScreenY() {
        return dragStartScreenY;
    }

    /** 位移超过阈值后真正开始拖动：捕获幽灵 + 打开撤销事务。 */
    public static boolean dragBegin() {
        ensureSolver();
        final var session = MODE.session();
        if (session == null || dragCandidate == null || !editing()) {
            return false;
        }
        if (!MODE.beginDrag(dragCandidate, dragStartU, dragStartV)) {
            dragCandidate = null;
            return false;
        }
        draggingEntity = true;
        lastDragSolveNanos = 0L;
        lastDragSolveAt = 0L;
        if (session.dragGhost() != null && session.working() != null) {
            SketchRenderer.setDragGhost(session.dragGhost(), session.working().id());
        }
        com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch-drag] begin {}",
                com.ovo.sablestopnow.sketch.SketchSession.lastDragDiag);
        return true;
    }

    public static boolean dragMove(final double u, final double v) {
        if (!draggingEntity) {
            return false;
        }
        final long now = System.nanoTime();
        if (lastDragSolveNanos > DRAG_SOLVE_SLOW_NANOS
                && now - lastDragSolveAt < DRAG_SOLVE_MIN_INTERVAL_NANOS) {
            return true; // 上次 solve 太慢：这一帧跳过，画面不卡
        }
        lastDragSolveAt = now;
        final boolean ok = MODE.dragTo(u, v);
        lastDragSolveNanos = System.nanoTime() - now;
        if (!ok) {
            com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch-drag] {}",
                    com.ovo.sablestopnow.sketch.SketchSession.lastDragDiag);
        }
        return ok;
    }

    /** 松手：提交（或丢弃 no-op）并清幽灵；发生移动时立刻保存一次。 */
    public static boolean dragEnd() {
        if (!draggingEntity) {
            return false;
        }
        final var session = MODE.session();
        final Sketch work = session == null ? null : session.working();
        final boolean moved = MODE.endDrag();
        draggingEntity = false;
        dragCandidate = null;
        SketchRenderer.clearDragGhost();
        com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch-drag] end {}",
                com.ovo.sablestopnow.sketch.SketchSession.lastDragDiag);
        if (moved && work != null) {
            com.ovo.sablestopnow.network.SketchNetworking.sendSave(work);
        }
        return moved;
    }

    /** Esc/右键/切界面：回滚到拖动前。 */
    public static void dragCancel() {
        draggingEntity = false;
        dragCandidate = null;
        MODE.cancelDrag();
        SketchRenderer.clearDragGhost();
    }

    public static void clearDragCandidate() {
        dragCandidate = null;
    }

    /** 进入/退出/切换草图时清掉拖动状态（不提交）。 */
    public static void resetDragState() {
        draggingEntity = false;
        dragCandidate = null;
        MODE.cancelDrag();
        SketchRenderer.clearDragGhost();
    }

    static {
        // ★ item 3：画完文字图元 ⇒ 弹出多行编辑框（模态）✓
        com.ovo.sablestopnow.sketch.SketchMode.setLogSink(msg ->
                com.ovo.sablestopnow.SablestopNow.LOGGER.info("{}", msg));

        // ★ item 1：旋转面板等轴时，"点草图里的一条线"即设为旋转轴 ✓
        com.ovo.sablestopnow.sketch.SketchMode.setLinePickHook((sketch, line) ->
                com.ovo.sablestopnow.client.model.ModelUi.revolveAxisPicking()
                        && com.ovo.sablestopnow.client.model.ModelUi
                                .setRevolveAxisFromLine(sketch, line));
    }

    public static boolean active() {
        return MODE.active();
    }

    /**
     * **正在编辑草图**（而不是"只是进了草图模式、还在选基准面"）✓
     *
     * <p>为什么要区分 ✗✓：进草图模式后会先让玩家选基准面；那时**还没进入编辑**。
     * 之前渲染用的是 {@link #active()} ⇒ 一进模式就把其它模型虚化（10%），
     * 而且模型面的悬停拾取被关掉 ⇒ "未选基准面就虚化、且选不到面" ✗（用户实测）
     * ⇒ 虚化、网格、草图置顶、模型面拾取**都以"真的在编辑"为准** ✓
     */
    public static boolean editing() {
        return MODE.active() && MODE.session() != null
                && MODE.session().stage() == com.ovo.sablestopnow.sketch.SketchSession.Stage.EDITING;
    }

    /**
     * 进入草图模式：用该结构的局部包围盒生成三个基准面。
     *
     * @return 是否成功进入（结构还没同步过来时返回 false）
     */
    /**
     * **确保求解器已加载** ✓
     *
     * <p>求解器原来只在 {@link #begin(UUID)} 里注入；从树里进草图、点模型面进草图
     * 都不走 begin ⇒ solver 一直是 null ⇒ `solve()` 返回 null ⇒ 界面把
     * "根本没求解"报成"求解器无法满足/过定义"（用户实测就是这么来的）。
     * 现在所有入口都调这里补齐，加载失败才真的降级为"只画不求解"。
     */
    private static void ensureSolver() {
        if (MODE.hasSolver()) {
            return;
        }
        try {
            MODE.setSolver(com.ovo.sablestopnow.sketch.SketchSolver.bundled());
            com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch] solver loaded lazily");
        } catch (final Throwable t) {
            com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                    "[sablestopnow] 草图求解器加载失败，草图将只画不求解", t);
        }
    }

    public static boolean begin(final UUID bodyId) {
        if (bodyId == null) {
            return false;
        }
        if (com.ovo.sablestopnow.client.part.ClientPartEditContext.isPartSpace()) {
            return beginPartSpace(bodyId);
        }
        final ClientSubLevel sub = find(bodyId);
        if (sub == null) {
            return false;
        }
        final UUID owner = ownerForBody(bodyId);
        return beginForOwner(bodyId, owner);
    }

    /** 普通/世界内编辑：bodyId 是局部坐标系所在物理结构，owner 是草图归属定义。 */
    public static boolean beginForOwner(final UUID bodyId, final UUID owner) {
        final ClientSubLevel sub = find(bodyId);
        if (sub == null) {
            return false;
        }
        ensureSolverLoaded();
        final BoundingBox3dc bb = sub.boundingBox();
        final Pose3dc pose = sub.renderPose();
        final Vector3d localMin = pose.transformPositionInverse(
                new Vector3d(bb.minX(), bb.minY(), bb.minZ()), new Vector3d());
        final Vector3d localMax = pose.transformPositionInverse(
                new Vector3d(bb.maxX(), bb.maxY(), bb.maxZ()), new Vector3d());
        final Vector3d lo = localMin.min(localMax, new Vector3d());
        final Vector3d hi = localMin.max(localMax, new Vector3d());
        MODE.begin(owner == null ? bodyId : owner, bodyId, lo, hi);
        resetHotkeyEdges();
        resetDragState();
        SketchRenderer.setEditing(null);
        diag(bodyId, sub, bb, pose, lo, hi);
        return true;
    }

    /** 零件编辑空间：没有真实结构，定义局部系直接用原点附近占位包围盒。 */
    public static boolean beginPartSpace(final UUID definitionId) {
        if (definitionId == null) {
            return false;
        }
        ensureSolverLoaded();
        final double[] box = definitionBounds(definitionId);
        final Vector3d lo = new Vector3d(box[0], box[1], box[2]);
        final Vector3d hi = new Vector3d(box[3], box[4], box[5]);
        MODE.begin(definitionId, definitionId, lo, hi);
        resetHotkeyEdges();
        resetDragState();
        SketchRenderer.setEditing(null);
        return true;
    }

    private static void ensureSolverLoaded() {
        try {
            MODE.setSolver(com.ovo.sablestopnow.sketch.SketchSolver.bundled());
        } catch (final Throwable t) {
            com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                    "[sablestopnow] 草图求解器加载失败，草图将只画不求解", t);
        }
    }

    /** 当前上下文下 bodyId 的草图归属：激活实例 / 唯一实例 / 旧数据回退。 */
    public static UUID ownerForBody(final UUID bodyId) {
        final var ctx = com.ovo.sablestopnow.client.part.ClientPartEditContext.current();
        if (ctx.activeBody() != null && ctx.activeBody().equals(bodyId)
                && ctx.activeDefinition() != null) {
            return ctx.activeDefinition();
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null) {
            final java.util.List<com.ovo.sablestopnow.part.PartInstance> list =
                    com.ovo.sablestopnow.part.PartClientState
                            .instancesOfBody(mc.level.dimension().location(), bodyId);
            if (list.size() == 1) {
                return list.get(0).partId();
            }
        }
        return bodyId;
    }

    /** 该定义当前可用的物理结构 id（优先激活实例；否则第一个引用实例；否则旧回退）。 */
    @Nullable
    public static UUID renderBodyForPart(final UUID partId) {
        if (partId == null) {
            return null;
        }
        final var ctx = com.ovo.sablestopnow.client.part.ClientPartEditContext.current();
        if (ctx.kind() == com.ovo.sablestopnow.part.EditContext.Kind.PART_SPACE) {
            return null;
        }
        if (ctx.activeDefinition() != null && ctx.activeDefinition().equals(partId)
                && ctx.activeBody() != null) {
            return ctx.activeBody();
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null) {
            for (final com.ovo.sablestopnow.part.PartInstance instance
                    : com.ovo.sablestopnow.part.PartClientState
                            .instancesOfPart(mc.level.dimension().location(), partId)) {
                if (instance.visible()) {
                    return instance.bodyId();
                }
            }
        }
        return partId;
    }

    /** 位姿解析：零件空间恒等；否则查找物理结构 renderPose。 */
    @Nullable
    public static Pose3dc poseForRenderBody(@Nullable final UUID renderBody) {
        if (com.ovo.sablestopnow.client.part.ClientPartEditContext.isPartSpace()) {
            return IDENTITY_POSE;
        }
        if (renderBody == null) {
            return null;
        }
        final ClientSubLevel sub = find(renderBody);
        if (sub == null || sub.renderPose() == null) {
            return null;
        }
        final Pose3dc base = sub.renderPose();
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return base;
        }
        final var dim = mc.level.dimension().location();
        final var ctx = com.ovo.sablestopnow.client.part.ClientPartEditContext.current();
        com.ovo.sablestopnow.part.PartInstance chosen = null;
        if (ctx.activeInstance() != null && renderBody.equals(ctx.activeBody())) {
            chosen = com.ovo.sablestopnow.part.PartClientState.instance(dim, ctx.activeInstance());
        }
        if (chosen == null) {
            final java.util.List<com.ovo.sablestopnow.part.PartInstance> list =
                    com.ovo.sablestopnow.part.PartClientState.instancesOfBody(dim, renderBody);
            if (list.size() == 1) {
                chosen = list.get(0);
            } else if (ctx.activeDefinition() != null) {
                for (final com.ovo.sablestopnow.part.PartInstance instance : list) {
                    if (instance.partId().equals(ctx.activeDefinition())) {
                        chosen = instance;
                        break;
                    }
                }
            }
        }
        return chosen == null ? base : com.ovo.sablestopnow.client.part.ClientPartInstances.pose(base, chosen);
    }

    /** 定义几何包围盒（无几何用 1×1×1 占位，§5.3）。 */
    public static double[] definitionBounds(final UUID definitionId) {
        final Minecraft mc = Minecraft.getInstance();
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        if (mc != null && mc.level != null && definitionId != null) {
            for (final com.ovo.sablestopnow.sketch.Solid.Placed placed
                    : com.ovo.sablestopnow.sketch.SolidClientState.placedOfPart(mc.level, definitionId)) {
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
        }
        if (!Double.isFinite(minX) || !Double.isFinite(maxX)
                || maxX - minX < 1.0e-6 || maxY - minY < 1.0e-6 || maxZ - minZ < 1.0e-6) {
            return new double[] {-0.5, -0.5, -0.5, 0.5, 0.5, 0.5};
        }
        return new double[] {minX, minY, minZ, maxX, maxY, maxZ};
    }

    private static final Pose3dc IDENTITY_POSE = new dev.ryanhcode.sable.companion.math.Pose3d(
            new Vector3d(), new org.joml.Quaterniond(), new Vector3d(),
            new Vector3d(1, 1, 1));

    /**
     * 一次性诊断：把「包围盒中心（局部）」与「世界→局部的往返」并排打出来。
     *
     * <p>基准板画歪时，需要一眼分清是**三种可能里的哪一种**，否则只能在游戏里反复猜：
     * <ol>
     *   <li>{@code boundingBox()} 本身不是 plot 局部系（那 center 就是错的）；</li>
     *   <li>位姿或 scale 不对；</li>
     *   <li>我用的逆变换不对（{@code transformPositionInverse} 的语义与正变换不互逆）。</li>
     * </ol>
     *
     * <p>第 3 条可以用**自校验**判掉：把 center 正变换到世界、再逆变换回局部，
     * {@code roundTripErr} 应当≈0。它不为 0 就说明第 3 条成立，与前面的渲染无关 ——
     * 这正是当初查施力点时最有效的手法（先把"哪一环错"用数字钉死，而不是继续猜）。
     */
    private static void diag(final UUID bodyId, final ClientSubLevel sub, final BoundingBox3dc bb,
                             final Pose3dc pose, final Vector3d localMin, final Vector3d localMax) {
        final Vector3d worldCenter = new Vector3d(
                (bb.minX() + bb.maxX()) * 0.5,
                (bb.minY() + bb.maxY()) * 0.5,
                (bb.minZ() + bb.maxZ()) * 0.5);
        final Vector3d localCenter = new Vector3d(
                (localMin.x + localMax.x) * 0.5,
                (localMin.y + localMax.y) * 0.5,
                (localMin.z + localMax.z) * 0.5);
        // 自校验：局部中心 → 世界 → 回局部，应当原地不动
        final Vector3d world = pose.transformPosition(new Vector3d(localCenter), new Vector3d());
        final Vector3d back = pose.transformPositionInverse(world, new Vector3d());
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[sketch-diag] body={} bboxWorld=({},{},{})..({},{},{}) pose.pos={} scale={} "
                        + "localBox=({},{},{})..({},{},{}) localCenter={} roundTripErr={}",
                bodyId.toString().substring(0, 8),
                bb.minX(), bb.minY(), bb.minZ(), bb.maxX(), bb.maxY(), bb.maxZ(),
                pose.position(), pose.scale(),
                localMin.x, localMin.y, localMin.z, localMax.x, localMax.y, localMax.z,
                localCenter, localCenter.distance(back));
    }

    /** 鼠标移动：更新高亮 / 落点预览。 */
    public static void hover(final Minecraft mc) {
        ensureSolver();
        if (!MODE.active()) {
            return;
        }
        final UUID body = MODE.session().renderBody();
        final Pose3dc pose = poseForRenderBody(body);
        if (pose == null) {
            return;
        }
        final Vec3 from = ModelCamera.rayOrigin(mc);
        final Vec3 dir = ModelCamera.rayDirection(mc);
        final Vector3d localFrom = toLocalPoint(pose, from);
        final Vector3d localDir = toLocalDir(pose, dir);
        // 指针在草图平面上的位置（先算它：拾取容差要用它做**像素差分**）✓
        final Vector3d uv = MODE.planePoint(localFrom, localDir);
        // ★★ 拾取容差：**屏幕上恒定**（6 像素在草图平面上的世界长度）✓
        //   以前是 `max(0.12, |射线起点 − 结构原点| * 0.02)` —— 结构原点可能在几百格
        //   之外（plot 局部原点，不是模型中心）⇒ 容差会变成几格 ⇒ 鼠标放哪儿都吸到
        //   同一个图元（用户实测：鼠标旁一直显示"点1"）。这也解释了为什么它跟正交
        //   投影的改动无关：容差本身就和画面尺度脱钩了。
        //   现在用"旁边 1 像素"的平面点差分 ⇒ 容差天然是 6px，透视/正交/缩放都对 ✓
        double tol = lastPickTolerance;
        double pointTol = lastPointPickTolerance;
        if (uv != null) {
            final double mx = com.ovo.sablestopnow.client.gui.lib.Ui.mouseXd();
            final double my = com.ovo.sablestopnow.client.gui.lib.Ui.mouseYd();
            final Vec3 from1 = ModelCamera.rayOriginAt(mc, mx + 1.0, my);
            final Vec3 dir1 = ModelCamera.rayDirectionAt(mc, mx + 1.0, my);
            final Vector3d uv1 = MODE.planePoint(toLocalPoint(pose, from1),
                    toLocalDir(pose, dir1));
            if (uv1 != null) {
                final double wpp = Math.hypot(uv1.x - uv.x, uv1.y - uv.y);
                tol = SketchStyle.pickRadiusPx() * wpp;
                pointTol = SketchStyle.pointPickRadiusPx() * wpp;
            }
        }
        // ⚠ 不能再用 0.6 世界格上限：拉远时它会把 6px 的命中范围截小。
        tol = Math.max(1.0e-9, tol);
        pointTol = Math.max(1.0e-9, pointTol);
        MODE.setPickTolerance(tol);
        MODE.setPointPickTolerance(pointTol);
        lastPickTolerance = tol;
        lastPointPickTolerance = pointTol;
        MODE.hover(localFrom, localDir);
        lastDiagUv = uv;
        lastDiagFrom = localFrom;
        lastDiagDir = localDir;
        final Sketch.Entity hovNow = MODE.hoveredEntity();
        if (hovNow == null ? lastHoverDesc != null : !hovNow.equals(lastHoverEntity)) {
            lastHoverEntity = hovNow;
            lastHoverDesc = describeEntity(hovNow);
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[diag-hover] entity={} uv=({},{}) tol={}", lastHoverDesc,
                    String.format(java.util.Locale.ROOT, "%.3f", uv == null ? 0 : uv.x),
                    String.format(java.util.Locale.ROOT, "%.3f", uv == null ? 0 : uv.y),
                    String.format(java.util.Locale.ROOT, "%.4f", tol));
        }

        // 编辑阶段顺便把鼠标落点交给渲染器画橡皮筋。
        // ⚠ 用 MODE.previewUv() 而不是这里的原始 uv：预览要显示的是**真按下去会用的点**，
        // 已经过关键点吸附与水平/竖直推理。喂原始 uv 的话，预览会落在光标处、
        // 松手却吸到别处 —— 看起来就是"预览在骗人"。
        lastCursorUv = uv; // 拖动尺寸要用"指针在平面上的位置" ✓ 与命中同一套坐标 ✓
        final double[] preview = MODE.previewUv();
        // ★ 把"真按下去会用的点"推进会话 ✓（与上面注释同一口径 ✓ 不用原始 uv ✗）
        //   ⇒ 智能尺寸的 preview(...) 靠它做**方位自动捕捉**（平行/水平/竖直 ✓）
        //     左栏面板也读同一处状态 ⇒ 三处联动 ✓ 不会各算一套 ✗
        if (preview != null) {
            MODE.session().setHover(preview[0], preview[1]);
        } else if (uv != null) {
            MODE.session().setHover(uv.x, uv.y);
        }
        if (preview == null) {
            SketchRenderer.clearPreviewPoint();
        } else {
            SketchRenderer.setPreviewPoint(preview[0], preview[1]);
        }
        diagUv(uv, localFrom, localDir);
    }

    /** 指针在草图平面上的 uv ✓（每帧由 {@link #hover} 更新 ✓ 拖动标签用 ✓）。 */
    @Nullable
    private static Vector3d lastCursorUv;

    // ================= 诊断快照（用户要求：日志抓全，一次测试定位问题） =================
    private static double lastPickTolerance = 0.15;
    private static double lastPointPickTolerance = 0.20;
    @Nullable
    private static Vector3d lastDiagUv;
    @Nullable
    private static Vector3d lastDiagFrom;
    @Nullable
    private static Vector3d lastDiagDir;
    @Nullable
    private static Sketch.Entity lastHoverEntity;
    @Nullable
    private static String lastHoverDesc;

    /** 图元的简短描述（诊断日志用）✓ */
    private static String describeEntity(@Nullable final Sketch.Entity e) {
        if (e == null) {
            return "none";
        }
        final int[] v = e.vars();
        final StringBuilder sb = new StringBuilder(e.kind().name());
        sb.append('(');
        for (int i = 0; i < Math.min(4, v.length); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v[i]);
        }
        return sb.append(')').toString();
    }

    /**
     * 一行诊断快照：草图阶段 / 指针 uv / 拾取容差 / 当前悬停图元 ✓
     * 由 {@code ModelDiag} 每秒拼进总日志。
     */
    public static String diagSummary(final Minecraft mc) {
        if (!MODE.active() || MODE.session() == null) {
            return "sketch=off";
        }
        final String f3 = "%.3f";
        final StringBuilder sb = new StringBuilder(120);
        sb.append("sketch=").append(MODE.session().stage());
        if (lastDiagUv != null) {
            sb.append(" uv=(")
                    .append(String.format(java.util.Locale.ROOT, f3, lastDiagUv.x)).append(',')
                    .append(String.format(java.util.Locale.ROOT, f3, lastDiagUv.y)).append(')');
        }
        if (lastDiagFrom != null) {
            sb.append(" from=(")
                    .append(String.format(java.util.Locale.ROOT, "%.2f", lastDiagFrom.x)).append(',')
                    .append(String.format(java.util.Locale.ROOT, "%.2f", lastDiagFrom.y)).append(',')
                    .append(String.format(java.util.Locale.ROOT, "%.2f", lastDiagFrom.z)).append(')');
        }
        if (lastDiagDir != null) {
            sb.append(" dir=(")
                    .append(String.format(java.util.Locale.ROOT, f3, lastDiagDir.x)).append(',')
                    .append(String.format(java.util.Locale.ROOT, f3, lastDiagDir.y)).append(',')
                    .append(String.format(java.util.Locale.ROOT, f3, lastDiagDir.z)).append(')');
        }
        sb.append(" tol=").append(String.format(java.util.Locale.ROOT, "%.4f", lastPickTolerance));
        sb.append(" hover=").append(lastHoverDesc == null ? "none" : lastHoverDesc);
        sb.append(" mouse=(")
                .append(String.format(java.util.Locale.ROOT, "%.0f",
                        com.ovo.sablestopnow.client.gui.lib.Ui.mouseXd())).append(',')
                .append(String.format(java.util.Locale.ROOT, "%.0f",
                        com.ovo.sablestopnow.client.gui.lib.Ui.mouseYd())).append(')');
        return sb.toString();
    }

    /** 指针的平面 uv ✓；还没算出来时返回 null ✓。 */
    @Nullable
    public static double[] cursorUv() {
        final Vector3d uv = lastCursorUv;
        return uv == null ? null : new double[] {uv.x, uv.y};
    }

    private static long lastUvDiagMs;
    private static double lastU;
    private static double lastV;

    /**
     * 落点诊断（每秒最多一行，且 u/v 都几乎没变时不打）。
     *
     * <p>排查「直线/矩形塌成一条线」用：那组现象合起来只有一个解释 ——
     * **平面坐标里有一个分量取不到变化**（v 恒定 → 所有线共线、矩形高度为 0），
     * 而圆只依赖圆心与半径、所以看着正常。这行直接把 u/v 印出来，一看便知。
     */
    private static void diagUv(@Nullable final Vector3d uv, final Vector3d localFrom,
                               final Vector3d localDir) {
        if (uv == null) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (now - lastUvDiagMs < 1000L) {
            return;
        }
        if (Math.abs(uv.x - lastU) < 1.0e-6 && Math.abs(uv.y - lastV) < 1.0e-6) {
            return;
        }
        lastUvDiagMs = now;
        lastU = uv.x;
        lastV = uv.y;
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[sketch-diag] cursor uv=({}, {})  rayLocalFrom={} rayLocalDir={}",
                String.format(java.util.Locale.ROOT, "%.4f", uv.x),
                String.format(java.util.Locale.ROOT, "%.4f", uv.y),
                localFrom, localDir);
    }

    /**
     * 左键。
     *
     * @return true 表示这次点击被草图模式消费了（调用方不要再往下走拾取/拖拽）
     */
    /**
     * **双击改值**：改一条**已有**约束的值并立刻求解 ✓（= SolidWorks 的"输入新值 ⇒ 模型实时驱动更新"✓）。
     *
     * <p>为什么按 {@code constraintIndex} 改 ✗✓：双击命中的是屏幕上那个标签 ✓
     * 而标签来自 {@code SketchMeasure.Dimension} ✓ 它自带所对应的约束下标 ✓✓
     * ⇒ 改的就是"玩家看到的那一条"✓ 不存在"点 A 改了 B"✗。
     *
     * <p>只**改值**不换类型 ✓（类型要换 ⇒ 用面板的候选按钮或右键锁定 ✓ 语义分开 ✓）。
     *
     * @return true = 确实改了并求解了 ✓
     */
    /**
     * **求解诊断** ✓：一处写、多点位调用 ✓（用户要求：要写日志就一次写足 ✓ 别反复重测 ✗）。
     *
     * <p>打印 约束数 / 是否满足 / 未满足数 / 迭代数 / 求解异常 —— 定位"无法求解"必需的全部信息 ✓。
     */
    private static void logSolve(final String tag, final int kind, final double value,
                                  final int varCount) {
        final var r = MODE.lastSolve();
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[sketch-solve] {}: kind={} value={} vars={} ok={} satisfied={} unsatisfied={} iters={} err={}",
                tag, kind, String.format(java.util.Locale.ROOT, "%.4f", value), varCount,
                r != null && r.ok(), r != null && r.satisfied(),
                r == null ? -1 : r.unsatisfied(), r == null ? -1 : r.iterations(),
                MODE.lastSolveError() == null ? "-" : MODE.lastSolveError());
    }

    /**
     * **删除一个尺寸（及其约束）** ✓ —— 改值框上「删除」按钮走这里 ✓。
     *
     * <p>用户要求："设置尺寸的 modify 框应该是确定和删除键，删除就是删除这个尺寸和相关约束" ✓。
     * 几何保持在原地（只去掉约束 ✓ 与 SolidWorks 一致 ✓），随后再解一次以刷新显示 ✓。
     */
    public static boolean deleteDimension(final int constraintIndex) {
        final var session = MODE.session();
        final var work = session == null ? null : session.working();
        if (work == null || constraintIndex < 0 || constraintIndex >= work.constraints().size()) {
            return false;
        }
        return session.runAction(() -> {
            work.removeConstraint(constraintIndex);
            // ★ 删除后**立刻清掉选中**：否则键盘 Delete 的重复事件会沿下标继续删下去
            //   （用户实测"删除尺寸约束时崩溃 / 大量卡顿"）✓
            if (session.selectedConstraint() >= constraintIndex) {
                session.selectConstraint(-1);
            }
            // ★ 以"约束下标"为键的 HUD/渲染状态要整体前移，否则拖拽位置会套到别的尺寸上 ✓
            com.ovo.sablestopnow.client.SketchHud.onConstraintRemoved(constraintIndex);
            com.ovo.sablestopnow.client.SketchRenderer.onConstraintRemoved(constraintIndex);
            MODE.solve();
            logSolve("delete-after", 0, 0.0, 0);
            com.ovo.sablestopnow.client.model.ModelMode.prompt("model.dim.deleted");
            return true;
        });
    }

    public static boolean applyDimensionValue(final int constraintIndex, final double value) {
        final var session = MODE.session();
        if (session == null) {
            return false;
        }
        final var work = session.working();
        if (work == null || constraintIndex < 0
                || constraintIndex >= work.constraints().size()) {
            return false;
        }
        return session.runAction(() -> {
        final var c = work.constraints().get(constraintIndex);
        // ★ 保留原约束值的**符号**：水平/竖直距离在求解器里是**有符号**的，
        //   而显示给玩家看的是绝对值。改值时若直接写 +|v|，当几何本来是负向时
        //   约束就与几何方向冲突 ⇒ 求解器"无法满足、已回滚"（用户实测）。
        final double signedValue = c.value() == 0.0
                ? value
                : (c.value() < 0.0 ? -Math.abs(value) : Math.abs(value));
        work.replaceConstraint(constraintIndex,
                new com.ovo.sablestopnow.sketch.Sketch.Constraint(c.kind(), c.operands(),
                        signedValue));
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[sketch-solve] edit: idx={} kind={} old={} new={}",
                constraintIndex, c.kind(),
                String.format(java.util.Locale.ROOT, "%.4f", c.value()),
                String.format(java.util.Locale.ROOT, "%.4f", signedValue));
        MODE.solve();
        logSolve("edit-after", c.kind(), signedValue,
                c.operands() == null ? -1 : c.operands().length);
        // ★ 明确反馈 ✓：改值后若求解器**没满足**（或触发塌陷回滚 ✓）⇒ 提示 + **草图闪红** ✓
        //   为什么必须提示 ✗✓：否则就是用户实测的"确定后却没有改变"✗ —— 玩家分不清"没生效"和"做不到"✗
        //   为什么闪红 ✗✓：回滚后几何恢复原样、残差重新为 0 ⇒ DOF 判据看不出失败，
        //   只在提示条里说一句"无法满足"玩家很容易错过（用户实测："草稿未变红"）。
        final var solved = MODE.lastSolve();
        if (solved == null || !solved.ok()) {
            // ★ 诊断（用户要求确认"是不是草图数据有问题"）：
            //   失败时把**与该尺寸共享操作数**的所有约束打出来 —— 如果有两条同 kind
            //   同操作数的，说明数据里确实有重复（进入编辑时的 repair 会清掉）。
            try {
                final StringBuilder sb = new StringBuilder();
                for (int i = 0; i < work.constraints().size(); i++) {
                    final var o = work.constraints().get(i);
                    boolean share = false;
                    for (final int a : o.operands()) {
                        for (final int b : c.operands()) {
                            if (a == b) {
                                share = true;
                            }
                        }
                    }
                    if (share) {
                        sb.append(" [").append(i).append(':').append(o.kind())
                                .append('=').append(String.format(java.util.Locale.ROOT,
                                        "%.4f", o.value())).append(']');
                    }
                }
                com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                        "[sketch-solve] unsat: kind={} new={} constraints={} sharing={}",
                        c.kind(), String.format(java.util.Locale.ROOT, "%.4f", signedValue),
                        work.constraints().size(), sb);
            } catch (final Throwable ignored) {
                // 诊断失败不能影响主流程
            }
            com.ovo.sablestopnow.client.model.ModelMode.prompt("model.dim.unsatisfied");
            return false;
        }
        return true;
        });
    }
    /**
     * **右键**：循环锁定对齐方式 ✓（SolidWorks 的"右键锁定当前对齐/尺寸类型"✓）。
     *
     * <p>顺序：候选 0 → 候选 1 → … → **取消锁定**（回到自动捕捉 ✓）→ 候选 0 …
     * 锁定时画面上已有锁定环 ✓（SketchHud 里 ✓ 读的是同一个 {@code lockedVariant} ✓）。
     *
     * @return true = 这次右键被草图消费了（调用方不要再当成"取消/返回"✗）
     */
    public static boolean rightClick() {
        if (!MODE.active() || MODE.session() == null
                || MODE.session().tool() != com.ovo.sablestopnow.sketch.SketchSession.Tool.DIMENSION) {
            return false;
        }
        final var session = MODE.session();
        final var work = session.working();
        final var picked = session.selection();
        if (work == null || picked.isEmpty() || picked.size() > 2) {
            return false;
        }
        final var dim = com.ovo.sablestopnow.sketch.SketchMeasure.smartDimension(work, picked);
        if (dim == null) {
            return false;
        }
        final int count = com.ovo.sablestopnow.sketch.SketchMeasure.variants(work, dim).size();
        if (count <= 1) {
            return true; // 只有一种候选 ⇒ 右键无事可做，但仍消费掉 ✓ 免得被当成取消 ✗
        }
        int next = session.lockedVariant() + 1;
        if (next >= count) {
            next = -1; // 绕过一圈 ⇒ 回到自动捕捉 ✓
        }
        session.lockVariant(next);
        com.ovo.sablestopnow.client.model.ModelMode.prompt(next < 0
                ? "model.smart.unlocked" : "model.smart.locked");
        return true;
    }

    private static long lastClickMs;
    private static double lastClickX = Double.NaN;
    private static double lastClickY = Double.NaN;

    public static boolean click(final Minecraft mc) {
        ensureSolver();
        if (!MODE.active()) {
            return false;
        }
        // ★★ 修实测"零长直线 / 手柄长度 0 / 贝塞尔变直线"的**共同根因** ✓✓
        //   现象：一次点击被**处理两次**（同一位置、极短时间内的第二次到达）
        //   ⇒ 每个点被落两次 ⇒ 手柄长度 0、贝塞尔控制点与端点重合（看着变直线）✓
        //   ⇒ 这里做**去重**：70ms 内、3 像素内视为同一次点击，直接吞掉 ✓
        final double mxNow = mc.mouseHandler.xpos();
        final double myNow = mc.mouseHandler.ypos();
        final long msNow = System.currentTimeMillis();
        if (msNow - lastClickMs < 70L
                && Math.hypot(mxNow - lastClickX, myNow - lastClickY) < 3.0) {
            return true; // 重复到达 ⇒ 丢掉，但**消费掉**（不要让它变成别的操作）✓
        }
        lastClickMs = msNow;
        lastClickX = mxNow;
        lastClickY = myNow;
        final UUID body = MODE.session().renderBody();
        final Pose3dc pose = poseForRenderBody(body);
        if (pose == null) {
            return false;
        }
        final Vec3 from = ModelCamera.rayOrigin(mc);
        final Vec3 dir = ModelCamera.rayDirection(mc);
        final Vector3d localFrom = toLocalPoint(pose, from);
        final Vector3d localDir = toLocalDir(pose, dir);
        // ⚠ 诊断必须**无条件**打，而且要记下点击**之前**的阶段。
        // 之前我是"点击之后阶段仍是 CHOOSING_PLANE 才打"——于是成功的那次反而没有日志，
        // 我因此白白查了好几轮。失败的日志能定位失败，成功的日志才能确认成功。
        // ★ 选基准面阶段：**点已有的基准面特征**也能开草图 ✓（用户要求"进入草图时能在右边栏/模型上选它"）
        {
            final var ss = MODE.session();
            if (ss != null && ss.stage() == com.ovo.sablestopnow.sketch.SketchSession.Stage.CHOOSING_PLANE
                    && mc.level != null) {
                // ★ 先用统一的基准面方框拾取（与渲染高亮同一份命中数据）
                final com.ovo.sablestopnow.client.model.PlanePick.Hit ph =
                        com.ovo.sablestopnow.client.model.PlanePick.pickNow(mc);
                if (ph != null && choosePlaneAt(ph.body(),
                        new org.joml.Vector3d(ph.localHit()),
                        new org.joml.Vector3d(ph.plane().nx(), ph.plane().ny(),
                                ph.plane().nz()).normalize())) {
                    com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                            "[sketch-plane] picked datum plane feature id={}", ph.solidId());
                    return true;
                }
                for (final com.ovo.sablestopnow.sketch.Solid sd
                        : com.ovo.sablestopnow.sketch.SolidClientState.in(
                                mc.level.dimension().location())) {
                    if (!(sd.shape() instanceof final com.ovo.sablestopnow.sketch.Solid.Shape.Plane pl)) {
                        continue;
                    }
                    if (MODE.session() == null || !sd.body().equals(MODE.session().body())) {
                        continue; // 只接受当前编辑定义自己的基准面
                    }
                    final double[] o = pl.offsetOrigin();
                    final org.joml.Vector3d n = new org.joml.Vector3d(pl.nx(), pl.ny(), pl.nz());
                    final double denom = localDir.dot(new org.joml.Vector3d(n.x, n.y, n.z));
                    if (Math.abs(denom) < 1.0e-6) {
                        continue;
                    }
                    final double t = new org.joml.Vector3d(o[0], o[1], o[2])
                            .sub(localFrom).dot(n) / denom;
                    if (t <= 0.0) {
                        continue;
                    }
                    final org.joml.Vector3d hitP = new org.joml.Vector3d(localFrom).fma(t, localDir);
                    // 命中点必须落在该面片附近（半宽 1.0 + 一点余量）
                    final org.joml.Vector3d rel = new org.joml.Vector3d(hitP)
                            .sub(new org.joml.Vector3d(o[0], o[1], o[2]));
                    if (Math.abs(rel.x) > 1.4 || Math.abs(rel.y) > 1.4 || Math.abs(rel.z) > 1.4) {
                        continue;
                    }
                    if (choosePlaneAt(sd.body(), new org.joml.Vector3d(hitP), n)) {
                        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                                "[sketch-plane] picked datum plane feature idx={}", sd.index());
                        return true;
                    }
                }
            }
        }
        final var stageBefore = MODE.stage();
        // ★ 需求 ⑦：点击落在**草图原点（基准点）**附近 ⇒ 本次落点吸到原点 ✓
        //   ⚠ 这个锚点（stageBefore）在 click() 里**唯一** ✓ —— 上一版我用
        //     `final Vector3d localDir = toLocalDir(...)` 当锚点，它在两个方法里都有 ✗
        //     结果插了两份、清理时又把边界算错 ⇒ 只能回滚重来 ✓ 记住这个坑 ✓。
        final var skSess0 = MODE.session();
        if (skSess0 != null
                && skSess0.stage() == com.ovo.sablestopnow.sketch.SketchSession.Stage.EDITING
                && skSess0.originSnap() && !skSess0.originAnchored()) {
            final Vector3d uvAtOrigin = MODE.planePoint(localFrom, localDir);
            if (uvAtOrigin != null && Math.hypot(uvAtOrigin.x, uvAtOrigin.y) <= 0.005) {
                skSess0.forceSnapOrigin();
            }
        }
        // ★ 开启"画线时终点也落吸附约束" ✓（客户端专属 ⇒ 离线用例不受影响 ✓）
        if (MODE.session() != null) {
            MODE.session().setSnapLineEnd(true);
            // ★ 需求 ④：客户端开启"画弧时生成两条辅助线"✓（离线用例不受影响 ✓）
            MODE.session().setArcHandles(true);
            // ★ 需求 ⑤：客户端开启"画贝塞尔时生成两条手柄辅助线"✓
            MODE.session().setBezierHandles(true);
        }
        // Ctrl 按下 = 多选增删。读键盘只能在客户端这一层做（SketchMode 不依赖 Minecraft）。
        // ★ 智能尺寸工具：左键 = 在指针处**放置**当前预览到的候选 ✓（SolidWorks 的左键放置 ✓）
        //   必须在这里拦 ✗ —— SketchMode 只管画图元、不知道"工具"这回事 ✓。
        //   放置走 dimensionWith ✓ ⇒ 自带**过定义拦截**（同几何同种约束 ⇒ 改值而非新建 ✓✓）
        if (MODE.session().tool() == com.ovo.sablestopnow.sketch.SketchSession.Tool.DIMENSION) {
            final var session = MODE.session();
            final var work = session.working();
            final var picked = session.selection();
            // ★ 修实测根因 ✓：智能尺寸下**第一次点图元要能选中它** ✓
            //   （以前这里直接去"放置"✗ ⇒ 选择恒为空 ⇒ 预览永远不出现 ✗✓）
            //   SolidWorks 的做法 ✓：点实体 ⇒ 选中并开始预览 ✓；已有选择时再点 ⇒ 放置 ✓。
            final Vector3d uvPick = MODE.planePoint(localFrom, localDir);
            final var hit = uvPick == null ? null
                    : session.pickEntity(uvPick.x, uvPick.y,
                            MODE.pickTolerance(), MODE.pointPickTolerance());
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[sketch-dim] click: hit={} selection={} entities={} constraints={}",
                    hit == null ? "none" : hit.kind(), picked.size(),
                    work == null ? -1 : work.entities().size(),
                    work == null ? -1 : work.constraints().size());
            // ★ SolidWorks 语义 ✓（我前两版各错一次 ✗ 这是修正版 ✓）：
            //     点**图元** ⇒ 加入选择（最多两个 ✓）  点**空白** ⇒ 用当前选择**放置** ✓
            //   为什么必须这样 ✗✓：若"点第二个图元"就直接放置 ⇒ 永远选不中第二个 ✗
            //     ⇒ 两图元尺寸（线线距离 / 两线夹角 ✓ 需求 (3) ✓）走不通 ✗
            // ★ 用户要求：**智能尺寸要能吃到"圆心/端点"这类图元上的点** ✓✓
            //   用户实测："先选择线段，再点击圆心，此时理应设置圆心到线段距离，然而设置的是线段长度" ✗
            //   原因 ✓：点击只认**图元**，圆心不是图元 ⇒ "点空白"被当成"放置"，于是把选择里的线标了长度 ✗。
            //   做法 ✓：命中图元之前先看**当前吸附点**（悬停时已经算好 ⇒ 复用 ✓ 不新增 API ✓）
            //     —— 选中的是一条线、且吸附到圆心/端点 ⇒ 直接落"点到直线的距离" ✓
            //     （值取**当前实测** ⇒ 落下去是零改动 ✓ 玩家随后双击改值 ✓）
            final var snapKp = MODE.snapAt();
            if (hit == null && picked.size() == 1 && work != null && snapKp != null
                    && (snapKp.kind() == com.ovo.sablestopnow.sketch.SketchSession.KeyKind.CENTER
                            || snapKp.kind() == com.ovo.sablestopnow.sketch.SketchSession.KeyKind.ENDPOINT)
                    && snapKp.px() >= 0 && snapKp.py() >= 0
                    && picked.get(0).kind() == com.ovo.sablestopnow.sketch.Sketch.EntityKind.LINE) {
                final int[] lv = picked.get(0).vars();
                final double axp = work.variable(lv[0]);
                final double ayp = work.variable(lv[1]);
                final double bxp = work.variable(lv[2]);
                final double byp = work.variable(lv[3]);
                final double lenp = Math.hypot(bxp - axp, byp - ayp);
                if (lenp > 1.0e-9) {
                    final double pxp = work.variable(snapKp.px());
                    final double pyp = work.variable(snapKp.py());
                    final double distp = Math.abs((byp - ayp) * (pxp - axp)
                            - (bxp - axp) * (pyp - ayp)) / lenp;
                    final int[] pvars = {snapKp.px(), snapKp.py(), lv[0], lv[1], lv[2], lv[3]};
                    final boolean pOk = session.dimensionWith(
                            com.ovo.sablestopnow.sketch.SketchSolver.POINT_LINE_DISTANCE, distp, pvars);
                    com.ovo.sablestopnow.client.model.ModelMode.prompt(pOk
                            ? "model.measure.added" : "model.measure.not_lockable");
                    if (pOk) {
                        session.clearSelection();
                        MODE.solve();
                        final int pci = session.dimensionIndexOf(
                                com.ovo.sablestopnow.sketch.SketchSolver.POINT_LINE_DISTANCE, pvars);
                        if (pci >= 0) {
                            com.ovo.sablestopnow.client.SketchHud.openEdit(
                                    pci, "model.dim.distance", distp);
                        }
                    }
                    return true;
                }
            }
            // ★ 需求：**基准点（原点）等虚拟关键点也要能选成点** ✓
            //   实测"先选线、再点基准点 ⇒ 想标点到线距离却选不上"✗
            //   原因：原点不是图元 ⇒ pickEntity 命中不了 ⇒ 被当成"点空白放置"✗
            //   ⇒ 没命中图元时，先在关键点处生成/复用一个点图元并选中 ✓
            //     之后点空白即落"点 ↔ 线 距离" ✓（圆心/端点仍走上面那条快速路径 ✓）
            if (hit == null && work != null) {
                final var keyPt = session.pointEntityAt(
                        session.hoverU(), session.hoverV(), MODE.pointPickTolerance());
                if (keyPt != null && !session.isSelected(keyPt)) {
                    if (picked.size() >= 2) {
                        session.clearSelection();
                    }
                    session.toggleEntity(keyPt);
                    return true;
                }
            }
            if (hit != null) {
                if (picked.size() >= 2) {
                    session.clearSelection(); // 已选两个还想选 ⇒ 从这一个重新开始 ✓ 不至于卡住 ✓
                }
                session.toggleEntity(hit);
                return true; // 只负责选中 ✓ 不放置 ✗
            }
            if (work != null && !picked.isEmpty() && picked.size() <= 2) {
                final var cand = com.ovo.sablestopnow.sketch.SketchMeasure.preview(
                        work, picked, session.hoverU(), session.hoverV(), session.lockedVariant());
                if (cand != null) {
                    com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                            "[sketch-solve] place: kind={} value={} vars={} label={}",
                            cand.solverKind(),
                            String.format(java.util.Locale.ROOT, "%.4f", cand.value()),
                            cand.vars() == null ? -1 : cand.vars().length, cand.labelKey());
                    final boolean placed = session.dimensionWith(
                            cand.solverKind(), com.ovo.sablestopnow.sketch.SketchMeasure.solverValue(cand),
                                    cand.vars()); // ★ 直径候选以**半径**落约束 ✓（否则圆弧无解 ✗）
                    MODE.solve();
                    logSolve("place-after", cand.solverKind(), cand.value(),
                            cand.vars() == null ? -1 : cand.vars().length);
                    com.ovo.sablestopnow.client.model.ModelMode.prompt(placed
                            ? "model.measure.added" : "model.measure.not_lockable");
                    if (placed) {
                        // 放完就清 ✓（「尺寸链/保留基准」与「标注为尺寸」已按用户要求删除）
                        session.clearSelection();
                        // ★ 立刻在**鼠标旁**弹出改值小框 ✓（SolidWorks 的 Modify 框 ✓ 用户要求 ✓）
                        //   下标必须用"同 kind 同操作数"找出来的**真实下标** ✓
                        //   （原来用 size()-1 ✗：过定义拦截走**替换**时约束数量不变 ⇒ 会指到别的约束 ✗
                        //     表现正是用户实测的"线线距离确定后几何没有改变"✗）
                        final int ci = session.dimensionIndexOf(cand.solverKind(), cand.vars());
                        if (ci >= 0) {
                            SketchHud.openEdit(ci, cand.labelKey(), cand.value()); // 改值框回填**显示值**（直径时是 2r ✓）
                        }
                }
            }
            }
            return true; // 消费掉 ✓ 不让草图模式再把它当成"落点"✗
        }
        final boolean additive = net.minecraft.client.gui.screens.Screen.hasControlDown();
          // ★ item 3：**双击已有文本 ⇒ 打开编辑框** ✓（用户要求"双击可以修改"）
          if (MODE.session() != null
                  && MODE.session().tool() == com.ovo.sablestopnow.sketch.SketchSession.Tool.SELECT) {
              final double hu = MODE.session().hoverU();
              final double hv = MODE.session().hoverV();
              final int ti = MODE.session().working() == null ? -1
                      : MODE.session().working().textAt(hu, hv);
              if (ti >= 0) {
                  final long now = System.currentTimeMillis();
                  if (now - lastTextClickAt < 350L
                          && Math.abs(hu - lastTextU) < 0.25 && Math.abs(hv - lastTextV) < 0.25) {
                      openTextEditor(ti);
                      lastTextClickAt = 0L;
                      return true;
                  }
                  lastTextClickAt = now;
                  lastTextU = hu;
                  lastTextV = hv;
              }
          }

        final boolean consumed = MODE.click(localFrom, localDir, additive);
        diagPlaneClick(stageBefore, consumed, MODE.stage(), MODE.planes().size());
        if (!consumed) {
            return false;
        }
        // 刚建好草图 / 正在编辑，把当前草图 id 同步给渲染器（高亮用）
        SketchRenderer.setEditing(MODE.editingId());
        // 用户反馈 R6-1：在零件编辑空间点击“坐标轴组成的平面”（三块基准板）也会
        // 直接走 SketchMode.click 进入编辑，之前漏了自动正视 ⇒ 这里补上。
        if (stageBefore == com.ovo.sablestopnow.sketch.SketchSession.Stage.CHOOSING_PLANE
                && MODE.stage() == com.ovo.sablestopnow.sketch.SketchSession.Stage.EDITING) {
            final Sketch workingNow = MODE.working();
            if (workingNow != null && workingNow.plane() != null) {
                alignCameraTo(toWorldNormalForSession(workingNow.plane().normal()));
                centerCameraOnSketch(workingNow);
                com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                        "[sketch-plane] datum plane picked, auto face-on normal=({},{},{})",
                        String.format(java.util.Locale.ROOT, "%.3f", workingNow.plane().normal().x),
                        String.format(java.util.Locale.ROOT, "%.3f", workingNow.plane().normal().y),
                        String.format(java.util.Locale.ROOT, "%.3f", workingNow.plane().normal().z));
            }
        }
          // ★ item 3：刚画出来的文字图元 ⇒ 立刻弹编辑框（"画出来没有输入框"）
          final int freshText = MODE.session() == null ? -1 : MODE.session().consumeCreatedText();
          if (freshText >= 0) {
              openTextEditor(freshText);
          }
        diagEntity();
        return true;
    }

    /** 双击检测：上次点中文本的时间与位置 ✓ */
    private static long lastTextClickAt = 0L;
    private static double lastTextU = 0.0;
    private static double lastTextV = 0.0;

    /** 打开某个文本图元的编辑框（模态；保存后写回并同步）✓ */
    public static void openTextEditor(final int index) {
        final net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc == null || MODE.session() == null || MODE.session().working() == null) {
            return;
        }
        final com.ovo.sablestopnow.sketch.Sketch work = MODE.session().working();
        if (index < 0 || index >= work.texts().size()) {
            return;
        }
        final com.ovo.sablestopnow.sketch.Sketch.TextNote note = work.texts().get(index);
        mc.setScreen(new com.ovo.sablestopnow.client.gui.TextNoteEditScreen(mc.screen, note,
                new com.ovo.sablestopnow.client.gui.TextNoteEditScreen.Sink() {
                    @Override
                    public void save(final String text, final int argb, final double scale,
                                     final double rotationDeg) {
                        final var session = MODE.session();
                        if (session == null || session.working() != work) {
                            return; // 编辑框开着时已经退出/换草图：不要改到别的草图
                        }
                        session.runActionVoid(() -> work.replaceText(index, note.withText(text)
                                .withLook(argb, scale, rotationDeg)));
                        com.ovo.sablestopnow.network.SketchNetworking.sendSave(work);
                        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                                "[sketch-text] saved idx={} chars={} scale={} rot={}",
                                index, text.length(), scale, rotationDeg);
                    }

                    @Override
                    public void delete() {
                        final var session = MODE.session();
                        if (session == null || session.working() != work) {
                            return;
                        }
                        session.runActionVoid(() -> work.removeText(index));
                        com.ovo.sablestopnow.network.SketchNetworking.sendSave(work);
                        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                                "[sketch-text] deleted idx={}", index);
                    }
                }));
        com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch-text] editor opened idx={}", index);
    }

    /** 点击诊断：记录点击**前后**的阶段与实际有没有被消费（无条件打）。 */
    private static void diagPlaneClick(final Object stageBefore, final boolean consumed,
                                       final Object stageAfter, final int plates) {
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[sketch-diag] click: stage {} -> {} consumed={} plates={}",
                stageBefore, stageAfter, consumed, plates);
    }

    /** 最近一次完成图元后的变量值（诊断「线/矩形塌成一条线」）。 */
    private static void diagEntity() {
        final com.ovo.sablestopnow.sketch.Sketch k = MODE.working();
        if (k == null || k.entities().isEmpty()) {
            return;
        }
        final var e = k.entities().get(k.entities().size() - 1);
        final StringBuilder sb = new StringBuilder();
        for (final int v : e.vars()) {
            sb.append(String.format(java.util.Locale.ROOT, "%.4f ", k.variable(v)));
        }
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[sketch-diag] entity #{} kind={} vars=[{}]  solved={}",
                k.entities().size(), e.kind(), sb.toString().trim(),
                MODE.lastSolve() == null ? "n/a"
                        : (MODE.lastSolve().ok() ? "ok" : "unsatisfied="
                                + MODE.lastSolve().unsatisfied()));
    }

    /**
     * 从设计树点进一张已有草图继续编辑。
     *
     * <p>客户端手上就是完整的一份（全量同步带回了变量/图元/约束），所以不必像施力点那样
     * 先向服务端拉一次 —— 直接进编辑。改完点「完成草图」时整张发回去。
     */
    public static void edit(final Sketch sketch) {
        ensureSolver();
        // ★ 进入编辑前先**修复历史数据**：旧版本允许同 kind+同操作数的约束重复存在，
        //   那些草图画什么都"过定义/无法满足"（用户怀疑"草图数据坏了"，确实如此）。
        //   注意必须在 MODE.edit 之前修，MODE 会从这张草图拷贝出工作副本 ✓
        if (sketch != null) {
            final int repaired = sketch.repairDuplicateConstraints();
            if (repaired > 0) {
                com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                        "[sketch] repaired {} duplicate constraints in sketch {}",
                        repaired, sketch.id().toString().substring(0, 8));
                com.ovo.sablestopnow.network.SketchNetworking.sendSave(sketch);
            }
        }
        final UUID renderBody;
        if (com.ovo.sablestopnow.client.part.ClientPartEditContext.isPartSpace()) {
            renderBody = sketch == null ? null : sketch.body();
        } else {
            renderBody = sketch == null ? null : renderBodyForPart(sketch.body());
        }
        MODE.edit(sketch, renderBody);
        resetHotkeyEdges();
        resetDragState();
        if (sketch != null) {
            com.ovo.sablestopnow.client.model.ModelUi.noteSketchSelected(sketch.id());
        }
        SketchRenderer.setEditing(sketch.id());
        // ★ 用户要求：**从右侧栏进入草图时也要自动正视** ✓
        if (sketch != null && sketch.plane() != null) {
            alignCameraTo(toWorldNormal(renderBody, sketch.plane().normal()));
            centerCameraOnSketch(sketch);
        }
    }

    /** 进入草图时把基准点缓动移到屏幕中心（目标点走 ModelCamera 的现有缓动）。 */
    private static void centerCameraOnSketch(final Sketch sketch) {
        if (sketch == null || sketch.plane() == null) {
            return;
        }
        final net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        final org.joml.Vector3d local = sketch.plane().origin();
        org.joml.Vector3d world = new org.joml.Vector3d(local);
        final UUID renderBody = com.ovo.sablestopnow.client.part.ClientPartEditContext.isPartSpace()
                ? null : MODE.session() == null ? sketch.body() : MODE.session().renderBody();
        final Pose3dc pose = poseForRenderBody(renderBody);
        if (pose != null) {
            world = pose.transformPosition(local, new org.joml.Vector3d());
        }
        com.ovo.sablestopnow.client.model.ModelCamera.followTarget(world);
    }

    /**
     * 用鼠标下那个**方块面**作为草图平面。
     *
     * <p>⚠ 坐标已经是 plot 局部系 —— {@code MateTargeting.BoxHit} 的 {@code baseBlock}
     * 实测就是局部坐标（日志里是 {@code BlockPos{x=20481032,...}}，2e7 量级），
     * 不需要再做任何世界↔局部的换算。这一点很容易搞反：它看着像"世界里的方块坐标"，
     * 其实是 plot 局部。换算两次就会得到一个偏移两千万格的平面。
     *
     * @return 是否真的建了草图
     */
    /**
     * 世界 +Y 在 **plot 局部系**里的方向 ✓
     *
     * <p>用途：草图平面的 v 轴 = “上方参考投影到面内”。屏幕的竖直由**世界** +Y 决定，
     * 所以贴面建草图时必须把世界上方换算进局部系；否则结构被物理旋转过时，
     * 草图 v 轴和屏幕竖直差一个结构旋转 ⇒ 正视时网格在窗口里是斜的（用户实测）。
     */
    private static org.joml.Vector3d worldUpLocal(
            final dev.ryanhcode.sable.sublevel.SubLevel body) {
        if (body == null) {
            return new org.joml.Vector3d(0, 1, 0);
        }
        final Pose3dc pose = com.ovo.sablestopnow.geom.ModelPick.poseOf(body);
        if (pose == null) {
            return new org.joml.Vector3d(0, 1, 0);
        }
        final org.joml.Quaterniond inv =
                new org.joml.Quaterniond(pose.orientation()).invert();
        return inv.transform(new org.joml.Vector3d(0, 1, 0));
    }

    public static boolean chooseFace(final com.ovo.sablestopnow.geom.ModelPick.BoxHit hit) {
        ensureSolver();
        final net.minecraft.core.BlockPos block = hit.baseBlock();
        final net.minecraft.core.Direction face = hit.baseFace();
        if (block == null || face == null) {
            return false;
        }
        // 面的中心 = 方块中心 + 半个法线；法线直接用方块面的轴向量
        final Vector3d center = new Vector3d(
                block.getX() + 0.5 + face.getStepX() * 0.5,
                block.getY() + 0.5 + face.getStepY() * 0.5,
                block.getZ() + 0.5 + face.getStepZ() * 0.5);
        final Vector3d normal = new Vector3d(face.getStepX(), face.getStepY(), face.getStepZ());
        // ⚠ 草图平面**必须**用 plot 局部法线（存档就是局部系），但相机必须用**世界**法线。
        //   ★★ 实测 bug：这条分支原来把局部法线直接丢给 alignCameraTo ⇒
        //     对**未对齐 MC 网格**的结构（被物理旋转过），视线沿的是局部法线而不是真实面的
        //     世界法线 ⇒ 进草图不正视。另外两条入口（基准面/模型面）都做了姿态变换，
        //     只有这条漏了。用 MateTargeting.worldAxis 只做旋转（不掺平移）✓
        final org.joml.Vector3d worldNormal = toWorldNormalForSession(normal);
        // ★★ 网格必须与**物理结构上的方块网格**平行（用户要求）：
        //   草图 u/v 由 plot 局部系推导（up = 局部 (0,1,0)）⇒ 与原版一致。
        //   ⚠ 不能用“世界上方”当参考：结构被旋转过时那样会让网格跟着世界转，
        //   反而偏离结构自己的方块网格。（窗口层面的“平”要靠相机 roll 解决，另做。）
        if (!MODE.chooseFace(center, normal)) {
            return false;
        }
        SketchRenderer.setEditing(MODE.editingId());
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[sketch-face-block] body={} local=({},{},{}) world=({},{},{})",
                hit.body() == null ? "?"
                        : hit.body().getUniqueId().toString().substring(0, 8),
                String.format(java.util.Locale.ROOT, "%.3f", normal.x),
                String.format(java.util.Locale.ROOT, "%.3f", normal.y),
                String.format(java.util.Locale.ROOT, "%.3f", normal.z),
                String.format(java.util.Locale.ROOT, "%.3f", worldNormal.x),
                String.format(java.util.Locale.ROOT, "%.3f", worldNormal.y),
                String.format(java.util.Locale.ROOT, "%.3f", worldNormal.z));
        alignCameraTo(worldNormal);
        centerCameraOnSketch(MODE.working());
        return true;
    }

    /**
     * **把相机正视到某个法线方向** ✓（"正视于"）。
     *
     * <p>从 {@link #chooseFace} 抽出来，供"以模型面为基准面"复用 ✓
     */
    /**
     * 把**局部**法线转成**世界**法线 ✓（子结构被旋转/移动过时必须转，否则"自动正视"不正 ✓
     * —— 用户实测："物理结构移动时进入草图自动正视并没有完全正视"）
     */
    /** 当前草图会话渲染位姿下的局部方向→世界方向（含激活实例变换）。 */
    public static org.joml.Vector3d toWorldNormalForSession(final org.joml.Vector3dc local) {
        final org.joml.Vector3d fallback = new org.joml.Vector3d(local).normalize();
        final UUID renderBody = MODE.session() == null ? null : MODE.session().renderBody();
        final Pose3dc pose = poseForRenderBody(renderBody);
        if (pose == null) {
            return fallback;
        }
        final Vector3d o = pose.transformPosition(new Vector3d(), new Vector3d());
        final Vector3d d = pose.transformPosition(new org.joml.Vector3d(local), new Vector3d()).sub(o);
        return d.lengthSquared() < 1.0e-12 ? fallback : d.normalize();
    }

    public static org.joml.Vector3d toWorldNormal(final java.util.UUID body,
                                                  final org.joml.Vector3dc local) {
        final net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        final org.joml.Vector3d fallback = new org.joml.Vector3d(local).normalize();
        if (mc == null || mc.level == null || body == null) {
            return fallback;
        }
        if (com.ovo.sablestopnow.client.part.ClientPartEditContext.isPartSpace()) {
            return fallback;
        }
        // R7-5：世界内编辑零件上的草图时，草图法线在**定义局部系**，必须先经
        // 零件实例变换（旋转/镜像）再经物理结构位姿，才能得到世界的正视方向。
        // 以前这里只用了 sub.renderPose()（只有结构位姿）⇒ 实例被旋转过的零件
        // 会从侧面/斜面对着草图。
        UUID renderBody = body;
        boolean isSublevel = com.ovo.sablestopnow.client.model.BoxPick.sub(mc.level, renderBody) != null;
        if (!isSublevel) {
            final UUID resolved = renderBodyForPart(body);
            if (resolved != null) {
                renderBody = resolved;
            }
        }
        Pose3dc pose = poseForRenderBody(renderBody);
        if (pose == null && !renderBody.equals(body)) {
            pose = poseForRenderBody(body);
        }
        if (pose == null) {
            final var sub = com.ovo.sablestopnow.client.model.BoxPick.sub(mc.level, renderBody);
            if (sub != null) {
                pose = sub.renderPose();
            }
        }
        if (pose == null) {
            return fallback;
        }
        final org.joml.Vector3d o0 = pose.transformPosition(new org.joml.Vector3d(0, 0, 0),
                new org.joml.Vector3d());
        final org.joml.Vector3d d = pose.transformPosition(
                        new org.joml.Vector3d(local), new org.joml.Vector3d())
                .sub(o0);
        return d.lengthSquared() < 1.0e-12 ? fallback : d.normalize();
    }

    public static void alignCameraTo(final org.joml.Vector3dc normal) {
        // ★ **进入草稿自动正视该面** ✓（用户要求 ✓ / SolidWorks 的"正视于"✓）
        //   视线方向 = 面法线的反向（从外面正对看进去 ✓）⇒ 反解 yaw/pitch ✓
        //   Minecraft 约定：look = (−sin(yaw)·cos(pitch), −sin(pitch), cos(yaw)·cos(pitch))
        //   ⇒ pitch = asin(−look.y) ✓  yaw = atan2(−look.x, look.z) ✓
        final double lx = -normal.x();
        final double ly = -normal.y();
        final double lz = -normal.z();
        final double pitchDeg = Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, -ly))));
        // ★ 需求 ⑧（用户："先正视和这个面垂直的面，再正视这个面"✓）：**滚转必须唯一确定** ✓
        //   我们这的相机只有 yaw/pitch（up = 世界竖直投影 ✓）⇒ 朝向完全由面法线决定 ✓
        //   但原来的 ±Y 分支写的是"**yaw 保持原样**" ✗ ⇒ 顶着面看下去时，
        //   网格会**跟着玩家原来的朝向转** ✓ ⇒ 这正是"网格不横平竖直"的来源 ✓
        //   ⇒ 改成 **yaw = 0**：屏幕右 = +X、屏幕上 = −Z ⇒ 网格与世界轴对齐 ✓
        //     （等价于用户说的"先侧看一个与它垂直的面、再正视它"⇒ 滚转被唯一确定 ✓）
        final double yawDeg = lx * lx + lz * lz < 1.0e-9
                ? 0.0
                : Math.toDegrees(Math.atan2(-lx, lz));
        com.ovo.sablestopnow.client.model.ModelCamera.alignTo((float) yawDeg, (float) pitchDeg);
        // ★ **自证式修正** ✓：不依赖"我对 yaw/pitch 符号的记忆"✗（真机上已出现 plates=0 的疑点 ✗）
        //   做法 ✓：算出**目标**视线方向，若它与面法线**同向**（说明相机朝着背面 ✗）
        //        就把 yaw 转 180°、pitch 取反再设一次 ✓ ⇒ 无论约定如何，结果都必然是"正对着面看"✓
        //
        //   ★★ 修实测 bug：这里原来读的是 `ModelCamera.lookVector()` —— 那是**当前**朝向，
        //      而 `alignTo` 只设了**目标**（yaw/pitch 还在缓动，此刻仍是旧视角）
        //      ⇒ 判据用的是上一个视角 ⇒ 有一半概率把**本来正确**的目标再翻 180°，
        //      相机跑到面的背后（看起来"没正视 / 从模型里看"）。
        //      现在用目标 yaw/pitch 解析算出的 look，正常恒为 dot=−1，永不翻转 ✓
        final var targetLook = com.ovo.sablestopnow.client.model.ModelCamera
                .viewFor((float) yawDeg, (float) pitchDeg);
        final double dot = targetLook.x * normal.x() + targetLook.y * normal.y()
                + targetLook.z * normal.z();
        if (dot > 0.0) {
            com.ovo.sablestopnow.client.model.ModelCamera.alignTo(
                    (float) (yawDeg + 180.0), (float) -pitchDeg);
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[sketch] face-on corrected: dotTarget={} ⇒ flipped",
                    String.format(java.util.Locale.ROOT, "%.3f", dot));
        }
    }

    /**
     * **以模型的一个面作为草图基准面** ✓（需求：草图能够用模型上的面做基准面，
     * 并把该平面的直线作为常驻、不可移动的参考线）。
     *
     * @return true = 这次点击被消费了
     */
    /**
     * 用**一个已有的基准面特征**作草图基准面 ✓（item 7：右栏点选基准面即可用它开草图）。
     */
    public static boolean choosePlaneAt(final java.util.UUID body,
                                        final org.joml.Vector3dc origin,
                                        final org.joml.Vector3dc normal) {
        ensureSolver();
        if (!MODE.chooseFace(new org.joml.Vector3d(origin), new org.joml.Vector3d(normal))) {
            return false;
        }
        SketchRenderer.setEditing(MODE.editingId());
        alignCameraTo(toWorldNormalForSession(normal));
        return true;
    }

    public static boolean choosePlaneAt(final org.joml.Vector3dc origin,
                                        final org.joml.Vector3dc normal) {
        ensureSolver();
        if (origin == null || normal == null) {
            return false;
        }
        if (!MODE.chooseFace(new org.joml.Vector3d(origin), new org.joml.Vector3d(normal))) {
            return false;
        }
        SketchRenderer.setEditing(MODE.editingId());
        alignCameraTo(normal);
        centerCameraOnSketch(MODE.working());
        com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch-plane] from feature plane ✓");
        return true;
    }

    public static boolean chooseModelFace(
            final com.ovo.sablestopnow.client.model.FeatureHover.Hit hit) {
        ensureSolver();
        // 只有**平面**能当基准面 ✓（曲面可以高亮，但不能建草图 ✓）
        if (hit == null || hit.kind() != com.ovo.sablestopnow.client.model.FeatureHover.Kind.FACE
                || !hit.face().planar()) {
            return false;
        }
        if (!MODE.chooseFace(hit.localCenter(), hit.localNormal())) {
            return false;
        }
        SketchRenderer.setEditing(MODE.editingId());
        // ★ 正视角度的法线优先从**世界三角面**算（子结构被移动/旋转后也准 ✓）
        org.joml.Vector3d worldNormal = null;
        if (hit.worldTris() != null && !hit.worldTris().isEmpty()) {
            final var tri = hit.worldTris().get(0);
            final org.joml.Vector3d a = new org.joml.Vector3d(tri[0].x, tri[0].y, tri[0].z);
            final org.joml.Vector3d b = new org.joml.Vector3d(tri[1].x, tri[1].y, tri[1].z);
            final org.joml.Vector3d c = new org.joml.Vector3d(tri[2].x, tri[2].y, tri[2].z);
            final org.joml.Vector3d n = new org.joml.Vector3d(b).sub(a)
                    .cross(new org.joml.Vector3d(c).sub(a));
            if (n.lengthSquared() > 1.0e-12) {
                worldNormal = n.normalize();
                // 与"局部法线转世界"的结果对一下符号（保证朝外）
                final org.joml.Vector3d ref = toWorldNormalForSession(hit.localNormal());
                if (worldNormal.dot(ref) < 0) {
                    worldNormal.negate();
                }
            }
        }
        alignCameraTo(worldNormal != null ? worldNormal
                : toWorldNormalForSession(hit.localNormal()));
        centerCameraOnSketch(MODE.working());
        // ★ 该面的直线 ⇒ 参考几何（常驻、不可移动、可被约束）✓
        final int refs = MODE.session() == null ? 0 : MODE.session().addReferenceLines(
                hit.face().segments());
        MODE.solve();
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[sketch-face] body={} normal=({},{},{}) segs={} refs+={}",
                hit.body() == null ? "?" : hit.body().toString().substring(0, 8),
                String.format(java.util.Locale.ROOT, "%.2f", hit.localNormal().x),
                String.format(java.util.Locale.ROOT, "%.2f", hit.localNormal().y),
                String.format(java.util.Locale.ROOT, "%.2f", hit.localNormal().z),
                hit.face().segments().size(), refs);
        return true;
    }

    /** 完成并提交给服务端；没在编辑就什么都不做。 */
    public static void finish() {
        final long t0 = System.nanoTime();
        com.ovo.sablestopnow.client.SketchHud.closeEdit(); // ★ 退出草图 ⇒ 关掉改值浮层 ✓（否则输入被挡住 ✓）
        final Sketch sketch = MODE.finish();
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[sketch] exit: anyOpen={} blocksWorldInput={} active={} stage={} tool={}",
                com.ovo.sablestopnow.client.gui.lib.Ui.anyOpen(),
                com.ovo.sablestopnow.client.gui.lib.Ui.blocksWorldInput(),
                com.ovo.sablestopnow.client.SketchClient.active(), MODE.stage(),
                MODE.session() == null ? "none" : MODE.session().tool());
        SketchRenderer.setEditing(null);
        resetHotkeyEdges();
        resetDragState();
        if (sketch != null) {
            com.ovo.sablestopnow.client.model.ModelUi.noteSketchSelected(sketch.id());
            SketchNetworking.sendSave(sketch);
        }
        System.out.println("[load] sketch-finish ms="
                + ((System.nanoTime() - t0) / 1_000_000L) + " saved=" + (sketch != null));
    }

    /** 放弃（不提交）。 */
    public static void cancel() {
        com.ovo.sablestopnow.client.SketchHud.closeEdit(); // ★ 取消草图 ⇒ 关掉改值浮层 ✓（否则输入被挡住 ✓）
        // ★★ 修实测"草图的尺寸和约束似乎不会保存" ✓✓
        //   原来 Esc/取消 = `MODE.cancel()` **丢掉整张草图的编辑** ✗
        //   而保存只在 `finish()` 里发一次 ⇒ 玩家按 Esc 退出时，刚做的尺寸/约束全没了 ✓
        //   ⇒ 现在**取消也保存**（有内容就存 ✓ 宁可多存也不丢工作 ✓）
        final var beforeCancel = MODE.session() == null ? null : MODE.session().working();
        final boolean hasWork = beforeCancel != null && !beforeCancel.constraints().isEmpty();
        if (hasWork) {
            com.ovo.sablestopnow.network.SketchNetworking.sendSave(beforeCancel);
        }
        MODE.cancel();
        com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                "[sketch] exit: anyOpen={} blocksWorldInput={} active={} stage={} tool={}",
                com.ovo.sablestopnow.client.gui.lib.Ui.anyOpen(),
                com.ovo.sablestopnow.client.gui.lib.Ui.blocksWorldInput(),
                com.ovo.sablestopnow.client.SketchClient.active(), MODE.stage(),
                MODE.session() == null ? "none" : MODE.session().tool());
        SketchRenderer.setEditing(null);
        resetHotkeyEdges();
        resetDragState();
    }

    // ------------------------------------------------------------------

    @Nullable
    private static ClientSubLevel find(final UUID bodyId) {
        final Level level = Minecraft.getInstance().level;
        if (level == null) {
            return null;
        }
        if (!(SubLevelContainer.getContainer(level) instanceof final ClientSubLevelContainer container)) {
            return null;
        }
        for (final ClientSubLevel sub : container.getAllSubLevels()) {
            if (sub.getUniqueId().equals(bodyId)) {
                return sub;
            }
        }
        return null;
    }

    private static Vector3d toLocalPoint(final Pose3dc pose, final Vec3 world) {
        return pose.transformPositionInverse(
                new Vector3d(world.x, world.y, world.z), new Vector3d());
    }

    /**
     * 世界方向 → 局部方向：{@code S⁻¹ · R⁻¹ · dir}。
     *
     * <p>⚠ 不要用 {@code transformNormalInverse}：那是给法线用的（含转置），
     * 只在 scale 各轴相等时和这里等价。
     */
    private static Vector3d toLocalDir(final Pose3dc pose, final Vec3 world) {
        // Quaterniondc 的 conjugate 需要传入目标对象（不是无参的）
        final org.joml.Quaterniond inverse = pose.orientation()
                .conjugate(new org.joml.Quaterniond());
        final Vector3d out = inverse.transform(new Vector3d(world.x, world.y, world.z),
                new Vector3d());
        final var scale = pose.scale();
        out.x /= scale.x();
        out.y /= scale.y();
        out.z /= scale.z();
        return out;
    }
}
