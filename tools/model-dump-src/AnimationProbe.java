import com.ovo.sablestopnow.anim.AnimGroupRef;
import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationData;
import com.ovo.sablestopnow.anim.AnimationInput;
import com.ovo.sablestopnow.anim.AnimationEasing;
import com.ovo.sablestopnow.anim.AnimationMath;
import com.ovo.sablestopnow.anim.AnimationMode;
import com.ovo.sablestopnow.anim.AnimationPose;
import com.ovo.sablestopnow.anim.AnimationRuntime;
import com.ovo.sablestopnow.anim.ModelGroups;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidAppearance;
import com.ovo.sablestopnow.sketch.SolidMesh;
import net.minecraft.nbt.CompoundTag;
import org.joml.Matrix3d;
import org.joml.Matrix4d;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 无头验证动画核心（不启动客户端）。
 *
 * <p>覆盖：t=0 恒等、状态2 线性/旋转、点面对齐（含反向/正交性）、
 * 多圈角度、贝塞尔端点/反向/越界、复合顺序、法线逆转置、负缩放；
 * 以及状态机（脉冲/切换/模拟/反/输出）、NBT 往返。
 */
public final class AnimationProbe {

    private static int failures = 0;

    public static void main(String[] args) {
        identityAtZero();
        state2();
        faceAlign();
        faceAlignFlip();
        faceAlignOrthonormal();
        multiTurn();
        bezier();
        bezierOvershoot();
        composeOrder();
        normalTransform();
        negativeScale();
        frameOffsetAndOvershoot();
        runtimePulse();
        runtimeToggle();
        runtimeLinkToggle();
        runtimeToggleReverse();
        runtimeAnalog();
        runtimeCcPose();
        dataRoundTrip();
        modelGroups();
        if (failures == 0) {
            System.out.println("ANIM_MATH_CHECK=OK");
            System.out.println("ANIM_PROBE=OK");
        } else {
            System.out.println("ANIM_PROBE=FAIL failures=" + failures);
            System.exit(1);
        }
    }

    // ================================================================

    private static void identityAtZero() {
        final double[] frame = AnimationMath.alignAxis(AnimationMath.IDENTITY_FRAME, 0, 0, 1, 0, false);
        final Matrix4d m = AnimationMath.stateMatrix(
                3.0, -2.0, 7.0, frame,
                30.0, 45.0, 60.0,
                1.0, 2.0, 3.0,
                2.0, -1.0, 0.5,
                0.0);
        log("identity det=" + fmt(m.determinant3x3()) + " identity=" + AnimationMath.isIdentity(m, 1e-9));
        expect("identity at t=0", AnimationMath.isIdentity(m, 1e-9), true);
        // 任意点也必须不动
        expectVec("identity point", m.transformPosition(new Vector3d(5, -3, 9)),
                new Vector3d(5, -3, 9), 1e-9);
    }

    private static void state2() {
        final Matrix4d m = AnimationMath.stateMatrix(
                1.0, 2.0, 3.0, AnimationMath.IDENTITY_FRAME,
                90.0, 0.0, 0.0,
                0.0, 0.0, 2.0,
                1.0, 1.0, 1.0,
                1.0);
        // 相对 P 的 X 轴不动；Y→Z；Z→-Y；再各加 (+0,0,+2)
        expectVec("state2 x", m.transformPosition(new Vector3d(2, 2, 3)),
                new Vector3d(2, 2, 5), 1e-6);
        expectVec("state2 y", m.transformPosition(new Vector3d(1, 3, 3)),
                new Vector3d(1, 2, 6), 1e-6);
        expectVec("state2 z", m.transformPosition(new Vector3d(1, 2, 4)),
                new Vector3d(1, 1, 5), 1e-6);
    }

    private static void faceAlign() {
        // 把物体 X 轴对齐到世界 +Y；再绕“物体 X”（=世界 Y）转 90°
        final double[] frame = AnimationMath.alignAxis(
                AnimationMath.IDENTITY_FRAME, 0, 0, 1, 0, false);
        final Matrix3d f = AnimationMath.frameMatrix(frame);
        log("alignX->Y columns: X=" + vec(f.getColumn(0, new Vector3d()))
                + " Y=" + vec(f.getColumn(1, new Vector3d()))
                + " Z=" + vec(f.getColumn(2, new Vector3d())));
        expectVec("align X axis", f.getColumn(0, new Vector3d()), new Vector3d(0, 1, 0), 1e-9);

        final Matrix4d m = AnimationMath.stateMatrix(
                0, 0, 0, frame,
                90.0, 0.0, 0.0,
                0, 0, 0, 1, 1, 1, 1.0);
        // 绕世界 Y 转 90°：世界 X → -Z
        expectVec("align rotate x", m.transformPosition(new Vector3d(1, 0, 0)),
                new Vector3d(0, 0, -1), 1e-6);
    }

    private static void faceAlignFlip() {
        final double[] frame = AnimationMath.alignAxis(
                AnimationMath.IDENTITY_FRAME, 0, 0, 1, 0, true);
        final Vector3d xAxis = AnimationMath.frameMatrix(frame).getColumn(0, new Vector3d());
        expectVec("align flip X axis", xAxis, new Vector3d(0, -1, 0), 1e-9);
        final Matrix4d m = AnimationMath.stateMatrix(
                0, 0, 0, frame,
                90.0, 0.0, 0.0,
                0, 0, 0, 1, 1, 1, 1.0);
        // 绕世界 -Y 转 90°：世界 X → +Z
        expectVec("align flip rotate x", m.transformPosition(new Vector3d(1, 0, 0)),
                new Vector3d(0, 0, 1), 1e-6);
    }

    private static void faceAlignOrthonormal() {
        double[] frame = AnimationMath.IDENTITY_FRAME;
        frame = AnimationMath.alignAxis(frame, 0, 0, 1, 0, false);
        frame = AnimationMath.alignAxis(frame, 1, 0, 0, 1, false);
        final Matrix3d f = AnimationMath.frameMatrix(frame);
        final Vector3d x = f.getColumn(0, new Vector3d());
        final Vector3d y = f.getColumn(1, new Vector3d());
        final Vector3d z = f.getColumn(2, new Vector3d());
        log("ortho dots xy=" + fmt(x.dot(y)) + " yz=" + fmt(y.dot(z))
                + " zx=" + fmt(z.dot(x)) + " det=" + fmt(f.determinant())
                + " lens=" + fmt(x.length()) + "," + fmt(y.length()) + "," + fmt(z.length()));
        expect("ortho xy", Math.abs(x.dot(y)) < 1e-9, true);
        expect("ortho yz", Math.abs(y.dot(z)) < 1e-9, true);
        expect("ortho zx", Math.abs(z.dot(x)) < 1e-9, true);
        expect("ortho len", Math.abs(x.length() - 1) < 1e-9
                && Math.abs(y.length() - 1) < 1e-9
                && Math.abs(z.length() - 1) < 1e-9, true);
        expect("ortho det", Math.abs(f.determinant() - 1.0) < 1e-9, true);
    }

    private static void multiTurn() {
        // 720° 在 t=0.5 时正好转 360° ⇒ 单位阵
        final Matrix4d half = AnimationMath.stateMatrix(
                0, 0, 0, AnimationMath.IDENTITY_FRAME,
                720.0, 0.0, 0.0,
                0, 0, 0, 1, 1, 1, 0.5);
        expect("multi-turn 360 identity", AnimationMath.isIdentity(half, 1e-9), true);
        // t=0.25 ⇒ 180°：Y → -Y
        final Matrix4d quarter = AnimationMath.stateMatrix(
                0, 0, 0, AnimationMath.IDENTITY_FRAME,
                720.0, 0.0, 0.0,
                0, 0, 0, 1, 1, 1, 0.25);
        expectVec("multi-turn 180 y", quarter.transformPosition(new Vector3d(0, 1, 0)),
                new Vector3d(0, -1, 0), 1e-6);
    }

    private static void bezier() {
        expect("bezier start", AnimationMath.bezierEase(0, 0.42, 0, 0.58, 1), 0.0, 1e-12);
        expect("bezier end", AnimationMath.bezierEase(1, 0.42, 0, 0.58, 1), 1.0, 1e-12);
        expect("bezier symmetric", AnimationMath.bezierEase(0.5, 0.42, 0, 0.58, 1), 0.5, 1e-3);
        // 控制点在 y=x 线上 ⇒ 曲线就是 y=x
        expect("bezier linear", AnimationMath.bezierEase(0.5, 0.3, 0.3, 0.7, 0.7), 0.5, 1e-6);
        // x 手柄夹到 [0,1]：越界参数与夹取后一致
        expect("bezier clamp x", AnimationMath.bezierEase(0.37, -1.0, 0.25, 2.0, 0.75),
                AnimationMath.bezierEase(0.37, 0.0, 0.25, 1.0, 0.75), 1e-9);
        // 反向
        expect("bezier reverse", AnimationMath.bezierEaseReverse(0.5, 0.42, 0, 0.58, 1), 0.5, 1e-3);
    }

    private static void bezierOvershoot() {
        final double up = AnimationMath.bezierEase(0.5, 0.3, 2.0, 0.7, 2.0);
        final double down = AnimationMath.bezierEase(0.5, 0.3, -1.0, 0.7, -1.0);
        log("bezier overshoot up=" + fmt(up) + " down=" + fmt(down));
        expect("bezier y>1", up > 1.0, true);
        expect("bezier y<0", down < 0.0, true);
    }

    private static void composeOrder() {
        final Matrix4d move = new Matrix4d().translation(1.0, 0.0, 0.0);
        final Matrix4d turn = new Matrix4d().rotationZ(Math.toRadians(90.0));
        final Matrix4d total = AnimationMath.compose(List.of(move, turn));
        // 先平移再旋转：origin → (1,0,0) → (0,1,0)
        expectVec("compose order", total.transformPosition(new Vector3d(0, 0, 0)),
                new Vector3d(0, 1, 0), 1e-9);
    }

    private static void normalTransform() {
        final Matrix4d m = AnimationMath.stateMatrix(
                0, 0, 0, AnimationMath.IDENTITY_FRAME,
                0, 0, 0, 0, 0, 0, 2.0, 1.0, 1.0, 1.0);
        final Vector3d n = new Vector3d(1, 1, 0).normalize();
        final Vector3d got = AnimationMath.transformNormal(m, n);
        final Vector3d want = new Vector3d(0.5, 1.0, 0).normalize();
        expectVec("normal inverse-transpose", got, want, 1e-9);
    }

    private static void negativeScale() {
        final Matrix4d m = AnimationMath.stateMatrix(
                0, 0, 0, AnimationMath.IDENTITY_FRAME,
                0, 0, 0, 0, 0, 0, -1.0, 1.0, 1.0, 1.0);
        expect("negative det<0", m.determinant3x3() < 0.0, true);
        expectVec("negative scale point", m.transformPosition(new Vector3d(2, 0, 0)),
                new Vector3d(-2, 0, 0), 1e-9);
    }

    // ================================================================
    // 状态机 / NBT
    // ================================================================

    private static final UUID BODY = UUID.nameUUIDFromBytes("probe-body".getBytes());

    private static Animation testAnimation(final AnimationMode mode, final AnimationInput input,
                                           final double time12, final double time21,
                                           final double savedT) {
        return new Animation(UUID.randomUUID(), BODY, 1, 1, List.of(),
                0, 0, 0, AnimationMath.IDENTITY_FRAME,
                0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 1, 1, 1,
                time12, time21, 0.42, 0, 0.58, 1,
                mode, input, false, "", "", "",
                List.of(), List.of(), true, savedT, "");
    }

    /** 贝塞尔过冲不能被 clamp；坐标系是参照系，局部为 0 时不能推走物体。 */
    private static void frameOffsetAndOvershoot() {
        final Matrix4d over = AnimationMath.stateMatrix(0, 0, 0,
                AnimationMath.IDENTITY_FRAME,
                0, 0, 0, 1, 0, 0, 1, 1, 1, 1.5);
        final Vector3d p = over.transformPosition(new Vector3d());
        expect("overshoot t>1 translation", p.x, 1.5, 1e-9);

        // 坐标系旋转/平移（枢轴移位）但局部变换全 0 → 物体必须留在状态1
        final double[] rotZ = AnimationMath.frameOf(AnimationMath.rotation(0, 0, 90));
        final Matrix4d frameOnly = AnimationMath.stateMatrix(2, 0, 0, rotZ,
                0, 0, 0, 0, 0, 0, 1, 1, 1, 1.0);
        expect("frame-only rotation identity",
                AnimationMath.isIdentity(frameOnly, 1e-9), true);
        final Matrix4d pivotOnly = AnimationMath.stateMatrix(5, 6, 7, rotZ,
                0, 0, 0, 0, 0, 0, 1, 1, 1, 1.0);
        expect("frame-only translation identity",
                AnimationMath.isIdentity(pivotOnly, 1e-9), true);

        // 坐标系转 90° 后，物体局部 X 轴旋转应绕新的坐标系轴走。
        final double[] ry90 = AnimationMath.frameOf(AnimationMath.rotation(0, 90, 0));
        final Matrix4d both = AnimationMath.stateMatrix(0, 0, 0, ry90,
                90, 0, 0, 0, 0, 0, 1, 1, 1, 1.0);
        final Vector3d moved = both.transformPosition(new Vector3d(1, 0, 0));
        expect("frame rotates local axis x", moved.x, 0.0, 1e-9);
        expect("frame rotates local axis y", moved.y, -1.0, 1e-9);
        expect("frame rotates local axis z", moved.z, 0.0, 1e-9);

        // 点面对齐 → 欧拉角 → 矩阵，往返必须一致（编辑器输入框靠它回填）
        final double[] aligned = AnimationMath.alignAxis(AnimationMath.IDENTITY_FRAME,
                1, 0.3, 0.4, 0.8660254037844386, false);
        final double[] angles = AnimationMath.eulerDegrees(aligned);
        final double[] rebuilt = AnimationMath.frameOf(
                AnimationMath.rotation(angles[0], angles[1], angles[2]));
        double maxDelta = 0.0;
        for (int i = 0; i < 9; i++) {
            maxDelta = Math.max(maxDelta, Math.abs(rebuilt[i] - aligned[i]));
        }
        expect("euler roundtrip", maxDelta < 1e-9, true);
    }

    private static void runtimePulse() {
        final AnimationRuntime rt = new AnimationRuntime(
                testAnimation(AnimationMode.PULSE, AnimationInput.MANUAL, 0.5, 0.25, 0));
        rt.tick(0, 0);
        expect("pulse idle", rt.t(), 0.0, 1e-9);
        rt.manualPulse(1);
        expect("pulse phase TO_2", rt.phase() == AnimationRuntime.Phase.TO_2, true);
        rt.tick(6, 0);
        expect("pulse half t", rt.t(), 0.5, 2e-3);
        expect("pulse out during TO_2", rt.output(), 15, 0.0);
        rt.tick(11, 0);
        expect("pulse reached 1", rt.t(), 1.0, 1e-9);
        expect("pulse phase TO_1", rt.phase() == AnimationRuntime.Phase.TO_1, true);
        expect("pulse out during TO_1", rt.output(), 0, 0.0);
        rt.tick(13, 0);
        expect("pulse returning", rt.t() > 0.0 && rt.t() < 1.0, true);
        rt.tick(16, 0);
        expect("pulse ends at 0", rt.t(), 0.0, 1e-9);
        expect("pulse idle at end", rt.phase() == AnimationRuntime.Phase.IDLE, true);
        log("pulse state=" + rt.describe());
    }

    private static void runtimeToggle() {
        final AnimationRuntime rt = new AnimationRuntime(
                testAnimation(AnimationMode.TOGGLE, AnimationInput.MANUAL, 0.5, 0.5, 0));
        rt.manualToggle(0);
        rt.tick(10, 0);
        expect("toggle to state2", rt.t(), 1.0, 1e-9);
        expect("toggle out state2", rt.output(), 15, 0.0);
        rt.manualToggle(20);
        rt.tick(25, 0);
        expect("toggle half back", rt.t(), 0.5, 2e-3);
        rt.tick(30, 0);
        expect("toggle back to 0", rt.t(), 0.0, 1e-9);
        expect("toggle out state1", rt.output(), 0, 0.0);
        log("toggle state=" + rt.describe());
    }

    private static void runtimeLinkToggle() {
        final AnimationRuntime rt = new AnimationRuntime(
                testAnimation(AnimationMode.TOGGLE, AnimationInput.LINK, 1.0, 1.0, 0));
        rt.tick(0, 15);
        expect("link toggle rises", rt.phase() != AnimationRuntime.Phase.IDLE, true);
        rt.tick(20, 15);
        expect("link toggle state2", rt.t(), 1.0, 1e-9);
        rt.tick(21, 15);
        expect("link toggle stays state2", rt.t(), 1.0, 1e-9);
        rt.tick(22, 0);
        expect("link toggle falls", rt.phase() != AnimationRuntime.Phase.IDLE, true);
        rt.tick(42, 0);
        expect("link toggle state1", rt.t(), 0.0, 1e-9);
        rt.tick(43, 15);
        expect("link toggle rises again", rt.phase() != AnimationRuntime.Phase.IDLE, true);
        log("link toggle state=" + rt.describe());
    }

    private static void runtimeToggleReverse() {
        final AnimationRuntime rt = new AnimationRuntime(
                testAnimation(AnimationMode.TOGGLE, AnimationInput.MANUAL, 0.5, 0.5, 0));
        rt.manualToggle(0);
        rt.tick(5, 0);
        expect("reverse mid t", rt.t(), 0.5, 2e-3);
        rt.manualToggle(5);
        expect("reverse phase TO_1", rt.phase() == AnimationRuntime.Phase.TO_1, true);
        rt.tick(10, 0);
        expect("reverse ends at 0", rt.t(), 0.0, 1e-9);
        log("reverse state=" + rt.describe());
    }

    private static void runtimeAnalog() {
        final AnimationRuntime rt = new AnimationRuntime(
                testAnimation(AnimationMode.ANALOG, AnimationInput.LINK, 1.0, 1.0, 0));
        rt.tick(0, 15);
        expect("link analog starts", rt.phase() != AnimationRuntime.Phase.IDLE, true);
        expect("link analog t0", rt.t(), 0.0, 1e-9);
        rt.tick(10, 15);
        expect("link analog half", rt.t(), 0.5, 1e-2);
        rt.tick(20, 15);
        expect("link analog 1", rt.t(), 1.0, 1e-9);
        expect("link analog out 15", rt.output(), 15, 0.0);
        rt.tick(21, 0);
        expect("link analog down starts", rt.phase() != AnimationRuntime.Phase.IDLE, true);
        rt.tick(31, 0);
        expect("link analog down half", rt.t(), 0.5, 1e-2);
        rt.tick(41, 0);
        expect("link analog down 0", rt.t(), 0.0, 1e-9);

        final AnimationRuntime manual = new AnimationRuntime(
                testAnimation(AnimationMode.ANALOG, AnimationInput.MANUAL, 1.0, 1.0, 0));
        manual.manualAnalog(0.25);
        expect("manual analog ignores curve", manual.t(), 0.25, 1e-9);
        expect("manual analog out", manual.output(), 4, 0.0);
        log("analog state=" + rt.describe());
    }

    private static void runtimeCcPose() {
        final AnimationRuntime rt = new AnimationRuntime(
                testAnimation(AnimationMode.CC, AnimationInput.MANUAL, 1.0, 1.0, 0));
        rt.manualCcPose(new AnimationPose(0, 0, 90, 2, 0, 0),
                1.0, AnimationEasing.LINEAR, 0);
        expect("cc running", rt.running(), true);
        rt.tick(0, 0);
        expect("cc start pose", rt.pose().rz(), 0.0, 1e-9);
        rt.tick(10, 0);
        expect("cc half rz", rt.pose().rz(), 45.0, 1e-2);
        expect("cc half tx", rt.pose().tx(), 1.0, 1e-2);
        rt.tick(20, 0);
        expect("cc end rz", rt.pose().rz(), 90.0, 1e-9);
        expect("cc end tx", rt.pose().tx(), 2.0, 1e-9);
        expect("cc stopped", rt.running(), false);
        expect("cc output", rt.output(), 0, 0.0);

        final AnimationRuntime ease = new AnimationRuntime(
                testAnimation(AnimationMode.CC, AnimationInput.MANUAL, 1.0, 1.0, 0));
        ease.manualCcPose(new AnimationPose(0, 0, 100, 0, 0, 0),
                1.0, AnimationEasing.EASE_IN, 0);
        ease.tick(10, 0);
        expect("cc ease_in half", ease.pose().rz(), 25.0, 1e-2);

        final Animation cc = testAnimation(AnimationMode.CC, AnimationInput.MANUAL, 1, 1, 0);
        final org.joml.Vector3d p = cc.matrixAtPose(new AnimationPose(0, 0, 90, 0, 0, 0))
                .transformPosition(new org.joml.Vector3d(1, 0, 0));
        expect("cc matrix x->y", p.x(), 0.0, 1e-9);
        expect("cc matrix y", p.y(), 1.0, 1e-9);
        log("cc state=" + rt.describe());
    }

    private static void dataRoundTrip() {
        final UUID feature = UUID.randomUUID();
        final double[] bbox = {1, 2, 3, 4, 5, 6};
        final AnimGroupRef group = new AnimGroupRef(0x1234_5678L, 42, bbox,
                List.of(feature), new double[] {2, 3, 4});
        final double[] frame = AnimationMath.alignAxis(
                AnimationMath.IDENTITY_FRAME, 0, 0, 1, 0, false);
        final Animation a = new Animation(UUID.randomUUID(), BODY, 3, 2, List.of(group),
                1, 2, 3, frame,
                1.5, -2.5, 3.5, 0.25, -0.5, 0.75,
                10, 20, 30, 0.5, 0.25, 0.75, 1, 2, 3,
                0.5, 0.25, 0.2, 0.1, 0.8, 0.9,
                AnimationMode.TOGGLE, AnimationInput.MANUAL, true,
                "minecraft:stone", "create:cogwheel", "ch",
                List.of(feature), List.of(feature), true, 0.4, "probe_anim");
        final AnimationData data = new AnimationData();
        data.put(a);
        final CompoundTag tag = data.save(new CompoundTag(), null);
        final AnimationData back = AnimationData.load(tag, null);
        final Animation b = back.byId(a.id());
        expect("nbt animation exists", b != null, true);
        if (b == null) {
            return;
        }
        expect("nbt body", b.body().equals(BODY), true);
        expect("nbt nameNo", b.nameNo(), 3, 0.0);
        expect("nbt order", b.order(), 2, 0.0);
        expect("nbt groups", b.groups().size(), 1, 0.0);
        final AnimGroupRef g = b.groups().get(0);
        expect("nbt fp", g.fingerprint(), 0x1234_5678L, 0.0);
        expect("nbt tris", g.tris(), 42, 0.0);
        for (int i = 0; i < 6; i++) {
            expect("nbt bbox " + i, g.bbox()[i], bbox[i], 1e-12);
        }
        expect("nbt features", g.featureIds().equals(List.of(feature)), true);
        for (int i = 0; i < 9; i++) {
            expect("nbt frame " + i, b.frame()[i], frame[i], 1e-12);
        }
        expect("nbt px", b.px(), 1, 1e-12);
        expect("nbt frame rot x", b.frx(), 1.5, 1e-12);
        expect("nbt frame rot z", b.frz(), 3.5, 1e-12);
        expect("nbt frame move y", b.fty(), -0.5, 1e-12);
        expect("nbt rx", b.rx(), 10, 1e-12);
        expect("nbt sz", b.sz(), 3, 1e-12);
        expect("nbt time12", b.time12(), 0.5, 1e-12);
        expect("nbt bezier", b.by2(), 0.9, 1e-12);
        expect("nbt mode", b.mode() == AnimationMode.TOGGLE, true);
        expect("nbt input", b.input() == AnimationInput.MANUAL, true);
        expect("nbt output", b.output(), true);
        expect("nbt ch1", "minecraft:stone".equals(b.channelItem()), true);
        expect("nbt chName", "ch".equals(b.channelName()), true);
        expect("nbt triggers", b.attachedTriggers().equals(List.of(feature)), true);
        expect("nbt texts", b.attachedTexts().equals(List.of(feature)), true);
        expect("nbt valid", b.valid(), true);
        expect("nbt savedT", b.savedT(), 0.4, 1e-12);
        expect("nbt ccName", "probe_anim".equals(b.ccName()), true);
        log("nbt tag bytes~=" + tag.sizeInBytes());
    }

    // ================================================================
    // 三角面级模型组
    // ================================================================

    private static void modelGroups() {
        final UUID body = UUID.randomUUID();
        final Solid.Placed a = twoQuads(body, 0);
        final Solid.Placed c = oneQuad(body, 5);
        final ModelGroups.Body groups = ModelGroups.build(List.of(a, c));
        expect("groups count", groups.componentCount(), 2, 0.0);
        expect("group0 tris", groups.components().get(0).tris(), 4, 0.0);
        expect("group1 tris", groups.components().get(1).tris(), 2, 0.0);
        expect("face A0", groups.componentOfFace(a, 0), 0, 0.0);
        expect("face A1", groups.componentOfFace(a, 1), 0, 0.0);
        expect("face C0", groups.componentOfFace(c, 0), 1, 0.0);
        expect("point A", groups.componentOfPoint(a, new Vector3d(1.05, 0.5, 0)),
                groups.componentOfFace(a, 0), 0.0);
        expect("point C", groups.componentOfPoint(c, new Vector3d(5.5, 0.5, 0)), 1, 0.0);
        final double[] pivot = groups.pivotOf(new int[] {0, 1});
        expect("pivot x", pivot[0], 3.0, 1e-9);
        expect("pivot y", pivot[1], 0.5, 1e-9);

        // 指纹匹配：刚保存的引用应全部命中
        final List<AnimGroupRef> refs = new ArrayList<>();
        for (final ModelGroups.Component comp : groups.components()) {
            refs.add(new AnimGroupRef(comp.fingerprint(), comp.tris(), comp.bbox(),
                    comp.featureIds(), comp.centroid()));
        }
        final int[] match = groups.match(refs);
        expect("match size", match.length, refs.size(), 0.0);
        for (int i = 0; i < match.length; i++) {
            expect("match " + i, match[i] >= 0, true);
        }
        // 改一位指纹 ⇒ 失效
        final int[] bad = groups.match(List.of(new AnimGroupRef(
                refs.get(0).fingerprint() ^ 1L, refs.get(0).tris(), refs.get(0).bbox(),
                refs.get(0).featureIds(), refs.get(0).anchor())));
        expect("bad fingerprint invalid", bad[0], -1, 0.0);
        // 同一几何重建 ⇒ 指纹必须一致（排序/遍历顺序无关）
        final ModelGroups.Body again = ModelGroups.build(List.of(a, c));
        for (int i = 0; i < groups.componentCount(); i++) {
            expect("fingerprint stable " + i,
                    again.components().get(i).fingerprint() == groups.components().get(i).fingerprint(),
                    true);
        }
        log("groups comps=" + groups.componentCount() + " ms=" + groups.millis());
    }

    private static Solid.Placed twoQuads(final UUID body, final double z) {
        final List<SolidMesh.Vertex> verts = new ArrayList<>();
        final List<Integer> idx = new ArrayList<>();
        addQuad(verts, idx, 0, 0, z, 1, 1, z);
        addQuad(verts, idx, 1, 0, z, 2, 1, z);
        return placed(body, verts, idx);
    }

    private static Solid.Placed oneQuad(final UUID body, final double x) {
        final List<SolidMesh.Vertex> verts = new ArrayList<>();
        final List<Integer> idx = new ArrayList<>();
        addQuad(verts, idx, x, 0, 0, x + 1, 1, 0);
        return placed(body, verts, idx);
    }

    private static void addQuad(final List<SolidMesh.Vertex> verts, final List<Integer> idx,
                                final double x0, final double y0, final double z0,
                                final double x1, final double y1, final double z1) {
        final int base = verts.size();
        verts.add(vertex(x0, y0, z0));
        verts.add(vertex(x1, y0, z0));
        verts.add(vertex(x1, y1, z1));
        verts.add(vertex(x0, y1, z1));
        // 与 SolidUv 一致的四边形： [0,1,2, 0,2,3]
        idx.add(base);
        idx.add(base + 1);
        idx.add(base + 2);
        idx.add(base);
        idx.add(base + 2);
        idx.add(base + 3);
    }

    private static SolidMesh.Vertex vertex(final double x, final double y, final double z) {
        return new SolidMesh.Vertex(new Vector3d(x, y, z), new Vector3d(0, 0, 1), x, y);
    }

    private static Solid.Placed placed(final UUID body, final List<SolidMesh.Vertex> verts,
                                       final List<Integer> idx) {
        final int[] indices = idx.stream().mapToInt(Integer::intValue).toArray();
        final Solid solid = new Solid(UUID.randomUUID(), body, UUID.randomUUID(), 1,
                new Solid.Shape.Plane(0, 0, 0, 0, 0, 1, 0, null, -1),
                SolidAppearance.EMPTY);
        return new Solid.Placed(solid, List.of(), List.of(),
                new SolidMesh.Mesh(List.copyOf(verts), indices), new Vector3d(0, 0, 1));
    }

    // ================================================================

    private static void expectVec(final String label, final Vector3d got, final Vector3d want,
                                  final double eps) {
        final double d = got.distance(want);
        if (d > eps) {
            fail(label + " got=" + vec(got) + " want=" + vec(want) + " dist=" + d);
        } else {
            log(label + " ok " + vec(got));
        }
    }

    private static void expect(final String label, final double got, final double want,
                               final double eps) {
        if (Math.abs(got - want) > eps) {
            fail(label + " got=" + got + " want=" + want);
        } else {
            log(label + " ok " + fmt(got));
        }
    }

    private static void expect(final String label, final boolean got, final boolean want) {
        if (got != want) {
            fail(label + " got=" + got + " want=" + want);
        } else {
            log(label + " ok");
        }
    }

    private static void fail(final String message) {
        failures++;
        System.out.println("[anim-math] FAIL " + message);
    }

    private static void log(final String message) {
        System.out.println("[anim-math] " + message);
    }

    private static String fmt(final double v) {
        return String.format(java.util.Locale.ROOT, "%.6f", v);
    }

    private static String vec(final Vector3d v) {
        return "(" + fmt(v.x) + "," + fmt(v.y) + "," + fmt(v.z) + ")";
    }
}
