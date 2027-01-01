package com.ovo.sablestopnow.geometry.smlib;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.ovo.sablestopnow.geometry.api.Arc2;
import com.ovo.sablestopnow.geometry.api.BackendInfo;
import com.ovo.sablestopnow.geometry.api.BakeResult;
import com.ovo.sablestopnow.geometry.api.BakeSpec;
import com.ovo.sablestopnow.geometry.api.Bezier2;
import com.ovo.sablestopnow.geometry.api.BodyHandle;
import com.ovo.sablestopnow.geometry.api.BooleanOp;
import com.ovo.sablestopnow.geometry.api.Circle2;
import com.ovo.sablestopnow.geometry.api.Curve2D;
import com.ovo.sablestopnow.geometry.api.EdgeSelector;
import com.ovo.sablestopnow.geometry.api.ExtrudeSpec;
import com.ovo.sablestopnow.geometry.api.Frame3;
import com.ovo.sablestopnow.geometry.api.GeometryError;
import com.ovo.sablestopnow.geometry.api.GeometryKernel;
import com.ovo.sablestopnow.geometry.api.GeometryKernelException;
import com.ovo.sablestopnow.geometry.api.Line2;
import com.ovo.sablestopnow.geometry.api.MeasureInfo;
import com.ovo.sablestopnow.geometry.api.Profile2D;
import com.ovo.sablestopnow.geometry.api.Region2D;
import com.ovo.sablestopnow.geometry.api.RevolveSpec;
import com.ovo.sablestopnow.geometry.api.TessellatedMesh;
import com.ovo.sablestopnow.geometry.api.TessellationSpec;
import com.ovo.sablestopnow.geometry.api.TopologyInfo;
import com.ovo.sablestopnow.geometry.api.TransformSpec;
import com.ovo.sablestopnow.geometry.api.Vec2;
import com.ovo.sablestopnow.geometry.api.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * S3：通过 {@link SmlibKernelClient} 实现 {@link GeometryKernel}。所有长度/角度
 * 都按 DTO 的单位（方块/弧度）转换到 sidecar 协议；失败转换为结构化
 * {@link GeometryError}，{@link #bake} 失败时返回带错误的 {@link BakeResult}。
 */
public final class SmlibKernel implements GeometryKernel {

    private static final AtomicLong FILLET_WARNINGS = new AtomicLong();
    private static final int MAX_FILLET_WARNING_LOGS = 20;

    private final SmlibKernelClient client;
    private final BackendInfo info;

    public SmlibKernel(final SmlibKernelClient client) {
        this.client = client;
        final JsonObject hello = client.helloResult();
        final String version = hello.has("version") ? hello.get("version").getAsString() : "0.6.2";
        this.info = new BackendInfo("smlib", "smlibpy", version, false);
    }

    /** 启动开发/测试用外部 Python sidecar 并返回内核。 */
    public static SmlibKernel open() {
        return new SmlibKernel(SmlibKernelClient.open());
    }

    @Override
    public BackendInfo info() {
        return info;
    }

    /** sidecar 进程是否仍存活（S3 进程监督用）。 */
    public boolean alive() {
        return client.alive();
    }

    @Override
    public BodyHandle extrude(final Profile2D profile, final Frame3 frame, final ExtrudeSpec spec) {
        final JsonObject result = client.request("extrude", req -> {
            req.add("profile", profileJson(profile));
            req.add("frame", frameJson(frame));
            final JsonObject s = new JsonObject();
            s.addProperty("depth_min", spec.depthMin());
            s.addProperty("depth_max", spec.depthMax());
            req.add("spec", s);
        });
        return handleOf(result);
    }

    @Override
    public BodyHandle revolve(final Profile2D profile, final Frame3 frame, final RevolveSpec spec) {
        final JsonObject result = client.request("revolve", req -> {
            req.add("profile", profileJson(profile));
            req.add("frame", frameJson(frame));
            final JsonObject s = new JsonObject();
            s.add("axis_point", arr2(spec.axisPoint2D()));
            s.add("axis_dir", arr2(spec.axisDir2D()));
            s.addProperty("angle", spec.angleRad());
            req.add("spec", s);
        });
        return handleOf(result);
    }

    @Override
    public BodyHandle booleanOp(final BooleanOp op, final BodyHandle target, final List<BodyHandle> tools) {
        final JsonObject result = client.request("boolean", req -> {
            req.addProperty("handle", requireHandle(target).id());
            req.addProperty("kind", switch (op) {
                case UNION -> "union";
                case DIFFERENCE -> "difference";
                case INTERSECTION -> "intersection";
            });
            final JsonArray ts = new JsonArray();
            for (final BodyHandle tool : tools) {
                ts.add(requireHandle(tool).id());
            }
            req.add("tools", ts);
        });
        return handleOf(result);
    }

    @Override
    public BodyHandle fillet(final BodyHandle target, final List<EdgeSelector> edges, final double radius) {
        final JsonObject result = client.request("fillet", req -> {
            req.addProperty("handle", requireHandle(target).id());
            req.addProperty("radius", radius);
            // Old saves may reference an edge removed/replaced by an earlier
            // feature.  The sidecar skips only those selectors and reports
            // them as warnings; the rest of the body stays on SMLib.
            req.addProperty("skip_unresolved", true);
            final JsonArray list = new JsonArray();
            for (final EdgeSelector edge : edges) {
                final JsonObject item = new JsonObject();
                item.add("a", arr3(edge.a()));
                item.add("b", arr3(edge.b()));
                final JsonArray line = new JsonArray();
                for (final Vec3 point : edge.polyline()) {
                    line.add(arr3(point));
                }
                item.add("polyline", line);
                item.add("face_normal1", arr3(edge.faceNormal1()));
                item.add("face_normal2", arr3(edge.faceNormal2()));
                item.addProperty("role", edge.role().name());
                list.add(item);
            }
            req.add("edges", list);
        });
        logFilletWarnings(result);
        return handleOf(result);
    }

    private static void logFilletWarnings(final JsonObject result) {
        if (result == null || !result.has("warnings")
                || !result.get("warnings").isJsonArray()) {
            return;
        }
        for (final JsonElement element : result.getAsJsonArray("warnings")) {
            final long count = FILLET_WARNINGS.incrementAndGet();
            if (count <= MAX_FILLET_WARNING_LOGS) {
                final String message = element.isJsonObject()
                        && element.getAsJsonObject().has("message")
                        ? element.getAsJsonObject().get("message").getAsString()
                        : element.toString();
                System.err.println("[sablestopnow][smlib] skipped stale fillet edge: "
                        + message);
            } else if (count == MAX_FILLET_WARNING_LOGS + 1) {
                System.err.println("[sablestopnow][smlib] additional skipped-edge warnings suppressed");
            }
        }
    }

    @Override
    public BodyHandle transform(final BodyHandle source, final TransformSpec transform) {
        final JsonObject result = client.request("transform", req -> {
            req.addProperty("handle", requireHandle(source).id());
            final JsonObject t = new JsonObject();
            if (transform instanceof final TransformSpec.Translate tr) {
                t.addProperty("type", "translate");
                t.add("offset", arr3(tr.offset()));
            } else if (transform instanceof final TransformSpec.Rotate rot) {
                t.addProperty("type", "rotate");
                t.add("axis_point", arr3(rot.axisPoint()));
                t.add("axis_dir", arr3(rot.axisDir()));
                t.addProperty("angle", rot.angleRad());
            } else if (transform instanceof final TransformSpec.Mirror mirror) {
                t.addProperty("type", "mirror");
                t.add("point", arr3(mirror.planePoint()));
                t.add("normal", arr3(mirror.planeNormal()));
            } else if (transform instanceof final TransformSpec.Scale scale) {
                t.addProperty("type", "scale");
                t.add("center", arr3(scale.center()));
                t.addProperty("factor", scale.factor());
            } else {
                throw new GeometryKernelException(new GeometryError(
                        GeometryError.Code.BAD_REQUEST, "transform",
                        "unsupported transform: " + transform));
            }
            req.add("transform", t);
        });
        return handleOf(result);
    }

    @Override
    public BakeResult bake(final BodyHandle body, final BakeSpec spec) {
        final JsonObject result;
        try {
            result = client.request("bake", req -> {
                req.addProperty("handle", requireHandle(body).id());
                final JsonObject s = new JsonObject();
                if (spec.tessellation() != null) {
                    s.add("tessellation", tessellationJson(spec.tessellation()));
                }
                s.addProperty("topology", spec.topology());
                s.addProperty("measures", spec.measures());
                req.add("spec", s);
            });
        } catch (final GeometryKernelException error) {
            return BakeResult.failed(error.error());
        }
        return new BakeResult(
                result.has("topology") ? topologyOf(result.getAsJsonObject("topology")) : null,
                result.has("mesh") ? meshOf(result.getAsJsonObject("mesh")) : null,
                result.has("measures") ? measureOf(result.getAsJsonObject("measures")) : null,
                null);
    }

    @Override
    public MeasureInfo measure(final BodyHandle body) {
        final JsonObject result = client.request("measure", req ->
                req.addProperty("handle", requireHandle(body).id()));
        return measureOf(result);
    }

    @Override
    public void release(final BodyHandle body) {
        client.request("release", req -> req.addProperty("handle", requireHandle(body).id()));
    }

    @Override
    public void close() {
        client.close();
    }

    private BodyHandle handleOf(final JsonObject result) {
        if (!result.has("handle")) {
            throw new GeometryKernelException(new GeometryError(
                    GeometryError.Code.INVALID_RESULT, "body", "sidecar result has no handle"));
        }
        return new BodyHandle(result.get("handle").getAsLong(), info.id());
    }

    private static BodyHandle requireHandle(final BodyHandle handle) {
        if (handle == null) {
            throw new GeometryKernelException(new GeometryError(
                    GeometryError.Code.BAD_REQUEST, "handle", "missing body handle"));
        }
        return handle;
    }

    // ------------------------------------------------------------------
    // Request JSON
    // ------------------------------------------------------------------

    private static JsonObject profileJson(final Profile2D profile) {
        final JsonObject out = new JsonObject();
        final JsonArray regions = new JsonArray();
        for (final Region2D region : profile.regions()) {
            final JsonObject r = new JsonObject();
            r.add("outer", curvesJson(region.outer()));
            final JsonArray holes = new JsonArray();
            for (final List<Curve2D> hole : region.holes()) {
                holes.add(curvesJson(hole));
            }
            r.add("holes", holes);
            regions.add(r);
        }
        out.add("regions", regions);
        return out;
    }

    private static JsonArray curvesJson(final List<Curve2D> curves) {
        final JsonArray out = new JsonArray();
        for (final Curve2D curve : curves) {
            out.add(curveJson(curve));
        }
        return out;
    }

    private static JsonObject curveJson(final Curve2D curve) {
        final JsonObject out = new JsonObject();
        if (curve instanceof final Line2 line) {
            out.addProperty("type", "line");
            out.add("a", arr2(line.a()));
            out.add("b", arr2(line.b()));
        } else if (curve instanceof final Circle2 circle) {
            out.addProperty("type", "circle");
            out.add("center", arr2(circle.center()));
            out.addProperty("radius", circle.radius());
        } else if (curve instanceof final Arc2 arc) {
            out.addProperty("type", "arc");
            out.add("center", arr2(arc.center()));
            out.addProperty("radius", arc.radius());
            out.addProperty("start_angle", arc.startAngleRad());
            out.addProperty("sweep_angle", arc.sweepAngleRad());
        } else if (curve instanceof final Bezier2 bezier) {
            out.addProperty("type", "bezier");
            out.add("p0", arr2(bezier.p0()));
            out.add("c1", arr2(bezier.c1()));
            out.add("c2", arr2(bezier.c2()));
            out.add("p3", arr2(bezier.p3()));
        } else {
            throw new GeometryKernelException(new GeometryError(
                    GeometryError.Code.UNSUPPORTED, "profile", "unsupported curve: " + curve));
        }
        return out;
    }

    private static JsonObject frameJson(final Frame3 frame) {
        final JsonObject out = new JsonObject();
        out.add("origin", arr3(frame.origin()));
        out.add("u", arr3(frame.u()));
        out.add("v", arr3(frame.v()));
        out.add("n", arr3(frame.n()));
        return out;
    }

    private static JsonObject tessellationJson(final TessellationSpec spec) {
        final JsonObject out = new JsonObject();
        out.addProperty("chord_tolerance", spec.chordTolerance());
        out.addProperty("angle_deg", spec.angleDeg());
        if (spec.maxEdge() != null) {
            out.addProperty("max_edge", spec.maxEdge());
        }
        out.addProperty("include_normals", spec.includeNormals());
        out.addProperty("include_face_ids", spec.includeFaceIds());
        return out;
    }

    // ------------------------------------------------------------------
    // Response JSON → DTO
    // ------------------------------------------------------------------

    @Nullable
    private static TopologyInfo topologyOf(final JsonObject obj) {
        final List<TopologyInfo.FaceInfo> faces = new ArrayList<>();
        if (obj.has("faces")) {
            for (final JsonElement element : obj.getAsJsonArray("faces")) {
                final JsonObject f = element.getAsJsonObject();
                TopologyInfo.PlaneRef plane = null;
                if (f.has("plane") && f.get("plane").isJsonObject()) {
                    final JsonObject p = f.getAsJsonObject("plane");
                    plane = new TopologyInfo.PlaneRef(vec3(p.getAsJsonArray("point")),
                            vec3(p.getAsJsonArray("normal")));
                }
                TopologyInfo.AxisRef axis = null;
                if (f.has("axis") && f.get("axis").isJsonObject()) {
                    final JsonObject a = f.getAsJsonObject("axis");
                    axis = new TopologyInfo.AxisRef(vec3(a.getAsJsonArray("origin")),
                            vec3(a.getAsJsonArray("direction")));
                }
                faces.add(new TopologyInfo.FaceInfo(
                        f.get("id").getAsInt(),
                        faceKind(str(f, "kind")),
                        num(f, "area"),
                        vec3(f.getAsJsonArray("interior_point")),
                        f.has("planar") && f.get("planar").getAsBoolean(),
                        plane, axis,
                        nullableNum(f, "radius"),
                        nullableNum(f, "major_radius"),
                        nullableNum(f, "cone_angle"),
                        intList(f.getAsJsonArray("outer_loop")),
                        listOfIntLists(f.getAsJsonArray("inner_loops"))));
            }
        }
        final List<TopologyInfo.EdgeInfo> edges = new ArrayList<>();
        if (obj.has("edges")) {
            for (final JsonElement element : obj.getAsJsonArray("edges")) {
                final JsonObject e = element.getAsJsonObject();
                TopologyInfo.ArcRef arc = null;
                if (e.has("arc") && e.get("arc").isJsonObject()) {
                    final JsonObject a = e.getAsJsonObject("arc");
                    if (a.has("center") && a.has("radius")) {
                        arc = new TopologyInfo.ArcRef(vec3(a.getAsJsonArray("center")),
                                num(a, "radius"),
                                a.has("axis") && a.get("axis").isJsonArray()
                                        ? vec3(a.getAsJsonArray("axis")) : null,
                                numOr(a, "start_angle", 0.0),
                                numOr(a, "sweep_angle", 0.0));
                    }
                }
                edges.add(new TopologyInfo.EdgeInfo(
                        e.get("id").getAsInt(),
                        edgeKind(str(e, "kind")),
                        vec3(e.getAsJsonArray("start")),
                        vec3(e.getAsJsonArray("end")),
                        num(e, "length"),
                        e.has("closed") && e.get("closed").getAsBoolean(),
                        arc,
                        convexity(str(e, "convexity")),
                        intList(e.getAsJsonArray("adjacent_faces")),
                        vec3List(e.getAsJsonArray("polyline"))));
            }
        }
        final List<TopologyInfo.VertexInfo> vertices = new ArrayList<>();
        if (obj.has("vertices")) {
            for (final JsonElement element : obj.getAsJsonArray("vertices")) {
                final JsonObject v = element.getAsJsonObject();
                vertices.add(new TopologyInfo.VertexInfo(v.get("id").getAsInt(),
                        vec3(v.getAsJsonArray("position"))));
            }
        }
        return new TopologyInfo(faces, edges, vertices);
    }

    @Nullable
    private static TessellatedMesh meshOf(final JsonObject obj) {
        final double[] positions = doubleArray(obj.getAsJsonArray("positions"));
        final int[] indices = intArray(obj.getAsJsonArray("indices"));
        final double[] normals = obj.has("normals") && obj.get("normals").isJsonArray()
                ? doubleArray(obj.getAsJsonArray("normals")) : null;
        final int[] triangleFaceIds = obj.has("triangle_face_ids")
                && obj.get("triangle_face_ids").isJsonArray()
                ? intArray(obj.getAsJsonArray("triangle_face_ids")) : null;
        return new TessellatedMesh(positions, indices, normals, triangleFaceIds, null);
    }

    @Nullable
    private static MeasureInfo measureOf(final JsonObject obj) {
        final JsonObject bbox = obj.getAsJsonObject("bbox");
        Vec3 center = null;
        if (obj.has("center") && obj.get("center").isJsonArray()) {
            center = vec3(obj.getAsJsonArray("center"));
        }
        return new MeasureInfo(
                num(obj, "volume"),
                num(obj, "area"),
                new MeasureInfo.BBox(vec3(bbox.getAsJsonArray("min")),
                        vec3(bbox.getAsJsonArray("max"))),
                center, null,
                obj.has("solid_count") ? obj.get("solid_count").getAsInt() : 0);
    }

    private static TopologyInfo.FaceKind faceKind(final String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "plane" -> TopologyInfo.FaceKind.PLANE;
            case "cylinder" -> TopologyInfo.FaceKind.CYLINDER;
            case "cone" -> TopologyInfo.FaceKind.CONE;
            case "sphere" -> TopologyInfo.FaceKind.SPHERE;
            case "torus" -> TopologyInfo.FaceKind.TORUS;
            case "extrusion" -> TopologyInfo.FaceKind.EXTRUSION;
            case "revolution" -> TopologyInfo.FaceKind.REVOLUTION;
            case "bspline", "nurbs" -> TopologyInfo.FaceKind.BSPLINE;
            default -> TopologyInfo.FaceKind.OTHER;
        };
    }

    private static TopologyInfo.EdgeKind edgeKind(final String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "line" -> TopologyInfo.EdgeKind.LINE;
            case "circle" -> TopologyInfo.EdgeKind.CIRCLE;
            case "ellipse" -> TopologyInfo.EdgeKind.ELLIPSE;
            case "bspline", "nurbs" -> TopologyInfo.EdgeKind.BSPLINE;
            default -> TopologyInfo.EdgeKind.OTHER;
        };
    }

    private static TopologyInfo.Convexity convexity(final String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "convex" -> TopologyInfo.Convexity.CONVEX;
            case "concave" -> TopologyInfo.Convexity.CONCAVE;
            default -> TopologyInfo.Convexity.SMOOTH;
        };
    }

    private static String str(final JsonObject obj, final String name) {
        return obj.has(name) && !obj.get(name).isJsonNull() ? obj.get(name).getAsString() : "";
    }

    private static double num(final JsonObject obj, final String name) {
        return obj.get(name).getAsDouble();
    }

    private static double numOr(final JsonObject obj, final String name, final double fallback) {
        return obj.has(name) && !obj.get(name).isJsonNull() ? obj.get(name).getAsDouble() : fallback;
    }

    @Nullable
    private static Double nullableNum(final JsonObject obj, final String name) {
        return obj.has(name) && !obj.get(name).isJsonNull() ? obj.get(name).getAsDouble() : null;
    }

    private static JsonArray arr2(final Vec2 v) {
        final JsonArray out = new JsonArray();
        out.add(v.x());
        out.add(v.y());
        return out;
    }

    private static JsonArray arr3(final Vec3 v) {
        final JsonArray out = new JsonArray();
        out.add(v.x());
        out.add(v.y());
        out.add(v.z());
        return out;
    }

    private static Vec2 vec2(final JsonArray a) {
        return new Vec2(a.get(0).getAsDouble(), a.get(1).getAsDouble());
    }

    private static Vec3 vec3(final JsonArray a) {
        return new Vec3(a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble());
    }

    private static List<Vec3> vec3List(final JsonArray a) {
        final List<Vec3> out = new ArrayList<>();
        if (a != null) {
            for (final JsonElement element : a) {
                out.add(vec3(element.getAsJsonArray()));
            }
        }
        return out;
    }

    private static List<Integer> intList(final JsonArray a) {
        final List<Integer> out = new ArrayList<>();
        if (a != null) {
            for (final JsonElement element : a) {
                out.add(element.getAsInt());
            }
        }
        return out;
    }

    private static List<List<Integer>> listOfIntLists(final JsonArray a) {
        final List<List<Integer>> out = new ArrayList<>();
        if (a != null) {
            for (final JsonElement element : a) {
                out.add(intList(element.getAsJsonArray()));
            }
        }
        return out;
    }

    private static int[] intArray(final JsonArray a) {
        final int[] out = new int[a.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = a.get(i).getAsInt();
        }
        return out;
    }

    private static double[] doubleArray(final JsonArray a) {
        final double[] out = new double[a.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = a.get(i).getAsDouble();
        }
        return out;
    }
}
