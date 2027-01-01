import com.ovo.sablestopnow.sketch.SolidMesh;
import com.ovo.sablestopnow.geometry.legacy.CsgMesh;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 无头验证「共享顶点的平滑法线」：
 * <ul>
 *   <li>两片夹角 10° 的曲面片 ⇒ 共享边上的顶点法线应被平均（不再各用各的平面法线）；</li>
 *   <li>两片夹角 90° 的硬边 ⇒ 共享顶点仍保留各自法线（棱边不被磨圆）。</li>
 * </ul>
 */
public final class SmoothNormalProbe {

    private static int failures = 0;

    public static void main(String[] args) {
        smooth();
        hard();
        if (failures == 0) {
            System.out.println("SMOOTH_NORMAL_CHECK=OK");
        } else {
            System.out.println("SMOOTH_NORMAL_CHECK=FAIL failures=" + failures);
            System.exit(1);
        }
    }

    /** 两片共边、法线夹角 10°：共享顶点法线应相等（平均）。 */
    private static void smooth() {
        final double a = Math.toRadians(10.0);
        // 共用边 P0=(0,0,0)、P1=(0,1,0)。
        // triA 法线 +x：P0,(0,0,-1),P1；triB 法线 (cos a,0,sin a)：P0,(sin a,0,-cos a),P1。
        final Vector3d p0 = new Vector3d(0, 0, 0);
        final Vector3d p1 = new Vector3d(0, 1, 0);
        final List<Vector3d[]> tris = new ArrayList<>();
        tris.add(new Vector3d[] {new Vector3d(p0), new Vector3d(0, 0, -1),
                new Vector3d(p1)});
        tris.add(new Vector3d[] {new Vector3d(p0),
                new Vector3d(Math.sin(a), 0, -Math.cos(a)), new Vector3d(p1)});
        final SolidMesh.Mesh mesh = CsgMesh.toMesh(CsgMesh.fromMesh(mesh(tris), null));
        final Map<String, List<Vector3d>> byPos = group(mesh);
        int checked = 0;
        for (final Map.Entry<String, List<Vector3d>> e : byPos.entrySet()) {
            if (e.getValue().size() < 2) {
                continue;
            }
            checked++;
            final Vector3d n0v = e.getValue().get(0);
            for (final Vector3d n : e.getValue()) {
                final double dot = n0v.dot(n);
                if (dot < 0.9999) {
                    fail("smooth shared vertex normals differ dot=" + fmt(dot));
                }
            }
        }
        log("smooth shared vertices=" + checked);
        if (checked == 0) {
            fail("smooth: no shared vertices found");
        }
    }

    /** 两片夹角 90°：共享顶点保留各自法线。 */
    private static void hard() {
        final List<Vector3d[]> tris = new ArrayList<>();
        // triA 法线 +x；triB 法线 +z（同一共用边，夹角 90°）
        tris.add(new Vector3d[] {new Vector3d(0, 0, 0), new Vector3d(0, 0, -1),
                new Vector3d(0, 1, 0)});
        tris.add(new Vector3d[] {new Vector3d(0, 0, 0), new Vector3d(1, 0, 0),
                new Vector3d(0, 1, 0)});
        final SolidMesh.Mesh mesh = CsgMesh.toMesh(CsgMesh.fromMesh(mesh(tris), null));
        final Map<String, List<Vector3d>> byPos = group(mesh);
        int hard = 0;
        for (final Map.Entry<String, List<Vector3d>> e : byPos.entrySet()) {
            if (e.getValue().size() < 2) {
                continue;
            }
            boolean differs = false;
            for (final Vector3d n : e.getValue()) {
                if (e.getValue().get(0).dot(n) < 0.9999) {
                    differs = true;
                }
            }
            if (differs) {
                hard++;
            }
        }
        log("hard shared vertices kept separate=" + hard);
        if (hard == 0) {
            fail("hard: 90-degree edge was smoothed away");
        }
    }

    private static SolidMesh.Mesh mesh(final List<Vector3d[]> tris) {
        final List<SolidMesh.Vertex> vs = new ArrayList<>();
        final List<Integer> idx = new ArrayList<>();
        for (final Vector3d[] t : tris) {
            for (final Vector3d p : t) {
                idx.add(vs.size());
                vs.add(new SolidMesh.Vertex(new Vector3d(p), new Vector3d(0, 0, 1), 0, 0));
            }
        }
        final int[] arr = new int[idx.size()];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = idx.get(i);
        }
        return new SolidMesh.Mesh(vs, arr);
    }

    private static Map<String, List<Vector3d>> group(final SolidMesh.Mesh mesh) {
        final Map<String, List<Vector3d>> out = new HashMap<>();
        for (final SolidMesh.Vertex v : mesh.vertices()) {
            final Vector3d p = v.position();
            final String k = Math.round(p.x * 1e4) + "," + Math.round(p.y * 1e4) + ","
                    + Math.round(p.z * 1e4);
            out.computeIfAbsent(k, x -> new ArrayList<>()).add(v.normal());
        }
        return out;
    }

    private static String fmt(final double v) {
        return String.format(java.util.Locale.ROOT, "%.5f", v);
    }

    private static void log(final String s) {
        System.out.println("[smooth] " + s);
    }

    private static void fail(final String why) {
        failures++;
        System.out.println("[smooth] FAIL " + why);
    }
}
