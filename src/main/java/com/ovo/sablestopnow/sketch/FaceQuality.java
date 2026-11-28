package com.ovo.sablestopnow.sketch;

import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 面高亮边界的质量指标（纯几何，离线验证用）。
 *
 * <p>不依赖 Minecraft/渲染；输入就是 {@link Features.Face#segments()}，
 * 也就是鼠标悬停时黄色描边实际绘制的那些边。
 *
 * <p>面向“正常面 vs 破碎面”的可解释指标：
 * <ul>
 *   <li><b>边长分布</b>：p50/p90/max、max/p50、长边比例、超期望带比例；</li>
 *   <li><b>转角分布</b>：锐角比例、直角比例、平滑(圆弧/共线)比例、最小角、熵；</li>
 *   <li><b>转角间距</b>：显著角之间沿边长的 CV（正常是稀疏或圆弧式集中）；</li>
 *   <li><b>拓扑</b>：闭合环数、开链数、周长/凸包周长、形状因子。</li>
 * </ul>
 */
public final class FaceQuality {

    private FaceQuality() {
    }

    public record Metrics(
            int edgeCount,
            int loops,
            int openChains,
            double edgeMin,
            double edgeP50,
            double edgeP90,
            double edgeMax,
            double edgeCv,
            double maxOverP50,
            double longRatio,
            double outOfBandRatio,
            double sharpRatio,
            double rightRatio,
            double smoothRatio,
            double minAngleDeg,
            double angleEntropy,
            double cornerGapCv,
            double outerPerimeter,
            double holePerimeter,
            double perimeter,
            double hullPerimeter,
            double perimeterOverHull,
            double area) {
    }

    /**
     * @param wpp           每像素多少模型单位（world-per-pixel）；<=0 时不统计像素带
     * @param expectedMinPx 期望边长下限（像素）
     * @param expectedMaxPx 期望边长上限（像素）
     */
    public static Metrics of(final Features.Face face, final double wpp,
                             final double expectedMinPx, final double expectedMaxPx) {
        if (face == null || face.segments() == null || face.segments().isEmpty()) {
            return empty();
        }
        final List<double[]> segs = face.segments();
        final List<Double> lengths = new ArrayList<>(segs.size());
        double perimeter = 0.0;
        int outBand = 0;
        final boolean haveBand = wpp > 1.0e-12 && expectedMaxPx > 0.0;
        for (final double[] s : segs) {
            final double len = Math.sqrt(sq(s[3] - s[0]) + sq(s[4] - s[1])
                    + sq(s[5] - s[2]));
            if (len < 1.0e-12) {
                continue;
            }
            lengths.add(len);
            perimeter += len;
            if (haveBand) {
                final double px = len / wpp;
                if (px < expectedMinPx || px > expectedMaxPx) {
                    outBand++;
                }
            }
        }
        if (lengths.isEmpty()) {
            return empty();
        }
        lengths.sort(Double::compare);
        final double min = lengths.get(0);
        final double p50 = quantile(lengths, 0.50);
        final double p90 = quantile(lengths, 0.90);
        final double max = lengths.get(lengths.size() - 1);
        final double mean = lengths.stream().mapToDouble(Double::doubleValue).average().orElse(0);
        double var = 0.0;
        for (final double l : lengths) {
            var += sq(l - mean);
        }
        final double cv = mean > 1e-12 ? Math.sqrt(var / lengths.size()) / mean : 0.0;
        int longCount = 0;
        for (final double l : lengths) {
            if (l > p50 * 2.5) {
                longCount++;
            }
        }

        // 串成环/链；角度只在闭合环上量（开链没有稳定内外角）。
        final LoopScan scan = scan(segs);
        final List<Double> angles = new ArrayList<>();
        int sharp = 0;
        int right = 0;
        int smooth = 0;
        double minAngle = 180.0;
        final double[] bins = new double[4]; // sharp/right/obtuse/smooth
        for (final List<Vector3d> loop : scan.closed) {
            final int m = loop.size();
            for (int i = 0; i < m; i++) {
                final Vector3d prev = loop.get((i + m - 1) % m);
                final Vector3d cur = loop.get(i);
                final Vector3d next = loop.get((i + 1) % m);
                final Vector3d a = new Vector3d(prev).sub(cur);
                final Vector3d b = new Vector3d(next).sub(cur);
                if (a.lengthSquared() < 1e-18 || b.lengthSquared() < 1e-18) {
                    continue;
                }
                double c = a.dot(b) / Math.sqrt(a.lengthSquared() * b.lengthSquared());
                c = Math.max(-1.0, Math.min(1.0, c));
                final double deg = Math.toDegrees(Math.acos(c));
                angles.add(deg);
                minAngle = Math.min(minAngle, deg);
                if (deg < 70.0) {
                    sharp++;
                    bins[0]++;
                } else if (deg < 110.0) {
                    right++;
                    bins[1]++;
                } else if (deg < 160.0) {
                    bins[2]++;
                } else {
                    smooth++;
                    bins[3]++;
                }
            }
        }
        final int nAng = angles.size();
        final double sharpRatio = nAng == 0 ? 0 : (double) sharp / nAng;
        final double rightRatio = nAng == 0 ? 0 : (double) right / nAng;
        final double smoothRatio = nAng == 0 ? 0 : (double) smooth / nAng;
        double entropy = 0.0;
        if (nAng > 0) {
            for (final double b : bins) {
                final double p = b / nAng;
                if (p > 0) {
                    entropy -= p * Math.log(p);
                }
            }
            entropy /= Math.log(4.0);
        }

        // 显著转角（内角 < 150°）沿环的间距：正常面稀疏/圆弧集中。
        final List<Double> gaps = new ArrayList<>();
        for (final List<Vector3d> loop : scan.closed) {
            final int m = loop.size();
            final List<Integer> corners = new ArrayList<>();
            for (int i = 0; i < m; i++) {
                final Vector3d prev = loop.get((i + m - 1) % m);
                final Vector3d cur = loop.get(i);
                final Vector3d next = loop.get((i + 1) % m);
                final Vector3d a = new Vector3d(prev).sub(cur);
                final Vector3d b = new Vector3d(next).sub(cur);
                if (a.lengthSquared() < 1e-18 || b.lengthSquared() < 1e-18) {
                    continue;
                }
                double c = a.dot(b) / Math.sqrt(a.lengthSquared() * b.lengthSquared());
                c = Math.max(-1.0, Math.min(1.0, c));
                if (Math.toDegrees(Math.acos(c)) < 150.0) {
                    corners.add(i);
                }
            }
            if (corners.size() >= 2) {
                for (int k = 0; k < corners.size(); k++) {
                    final int a = corners.get(k);
                    final int b = corners.get((k + 1) % corners.size());
                    double d = 0.0;
                    int i = a;
                    while (i != b) {
                        final Vector3d p = loop.get(i);
                        final Vector3d q = loop.get((i + 1) % m);
                        d += p.distance(q);
                        i = (i + 1) % m;
                    }
                    if (d > 1e-12) {
                        gaps.add(d);
                    }
                }
            }
        }
        double cornerGapCv = 0.0;
        if (gaps.size() >= 2) {
            final double gm = gaps.stream().mapToDouble(Double::doubleValue).average().orElse(0);
            double gv = 0.0;
            for (final double g : gaps) {
                gv += sq(g - gm);
            }
            if (gm > 1e-12) {
                cornerGapCv = Math.sqrt(gv / gaps.size()) / gm;
            }
        }

        final double hull = hullPerimeter(face, segs);
        final double area = Math.abs(face.area());
        final Vector3d fn = face.normal() == null
                ? new Vector3d(0, 1, 0) : new Vector3d(face.normal()).normalize();
        final Vector3d fref = Math.abs(fn.y) > 0.9
                ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0);
        final Vector3d fu = new Vector3d(fref).cross(fn).normalize();
        final Vector3d fv = new Vector3d(fn).cross(fu).normalize();
        double outerPerimeter = 0.0;
        double holePerimeter = 0.0;
        double outerArea = -1.0;
        int outerIdx = -1;
        final double[] loopPerimeters = new double[scan.closed.size()];
        for (int li = 0; li < scan.closed.size(); li++) {
            final List<Vector3d> loop = scan.closed.get(li);
            double p = 0.0;
            double a2 = 0.0;
            for (int i = 0; i < loop.size(); i++) {
                final Vector3d q = loop.get(i);
                final Vector3d r = loop.get((i + 1) % loop.size());
                p += q.distance(r);
                final double x1 = q.dot(fu);
                final double y1 = q.dot(fv);
                final double x2 = r.dot(fu);
                final double y2 = r.dot(fv);
                a2 += x1 * y2 - x2 * y1;
            }
            loopPerimeters[li] = p;
            final double aa = Math.abs(a2) * 0.5;
            if (aa > outerArea) {
                outerArea = aa;
                outerPerimeter = p;
                outerIdx = li;
            }
        }
        for (int li = 0; li < loopPerimeters.length; li++) {
            if (li != outerIdx) {
                holePerimeter += loopPerimeters[li];
            }
        }
        return new Metrics(segs.size(), scan.closed.size(), scan.openChains,
                min, p50, p90, max, cv,
                p50 > 1e-12 ? max / p50 : 0.0,
                (double) longCount / lengths.size(),
                haveBand ? (double) outBand / lengths.size() : 0.0,
                sharpRatio, rightRatio, smoothRatio,
                nAng == 0 ? 0.0 : minAngle, entropy, cornerGapCv,
                outerPerimeter, holePerimeter, perimeter, hull,
                hull > 1e-12 ? perimeter / hull : 0.0, area);
    }

    private static Metrics empty() {
        return new Metrics(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    // ------------------------------------------------------------------

    private record LoopScan(List<List<Vector3d>> closed, int openChains) {
    }

    private static LoopScan scan(final List<double[]> segs) {
        final Map<String, List<Integer>> adj = new HashMap<>();
        final Map<String, Vector3d> pts = new HashMap<>();
        for (int i = 0; i < segs.size(); i++) {
            final Vector3d a = new Vector3d(segs.get(i)[0], segs.get(i)[1], segs.get(i)[2]);
            final Vector3d b = new Vector3d(segs.get(i)[3], segs.get(i)[4], segs.get(i)[5]);
            final String ka = key(a);
            final String kb = key(b);
            if (ka.equals(kb)) {
                continue;
            }
            pts.put(ka, a);
            pts.put(kb, b);
            adj.computeIfAbsent(ka, k -> new ArrayList<>()).add(i);
            adj.computeIfAbsent(kb, k -> new ArrayList<>()).add(i);
        }
        final Set<Integer> used = new LinkedHashSet<>();
        final List<List<Vector3d>> closed = new ArrayList<>();
        int open = 0;
        for (final String start : adj.keySet()) {
            for (final int e0 : adj.get(start)) {
                if (used.contains(e0)) {
                    continue;
                }
                final List<Vector3d> loop = new ArrayList<>();
                String cur = start;
                int edge = e0;
                boolean isClosed = false;
                while (edge >= 0) {
                    used.add(edge);
                    loop.add(pts.get(cur));
                    final double[] s = segs.get(edge);
                    final String ka = key(new Vector3d(s[0], s[1], s[2]));
                    final String kb = key(new Vector3d(s[3], s[4], s[5]));
                    cur = ka.equals(cur) ? kb : ka;
                    if (cur.equals(start)) {
                        isClosed = true;
                        break;
                    }
                    int found = -1;
                    final List<Integer> list = adj.get(cur);
                    if (list != null) {
                        for (final int e : list) {
                            if (!used.contains(e)) {
                                found = e;
                                break;
                            }
                        }
                    }
                    edge = found;
                }
                if (isClosed && loop.size() >= 3) {
                    closed.add(loop);
                } else {
                    open++;
                }
            }
        }
        return new LoopScan(closed, open);
    }

    private static double hullPerimeter(final Features.Face face, final List<double[]> segs) {
        final Vector3d n = face.normal() == null
                ? new Vector3d(0, 1, 0) : new Vector3d(face.normal()).normalize();
        final Vector3d ref = Math.abs(n.y) > 0.9
                ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0);
        final Vector3d u = new Vector3d(ref).cross(n).normalize();
        final Vector3d v = new Vector3d(n).cross(u).normalize();
        final List<double[]> xy = new ArrayList<>();
        for (final double[] s : segs) {
            xy.add(new double[] {
                    new Vector3d(s[0], s[1], s[2]).dot(u),
                    new Vector3d(s[0], s[1], s[2]).dot(v)});
            xy.add(new double[] {
                    new Vector3d(s[3], s[4], s[5]).dot(u),
                    new Vector3d(s[3], s[4], s[5]).dot(v)});
        }
        final List<double[]> hull = convexHull(xy);
        double p = 0.0;
        for (int i = 0; i < hull.size(); i++) {
            final double[] a = hull.get(i);
            final double[] b = hull.get((i + 1) % hull.size());
            p += Math.hypot(a[0] - b[0], a[1] - b[1]);
        }
        return p;
    }

    private static List<double[]> convexHull(final List<double[]> in) {
        if (in.size() < 3) {
            return List.of();
        }
        final List<double[]> p = new ArrayList<>(in);
        p.sort((a, b) -> a[0] == b[0] ? Double.compare(a[1], b[1])
                : Double.compare(a[0], b[0]));
        final List<double[]> out = new ArrayList<>();
        for (final double[] q : p) {
            while (out.size() >= 2 && cross(out.get(out.size() - 2),
                    out.get(out.size() - 1), q) <= 0) {
                out.remove(out.size() - 1);
            }
            out.add(q);
        }
        final int lower = out.size();
        for (int i = p.size() - 2; i >= 0; i--) {
            final double[] q = p.get(i);
            while (out.size() > lower && cross(out.get(out.size() - 2),
                    out.get(out.size() - 1), q) <= 0) {
                out.remove(out.size() - 1);
            }
            out.add(q);
        }
        out.remove(out.size() - 1);
        return out;
    }

    private static double cross(final double[] o, final double[] a, final double[] b) {
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0]);
    }

    private static String key(final Vector3d p) {
        return String.format(Locale.ROOT, "%.5f,%.5f,%.5f", p.x, p.y, p.z);
    }

    private static double quantile(final List<Double> sorted, final double q) {
        if (sorted.isEmpty()) {
            return 0.0;
        }
        final double x = q * (sorted.size() - 1);
        final int i = (int) Math.floor(x);
        final int j = Math.min(sorted.size() - 1, i + 1);
        final double f = x - i;
        return sorted.get(i) * (1.0 - f) + sorted.get(j) * f;
    }

    private static double sq(final double x) {
        return x * x;
    }
}
