package com.ovo.sablestopnow.anim;

import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 动画的客户端镜像：定义全局共享；运行期 t / CC 姿态按 {@code (instanceId, animationId)} 独立。
 */
public final class AnimationClientState {

    /** 全局动画定义（id -> Animation）。 */
    private static final Map<UUID, Animation> DATA = new HashMap<>();
    /** 运行期映射全部按 AnimationKey 存；instanceId 全局唯一，因此不分维度。 */
    private static final Map<AnimationKey, Double> TARGET = new HashMap<>();
    private static final Map<AnimationKey, Double> RENDER = new HashMap<>();
    private static final Map<AnimationKey, Integer> OUTPUT = new HashMap<>();
    private static final Map<AnimationKey, AnimationPose> POSE_TARGET = new HashMap<>();
    private static final Map<AnimationKey, AnimationPose> POSE_RENDER = new HashMap<>();

    private AnimationClientState() {
    }

    /** 收到全量同步（`states` 里每项 `{instance, id, t}`；定义全局一份）。 */
    public static void accept(final ResourceLocation dimension, final CompoundTag data,
                              final CompoundTag states) {
        final AnimationData parsed = AnimationData.load(data, null);
        DATA.clear();
        for (final Animation animation : parsed.all().values()) {
            DATA.put(animation.id(), animation);
        }
        TARGET.clear();
        RENDER.clear();
        OUTPUT.clear();
        POSE_TARGET.clear();
        POSE_RENDER.clear();
        if (states != null) {
            final ListTag list = states.getList("states", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                final CompoundTag e = list.getCompound(i);
                try {
                    final UUID id = NbtUtils.loadUUID(e.get("id"));
                    if (id == null) {
                        continue;
                    }
                    // 旧包没有 instance 字段时退化为 legacy 约定（旧数据 owner==body）。
                    final UUID instanceId = e.contains("instance")
                            ? NbtUtils.loadUUID(e.get("instance")) : legacyInstanceId(id);
                    if (instanceId == null) {
                        continue;
                    }
                    final AnimationKey key = new AnimationKey(instanceId, id);
                    final double t = e.getDouble("t");
                    TARGET.put(key, t);
                    RENDER.put(key, t);
                    final AnimationPose pose = new AnimationPose(
                            e.getDouble("rx"), e.getDouble("ry"), e.getDouble("rz"),
                            e.getDouble("tx"), e.getDouble("ty"), e.getDouble("tz"));
                    POSE_TARGET.put(key, pose);
                    POSE_RENDER.put(key, pose);
                } catch (final Throwable ignored) {
                    // 坏记录跳过
                }
            }
        }
    }

    private static UUID legacyInstanceId(final UUID animationId) {
        final Animation animation = DATA.get(animationId);
        return animation == null ? null : animation.body();
    }

    /** 本地提交后立刻替换定义镜像。 */
    public static void applyLocal(final Animation animation) {
        if (animation != null) {
            DATA.put(animation.id(), animation);
        }
    }

    public static void clear() {
        DATA.clear();
        TARGET.clear();
        RENDER.clear();
        OUTPUT.clear();
        POSE_TARGET.clear();
        POSE_RENDER.clear();
    }

    /** 全部动画定义（按 order 排序）。 */
    public static java.util.List<Animation> current() {
        if (DATA.isEmpty()) {
            return java.util.List.of();
        }
        final java.util.List<Animation> out = new java.util.ArrayList<>(DATA.values());
        out.sort(java.util.Comparator.comparingInt(Animation::order));
        return out;
    }

    public static java.util.List<Animation> ofPart(final UUID partId) {
        final java.util.List<Animation> out = new java.util.ArrayList<>();
        for (final Animation animation : DATA.values()) {
            if (animation.body().equals(partId)) {
                out.add(animation);
            }
        }
        out.sort(java.util.Comparator.comparingInt(Animation::order));
        return out;
    }

    /** 兼容旧调用名。 */
    public static java.util.List<Animation> ofBody(final UUID body) {
        return ofPart(body);
    }

    public static Animation byId(final UUID id) {
        return id == null ? null : DATA.get(id);
    }

    public static boolean hasAny() {
        return !DATA.isEmpty();
    }

    // ================================================================
    // 逐实例动画矩阵
    // ================================================================

    @Nullable
    public static Matrix4d attachedMatrix(final UUID instanceId, final UUID featureId,
                                          final boolean trigger) {
        org.joml.Matrix4d out = null;
        for (final Animation animation : current()) {
            if (!animation.valid() || !belongsTo(animation, instanceId)) {
                continue;
            }
            final java.util.List<UUID> ids = trigger
                    ? animation.attachedTriggers() : animation.attachedTexts();
            if (!ids.contains(featureId)) {
                continue;
            }
            final org.joml.Matrix4d m = matrixOf(instanceId, animation);
            out = out == null ? m : new org.joml.Matrix4d(m).mul(out);
        }
        return out;
    }

    @Nullable
    public static org.joml.Matrix4d attachedMatrixForFeature(final UUID instanceId,
                                                             final UUID featureId) {
        org.joml.Matrix4d out = null;
        for (final Animation animation : current()) {
            if (!animation.valid() || featureId == null || !belongsTo(animation, instanceId)) {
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
            final org.joml.Matrix4d m = matrixOf(instanceId, animation);
            out = out == null ? m : new org.joml.Matrix4d(m).mul(out);
        }
        return out;
    }

    @Nullable
    public static org.joml.Matrix4d attachedMatrixForText(final UUID instanceId,
                                                          final com.ovo.sablestopnow.sketch.Solid text) {
        if (text == null || text.textShape() == null) {
            return null;
        }
        final com.ovo.sablestopnow.sketch.Solid.Shape.Text shape = text.textShape();
        final java.util.List<com.ovo.sablestopnow.sketch.Solid.Placed> placed =
                com.ovo.sablestopnow.sketch.SolidClientState.placedOfPart(
                        net.minecraft.resources.ResourceLocation.parse("minecraft:overworld"),
                        text.body());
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
            if (!animation.valid() || !belongsTo(animation, instanceId)) {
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
            final org.joml.Matrix4d m = matrixOf(instanceId, animation);
            out = out == null ? m : new org.joml.Matrix4d(m).mul(out);
        }
        return out;
    }

    private static boolean belongsTo(final Animation animation, final UUID instanceId) {
        final ResourceLocation dim = currentDimension();
        final PartInstance instance = dim == null ? null
                : PartClientState.instance(dim, instanceId);
        final UUID part = instance != null ? instance.partId() : instanceId;
        return animation.body().equals(part);
    }

    @Nullable
    private static ResourceLocation currentDimension() {
        final Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? null : mc.level.dimension().location();
    }

    // ================================================================
    // 运行期值
    // ================================================================

    public static AnimationPose pose(final UUID instanceId, final UUID animationId) {
        final AnimationPose pose = POSE_RENDER.get(new AnimationKey(instanceId, animationId));
        return pose == null ? AnimationPose.ZERO : pose;
    }

    public static org.joml.Matrix4d matrixOf(final UUID instanceId, final Animation animation) {
        if (animation == null) {
            return new org.joml.Matrix4d();
        }
        return animation.mode() == AnimationMode.CC
                ? animation.matrixAtPose(pose(instanceId, animation.id()))
                : animation.matrixAt(t(instanceId, animation.id()));
    }

    public static double t(final UUID instanceId, final UUID animationId) {
        final Double value = RENDER.get(new AnimationKey(instanceId, animationId));
        return value == null ? 0.0 : value;
    }

    public static int output(final UUID instanceId, final UUID animationId) {
        final Integer value = OUTPUT.get(new AnimationKey(instanceId, animationId));
        return value == null ? 0 : value;
    }

    public static void setState(final UUID instanceId, final UUID animationId,
                                final double targetT, final int output,
                                final boolean running, final AnimationPose pose) {
        final AnimationKey key = new AnimationKey(instanceId, animationId);
        TARGET.put(key, clampNetworkT(targetT));
        OUTPUT.put(key, output);
        final AnimationPose safePose = pose == null ? AnimationPose.ZERO : pose;
        POSE_TARGET.put(key, safePose);
        if (!running) {
            RENDER.put(key, clampNetworkT(targetT));
            POSE_RENDER.put(key, safePose);
        } else {
            RENDER.putIfAbsent(key, clampNetworkT(targetT));
            POSE_RENDER.putIfAbsent(key, safePose);
        }
    }

    /** 每客户端 tick：向目标 t / 姿态指数平滑。 */
    public static void tick() {
        for (final Map.Entry<AnimationKey, Double> entry : TARGET.entrySet()) {
            final double goal = entry.getValue();
            final double now = RENDER.getOrDefault(entry.getKey(), goal);
            final double next = Math.abs(goal - now) < 1.0e-4
                    ? goal : now + (goal - now) * 0.35;
            RENDER.put(entry.getKey(), next);
        }
        for (final Map.Entry<AnimationKey, AnimationPose> entry : POSE_TARGET.entrySet()) {
            final AnimationPose goal = entry.getValue();
            final AnimationPose now = POSE_RENDER.getOrDefault(entry.getKey(), goal);
            POSE_RENDER.put(entry.getKey(), AnimationPose.lerp(now, goal, 0.45));
        }
    }

    /** 手动拖拽的本地预览：直接把渲染值写到目标。 */
    public static void previewT(final UUID instanceId, final UUID animationId, final double t) {
        final AnimationKey key = new AnimationKey(instanceId, animationId);
        final double clamped = AnimationMath.clamp01(t);
        TARGET.put(key, clamped);
        RENDER.put(key, clamped);
    }

    private static double clampNetworkT(final double v) {
        if (!Double.isFinite(v)) {
            return 0.0;
        }
        return Math.max(-1.0, Math.min(2.0, v));
    }
}
