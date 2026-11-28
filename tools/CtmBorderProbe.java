import com.ovo.sablestopnow.sketch.CtmBorder;
import com.ovo.sablestopnow.sketch.Features;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;

/**
 * 无头验证 CTM 边框几何：真实外环/孔环/miter，不再用包围盒四条边。
 */
public final class CtmBorderProbe {

    private static int failures = 0;

    public static void main(String[] args) {
        square();
        triangle();
        ring();
        lShape();
        if (failures == 0) {
            System.out.println("CTM_BORDER_CHECK=OK");
        } else {
            System.out.println("CTM_BORDER_CHECK=FAIL failures=" + failures);
            System.exit(1);
        }
    }

    private static void square() {
        final List<Vector3d[]> tris = new ArrayList<>();
        tris.add(new Vector3d[] {v(0, 0), v(1, 0), v(1, 1)});
        tris.add(new Vector3d[] {v(0, 0), v(1, 1), v(0, 1)});
        final List<CtmBorder.Strip> strips = CtmBorder.stripsOf(face(tris), 0.1);
        log("square strips=" + strips.size());
        if (strips.size() != 4) {
            fail("square strips " + strips.size() + " != 4");
        }
        // 每条边内缩 0.1：四个内角应该在 (0.1,0.1)..(0.9,0.9)
        double minX = 9, maxX = -9, minY = 9, maxY = -9;
        for (final CtmBorder.Strip s : strips) {
            for (final Vector3d p : new Vector3d[] {s.inner0(), s.inner1()}) {
                minX = Math.min(minX, p.x);
                maxX = Math.max(maxX, p.x);
                minY = Math.min(minY, p.y);
                maxY = Math.max(maxY, p.y);
            }
        }
        log("square inner bounds=" + fmt(minX) + ".." + fmt(maxX)
                + ", " + fmt(minY) + ".." + fmt(maxY));
        if (Math.abs(minX - 0.1) > 1e-6 || Math.abs(maxX - 0.9) > 1e-6
                || Math.abs(minY - 0.1) > 1e-6 || Math.abs(maxY - 0.9) > 1e-6) {
            fail("square inner bounds");
        }
    }

    private static void triangle() {
        final List<Vector3d[]> tris = new ArrayList<>();
        tris.add(new Vector3d[] {v(0, 0), v(2, 0), v(0, 2)});
        final List<CtmBorder.Strip> strips = CtmBorder.stripsOf(face(tris), 0.1);
        log("triangle strips=" + strips.size());
        if (strips.size() != 3) {
            fail("triangle strips " + strips.size() + " != 3");
        }
    }

    private static void ring() {
        final List<Vector3d[]> tris = new ArrayList<>();
        // 4x4 外框、2x2 孔，8 个三角形
        tris.add(new Vector3d[] {v(0, 0), v(4, 0), v(3, 1)});
        tris.add(new Vector3d[] {v(0, 0), v(3, 1), v(1, 1)});
        tris.add(new Vector3d[] {v(4, 0), v(4, 4), v(3, 3)});
        tris.add(new Vector3d[] {v(4, 0), v(3, 3), v(3, 1)});
        tris.add(new Vector3d[] {v(4, 4), v(0, 4), v(1, 3)});
        tris.add(new Vector3d[] {v(4, 4), v(1, 3), v(3, 3)});
        tris.add(new Vector3d[] {v(0, 4), v(0, 0), v(1, 1)});
        tris.add(new Vector3d[] {v(0, 4), v(1, 1), v(1, 3)});
        final List<CtmBorder.Strip> strips = CtmBorder.stripsOf(face(tris), 0.1);
        log("ring strips=" + strips.size());
        if (strips.size() != 8) {
            fail("ring strips " + strips.size() + " != 8");
        }
    }

    private static void lShape() {
        final double[][] outline = {
                {0, 0}, {2, 0}, {2, 1}, {1, 1}, {1, 2}, {0, 2}
        };
        final List<Vector3d[]> tris = new ArrayList<>();
        for (int i = 1; i + 1 < outline.length; i++) {
            tris.add(new Vector3d[] {
                    v(outline[0][0], outline[0][1]),
                    v(outline[i][0], outline[i][1]),
                    v(outline[i + 1][0], outline[i + 1][1])});
        }
        final List<CtmBorder.Strip> strips = CtmBorder.stripsOf(face(tris), 0.1);
        log("l-shape strips=" + strips.size());
        if (strips.size() != 6) {
            fail("l-shape strips " + strips.size() + " != 6");
        }
    }

    private static Features.Face face(final List<Vector3d[]> tris) {
        return new Features.Face(0, Features.Kind.PLANAR,
                new Vector3d(1, 1, 0), new Vector3d(0, 0, 1),
                tris, List.of(), 1.0);
    }

    private static Vector3d v(final double x, final double y) {
        return new Vector3d(x, y, 0);
    }

    private static String fmt(final double v) {
        return String.format(java.util.Locale.ROOT, "%.4f", v);
    }

    private static void log(final String s) {
        System.out.println("[ctm-border] " + s);
    }

    private static void fail(final String why) {
        failures++;
        System.out.println("[ctm-border] FAIL " + why);
    }
}
