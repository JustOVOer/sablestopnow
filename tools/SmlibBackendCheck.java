// End-to-end check for SmlibGeometryBackend: Solid/Sketch feature subset -> SmlibKernel -> Placed.
// Requires the development or embedded SMLib runtime configuration used by SmlibKernel.open().
// Usage: java -cp "<build classes>;<gson>;<joml>;<minecraft>" SmlibBackendCheck

import com.ovo.sablestopnow.geometry.eval.GeometryTopologyCache;
import com.ovo.sablestopnow.geometry.smlib.SmlibGeometryBackend;
import com.ovo.sablestopnow.sketch.Extrude;
import com.ovo.sablestopnow.sketch.Features;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchPlane;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.joml.Vector3d;

import java.util.List;
import java.util.UUID;

public final class SmlibBackendCheck {

    private static int checks;
    private static int failures;

    private SmlibBackendCheck() {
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

    private static boolean near(final double a, final double b, final double tol) {
        return Math.abs(a - b) <= tol;
    }

    private static boolean zeroUv(final SolidMesh.Mesh mesh) {
        for (final SolidMesh.Vertex vertex : mesh.vertices()) {
            if (vertex.u() != 0.0 || vertex.v() != 0.0) {
                return false;
            }
        }
        return true;
    }

    public static void main(final String[] args) {
        try (SmlibGeometryBackend backend = SmlibGeometryBackend.open()) {
            check("smlib".equals(backend.info().id()), "backend reports smlib");

            final UUID body = UUID.randomUUID();
            final Sketch materialSketch = rectangleSketch(body, "material", 0, 0, 2, 2);
            final Solid material = Solid.create(body, materialSketch.id(), 1,
                    Extrude.Params.oneSided(2));

            final List<Solid.Placed> base = backend.placeAll(List.of(material),
                    List.of(materialSketch));
            check(base.size() == 1, "single extrusion maps to one Placed");
            if (base.size() != 1) {
                return;
            }
            final Solid.Placed basePlaced = base.get(0);
            final SolidMesh.Mesh baseMesh = basePlaced.mesh();
            check(baseMesh != null && !baseMesh.isEmpty(), "Smlib mesh is non-empty");
            check(zeroUv(baseMesh), "mesh came through GeometryOutputAdapter (UV zero)");
            check(basePlaced.boxes() != null && !basePlaced.boxes().isEmpty(),
                    "collision boxes generated from mesh");
            check(basePlaced.edges() != null && !basePlaced.edges().isEmpty(),
                    "topology edges mapped to wireframe");
            check(basePlaced.planeNormal() != null, "plane normal retained");
            check(near(meshVolume(baseMesh), 8.0, 1e-6), "base volume is 8");
            final Features.Graph exactGraph = GeometryTopologyCache.get(baseMesh);
            check(exactGraph != null, "backend registered exact topology graph");
            final Features.Graph featuresGraph = Features.ofNow(basePlaced);
            check(exactGraph != null && featuresGraph == exactGraph,
                    "Features.ofNow consumes registered exact topology");
            check(exactGraph != null && exactGraph.faces().size() == 6,
                    "exact topology has six faces for the box");

            final Sketch cutSketch = rectangleSketch(body, "cut", 0.5, 0.5, 1.5, 1.5);
            final Solid cut = Solid.createCut(body, cutSketch.id(), 2,
                    Extrude.Params.oneSided(5));
            final List<Solid.Placed> cutResult = backend.placeAll(
                    List.of(material, cut), List.of(materialSketch, cutSketch));
            check(cutResult.size() == 1, "extrusion + cut maps to one Placed");
            if (cutResult.size() == 1) {
                final SolidMesh.Mesh cutMesh = cutResult.get(0).mesh();
                check(zeroUv(cutMesh), "cut mesh came through Smlib backend");
                check(near(meshVolume(cutMesh), 6.0, 0.02),
                        "cut removes 1x1x2 volume (expected 6)");
            }

            final Solid.Shape.EdgeRef edge = new Solid.Shape.EdgeRef(
                    material.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid fillet = Solid.createFillet(body, materialSketch.id(), 3, 0.2,
                    List.of(edge));
            final List<Solid.Placed> filletResult = backend.placeAll(
                    List.of(material, cut, fillet),
                    List.of(materialSketch, cutSketch));
            check(filletResult.size() == 1, "extrusion + cut + fillet maps to one Placed");
            if (filletResult.size() == 1) {
                final SolidMesh.Mesh filletMesh = filletResult.get(0).mesh();
                check(zeroUv(filletMesh), "fillet mesh came through Smlib backend");
                final double volume = meshVolume(filletMesh);
                check(volume < 6.0 && volume > 5.9,
                        "fillet reduces cut volume (got " + volume + ")");
            }

            // Two materials in one body, with cuts whose index scope only applies
            // to materials above them in the tree.
            final UUID bodyTwo = UUID.randomUUID();
            final Sketch matA = rectangleSketch(bodyTwo, "mat-a", 0, 0, 2, 2);
            final Sketch matB = rectangleSketch(bodyTwo, "mat-b", 5, 0, 7, 2);
            final Sketch cutA = rectangleSketch(bodyTwo, "cut-a", 0.5, 0.5, 1.5, 1.5);
            final Sketch cutB = rectangleSketch(bodyTwo, "cut-b", 5.5, 0.5, 6.5, 1.5);
            final Solid solidA = Solid.create(bodyTwo, matA.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid cutSolidB = Solid.createCut(bodyTwo, cutB.id(), 2,
                    Extrude.Params.oneSided(5));
            final Solid solidB = Solid.create(bodyTwo, matB.id(), 3,
                    Extrude.Params.oneSided(2));
            final Solid cutSolidA = Solid.createCut(bodyTwo, cutA.id(), 4,
                    Extrude.Params.oneSided(5));
            final List<Solid.Placed> multi = backend.placeAll(
                    List.of(solidA, cutSolidB, solidB, cutSolidA),
                    List.of(matA, matB, cutA, cutB));
            check(multi.size() == 2, "multi-material body maps to two Placed entries");
            if (multi.size() == 2) {
                check(multi.get(0).solid().id().equals(solidA.id())
                                && multi.get(1).solid().id().equals(solidB.id()),
                        "multi-material Placed order follows input material order");
                check(zeroUv(multi.get(0).mesh()) && zeroUv(multi.get(1).mesh()),
                        "multi-material meshes came through Smlib backend");
                check(near(meshVolume(multi.get(0).mesh()), 6.0, 0.02),
                        "cut above material A applies to A");
                check(near(meshVolume(multi.get(1).mesh()), 8.0, 0.02),
                        "cut below material B does not apply to B");
            }
        } catch (final Throwable error) {
            failures++;
            System.out.println("FAIL unexpected: " + error);
            error.printStackTrace(System.out);
        }
        System.out.println("SMLIB_BACKEND_CHECK=" + (failures == 0 ? "OK" : "FAIL")
                + " checks=" + checks + " failures=" + failures);
        if (failures > 0) {
            System.exit(1);
        }
    }
}
