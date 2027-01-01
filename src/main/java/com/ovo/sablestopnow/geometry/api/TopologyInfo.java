package com.ovo.sablestopnow.geometry.api;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 一次 bake 结果内的精确拓扑。面/棱/顶点 id 只在这一份结果内有效，
 * 绝不能写入存档或跨重建复用。
 */
public record TopologyInfo(List<FaceInfo> faces, List<EdgeInfo> edges,
                           List<VertexInfo> vertices) {

    public enum FaceKind {
        PLANE, CYLINDER, CONE, SPHERE, TORUS, EXTRUSION, REVOLUTION, BSPLINE, OTHER
    }

    public enum EdgeKind {
        LINE, CIRCLE, ELLIPSE, BSPLINE, OTHER
    }

    public enum Convexity {
        CONVEX, CONCAVE, SMOOTH
    }

    public record PlaneRef(Vec3 point, Vec3 normal) {
    }

    public record AxisRef(Vec3 origin, Vec3 direction) {
    }

    public record ArcRef(Vec3 center, double radius, @Nullable Vec3 axis,
                         double startAngleRad, double sweepAngleRad) {
    }

    public record VertexInfo(int id, Vec3 position) {
    }

    public record FaceInfo(int id, FaceKind kind, double area, Vec3 interiorPoint,
                           boolean planar, @Nullable PlaneRef plane, @Nullable AxisRef axis,
                           @Nullable Double radius, @Nullable Double majorRadius,
                           @Nullable Double coneAngleDeg, List<Integer> outerLoop,
                           List<List<Integer>> innerLoops) {

        public FaceInfo {
            outerLoop = List.copyOf(outerLoop);
            final List<List<Integer>> copy = new ArrayList<>(innerLoops.size());
            for (final List<Integer> loop : innerLoops) {
                copy.add(List.copyOf(loop));
            }
            innerLoops = List.copyOf(copy);
        }
    }

    public record EdgeInfo(int id, EdgeKind kind, Vec3 start, Vec3 end, double length,
                           boolean closed, @Nullable ArcRef arc, Convexity convexity,
                           List<Integer> adjacentFaces, List<Vec3> polyline) {

        public EdgeInfo {
            adjacentFaces = List.copyOf(adjacentFaces);
            polyline = List.copyOf(polyline);
        }
    }

    public TopologyInfo {
        faces = List.copyOf(faces);
        edges = List.copyOf(edges);
        vertices = List.copyOf(vertices);
    }
}
