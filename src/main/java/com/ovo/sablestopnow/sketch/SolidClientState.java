package com.ovo.sablestopnow.sketch;

import com.ovo.sablestopnow.geometry.GeometryRuntime;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 客户端侧的**实体**镜像：服务端权威，这里只做投影。
 *
 * <p>与 {@link SketchClientState} 同一模式：服务端每次改动广播该维度全量、客户端整体替换、
 * 不做本地乐观更新、按维度分别存。
 *
 * <p>⚠ 镜像里只有「身份 + 引用 + 参数」—— 盒子要拿 {@link SolidClientState#placedIn}
 * 把实体和**草图镜像**拼起来现算。渲染与碰撞都用那一份结果。
 */
public final class SolidClientState {

    /** P2：全局零件定义集合（不按维度分桶）。 */
    private static List<Solid> ALL = List.of();

    private SolidClientState() {
    }

    /** 收到全局全量同步：整份替换。 */
    public static void accept(final ResourceLocation dimension, final CompoundTag data) {
        // 用与服务端**同一个**解码器（SolidData.load），坏记录逐条跳过。
        final long t0 = System.nanoTime();
        final SolidData parsed = SolidData.load(data, null);
        ALL = List.copyOf(parsed.all().values());
        System.out.println("[load] solids-parse (global, recvDim=" + dimension + ") n="
                + parsed.all().size() + " ms=" + ((System.nanoTime() - t0) / 1_000_000L));
    }

    public static synchronized void clear() {
        ALL = List.of();
        placedSig = "";
        placedCache = List.of();
        BODY_CACHE.clear();
        CROSS_LOGGED.clear();
        lastDimension = null;
        lastSolids = List.of();
        lastSketches = List.of();
        evalGeneration++;
        evaluating = false;
        pendingSig = "";
    }

    /**
     * 屏幕增量同步：只替换一个文字特征的 {@link Screen}，不做全量 solids 解析。
     *
     * <p>屏幕每帧刷新时如果走全量 {@code SOLID_SYNC}，客户端会重新解析整份
     * {@code SolidData}、命中不到旧 placed 缓存，CTM/贴图边框会闪一下。
     * 这里直接替换 list 中的那一条；{@link Solid#placementHash()} 不含 Screen，
     * placed 缓存不会失效。
     */
    public static synchronized void updateScreen(final ResourceLocation dimension,
                                                 final UUID solidId,
                                                 final CompoundTag screenTag) {
        if (dimension == null || solidId == null || screenTag == null) {
            return;
        }
        final List<Solid> old = ALL;
        if (old.isEmpty()) {
            return;
        }
        final Screen screen = Screen.load(screenTag);
        if (screen == null) {
            return;
        }
        final List<Solid> next = new ArrayList<>(old);
        for (int i = 0; i < next.size(); i++) {
            final Solid solid = next.get(i);
            if (!solid.id().equals(solidId)) {
                continue;
            }
            final Solid.Shape.Text text = solid.textShape();
            if (text == null) {
                return;
            }
            next.set(i, solid.withShape(text.withScreen(screen)));
            ALL = List.copyOf(next);
            return;
        }
    }

    /** 全部实体定义（全局，忽略维度）。 */
    public static List<Solid> in(final ResourceLocation dimension) {
        return ALL;
    }

    /** 全部实体定义（全局）。 */
    public static List<Solid> current(final Level level) {
        return ALL;
    }

    /** 某个零件定义上的全部实体。 */
    public static List<Solid> ofPart(final UUID partId) {
        final List<Solid> out = new ArrayList<>();
        for (final Solid solid : ALL) {
            if (solid.body().equals(partId)) {
                out.add(solid);
            }
        }
        return out;
    }

    /** 兼容旧调用名。 */
    public static List<Solid> ofBody(final ResourceLocation dimension, final UUID body) {
        return ofPart(body);
    }

    public static List<Solid> ofBody(final Level level, final UUID body) {
        return ofPart(body);
    }

    /**
     * 把实体和草图镜像拼起来，现算出「实体 + 它的盒子」。
     *
     * <p>⚠ 这里必须用**同一个维度**的草图，而且解析不到的草图要被跳过 ——
     * 草图可能还没同步过来。渲染和碰撞都走这一个入口，免得两处各拼一次还算得不一样。
     *
     * <h2>P1.2：求值不在渲染线程做</h2>
     *
     * 几何变了的 body 交给单线程 worker；{@link #placed} 立即返回**上一次的完好结果**
     * （last-good），下一帧/下一 tick 再换成新结果。首次加载时可能短暂为空，
     * 由调用方显示“构建中”，但渲染线程不会被 CSG 卡住。
     */
    /** 上次发布的内容签名 + 结果（**每帧重算会卡死** ⇒ 必须缓存 ✓）。 */
    private static String placedSig = "";
    private static List<Solid.Placed> placedCache = List.of();

    /**
     * **按物理结构分组的二级缓存**。
     *
     * <p>为什么需要它：{@link Solid#placeAll} 一次处理**整个维度**的实体，
     * 而放置/克隆一个特征只会改变**一个结构**。以前随便加一个特征都会把
     * 所有结构的切割/圆角 CSG 全部重跑一遍 —— 实测一个 24 实体的复杂结构会让
     * 创建克隆卡住好几秒（用户反馈"克隆创建出现长时间卡顿"）。
     *
     * <p>现在先按 body 分组、各自算签名：只有**几何**真的变了的 body 才重算；
     * 只换贴图/外观时直接复用旧几何，只换 {@code Placed} 里的 {@code Solid} 包装。
     */
    private static final Map<String, BodyCache> BODY_CACHE = new HashMap<>();
    /** 跨 body 引用只打一次日志（否则每帧 plan 都会刷屏）。 */
    private static final java.util.Set<String> CROSS_LOGGED = new java.util.HashSet<>();

    private record BodyCache(String geomSig, String appearanceSig,
                             List<Solid.Placed> placed) {
    }

    /** 一个 body 的求值输入（solids 保持原顺序，签名用排序后的副本，互不影响）。 */
    private record BodyInput(UUID body, List<Solid> solids,
                             String geomSig, String appearanceSig) {
    }

    /** 一次求值计划。 */
    private record Plan(String sig, List<BodyInput> bodies,
                        List<Solid> allSolids, List<Sketch> sketches,
                        boolean crossBody, List<UUID> dirty) {
    }

    /** 客户端求值 worker：单线程，顺序执行，避免和渲染/特征图抢 CPU。 */
    private static final ExecutorService EVAL_WORKER = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "sablestopnow-model-eval");
        t.setDaemon(true);
        return t;
    });

    /** 是否还有一次几何求值在后台跑（模型视图需要等它）。 */
    private static volatile boolean evaluating;
    private static long evalGeneration;
    private static String pendingSig = "";
    /** 上一次 plan 用的镜像列表身份（每帧复用，避免反复拼完整签名）。 */
    private static ResourceLocation lastDimension;
    private static List<Solid> lastSolids = List.of();
    private static List<Sketch> lastSketches = List.of();

    public static boolean isEvaluating() {
        return evaluating;
    }

    public static synchronized List<Solid.Placed> placed(final ResourceLocation dimension) {
        final List<Solid> solids = ALL;
        final List<Sketch> sketches = SketchClientState.in(dimension);
        // 同步包没换过列表 ⇒ 内容不可能变。直接返回，避免每帧拼全量草图文案。
        if (solids == lastSolids && sketches == lastSketches) {
            return placedCache;
        }
        final Plan plan = plan(solids, sketches);
        lastDimension = dimension;
        lastSolids = solids;
        lastSketches = sketches;
        if (plan.sig().equals(placedSig)) {
            return placedCache;
        }

        // 先看哪些 body 的几何真的变了；只变外观的 body 可以直接原地换包装。
        final Map<String, BodyCache> next = new HashMap<>();
        final Map<UUID, List<Solid.Placed>> stable = new HashMap<>();
        final List<UUID> dirty = new ArrayList<>();
        for (final BodyInput bi : plan.bodies()) {
            final String key = bodyKey(bi.body());
            final BodyCache cached = BODY_CACHE.get(key);
            if (!plan.crossBody() && cached != null
                    && cached.geomSig().equals(bi.geomSig())) {
                final List<Solid.Placed> part = cached.appearanceSig().equals(bi.appearanceSig())
                        ? cached.placed()
                        : rewrap(cached.placed(), bi.solids());
                stable.put(bi.body(), part);
            } else {
                dirty.add(bi.body());
            }
        }

        if (dirty.isEmpty()) {
            final List<Solid.Placed> out = new ArrayList<>();
            for (final BodyInput bi : plan.bodies()) {
                final List<Solid.Placed> part = stable.getOrDefault(bi.body(), List.of());
                next.put(bodyKey(bi.body()),
                        new BodyCache(bi.geomSig(), bi.appearanceSig(), part));
                out.addAll(part);
            }
            publish(plan.sig(), next, out);
            return placedCache;
        }

        schedule(plan, dirty, stable);
        return placedCache;
    }

    /** 由当前全局镜像构造求值计划；签名只在这里算一次。 */
    private static Plan plan(final List<Solid> solids, final List<Sketch> sketches) {
        final java.util.LinkedHashMap<UUID, List<Solid>> groups = new java.util.LinkedHashMap<>();
        for (final Solid s : solids) {
            groups.computeIfAbsent(s.body(), k -> new ArrayList<>()).add(s);
        }
        final Map<UUID, Sketch> sketchById = new HashMap<>();
        for (final Sketch k : sketches) {
            sketchById.put(k.id(), k);
        }
        final boolean crossBody = hasCrossBodyRefs(solids);
        final List<BodyInput> bodies = new ArrayList<>(groups.size());
        final StringBuilder sig = new StringBuilder(128);
        for (final Map.Entry<UUID, List<Solid>> e : groups.entrySet()) {
            final List<Solid> bodySolids = new ArrayList<>(e.getValue());
            bodySolids.sort(java.util.Comparator.comparingInt(Solid::index)
                    .thenComparing(Solid::id));
            final String geomSig = geometrySignature(bodySolids, sketchById);
            final String appearanceSig = appearanceSignature(bodySolids);
            bodies.add(new BodyInput(e.getKey(), List.copyOf(e.getValue()), geomSig, appearanceSig));
            sig.append(e.getKey()).append(':').append(geomSig).append(':')
                    .append(appearanceSig).append(';');
        }
        final List<UUID> dirty = new ArrayList<>(bodies.size());
        if (crossBody) {
            for (final BodyInput bi : bodies) {
                dirty.add(bi.body());
            }
        }
        return new Plan(sig.toString(), List.copyOf(bodies), solids, sketches,
                crossBody, List.copyOf(dirty));
    }

    /** 把一份几何结果换到新的 {@code Solid} 包装上（贴图/文字变化时用）。 */
    private static List<Solid.Placed> rewrap(final List<Solid.Placed> old,
                                             final List<Solid> solids) {
        final Map<UUID, Solid> byId = new HashMap<>();
        for (final Solid s : solids) {
            byId.put(s.id(), s);
        }
        final List<Solid.Placed> out = new ArrayList<>(old.size());
        for (final Solid.Placed p : old) {
            final Solid next = byId.get(p.solid().id());
            if (next == null) {
                out.add(p);
                continue;
            }
            // 镜像/阵列/克隆的 Placed 用“派生特征 id + 源特征的形状/外观”做视图。
            // 直接换成派生特征本身会丢掉源外观（贴图会变成默认材质），
            // 必须回到 sources() 里找那个源，再构造同样的 view。
            if (next.shape() instanceof Solid.Shape.Mirror
                    || next.shape() instanceof Solid.Shape.Pattern
                    || next.shape() instanceof Solid.Shape.Clone) {
                final Solid source = sourceView(next, byId, p.solid());
                out.add(source == null ? p
                        : new Solid.Placed(source, p.boxes(), p.edges(), p.mesh(), p.planeNormal()));
                continue;
            }
            out.add(new Solid.Placed(next, p.boxes(), p.edges(), p.mesh(), p.planeNormal()));
        }
        return List.copyOf(out);
    }

    /**
     * 为派生特征找“它当前对应的源材料”，并构造与 placeAll 相同的 view Solid。
     * 找不到时返回 null（保留旧包装，宁可外观晚一帧，也不要换成错误材质）。
     */
    private static Solid sourceView(final Solid derived, final Map<UUID, Solid> byId,
                                    final Solid oldView) {
        final List<UUID> sources = switch (derived.shape()) {
            case Solid.Shape.Mirror m -> m.sources();
            case Solid.Shape.Pattern p -> p.sources();
            case Solid.Shape.Clone c -> c.sources();
            default -> List.of();
        };
        for (final UUID sid : sources) {
            final Solid src = byId.get(sid);
            if (src == null) {
                continue;
            }
            // 源必须和旧 view 是同一个材料（同一个草图 + 同一个成形参数）。
            if (!src.sketchId().equals(oldView.sketchId())
                    || !src.shape().equals(oldView.shape())) {
                continue;
            }
            return new Solid(oldView.id(), oldView.body(), src.sketchId(),
                    oldView.index(), src.shape(), src.appearance());
        }
        return null;
    }

    private static String bodyKey(final UUID body) {
        return body.toString();
    }

    private static void publish(final String sig, final Map<String, BodyCache> next,
                                final List<Solid.Placed> out) {
        placedSig = sig;
        BODY_CACHE.clear();
        BODY_CACHE.putAll(next);
        placedCache = List.copyOf(out);
    }

    private static void schedule(final Plan plan, final List<UUID> dirty,
                                 final Map<UUID, List<Solid.Placed>> stable) {
        if (evaluating && plan.sig().equals(pendingSig)) {
            return; // 同一份目标已经在跑，不重复排队
        }
        final long generation = ++evalGeneration;
        pendingSig = plan.sig();
        evaluating = true;
        final java.util.Set<UUID> dirtySet = new java.util.HashSet<>(dirty);
        final Map<UUID, List<Solid.Placed>> stableSnapshot = new HashMap<>(stable);
        EVAL_WORKER.execute(() -> evaluate(plan, dirtySet, stableSnapshot, generation));
    }

    private static void evaluate(final Plan plan, final java.util.Set<UUID> dirty,
                                 final Map<UUID, List<Solid.Placed>> stable,
                                 final long generation) {
        try {
            final long t0 = System.nanoTime();
            final Map<UUID, List<Solid.Placed>> byBody = new HashMap<>();
            if (plan.crossBody()) {
                // 跨 body 引用必须整体求值，否则镜像/圆角会看不到另一个 body 的几何。
                final List<Solid.Placed> all = GeometryRuntime.backend().placeAll(
                        plan.allSolids(), plan.sketches());
                for (final Solid.Placed p : all) {
                    byBody.computeIfAbsent(p.solid().body(), k -> new ArrayList<>()).add(p);
                }
            } else {
                for (final BodyInput bi : plan.bodies()) {
                    if (dirty.contains(bi.body())) {
                        byBody.put(bi.body(), List.copyOf(
                                GeometryRuntime.backend().placeAll(bi.solids(), plan.sketches())));
                    }
                }
            }
            final List<Solid.Placed> out = new ArrayList<>();
            final Map<String, BodyCache> next = new HashMap<>();
            for (final BodyInput bi : plan.bodies()) {
                final List<Solid.Placed> part = dirty.contains(bi.body())
                        ? byBody.getOrDefault(bi.body(), List.of())
                        : stable.getOrDefault(bi.body(), List.of());
                next.put(bodyKey(bi.body()),
                        new BodyCache(bi.geomSig(), bi.appearanceSig(), part));
                out.addAll(part);
            }
            synchronized (SolidClientState.class) {
                if (generation != evalGeneration) {
                    return; // 被更新的数据/请求取代
                }
                publish(plan.sig(), next, out);
                evaluating = false;
                pendingSig = "";
            }
            System.out.println("[load] placed-async bodies=" + plan.bodies().size()
                    + " dirty=" + dirty.size() + " crossBody=" + plan.crossBody()
                    + " out=" + out.size()
                    + " ms=" + ((System.nanoTime() - t0) / 1_000_000L));
        } catch (final Throwable t) {
            synchronized (SolidClientState.class) {
                if (generation == evalGeneration) {
                    evaluating = false;
                    pendingSig = "";
                    // 让下一帧重新走 plan/重试，而不是被“列表身份没变”提前返回挡住。
                    lastDimension = null;
                }
            }
            System.err.println("[load] placed-async failed: " + t);
            t.printStackTrace();
        }
    }

    /**
     * 一个 body 的**几何**签名：排序后的实体 + 它引用的草图完整内容。
     *
     * <p>不含外观。草图必须包含平面、图元顺序、变量、约束内容 ——
     * 只哈希数量和变量会漏掉“改约束类型/移动草图平面”的情况。
     */
    private static String geometrySignature(final List<Solid> bodySolids,
                                            final Map<UUID, Sketch> sketchById) {
        final StringBuilder sb = new StringBuilder(96);
        for (final Solid s : bodySolids) {
            // 文字/触发点不产生 Placed，移动它们不需要重跑 CSG。
            if (s.shape() instanceof Solid.Shape.Text
                    || s.shape() instanceof Solid.Shape.TriggerPoint) {
                continue;
            }
            sb.append(s.id()).append(':').append(s.index()).append(':')
                    .append(s.geometryHash()).append(';');
            final Sketch k = sketchById.get(s.sketchId());
            if (k != null) {
                appendSketchSignature(sb, k);
            }
        }
        return sb.toString();
    }

    /** 一个 body 的**外观**签名：只影响 Placed 的 Solid 包装，不影响几何。 */
    private static String appearanceSignature(final List<Solid> bodySolids) {
        final StringBuilder sb = new StringBuilder(64);
        for (final Solid s : bodySolids) {
            sb.append(s.id()).append(':')
                    .append(s.appearance() == null ? 0 : s.appearance().hashCode())
                    .append(';');
        }
        return sb.toString();
    }

    /** 草图完整内容签名：平面 + 图元 + 变量 + 约束。 */
    private static void appendSketchSignature(final StringBuilder sb, final Sketch k) {
        sb.append("sk:").append(k.id()).append(':').append(k.body()).append(':');
        final SketchPlane p = k.plane();
        if (p == null) {
            sb.append("-;");
        } else {
            appendVec(sb, p.origin());
            appendVec(sb, p.axisU());
            appendVec(sb, p.axisV());
        }
        sb.append("v:");
        for (final double v : k.variables()) {
            sb.append(Double.doubleToLongBits(v)).append(',');
        }
        sb.append(";e:");
        for (final Sketch.Entity e : k.entities()) {
            sb.append(e.kind()).append(':');
            for (final int v : e.vars()) {
                sb.append(v).append(',');
            }
            sb.append(e.cw()).append(';');
        }
        sb.append(";c:");
        for (final Sketch.Constraint c : k.constraints()) {
            sb.append(c.kind()).append(':');
            for (final int o : c.operands()) {
                sb.append(o).append(',');
            }
            sb.append(Double.doubleToLongBits(c.value())).append(';');
        }
        sb.append(';');
    }

    private static void appendVec(final StringBuilder sb, final org.joml.Vector3dc v) {
        sb.append(Double.doubleToLongBits(v.x())).append(',')
                .append(Double.doubleToLongBits(v.y())).append(',')
                .append(Double.doubleToLongBits(v.z())).append(';');
    }

    /** 有没有跨 body 的特征引用（有就退回整维度求值）。 */
    private static boolean hasCrossBodyRefs(final List<Solid> solids) {
        final Map<UUID, UUID> bodyOf = new HashMap<>();
        for (final Solid s : solids) {
            bodyOf.put(s.id(), s.body());
        }
        for (final Solid s : solids) {
            final UUID own = s.body();
            if (s.shape() instanceof final Solid.Shape.Fillet f) {
                for (final Solid.Shape.EdgeRef ref : f.edges()) {
                    if (isOtherBody(bodyOf, ref.solidId(), own, s, "fillet-edge")) {
                        return true;
                    }
                }
            }
            if (s.shape() instanceof final Solid.Shape.Mirror m) {
                if (isOtherBody(bodyOf, m.planeSolidId(), own, s, "mirror-plane")) {
                    return true;
                }
                for (final UUID src : m.sources()) {
                    if (isOtherBody(bodyOf, src, own, s, "mirror-source")) {
                        return true;
                    }
                }
            }
            if (s.shape() instanceof final Solid.Shape.Pattern p) {
                for (final UUID src : p.sources()) {
                    if (isOtherBody(bodyOf, src, own, s, "pattern-source")) {
                        return true;
                    }
                }
            }
            if (s.shape() instanceof final Solid.Shape.Clone c) {
                for (final UUID src : c.sources()) {
                    if (isOtherBody(bodyOf, src, own, s, "clone-source")) {
                        return true;
                    }
                }
            }
            if (s.shape() instanceof final Solid.Shape.Plane p) {
                if (isOtherBody(bodyOf, p.sourceSolid(), own, s, "plane-source")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 只有"这个 id **确实存在**且属于另一个 body"才算跨 body。
     *
     * <p>⚠ 以前把"查不到这个 id"（源特征已被删/还没同步）也当成跨 body ⇒
     * 整维度退回全局求值，所有 body 的缓存全作废。实测每次改模型都会重跑
     * 8–13 秒（用户反馈的"克隆/进存档卡顿"）；而一个悬空引用根本不需要
     * 别的 body 参与，不应该触发全局回退。
     */
    private static boolean isOtherBody(final Map<UUID, UUID> bodyOf, final UUID ref,
                                       final UUID own, final Solid owner, final String what) {
        if (ref == null) {
            return false;
        }
        final UUID refBody = bodyOf.get(ref);
        if (refBody == null) {
            return false; // 悬空引用：跳过（该特征本来就算不出来）
        }
        if (refBody.equals(own)) {
            return false;
        }
        final String logKey = own + "|" + owner.id() + "|" + what + "|" + ref;
        if (CROSS_LOGGED.add(logKey)) {
            System.out.println("[load] cross-body-ref body=" + own + " feature="
                    + owner.index() + " kind=" + what + " ref=" + ref + " refBody=" + refBody);
        }
        return true;
    }

    public static List<Solid.Placed> placed(final Level level) {
        return placed(level.dimension().location());
    }

    /**
     * 某个 body 的 `Placed` 子列表（**同一份缓存实例**，供动画分组按实例身份缓存）。
     *
     * <p>为什么不在调用方自己 filter：`placed()` 在内容不变时返回的是同一个
     * `placedCache` 实例，动画分组就能用“这个子列表实例有没有换过”判断要不要重算；
     * 每次现 filter 会让实例永远不同，缓存必然失效。全局列表换新时这里统一清空。
     */
    private static List<Solid.Placed> bodyViewSource;
    private static final Map<UUID, List<Solid.Placed>> BODY_VIEWS = new HashMap<>();

    /** 某个零件定义的求值结果（定义局部系，全局共享）。 */
    public static List<Solid.Placed> placedOfPart(final Level level, final UUID partId) {
        return placedOfPart(level.dimension().location(), partId);
    }

    public static synchronized List<Solid.Placed> placedOfPart(final ResourceLocation dimension,
                                                               final UUID partId) {
        final List<Solid.Placed> all = placed(dimension);
        if (all != bodyViewSource) {
            bodyViewSource = all;
            BODY_VIEWS.clear();
        }
        if (partId == null) {
            return List.of();
        }
        return BODY_VIEWS.computeIfAbsent(partId, b -> {
            final List<Solid.Placed> out = new ArrayList<>();
            for (final Solid.Placed p : all) {
                if (p != null && p.solid() != null && b.equals(p.solid().body())) {
                    out.add(p);
                }
            }
            return List.copyOf(out);
        });
    }

    /** 兼容旧调用名；参数实际上是零件定义 id（旧数据里等于 body id）。 */
    public static List<Solid.Placed> placedOfBody(final Level level, final UUID body) {
        return placedOfPart(level, body);
    }

    public static List<Solid.Placed> placedOfBody(final ResourceLocation dimension, final UUID body) {
        return placedOfPart(dimension, body);
    }

    /** 按 id 找一个实体（编辑/删除时用）。 */
    public static Solid byId(final ResourceLocation dimension, final UUID id) {
        for (final Solid solid : in(dimension)) {
            if (solid.id().equals(id)) {
                return solid;
            }
        }
        return null;
    }

    public static Solid byId(final Level level, final UUID id) {
        return byId(level.dimension().location(), id);
    }

    /** 全局实体定义总数（自检/日志用）。 */
    public static int total() {
        return ALL.size();
    }

    /** 只读快照，测试用。 */
    public static List<Solid> snapshot() {
        return Collections.unmodifiableList(ALL);
    }
}
