package com.ovo.sablestopnow.geometry.eval;

import com.ovo.sablestopnow.geometry.api.TessellatedMesh;
import com.ovo.sablestopnow.geometry.api.TopologyInfo;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * S4 Java-side UV policy for backend meshes. UV stays in "blocks" units, matching the
 * legacy {@code SolidMesh} convention consumed by {@code SolidUv.applyForRender/applyTiled}.
 *
 * <p>First implementation:
 * <ul>
 *   <li>planar side faces: in-plane basis aligned with the material sketch plane normal
 *       (u follows the face, v along the extrusion normal); caps also get a harmless
 *       in-plane UV (the renderer computes cap UV from the plane projection);</li>
 *   <li>cylindrical faces with a backend axis/radius: u = radius * unwrapped angle,
 *       v = axis coordinate (matches extrusion side UV along the curve);</li>
 *   <li>everything else (cones/spheres/tori/bspline/freeform): triplanar projection based
 *       on the face normal's dominant axis, as the documented fallback.</li>
 * </ul>
 * Unwrapping is done per triangle so a triangle that crosses the atan2 seam does not
 * interpolate across the entire circumference.
 */
public final class GeometryUvPolicy {

    private GeometryUvPolicy() {
    }

    /**
     * @return per-corner uv array with length 2 * triangleCount * 3, in the same corner order
     *         as {@link GeometryOutputAdapter}; {@code null} means the mesh has no face ids.
     */
    @Nullable
    public static double[] cornerUvs(@Nullable final TessellatedMesh mesh,
                                     @Nullable final TopologyInfo topology,
                                     @Nullable final Vector3d planeOrigin,
                                     @Nullable final Vector3d planeNormal) {
        if (mesh == null || topology == null || mesh.positions() == null
                || mesh.indices() == null) {
            return null;
        }
        final int[] indices = mesh.indices();
        if (indices.length % 3 != 0) {
            return null;
        }
        final int triangles = indices.length / 3;
        final int[] faceIds = faceIds(mesh, triangles);
        if (faceIds == null) {
            return null;
        }
        final Map<Integer, TopologyInfo.FaceInfo> faces = new HashMap<>();
        for (final TopologyInfo.FaceInfo face : topology.faces()) {
            faces.put(face.id(), face);
        }
        final double[] positions = mesh.positions();
        final double[] out = new double[triangles * 6];
        final Vector3d origin = planeOrigin == null ? new Vector3d() : new Vector3d(planeOrigin);
        final Vector3d normal = planeNormal == null ? null : new Vector3d(planeNormal);
        for (int t = 0; t < triangles; t++) {
            final Vector3d[] p = new Vector3d[3];
            for (int k = 0; k < 3; k++) {
                final int vi = indices[t * 3 + k];
                p[k] = new Vector3d(positions[vi * 3], positions[vi * 3 + 1],
                        positions[vi * 3 + 2]);
            }
            final Vector3d flat = new Vector3d(p[1]).sub(p[0])
                    .cross(new Vector3d(p[2]).sub(p[0]), new Vector3d());
            if (flat.lengthSquared() > 1.0e-24) {
                flat.normalize();
            } else {
                flat.set(0, 1, 0);
            }
            final TopologyInfo.FaceInfo face = faces.get(faceIds[t]);
            final double[] uv;
            if (face != null && face.kind() == TopologyInfo.FaceKind.CYLINDER
                    && face.axis() != null && face.radius() != null
                    && face.radius() > 1.0e-12) {
                uv = cylindrical(p, face.axis(), face.radius());
            } else if (face != null && face.kind() == TopologyInfo.FaceKind.TORUS
                    && face.axis() != null && face.radius() != null
                    && face.majorRadius() != null) {
                uv = torus(p, face.axis(), face.radius(), face.majorRadius());
            } else if (face != null && face.kind() == TopologyInfo.FaceKind.CONE
                    && face.axis() != null) {
                uv = cone(p, face.axis());
            } else if (face != null && face.kind() == TopologyInfo.FaceKind.SPHERE
                    && face.axis() != null && face.radius() != null) {
                uv = sphere(p, face.axis(), face.radius());
            } else if (face != null && face.planar() && face.plane() != null) {
                uv = planar(p, vec(face.plane().normal()), normal, origin);
            } else {
                uv = triplanar(p, face != null && face.plane() != null
                        ? vec(face.plane().normal()) : flat);
            }
            System.arraycopy(uv, 0, out, t * 6, 6);
        }
        return out;
    }

    @Nullable
    private static int[] faceIds(final TessellatedMesh mesh, final int triangles) {
        final int[] ids = mesh.triangleFaceIds();
        if (ids != null && ids.length == triangles) {
            return ids;
        }
        final List<TessellatedMesh.FaceRange> ranges = mesh.faceRanges();
        if (ranges == null || ranges.isEmpty()) {
            return null;
        }
        final int[] out = new int[triangles];
        Arrays.fill(out, Integer.MIN_VALUE);
        for (final TessellatedMesh.FaceRange range : ranges) {
            final int end = Math.min(triangles, range.triangleStart() + range.triangleCount());
            for (int t = Math.max(0, range.triangleStart()); t < end; t++) {
                out[t] = range.faceId();
            }
        }
        return out;
    }

    private static double[] planar(final Vector3d[] p, final Vector3d faceNormalIn,
                                   @Nullable final Vector3d planeNormal,
                                   final Vector3d origin) {
        final Vector3d faceNormal = new Vector3d(faceNormalIn);
        if (faceNormal.lengthSquared() > 1.0e-24) {
            faceNormal.normalize();
        } else {
            faceNormal.set(0, 1, 0);
        }
        final Vector3d uDir = new Vector3d();
        final Vector3d vDir = new Vector3d();
        boolean aligned = false;
        if (planeNormal != null) {
            final double d = faceNormal.dot(planeNormal);
            if (Math.abs(d) < 0.95) {
                vDir.set(planeNormal).fma(-d, faceNormal);
                if (vDir.lengthSquared() > 1.0e-24) {
                    vDir.normalize();
                    vDir.cross(faceNormal, uDir).normalize();
                    aligned = true;
                }
            }
        }
        if (!aligned) {
            final Vector3d ref = Math.abs(faceNormal.y) > 0.9
                    ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0);
            new Vector3d(faceNormal).cross(ref, uDir).normalize();
            new Vector3d(faceNormal).cross(uDir, vDir).normalize();
        }
        final double[] uv = new double[6];
        for (int k = 0; k < 3; k++) {
            final Vector3d rel = new Vector3d(p[k]).sub(origin);
            uv[k * 2] = rel.dot(uDir);
            uv[k * 2 + 1] = rel.dot(vDir);
        }
        return uv;
    }

    private static double[] cylindrical(final Vector3d[] p, final TopologyInfo.AxisRef axis,
                                        final double radius) {
        final Vector3d o = vec(axis.origin());
        final Vector3d d = vec(axis.direction());
        if (d.lengthSquared() < 1.0e-24) {
            return triplanar(p, new Vector3d(0, 1, 0));
        }
        d.normalize();
        final Vector3d ref = Math.abs(d.y) > 0.9 ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0);
        final Vector3d e1 = new Vector3d(d).cross(ref).normalize();
        final Vector3d e2 = new Vector3d(d).cross(e1).normalize();
        final double[] angle = new double[3];
        final double[] height = new double[3];
        for (int k = 0; k < 3; k++) {
            final Vector3d rel = new Vector3d(p[k]).sub(o);
            final double z = rel.dot(d);
            final Vector3d radial = new Vector3d(rel).fma(-z, d);
            angle[k] = Math.atan2(radial.dot(e2), radial.dot(e1));
            height[k] = z;
        }
        // Keep each triangle within ±pi of its first corner so seam-crossing triangles do not
        // interpolate across the whole circumference.
        for (int k = 1; k < 3; k++) {
            while (angle[k] - angle[0] > Math.PI) {
                angle[k] -= 2.0 * Math.PI;
            }
            while (angle[k] - angle[0] < -Math.PI) {
                angle[k] += 2.0 * Math.PI;
            }
        }
        final double[] uv = new double[6];
        for (int k = 0; k < 3; k++) {
            uv[k * 2] = radius * angle[k];
            uv[k * 2 + 1] = height[k];
        }
        return uv;
    }

    private static double[] cone(final Vector3d[] p, final TopologyInfo.AxisRef axis) {
        final AxisFrame f = frame(axis);
        if (f == null) {
            return triplanar(p, new Vector3d(0, 1, 0));
        }
        final double[] angle = new double[3];
        final double[] height = new double[3];
        final double[] radial = new double[3];
        for (int k = 0; k < 3; k++) {
            final Vector3d rel = new Vector3d(p[k]).sub(f.origin);
            final double z = rel.dot(f.d);
            final Vector3d offAxis = new Vector3d(rel).fma(-z, f.d);
            radial[k] = offAxis.length();
            angle[k] = Math.atan2(offAxis.dot(f.e2), offAxis.dot(f.e1));
            height[k] = z;
        }
        unwrap(angle);
        final double[] uv = new double[6];
        for (int k = 0; k < 3; k++) {
            uv[k * 2] = radial[k] * angle[k];
            uv[k * 2 + 1] = height[k];
        }
        return uv;
    }

    private static double[] sphere(final Vector3d[] p, final TopologyInfo.AxisRef axis,
                                   final double radius) {
        final AxisFrame f = frame(axis);
        if (f == null) {
            return triplanar(p, new Vector3d(0, 1, 0));
        }
        final double[] angle = new double[3];
        final double[] latitude = new double[3];
        for (int k = 0; k < 3; k++) {
            final Vector3d rel = new Vector3d(p[k]).sub(f.origin);
            final double z = rel.dot(f.d);
            final Vector3d offAxis = new Vector3d(rel).fma(-z, f.d);
            angle[k] = Math.atan2(offAxis.dot(f.e2), offAxis.dot(f.e1));
            latitude[k] = Math.atan2(z, offAxis.length());
        }
        unwrap(angle);
        final double[] uv = new double[6];
        for (int k = 0; k < 3; k++) {
            uv[k * 2] = radius * angle[k];
            uv[k * 2 + 1] = radius * latitude[k];
        }
        return uv;
    }

    private static double[] torus(final Vector3d[] p, final TopologyInfo.AxisRef axis,
                                  final double minorRadius, final double majorRadius) {
        final AxisFrame f = frame(axis);
        if (f == null) {
            return triplanar(p, new Vector3d(0, 1, 0));
        }
        final double[] angle = new double[3];
        final double[] tube = new double[3];
        for (int k = 0; k < 3; k++) {
            final Vector3d rel = new Vector3d(p[k]).sub(f.origin);
            final double z = rel.dot(f.d);
            final Vector3d offAxis = new Vector3d(rel).fma(-z, f.d);
            angle[k] = Math.atan2(offAxis.dot(f.e2), offAxis.dot(f.e1));
            tube[k] = Math.atan2(z, offAxis.length() - majorRadius);
        }
        unwrap(angle);
        unwrap(tube);
        final double[] uv = new double[6];
        for (int k = 0; k < 3; k++) {
            uv[k * 2] = majorRadius * angle[k];
            uv[k * 2 + 1] = minorRadius * tube[k];
        }
        return uv;
    }

    private static final class AxisFrame {
        final Vector3d origin;
        final Vector3d d;
        final Vector3d e1;
        final Vector3d e2;

        AxisFrame(final Vector3d origin, final Vector3d d, final Vector3d e1,
                  final Vector3d e2) {
            this.origin = origin;
            this.d = d;
            this.e1 = e1;
            this.e2 = e2;
        }
    }

    @Nullable
    private static AxisFrame frame(final TopologyInfo.AxisRef axis) {
        final Vector3d d = vec(axis.direction());
        if (d.lengthSquared() < 1.0e-24) {
            return null;
        }
        d.normalize();
        final Vector3d ref = Math.abs(d.y) > 0.9 ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0);
        final Vector3d e1 = new Vector3d(d).cross(ref).normalize();
        final Vector3d e2 = new Vector3d(d).cross(e1).normalize();
        return new AxisFrame(vec(axis.origin()), d, e1, e2);
    }

    private static void unwrap(final double[] angle) {
        for (int k = 1; k < 3; k++) {
            while (angle[k] - angle[0] > Math.PI) {
                angle[k] -= 2.0 * Math.PI;
            }
            while (angle[k] - angle[0] < -Math.PI) {
                angle[k] += 2.0 * Math.PI;
            }
        }
    }

    private static double[] triplanar(final Vector3d[] p, final Vector3d normal) {
        final double ax = Math.abs(normal.x);
        final double ay = Math.abs(normal.y);
        final double az = Math.abs(normal.z);
        final double[] uv = new double[6];
        for (int k = 0; k < 3; k++) {
            if (ay >= ax && ay >= az) {
                uv[k * 2] = p[k].x;
                uv[k * 2 + 1] = p[k].z;
            } else if (ax >= az) {
                uv[k * 2] = p[k].z;
                uv[k * 2 + 1] = p[k].y;
            } else {
                uv[k * 2] = p[k].x;
                uv[k * 2 + 1] = p[k].y;
            }
        }
        return uv;
    }

    private static Vector3d vec(final com.ovo.sablestopnow.geometry.api.Vec3 v) {
        return new Vector3d(v.x(), v.y(), v.z());
    }
}
