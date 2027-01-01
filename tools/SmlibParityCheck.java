// Shadow parity check: same Solid/Sketch model through legacy backend and SmlibGeometryBackend.
// Compares Placed count/order/view ids, mesh volume and mesh bounding boxes.
// Usage: java -cp "<build classes>;<gson>;<joml>;<minecraft>" SmlibParityCheck

import com.ovo.sablestopnow.geometry.GeometryRuntime;
import com.ovo.sablestopnow.geometry.api.ModelGeometryBackend;
import com.ovo.sablestopnow.geometry.eval.ShadowGeometryBackend;
import com.ovo.sablestopnow.geometry.smlib.SmlibGeometryBackend;
import com.ovo.sablestopnow.sketch.Extrude;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchPlane;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.joml.Vector3d;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class SmlibParityCheck {

    private record Scenario(String name, List<Solid> solids, List<Sketch> sketches) {
    }

    private static int checks;
    private static int failures;
    private static double maxVolumeRelDiff;
    private static double maxBboxDiff;

    private SmlibParityCheck() {
    }

    private static void check(final boolean ok, final String message) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + message);
        }
    }

    private static Sketch rectangleSketch(final UUID body, final String name,
                                          final double x0, final double y0,
                                          final double x1, final double y1) {
        final SketchPlane plane = SketchPlane.base(SketchPlane.Base.FRONT, new Vector3d(0, 0, 0));
        final Sketch sketch = new Sketch(UUID.randomUUID(), body, name, plane);
        sketch.addLine(x0, y0, x1, y0);
        sketch.addLine(x1, y0, x1, y1);
        sketch.addLine(x1, y1, x0, y1);
        sketch.addLine(x0, y1, x0, y0);
        return sketch;
    }

    private static double meshVolume(final SolidMesh.Mesh mesh) {
        double volume = 0.0;
        final int[] idx = mesh.indices();
        for (int i = 0; i + 2 < idx.length; i += 3) {
            final Vector3d a = mesh.vertices().get(idx[i]).position();
            final Vector3d b = mesh.vertices().get(idx[i + 1]).position();
            final Vector3d c = mesh.vertices().get(idx[i + 2]).position();
            volume += new Vector3d(a).dot(new Vector3d(b).cross(c)) / 6.0;
        }
        return Math.abs(volume);
    }

    private static double[] meshBounds(final SolidMesh.Mesh mesh) {
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;
        for (final SolidMesh.Vertex v : mesh.vertices()) {
            final Vector3d p = v.position();
            minX = Math.min(minX, p.x);
            minY = Math.min(minY, p.y);
            minZ = Math.min(minZ, p.z);
            maxX = Math.max(maxX, p.x);
            maxY = Math.max(maxY, p.y);
            maxZ = Math.max(maxZ, p.z);
        }
        return new double[] {minX, minY, minZ, maxX, maxY, maxZ};
    }

    private static List<Solid.Placed> quietLegacyPlaceAll(final Scenario scenario) {
        final PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(OutputStream.nullOutputStream()));
            return GeometryRuntime.legacy().placeAll(scenario.solids(), scenario.sketches());
        } finally {
            System.setOut(original);
        }
    }

    private static List<Scenario> scenarios() {
        final List<Scenario> out = new ArrayList<>();

        // 1. Plain extrusion.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "box", 0, 0, 2, 2);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            out.add(new Scenario("box", List.of(mat), List.of(sk)));
        }
        // 2. Extrusion + through cut.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "cut-mat", 0, 0, 2, 2);
            final Sketch cutSk = rectangleSketch(body, "cut", 0.5, 0.5, 1.5, 1.5);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid cut = Solid.createCut(body, cutSk.id(), 2, Extrude.Params.oneSided(5));
            out.add(new Scenario("cut", List.of(mat, cut), List.of(sk, cutSk)));
        }
        // 3. Extrusion + cut + fillet whose EdgeRef points at the cut id.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "fillet-mat", 0, 0, 2, 2);
            final Sketch cutSk = rectangleSketch(body, "fillet-cut", 0.5, 0.5, 1.5, 1.5);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid cut = Solid.createCut(body, cutSk.id(), 2, Extrude.Params.oneSided(5));
            final Solid.Shape.EdgeRef edge = new Solid.Shape.EdgeRef(
                    cut.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid fillet = Solid.createFillet(body, sk.id(), 3, 0.2, List.of(edge));
            out.add(new Scenario("fillet-remap",
                    List.of(mat, cut, fillet), List.of(sk, cutSk)));
        }
        // 4. Multi-material + index-scoped cuts.
        {
            final UUID body = UUID.randomUUID();
            final Sketch matA = rectangleSketch(body, "multi-a", 0, 0, 2, 2);
            final Sketch matB = rectangleSketch(body, "multi-b", 5, 0, 7, 2);
            final Sketch cutA = rectangleSketch(body, "multi-ca", 0.5, 0.5, 1.5, 1.5);
            final Sketch cutB = rectangleSketch(body, "multi-cb", 5.5, 0.5, 6.5, 1.5);
            final Solid solidA = Solid.create(body, matA.id(), 1, Extrude.Params.oneSided(2));
            final Solid cutSolidB = Solid.createCut(body, cutB.id(), 2,
                    Extrude.Params.oneSided(5));
            final Solid solidB = Solid.create(body, matB.id(), 3, Extrude.Params.oneSided(2));
            final Solid cutSolidA = Solid.createCut(body, cutA.id(), 4,
                    Extrude.Params.oneSided(5));
            out.add(new Scenario("multi-material",
                    List.of(solidA, cutSolidB, solidB, cutSolidA),
                    List.of(matA, matB, cutA, cutB)));
        }
        // 5. Mirror of a material.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "mirror", 0, 0, 2, 2);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid mirror = Solid.createMirror(body, sk.id(), 2,
                    5, 0, 0, 1, 0, 0, List.of(mat.id()));
            out.add(new Scenario("mirror", List.of(mat, mirror), List.of(sk)));
        }
        // 6. Pattern of a material.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "pattern", 0, 0, 2, 2);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid pattern = Solid.createPattern(body, sk.id(), 2,
                    List.of(new Solid.Shape.Dir(1, 0, 0, 3, 3)), List.of(mat.id()));
            out.add(new Scenario("pattern", List.of(mat, pattern), List.of(sk)));
        }
        // 7. Clone with scale + rotation + translation.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "clone", 0, 0, 4, 2);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(1));
            final Solid clone = Solid.createClone(body, sk.id(), 2,
                    10, 0, 0, 0, 0, 90, 2, List.of(mat.id()));
            out.add(new Scenario("clone", List.of(mat, clone), List.of(sk)));
        }
        // 8. Fillet + mirror whose source list includes material and cut.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "mix-mat", 0, 0, 2, 2);
            final Sketch cutSk = rectangleSketch(body, "mix-cut", 0.5, 0.5, 1.5, 1.5);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid cut = Solid.createCut(body, cutSk.id(), 2, Extrude.Params.oneSided(5));
            final Solid.Shape.EdgeRef edge = new Solid.Shape.EdgeRef(
                    mat.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid fillet = Solid.createFillet(body, sk.id(), 3, 0.2, List.of(edge));
            final Solid mirror = Solid.createMirror(body, sk.id(), 4,
                    5, 0, 0, 1, 0, 0, List.of(mat.id(), cut.id()));
            out.add(new Scenario("fillet-mirror-cut-sources",
                    List.of(mat, cut, fillet, mirror), List.of(sk, cutSk)));
        }
        // 9. Clone whose selected sources include material + cut + fillet.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "csg-clone-mat", 0, 0, 2, 2);
            final Sketch cutSk = rectangleSketch(body, "csg-clone-cut", 0.5, 0.5, 1.5, 1.5);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid cut = Solid.createCut(body, cutSk.id(), 2, Extrude.Params.oneSided(5));
            final Solid.Shape.EdgeRef edge = new Solid.Shape.EdgeRef(
                    mat.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid fillet = Solid.createFillet(body, sk.id(), 3, 0.2, List.of(edge));
            final Solid clone = Solid.createClone(body, sk.id(), 4,
                    5, 0, 0, 0, 0, 0, 1,
                    List.of(mat.id(), cut.id(), fillet.id()));
            out.add(new Scenario("clone-selected-csg",
                    List.of(mat, cut, fillet, clone), List.of(sk, cutSk)));
        }
        // 10. Fillet whose EdgeRef targets the mirror product.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "mirror-fillet-mat", 0, 0, 2, 2);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid mirror = Solid.createMirror(body, sk.id(), 2,
                    5, 0, 0, 1, 0, 0, List.of(mat.id()));
            final Solid.Shape.EdgeRef edge = new Solid.Shape.EdgeRef(
                    mirror.id(), 10, 0, 2, 10, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid fillet = Solid.createFillet(body, sk.id(), 3, 0.2, List.of(edge));
            out.add(new Scenario("mirror-product-fillet",
                    List.of(mat, mirror, fillet), List.of(sk)));
        }
        // 11. Fillet whose EdgeRef targets a pattern product (base ref coordinates).
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "pattern-fillet-mat", 0, 0, 2, 2);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid pattern = Solid.createPattern(body, sk.id(), 2,
                    List.of(new Solid.Shape.Dir(1, 0, 0, 3, 3)), List.of(mat.id()));
            final Solid.Shape.EdgeRef edge = new Solid.Shape.EdgeRef(
                    pattern.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid fillet = Solid.createFillet(body, sk.id(), 3, 0.2, List.of(edge));
            out.add(new Scenario("pattern-product-fillet",
                    List.of(mat, pattern, fillet), List.of(sk)));
        }
        // 12. Mirror whose sources include the material and its fillet feature.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "mirror-fillet-source-mat", 0, 0, 2, 2);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid.Shape.EdgeRef edge = new Solid.Shape.EdgeRef(
                    mat.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid fillet = Solid.createFillet(body, sk.id(), 2, 0.2, List.of(edge));
            final Solid mirror = Solid.createMirror(body, sk.id(), 3,
                    5, 0, 0, 1, 0, 0, List.of(mat.id(), fillet.id()));
            out.add(new Scenario("mirror-fillet-source",
                    List.of(mat, fillet, mirror), List.of(sk)));
        }
        // 13. Pattern whose sources include the material and its fillet feature.
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "pattern-fillet-source-mat", 0, 0, 2, 2);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid.Shape.EdgeRef edge = new Solid.Shape.EdgeRef(
                    mat.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid fillet = Solid.createFillet(body, sk.id(), 2, 0.2, List.of(edge));
            final Solid pattern = Solid.createPattern(body, sk.id(), 3,
                    List.of(new Solid.Shape.Dir(1, 0, 0, 3, 3)),
                    List.of(mat.id(), fillet.id()));
            out.add(new Scenario("pattern-fillet-source",
                    List.of(mat, fillet, pattern), List.of(sk)));
        }
        // 14. Fillet EdgeRef targeting a Clone product (legacy ignores it).
        {
            final UUID body = UUID.randomUUID();
            final Sketch sk = rectangleSketch(body, "clone-fillet-mat", 0, 0, 2, 2);
            final Solid mat = Solid.create(body, sk.id(), 1, Extrude.Params.oneSided(2));
            final Solid clone = Solid.createClone(body, sk.id(), 2,
                    5, 0, 0, 0, 0, 0, 1, List.of(mat.id()));
            final Solid.Shape.EdgeRef edge = new Solid.Shape.EdgeRef(
                    clone.id(), 7, 0, 2, 7, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid fillet = Solid.createFillet(body, sk.id(), 3, 0.2, List.of(edge));
            out.add(new Scenario("clone-product-fillet",
                    List.of(mat, clone, fillet), List.of(sk)));
        }
        return out;
    }

    public static void main(final String[] args) {
        try (SmlibGeometryBackend smlib = SmlibGeometryBackend.open()) {
            final List<Scenario> scenarios = scenarios();
            for (final Scenario scenario : scenarios) {
                final List<Solid.Placed> legacy = quietLegacyPlaceAll(scenario);
                final List<Solid.Placed> candidate = smlib.placeAll(
                        scenario.solids(), scenario.sketches());
                check(legacy.size() == candidate.size(),
                        scenario.name() + ": Placed count legacy=" + legacy.size()
                                + " smlib=" + candidate.size());
                final int n = Math.min(legacy.size(), candidate.size());
                for (int i = 0; i < n; i++) {
                    final Solid.Placed a = legacy.get(i);
                    final Solid.Placed b = candidate.get(i);
                    final String tag = scenario.name() + "[" + i + "]";
                    check(a.solid().id().equals(b.solid().id()), tag + ": solid id matches");
                    check(a.solid().index() == b.solid().index(), tag + ": index matches");
                    check(a.solid().shape().getClass().equals(b.solid().shape().getClass()),
                            tag + ": shape class matches");
                    final double va = meshVolume(a.mesh());
                    final double vb = meshVolume(b.mesh());
                    final double rel = Math.abs(va - vb) / Math.max(1.0, Math.max(va, vb));
                    maxVolumeRelDiff = Math.max(maxVolumeRelDiff, rel);
                    check(rel <= 1.0e-5, tag + ": volume legacy=" + va + " smlib=" + vb
                            + " rel=" + rel);
                    final double[] ba = meshBounds(a.mesh());
                    final double[] bb = meshBounds(b.mesh());
                    double axisDiff = 0.0;
                    for (int k = 0; k < 6; k++) {
                        axisDiff = Math.max(axisDiff, Math.abs(ba[k] - bb[k]));
                    }
                    maxBboxDiff = Math.max(maxBboxDiff, axisDiff);
                    check(axisDiff <= 1.0e-4, tag + ": bbox legacy="
                            + java.util.Arrays.toString(ba) + " smlib="
                            + java.util.Arrays.toString(bb) + " diff=" + axisDiff);
                }
            }

            // S5 in-game shadow mode: return the primary result while logging candidate diffs.
            if (!scenarios.isEmpty()) {
                final List<String> shadowLogs = new ArrayList<>();
                final Scenario base = scenarios.get(0);
                try (ShadowGeometryBackend shadow = new ShadowGeometryBackend(
                        GeometryRuntime.legacy(), smlib, shadowLogs::add)) {
                    final List<Solid.Placed> shadowResult = shadow.placeAll(
                            base.solids(), base.sketches());
                    check(shadowResult.size() == 1, "shadow mode returns the primary result");
                    check(shadowResult.size() == 1
                                    && Math.abs(meshVolume(shadowResult.get(0).mesh()) - 8.0) < 1.0e-6,
                            "shadow mode returns the primary box geometry");
                    check(shadowLogs.isEmpty(),
                            "shadow mode logs no mismatch for a supported model: " + shadowLogs);
                }
            }
        } catch (final Throwable error) {
            failures++;
            System.out.println("FAIL unexpected: " + error);
            error.printStackTrace(System.out);
        }
        System.out.println("SMLIB_PARITY_CHECK=" + (failures == 0 ? "OK" : "FAIL")
                + " checks=" + checks + " failures=" + failures
                + " maxVolumeRelDiff=" + maxVolumeRelDiff
                + " maxBboxDiff=" + maxBboxDiff);
        if (failures > 0) {
            System.exit(1);
        }
    }
}
