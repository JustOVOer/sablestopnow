package com.ovo.sablestopnow.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.anim.AnimationMath;
import com.ovo.sablestopnow.client.anim.AnimationRender;
import com.ovo.sablestopnow.client.part.ClientPartInstances;
import com.ovo.sablestopnow.client.part.PartPlacement;
import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchClientState;
import com.ovo.sablestopnow.sketch.SketchDof;
import com.ovo.sablestopnow.sketch.SketchSession;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;

import dev.ryanhcode.sable.api.sublevel.ClientSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3d;
import org.joml.Matrix4d;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 在世界里画草图。
 *
 * <h2>坐标怎么来的</h2>
 * 草图存的是**平面内 (u,v)**，平面活在**子结构 plot 局部系**里，所以：
 * {@code (u,v) -> SketchPlane.toLocal -> pose.transformPosition -> 世界 -> 减相机位置}。
 * 最后一步是必须的：MC 的渲染栈在这个阶段用的就是「世界坐标 - 相机坐标」，
 * 这与 {@link SubLevelOutlineRenderer} 画方块线框时完全一致。
 *
 * <h2>两个必须记住的坑（都真踩过）</h2>
 * <ol>
 *   <li><b>{@code entity.vars()} 是变量下标，不是坐标值。</b>
 *       取值必须过 {@code sketch.variable(...)}。直接把下标当坐标用，每条线段都会变成
 *       {@code (n,n+1) -> (n+2,n+3)}，也就是**全都落在 v = u + 1 这条对角线上** ——
 *       表现就是"直线和矩形都成了同一条直线上的线段"。</li>
 *   <li><b>不能用原版 {@code RenderType.lines()}。</b>
 *       自己的类型带 {@code VIEW_OFFSET_Z_LAYERING}（贴在方块面上的草图不会和那个面
 *       z-fighting）并且线宽可调（原版细线在远处几乎看不见）。</li>
 * </ol>
 */
@EventBusSubscriber(modid = SablestopNow.MOD_ID, value = Dist.CLIENT)
public final class SketchRenderer {

    /** 一个按贴图合并的普通实体批次（RenderType 必须只建一次，否则 getBuffer 会新建 builder）。 */
    private record SolidBatch(MultiBufferSource.BufferSource source, VertexConsumer vc) {
    }

    /** 一次实例渲染：实例合成位姿 + 该实例引用的零件定义局部几何。 */
    private record RenderInstance(Pose3dc pose, PartInstance instance,
                                  List<Solid.Placed> placed) {
    }

    /** 圆/圆弧**圆心**的常驻标记色 ✓（与小点区分开 ✓ 见 C-2 用户要求）。 */
    private static final float[] CENTER_COLOR = {0.50f, 0.70f, 1.00f, 1.00f};
    /**
     * 辅助线（构造几何）的颜色 ✓ —— 比实体线暗一档、偏蓝灰 ✓
     * （需求 ①：辅助线必须画成**虚线** ✓ 用户实测"仍然没有画成虚线"✗）
     */
    private static float[] CONSTRUCTION_COLOR = {0.62f, 0.66f, 0.78f, 1.00f};

    /**
     * 画草图时**其它模型**的不透明度 ✓（需求：进入草图时其它模型半透明 10% ✓）。
     * 1.0 = 正常；0.10 = 鬼影 ✓（由 {@link #render} 每帧按"是否在画草图"设置 ✓）
     */
    private static float ghostAlpha = 1.0f;

    private static String lastCsgDiagLogged = "none";

    /** 圆的折线段数。草图阶段够用；精确圆弧是拉伸阶段的事。 */
    private static final int CIRCLE_SEGMENTS = 48;

    /** 关键点标识方框的半边长（平面内格数）。 */
    // 点/关键点的屏幕固定大小统一由 SketchStyle 换算（见 §3.3.4）

    /** 普通草图线的颜色（淡蓝，和选择标记区分开）。 */
    private static float[] IDLE_COLOR = {0.42f, 0.62f, 0.95f};
    /** 正在编辑的那张草图的颜色（亮青，一眼能认出在编辑哪个）。 */
    private static float[] EDITING_COLOR = {0.25f, 0.95f, 0.85f};
    /** 被选中的那个图元的颜色（亮橙，与编辑色、预览色都能区分）。 */
    private static float[] SELECTED_COLOR = {1.0f, 0.55f, 0.15f};
    /** 鼠标**指到**的图元的颜色（亮白）。选中是橙色、悬停是白色，两者一眼分得开。 */
    private static float[] HOVER_COLOR = {1.0f, 1.0f, 1.0f};
    /** 悬停图元的关键点标识（端点/中点/圆心）的颜色。 */
    private static final float[] MARKER_COLOR = {1.0f, 0.95f, 0.45f};
    /** 基准板的颜色（灰蓝，比草图的线暗，不抢视线）。 */
    private static final float[] DATUM_COLOR = {0.45f, 0.50f, 0.62f};
    /** 鼠标下那块基准板的颜色（亮黄，明确告诉玩家"点下去就是它"）。 */
    private static final float[] DATUM_HOVER_COLOR = {0.98f, 0.82f, 0.30f};
    /** 橡皮筋预览线的颜色。 */
    // ★ 用户要求：尺寸显示/预览的线条**像背景网格**那样细而实，**不透明白色** ✓
    private static float[] PREVIEW_COLOR = {1.0f, 1.0f, 1.0f};
    /**
     * 推理虚线颜色（淡青）。
     *
     * <p>与橡皮筋的黄色区分开：橡皮筋是"将画出来的东西"，推理线是"参考方向"，
     * 两者同色会让人以为那整条长线也会被画出来。
     */
    // 推理辅助线（水平/竖直提示）：同样改成不透明白色 ✓
    private static final float[] INFERENCE_COLOR = {1.0f, 1.0f, 1.0f};
    /**
     * 拉伸实体的线框颜色（暖紫）。
     *
     * <p>刻意选一个和草图（青）、基准板（灰蓝）、预览（黄）、悬停（白）都不撞的颜色：
     * 实体是"已经做出来的东西"，必须一眼和正在画的东西区分开。
     */
    private static final float[] SOLID_COLOR = {0.78f, 0.45f, 0.95f};
    /**
     * **完全定义**的图元颜色（暗灰绿）。
     *
     * <p>⚠ SolidWorks 用黑色，是因为它的背景是白的。这里是暗色世界，
     * 照搬黑色会直接看不见 —— 要的是"在视觉上退到后面"这个语义。
     */
    // ★ 用户要求：完全定义的线 = **亮草绿色** ✓
    private static float[] FULLY_DEFINED_COLOR = {0.35f, 1.00f, 0.32f};
    /** **欠定义**的图元颜色（亮蓝）—— 还没被约束钉住，需要玩家注意。 */
    private static final float[] UNDER_DEFINED_COLOR = {0.30f, 0.62f, 1.0f};
    /**
     * 约束**互相矛盾**时的颜色（红）。
     *
     * <p>这时自由度分析会给出误导结果，所以统一标红而不是照常标"完全/欠定义"——
     * 宁可说"我不知道"，也不要标一个假的"已完全定义"。
     */
    private static final float[] CONFLICT_COLOR = {1.0f, 0.32f, 0.30f};

    /** 选中的**约束**所涉及的变量（供图元高亮；每帧由 drawSketch 填）✓ */
    private static final java.util.Set<Integer> CONSTRAINT_HL_VARS = new java.util.HashSet<>();
    /** 约束高亮色（与 HUD 约束图标的选中色一致）✓ */
    private static final float[] CONSTRAINT_HL_COLOR = {1.0f, 0.80f, 0.33f};

    /** 正在编辑的草图 id；由草图 UI 设置。 */
    @Nullable
    private static UUID editingId;

    /** 拖动时被拖图元的**原位置**幽灵（SolidWorks 风格）；null = 没在拖。 */
    @Nullable
    private static SketchSession.DragGhost dragGhost;
    @Nullable
    private static UUID dragGhostSketch;
    /** roll 诊断：每次进草图只打一行日志 ✓ */
    private static boolean rollLogged;

    /** 诊断：每帧"画草图"耗时聚合（1 Hz 打一次，用户反馈卡顿时看这条）✓ */
    private static long perfAccNs;
    private static int perfFrames;
    private static long perfLogMs;
    /** 分段累计（诊断卡顿位置）：网格 / 图元 / 尺寸 / 预览 */
    private static long perfGridNs;
    private static long perfEntNs;
    private static long perfDimNs;
    private static long perfPrevNs;

    private static void perfSketchFrame(final long ns, final long grid, final long ents,
                                        final long dims, final long prev) {
        perfAccNs += ns;
        perfFrames++;
        perfGridNs += grid;
        perfEntNs += ents;
        perfDimNs += dims;
        perfPrevNs += prev;
        final long now = System.currentTimeMillis();
        if (now - perfLogMs < 1000L) {
            return;
        }
        if (perfFrames > 0) {
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[perf] sketchDraw avg={}ms grid={} ent={} dim={} prev={} frames={}",
                    String.format(java.util.Locale.ROOT, "%.2f",
                            perfAccNs / 1.0e6 / perfFrames),
                    String.format(java.util.Locale.ROOT, "%.2f",
                            perfGridNs / 1.0e6 / perfFrames),
                    String.format(java.util.Locale.ROOT, "%.2f",
                            perfEntNs / 1.0e6 / perfFrames),
                    String.format(java.util.Locale.ROOT, "%.2f",
                            perfDimNs / 1.0e6 / perfFrames),
                    String.format(java.util.Locale.ROOT, "%.2f",
                            perfPrevNs / 1.0e6 / perfFrames),
                    perfFrames);
        }
        perfAccNs = 0L;
        perfGridNs = 0L;
        perfEntNs = 0L;
        perfDimNs = 0L;
        perfPrevNs = 0L;
        perfFrames = 0;
        perfLogMs = now;
    }
    /** 正在编辑时鼠标落点的预览位置（平面内坐标）。 */
    @Nullable
    private static double[] previewPoint;

    /**
     * 旋转拉伸**选中的轴**，渲染用。
     *
     * <p>为什么要有它：左栏的轴列表只能给出坐标（{@code (3.0,0.0)→(5.0,4.0)}），
     * 玩家根本认不出那是屏幕上哪条线。把轴画成一条贯穿的高亮线是唯一能说清的办法。
     *
     * <p>⚠ 用 record 而不是 {@code Object[]}（UUID 和 Double 混装）：后者取值全靠
     * 下标加强制转换，写错一个下标不会编译报错，只会在运行时抛 ClassCastException。
     */
    private record AxisHighlight(UUID body, double au, double av, double du, double dv) {
    }

    @Nullable
    private static AxisHighlight revolveAxis;

    private SketchRenderer() {
    }

    /** UI 进入/退出草图编辑时调用。 */
    public static void setEditing(@Nullable final UUID id) {
        editingId = id;
        previewPoint = null;
        if (id == null) {
            clearDragGhost();
        }
    }

    /** 拖动开始：记录幽灵并绑定到当前草图。 */
    public static void setDragGhost(@Nullable final SketchSession.DragGhost ghost,
                                    @Nullable final UUID sketchId) {
        dragGhost = ghost;
        dragGhostSketch = ghost == null ? null : sketchId;
    }

    /** 拖动结束/取消：幽灵立刻消失。 */
    public static void clearDragGhost() {
        dragGhost = null;
        dragGhostSketch = null;
    }

    /** UI 选中一条旋转轴时调用（平面内坐标：点 + 方向）。 */
    public static void setRevolveAxis(@Nullable final UUID bodyId, @Nullable final double[] axis) {
        revolveAxis = (bodyId == null || axis == null || axis.length < 4)
                ? null
                : new AxisHighlight(bodyId, axis[0], axis[1], axis[2], axis[3]);
    }

    public static void clearRevolveAxis() {
        revolveAxis = null;
    }

    /** 鼠标在草图平面上的落点（渲染橡皮筋用）。 */
    public static void setPreviewPoint(final double u, final double v) {
        previewPoint = new double[] {u, v};
    }

    public static void clearPreviewPoint() {
        previewPoint = null;
    }

    @SubscribeEvent
    public static void onRenderLevel(final RenderLevelStageEvent event) {
        closeFrameBuffers(); // 兜底：万一上一帧异常没关 ✓
        // 资源重载监听不一定在启动时覆盖到已加载的材质包；首帧懒加载一次，
        // 这样日志里立刻能看到 OptiFine/Continuity CTM 规则数量。
        com.ovo.sablestopnow.client.OptifineCtm.preload();
        // ★ 全链路追踪：sketch 包不能直接用 LOGGER，统一在这里打出来 ✓
        synchronized (com.ovo.sablestopnow.sketch.Solid.TRACE) {
            if (!com.ovo.sablestopnow.sketch.Solid.TRACE.isEmpty()) {
                for (final String line : com.ovo.sablestopnow.sketch.Solid.TRACE) {
                    com.ovo.sablestopnow.SablestopNow.LOGGER.info("[trace] {}", line);
                }
                com.ovo.sablestopnow.sketch.Solid.TRACE.clear();
            }
        }
        pendingTexts.clear();
        pendingPlaneLabels.clear();
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }
        // 动画矩阵的每帧缓存在这里清（P2 的 Source 用；未安装时是空操作）
        AnimationRender.beginFrame();
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc.level;
        if (level == null) {
            return;
        }
        final boolean partSpace = com.ovo.sablestopnow.client.part.ClientPartEditContext.isPartSpace();
        final UUID partSpaceDef = com.ovo.sablestopnow.client.part.ClientPartEditContext.activeDefinition();
        final UUID editingDef = partSpaceDef;
        final List<Sketch> sketches = partSpace
                ? (partSpaceDef == null ? List.of() : SketchClientState.ofPart(partSpaceDef))
                : SketchClientState.current(level);
        // 实体也在这里画：它和草图共用同一套「plot 局部 → 相机相对世界」变换和同一个
        // RenderType/批次。另起一个渲染器就要把变换再写一份（一定会漂移），
        // 还要各自 endBatch（同一个 buffer 被两队各自 flush 会互相截断）。
        final List<Solid.Placed> solids = partSpace
                ? (partSpaceDef == null ? List.<Solid.Placed>of()
                        : SolidClientState.placedOfPart(level, partSpaceDef))
                : SolidClientState.placed(level);
        // ★ 只有**真的在编辑草图**才虚化模型、关掉模型面拾取 ✓（选基准面阶段不虚化 ✓）
        final boolean sketching = SketchClient.editing();
        // ★ 正交兼容：进出草图的那一帧切正交（SolidWorks 式），退出时恢复玩家原设置 ✓
        OrthoCompat.onFrame(sketching);
        // ★ bug 15 自愈：退出草图后 editingId 若还留着（工具切换等路径漏清），
        //   这张草图会一直被当成“工作草图” ⇒ 完全定义绿/辅助线虚线常驻 ✗
        if (!sketching && editingId != null) {
            editingId = null;
        }
        // ★ item 2：每帧从配置刷新颜色（8 次解析，开销可忽略）✓
        reloadColors();
        // ★ 草图线宽/点/箭头/文字：每帧把 worldPerPixel 注入 SketchStyle。
        //   这里只做 px→world 换算，几何仍然在世界空间画；缩放只改变长度。
        final double wpp = com.ovo.sablestopnow.client.model.ModelCamera.worldPerPixel(mc);
        SketchStyle.beginFrame(wpp);
        // ★ 模型视图：只有**模型模式**才需要面/棱/点的悬停拾取 ✓
        //   以前普通游戏里也每帧构建所有实体的 Features 特征图（大模型/40k 多边形
        //   镜像体在进世界时就会被完整分桶合并 ⇒ 加载明显变慢、平时也占 CPU）。
        //   模型模式的按钮/树/草图都在 ModelMode 内，普通游戏不需要这份数据。
        if (!sketching && com.ovo.sablestopnow.client.model.ModelMode.isOn()) {
            com.ovo.sablestopnow.client.model.FeatureHover.update(mc);
            com.ovo.sablestopnow.client.model.PlanePick.update(mc);
        } else {
            com.ovo.sablestopnow.client.model.FeatureHover.clear();
            com.ovo.sablestopnow.client.model.PlanePick.clear();
        }
        // ★ 需求：进入草图时**其它模型半透明 10%** ✓
        ghostAlpha = sketching ? 0.10f : 1.0f;
        final float baseGhostAlpha = ghostAlpha;
        // 切割 CSG 诊断（只在变化时打一次 ✓）
        final String csgDiag = com.ovo.sablestopnow.sketch.Solid.lastCsgDiag;
        if (!csgDiag.equals(lastCsgDiagLogged)) {
            lastCsgDiagLogged = csgDiag;
            com.ovo.sablestopnow.SablestopNow.LOGGER.info("[solid-csg] {}", csgDiag);
        }
        // 不能因为「没有草图」就提前返回：选面阶段恰恰是一张草图都还没有的时候，
        // 那三块基准板必须画出来，否则玩家看不到该点哪里。
        final List<PartInstance> assemblyPreviews = partSpace ? List.of()
                : com.ovo.sablestopnow.client.part.AssemblyUi.previewInstances();
        if (sketches.isEmpty() && !SketchClient.active() && solids.isEmpty()
                && !PartPlacement.active() && assemblyPreviews.isEmpty() && !partSpace) {
            return;
        }
        final Map<UUID, ClientSubLevel> byId = new HashMap<>();
        if (!partSpace) {
            if (!(SubLevelContainer.getContainer(level) instanceof final ClientSubLevelContainer container)) {
                return;
            }
            for (final ClientSubLevel sub : container.getAllSubLevels()) {
                byId.put(sub.getUniqueId(), sub);
            }
        }
        // P2：按“物理结构 → 零件实例 → 定义几何”渲染；实例变换只进入合成位姿，不重跑 CSG。
        // P3 零件空间：不用真实结构，定义几何直接以恒等位姿渲染。
        final Map<UUID, InstanceTransform> matePreviews =
                com.ovo.sablestopnow.client.part.AssemblyMateUi.previewTransforms();
        final List<RenderInstance> renderInstances = new ArrayList<>();
        if (partSpace) {
            if (partSpaceDef != null) {
                final PartInstance virtual = new PartInstance(partSpaceDef, partSpaceDef,
                        partSpaceDef, 1, "part-space", com.ovo.sablestopnow.part.InstanceTransform.IDENTITY,
                        true, false, false, false, null, 0);
                final Pose3dc ipose = SketchClient.poseForRenderBody(null);
                if (ipose != null) {
                    renderInstances.add(new RenderInstance(ipose, virtual, solids));
                }
            }
        } else {
            final ClientSubLevelContainer container =
                    (ClientSubLevelContainer) SubLevelContainer.getContainer(level);
            for (final ClientSubLevel sub : container.getAllSubLevels()) {
                if (sub.isRemoved() || sub.renderPose() == null) {
                    continue;
                }
                for (final PartInstance rawInstance
                        : ClientPartInstances.renderableOfBody(level, sub.getUniqueId())) {
                    final com.ovo.sablestopnow.part.InstanceTransform dragPreview =
                            com.ovo.sablestopnow.client.model.ModelInput.dragPreviewFor(rawInstance.id());
                    final com.ovo.sablestopnow.part.InstanceTransform matePreview =
                            matePreviews.get(rawInstance.id());
                    final com.ovo.sablestopnow.part.InstanceTransform renderTransform =
                            dragPreview != null ? dragPreview
                            : matePreview != null ? matePreview
                            : com.ovo.sablestopnow.client.part.PartMotionAnimator
                                    .override(rawInstance.id(), rawInstance.transform());
                    final PartInstance instance = renderTransform == null
                            || renderTransform == rawInstance.transform() ? rawInstance
                            : rawInstance.withTransform(renderTransform);
                    final Pose3dc ipose = ClientPartInstances.pose(sub, instance);
                    if (ipose == null) {
                        continue;
                    }
                    renderInstances.add(new RenderInstance(ipose, instance,
                            SolidClientState.placedOfPart(level, instance.partId())));
                }
            }
            // P4：快捷放置预览实例（不写存档；按暂定实例变换与定义几何渲染）。
            if (PartPlacement.active()) {
                final PartInstance preview = PartPlacement.previewInstance();
                final UUID pbody = PartPlacement.hoverBodyId();
                final ClientSubLevel psub = pbody == null ? null : byId.get(pbody);
                if (preview != null && psub != null && psub.renderPose() != null) {
                    final Pose3dc ppose = ClientPartInstances.pose(psub, preview);
                    if (ppose != null) {
                        renderInstances.add(new RenderInstance(ppose, preview,
                                SolidClientState.placedOfPart(level, preview.partId())));
                    }
                }
            }
            // P4：克隆/阵列/镜像参数预览（不落盘；半透明显示当前参数的结果）。
            if (!assemblyPreviews.isEmpty()) {
                final ClientSubLevel psub = byId.get(
                        com.ovo.sablestopnow.client.model.ModelMode.selectedModel());
                if (psub != null && psub.renderPose() != null) {
                    for (final PartInstance preview : assemblyPreviews) {
                        final Pose3dc ppose = ClientPartInstances.pose(psub, preview);
                        if (ppose != null) {
                            renderInstances.add(new RenderInstance(ppose, preview,
                                    SolidClientState.placedOfPart(level, preview.partId())));
                        }
                    }
                }
            }
        }

        final Camera camera = event.getCamera();
        final Vec3 cameraPos = camera.getPosition();
        final PoseStack poseStack = event.getPoseStack();
        final PoseStack.Pose pose = poseStack.last();
        // 体素碰撞体实验的**可见参照**（用户定的规矩：测试物体必须有描边）。
        // 装置本身是纯碰撞体、不可渲染，所以在这里给它画线框。
        drawVoxelDebugOutline(byId, pose, cameraPos);
        final MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        // ★ 需求：**草图状态下，草图的渲染优先级高于模型** ✓
        //   做法：编辑草图时用"关闭深度测试"的线类型 ⇒ 线永远画在模型之上 ✓
        // ★ 修实测"正视竖直面时草图的水平线看不见"✗：
        //   草图的线**正好贴在模型表面上** ⇒ 深度值几乎相等 ⇒ 随视角时有时无（z-fighting）✗
        //   ⇒ 草图线**一律**用 NO_DEPTH_TEST 的类型（本来就是要看得见的东西 ✓）
        // ★ 再修"侧视时所有水平线都看不见"✗：ON_TOP 带 `VIEW_OFFSET_Z_LAYERING`
        //   （clip 空间的深度偏移）⇒ 线几乎与视线平行时会被推出近平面 ⇒ **整条被裁掉** ✗
        //   ⇒ 改用 FLAT：NO_DEPTH_TEST + **不做 clip 空间偏移** ✓
        final net.minecraft.client.renderer.RenderType sketchLineType =
                ModRenderTypes.SKETCH_LINES_FLAT;
        final VertexConsumer vc = buffers.getBuffer(sketchLineType);
        // ★ 用户要求：**所有草图线条都改成 3D 线条（和背景网格同一种呈现）** ✓
        //   做法：草图统一画进一个 **QUADS** 缓冲（RenderType 与网格相同），
        //   而每个"线"都是相机空间里展开的细长四边形（见 line(...) 的新实现）✓
        //   实体线框仍用原来的 LINES 缓冲（它们不属于"草图线条"✓ 也不该变粗 ✓）
        final MultiBufferSource.BufferSource sketchQuadBuf =
                immediate(1 << 18);
        final VertexConsumer vcq = sketchQuadBuf.getBuffer(
                ModRenderTypes.SKETCH_LINES_QUADS_FLAT);

        int drawn = 0;
        int textured = 0;
        int debugLines = 0;
        // ⚠ **新增的两条管线必须各有独立的缓冲源，不能从 buffers 里再取 RenderType。**
        // 曾经在这里从同一个 buffers 取了 SKETCH_LINES / SOLID_TEXTURED / LINES_NO_DEPTH 三种，
        // 结果**客户端直接崩**：`BufferBuilder.ensureBuilding` 抛 "Not building!" ——
        // 从 BufferSource 取一个新 RenderType 会让之前那个 builder 结束掉，
        // 于是上面那个 vc 在第一次写顶点时就失效了（崩在 line(...) 里）。
        // 独立的 immediate 源互不影响，且各自 endBatch 一次，边界清楚。
        final MultiBufferSource.BufferSource texBuf =
                immediate(1 << 16);
        final VertexConsumer vcTex = texBuf.getBuffer(ModRenderTypes.SOLID_TEXTURED);
        // F3 调试屏打开时，额外把**碰撞盒**描出来（无深度，免得被方块挡住）。
        // 碰撞盒是看不见的，而"手感不对"十有八九是盒子与几何不一致 —— 没有可视化只能靠猜。
        final boolean debugBoxes = mc.getDebugOverlay().showDebugScreen();
        final MultiBufferSource.BufferSource dbgBuf = debugBoxes
                ? immediate(1 << 16)
                : null;
        final VertexConsumer vcDebug = dbgBuf == null
                ? null : dbgBuf.getBuffer(ModRenderTypes.LINES_NO_DEPTH);
        // ★ P1.5：相同 REPEAT 贴图的普通不透明实体会共用 buffer，最后统一 endBatch。
        //   带 CTM 边框/半透明 ghost 的实体仍走各自的 buffer（边框必须在它自己的实体之后提交）。
        final Map<net.minecraft.resources.ResourceLocation, SolidBatch> solidBatches = new HashMap<>();
        // 拉伸实体：从**轮廓**生成的棱柱线框（不是碰撞用的盒分解 —— 那会让圆看起来像一堆方块）。
        for (final RenderInstance ri : renderInstances) {
            final Pose3dc sPose = ri.pose();
            // 实例半透明/显隐只影响渲染（可见实例已由 renderableOfBody 过滤）。
            // P3 世界内编辑：非当前编辑定义的实例按半透明鬼影处理（仅渲染）。
            final boolean ghostOther = com.ovo.sablestopnow.client.part.ClientPartEditContext.isWorldInPlace()
                    && editingDef != null
                    && !ri.instance().partId().equals(editingDef);
            final boolean previewing = PartPlacement.isPreviewInstance(ri.instance().id());
            final boolean matePreviewing = com.ovo.sablestopnow.client.part.AssemblyMateUi
                    .isPreviewActive(ri.instance().id());
            ghostAlpha = previewing
                    ? Math.min(baseGhostAlpha, 0.75f)
                    : matePreviewing
                            ? Math.min(baseGhostAlpha, 0.72f)
                            : ghostOther
                                    ? Math.min(baseGhostAlpha, 0.35f)
                                    : ri.instance().translucent()
                                            ? Math.min(baseGhostAlpha, 0.5f) : baseGhostAlpha;
            for (final Solid.Placed placed : ri.placed()) {
            // ★ 用户要求：编辑草图时，**这张草图对应的拉伸要隐藏** ✓
            //   （其它模型半透明 10% ✓；自己那个体挡住视线就没法画了 ✗）
            if (sketching && editingId != null && editingId.equals(placed.solid().sketchId())) {
                continue;
            }
            // 贴图：先按方块 id 取三张 sprite 子矩形（带缓存），取不到就只画线框。
            final com.ovo.sablestopnow.sketch.SolidAppearance look = placed.solid().appearance();
            final SolidTextureCache.Faces faces = look.hasTexture()
                    ? SolidTextureCache.resolve(look.blockId()) : null;
            if (faces != null && !placed.mesh().isEmpty() && placed.planeNormal() != null) {
                final boolean hasConnected =
                        com.ovo.sablestopnow.client.RepeatTextureCache
                                .hasConnectedVariant(look.blockId());
                final com.ovo.sablestopnow.client.RepeatTextureCache.Connected ctm =
                        (look.connected() || hasConnected)
                                ? com.ovo.sablestopnow.client.RepeatTextureCache.connected(
                                        look.blockId())
                                : null;
                // ★ Create 的 _connected.png 优先；没有 Create 资源时再走
                //   OptiFine/Continuity CTM 材质包格式（格式兼容，不依赖 CTM mod）。
                final com.ovo.sablestopnow.client.OptifineCtm.Border packCtm =
                        ctm == null ? com.ovo.sablestopnow.client.OptifineCtm.border(
                                look.blockId()) : null;
                // 阶段一：有 _connected 连接的材质自动用无边框底图填充；
                // 显式勾选“连接纹理”也走同一条路。边框仍然不画。
                final SolidTextureCache.Faces renderFaces = faces;
                // ⚠ **REPEAT 贴图路线**下每个实体可能是**不同的**贴图（不同方块）。
                //   普通不透明实体按贴图共用一个 buffer（P1.5）；
                //   带 CTM 边框/半透明 ghost 的实体仍用各自的 immediate 源，
                //   因为边框必须在它自己的实体之后提交。
                final net.minecraft.resources.ResourceLocation repeatTex = ctm != null
                        ? ctm.base()
                        : packCtm != null
                                ? packCtm.base()
                                : com.ovo.sablestopnow.client.RepeatTextureCache.of(look.blockId());
                if (repeatTex != null) {
                    final boolean needsBorder = CTM_BORDERS_ENABLED
                            && (ctm != null || packCtm != null || look.connected());
                    final boolean canBatch = ghostAlpha >= 1.0f && !needsBorder;
                    final MultiBufferSource.BufferSource own;
                    final VertexConsumer vcRepeat;
                    if (canBatch) {
                        final SolidBatch batch = solidBatches.computeIfAbsent(repeatTex, t -> {
                            final MultiBufferSource.BufferSource source = immediate(1 << 16);
                            final net.minecraft.client.renderer.RenderType type =
                                    net.minecraft.client.renderer.RenderType.entityCutout(t);
                            return new SolidBatch(source, source.getBuffer(type));
                        });
                        own = batch.source();
                        vcRepeat = batch.vc();
                    } else {
                        // 先把已经攒着的普通实体提交掉，保证边框/半透明仍在正确顺序上。
                        flushSolidBatches(solidBatches);
                        own = immediate(1 << 16);
                        vcRepeat = own.getBuffer(
                                ghostAlpha < 1.0f
                                        ? net.minecraft.client.renderer.RenderType.entityTranslucent(repeatTex)
                                        : net.minecraft.client.renderer.RenderType.entityCutout(repeatTex));
                    }
                    textured += drawTexturedSolid(vcRepeat, pose, cameraPos, sPose,
                            ri.instance().id(), placed, renderFaces,
                            look.blocksPerTile(), repeatTex);
                    if (needsBorder) {
                        if (ctm != null) {
                            // ★ 上/下边与左/右边用**两张不同的边框带贴图**：
                            //   整圈 ring 的转角像素会跟着每条边重复，看起来一段一个拐角。
                            final MultiBufferSource.BufferSource bufH = immediate(1 << 16);
                            final MultiBufferSource.BufferSource bufV = immediate(1 << 16);
                            final VertexConsumer vcBorderH = bufH.getBuffer(
                                    net.minecraft.client.renderer.RenderType.entityCutoutNoCull(
                                            ctm.bandH()));
                            final VertexConsumer vcBorderV = bufV.getBuffer(
                                    net.minecraft.client.renderer.RenderType.entityCutoutNoCull(
                                            ctm.bandV()));
                            drawTextureBorder(vcBorderH, vcBorderV, pose, cameraPos, sPose,
                                    ri.instance().id(), placed,
                                    faces, ctm.border(), look.blocksPerTile(),
                                    ctm.borderU(), ctm.borderV());
                            bufH.endBatch();
                            bufV.endBatch();
                        } else if (packCtm != null) {
                            final MultiBufferSource.BufferSource borderBuf = immediate(1 << 16);
                            final VertexConsumer vcBorder = borderBuf.getBuffer(
                                    net.minecraft.client.renderer.RenderType.entityCutoutNoCull(
                                            packCtm.border()));
                            drawTextureBorder(vcBorder, vcBorder, pose, cameraPos, sPose,
                                    ri.instance().id(), placed,
                                    faces, packCtm.border(), look.blocksPerTile(),
                                    packCtm.borderU(), packCtm.borderV());
                            borderBuf.endBatch();
                        } else {
                            drawTextureBorder(vcRepeat, vcRepeat, pose, cameraPos, sPose,
                                    ri.instance().id(), placed,
                                    faces, null, look.blocksPerTile(), 0.0625f, 0.0625f);
                        }
                    }
                    if (!canBatch) {
                        own.endBatch();
                    }
                } else {
                    textured += drawTexturedSolid(vcTex, pose, cameraPos, sPose,
                            ri.instance().id(), placed, renderFaces,
                            look.blocksPerTile(), null);
                    if (CTM_BORDERS_ENABLED
                            && (ctm != null || packCtm != null || look.connected())) {
                        drawTextureBorder(vcTex, vcTex, pose, cameraPos, sPose,
                                ri.instance().id(), placed, faces,
                                null, look.blocksPerTile(), 0.0625f, 0.0625f);
                    }
                }
            }
            if (vcDebug != null) {
                debugLines += drawCollisionBoxes(vcDebug, pose, cameraPos, sPose,
                        ri.instance().id(), placed, sketches, DEBUG_BOX_COLOR);
            }
            // ⚠ **有贴图时就不画线框**（用户 2026-10 的要求：方便观察贴图是否成功）。
            //   线框压在贴图上会让人看不清"到底贴上没有、贴得对不对"。
            //   调试用的 F3 碰撞盒是另一条独立管线（LINES_NO_DEPTH），不受影响 ——
            //   需要看形状时按 F3 仍然能看到。
            if (!placed.solid().appearance().hasTexture()) {
                // 无贴图线框走的是无深度测试的独立管线；先把前面的贴图批次提交，
                // 保持“后画的线压在模型上”的既有顺序。
                flushSolidBatches(solidBatches);
                for (final Vector3d[] seg : placed.edges()) {
                    // 动画：线段用中点所在分量的矩阵（一条线不会跨两个分量）
                    final Matrix4d segAnim = AnimationRender.forPoint(ri.instance().id(), placed,
                            (seg[0].x + seg[1].x) * 0.5,
                            (seg[0].y + seg[1].y) * 0.5,
                            (seg[0].z + seg[1].z) * 0.5);
                    final Vector3d a = segAnim == null ? seg[0]
                            : segAnim.transformPosition(new Vector3d(seg[0]));
                    final Vector3d b = segAnim == null ? seg[1]
                            : segAnim.transformPosition(new Vector3d(seg[1]));
                    // ★ 需求：画草图时其它模型**半透明 10%** ✓
                    lineA(vc, pose, world(cameraPos, sPose, a),
                            world(cameraPos, sPose, b), SOLID_COLOR, ghostAlpha);
                    drawn++;
                }
            }
            }
        }
        ghostAlpha = baseGhostAlpha;
        // P4：放置预览的法线箭头 + 实例局部三轴（让 Q/E/R 旋转结果可见）。
        if (!partSpace && PartPlacement.active() && PartPlacement.hasValidHit()) {
            drawn += drawPlacementGuides(vcq, pose, cameraPos, byId);
        }
        // P3.1：零件编辑空间显示原点与 XYZ 坐标轴。
        if (partSpace) {
            drawn += drawPartSpaceAxes(vcq, pose, cameraPos, partSpaceDef);
        }
        // 文字特征：贴在面上的多行文字（不是材料，单独画）
        // ⚠ 必须在实体批次 `texBuf.endBatch()` **之后**再画：否则文字先提交、
        // 模型后提交，深度上会被模型盖住（用户实测“文字仍被遮挡”）。
        // ★ P1.5：先把按贴图合批的普通实体全部提交，再提交文字/调试线。
        flushSolidBatches(solidBatches);
        texBuf.endBatch();
        if (dbgBuf != null) {
            dbgBuf.endBatch();
        }
        drawn += drawTextFeatures(pose, cameraPos, level, renderInstances);
        // 两条独立管线各自收尾（它们用的是自己的 immediate 源，不会和上面的 buffers 互相影响）
        // ★ 用户要求：草图视图不再渲染基准面（编辑/选面阶段都隐藏）。
        //   基准面拾取仍由 PlanePick 工作，不依赖这里画出来的框。
        // ⚠ 正在编辑的那张草图是**独立对象**（SketchMode.working），**不在 SketchClientState 里** ——
        // 它要等「完成 -> 发服务端 -> 同步回来」才会进客户端镜像。
        // 不在这里单独画一次的话，编辑期间画的图元根本不显示，
        // 表现为「画的线要退出草图才出现」（用户实测反馈）。
        final Sketch working = sketching ? SketchClient.mode().working() : null;
        // ★ roll：编辑草图且**正视于草图平面**时，让结构 v 轴在屏幕上朝上（网格横竖平）；
        //   一旦转开视角立刻归零 ⇒ 旋转手感保持正常（用户要求）。
        final UUID workingRenderBody = SketchClient.mode().session() == null
                ? (working == null ? null : working.body())
                : SketchClient.mode().session().renderBody();
        final Pose3dc workingPose = working == null ? null
                : SketchClient.poseForRenderBody(workingRenderBody);
        if (sketching && working != null && working.plane() != null
                && workingPose != null) {
            final org.joml.Vector3d rn = worldAxisFromPose(workingPose,
                    new org.joml.Vector3d(working.plane().normal()));
            final org.joml.Vector3d rv = worldAxisFromPose(workingPose,
                    new org.joml.Vector3d(working.plane().axisV()));
            // ★ 门限用**目标**视线：缓动中也不该把 roll 关掉（否则要等相机转到位才生效）✓
            final Vec3 look = com.ovo.sablestopnow.client.model.ModelCamera.goalLook();
            final double faceOn = -(look.x * rn.x + look.y * rn.y + look.z * rn.z);
            // 诊断：每次进草图只打一行，告诉我们门限实际看到了什么（用户反馈用）
            if (!rollLogged && faceOn > 0.5) {
                rollLogged = true;
                com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                        "[roll] faceOn={} n=({},{},{}) v=({},{},{})",
                        String.format(java.util.Locale.ROOT, "%.4f", faceOn),
                        String.format(java.util.Locale.ROOT, "%.3f", rn.x),
                        String.format(java.util.Locale.ROOT, "%.3f", rn.y),
                        String.format(java.util.Locale.ROOT, "%.3f", rn.z),
                        String.format(java.util.Locale.ROOT, "%.3f", rv.x),
                        String.format(java.util.Locale.ROOT, "%.3f", rv.y),
                        String.format(java.util.Locale.ROOT, "%.3f", rv.z));
            }
            if (faceOn > 0.995) {
                com.ovo.sablestopnow.client.model.ModelCamera.alignRollForUp(rn, rv);
            } else {
                com.ovo.sablestopnow.client.model.ModelCamera.alignRoll(0.0f);
            }
        } else if (!sketching) {
            rollLogged = false;
            com.ovo.sablestopnow.client.model.ModelCamera.alignRoll(0.0f);
        }
        if (working != null) {
            final Pose3dc wpose = workingPose;
            if (wpose != null) {
                // ★ 草图线宽只在**画草图内容**时生效；画完恢复，避免污染基准面/其它图元 ✓
                final long perfT0 = System.nanoTime();
                final double prevBar = barScale;
                barScale = 1.0; // 悬停加粗的基准倍率；不再承担缩放补偿
                // ★ 需求 ②：**常驻背景网格** ✓ 必须先画（在图元下面）✓
                //   独立缓冲源：从同一个 BufferSource 取第二个 RenderType 会结束掉前一个 builder ✓
                final MultiBufferSource.BufferSource gridBuf =
                        immediate(1 << 16);
                final VertexConsumer vcGrid = gridBuf.getBuffer(ModRenderTypes.SKETCH_GRID);
                drawSketchGrid(vcGrid, pose, cameraPos, wpose, working);
                gridBuf.endBatch();
                final long tGrid = System.nanoTime() - perfT0;
                final long e0 = System.nanoTime();
                drawn += drawSketch(vcq, pose, cameraPos, wpose, working, EDITING_COLOR);
                final long tEnt = System.nanoTime() - e0;
                // ★ 智能尺寸的**3D 预览**（和草图线同一套 quadLine，不再用 HUD 像素）✓
                final long p0 = System.nanoTime();
                drawn += drawSmartPreview3D(vcq, pose, cameraPos, wpose, working);
                final long tPrev = System.nanoTime() - p0;
                // ★ bug ⑤：文字改到**最后**画（见方法尾部 pendingTexts），避免被后画的内容盖住
                pendingTexts.add(new Object[] {working, wpose, pose, cameraPos});
                final long d0 = System.nanoTime();
                drawn += drawDimensions3D(vcq, pose, cameraPos, wpose, working);
                final long tDim = System.nanoTime() - d0;
                // 旋转轴的高亮画在草图之后：它是"参考"，被图元压住就白画了
                drawn += drawRevolveAxis(vcq, pose, cameraPos, wpose, working);
                // 吸附生效时在**吸附到的那个关键点**上打标记。
                // 只高亮被指的图元是不够的：玩家把光标放在离端点 0.1 格的地方，
                // 预览会跳到端点上，但他看不出"为什么线头跑到那儿去了"。
                final SketchSession.KeyPoint snap = SketchClient.mode().snapAt();
                if (snap != null) {
                    drawn += marker(vcq, pose, cameraPos, wpose, working, snap.u(), snap.v());
                }
                if (previewPoint != null) {
                    drawPreview(vcq, pose, cameraPos, wpose, working);
                }
                barScale = prevBar;
                perfSketchFrame(System.nanoTime() - perfT0, tGrid, tEnt, tDim, tPrev);
            }
        }
        // 零件编辑空间没有世界/模型面可点：选基准面阶段必须显示三块基准板。
        if (partSpace && SketchClient.mode().stage()
                == com.ovo.sablestopnow.sketch.SketchSession.Stage.CHOOSING_PLANE) {
            drawn += drawDatumPlanes(vcq, pose, cameraPos, byId);
        }
        // ★★ bug 15（真正的问题）：被特征**吸收**掉的草图，退出编辑后**不该再画曲线**。
        //   草图线（无论什么颜色）永远叠在实体上就是“常驻显示”（用户实测）。
        //   SolidWorks 的约定一样：草图被特征用掉后就隐起来，改它要展开特征或进草图。
        //   还没被任何特征用掉的**自由草图**仍然画（它是唯一的可见载体）。
        //   文字/尺寸标注仍然常驻（早前的需求），这里只隐藏**曲线**。
        final java.util.Set<java.util.UUID> sketchUsed = new java.util.HashSet<>();
        for (final Solid.Placed p : solids) {
            final Solid sd = p.solid();
            if (sd.shape() instanceof Solid.Shape.Plane
                    || sd.shape() instanceof Solid.Shape.Fillet
                    || sd.shape() instanceof Solid.Shape.Mirror
                    || sd.shape() instanceof Solid.Shape.Pattern
                    || sd.shape() instanceof Solid.Shape.Clone) {
                continue; // 派生视图，不代表“草图被吸收”
            }
            if (sd.sketchId() != null) {
                sketchUsed.add(sd.sketchId());
            }
        }
        for (final Sketch sketch : sketches) {
            // 同一张草图的"工作副本"已经在上面画过了，别再画一遍（会重影）
            if (working != null && sketch.id().equals(working.id())) {
                continue;
            }
            final Pose3dc subPose;
            if (partSpace) {
                subPose = SketchClient.poseForRenderBody(null);
            } else {
                final UUID renderBody = SketchClient.renderBodyForPart(sketch.body());
                // R6-3：世界内编辑零件时，零件几何在定义局部系、实例变换才把零件放到
                // 结构里；这里必须用合成位姿（含实例变换），否则草图预览会画到 0 附近。
                subPose = SketchClient.poseForRenderBody(renderBody);
            }
            if (subPose == null) {
                // 结构还没同步过来（或已经没了）——跳过，不要在这里把它当作"结构已删除"
                continue;
            }
            final boolean editing = editingId != null && editingId.equals(sketch.id());
            final float[] color = editing ? EDITING_COLOR : IDLE_COLOR;
            // ★ 用户要求：选中未吸收草图进入拉伸/切割时，要能看见这张草图。
            //   退出编辑后草图默认隐藏（避免常驻重影），这里只对当前拉伸/切割源例外。
            final boolean extrudeSource = com.ovo.sablestopnow.client.model.ModelTools.EXTRUDE
                    .equals(com.ovo.sablestopnow.client.model.ModelMode.tool())
                    && sketch.id().equals(com.ovo.sablestopnow.client.model.ModelUi.extrudeSourceId());
            if (extrudeSource && !sketchUsed.contains(sketch.id())) {
                final float[] sourceColor = {1.00f, 0.72f, 0.20f};
                drawn += drawSketch(vcq, pose, cameraPos, subPose, sketch, sourceColor);
                drawn += drawRevolveAxis(vcq, pose, cameraPos, subPose, sketch);
            }
            // ★★ 用户要求（2026-10）：**草图只在编辑时显示** —— 退出编辑后不画曲线，
            //   否则不论什么颜色，草图线都会一直叠在实体上（"常驻显示"）。
            //   文字/尺寸标注仍然常驻（早前明确要求"退出草图后文字也要常驻"）。
            //   （此前按"是否被特征吸收"区分的规则已作废：自由草图也一样隐藏。）
              // item 3: 退出草图后文字也要常驻（之前只在 working 副本上画）
              drawn += drawSketchTexts(pose, cameraPos, subPose, sketch);
            if (editing && previewPoint != null) {
                drawPreview(vcq, pose, cameraPos, subPose, sketch);
            }
        }
        // 连接纹理边框现在直接贴在有纹理的实体边缘上（drawTextureBorder），
        // 不再额外画一圈深灰色几何线。
        // ★ item 7：**基准面特征**画成半透明面片 + 描边 ✓
        // ★ 基准面特征在 placeAll 里被跳过（不是材料）⇒ 不能从 placed 里找，
        //   必须从**全部实体**里找，否则"创建了但看不见"（用户实测）✓
        if (!com.ovo.sablestopnow.client.SketchClient.active()) {
        for (final RenderInstance ri : renderInstances) {
            for (final Solid planeSolid : SolidClientState.ofPart(ri.instance().partId())) {
                if (!(planeSolid.shape() instanceof final Solid.Shape.Plane plane)) {
                    continue;
                }
                drawn += drawPlaneFeature(vcq, pose, cameraPos, ri.pose(), plane, planeSolid.id());
                pendingPlaneLabels.add(new Object[] {ri.pose(), plane, planeSolid.id()});
            }
        }
        }
        // ★ item 6：**树行悬停 ⇒ 高亮对应特征** ✓（橙色描边，不改选择集）
        if (!sketching && (com.ovo.sablestopnow.client.model.FeatureHighlight.id() != null
                || com.ovo.sablestopnow.client.model.ModelUi.selectedSolid() != null)) {
            final java.util.UUID hl = com.ovo.sablestopnow.client.model.FeatureHighlight.id() != null
                    ? com.ovo.sablestopnow.client.model.FeatureHighlight.id()
                    : com.ovo.sablestopnow.client.model.ModelUi.selectedSolid();
            final float[] hot = {1.00f, 0.48f, 0.10f};
            boolean highlighted = false;
            for (final RenderInstance ri : renderInstances) {
                for (final Solid.Placed placed : ri.placed()) {
                    if (hl == null || !hl.equals(placed.solid().id())) {
                        continue;
                    }
                    highlighted = true;
                    final Pose3dc hp = ri.pose();
                    final Vector3d hn = placed.planeNormal();
                    if (hn != null) {
                        final org.joml.Vector3d w = hp.transformPosition(hn, new org.joml.Vector3d());
                        final Vec3 up = new Vec3(w.x, w.y, w.z);
                        quadUp = up.lengthSqr() < 1.0e-9 ? new Vec3(0, 1, 0) : up.normalize();
                    }
                    for (final Vector3d[] e : placed.edges()) {
                        quadLine(vcq, pose, world(cameraPos, hp, e[0]), world(cameraPos, hp, e[1]),
                                hot);
                        drawn++;
                    }
                }
            }
            // 切割/圆角本身不产生 Placed（它们只参与布尔），所以树行悬停时
            // 单独画出它们的切割体/圆角盒线框，否则右边栏点它们没有任何高亮。
            if (!highlighted) {
                final Solid hs = SolidClientState.byId(level, hl);
                if (hs != null) {
                    for (final RenderInstance ri : renderInstances) {
                        if (!ri.instance().partId().equals(hs.body())) {
                            continue;
                        }
                        final Pose3dc hp = ri.pose();
                        for (final Vector3d[] e : featureHighlightEdges(hs, level, sketches)) {
                            quadLine(vcq, pose, world(cameraPos, hp, e[0]),
                                    world(cameraPos, hp, e[1]), hot);
                            drawn++;
                        }
                    }
                }
            }
        }
        // ★ item 5：**模型操作的黄色线框预览** ✓（拉伸/切割/旋转/…）
        // R6-3：世界内编辑零件时预览的 owner 是零件定义 id（不再等于物理结构 id），
        // 必须先用合成位姿解析出实例在结构里的位置，否则线框预览整个不显示。
        if (com.ovo.sablestopnow.client.model.FeaturePreview.active()) {
            final UUID fpb = com.ovo.sablestopnow.client.model.FeaturePreview.body();
            Pose3dc previewPose = null;
            if (fpb != null) {
                if (partSpace) {
                    if (fpb.equals(partSpaceDef)) {
                        previewPose = SketchClient.poseForRenderBody(null);
                    }
                } else {
                    final ClientSubLevel fbp = byId.get(fpb);
                    if (fbp != null) {
                        previewPose = fbp.renderPose();
                    } else {
                        final UUID renderBody = SketchClient.renderBodyForPart(fpb);
                        if (renderBody != null) {
                            previewPose = SketchClient.poseForRenderBody(renderBody);
                        }
                    }
                }
            }
            if (previewPose != null) {
                drawn += drawFeaturePreviewPose(vcq, pose, cameraPos, previewPose);
            }
        }
        // ★ 需求：模型视图下 **面 / 棱 / 点** 的悬停预览 ✓
        if (!sketching) {
            final com.ovo.sablestopnow.client.model.FeatureHover.Hit fh =
                    com.ovo.sablestopnow.client.model.FeatureHover.get();
            // 配合选元素期间由 AssemblyMateRenderer 统一高亮当前候选/已选元素，
            // 不再叠加模型悬停高亮（否则会同时高亮模型和结构方块，用户反馈 R5-4）。
            final boolean matePicking =
                    com.ovo.sablestopnow.client.part.AssemblyMateUi.active();
            // 鼠标在基准面方框上时不要再高亮后面的模型面（用户实测“同时选到”）
            if (!matePicking && fh != null
                    && com.ovo.sablestopnow.client.model.PlanePick.hovered() == null) {
                drawn += drawFeatureHighlight(pose, cameraPos, fh);
            }
        }
        // 配合高亮必须在零件实体批次提交之后画，且与模型悬停高亮同一套绘制方式；
        // 否则会被实体深度覆盖，只剩结构方块遮挡处可见（用户反馈 R5-3）。
        if (!partSpace) {
            com.ovo.sablestopnow.client.part.AssemblyMateRenderer.render(
                    poseStack, cameraPos, matePreviews);
        }
        if (drawn > 0) {
            // 自建 RenderType 不在 bufferSource 的 fixedBuffers 里，必须自己 endBatch，
            // 否则这批线要等下一批同类绘制才出得来。
            buffers.endBatch(sketchLineType);
            sketchQuadBuf.endBatch();
            // ★ 文字**最后**画 ✓（它用 SEE_THROUGH 无深度测试，但仍会被"后画的内容"覆盖，
            //   所以必须放在所有 3D 内容之后 —— bug ⑤ 的根因）
            for (final Object[] t : pendingTexts) {
                final com.ovo.sablestopnow.sketch.Sketch sk = (com.ovo.sablestopnow.sketch.Sketch) t[0];
                final dev.ryanhcode.sable.companion.math.Pose3dc rp =
                        (dev.ryanhcode.sable.companion.math.Pose3dc) t[1];
                final PoseStack.Pose ps = (PoseStack.Pose) t[2];
                final Vec3 cp = (Vec3) t[3];
                drawn += drawSketchTexts(ps, cp, rp, sk);
            }
            pendingTexts.clear();
            drawn += drawPlaneLabels(pose, cameraPos, mc);
            pendingPlaneLabels.clear();
            if (partSpace) {
                drawn += drawPartSpaceAxisLabels(pose, cameraPos, camera, mc, partSpaceDef);
            }
            // ★ 诊断：确认细条真的写进缓冲并被 flush（"还是 1px" 时用来判断是哪一环断了）
            final String qdiag = "quads=" + quadsWritten;
            if (!qdiag.equals(lastQuadDiag)) {
                lastQuadDiag = qdiag;
                com.ovo.sablestopnow.SablestopNow.LOGGER.info("[sketch-quads] {}", qdiag);
            }
            quadsWritten = 0;
        }
    }

    /** 画放置预览的法线箭头与实例局部三轴。返回画出的线段数。 */
    private static int drawPlacementGuides(final VertexConsumer vcq, final PoseStack.Pose pose,
                                           final Vec3 cameraPos,
                                           final Map<UUID, ClientSubLevel> byId) {
        final PartInstance preview = PartPlacement.previewInstance();
        final UUID body = PartPlacement.hoverBodyId();
        final ClientSubLevel sub = body == null ? null : byId.get(body);
        if (preview == null || sub == null || sub.renderPose() == null) {
            return 0;
        }
        // ⚠ 这里的 hit/normal/origin/axis 都是**体局部系**（不是定义局部系），
        // 只能用 bodyPose 变换；用 ppose（含实例变换）会二次应用实例变换。
        final Pose3dc bodyPose = sub.renderPose();
        int lines = 0;
        final float[] normalColor = {1.0f, 0.55f, 0.10f};
        final Vector3d hit = PartPlacement.localHit();
        final Vector3d normal = PartPlacement.localNormal();
        if (hit != null && normal != null) {
            final Vector3d end = new Vector3d(hit).fma(0.9, normal, new Vector3d());
            quadLine(vcq, pose, world(cameraPos, bodyPose, hit),
                    world(cameraPos, bodyPose, end), normalColor);
            lines++;
        }
        // 实例局部轴（跟随当前放置朝向）：X 红 / Y 绿 / Z 蓝。
        final InstanceTransform t = preview.transform();
        final Vector3d origin = t.apply(new Vector3d());
        final float[][] axes = {
                {1.0f, 0.25f, 0.25f}, {0.30f, 1.0f, 0.35f}, {0.30f, 0.55f, 1.0f}};
        for (int i = 0; i < 3; i++) {
            final Vector3d unit = new Vector3d(i == 0 ? 1 : 0, i == 1 ? 1 : 0, i == 2 ? 1 : 0);
            final Vector3d dir = t.applyDirection(unit).normalize().mul(0.55);
            final Vector3d end = new Vector3d(origin).add(dir);
            quadLine(vcq, pose, world(cameraPos, bodyPose, origin),
                    world(cameraPos, bodyPose, end), axes[i]);
            lines++;
        }
        return lines;
    }

    /** 零件编辑空间坐标轴长度：跟着定义尺寸走，空定义也有 1.5 格可见长度。 */
    private static double partSpaceAxisLength(final UUID defId) {
        if (defId == null) {
            return 1.5;
        }
        final double[] box = SketchClient.definitionBounds(defId);
        final double extent = Math.max(Math.max(box[3] - box[0], box[4] - box[1]),
                box[5] - box[2]);
        return Math.max(1.5, Math.min(16.0, extent * 0.75));
    }

    /** 零件编辑空间原点（白色小十字）+ X 红 / Y 绿 / Z 蓝三轴。 */
    private static int drawPartSpaceAxes(final VertexConsumer vcq, final PoseStack.Pose pose,
                                         final Vec3 cameraPos, final UUID defId) {
        final double len = partSpaceAxisLength(defId);
        final double half = Math.max(0.012, len * 0.015);
        final Vec3 o = new Vec3(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        final float[][] colors = {
                {1.00f, 0.25f, 0.25f}, {0.30f, 1.00f, 0.35f}, {0.30f, 0.55f, 1.00f}};
        int n = 0;
        for (int i = 0; i < 3; i++) {
            final double dx = i == 0 ? len : 0;
            final double dy = i == 1 ? len : 0;
            final double dz = i == 2 ? len : 0;
            quadLine(vcq, pose, o, new Vec3(o.x + dx, o.y + dy, o.z + dz),
                    colors[i], half);
            n++;
        }
        // 原点标记：白金色小十字，避免只有三条线交点看不清原点。
        final float[] originColor = {1.00f, 0.92f, 0.65f};
        final double s = Math.max(0.06, len * 0.06);
        final double oh = Math.max(0.012, half * 0.9);
        quadLine(vcq, pose, new Vec3(o.x - s, o.y, o.z), new Vec3(o.x + s, o.y, o.z),
                originColor, oh);
        quadLine(vcq, pose, new Vec3(o.x, o.y - s, o.z), new Vec3(o.x, o.y + s, o.z),
                originColor, oh);
        quadLine(vcq, pose, new Vec3(o.x, o.y, o.z - s), new Vec3(o.x, o.y, o.z + s),
                originColor, oh);
        return n + 3;
    }

    /** 零件编辑空间三轴末端的 X / Y / Z 标签（面向相机的世界文字）。 */
    private static int drawPartSpaceAxisLabels(final PoseStack.Pose pose, final Vec3 cameraPos,
                                               final Camera camera, final Minecraft mc,
                                               final UUID defId) {
        if (camera == null || mc == null) {
            return 0;
        }
        final double len = partSpaceAxisLength(defId) + 0.18;
        final String[] labels = {"X", "Y", "Z"};
        final int[] colors = {0xFFFF6666, 0xFF66E070, 0xFF6699FF};
        final MultiBufferSource.BufferSource texBuf = immediate(1 << 16);
        for (int i = 0; i < 3; i++) {
            final double x = i == 0 ? len : 0;
            final double y = i == 1 ? len : 0;
            final double z = i == 2 ? len : 0;
            // 与原生名字标签同一套 billboard 矩阵：Y 轴取负（字体 y 向下），
            // 否则字母会上下颠倒、辨认不出是哪条轴（用户反馈 R6-2）。
            final float scale = 0.065f;
            final int textW = mc.font.width(labels[i]);
            final org.joml.Matrix4f m = new org.joml.Matrix4f(pose.pose())
                    .translate((float) (x - cameraPos.x), (float) (y - cameraPos.y),
                            (float) (z - cameraPos.z))
                    .rotate(camera.rotation())
                    .scale(scale, -scale, scale);
            mc.font.drawInBatch(labels[i], -textW / 2.0f, -4.0f, colors[i], false, m, texBuf,
                    net.minecraft.client.gui.Font.DisplayMode.SEE_THROUGH, 0, 0xF000F0);
        }
        texBuf.endBatch();
        return 3;
    }

    /** 画三块基准板（选面阶段）。返回画出的线段数。 */
    private static int drawDatumPlanes(final VertexConsumer vc, final PoseStack.Pose pose,
                                       final Vec3 cameraPos,
                                       final Map<UUID, ClientSubLevel> byId) {
        final var mode = SketchClient.mode();
        final UUID body = mode.session().renderBody();
        final Pose3dc renderPose = SketchClient.poseForRenderBody(body);
        if (renderPose == null) {
            // 给"看不到板"排查用：它区分「渲染根本没跑」与「跑了但找不到结构」，
            // 光看屏幕这两种情况一模一样。
            diagPlanes(body, false, 0, 0);
            return 0;
        }
        final var hovered = mode.hoveredPlane();
        int lines = 0;
        for (final var datum : mode.planes()) {
            final boolean isHovered = hovered != null && hovered.plane().samePlaneAs(datum.plane());
            final float[] color = isHovered ? DATUM_HOVER_COLOR : DATUM_COLOR;
            // 四个角按顺序连成矩形；最后一条把第四个角接回第一个角形成闭合框
            final var corners = com.ovo.sablestopnow.sketch.SketchMode.corners(datum);
            for (int i = 0; i < corners.size(); i++) {
                final Vector3d a = corners.get(i);
                final Vector3d b = corners.get((i + 1) % corners.size());
                line(vc, pose, world(cameraPos, renderPose, a), world(cameraPos, renderPose, b), color);
                lines++;
            }
        }
        diagPlanes(body, true, mode.planes().size(), lines);
        return lines;
    }

    private static long lastPlaneDiagMs;

    /** 旋转轴高亮延伸的半长（平面内格数）。要够长才有"这是一条轴"的感觉。 */
    private static final double AXIS_HALF = 20.0;

    /**
     * 把选中的旋转轴画成一条**贯穿**的高亮线。
     *
     * <p>⚠ 必须"贯穿"而不是只画出那一小段线段：轴的作用是"绕它转"，
     * 只画线段的话玩家分不清转的是这条线段还是它所在的直线（其实整条直线等价）。
     * 画穿过去还顺便说明了"轴可以延伸到轮廓之外"。
     *
     * @return 画出的线段数（诊断用）
     */
    private static int drawRevolveAxis(final VertexConsumer vc, final PoseStack.Pose pose,
                                       final Vec3 cameraPos, final Pose3dc renderPose,
                                       final Sketch working) {
        final AxisHighlight axis = revolveAxis;
        if (axis == null || !working.body().equals(axis.body())) {
            return 0;
        }
        final double au = axis.au();
        final double av = axis.av();
        final double du = axis.du();
        final double dv = axis.dv();
        final double len = Math.hypot(du, dv);
        if (len < 1.0e-9) {
            return 0;
        }
        // 归一化后再延伸：不然方向写得长一点轴就长了，与玩家意图无关
        final double nu = du / len;
        final double nv = dv / len;
        // 玩家点的那一小段本身也画出来（实色），延伸部分淡一些 —— 一眼看出"轴经过这条线"
        line(vc, pose,
                world(cameraPos, renderPose, working, au - nu * AXIS_HALF, av - nv * AXIS_HALF),
                world(cameraPos, renderPose, working, au, av), AXIS_COLOR);
        line(vc, pose,
                world(cameraPos, renderPose, working, au, av),
                world(cameraPos, renderPose, working, au + nu * AXIS_HALF, av + nv * AXIS_HALF),
                AXIS_COLOR);
        return 2;
    }

    /** 旋转轴的高亮色（亮橙红，和选中/悬停/预览都不撞）。 */
    private static final float[] AXIS_COLOR = {1.0f, 0.45f, 0.10f};

    /** 基准板渲染诊断（每秒最多一行）。 */
    private static void diagPlanes(final UUID body, final boolean found, final int plates,
                                   final int lines) {
        final long now = System.currentTimeMillis();
        if (now - lastPlaneDiagMs < 1000L) {
            return;
        }
        lastPlaneDiagMs = now;
        SablestopNow.LOGGER.info("[sketch-diag] render planes: body={} found={} plates={} lines={}",
                body == null ? "null" : body.toString().substring(0, 8), found, plates, lines);
    }

    /** 局部方向按位姿转世界方向（忽略平移；反射/缩放按点差处理）。 */
    private static Vector3d worldAxisFromPose(final Pose3dc pose, final Vector3d local) {
        final Vector3d o = pose.transformPosition(new Vector3d(), new Vector3d());
        final Vector3d p = pose.transformPosition(local, new Vector3d());
        final Vector3d d = p.sub(o);
        return d.lengthSquared() < 1.0e-12 ? new Vector3d(0, 1, 0) : d.normalize();
    }

    /** plot 局部点 -> 相机相对的世界坐标。 */
    private static Vec3 world(final Vec3 cameraPos, final Pose3dc renderPose, final Vector3d local) {
        final Vector3d worldPos = renderPose.transformPosition(local, new Vector3d());
        return new Vec3(worldPos.x - cameraPos.x, worldPos.y - cameraPos.y, worldPos.z - cameraPos.z);
    }

    /** 平面内 (u,v) -> 相机相对的世界坐标。 */
    private static Vec3 world(final Vec3 cameraPos, final Pose3dc renderPose,
                              final Sketch sketch, final double u, final double v) {
        return world(cameraPos, renderPose, sketch.plane().toLocal(u, v));
    }

    /** CTM 边框的一个角：先加局部抬升，再乘动画矩阵（null = 不动画）。 */
    private static Vector3d stripPoint(final double x, final double y, final double z,
                                       final Vector3d lift, final Matrix4d anim) {
        final Vector3d p = new Vector3d(x, y, z).add(lift);
        if (anim != null) {
            anim.transformPosition(p);
        }
        return p;
    }

    /**
     * 画一个实体的**带贴图三角面**，返回画出的三角形数。
     *
     * <p>⚠ **法线必须经过 {@code renderPose} 的旋转**：网格里的法线是 **plot 局部**的，
     * 而子结构是可以在世界里任意朝向的。不转的话，光照方向会随结构转向而错乱
     *（同一面在结构转到某个角度后突然变暗），而且这种错只在某些朝向下才看得出来。
     */
    private static int drawTexturedSolid(final VertexConsumer vc, final PoseStack.Pose pose,
                                         final Vec3 cameraPos, final Pose3dc renderPose,
                                         final UUID instanceId,
                                         final com.ovo.sablestopnow.sketch.Solid.Placed placed,
                                         final SolidTextureCache.Faces faces,
                                         final double blocksPerTile,
                                         @org.jetbrains.annotations.Nullable
                                         final net.minecraft.resources.ResourceLocation repeatTex) {
        // ⚠ **两条路线二选一**：
        //   ① **REPEAT 贴图路线**（正解，repeatTex != null）：贴图是拷出来的独立纹理、
        //      GL 环绕 = REPEAT，UV 可以自由超过 1 —— **不做 frac、不折子矩形、不切几何**。
        //      回绕由 GL 在采样时完成 → 插值始终在连续 UV 空间 →
        //      不会出现"角点各自回绕、插值出垃圾（大面积单色/三角块）"。
        //   ② 图集路线（回退）：拿不到 REPEAT 贴图时（动画贴图 / 拷贝失败）走老路。
        // ★ P1.5：结果按“网格 + 材质参数”缓存，不要每帧重建整份顶点表。
        final boolean meshUv = placed.solid().isRevolution() || placed.solid().extrusion() != null;
        final com.ovo.sablestopnow.sketch.SolidMesh.Mesh mesh =
                com.ovo.sablestopnow.client.SolidRenderMeshCache.meshFor(
                        placed, placed.mesh(), faces, blocksPerTile, meshUv, repeatTex);
        if (mesh == null || mesh.isEmpty()) {
            return 0;
        }
        final java.util.List<com.ovo.sablestopnow.sketch.SolidMesh.Vertex> verts = mesh.vertices();
        final int[] idx = mesh.indices();
        final boolean mirrored = ClientPartInstances.mirrored(renderPose);
        // ⚠⚠ **每 4 个顶点一个面**，不是 3 个。
        //   贴图用的 RenderType（entityCutoutNoCull）是 **QUADS 模式**，顶点流按 4 个一组消费；
        //   按 3 个喂会**错位**，表现是"每个四边形只有一个三角形被填上"（用户实测）。
        //   applyTriplanar 已经把所有面（四边形与封盖三角形）都展开成四顶点一组。
        int face = 0;
        for (int i = 0; i + 3 < idx.length; i += 4, face++) {
            // 动画矩阵按**面**取（同一个特征可能被拆成多个连通分量）
            final Matrix4d anim = AnimationRender.forFace(instanceId, placed, face);
            final Matrix3d animN = anim == null ? null : AnimationMath.normalMatrix(anim);
            for (int k = 0; k < 4; k++) {
                // 镜像实例行列式为 -1：反转四边形绕序，否则 entityCutout 会把正面剔除。
                final int kk = mirrored ? 3 - k : k;
                final com.ovo.sablestopnow.sketch.SolidMesh.Vertex v = verts.get(idx[i + kk]);
                final Vector3d local = anim == null ? v.position()
                        : anim.transformPosition(new Vector3d(v.position()));
                final Vec3 p = world(cameraPos, renderPose, local);
                final Vector3d localN = animN == null ? new Vector3d(v.normal())
                        : animN.transform(new Vector3d(v.normal())).normalize();
                final Vector3d n = renderPose.transformNormal(localN, new Vector3d()).normalize();
                vc.addVertex(pose, (float) p.x, (float) p.y, (float) p.z)
                        .setColor(255, 255, 255, (int) (ghostAlpha * 255.0f))
                        .setUv((float) v.u(), (float) v.v())
                        .setOverlay(net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY)
                        .setLight(FULL_BRIGHT)
                        .setNormal(pose, (float) n.x, (float) n.y, (float) n.z);
            }
        }
        return idx.length / 4;
    }

    /** 连接材质的**无边框**底图：把 sprite 子矩形四周各剪掉一个边框比例。 */
    private static SolidTextureCache.Faces insetFaces(final SolidTextureCache.Faces faces,
                                                      final double frac) {
        if (faces == null) {
            return null;
        }
        return new SolidTextureCache.Faces(inset(faces.capUp(), frac),
                inset(faces.capDown(), frac), inset(faces.side(), frac), faces.particle());
    }

    private static com.ovo.sablestopnow.sketch.SolidUv.SpriteRect inset(
            final com.ovo.sablestopnow.sketch.SolidUv.SpriteRect r, final double frac) {
        final double du = (r.u1() - r.u0()) * frac;
        final double dv = (r.v1() - r.v0()) * frac;
        return new com.ovo.sablestopnow.sketch.SolidUv.SpriteRect(
                r.u0() + du, r.u1() - du, r.v0() + dv, r.v1() - dv);
    }

    /**
     * 沿着相连面的**真实外边缘**贴一圈纹理边框 ✓
     *
     * <p>底图用内缩后的“无边框”sprite；这里再用原 sprite 的外圈像素
     * 沿没有邻居的边画四边形条带。这样边框会跟着模型面边缘走，而不是
     * 以前那条深灰色几何线。
     */
    private static void drawTextureBorder(final VertexConsumer vcH, final VertexConsumer vcV,
                                          final PoseStack.Pose pose,
                                          final Vec3 cameraPos, final Pose3dc renderPose,
                                          final UUID instanceId,
                                          final com.ovo.sablestopnow.sketch.Solid.Placed placed,
                                          final SolidTextureCache.Faces faces,
                                          final net.minecraft.resources.ResourceLocation borderTexture,
                                          final double blocksPerTile,
                                          final float borderU, final float borderV) {
        final com.ovo.sablestopnow.sketch.Features.Graph graph =
                com.ovo.sablestopnow.sketch.Features.of(placed);
        if (graph == null || graph.faces().isEmpty() || faces == null) {
            if (CTM_LOGGED.add(placed.solid().id())) {
                com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                        "[ctm] border skip solid={} graphFaces={} faces={}",
                        placed.solid().index(), graph == null ? -1 : graph.faces().size(),
                        faces == null ? "null" : "ok");
            }
            return;
        }
        final double per = blocksPerTile > 0.0 && Double.isFinite(blocksPerTile)
                ? blocksPerTile : 1.0;
        final float bu = Math.max(1.0e-4f, borderU);
        final float bv = Math.max(1.0e-4f, borderV);
        // 边框宽度（模型局部单位）：纹理边缘带占整张图的比例 × 每格方块数。
        final double width = Math.max(1.0e-5, Math.max(bu, bv) * per);
        int strips = 0;
        final java.util.List<com.ovo.sablestopnow.sketch.Features.Face> painted =
                new java.util.ArrayList<>();
        for (final com.ovo.sablestopnow.sketch.Features.Face face : graph.faces()) {
            painted.add(face);
            strips += com.ovo.sablestopnow.sketch.CtmBorder
                    .stripsOf(face, width).size();
        }
        if (CTM_LOGGED.add(placed.solid().id())) {
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[ctm] border draw solid={} faces={} painted={} strips={} width={} "
                            + "borderUV=({},{}) tex={}",
                    placed.solid().index(), graph.faces().size(), painted.size(), strips,
                    width, bu, bv, borderTexture);
        }
        final com.ovo.sablestopnow.sketch.SolidUv.SpriteRect sprite = faces.side();
        final boolean mirrored = ClientPartInstances.mirrored(renderPose);
        for (final com.ovo.sablestopnow.sketch.Features.Face face : graph.faces()) {
            for (final com.ovo.sablestopnow.sketch.CtmBorder.Strip strip
                    : com.ovo.sablestopnow.sketch.CtmBorder.stripsOf(face, width)) {
                // 动画：一条边框属于某一个连通分量，按 strip 中点取矩阵
                final Matrix4d anim = AnimationRender.forPoint(instanceId, placed,
                        (strip.outer0().x + strip.inner1().x) * 0.5,
                        (strip.outer0().y + strip.inner1().y) * 0.5,
                        (strip.outer0().z + strip.inner1().z) * 0.5);
                final Matrix3d animN = anim == null ? null : AnimationMath.normalMatrix(anim);
                final Vector3d lift = new Vector3d(strip.normal()).mul(0.0025);
                final Vec3 a = world(cameraPos, renderPose,
                        stripPoint(strip.outer0().x, strip.outer0().y, strip.outer0().z, lift, anim));
                final Vec3 b = world(cameraPos, renderPose,
                        stripPoint(strip.outer1().x, strip.outer1().y, strip.outer1().z, lift, anim));
                final Vec3 c = world(cameraPos, renderPose,
                        stripPoint(strip.inner1().x, strip.inner1().y, strip.inner1().z, lift, anim));
                final Vec3 d = world(cameraPos, renderPose,
                        stripPoint(strip.inner0().x, strip.inner0().y, strip.inner0().z, lift, anim));
                final Vector3d localNormal = animN == null ? new Vector3d(strip.normal())
                        : animN.transform(new Vector3d(strip.normal())).normalize();
                final Vector3d n = renderPose.transformNormal(localNormal, new Vector3d()).normalize();

                final float s0 = (float) (strip.along0() / per);
                final float s1 = (float) (strip.along1() / per);
                final float[][] uv;
                if (borderTexture != null) {
                    // 生成的边框图：四条边各取一个像素带；沿边方向用弧长平铺。
                    switch (strip.side()) {
                        case 0 -> uv = new float[][] {
                                {s0, 0.0f}, {s1, 0.0f}, {s1, bv}, {s0, bv}};
                        case 1 -> uv = new float[][] {
                                {1.0f, s0}, {1.0f, s1}, {1.0f - bu, s1}, {1.0f - bu, s0}};
                        case 2 -> uv = new float[][] {
                                {s0, 1.0f}, {s1, 1.0f}, {s1, 1.0f - bv}, {s0, 1.0f - bv}};
                        default -> uv = new float[][] {
                                {0.0f, s0}, {0.0f, s1}, {bu, s1}, {bu, s0}};
                    }
                } else {
                    // 图集回退：从 side sprite 的对应边取一条像素带（不能重复，
                    // 所以整条边用同一段 sprite；只作为没有生成边框图时的兜底）。
                    final float su0 = (float) sprite.u0();
                    final float su1 = (float) sprite.u1();
                    final float sv0 = (float) sprite.v0();
                    final float sv1 = (float) sprite.v1();
                    uv = switch (strip.side()) {
                        case 0 -> new float[][] {
                                {su0, sv0}, {su1, sv0},
                                {su1, sv0 + (sv1 - sv0) * bv}, {su0, sv0 + (sv1 - sv0) * bv}};
                        case 1 -> new float[][] {
                                {su1, sv0}, {su1, sv1},
                                {su1 - (su1 - su0) * bu, sv1}, {su1 - (su1 - su0) * bu, sv0}};
                        case 2 -> new float[][] {
                                {su0, sv1}, {su1, sv1},
                                {su1, sv1 - (sv1 - sv0) * bv}, {su0, sv1 - (sv1 - sv0) * bv}};
                        default -> new float[][] {
                                {su0, sv0}, {su0, sv1},
                                {su0 + (su1 - su0) * bu, sv1}, {su0 + (su1 - su0) * bu, sv0}};
                    };
                }
                final Vec3[] ps = {a, b, c, d};
                // 上/下边用「上下边框带」、左/右边用「左右边框带」：
                // 带子里没有转角像素，沿边平铺才连贯（见 RepeatTextureCache 的 bh/bv）。
                final VertexConsumer target =
                        (strip.side() == 0 || strip.side() == 2) ? vcH : vcV;
                for (int k = 0; k < 4; k++) {
                    final int kk = mirrored ? 3 - k : k;
                    target.addVertex(pose, (float) ps[kk].x, (float) ps[kk].y, (float) ps[kk].z)
                            .setColor(255, 255, 255, (int) (ghostAlpha * 255.0f))
                            .setUv(uv[kk][0], uv[kk][1])
                            .setOverlay(net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY)
                            .setLight(FULL_BRIGHT)
                            .setNormal(pose, (float) n.x, (float) n.y, (float) n.z);
                }
            }
        }
    }

    /**
     * 光照值：先用**满亮**。
     *
     * <p>⚠ 这是个已知的简化（贴图不受世界光照影响，看起来比周围方块亮一点）。
     * 换真实光照要按实体的世界位置查 {@code LevelRenderer.getLightColor} ——
     * 但那是**每个顶点一次**的查询，代价不小，值得单独一步做（并且要配缓存）。
     * 先让它"能看见"，再让它"融进环境"。
     */
    private static final int FULL_BRIGHT = 0xF000F0;

    /**
     * F3 调试屏打开时，把每个实体的**碰撞盒**描边画出来。
     *
     * <h2>为什么值得单独做</h2>
     * 碰撞盒是**看不见的**，而"手感不对"这类问题（阻滞、卡住、擦不过去）
     * 十有八九是盒子与几何不一致造成的。没有可视化就只能靠猜 ——
     * 而"靠猜"此前已经让我们在物理那条线上绕了很多弯路。
     *
     * <p>画的是 **OBB**（`Solid.orientedBoxes`），不是轴对齐的盒分解 ——
     * 曲面现在用的是斜盒子，画轴对齐的会**指错地方**（看起来"盒子没错"，
     * 而真正的碰撞体是另一批）。这正是"同一份派生数据被用在第二个用途"时必须核对的地方。
     *
     * <p>用**无深度**的线：碰撞盒常常与结构自己的方块重叠，带深度测试的话大部分会被挡住，
     * 那这条调试可视化就白做了。
     *
     * @return 画出的线段数（诊断用）
     */
    private static int drawCollisionBoxes(final VertexConsumer vc, final PoseStack.Pose pose,
                                          final Vec3 cameraPos, final Pose3dc renderPose,
                                          final UUID instanceId,
                                          final Solid.Placed placed, final List<Sketch> sketches,
                                          final float[] color) {
        final Solid solid = placed.solid();
        final Sketch sketch = solid.resolve(sketches);
        final List<com.ovo.sablestopnow.sketch.SolidCollision.OrientedBox> boxes =
                solid.orientedBoxes(sketch);
        int lines = 0;
        for (final com.ovo.sablestopnow.sketch.SolidCollision.OrientedBox box : boxes) {
            // 动画：整盒按盒心取分量矩阵（调试可视化，允许近似）
            final Matrix4d boxAnim = AnimationRender.forPoint(instanceId, placed,
                    box.centre().x, box.centre().y, box.centre().z);
            // 8 个角：中心 + 朝向 × (±hx, ±hy, ±hz)
            final Vec3[] corners = new Vec3[8];
            int n = 0;
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sy = -1; sy <= 1; sy += 2) {
                    for (int sz = -1; sz <= 1; sz += 2) {
                        final Vector3d local = new Vector3d(
                                sx * box.halfExtents().x, sy * box.halfExtents().y,
                                sz * box.halfExtents().z);
                        box.rotation().transform(local);
                        local.add(box.centre());
                        if (boxAnim != null) {
                            boxAnim.transformPosition(local);
                        }
                        corners[n++] = world(cameraPos, renderPose, local);
                    }
                }
            }
            // 12 条棱：角点下标按 (sx,sy,sz) 的三位二进制编码，差一位的两个角相连
            for (int i = 0; i < 8; i++) {
                for (int bit = 1; bit <= 4; bit <<= 1) {
                    final int j = i ^ bit;
                    if (j > i) {
                        line(vc, pose, corners[i], corners[j], color);
                        lines++;
                    }
                }
            }
        }
        return lines;
    }

    /** 调试用：碰撞盒描边的颜色（亮绿，和草图青/实体紫/轴橙都不撞）。 */
    private static final float[] DEBUG_BOX_COLOR = {0.25f, 1.0f, 0.35f};

    /** 连接分组色（相邻组颜色不同；不参与选择/悬停高亮）。 */
    private static final float[][] GROUP_COLORS = {
            {0.35f, 0.85f, 1.00f}, {1.00f, 0.65f, 0.30f}, {0.55f, 1.00f, 0.55f},
            {1.00f, 0.55f, 0.90f}, {0.95f, 0.95f, 0.45f}, {0.65f, 0.70f, 1.00f},
            {0.35f, 1.00f, 0.80f}, {1.00f, 0.80f, 0.75f}
    };

    private record SketchEp(Sketch.Entity entity, int uVar, int vVar, double u, double v) {
    }

    private static java.util.List<SketchEp> endpointsOf(final Sketch sketch,
                                                       final Sketch.Entity e) {
        final java.util.List<SketchEp> out = new java.util.ArrayList<>();
        final int[] v = e.vars();
        switch (e.kind()) {
            case LINE -> {
                if (v.length >= 4) {
                    out.add(new SketchEp(e, v[0], v[1], sketch.variable(v[0]), sketch.variable(v[1])));
                    out.add(new SketchEp(e, v[2], v[3], sketch.variable(v[2]), sketch.variable(v[3])));
                }
            }
            case ARC -> {
                if (v.length >= 6) {
                    out.add(new SketchEp(e, v[2], v[3], sketch.variable(v[2]), sketch.variable(v[3])));
                    out.add(new SketchEp(e, v[4], v[5], sketch.variable(v[4]), sketch.variable(v[5])));
                }
            }
            case BEZIER -> {
                if (v.length >= 8) {
                    out.add(new SketchEp(e, v[0], v[1], sketch.variable(v[0]), sketch.variable(v[1])));
                    out.add(new SketchEp(e, v[6], v[7], sketch.variable(v[6]), sketch.variable(v[7])));
                }
            }
            case POINT -> {
                if (v.length >= 2) {
                    out.add(new SketchEp(e, v[0], v[1], sketch.variable(v[0]), sketch.variable(v[1])));
                }
            }
            default -> {
            }
        }
        return out;
    }

    /** 按端点距离 &lt; 1e-3 做并查集；同一组给同一个颜色。 */
    private static java.util.Map<Sketch.Entity, Integer> sketchGroups(final Sketch sketch) {
        final java.util.List<Sketch.Entity> ents = new java.util.ArrayList<>(sketch.entities());
        final int n = ents.size();
        final int[] parent = new int[n];
        final java.util.List<java.util.List<SketchEp>> eps = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            parent[i] = i;
            eps.add(endpointsOf(sketch, ents.get(i)));
        }
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                boolean join = false;
                for (final SketchEp a : eps.get(i)) {
                    for (final SketchEp b : eps.get(j)) {
                        if (Math.hypot(a.u() - b.u(), a.v() - b.v()) < 1.0e-3) {
                            join = true;
                            break;
                        }
                    }
                    if (join) {
                        break;
                    }
                }
                if (join) {
                    final int ra = root(parent, i);
                    final int rb = root(parent, j);
                    if (ra != rb) {
                        parent[rb] = ra;
                    }
                }
            }
        }
        final java.util.Map<Sketch.Entity, Integer> out = new java.util.IdentityHashMap<>();
        final java.util.Map<Integer, Integer> rootToGroup = new java.util.HashMap<>();
        int next = 0;
        for (int i = 0; i < n; i++) {
            final int r = root(parent, i);
            Integer g = rootToGroup.get(r);
            if (g == null) {
                g = next++;
                rootToGroup.put(r, g);
            }
            out.put(ents.get(i), g);
        }
        return out;
    }

    private static int root(final int[] parent, final int i) {
        int r = i;
        while (parent[r] != r) {
            r = parent[r];
        }
        int cur = i;
        while (parent[cur] != cur) {
            final int next = parent[cur];
            parent[cur] = r;
            cur = next;
        }
        return r;
    }

    /** 已有闭合轮廓铺半透明黄（与拉伸/切割同一个 findLoops/nest/extrudable 判定）。 */
    private static void drawClosedProfileFills(final VertexConsumer vc, final PoseStack.Pose pose,
                                               final Vec3 cameraPos, final Pose3dc renderPose,
                                               final Sketch sketch) {
        try {
            for (final com.ovo.sablestopnow.sketch.SketchProfiles.Region region
                    : com.ovo.sablestopnow.sketch.SketchProfiles.nest(
                            com.ovo.sablestopnow.sketch.SketchProfiles.findLoops(sketch))) {
                if (!com.ovo.sablestopnow.sketch.Extrude.extrudable(region)) {
                    continue;
                }
                final java.util.List<double[]> pts = region.outer().points();
                if (pts.size() < 3) {
                    continue;
                }
                double cu = 0.0;
                double cv = 0.0;
                for (final double[] p : pts) {
                    cu += p[0];
                    cv += p[1];
                }
                cu /= pts.size();
                cv /= pts.size();
                final Vec3 center = world(cameraPos, renderPose, sketch, cu, cv);
                final float[] fill = {1.0f, 0.86f, 0.25f, 0.18f};
                for (int i = 0; i < pts.size(); i++) {
                    final double[] a = pts.get(i);
                    final double[] b = pts.get((i + 1) % pts.size());
                    final Vec3 aw = world(cameraPos, renderPose, sketch, a[0], a[1]);
                    final Vec3 bw = world(cameraPos, renderPose, sketch, b[0], b[1]);
                    quadOf(vc, pose, center, aw, bw, bw, fill);
                }
            }
        } catch (final Throwable ignored) {
        }
    }

    /** 画一张草图的全部图元，返回画出的线段数（诊断用）。 */
    private static int drawSketch(final VertexConsumer vc, final PoseStack.Pose pose,
                                  final Vec3 cameraPos, final Pose3dc renderPose,
                                  final Sketch sketch, final float[] color) {
        setQuadUp(renderPose, sketch); // ★ 细条躺在这张草图的平面里（与网格一致）✓
        int lines = 0;
        // 被选中的图元用另一个颜色画，否则"选中了但看不出选中了"。
        // ⚠ 要按**整个选择集**判断，不能只比"是不是那一个" —— 多选之后
        // 只有第一个会变色，玩家会以为 Ctrl 没生效。
        // ★ bug 15：只看「真的在编辑」，不看可能残留的 editingId ——
        //   否则退出草图后这张草图仍按“工作草图”上色（完全定义绿）✗
        final boolean isWorking = SketchClient.editing()
                && editingId != null && editingId.equals(sketch.id());
        final var session = isWorking ? SketchClient.mode().session() : null;
        // 鼠标指到的图元：高亮它，并在它的关键点（端点/中点/圆心）上打标识。
        // 这两种反馈是玩家"确认自己对到哪里"的唯一依据 —— 没有它，画线时完全是盲的。
        final Sketch.Entity hovered = isWorking ? SketchClient.mode().hoveredEntity() : null;
        // ★ 连接分组着色 + 闭合轮廓半透明黄（复选框开启时）
        final boolean groupColors = isWorking
                && com.ovo.sablestopnow.client.model.ModelUi.sketchGroupColors().get();
        final java.util.Map<Sketch.Entity, Integer> groups =
                groupColors ? sketchGroups(sketch) : null;
        // ★ 闭合轮廓黄色填充是“是否闭合”的直接反馈，应该常驻；
        //   复选框只控制“相连分组着色”。以前两者绑在一起 ⇒ 用户闭合了却看不到颜色。
        if (isWorking) {
            drawClosedProfileFills(vc, pose, cameraPos, renderPose, sketch);
        }
        // 约束状态着色（只在**正在编辑**的那张草图上做）：
        // 完全定义 = 暗淡（视觉上退到后面），欠定义 = 亮蓝，约束冲突 = 红（不敢标颜色时说真话）。
        // ⚠ SolidWorks 用黑色表示完全定义是因为它背景是白的；这里是暗色世界，
        // 照搬黑色会直接看不见 —— 要的是"退到后面"这个语义，不是那个色号。
        boolean[] dofFree = null;
        boolean conflicted = false;
        if (session != null && session.working() != null) {
            final Sketch live = session.working();
            dofFree = SketchDof.freeVariablesOf(live);
            // 残差明显不为 0 = 约束互相矛盾。这时自由度分析会给出误导结果，
            // 宁可统一标成"有冲突"也不要照常标颜色骗人。
            conflicted = SketchDof.maxResidual(live) > 1.0e-6;
        }
        // ★ 选中约束 ⇒ 高亮它涉及的所有图元（用户要求："约束被选中时高亮对应的图元"）✓
        CONSTRAINT_HL_VARS.clear();
        if (session != null) {
            final int selCon = session.selectedConstraint();
            final var cons = sketch.constraints();
            if (selCon >= 0 && selCon < cons.size()) {
                for (final int ov : cons.get(selCon).operands()) {
                    CONSTRAINT_HL_VARS.add(ov);
                }
            }
        }
        // ★ SolidWorks 风格：被拖图元的**原位置**用半透明线画在底层，松手即消失。
        //   它画在当前几何之前，所以拖动中的新位置仍然在上层。
        if (dragGhost != null && dragGhostSketch != null
                && dragGhostSketch.equals(sketch.id())) {
            lines += drawDragGhost(vc, pose, cameraPos, renderPose, sketch, dragGhost);
        }
        // ★ 点/圆心十字延后到几何之后画：高倍放大时点与线重叠，先画的点会被后面的线盖住。
        //   世界渲染顺序不变，只是同一渲染器内部排序；这些 lambda 只在编辑帧少量分配。
        final java.util.List<Runnable> lateMarkers = new java.util.ArrayList<>();
        for (final Sketch.Entity entity : sketch.entities()) {
            if (sketch.isConstruction(entity)) { continue; } // ★ 辅助线交给屏幕空间**虚线**画 ✓ 否则实线叠虚线看起来还是实线 ✗
            final int[] v = entity.vars();
            final boolean selected = session != null && session.isSelected(entity);
            final float[] entityColor;
            if (selected) {
                entityColor = SELECTED_COLOR;
            } else if (entity.equals(hovered)) {
                // ★ 需求 ⑦ 修正：**不要橙色叉号** ✗ —— 用户要的是"原来吸附用的**方框**"✓
                //   ⇒ 这里保持普通悬停色；"会选到这个点"由下面那层 marker 方框表示 ✓
                //     （悬停到点时 SketchMode 会把 snapAt 指到它 ⇒ marker 画方框 ✓）
                entityColor = HOVER_COLOR;
            } else if (hasConstraintVar(v)) {
                entityColor = CONSTRAINT_HL_COLOR;
            } else if (groups != null) {
                entityColor = GROUP_COLORS[Math.floorMod(
                        groups.getOrDefault(entity, 0), GROUP_COLORS.length)];
            } else if (dofFree == null) {
                entityColor = color;
            } else if (conflicted) {
                entityColor = CONFLICT_COLOR;
            } else if (SketchDof.isFullyDefined(dofFree, entity)) {
                entityColor = FULLY_DEFINED_COLOR;
            } else {
                entityColor = UNDER_DEFINED_COLOR;
            }
            switch (entity.kind()) {
                case LINE -> {
                    // 必须用 sketch.variable(...) 把下标换成坐标值（见类注释的坑 1）
                    line(vc, pose,
                            world(cameraPos, renderPose, sketch,
                                    sketch.variable(v[0]), sketch.variable(v[1])),
                            world(cameraPos, renderPose, sketch,
                                    sketch.variable(v[2]), sketch.variable(v[3])), entityColor);
                    lines++;
                }
                case POINT -> {
                    // ★ 用户要求：鼠标下只高亮**一个**图元。端点附近自动创建的
                    //   点图元以前全部画十字 ⇒ 看起来同时选中了好几个点。
                    //   现在只画：已选中的、hover 的、或当前吸附目标那个点。
                    final SketchSession.KeyPoint snapNow =
                            isWorking ? SketchClient.mode().snapAt() : null;
                    final boolean pointRelevant = selected || entity.equals(hovered)
                            || (snapNow != null && entity.equals(snapNow.owner()));
                    if (!pointRelevant) {
                        continue;
                    }
                    // 点画成一个小十字（单纯一个点是看不见的）
                    final Vec3 c = world(cameraPos, renderPose, sketch,
                            sketch.variable(v[0]), sketch.variable(v[1]));
                    // ★ 画大一点 ✓；屏幕固定：总尺寸 point_size_px，半长 = /2
                    final double t = SketchStyle.pointHalfWorld();
                    lateMarkers.add(() -> {
                        line(vc, pose, c.add(-t, 0, 0), c.add(t, 0, 0), entityColor);
                        line(vc, pose, c.add(0, -t, 0), c.add(0, t, 0), entityColor);
                    });
                    lines += 2;
                }
                case CIRCLE -> {
                    // ★ 用户要求：**圆心常驻显示** ✓（"圆/圆弧的圆心应当常驻显示，不然不好找" ✓）
                    //   画法与小点一致（小十字 ✓），但用**另一种颜色**避免和真正的点混淆 ✓
                    final Vec3 centerC = world(cameraPos, renderPose, sketch,
                            sketch.variable(v[0]), sketch.variable(v[1]));
                    final double ct = SketchStyle.pointHalfWorld() * 0.85;
                    lateMarkers.add(() -> {
                        line(vc, pose, centerC.add(-ct, 0, 0), centerC.add(ct, 0, 0), CENTER_COLOR);
                        line(vc, pose, centerC.add(0, -ct, 0), centerC.add(0, ct, 0), CENTER_COLOR);
                    });
                    lines += 2;
                    lines += drawCircle(vc, pose, cameraPos, renderPose, sketch, v, entityColor);
                }
                case ARC -> {
                    // ★ 圆心常驻显示 ✓（同圆 ✓ 用户要求 ✓）
                    final Vec3 centerA = world(cameraPos, renderPose, sketch,
                            sketch.variable(v[0]), sketch.variable(v[1]));
                    final double at = SketchStyle.pointHalfWorld() * 0.85;
                    lateMarkers.add(() -> {
                        line(vc, pose, centerA.add(-at, 0, 0), centerA.add(at, 0, 0), CENTER_COLOR);
                        line(vc, pose, centerA.add(0, -at, 0), centerA.add(0, at, 0), CENTER_COLOR);
                    });
                    lines += 2;
                    // 弧用折线近似。段数按扫角缩放：一小段弧给它 48 段纯属浪费。
                    // ⚠ 扫角**现算**（弧存的是圆心 + 起点 + 终点 ✓ 半径/角度不是变量 ✓）
                    final double sweep = sketch.arcSweep(entity);
                    // ★ 修实测"劣弧仍然没有" ✓✓
                    //   劣弧规则生效后，扫角可能是**负数**（表示顺时针走短的那段 ✓）
                    //   但段数用的是 `ceil(sweep / 2π)` ✗ ⇒ 负数被 `max(4, …)` 兜底成 **4 段** ✗
                    //   ⇒ 画出来的"劣弧"是一条只有 4 段的粗折线，看着不像弧 ✓
                    //   ⇒ 段数按**绝对值**算 ✓
                    final int segments = Math.max(4,
                            (int) Math.ceil(CIRCLE_SEGMENTS * Math.abs(sweep) / (2.0 * Math.PI)));
                    Vec3 prev = null;
                    for (int i = 0; i <= segments; i++) {
                        final double[] p = sketch.arcPoint(entity, (double) i / segments);
                        if (p == null) {
                            break;
                        }
                        final Vec3 cur = world(cameraPos, renderPose, sketch, p[0], p[1]);
                        if (prev != null) {
                            line(vc, pose, prev, cur, entityColor);
                            lines++;
                        }
                        prev = cur;
                    }
                }
                case BEZIER -> {
                    // ★ 需求 ⑤：三次贝塞尔 ⇒ 采样成折线画 ✓（48 段足够平滑 ✓）
                    final int bezSegs = 48;
                    Vec3 prevB = null;
                    for (int i = 0; i <= bezSegs; i++) {
                        final double[] bp = sketch.bezierPoint(entity, (double) i / bezSegs);
                        if (bp == null) {
                            break;
                        }
                        final Vec3 curB = world(cameraPos, renderPose, sketch, bp[0], bp[1]);
                        if (prevB != null) {
                            line(vc, pose, prevB, curB, entityColor);
                            lines++;
                        }
                        prevB = curB;
                    }
                }
                default -> {
                    // 将来加了新图元种类，这里不画但也不崩
                }
            }
            // 悬停的图元额外标出关键点。已选中的标识由橙色表达，不必再叠一层。
            if (entity.equals(hovered) && !(session != null && session.isSelected(entity))) {
                lines += drawKeyMarkers(vc, pose, cameraPos, renderPose, sketch, entity);
            }
        }
        // 几何画完后再画点/圆心十字（高倍放大时避免被后画的线盖住）
        for (final Runnable marker : lateMarkers) {
            marker.run();
        }
        // ★ 需求 ①：辅助线在**世界渲染**里画成虚线 ✓
        //   以前这里是 `continue` 跳过、全靠 HUD 那层屏幕空间虚线 ✗
        //   ⇒ 那层没画（投影失败/被裁/被别的层盖住）时，辅助线就"看不见"或"看着是实线" ✓
        //   ⇒ 现在改在世界空间画虚线段 ✓ 与实体线同一套投影 ⇒ 必然对齐 ✓
        // ★ bug 15：辅助线是**编辑辅助**，退出草图后不该留在模型视图里 ✓
        //   （编辑时画虚线；非编辑时不画）
        if (isWorking) {
            lines += drawConstruction(vc, pose, cameraPos, renderPose, sketch, session, hovered,
                    true);
        }
        return lines;
    }

    /** 这个图元是否参与了**当前选中的约束** ✓（选中约束 ⇒ 高亮对应图元） */
    private static boolean hasConstraintVar(final int[] vars) {
        if (CONSTRAINT_HL_VARS.isEmpty() || vars == null) {
            return false;
        }
        for (final int v : vars) {
            if (CONSTRAINT_HL_VARS.contains(v)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 画所有**辅助线**（构造几何）为虚线 ✓（需求 ①）。
     *
     * <p>直线按平面长度切段（0.10 格实 + 0.07 格空）；圆/弧**隔段画**（视觉上就是虚线环）✓
     * 只用现有 `line(...)` ⇒ 不引入新的渲染类型，也不影响实体线的绘制路径 ✓
     */
    private static int drawConstruction(final VertexConsumer vc, final PoseStack.Pose pose,
                                        final Vec3 cameraPos, final Pose3dc renderPose,
                                        final Sketch sketch,
                                        final SketchSession session,
                                        final Sketch.Entity hovered,
                                        final boolean dashed) {
        int drawn = 0;
        for (final Sketch.Entity entity : sketch.entities()) {
            if (!sketch.isConstruction(entity)) {
                continue;
            }
            // ★ 修实测"辅助线选中后不变颜色" ✗
            //   辅助线在主线框里被 skip 了 ⇒ 选中/悬停色根本没机会生效 ✗
            //   ⇒ 在这一层按 same 规则给色：选中=橙 / 悬停=亮 / 其它=构造灰 ✓
            final float[] consColor;
            if (session != null && session.isSelected(entity)) {
                consColor = SELECTED_COLOR;
            } else if (entity.equals(hovered)) {
                consColor = HOVER_COLOR;
            } else if (hasConstraintVar(entity.vars())) {
                consColor = CONSTRAINT_HL_COLOR; // ★ 选中的约束涉及辅助线时也高亮 ✓
            } else {
                consColor = CONSTRUCTION_COLOR;
            }
            final int[] v = entity.vars();
            switch (entity.kind()) {
                case LINE -> {
                    final double x0 = sketch.variable(v[0]);
                    final double y0 = sketch.variable(v[1]);
                    final double x1 = sketch.variable(v[2]);
                    final double y1 = sketch.variable(v[3]);
                    final double dx = x1 - x0;
                    final double dy = y1 - y0;
                    final double len = Math.hypot(dx, dy);
                    if (len < 1.0e-9) {
                        continue;
                    }
                    final double ux = dx / len;
                    final double uy = dy / len;
                    // ★ 修实测"辅助线还是实线" ✗ —— 原来虚线段只有 0.10 格（≈几像素），
                    //   空隙 0.07 格 ⇒ 肉眼基本连成一条实线 ✓
                    //   ⇒ 改成与推理虚线同一档（0.35 实 / 0.25 空）✓
                    // ★ 虚线节距也屏幕固定：随缩放变的是线的长度，不是虚线的颗粒度。
                    final double dash = dashed ? SketchStyle.dashOnWorld() : 1.0e9;
                    final double gap = dashed ? SketchStyle.dashOffWorld() : 0.0;
                    double at = 0.0;
                    while (at < len) {
                        final double end = Math.min(len, at + dash);
                        line(vc, pose,
                                world(cameraPos, renderPose, sketch,
                                        x0 + ux * at, y0 + uy * at),
                                world(cameraPos, renderPose, sketch,
                                        x0 + ux * end, y0 + uy * end),
                                consColor);
                        drawn++;
                        at = end + gap;
                    }
                }
                case CIRCLE -> {
                    final double cx = sketch.variable(v[0]);
                    final double cy = sketch.variable(v[1]);
                    final double r = Math.abs(sketch.variable(v[2]));
                    if (r < 1.0e-9) {
                        continue;
                    }
                    if (!dashed) {
                        for (int i = 0; i < CIRCLE_SEGMENTS; i++) {
                            final double a0 = 2.0 * Math.PI * i / CIRCLE_SEGMENTS;
                            final double a1 = 2.0 * Math.PI * (i + 1) / CIRCLE_SEGMENTS;
                            line(vc, pose,
                                    world(cameraPos, renderPose, sketch,
                                            cx + r * Math.cos(a0), cy + r * Math.sin(a0)),
                                    world(cameraPos, renderPose, sketch,
                                            cx + r * Math.cos(a1), cy + r * Math.sin(a1)),
                                    consColor);
                            drawn++;
                        }
                    } else {
                        // 圆周长按屏幕固定节距切：缩放只改变半径，不改变虚线颗粒度。
                        final double period = SketchStyle.dashPeriodWorld();
                        final int dashes = Math.min(512, Math.max(8,
                                (int) Math.ceil(2.0 * Math.PI * r / period)));
                        final double on = SketchStyle.dashOnWorld() / period;
                        for (int i = 0; i < dashes; i++) {
                            final double a0 = 2.0 * Math.PI * i / dashes;
                            final double a1 = 2.0 * Math.PI * (i + on) / dashes;
                            line(vc, pose,
                                    world(cameraPos, renderPose, sketch,
                                            cx + r * Math.cos(a0), cy + r * Math.sin(a0)),
                                    world(cameraPos, renderPose, sketch,
                                            cx + r * Math.cos(a1), cy + r * Math.sin(a1)),
                                    consColor);
                            drawn++;
                        }
                    }
                }
                case ARC -> {
                    final double sweep = sketch.arcSweep(entity);
                    final double r = Math.abs(sketch.arcRadius(entity));
                    if (!dashed) {
                        final int segs = Math.max(4,
                                (int) Math.ceil(CIRCLE_SEGMENTS * Math.abs(sweep)
                                        / (2.0 * Math.PI)));
                        for (int i = 0; i < segs; i++) {
                            final double[] p0 = sketch.arcPoint(entity, (double) i / segs);
                            final double[] p1 = sketch.arcPoint(entity, (double) (i + 1) / segs);
                            if (p0 == null || p1 == null) {
                                continue;
                            }
                            line(vc, pose,
                                    world(cameraPos, renderPose, sketch, p0[0], p0[1]),
                                    world(cameraPos, renderPose, sketch, p1[0], p1[1]),
                                    consColor);
                            drawn++;
                        }
                    } else {
                        final double period = SketchStyle.dashPeriodWorld();
                        final double arcLen = r * Math.abs(sweep);
                        final int dashes = Math.min(512, Math.max(4,
                                (int) Math.ceil(arcLen / period)));
                        final double on = SketchStyle.dashOnWorld() / period;
                        for (int i = 0; i < dashes; i++) {
                            final double t0 = (double) i / dashes;
                            final double t1 = (i + on) / dashes;
                            final double[] p0 = sketch.arcPoint(entity, t0);
                            final double[] p1 = sketch.arcPoint(entity, t1);
                            if (p0 == null || p1 == null) {
                                continue;
                            }
                            line(vc, pose,
                                    world(cameraPos, renderPose, sketch, p0[0], p0[1]),
                                    world(cameraPos, renderPose, sketch, p1[0], p1[1]),
                                    consColor);
                            drawn++;
                        }
                    }
                }
                default -> {
                    // 辅助的"点"不画虚线（点没有线可画）✓ 悬停时仍有关键点标识 ✓
                }
            }
        }
        return drawn;
    }

    /**
     * 给悬停中的图元标出**关键点**（直线：两端点 + 中点；圆/点：圆心或本身）。
     *
     * <p>标识画成**平面内的小方框**而不是世界坐标的十字：草图平面可以朝向任意方向，
     * 用世界轴画出来的"十字"只有正对着看才像十字，斜着看是一条线。
     */
    private static int drawKeyMarkers(final VertexConsumer vc, final PoseStack.Pose pose,
                                      final Vec3 cameraPos, final Pose3dc renderPose,
                                      final Sketch sketch, final Sketch.Entity entity) {
        final int[] v = entity.vars();
        int lines = 0;
        switch (entity.kind()) {
            case LINE -> {
                lines += marker(vc, pose, cameraPos, renderPose, sketch,
                        sketch.variable(v[0]), sketch.variable(v[1]));
                lines += marker(vc, pose, cameraPos, renderPose, sketch,
                        sketch.variable(v[2]), sketch.variable(v[3]));
                lines += marker(vc, pose, cameraPos, renderPose, sketch,
                        (sketch.variable(v[0]) + sketch.variable(v[2])) / 2.0,
                        (sketch.variable(v[1]) + sketch.variable(v[3])) / 2.0);
            }
            case CIRCLE, POINT -> lines += marker(vc, pose, cameraPos, renderPose, sketch,
                    sketch.variable(v[0]), sketch.variable(v[1]));
            default -> {
            }
        }
        return lines;
    }

    private static final float[] DRAG_GHOST_COLOR = {0.86f, 0.86f, 0.86f, 0.38f};

    /**
     * 被拖图元的原位置幽灵：世界空间半透明线，画在当前几何之前。
     * 圆/弧/贝塞尔按现有折线采样，屏幕尺寸不参与（它就是几何原样）。
     */
    private static int drawDragGhost(final VertexConsumer vc, final PoseStack.Pose pose,
                                     final Vec3 cameraPos, final Pose3dc renderPose,
                                     final Sketch sketch, final SketchSession.DragGhost ghost) {
        final double[] c = ghost.coords();
        int drawn = 0;
        switch (ghost.kind()) {
            case POINT -> {
                if (c.length < 2) {
                    return 0;
                }
                final Vec3 p = world(cameraPos, renderPose, sketch, c[0], c[1]);
                final double t = SketchStyle.pointHalfWorld();
                line(vc, pose, p.add(-t, 0, 0), p.add(t, 0, 0), DRAG_GHOST_COLOR);
                line(vc, pose, p.add(0, -t, 0), p.add(0, t, 0), DRAG_GHOST_COLOR);
                drawn = 2;
            }
            case LINE -> {
                if (c.length >= 4) {
                    line(vc, pose,
                            world(cameraPos, renderPose, sketch, c[0], c[1]),
                            world(cameraPos, renderPose, sketch, c[2], c[3]),
                            DRAG_GHOST_COLOR);
                    drawn = 1;
                }
            }
            case CIRCLE -> {
                if (c.length < 3) {
                    return 0;
                }
                final int segs = 48;
                Vec3 prev = null;
                for (int i = 0; i <= segs; i++) {
                    final double a = 2.0 * Math.PI * i / segs;
                    final Vec3 cur = world(cameraPos, renderPose, sketch,
                            c[0] + Math.abs(c[2]) * Math.cos(a),
                            c[1] + Math.abs(c[2]) * Math.sin(a));
                    if (prev != null) {
                        line(vc, pose, prev, cur, DRAG_GHOST_COLOR);
                        drawn++;
                    }
                    prev = cur;
                }
            }
            case ARC -> {
                if (c.length < 6) {
                    return 0;
                }
                final double r = Math.hypot(c[2] - c[0], c[3] - c[1]);
                final double a0 = Math.atan2(c[3] - c[1], c[2] - c[0]);
                final double a1 = Math.atan2(c[5] - c[1], c[4] - c[0]);
                double sweep = a1 - a0;
                while (sweep > Math.PI) {
                    sweep -= 2.0 * Math.PI;
                }
                while (sweep <= -Math.PI) {
                    sweep += 2.0 * Math.PI;
                }
                if (ghost.cw() && sweep > 0.0) {
                    sweep -= 2.0 * Math.PI;
                } else if (!ghost.cw() && sweep < 0.0) {
                    sweep += 2.0 * Math.PI;
                }
                final int segs = 32;
                Vec3 prev = null;
                for (int i = 0; i <= segs; i++) {
                    final double a = a0 + sweep * i / segs;
                    final Vec3 cur = world(cameraPos, renderPose, sketch,
                            c[0] + r * Math.cos(a), c[1] + r * Math.sin(a));
                    if (prev != null) {
                        line(vc, pose, prev, cur, DRAG_GHOST_COLOR);
                        drawn++;
                    }
                    prev = cur;
                }
            }
            case BEZIER -> {
                if (c.length < 8) {
                    return 0;
                }
                final int segs = 40;
                Vec3 prev = null;
                for (int i = 0; i <= segs; i++) {
                    final double t = (double) i / segs;
                    final double mt = 1.0 - t;
                    final double a = mt * mt * mt;
                    final double b = 3.0 * mt * mt * t;
                    final double d = 3.0 * mt * t * t;
                    final double e = t * t * t;
                    final double u = a * c[0] + b * c[2] + d * c[4] + e * c[6];
                    final double v = a * c[1] + b * c[3] + d * c[5] + e * c[7];
                    final Vec3 cur = world(cameraPos, renderPose, sketch, u, v);
                    if (prev != null) {
                        line(vc, pose, prev, cur, DRAG_GHOST_COLOR);
                        drawn++;
                    }
                    prev = cur;
                }
            }
            default -> {
            }
        }
        return drawn;
    }

    /** 平面内一个边长为 {@code 2*half} 的方框。返回画出的线段数（4）。 */
    private static int marker(final VertexConsumer vc, final PoseStack.Pose pose,
                             final Vec3 cameraPos, final Pose3dc renderPose,
                             final Sketch sketch, final double u, final double v) {
        final double half = SketchStyle.pointHalfWorld();
        final double[][] corners = {
                {u - half, v - half},
                {u + half, v - half},
                {u + half, v + half},
                {u - half, v + half},
        };
        for (int i = 0; i < 4; i++) {
            line(vc, pose,
                    world(cameraPos, renderPose, sketch, corners[i][0], corners[i][1]),
                    world(cameraPos, renderPose, sketch, corners[(i + 1) % 4][0],
                            corners[(i + 1) % 4][1]),
                    MARKER_COLOR);
        }
        return 4;
    }

    /** 圆用折线近似。 */
    private static int drawCircle(final VertexConsumer vc, final PoseStack.Pose pose,
                                  final Vec3 cameraPos, final Pose3dc renderPose,
                                  final Sketch sketch, final int[] v, final float[] color) {
        final double cx = sketch.variable(v[0]);
        final double cy = sketch.variable(v[1]);
        final double r = Math.abs(sketch.variable(v[2]));
        if (r < 1.0e-6) {
            return 0;
        }
        Vec3 prev = null;
        Vec3 first = null;
        for (int i = 0; i <= CIRCLE_SEGMENTS; i++) {
            final double a = 2.0 * Math.PI * i / CIRCLE_SEGMENTS;
            final Vec3 p = world(cameraPos, renderPose, sketch,
                    cx + r * Math.cos(a), cy + r * Math.sin(a));
            if (prev != null) {
                line(vc, pose, prev, p, color);
            } else {
                first = p;
            }
            prev = p;
        }
        // 闭口（最后一个点理论上等于第一个，但浮点误差会留一条缝）
        if (first != null && prev != null) {
            line(vc, pose, prev, first, color);
        }
        return CIRCLE_SEGMENTS + 1;
    }

    /**
     * 画当前工具的**形状预览**（橡皮筋）。
     *
     * <p>⚠ 预览必须**长得像将要生成的东西**：矩形预览就该是个矩形、圆预览就该是个圆。
     * 原来一律画一条直线（从上一个点到鼠标），玩家无法预判自己会画出什么 ——
     * 实测反馈就是「矩形和圆形的预览不能用一条直线」。
     *
     * <p>没有待画图元时什么都不画：橡皮筋的语义是"这一个图元还差一个点"。
     */
    private static void drawPreview(final VertexConsumer vc, final PoseStack.Pose pose,
                                    final Vec3 cameraPos, final Pose3dc renderPose,
                                    final Sketch sketch) {
        setQuadUp(renderPose, sketch);
        if (previewPoint == null) {
            return;
        }
        // ★ 预览线改成**和背景网格同一种呈现方式**（四边形细条 + SKETCH_GRID 类型）✓
        final MultiBufferSource.BufferSource quadBuf =
                immediate(1 << 16);
        final VertexConsumer vcq = quadBuf.getBuffer(ModRenderTypes.SKETCH_GRID);
        final var session = SketchClient.mode().session();
        final var pending = session.pendingPoints();
        if (pending.isEmpty()) {
            return;
        }
        final double[] a = pending.get(pending.size() - 1);
        final double bu = previewPoint[0];
        final double bv = previewPoint[1];
        switch (session.tool()) {
            case RECTANGLE -> {
                // 与按下时同一套取角规则（min/max），否则预览和实际画出来的会不一样
                final double u0 = Math.min(a[0], bu);
                final double u1 = Math.max(a[0], bu);
                final double v0 = Math.min(a[1], bv);
                final double v1 = Math.max(a[1], bv);
                previewLine(vc, pose, cameraPos, renderPose, sketch, u0, v0, u1, v0);
                previewLine(vc, pose, cameraPos, renderPose, sketch, u1, v0, u1, v1);
                previewLine(vc, pose, cameraPos, renderPose, sketch, u1, v1, u0, v1);
                previewLine(vc, pose, cameraPos, renderPose, sketch, u0, v1, u0, v0);
            }
            case CIRCLE -> {
                // 圆心 = 上一个点，半径 = 到鼠标的距离（与 addCircleFromTwoPoints 一致）
                final double r = Math.hypot(bu - a[0], bv - a[1]);
                Vec3 prev = null;
                for (int i = 0; i <= CIRCLE_SEGMENTS; i++) {
                    final double ang = 2.0 * Math.PI * i / CIRCLE_SEGMENTS;
                    final Vec3 p = world(cameraPos, renderPose, sketch,
                            a[0] + r * Math.cos(ang), a[1] + r * Math.sin(ang));
                    if (prev != null) {
                        quadLine(vcq, pose, prev, p, PREVIEW_COLOR);
                    }
                    prev = p;
                }
            }
            case ARC -> {
                // 圆心 → 起点 → 终点。前两次点击之后才谈得上弧。
                final double[] centre = pending.get(0);
                if (pending.size() < 2) {
                    // 只有圆心：光标在定**起点**（也就定了半径）→ 画一条半径线
                    previewLine(vc, pose, cameraPos, renderPose, sketch,
                            centre[0], centre[1], bu, bv);
                } else {
                    final double[] start = pending.get(1);
                    final double r = Math.hypot(start[0] - centre[0], start[1] - centre[1]);
                    if (r > 1.0e-9) {
                        final double a0 = Math.atan2(start[1] - centre[1], start[0] - centre[0]);
                        final double a1 = Math.atan2(bv - centre[1], bu - centre[0]);
                        // ⚠ 必须用与 Sketch.addArc **同一个** sweep 规则（永远从 a0 逆时针扫到 a1）。
                        // 各写一份的话，预览画的是劣弧、松手出来的是优弧 —— 又是"预览骗人"。
                        final double sweep = com.ovo.sablestopnow.sketch.SketchSession
                                .drawArcSweep(a0, a1, centre[0], centre[1], bu, bv);
                        final int segs = Math.max(4,
                                (int) Math.ceil(CIRCLE_SEGMENTS * Math.abs(sweep)
                                        / (2.0 * Math.PI)));
                        Vec3 prev = null;
                        for (int i = 0; i <= segs; i++) {
                            final double ang = a0 + sweep * i / segs;
                            final Vec3 p = world(cameraPos, renderPose, sketch,
                                    centre[0] + r * Math.cos(ang), centre[1] + r * Math.sin(ang));
                            if (prev != null) {
                                quadLine(vcq, pose, prev, p, PREVIEW_COLOR);
                            }
                            prev = p;
                        }
                        // 再把"圆心 → 光标"的半径方向画出来：终点只用来定**角度**、不看距离，
                        // 不画这条线玩家会以为终点的距离也参与定义。
                        previewLine(vc, pose, cameraPos, renderPose, sketch,
                                centre[0], centre[1], bu, bv);
                    }
                }
            }
            case BEZIER -> {
                // ★ 需求 ⑤：四次点击 P0 → C1 → P3 → C2 的实时预览 ✓
                //   落下第 3 点（P3）之后就要能看到**曲线** ✓（用户明确要求 ✓）
                final double[] p0 = pending.get(0);
                if (pending.size() == 1) {
                    // 只有 P0：光标在定手柄1的终点 C1
                    previewLine(vc, pose, cameraPos, renderPose, sketch, p0[0], p0[1], bu, bv);
                } else {
                    final double[] c1 = pending.get(1);
                    previewLine(vc, pose, cameraPos, renderPose, sketch, p0[0], p0[1], c1[0], c1[1]);
                    if (pending.size() == 2) {
                        // 已有 P0、C1：光标在定曲线的起点 P3 ⇒ 先画一条引导线
                        previewLine(vc, pose, cameraPos, renderPose, sketch, c1[0], c1[1], bu, bv);
                    } else {
                        // 已有 P0、C1、P3：光标在定 C2 ⇒ **画曲线预览** ✓ + 手柄2预览 ✓
                        final double[] p3 = pending.get(2);
                        previewLine(vc, pose, cameraPos, renderPose, sketch, p3[0], p3[1], bu, bv);
                        Vec3 prev = null;
                        final int segs = 40;
                        for (int i = 0; i <= segs; i++) {
                            final double t = (double) i / segs;
                            final double mt = 1.0 - t;
                            final double f0 = mt * mt * mt;
                            final double f1 = 3.0 * mt * mt * t;
                            final double f2 = 3.0 * mt * t * t;
                            final double f3 = t * t * t;
                            final double uu = f0 * p0[0] + f1 * c1[0] + f2 * bu + f3 * p3[0];
                            final double vv = f0 * p0[1] + f1 * c1[1] + f2 * bv + f3 * p3[1];
                            final Vec3 p = world(cameraPos, renderPose, sketch, uu, vv);
                            if (prev != null) {
                                quadLine(vcq, pose, prev, p, PREVIEW_COLOR);
                            }
                            prev = p;
                        }
                    }
                }
            }
            default -> {
                // LINE / SELECT：先画**推理虚线**，再画橡皮筋。
                // SolidWorks 的推理线：吸附到水平/竖直时，沿该方向画一条穿过落点的长虚线，
                // 让玩家看出"我正在被吸到这个方向上"。只有一条截短的橡皮筋是看不出来的。
                drawInferenceLine(vc, pose, cameraPos, renderPose, sketch, a[0], a[1], bu, bv);
                previewLine(vc, pose, cameraPos, renderPose, sketch, a[0], a[1], bu, bv);
            }
        }
        quadBuf.endBatch();
    }

    private static void previewLine(final VertexConsumer vc, final PoseStack.Pose pose,
                                    final Vec3 cameraPos, final Pose3dc renderPose,
                                    final Sketch sketch, final double u0, final double v0,
                                    final double u1, final double v1) {
        line(vc, pose, world(cameraPos, renderPose, sketch, u0, v0),
                world(cameraPos, renderPose, sketch, u1, v1), PREVIEW_COLOR);
    }

    /**
     * 画推理虚线：当前正在推理水平/竖直时，沿那个方向画一条穿过落点的**长虚线**。
     *
     * <p>方向来自 {@link SketchMode#previewOrtho()} —— 与真正落笔用的是**同一次**推理判断，
     * 所以虚线指的方向和最后画出来的线一定一致（不会出现"虚线说水平、画出来是斜的"）。
     * 长度与节距由 {@link SketchStyle} 按屏幕像素换算，缩放时不变。
     */
    private static void drawInferenceLine(final VertexConsumer vc, final PoseStack.Pose pose,
                                          final Vec3 cameraPos, final Pose3dc renderPose,
                                          final Sketch sketch, final double au, final double av,
                                          final double bu, final double bv) {
        final double ortho = SketchClient.mode().previewOrtho();
        if (ortho != 1.0 && ortho != 2.0) {
            return; // 没有推理方向（斜线）
        }
        // 水平推理 → 沿 u 延伸（v 锁定在落点的 v）；竖直推理 → 沿 v 延伸
        final double du = ortho == 1.0 ? 1.0 : 0.0;
        final double dv = ortho == 2.0 ? 1.0 : 0.0;
        final double cu = bu;
        final double cv = bv;
        // 用等间距短段画虚线，不引入新的 RenderType（线宽/深度设置都沿用 SKETCH_LINES）
        final double step = SketchStyle.dashPeriodWorld();
        final int dashes = Math.max(1,
                (int) Math.ceil(SketchStyle.inferenceLengthWorld() * 0.5 / step));
        for (int i = -dashes; i < dashes; i++) {
            final double s0 = i * step;
            final double s1 = s0 + SketchStyle.dashOnWorld();
            line(vc, pose,
                    world(cameraPos, renderPose, sketch, cu + du * s0, cv + dv * s0),
                    world(cameraPos, renderPose, sketch, cu + du * s1, cv + dv * s1),
                    INFERENCE_COLOR);
        }
    }

    // ==================================================================
    // 体素碰撞体实验的**可见参照**
    // ==================================================================

    /** 要画实验描边的结构；null = 不画。 */
    @Nullable
    private static UUID voxelDebugBody;

    /** 让实验描边显示在这个结构上（用户定的规矩：**测试物体必须有描边**）。 */
    public static void showVoxelDebugOutline(@Nullable final UUID body) {
        voxelDebugBody = body;
    }

    /** 实验描边的颜色（青绿，与紫色草图线、绿色碰撞盒都区分得开）。 */
    private static final float[] VOXEL_DEBUG_COLOR = {0.20f, 0.95f, 0.85f};

    /**
     * 把「体素碰撞体实验」的**隐形装置**画成线框，好让玩家知道它在哪、能对着它撞。
     *
     * <p>⚠⚠ **位置必须和服务端用同一套计算**，否则"描边在这儿、碰撞在那儿"，比不画还糟。
     * 服务端（{@code VoxelColliderTestService}）的取法是：
     * plot 包围盒的**中心 x/z**、**顶面 maxY + 2**。这里一个字都不许改。
     *
     * <p>形状也照抄实验：原点处一个**单位立方体**，x+2 处一个 **16 级台阶**（每级 1/16 高）。
     */
    private static void drawVoxelDebugOutline(final Map<UUID, ClientSubLevel> byId,
                                              final PoseStack.Pose pose, final Vec3 cameraPos) {
        final UUID body = voxelDebugBody;
        if (body == null) {
            return;
        }
        final ClientSubLevel sub = byId.get(body);
        if (sub == null) {
            return;
        }
        final dev.ryanhcode.sable.companion.math.Pose3dc renderPose = sub.renderPose();
        // ⚠⚠ 与服务端 VoxelColliderTestService **完全一致**：
        //   **不能用 `getPlot().getBoundingBox()`** —— 那是 plot 分配区域，不是结构实际范围；
        //   用它算出来的位置与结构无关（描边会落在地上）。
        //   结构真实范围是 `boundingBox()`，而它是**世界系**，必须逆变换回 plot 局部。
        final var wb = sub.boundingBox();
        final Vector3d a3 = renderPose.transformPositionInverse(
                new Vector3d(wb.minX(), wb.minY(), wb.minZ()), new Vector3d());
        final Vector3d b3 = renderPose.transformPositionInverse(
                new Vector3d(wb.maxX(), wb.maxY(), wb.maxZ()), new Vector3d());
        final Vector3d lo = a3.min(b3, new Vector3d());
        final Vector3d hi = a3.max(b3, new Vector3d());
        final double cx = (lo.x + hi.x) * 0.5;
        final double cz = (lo.z + hi.z) * 0.5;
        final double topY = hi.y + 2.0;
        // 独立缓冲源：从同一个 BufferSource 取第二种 RenderType 会让前一个 builder 结束
        // （我崩过：BufferBuilder.ensureBuilding 抛 "Not building!"）
        final MultiBufferSource.BufferSource dbg =
                immediate(1 << 16);
        final VertexConsumer vc = dbg.getBuffer(ModRenderTypes.LINES_NO_DEPTH);
        // ① 原点处的单位立方体（对照组）
        boxOutline(vc, pose, cameraPos, renderPose, cx, topY, cz, 1.0, 1.0, 1.0);
        // ② x+2 处的 16 级台阶：每级一个 1/16 高的薄盒，沿 x 递升
        final int steps = 16;
        for (int i = 0; i < steps; i++) {
            final double w = 1.0 / steps;
            final double h = (double) (i + 1) / steps;
            boxOutline(vc, pose, cameraPos, renderPose,
                    cx + 2.0 + (i + 0.5) * w, topY + h * 0.5, cz + 0.5,
                    w, h, 1.0);
        }
        // ③ **凸包对照组**（x+3 处，半径 1.5、高 3 的正棱柱）
        //
        // ⚠ 服务端（VoxelColliderTestService）把凸包放在 `poseX + 3.0`，而 poseX 是
        //   "结构中心相对父体质心"的 x —— 换回 plot 局部就是 `useX + 3.0`，而客户端的
        //   `cx` 就等于服务端的 `useX`（同一套 boundingBox + renderPose 计算）。
        //   所以这里画在 `cx + 3.0` 就和服务端请求的位置一致。
        //
        // ⚠⚠ **但"请求的位置"和"碰撞体实际出现的位置"是否一致，正是这次实验要验的东西** ——
        //   因为挂到刚体上的碰撞体坐标是**刚体局部**系，而刚体局部原点是质心还是结构原点
        //   我还没有实证。如果你看到描边在这里、碰撞却在别处（或根本碰不到），那说明
        //   需要减掉质心偏移 —— 这就是第一次调试要拿到的结论。
        boxOutline(vc, pose, cameraPos, renderPose, cx + 3.0, topY, cz, 3.0, 3.0, 3.0);
        dbg.endBatch();
    }

    /** 画一个 plot 局部的长方体线框（参数是**全尺寸**）。 */
    private static void boxOutline(final VertexConsumer vc, final PoseStack.Pose pose,
                                   final Vec3 cameraPos,
                                   final dev.ryanhcode.sable.companion.math.Pose3dc renderPose,
                                   final double cx, final double cy, final double cz,
                                   final double sx, final double sy, final double sz) {
        final Vec3[] c = new Vec3[8];
        int n = 0;
        // ⚠ 枚举顺序必须与下面 edges 的下标约定一致：
        //   位0 = x、位1 = y、位2 = z（-1 在前）
        for (int i = -1; i <= 1; i += 2) {
            for (int j = -1; j <= 1; j += 2) {
                for (int k = -1; k <= 1; k += 2) {
                    c[n++] = world(cameraPos, renderPose, new Vector3d(
                            cx + i * sx * 0.5, cy + j * sy * 0.5, cz + k * sz * 0.5));
                }
            }
        }
        final int[][] edges = {
                {0, 1}, {2, 3}, {4, 5}, {6, 7},   // 沿 z 的四条
                {0, 2}, {1, 3}, {4, 6}, {5, 7},   // 沿 y 的四条
                {0, 4}, {1, 5}, {2, 6}, {3, 7}};  // 沿 x 的四条
        for (final int[] e : edges) {
            line(vc, pose, c[e[0]], c[e[1]], VOXEL_DEBUG_COLOR);
        }
    }

    /** 带 alpha 的线段 ✓（鬼影用；顶点格式与原 {@link #line} 一致 ✓）。 */
    private static void lineA(final VertexConsumer vc, final PoseStack.Pose pose,
                              final Vec3 a, final Vec3 b, final float[] color, final float alpha) {
        vc.addVertex(pose, (float) a.x, (float) a.y, (float) a.z)
                .setColor(color[0], color[1], color[2], alpha)
                .setNormal(pose, 0.0f, 1.0f, 0.0f);
        vc.addVertex(pose, (float) b.x, (float) b.y, (float) b.z)
                .setColor(color[0], color[1], color[2], alpha)
                .setNormal(pose, 0.0f, 1.0f, 0.0f);
    }

    private static void line(final VertexConsumer vc, final PoseStack.Pose pose,
                             final Vec3 a, final Vec3 b, final float[] color) {
        // ★ 所有草图"线"都画成**相机空间里展开的细长四边形** ⇒ 与背景网格同一种 3D 呈现 ✓
        //   （原来是 GL 线：屏幕空间 1~4px、随抗锯齿发虚、与网格完全不是一回事 ✗）
        quadLine(vc, pose, a, b, color);
    }

    // ================= 草图背景网格（需求 ②） =================

    /** 网格半宽（格）：±40 ⇒ 80×80 格，足够罩住一个面上的草图 ✓ */
    private static final int GRID_HALF = 40;

    /**
     * **从配置重新读取 8 项颜色** ✓（item 2）。
     *
     * <p>每帧开始时调一次（8 次十六进制解析 ≈ 无开销）⇒ 玩家在调色里改完立刻生效 ✓
     * 解析失败一律回退默认值（见 {@link Colors}）✓
     */
    public static void reloadColors() {
        // ★★ bug 15 残留的真正原因：配置里的 `sketch_line` 注释就是
        //   “Sketch line **while editing**（草图线（编辑中））”—— 它是**编辑中**的颜色。
        //   以前 IDLE_COLOR 也取了它 ⇒ 退出草图后整张草图仍是那支青绿色，
        //   与“完全定义绿”几乎分不开，看起来就是绿线常驻 ✗
        //   ⇒ 非编辑状态用**参考几何色**（灰蓝）✓ 语义也正好是“这不是正在编辑的草图”。
        IDLE_COLOR = Colors.reference();
        EDITING_COLOR = Colors.sketchLine();
        FULLY_DEFINED_COLOR = Colors.fullyDefined();
        SELECTED_COLOR = Colors.selected();
        HOVER_COLOR = Colors.hover();
        CONSTRUCTION_COLOR = Colors.reference();
        PREVIEW_COLOR = Colors.dimension();
        final int grid = Colors.gridArgb();
        GRID_GREY = (((grid >> 16) & 0xFF) + ((grid >> 8) & 0xFF) + (grid & 0xFF)) / (3.0f * 255.0f);
    }

    /** 淡灰 #C8C8C8 ✓ */
    private static float GRID_GREY = 0.784f;

    /**
     * 画**草图常驻背景网格** ✓（需求 ②）。
     *
     * <p>规格（用户指定）：间距 **1 格**；网格线淡灰 70% 不透明、细线；
     * 背景同一淡灰 20% 不透明。范围 ±40 格，以草图原点 (0,0) 为中心 ✓
     * <p>用 **QUADS 细长条**画线（与 BOXES 同思路）⇒ 线宽跨平台一致 ✓
     * <p>网格**间距**是 1 世界格（长度随缩放），但**线宽**由 {@link SketchStyle}
     * 按屏幕像素换算 ⇒ 放大时不会变成粗条。
     */
    private static void drawSketchGrid(final VertexConsumer vc, final PoseStack.Pose pose,
                                       final Vec3 cameraPos, final Pose3dc renderPose,
                                       final Sketch sketch) {
        final double h = GRID_HALF;
        // ① 背景填充（20%）
        quad(vc, pose,
                world(cameraPos, renderPose, sketch, -h, -h),
                world(cameraPos, renderPose, sketch, h, -h),
                world(cameraPos, renderPose, sketch, h, h),
                world(cameraPos, renderPose, sketch, -h, h),
                GRID_GREY, 0.20f);
        // ② 网格线（70%）：竖线（沿 V 走）+ 横线（沿 U 走）
        final double w = SketchStyle.gridLineHalfWorld();
        for (int i = -GRID_HALF; i <= GRID_HALF; i++) {
            final double c = i;
            // 竖线：u = c
            quad(vc, pose,
                    world(cameraPos, renderPose, sketch, c - w, -h),
                    world(cameraPos, renderPose, sketch, c + w, -h),
                    world(cameraPos, renderPose, sketch, c + w, h),
                    world(cameraPos, renderPose, sketch, c - w, h),
                    GRID_GREY, 0.70f);
            // 横线：v = c
            quad(vc, pose,
                    world(cameraPos, renderPose, sketch, -h, c - w),
                    world(cameraPos, renderPose, sketch, h, c - w),
                    world(cameraPos, renderPose, sketch, h, c + w),
                    world(cameraPos, renderPose, sketch, -h, c + w),
                    GRID_GREY, 0.70f);
        }
    }

    /** 一个带 alpha 的四边形 ✓（顶点格式 POSITION_COLOR ✓ 给 {@code SKETCH_GRID} 用）。 */
    /**
     * 画**模型操作的黄色线框预览** ✓（item 5）。
     *
     * <p>走与草图线条**完全相同**的 3D 棒图元（`quadLine`）；颜色先用固定黄
     * `#FFD400`，M3 接调色表后改成可配置 ✓
     */
    private static int drawFeaturePreview(final VertexConsumer vcq, final PoseStack.Pose pose,
                                          final Vec3 cameraPos, final ClientSubLevel sub) {
        return drawFeaturePreviewPose(vcq, pose, cameraPos, sub.renderPose());
    }

    private static int drawFeaturePreviewPose(final VertexConsumer vcq, final PoseStack.Pose pose,
                                              final Vec3 cameraPos, final Pose3dc rp) {
        final java.util.List<com.ovo.sablestopnow.client.model.FeaturePreview.Seg> segs =
                com.ovo.sablestopnow.client.model.FeaturePreview.segments();
        final java.util.List<com.ovo.sablestopnow.client.model.FeaturePreview.Seg> refs =
                com.ovo.sablestopnow.client.model.FeaturePreview.refs();
        if (segs.isEmpty() && refs.isEmpty()) {
            return 0;
        }
        // 厚度方向：优先用基准面法线 ✓（没有就退回世界 +Y，仍比"屏幕线"好）
        final org.joml.Vector3d nrm = com.ovo.sablestopnow.client.model.FeaturePreview.normal();
        final org.joml.Vector3d wn = nrm == null ? new org.joml.Vector3d(0, 1, 0)
                : rp.transformPosition(nrm, new org.joml.Vector3d());
        final Vec3 up = new Vec3(wn.x, wn.y, wn.z);
        quadUp = up.lengthSqr() < 1.0e-9 ? new Vec3(0, 1, 0) : up.normalize();
        final float[] yellow = Colors.preview();
        // ★ 已选参考几何用**青色**，和黄色的"产物预览"区分开 ✓
        final float[] cyan = {0.25f, 0.95f, 0.98f};
        // 第二遍：**不做深度测试**再画一次（暗一点）⇒ 被模型挡住的那一半预览也看得见
        // （用户实测："双向拉伸/切割其中一个方向没有预览线框" —— 其实是被实体挡住了）
        final MultiBufferSource.BufferSource flatBuf =
                immediate(1 << 16);
        final VertexConsumer vflat = flatBuf.getBuffer(ModRenderTypes.SKETCH_LINES_QUADS_FLAT);
        final float[] dim = {yellow[0] * 0.55f, yellow[1] * 0.55f, yellow[2] * 0.55f};
        final float[] dimCyan = {cyan[0] * 0.55f, cyan[1] * 0.55f, cyan[2] * 0.55f};
        int drawn = 0;
        // ① 参考几何（面/棱）先画：它表示"你选中的东西"，任何时候都必须看得见 ✓
        for (final var seg : refs) {
            final Vec3 a = world(cameraPos, rp, seg.a());
            final Vec3 b = world(cameraPos, rp, seg.b());
            quadLine(vcq, pose, a, b, cyan);
            quadLine(vflat, pose, a, b, dimCyan);
            drawn++;
        }
        // ② 产物预览（黄色）
        for (final var seg : segs) {
            final Vec3 a = world(cameraPos, rp, seg.a());
            final Vec3 b = world(cameraPos, rp, seg.b());
            quadLine(vcq, pose, a, b, yellow);
            quadLine(vflat, pose, a, b, dim);
            drawn++;
        }
        flatBuf.endBatch();
        return drawn;
    }

    /**
     * 画**面/棱/点**的悬停预览 ✓（需求）。
     *
     * <ul>
     *   <li>面：半透明填充 + 边界描边（永远看得见 ✓ 用 NO_DEPTH_TEST 的线类型）</li>
     *   <li>棱：那条棱再加一道橙色粗线 ✓</li>
     *   <li>点：三个方向的短十字 ✓</li>
     * </ul>
     *
     * <p>两种 RenderType 各用**独立**的 BufferSource（同一个源取两个类型会互相截断 ✗
     * 这个坑本文件里已经踩过 ✓）
     */
    /** 切割/圆角特征的线框（它们没有 Placed，仅供树行高亮）。 */
    private static java.util.List<Vector3d[]> featureHighlightEdges(
            final Solid solid, final Level level,
            final java.util.List<Sketch> sketches) {
        final java.util.List<Vector3d[]> out = new java.util.ArrayList<>();
        final Sketch sk = solid.resolve(sketches);
        if (solid.shape() instanceof final Solid.Shape.Cut cut && sk != null) {
            out.addAll(com.ovo.sablestopnow.sketch.Extrude.prismEdges(sk, cut.params()));
        } else if (solid.shape() instanceof final Solid.Shape.RevolutionCut rc && sk != null) {
            out.addAll(com.ovo.sablestopnow.sketch.Revolve.edges(sk, rc.params()));
        } else if (solid.shape() instanceof final Solid.Shape.Fillet fillet) {
            // 圆角高亮直接画被选中的棱；用 filletBoxes 会把“要挖掉的楔块”
            // 画到材料外面去，看起来像偏到拉伸体之外。
            for (final Solid.Shape.EdgeRef ref : fillet.edges()) {
                if (ref.isCurve()) {
                    for (final double[] sg : ref.curveSegs()) {
                        out.add(new Vector3d[] {new Vector3d(sg[0], sg[1], sg[2]),
                                new Vector3d(sg[3], sg[4], sg[5])});
                    }
                } else {
                    out.add(new Vector3d[] {
                            new Vector3d(ref.ax(), ref.ay(), ref.az()),
                            new Vector3d(ref.bx(), ref.by(), ref.bz())});
                }
            }
        } else if (sk != null) {
            out.addAll(solid.edges(sk));
        }
        return out;
    }

    private static int drawFeatureHighlight(final PoseStack.Pose pose, final Vec3 cameraPos,
                                            final com.ovo.sablestopnow.client.model.FeatureHover.Hit fh) {
        int drawn = 0;
        final float[] fill = {1.00f, 0.82f, 0.25f, 0.20f};
        final float[] outline = {1.00f, 0.75f, 0.15f, 0.90f};
        final float[] hot = {1.00f, 0.45f, 0.10f, 1.00f};

        // ① 面填充（QUADS：把三角形补成退化四边形 ✓）
        final MultiBufferSource.BufferSource fillBuf =
                immediate(1 << 16);
        final VertexConsumer vf = fillBuf.getBuffer(ModRenderTypes.SKETCH_GRID);
        for (final Vec3[] tri : fh.worldTris()) {
            final Vec3 a = rel(tri[0], cameraPos);
            final Vec3 b = rel(tri[1], cameraPos);
            final Vec3 c = rel(tri[2], cameraPos);
            colourVertex(vf, pose, a, fill);
            colourVertex(vf, pose, b, fill);
            colourVertex(vf, pose, c, fill);
            colourVertex(vf, pose, c, fill);
        }
        fillBuf.endBatch();

        // ② 边界 / 棱 / 点
        final MultiBufferSource.BufferSource lineBuf =
                immediate(1 << 16);
        final VertexConsumer vl = lineBuf.getBuffer(ModRenderTypes.SKETCH_LINES_ON_TOP);
        for (final Vec3[] seg : fh.worldSegs()) {
            lineA(vl, pose, rel(seg[0], cameraPos), rel(seg[1], cameraPos), outline, 0.9f);
            drawn++;
        }
        // 棱高亮：曲线棱时 hotSegs = **整条弧**（不是被点中的那一小段）✓
        if (!fh.hotSegs().isEmpty()) {
            for (final Vec3[] seg : fh.hotSegs()) {
                lineA(vl, pose, rel(seg[0], cameraPos), rel(seg[1], cameraPos), hot, 1.0f);
                drawn++;
            }
        } else if (fh.kind() == com.ovo.sablestopnow.client.model.FeatureHover.Kind.EDGE
                && fh.index() >= 0 && fh.index() < fh.worldSegs().size()) {
            final Vec3[] seg = fh.worldSegs().get(fh.index());
            lineA(vl, pose, rel(seg[0], cameraPos), rel(seg[1], cameraPos), hot, 1.0f);
            lineA(vl, pose, rel(seg[0], cameraPos), rel(seg[1], cameraPos), hot, 1.0f);
            drawn += 2;
        }
        if (fh.kind() == com.ovo.sablestopnow.client.model.FeatureHover.Kind.VERTEX
                && fh.index() >= 0 && fh.index() < fh.worldVerts().size()) {
            final Vec3 v = fh.worldVerts().get(fh.index());
            final double d = 0.09;
            lineA(vl, pose, rel(v.add(-d, 0, 0), cameraPos), rel(v.add(d, 0, 0), cameraPos), hot, 1f);
            lineA(vl, pose, rel(v.add(0, -d, 0), cameraPos), rel(v.add(0, d, 0), cameraPos), hot, 1f);
            lineA(vl, pose, rel(v.add(0, 0, -d), cameraPos), rel(v.add(0, 0, d), cameraPos), hot, 1f);
            drawn += 3;
        }
        lineBuf.endBatch();
        return drawn;
    }

    private static Vec3 rel(final Vec3 world, final Vec3 cameraPos) {
        return new Vec3(world.x - cameraPos.x, world.y - cameraPos.y, world.z - cameraPos.z);
    }

    private static void colourVertex(final VertexConsumer vc, final PoseStack.Pose pose,
                                     final Vec3 p, final float[] c) {
        // ★ 修崩溃（ArrayIndexOutOfBounds: Index 3 out of bounds for length 3）✓
        //   图元颜色有 `{r,g,b}` 三元素（如 EDITING_COLOR / IDLE_COLOR）✗ 直接读 c[3] 就崩 ✓
        //   ⇒ 长度不足时按不透明处理 ✓
        vc.addVertex(pose, (float) p.x, (float) p.y, (float) p.z)
                .setColor(c[0], c[1], c[2], c.length > 3 ? c[3] : 1.0f);
    }

    /**
     * 尺寸线偏移 / 界线留缝 / 箭头尺寸：**全部走 {@link SketchStyle} 的像素换算**。
     * 不能再有固定世界格常量 —— 高倍放大时它们会变成巨物并互相遮挡。
     */
    /** 智能尺寸预览色（原 HUD 的黄色预览，改成 3D 后保持同一观感）✓ */
    private static final float[] SMART_PREVIEW_COLOR = {1.0f, 0.82f, 0.35f};

    /**
     * **智能尺寸的 3D 预览** ✓（用户要求：不要屏幕像素画，和草图线同一套渲染）
     *
     * <p>几何规则与已放置的尺寸完全一致（尺寸线 + 两条界线 + 两个 V 形箭头），
     * 只是颜色不同、尺寸线的偏移量跟着指针走 ⇒ 松手落下的位置就是预览看到的位置。
     */
    private static int drawSmartPreview3D(final VertexConsumer vcq, final PoseStack.Pose pose,
                                          final Vec3 cameraPos, final Pose3dc renderPose,
                                          final Sketch sketch) {
        final var session = SketchClient.mode().session();
        if (session == null
                || session.tool() != SketchSession.Tool.DIMENSION) {
            return 0;
        }
        final var picked = session.selection();
        if (picked.isEmpty() || picked.size() > 2) {
            return 0;
        }
        final var shown = com.ovo.sablestopnow.sketch.SketchMeasure.preview(
                sketch, picked, session.hoverU(), session.hoverV(), session.lockedVariant());
        if (shown == null) {
            return 0;
        }
        final String lk = shown.labelKey() == null ? "" : shown.labelKey();
        final int sk = shown.solverKind();
        if (lk.contains("angle") && shown.vars() != null && shown.vars().length >= 8) {
            return anglePreview3D(vcq, pose, cameraPos, renderPose, sketch, shown.vars());
        }
        final boolean horiz = sk == com.ovo.sablestopnow.sketch.SketchSolver.HORIZONTAL_DISTANCE
                || sk == com.ovo.sablestopnow.sketch.SketchSolver.HPOINT_LINE_DISTANCE
                || lk.contains("horizontal");
        final boolean vert = sk == com.ovo.sablestopnow.sketch.SketchSolver.VERTICAL_DISTANCE
                || sk == com.ovo.sablestopnow.sketch.SketchSolver.VPOINT_LINE_DISTANCE
                || lk.contains("vertical");
        final double[] ends = com.ovo.sablestopnow.sketch.SketchMeasure.endpointsOfVars(
                sketch, shown.solverKind(), shown.vars());
        if (ends == null) {
            return 0;
        }
        final double u1 = ends[0];
        final double v1 = ends[1];
        final double u2 = ends[2];
        final double v2 = ends[3];
        // 偏移方向：与已放置尺寸同一规则（水平沿 v、竖直沿 u、其它沿垂直连线）
        final double du;
        final double dv;
        if (horiz) {
            du = 0.0;
            dv = 1.0;
        } else if (vert) {
            du = 1.0;
            dv = 0.0;
        } else {
            final double ex = u2 - u1;
            final double ey = v2 - v1;
            final double el = Math.hypot(ex, ey);
            if (el < 1.0e-6) {
                return 0;
            }
            du = -ey / el;
            dv = ex / el;
        }
        // 尺寸线偏移 = 指针相对中点在法线方向上的投影（不小于一格最小量）
        final double midU = (u1 + u2) * 0.5;
        final double midV = (v1 + v2) * 0.5;
        final double perp = (session.hoverU() - midU) * du + (session.hoverV() - midV) * dv;
        // ★ 允许负偏移：光标移到尺寸线的另一侧时，预览线也要跟过去 ✓
        //   （原来的 Math.max(SketchStyle.dimensionOffsetWorld(), perp) 把它永远钉在正侧，用户实测"只能在一侧"）
        final double off = Math.abs(perp) < SketchStyle.dimensionOffsetWorld()
                ? (perp < 0.0 ? -SketchStyle.dimensionOffsetWorld() : SketchStyle.dimensionOffsetWorld())
                : perp;
        final double a1;
        final double b1;
        final double a2;
        final double b2;
        if (horiz) {
            final double lineV = midV + off;
            a1 = u1;
            b1 = lineV;
            a2 = u2;
            b2 = lineV;
        } else if (vert) {
            final double lineU = midU + off;
            a1 = lineU;
            b1 = v1;
            a2 = lineU;
            b2 = v2;
        } else {
            a1 = u1 + du * off;
            b1 = v1 + dv * off;
            a2 = u2 + du * off;
            b2 = v2 + dv * off;
        }
        int drawn = 0;
        seg3(vcq, pose, cameraPos, renderPose, sketch, a1, b1, a2, b2, SMART_PREVIEW_COLOR);
        drawn++;
        ext3(vcq, pose, cameraPos, renderPose, sketch, u1, v1, a1, b1, SMART_PREVIEW_COLOR);
        ext3(vcq, pose, cameraPos, renderPose, sketch, u2, v2, a2, b2, SMART_PREVIEW_COLOR);
        drawn += 2;
        drawn += arrow3(vcq, pose, cameraPos, renderPose, sketch, a1, b1, a2, b2,
                SMART_PREVIEW_COLOR);
        drawn += arrow3(vcq, pose, cameraPos, renderPose, sketch, a2, b2, a1, b1,
                SMART_PREVIEW_COLOR);
        return drawn;
    }

    /**
     * **3D 尺寸线** ✓ —— 尺寸线 / 界线 / 箭头都按"草图平面里的几何"算，
     * 再换算到世界并画成细长四边形（与背景网格同一种呈现 ✓）。
     *
     * <p>只处理**线性尺寸**（距离 / 水平 / 竖直 / 点到线 / 线线距 / 半径直径）✓；
     * 角度尺寸仍是 HUD 里的弧线（它的几何是圆弧，另做）。
     */
    private static int drawDimensions3D(final VertexConsumer vcq, final PoseStack.Pose pose,
                                        final Vec3 cameraPos, final Pose3dc renderPose,
                                        final Sketch sketch) {
        setQuadUp(renderPose, sketch);
        int drawn = 0;
        final java.util.List<com.ovo.sablestopnow.sketch.SketchMeasure.Dimension> dims =
                com.ovo.sablestopnow.sketch.SketchMeasure.existingDimensions(sketch);
        if (dims.isEmpty()) {
            return 0;
        }
        final float[] white = {1.0f, 1.0f, 1.0f};
        DIM_TEXT_ANCHORS.clear();
        final StringBuilder diag = new StringBuilder("dims=" + dims.size());
        for (final var d : dims) {
            if (d.labelKey() != null && d.labelKey().contains("angle")) {
                // ★ 角度尺寸也改 3D：平面内折线弧 + 两端切向箭头 ✓
                drawn += angleDim3D(vcq, pose, cameraPos, renderPose, sketch, d, white);
                continue;
            }
            final double[] ends = com.ovo.sablestopnow.sketch.SketchMeasure.endpointsOf(sketch, d);
            diag.append(' ').append(d.labelKey() == null ? "?" : d.labelKey())
                    .append(ends == null ? ":noEnds" : ":ok");
            if (ends == null) {
                continue;
            }
            final double u1 = ends[0];
            final double v1 = ends[1];
            final double u2 = ends[2];
            final double v2 = ends[3];
            final String lk = d.labelKey() == null ? "" : d.labelKey();
            final boolean horiz = d.solverKind()
                    == com.ovo.sablestopnow.sketch.SketchSolver.HORIZONTAL_DISTANCE
                    || d.solverKind()
                    == com.ovo.sablestopnow.sketch.SketchSolver.HPOINT_LINE_DISTANCE
                    || lk.contains("horizontal");
            final boolean vert = d.solverKind()
                    == com.ovo.sablestopnow.sketch.SketchSolver.VERTICAL_DISTANCE
                    || d.solverKind()
                    == com.ovo.sablestopnow.sketch.SketchSolver.VPOINT_LINE_DISTANCE
                    || lk.contains("vertical");
            // 偏移方向：水平尺寸沿 v 偏、竖直尺寸沿 u 偏、其它沿"垂直连线"偏 ✓
            double du = 0;
            double dv = 0;
            if (horiz) {
                dv = SketchStyle.dimensionOffsetWorld();
            } else if (vert) {
                du = SketchStyle.dimensionOffsetWorld();
            } else {
                final double ex = u2 - u1;
                final double ey = v2 - v1;
                final double el = Math.hypot(ex, ey);
                if (el > 1.0e-6) {
                    du = -ey / el * SketchStyle.dimensionOffsetWorld();
                    dv = ex / el * SketchStyle.dimensionOffsetWorld();
                } else {
                    dv = SketchStyle.dimensionOffsetWorld();
                }
            }
            // ★ 拖动（修用户实测"一按下就瞬移到鼠标下方"✗）：
            //   ① 基准必须取**端点中点** —— 不能取 d.anchorU/V ✗：
            //      半径/直径的 anchor 是 "center + r + 20" 的旧屏幕式位置 ✗
            //      ⇒ 一按下 perp 就差了 20 格 ⇒ 整条尺寸线瞬移 ✓（根因）
            //   ② 拖动量取**绝对值**（原来在 SketchStyle.dimensionOffsetWorld() 上再加 perp ⇒ 按下瞬间
            //      多跳一个偏移量 ✗）
            //   ③ 尺寸线只沿**垂直于自身**的方向移动（SolidWorks ✓）：
            //      数字可以沿线的方向滑动 ✓ 但界线始终垂直于尺寸线 ✓（不会变斜）
            final double[] labelOv =
                    com.ovo.sablestopnow.client.SketchHud.labelOverride(d.constraintIndex());
            final double midU = (u1 + u2) * 0.5;
            final double midV = (v1 + v2) * 0.5;
            if (labelOv != null) {
                final double offLen = Math.hypot(du, dv);
                if (offLen > 1.0e-6) {
                    final double nx = du / offLen;
                    final double ny = dv / offLen;
                    final double perp = (labelOv[0] - midU) * nx
                            + (labelOv[1] - midV) * ny;
                    du = nx * perp;
                    dv = ny * perp;
                }
            }
            // 尺寸线两端（几何点 + 偏移）✓
            final double a1;
            final double b1;
            final double a2;
            final double b2;
            if (horiz) {
                final double lineV = midV + dv;
                a1 = u1;
                b1 = lineV;
                a2 = u2;
                b2 = lineV;
            } else if (vert) {
                final double lineU = midU + du;
                a1 = lineU;
                b1 = v1;
                a2 = lineU;
                b2 = v2;
            } else {
                a1 = u1 + du;
                b1 = v1 + dv;
                a2 = u2 + du;
                b2 = v2 + dv;
            }
            // ★ 发布数字的位置：拖动时**投影到尺寸线上**（数字永远贴着线 ✓）；
            //   没拖动时 = 尺寸线中点（两条界线之间 ✓）。
            final double[] anchor;
            if (labelOv != null) {
                final double lx = a2 - a1;
                final double ly = b2 - b1;
                final double ll = lx * lx + ly * ly;
                if (ll > 1.0e-12) {
                    final double along = ((labelOv[0] - (a1 + a2) * 0.5) * lx
                            + (labelOv[1] - (b1 + b2) * 0.5) * ly) / ll;
                    anchor = new double[] {
                            (a1 + a2) * 0.5 + lx * along,
                            (b1 + b2) * 0.5 + ly * along};
                } else {
                    anchor = labelOv;
                }
            } else {
                anchor = new double[] {(a1 + a2) * 0.5, (b1 + b2) * 0.5};
            }
            DIM_TEXT_ANCHORS.put(d.constraintIndex(), anchor);
            // 尺寸线本体
            seg3(vcq, pose, cameraPos, renderPose, sketch, a1, b1, a2, b2, white);
            drawn++;
            // 界线：几何点 → 尺寸线（留缝 / 超出）✓
            ext3(vcq, pose, cameraPos, renderPose, sketch, u1, v1, a1, b1, white);
            ext3(vcq, pose, cameraPos, renderPose, sketch, u2, v2, a2, b2, white);
            drawn += 2;
            // 箭头（两端各两条短线，±25°）✓
            // ★ 半径/直径的箭头规范化：半径**只在圆周端**画箭头；直径两端都画 ✓
            //   （用户："半径/直径的尺寸线要过圆心、只在圆周端有箭头"✓）
            if (lk.contains("radius")) {
                drawn += arrow3(vcq, pose, cameraPos, renderPose, sketch, a2, b2, a1, b1, white);
            } else {
                drawn += arrow3(vcq, pose, cameraPos, renderPose, sketch, a1, b1, a2, b2, white);
                drawn += arrow3(vcq, pose, cameraPos, renderPose, sketch, a2, b2, a1, b1, white);
            }
        }
        final String diagText = diag.toString();
        if (!diagText.equals(lastDim3dDiag)) {
            lastDim3dDiag = diagText;
            com.ovo.sablestopnow.SablestopNow.LOGGER.info("[dim3d] {}", diagText);
        }
        return drawn;
    }

    /** 每帧发布的尺寸线中点（平面 uv）✓ —— HUD 把数字放在这里（两界线之间）。 */
    private static final java.util.Map<Integer, double[]> DIM_TEXT_ANCHORS = new java.util.HashMap<>();

    /** 尺寸线中点；没有（非线性尺寸等）= null ✓ */
    public static double[] dimTextAnchor(final int constraintIndex) {
        final double[] a = DIM_TEXT_ANCHORS.get(constraintIndex);
        return a == null ? null : new double[] {a[0], a[1]};
    }

    /** 约束被删除后搬移以"约束下标"为键的图元状态 ✓（下标会整体前移一位） */
    public static void onConstraintRemoved(final int index) {
        if (index < 0) {
            return;
        }
        final java.util.Map<Integer, double[]> next = new java.util.HashMap<>();
        for (final var e : DIM_TEXT_ANCHORS.entrySet()) {
            final int k = e.getKey();
            if (k == index) {
                continue;
            }
            next.put(k > index ? k - 1 : k, e.getValue());
        }
        DIM_TEXT_ANCHORS.clear();
        DIM_TEXT_ANCHORS.putAll(next);
    }

    private static String lastDim3dDiag = "";

    private static String lastQuadDiag = "";

    /** 角度尺寸预览：用 3D 折线画弧 + 两条半径线，风格与草图线条一致。 */
    private static int anglePreview3D(final VertexConsumer vcq, final PoseStack.Pose pose,
                                      final Vec3 cameraPos, final Pose3dc renderPose,
                                      final Sketch sketch, final int[] v) {
        final double ax0 = sketch.variable(v[0]);
        final double ay0 = sketch.variable(v[1]);
        final double ax1 = sketch.variable(v[2]);
        final double ay1 = sketch.variable(v[3]);
        final double bx0 = sketch.variable(v[4]);
        final double by0 = sketch.variable(v[5]);
        final double bx1 = sketch.variable(v[6]);
        final double by1 = sketch.variable(v[7]);
        final double[] ip = intersectUv(ax0, ay0, ax1, ay1, bx0, by0, bx1, by1);
        if (ip == null) {
            return 0;
        }
        final double[] da = farEnd(ip[0], ip[1], ax0, ay0, ax1, ay1);
        final double[] db = farEnd(ip[0], ip[1], bx0, by0, bx1, by1);
        if (da == null || db == null) {
            return 0;
        }
        final double a0 = Math.atan2(da[1], da[0]);
        final double a1 = Math.atan2(db[1], db[0]);
        double sweep = a1 - a0;
        while (sweep > Math.PI) {
            sweep -= 2.0 * Math.PI;
        }
        while (sweep < -Math.PI) {
            sweep += 2.0 * Math.PI;
        }
        final double r = 0.8;
        final float[] col = PREVIEW_COLOR;
        int drawn = 0;
        double pu = ip[0] + Math.cos(a0) * r;
        double pv = ip[1] + Math.sin(a0) * r;
        for (int k = 1; k <= 24; k++) {
            final double ang = a0 + sweep * k / 24.0;
            final double cu = ip[0] + Math.cos(ang) * r;
            final double cv = ip[1] + Math.sin(ang) * r;
            seg3(vcq, pose, cameraPos, renderPose, sketch, pu, pv, cu, cv, col);
            pu = cu;
            pv = cv;
            drawn++;
        }
        // 两条半径线（从交点到弧端点），和草图线条同一套 3D 细条。
        seg3(vcq, pose, cameraPos, renderPose, sketch, ip[0], ip[1],
                ip[0] + da[0] * r, ip[1] + da[1] * r, col);
        seg3(vcq, pose, cameraPos, renderPose, sketch, ip[0], ip[1],
                ip[0] + db[0] * r, ip[1] + db[1] * r, col);
        return drawn + 2;
    }

    /** 角度尺寸的 3D 弧（半径 0.8 格、16 段折线 + 两端切向箭头）✓ */
    private static int angleDim3D(final VertexConsumer vcq, final PoseStack.Pose pose,
                                  final Vec3 cameraPos, final Pose3dc renderPose,
                                  final Sketch sketch,
                                  final com.ovo.sablestopnow.sketch.SketchMeasure.Dimension d,
                                  final float[] white) {
        final java.util.List<com.ovo.sablestopnow.sketch.Sketch.Constraint> cs = sketch.constraints();
        final int ci = d.constraintIndex();
        if (ci < 0 || ci >= cs.size()) {
            return 0;
        }
        final int[] v = cs.get(ci).operands();
        if (v.length < 8) {
            return 0;
        }
        final double ax0 = sketch.variable(v[0]);
        final double ay0 = sketch.variable(v[1]);
        final double ax1 = sketch.variable(v[2]);
        final double ay1 = sketch.variable(v[3]);
        final double bx0 = sketch.variable(v[4]);
        final double by0 = sketch.variable(v[5]);
        final double bx1 = sketch.variable(v[6]);
        final double by1 = sketch.variable(v[7]);
        final double[] ip = intersectUv(ax0, ay0, ax1, ay1, bx0, by0, bx1, by1);
        if (ip == null) {
            return 0;
        }
        // 每条线取"离交点较远"的那一端定方向（这样弧落在两条线张开的一侧 ✓）
        final double[] da = farEnd(ip[0], ip[1], ax0, ay0, ax1, ay1);
        final double[] db = farEnd(ip[0], ip[1], bx0, by0, bx1, by1);
        if (da == null || db == null) {
            return 0;
        }
        final double a0 = Math.atan2(da[1], da[0]);
        final double a1 = Math.atan2(db[1], db[0]);
        double sweep = a1 - a0;
        while (sweep > Math.PI) {
            sweep -= 2 * Math.PI;
        }
        while (sweep < -Math.PI) {
            sweep += 2 * Math.PI;
        }
        // ★ 角度尺寸拖动：数字覆盖位置只控制**弧半径**（角度本身不变）。
        //   这样数字始终落在弧上，拖动时整条角度尺寸跟着走，而不是数字单独飞。
        final double[] labelOv = SketchHud.labelOverride(ci);
        final double midAngle = a0 + sweep * 0.5;
        final double midUx = Math.cos(midAngle);
        final double midUy = Math.sin(midAngle);
        double r = 0.8;
        if (labelOv != null) {
            final double proj = (labelOv[0] - ip[0]) * midUx
                    + (labelOv[1] - ip[1]) * midUy;
            r = Math.max(0.15, Math.min(5.0, Math.abs(proj)));
        }
        DIM_TEXT_ANCHORS.put(ci, new double[] {ip[0] + midUx * r, ip[1] + midUy * r});
        final int steps = 16;
        int drawn = 0;
        double pu = ip[0] + Math.cos(a0) * r;
        double pv = ip[1] + Math.sin(a0) * r;
        for (int k = 1; k <= steps; k++) {
            final double ang = a0 + sweep * k / steps;
            final double cu = ip[0] + Math.cos(ang) * r;
            final double cv = ip[1] + Math.sin(ang) * r;
            seg3(vcq, pose, cameraPos, renderPose, sketch, pu, pv, cu, cv, white);
            drawn++;
            pu = cu;
            pv = cv;
        }
        // 两端切向箭头（沿弧的切线方向）✓
        final double endA = a0;
        final double endB = a0 + sweep;
        final double sign = sweep >= 0 ? 1.0 : -1.0;
        final double tAx = -Math.sin(endA) * sign;
        final double tAy = Math.cos(endA) * sign;
        final double tBx = -Math.sin(endB) * sign;
        final double tBy = Math.cos(endB) * sign;
        final double tipAu = ip[0] + Math.cos(endA) * r;
        final double tipAv = ip[1] + Math.sin(endA) * r;
        final double tipBu = ip[0] + Math.cos(endB) * r;
        final double tipBv = ip[1] + Math.sin(endB) * r;
        drawn += arrow3(vcq, pose, cameraPos, renderPose, sketch, tipAu, tipAv,
                tipAu - tAx, tipAv - tAy, white);
        drawn += arrow3(vcq, pose, cameraPos, renderPose, sketch, tipBu, tipBv,
                tipBu - tBx, tipBv - tBy, white);
        return drawn;
    }

    /** 两线段交点（平面 uv）✓，平行返回 null */
    private static double[] intersectUv(final double ax0, final double ay0, final double ax1,
                                        final double ay1, final double bx0, final double by0,
                                        final double bx1, final double by1) {
        final double d1x = ax1 - ax0;
        final double d1y = ay1 - ay0;
        final double d2x = bx1 - bx0;
        final double d2y = by1 - by0;
        final double den = d1x * d2y - d1y * d2x;
        if (Math.abs(den) < 1.0e-9) {
            return null;
        }
        final double t = ((bx0 - ax0) * d2y - (by0 - ay0) * d2x) / den;
        return new double[] {ax0 + d1x * t, ay0 + d1y * t};
    }

    /** 取"离交点更远"的那一端的方向（单位向量）✓ */
    private static double[] farEnd(final double ix, final double iy, final double x0,
                                   final double y0, final double x1, final double y1) {
        final double d0 = Math.hypot(x0 - ix, y0 - iy);
        final double d1 = Math.hypot(x1 - ix, y1 - iy);
        final double x = d0 >= d1 ? x0 : x1;
        final double y = d0 >= d1 ? y0 : y1;
        final double len = Math.hypot(x - ix, y - iy);
        if (len < 1.0e-9) {
            return null;
        }
        return new double[] {(x - ix) / len, (y - iy) / len};
    }

    /** 平面里的一条线段 ⇒ 世界细条 ✓。 */
    private static void seg3(final VertexConsumer vcq, final PoseStack.Pose pose,
                             final Vec3 cameraPos, final Pose3dc renderPose, final Sketch sketch,
                             final double ua, final double va, final double ub, final double vb,
                             final float[] colour) {
        // ★★ 修崩溃级坐标 bug："转视角时尺寸线朝错误方向漂、看着像错误换算到屏幕"✗✗
        //   `world(...)` 返回的**已经是相机相对坐标**（内部减过 cameraPos ✓）
        //   ⇒ 这里**不能再 rel(..., cameraPos)** 减第二遍 ✗ 否则整条尺寸线被平移了 -cameraPos，
        //     相机一动它就跑偏 ✓（"全是像素线"也是因为画到了远处/极近处）
        final Vec3 a = world(cameraPos, renderPose, sketch, ua, va);
        final Vec3 b = world(cameraPos, renderPose, sketch, ub, vb);
        // 尺寸线/界线比图元线更细；不参与 barScale 悬停加粗。
        quadLine(vcq, pose, a, b, colour, SketchStyle.dimensionLineHalfWorld());
    }

    /** 界线：从几何点引到尺寸线端点（两端各留缝/超出）✓。 */
    private static void ext3(final VertexConsumer vcq, final PoseStack.Pose pose,
                             final Vec3 cameraPos, final Pose3dc renderPose, final Sketch sketch,
                             final double pu, final double pv,
                             final double qu, final double qv, final float[] colour) {
        final double dx = qu - pu;
        final double dy = qv - pv;
        final double len = Math.hypot(dx, dy);
        if (len < SketchStyle.dimensionGapWorld() + SketchStyle.dimensionOverWorld() + 1.0e-6) {
            seg3(vcq, pose, cameraPos, renderPose, sketch, pu, pv, qu, qv, colour);
            return;
        }
        final double ux = dx / len;
        final double uy = dy / len;
        seg3(vcq, pose, cameraPos, renderPose, sketch,
                pu + ux * SketchStyle.dimensionGapWorld(), pv + uy * SketchStyle.dimensionGapWorld(),
                qu + ux * SketchStyle.dimensionOverWorld(), qv + uy * SketchStyle.dimensionOverWorld(), colour);
    }

    /** 尺寸线一端的箭头（两条斜线）✓。 */
    private static int arrow3(final VertexConsumer vcq, final PoseStack.Pose pose,
                              final Vec3 cameraPos, final Pose3dc renderPose, final Sketch sketch,
                              final double tipU, final double tipV,
                              final double fromU, final double fromV, final float[] colour) {
        final double dx = tipU - fromU;
        final double dy = tipV - fromV;
        final double len = Math.hypot(dx, dy);
        if (len < 1.0e-6) {
            return 0;
        }
        final double ux = dx / len;
        final double uy = dy / len;
        final double px = -uy;
        final double py = ux;
        final double s = SketchStyle.dimensionArrowWorld();
        final double spread = 0.42;
        seg3(vcq, pose, cameraPos, renderPose, sketch, tipU, tipV,
                tipU - ux * s + px * s * spread, tipV - uy * s + py * s * spread, colour);
        seg3(vcq, pose, cameraPos, renderPose, sketch, tipU, tipV,
                tipU - ux * s - px * s * spread, tipV - uy * s - py * s * spread, colour);
        return 2;
    }

    /**
     * 画细条时的"平面法线"（世界方向）✓ —— 决定细条**躺在哪个平面里**。
     *
     * <p>必须与**背景网格**一致：网格的细条躺在草图平面上（会随视角压扁）✓
     * 而不是朝向相机的广告牌（那样看什么都像屏幕线 ✗）。
     * 每次画某张草图前由 {@code setQuadUp(...)} 设置 ✓
     */
    private static Vec3 quadUp;

    /** 本帧写进"草图线条"缓冲的细条数（诊断用 ✓）。 */
    private static int quadsWritten;

    /** 用某张草图的平面法线设置细条的躺平面 ✓（方向用渲染 pose 旋转到世界）✓ */
    private static void setQuadUp(final Pose3dc renderPose, final Sketch sketch) {
        if (renderPose == null || sketch == null || sketch.plane() == null) {
            quadUp = new Vec3(0, 1, 0);
            return;
        }
        final org.joml.Vector3d w = renderPose.transformNormal(
                sketch.plane().normal(), new org.joml.Vector3d());
        final Vec3 v = new Vec3(w.x, w.y, w.z);
        quadUp = v.lengthSqr() < 1.0e-9 ? new Vec3(0, 1, 0) : v.normalize();
    }

    /** 细条半宽（格）✓ 与背景网格同一档。 */
    /**
     * 画草图里的**文字图元** ✓（item 3）。
     *
     * <p>做法：把文字放在该矩形**左上角**的平面上，缩放到格、按需旋转，
     * 然后用 {@code Font.drawInBatch} 画成**面向相机**的公告牌（不随视角消失、可读）✓
     * 退出草图后照样显示 ⇒ 满足"常驻显示于此" ✓
     */
    private static int drawSketchTexts(final PoseStack.Pose pose, final Vec3 cameraPos,
                                       final Pose3dc renderPose, final Sketch sketch) {
        final java.util.List<Sketch.TextNote> texts = sketch.texts();
        if (texts.isEmpty()) {
            return 0;
        }
        final com.ovo.sablestopnow.sketch.SketchPlane plane = sketch.plane();
        if (plane == null) {
            return 0;
        }
        final net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (System.currentTimeMillis() - lastTextDrawLog > 3000L) {
            lastTextDrawLog = System.currentTimeMillis();
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[sketch-text] draw n={} sketch={}", texts.size(), sketch.id());
        }
        final MultiBufferSource.BufferSource buf = mc.renderBuffers().bufferSource();
        final MultiBufferSource.BufferSource quadBuf =
                immediate(1 << 16);
        final VertexConsumer vcq = quadBuf.getBuffer(ModRenderTypes.SKETCH_GRID);
        int drawn = 0;
        // 草图平面的基向量（世界方向）—— 文字**贴着基准面**写，不再朝相机 ✓
        // ★ 基向量必须经过 renderPose 变换到**渲染空间**（子结构是有旋转的）✓
        final org.joml.Vector3d o0 = renderPose.transformPosition(new org.joml.Vector3d(0, 0, 0),
                new org.joml.Vector3d());
        final org.joml.Vector3d uW = renderPose.transformPosition(
                        new org.joml.Vector3d(plane.axisU()), new org.joml.Vector3d())
                .sub(o0).normalize();
        final org.joml.Vector3d vW = renderPose.transformPosition(
                        new org.joml.Vector3d(plane.axisV()), new org.joml.Vector3d())
                .sub(o0).normalize();
        final org.joml.Vector3d nW = new org.joml.Vector3d(uW).cross(vW).normalize();
        for (final Sketch.TextNote note : texts) {
            // ① 辅助线长方形（用户要求"本质是辅助线组成的长方形"）✓
            final double u0 = note.u();
            final double v0 = note.v();
            final double u1 = note.u() + note.w();
            final double v1 = note.v() + note.h();
            final Vec3 c00 = world(cameraPos, renderPose, sketch, u0, v0);
            final Vec3 c10 = world(cameraPos, renderPose, sketch, u1, v0);
            final Vec3 c11 = world(cameraPos, renderPose, sketch, u1, v1);
            final Vec3 c01 = world(cameraPos, renderPose, sketch, u0, v1);
            final float[] boxColour = Colors.reference();
            quadLine(vcq, pose, c00, c10, boxColour);
            quadLine(vcq, pose, c10, c11, boxColour);
            quadLine(vcq, pose, c11, c01, boxColour);
            quadLine(vcq, pose, c01, c00, boxColour);

            // ② 文字：贴在平面内（+X = axisU，+Y = -axisV）✓
            final Vec3 at = c01; // 左上角
            final org.joml.Matrix4f m = new org.joml.Matrix4f(pose.pose())
                    .translate((float) at.x, (float) at.y, (float) at.z)
                    .mul(new org.joml.Matrix4f()
                            // JOML 的 set(m00,m01,m02,m03, m10,...) 里 mXY = 第 X 列第 Y 行
                            // ⇒ 第 0 列 = uW（文字右方）、第 1 列 = -vW（屏幕 y 向下）、
                            //    第 2 列 = -nW（朝屏幕里）✓ 以前把列写成了行 ⇒ 文字沿法线"竖"出去了 ✗
                            .set((float) uW.x, (float) uW.y, (float) uW.z, 0.0f,
                                    (float) -vW.x, (float) -vW.y, (float) -vW.z, 0.0f,
                                    (float) -nW.x, (float) -nW.y, (float) -nW.z, 0.0f,
                                    0.0f, 0.0f, 0.0f, 1.0f))
                    .rotateZ((float) Math.toRadians(-note.rotationDeg()))
                    // 字体内部行高是 9 单位 ⇒ 矩阵缩放 = 目标世界高度 / 9。
                    // textHeightWorld 已按当前 wpp 换算 ⇒ 正视时屏幕高度固定；
                    // note.scale 仍是玩家自己的相对倍率。
                    .scale((float) (SketchStyle.textHeightWorld() / 9.0)
                            * (float) Math.max(0.25, Math.min(8.0, note.scale())));
            final String[] lines = (note.text() == null ? "" : note.text()).split("\n", -1);
            final int colour = (note.argb() & 0xFFFFFF) | 0xFF000000;
            // ★ bug ⑤（用户方案）：在草图平面**两侧极近处各画一遍**，用**有深度测试**的通道 ✓
            //   草图贴在模型表面时必有一份在外侧 ⇒ 一定可见；另一份被正常遮挡 ⇒ 透视正确 ✓
            final float eps = 0.012f;
            for (final int side : new int[] {-1, 1}) {
                final org.joml.Matrix4f m2 = new org.joml.Matrix4f(m)
                        .translate((float) (side * eps * nW.x),
                                (float) (side * eps * nW.y),
                                (float) (side * eps * nW.z));
                for (int li = 0; li < lines.length; li++) {
                    mc.font.drawInBatch(lines[li], 0, li * 9, colour, false, m2, buf,
                            net.minecraft.client.gui.Font.DisplayMode.NORMAL, 0, 0xF000F0);
                }
            }
            drawn++;
        }
        quadBuf.endBatch();
        buf.endBatch();
        return drawn;
    }

    /**
     * 画**文字特征**（`Solid.Shape.Text`）：贴在它自己记录的平面上。
     *
     * <p>原点 + U/V + 法线都在 plot 局部系；动画（attachedTexts）先作用，
     * 再乘 sublevel pose。文字与草图文字同一套防 z-fighting：沿法线两侧各画一遍。
     */
    private static int drawTextFeatures(final PoseStack.Pose pose, final Vec3 cameraPos,
                                        final Level level,
                                        final List<RenderInstance> renderInstances) {
        final Minecraft mc = Minecraft.getInstance();
        final MultiBufferSource.BufferSource buf = mc.renderBuffers().bufferSource();
        int drawn = 0;
        for (final RenderInstance ri : renderInstances) {
          final Pose3dc rp = ri.pose();
          for (final Solid solid : SolidClientState.ofPart(ri.instance().partId())) {
            final Solid.Shape.Text t = solid.textShape();
            if (t == null) {
                continue;
            }
            // 先按文字所在**连通分量**匹配；旧 attachedTexts 可能把同一特征
            // 的 A/B 两个分量混在一起（只含 B 的动画会错误地带动 A 上的文字）。
            org.joml.Matrix4d anim =
                    com.ovo.sablestopnow.anim.AnimationClientState.attachedMatrixForText(
                            ri.instance().id(), solid);
            if (anim == null) {
                anim = com.ovo.sablestopnow.anim.AnimationClientState.attachedMatrix(
                        ri.instance().id(), solid.id(), false);
            }
            if (anim == null && t.sourceSolid() != null) {
                anim = com.ovo.sablestopnow.anim.AnimationClientState
                        .attachedMatrixForFeature(ri.instance().id(), t.sourceSolid());
            }
            final Vector3d o = new Vector3d(t.ox(), t.oy(), t.oz());
            final Vector3d u = new Vector3d(t.ux(), t.uy(), t.uz());
            final Vector3d n = new Vector3d(t.nx(), t.ny(), t.nz());
            if (anim != null) {
                anim.transformPosition(o);
                anim.transformDirection(u).normalize();
                anim.transformDirection(n).normalize();
            }
            final Vector3d v = new Vector3d(n).cross(u).normalize();
            // 左上角 = 原点 + V * h
            final Vector3d at = new Vector3d(o).fma(t.h(), v);
            final Vector3d atW = rp.transformPosition(at, new Vector3d());
            final Vector3d uW = rp.transformPosition(new Vector3d(at).add(u), new Vector3d())
                    .sub(atW).normalize();
            final Vector3d vW = rp.transformPosition(new Vector3d(at).add(v), new Vector3d())
                    .sub(atW).normalize();
            final Vector3d nW = new Vector3d(uW).cross(vW).normalize();
            final Vec3 atCam = new Vec3(atW.x - cameraPos.x, atW.y - cameraPos.y,
                    atW.z - cameraPos.z);
            final org.joml.Matrix4f m = new org.joml.Matrix4f(pose.pose());
            final String[] lines = (t.text() == null ? "" : t.text()).split("\n", -1);
            final int colour = (t.argb() & 0xFFFFFF) | 0xFF000000;
            final double radians = Math.toRadians(-t.rotationDeg());
            final float textScale = 0.022f * (float) Math.max(0.1, Math.min(8.0, t.scale()));
            final com.ovo.sablestopnow.sketch.Screen screen = t.screen();
            // 必须在**世界/相机相对空间**里做法线偏移；不能对已经带 U/V/N
            // 基向量的矩阵做 translate（那会把 nW 当成局部坐标再转一次，
            // 两份文字都偏不到平面外 —— 用户实测“没有两层、仍被遮挡”）。
            for (final int side : new int[] {-1, 1}) {
                final boolean back = side < 0;
                final org.joml.Vector3d xAxis = back
                        ? new org.joml.Vector3d(uW).negate() : new org.joml.Vector3d(uW);
                final org.joml.Vector3d zAxis = back
                        ? new org.joml.Vector3d(nW) : new org.joml.Vector3d(nW).negate();
                final org.joml.Matrix4f orient = new org.joml.Matrix4f().set(
                        (float) xAxis.x, (float) xAxis.y, (float) xAxis.z, 0.0f,
                        (float) -vW.x, (float) -vW.y, (float) -vW.z, 0.0f,
                        (float) zAxis.x, (float) zAxis.y, (float) zAxis.z, 0.0f,
                        0.0f, 0.0f, 0.0f, 1.0f);
                final org.joml.Matrix4f m2 = new org.joml.Matrix4f(m)
                        .translate((float) (atCam.x + (back ? uW.x * t.w() : 0.0)
                                        + side * 0.012 * nW.x),
                                (float) (atCam.y + (back ? uW.y * t.w() : 0.0)
                                        + side * 0.012 * nW.y),
                                (float) (atCam.z + (back ? uW.z * t.w() : 0.0)
                                        + side * 0.012 * nW.z))
                        .mul(orient)
                        .rotateZ((float) (back ? -radians : radians));
                if (screen != null) {
                    // 自绘画布：背景 + 图元。每条图元立即 endBatch，保证
                    // 文字与图形的追加顺序就是最终叠加顺序（sub 才能擦到文字）。
                    // 注意这里不能乘旧文字 textScale：画布坐标已经是世界单位。
                    drawScreenOps(mc, buf, m2, t, screen);
                    continue;
                }
                final org.joml.Matrix4f textM = new org.joml.Matrix4f(m2).scale(textScale);
                for (int li = 0; li < lines.length; li++) {
                    mc.font.drawInBatch(lines[li], 0, li * 9, colour, false, textM, buf,
                            net.minecraft.client.gui.Font.DisplayMode.NORMAL, 0, 0xF000F0);
                }
            }
            drawn++;
          }
        }
        buf.endBatch();
        return drawn;
    }

    /**
     * 画一块自绘画布（CC 屏幕）。
     *
     * <p>坐标全部在屏幕局部单位：左上角 (0,0)，x 向右、y 向下，
     * 宽度 = {@code t.w()}、高度 = {@code t.h()}。虚拟像素按
     * {@code screen.width()/height()} 等比映射。
     *
     * <p>每画一条图元就 {@code endBatch()} 一次：文字走字体批次、图形走
     * {@link ModRenderTypes#SCREEN_QUADS}，只有立即提交才能保证“后画的图元
     * 真的盖住/擦掉先画的文字”。图元数量上限 1024，第一版可以接受。
     */
    private static void drawScreenOps(final Minecraft mc,
                                      final MultiBufferSource.BufferSource buf,
                                      final org.joml.Matrix4f base,
                                      final Solid.Shape.Text t,
                                      final com.ovo.sablestopnow.sketch.Screen screen) {
        final float pxU = (float) (t.w() / Math.max(1, screen.width()));
        final float pxV = (float) (t.h() / Math.max(1, screen.height()));
        final int bg = screen.backgroundArgb();
        if (((bg >>> 24) & 0xFF) != 0) {
            screenRect(buf, base, 0.0f, 0.0f, (float) t.w(), (float) t.h(), bg);
        }
        // 同一条屏幕上的背景/图形/文字之前都在 z=0，深度写 + LEQUAL 会互相
        // z-fighting（截图里整块文字被切碎）。给每条图元一个极小的局部 z 偏移。
        // ⚠ 局部 +z 对正反两面都指向**远离观察者**：正面的 zAxis=-nW，背面的
        // zAxis=+nW。所以必须用**负** z 才会向观察者靠近；否则背景先写深度，
        // 文字反而在背景后面，整块被黑底遮住（用户反馈的实际现象）。
        // 每层 0.00006 格；HUD 约 20 条 → 0.0012 格，肉眼看不出，但足够分深度。
        float layerZ = 0.0f;
        for (final com.ovo.sablestopnow.sketch.Screen.Op op : screen.ops()) {
            layerZ -= 0.00006f;
            final org.joml.Matrix4f opBase =
                    new org.joml.Matrix4f(base).translate(0.0f, 0.0f, layerZ);
            switch (op) {
                case com.ovo.sablestopnow.sketch.Screen.TextOp tx -> {
                    if (tx.text().isEmpty()
                            || tx.x() >= screen.width() || tx.y() >= screen.height()) {
                        continue;
                    }
                    drawScreenText(mc, buf, opBase, tx, pxU, pxV);
                }
                case com.ovo.sablestopnow.sketch.Screen.RectOp r -> {
                    final double x0 = Math.max(0.0, Math.min(r.x(), r.x() + r.w()));
                    final double y0 = Math.max(0.0, Math.min(r.y(), r.y() + r.h()));
                    final double x1 = Math.min(screen.width(), Math.max(r.x(), r.x() + r.w()));
                    final double y1 = Math.min(screen.height(), Math.max(r.y(), r.y() + r.h()));
                    if (x1 <= x0 || y1 <= y0) {
                        continue;
                    }
                    final int colour = r.mode() == com.ovo.sablestopnow.sketch.Screen.Mode.SUB
                            ? bg : r.argb();
                    screenRect(buf, opBase, (float) (x0 * pxU), (float) (y0 * pxV),
                            (float) (x1 * pxU), (float) (y1 * pxV), colour);
                }
                case com.ovo.sablestopnow.sketch.Screen.PointOp p -> {
                    final double half = Math.max(0.5, p.size()) * 0.5;
                    final double x0 = Math.max(0.0, p.x() - half);
                    final double y0 = Math.max(0.0, p.y() - half);
                    final double x1 = Math.min(screen.width(), p.x() + half);
                    final double y1 = Math.min(screen.height(), p.y() + half);
                    if (x1 <= x0 || y1 <= y0) {
                        continue;
                    }
                    final int colour = p.mode() == com.ovo.sablestopnow.sketch.Screen.Mode.SUB
                            ? bg : p.argb();
                    screenRect(buf, opBase, (float) (x0 * pxU), (float) (y0 * pxV),
                            (float) (x1 * pxU), (float) (y1 * pxV), colour);
                }
                case com.ovo.sablestopnow.sketch.Screen.LineOp l -> {
                    final double x1 = Math.max(0.0, Math.min(screen.width(), l.x1()));
                    final double y1 = Math.max(0.0, Math.min(screen.height(), l.y1()));
                    final double x2 = Math.max(0.0, Math.min(screen.width(), l.x2()));
                    final double y2 = Math.max(0.0, Math.min(screen.height(), l.y2()));
                    final float lx1 = (float) (x1 * pxU);
                    final float ly1 = (float) (y1 * pxV);
                    final float lx2 = (float) (x2 * pxU);
                    final float ly2 = (float) (y2 * pxV);
                    final float dx = lx2 - lx1;
                    final float dy = ly2 - ly1;
                    final float len = (float) Math.sqrt(dx * dx + dy * dy);
                    if (len < 1.0e-6f) {
                        continue;
                    }
                    final float half = (float) (Math.max(0.5, l.thickness()) * 0.5
                            * Math.min(pxU, pxV));
                    final float nx = -dy / len * half;
                    final float ny = dx / len * half;
                    final int colour = l.mode() == com.ovo.sablestopnow.sketch.Screen.Mode.SUB
                            ? bg : l.argb();
                    final VertexConsumer vc = buf.getBuffer(ModRenderTypes.SCREEN_QUADS);
                    screenVertex(vc, opBase, lx1 + nx, ly1 + ny, colour);
                    screenVertex(vc, opBase, lx1 - nx, ly1 - ny, colour);
                    screenVertex(vc, opBase, lx2 - nx, ly2 - ny, colour);
                    screenVertex(vc, opBase, lx2 + nx, ly2 + ny, colour);
                    buf.endBatch();
                }
            }
        }
    }

    private static void drawScreenText(final Minecraft mc,
                                       final MultiBufferSource.BufferSource buf,
                                       final org.joml.Matrix4f base,
                                       final com.ovo.sablestopnow.sketch.Screen.TextOp tx,
                                       final float pxU, final float pxV) {
        final float scale = (float) (tx.size() / 9.0 * pxV);
        if (!(scale > 1.0e-6f) || !Float.isFinite(scale)) {
            return;
        }
        final float x = (float) (tx.x() * pxU);
        final float y = (float) (tx.y() * pxV);
        final float line = (float) (tx.size() * pxV);
        final int colour = tx.argb();
        if (tx.vertical()) {
            int i = 0;
            for (int cp : tx.text().codePoints().toArray()) {
                if (i > 256) {
                    break;
                }
                final org.joml.Matrix4f m = new org.joml.Matrix4f(base)
                        .translate(x, y + i * line, 0.0f)
                        .scale(scale);
                mc.font.drawInBatch(new String(Character.toChars(cp)), 0.0f, 0.0f,
                        colour, false, m, buf,
                        net.minecraft.client.gui.Font.DisplayMode.NORMAL, 0, 0xF000F0);
                buf.endBatch();
                i++;
            }
            return;
        }
        final String[] lines = tx.text().split("\n", -1);
        for (int li = 0; li < lines.length; li++) {
            if (lines[li].isEmpty()) {
                continue;
            }
            final org.joml.Matrix4f m = new org.joml.Matrix4f(base)
                    .translate(x, y + li * line, 0.0f)
                    .scale(scale);
            mc.font.drawInBatch(lines[li], 0.0f, 0.0f, colour, false, m, buf,
                    net.minecraft.client.gui.Font.DisplayMode.NORMAL, 0, 0xF000F0);
            buf.endBatch();
        }
    }

    private static void screenRect(final MultiBufferSource.BufferSource buf,
                                    final org.joml.Matrix4f base,
                                    final float x0, final float y0,
                                    final float x1, final float y1, final int argb) {
        final VertexConsumer vc = buf.getBuffer(ModRenderTypes.SCREEN_QUADS);
        screenVertex(vc, base, x0, y0, argb);
        screenVertex(vc, base, x0, y1, argb);
        screenVertex(vc, base, x1, y1, argb);
        screenVertex(vc, base, x1, y0, argb);
        buf.endBatch();
    }

    private static void screenVertex(final VertexConsumer vc, final org.joml.Matrix4f m,
                                     final float x, final float y, final int argb) {
        vc.addVertex(m, x, y, 0.0f).setColor(argb);
    }

    /** 高亮一个基准面特征（橙色方框）✓ */
    private static int drawPlaneHighlight(final VertexConsumer vcq, final PoseStack.Pose pose,
                                          final Vec3 cameraPos, final Pose3dc rp,
                                          final Solid.Shape.Plane plane) {
        final org.joml.Vector3d n = new org.joml.Vector3d(plane.nx(), plane.ny(), plane.nz())
                .normalize();
        quadUp = new Vec3(n.x, n.y, n.z).normalize();
        final float[] hot = {1.00f, 0.48f, 0.10f};
        final java.util.List<org.joml.Vector3d> cs = plane.corners(1.2);
        int drawn = 0;
        for (int i = 0; i < 4; i++) {
            quadLine(vcq, pose, world(cameraPos, rp, cs.get(i)),
                    world(cameraPos, rp, cs.get((i + 1) % 4)), hot);
            drawn++;
        }
        return drawn;
    }

    /** 一个盒子的 12 条棱 ✓（用于高亮切割体） */
    private static java.util.List<Vector3d[]> boxEdges(final double[] b) {
        final java.util.List<Vector3d[]> out = new java.util.ArrayList<>(12);
        for (int axis = 0; axis < 3; axis++) {
            for (int s1 = 0; s1 < 2; s1++) {
                for (int s2 = 0; s2 < 2; s2++) {
                    final double[] p = new double[3];
                    final double[] q = new double[3];
                    p[axis] = b[axis];
                    q[axis] = b[axis + 3];
                    final int o1 = (axis + 1) % 3;
                    final int o2 = (axis + 2) % 3;
                    p[o1] = s1 == 0 ? b[o1] : b[o1 + 3];
                    q[o1] = p[o1];
                    p[o2] = s2 == 0 ? b[o2] : b[o2 + 3];
                    q[o2] = p[o2];
                    out.add(new Vector3d[] {new Vector3d(p[0], p[1], p[2]),
                            new Vector3d(q[0], q[1], q[2])});
                }
            }
        }
        return out;
    }

    private static long lastTextDrawLog = 0L;

    /** 本帧待画的文字（收集后统一在最后画）✓ */
    private static final java.util.List<Object[]> pendingTexts = new java.util.ArrayList<>();
    /** 基准面编号的世界空间标签（画在方框左上角，跟随平面，不是屏幕 HUD）✓ */
    private static final java.util.List<Object[]> pendingPlaneLabels =
            new java.util.ArrayList<>();


    /**
     * 本帧创建的即时缓冲 ✓
     *
     * <p>⚠ `ByteBufferBuilder` 是**要 close 的**（AutoCloseable）。之前每帧 new 一个却从不 close，
     * 内存一路涨到分配失败 —— 实测崩溃信息正是
     * `Failed to resize buffer from 262144 bytes to 524288 bytes`（整屏黑屏）。
     * 现在统一登记、帧末关闭 ✓
     */
    private static final java.util.List<com.mojang.blaze3d.vertex.ByteBufferBuilder>
            FRAME_BUFFERS = new java.util.ArrayList<>();

    /** 申请一个即时缓冲（帧末统一关闭）✓ */
    private static MultiBufferSource.BufferSource immediate(final int size) {
        final var bb = new com.mojang.blaze3d.vertex.ByteBufferBuilder(size);
        FRAME_BUFFERS.add(bb);
        return MultiBufferSource.immediate(bb);
    }

    /** 提交并清空按贴图合批的普通实体（清空后下一批会重新 getBuffer）。 */
    private static void flushSolidBatches(
            final Map<net.minecraft.resources.ResourceLocation, SolidBatch> batches) {
        for (final SolidBatch b : batches.values()) {
            b.source().endBatch();
        }
        batches.clear();
    }

    /** 帧末释放本帧所有即时缓冲 ✓（漏关会耗尽本地内存） */
    private static void closeFrameBuffers() {
        for (final var bb : FRAME_BUFFERS) {
            try {
                bb.close();
            } catch (final RuntimeException ignored) {
                // 已关闭/已失效：忽略 ✓
            }
        }
        FRAME_BUFFERS.clear();
    }

    /**
     * 阶段二：连接纹理边框。
     *
     * <p>旧的包围盒四边条带会盖住圆角/斜切面；现在只沿 {@link Features.Face} 的
     * 真实外环/孔环画，并把生成边框贴图的边缘带按面内 miter 条带映射。
     */
    private static final boolean CTM_BORDERS_ENABLED = true;

    private static final java.util.Set<java.util.UUID> CTM_LOGGED =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    /**
     * 基准面编号的**世界空间文字** ✓
     *
     * <p>以前是在 HUD 上把方框角投影到屏幕再画字（用户实测要求改成
     * “渲染在世界里、渲染在基准面上”）。这里用平面的 u/v 基向量构造文字矩阵，
     * 位置取方框左上角，文字随结构移动/旋转，也会随视角透视。
     */
    private static int drawPlaneLabels(final PoseStack.Pose pose, final Vec3 cameraPos,
                                       final Minecraft mc) {
        if (pendingPlaneLabels.isEmpty()) {
            return 0;
        }
        final MultiBufferSource.BufferSource texBuf = immediate(1 << 16);
        int n = 0;
        for (final Object[] item : pendingPlaneLabels) {
            final dev.ryanhcode.sable.companion.math.Pose3dc rp =
                    (dev.ryanhcode.sable.companion.math.Pose3dc) item[0];
            final Solid.Shape.Plane plane = (Solid.Shape.Plane) item[1];
            final java.util.UUID id = (java.util.UUID) item[2];
            final java.util.List<Vector3d> cs = plane.corners(1.0);
            final Vector3d o0 = rp.transformPosition(new Vector3d(cs.get(0)), new Vector3d());
            final Vector3d p1 = rp.transformPosition(new Vector3d(cs.get(1)), new Vector3d());
            final Vector3d p3 = rp.transformPosition(new Vector3d(cs.get(3)), new Vector3d());
            final Vector3d uW = new Vector3d(p1).sub(o0).normalize();
            final Vector3d vW = new Vector3d(p3).sub(o0).normalize();
            final Vector3d nW = new Vector3d(uW).cross(vW).normalize();
            // 左上角朝里缩一点，再沿法线抬一点，避免和方框/模型 z-fighting
            final Vector3d at = new Vector3d(p3)
                    .fma(0.055, uW).fma(-0.045, vW).fma(0.012, nW);
            final org.joml.Matrix4f m = new org.joml.Matrix4f(pose.pose())
                    .translate((float) (at.x - cameraPos.x),
                            (float) (at.y - cameraPos.y),
                            (float) (at.z - cameraPos.z))
                    .mul(new org.joml.Matrix4f().set(
                            (float) uW.x, (float) uW.y, (float) uW.z, 0.0f,
                            (float) -vW.x, (float) -vW.y, (float) -vW.z, 0.0f,
                            (float) -nW.x, (float) -nW.y, (float) -nW.z, 0.0f,
                            0.0f, 0.0f, 0.0f, 1.0f))
                    .scale(0.024f);
            final boolean hot = id.equals(
                    com.ovo.sablestopnow.client.model.PlanePick.hoveredSolidId());
            final String text = net.minecraft.network.chat.Component
                    .translatable("model.plane.label", planeIndex(id)).getString();
            mc.font.drawInBatch(text, 0, 0, hot ? 0xFFFFCC55 : 0xFFBFE4FF,
                    false, m, texBuf, net.minecraft.client.gui.Font.DisplayMode.SEE_THROUGH,
                    0, 0xF000F0);
            n++;
        }
        texBuf.endBatch();
        return n;
    }

    /** 基准面特征的树序号（只用于标签；稳定按实体 id 排序）。 */
    private static int planeIndex(final java.util.UUID id) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return 1;
        }
        final java.util.List<com.ovo.sablestopnow.sketch.Solid> planes =
                new java.util.ArrayList<>();
        for (final com.ovo.sablestopnow.sketch.Solid s
                : com.ovo.sablestopnow.sketch.SolidClientState.in(
                        mc.level.dimension().location())) {
            if (s.shape() instanceof com.ovo.sablestopnow.sketch.Solid.Shape.Plane) {
                planes.add(s);
            }
        }
        planes.sort(java.util.Comparator.comparing(
                (com.ovo.sablestopnow.sketch.Solid s) -> s.index()));
        for (int i = 0; i < planes.size(); i++) {
            if (planes.get(i).id().equals(id)) {
                return planes.get(i).index();
            }
        }
        return 1;
    }
    private static int drawPlaneFeature(final VertexConsumer vcq, final PoseStack.Pose pose,
                                        final Vec3 cameraPos, final Pose3dc rp,
                                        final Solid.Shape.Plane plane,
                                        final java.util.UUID solidId) {
        final org.joml.Vector3d n = new org.joml.Vector3d(plane.nx(), plane.ny(), plane.nz())
                .normalize();
        quadUp = new Vec3(n.x, n.y, n.z).normalize();
        final boolean hovered = solidId.equals(
                com.ovo.sablestopnow.client.model.PlanePick.hoveredSolidId());
        final float[] colour = hovered
                ? new float[] {1.00f, 0.82f, 0.25f}
                : new float[] {0.55f, 0.75f, 1.00f};
        final double oldScale = barScale;
        if (hovered) {
            barScale = Math.max(barScale, 2.0);
        }
        final java.util.List<org.joml.Vector3d> cs = plane.corners(1.0);
        int drawn = 0;
        for (int i = 0; i < 4; i++) {
            final Vec3 a = world(cameraPos, rp, cs.get(i));
            final Vec3 b = world(cameraPos, rp, cs.get((i + 1) % 4));
            quadLine(vcq, pose, a, b, colour);
            drawn++;
        }
        barScale = oldScale;
        return drawn;
    }

    /** 当前批次的棒宽/厚缩放 ✓（高亮描边要更粗 ⇒ 置 2.5，画完复位 1） */
    private static double barScale = 1.0;

    /**
     * 用**四边形细条**画一条线 ✓ —— 尺寸/预览线要"和背景网格一样的呈现方式"。
     *
     * <p>相机空间里取(线段方向 × 视线方向)作侧向量 ⇒ 偏移 ±半宽 ⇒ 细长四边形 ✓
     * 与 {@code SKETCH_GRID} 同一个 RenderType / 顶点格式 ⇒ 观感与网格一致 ✓
     */
    private static void quadLine(final VertexConsumer vc, final PoseStack.Pose pose,
                                 final Vec3 a, final Vec3 b, final float[] colour) {
        quadLine(vc, pose, a, b, colour, SketchStyle.lineHalfWorld() * barScale);
    }

    /** 指定半宽版本：尺寸线用更细的半宽，不参与悬停加粗。 */
    private static void quadLine(final VertexConsumer vc, final PoseStack.Pose pose,
                                 final Vec3 a, final Vec3 b, final float[] colour,
                                 final double halfWidth) {
        // ★★ 3D **立体棒**（有长、宽、厚）✓
        //   宽 W = 0.05 格：方向 = normalize(dir × 平面法线) ⇒ **永远躺在基准面内** ✓
        //     （以前用 quadUp 可能是默认值 ⇒ 宽度落到法线方向 ⇒ 正对基准面看没有宽度 ✗）
        //   厚 T = 0.02 格：方向 = 平面法线 ✓ ⇒ 侧看也有厚度，不再是一张纸 ✓
        //   每条线段：8 个角点 = 4 个侧面四边形 ✓
        final Vec3 d = b.subtract(a);
        final double len = d.length();
        if (len < 1.0e-6) {
            return;
        }
        final Vec3 dir = d.scale(1.0 / len);
        Vec3 n = quadUp == null ? new Vec3(0, 1, 0) : quadUp;
        if (n.lengthSqr() < 1.0e-9) {
            n = new Vec3(0, 1, 0);
        }
        n = n.normalize();
        // 用相机方向做“广告牌”宽度轴：无论草图在水平面还是竖直面，
        // 屏幕上的线宽都一致，不会因为平面朝向不同而显出长方体的厚度。
        Vec3 view = a.scale(-1.0);
        if (view.lengthSqr() < 1.0e-9) {
            view = n;
        }
        view = view.normalize();
        Vec3 side = dir.cross(view);
        if (side.lengthSqr() < 1.0e-9) {
            side = dir.cross(n);
        }
        if (side.lengthSqr() < 1.0e-9) {
            side = dir.cross(new Vec3(0, 0, 1));
        }
        if (side.lengthSqr() < 1.0e-9) {
            side = dir.cross(new Vec3(1, 0, 0));
        }
        side = side.normalize().scale(halfWidth);
        // 只画面向相机的一片；不画厚度侧面，避免侧看时变粗。
        final Vec3 a0 = a.subtract(side);
        final Vec3 a1 = a.add(side);
        final Vec3 b0 = b.subtract(side);
        final Vec3 b1 = b.add(side);
        quadOfNormal(vc, pose, a0, a1, b1, b0, colour);
        quadsWritten++;
    }

    /** 一个四边形（4 个顶点，QUADS 模式）✓。 */
    private static void quadOf(final VertexConsumer vc, final PoseStack.Pose pose,
                               final Vec3 p0, final Vec3 p1, final Vec3 p2, final Vec3 p3,
                               final float[] colour) {
        colourVertex(vc, pose, p0, colour);
        colourVertex(vc, pose, p1, colour);
        colourVertex(vc, pose, p2, colour);
        colourVertex(vc, pose, p3, colour);
    }

    /**
     * 线段粗条专用：LINES_NO_DEPTH / LINES 的顶点格式是
     * POSITION_COLOR_NORMAL，必须补 normal，否则 F3 碰撞盒一画就抛
     * "Missing elements in vertex: Normal"。
     */
    private static void quadOfNormal(final VertexConsumer vc, final PoseStack.Pose pose,
                                     final Vec3 p0, final Vec3 p1, final Vec3 p2, final Vec3 p3,
                                     final float[] colour) {
        colourVertexNormal(vc, pose, p0, colour);
        colourVertexNormal(vc, pose, p1, colour);
        colourVertexNormal(vc, pose, p2, colour);
        colourVertexNormal(vc, pose, p3, colour);
    }

    private static void colourVertexNormal(final VertexConsumer vc, final PoseStack.Pose pose,
                                           final Vec3 p, final float[] c) {
        vc.addVertex(pose, (float) p.x, (float) p.y, (float) p.z)
                .setColor(c[0], c[1], c[2], c.length > 3 ? c[3] : 1.0f)
                .setNormal(pose, 0.0f, 1.0f, 0.0f);
    }

    private static void quad(final VertexConsumer vc, final PoseStack.Pose pose,
                            final Vec3 a, final Vec3 b, final Vec3 c, final Vec3 d,
                            final float grey, final float alpha) {
        putVertex(vc, pose, a, grey, alpha);
        putVertex(vc, pose, b, grey, alpha);
        putVertex(vc, pose, c, grey, alpha);
        putVertex(vc, pose, d, grey, alpha);
    }

    private static void putVertex(final VertexConsumer vc, final PoseStack.Pose pose,
                                  final Vec3 p, final float grey, final float alpha) {
        vc.addVertex(pose, (float) p.x, (float) p.y, (float) p.z)
                .setColor(grey, grey, grey, alpha);
    }
}
