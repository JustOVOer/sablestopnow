package com.ovo.sablestopnow.anim;

import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 动画的客户端镜像：服务端全量同步 + 运行期 `t` 的平滑。
 *
 * <p>服务端每 tick 在动画运行/变化时发一个很轻的状态包（只含 t）；这里按
 * **指数平滑**追过去（20 Hz 包 → 60 FPS 视觉）。不做本地预测：手动操作的手感
 * 由客户端自己的拖动预览保证（P3），进这里的只是“别人看到的值”。
 */
public final class AnimationClientState {

    private static final Map<ResourceLocation, Map<UUID, Animation>> DATA = new HashMap<>();
    private static final Map<ResourceLocation, Map<UUID, Double>> TARGET = new HashMap<>();
    private static final Map<ResourceLocation, Map<UUID, Double>> RENDER = new HashMap<>();
    private static final Map<ResourceLocation, Map<UUID, Integer>> OUTPUT = new HashMap<>();
    private static final Map<ResourceLocation, Map<UUID, AnimationPose>> POSE_TARGET = new HashMap<>();
    private static final Map<ResourceLocation, Map<UUID, AnimationPose>> POSE_RENDER = new HashMap<>();

    private AnimationClientState() {
    }

    /** 收到全量同步（`states` 里每项 `{id, t}`）。 */
    public static void accept(final ResourceLocation dimension, final CompoundTag data,
                              final CompoundTag states) {
        final AnimationData parsed = AnimationData.load(data, null);
        final Map<UUID, Animation> next = new HashMap<>();
        for (final Animation animation : parsed.all().values()) {
            next.put(animation.id(), animation);
        }
        DATA.put(dimension, next);
        final Map<UUID, Double> target = new HashMap<>();
        final Map<UUID, Double> render = new HashMap<>();
        final Map<UUID, AnimationPose> poseTarget = new HashMap<>();
        final Map<UUID, AnimationPose> poseRender = new HashMap<>();
        if (states != null) {
            final ListTag list = states.getList("states", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                final CompoundTag e = list.getCompound(i);
                try {
                    final UUID id = net.minecraft.nbt.NbtUtils.loadUUID(e.get("id"));
                    if (id != null) {
                        final double t = e.getDouble("t");
                        target.put(id, t);
                        render.put(id, t);
                        final AnimationPose pose = new AnimationPose(
                                e.getDouble("rx"), e.getDouble("ry"), e.getDouble("rz"),
                                e.getDouble("tx"), e.getDouble("ty"), e.getDouble("tz"));
                        poseTarget.put(id, pose);
                        poseRender.put(id, pose);
                    }
                } catch (final Throwable ignored) {
                    // 坏记录跳过
                }
            }
        }
        TARGET.put(dimension, target);
        RENDER.put(dimension, render);
        OUTPUT.put(dimension, new HashMap<>());
        POSE_TARGET.put(dimension, poseTarget);
        POSE_RENDER.put(dimension, poseRender);
    }

    /** 本地提交后立刻替换镜像，避免“完成/切换动画”后马上重开读到旧值。 */
    public static void applyLocal(final Animation animation) {
        if (animation == null) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        final ResourceLocation dim = mc.level.dimension().location();
        DATA.computeIfAbsent(dim, k -> new HashMap<>()).put(animation.id(), animation);
    }

    public static void clear() {
        DATA.clear();
        TARGET.clear();
        RENDER.clear();
        OUTPUT.clear();
        POSE_TARGET.clear();
        POSE_RENDER.clear();
    }

    /** 某维度的全部动画（按 order 排序）。 */
    public static java.util.List<Animation> current() {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return java.util.List.of();
        }
        final Map<UUID, Animation> map = DATA.get(mc.level.dimension().location());
        if (map == null || map.isEmpty()) {
            return java.util.List.of();
        }
        final java.util.List<Animation> out = new java.util.ArrayList<>(map.values());
        out.sort(java.util.Comparator.comparingInt(Animation::order));
        return out;
    }

    public static java.util.List<Animation> ofBody(final UUID body) {
        final java.util.List<Animation> out = new java.util.ArrayList<>();
        for (final Animation animation : current()) {
            if (animation.body().equals(body)) {
                out.add(animation);
            }
        }
        return out;
    }

    public static Animation byId(final UUID id) {
        for (final Animation animation : current()) {
            if (animation.id().equals(id)) {
                return animation;
            }
        }
        return null;
    }

    public static boolean hasAny() {
        return !current().isEmpty();
    }

    /**
     * 某个触发点/文字被哪些动画引用 → 复合矩阵（树序，先应用前面的）。
     *
     * @param trigger true = 查 attachedTriggers，false = 查 attachedTexts
     */
    @Nullable
    public static org.joml.Matrix4d attachedMatrix(final UUID featureId, final boolean trigger) {
        org.joml.Matrix4d out = null;
        for (final Animation animation : current()) {
            if (!animation.valid()) {
                continue;
            }
            final java.util.List<UUID> ids = trigger
                    ? animation.attachedTriggers() : animation.attachedTexts();
            if (!ids.contains(featureId)) {
                continue;
            }
            final org.joml.Matrix4d m = matrixOf(animation);
            out = out == null ? m : new org.joml.Matrix4d(m).mul(out);
        }
        return out;
    }

    /**
     * 按**源特征**动态找动画：文字在动画创建之后才落下时，动画的
     * {@code attachedTexts} 里没有它，但源特征已经在组里 —— 直接按
     * featureIds 匹配，避免“文字不跟随动画”。
     */
    @Nullable
    public static org.joml.Matrix4d attachedMatrixForFeature(final UUID featureId) {
        org.joml.Matrix4d out = null;
        for (final Animation animation : current()) {
            if (!animation.valid() || featureId == null) {
                continue;
            }
            boolean contains = false;
            for (final AnimGroupRef ref : animation.groups()) {
                if (ref.featureIds().contains(featureId)) {
                    contains = true;
                    break;
                }
            }
            if (!contains) {
                continue;
            }
            final org.joml.Matrix4d m = matrixOf(animation);
            out = out == null ? m : new org.joml.Matrix4d(m).mul(out);
        }
        return out;
    }

    /**
     * 文字应按**它所在连通分量**匹配动画，而不是按“源特征 id”。
     * 同一个特征可能被拆成两个分量（A/B），按 featureIds 会把 A 上的文字
     * 也挂到只含 B 的动画上。
     */
    @Nullable
    public static org.joml.Matrix4d attachedMatrixForText(
            final com.ovo.sablestopnow.sketch.Solid text) {
        if (text == null || text.textShape() == null) {
            return null;
        }
        final com.ovo.sablestopnow.sketch.Solid.Shape.Text shape = text.textShape();
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        final java.util.List<com.ovo.sablestopnow.sketch.Solid.Placed> placed =
                com.ovo.sablestopnow.sketch.SolidClientState.placedOfBody(mc.level, text.body());
        final ModelGroups.Body groups = ModelGroups.cached(placed);
        long fingerprint = -1L;
        final org.joml.Vector3d origin = new org.joml.Vector3d(
                shape.ox(), shape.oy(), shape.oz());
        for (final com.ovo.sablestopnow.sketch.Solid.Placed p : placed) {
            if (p.solid() == null || shape.sourceSolid() == null
                    || !p.solid().id().equals(shape.sourceSolid())) {
                continue;
            }
            final int component = groups.componentOfPoint(p, origin);
            if (component >= 0 && component < groups.componentCount()) {
                fingerprint = groups.components().get(component).fingerprint();
                break;
            }
        }
        if (fingerprint == -1L) {
            return null;
        }
        org.joml.Matrix4d out = null;
        for (final Animation animation : current()) {
            if (!animation.valid()) {
                continue;
            }
            boolean contains = false;
            for (final AnimGroupRef ref : animation.groups()) {
                if (ref.fingerprint() == fingerprint) {
                    contains = true;
                    break;
                }
            }
            if (!contains) {
                continue;
            }
            final org.joml.Matrix4d m = matrixOf(animation);
            out = out == null ? m : new org.joml.Matrix4d(m).mul(out);
        }
        return out;
    }

    /** 渲染用的平滑 CC 姿态。 */
    public static AnimationPose pose(final UUID id) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return AnimationPose.ZERO;
        }
        final AnimationPose pose = map(POSE_RENDER,
                mc.level.dimension().location()).get(id);
        return pose == null ? AnimationPose.ZERO : pose;
    }

    /** 某个动画当前应渲染的矩阵：CC 用姿态，其余用 t。 */
    public static org.joml.Matrix4d matrixOf(final Animation animation) {
        if (animation == null) {
            return new org.joml.Matrix4d();
        }
        return animation.mode() == AnimationMode.CC
                ? animation.matrixAtPose(pose(animation.id()))
                : animation.matrixAt(t(animation.id()));
    }

    /** 渲染用的平滑 t。 */    public static double t(final UUID id) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return 0.0;
        }
        final ResourceLocation dim = mc.level.dimension().location();
        final Double value = map(RENDER, dim).get(id);
        return value == null ? 0.0 : value;
    }

    public static int output(final UUID id) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return 0;
        }
        final Integer value = map(OUTPUT, mc.level.dimension().location()).get(id);
        return value == null ? 0 : value;
    }

    /** 服务端状态包：目标 t/姿态 + 是否在过渡（不参与“过渡中”就立刻对齐）。 */
    public static void setState(final UUID id, final double targetT, final int output,
                                final boolean running, final AnimationPose pose) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        final ResourceLocation dim = mc.level.dimension().location();
        map(TARGET, dim).put(id, clampNetworkT(targetT));
        map(OUTPUT, dim).put(id, output);
        final AnimationPose safePose = pose == null ? AnimationPose.ZERO : pose;
        map(POSE_TARGET, dim).put(id, safePose);
        if (!running) {
            map(RENDER, dim).put(id, clampNetworkT(targetT));
            map(POSE_RENDER, dim).put(id, safePose);
        } else {
            // 保证第一次收到时不会从 0 开始追
            map(RENDER, dim).putIfAbsent(id, clampNetworkT(targetT));
            map(POSE_RENDER, dim).putIfAbsent(id, safePose);
            // 已经在追的值保持不动（由 tick 平滑）
        }
    }

    /** 每客户端 tick：向目标 t 指数平滑。 */
    public static void tick() {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        final ResourceLocation dim = mc.level.dimension().location();
        final Map<UUID, Double> target = TARGET.get(dim);
        final Map<UUID, Double> render = RENDER.get(dim);
        if (target == null || render == null) {
            return;
        }
        for (final Map.Entry<UUID, Double> entry : target.entrySet()) {
            final double goal = entry.getValue();
            final double now = render.getOrDefault(entry.getKey(), goal);
            final double next = Math.abs(goal - now) < 1.0e-4
                    ? goal : now + (goal - now) * 0.35;
            render.put(entry.getKey(), next);
        }
        // CC 姿态也做指数平滑；服务器约 20 Hz 推一次，客户端按帧追。
        final Map<UUID, AnimationPose> poseTarget = POSE_TARGET.get(dim);
        final Map<UUID, AnimationPose> poseRender = POSE_RENDER.get(dim);
        if (poseTarget == null || poseRender == null) {
            return;
        }
        for (final Map.Entry<UUID, AnimationPose> entry : poseTarget.entrySet()) {
            final AnimationPose goal = entry.getValue();
            final AnimationPose now = poseRender.getOrDefault(entry.getKey(), goal);
            poseRender.put(entry.getKey(), AnimationPose.lerp(now, goal, 0.45));
        }
    }

    /** 手动拖拽的本地预览：直接把渲染值写到目标（等下一次服务端回声再平滑）。 */
    public static void previewT(final UUID id, final double t) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        final ResourceLocation dim = mc.level.dimension().location();
        final double clamped = AnimationMath.clamp01(t);
        map(TARGET, dim).put(id, clamped);
        map(RENDER, dim).put(id, clamped);
    }

    private static <V> Map<UUID, V> map(final Map<ResourceLocation, Map<UUID, V>> source,
                                        final ResourceLocation dimension) {
        return source.computeIfAbsent(dimension, k -> new HashMap<>());
    }

    /**
     * 网络 t 允许贝塞尔过冲：服务端推进出来的 t 可以 &gt;1 / &lt;0。
     * 这里只做防爆范围（[-1,2]）和 NaN 保护，不能再 clamp01。
     */
    private static double clampNetworkT(final double v) {
        if (!Double.isFinite(v)) {
            return 0.0;
        }
        return Math.max(-1.0, Math.min(2.0, v));
    }
}
