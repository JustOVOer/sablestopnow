package com.ovo.sablestopnow.anim;

import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 三角面级**模型组**标注（设计文档方案 B）。
 *
 * <p>把某个 body 的全部 `Placed.mesh()` 按“共享焊接顶点”求连通分量；
 * 每个分量给出：指纹（用于失效检测）、包围盒、质心、贡献特征。
 * 同时为每个 `Placed` 产出：
 * <ul>
 *   <li>{@code faceComponent}：按 `SolidUv.applyTiled/applyForRender` 的面序；</li>
 *   <li>{@code edgeComponent}：线框每段中点最近的三角形所在分量；</li>
 *   <li>一个三角形质心网格：CTM 边框 strip 的点查询用。</li>
 * </ul>
 *
 * <p>纯几何（只依赖 JOML + {@link Solid.Placed}），可离线验证。
 */
public final class ModelGroups {

    /** 顶点焊接精度（与 Features 的 quant 同口径）。 */
    private static final double WELD = 1.0e-4;
    /** 线框/边框查最近三角形的网格尺寸。 */
    private static final double CELL = 0.5;

    private ModelGroups() {
    }

    // ================================================================
    // 数据结构
    // ================================================================

    /** 一个连通分量。 */
    public record Component(int id, long fingerprint, int tris, double[] bbox,
                            double[] centroid, List<UUID> featureIds) {

        public Component {
            bbox = bbox == null ? new double[6] : bbox.clone();
            centroid = centroid == null ? new double[3] : centroid.clone();
            featureIds = featureIds == null ? List.of() : List.copyOf(featureIds);
        }

        @Override
        public double[] bbox() {
            return this.bbox.clone();
        }

        @Override
        public double[] centroid() {
            return this.centroid.clone();
        }
    }

    /** 一个 body 的标注结果。 */
    public static final class Body {
        private final List<Component> components;
        private final Map<Long, Integer> byFingerprint;
        private final IdentityHashMap<Solid.Placed, int[]> faceComponent;
        private final IdentityHashMap<Solid.Placed, int[]> edgeComponent;
        private final IdentityHashMap<Solid.Placed, Grid> grids;
        private final long millis;

        private Body(final List<Component> components, final Map<Long, Integer> byFingerprint,
                     final IdentityHashMap<Solid.Placed, int[]> faceComponent,
                     final IdentityHashMap<Solid.Placed, int[]> edgeComponent,
                     final IdentityHashMap<Solid.Placed, Grid> grids, final long millis) {
            this.components = List.copyOf(components);
            this.byFingerprint = Map.copyOf(byFingerprint);
            this.faceComponent = faceComponent;
            this.edgeComponent = edgeComponent;
            this.grids = grids;
            this.millis = millis;
        }

        public List<Component> components() {
            return this.components;
        }

        public int componentCount() {
            return this.components.size();
        }

        public long millis() {
            return this.millis;
        }

        /** 渲染面序号 → 分量 id（-1 = 无）。 */
        public int componentOfFace(final Solid.Placed placed, final int faceIndex) {
            final int[] map = this.faceComponent.get(placed);
            return map == null || faceIndex < 0 || faceIndex >= map.length ? -1 : map[faceIndex];
        }

        /** 线框段序号 → 分量 id（-1 = 无）。 */
        public int componentOfEdge(final Solid.Placed placed, final int edgeIndex) {
            final int[] map = this.edgeComponent.get(placed);
            return map == null || edgeIndex < 0 || edgeIndex >= map.length ? -1 : map[edgeIndex];
        }

        /** 某个局部点最近三角形所在的分量（-1 = 无）。 */
        public int componentOfPoint(final Solid.Placed placed, final Vector3d point) {
            final Grid grid = this.grids.get(placed);
            return grid == null ? -1 : grid.nearest(point);
        }

        /**
         * 把持久化的组引用匹配到当前分量。
         *
         * @return 与 refs 等长的数组；-1 = 该组已失效
         */
        public int[] match(final List<AnimGroupRef> refs) {
            if (refs == null || refs.isEmpty()) {
                return new int[0];
            }
            final int[] out = new int[refs.size()];
            for (int i = 0; i < refs.size(); i++) {
                final AnimGroupRef ref = refs.get(i);
                final Integer id = this.byFingerprint.get(ref.fingerprint());
                if (id == null) {
                    out[i] = -1;
                    continue;
                }
                final Component component = this.components.get(id);
                // 指纹已含 tris/bbox，这里再校验一次，防哈希碰撞
                out[i] = component.tris() == ref.tris() && sameBBox(component.bbox(), ref.bbox())
                        ? id : -1;
            }
            return out;
        }

        /** 这些分量合并后的包围盒中心。 */
        public double[] pivotOf(final int[] componentIds) {
            double minX = Double.POSITIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY;
            double minZ = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY;
            double maxY = Double.NEGATIVE_INFINITY;
            double maxZ = Double.NEGATIVE_INFINITY;
            boolean any = false;
            for (final int id : componentIds) {
                if (id < 0 || id >= this.components.size()) {
                    continue;
                }
                final double[] b = this.components.get(id).bbox();
                minX = Math.min(minX, b[0]);
                minY = Math.min(minY, b[1]);
                minZ = Math.min(minZ, b[2]);
                maxX = Math.max(maxX, b[3]);
                maxY = Math.max(maxY, b[4]);
                maxZ = Math.max(maxZ, b[5]);
                any = true;
            }
            return any ? new double[] {(minX + maxX) * 0.5, (minY + maxY) * 0.5,
                    (minZ + maxZ) * 0.5} : new double[] {0, 0, 0};
        }

        private static boolean sameBBox(final double[] a, final double[] b) {
            if (a == null || b == null || a.length < 6 || b.length < 6) {
                return false;
            }
            for (int i = 0; i < 6; i++) {
                if (quant(a[i]) != quant(b[i])) {
                    return false;
                }
            }
            return true;
        }
    }

    // ================================================================
    // 标注
    // ================================================================

    /**
     * 分组缓存：键是 {@code SolidClientState.placedOfBody} 返回的**列表实例**。
     * 几何不变时实例不变 ⇒ 直接复用；几何一变就是新实例 ⇒ 自动重算。
     */
    private static final IdentityHashMap<List<Solid.Placed>, Body> CACHE =
            new IdentityHashMap<>();

    /** 取（必要时构建）某个 body 的分组。 */
    public static synchronized Body cached(final List<Solid.Placed> source) {
        if (source == null) {
            return build(List.of());
        }
        Body body = CACHE.get(source);
        if (body == null) {
            body = build(source);
            if (CACHE.size() > 8) {
                CACHE.clear();
            }
            CACHE.put(source, body);
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[anim-group] placed={} comps={} ms={}",
                    source.size(), body.componentCount(), body.millis());
        }
        return body;
    }

    /** 标注一个 body 的全部 `Placed`（调用方负责缓存）。 */
    public static Body build(final List<Solid.Placed> placedList) {
        final long t0 = System.nanoTime();
        final List<Solid.Placed> placed = placedList == null ? List.of() : placedList;

        // 1) 收集三角形（每个三角形 3 个顶点位置 + 所属 Placed + 面序号）
        final List<Vector3d> verts = new ArrayList<>();
        final List<UUID> triFeature = new ArrayList<>();
        final List<Solid.Placed> triPlaced = new ArrayList<>();
        final List<Integer> triFace = new ArrayList<>();
        final IdentityHashMap<Solid.Placed, int[]> faceComponent =
                new IdentityHashMap<>();
        final IdentityHashMap<Solid.Placed, Grid> grids = new IdentityHashMap<>();

        for (final Solid.Placed p : placed) {
            if (p == null) {
                continue;
            }
            final SolidMesh.Mesh mesh = p.mesh();
            if (mesh == null || mesh.isEmpty()) {
                faceComponent.put(p, new int[0]);
                continue;
            }
            final int[] idx = mesh.indices();
            final List<SolidMesh.Vertex> vertices = mesh.vertices();
            int i = 0;
            int face = 0;
            while (i + 2 < idx.length) {
                final boolean quad = i + 5 < idx.length
                        && idx[i] == idx[i + 3] && idx[i + 2] == idx[i + 4];
                final int a = idx[i];
                final int b = idx[i + 1];
                final int c = idx[i + 2];
                final int d = quad ? idx[i + 5] : idx[i + 2];
                // 两个三角形（三角形面时第二个退化）
                addTriangle(verts, triFeature, triPlaced, triFace, p, face,
                        vertices.get(a).position(), vertices.get(b).position(),
                        vertices.get(c).position());
                if (quad) {
                    addTriangle(verts, triFeature, triPlaced, triFace, p, face,
                            vertices.get(a).position(), vertices.get(c).position(),
                            vertices.get(d).position());
                }
                i += quad ? 6 : 3;
                face++;
            }
            final int[] map = new int[face];
            Arrays.fill(map, -1);
            faceComponent.put(p, map);
        }

        final int triCount = triFace.size();
        if (triCount == 0) {
            return new Body(List.of(), Map.of(), faceComponent, new IdentityHashMap<>(),
                    new IdentityHashMap<>(), (System.nanoTime() - t0) / 1_000_000L);
        }

        // 2) 顶点焊接 + 并查集
        final int[] parent = new int[triCount];
        for (int t = 0; t < triCount; t++) {
            parent[t] = t;
        }
        final Map<Key, Integer> owner = new HashMap<>(triCount * 3);
        for (int t = 0; t < triCount; t++) {
            for (int k = 0; k < 3; k++) {
                final Key key = Key.of(verts.get(t * 3 + k));
                final Integer first = owner.putIfAbsent(key, t);
                if (first != null) {
                    union(parent, t, first);
                }
            }
        }

        // 3) 按根聚合：tris/bbox/面积加权质心/质心哈希/特征
        final Map<Integer, Integer> rootToIndex = new HashMap<>();
        final List<MutableComponent> comps = new ArrayList<>();
        for (int t = 0; t < triCount; t++) {
            final int root = find(parent, t);
            int index = rootToIndex.computeIfAbsent(root, k -> {
                comps.add(new MutableComponent());
                return comps.size() - 1;
            });
            final MutableComponent comp = comps.get(index);
            final Vector3d p0 = verts.get(t * 3);
            final Vector3d p1 = verts.get(t * 3 + 1);
            final Vector3d p2 = verts.get(t * 3 + 2);
            comp.add(p0, p1, p2);
            comp.features.add(triFeature.get(t));
            // 面序号 → 分量（同一面两个三角形，后写覆盖同一个根，无副作用）
            final Solid.Placed p = triPlaced.get(t);
            final int[] map = faceComponent.get(p);
            final int face = triFace.get(t);
            if (map != null && face >= 0 && face < map.length) {
                map[face] = index;
            }
        }

        // 4) 生成 Component + 指纹
        final List<Component> components = new ArrayList<>(comps.size());
        final Map<Long, Integer> byFingerprint = new HashMap<>();
        for (int i = 0; i < comps.size(); i++) {
            final MutableComponent m = comps.get(i);
            final long fingerprint = m.fingerprint();
            final Component component = new Component(i, fingerprint, m.tris,
                    m.bbox(), m.centroid(), new ArrayList<>(m.features));
            components.add(component);
            byFingerprint.putIfAbsent(fingerprint, i);
        }

        // 5) 每个 Placed 的三角形质心网格（线框/边框查最近分量）
        for (final Solid.Placed p : placed) {
            if (p == null || p.mesh() == null || p.mesh().isEmpty()) {
                continue;
            }
            final Grid grid = new Grid();
            for (int t = 0; t < triCount; t++) {
                if (triPlaced.get(t) != p) {
                    continue;
                }
                final int root = find(parent, t);
                final int index = rootToIndex.getOrDefault(root, -1);
                if (index < 0) {
                    continue;
                }
                final Vector3d c = new Vector3d(verts.get(t * 3)).add(verts.get(t * 3 + 1))
                        .add(verts.get(t * 3 + 2)).mul(1.0 / 3.0);
                grid.add(c, index);
            }
            grids.put(p, grid);
        }

        // 6) 线框段：中点查最近分量
        final IdentityHashMap<Solid.Placed, int[]> edgeComponent = new IdentityHashMap<>();
        for (final Solid.Placed p : placed) {
            if (p == null) {
                continue;
            }
            final List<Vector3d[]> edges = p.edges();
            final int[] map = new int[edges == null ? 0 : edges.size()];
            final Grid grid = grids.get(p);
            for (int e = 0; e < map.length; e++) {
                final Vector3d[] seg = edges.get(e);
                map[e] = grid == null || seg == null || seg.length < 2 ? -1
                        : grid.nearest(new Vector3d(seg[0]).add(seg[1]).mul(0.5));
            }
            edgeComponent.put(p, map);
        }

        return new Body(components, byFingerprint, faceComponent, edgeComponent, grids,
                (System.nanoTime() - t0) / 1_000_000L);
    }

    private static void addTriangle(final List<Vector3d> verts, final List<UUID> triFeature,
                                    final List<Solid.Placed> triPlaced, final List<Integer> triFace,
                                    final Solid.Placed placed, final int face,
                                    final Vector3d a, final Vector3d b, final Vector3d c) {
        // 退化三角形（第四点重复）跳过：它没有面积，不该影响连通性
        if (new Vector3d(b).sub(a).cross(new Vector3d(c).sub(a)).lengthSquared() < 1.0e-20) {
            return;
        }
        final int index = triFace.size();
        verts.add(new Vector3d(a));
        verts.add(new Vector3d(b));
        verts.add(new Vector3d(c));
        triFeature.add(placed.solid().id());
        triPlaced.add(placed);
        triFace.add(face);
    }

    // ================================================================
    // 并查集
    // ================================================================

    private static int find(final int[] parent, final int x) {
        int root = x;
        while (parent[root] != root) {
            root = parent[root];
        }
        int cur = x;
        while (parent[cur] != cur) {
            final int next = parent[cur];
            parent[cur] = root;
            cur = next;
        }
        return root;
    }

    private static void union(final int[] parent, final int a, final int b) {
        final int ra = find(parent, a);
        final int rb = find(parent, b);
        if (ra != rb) {
            parent[rb] = ra;
        }
    }

    // ================================================================
    // 组件累加
    // ================================================================

    private static final class MutableComponent {
        private int tris;
        private double minX = Double.POSITIVE_INFINITY;
        private double minY = Double.POSITIVE_INFINITY;
        private double minZ = Double.POSITIVE_INFINITY;
        private double maxX = Double.NEGATIVE_INFINITY;
        private double maxY = Double.NEGATIVE_INFINITY;
        private double maxZ = Double.NEGATIVE_INFINITY;
        private double area;
        private double cx;
        private double cy;
        private double cz;
        private final Set<UUID> features = new LinkedHashSet<>();
        private final List<Long> centroids = new ArrayList<>();

        void add(final Vector3d a, final Vector3d b, final Vector3d c) {
            this.tris++;
            this.minX = Math.min(this.minX, Math.min(a.x, Math.min(b.x, c.x)));
            this.minY = Math.min(this.minY, Math.min(a.y, Math.min(b.y, c.y)));
            this.minZ = Math.min(this.minZ, Math.min(a.z, Math.min(b.z, c.z)));
            this.maxX = Math.max(this.maxX, Math.max(a.x, Math.max(b.x, c.x)));
            this.maxY = Math.max(this.maxY, Math.max(a.y, Math.max(b.y, c.y)));
            this.maxZ = Math.max(this.maxZ, Math.max(a.z, Math.max(b.z, c.z)));
            final double triArea = new Vector3d(b).sub(a).cross(new Vector3d(c).sub(a)).length() * 0.5;
            this.area += triArea;
            this.cx += (a.x + b.x + c.x) / 3.0 * triArea;
            this.cy += (a.y + b.y + c.y) / 3.0 * triArea;
            this.cz += (a.z + b.z + c.z) / 3.0 * triArea;
            this.centroids.add(centroidHash(a, b, c));
        }

        double[] bbox() {
            return new double[] {minX, minY, minZ, maxX, maxY, maxZ};
        }

        double[] centroid() {
            if (this.area <= 1.0e-12) {
                return new double[] {(minX + maxX) * 0.5, (minY + maxY) * 0.5,
                        (minZ + maxZ) * 0.5};
            }
            return new double[] {cx / area, cy / area, cz / area};
        }

        long fingerprint() {
            long h = 0x9E3779B97F4A7C15L;
            h = mixLong(h, tris);
            // bbox 必须参与：区分“同形不同位”的阵列副本
            final double[] b = bbox();
            for (final double v : b) {
                h = mixLong(h, quant(v));
            }
            final long[] sorted = new long[centroids.size()];
            for (int i = 0; i < sorted.length; i++) {
                sorted[i] = centroids.get(i);
            }
            Arrays.sort(sorted);
            for (final long c : sorted) {
                h = mixLong(h, c);
            }
            return h;
        }
    }

    private static long centroidHash(final Vector3d a, final Vector3d b, final Vector3d c) {
        final long x = quant((a.x + b.x + c.x) / 3.0);
        final long y = quant((a.y + b.y + c.y) / 3.0);
        final long z = quant((a.z + b.z + c.z) / 3.0);
        return mix64(x * 73856093L ^ y * 19349663L ^ z * 83492791L);
    }

    private static long mixLong(final long h, final long v) {
        return mix64(h * 0x9E3779B97F4A7C15L + v);
    }

    static long mix64(long z) {
        z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
        z = (z ^ (z >>> 33)) * 0xc4ceb9fe1a85ec53L;
        return z ^ (z >>> 33);
    }

    private static long quant(final double v) {
        return Math.round(v / WELD);
    }

    // ================================================================
    // 顶点 key / 三角形质心网格
    // ================================================================

    private record Key(long x, long y, long z) {
        static Key of(final Vector3d v) {
            return new Key(quant(v.x), quant(v.y), quant(v.z));
        }
    }

    private record Cell(long x, long y, long z) {
        static Cell of(final Vector3d v, final double cell) {
            return new Cell((long) Math.floor(v.x / cell), (long) Math.floor(v.y / cell),
                    (long) Math.floor(v.z / cell));
        }
    }

    /** 三角形质心网格：查询最近质心 → 分量。 */
    private static final class Grid {
        private record Entry(int component, double x, double y, double z) {
        }

        private final Map<Cell, List<Entry>> cells = new HashMap<>();

        void add(final Vector3d centroid, final int component) {
            final Cell cell = Cell.of(centroid, CELL);
            cells.computeIfAbsent(cell, k -> new ArrayList<>())
                    .add(new Entry(component, centroid.x, centroid.y, centroid.z));
        }

        int nearest(final Vector3d point) {
            final Cell origin = Cell.of(point, CELL);
            double best = Double.MAX_VALUE;
            int bestComponent = -1;
            for (int r = 0; r <= 3; r++) {
                // 只扫第 r 层壳（Chebyshev 距离 = r），避免重复
                for (long dx = -r; dx <= r; dx++) {
                    for (long dy = -r; dy <= r; dy++) {
                        for (long dz = -r; dz <= r; dz++) {
                            if (Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) != r) {
                                continue;
                            }
                            final List<Entry> list = cells.get(
                                    new Cell(origin.x + dx, origin.y + dy, origin.z + dz));
                            if (list == null) {
                                continue;
                            }
                            for (final Entry e : list) {
                                final double ddx = point.x - e.x;
                                final double ddy = point.y - e.y;
                                final double ddz = point.z - e.z;
                                final double d = ddx * ddx + ddy * ddy + ddz * ddz;
                                if (d < best) {
                                    best = d;
                                    bestComponent = e.component;
                                }
                            }
                        }
                    }
                }
                // 第 r+1 层最近的格点到查询点的最小距离是 r*CELL；已经更近就不用再扩
                if (bestComponent >= 0 && best <= (r * CELL) * (r * CELL)) {
                    break;
                }
            }
            return bestComponent;
        }
    }
}
