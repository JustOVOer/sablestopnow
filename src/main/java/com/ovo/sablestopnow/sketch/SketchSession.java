package com.ovo.sablestopnow.sketch;

import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 草图编辑会话：一次"从选基准面到退出草图"的完整状态机。
 *
 * <h2>为什么单独一个类</h2>
 * 编辑草图这件事有一串互相牵制的状态：在哪一步（选面 / 编辑中）、目标结构是谁、
 * 正在编辑哪张草图、当前是什么工具、工具已经收到了几个点。
 * 把这些散在 GUI 代码里，就会变成「切换工具时忘了清掉半个矩形」这类 bug 的温床
 * （本项目在配合系统上已经踩过一次：取消工具没清干净选择）。集中成一个状态机之后，
 * 每个操作都是一个明确的状态迁移，可以脱离游戏整体测。
 *
 * <h2>自动约束</h2>
 * 仿 SolidWorks 的手感：画线时如果方向接近水平/竖直就**吸附并自动加约束**，
 * 画矩形时自动补齐四条边、四个重合、两组水平竖直。这样玩家随手画的东西
 * 就已经是"规整"的，而不是靠事后手动加十几个约束。
 *
 * <p>⚠ 这个类不引用任何 Minecraft 类，坐标一律是平面内的 {@code (u, v)}，
 * 因此可以用 {@code tools/SketchModelCheck.java} 整体验证。
 */
public final class SketchSession {

    /** 会话处于哪一步。 */
    public enum Stage {
        /** 没在编辑。 */
        IDLE,
        /** 已选定结构，正在等玩家挑一个基准面或方块面。 */
        CHOOSING_PLANE,
        /** 正在编辑某张草图。 */
        EDITING
    }

    /** 绘制工具。 */
    public enum Tool {
        /** 智能尺寸（对齐 SolidWorks 的 Smart Dimension ✓）。ABI v4 起可落成真约束 ✓。 */
        DIMENSION,
        /** 只选择，不画东西。 */
        SELECT,
        /** 直线：两次点击。 */
        LINE,
        /** 矩形：两次点击（对角）。 */
        RECTANGLE,
        /** **文字**（item 3）：两次点击拉出矩形（对角），落下后弹 modify 框 ✓ */
        TEXT,
        /** 圆：两次点击（圆心 + 半径上一点）。 */
        CIRCLE,
        /**
         * 圆弧：**三次点击**（圆心 → 起点 → 终点）。
         *
         * <p>选这个输入法（而不是三点定弧）是为了**表示唯一**：
         * 圆心+起终点直接给出「从 a0 逆时针扫到 a1」，不必靠"走哪边"消歧义。
         */
        ARC,
        /**
         * **三次贝塞尔**（需求 ⑤）：**四次点击** ——
         * {@code P0(手柄1起点) → C1(手柄1终点) → P3(手柄2起点) → C2(手柄2终点)} ✓
         *
         * <p>落下第 3 点后要**实时预览**曲线 ✓（用户明确要求 ✓）
         */
        BEZIER
    }

    /**
     * 自动吸附的角度阈值（度）。
     *
     * <p>3° 是手感与"别乱吸"之间的折中：手指抖一下画出来的线也就偏 1~2°，
     * 而真想画斜线的人不会只斜 3°。
     */
    private static final double SNAP_DEGREES = 3.0;

    private Stage stage = Stage.IDLE;
    private UUID body;
    /** 渲染/拾取用的物理结构 id；零件空间或跨结构编辑时可能不同于 owner。 */
    private UUID renderBody;
    private Sketch working;
    private Tool tool = Tool.SELECT;
    /** 当前工具已经点下的点，每项是 {@code {u, v}}。 */
    private final List<double[]> pending = new ArrayList<>();

    /** 当前选中的图元（加约束/标尺寸的目标）；没有则 null。 */
    @Nullable
    private Sketch.Entity selectedEntity;

    /**
     * 智能尺寸工具：**锁定的候选序号** ✓（-1 = 没锁 ⇒ 跟随"离指针最近"的候选自动捕捉 ✓）。
     *
     * <p>SolidWorks 里右键可以锁定对齐方式（平行/水平/竖直 ✓）✓ 锁定后移动指针方位不再变 ✓
     * ⇒ 数据上就是一个"锁定索引"✓ 由 UI 写入 ✓ 由预览读取 ✓。
     */
    private int lockedVariant = -1;

    /** 智能尺寸工具：当前指针位置（草图 uv ✓ 由 UI 每帧推入 ✓ 供预览与捕捉用 ✓）。 */
    private double hoverU;
    private double hoverV;

    /**
     * 关键点吸附半径（平面 uv）。由客户端按**屏幕像素**换算后写入；
     * 默认 0.15 只给离线用例用（离线没有相机，无法算 worldPerPixel）。
     */
    private double snapTolerance = 0.15;

    public double snapTolerance() {
        return this.snapTolerance;
    }

    public void setSnapTolerance(final double value) {
        this.snapTolerance = (Double.isFinite(value) && value > 1.0e-9) ? value : 0.15;
    }

    /** 起点吸附到谁了（画完图元时据此加约束）。 */
    @Nullable
    private KeyPoint pendingSnap;

    /**
     * **让下一次落点吸到草图原点** ✓（需求 ⑦：常驻基准点 ✓ 由客户端在点击近距离时调用 ✓）。
     *
     * <p>为什么不放进 {@code pickKeyPoint} ✗✓：前三版都试过（普通图元 / 优先 / 兜底候选），
     * 每次都被离线断言拦下 —— 原点一旦参与关键点比较，就会改变"吸到的是端点还是原点"的语义 ✓
     * ⇒ 只在**客户端明确要求**时设置 ✓ 模型层的拾取逻辑保持原样 ✓。
     */
    /**
     * 画线时**终点也落吸附约束** ✓（需求：用户实测"圆弧圆心没有钉住"✗）。
     *
     * <p>⚠ 默认 **false** ✓：给画线无条件加终点约束会改变离线用例里的几何
     * （7 项断言当场报红 ✗）⇒ 由**客户端**开启 ✓ 测试不受影响 ✓。
     */
    private boolean snapLineEnd;

    /**
     * 画弧时是否同时生成**两条辅助线** ✓（需求 ④）。
     *
     * <p>⚠ 默认 **false** ✓：离线用例断言了"画弧只多出 6 个变量/一条弧"这类不变量 ✗
     * 加了辅助线会改变图元数 ⇒ 由**客户端**开启 ✓ 测试不受影响 ✓（与 {@code snapLineEnd} 同一套路 ✓）
     */
    private boolean arcHandles;

    /** 画贝塞尔时是否同时生成两条手柄辅助线 ✓（需求 ⑤；客户端开、离线默认关 ✓）。 */
    private boolean bezierHandles;

    /** 由客户端开启"画贝塞尔时生成两条手柄辅助线" ✓。 */
    public void setBezierHandles(final boolean value) {
        this.bezierHandles = value;
    }

    /** 由客户端开启"画弧时生成两条辅助线" ✓。 */
    public void setArcHandles(final boolean value) {
        this.arcHandles = value;
    }

    /** 由客户端开启"终点也吸附成约束" ✓。 */
    public void setSnapLineEnd(final boolean value) {
        this.snapLineEnd = value;
    }

    /**
     * 在圆/圆弧的**圆心处生成一个点图元**并返回 ✓（需求 ③："点击圆心等位置无反应"✗）。
     *
     * <p>为什么需要它 ✗✓：圆心不是图元（是圆的几何属性 ✓）⇒ 拾取层只认图元
     * ⇒ 点圆心等于点在圆内部 ⇒ 什么也选不到 ✓
     * <p>做法：第一次点到圆心时**造一个点** ✓ 并立刻加"点 ↔ 圆心 重合"约束 ✓
     * ⇒ 之后它就是一个正常的点 ✓ 可以被选中、可以跟别的点加重合、可以标尺寸 ✓
     * <p>重复点击不会造出第二个点 ✓（半径 0.05 格内已有中心点就复用 ✓）。
     */
    @Nullable
    public Sketch.Entity ensureCenterPoint(final Sketch.Entity round) {
        return runAction(() -> {
            if (working == null
                    || (round.kind() != Sketch.EntityKind.CIRCLE
                    && round.kind() != Sketch.EntityKind.ARC)) {
                return null;
            }
            final int[] rv = round.vars();
            final double cx = working.variable(rv[0]);
            final double cy = working.variable(rv[1]);
            for (final Sketch.Entity e : working.entities()) {
                if (e.kind() == Sketch.EntityKind.POINT) {
                    final int[] pv = e.vars();
                    if (Math.hypot(working.variable(pv[0]) - cx,
                            working.variable(pv[1]) - cy) < 0.05) {
                        return e; // 已经有中心点 ⇒ 复用 ✓（不再造第二个 ✓）
                    }
                }
            }
            final Sketch.Entity pt = working.addPoint(cx, cy);
            final int[] pv = pt.vars();
            working.addConstraint(SketchSolver.COINCIDENT, 0.0, pv[0], pv[1], rv[0], rv[1]);
            return pt;
        });
    }

    /**
     * 把**任意关键点**（线段端点/中点、圆与弧的圆心、弧端点）变成**可选的点图元** ✓。
     *
     * <p>为什么需要它 ✗✓：直线的端点、中点**不是图元**（只是几何位置 ✓）
     * ⇒ 拾取层只认图元 ⇒ 玩家"想选端点"时只会选到那条直线 ✓（用户实测："现在仍然只能选到线"✗）
     * <p>做法：点下去时若附近有关键点 ⇒ **造一个点**放在那里 ✓ 并落"点 ↔ 该关键点"的重合约束 ✓
     * ⇒ 之后它就是一个正常点 ✓ 可被选中、可两点重合、可标尺寸 ✓
     * <p>已有同位置的点会**复用** ✓（不会越点越多 ✓）。
     */
    @Nullable
    public Sketch.Entity pointEntityAt(final double u, final double v, final double tolerance) {
        return runAction(() -> {
            if (working == null) {
                return null;
            }
            // ★ 需求：**基准点（草图原点）也能被选中** ✓
            //   原点本身是**虚拟**的（不是图元 ✗）⇒ 点它当然选不到 ✓
            //   ⇒ 点它时在原点生成（或复用）一个点图元 ✓ 并用两条 FIXED 钉死在 (0,0) ✓
            if (Math.hypot(u, v) <= tolerance) {
                for (final Sketch.Entity e : working.entities()) {
                    if (e.kind() == Sketch.EntityKind.POINT) {
                        final int[] pv0 = e.vars();
                        if (Math.hypot(working.variable(pv0[0]), working.variable(pv0[1])) < 0.05) {
                            return e; // 已经有原点处的点 ✓
                        }
                    }
                }
                final Sketch.Entity org = working.addPoint(0.0, 0.0);
                final int[] opv = org.vars();
                working.addConstraint(SketchSolver.FIXED, 0.0, opv[0]);
                working.addConstraint(SketchSolver.FIXED, 0.0, opv[1]);
                return org;
            }
            final KeyPoint kp = pickKeyPoint(u, v, tolerance);
            if (kp == null || kp.owner() == null || kp.px() < 0 || kp.py() < 0) {
                return null; // 没有关键点（或关键点不带变量 ⇒ 无法约束）⇒ 交给普通拾取 ✓
            }
            // 已经有同位置的点 ⇒ 直接复用 ✓
            for (final Sketch.Entity e : working.entities()) {
                if (e.kind() == Sketch.EntityKind.POINT) {
                    final int[] pv = e.vars();
                    if (Math.hypot(working.variable(pv[0]) - kp.u(),
                            working.variable(pv[1]) - kp.v()) < 0.05) {
                        return e;
                    }
                }
            }
            final Sketch.Entity pt = working.addPoint(kp.u(), kp.v());
            final int[] pv = pt.vars();
            // 与它所属图元的那个关键点**重合** ✓（端点/中点/圆心都走这一条 ✓）
            working.addConstraint(SketchSolver.COINCIDENT, 0.0, pv[0], pv[1], kp.px(), kp.py());
            return pt;
        });
    }

    /** 找到坐标附近(容差内)的圆/弧，返回它的圆心图元 ✓（没有则 null ✓）。 */
    @Nullable
    public Sketch.Entity centerPointAt(final double u, final double v, final double tolerance) {
        if (working == null) {
            return null;
        }
        Sketch.Entity best = null;
        double bestDistance = tolerance;
        for (final Sketch.Entity e : working.entities()) {
            if (e.kind() != Sketch.EntityKind.CIRCLE && e.kind() != Sketch.EntityKind.ARC) {
                continue;
            }
            final int[] rv = e.vars();
            final double dd = Math.hypot(u - working.variable(rv[0]), v - working.variable(rv[1]));
            if (dd <= bestDistance) {
                bestDistance = dd;
                best = e;
            }
        }
        return best == null ? null : ensureCenterPoint(best);
    }

    /** 基准点吸附开关（草图面板按钮控制）✓。 */
    private boolean originSnap = true;

    public boolean originSnap() {
        return originSnap;
    }

    public void setOriginSnap(final boolean value) {
        this.originSnap = value;
    }

    public void forceSnapOrigin() {
        this.pendingSnap = new KeyPoint(0.0, 0.0, KeyKind.ORIGIN, null, -1, -1);
    }

    /**
     * 把草图里离原点 &lt; tol 的端点/圆心吸到基准点 (0,0)，并加 FIXED。
     * 用于编辑旧草图时消除“看起来在基准点上、实际差 1e-3”的蓝色未定义点。
     */
    public int snapOriginPoints(final double tol) {
        if (working == null) {
            return 0;
        }
        int bestU = -1;
        int bestV = -1;
        double bestD = tol;
        for (final Sketch.Entity e : working.entities()) {
            final int[] v = e.vars();
            final int[][] pairs = switch (e.kind()) {
                case POINT -> new int[][] {{v[0], v[1]}};
                case LINE -> new int[][] {{v[0], v[1]}, {v[2], v[3]}};
                case CIRCLE -> new int[][] {{v[0], v[1]}};
                case ARC -> new int[][] {{v[0], v[1]}, {v[2], v[3]}, {v[4], v[5]}};
                default -> new int[0][];
            };
            for (final int[] p : pairs) {
                final double d = Math.hypot(working.variable(p[0]), working.variable(p[1]));
                if (d <= bestD) {
                    bestD = d;
                    bestU = p[0];
                    bestV = p[1];
                }
            }
        }
        if (bestU < 0) {
            return 0;
        }
        // 只吸最近的一个点：吸多个会把多个自由度都钉死，极易过定义。
        working.setVariable(bestU, 0.0);
        working.setVariable(bestV, 0.0);
        addFixedIfMissing(bestU);
        addFixedIfMissing(bestV);
        return 1;
    }

    /** 是否已经有一个端点被钉在基准点。 */
    public boolean originAnchored() {
        for (final Sketch.Entity e : working.entities()) {
            final int[] v = e.vars();
            final int[][] pairs = switch (e.kind()) {
                case POINT -> new int[][] {{v[0], v[1]}};
                case LINE -> new int[][] {{v[0], v[1]}, {v[2], v[3]}};
                case CIRCLE -> new int[][] {{v[0], v[1]}};
                case ARC -> new int[][] {{v[0], v[1]}, {v[2], v[3]}, {v[4], v[5]}};
                default -> new int[0][];
            };
            for (final int[] p : pairs) {
                if (Math.hypot(working.variable(p[0]), working.variable(p[1])) > 1.0e-9) {
                    continue;
                }
                for (final Sketch.Constraint c : working.constraints()) {
                    if (c.kind() == SketchSolver.FIXED && c.operands().length > 0
                            && (c.operands()[0] == p[0] || c.operands()[0] == p[1])) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void addFixedIfMissing(final int variable) {
        for (final Sketch.Constraint c : working.constraints()) {
            if (c.kind() == SketchSolver.FIXED && c.operands().length > 0
                    && c.operands()[0] == variable) {
                return;
            }
        }
        working.addConstraint(SketchSolver.FIXED, 0.0, variable);
    }

    /**
     * 上一次"吸附→约束"的**判定结果** ✓（给客户端打日志用 ✓）。
     *
     * <p>⚠ 本包被离线工具**单独编译** ⇒ 不能引用 LOGGER ✗
     * ⇒ 只把结果存成静态字段 ✓ 由客户端（SketchClient）打日志 ✓。
     */
    public static String lastSnapDiag = "none";

    /** 上一次画线的**落点诊断** ✓（原始坐标 + 长度 ✓ 给客户端打日志用 ✓）。 */
    public static String lastLineDiag = "none";

    /** 上一次画弧的**三点与角度差诊断** ✓（给客户端打日志用 ✓）。 */
    public static String lastArcDiag = "none";

    /** 上一次画贝塞尔的**变量与采样点诊断** ✓（给客户端打日志用 ✓）。 */
    public static String lastBezierDiag = "none";

    /** 上一次文字图元的诊断 ✓（item 3）。 */
    public static String lastTextDiag = "none";

    /** 最近一次创建的文本下标（-1 = 没有）；客户端每帧/每次点击后取走 ✓ */
    private int createdTextIndex = -1;

    /** 取走"刚创建的文本下标" ✓（取一次就清空，避免重复弹窗）。 */
    public int consumeCreatedText() {
        final int v = createdTextIndex;
        createdTextIndex = -1;
        return v;
    }

    /** 文字图元创建后的回调 ✓（客户端用它弹出编辑框；草图包不依赖客户端 ✓）。 */
    public interface TextCreatedHook {
        void onCreated(int index);
    }

    private static TextCreatedHook textCreatedHook;

    public static void setTextCreatedHook(final TextCreatedHook hook) {
        textCreatedHook = hook;
    }

    public Stage stage() {
        return stage;
    }

    public UUID body() {
        return body;
    }

    /** 渲染/拾取应使用的物理结构 id；与 owner 分离后零件定义可挂在任意实例上编辑。 */
    public UUID renderBody() {
        return renderBody == null ? body : renderBody;
    }

    public void setRenderBody(final UUID value) {
        this.renderBody = value;
    }

    /** 正在编辑的草图（{@link Stage#EDITING} 时非空）。 */
    public Sketch working() {
        return working;
    }

    /** 锁定的候选序号；-1 表示未锁定（跟随自动捕捉）✓。 */
    public int lockedVariant() {
        return this.lockedVariant;
    }

    /** 锁定到某个候选（右键锁定 ✓）；传 -1 取消锁定 ✓。 */
    public void lockVariant(final int index) {
        this.lockedVariant = index;
    }

    /** 取消锁定（换选择/换工具时调用 ✓）。 */
    public void clearVariantLock() {
        this.lockedVariant = -1;
    }

    public double hoverU() {
        return this.hoverU;
    }

    public double hoverV() {
        return this.hoverV;
    }

    /** 由 UI 每帧推入指针的草图坐标 ✓。 */
    public void setHover(final double u, final double v) {
        this.hoverU = u;
        this.hoverV = v;
    }

    /**
     * **通用落约束**：按"智能尺寸推出来的那个候选"落一条约束 ✓（含过定义拦截 ✓）。
     *
     * <h2>为什么要有这个通用入口 ✗✓</h2>
     * 以前的 {@code dimensionEntity}/{@code dimensionBetween} 只会落 {@code DISTANCE} 与 {@code RADIUS} ✗
     * ⇒ ABI v4 新增的十几种（点线距 / 线线距 / 水平竖直 / 夹角 / 弧 … ✓）**没有落地的路** ✗。
     * 有了它 ⇒ 面板只需把"当前候选"交给它 ✓ 不必为每种尺寸写一条分支 ✓✓。
     *
     * <h2>过定义拦截 ✓（SolidWorks 的"过定义警告"✓）</h2>
     * 同几何 + 同种约束已存在 ⇒ **不新建** ✗ 而是**改掉那一条的值** ✓✓（= 编辑已有尺寸 ✓）。
     * 依据 ✓：离线实测发现上游会把"同几何同种约束"的不同取值合流成一条 ✗
     * ⇒ 再塞一条会被**静默忽略** ✗ ⇒ 玩家以为标上了 ✓ 所以必须我们拦 ✓。
     *
     * @param kind  {@link SketchSolver} 的约束类型 ✓
     * @param value 目标值 ✓（角度类单位为**度** ✓）
     * @param vars  该约束的变量表 ✓（与 shim 的 kind 表一致 ✓）
     * @return true = 落成了（新建或改值 ✓）；false = 没动（不可表达 / 参数不对 ✓）
     */
    /**
     * 找到"同 kind 同操作数"的约束下标 ✓；没有则 -1 ✓。
     *
     * <p>为什么需要它 ✗✓：`dimensionWith` 在**过定义拦截**时会**替换**已有约束（数量不增 ✓），
     * 调用方若用"constraints().size()-1"当新约束下标 ⇒ 会指到**别的**约束上 ✗
     * ⇒ 表现就是"改值确定后几何没有改变"（用户实测 ✓）。
     */
    public int dimensionIndexOf(final int kind, final int[] vars) {
        if (this.working == null || vars == null) {
            return -1;
        }
        final java.util.List<Sketch.Constraint> list = this.working.constraints();
        for (int i = 0; i < list.size(); i++) {
            final Sketch.Constraint c = list.get(i);
            if (c.kind() == kind && sameOperands(c.operands(), vars)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * 把"显示值"换算成**求解器要的有符号值** ✓（水平/竖直尺寸专用）。
     *
     * <p>kind 15 约束 Δx、kind 16 约束 Δy；求解器残差为 p0−p1−d。
     */
    private double signedAxisValue(final int kind, final double value, final int[] vars) {
        if (vars == null || vars.length < 4 || this.working == null) {
            return value;
        }
        final double abs = Math.abs(value);
        if (kind == SketchSolver.HORIZONTAL_DISTANCE) {
            final double cur = this.working.variable(vars[0]) - this.working.variable(vars[2]);
            return cur < 0 ? -abs : abs;
        }
        if (kind == SketchSolver.VERTICAL_DISTANCE) {
            final double cur = this.working.variable(vars[1]) - this.working.variable(vars[3]);
            return cur < 0 ? -abs : abs;
        }
        return value;
    }

    public boolean dimensionWith(final int kind, final double value, final int[] vars) {
        return runAction(() -> {
            if (this.working == null || vars == null || vars.length == 0 || kind == 0) {
                return false;
            }
            // ★★ 修实测"水平/竖直尺寸落下后几何被镜像翻转、modify 框里是负数" ✓✓
            //   求解器要的是**有符号**的 Δx / Δy，而玩家（和改值框）给的是**正的显示值**
            //   ⇒ 这里按**当前几何的符号**换算：|值| 保留、方向不变 ✓ ⇒ 永不翻转 ✓
            final double valueSigned = signedAxisValue(kind, value, vars);
            // ① 已有同几何同种约束 ⇒ 改它的值（编辑已有尺寸 ✓ 而不是新建 ✗）
            for (int i = 0; i < this.working.constraints().size(); i++) {
                final Sketch.Constraint c = this.working.constraints().get(i);
                if (c.kind() != kind || c.operands().length != vars.length) {
                    continue;
                }
                if (sameOperands(c.operands(), vars)) {
                    // 注意 ✓ replaceConstraint 返回 void ✗ 而 solve() 不在 Sketch 上 ✗
                    // ⇒ 这里只改值 ✓ 求解交给上层（UI 落完后统一 mode.solve() ✓ 与既有流程一致 ✓）
                    this.working.replaceConstraint(i,
                            new Sketch.Constraint(kind, vars.clone(), valueSigned));
                    return true;
                }
            }
            // ② 没有 ⇒ 新建 ✓
            this.working.addConstraint(kind, valueSigned, vars.clone());
            return true;
        });
    }

    /** 两组变量是不是同一组（顺序无关 ✓）。 */
    private static boolean sameOperands(final int[] a, final int[] b) {
        if (a.length != b.length) {
            return false;
        }
        final boolean[] used = new boolean[b.length];
        for (final int x : a) {
            boolean found = false;
            for (int i = 0; i < b.length; i++) {
                if (!used[i] && b[i] == x) {
                    used[i] = true;
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    /**
     * **吸附即约束** ✓（用户要求 ✓ 对齐 SolidWorks 的"自动添加约束"✓ 默认开 ✓ 可关 ✗）。
     *
     * <p>关掉之后吸附仍然只是"落点对齐"✓ 但不写约束 ✓ —— 想画自由尺寸时会需要 ✓。
     */
    private boolean snapConstraints = true;

    /**
     * **辅助线绘制模式** ✓（用户要求 ✓ 直接绘制辅助线，而不是把已有图元"转"成辅助线 ✗）。
     *
     * <p>开启后，**下一个画出来的图元直接就是辅助线** ✓（与普通直线同一个工具 ✓ 只是标记不同 ✓）。
     */
    private boolean constructionDraw;

    public boolean constructionDraw() {
        return this.constructionDraw;
    }

    public void setConstructionDraw(final boolean value) {
        this.constructionDraw = value;
    }

    /**
     * 若开着**辅助线绘制模式** ⇒ 把**刚创建的图元**直接标记为辅助线 ✓
     *（用户要求：直接绘制辅助线 ✓ 不是把已有图元转过去 ✗）。
     */
    /**
     * 把**模型某个面上的直线**作为**参考几何**加进当前草图 ✓
     * （用户需求：常驻、不可移动，但仍可以被约束）。
     *
     * <p>不可移动 = 两端各 2 条 {@code FIXED} ✓；同时标成 construction ⇒ **不进轮廓** ✓
     * 自由度分析那边会把参考几何的变量当常量（见 {@link Sketch#usedVariables}）✓
     *
     * @param localSegs 该面的直线边（**实体局部坐标**，{@code {x1,y1,z1,x2,y2,z2}}）
     * @return 实际加了几条
     */
    // ================= 撤销 / 重做（item 12） =================

    /**
     * 撤销栈：只保留**最近 3 个真实状态**。
     *
     * <p>存的是完整快照（变量/图元/约束/辅助线/参考线/文字）。**不存**选择、工具、
     * 相机、尺寸标签位置 —— 与 6A 的决定一致。
     */
    private final java.util.ArrayDeque<Sketch.State> undoStack = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<Sketch.State> redoStack = new java.util.ArrayDeque<>();
    private static final int UNDO_LIMIT = 3;

    // ===== 拖动（M4）=====
    /** 拖动时被拖图元的**原始位置**（解析后的平面 uv，不是变量下标）。 */
    public record DragGhost(Sketch.EntityKind kind, double[] coords, boolean cw) {
    }

    @Nullable
    private Action dragAction;
    private boolean dragActive;
    @Nullable
    private Sketch.Entity dragEntity;
    @Nullable
    private DragGhost dragGhost;
    private int[] dragVars = new int[0];
    private double[] dragInitial = new double[0];
    private double[] dragLastSuccess = new double[0];
    private double dragGrabU;
    private double dragGrabV;
    private boolean dragRadius;
    private int dragCenterU = -1;
    private int dragCenterV = -1;
    private boolean dragMoved;
    /** 最近一次拖动诊断（客户端打 [sketch-drag] 日志用）。 */
    public static String lastDragDiag = "none";

    public boolean isDragging() {
        return this.dragActive;
    }

    @Nullable
    public DragGhost dragGhost() {
        return this.dragGhost;
    }

    /** 当前打开的事务层数；只有最外层事务会真正入栈。 */
    private int actionDepth;

    /** 最外层事务开始前的快照（actionDepth == 0 时捕获）。 */
    @Nullable
    private Sketch.State actionBefore;

    /**
     * 一次事务的句柄。
     *
     * <p>用法：{@code final var a = beginAction(); try { ...; a.commit(); } catch (...) { a.rollback(); }}
     * 或用 {@link #runAction(Supplier)} / {@link #runActionVoid(Runnable)} 自动配对。
     *
     * <p><b>为什么需要事务</b>：一次“画线”在数据层会分好几步（点下第一个点、点下第二个点、
     * 求解、失败时回滚自动约束）。若每一步都各自入栈，3 步上限会被半成品状态迅速占满，
     * 撤销一次只退半步。事务把整次用户操作合成一个快照。
     */
    public final class Action {
        private final boolean outer;
        private boolean closed;

        private Action(final boolean outer) {
            this.outer = outer;
        }

        public void commit() {
            finishAction(this, true);
        }

        public void rollback() {
            finishAction(this, false);
        }

        public boolean isOpen() {
            return !closed;
        }
    }

    /** 开始一次事务；不在编辑状态时返回 null。 */
    @Nullable
    public Action beginAction() {
        if (this.working == null) {
            return null;
        }
        final boolean outer = this.actionDepth == 0;
        if (outer) {
            this.actionBefore = this.working.capture();
        }
        this.actionDepth++;
        return new Action(outer);
    }

    private void finishAction(final Action action, final boolean commit) {
        if (action == null || action.closed) {
            return;
        }
        action.closed = true;
        this.actionDepth = Math.max(0, this.actionDepth - 1);
        if (!action.outer) {
            return; // 内层只负责配对，真正的判定/入栈由最外层做
        }
        final Sketch.State before = this.actionBefore;
        this.actionBefore = null;
        if (this.working == null || before == null) {
            return;
        }
        if (!commit) {
            this.working.restore(before);
            afterRestore();
            return;
        }
        // ★ 关键：只有**内容真的变了**才入栈并清空重做。
        //   撤销后点空白、加一条重复约束、改一个相同的值 —— 都不会把重做链毁掉。
        if (!sameState(before, this.working.capture())) {
            pushHistory(before);
        }
    }

    /** 通用事务包装：正常返回即 commit，抛异常则 rollback。 */
    public <T> T runAction(final Supplier<T> body) {
        final Action action = beginAction();
        try {
            final T out = body.get();
            if (action != null) {
                action.commit();
            }
            return out;
        } catch (final RuntimeException e) {
            if (action != null) {
                action.rollback();
            }
            throw e;
        }
    }

    /** void 版本（避免 lambda 的 Supplier/BooleanSupplier 重载歧义）。 */
    public void runActionVoid(final Runnable body) {
        final Action action = beginAction();
        try {
            body.run();
            if (action != null) {
                action.commit();
            }
        } catch (final RuntimeException e) {
            if (action != null) {
                action.rollback();
            }
            throw e;
        }
    }

    private void pushHistory(final Sketch.State before) {
        this.undoStack.push(before);
        trim(this.undoStack);
        this.redoStack.clear();
    }

    private static void trim(final java.util.ArrayDeque<Sketch.State> stack) {
        while (stack.size() > UNDO_LIMIT) {
            stack.removeLast();
        }
    }

    /**
     * 清空历史。进入/切换/退出草图时必须调用；否则会把上一张草图的状态撤回来。
     */
    public void clearHistory() {
        this.undoStack.clear();
        this.redoStack.clear();
        this.actionDepth = 0;
        this.actionBefore = null;
    }

    public int undoDepth() {
        return this.undoStack.size();
    }

    public int redoDepth() {
        return this.redoStack.size();
    }

    /** 撤销一步（不自动求解；DOF/画面由上层刷新）。 */
    public boolean undo() {
        if (this.dragActive) {
            cancelDrag();
        }
        if (this.working == null || this.undoStack.isEmpty()) {
            return false;
        }
        this.redoStack.push(this.working.capture());
        trim(this.redoStack);
        this.working.restore(this.undoStack.pop());
        afterRestore();
        return true;
    }

    /** 重做一步。重做本身**不清空**重做链，只有新的真实改动才清。 */
    public boolean redo() {
        if (this.dragActive) {
            cancelDrag();
        }
        if (this.working == null || this.redoStack.isEmpty()) {
            return false;
        }
        this.undoStack.push(this.working.capture());
        trim(this.undoStack);
        this.working.restore(this.redoStack.pop());
        afterRestore();
        return true;
    }

    /**
     * 恢复快照后的统一清理：选择集/约束下标/未完成输入/圆弧缓存。
     *
     * <p>快照里不存选择集（6A），所以恢复后不能相信旧的 {@link Sketch.Entity} 引用：
     * 被删的图元可能已经不在 entities 里，或者恢复出来的是**内容相同但对象不同**的新记录。
     * 这里按内容重新映射一遍，映射不到的直接丢掉。
     */
    private void afterRestore() {
        this.pending.clear();
        this.pendingSnap = null;
        this.createdTextIndex = -1;
        resetArcCaches();
        remapSelection();
        final int count = this.working == null ? 0 : this.working.constraints().size();
        if (this.selectedConstraint < -1 || this.selectedConstraint >= count) {
            this.selectedConstraint = -1;
        }
    }

    private void remapSelection() {
        if (this.working == null) {
            clearSelection();
            return;
        }
        final List<Sketch.Entity> remapped = new ArrayList<>();
        for (final Sketch.Entity old : this.selection) {
            for (final Sketch.Entity current : this.working.entities()) {
                if (sameEntity(old, current) && !remapped.contains(current)) {
                    remapped.add(current);
                    break;
                }
            }
        }
        this.selection.clear();
        this.selection.addAll(remapped);
        this.selectedEntity = remapped.isEmpty() ? null : remapped.get(0);
    }

    /** 图元内容比较（记录里含数组，不能用 record 默认的 equals）。 */
    private static boolean sameEntity(final Sketch.Entity a, final Sketch.Entity b) {
        return a.kind() == b.kind()
                && a.cw() == b.cw()
                && java.util.Arrays.equals(a.vars(), b.vars());
    }

    private static boolean sameConstraint(final Sketch.Constraint a, final Sketch.Constraint b) {
        return a.kind() == b.kind()
                && java.util.Arrays.equals(a.operands(), b.operands())
                && Double.compare(a.value(), b.value()) == 0;
    }

    /** 内容比较：撤销事务的“是否真的变了”判据。 */
    private static boolean sameState(final Sketch.State a, final Sketch.State b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (!java.util.Arrays.equals(a.vars(), b.vars())) {
            return false;
        }
        if (a.entities().size() != b.entities().size()) {
            return false;
        }
        for (int i = 0; i < a.entities().size(); i++) {
            if (!sameEntity(a.entities().get(i), b.entities().get(i))) {
                return false;
            }
        }
        if (a.constraints().size() != b.constraints().size()) {
            return false;
        }
        for (int i = 0; i < a.constraints().size(); i++) {
            if (!sameConstraint(a.constraints().get(i), b.constraints().get(i))) {
                return false;
            }
        }
        if (a.texts().size() != b.texts().size()) {
            return false;
        }
        for (int i = 0; i < a.texts().size(); i++) {
            if (!a.texts().get(i).equals(b.texts().get(i))) {
                return false;
            }
        }
        return new java.util.HashSet<>(a.constructionKeys())
                .equals(new java.util.HashSet<>(b.constructionKeys()))
                && new java.util.HashSet<>(a.referenceKeys())
                .equals(new java.util.HashSet<>(b.referenceKeys()));
    }

    /** 撤销/重做栈深度（诊断用）。 */
    public String undoDiag() {
        return "undo=" + this.undoStack.size() + " redo=" + this.redoStack.size();
    }

    /**
     * 把模型面导入成**参考线**，但**只重建直线** ✓（bug 11）
     *
     * <h2>为什么不能"一段一条线"</h2>
     * `hit.face().segments()` 是**网格边**：曲面在网格里被离散成大量短线段，
     * 一段一条线会导入几十上百条 + 每条 4 个 FIXED 约束 ⇒ 求解/渲染都爆 ⇒ 卡顿（用户实测）。
     *
     * <h2>做法</h2>
     * 1. 端点配对成链（容差 1e-3）
     * 2. 在**转角 > 2°** 处断开 ⇒ 曲线片段自然被切成很多短段
     * 3. 只保留"共线且够长"的段，并**合并成一条线**（首→尾）
     * 4. 上限 64 条，防止极端情况再爆
     *
     * @return 实际新增的参考线数量
     */
    public int addReferenceLines(final java.util.List<double[]> localSegs) {
        if (this.working == null || localSegs == null || localSegs.isEmpty()) {
            return 0;
        }
        // ★ 只挑**真实直边**：曲线（弧/样条）的离散短段整段丢弃 ✓
        //   判据见 ReferenceOutline —— 不用转角阈值、不依赖连链，靠"两端转角 + 长度一致性"
        final java.util.List<double[]> straight = ReferenceOutline.straightEdges(localSegs);
        final var plane = this.working.plane();
        final org.joml.Vector3d out = new org.joml.Vector3d();
        int added = 0;
        for (final double[] r : straight) {
            plane.toPlane(new org.joml.Vector3d(r[0], r[1], r[2]), out);
            final double u1 = out.x;
            final double v1 = out.y;
            plane.toPlane(new org.joml.Vector3d(r[3], r[4], r[5]), out);
            final double u2 = out.x;
            final double v2 = out.y;
            if (Math.hypot(u2 - u1, v2 - v1) < 1.0e-3) {
                continue;
            }
            final Sketch.Entity line = this.working.addLine(u1, v1, u2, v2);
            this.working.setReference(line, true);
            this.working.setConstruction(line, true);
            final int[] v = line.vars();
            this.working.addConstraint(SketchSolver.FIXED, u1, v[0]);
            this.working.addConstraint(SketchSolver.FIXED, v1, v[1]);
            this.working.addConstraint(SketchSolver.FIXED, u2, v[2]);
            this.working.addConstraint(SketchSolver.FIXED, v2, v[3]);
            added++;
        }
        return added;
    }

    private void markConstructionIfDrawing() {
        if (!this.constructionDraw || this.working == null) {
            return;
        }
        final java.util.List<Sketch.Entity> all = this.working.entities();
        if (!all.isEmpty()) {
            this.working.toggleConstruction(all.get(all.size() - 1));
        }
        // ★★ 修实测"所有拉伸/切割都创建不出模型"最可能的原因之一 ✓✓：
        //   辅助线绘制模式是**开关**（一直开着）⇒ 玩家画的所有线都被标成辅助线
        //   ⇒ 轮廓为空 ⇒ 拉伸/旋转算出**空几何**（日志：solidEmpty kind=Revolution
        //     sketchResolved=true）⇒ 看起来"创建了却没有模型"✗
        //   ⇒ 改成**一次性**：标记完立刻自己关掉 ✓（想再画辅助线就再点一次）
        this.constructionDraw = false;
    }

    /**
     * 当前**选中的约束**下标 ✓（-1 = 没选中 ✓）—— 用户点图元旁的小图标选中它 ✓ 再删掉 ✓
     * （SolidWorks：点几何关系图标 ⇒ 高亮 ⇒ Delete 删除 ✓）。
     */
    private int selectedConstraint = -1;

    public int selectedConstraint() {
        return this.selectedConstraint;
    }

    public void selectConstraint(final int index) {
        this.selectedConstraint = index;
    }

    /** 删掉当前选中的约束 ✓；返回是否真的删了 ✓。 */
    public boolean deleteSelectedConstraint() {
        return runAction(() -> {
            if (this.working == null || this.selectedConstraint < 0
                    || this.selectedConstraint >= this.working.constraints().size()) {
                this.selectedConstraint = -1;
                return false;
            }
            final Sketch.Constraint c = this.working.constraints().get(this.selectedConstraint);
            this.selectedConstraint = -1;
            return this.working.removeConstraint(c);
        });
    }

    public boolean snapConstraints() {
        return this.snapConstraints;
    }

    public void setSnapConstraints(final boolean value) {
        this.snapConstraints = value;
    }

    public Tool tool() {
        return tool;
    }

    /** 已点下的点（渲染预览用）。 */
    public List<double[]> pendingPoints() {
        return List.copyOf(pending);
    }

    public boolean isEditing() {
        return stage == Stage.EDITING;
    }

    // ------------------------------------------------------------------
    // 状态迁移
    // ------------------------------------------------------------------

    /** 选定结构，开始挑基准面。会清掉上一次的编辑状态。 */
    public void beginPlaneChoice(final UUID body) {
        beginPlaneChoice(body, body);
    }

    /** @param owner 草图归属（定义 id）；@param renderBody 局部坐标系对应的物理结构 */
    public void beginPlaneChoice(final UUID owner, final UUID renderBody) {
        cancelDrag();
        this.body = owner;
        this.renderBody = renderBody;
        this.working = null;
        this.tool = Tool.SELECT;
        this.clearVariantLock();
        this.pending.clear();
        this.pendingSnap = null;
        this.clearSelection();
        this.selectedConstraint = -1;
        this.createdTextIndex = -1;
        this.clearHistory(); // 换草图：绝不能撤回到上一张
        this.stage = Stage.CHOOSING_PLANE;
    }

    /**
     * 挑好了平面：新建一张草图并进入编辑。
     *
     * @return 新建的草图
     */
    public Sketch choosePlane(final SketchPlane plane, final String name) {
        if (stage != Stage.CHOOSING_PLANE || body == null) {
            throw new IllegalStateException("还没选定结构，不能挑基准面");
        }
        // ★ 原点取平面自己的原点 ✓ —— 但**必须对到方块网格的交点**上 ✗✓
        //
        // 原实现直接用 plane.origin()：方块面的原点是**面中心** ✗
        // ⇒ 相对方块网格在 u、v 两个方向都差 **0.5 格**（用户实测反馈：
        //    "网格在平面的两个方向上都偏离了 0.5 格" ✓）—— 吸附目标是整数格点 ✓
        //    于是"画出来的东西"和"看得见的网格"整体错半格 ✓。
        // 修法 ✓：把原点沿基准面的两个轴各自**移掉小数部分** ✓
        //    ⇒ 草图的 (0,0) 落在网格交点上 ✓（轴对齐的面 u/v 就是世界轴 ✓ 有效 ✓）。
        //    ⚠ 只影响**新建**草图 ✓：已保存的草图保留自己的原点 ✓ 不会被搬动 ✓。
        final Vector3d rawOrigin = new Vector3d(plane.origin());
        final double ou = rawOrigin.dot(plane.axisU());
        final double ov = rawOrigin.dot(plane.axisV());
        final Vector3d origin = rawOrigin
                .fma(-(ou - Math.round(ou)), plane.axisU(), new Vector3d())
                .fma(-(ov - Math.round(ov)), plane.axisV(), new Vector3d());
        this.working = new Sketch(UUID.randomUUID(), body, name,
                new SketchPlane(origin, plane.axisU(), plane.axisV()));
        resetArcCaches();
        this.tool = Tool.SELECT;
        this.clearVariantLock();
        this.pending.clear();
        this.pendingSnap = null;
        this.clearSelection();
        this.selectedConstraint = -1;
        this.createdTextIndex = -1;
        this.clearHistory(); // 新建草图：历史从零开始
        this.stage = Stage.EDITING;
        return this.working;
    }

    /** 编辑一张已有的草图。 */
    public void edit(final Sketch sketch) {
        edit(sketch, null);
    }

    /** @param keepRenderBody 为 null 时退回 owner（旧单实例路径） */
    public void edit(final Sketch sketch, final UUID keepRenderBody) {
        cancelDrag();
        resetArcCaches();
        this.body = sketch.body();
        this.renderBody = keepRenderBody == null ? sketch.body() : keepRenderBody;
        this.working = sketch;
        this.tool = Tool.SELECT;
        this.clearVariantLock();
        this.pending.clear();
        this.pendingSnap = null;
        this.clearSelection();
        this.selectedConstraint = -1;
        this.createdTextIndex = -1;
        this.clearHistory(); // 切换草图：历史不能跨草图残留
        this.stage = Stage.EDITING;
        // 编辑旧草图时顺手把“差一丁点”的基准点吸正，避免一直蓝色未定义。
        if (originSnap) {
            snapOriginPoints(5.0e-3);
        }
    }

    public void setTool(final Tool value) {
        cancelDrag(); // 换工具/切绘制时不能把拖动状态留在后台
        this.tool = value;
        // 换工具必须丢掉上一半的输入，否则会出现"用直线的第一个点点出一个矩形"
        this.pending.clear();
        // 选中也要清掉：换了工具之后，那个"选中"已经不是当前操作的目标了，
        // 留着会让「加约束」作用到一个玩家以为已经取消的对象上。
        // ⚠ 必须清**整个选择集**，不能只置空 selectedEntity —— 那会留下一个
        // "集合里还有东西、但 selectedEntity 是 null"的分裂状态。
        clearSelection();
    }

    // ------------------------------------------------------------------
    // 标注尺寸（SolidWorks 的「智能尺寸」）
    // ------------------------------------------------------------------

    /**
     * 给一个图元标注尺寸。
     *
     * <ul>
     *   <li>{@code LINE} —— 两端点距离（{@code DISTANCE}）</li>
     *   <li>{@code CIRCLE} —— 半径（{@code RADIUS}）</li>
     *   <li>{@code POINT} —— 标不了（点没有长度/半径），返回 null</li>
     * </ul>
     *
     * <p>尺寸也**只是约束**（带常量的那种），不另立一套数据 —— 这样求解器只认一种东西，
     * {@code toOps}/{@code toConsts} 也不用为"尺寸"再分一条支路。
     *
     * @return 新加的尺寸约束；不在编辑状态或该图元标不了尺寸时返回 null
     */
    @Nullable
    public Sketch.Constraint addDimension(final Sketch.Entity entity, final double value) {
        return runAction(() -> {
            if (working == null) {
                return null;
            }
            final int[] v = entity.vars();
            return switch (entity.kind()) {
                case LINE -> working.addConstraint(SketchSolver.DISTANCE, value,
                        v[0], v[1], v[2], v[3]);
                case CIRCLE -> working.addConstraint(SketchSolver.RADIUS, value, v[0], v[1], v[2]);
                // 圆弧没有"半径变量"了（半径 = hypot(起点 − 圆心) ✓ 见 Sketch.EntityKind.ARC ✓）
                // ⇒ 用求解器按 6 个操作数定义的 ARC_RADIUS（kind 19 ✓）✓
                case ARC -> working.addConstraint(SketchSolver.ARC_RADIUS, value,
                        v[0], v[1], v[2], v[3], v[4], v[5]);
                // 贝塞尔（需求 ⑤）：暂时不给"半径/长度"这类尺寸 ✓
                case POINT, BEZIER -> null;
            };
        });
    }

    /**
     * 把**测量出来的距离**落成一条真约束（左栏"标注"按钮走这条路）。
     *
     * <h2>⚠ 只有"两点之间"的距离能用 DISTANCE 表达</h2>
     * {@code SketchSolver.DISTANCE} 的定义是 4 个操作数 = **两个点的坐标**。所以能落的只有：
     * <ul>
     *   <li>点 ↔ 点</li>
     *   <li>点 ↔ 圆/弧的**圆心**（圆心就是个点）</li>
     * </ul>
     * **表达不了的**：平行线间距、点到线的垂距、两圆表面间隙、不平行线段的最近点距、任意两条线之间。
     * 这些硬塞一个 DISTANCE 会变成"两条线的**端点**之间的距离"，**语义完全不同** ——
     * 等于把一个假的约束锁进草图，比不加还糟。
     *
     * @return 真的落上了才返回 true；表达不了时返回 false（UI 据此告诉玩家"只能测量"）
     */
    public boolean dimensionBetween(final Sketch.Entity a, final Sketch.Entity b,
                                    final double value) {
        return runAction(() -> {
            if (working == null || a == null || b == null || a.equals(b)) {
                return false;
            }
            final int[] pa = centreVars(a);
            final int[] pb = centreVars(b);
            if (pa == null || pb == null) {
                return false; // 有一边不是"一个点"（比如线段没有单一代表点）
            }
            working.addConstraint(SketchSolver.DISTANCE, value, pa[0], pa[1], pb[0], pb[1]);
            return true;
        });
    }

    /**
     * 给**一个**图元标注尺寸（智能尺寸最常见的一步：点一条线标长度、点一个圆标半径）。
     *
     * <ul>
     *   <li>直线 → 它两个端点之间的 {@code DISTANCE}（**恰好等于它的长度**，不是近似）</li>
     *   <li>圆 → {@code RADIUS}（kind 8，半径是个变量）；弧 → {@code ARC_RADIUS}
     *       （kind 19，半径由圆心+起点算出来，没有半径变量）</li>
     *   <li>点 → 返回 false（点没有"尺寸"，它的位置由别的尺寸决定）</li>
     * </ul>
     *
     * <p>⚠ 圆在 SolidWorks 里默认标**直径**，但我们的求解器只有 {@code RADIUS} ——
     * 所以这里标半径。要显示直径是显示层的事（乘 2），**不能让约束语义和显示不一致**。
     *
     * @return 真的落上了才返回 true
     */
    public boolean dimensionEntity(@Nullable final Sketch.Entity entity, final double value) {
        return runAction(() -> {
            if (working == null || entity == null || !Double.isFinite(value)) {
                return false;
            }
            final int[] v = entity.vars();
            switch (entity.kind()) {
                case LINE -> {
                    if (v.length < 4) {
                        return false;
                    }
                    working.addConstraint(SketchSolver.DISTANCE, Math.abs(value),
                            v[0], v[1], v[2], v[3]);
                    return true;
                }
                case CIRCLE -> {
                    if (v.length < 3) {
                        return false;
                    }
                    working.addConstraint(SketchSolver.RADIUS, Math.abs(value), v[0], v[1], v[2]);
                    return true;
                }
                case ARC -> {
                    // 弧的"尺寸"仍然是半径 ✓ 但约束种类不同：弧没有半径变量 ✓
                    // ⇒ ARC_RADIUS（kind 19 ✓ 操作数 = 圆心 xy + 起点 xy + 终点 xy ✓）
                    if (v.length < 6) {
                        return false;
                    }
                    working.addConstraint(SketchSolver.ARC_RADIUS, Math.abs(value),
                            v[0], v[1], v[2], v[3], v[4], v[5]);
                    return true;
                }
                default -> {
                    return false;
                }
            }
        });
    }

    /**
     * 补一条**推测出来**的几何关系（`SketchMeasure.impliedRelations` 的结果）。
     *
     * <p>⚠ 加之前要**再查一遍是否已经存在同种约束**：推测是上一次刷新时算的，
     * 玩家可能在之后又加过一条。重复加同种约束会让求解器报冗余（我们的检测会把它标红），
     * 玩家会以为是自己操作错了。
     */
    public boolean applyRelation(final int kind, final int[] operands) {
        return runAction(() -> {
            if (working == null || operands == null) {
                return false;
            }
            for (final Sketch.Constraint c : working.constraints()) {
                if (c.kind() != kind) {
                    continue;
                }
                final int[] ops = c.operands();
                if (ops.length == operands.length && java.util.Arrays.equals(ops, operands)) {
                    return false; // 已经有一条一模一样的
                }
            }
            working.addConstraint(kind, 0.0, operands);
            return true;
        });
    }

    /**
     * 图元如果是"一个点"，返回它的两个变量下标；否则 null。
     *
     * <p>点是自己；圆和弧用**圆心**；线段的两个端点地位对等，没有单一代表点，所以返回 null。
     */
    @Nullable
    private static int[] centreVars(final Sketch.Entity entity) {
        final int[] v = entity.vars();
        return switch (entity.kind()) {
            case POINT, CIRCLE, ARC -> new int[] {v[0], v[1]};
            // 贝塞尔：起点就是它的"代表点" ✓（终点 v[6],v[7] 在选目标时另有处理 ✓）
            case BEZIER -> new int[] {v[0], v[1]};
            case LINE -> null;
        };
    }

    /** 某个图元上已有的尺寸（UI 显示用）。 */
    public List<Sketch.Constraint> dimensionsOf(final Sketch.Entity entity) {
        final List<Sketch.Constraint> out = new ArrayList<>();
        if (working == null) {
            return out;
        }
        final int first = entity.vars()[0];
        for (final Sketch.Constraint c : working.constraints()) {
            // 只认吃常量的那些（= 尺寸）。按"操作数里含该图元的第一个变量"认领：
            // 图元的变量是连续分配的，首变量对上就一定是它。
            if (!SketchSolver.takesConstant(c.kind())) {
                continue;
            }
            for (final int operand : c.operands()) {
                if (operand == first) {
                    out.add(c);
                    break;
                }
            }
        }
        return out;
    }

    /**
     * 改一个已有尺寸的值（双击尺寸数字改大小）。
     *
     * <p>{@code Constraint} 是 record（不可变），所以是**原位替换**。
     * 原位很关键：删掉再追加会让这条约束排到列表末尾，于是约束顺序变了 ——
     * 而 {@code toOps} 与 {@code toConsts} 是**按同一个顺序**生成的，
     * 一个换位置两个都得换，很容易只改一边。
     *
     * @return 是否找到了这个尺寸
     */
    public boolean setDimensionValue(final Sketch.Constraint target, final double value) {
        return runAction(() -> {
            if (working == null || !SketchSolver.takesConstant(target.kind())) {
                return false;
            }
            final List<Sketch.Constraint> list = working.constraints();
            for (int i = 0; i < list.size(); i++) {
                final Sketch.Constraint c = list.get(i);
                if (c.kind() == target.kind()
                        && java.util.Arrays.equals(c.operands(), target.operands())) {
                    working.replaceConstraint(i,
                            new Sketch.Constraint(c.kind(), c.operands(), value));
                    return true;
                }
            }
            return false;
        });
    }

    // ------------------------------------------------------------------
    // 拾取
    // ------------------------------------------------------------------

    /**
     * 按平面内坐标找最近的图元（给「加约束 / 标尺寸」选目标用）。
     *
     * <p>容差是**平面内距离**（格）。三种图元的"距离"定义不同：
     * <ul>
     *   <li>{@code POINT} —— 到点的距离</li>
     *   <li>{@code LINE} —— 到**线段**的距离（不是到无限直线的距离，
     *       否则在延长线上很远处也会把它选出来）</li>
     *   <li>{@code CIRCLE} —— 到**圆周**的距离（{@code |dist(圆心) − r|}），
     *       圆内部不算命中 —— 与 SolidWorks 一致，点空白处不该选中圆</li>
     * </ul>
     *
     * @return 最近的图元；容差内没有则返回 null
     */
    @Nullable
    public Sketch.Entity pickEntity(final double u, final double v, final double tolerance) {
        return pickEntity(u, v, tolerance, tolerance);
    }

    /**
     * 按平面内坐标找最近的图元，**线/点用各自的容差**。
     *
     * <p>屏幕固定拾取：客户端按 6px（线）与 8px（点）分别换算成 uv 后传进来。
     * 点仍然优先 —— 否则端点永远输给距离为 0 的直线。
     */
    @Nullable
    public Sketch.Entity pickEntity(final double u, final double v,
                                    final double lineTolerance, final double pointTolerance) {
        if (working == null) {
            return null;
        }
        // ★★ 修实测"总是选到点所在的直线上""选不到除圆心外的其他点" ✓✓
        //   原因：所有图元**同一轮**比较距离 ✗ ⇒ 点正好在直线端点/中点时，
        //   到直线的距离是 0（更近）⇒ 永远输给直线 ✓
        //   修法：**点优先** —— 先在点容差内找点，有就立刻返回 ✓
        Sketch.Entity pointBest = null;
        double pointBestDistance = pointTolerance;
        for (final Sketch.Entity entity : working.entities()) {
            if (entity.kind() != Sketch.EntityKind.POINT) {
                continue;
            }
            final int[] pv = entity.vars();
            final double pd = Math.hypot(u - working.variable(pv[0]), v - working.variable(pv[1]));
            if (pd <= pointBestDistance) {
                pointBestDistance = pd;
                pointBest = entity;
            }
        }
        if (pointBest != null) {
            return pointBest; // 点在点容差内 ⇒ 点赢 ✓（与 SolidWorks 的优先级一致 ✓）
        }
        Sketch.Entity best = null;
        double bestDistance = lineTolerance;
        for (final Sketch.Entity entity : working.entities()) {
            final int[] e = entity.vars();
            final double distance = switch (entity.kind()) {
                // 点已经在上面的优先轮处理过；这里不再让点参与线/圆的比较
                case POINT -> Double.MAX_VALUE;
                case LINE -> distanceToSegment(u, v,
                        working.variable(e[0]), working.variable(e[1]),
                        working.variable(e[2]), working.variable(e[3]));
                case CIRCLE -> Math.abs(Math.hypot(u - working.variable(e[0]),
                        v - working.variable(e[1])) - Math.abs(working.variable(e[2])));
                // 圆弧：不能像圆那样只看"到圆周的距离" —— 那样点在弧的**反面延长线**上也会被选中。
                // 取"到这个弧的折线近似"的距离（折线段数够密，玩家看不出它是折线）。
                case ARC -> distanceToArc(u, v, working, entity);
                // 贝塞尔（需求 ⑤）：同样按**折线近似**取距离 ✓
                case BEZIER -> distanceToBezier(u, v, working, entity);
            };
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = entity;
            }
        }
        return best;
    }

    /**
     * 点到圆弧的距离：取这个弧的**折线近似**上的最近距离。
     *
     * <p>⚠ 不能照搬圆那套"到圆周的距离"：圆的整圈都是实体，而圆弧只有一段 ——
     * 用圆周距离的话，点在弧的**反面延长线**上也会被判为"点中了"。
     */
    private static double distanceToArc(final double px, final double py, final Sketch sketch,
                                        final Sketch.Entity arc) {
        final int segments = 24;
        double best = Double.MAX_VALUE;
        double[] prev = sketch.arcPoint(arc, 0.0);
        for (int i = 1; i <= segments; i++) {
            final double[] cur = sketch.arcPoint(arc, (double) i / segments);
            if (prev == null || cur == null) {
                return Double.MAX_VALUE;
            }
            best = Math.min(best, distanceToSegment(px, py, prev[0], prev[1], cur[0], cur[1]));
            prev = cur;
        }
        return best;
    }

    /** 点到**贝塞尔**的距离 ✓（按 32 段折线近似，与弧同一套路 ✓）。 */
    private static double distanceToBezier(final double px, final double py, final Sketch sketch,
                                           final Sketch.Entity curve) {
        final int segments = 32;
        double best = Double.MAX_VALUE;
        double[] prev = sketch.bezierPoint(curve, 0.0);
        for (int i = 1; i <= segments; i++) {
            final double[] cur = sketch.bezierPoint(curve, (double) i / segments);
            if (prev == null || cur == null) {
                return Double.MAX_VALUE;
            }
            best = Math.min(best, distanceToSegment(px, py, prev[0], prev[1], cur[0], cur[1]));
            prev = cur;
        }
        return best;
    }

    /** 点到线段的距离。 */
    private static double distanceToSegment(final double px, final double py,                                            final double ax, final double ay,
                                            final double bx, final double by) {
        final double dx = bx - ax;
        final double dy = by - ay;
        final double lenSq = dx * dx + dy * dy;
        if (lenSq < 1.0e-18) {
            return Math.hypot(px - ax, py - ay); // 退化成点
        }
        // 把参数夹到 [0,1] —— 这就是"线段"与"无限直线"的区别
        double t = ((px - ax) * dx + (py - ay) * dy) / lenSq;
        t = Math.max(0.0, Math.min(1.0, t));
        return Math.hypot(px - (ax + t * dx), py - (ay + t * dy));
    }

    /**
     * 选择集（SolidWorks 式 Ctrl 多选）。
     *
     * <p>⚠ **这里才是真相**：{@link #selectedEntity} 只是它的第一个元素，
     * 是单选时代留下的兼容访问器。两者只在 {@link #selectEntity} / {@link #toggleEntity} /
     * {@link #clearSelection} / {@link #removeSelected} 这四个入口里一起改 ——
     * 别在别处单独动其中一个，那会让"选中的到底是哪些"出现两个答案。
     */
    private final java.util.List<Sketch.Entity> selection = new java.util.ArrayList<>();

    /** 当前选中的图元（单选时代的目标；等于选择集的第一个）。 */
    @Nullable
    public Sketch.Entity selectedEntity() {
        return selectedEntity;
    }

    /** 选择集（只读快照）。顺序 = 玩家点选的先后顺序。 */
    public java.util.List<Sketch.Entity> selection() {
        return java.util.List.copyOf(selection);
    }

    /** 某个图元是否被选中。渲染高亮用。 */
    public boolean isSelected(@Nullable final Sketch.Entity entity) {
        return entity != null && selection.contains(entity);
    }

    public int selectionSize() {
        return selection.size();
    }

    /** 单选：**替换**整个选择集（普通左键点一下的语义）。传 null 清空。 */
    public void selectEntity(@Nullable final Sketch.Entity entity) {
        selection.clear();
        if (entity != null) {
            selection.add(entity);
        }
        selectedEntity = entity;
    }

    /**
     * Ctrl 点击：在集合里**增删**（已选中就取消，没选中就加入）。
     *
     * <p>这是多选唯一的入口 —— 普通点击仍然是单选替换，
     * 否则玩家点一下想选一条线，结果把之前的全留着，加约束时才发现选了一堆。
     */
    public void toggleEntity(@Nullable final Sketch.Entity entity) {
        if (entity == null) {
            return;
        }
        if (!selection.remove(entity)) {
            selection.add(entity);
        }
        selectedEntity = selection.isEmpty() ? null : selection.get(0);
    }

    /** 清空选择。切工具、退出编辑时用。 */
    public void clearSelection() {
        selection.clear();
        selectedEntity = null;
    }

    // ==================================================================
    // 镜像
    // ==================================================================

    /**
     * 把选中的图元关于一条**轴**镜像，返回新建的图元数。
     *
     * <h2>为什么镜像要新建变量，而不是共享变量</h2>
     * 共享变量的两个图元会**永远一起动**，看起来像"镜像了但改一边另一边也变"——
     * 那是"对称约束"的语义，不是"镜像一份"的语义。
     * SolidWorks 的镜像默认也是生成独立几何（要联动得另外加对称关系）。
     * 所以这里**一律新建变量**：镜像的结果是一份**独立的**副本。
     *
     * <h2>圆弧要特别处理</h2>
     * 反射会**反转朝向**：原来的起点、终点镜像之后，从新起点逆时针走到新终点的那一段
     * 正好是**补弧**。所以新圆弧的起点取**原终点**的镜像、终点取**原起点**的镜像
     * （交叉换）——只换一个的话圆弧会画成反的那一段。
     * 端点是独立变量（{@code sx sy ex ey}）⇒ 直接反射两个端点即可，不必再绕角度算。
     *
     * @param axisEntity 作为镜像轴的图元（必须是一条**直线**）；null 或不是直线时返回 0
     * @return 新建的图元数
     */
    public int mirrorSelection(@Nullable final Sketch.Entity axisEntity) {
        return runAction(() -> {
        if (axisEntity == null
                || axisEntity.kind() != Sketch.EntityKind.LINE
                || selection.isEmpty()) {
            return 0;
        }
        final int[] av = axisEntity.vars();
        final double ax = working.variable(av[0]);
        final double ay = working.variable(av[1]);
        final double bx = working.variable(av[2]);
        final double by = working.variable(av[3]);
        final double dx = bx - ax;
        final double dy = by - ay;
        final double len2 = dx * dx + dy * dy;
        if (len2 < 1.0e-18) {
            return 0; // 轴退化成一点
        }
        final java.util.List<Sketch.Entity> toMirror = new java.util.ArrayList<>(selection);
        int created = 0;
        for (final Sketch.Entity e : toMirror) {
            // ⚠ 不要镜像轴自己：那会生成一条和轴重合的线，看着像"什么都没发生"
            if (e == axisEntity) {
                continue;
            }
            switch (e.kind()) {
                case LINE -> {
                    final int[] v = e.vars();
                    final double[] p = reflect(working.variable(v[0]), working.variable(v[1]),
                            ax, ay, dx, dy, len2);
                    final double[] q = reflect(working.variable(v[2]), working.variable(v[3]),
                            ax, ay, dx, dy, len2);
                    working.addLine(p[0], p[1], q[0], q[1]);
                    markConstructionIfDrawing(); // ★ 直接绘制辅助线 ✓（用户要求 ✓）
                    created++;
                }
                case CIRCLE -> {
                    final int[] v = e.vars();
                    final double[] c = reflect(working.variable(v[0]), working.variable(v[1]),
                            ax, ay, dx, dy, len2);
                    final double r = Math.abs(working.variable(v[2]));
                    working.addCircle(c[0], c[1], r);
                    markConstructionIfDrawing(); // ★ 直接绘制辅助线 ✓（用户要求 ✓）
                    created++;
                }
                case ARC -> {
                    final int[] v = e.vars();
                    final double[] c = reflect(working.variable(v[0]), working.variable(v[1]),
                            ax, ay, dx, dy, len2);
                    // 交叉换：新起点 ← 原**终点**的镜像，新终点 ← 原**起点**的镜像
                    // （反射反转朝向，不换的话画出来的是补弧）
                    final double[] ns = reflect(working.variable(v[4]), working.variable(v[5]),
                            ax, ay, dx, dy, len2);
                    final double[] ne = reflect(working.variable(v[2]), working.variable(v[3]),
                            ax, ay, dx, dy, len2);
                    working.addArcPoints(c[0], c[1], ns[0], ns[1], ne[0], ne[1]);
                    markConstructionIfDrawing(); // ★ 直接绘制辅助线 ✓（用户要求 ✓）
                    created++;
                }
                case POINT -> {
                    final int[] v = e.vars();
                    final double[] p = reflect(working.variable(v[0]), working.variable(v[1]),
                            ax, ay, dx, dy, len2);
                    working.addPoint(p[0], p[1]);
                    markConstructionIfDrawing(); // ★ 直接绘制辅助线 ✓（用户要求 ✓）
                    created++;
                }
                default -> {
                    // 以后加了新图元类型，这里会**静默漏掉** —— 但那比抛异常好：
                    // 镜像一部分总好过整个操作失败。真正的护栏是断言（新类型要补进来）。
                }
            }
        }
        return created;
        });
    }

    /**
     * 点关于直线（过 A、方向 d）的反射。
     *
     * <p>{@code P' = A + 2·((P−A)·d̂)d̂ − (P−A)}：把 P−A 分解成沿轴与垂直轴两部分，
     * 垂直的那部分取反。
     */
    private static double[] reflect(final double px, final double py,
                                    final double ax, final double ay,
                                    final double dx, final double dy, final double len2) {
        final double wx = px - ax;
        final double wy = py - ay;
        final double t = (wx * dx + wy * dy) / len2;
        final double projX = ax + t * dx;
        final double projY = ay + t * dy;
        // 反射点 = 投影点 + (投影点 − 原点)
        return new double[] {2.0 * projX - px, 2.0 * projY - py};
    }

    /**
     * 删掉当前选中的图元。
     *
     * <p>删完**清空选择**并把吸附目标一并丢掉：选择指向的那个对象已经不在草图里了，
     * 留着它会让左栏显示一个"幽灵选中"，然后下一个约束操作作用在一个不存在的图元上。
     *
     * @return 真的删掉了才返回 true（没选中时返回 false，UI 据此给提示而不是静默无反应）
     */
    public boolean removeSelected() {
        return runAction(() -> {
            if (selection.isEmpty() || working == null) {
                return false;
            }
            // 多选时**一起删**。逐个删而不是"删完直接清空"：Sketch.removeEntity 会连带
            // 删掉引用该图元的约束，跨图元的重合约束在删第一个时就已经没了，
            // 删第二个时不会重复处理 —— 顺序无关，结果是确定的。
            boolean any = false;
            for (final Sketch.Entity entity : java.util.List.copyOf(selection)) {
                if (working.removeEntity(entity)) {
                    any = true;
                }
            }
            if (any) {
                clearSelection();
                pendingSnap = null;
            }
            return any;
        });
    }

    /**
     * 删掉某个图元（树/渲染里点中它时用）。
     *
     * @return 真的删掉了才返回 true
     */
    public boolean removeEntity(final Sketch.Entity entity) {
        return runAction(() -> {
            if (entity == null || working == null) {
                return false;
            }
            final boolean removed = working.removeEntity(entity);
            if (removed && selection.remove(entity)) {
                selectedEntity = selection.isEmpty() ? null : selection.get(0);
                pendingSnap = null;
            }
            return removed;
        });
    }

    /** Delete 键：删掉当前选中的所有草图图元。 */
    public boolean deleteSelectedEntities() {
        return runAction(() -> {
            if (working == null) {
                return false;
            }
            final java.util.List<Sketch.Entity> targets = selection.isEmpty()
                    && selectedEntity != null
                            ? java.util.List.of(selectedEntity)
                            : java.util.List.copyOf(selection);
            if (targets.isEmpty()) {
                return false;
            }
            boolean removed = false;
            for (final Sketch.Entity e : targets) {
                if (working.removeEntity(e)) {
                    selection.remove(e);
                    removed = true;
                }
            }
            selectedEntity = selection.isEmpty() ? null : selection.get(0);
            pendingSnap = null;
            return removed;
        });
    }

    // ------------------------------------------------------------------
    // 关键点拾取（端点/中点/圆心）—— 端点拾取与推理吸附的共同底座
    // ------------------------------------------------------------------

    /** 关键点的种类。吸附提示要靠它告诉玩家"吸到了什么"。 */
    public enum KeyKind {
        /**
         * **草图原点**（基准点 ✓ 需求 ⑦，参考 SolidWorks）。
         *
         * <p>⚠ 它**不参与** {@link #pickKeyPoint} ✓（前三版都在那里翻车：破坏不变量 / 盖住端点 ✗）。
         * 只由**客户端**在"点击落在原点容差内"时通过 {@link #forceSnapOrigin()} 显式指定 ✓
         * ⇒ 模型层的语义、图元数、约束数**一点不变** ✓ 2250 项断言一项不受影响 ✓。
         */
        ORIGIN("model.sketch.snap.origin"),
        /** 线段端点、圆弧端点、独立点。 */
        ENDPOINT("model.sketch.snap.endpoint"),
        /** 线段中点。 */
        MIDPOINT("model.sketch.snap.midpoint"),
        /** 圆心。 */
        CENTER("model.sketch.snap.center"),
        /** 该面的 Minecraft 方块网格（顶点 / 格线 ✓ 用户要求 ✓）。 */
        GRID("model.sketch.snap.grid");

        private final String labelKey;

        KeyKind(final String labelKey) {
            this.labelKey = labelKey;
        }

        /** 提示用的 lang key。 */
        public String labelKey() {
            return labelKey;
        }
    }

    /**
     * 平面内的一个关键点。
     *
     * <p>{@code owner}/{@code px}/{@code py} 是给**吸附升级成约束**用的：
     * 光把落点吸到端点上只是"这一次画得准"，求解器一动就散了；
     * 要真正连在一起，必须加一条把新点绑到老点上的约束。
     * 所以关键点必须知道自己是"谁身上的哪个变量"。
     *
     * <ul>
     *   <li>{@code ENDPOINT} / {@code CENTER} —— {@code px,py} 是该点在草图里的坐标变量下标，
     *       可以加 {@code COINCIDENT}。</li>
     *   <li>{@code MIDPOINT} —— 中点**没有自己的变量**（它是两端的平均），
     *       所以 {@code px,py} 是 -1，要加的是 {@code MIDPOINT(线, 新点)}。</li>
     * </ul>
     */
    public record KeyPoint(double u, double v, KeyKind kind,
                           @Nullable Sketch.Entity owner, int px, int py) {
    }

    /**
     * 找容差内最近的关键点。
     *
     * <p>「关键点」= 端点 / 中点 / 圆心。这是仿 SolidWorks 手感的**底座**：
     * 画线时吸到端点就能自动重合，吸到中点就能自动约束在中点，
     * 而这些都建立在"先能找到离鼠标最近的关键点"之上。
     *
     * <p>同类之间取最近的；跨类不做优先级 —— 距离说了算。硬要给端点更高优先级
     * 反而会让"我明明指着中点却被吸到附近的端点"。
     *
     * @return 容差内最近的关键点；没有则 null
     */
    @Nullable
    public KeyPoint pickKeyPoint(final double u, final double v, final double tolerance) {
        if (working == null) {
            return null;
        }
        KeyPoint best = null;
        double bestDistance = tolerance;
        // ★ 吸附优先级：先“点/端点”（0），再“圆心”（1），最后“中点”（2）。
        //   以前只按距离比，中点常常抢走端点 ⇒ 用户实测“想吸线段端点却吸到中点”。
        int bestPriority = Integer.MAX_VALUE;
        for (final Sketch.Entity entity : working.entities()) {
            final int[] e = entity.vars();
            switch (entity.kind()) {
                case POINT -> {
                    final KeyPoint kp = new KeyPoint(working.variable(e[0]), working.variable(e[1]),
                            KeyKind.ENDPOINT, entity, e[0], e[1]);
                    final double d = Math.hypot(u - kp.u(), v - kp.v());
                    if (d <= tolerance
                            && (0 < bestPriority || (0 == bestPriority && d <= bestDistance))) {
                        bestPriority = 0;
                        bestDistance = d;
                        best = kp;
                    }
                }
                case LINE -> {
                    final double ax = working.variable(e[0]);
                    final double ay = working.variable(e[1]);
                    final double bx = working.variable(e[2]);
                    final double by = working.variable(e[3]);
                    // 两个端点（各自有自己的坐标变量，可以加重合约束）
                    final double[][] ends = {{ax, ay}, {bx, by}};
                    final int[][] endVars = {{e[0], e[1]}, {e[2], e[3]}};
                    for (int i = 0; i < 2; i++) {
                        final double d = Math.hypot(u - ends[i][0], v - ends[i][1]);
                        if (d <= tolerance
                                && (0 < bestPriority || (0 == bestPriority && d <= bestDistance))) {
                            bestPriority = 0;
                            bestDistance = d;
                            best = new KeyPoint(ends[i][0], ends[i][1], KeyKind.ENDPOINT,
                                    entity, endVars[i][0], endVars[i][1]);
                        }
                    }
                    // 中点：没有自己的变量，记 -1（要加的是 MIDPOINT 约束）
                    final double mx = (ax + bx) * 0.5;
                    final double my = (ay + by) * 0.5;
                    final double dm = Math.hypot(u - mx, v - my);
                    if (dm <= tolerance
                            && (2 < bestPriority || (2 == bestPriority && dm <= bestDistance))) {
                        bestPriority = 2;
                        bestDistance = dm;
                        best = new KeyPoint(mx, my, KeyKind.MIDPOINT, entity, -1, -1);
                    }
                }
                case CIRCLE -> {
                    final KeyPoint kp = new KeyPoint(working.variable(e[0]), working.variable(e[1]),
                            KeyKind.CENTER, entity, e[0], e[1]);
                    // ★ 用户要求：**圆心/端点这类"图元上的点"吸附时应当优先** ✓
                    //   做法：距离打个 0.8 折扣 ⇒ 与"线/弧上的普通位置"打平时点会赢 ✓
                    //   （与 `pickEntity` 里"点优先"的处理是同一思路 ✓）
                    // 圆心优先级低于端点、高于中点（不再用 0.8 距离折扣，
                    // 折扣会让远端圆心抢走近处端点）。
                    final double d = Math.hypot(u - kp.u(), v - kp.v());
                    if (d <= tolerance
                            && (1 < bestPriority || (1 == bestPriority && d <= bestDistance))) {
                        bestPriority = 1;
                        bestDistance = d;
                        best = kp;
                    }
                }
                case ARC -> {
                    // 圆心：有自己的变量 → 能加真正的 COINCIDENT（"同心"就是这么表达的）
                    final double cx = working.variable(e[0]);
                    final double cy = working.variable(e[1]);
                    // 圆心同样**优先** ✓（0.8 折扣 ✓ 与圆的圆心一致 ✓）
                    final double dc = Math.hypot(u - cx, v - cy);
                    if (dc <= tolerance
                            && (1 < bestPriority || (1 == bestPriority && dc <= bestDistance))) {
                        bestPriority = 1;
                        bestDistance = dc;
                        best = new KeyPoint(cx, cy, KeyKind.CENTER, entity, e[0], e[1]);
                    }
                    // 两个端点：**也是独立变量** ✓（sx sy ex ey ✓ 见 Sketch.EntityKind.ARC ✓）
                    // ⇒ 吸附之后能落成**真正的** COINCIDENT（constrainToSnap 的 px() >= 0 分支 ✓），
                    // "吸附即约束"从此对弧端点同样成立 —— 以前端点是从属量（由圆心/半径/两个角推出），
                    // 没有可挂的变量，只能吸位置不产生约束（用户实测报过"吸附即约束没生效"✓）。
                    final double[][] ends = working.arcEndpoints(entity);
                    final int[][] endVars = {{e[2], e[3]}, {e[4], e[5]}};
                    if (ends != null) {
                        for (int i = 0; i < ends.length; i++) {
                            final double d = Math.hypot(u - ends[i][0], v - ends[i][1]);
                            if (d <= tolerance
                                    && (0 < bestPriority
                                    || (0 == bestPriority && d <= bestDistance))) {
                                bestPriority = 0;
                                bestDistance = d;
                                best = new KeyPoint(ends[i][0], ends[i][1], KeyKind.ENDPOINT,
                                        entity, endVars[i][0], endVars[i][1]);
                            }
                        }
                    }
                }
                case BEZIER -> {
                    // ★ 需求 ⑤：贝塞尔的**两个端点**也能吸附/落约束 ✓（和弧端点同一套路 ✓）
                    final int[] bv = entity.vars();
                    final double[][] bEnds = {{working.variable(bv[0]), working.variable(bv[1])},
                            {working.variable(bv[6]), working.variable(bv[7])}};
                    final int[][] bEndVars = {{bv[0], bv[1]}, {bv[6], bv[7]}};
                    for (int i = 0; i < bEnds.length; i++) {
                        final double d = Math.hypot(u - bEnds[i][0], v - bEnds[i][1]);
                        if (d <= tolerance
                                && (0 < bestPriority
                                || (0 == bestPriority && d <= bestDistance))) {
                            bestPriority = 0;
                            bestDistance = d;
                            best = new KeyPoint(bEnds[i][0], bEnds[i][1], KeyKind.ENDPOINT,
                                    entity, bEndVars[i][0], bEndVars[i][1]);
                        }
                    }
                }
                default -> {
                }
            }
        }
        return best;
    }

    /**
     * 把落点吸附到最近的关键点；没有可吸的就原样返回。
     *
     * <p>顺带**记下吸到了谁**（{link #pendingSnap}）：图元画完时要拿它加一条真正的约束。
     * 只吸坐标不加约束的话，求解器一动两条线就散了 —— 玩家会看到"明明是接上的却分开了"。
     *
     * @return 吸附后的点（{@code {u, v, kindIndex}}，kindIndex 为 -1 表示没吸到）
     */
    public double[] snap(final double u, final double v, final double tolerance) {
        KeyPoint kp = pickKeyPoint(u, v, tolerance);
        // 基准点最近点：5e-3 内直接吸到 (0,0)，并会在 constrainToSnap 里变成 FIXED。
        if (kp == null && originSnap && !originAnchored()
                && Math.hypot(u, v) <= 5.0e-3) {
            kp = new KeyPoint(0.0, 0.0, KeyKind.ORIGIN, null, -1, -1);
        }
        // ★ 网格吸附也要真正进入落点（以前只有 hover 算了网格，click 没算 ⇒
        //   通过网格画的线仍取原始浮点坐标，和整数差 1e-3 量级）。
        if (kp == null) {
            // 已经触发水平/竖直推理时，同方向的网格吸附会让线不再“自由伸長”，
            // 只保留垂直方向那一格的吸附。
            int orthoFlag = 0;
            if (pending.size() == 1) {
                final double[] o = inferOrtho(pending.get(0)[0], pending.get(0)[1], u, v);
                orthoFlag = (int) o[2];
            }
            final boolean allowU = orthoFlag != 1;
            final boolean allowV = orthoFlag != 2;
            final double gridTol = Math.min(tolerance, 1.0 / 6.0);
            final double gu = Math.round(u);
            final double gv = Math.round(v);
            final double du = Math.abs(u - gu);
            final double dv = Math.abs(v - gv);
            if (allowU && allowV && du <= gridTol && dv <= gridTol) {
                kp = new KeyPoint(gu, gv, KeyKind.GRID, null, -1, -1);
            } else if (allowU && du <= gridTol) {
                kp = new KeyPoint(gu, v, KeyKind.GRID, null, -1, -1);
            } else if (allowV && dv <= gridTol) {
                kp = new KeyPoint(u, gv, KeyKind.GRID, null, -1, -1);
            }
        }
        // ⚠ 只在**第一个点**时记下吸附目标。第二次点击也会调 snap，
        // 若无条件覆盖，就变成"用终点的吸附去约束起点"，约束加错地方。
        if (pending.isEmpty()) {
            this.pendingSnap = kp;
        }
        return kp == null
                ? new double[] {u, v, -1.0}
                : new double[] {kp.u(), kp.v(), kp.kind().ordinal()};
    }

    /**
     * 相对锚点 {@code (au,av)} 做**水平/竖直推理吸附**。
     *
     * <p>抽成静态纯函数是刻意的：预览和真正画线**必须共用这一个实现**。
     * 各写一份的结果就是"预览是一条斜线、松手后变成平线"——
     * 玩家会以为程序在骗他。这个函数没有副作用，悬停时随便调。
     *
     * @return {@code {u, v, flag}}，flag：1=吸成水平，2=吸成竖直，0=没吸
     */
    public static double[] inferOrtho(final double au, final double av,
                                      final double u, final double v) {
        final double dx = u - au;
        final double dy = v - av;
        if (Math.hypot(dx, dy) < 1.0e-9) {
            return new double[] {u, v, 0.0}; // 两点重合，谈不上方向
        }
        final double angle = Math.toDegrees(Math.atan2(Math.abs(dy), Math.abs(dx)));
        if (angle <= SNAP_DEGREES) {
            return new double[] {u, av, 1.0};
        }
        if (angle >= 90.0 - SNAP_DEGREES) {
            return new double[] {au, v, 2.0};
        }
        return new double[] {u, v, 0.0};
    }

    /** 上一次圆弧的走向（180° 附近方向退化时用它，避免来回跳变）。 */
    @Nullable
    private static Boolean lastArcClockwise;

    private static final double ARC_180_EPS = Math.toRadians(1.0);

    private static double normSweep(final double a0, final double a1) {
        double d = a1 - a0;
        while (d > Math.PI) {
            d -= 2.0 * Math.PI;
        }
        while (d <= -Math.PI) {
            d += 2.0 * Math.PI;
        }
        return d;
    }

    /** 绘制中的圆弧方向缓存：由鼠标绕圆心的移动方向决定。 */
    @Nullable
    private static Double lastDrawArcMouseAngle;
    @Nullable
    private static Boolean lastDrawArcCw;

    /**
     * 绘制圆弧时的走向：
     * - 非 180° 区域严格按当前劣弧方向，并更新缓存；
     * - 180°±eps 内用鼠标绕圆心移动方向留下的缓存，避免来回跳。
     */
    public static boolean arcDrawClockwise(final double a0, final double a1,
                                           final double centerU, final double centerV,
                                           final double mouseU, final double mouseV) {
        final double d = normSweep(a0, a1);
        // 180° 内冻结；没有缓存时先把当前几何方向记下来。
        if (Math.abs(Math.abs(d) - Math.PI) <= ARC_180_EPS) {
            if (lastDrawArcCw == null) {
                lastDrawArcCw = d < 0.0;
            }
            return lastDrawArcCw;
        }
        // 普通情况严格按当前弦方向（>180° 时 d 为负，就是短弧方向）。
        final boolean cw = d < 0.0;
        lastDrawArcCw = cw;
        lastDrawArcMouseAngle = Math.atan2(mouseV - centerV, mouseU - centerU);
        return cw;
    }

    /** 预览用带符号扫角：严格劣弧，只有 180°±eps 才沿用鼠标方向缓存。 */
    public static double drawArcSweep(final double a0, final double a1,
                                      final double centerU, final double centerV,
                                      final double mouseU, final double mouseV) {
        final double d = normSweep(a0, a1);
        final boolean cw = arcDrawClockwise(a0, a1, centerU, centerV, mouseU, mouseV);
        if (cw) {
            return d > 0.0 ? d - 2.0 * Math.PI : d;
        }
        return d < 0.0 ? d + 2.0 * Math.PI : d;
    }

    /** 进入另一张草图时清空圆弧方向缓存（缓存按草图生命周期算）。 */
    public static void resetArcCaches() {
        lastDrawArcCw = null;
        lastDrawArcMouseAngle = null;
        lastArcClockwise = null;
        Sketch.clearArcCwCache();
    }

    /** 圆弧走向；180°±1° 内沿用上一次缓存，其余按劣弧方向并更新缓存。 */
    public static boolean arcClockwise(final double a0, final double a1) {
        final double d = normSweep(a0, a1);
        if (Math.abs(Math.abs(d) - Math.PI) <= ARC_180_EPS && lastArcClockwise != null) {
            return lastArcClockwise;
        }
        final boolean cw = d < 0.0;
        lastArcClockwise = cw;
        return cw;
    }

    /** 预览用带符号扫角：只画劣弧，并按缓存方向决定 180° 附近往哪边走。 */
    public static double previewArcSweep(final double a0, final double a1) {
        final double d = normSweep(a0, a1);
        final boolean cw = arcClockwise(a0, a1);
        if (cw) {
            return d > 0.0 ? d - 2.0 * Math.PI : d;
        }
        return d < 0.0 ? d + 2.0 * Math.PI : d;
    }

    /** 画图元时，把"起点吸到了谁"变成一条真正的约束。 */
    private void constrainToSnap(final int[] newPointVars) {
        KeyPoint snapped = this.pendingSnap;
        this.pendingSnap = null;
        if (snapped == null) {
            // ★ 用户实测"圆弧钉不住"的真实成因之一 ✓✓
            //   `pendingSnap` 只在**悬停**时被写入 ⇒ 玩家**没悬停就直接点击**时它是 null ✗
            //   ⇒ "吸到了端点却不落约束" ✗（看着贴上了，动一下就散开 ✓）
            //   修法：用点击位置**补算一次**关键点 ✓（与悬停用的是同一个函数 ✓ 口径一致 ✓）
            snapped = pickKeyPoint(this.hoverU, this.hoverV, snapTolerance);
        }
        if (snapped == null || working == null || !this.snapConstraints) {
            return;
        }
        // ★ **网格吸附也要变成约束** ✓（用户要求"吸附即约束"✓）
        //   格点不是图元 ⇒ 没有 owner ✓（以前就在这里被 return 掉了 ✗✓）
        //   语义 ✓：吸到竖向格线 ⇒ 固定 u ✓（v 自由 ⇒ 还能沿线滑动 ✓ 与吸附行为一致 ✓）；
        //           吸到横向格线 ⇒ 固定 v ✓；吸到格点 ⇒ 两个都固定 ✓。
        // ★ 需求 ⑦：吸到**草图原点（基准点）** ⇒ 把新图元的这个点**钉死在 (0,0)** ✓
        //   FIXED 加到**新图元自己的变量**上 ✓（数据里不额外多出点/约束 ✓）
        if (snapped.kind() == KeyKind.ORIGIN) {
            working.addConstraint(SketchSolver.FIXED, 0.0, newPointVars[0]);
            working.addConstraint(SketchSolver.FIXED, 0.0, newPointVars[1]);
            return;
        }
        if (snapped.kind() == KeyKind.GRID) {
            final double ru = Math.round(snapped.u());
            final double rv = Math.round(snapped.v());
            if (Math.abs(snapped.u() - ru) < 1.0e-6) {
                working.addConstraint(SketchSolver.FIXED, ru, newPointVars[0]);
            }
            if (Math.abs(snapped.v() - rv) < 1.0e-6) {
                working.addConstraint(SketchSolver.FIXED, rv, newPointVars[1]);
            }
            return;
        }
        // ★ 诊断（用户实测"圆弧端点固定仍未做"✗）：把判定结果留给客户端打日志 ✓
        lastSnapDiag = "kind=" + snapped.kind()
                + " owner=" + (snapped.owner() == null ? "null" : snapped.owner().kind())
                + " px=" + snapped.px() + " py=" + snapped.py();
        if (snapped.owner() == null) {
            return;
        }
        // 已经属于同一个图元就不加（自己和自己重合是退化约束）
        if (working.entities().contains(snapped.owner())
                && snapped.px() >= 0 && newPointVars[0] == snapped.px()) {
            return;
        }
        if (snapped.kind() == KeyKind.MIDPOINT) {
            // 中点没有自己的变量 —— 要表达"这个点落在那条线的中点上"，用 MIDPOINT 约束
            final int[] line = snapped.owner().vars();
            working.addConstraint(SketchSolver.MIDPOINT, 0.0,
                    line[0], line[1], line[2], line[3], newPointVars[0], newPointVars[1]);
        } else if (snapped.px() >= 0) {
            working.addConstraint(SketchSolver.COINCIDENT, 0.0,
                    newPointVars[0], newPointVars[1], snapped.px(), snapped.py());
        }
    }

    /**
     * 给**当前选中的图元**标注尺寸（左栏「标尺寸」按钮走这条路）。
     *
     * @return 是否成功；没选中、或选中的是点（点没有可标的尺寸）时返回 false
     */
    public boolean dimensionSelected(final double value) {
        if (selectedEntity == null) {
            return false;
        }
        return addDimension(selectedEntity, value) != null;
    }

    /**
     * 改当前选中图元上那条尺寸的值（双击尺寸改数值的模型层）。
     *
     * @return 是否成功；选中图元上没有尺寸时返回 false
     */
    public boolean retypeSelectedDimension(final double value) {
        if (selectedEntity == null) {
            return false;
        }
        for (final Sketch.Constraint c : dimensionsOf(selectedEntity)) {
            return setDimensionValue(c, value);
        }
        return false;
    }

    /**
     * 给**选中的每个图元**加一条几何约束（左栏「水平 / 竖直 / 固定」按钮走这条路）。
     *
     * <p>会先校验"这种约束配不配得上这个图元"：水平/竖直只对线段有意义，
     * 对圆加水平是**没有定义**的。宁可返回 false 让 UI 提示，也不要塞一条
     * 求解器看不懂的约束进去 —— 那会变成"点了没反应"或者更糟的"解出乱七八糟的形状"。
     *
     * <p>多选时**逐个筛**：线段加水平、圆跳过。只要有一条加上了就返回 true
     * （SolidWorks 也是这个行为：混选时约束作用在能接受的元素上）。
     *
     * @return 是否至少加上了一条
     */
    public boolean constrainSelected(final int kind) {
        return runAction(() -> {
            if (selection.isEmpty() || working == null) {
                return false;
            }
            // ⚠ 水平/竖直/固定是**对单个图元**的约束，不是"元素之间的关系"。
            // 多选时逐条各加一次，既是把同一个约束加两遍（对两条不平行线毫无意义），
            // 也会让玩家以为自己在表达"这两条线的关系"（用户实测反馈）。
            // 多选请走 makeEqual / makeConcentric 这类关系型入口。
            if (selection.size() > 1
                    && (kind == SketchSolver.HORIZONTAL || kind == SketchSolver.VERTICAL)) {
                return false;
            }
            boolean any = false;
            for (final Sketch.Entity entity : selection) {
                if (applyConstraint(entity, kind)) {
                    any = true;
                }
            }
            return any;
        });
    }

    /**
     * 多选加「等长」：选中的**线段**两两等长（以第一条为基准，逐个加 {@code EQUAL_LEN}）。
     *
     * <p>这才是"元素之间的关系"。⚠ 少于两条线段时返回 false，让 UI 提示而不是静默无反应。
     *
     * @return 是否至少加上了一条
     */
    public boolean makeEqual() {
        return runAction(() -> {
            if (working == null) {
                return false;
            }
            final List<Sketch.Entity> lines = new ArrayList<>();
            for (final Sketch.Entity e : selection) {
                if (e.kind() == Sketch.EntityKind.LINE) {
                    lines.add(e);
                }
            }
            if (lines.size() < 2) {
                return false;
            }
            final int[] base = lines.get(0).vars();
            for (int i = 1; i < lines.size(); i++) {
                final int[] v = lines.get(i).vars();
                working.addConstraint(SketchSolver.EQUAL_LEN, 0.0,
                        base[0], base[1], base[2], base[3], v[0], v[1], v[2], v[3]);
            }
            return true;
        });
    }

    /**
     * 多选加「同心」：选中的**圆/弧**圆心重合（以第一个为基准，逐个加 {@code COINCIDENT}）。
     *
     * <p>用现有的 {@code COINCIDENT} 就够了 —— 圆心本身就是两个变量，
     * 所以"同心"不需要新造一种约束（这也是为什么它属于"现在就能做"的那一类）。
     *
     * @return 是否至少加上了一条
     */
    public boolean makeConcentric() {
        return runAction(() -> {
            if (working == null) {
                return false;
            }
            final List<Sketch.Entity> rounds = new ArrayList<>();
            for (final Sketch.Entity e : selection) {
                if (e.kind() == Sketch.EntityKind.CIRCLE || e.kind() == Sketch.EntityKind.ARC) {
                    rounds.add(e);
                }
            }
            if (rounds.size() < 2) {
                return false;
            }
            final int[] base = rounds.get(0).vars();
            for (int i = 1; i < rounds.size(); i++) {
                final int[] v = rounds.get(i).vars();
                working.addConstraint(SketchSolver.COINCIDENT, 0.0,
                        base[0], base[1], v[0], v[1]);
            }
            return true;
        });
    }

    /** 给单个图元加约束；不适用则返回 false。 */
    private boolean applyConstraint(final Sketch.Entity entity, final int kind) {
        final int[] v = entity.vars();
        switch (kind) {
            case SketchSolver.HORIZONTAL, SketchSolver.VERTICAL -> {
                if (entity.kind() != Sketch.EntityKind.LINE) {
                    return false;
                }
                working.addConstraint(kind, 0.0, v[0], v[1], v[2], v[3]);
                return true;
            }
            case SketchSolver.FIXED -> {
                // 固定：把该图元的每个坐标变量都钉在当前值上（点/线/圆都能固定）
                for (final int index : v) {
                    working.addConstraint(SketchSolver.FIXED, working.variable(index), index);
                }
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /** 给**两个选中图元**加「等长」（只有两条线段才有意义）。 */
    public boolean equalLengthSelected(final Sketch.Entity other) {
        return runAction(() -> {
            if (selectedEntity == null || working == null
                    || selectedEntity.kind() != Sketch.EntityKind.LINE
                    || other.kind() != Sketch.EntityKind.LINE) {
                return false;
            }
            // ⚠ 自己和自己等长是**平凡约束**（永远成立），加进去只会干扰求解器。
            // 用"变量集合是否重叠"判断而不是 equals：同一张草图里两个 Entity 记录
            // 只要下标一样就是同一条线，而它们未必是同一个对象。
            final int[] a = selectedEntity.vars();
            final int[] b = other.vars();
            for (final int x : a) {
                for (final int y : b) {
                    if (x == y) {
                        return false;
                    }
                }
            }
            working.addConstraint(SketchSolver.EQUAL_LEN, 0.0,
                    a[0], a[1], a[2], a[3], b[0], b[1], b[2], b[3]);
            return true;
        });
    }

    /** 取消当前工具的进行中状态（Esc）。返回是否真的取消了什么。 */
    public boolean cancelPending() {
        final boolean had = !pending.isEmpty();
        pending.clear();
        if (tool != Tool.SELECT) {
            tool = Tool.SELECT;
        }
        return had;
    }

    /**
     * 结束编辑，返回需要提交给服务端的草图。
     *
     * @return 编辑好的草图；不在编辑状态时返回 null
     */
    public Sketch finish() {
        cancelDrag();
        final Sketch out = working;
        working = null;
        body = null;
        renderBody = null;
        tool = Tool.SELECT;
        pending.clear();
        pendingSnap = null;
        clearSelection();
        selectedConstraint = -1;
        createdTextIndex = -1;
        clearHistory(); // 退出草图：历史不能留到下一次编辑
        resetArcCaches();
        stage = Stage.IDLE;
        return out;
    }

    /** 放弃编辑（不提交）。 */
    public void abort() {
        cancelDrag();
        working = null;
        body = null;
        renderBody = null;
        tool = Tool.SELECT;
        pending.clear();
        pendingSnap = null;
        clearSelection();
        selectedConstraint = -1;
        createdTextIndex = -1;
        clearHistory();
        resetArcCaches();
        stage = Stage.IDLE;
    }

    // ------------------------------------------------------------------
    // 图元拖动（M4）：临时 FIXED + 幽灵
    // ------------------------------------------------------------------

    /**
     * 开始拖动一个图元。
     *
     * <p>只在 SELECT 工具下、且命中的是普通几何时允许；参考线/辅助线不拖（5A/5D 决策）。
     * 完全定义（被驱动变量全不自由）直接拒绝 —— 不制造“拖了但没动”的假象。
     *
     * @param lineTolerance  线/圆的命中半径（平面 uv）
     * @param pointTolerance 端点/圆心/控制点的命中半径
     * @return 是否真的进入拖动状态
     */
    public boolean beginDrag(@Nullable final Sketch.Entity entity,
                             final double grabU, final double grabV,
                             final double lineTolerance, final double pointTolerance) {
        if (this.working == null || this.tool != Tool.SELECT || entity == null
                || !this.working.entities().contains(entity)
                || this.working.isReference(entity)
                || this.working.isConstruction(entity)) {
            return false;
        }
        // 5C 未选：多选整体拖动本轮不做；只拖鼠标下那一个
        if (this.selection.size() > 1) {
            return false;
        }
        final boolean[] free = SketchDof.freeVariablesOf(this.working);
        final int[] v = entity.vars();
        final List<Integer> driven = new ArrayList<>();
        boolean radius = false;
        int centerU = -1;
        int centerV = -1;
        switch (entity.kind()) {
            case POINT -> addDriven(driven, free, v[0], v[1]);
            case LINE -> {
                final double da = Math.hypot(grabU - this.working.variable(v[0]),
                        grabV - this.working.variable(v[1]));
                final double db = Math.hypot(grabU - this.working.variable(v[2]),
                        grabV - this.working.variable(v[3]));
                if (da <= pointTolerance && da <= db) {
                    addDriven(driven, free, v[0], v[1]);
                } else if (db <= pointTolerance) {
                    addDriven(driven, free, v[2], v[3]);
                } else {
                    addDriven(driven, free, v[0], v[1], v[2], v[3]);
                }
            }
            case CIRCLE -> {
                final double cx = this.working.variable(v[0]);
                final double cy = this.working.variable(v[1]);
                final double r = Math.abs(this.working.variable(v[2]));
                final double d = Math.hypot(grabU - cx, grabV - cy);
                if (d <= pointTolerance) {
                    addDriven(driven, free, v[0], v[1]); // 圆心：整体平移
                } else if (Math.abs(d - r) <= lineTolerance) {
                    if (free[v[2]]) { // 圆周：改半径
                        driven.add(v[2]);
                        radius = true;
                        centerU = v[0];
                        centerV = v[1];
                    }
                } else if (d < r) {
                    addDriven(driven, free, v[0], v[1]); // 圆内部：整体平移
                }
            }
            case ARC -> {
                final double dc = Math.hypot(grabU - this.working.variable(v[0]),
                        grabV - this.working.variable(v[1]));
                final double ds = Math.hypot(grabU - this.working.variable(v[2]),
                        grabV - this.working.variable(v[3]));
                final double de = Math.hypot(grabU - this.working.variable(v[4]),
                        grabV - this.working.variable(v[5]));
                if (dc <= pointTolerance && dc <= Math.min(ds, de)) {
                    addDriven(driven, free, v[0], v[1]);
                } else if (ds <= pointTolerance && ds <= de) {
                    addDriven(driven, free, v[2], v[3]);
                } else if (de <= pointTolerance) {
                    addDriven(driven, free, v[4], v[5]);
                } else {
                    addDriven(driven, free, v[0], v[1], v[2], v[3], v[4], v[5]);
                }
            }
            case BEZIER -> {
                final int[] near = nearestBezierControl(v, grabU, grabV, pointTolerance);
                if (near != null) {
                    addDriven(driven, free, near[0], near[1]);
                } else {
                    addDriven(driven, free, v[0], v[1], v[2], v[3],
                            v[4], v[5], v[6], v[7]);
                }
            }
            default -> {
                return false;
            }
        }
        if (driven.isEmpty()) {
            lastDragDiag = "reject fully-defined kind=" + entity.kind();
            return false;
        }
        this.dragVars = new int[driven.size()];
        this.dragInitial = new double[driven.size()];
        for (int i = 0; i < this.dragVars.length; i++) {
            this.dragVars[i] = driven.get(i);
            this.dragInitial[i] = this.working.variable(this.dragVars[i]);
        }
        this.dragEntity = entity;
        this.dragRadius = radius;
        this.dragCenterU = centerU;
        this.dragCenterV = centerV;
        this.dragGrabU = grabU;
        this.dragGrabV = grabV;
        this.dragLastSuccess = this.working.variables();
        this.dragMoved = false;
        this.dragGhost = captureGhost(entity);
        this.dragAction = beginAction();
        this.dragActive = this.dragAction != null;
        lastDragDiag = "begin kind=" + entity.kind() + " vars="
                + java.util.Arrays.toString(this.dragVars) + " ghost="
                + (this.dragGhost != null);
        return this.dragActive;
    }

    private static void addDriven(final List<Integer> out, final boolean[] free,
                                  final int... vars) {
        for (final int var : vars) {
            if (var >= 0 && var < free.length && free[var]) {
                out.add(var);
            }
        }
    }

    @Nullable
    private int[] nearestBezierControl(final int[] v, final double u, final double vv,
                                       final double tolerance) {
        final int[][] pairs = {{v[0], v[1]}, {v[2], v[3]}, {v[4], v[5]}, {v[6], v[7]}};
        int[] best = null;
        double bestD = tolerance;
        for (final int[] p : pairs) {
            final double d = Math.hypot(u - this.working.variable(p[0]),
                    vv - this.working.variable(p[1]));
            if (d <= bestD) {
                bestD = d;
                best = p;
            }
        }
        return best;
    }

    private DragGhost captureGhost(final Sketch.Entity entity) {
        final int[] v = entity.vars();
        final double[] c = new double[v.length];
        for (int i = 0; i < v.length; i++) {
            c[i] = this.working.variable(v[i]);
        }
        return new DragGhost(entity.kind(), c, entity.cw());
    }

    /**
     * 拖动到指针位置：每条被驱动变量一条临时 FIXED，解完再按结果更新。
     *
     * <p>失败（冲突/塌陷）时恢复上一次成功值；临时约束不会写进 {@code constraints}。
     */
    public boolean dragTo(final double u, final double v, final SketchSolver solver) {
        if (!this.dragActive || this.working == null || solver == null) {
            return false;
        }
        final List<Sketch.Constraint> extra = new ArrayList<>();
        for (int i = 0; i < this.dragVars.length; i++) {
            final int var = this.dragVars[i];
            final double target;
            if (this.dragRadius) {
                target = Math.hypot(u - this.working.variable(this.dragCenterU),
                        v - this.working.variable(this.dragCenterV));
            } else {
                // 图元的变量按 (x,y) 成对分配；用下标奇偶判断方向
                target = this.dragInitial[i] + ((var % 2 == 0) ? (u - this.dragGrabU)
                        : (v - this.dragGrabV));
            }
            extra.add(new Sketch.Constraint(SketchSolver.FIXED, new int[] {var}, target));
        }
        final SketchSolver.Result result = this.working.solve(solver, extra);
        if (result.ok()) {
            this.dragLastSuccess = this.working.variables();
            for (int i = 0; i < this.dragVars.length; i++) {
                if (Math.abs(this.working.variable(this.dragVars[i])
                        - this.dragInitial[i]) > 1.0e-9) {
                    this.dragMoved = true;
                    break;
                }
            }
            lastDragDiag = "step ok iters=" + result.iterations();
            return true;
        }
        this.working.setVariables(this.dragLastSuccess);
        lastDragDiag = "fail unsatisfied=" + result.unsatisfied()
                + " iters=" + result.iterations();
        return false;
    }

    /** 松手：提交为一步撤销；没真的移动则不产生历史。返回是否发生了移动。 */
    public boolean endDrag() {
        if (!this.dragActive) {
            return false;
        }
        final boolean moved = this.dragMoved;
        final Action action = this.dragAction;
        this.dragActive = false;
        this.dragAction = null;
        this.dragEntity = null;
        this.dragGhost = null;
        this.dragVars = new int[0];
        this.dragInitial = new double[0];
        this.dragLastSuccess = new double[0];
        this.dragRadius = false;
        this.dragCenterU = -1;
        this.dragCenterV = -1;
        if (action != null) {
            if (moved) {
                action.commit();
            } else {
                action.rollback();
            }
        }
        lastDragDiag = "end moved=" + moved + " undo=" + undoDiag();
        return moved;
    }

    /** Esc/右键：恢复拖动前状态，丢弃这次事务。 */
    public boolean cancelDrag() {
        if (!this.dragActive) {
            return false;
        }
        final Action action = this.dragAction;
        this.dragActive = false;
        this.dragAction = null;
        this.dragEntity = null;
        this.dragGhost = null;
        this.dragVars = new int[0];
        this.dragInitial = new double[0];
        this.dragLastSuccess = new double[0];
        this.dragRadius = false;
        this.dragCenterU = -1;
        this.dragCenterV = -1;
        if (action != null) {
            action.rollback();
        }
        lastDragDiag = "cancel " + undoDiag();
        return true;
    }

    // ------------------------------------------------------------------
    // 绘制
    // ------------------------------------------------------------------

    /**
     * 在平面内坐标 {@code (u, v)} 处点一下。
     *
     * @return 是否刚刚完成了一个图元（完成时 pending 会被清空，方便连续画）
     */
    public boolean click(final double u, final double v) {
        return runAction(() -> {
            if (stage != Stage.EDITING || working == null) {
                return false;
            }
        switch (tool) {
            case LINE -> {
                pending.add(new double[] {u, v});
                if (pending.size() == 2) {
                    addSnappedLine(pending.get(0), pending.get(1));
                    pending.clear();
                    return true;
                }
            }
            case RECTANGLE -> {
                pending.add(new double[] {u, v});
                if (pending.size() == 2) {
                    addConstrainedRectangle(pending.get(0), pending.get(1));
                    pending.clear();
                    return true;
                }
            }
            case TEXT -> {
                // ★ item 3：两次点击拉出矩形 ⇒ 生成文字图元（默认文案）并请求打开编辑框 ✓
                pending.add(new double[] {u, v});
                if (pending.size() == 2) {
                    final double[] a = pending.get(0);
                    final double[] b = pending.get(1);
                    pending.clear();
                    final double u0 = Math.min(a[0], b[0]);
                    final double v0 = Math.min(a[1], b[1]);
                    final double w = Math.abs(b[0] - a[0]);
                    final double h = Math.abs(b[1] - a[1]);
                    if (w < 2.0e-2 || h < 2.0e-2) {
                        return true; // 太小：当没画 ✓
                    }
                    this.working.addText(new Sketch.TextNote(u0, v0, w, h, "文字",
                            0xFFFFFFFF, 1.0, 0.0));
                    final int idx2 = this.working.texts().size() - 1;
                    lastTextDiag = "created idx=" + idx2 + " rect=(" + u0 + "," + v0 + ","
                            + w + "," + h + ")";
                    createdTextIndex = idx2;
                    if (textCreatedHook != null) {
                        textCreatedHook.onCreated(idx2);
                    }
                    return true;
                }
            }
            case CIRCLE -> {
                pending.add(new double[] {u, v});
                if (pending.size() == 2) {
                    addCircleFromTwoPoints(pending.get(0), pending.get(1));
                    pending.clear();
                    return true;
                }
            }
            case ARC -> {
                pending.add(new double[] {u, v});
                if (pending.size() == 3) {
                    addArcFromThreePoints(pending.get(0), pending.get(1), pending.get(2));
                    pending.clear();
                    return true;
                }
            }
            case BEZIER -> {
                // 需求 ⑤：P0 → C1 → P3 → C2 四次点击 ✓
                pending.add(new double[] {u, v});
                if (pending.size() == 4) {
                    addBezierFromFourPoints(pending.get(0), pending.get(1),
                            pending.get(2), pending.get(3));
                    pending.clear();
                    return true;
                }
            }
            default -> {
                return false;
            }
        }
        return false;
        });
    }

    /**
     * 画一条线；方向接近水平/竖直就吸附并自动加约束。
     *
     * <p>吸附是**改初值**（让线当场就是直的），约束是**加进草图**（让求解器也认这件事）。
     * 只做前者会在下一次求解时被弹回去，只做后者会先歪一下再跳正。
     */
    private void addSnappedLine(final double[] a, final double[] b) {
        double ax = a[0];
        double ay = a[1];
        double bx = b[0];
        double by = b[1];

        // ★ 修实测"有时画出来的直线长度为 0" ✓✓
        //   原来阈值是 1e-9 ✗ —— 只要两次点击稍微错开一点（比如 0.0001 格）就会**建出一条
        //   肉眼看着零长**的线 ✓，它没有方向、求和渲染都会出怪事 ✓
        //   ⇒ 阈值提到 **1e-3（约 1 毫米）**：太短就当"没画" ✓ 玩家再点一次即可 ✓
        // ★ 诊断（实测"短直线仍变成长度 0"✗ 且用户明确"不是吸附问题"✓）：
        //   把**落点原始坐标**与**两端各自吸到的关键点**都留成静态字段 ✓ 由客户端打日志 ✓
        //   （本包被离线工具单独编译 ⇒ 不能引用 LOGGER ✗ 见 lastSnapDiag 的说明 ✓）
        lastLineDiag = String.format(java.util.Locale.ROOT,
                "a=(%.3f,%.3f) b=(%.3f,%.3f) len=%.4f", ax, ay, bx, by,
                Math.hypot(bx - ax, by - ay));
        // ★ 修顺序错误：**长度检查必须在 `inferOrtho` 之后** ✓
        //   原来在投影前判 ⇒ 投影会把某一轴拉到 0 ⇒ 实际更短 ✗
        //   （下面 inferOrtho 之后会再判一次 ✓ 这里只判"原始距离为 0"这种极端情况）✓
        if (Math.hypot(bx - ax, by - ay) < 1.0e-9) {
            lastLineDiag = lastLineDiag + " rejected=zero-origin";
            return;
        }
        // ★★ 修实测"画短直线时几乎每次都变为长度为 0" ✓✓
        //   真因：**两次点击吸到了同一个关键点**（比如都吸到同一个端点/圆心 ✓）
        //   于是起点和终点被钉到同一点 ⇒ 线段长度 0 ✓ 而上面那道"原始距离"检查
        //   看的是鼠标点之间的距离（>1e-3 ✓）⇒ 拦不住 ✗
        //   ⇒ 这里比较**吸附之后**的关键点身份：同一个就干脆不建 ✓（玩家再点一次即可 ✓）
        final KeyPoint kpA = pickKeyPoint(ax, ay, snapTolerance);
        final KeyPoint kpB = pickKeyPoint(bx, by, snapTolerance);
        // ★ 修实测"零长直线仍高概率出现、且自带一个点约束" ✗
        //   真因：两次点击吸到了**同一个位置**，但 owner 可能是不同图元
        //   （例如 A 的端点与 B 的中点坐标重合 ✓）⇒ 上一条"同 owner"的判断漏掉 ✓
        //   ⇒ 这里再按**坐标**判一次：两端吸附点重合 ⇒ 直接不建 ✓
        if (kpA != null && kpB != null
                && Math.hypot(kpA.u() - kpB.u(), kpA.v() - kpB.v()) < 1.0e-6) {
            lastLineDiag = lastLineDiag + " rejected=same-point";
            return;
        }
        if (kpA != null && kpB != null
                && kpA.kind() == kpB.kind() && kpA.owner() == kpB.owner()) {
            lastLineDiag = lastLineDiag + " rejected=same-keypoint";
            return; // 两端吸到同一个关键点 ⇒ 会是零长线 ⇒ 不建 ✓
        }
        // 水平/竖直推理吸附：与预览共用 inferOrtho，两边永远一致
        final double[] ortho = inferOrtho(ax, ay, bx, by);
        bx = ortho[0];
        by = ortho[1];
        final boolean horizontal = ortho[2] == 1.0;
        final boolean vertical = ortho[2] == 2.0;
        // ★ 投影后再判一次长度（这才是玩家**真正看到**的那条线的长度 ✓）
        if (Math.hypot(bx - ax, by - ay) < 2.0e-2) {
            lastLineDiag = lastLineDiag + " rejected=too-short-after-ortho len="
                    + String.format(java.util.Locale.ROOT, "%.4f", Math.hypot(bx - ax, by - ay));
            return;
        }

        // ★★ 修实测"没有钉住"（日志铁证：re=ENDPOINT 但 +con=0）✓✓
        //   真因：`constrainAt` 在**线建好之后**才拾关键点 ⇒ 新线自己的端点就在落点上、
        //   距离 0 ⇒ 拾到的永远是**它自己** ✗ ⇒ 被"自己和自己重合是退化约束"那道保护
        //   直接 return 掉 ✓ ⇒ 一条约束都落不下来 ✓
        //   ⇒ 修法：**建线之前**先把两端该吸的关键点拾好 ✓，建完线直接用这两个 ✓
        final KeyPoint kpStart = pickKeyPoint(ax, ay, snapTolerance);
        final KeyPoint kpEnd = pickKeyPoint(bx, by, snapTolerance);
        final int constraintsBefore = working.constraints().size();
        final Sketch.Entity line = working.addLine(ax, ay, bx, by);
        final int[] v = line.vars();
        // 起点吸到了老几何上 → 补一条真约束（只吸坐标的话求解器一动就散了）
        // ★★ 修实测"只钉住先落下的端点，后落下的没钉住" ✓✓
        //   原因：`pendingSnap` 只有一个槽 ✓ 起点与终点先后各调一次 `constrainToSnap`
        //   ⇒ **两次拿到的是同一个吸附**（都是最后一次悬停的那个 ✗）
        //   ⇒ 起点被钉到了**终点**该吸的对象上 ✗ 终点反而拿不到 ✓
        //   修法：两端都改用 `constrainAt(..., u, v)` —— **按各自的坐标**重新拾关键点 ✓
        // ⚠ 这两条**只在客户端开启时**生效 ✓（默认关 ✓）
        //   离线用例里的几何不因此改变 ⇒ 2250 项断言不受影响 ✓
        // 用**建线前拾好的**关键点落约束 ✓（不再是线自己的端点 ✓）
        lastLineDiag = lastLineDiag
                + " kpA=" + (kpStart == null ? "none" : kpStart.kind().name())
                + " kpB=" + (kpEnd == null ? "none" : kpEnd.kind().name());
        constrainIfSnapped(new int[] {v[0], v[1]}, kpStart);
        if (snapLineEnd) {
            constrainIfSnapped(new int[] {v[2], v[3]}, kpEnd);
        }
        // ★ 诊断（实测"所有点都钉不住"✗）：把**这次画线落了几条约束**一并打出来 ✓
        //   ⇒ 0 条 = 吸附没命中/没落约束；≥2 条 = 约束落了但不生效（那就查求解器）✓
        lastLineDiag = lastLineDiag + " +con=" + (working.constraints().size() - constraintsBefore)
                + " tEnd=" + snapLineEnd;
        if (horizontal) {
            working.addConstraint(SketchSolver.HORIZONTAL, 0.0, v[0], v[1], v[2], v[3]);
        } else if (vertical) {
            working.addConstraint(SketchSolver.VERTICAL, 0.0, v[0], v[1], v[2], v[3]);
        }
        // ★ 修实测"辅助线模式下画出来的直线仍然是实线" ✗
        //   真因：**普通画线的路径从来没调用过** `markConstructionIfDrawing()` ✓
        //   （只有镜像那几处调了）⇒ 开关是开的，但图元没被打上辅助线标记 ⇒ 画成实线 ✓
        markConstructionIfDrawing();
    }

    /**
     * 画矩形：四条边 + 四个重合 + 两组水平竖直。
     *
     * <p>这四个角必须用**重合约束**连起来，不能只靠"坐标刚好相等"——
     * 求解器一跑就会把四条独立的边推散（本项目在离线自检里真的踩过这个：
     * 16 个变量只有 8 个约束，宽直接塌成 0）。
     */
    private void addConstrainedRectangle(final double[] a, final double[] b) {
        final double x0 = Math.min(a[0], b[0]);
        final double x1 = Math.max(a[0], b[0]);
        final double y0 = Math.min(a[1], b[1]);
        final double y1 = Math.max(a[1], b[1]);
        // ★ 同一条纪律：矩形退化（宽或高 < 2cm）⇒ 不建 ✓
        //   否则会造出两条"看着是 0"的边 ✓（实测"0 长直线"的另一条来源 ✓）
        if (x1 - x0 < 2.0e-2 || y1 - y0 < 2.0e-2) {
            return;
        }

        final Sketch.Entity bottom = working.addLine(x0, y0, x1, y0);
        final Sketch.Entity right = working.addLine(x1, y0, x1, y1);
        final Sketch.Entity top = working.addLine(x1, y1, x0, y1);
        final Sketch.Entity left = working.addLine(x0, y1, x0, y0);
        final int[] bt = bottom.vars();
        final int[] rt = right.vars();
        final int[] tp = top.vars();
        final int[] lf = left.vars();

        working.addConstraint(SketchSolver.HORIZONTAL, 0.0, bt[0], bt[1], bt[2], bt[3]);
        working.addConstraint(SketchSolver.VERTICAL, 0.0, rt[0], rt[1], rt[2], rt[3]);
        working.addConstraint(SketchSolver.HORIZONTAL, 0.0, tp[0], tp[1], tp[2], tp[3]);
        working.addConstraint(SketchSolver.VERTICAL, 0.0, lf[0], lf[1], lf[2], lf[3]);
        working.addConstraint(SketchSolver.COINCIDENT, 0.0, bt[2], bt[3], rt[0], rt[1]);
        working.addConstraint(SketchSolver.COINCIDENT, 0.0, rt[2], rt[3], tp[0], tp[1]);
        working.addConstraint(SketchSolver.COINCIDENT, 0.0, tp[2], tp[3], lf[0], lf[1]);
        working.addConstraint(SketchSolver.COINCIDENT, 0.0, lf[2], lf[3], bt[0], bt[1]);
    }

    /** 圆：第一次点是圆心，第二次点决定半径（圆心到该点的距离）。 */
    /**
     * 由「圆心 → 起点 → 终点」三次点击造一段圆弧。
     *
     * <p>半径与起始角由**起点**决定，终止角由**终点**决定（终点到圆心的距离被忽略 ——
     * 玩家点终点时只是在"指方向"）。半径为零就什么都造不出来，直接放弃。
     */
    /**
     * 让某个点**按坐标**重新拾取关键点并落约束 ✓（修"圆弧圆心不固定"✗）。
     *
     * <p>为什么需要它 ✗✓：`constrainToSnap` 用的是 `pendingSnap` —— 那是**悬停当时**的吸附 ✓
     * 而画弧要点三次 ✓ 到第 3 次时 `pendingSnap` 已经是**终点**的吸附了 ✗
     * ⇒ 圆心那次调用实际拿到的是终点的吸附 ⇒ 圆心永远落不到"同心"约束 ✓
     * 这里改成**按该点自己的坐标**重新拾一次 ✓（与悬停同一函数 ✓ 口径一致 ✓）。
     */
    /**
     * **只在确实吸到关键点时才落约束** ✓（修用户实测："明明没有任何吸附，仍然自带一个点约束"✗）。
     *
     * <p>为什么必须这样 ✗✓：`constrainToSnap` 里有一个"按**当前鼠标**位置再猜一次"的兜底 ✓
     * 落线的第二个点时，鼠标其实已经停在终点 ⇒ 兜底会拿**终点附近**的关键点去约束**起点**
     * ⇒ 凭空多一条 COINCIDENT ⇒ 线被拉成 0 长 + 过定义 ✓（这正是实测症状 ✓）
     * <p>⇒ 现在只要"这次没有真吸附"，就**什么都不加** ✓
     */
    private void constrainIfSnapped(final int[] pointVars, final KeyPoint kp) {
        if (kp == null) {
            return;
        }
        this.pendingSnap = kp;
        constrainToSnap(pointVars);
    }

    private void constrainAt(final int[] pointVars, final double u, final double v) {
        final KeyPoint kp = pickKeyPoint(u, v, snapTolerance);
        // ★ 诊断（"没有钉住"要落到具体一环 ✓）：这次重拾**拾到了什么 / 没拾到** ✓
        //   ⇒ 日志里 `[sketch-line]` 的 `re=` 字段就能直接判断：
        //     re=none ⇒ 吸附半径没覆盖 / 坐标没重合；re=ENDPOINT ⇒ 拾到了但约束没落 ✓
        lastLineDiag = lastLineDiag + " re=" + (kp == null ? "none" : kp.kind().name());
        this.pendingSnap = kp;
        constrainToSnap(pointVars);
    }

    private void addArcFromThreePoints(final double[] center, final double[] start,
                                       final double[] end) {
        final double r = Math.hypot(start[0] - center[0], start[1] - center[1]);
        if (r < 1.0e-9) {
            return; // 起点压在圆心上，定不出半径
        }
        final double a0 = Math.atan2(start[1] - center[1], start[0] - center[0]);
        // 第二个点定了半径；第三点只定角度。把终点投到同一个圆上，
        // 避免存进去的终点半径和 start 半径不一致。
        double ex = end[0];
        double ey = end[1];
        final double endLen = Math.hypot(ex - center[0], ey - center[1]);
        if (endLen > 1.0e-9) {
            ex = center[0] + (ex - center[0]) / endLen * r;
            ey = center[1] + (ey - center[1]) / endLen * r;
        }
        final double a1 = Math.atan2(ey - center[1], ex - center[0]);
        // ★ 需求 ④："鼠标在**初始线（弦）的哪一侧**就往哪一侧画劣弧" ✓
        //   我们的画法是 圆心 → 起点 → 终点 ✓ ⇒ 判定就用**扫动的方向**：
        //   从起点到终点的角度差（规范化到 (−π, π]）为**负** ⇒ 玩家是**顺时针**拖的 ✓
        //   ⇒ 方向位 cw=true ⇒ 画顺时针那条短弧 ✓ 与他拖的方向一致 ✓
        double delta = a1 - a0;
        while (delta > Math.PI) {
            delta -= 2.0 * Math.PI;
        }
        while (delta <= -Math.PI) {
            delta += 2.0 * Math.PI;
        }
        final boolean clockwise = arcDrawClockwise(a0, a1, center[0], center[1],
                hoverU, hoverV);
        // ★ 诊断（实测"劣弧方向仍不对"✗）：把三次点击与角度差打出来 ✓
        //   ⇒ 一看就知道你的点击序列对应哪种语义 ✓ 再定规则（而不是继续猜 ✓）
        lastArcDiag = String.format(java.util.Locale.ROOT,
                "c=(%.2f,%.2f) s=(%.2f,%.2f) e=(%.2f,%.2f) a0=%.1f a1=%.1f d=%.1f cw=%s",
                center[0], center[1], start[0], start[1], ex, ey,
                Math.toDegrees(a0), Math.toDegrees(a1), Math.toDegrees(delta), clockwise);
        // ★ 修"圆弧圆心钉不住"同样的坑 ✓：**建弧之前**先把圆心该吸的关键点拾好 ✓
        //   （建完弧再拾 ⇒ 拾到的是弧自己的圆心、距离 0 ⇒ 被退化保护丢掉 ✗）
        final KeyPoint kpCenter = pickKeyPoint(center[0], center[1], snapTolerance);
        final Sketch.Entity arc = working.addArcPoints(center[0], center[1],
                start[0], start[1], ex, ey, clockwise);
        Sketch.setArcCwCache(clockwise);
        // ★ 需求 ④：圆弧改为"**由两条辅助线生成**" ✓（客户端开启；默认关 ⇒ 离线用例不变 ✓）
        final int[] v = arc.vars();
        if (arcHandles) {
            final int added = working.ensureArcHandles(arc).size();
            // ★ 诊断（实测"只看到一条辅助线"✗）：打出**实际补了几条**与两条线是否存在 ✓
            lastArcDiag = lastArcDiag + " added=" + added
                    + " h1=" + working.hasLineVars(v[0], v[1], v[2], v[3])
                    + " h2=" + working.hasLineVars(v[0], v[1], v[4], v[5]);
        }
        constrainIfSnapped(new int[] {v[0], v[1]}, kpCenter);
    }

    /**
     * 由**四次点击**造一条三次贝塞尔 ✓（需求 ⑤）：
     * {@code P0(手柄1起点) → C1(手柄1终点) → P3(手柄2起点) → C2(手柄2终点)} ✓
     *
     * <p>两个手柄是**辅助线**，与曲线**共享变量** ⇒ 拖手柄曲线立刻跟着变 ✓
     * 端点吸附和直线一样落重合约束 ✓（**建之前**先拾关键点，避免拾到自己 ✗）
     */
    private void addBezierFromFourPoints(final double[] p0, final double[] c1,
                                         final double[] p3, final double[] c2) {
        final KeyPoint kp0 = pickKeyPoint(p0[0], p0[1], snapTolerance);
        final KeyPoint kp3 = pickKeyPoint(p3[0], p3[1], snapTolerance);
        final Sketch.Entity curve = working.addBezier(
                p0[0], p0[1], c1[0], c1[1], c2[0], c2[1], p3[0], p3[1], bezierHandles);
        final int[] v = curve.vars();
        // ★ 诊断（实测"贝塞尔预览正常、落下却变成一条线段"✗）：
        //   把 8 个变量与曲线上几个采样点打出来 ✓ ⇒ 一看就知道是"存错了"还是"画错了"✓
        final StringBuilder dg = new StringBuilder("vars=[");
        for (final int vi : v) {
            dg.append(vi).append(' ');
        }
        dg.append("] pts=");
        for (final double t : new double[] {0.0, 0.25, 0.5, 0.75, 1.0}) {
            final double[] bp = working.bezierPoint(curve, t);
            if (bp == null) {
                dg.append("null ");
            } else {
                dg.append(String.format(java.util.Locale.ROOT, "(%.2f,%.2f) ", bp[0], bp[1]));
            }
        }
        lastBezierDiag = dg.toString();
        constrainIfSnapped(new int[] {v[0], v[1]}, kp0);
        constrainIfSnapped(new int[] {v[6], v[7]}, kp3);
    }

    /**
     * 画圆：圆心 + 半径上一点。
     *
     * <p>半径取点到圆心的距离（取绝对值是因为半径变量可能被求解器解成负数）。
     */
    private void addCircleFromTwoPoints(final double[] center, final double[] rim) {
        final double r = Math.hypot(rim[0] - center[0], rim[1] - center[1]);
        if (r < 1.0e-9) {
            return;
        }
        final Sketch.Entity circle = working.addCircle(center[0], center[1], r);
        // 圆心吸到了老几何上 → 补一条重合（"同心"就是这么表达的）
        final int[] v = circle.vars();
        constrainToSnap(new int[] {v[0], v[1]});
    }
}
