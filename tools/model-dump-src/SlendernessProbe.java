import com.ovo.sablestopnow.sketch.Features;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;

/**
 * 无头验证「细长程度与朝向无关」：
 * 同一根 2×0.1 的细条，按 0° / 30° / 45° 旋转后 {@code slenderness} 应当几乎相同，
 * 且都 ≥ 2（旧实现用世界轴包围跨度，45° 时会算成 ≈1，导致"有的圆角能合并、有的不能"）。
 */
public final class SlendernessProbe {

    private static int failures = 0;

    public static void main(String[] args) {
        final double base = strip(Math.toRadians(0.0));
        final double r30 = strip(Math.toRadians(30.0));
        final double r45 = strip(Math.toRadians(45.0));
        final double square = squareSlenderness();
        log("slender 0deg=" + fmt(base) + " 30deg=" + fmt(r30) + " 45deg=" + fmt(r45)
                + " square=" + fmt(square));
        if (base < 2.0 || r30 < 2.0 || r45 < 2.0) {
            fail("a thin strip fell below the merge threshold (2.0)");
        }
        if (Math.abs(base - r45) > 0.5 || Math.abs(base - r30) > 0.5) {
            fail("slenderness depends on orientation");
        }
        if (square > 1.3) {
            fail("a square must be close to 1, got " + fmt(square));
        }
        // 窄条判据（圆角带宽度）：2×0.1 的条 ≈ 0.1 格，正方形 ≈ 1 格
        final double wStrip = stripWidth(Math.toRadians(45.0));
        final double wSquare = squareWidth();
        log("minorWidth strip=" + fmt(wStrip) + " square=" + fmt(wSquare));
        if (wStrip > 0.12) {
            fail("a 0.1-wide fillet strip must count as narrow, got " + fmt(wStrip));
        }
        if (wSquare < 0.5) {
            fail("a 1x1 face must not count as narrow, got " + fmt(wSquare));
        }
        if (failures == 0) {
            System.out.println("SLENDERNESS_CHECK=OK");
        } else {
            System.out.println("SLENDERNESS_CHECK=FAIL failures=" + failures);
            System.exit(1);
        }
    }

    /** 2×0.1 的细条，绕 Z 旋转 {@code a}，返回 slenderness。 */
    private static double strip(final double a) {
        return Features.slenderness(stripFace(a));
    }

    /** 同一根细条的短方向等效宽度（应 ≈ 0.1）。 */
    private static double stripWidth(final double a) {
        return Features.minorWidth(stripFace(a));
    }

    private static Features.Face stripFace(final double a) {
        final double c = Math.cos(a);
        final double s = Math.sin(a);
        final double[][] quad = {{0, 0}, {2, 0}, {2, 0.1}, {0, 0.1}};
        final List<Vector3d[]> tris = new ArrayList<>();
        final Vector3d p0 = rot(quad[0], c, s);
        final Vector3d p1 = rot(quad[1], c, s);
        final Vector3d p2 = rot(quad[2], c, s);
        final Vector3d p3 = rot(quad[3], c, s);
        tris.add(new Vector3d[] {p0, p1, p2});
        tris.add(new Vector3d[] {p0, p2, p3});
        return new Features.Face(0, Features.Kind.CURVED,
                new Vector3d(p0), new Vector3d(0, 0, 1), tris, List.of(), 0.2);
    }

    /** 正方形 ≈ 1。 */
    private static double squareSlenderness() {
        return Features.slenderness(squareFace());
    }

    private static double squareWidth() {
        return Features.minorWidth(squareFace());
    }

    private static Features.Face squareFace() {
        final List<Vector3d[]> tris = new ArrayList<>();
        tris.add(new Vector3d[] {new Vector3d(0, 0, 0), new Vector3d(1, 0, 0),
                new Vector3d(1, 1, 0)});
        tris.add(new Vector3d[] {new Vector3d(0, 0, 0), new Vector3d(1, 1, 0),
                new Vector3d(0, 1, 0)});
        return new Features.Face(0, Features.Kind.PLANAR,
                new Vector3d(0, 0, 0), new Vector3d(0, 0, 1), tris, List.of(), 1.0);
    }

    private static Vector3d rot(final double[] p, final double c, final double s) {
        return new Vector3d(p[0] * c - p[1] * s, p[0] * s + p[1] * c, 0);
    }

    private static String fmt(final double v) {
        return String.format(java.util.Locale.ROOT, "%.3f", v);
    }

    private static void log(final String s) {
        System.out.println("[slender] " + s);
    }

    private static void fail(final String why) {
        failures++;
        System.out.println("[slender] FAIL " + why);
    }
}
