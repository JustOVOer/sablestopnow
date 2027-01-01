// End-to-end check for the S3 Java SmlibKernel -> Python sidecar bridge.
// Requires:
//   -Dsablestopnow.smlib.python=<python>
//   -Dsablestopnow.smlib.sidecar=<path to sidecar.py>
// Usage: java -cp "<build classes>;<gson>" SmlibKernelCheck

import com.ovo.sablestopnow.geometry.api.Arc2;
import com.ovo.sablestopnow.geometry.api.BakeResult;
import com.ovo.sablestopnow.geometry.api.BakeSpec;
import com.ovo.sablestopnow.geometry.api.Bezier2;
import com.ovo.sablestopnow.geometry.api.BodyHandle;
import com.ovo.sablestopnow.geometry.api.Circle2;
import com.ovo.sablestopnow.geometry.api.Curve2D;
import com.ovo.sablestopnow.geometry.api.EdgeSelector;
import com.ovo.sablestopnow.geometry.api.ExtrudeSpec;
import com.ovo.sablestopnow.geometry.api.Frame3;
import com.ovo.sablestopnow.geometry.api.GeometryError;
import com.ovo.sablestopnow.geometry.api.GeometryKernelException;
import com.ovo.sablestopnow.geometry.api.Line2;
import com.ovo.sablestopnow.geometry.api.MeasureInfo;
import com.ovo.sablestopnow.geometry.api.Profile2D;
import com.ovo.sablestopnow.geometry.api.Region2D;
import com.ovo.sablestopnow.geometry.api.RevolveSpec;
import com.ovo.sablestopnow.geometry.api.TessellatedMesh;
import com.ovo.sablestopnow.geometry.api.TopologyInfo;
import com.ovo.sablestopnow.geometry.api.TransformSpec;
import com.ovo.sablestopnow.geometry.api.Vec2;
import com.ovo.sablestopnow.geometry.api.Vec3;
import com.ovo.sablestopnow.geometry.api.BooleanOp;
import com.ovo.sablestopnow.geometry.smlib.SmlibKernel;

import java.util.ArrayList;
import java.util.List;

public final class SmlibKernelCheck {

    private static final double[] OFFSET = {20481031.0, 20481031.0, 20481033.0};
    private static int checks;
    private static int failures;

    private SmlibKernelCheck() {
    }

    private static void check(final boolean ok, final String message) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + message);
        }
    }

    private static boolean near(final double a, final double b, final double tol) {
        return Math.abs(a - b) <= tol;
    }

    private static Vec3 v3(final double x, final double y, final double z) {
        return new Vec3(x, y, z);
    }

    private static Line2 line(final double ax, final double ay, final double bx, final double by) {
        return new Line2(new Vec2(ax, ay), new Vec2(bx, by));
    }

    private static List<Curve2D> rectangleLines(
            final double x0, final double y0, final double x1, final double y1) {
        final List<Curve2D> out = new ArrayList<>();
        out.add(line(x0, y0, x1, y0));
        out.add(line(x1, y0, x1, y1));
        out.add(line(x1, y1, x0, y1));
        out.add(line(x0, y1, x0, y0));
        return out;
    }

    private static Profile2D rectangleProfile(final double x0, final double y0,
                                              final double x1, final double y1) {
        return new Profile2D(List.of(new Region2D(
                rectangleLines(x0, y0, x1, y1), List.of())));
    }

    private static Profile2D plateWithHole(final double w, final double h, final double radius) {
        return new Profile2D(List.of(new Region2D(
                rectangleLines(-w / 2, -h / 2, w / 2, h / 2),
                List.of(List.of(new Circle2(new Vec2(0, 0), radius))))));
    }

    private static Profile2D circleProfile(final double cx, final double cy, final double radius) {
        return new Profile2D(List.of(new Region2D(
                List.of(new Circle2(new Vec2(cx, cy), radius)), List.of())));
    }

    private static Profile2D halfDiskProfile() {
        return new Profile2D(List.of(new Region2D(List.of(
                line(-1, 0, 1, 0),
                new Arc2(new Vec2(0, 0), 1.0, 0.0, Math.PI)), List.of())));
    }

    private static Profile2D bezierProfile() {
        return new Profile2D(List.of(new Region2D(List.of(
                line(2, -1, -2, -1),
                new Bezier2(new Vec2(-2, -1), new Vec2(-2, 2),
                        new Vec2(2, 2), new Vec2(2, -1))), List.of())));
    }

    private static Frame3 frame(final double ox, final double oy, final double oz) {
        return new Frame3(v3(ox, oy, oz), v3(1, 0, 0), v3(0, 1, 0), v3(0, 0, 1));
    }

    public static void main(final String[] args) {
        try (SmlibKernel kernel = SmlibKernel.open()) {
            check("smlib".equals(kernel.info().id()), "SmlibKernel reports smlib backend");

            final Frame3 offsetFrame = frame(OFFSET[0], OFFSET[1], OFFSET[2]);
            final BodyHandle plate = kernel.extrude(plateWithHole(10, 8, 2), offsetFrame,
                    new ExtrudeSpec(0, 4));
            final MeasureInfo plateMeasure = kernel.measure(plate);
            check(near(plateMeasure.volume(), 10 * 8 * 4 - Math.PI * 4 * 4, 1e-5),
                    "Java extrude/mapping: plate-with-hole volume");
            check(plateMeasure.solidCount() == 1, "Java measure: solid count");
            check(near(plateMeasure.bbox().min().x(), OFFSET[0] - 5, 1e-6),
                    "Java measure: shifted bbox min");
            check(near(plateMeasure.bbox().max().z(), OFFSET[2] + 4, 1e-6),
                    "Java measure: shifted bbox max");

            final double oneHole = 10 * 8 * 4 - Math.PI * 4 * 4;
            final BodyHandle block = kernel.extrude(rectangleProfile(-5, -4, 5, 4), offsetFrame,
                    new ExtrudeSpec(0, 4));
            final BodyHandle cutter = kernel.extrude(circleProfile(0, 0, 2), offsetFrame,
                    new ExtrudeSpec(-1, 5));
            final BodyHandle cut = kernel.booleanOp(BooleanOp.DIFFERENCE, block, List.of(cutter));
            final MeasureInfo cutMeasure = kernel.measure(cut);
            check(near(cutMeasure.volume(), oneHole, 1e-5),
                    "Java boolean/measure: one-hole plate volume");

            // Box for fillet/transform/bake.
            final BodyHandle box = kernel.extrude(rectangleProfile(0, 0, 2, 2),
                    frame(0, 0, 0), new ExtrudeSpec(0, 2));
            final EdgeSelector topEdge = new EdgeSelector(
                    v3(2, 0, 2), v3(2, 2, 2), List.of(),
                    v3(1, 0, 0), v3(0, 0, 1), EdgeSelector.Role.ONE_EDGE);
            final BodyHandle rounded = kernel.fillet(box, List.of(topEdge), 0.2);
            final MeasureInfo before = kernel.measure(box);
            final MeasureInfo after = kernel.measure(rounded);
            check(after.volume() < before.volume() && after.volume() > 0.0,
                    "Java fillet: volume reduced");

            final BodyHandle moved = kernel.transform(box,
                    new TransformSpec.Translate(v3(10, 0, 0)));
            final MeasureInfo movedMeasure = kernel.measure(moved);
            check(near(movedMeasure.bbox().min().x(), 10.0, 1e-6)
                    && near(movedMeasure.bbox().max().x(), 12.0, 1e-6),
                    "Java transform: translate bbox");

            final BakeResult bake = kernel.bake(plate, BakeSpec.render());
            check(bake.ok(), "Java bake succeeds");
            if (bake.ok()) {
                final TopologyInfo topology = bake.topology();
                final TessellatedMesh mesh = bake.mesh();
                check(topology != null && topology.faces().size() == 7
                        && topology.edges().size() == 14, "Java bake: topology counts");
                check(topology != null && topology.faces().stream()
                        .anyMatch(f -> f.kind() == TopologyInfo.FaceKind.CYLINDER),
                        "Java bake: cylinder face mapped");
                check(topology != null && topology.edges().stream()
                        .anyMatch(e -> !e.adjacentFaces().isEmpty()),
                        "Java bake: edge adjacency mapped");
                check(mesh != null && mesh.indices().length > 300
                        && mesh.triangleFaceIds() != null
                        && mesh.triangleFaceIds().length == mesh.indices().length / 3,
                        "Java bake: mesh face ids");
                check(mesh != null && mesh.normals() != null
                        && mesh.normals().length == mesh.indices().length * 3,
                        "Java bake: per-corner normals");
                check(bake.measures() != null && near(bake.measures().volume(),
                        oneHole, 1e-5), "Java bake: exact measures");
            }

            final BodyHandle disk = kernel.extrude(halfDiskProfile(), frame(0, 0, 0),
                    new ExtrudeSpec(0, 2));
            check(near(kernel.measure(disk).volume(), Math.PI, 1e-5),
                    "Java exact arc profile volume");
            final BodyHandle bez = kernel.extrude(bezierProfile(), frame(0, 0, 0),
                    new ExtrudeSpec(0, 4));
            check(near(kernel.measure(bez).volume(), 28.8, 1e-5),
                    "Java exact bezier profile volume");

            // Revolve: plane (u,v) = (X,Z), n = -Y; axis = plane v axis.
            final Frame3 xz = new Frame3(v3(0, 0, 0), v3(1, 0, 0), v3(0, 0, 1),
                    v3(0, -1, 0));
            final BodyHandle revolved = kernel.revolve(
                    rectangleProfile(2, 0, 4, 5), xz,
                    new RevolveSpec(new Vec2(0, 0), new Vec2(0, 1), 2 * Math.PI));
            check(near(kernel.measure(revolved).volume(), 60 * Math.PI, 1e-4),
                    "Java revolve volume");

            try {
                kernel.measure(new BodyHandle(999999L, "smlib"));
                check(false, "unknown handle should fail");
            } catch (final GeometryKernelException error) {
                check(error.error().code() == GeometryError.Code.UNKNOWN_HANDLE,
                        "Java sidecar error maps to UNKNOWN_HANDLE");
            }

            kernel.release(plate);
            try {
                kernel.measure(plate);
                check(false, "released handle should fail");
            } catch (final GeometryKernelException error) {
                check(error.error().code() == GeometryError.Code.UNKNOWN_HANDLE,
                        "Java release invalidates handle");
            }
        } catch (final Throwable error) {
            failures++;
            System.out.println("FAIL unexpected: " + error);
            error.printStackTrace(System.out);
        }
        System.out.println("SMLIB_KERNEL_CHECK=" + (failures == 0 ? "OK" : "FAIL")
                + " checks=" + checks + " failures=" + failures);
        if (failures > 0) {
            System.exit(1);
        }
    }
}
