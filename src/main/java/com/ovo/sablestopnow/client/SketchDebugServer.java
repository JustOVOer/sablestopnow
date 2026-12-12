package com.ovo.sablestopnow.client;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.client.model.ModelCamera;
import com.ovo.sablestopnow.network.SketchNetworking;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchClientState;
import com.ovo.sablestopnow.sketch.SketchMode;
import com.ovo.sablestopnow.sketch.SketchSession;
import com.ovo.sablestopnow.sketch.SketchSolver;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;

import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 草图调试 HTTP 服务（M5）。
 *
 * <p>只绑 {@code 127.0.0.1}，默认关闭；用启动参数
 * {@code -Dsablestopnow.sketchMcp=true} 开启。所有读写都在客户端线程执行，
 * HTTP 线程只负责 JSON 与超时。
 *
 * <p>CLI 在 {@code tools/sketch_cli.py}；MCP 适配器在 {@code tools/sketch_mcp.py}。
 * 这个类不包含任何业务求解逻辑，只把请求映射到已有的 {@link SketchClient} /
 * {@link SketchSession} 白名单方法。
 */
public final class SketchDebugServer {

    private static final Gson GSON = new Gson();
    private static final int MAX_BODY = 1 << 20;
    private static final long CLIENT_TIMEOUT_MS = 2000L;

    @Nullable
    private static HttpServer server;
    @Nullable
    private static String token;
    private static int port = 38765;

    private SketchDebugServer() {
    }

    /** 客户端构造期调用；未开启时是空操作。 */
    public static synchronized void startIfEnabled() {
        if (server != null) {
            return;
        }
        if (!Boolean.getBoolean("sablestopnow.sketchMcp")) {
            return;
        }
        port = parseInt(System.getProperty("sablestopnow.sketchMcpPort"), 38765);
        token = UUID.randomUUID().toString().replace("-", "");
        try {
            final Path dir = dataDir();
            Files.createDirectories(dir);
            final Path tokenFile = dir.resolve("sketch-mcp.token");
            Files.writeString(tokenFile, token, StandardCharsets.UTF_8);
            server = HttpServer.create(new InetSocketAddress(
                    InetAddress.getByName("127.0.0.1"), port), 0);
            server.createContext("/", SketchDebugServer::handle);
            server.setExecutor(Executors.newFixedThreadPool(2, r -> {
                final Thread t = new Thread(r, "sketch-mcp-http");
                t.setDaemon(true);
                return t;
            }));
            server.start();
            SablestopNow.LOGGER.info("[sketch-mcp] enabled port={} tokenFile={}",
                    port, tokenFile.toAbsolutePath());
        } catch (final Throwable t) {
            server = null;
            SablestopNow.LOGGER.warn("[sketch-mcp] failed to start on port {}: {}", port,
                    t.toString());
        }
    }

    public static synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
            SablestopNow.LOGGER.info("[sketch-mcp] stopped");
        }
    }

    private static int parseInt(final String value, final int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (final Throwable ignored) {
            return fallback;
        }
    }

    /**
     * token/快照目录。
     *
     * <p>开发环境里游戏进程的 cwd 是 {@code run}，而 CLI 在仓库根目录运行；
     * 两边都希望看到 {@code <repo>/run/sablestopnow}，所以 cwd 本身叫 {@code run} 时
     * 不再重复拼一层 {@code run}。
     */
    private static Path dataDir() {
        final Path cwd = Path.of("").toAbsolutePath();
        final Path name = cwd.getFileName();
        final Path base = name != null && "run".equals(name.toString())
                ? cwd : cwd.resolve("run");
        return base.resolve("sablestopnow");
    }

    // ------------------------------------------------------------------
    // HTTP
    // ------------------------------------------------------------------

    private static void handle(final HttpExchange exchange) throws IOException {
        final long t0 = System.nanoTime();
        String path = exchange.getRequestURI().getPath();
        try {
            if (!authorized(exchange)) {
                send(exchange, 401, error("unauthorized"));
                return;
            }
            final JsonObject response;
            final String method = exchange.getRequestMethod();
            if ("GET".equalsIgnoreCase(method)) {
                response = onClient(() -> handleGet(path));
            } else if ("POST".equalsIgnoreCase(method)) {
                final JsonObject body = readBody(exchange);
                response = onClient(() -> handlePost(path, body));
            } else {
                send(exchange, 405, error("method not allowed"));
                return;
            }
            send(exchange, response.has("ok") && !response.get("ok").getAsBoolean() ? 400 : 200,
                    response);
            final long ms = (System.nanoTime() - t0) / 1_000_000L;
            SablestopNow.LOGGER.info("[sketch-mcp] {} {} -> ok ms={}",
                    method, path, ms);
        } catch (final ClientTimeout e) {
            send(exchange, 503, error("client thread timeout"));
            SablestopNow.LOGGER.warn("[sketch-mcp] client-thread timeout path={}", path);
        } catch (final Throwable t) {
            send(exchange, 500, error(t.toString()));
            SablestopNow.LOGGER.warn("[sketch-mcp] {} {} failed: {}", exchange.getRequestMethod(),
                    path, t.toString());
        } finally {
            exchange.close();
        }
    }

    private static boolean authorized(final HttpExchange exchange) {
        if (token == null) {
            return false;
        }
        final String header = exchange.getRequestHeaders().getFirst("Authorization");
        final String supplied = header != null && header.startsWith("Bearer ")
                ? header.substring("Bearer ".length()) : null;
        return supplied != null && supplied.equals(token);
    }

    private static JsonObject readBody(final HttpExchange exchange) throws IOException {
        final String provided = exchange.getRequestHeaders().getFirst("Content-Length");
        if (provided != null && Long.parseLong(provided) > MAX_BODY) {
            throw new IOException("request body too large");
        }
        try (InputStream in = exchange.getRequestBody()) {
            final byte[] bytes = in.readNBytes(MAX_BODY + 1);
            if (bytes.length > MAX_BODY) {
                throw new IOException("request body too large");
            }
            final String text = new String(bytes, StandardCharsets.UTF_8);
            if (text.isBlank()) {
                return new JsonObject();
            }
            return JsonParser.parseString(text).getAsJsonObject();
        }
    }

    private static void send(final HttpExchange exchange, final int status,
                             final JsonObject body) throws IOException {
        final byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static JsonObject error(final String message) {
        final JsonObject out = new JsonObject();
        out.addProperty("ok", false);
        out.addProperty("error", message);
        return out;
    }

    // ------------------------------------------------------------------
    // GET
    // ------------------------------------------------------------------

    private static JsonObject handleGet(final String path) {
        if ("/v1/health".equals(path)) {
            final JsonObject out = ok();
            out.addProperty("version", "1");
            out.addProperty("editing", SketchClient.editing());
            out.addProperty("tokenRequired", true);
            return out;
        }
        if ("/v1/state".equals(path)) {
            final JsonObject out = state();
            writeSnapshot(out);
            return out;
        }
        if ("/v1/sketches".equals(path)) {
            return sketches();
        }
        if (path.startsWith("/v1/sketch/")) {
            return sketchByUuid(path.substring("/v1/sketch/".length()));
        }
        return error("unknown path " + path);
    }

    private static JsonObject state() {
        final JsonObject out = ok();
        out.addProperty("timestamp", System.currentTimeMillis());
        out.addProperty("editing", SketchClient.editing());
        final SketchMode mode = SketchClient.mode();
        final SketchSession session = mode.session();
        out.addProperty("stage", session == null ? "IDLE" : session.stage().name());
        out.addProperty("tool", session == null ? "SELECT" : session.tool().name());
        final Sketch work = session == null ? null : session.working();
        if (work != null) {
            out.add("sketch", sketchJson(work));
        }
        if (session != null) {
            final JsonObject s = new JsonObject();
            s.addProperty("selection", session.selectionSize());
            final JsonArray sel = new JsonArray();
            final JsonArray selLabels = new JsonArray();
            for (final Sketch.Entity e : session.selection()) {
                sel.add(indexOf(work, e));
                selLabels.add(uiLabel(work, e));
            }
            s.add("selectionIndices", sel);
            s.add("selectionLabels", selLabels);
            s.addProperty("selectedConstraint", session.selectedConstraint());
            s.addProperty("pending", session.pendingPoints().size());
            s.addProperty("undoDepth", session.undoDepth());
            s.addProperty("redoDepth", session.redoDepth());
            s.addProperty("dragging", session.isDragging());
            s.add("hover", vec2(session.hoverU(), session.hoverV()));
            out.add("session", s);
            if (work != null
                    && session.tool() == SketchSession.Tool.DIMENSION
                    && !session.selection().isEmpty()
                    && session.selection().size() <= 2) {
                final com.ovo.sablestopnow.sketch.SketchMeasure.Variant pv =
                        com.ovo.sablestopnow.sketch.SketchMeasure.preview(
                                work, session.selection(), session.hoverU(), session.hoverV(),
                                session.lockedVariant());
                if (pv != null) {
                    final JsonObject p = new JsonObject();
                    p.addProperty("labelKey", pv.labelKey());
                    p.addProperty("solverKind", pv.solverKind());
                    p.addProperty("value", pv.value());
                    p.addProperty("displayValue", Math.abs(pv.value()));
                    p.add("vars", ints(pv.vars()));
                    out.add("smartPreview", p);
                }
            }
        }
        final SketchSolver.Result r = mode.lastSolve();
        final JsonObject solver = new JsonObject();
        solver.addProperty("hasSolver", mode.hasSolver());
        solver.addProperty("ok", r != null && r.ok());
        solver.addProperty("satisfied", r != null && r.satisfied());
        solver.addProperty("unsatisfied", r == null ? -1 : r.unsatisfied());
        solver.addProperty("iterations", r == null ? -1 : r.iterations());
        solver.addProperty("scaleK", Sketch.lastScaleK());
        solver.addProperty("scaleDiag", Sketch.lastScaleDiag);
        solver.addProperty("lastError", mode.lastSolveError());
        out.add("solver", solver);
        out.addProperty("worldPerPixel", SketchStyle.worldPerPixel());
        return out;
    }

    private static void writeSnapshot(final JsonObject state) {
        try {
            final Path dir = dataDir();
            Files.createDirectories(dir);
            final Path file = dir.resolve("sketch-state.json");
            final Path tmp = dir.resolve("sketch-state.json.tmp");
            final JsonObject copy = state.deepCopy();
            copy.addProperty("stale", false);
            Files.writeString(tmp, GSON.toJson(copy), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (final java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (final Throwable t) {
            SablestopNow.LOGGER.debug("[sketch-mcp] snapshot write failed: {}", t.toString());
        }
    }

    private static JsonObject sketches() {
        final JsonObject out = ok();
        final JsonArray arr = new JsonArray();
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc.level;
        if (level != null) {
            for (final Sketch s : SketchClientState.current(level)) {
                final JsonObject j = new JsonObject();
                j.addProperty("id", s.id().toString());
                j.addProperty("body", s.body().toString());
                j.addProperty("name", s.name());
                j.addProperty("entities", s.entities().size());
                j.addProperty("constraints", s.constraints().size());
                j.addProperty("revision", s.revision());
                arr.add(j);
            }
        }
        out.add("sketches", arr);
        return out;
    }

    private static JsonObject sketchByUuid(final String raw) {
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc.level;
        if (level != null) {
            for (final Sketch s : SketchClientState.current(level)) {
                if (s.id().toString().equals(raw)) {
                    final JsonObject out = ok();
                    out.add("sketch", sketchJson(s));
                    return out;
                }
            }
        }
        return error("sketch not found: " + raw);
    }

    private static JsonObject sketchJson(final Sketch s) {
        final JsonObject out = new JsonObject();
        out.addProperty("id", s.id().toString());
        out.addProperty("body", s.body().toString());
        out.addProperty("name", s.name());
        out.addProperty("revision", s.revision());
        final JsonObject plane = new JsonObject();
        plane.add("origin", vec3(s.plane().origin()));
        plane.add("axisU", vec3(s.plane().axisU()));
        plane.add("axisV", vec3(s.plane().axisV()));
        out.add("plane", plane);
        final JsonArray vars = new JsonArray();
        for (final double v : s.variables()) {
            vars.add(v);
        }
        out.add("variables", vars);
        final JsonArray entities = new JsonArray();
        final int[] kindCounts = new int[Sketch.EntityKind.values().length];
        for (int i = 0; i < s.entities().size(); i++) {
            final Sketch.Entity e = s.entities().get(i);
            final int uiIndex = ++kindCounts[e.kind().ordinal()];
            final JsonObject j = new JsonObject();
            j.addProperty("index", i);
            j.addProperty("uiIndex", uiIndex);
            j.addProperty("uiLabel", e.kind().name() + "#" + uiIndex);
            j.addProperty("kind", e.kind().name());
            j.add("vars", ints(e.vars()));
            j.addProperty("cw", e.cw());
            j.addProperty("construction", s.isConstruction(e));
            j.addProperty("reference", s.isReference(e));
            entities.add(j);
        }
        out.add("entities", entities);
        final JsonArray constraints = new JsonArray();
        for (int i = 0; i < s.constraints().size(); i++) {
            final Sketch.Constraint c = s.constraints().get(i);
            final JsonObject j = new JsonObject();
            j.addProperty("index", i);
            j.addProperty("kind", c.kind());
            j.add("operands", ints(c.operands()));
            j.addProperty("value", c.value());
            constraints.add(j);
        }
        out.add("constraints", constraints);
        final JsonArray texts = new JsonArray();
        for (int i = 0; i < s.texts().size(); i++) {
            final Sketch.TextNote t = s.texts().get(i);
            final JsonObject j = new JsonObject();
            j.addProperty("index", i);
            j.addProperty("u", t.u());
            j.addProperty("v", t.v());
            j.addProperty("w", t.w());
            j.addProperty("h", t.h());
            j.addProperty("text", t.text());
            j.addProperty("argb", t.argb());
            j.addProperty("scale", t.scale());
            j.addProperty("rotationDeg", t.rotationDeg());
            texts.add(j);
        }
        out.add("texts", texts);
        return out;
    }

    private static int indexOf(final Sketch s, final Sketch.Entity e) {
        if (s == null) {
            return -1;
        }
        for (int i = 0; i < s.entities().size(); i++) {
            if (s.entities().get(i) == e) {
                return i;
            }
        }
        return -1;
    }

    /** 与 HUD 的“直线N/圆N…”编号一致（按 kind 从 1 开始计数）。 */
    private static String uiLabel(final Sketch s, final Sketch.Entity target) {
        if (s == null || target == null) {
            return "?";
        }
        int n = 0;
        for (final Sketch.Entity e : s.entities()) {
            if (e.kind() == target.kind()) {
                n++;
            }
            if (e == target) {
                break;
            }
        }
        return target.kind().name() + "#" + n;
    }

    private static JsonArray vec2(final double a, final double b) {
        final JsonArray arr = new JsonArray();
        arr.add(a);
        arr.add(b);
        return arr;
    }

    private static JsonArray vec3(final org.joml.Vector3dc v) {
        final JsonArray arr = new JsonArray();
        arr.add(v.x());
        arr.add(v.y());
        arr.add(v.z());
        return arr;
    }

    private static JsonArray ints(final int[] values) {
        final JsonArray arr = new JsonArray();
        for (final int v : values) {
            arr.add(v);
        }
        return arr;
    }

    // ------------------------------------------------------------------
    // POST
    // ------------------------------------------------------------------

    private static JsonObject handlePost(final String path, final JsonObject body) {
        final SketchMode mode = SketchClient.mode();
        final SketchSession session = mode.session();
        if (session == null || session.working() == null) {
            return error("not editing");
        }
        final Sketch work = session.working();
        switch (path) {
            case "/v1/tool" -> {
                final String tool = str(body, "tool", "SELECT").toUpperCase(java.util.Locale.ROOT);
                try {
                    session.setTool(SketchSession.Tool.valueOf(tool));
                } catch (final IllegalArgumentException e) {
                    return error("unknown tool " + tool);
                }
                return done(session);
            }
            case "/v1/select" -> {
                final int idx = integer(body, "entity", -1);
                if (idx < 0 || idx >= work.entities().size()) {
                    return error("entity index out of range");
                }
                if (bool(body, "additive", false)) {
                    session.toggleEntity(work.entities().get(idx));
                } else {
                    session.selectEntity(work.entities().get(idx));
                }
                return done(session);
            }
            case "/v1/variable" -> {
                final int idx = integer(body, "index", -1);
                final double value = number(body, "value", Double.NaN);
                if (idx < 0 || idx >= work.variableCount() || !Double.isFinite(value)) {
                    return error("bad variable index/value");
                }
                session.runActionVoid(() -> work.setVariable(idx, value));
                mode.solve();
                return done(session);
            }
            case "/v1/constraint/add" -> {
                final int kind = integer(body, "kind", 0);
                final double value = number(body, "value", 0.0);
                final JsonArray ops = body.has("operands")
                        ? body.getAsJsonArray("operands") : new JsonArray();
                if (kind == 0 || ops.size() == 0) {
                    return error("kind/operands required");
                }
                final int[] operands = new int[ops.size()];
                for (int i = 0; i < operands.length; i++) {
                    operands[i] = ops.get(i).getAsInt();
                }
                try {
                    SketchSolver.operandCount(kind); // 边界/未知种类校验
                } catch (final RuntimeException e) {
                    return error(e.getMessage());
                }
                session.runActionVoid(() -> work.addConstraint(kind, value, operands));
                mode.solve();
                return done(session);
            }
            case "/v1/constraint/remove" -> {
                final int idx = integer(body, "index", -1);
                if (idx < 0 || idx >= work.constraints().size()) {
                    return error("constraint index out of range");
                }
                session.runActionVoid(() -> work.removeConstraint(idx));
                if (session.selectedConstraint() >= idx) {
                    session.selectConstraint(-1);
                }
                mode.solve();
                return done(session);
            }
            case "/v1/constraint/set" -> {
                final int idx = integer(body, "index", -1);
                final double value = number(body, "value", Double.NaN);
                if (idx < 0 || idx >= work.constraints().size() || !Double.isFinite(value)) {
                    return error("bad constraint index/value");
                }
                final Sketch.Constraint c = work.constraints().get(idx);
                if (!SketchSolver.takesConstant(c.kind())) {
                    return error("constraint does not take a constant");
                }
                if (!session.setDimensionValue(c, value)) {
                    return error("constraint not found");
                }
                mode.solve();
                return done(session);
            }
            case "/v1/solve" -> {
                mode.solve();
                return done(session);
            }
            case "/v1/undo" -> {
                SketchClient.undo();
                return done(session);
            }
            case "/v1/redo" -> {
                SketchClient.redo();
                return done(session);
            }
            case "/v1/save" -> {
                SketchNetworking.sendSave(work);
                return done(session);
            }
            case "/v1/finish" -> {
                SketchClient.finish();
                return ok();
            }
            case "/v1/cancel" -> {
                SketchClient.cancel();
                return ok();
            }
            case "/v1/click" -> {
                if (!body.has("uv")) {
                    return error("uv required (screen click is not exposed yet)");
                }
                final double u = number(body.getAsJsonObject("uv"), "u", Double.NaN);
                final double v = number(body.getAsJsonObject("uv"), "v", Double.NaN);
                if (!Double.isFinite(u) || !Double.isFinite(v)) {
                    return error("bad uv");
                }
                return SketchClient.debugClickUv(u, v) ? done(session) : error("click rejected");
            }
            case "/v1/drag/start" -> {
                final int idx = integer(body, "entity", -1);
                if (idx < 0 || idx >= work.entities().size()) {
                    return error("entity index out of range");
                }
                final double u = number(body, "u", 0.0);
                final double v = number(body, "v", 0.0);
                final boolean started = session.beginDrag(work.entities().get(idx), u, v,
                        SketchStyle.pickRadiusWorld(), SketchStyle.pointPickRadiusWorld());
                if (started) {
                    SketchRenderer.setDragGhost(session.dragGhost(), work.id());
                }
                return started ? done(session)
                        : error("drag rejected (fully defined / not draggable)");
            }
            case "/v1/drag/move" -> {
                final double u = number(body, "u", Double.NaN);
                final double v = number(body, "v", Double.NaN);
                if (!Double.isFinite(u) || !Double.isFinite(v)
                        || !mode.dragTo(u, v)) {
                    return error("drag move rejected");
                }
                return done(session);
            }
            case "/v1/drag/end" -> {
                final boolean moved = session.endDrag();
                SketchRenderer.clearDragGhost();
                if (moved) {
                    SketchNetworking.sendSave(work);
                }
                final JsonObject out = done(session);
                out.addProperty("moved", moved);
                return out;
            }
            default -> {
                return error("unknown path " + path);
            }
        }
    }

    private static JsonObject done(final SketchSession session) {
        final JsonObject out = ok();
        out.addProperty("undoDepth", session.undoDepth());
        out.addProperty("redoDepth", session.redoDepth());
        out.addProperty("stateRevision", session.working() == null
                ? -1 : session.working().revision());
        return out;
    }

    private static JsonObject ok() {
        final JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.addProperty("error", (String) null);
        return out;
    }

    private static String str(final JsonObject o, final String key, final String fallback) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : fallback;
    }

    private static int integer(final JsonObject o, final String key, final int fallback) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsInt() : fallback;
    }

    private static double number(final JsonObject o, final String key, final double fallback) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsDouble() : fallback;
    }

    private static boolean bool(final JsonObject o, final String key, final boolean fallback) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsBoolean() : fallback;
    }

    // ------------------------------------------------------------------
    // client-thread marshaling
    // ------------------------------------------------------------------

    private static final class ClientTimeout extends Exception {
        ClientTimeout() {
            super("client thread timeout");
        }
    }

    private static JsonObject onClient(final java.util.concurrent.Callable<JsonObject> action)
            throws ClientTimeout {
        final Minecraft mc = Minecraft.getInstance();
        final CompletableFuture<JsonObject> future = new CompletableFuture<>();
        mc.execute(() -> {
            try {
                future.complete(action.call());
            } catch (final Throwable t) {
                future.completeExceptionally(t);
            }
        });
        try {
            return future.get(CLIENT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (final java.util.concurrent.TimeoutException e) {
            throw new ClientTimeout();
        } catch (final Exception e) {
            throw new CompletionException(e);
        }
    }
}
