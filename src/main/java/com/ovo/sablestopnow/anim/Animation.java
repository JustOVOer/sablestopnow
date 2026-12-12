package com.ovo.sablestopnow.anim;

import org.joml.Matrix4d;

import java.util.List;
import java.util.UUID;

/**
 * 一个模型动画（**不是特征**，单独存 {@link AnimationData}）。
 *
 * <p>所有几何量都在 **plot 局部空间**；状态2 的语义见 {@link AnimationMath}。
 * 该 record 只描述“怎么动”，运行期的 0–1 进度在 {@link AnimationRuntime}。
 *
 * <p>数组字段在构造时拷贝一份；按约定视为只读，渲染期不再反复 clone
 * （{@link #frame()} 直接返回内部数组，调用方不要修改）。
 */
public record Animation(
        UUID id,
        UUID body,
        int nameNo,
        int order,
        List<AnimGroupRef> groups,
        double px, double py, double pz,
        double[] frame,
        double frx, double fry, double frz,
        double ftx, double fty, double ftz,
        double rx, double ry, double rz,
        double tx, double ty, double tz,
        double sx, double sy, double sz,
        double time12, double time21,
        double bx1, double by1, double bx2, double by2,
        AnimationMode mode,
        AnimationInput input,
        boolean output,
        String channelItem, String channelItem2, String channelName,
        List<UUID> attachedTriggers,
        List<UUID> attachedTexts,
        boolean valid,
        double savedT,
        String ccName) {

    public Animation {
        id = id == null ? UUID.randomUUID() : id;
        groups = groups == null ? List.of() : List.copyOf(groups);
        frame = frame == null || frame.length != 9
                ? AnimationMath.IDENTITY_FRAME.clone() : frame.clone();
        frx = finiteOr0(frx);
        fry = finiteOr0(fry);
        frz = finiteOr0(frz);
        ftx = finiteOr0(ftx);
        fty = finiteOr0(fty);
        ftz = finiteOr0(ftz);
        time12 = clampTime(time12);
        time21 = clampTime(time21);
        bx1 = clamp01(bx1);
        bx2 = clamp01(bx2);
        by1 = Double.isFinite(by1) ? by1 : 0.0;
        by2 = Double.isFinite(by2) ? by2 : 1.0;
        mode = mode == null ? AnimationMode.PULSE : mode;
        input = input == null ? AnimationInput.MANUAL : input;
        channelItem = channelItem == null ? "" : channelItem;
        channelItem2 = channelItem2 == null ? "" : channelItem2;
        channelName = channelName == null ? "" : channelName;
        attachedTriggers = attachedTriggers == null ? List.of() : List.copyOf(attachedTriggers);
        attachedTexts = attachedTexts == null ? List.of() : List.copyOf(attachedTexts);
        savedT = clampUnit(savedT);
        ccName = ccName == null ? "" : ccName.trim();
    }

    /**
     * CC 外设里调用的名称。空字符串 = 用默认名 {@code anim_<nameNo>}。
     * 名字不要求唯一；重名时 CC 侧按显示顺序取第一条。
     */
    public String ccNameOrDefault() {
        return ccName.isBlank() ? "anim_" + nameNo : ccName;
    }

    /** 进度 {@code t}（0=状态1，1=状态2，已过曲线）对应的 plot 局部矩阵。 */
    public Matrix4d matrixAt(final double t) {
        final double u = Double.isFinite(t) ? t : 0.0;
        // 坐标系是**静态参照系**（不随动画插值）：全程用旋转/平移后的坐标系，
        // 但局部旋转/平移/缩放为 0 时状态1 不能动。
        final double[] fEff = AnimationMath.frameWithRotation(frame, frx, fry, frz, 1.0);
        return AnimationMath.stateMatrix(px + ftx, py + fty, pz + ftz,
                fEff, rx, ry, rz, tx, ty, tz, sx, sy, sz, u);
    }

    /**
     * CC 任意模式：用运行时姿态替代状态2 的 {@code r/t} 参数。
     *
     * <p>坐标系、枢轴、旋转顺序、平移方向与状态2 完全相同；缩放仍取状态2 的
     * {@code sx/sy/sz}。姿态为 0 时若缩放为 1，矩阵就是状态1。
     */
    public Matrix4d matrixAtPose(final AnimationPose pose) {
        final AnimationPose p = pose == null ? AnimationPose.ZERO : pose;
        final double[] fEff = AnimationMath.frameWithRotation(frame, frx, fry, frz, 1.0);
        return AnimationMath.stateMatrix(px + ftx, py + fty, pz + ftz,
                fEff, p.rx(), p.ry(), p.rz(), p.tx(), p.ty(), p.tz(),
                sx, sy, sz, 1.0);
    }

    /** 时间进度 {@code u∈[0,1]} → 曲线后的动画进度（曲线永远从左到右）。 */
    public double eased(final double u) {
        return AnimationMath.bezierEase(u, bx1, by1, bx2, by2);
    }

    /** 1→2 的时长（tick，20 TPS）。 */
    public long ticks12() {
        return durationTicks(time12);
    }

    /** 2→1 的时长（tick，20 TPS）。 */
    public long ticks21() {
        return durationTicks(time21);
    }

    public Animation withGroups(final List<AnimGroupRef> newGroups) {
        return new Animation(id, body, nameNo, order, newGroups,
                px, py, pz, frame,
                frx, fry, frz, ftx, fty, ftz,
                rx, ry, rz, tx, ty, tz, sx, sy, sz,
                time12, time21, bx1, by1, bx2, by2, mode, input, output,
                channelItem, channelItem2, channelName,
                attachedTriggers, attachedTexts, valid, savedT, ccName);
    }

    public Animation withValidity(final boolean newValid) {
        return new Animation(id, body, nameNo, order, groups,
                px, py, pz, frame,
                frx, fry, frz, ftx, fty, ftz,
                rx, ry, rz, tx, ty, tz, sx, sy, sz,
                time12, time21, bx1, by1, bx2, by2, mode, input, output,
                channelItem, channelItem2, channelName,
                attachedTriggers, attachedTexts, newValid, savedT, ccName);
    }

    public Animation withSavedT(final double newT) {
        return new Animation(id, body, nameNo, order, groups,
                px, py, pz, frame,
                frx, fry, frz, ftx, fty, ftz,
                rx, ry, rz, tx, ty, tz, sx, sy, sz,
                time12, time21, bx1, by1, bx2, by2, mode, input, output,
                channelItem, channelItem2, channelName,
                attachedTriggers, attachedTexts, valid, newT, ccName);
    }

    public Animation withOrder(final int newOrder) {
        return new Animation(id, body, nameNo, newOrder, groups,
                px, py, pz, frame,
                frx, fry, frz, ftx, fty, ftz,
                rx, ry, rz, tx, ty, tz, sx, sy, sz,
                time12, time21, bx1, by1, bx2, by2, mode, input, output,
                channelItem, channelItem2, channelName,
                attachedTriggers, attachedTexts, valid, savedT, ccName);
    }

    public Animation withNameNo(final int newNameNo) {
        return new Animation(id, body, newNameNo, order, groups,
                px, py, pz, frame,
                frx, fry, frz, ftx, fty, ftz,
                rx, ry, rz, tx, ty, tz, sx, sy, sz,
                time12, time21, bx1, by1, bx2, by2, mode, input, output,
                channelItem, channelItem2, channelName,
                attachedTriggers, attachedTexts, valid, savedT, ccName);
    }

    /** 只改 CC 注册名（不影响几何/时序）。 */
    public Animation withCcName(final String newName) {
        return new Animation(id, body, nameNo, order, groups,
                px, py, pz, frame,
                frx, fry, frz, ftx, fty, ftz,
                rx, ry, rz, tx, ty, tz, sx, sy, sz,
                time12, time21, bx1, by1, bx2, by2, mode, input, output,
                channelItem, channelItem2, channelName,
                attachedTriggers, attachedTexts, valid, savedT,
                newName == null ? "" : newName);
    }

    public static long durationTicks(final double seconds) {
        if (!Double.isFinite(seconds) || seconds <= 0.0) {
            return 0L;
        }
        return Math.max(0L, Math.round(seconds * 20.0));
    }

    private static double clampTime(final double v) {
        if (!Double.isFinite(v)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(3600.0, v));
    }

    private static double finiteOr0(final double v) {
        return Double.isFinite(v) ? v : 0.0;
    }

    private static double clamp01(final double v) {
        if (!Double.isFinite(v)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static double clampUnit(final double v) {
        if (!Double.isFinite(v)) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, v));
    }
}
