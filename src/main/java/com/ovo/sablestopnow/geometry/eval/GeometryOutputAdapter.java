package com.ovo.sablestopnow.geometry.eval;

import com.ovo.sablestopnow.geometry.api.MeasureInfo;
import com.ovo.sablestopnow.geometry.api.TessellatedMesh;
import com.ovo.sablestopnow.geometry.api.TopologyInfo;
import com.ovo.sablestopnow.sketch.Features;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 内核输出 → 现有前端结构的适配器。
 *
 * <p>网格使用逐角法线：{@link TessellatedMesh#normals()} 非空时按三角形角展开为
 * {@link SolidMesh.Vertex}，避免把硬边法线平均掉。UV 暂留 0，由 S4 的 Java 侧
 * UV 策略填充。拓扑面/棱直接映射为 {@link Features.Graph}，旧网格重建仅作为
 * legacy/S4 的回退路径。
 */
public final class GeometryOutputAdapter {

    private GeometryOutputAdapter() {
    }

    /**
     * 把内核的索引三角网格转成现有渲染网格。每个三角形角展开为一个顶点，
     * 以保留逐角法线；坐标/索引约定不变。
     */
    public static SolidMesh.Mesh toMesh(@Nullable final TessellatedMesh mesh) {
        return toMeshInternal(mesh, null);
    }

    /**
     * S4 UV 版本：按后端拓扑面语义生成 SIDE 面使用的方块单位 UV（平面/圆柱/三平面兜底），
     * 封盖面的 UV 仍由渲染侧按 planeNormal 投影处理。没有面 id 时退回全 0。
     */
    public static SolidMesh.Mesh toMesh(@Nullable final TessellatedMesh mesh,
                                        @Nullable final TopologyInfo topology,
                                        @Nullable final Vector3d planeOrigin,
                                        @Nullable final Vector3d planeNormal) {
        return toMeshInternal(mesh, GeometryUvPolicy.cornerUvs(
                mesh, topology, planeOrigin, planeNormal));
    }

    private static SolidMesh.Mesh toMeshInternal(@Nullable final TessellatedMesh mesh,
                                                 @Nullable final double[] uvs) {
        if (mesh == null) {
            return new SolidMesh.Mesh(List.of(), new int[0]);
        }
        final double[] positions = mesh.positions();
        final int[] indices = mesh.indices();
        if (positions == null || positions.length % 3 != 0) {
            throw new IllegalArgumentException("positions length must be a multiple of 3");
        }
        if (indices == null || indices.length % 3 != 0) {
            throw new IllegalArgumentException("indices length must be a multiple of 3");
        }
        final int vertexCount = positions.length / 3;
        final int triangles = indices.length / 3;
        final double[] normals = mesh.normals();
        if (normals != null && normals.length != triangles * 9) {
            throw new IllegalArgumentException("normals length must be 9 * triangleCount");
        }
        final List<SolidMesh.Vertex> out = new ArrayList<>(triangles * 3);
        final int[] outIndices = new int[triangles * 3];
        for (int t = 0; t < triangles; t++) {
            final int i0 = indices[t * 3];
            final int i1 = indices[t * 3 + 1];
            final int i2 = indices[t * 3 + 2];
            if (i0 < 0 || i1 < 0 || i2 < 0 || i0 >= vertexCount || i1 >= vertexCount
                    || i2 >= vertexCount) {
                throw new IllegalArgumentException("index out of range at triangle " + t);
            }
            final Vector3d a = position(positions, i0);
            final Vector3d b = position(positions, i1);
            final Vector3d c = position(positions, i2);
            final Vector3d flat = new Vector3d(b).sub(a).cross(new Vector3d(c).sub(a));
            if (flat.lengthSquared() > 1.0e-24) {
                flat.normalize();
            } else {
                flat.set(0, 1, 0);
            }
            for (int k = 0; k < 3; k++) {
                final int vi = indices[t * 3 + k];
                final Vector3d pos = position(positions, vi);
                final Vector3d n = normals != null
                        ? new Vector3d(normals[t * 9 + k * 3], normals[t * 9 + k * 3 + 1],
                                normals[t * 9 + k * 3 + 2])
                        : flat;
                if (n.lengthSquared() > 1.0e-24) {
                    n.normalize();
                }
                final int corner = t * 3 + k;
                final double u = uvs != null && corner * 2 + 1 < uvs.length
                        ? uvs[corner * 2] : 0.0;
                final double v = uvs != null && corner * 2 + 1 < uvs.length
                        ? uvs[corner * 2 + 1] : 0.0;
                out.add(new SolidMesh.Vertex(pos, n, u, v));
                outIndices[corner] = corner;
            }
        }
        return new SolidMesh.Mesh(List.copyOf(out), outIndices);
    }

    /**
     * 由后端拓扑与逐三角面网格构造 {@link Features.Graph}。
     * 没有拓扑或网格时返回空图；平面面才生成参考线段（与旧路径语义一致）。
     */
    public static Features.Graph toGraph(@Nullable final UUID solidId,
                                         @Nullable final TopologyInfo topology,
                                         @Nullable final TessellatedMesh mesh) {
        if (topology == null) {
            return new Features.Graph(solidId, List.of(), List.of(), List.of());
        }
        final Map<Integer, List<Vector3d[]>> trianglesByFace = trianglesByFace(mesh);
        final Map<Integer, TopologyInfo.EdgeInfo> edgeById = new HashMap<>();
        for (final TopologyInfo.EdgeInfo edge : topology.edges()) {
            edgeById.put(edge.id(), edge);
        }
        final List<Features.Face> faces = new ArrayList<>(topology.faces().size());
        for (final TopologyInfo.FaceInfo face : topology.faces()) {
            final List<Vector3d[]> tris = trianglesByFace.getOrDefault(face.id(), List.of());
            final Vector3d normal = faceNormal(face, tris);
            final Vector3d origin = new Vector3d(face.interiorPoint().x(),
                    face.interiorPoint().y(), face.interiorPoint().z());
            final List<double[]> segments = face.planar()
                    ? segmentsOf(face, edgeById) : List.of();
            faces.add(new Features.Face(face.id(),
                    face.planar() ? Features.Kind.PLANAR : Features.Kind.CURVED,
                    origin, normal, tris, segments, face.area()));
        }
        final List<Vector3d[]> edges = new ArrayList<>();
        for (final TopologyInfo.EdgeInfo edge : topology.edges()) {
            final List<Vector3d> polyline = polylineOf(edge);
            for (int i = 1; i < polyline.size(); i++) {
                edges.add(new Vector3d[] {new Vector3d(polyline.get(i - 1)),
                        new Vector3d(polyline.get(i))});
            }
        }
        final List<Vector3d> vertices = new ArrayList<>(topology.vertices().size());
        for (final TopologyInfo.VertexInfo vertex : topology.vertices()) {
            vertices.add(new Vector3d(vertex.position().x(), vertex.position().y(),
                    vertex.position().z()));
        }
        return new Features.Graph(solidId, List.copyOf(faces), List.copyOf(edges),
                List.copyOf(vertices));
    }

    private static Vector3d position(final double[] positions, final int vertex) {
        return new Vector3d(positions[vertex * 3], positions[vertex * 3 + 1],
                positions[vertex * 3 + 2]);
    }

    private static Map<Integer, List<Vector3d[]>> trianglesByFace(
            @Nullable final TessellatedMesh mesh) {
        final Map<Integer, List<Vector3d[]>> out = new HashMap<>();
        if (mesh == null || mesh.positions() == null || mesh.indices() == null) {
            return out;
        }
        final double[] p = mesh.positions();
        final int[] idx = mesh.indices();
        final int triangles = idx.length / 3;
        if (p.length % 3 != 0 || idx.length % 3 != 0) {
            return out;
        }
        final int[] ids = mesh.triangleFaceIds();
        final List<TessellatedMesh.FaceRange> ranges = mesh.faceRanges();
        if (ids == null && (ranges == null || ranges.isEmpty())) {
            return out;
        }
        for (int t = 0; t < triangles; t++) {
            int faceId = ids != null ? ids[t] : Integer.MIN_VALUE;
            if (faceId == Integer.MIN_VALUE) {
                for (final TessellatedMesh.FaceRange range : ranges) {
                    if (t >= range.triangleStart()
                            && t < range.triangleStart() + range.triangleCount()) {
                        faceId = range.faceId();
                        break;
                    }
                }
            }
            if (faceId == Integer.MIN_VALUE) {
                continue;
            }
            final int i0 = idx[t * 3];
            final int i1 = idx[t * 3 + 1];
            final int i2 = idx[t * 3 + 2];
            if (i0 < 0 || i1 < 0 || i2 < 0 || i0 * 3 + 2 >= p.length
                    || i1 * 3 + 2 >= p.length || i2 * 3 + 2 >= p.length) {
                continue;
            }
            out.computeIfAbsent(faceId, k -> new ArrayList<>()).add(new Vector3d[] {
                    position(p, i0), position(p, i1), position(p, i2)});
        }
        return out;
    }

    private static Vector3d faceNormal(final TopologyInfo.FaceInfo face,
                                       final List<Vector3d[]> triangles) {
        if (face.plane() != null) {
            final Vector3d n = new Vector3d(face.plane().normal().x(),
                    face.plane().normal().y(), face.plane().normal().z());
            if (n.lengthSquared() > 1.0e-24) {
                return n.normalize();
            }
        }
        final Vector3d sum = new Vector3d();
        for (final Vector3d[] tri : triangles) {
            if (tri == null || tri.length < 3) {
                continue;
            }
            final Vector3d n = new Vector3d(tri[1]).sub(tri[0])
                    .cross(new Vector3d(tri[2]).sub(tri[0]));
            sum.add(n);
        }
        return sum.lengthSquared() > 1.0e-24 ? sum.normalize() : new Vector3d(0, 1, 0);
    }

    private static List<Vector3d> polylineOf(final TopologyInfo.EdgeInfo edge) {
        if (edge.polyline() != null && !edge.polyline().isEmpty()) {
            final List<Vector3d> out = new ArrayList<>(edge.polyline().size());
            for (final com.ovo.sablestopnow.geometry.api.Vec3 p : edge.polyline()) {
                out.add(new Vector3d(p.x(), p.y(), p.z()));
            }
            return out;
        }
        final List<Vector3d> out = new ArrayList<>(2);
        out.add(new Vector3d(edge.start().x(), edge.start().y(), edge.start().z()));
        out.add(new Vector3d(edge.end().x(), edge.end().y(), edge.end().z()));
        return out;
    }

    private static List<double[]> segmentsOf(final TopologyInfo.FaceInfo face,
                                             final Map<Integer, TopologyInfo.EdgeInfo> edgeById) {
        final List<double[]> out = new ArrayList<>();
        addLoopSegments(face.outerLoop(), edgeById, out);
        for (final List<Integer> loop : face.innerLoops()) {
            addLoopSegments(loop, edgeById, out);
        }
        return List.copyOf(out);
    }

    private static void addLoopSegments(final List<Integer> loop,
                                        final Map<Integer, TopologyInfo.EdgeInfo> edgeById,
                                        final List<double[]> out) {
        for (final int id : loop) {
            final TopologyInfo.EdgeInfo edge = edgeById.get(id);
            if (edge == null) {
                continue;
            }
            final List<Vector3d> line = polylineOf(edge);
            for (int i = 1; i < line.size(); i++) {
                final Vector3d a = line.get(i - 1);
                final Vector3d b = line.get(i);
                out.add(new double[] {a.x, a.y, a.z, b.x, b.y, b.z});
            }
        }
    }
}
