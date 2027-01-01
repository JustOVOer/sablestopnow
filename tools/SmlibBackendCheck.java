// End-to-end check for SmlibGeometryBackend: Solid/Sketch feature subset -> SmlibKernel -> Placed.
// Requires the development or embedded SMLib runtime configuration used by SmlibKernel.open().
// Usage: java -cp "<build classes>;<gson>;<joml>;<minecraft>" SmlibBackendCheck

import com.ovo.sablestopnow.anim.ModelGroups;
import com.ovo.sablestopnow.geometry.api.TessellatedMesh;
import com.ovo.sablestopnow.geometry.api.TopologyInfo;
import com.ovo.sablestopnow.geometry.api.Vec3;
import com.ovo.sablestopnow.geometry.eval.GeometryTopologyCache;
import com.ovo.sablestopnow.geometry.eval.GeometryUvPolicy;
import com.ovo.sablestopnow.geometry.smlib.SmlibGeometryBackend;
import com.ovo.sablestopnow.sketch.Extrude;
import com.ovo.sablestopnow.sketch.Features;
import com.ovo.sablestopnow.sketch.Revolve;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchPlane;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.joml.Vector3d;

import java.lang.reflect.Field;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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

    private static boolean fromSmlibBackend(final SolidMesh.Mesh mesh) {
        // SmlibGeometryBackend registers every baked mesh in the topology cache;
        // legacy meshes never appear there.
        return mesh != null && GeometryTopologyCache.get(mesh) != null;
    }

    private static boolean anyNonZeroUv(final SolidMesh.Mesh mesh) {
        for (final SolidMesh.Vertex vertex : mesh.vertices()) {
            if (Math.abs(vertex.u()) > 1.0e-12 || Math.abs(vertex.v()) > 1.0e-12) {
                return true;
            }
        }
        return false;
    }

    private static double uvSpan(final SolidMesh.Mesh mesh, final boolean u) {
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (final SolidMesh.Vertex vertex : mesh.vertices()) {
            final double value = u ? vertex.u() : vertex.v();
            min = Math.min(min, value);
            max = Math.max(max, value);
        }
        return max - min;
    }

    private static Object kernelOf(final SmlibGeometryBackend backend) {
        try {
            final Field field = SmlibGeometryBackend.class.getDeclaredField("kernel");
            field.setAccessible(true);
            return field.get(backend);
        } catch (final ReflectiveOperationException error) {
            throw new RuntimeException(error);
        }
    }

    private static void killSidecar(final SmlibGeometryBackend backend) {
        try {
            final Object kernel = kernelOf(backend);
            final Field clientField = kernel.getClass().getDeclaredField("client");
            clientField.setAccessible(true);
            final Object client = clientField.get(kernel);
            final Field processField = client.getClass().getDeclaredField("process");
            processField.setAccessible(true);
            final Process process = (Process) processField.get(client);
            process.destroyForcibly();
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (final ReflectiveOperationException | InterruptedException error) {
            throw new RuntimeException(error);
        }
    }

    private static boolean allFinite(final double[] values) {
        if (values == null) {
            return false;
        }
        for (final double value : values) {
            if (!Double.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    private static double uvSpanOf(final double[] uv, final int offset) {
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (int k = 0; k < 3; k++) {
            final double value = uv[k * 2 + offset];
            min = Math.min(min, value);
            max = Math.max(max, value);
        }
        return max - min;
    }

    private static double[] syntheticSurfaceUvs(final TopologyInfo.FaceKind kind,
                                                final double[] positions,
                                                final TopologyInfo.AxisRef axis,
                                                final Double radius,
                                                final Double majorRadius) {
        final TessellatedMesh mesh = new TessellatedMesh(positions, new int[] {0, 1, 2}, null,
                new int[] {0}, null);
        final TopologyInfo.FaceInfo face = new TopologyInfo.FaceInfo(0, kind, 1.0,
                new Vec3(0, 0, 0), false, null, axis, radius, majorRadius, null,
                List.of(), List.of());
        final TopologyInfo topology = new TopologyInfo(List.of(face), List.of(), List.of());
        return GeometryUvPolicy.cornerUvs(mesh, topology, null, null);
    }

    private static Sketch circleSketch(final UUID body, final String name,
                                       final double cx, final double cy, final double radius) {
        final SketchPlane plane = SketchPlane.base(SketchPlane.Base.FRONT, new Vector3d(0, 0, 0));
        final Sketch sketch = new Sketch(UUID.randomUUID(), body, name, plane);
        sketch.addCircle(cx, cy, radius);
        return sketch;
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
            check(fromSmlibBackend(baseMesh), "mesh came through Smlib adapter/topology cache");
            check(anyNonZeroUv(baseMesh), "Smlib UV policy produces non-zero UVs for box sides");
            check(uvSpan(baseMesh, true) > 1.5, "box side UV span covers the face width");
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
            final int exactSegments = exactGraph == null ? 0 : exactGraph.faces().stream()
                    .mapToInt(face -> face.segments().size()).sum();
            check(exactSegments >= 24,
                    "exact topology graph maps planar boundary segments (got "
                            + exactSegments + ")");
            check(exactGraph != null && exactGraph.faces().stream()
                            .allMatch(face -> face.planar()),
                    "box exact topology faces are planar");
            final ModelGroups.Body groups = ModelGroups.build(List.of(basePlaced));
            check(groups.componentCount() == 1,
                    "ModelGroups finds one connected component for the SMLib box");
            check(groups.componentOfFace(basePlaced, 0) >= 0,
                    "ModelGroups maps an SMLib mesh face to a component");
            check(groups.componentOfPoint(basePlaced, new Vector3d(1, 1, 1)) >= 0,
                    "ModelGroups point lookup finds an SMLib component");

            final Sketch cutSketch = rectangleSketch(body, "cut", 0.5, 0.5, 1.5, 1.5);
            final Solid cut = Solid.createCut(body, cutSketch.id(), 2,
                    Extrude.Params.oneSided(5));
            final List<Solid.Placed> cutResult = backend.placeAll(
                    List.of(material, cut), List.of(materialSketch, cutSketch));
            check(cutResult.size() == 1, "extrusion + cut maps to one Placed");
            if (cutResult.size() == 1) {
                final SolidMesh.Mesh cutMesh = cutResult.get(0).mesh();
                check(fromSmlibBackend(cutMesh), "cut mesh came through Smlib backend");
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
                check(fromSmlibBackend(filletMesh), "fillet mesh came through Smlib backend");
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
                check(fromSmlibBackend(multi.get(0).mesh()) && fromSmlibBackend(multi.get(1).mesh()),
                        "multi-material meshes came through Smlib backend");
                check(near(meshVolume(multi.get(0).mesh()), 6.0, 0.02),
                        "cut above material A applies to A");
                check(near(meshVolume(multi.get(1).mesh()), 8.0, 0.02),
                        "cut below material B does not apply to B");
            }

            // Mirror of a material source: one copy at x=8..10.
            final UUID bodyMirror = UUID.randomUUID();
            final Sketch mirrorSketch = rectangleSketch(bodyMirror, "mirror-src", 0, 0, 2, 2);
            final Solid mirrorSource = Solid.create(bodyMirror, mirrorSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid mirror = Solid.createMirror(bodyMirror, mirrorSketch.id(), 2,
                    5, 0, 0, 1, 0, 0, List.of(mirrorSource.id()));
            final List<Solid.Placed> mirrored = backend.placeAll(
                    List.of(mirrorSource, mirror), List.of(mirrorSketch));
            check(mirrored.size() == 2, "mirror of material maps to two Placed entries");
            if (mirrored.size() == 2) {
                check(mirrored.get(0).solid().id().equals(mirrorSource.id())
                                && mirrored.get(1).solid().id().equals(mirror.id()),
                        "mirror output uses source view and mirror id");
                check(fromSmlibBackend(mirrored.get(1).mesh()), "mirror mesh came through Smlib backend");
                check(near(meshVolume(mirrored.get(1).mesh()), 8.0, 1e-6),
                        "mirror copy keeps volume 8");
                final double[] mb = meshBounds(mirrored.get(1).mesh());
                check(near(mb[0], 8.0, 1e-6) && near(mb[3], 10.0, 1e-6),
                        "mirror copy sits at x=8..10");
            }

            // Pattern with one direction: original + copies at x=3..5 and x=6..8.
            final UUID bodyPattern = UUID.randomUUID();
            final Sketch patternSketch = rectangleSketch(bodyPattern, "pattern-src", 0, 0, 2, 2);
            final Solid patternSource = Solid.create(bodyPattern, patternSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid pattern = Solid.createPattern(bodyPattern, patternSketch.id(), 2,
                    List.of(new Solid.Shape.Dir(1, 0, 0, 3, 3)),
                    List.of(patternSource.id()));
            final List<Solid.Placed> patterned = backend.placeAll(
                    List.of(patternSource, pattern), List.of(patternSketch));
            check(patterned.size() == 3, "pattern of material maps to three Placed entries");
            if (patterned.size() == 3) {
                check(patterned.get(0).solid().id().equals(patternSource.id())
                                && patterned.get(1).solid().id().equals(pattern.id())
                                && patterned.get(2).solid().id().equals(pattern.id()),
                        "pattern copies use the pattern view id");
                check(fromSmlibBackend(patterned.get(1).mesh()) && fromSmlibBackend(patterned.get(2).mesh()),
                        "pattern meshes came through Smlib backend");
                final double[] pb1 = meshBounds(patterned.get(1).mesh());
                final double[] pb2 = meshBounds(patterned.get(2).mesh());
                check(near(pb1[0], 3.0, 1e-6) && near(pb1[3], 5.0, 1e-6)
                                && near(pb2[0], 6.0, 1e-6) && near(pb2[3], 8.0, 1e-6),
                        "pattern copies sit at x=3..5 and x=6..8");
                check(near(meshVolume(patterned.get(1).mesh()), 8.0, 1e-6)
                                && near(meshVolume(patterned.get(2).mesh()), 8.0, 1e-6),
                        "pattern copies keep volume 8");
            }

            // Clone of one material: scale 2 about bbox center, rotate Z 90, translate x+10.
            final UUID bodyClone = UUID.randomUUID();
            final Sketch cloneSketch = rectangleSketch(bodyClone, "clone-src", 0, 0, 4, 2);
            final Solid cloneSource = Solid.create(bodyClone, cloneSketch.id(), 1,
                    Extrude.Params.oneSided(1));
            final Solid clone = Solid.createClone(bodyClone, cloneSketch.id(), 2,
                    10, 0, 0, 0, 0, 90, 2, List.of(cloneSource.id()));
            final List<Solid.Placed> cloned = backend.placeAll(
                    List.of(cloneSource, clone), List.of(cloneSketch));
            check(cloned.size() == 2, "clone of material maps to two Placed entries");
            if (cloned.size() == 2) {
                check(cloned.get(1).solid().id().equals(clone.id()),
                        "clone uses the clone feature view id");
                check(fromSmlibBackend(cloned.get(1).mesh()), "clone mesh came through Smlib backend");
                check(near(meshVolume(cloned.get(1).mesh()), 64.0, 1e-4),
                        "clone volume reflects scale 2 (expected 64)");
                final double[] cb = meshBounds(cloned.get(1).mesh());
                check(near(cb[0], 10.0, 1e-6) && near(cb[3], 14.0, 1e-6)
                                && near(cb[1], -3.0, 1e-6) && near(cb[4], 5.0, 1e-6)
                                && near(cb[2], -0.5, 1e-6) && near(cb[5], 1.5, 1e-6),
                        "clone rotates/scales/translates around the raw bbox center");
            }

            // Clone with selected cut + fillet sources: the selected subset is evaluated
            // first, then copied with the same clone transform.
            final UUID bodyCloneCsg = UUID.randomUUID();
            final Sketch ccsSketch = rectangleSketch(bodyCloneCsg, "clone-csg-mat", 0, 0, 2, 2);
            final Sketch ccsCutSketch = rectangleSketch(bodyCloneCsg, "clone-csg-cut",
                    0.5, 0.5, 1.5, 1.5);
            final Solid ccsMaterial = Solid.create(bodyCloneCsg, ccsSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid ccsCut = Solid.createCut(bodyCloneCsg, ccsCutSketch.id(), 2,
                    Extrude.Params.oneSided(5));
            final Solid.Shape.EdgeRef ccsEdge = new Solid.Shape.EdgeRef(
                    ccsMaterial.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid ccsFillet = Solid.createFillet(bodyCloneCsg, ccsSketch.id(), 3, 0.2,
                    List.of(ccsEdge));
            final Solid ccsClone = Solid.createClone(bodyCloneCsg, ccsSketch.id(), 4,
                    5, 0, 0, 0, 0, 0, 1,
                    List.of(ccsMaterial.id(), ccsCut.id(), ccsFillet.id()));
            final List<Solid.Placed> ccsResult = backend.placeAll(
                    List.of(ccsMaterial, ccsCut, ccsFillet, ccsClone),
                    List.of(ccsSketch, ccsCutSketch));
            check(ccsResult.size() == 2, "clone of material+cut+fillet maps to two Placed");
            if (ccsResult.size() == 2) {
                check(ccsResult.get(1).solid().id().equals(ccsClone.id()),
                        "CSG clone uses the clone feature view id");
                check(fromSmlibBackend(ccsResult.get(1).mesh()),
                        "CSG clone mesh came through Smlib backend");
                final double ccsVol = meshVolume(ccsResult.get(1).mesh());
                check(ccsVol < 6.0 && ccsVol > 5.9,
                        "CSG clone keeps selected cut+fillet volume (got " + ccsVol + ")");
                check(near(meshVolume(ccsResult.get(0).mesh()), ccsVol, 1e-4),
                        "CSG clone volume matches its source");
                final double[] ccsBounds = meshBounds(ccsResult.get(1).mesh());
                check(near(ccsBounds[0], 5.0, 1e-6) && near(ccsBounds[3], 7.0, 1e-6),
                        "CSG clone is translated to x=5..7");
            }

            // Fillet on the main material together with a mirror whose source list
            // includes both the material and a cut: the mirror copy gets the cut but
            // not the main-body fillet (legacy baseEvalOf pre-fillet semantics).
            final UUID bodyMix = UUID.randomUUID();
            final Sketch mixSketch = rectangleSketch(bodyMix, "mix-mat", 0, 0, 2, 2);
            final Sketch mixCutSketch = rectangleSketch(bodyMix, "mix-cut", 0.5, 0.5, 1.5, 1.5);
            final Solid mixMaterial = Solid.create(bodyMix, mixSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid mixCut = Solid.createCut(bodyMix, mixCutSketch.id(), 2,
                    Extrude.Params.oneSided(5));
            final Solid.Shape.EdgeRef mixEdge = new Solid.Shape.EdgeRef(
                    mixMaterial.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid mixFillet = Solid.createFillet(bodyMix, mixSketch.id(), 3, 0.2,
                    List.of(mixEdge));
            final Solid mixMirror = Solid.createMirror(bodyMix, mixSketch.id(), 4,
                    5, 0, 0, 1, 0, 0, List.of(mixMaterial.id(), mixCut.id()));
            final List<Solid.Placed> mixed = backend.placeAll(
                    List.of(mixMaterial, mixCut, mixFillet, mixMirror),
                    List.of(mixSketch, mixCutSketch));
            check(mixed.size() == 2, "fillet + mirror material/cut sources maps to two Placed");
            if (mixed.size() == 2) {
                check(mixed.get(1).solid().id().equals(mixMirror.id()),
                        "mirror copy keeps mirror view id with main-body fillet present");
                check(fromSmlibBackend(mixed.get(1).mesh()), "mirror copy mesh came through Smlib backend");
                final double mainVol = meshVolume(mixed.get(0).mesh());
                check(mainVol < 6.0 && mainVol > 5.9,
                        "main material keeps cut + fillet (got " + mainVol + ")");
                check(near(meshVolume(mixed.get(1).mesh()), 6.0, 0.02),
                        "mirror copy has the cut but not the main-body fillet");
                final double[] xb = meshBounds(mixed.get(1).mesh());
                check(near(xb[0], 8.0, 1e-6) && near(xb[3], 10.0, 1e-6),
                        "fillet+mirror copy sits at x=8..10");
            }

            // Fillet EdgeRef points at the cut's id, but its endpoints lie on the
            // material's top outer edge. Legacy remaps it to the material via the
            // endpoint-in-box fallback; the Smlib backend must do the same.
            final UUID bodyRemap = UUID.randomUUID();
            final Sketch remapSketch = rectangleSketch(bodyRemap, "remap-mat", 0, 0, 2, 2);
            final Sketch remapCutSketch = rectangleSketch(bodyRemap, "remap-cut", 0.5, 0.5, 1.5, 1.5);
            final Solid remapMaterial = Solid.create(bodyRemap, remapSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid remapCut = Solid.createCut(bodyRemap, remapCutSketch.id(), 2,
                    Extrude.Params.oneSided(5));
            final Solid.Shape.EdgeRef remapEdge = new Solid.Shape.EdgeRef(
                    remapCut.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid remapFillet = Solid.createFillet(bodyRemap, remapSketch.id(), 3, 0.2,
                    List.of(remapEdge));
            final List<Solid.Placed> remapped = backend.placeAll(
                    List.of(remapMaterial, remapCut, remapFillet),
                    List.of(remapSketch, remapCutSketch));
            check(remapped.size() == 1, "cut-owned fillet ref remaps to the material");
            if (remapped.size() == 1) {
                check(remapped.get(0).solid().id().equals(remapMaterial.id()),
                        "remapped fillet keeps material view id");
                check(fromSmlibBackend(remapped.get(0).mesh()), "remapped fillet mesh came through Smlib");
                final double vol = meshVolume(remapped.get(0).mesh());
                check(vol < 6.0 && vol > 5.9,
                        "cut-owned fillet ref is applied to material top edge (got " + vol + ")");
            }

            // Cylindrical side UV: circle profile extruded into a cylinder. The
            // cylindrical face should use radius * angle, giving a UV span around
            // the circumference (about 2*pi for radius 1).
            final UUID bodyCyl = UUID.randomUUID();
            final Sketch cylSketch = circleSketch(bodyCyl, "cylinder", 0, 0, 1);
            final Solid cylinder = Solid.create(bodyCyl, cylSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final List<Solid.Placed> cylResult = backend.placeAll(
                    List.of(cylinder), List.of(cylSketch));
            check(cylResult.size() == 1, "cylinder maps to one Placed");
            if (cylResult.size() == 1) {
                final SolidMesh.Mesh cylMesh = cylResult.get(0).mesh();
                check(fromSmlibBackend(cylMesh), "cylinder mesh came through Smlib backend");
                check(anyNonZeroUv(cylMesh), "cylinder side UV is non-zero");
                final double span = uvSpan(cylMesh, true);
                check(span > 4.0 && span < 8.0,
                        "cylinder side u spans the circumference (span=" + span + ")");
            }

            // Fillet whose EdgeRef targets the mirror product itself.
            final UUID bodyMirrorFillet = UUID.randomUUID();
            final Sketch mfSketch = rectangleSketch(bodyMirrorFillet, "mirror-fillet-mat",
                    0, 0, 2, 2);
            final Solid mfMaterial = Solid.create(bodyMirrorFillet, mfSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid mfMirror = Solid.createMirror(bodyMirrorFillet, mfSketch.id(), 2,
                    5, 0, 0, 1, 0, 0, List.of(mfMaterial.id()));
            final Solid.Shape.EdgeRef mfEdge = new Solid.Shape.EdgeRef(
                    mfMirror.id(), 10, 0, 2, 10, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid mfFillet = Solid.createFillet(bodyMirrorFillet, mfSketch.id(), 3, 0.2,
                    List.of(mfEdge));
            final List<Solid.Placed> mfResult = backend.placeAll(
                    List.of(mfMaterial, mfMirror, mfFillet), List.of(mfSketch));
            check(mfResult.size() == 2, "mirror-product fillet maps to two Placed");
            if (mfResult.size() == 2) {
                check(near(meshVolume(mfResult.get(0).mesh()), 8.0, 1e-6),
                        "mirror-product fillet leaves the source material un-filleted");
                check(mfResult.get(1).solid().id().equals(mfMirror.id()),
                        "mirror-product fillet keeps mirror view id");
                check(fromSmlibBackend(mfResult.get(1).mesh()),
                        "mirror-product fillet mesh came through Smlib backend");
                final double mfVol = meshVolume(mfResult.get(1).mesh());
                check(mfVol < 8.0 && mfVol > 7.9,
                        "mirror-product fillet reduces mirror volume (got " + mfVol + ")");
            }

            // Fillet whose EdgeRef targets a pattern product; refs are translated per
            // copy offset (base ref x=2 maps to x=5 and x=8 on the copies).
            final UUID bodyPatternFillet = UUID.randomUUID();
            final Sketch pfSketch = rectangleSketch(bodyPatternFillet, "pattern-fillet-mat",
                    0, 0, 2, 2);
            final Solid pfMaterial = Solid.create(bodyPatternFillet, pfSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid pfPattern = Solid.createPattern(bodyPatternFillet, pfSketch.id(), 2,
                    List.of(new Solid.Shape.Dir(1, 0, 0, 3, 3)), List.of(pfMaterial.id()));
            final Solid.Shape.EdgeRef pfEdge = new Solid.Shape.EdgeRef(
                    pfPattern.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid pfFillet = Solid.createFillet(bodyPatternFillet, pfSketch.id(), 3, 0.2,
                    List.of(pfEdge));
            final List<Solid.Placed> pfResult = backend.placeAll(
                    List.of(pfMaterial, pfPattern, pfFillet), List.of(pfSketch));
            check(pfResult.size() == 3, "pattern-product fillet maps to three Placed");
            if (pfResult.size() == 3) {
                check(near(meshVolume(pfResult.get(0).mesh()), 8.0, 1e-6),
                        "pattern-product fillet leaves the source material un-filleted");
                check(fromSmlibBackend(pfResult.get(1).mesh())
                                && fromSmlibBackend(pfResult.get(2).mesh()),
                        "pattern-product fillet meshes came through Smlib backend");
                final double pfVol1 = meshVolume(pfResult.get(1).mesh());
                final double pfVol2 = meshVolume(pfResult.get(2).mesh());
                check(pfVol1 < 8.0 && pfVol1 > 7.9 && pfVol2 < 8.0 && pfVol2 > 7.9,
                        "pattern-product fillet reduces both copies (got " + pfVol1 + ", "
                                + pfVol2 + ")");
            }

            // Mirror whose sources include the material and its fillet feature: both the
            // main material and the mirrored copy must receive the fillet.
            final UUID bodyMirrorFilletSource = UUID.randomUUID();
            final Sketch mfsSketch = rectangleSketch(bodyMirrorFilletSource,
                    "mirror-fillet-source-mat", 0, 0, 2, 2);
            final Solid mfsMaterial = Solid.create(bodyMirrorFilletSource, mfsSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid.Shape.EdgeRef mfsEdge = new Solid.Shape.EdgeRef(
                    mfsMaterial.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid mfsFillet = Solid.createFillet(bodyMirrorFilletSource, mfsSketch.id(), 2,
                    0.2, List.of(mfsEdge));
            final Solid mfsMirror = Solid.createMirror(bodyMirrorFilletSource, mfsSketch.id(), 3,
                    5, 0, 0, 1, 0, 0, List.of(mfsMaterial.id(), mfsFillet.id()));
            final List<Solid.Placed> mfsResult = backend.placeAll(
                    List.of(mfsMaterial, mfsFillet, mfsMirror), List.of(mfsSketch));
            check(mfsResult.size() == 2, "mirror with fillet source maps to two Placed");
            if (mfsResult.size() == 2) {
                final double mfsMain = meshVolume(mfsResult.get(0).mesh());
                final double mfsMirrorVol = meshVolume(mfsResult.get(1).mesh());
                check(mfsMain < 8.0 && mfsMain > 7.9,
                        "fillet source keeps main material filleted (got " + mfsMain + ")");
                check(mfsMirrorVol < 8.0 && mfsMirrorVol > 7.9,
                        "fillet source is mirrored onto the copy (got " + mfsMirrorVol + ")");
                check(fromSmlibBackend(mfsResult.get(1).mesh()),
                        "mirrored fillet-source mesh came through Smlib backend");
            }

            // Pattern whose sources include the material and its fillet feature: every
            // pattern copy gets the translated fillet.
            final UUID bodyPatternFilletSource = UUID.randomUUID();
            final Sketch pfsSketch = rectangleSketch(bodyPatternFilletSource,
                    "pattern-fillet-source-mat", 0, 0, 2, 2);
            final Solid pfsMaterial = Solid.create(bodyPatternFilletSource, pfsSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid.Shape.EdgeRef pfsEdge = new Solid.Shape.EdgeRef(
                    pfsMaterial.id(), 2, 0, 2, 2, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid pfsFillet = Solid.createFillet(bodyPatternFilletSource, pfsSketch.id(), 2,
                    0.2, List.of(pfsEdge));
            final Solid pfsPattern = Solid.createPattern(bodyPatternFilletSource, pfsSketch.id(), 3,
                    List.of(new Solid.Shape.Dir(1, 0, 0, 3, 3)),
                    List.of(pfsMaterial.id(), pfsFillet.id()));
            final List<Solid.Placed> pfsResult = backend.placeAll(
                    List.of(pfsMaterial, pfsFillet, pfsPattern), List.of(pfsSketch));
            check(pfsResult.size() == 3, "pattern with fillet source maps to three Placed");
            if (pfsResult.size() == 3) {
                final double pfsMain = meshVolume(pfsResult.get(0).mesh());
                final double pfsCopy1 = meshVolume(pfsResult.get(1).mesh());
                final double pfsCopy2 = meshVolume(pfsResult.get(2).mesh());
                check(pfsMain < 8.0 && pfsMain > 7.9
                                && pfsCopy1 < 8.0 && pfsCopy1 > 7.9
                                && pfsCopy2 < 8.0 && pfsCopy2 > 7.9,
                        "pattern copies inherit source fillet (got " + pfsMain + ", "
                                + pfsCopy1 + ", " + pfsCopy2 + ")");
                check(fromSmlibBackend(pfsResult.get(1).mesh())
                                && fromSmlibBackend(pfsResult.get(2).mesh()),
                        "pattern fillet-source meshes came through Smlib backend");
            }

            // Synthetic UV policy checks for cone / sphere / torus faces.
            final TopologyInfo.AxisRef yAxis = new TopologyInfo.AxisRef(
                    new Vec3(0, 0, 0), new Vec3(0, 1, 0));
            final double[] coneUv = syntheticSurfaceUvs(TopologyInfo.FaceKind.CONE,
                    new double[] {1, 0, 0,
                            Math.cos(0.2), 0, Math.sin(0.2),
                            1.2, 0.5, 0}, yAxis, null, null);
            check(coneUv != null && coneUv.length == 6,
                    "cone UV produces six corner values");
            check(allFinite(coneUv) && uvSpanOf(coneUv, 0) > 0.05
                            && uvSpanOf(coneUv, 1) > 0.05,
                    "cone UV spans angle and height");
            final double phi = 0.3;
            final double[] sphereUv = syntheticSurfaceUvs(TopologyInfo.FaceKind.SPHERE,
                    new double[] {2, 0, 0,
                            2 * Math.cos(0.2), 0, 2 * Math.sin(0.2),
                            2 * Math.cos(phi), 2 * Math.sin(phi), 0},
                    yAxis, 2.0, null);
            check(sphereUv != null && sphereUv.length == 6,
                    "sphere UV produces six corner values");
            check(allFinite(sphereUv) && uvSpanOf(sphereUv, 0) > 0.05
                            && uvSpanOf(sphereUv, 1) > 0.05,
                    "sphere UV spans longitude and latitude");
            final double[] torusUv = syntheticSurfaceUvs(TopologyInfo.FaceKind.TORUS,
                    new double[] {2.5, 0, 0,
                            2.5 * Math.cos(0.2), 0, 2.5 * Math.sin(0.2),
                            (2 + 0.5 * Math.cos(0.2)) * Math.cos(0.1),
                            0.5 * Math.sin(0.2),
                            (2 + 0.5 * Math.cos(0.2)) * Math.sin(0.1)},
                    yAxis, 0.5, 2.0);
            check(torusUv != null && torusUv.length == 6,
                    "torus UV produces six corner values");
            check(allFinite(torusUv) && uvSpanOf(torusUv, 0) > 0.05
                            && uvSpanOf(torusUv, 1) > 0.05,
                    "torus UV spans tube angle and around-axis angle");

            // Fillet EdgeRef targeting a Clone product: legacy ignores it; the Smlib
            // backend should skip it instead of falling back to legacy for the whole call.
            final UUID bodyCloneFillet = UUID.randomUUID();
            final Sketch cfSketch = rectangleSketch(bodyCloneFillet, "clone-fillet-mat",
                    0, 0, 2, 2);
            final Solid cfMaterial = Solid.create(bodyCloneFillet, cfSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid cfClone = Solid.createClone(bodyCloneFillet, cfSketch.id(), 2,
                    5, 0, 0, 0, 0, 0, 1, List.of(cfMaterial.id()));
            final Solid.Shape.EdgeRef cfEdge = new Solid.Shape.EdgeRef(
                    cfClone.id(), 7, 0, 2, 7, 2, 2, 1, 0, 0, 0, 0, 1);
            final Solid cfFillet = Solid.createFillet(bodyCloneFillet, cfSketch.id(), 3, 0.2,
                    List.of(cfEdge));
            final List<Solid.Placed> cfResult = backend.placeAll(
                    List.of(cfMaterial, cfClone, cfFillet), List.of(cfSketch));
            check(cfResult.size() == 2, "clone-product fillet still maps to two Placed");
            if (cfResult.size() == 2) {
                check(cfResult.get(1).solid().id().equals(cfClone.id()),
                        "clone-product fillet keeps clone view id");
                check(fromSmlibBackend(cfResult.get(0).mesh())
                                && fromSmlibBackend(cfResult.get(1).mesh()),
                        "clone-product fillet meshes stay on the Smlib path");
                check(near(meshVolume(cfResult.get(0).mesh()), 8.0, 1e-6)
                                && near(meshVolume(cfResult.get(1).mesh()), 8.0, 1e-6),
                        "clone-product fillet is ignored like legacy (both volumes 8)");
            }

            // Coplanar cut caps: a through cut whose depth range exactly equals the
            // target depth must extend past both target faces and stay on SMLib.
            final UUID bodyCoplanar = UUID.randomUUID();
            final Sketch cpMatSketch = rectangleSketch(bodyCoplanar, "cp-mat", 0, 0, 2, 2);
            final Sketch cpCutSketch = rectangleSketch(bodyCoplanar, "cp-cut", 0.5, 0.5, 1.5, 1.5);
            final Solid cpMaterial = Solid.create(bodyCoplanar, cpMatSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Solid cpCut = Solid.createCut(bodyCoplanar, cpCutSketch.id(), 2,
                    Extrude.Params.oneSided(2));
            final List<Solid.Placed> cpResult = backend.placeAll(
                    List.of(cpMaterial, cpCut), List.of(cpMatSketch, cpCutSketch));
            check(cpResult.size() == 1, "coplanar through cut maps to one Placed");
            if (cpResult.size() == 1) {
                final SolidMesh.Mesh cpMesh = cpResult.get(0).mesh();
                check(fromSmlibBackend(cpMesh), "coplanar cut result came from SMLib");
                check(near(meshVolume(cpMesh), 6.0, 0.03),
                        "coplanar through cut removes 1x1x2 (got " + meshVolume(cpMesh) + ")");
            }

            // A cut that fully contains one small material must drop just that
            // material; the unaffected material stays on SMLib.
            final UUID bodySwallow = UUID.randomUUID();
            final Sketch swMatA = rectangleSketch(bodySwallow, "sw-a", 0, 0, 1, 1);
            final Sketch swMatB = rectangleSketch(bodySwallow, "sw-b", 5, 5, 6, 6);
            final Sketch swCut = rectangleSketch(bodySwallow, "sw-cut", -0.5, -0.5, 1.5, 1.5);
            final Solid swA = Solid.create(bodySwallow, swMatA.id(), 1,
                    Extrude.Params.oneSided(1));
            final Solid swB = Solid.create(bodySwallow, swMatB.id(), 2,
                    Extrude.Params.oneSided(1));
            final Solid swCutSolid = Solid.createCut(bodySwallow, swCut.id(), 3,
                    Extrude.Params.twoSided(2, 1));
            final List<Solid.Placed> swResult = backend.placeAll(
                    List.of(swA, swB, swCutSolid),
                    List.of(swMatA, swMatB, swCut));
            check(swResult.size() == 1 && swResult.get(0).solid().id().equals(swB.id()),
                    "fully swallowed material is dropped, the other survives");
            if (swResult.size() == 1) {
                check(fromSmlibBackend(swResult.get(0).mesh()),
                        "surviving material after swallowed cut uses SMLib");
                check(near(meshVolume(swResult.get(0).mesh()), 1.0, 1e-4),
                        "surviving material keeps volume 1");
            }

            // A pattern copy of a material above an unrelated lower-index cut
            // must not be deleted by that cut (exact B-rep would otherwise erase
            // what the old box-based copy evaluation kept).
            final UUID bodyCopyScope = UUID.randomUUID();
            final Sketch csMatSketch = rectangleSketch(bodyCopyScope, "scope-mat",
                    0, 0, 1, 1);
            final Sketch csCutSketch = rectangleSketch(bodyCopyScope, "scope-cut",
                    -0.5, -0.5, 1.5, 1.5);
            final Solid csCut = Solid.createCut(bodyCopyScope, csCutSketch.id(), 1,
                    Extrude.Params.twoSided(2, 1));
            final Solid csMaterial = Solid.create(bodyCopyScope, csMatSketch.id(), 10,
                    Extrude.Params.oneSided(1));
            final Solid csPattern = Solid.createPattern(bodyCopyScope, csMatSketch.id(), 11,
                    List.of(new Solid.Shape.Dir(1, 0, 0, 2, 2)),
                    List.of(csMaterial.id()));
            final List<Solid.Placed> csResult = backend.placeAll(
                    List.of(csCut, csMaterial, csPattern),
                    List.of(csMatSketch, csCutSketch));
            check(csResult.size() == 2, "index-scoped copy keeps material and one copy");
            if (csResult.size() == 2) {
                check(fromSmlibBackend(csResult.get(0).mesh())
                                && fromSmlibBackend(csResult.get(1).mesh()),
                        "index-scoped pattern copy stays on SMLib");
                check(near(meshVolume(csResult.get(0).mesh()), 1.0, 1e-4)
                                && near(meshVolume(csResult.get(1).mesh()), 1.0, 1e-4),
                        "lower-index cut does not erase the pattern copy");
            }

            // Combined convex + concave fillet in one feature, passed directly
            // to smlibpy: equal radii on equal-length edges cancel in volume.
            final UUID bodyMixed = UUID.randomUUID();
            final Sketch mixedSketch = new Sketch(UUID.randomUUID(), bodyMixed, "l-shape",
                    SketchPlane.base(SketchPlane.Base.FRONT, new Vector3d(0, 0, 0)));
            mixedSketch.addLine(-4, -4, 4, -4);
            mixedSketch.addLine(4, -4, 4, 0);
            mixedSketch.addLine(4, 0, 0, 0);
            mixedSketch.addLine(0, 0, 0, 4);
            mixedSketch.addLine(0, 4, -4, 4);
            mixedSketch.addLine(-4, 4, -4, -4);
            final Solid mixedMaterial = Solid.create(bodyMixed, mixedSketch.id(), 1,
                    Extrude.Params.oneSided(5));
            final Solid.Shape.EdgeRef mixedConvex = new Solid.Shape.EdgeRef(
                    mixedMaterial.id(), -4, -4, 0, -4, -4, 5, 1, 0, 0, 0, 1, 0);
            final Solid.Shape.EdgeRef mixedConcave = new Solid.Shape.EdgeRef(
                    mixedMaterial.id(), 0, 0, 0, 0, 0, 5, 0, 0, 0, 0, 0, 0);
            final Solid mixedFillet = Solid.createFillet(bodyMixed, mixedSketch.id(), 2, 0.5,
                    List.of(mixedConvex, mixedConcave));
            final List<Solid.Placed> mixedResult = backend.placeAll(
                    List.of(mixedMaterial, mixedFillet), List.of(mixedSketch));
            check(mixedResult.size() == 1, "mixed convex/concave fillet maps to one Placed");
            if (mixedResult.size() == 1) {
                final SolidMesh.Mesh mm = mixedResult.get(0).mesh();
                check(fromSmlibBackend(mm), "mixed convex/concave fillet stays on SMLib");
                check(near(meshVolume(mm), 240.0, 0.2),
                        "mixed equal-radius fillet keeps L-prism volume (got "
                                + meshVolume(mm) + ")");
                final Features.Graph g = GeometryTopologyCache.get(mm);
                check(g != null && g.faces().size() > 8,
                        "mixed fillet adds fillet faces at the corner");
            }

            // Four edges around a 0.2-thick plate with r=0.1 (exact half
            // thickness).  This is the real old-save failure that used to take
            // the whole body through the legacy CSG fillet fallback.
            final UUID bodyNearLimit = UUID.randomUUID();
            final Sketch nlSketch = rectangleSketch(bodyNearLimit, "nl-plate", 0, 0, 1, 1);
            final Solid nlMaterial = Solid.create(bodyNearLimit, nlSketch.id(), 1,
                    Extrude.Params.oneSided(0.2));
            final Solid.Shape.EdgeRef[] nlEdges = {
                    new Solid.Shape.EdgeRef(nlMaterial.id(), 0, 0, 0.2, 1, 0, 0.2, 0, 0, 0, 0, 0, 0),
                    new Solid.Shape.EdgeRef(nlMaterial.id(), 0, 0, 0.2, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                    new Solid.Shape.EdgeRef(nlMaterial.id(), 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0),
                    new Solid.Shape.EdgeRef(nlMaterial.id(), 1, 0, 0.2, 1, 0, 0, 0, 0, 0, 0, 0, 0),
            };
            final Solid nlFillet = Solid.createFillet(bodyNearLimit, nlSketch.id(), 2, 0.1,
                    List.of(nlEdges));
            final List<Solid.Placed> nlResult = backend.placeAll(
                    List.of(nlMaterial, nlFillet), List.of(nlSketch));
            check(nlResult.size() == 1, "near-limit plate fillet maps to one Placed");
            if (nlResult.size() == 1) {
                final SolidMesh.Mesh nm = nlResult.get(0).mesh();
                check(fromSmlibBackend(nm), "near-limit plate fillet stays on SMLib");
                check(meshVolume(nm) < 0.2 && meshVolume(nm) > 0.15,
                        "near-limit plate fillet reduces volume (got "
                                + meshVolume(nm) + ")");
            }

            // Full-circle selector stored with a seam unrelated to SMLib's
            // circle seam: matching must use the polyline shape, not endpoints.
            final UUID bodySeam = UUID.randomUUID();
            final Sketch seamSketch = rectangleSketch(bodySeam, "hole-plate", 0, 0, 4, 4);
            seamSketch.addCircle(2, 2, 1);
            final Solid seamMaterial = Solid.create(bodySeam, seamSketch.id(), 1,
                    Extrude.Params.oneSided(1));
            final List<Solid.Placed> seamBase = backend.placeAll(
                    List.of(seamMaterial), List.of(seamSketch));
            final double seamBaseVolume = seamBase.size() == 1
                    ? meshVolume(seamBase.get(0).mesh()) : Double.NaN;
            final int seamBaseFaces = seamBase.size() == 1
                    ? GeometryTopologyCache.get(seamBase.get(0).mesh()).faces().size() : -1;
            final int seamPoints = 9;
            final double[] seamCurve = new double[seamPoints * 3];
            for (int i = 0; i < seamPoints; i++) {
                final double angle = 0.7 + i * 2.0 * Math.PI / (seamPoints - 1);
                seamCurve[i * 3] = 2.0 + Math.cos(angle);
                seamCurve[i * 3 + 1] = 2.0 + Math.sin(angle);
                seamCurve[i * 3 + 2] = 1.0;
            }
            final Solid.Shape.EdgeRef seamEdge = new Solid.Shape.EdgeRef(
                    seamMaterial.id(), seamCurve[0], seamCurve[1], seamCurve[2],
                    seamCurve[seamPoints * 3 - 3], seamCurve[seamPoints * 3 - 2],
                    seamCurve[seamPoints * 3 - 1], 0, 0, 0, 0, 0, 0, seamCurve);
            final Solid seamFillet = Solid.createFillet(bodySeam, seamSketch.id(), 2, 0.1,
                    List.of(seamEdge));
            final List<Solid.Placed> seamResult = backend.placeAll(
                    List.of(seamMaterial, seamFillet), List.of(seamSketch));
            check(seamResult.size() == 1, "seam-shifted circle fillet maps to one Placed");
            if (seamResult.size() == 1) {
                final SolidMesh.Mesh sm = seamResult.get(0).mesh();
                check(fromSmlibBackend(sm), "seam-shifted circle fillet stays on SMLib");
                check(Math.abs(meshVolume(sm) - seamBaseVolume) > 1e-4,
                        "seam-shifted circle fillet changes volume");
                final Features.Graph g = GeometryTopologyCache.get(sm);
                check(g != null && g.faces().size() > seamBaseFaces,
                        "seam-shifted circle fillet adds faces");
            }

            // Degenerate full-turn RevolutionCut from old saves: the profile
            // touches the revolve axis (cusp at the axis), its axial ends are
            // coplanar with the target, and its outer radius is tangent to the
            // target's side faces.  It must still cut real volume (not silently
            // keep the box, and not remove the whole box).
            final UUID bodyDegenerateRev = UUID.randomUUID();
            final Sketch drMaterialSketch = new Sketch(UUID.randomUUID(), bodyDegenerateRev,
                    "deg-rev-mat", SketchPlane.base(SketchPlane.Base.FRONT,
                    new Vector3d(0, 0, -2)));
            drMaterialSketch.addLine(-1, -1, 1, -1);
            drMaterialSketch.addLine(1, -1, 1, 1);
            drMaterialSketch.addLine(1, 1, -1, 1);
            drMaterialSketch.addLine(-1, 1, -1, -1);
            final Solid drMaterial = Solid.create(bodyDegenerateRev, drMaterialSketch.id(), 1,
                    Extrude.Params.oneSided(2));
            final Sketch drCutSketch = new Sketch(UUID.randomUUID(), bodyDegenerateRev,
                    "deg-rev-cut", SketchPlane.base(SketchPlane.Base.FRONT,
                    new Vector3d(0, 0, 0)));
            drCutSketch.addLine(-1, 1, -1, 0);
            drCutSketch.addLine(-1, 0, 1, 0);
            drCutSketch.addLine(1, 0, 1, 1);
            drCutSketch.addArcPoints(0, 1, -1, 1, 1, 1, false);
            final Solid drCut = Solid.createRevolutionCut(bodyDegenerateRev,
                    drCutSketch.id(), 2, new Revolve.Params(-1, 0, 2, 0, 360, 1));
            final List<Solid.Placed> drResult = backend.placeAll(
                    List.of(drMaterial, drCut),
                    List.of(drMaterialSketch, drCutSketch));
            check(drResult.size() == 1, "degenerate revolution cut maps to one Placed");
            if (drResult.size() == 1) {
                final SolidMesh.Mesh dm = drResult.get(0).mesh();
                check(fromSmlibBackend(dm), "degenerate revolution cut stays on SMLib");
                check(meshVolume(dm) < 7.9 && meshVolume(dm) > 7.4,
                        "degenerate revolution cut removes real volume but keeps the box (got "
                                + meshVolume(dm) + ")");
            }

            // Process supervision: kill the sidecar and verify the backend restarts it
            // on the next geometry call instead of staying permanently dead.
            final Object oldKernel = kernelOf(backend);
            killSidecar(backend);
            final List<Solid.Placed> restarted = backend.placeAll(
                    List.of(material), List.of(materialSketch));
            check(kernelOf(backend) != oldKernel, "backend restarted the dead sidecar");
            check(restarted.size() == 1, "placeAll succeeds after sidecar restart");
            if (restarted.size() == 1) {
                check(fromSmlibBackend(restarted.get(0).mesh()),
                        "mesh after restart still comes through Smlib backend");
                check(near(meshVolume(restarted.get(0).mesh()), 8.0, 1e-6),
                        "volume after restart is 8");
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
