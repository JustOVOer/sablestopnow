// Offline contract check for the S2 exact Profile2D path.
// Usage: java -cp "<out>;<joml>;<jna>" GeometryContractCheck

import com.ovo.sablestopnow.geometry.api.Arc2;
import com.ovo.sablestopnow.geometry.api.BakeResult;
import com.ovo.sablestopnow.geometry.api.Bezier2;
import com.ovo.sablestopnow.geometry.api.BodyHandle;
import com.ovo.sablestopnow.geometry.api.Circle2;
import com.ovo.sablestopnow.geometry.api.Curve2D;
import com.ovo.sablestopnow.geometry.api.EdgeSelector;
import com.ovo.sablestopnow.geometry.api.ExtrudeSpec;
import com.ovo.sablestopnow.geometry.api.GeometryError;
import com.ovo.sablestopnow.geometry.api.Line2;
import com.ovo.sablestopnow.geometry.api.MeasureInfo;
import com.ovo.sablestopnow.geometry.api.Profile2D;
import com.ovo.sablestopnow.geometry.api.Region2D;
import com.ovo.sablestopnow.geometry.api.TessellatedMesh;
import com.ovo.sablestopnow.geometry.api.TessellationSpec;
import com.ovo.sablestopnow.geometry.api.TopologyInfo;
import com.ovo.sablestopnow.geometry.api.TransformSpec;
import com.ovo.sablestopnow.geometry.api.Vec2;
import com.ovo.sablestopnow.geometry.api.Vec3;
import com.ovo.sablestopnow.geometry.eval.FeatureEvaluator;
import com.ovo.sablestopnow.geometry.eval.GeometryOutputAdapter;
import com.ovo.sablestopnow.sketch.Extrude;
import com.ovo.sablestopnow.sketch.Features;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchPlane;
import com.ovo.sablestopnow.sketch.SketchProfiles;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.joml.Vector3d;

import java.util.List;
import java.util.UUID;

public final class GeometryContractCheck {

    private static int checks;
    private static int failures;

    private GeometryContractCheck() {
    }

    private static void check(final boolean ok, final String message) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + message);
        }
    }

    private static boolean near(final double a, final double b) {
        return Math.abs(a - b) <= 1.0e-9;
    }

    private static boolean near(final Vec2 a, final double x, final double y) {
        return near(a.x(), x) && near(a.y(), y);
    }

    private static Sketch sketch() {
        return new Sketch(UUID.randomUUID(), UUID.randomUUID(), "contract",
                SketchPlane.base(SketchPlane.Base.FRONT, new Vector3d(0, 0, 0)));
    }

    /** Circle + nested circle must become one region with an exact outer and hole. */
    private static void circleWithHole() {
        final Sketch s = sketch();
        s.addCircle(0.0, 0.0, 4.0);
        s.addCircle(0.0, 0.0, 1.0);
        final Profile2D p = SketchProfiles.findExactProfile(s);
        check(p.regions().size() == 1, "circle+hole: one region");
        if (p.regions().size() != 1) {
            return;
        }
        final Region2D region = p.regions().get(0);
        check(region.outer().size() == 1, "circle+hole: outer has one curve");
        check(region.outer().get(0) instanceof Circle2, "circle+hole: outer is Circle2");
        if (region.outer().get(0) instanceof final Circle2 outer) {
            check(near(outer.center(), 0.0, 0.0) && near(outer.radius(), 4.0),
                    "circle+hole: outer center/radius");
        }
        check(region.holes().size() == 1 && region.holes().get(0).size() == 1,
                "circle+hole: one inner hole curve");
        if (region.holes().size() == 1
                && region.holes().get(0).get(0) instanceof final Circle2 hole) {
            check(near(hole.center(), 0.0, 0.0) && near(hole.radius(), 1.0),
                    "circle+hole: hole center/radius");
        }
        // Legacy sampled path still returns both loops.
        check(SketchProfiles.findLoops(s).size() == 2, "circle+hole: legacy loops unchanged");
    }

    /** A closed line + Bezier + arc + line chain must keep all four exact curve types. */
    private static void mixedCurveLoop() {
        final Sketch s = sketch();
        s.addLine(0.0, 0.0, 3.0, 0.0);
        s.addBezier(3.0, 0.0, 4.0, 0.0, 4.0, 2.0, 3.0, 2.0, false);
        s.addArcPoints(1.5, 2.0, 3.0, 2.0, 0.0, 2.0);
        s.addLine(0.0, 2.0, 0.0, 0.0);
        final Profile2D p = SketchProfiles.findExactProfile(s);
        check(p.regions().size() == 1, "mixed loop: one region");
        if (p.regions().size() != 1) {
            return;
        }
        final List<Curve2D> outer = p.regions().get(0).outer();
        check(outer.size() == 4, "mixed loop: four exact curves");
        check(!p.regions().get(0).hasHoles(), "mixed loop: no holes");
        if (outer.size() != 4) {
            return;
        }
        check(outer.get(0) instanceof Line2, "mixed loop[0] is Line2");
        check(outer.get(1) instanceof Bezier2, "mixed loop[1] is Bezier2");
        check(outer.get(2) instanceof Arc2, "mixed loop[2] is Arc2");
        check(outer.get(3) instanceof Line2, "mixed loop[3] is Line2");
        if (outer.get(0) instanceof final Line2 line) {
            check(near(line.a(), 0, 0) && near(line.b(), 3, 0), "mixed loop: line endpoints");
        }
        if (outer.get(1) instanceof final Bezier2 bezier) {
            check(near(bezier.p0(), 3, 0) && near(bezier.c1(), 4, 0)
                    && near(bezier.c2(), 4, 2) && near(bezier.p3(), 3, 2),
                    "mixed loop: Bezier control points preserved");
        }
        if (outer.get(2) instanceof final Arc2 arc) {
            check(near(arc.center(), 1.5, 2.0), "mixed loop: arc center");
            check(near(arc.radius(), 1.5), "mixed loop: arc radius");
            check(near(arc.startAngleRad(), 0.0), "mixed loop: arc start angle");
            check(near(arc.sweepAngleRad(), Math.PI), "mixed loop: arc sweep");
        }
        check(SketchProfiles.findLoops(s).size() == 1, "mixed loop: legacy sampled path still works");
    }

    /** Reverse-traversed lines must produce reversed Line2 directions. */
    private static void reversedLineLoop() {
        final Sketch s = sketch();
        s.addLine(0.0, 0.0, 2.0, 0.0); // A -> B
        s.addLine(0.0, 2.0, 2.0, 0.0); // C -> B (will be walked B -> C)
        s.addLine(0.0, 2.0, 0.0, 0.0); // C -> A
        final Profile2D p = SketchProfiles.findExactProfile(s);
        check(p.regions().size() == 1, "reversed loop: one region");
        if (p.regions().size() != 1) {
            return;
        }
        final List<Curve2D> outer = p.regions().get(0).outer();
        check(outer.size() == 3, "reversed loop: three lines");
        if (outer.size() == 3
                && outer.get(0) instanceof final Line2 l0
                && outer.get(1) instanceof final Line2 l1
                && outer.get(2) instanceof final Line2 l2) {
            check(near(l0.a(), 0, 0) && near(l0.b(), 2, 0), "reversed loop: A->B");
            check(near(l1.a(), 2, 0) && near(l1.b(), 0, 2), "reversed loop: B->C reversed");
            check(near(l2.a(), 0, 2) && near(l2.b(), 0, 0), "reversed loop: C->A");
        } else {
            check(false, "reversed loop: all curves Line2");
        }
        // Legacy sampled loop stays unchanged (same vertices, chain order [B, C, A]).
        final List<SketchProfiles.Profile> legacy = SketchProfiles.findLoops(s);
        check(legacy.size() == 1 && legacy.get(0).points().size() == 3,
                "reversed loop: legacy profile unchanged");
        if (legacy.size() == 1 && legacy.get(0).points().size() == 3) {
            final List<double[]> pts = legacy.get(0).points();
            check(near(pts.get(0)[0], 2.0) && near(pts.get(0)[1], 0.0)
                    && near(pts.get(1)[0], 0.0) && near(pts.get(1)[1], 2.0)
                    && near(pts.get(2)[0], 0.0) && near(pts.get(2)[1], 0.0),
                    "reversed loop: legacy sample points match old order");
        }
    }

    /** Open chains produce no exact region, same as the legacy finder. */
    private static void openChainDropped() {
        final Sketch s = sketch();
        s.addLine(0.0, 0.0, 1.0, 0.0);
        s.addLine(1.0, 0.0, 1.0, 1.0);
        check(SketchProfiles.findExactProfile(s).isEmpty(), "open chain: exact profile empty");
        check(SketchProfiles.findLoops(s).isEmpty(), "open chain: legacy loops empty");
        check(Profile2D.empty().isEmpty(), "Profile2D.empty is empty");
    }

    /** Construction geometry must not enter exact profiles, same as legacy. */
    private static void constructionIgnored() {
        final Sketch s = sketch();
        final Sketch.Entity line = s.addLine(-5.0, 0.0, 5.0, 0.0);
        s.setConstruction(line, true);
        s.addCircle(0.0, 0.0, 1.0);
        final Profile2D p = SketchProfiles.findExactProfile(s);
        check(p.regions().size() == 1, "construction ignored: one region");
        if (p.regions().size() == 1) {
            final List<Curve2D> outer = p.regions().get(0).outer();
            check(outer.size() == 1 && outer.get(0) instanceof Circle2,
                    "construction ignored: only the circle remains");
        }
    }

    /** Kernel DTOs: validation, opaque handles, structured empty-result errors, immutable copies. */
    private static void kernelContract() {
        final ExtrudeSpec depth = new ExtrudeSpec(-1.0, 3.0);
        check(near(depth.depthMin(), -1.0) && near(depth.depthMax(), 3.0),
                "extrude spec keeps normalized depth range");
        boolean rejected = false;
        try {
            new ExtrudeSpec(2.0, 2.0);
        } catch (final IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "extrude spec rejects empty depth range");

        rejected = false;
        try {
            new TessellationSpec(0.0, 15.0, null, true, true);
        } catch (final IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "tessellation spec rejects zero absolute tolerance");
        final TessellationSpec render = TessellationSpec.render();
        check(render.chordTolerance() == 0.002 && render.angleDeg() == 15.0
                && render.includeFaceIds(), "render tessellation preset");

        rejected = false;
        try {
            new TransformSpec.Scale(new Vec3(0, 0, 0), 0.0);
        } catch (final IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "scale transform rejects zero factor");

        final BodyHandle handle = new BodyHandle(7L, "legacy");
        check(handle.id() == 7L && handle.backendId().equals("legacy"),
                "body handle carries opaque id + backend id");

        final List<Vec3> line = new java.util.ArrayList<>();
        line.add(new Vec3(0, 0, 0));
        final EdgeSelector selector = new EdgeSelector(new Vec3(0, 0, 0), new Vec3(1, 0, 0),
                line, new Vec3(0, 1, 0), new Vec3(0, 0, 1), EdgeSelector.Role.ONE_EDGE);
        line.add(new Vec3(9, 9, 9));
        check(selector.polyline().size() == 1, "edge selector defensively copies polyline");
        check(selector.role() == EdgeSelector.Role.ONE_EDGE, "edge selector keeps role");

        final GeometryError empty = new GeometryError(GeometryError.Code.EMPTY_RESULT,
                "boolean", "result has no solids", "cutting everything is empty", false,
                java.util.Map.of("solidCount", "0"));
        final BakeResult failed = BakeResult.failed(empty);
        check(!failed.ok() && failed.error() != null
                && failed.error().code() == GeometryError.Code.EMPTY_RESULT
                && failed.topology() == null && failed.mesh() == null && failed.measures() == null,
                "empty boolean result is a structured BakeResult failure");
        check(failed.error().details().get("solidCount").equals("0"),
                "error details preserved");

        final TopologyInfo topology = new TopologyInfo(
                List.of(new TopologyInfo.FaceInfo(1, TopologyInfo.FaceKind.PLANE, 4.0,
                        new Vec3(0.5, 0.5, 0), true,
                        new TopologyInfo.PlaneRef(new Vec3(0, 0, 0), new Vec3(0, 0, 1)),
                        null, null, null, null, List.of(1, 2, 3), List.of())),
                List.of(), List.of(new TopologyInfo.VertexInfo(1, new Vec3(0, 0, 0))));
        check(topology.faces().size() == 1
                && topology.faces().get(0).outerLoop().size() == 3
                && topology.faces().get(0).kind() == TopologyInfo.FaceKind.PLANE,
                "topology face fields");
        final BakeResult ok = BakeResult.success(topology, null, null);
        check(ok.ok() && ok.topology() == topology, "successful bake result");

        final MeasureInfo measure = new MeasureInfo(12.5, 25.0,
                new MeasureInfo.BBox(new Vec3(0, 0, 0), new Vec3(1, 2, 3)),
                new Vec3(0.5, 1, 1.5), null, 1);
        check(measure.volume() == 12.5 && measure.bbox().max().z() == 3.0
                && measure.solidCount() == 1, "measure fields");
    }

    /** Kernel mesh/topology DTOs must map to the existing render mesh and Features graph. */
    private static void outputAdapterContract() {
        final TessellatedMesh mesh = new TessellatedMesh(
                new double[] {0, 0, 0, 1, 0, 0, 0, 1, 0},
                new int[] {0, 1, 2},
                new double[] {0, 0, 1, 0, 0, 1, 0, 0, 1},
                new int[] {5},
                List.of(new TessellatedMesh.FaceRange(5, 0, 1)));
        final SolidMesh.Mesh solid = GeometryOutputAdapter.toMesh(mesh);
        check(solid.vertices().size() == 3 && solid.indices().length == 3,
                "adapter expands one triangle to three indexed vertices");
        check(solid.vertices().get(0).normal().z() == 1.0,
                "adapter preserves per-corner normals");

        final TopologyInfo topology = new TopologyInfo(
                List.of(new TopologyInfo.FaceInfo(5, TopologyInfo.FaceKind.PLANE, 0.5,
                        new Vec3(1.0 / 3.0, 1.0 / 3.0, 0), true,
                        new TopologyInfo.PlaneRef(new Vec3(0, 0, 0), new Vec3(0, 0, 1)),
                        null, null, null, null, List.of(1), List.of())),
                List.of(new TopologyInfo.EdgeInfo(1, TopologyInfo.EdgeKind.LINE,
                        new Vec3(0, 0, 0), new Vec3(1, 0, 0), 1.0, false, null,
                        TopologyInfo.Convexity.CONVEX, List.of(5), List.of())),
                List.of(new TopologyInfo.VertexInfo(1, new Vec3(0, 0, 0))));
        final java.util.UUID id = java.util.UUID.randomUUID();
        final Features.Graph graph = GeometryOutputAdapter.toGraph(id, topology, mesh);
        check(graph.faces().size() == 1 && graph.faces().get(0).id() == 5
                && graph.faces().get(0).kind() == Features.Kind.PLANAR,
                "adapter graph face id/kind");
        check(graph.faces().get(0).triangles().size() == 1
                && graph.faces().get(0).normal().z() == 1.0,
                "adapter graph keeps per-face triangles and plane normal");
        check(graph.faces().get(0).segments().size() == 1
                && graph.edges().size() == 1 && graph.vertices().size() == 1,
                "adapter graph boundary edges/vertices");
        check(GeometryOutputAdapter.toGraph(id, null, null).faces().isEmpty(),
                "adapter returns empty graph without topology");
        check(GeometryOutputAdapter.toMesh(null).isEmpty(),
                "adapter returns empty mesh for null");
    }

    /** FeatureEvaluator.evaluateSelected: selected material feature only, no unselected CSG. */
    private static void featureEvaluatorContract() {
        final Sketch s = sketch();
        s.addLine(0.0, 0.0, 2.0, 0.0);
        s.addLine(2.0, 0.0, 2.0, 1.0);
        s.addLine(2.0, 1.0, 0.0, 1.0);
        s.addLine(0.0, 1.0, 0.0, 0.0);
        final Solid solid = Solid.create(s.body(), s.id(), 1, Extrude.Params.oneSided(1.0));
        final List<Solid.SelectedEval> evals = FeatureEvaluator.evaluateSelected(
                List.of(solid), List.of(s), List.of(solid.id()));
        check(evals.size() == 1 && evals.get(0).source().id().equals(solid.id()),
                "evaluateSelected returns the selected material solid");
        check(!evals.get(0).boxes().isEmpty() && evals.get(0).bounds() != null,
                "evaluateSelected keeps boxes and computed bounds");
        // The cache is keyed by selected feature/sketch hashes: same query returns the same list.
        final List<Solid.SelectedEval> again = FeatureEvaluator.evaluateSelected(
                List.of(solid), List.of(s), List.of(solid.id()));
        check(again == evals, "evaluateSelected cache hit for identical selection");
        check(FeatureEvaluator.evaluateSelected(List.of(solid), List.of(s),
                List.of(UUID.randomUUID())).isEmpty(),
                "evaluateSelected returns empty when no selected id matches");
    }

    public static void main(final String[] args) {
        circleWithHole();
        mixedCurveLoop();
        reversedLineLoop();
        openChainDropped();
        constructionIgnored();
        kernelContract();
        outputAdapterContract();
        featureEvaluatorContract();
        System.out.println("GEOMETRY_CONTRACT_CHECK=" + (failures == 0 ? "OK" : "FAIL")
                + " checks=" + checks + " failures=" + failures);
        if (failures > 0) {
            System.exit(1);
        }
    }
}
