import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchData;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import com.ovo.sablestopnow.sketch.SolidMesh;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import org.joml.Vector3d;

import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 离线抽取模型存档 -> 重建最终网格 -> OBJ + 统计。
 *
 * 不启动 Minecraft；只使用 NBT 类和纯几何层。
 * 用法：ModelDump <saveDir> <bodyPrefix> [solidIndex ...]
 */
public final class ModelDump {
    private ModelDump() {
    }

    public static void main(final String[] args) throws Exception {
        if (System.getenv("MODEL_DUMP_NO_MERGE") != null) {
            System.setProperty("sablestopnow.disablePlanarMerge", "true");
            System.out.println("[dump] planar merge DISABLED for this run");
        }
        final String faceEps = System.getenv("MODEL_DUMP_FACE_EPS");
        if (faceEps != null && !faceEps.isBlank()) {
            System.setProperty("sablestopnow.faceSimplifyEps", faceEps);
            System.out.println("[dump] face simplify eps=" + faceEps);
        }
        final String weld = System.getenv("MODEL_DUMP_WELD");
        if (weld != null && !weld.isBlank()) {
            System.setProperty("sablestopnow.weldTol", weld);
            System.out.println("[dump] weld tol=" + weld);
        }
        final String stitch = System.getenv("MODEL_DUMP_STITCH");
        if (stitch != null && !stitch.isBlank()) {
            System.setProperty("sablestopnow.stitchTol", stitch);
            System.out.println("[dump] stitch tol=" + stitch);
        }
        if (System.getenv("MODEL_DUMP_REPROJECT_UV") != null) {
            System.setProperty("sablestopnow.reprojectPlanarUv", "true");
            System.out.println("[dump] planar UV reprojection ON");
        }
        if (System.getenv("MODEL_DUMP_DEBUG_UV") != null) {
            System.setProperty("sablestopnow.debugUv", "true");
            System.out.println("[dump] manifold UV transfer diagnostics ON");
        }
        if (System.getenv("MODEL_DUMP_DEBUG_MANIFOLD") != null) {
            System.setProperty("sablestopnow.debugManifold", "true");
            System.out.println("[dump] manifold input diagnostics ON");
        }
        if (System.getenv("MODEL_DUMP_DUMP_HALF") != null) {
            System.setProperty("sablestopnow.dumpHalf", "true");
            System.out.println("[dump] dump revolve half bodies ON");
        }
        final Path save = Path.of(args.length > 0 ? args[0] : "run/saves/New World (1)");
        final String bodyPrefix = args.length > 1 ? args[1] : "7a3d91b1";
        final Path solidsFile = save.resolve("data/sablestopnow_solids.dat");
        final Path sketchesFile = save.resolve("data/sablestopnow_sketches.dat");
        final Path outDir = Path.of("build/model-dump");
        Files.createDirectories(outDir);

        final CompoundTag solidsRoot = NbtIo.readCompressed(solidsFile,
                NbtAccounter.unlimitedHeap());
        final CompoundTag sketchesRoot = NbtIo.readCompressed(sketchesFile,
                NbtAccounter.unlimitedHeap());
        final ListTag solidsTag = solidsRoot.getCompound("data")
                .getList("solids", Tag.TAG_COMPOUND);
        final ListTag sketchesTag = sketchesRoot.getCompound("data")
                .getList("sketches", Tag.TAG_COMPOUND);

        final Map<UUID, Sketch> sketches = new HashMap<>();
        for (int i = 0; i < sketchesTag.size(); i++) {
            final Sketch sketch = SketchData.readSketch(sketchesTag.getCompound(i));
            if (sketch != null) {
                sketches.put(sketch.id(), sketch);
            }
        }
        // 草图诊断：约束表 + 自由度 + 残差（复现"过定义"用）
        for (final Sketch sk : sketches.values()) {
            System.out.println("[sketch] id=" + sk.id().toString().substring(0, 8)
                    + " body=" + sk.body().toString().substring(0, 8)
                    + " name=" + sk.name()
                    + " entities=" + sk.entities().size()
                    + " constraints=" + sk.constraints().size());
            for (final Sketch.Entity en : sk.entities()) {
                System.out.println("   ent " + en.kind() + " vars="
                        + java.util.Arrays.toString(en.vars()));
            }
            for (final Sketch.Constraint c : sk.constraints()) {
                System.out.println("   con kind=" + c.kind() + " value="
                        + String.format(Locale.ROOT, "%.6f", c.value())
                        + " ops=" + java.util.Arrays.toString(c.operands()));
            }
            try {
                final double[] per = com.ovo.sablestopnow.sketch.SketchDof
                        .maxResidualPerConstraint(sk);
                for (int i = 0; i < per.length; i++) {
                    if (per[i] > 1.0e-6) {
                        final Sketch.Constraint c = sk.constraints().get(i);
                        System.out.println("   [res] #" + i + " kind=" + c.kind()
                                + " residual=" + String.format(Locale.ROOT, "%.6f", per[i])
                                + " ops=" + java.util.Arrays.toString(c.operands()));
                    }
                }
                System.out.println("   [dof] remaining="
                        + com.ovo.sablestopnow.sketch.SketchDof.remainingDof(sk)
                        + " residual=" + String.format(Locale.ROOT, "%.3e",
                                com.ovo.sablestopnow.sketch.SketchDof.maxResidual(sk))
                        + " redundant="
                        + com.ovo.sablestopnow.sketch.SketchDof.hasRedundantConstraints(sk));
            } catch (final Throwable t) {
                System.out.println("   [dof] failed: " + t);
            }
        }
        if (System.getenv("MODEL_DUMP_SKETCH_ONLY") != null) {
            System.out.println("[dump] sketch-only mode, stop here");
            return;
        }
        final List<Solid> all = new ArrayList<>();
        final List<Solid> body = new ArrayList<>();
        for (int i = 0; i < solidsTag.size(); i++) {
            final Solid solid = SolidData.readSolid(solidsTag.getCompound(i));
            if (solid == null) {
                continue;
            }
            all.add(solid);
            if (solid.body().toString().startsWith(bodyPrefix)) {
                body.add(solid);
            }
        }
        System.out.println("[dump] sketches=" + sketches.size()
                + " solids=" + all.size() + " body=" + body.size()
                + " bodyPrefix=" + bodyPrefix);
        for (final Solid s : body) {
            System.out.println("[dump] solid idx=" + s.index()
                    + " id=" + s.id().toString().substring(0, 8)
                    + " shape=" + s.shape().getClass().getSimpleName()
                    + " look=" + s.appearance().blockId());
        }

        final List<Solid.Placed> placed;
        try {
            synchronized (Solid.TRACE) {
                Solid.TRACE.clear();
            }
            placed = Solid.placeAll(body, sketches.values());
        } catch (final Throwable t) {
            System.out.println("[dump] placeAll FAILED: " + t);
            t.printStackTrace(System.out);
            return;
        }
        System.out.println("[dump] placed=" + placed.size());

        // 原始拉伸盖面：不经过切割/圆角/平面合并，单独看贝塞尔孔的三角化。
        for (final Solid s : body) {
            if (s.shape() instanceof Solid.Shape.Extrusion) {
                final Sketch sk = s.resolve(sketches.values());
                final SolidMesh.Mesh raw = s.mesh(sk);
                if (raw != null && !raw.isEmpty()) {
                    final Stats st = analyze(raw);
                    System.out.println(String.format(Locale.ROOT,
                            "[dump] RAW idx=%d id=%s verts=%d tris=%d area=%.6f"
                                    + " boundary=%d nonManifold=%d micro1e-6=%d sliver=%d",
                            s.index(), s.id().toString().substring(0, 8),
                            raw.vertices().size(), raw.indices().length / 3,
                            st.area, st.boundary, st.nonManifold, st.micro6, st.sliver));
                    writeObj(outDir.resolve("raw_s" + s.index() + "_"
                            + s.id().toString().substring(0, 8) + ".obj"), raw);
                }
            }
        }

        // 去掉圆角特征，看看开边是否来自圆角；再只保留圆角看圆角自身开边。
        final List<Solid> noFillet = new ArrayList<>();
        final List<Solid> filletOnly = new ArrayList<>();
        for (final Solid s : body) {
            if (s.shape() instanceof Solid.Shape.Fillet) {
                filletOnly.add(s);
            } else {
                noFillet.add(s);
            }
        }
        dumpPlaced("NO_FILLET", noFillet, sketches, outDir);
        dumpPlaced("FILLET_ONLY", filletOnly, sketches, outDir);

        final StringBuilder summary = new StringBuilder();
        for (final Solid.Placed p : placed) {
            final SolidMesh.Mesh mesh = p.mesh();
            if (mesh == null || mesh.isEmpty()) {
                summary.append(String.format(Locale.ROOT,
                        "idx=%d id=%s EMPTY%n", p.solid().index(),
                        p.solid().id().toString().substring(0, 8)));
                continue;
            }
            final String name = "s" + p.solid().index() + "_"
                    + p.solid().id().toString().substring(0, 8);
            final Stats st = analyze(mesh);
            final QuadStats qs = quadStats(mesh);
            final com.ovo.sablestopnow.sketch.MeshRepair.Result rep =
                    com.ovo.sablestopnow.sketch.MeshRepair.repair(mesh, 1.0e-5, 1.0e-4);
            final Stats rst = analyze(rep.mesh());
            final int seg0 = featureSegments(p.solid().id(), mesh);
            final int seg1 = featureSegments(p.solid().id(), rep.mesh());
            summary.append(String.format(Locale.ROOT,
                    "idx=%d id=%s verts=%d tris=%d area=%.6f boundary=%d nonManifold=%d"
                            + " micro1e-8=%d micro1e-6=%d sliver=%d"
                            + " quads=%d quadBad=%d quadMaxDev=%.6g"
                            + " | repaired welded=%d splitTris=%d tris=%d boundary=%d nonManifold=%d"
                            + " featSeg=%d->%d%n",
                    p.solid().index(), p.solid().id().toString().substring(0, 8),
                    mesh.vertices().size(), mesh.indices().length / 3,
                    st.area, st.boundary, st.nonManifold, st.micro8, st.micro6,
                    st.sliver, qs.quads, qs.bad, qs.maxDev,
                    rep.welded(), rep.splitTris(), rep.mesh().indices().length / 3,
                    rst.boundary, rst.nonManifold, seg0, seg1));
            writeObj(outDir.resolve(name + "_repaired.obj"), rep.mesh());
            writeObj(outDir.resolve(name + ".obj"), mesh);
            if (st.micro6 > 0 || st.sliver > 0) {
                writeSliverObj(outDir.resolve(name + "_slivers.obj"), mesh);
            }
            printFaceQuality(p.solid().id(), mesh, outDir);
        }
        summary.append("\n");
        Files.writeString(outDir.resolve("summary.txt"), summary.toString(),
                StandardCharsets.UTF_8);
        System.out.print(summary);
        // Solid.trace 只存在内存里；离线跑完一次性打出来，用来判断圆角那一步
        // 到底走的是 Manifold 还是 csg.js 回退（回退会留下开边/裂缝）。
        synchronized (Solid.TRACE) {
            for (final String line : Solid.TRACE) {
                System.out.println("[trace] " + line);
            }
        }
        System.out.println("[dump] wrote " + outDir.toAbsolutePath());
    }

    private static void dumpPlaced(final String tag, final List<Solid> solids,
                                   final Map<UUID, Sketch> sketches,
                                   final Path outDir) {
        try {
            final List<Solid.Placed> list = Solid.placeAll(solids, sketches.values());
            for (final Solid.Placed p : list) {
                final SolidMesh.Mesh mesh = p.mesh();
                if (mesh == null || mesh.isEmpty()) {
                    continue;
                }
                final Stats st = analyze(mesh);
                System.out.println(String.format(Locale.ROOT,
                        "[dump] %s idx=%d id=%s verts=%d tris=%d area=%.6f"
                                + " boundary=%d nonManifold=%d micro1e-6=%d sliver=%d",
                        tag, p.solid().index(), p.solid().id().toString().substring(0, 8),
                        mesh.vertices().size(), mesh.indices().length / 3,
                        st.area, st.boundary, st.nonManifold, st.micro6, st.sliver));
                try {
                    writeObj(outDir.resolve(tag + "_s" + p.solid().index() + ".obj"), mesh);
                } catch (final Exception ignored) {
                }
            }
        } catch (final Throwable t) {
            System.out.println("[dump] " + tag + " FAILED: " + t);
        }
    }

    private static int featureSegments(final UUID solidId, final SolidMesh.Mesh mesh) {
        try {
            final com.ovo.sablestopnow.sketch.Features.Graph g =
                    com.ovo.sablestopnow.sketch.Features.ofMesh(solidId, mesh);
            int n = 0;
            for (final com.ovo.sablestopnow.sketch.Features.Face f : g.faces()) {
                n += f.segments().size();
            }
            return n;
        } catch (final Throwable t) {
            System.out.println("[dump] features failed: " + t);
            return -1;
        }
    }

    private static QuadStats quadStats(final SolidMesh.Mesh mesh) {
        final List<SolidMesh.Vertex> vs = mesh.vertices();
        final int[] idx = mesh.indices();
        int quads = 0;
        int bad = 0;
        double maxDev = 0.0;
        int i = 0;
        while (i + 2 < idx.length) {
            final boolean quad = i + 5 < idx.length
                    && idx[i] == idx[i + 3] && idx[i + 2] == idx[i + 4];
            if (!quad) {
                i += 3;
                continue;
            }
            quads++;
            final Vector3d a = vs.get(idx[i]).position();
            final Vector3d b = vs.get(idx[i + 1]).position();
            final Vector3d c = vs.get(idx[i + 2]).position();
            final Vector3d d = vs.get(idx[i + 5]).position();
            final Vector3d n = new Vector3d(b).sub(a).cross(new Vector3d(c).sub(a));
            final double len = n.length();
            if (len < 1.0e-12) {
                bad++;
                i += 6;
                continue;
            }
            n.div(len);
            final double dev = Math.abs(n.dot(new Vector3d(d).sub(a)));
            if (dev > maxDev) {
                maxDev = dev;
            }
            if (dev > 1.0e-4) {
                bad++;
            }
            i += 6;
        }
        return new QuadStats(quads, bad, maxDev);
    }

    private record QuadStats(int quads, int bad, double maxDev) {
    }

    private static void printFaceQuality(final UUID solidId, final SolidMesh.Mesh mesh,
                                         final Path outDir) {
        try {
            final com.ovo.sablestopnow.sketch.Features.Graph g =
                    com.ovo.sablestopnow.sketch.Features.ofMesh(solidId, mesh);
            final List<com.ovo.sablestopnow.sketch.Features.Face> fs =
                    new ArrayList<>(g.faces());
            printFragments(solidId, fs);
            fs.sort((a, b) -> Double.compare(b.area(), a.area()));
            // 面分组摘要：圆角带并得起来 ⇒ 少量大 CURVED 面；并不起来 ⇒ 很多小 CURVED 面
            int planarN = 0;
            int curvedN = 0;
            double curvedArea = 0.0;
            for (final com.ovo.sablestopnow.sketch.Features.Face f : fs) {
                if (f.kind() == com.ovo.sablestopnow.sketch.Features.Kind.CURVED) {
                    curvedN++;
                    curvedArea += f.area();
                } else {
                    planarN++;
                }
            }
            System.out.println(String.format(Locale.ROOT,
                    "[faces] solid=%s planar=%d curved=%d curvedArea=%.3f",
                    solidId.toString().substring(0, 8), planarN, curvedN, curvedArea));
            int shownCurved = 0;
            for (final com.ovo.sablestopnow.sketch.Features.Face f : fs) {
                if (f.kind() != com.ovo.sablestopnow.sketch.Features.Kind.CURVED) {
                    continue;
                }
                if (shownCurved++ >= 6) {
                    break;
                }
                System.out.println(String.format(Locale.ROOT,
                        "[faces-curved] solid=%s tris=%d area=%.3f segs=%d",
                        solidId.toString().substring(0, 8), f.triangles().size(),
                        f.area(), f.segments() == null ? -1 : f.segments().size()));
            }
            final double wpp = 0.03465;
            int shown = 0;
            for (final com.ovo.sablestopnow.sketch.Features.Face f : fs) {
                if (f.area() < 3.0 || shown >= 14) {
                    continue;
                }
                final com.ovo.sablestopnow.sketch.FaceQuality.Metrics m =
                        com.ovo.sablestopnow.sketch.FaceQuality.of(f, wpp, 19.0, 25.0);
                // 该面实际会画多少条 CTM 边框（renderer 里同一套宽度 0.0625）
                final int strips = com.ovo.sablestopnow.sketch.CtmBorder
                        .stripsOf(f, 0.0625).size();
                System.out.println(String.format(Locale.ROOT,
                        "[face-q] solid=%s kind=%s tris=%d area=%.2f segs=%d strips=%d"
                                + " loops=%d open=%d"
                                + " p50px=%.1f p90px=%.1f maxpx=%.1f max/p50=%.2f"
                                + " cv=%.2f long=%.2f outBand=%.2f"
                                + " sharp=%.2f right=%.2f smooth=%.2f minAng=%.1f entropy=%.2f"
                                + " gapCv=%.2f P=%.2f outerP=%.2f holeP=%.2f P/H=%.2f",
                        solidId.toString().substring(0, 8), f.kind(),
                        f.triangles().size(), f.area(),
                        m.edgeCount(), strips, m.loops(), m.openChains(),
                        m.edgeP50() / wpp, m.edgeP90() / wpp, m.edgeMax() / wpp,
                        m.maxOverP50(), m.edgeCv(), m.longRatio(), m.outOfBandRatio(),
                        m.sharpRatio(), m.rightRatio(), m.smoothRatio(),
                        m.minAngleDeg(), m.angleEntropy(), m.cornerGapCv(),
                        m.perimeter(), m.outerPerimeter(), m.holePerimeter(),
                        m.perimeterOverHull()));
                shown++;
            }
        } catch (final Throwable t) {
            System.out.println("[face-q] failed: " + t);
        }
    }

    private static void printFragments(final UUID solidId,
                                       final List<com.ovo.sablestopnow.sketch.Features.Face> fs) {
        try {
            final Map<String, Set<Integer>> owners = new HashMap<>();
            for (int fi = 0; fi < fs.size(); fi++) {
                for (final double[] s : fs.get(fi).segments()) {
                    owners.computeIfAbsent(edgeKey(s), k -> new HashSet<>()).add(fi);
                }
            }
            int flagged = 0;
            for (int fi = 0; fi < fs.size(); fi++) {
                final com.ovo.sablestopnow.sketch.Features.Face f = fs.get(fi);
                if (f.segments().isEmpty()) {
                    continue;
                }
                final Set<String> mine = new HashSet<>();
                int shared = 0;
                for (final double[] s : f.segments()) {
                    final String k = edgeKey(s);
                    if (mine.add(k) && owners.getOrDefault(k, Set.of()).size() > 1) {
                        shared++;
                    }
                }
                final double ratio = (double) shared / Math.max(1, mine.size());
                final com.ovo.sablestopnow.sketch.FaceQuality.Metrics m =
                        com.ovo.sablestopnow.sketch.FaceQuality.of(f, 0.03465, 19.0, 25.0);
                final boolean small = f.area() < 0.8;
                final boolean few = f.segments().size() <= 8;
                final boolean isolated = ratio < 0.6;
                final boolean badAngle = m.sharpRatio() > 0.15 || m.rightRatio() < 0.5;
                if (small && few && isolated && badAngle) {
                    flagged++;
                    System.out.println(String.format(Locale.ROOT,
                            "[frag] solid=%s area=%.3f segs=%d shared=%d/%d(%.2f)"
                                    + " sharp=%.2f right=%.2f minAng=%.1f kind=%s",
                            solidId.toString().substring(0, 8), f.area(),
                            f.segments().size(), shared, mine.size(), ratio,
                            m.sharpRatio(), m.rightRatio(), m.minAngleDeg(), f.kind()));
                }
            }
            System.out.println("[frag] solid=" + solidId.toString().substring(0, 8)
                    + " flagged=" + flagged + "/" + fs.size());
        } catch (final Throwable t) {
            System.out.println("[frag] failed: " + t);
        }
    }

    private static String edgeKey(final double[] s) {
        final String a = String.format(Locale.ROOT, "%.4f,%.4f,%.4f", s[0], s[1], s[2]);
        final String b = String.format(Locale.ROOT, "%.4f,%.4f,%.4f", s[3], s[4], s[5]);
        return a.compareTo(b) <= 0 ? a + "|" + b : b + "|" + a;
    }

    private static Stats analyze(final SolidMesh.Mesh mesh) {        final List<SolidMesh.Vertex> vs = mesh.vertices();
        final int[] idx = mesh.indices();
        final Map<String, Integer> edges = new HashMap<>();
        double area = 0;
        int micro8 = 0;
        int micro6 = 0;
        int sliver = 0;
        for (int i = 0; i + 2 < idx.length; i += 3) {
            final Vector3d a = vs.get(idx[i]).position();
            final Vector3d b = vs.get(idx[i + 1]).position();
            final Vector3d c = vs.get(idx[i + 2]).position();
            final Vector3d ab = new Vector3d(b).sub(a);
            final Vector3d ac = new Vector3d(c).sub(a);
            final double ar = ab.cross(ac, new Vector3d()).length() * 0.5;
            area += ar;
            if (ar < 1.0e-8) {
                micro8++;
            }
            if (ar < 1.0e-6) {
                micro6++;
            }
            final double e0 = ab.length();
            final double e1 = new Vector3d(c).sub(b).length();
            final double e2 = new Vector3d(a).sub(c).length();
            final double longest = Math.max(e0, Math.max(e1, e2));
            final double shortest = Math.max(1.0e-12, Math.min(e0, Math.min(e1, e2)));
            if (ar > 1.0e-12 && longest / shortest > 12.0 && ar < 0.02) {
                sliver++;
            }
            addEdge(edges, a, b);
            addEdge(edges, b, c);
            addEdge(edges, c, a);
        }
        int boundary = 0;
        int nonManifold = 0;
        for (final int n : edges.values()) {
            if (n == 1) {
                boundary++;
            } else if (n > 2) {
                nonManifold++;
            }
        }
        return new Stats(area, boundary, nonManifold, micro8, micro6, sliver);
    }

    private static void addEdge(final Map<String, Integer> edges,
                                final Vector3d a, final Vector3d b) {
        final String ka = key(a);
        final String kb = key(b);
        final String k = ka.compareTo(kb) <= 0 ? ka + "|" + kb : kb + "|" + ka;
        edges.merge(k, 1, Integer::sum);
    }

    private static String key(final Vector3d p) {
        return String.format(Locale.ROOT, "%.5f,%.5f,%.5f", p.x, p.y, p.z);
    }

    private static void writeObj(final Path file, final SolidMesh.Mesh mesh) throws Exception {
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            w.write("# sablestopnow offline model dump\n");
            for (final SolidMesh.Vertex v : mesh.vertices()) {
                final Vector3d p = v.position();
                w.write(String.format(Locale.ROOT, "v %.9f %.9f %.9f%n", p.x, p.y, p.z));
            }
            for (final SolidMesh.Vertex v : mesh.vertices()) {
                w.write(String.format(Locale.ROOT, "vt %.9f %.9f%n", v.u(), v.v()));
            }
            final int[] idx = mesh.indices();
            for (int i = 0; i + 2 < idx.length; i += 3) {
                w.write("f " + (idx[i] + 1) + "/" + (idx[i] + 1) + " "
                        + (idx[i + 1] + 1) + "/" + (idx[i + 1] + 1) + " "
                        + (idx[i + 2] + 1) + "/" + (idx[i + 2] + 1) + "\n");
            }
        }
    }

    private static void writeSliverObj(final Path file, final SolidMesh.Mesh mesh) throws Exception {
        final List<SolidMesh.Vertex> vs = mesh.vertices();
        final int[] idx = mesh.indices();
        try (BufferedWriter w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            for (final SolidMesh.Vertex v : vs) {
                final Vector3d p = v.position();
                w.write(String.format(Locale.ROOT, "v %.9f %.9f %.9f%n", p.x, p.y, p.z));
            }
            for (int i = 0; i + 2 < idx.length; i += 3) {
                final Vector3d a = vs.get(idx[i]).position();
                final Vector3d b = vs.get(idx[i + 1]).position();
                final Vector3d c = vs.get(idx[i + 2]).position();
                final Vector3d ab = new Vector3d(b).sub(a);
                final Vector3d ac = new Vector3d(c).sub(a);
                final double ar = ab.cross(ac, new Vector3d()).length() * 0.5;
                final double e0 = ab.length();
                final double e1 = new Vector3d(c).sub(b).length();
                final double e2 = new Vector3d(a).sub(c).length();
                final double longest = Math.max(e0, Math.max(e1, e2));
                final double shortest = Math.max(1.0e-12, Math.min(e0, Math.min(e1, e2)));
                if (ar < 1.0e-6 || (ar < 0.02 && longest / shortest > 12.0)) {
                    w.write("f " + (idx[i] + 1) + " " + (idx[i + 1] + 1) + " "
                            + (idx[i + 2] + 1) + "\n");
                }
            }
        }
    }

    private record Stats(double area, int boundary, int nonManifold,
                         int micro8, int micro6, int sliver) {
    }
}
