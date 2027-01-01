package com.ovo.sablestopnow.geometry.smlib;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ovo.sablestopnow.geometry.api.GeometryError;
import com.ovo.sablestopnow.geometry.api.GeometryKernelException;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * SMLibPy sidecar 的进程与 JSON-lines 客户端（S3）。
 *
 * <p>每个 JVM 一个 sidecar；请求按 id 匹配响应，读取/错误流由后台线程消费，避免
 * 管道阻塞。几何操作仍是阻塞调用，调用方必须放在后台 worker，不得在渲染线程或
 * 服务器 tick 上直接调用。
 *
 * <p>开发/测试通过系统属性提供外部 Python 与 sidecar 脚本：
 * {@code -Dsablestopnow.smlib.python=<python>}、
 * {@code -Dsablestopnow.smlib.sidecar=<sidecar.py>}；也接受环境变量
 * {@code SABLESTOPNOW_SMLIB_PYTHON}/{@code SABLESTOPNOW_SMLIB_SIDECAR}。发布版将由
 * 内嵌运行时负责设置路径，不要求玩家安装 Python。
 */
public final class SmlibKernelClient implements AutoCloseable {

    public static final int PROTOCOL = 1;
    public static final String EXPECTED_SMLIBPY = "0.6.2";

    private static final long DEFAULT_TIMEOUT_MS = 60_000L;
    private static final int STDERR_TAIL_LINES = 80;

    private final Process process;
    private final BufferedWriter writer;
    private final Gson gson = new Gson();
    private final AtomicLong nextId = new AtomicLong();
    private final Map<Long, CompletableFuture<JsonObject>> pending = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();
    private final Deque<String> stderrTail = new ArrayDeque<>();
    private final Object stderrLock = new Object();
    private final Thread readerThread;
    private final Thread stderrThread;
    private final long timeoutMs;
    private final JsonObject helloResult;
    private volatile boolean closed;

    private SmlibKernelClient(final Process process) throws IOException {
        this.process = process;
        this.writer = new BufferedWriter(new OutputStreamWriter(
                process.getOutputStream(), StandardCharsets.UTF_8));
        final BufferedReader reader = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8));
        final BufferedReader stderr = new BufferedReader(new InputStreamReader(
                process.getErrorStream(), StandardCharsets.UTF_8));
        final String timeout = System.getProperty("sablestopnow.smlib.timeoutMs");
        long configured = DEFAULT_TIMEOUT_MS;
        if (timeout != null) {
            try {
                configured = Math.max(1000L, Long.parseLong(timeout));
            } catch (final NumberFormatException ignored) {
                configured = DEFAULT_TIMEOUT_MS;
            }
        }
        this.timeoutMs = configured;
        this.readerThread = new Thread(() -> pumpResponses(reader), "sablestopnow-smlib-client");
        this.readerThread.setDaemon(true);
        this.stderrThread = new Thread(() -> pumpStderr(stderr), "sablestopnow-smlib-stderr");
        this.stderrThread.setDaemon(true);
        this.readerThread.start();
        this.stderrThread.start();
        try {
            final JsonObject hello = request("hello", req -> {
                req.addProperty("protocol", PROTOCOL);
                req.addProperty("smlibpy", EXPECTED_SMLIBPY);
            });
            final String backend = hello.has("backend") ? hello.get("backend").getAsString() : "";
            final int protocol = hello.has("protocol") ? hello.get("protocol").getAsInt() : -1;
            if (!"smlibpy".equals(backend) || protocol != PROTOCOL) {
                throw new GeometryKernelException(new GeometryError(
                        GeometryError.Code.UNSUPPORTED, "hello",
                        "unexpected sidecar handshake: backend=" + backend + " protocol=" + protocol));
            }
            this.helloResult = hello;
        } catch (final RuntimeException error) {
            close();
            throw error;
        }
    }

    /**
     * 启动内嵌 Python sidecar 并完成握手。
     *
     * <p>优先使用显式的外部开发配置（两个系统属性/环境变量）；否则从当前平台
     * jar 的内嵌 {@code runtime.zip} 解压运行时。正式发布包走内嵌路径，玩家不需要
     * 安装 Python。
     */
    public static SmlibKernelClient open() {
        String python = setting("sablestopnow.smlib.python", "SABLESTOPNOW_SMLIB_PYTHON");
        String sidecar = setting("sablestopnow.smlib.sidecar", "SABLESTOPNOW_SMLIB_SIDECAR");
        if (isBlank(python) || isBlank(sidecar)) {
            final SmlibRuntimeResolver.Runtime embedded = SmlibRuntimeResolver.resolveEmbedded();
            if (embedded != null) {
                if (isBlank(python)) {
                    python = embedded.python().toString();
                }
                if (isBlank(sidecar)) {
                    sidecar = embedded.sidecar().toString();
                }
            }
        }
        if (isBlank(sidecar)) {
            final Path fallback = Path.of("tools", "smlibpy-backend", "sidecar.py");
            if (Files.isRegularFile(fallback)) {
                sidecar = fallback.toAbsolutePath().toString();
            }
        }
        if (isBlank(python) || isBlank(sidecar)) {
            throw new GeometryKernelException(new GeometryError(
                    GeometryError.Code.BAD_REQUEST, "start",
                    "SMLib runtime is not configured",
                    "use a platform jar with embedded runtime, or set "
                            + "-Dsablestopnow.smlib.python=<python> and "
                            + "-Dsablestopnow.smlib.sidecar=<sidecar.py> for development",
                    false, Map.of()));
        }
        final ProcessBuilder pb = new ProcessBuilder(python, sidecar);
        pb.redirectErrorStream(false);
        try {
            return new SmlibKernelClient(pb.start());
        } catch (final IOException error) {
            throw new GeometryKernelException(new GeometryError(
                    GeometryError.Code.KERNEL_CRASH, "start",
                    "could not start SMLib sidecar: " + error.getMessage(),
                    "check Python path and sidecar script", true, Map.of()));
        }
    }

    private static boolean isBlank(final String value) {
        return value == null || value.isBlank();
    }

    private static String setting(final String property, final String env) {
        final String value = System.getProperty(property);
        if (value != null && !value.isBlank()) {
            return value;
        }
        return System.getenv(env);
    }

    /** 握手返回的能力/版本信息。 */
    public JsonObject helloResult() {
        return helloResult;
    }

    /** 是否仍在运行且未 close。 */
    public boolean alive() {
        return !closed && process.isAlive();
    }

    /** 最近 sidecar stderr 行（诊断用）。 */
    public String stderrTail() {
        synchronized (stderrLock) {
            return String.join("\n", stderrTail);
        }
    }

    /**
     * 发送一个请求，成功时返回响应中的 {@code result} 对象；失败抛出带结构化错误的
     * {@link GeometryKernelException}。
     */
    public JsonObject request(final String op, final Consumer<JsonObject> filler) {
        if (closed) {
            throw new GeometryKernelException(new GeometryError(
                    GeometryError.Code.KERNEL_CRASH, op, "SMLib sidecar is closed"));
        }
        final long id = nextId.incrementAndGet();
        final JsonObject request = new JsonObject();
        request.addProperty("id", id);
        request.addProperty("op", op);
        if (filler != null) {
            filler.accept(request);
        }
        final CompletableFuture<JsonObject> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            synchronized (writeLock) {
                writer.write(gson.toJson(request));
                writer.newLine();
                writer.flush();
            }
        } catch (final IOException error) {
            pending.remove(id);
            throw failure(op, "write failed: " + error.getMessage());
        }
        final JsonObject response;
        try {
            response = future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (final TimeoutException error) {
            pending.remove(id);
            abort("SMLib sidecar timed out on " + op + " after " + timeoutMs
                    + " ms; process killed");
            throw new GeometryKernelException(new GeometryError(
                    GeometryError.Code.KERNEL_TIMEOUT, op,
                    "SMLib sidecar did not answer within " + timeoutMs + " ms",
                    "the process was killed; the next geometry call will restart it",
                    true, Map.of()));
        } catch (final InterruptedException error) {
            pending.remove(id);
            Thread.currentThread().interrupt();
            throw new GeometryKernelException(new GeometryError(
                    GeometryError.Code.KERNEL_TIMEOUT, op, "interrupted while waiting for sidecar"));
        } catch (final ExecutionException error) {
            pending.remove(id);
            final Throwable cause = error.getCause();
            if (cause instanceof final GeometryKernelException kernelError) {
                throw kernelError;
            }
            throw failure(op, "sidecar response failed: " + cause);
        }
        if (!response.get("ok").getAsBoolean()) {
            throw errorOf(response, op);
        }
        final JsonElement result = response.get("result");
        return result != null && result.isJsonObject() ? result.getAsJsonObject() : new JsonObject();
    }

    private void pumpResponses(final BufferedReader reader) {
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                final String trimmed = line.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                final JsonObject response;
                try {
                    response = JsonParser.parseString(trimmed).getAsJsonObject();
                } catch (final RuntimeException parseError) {
                    failPending("sidecar emitted malformed JSON: " + trimmed);
                    continue;
                }
                if (!response.has("id") || response.get("id").isJsonNull()) {
                    continue;
                }
                final long id = response.get("id").getAsLong();
                final CompletableFuture<JsonObject> future = pending.remove(id);
                if (future != null) {
                    future.complete(response);
                }
            }
        } catch (final IOException ignored) {
            // Stream closed during shutdown.
        } finally {
            closed = true;
            failPending("SMLib sidecar exited; stderr=" + stderrTail());
        }
    }

    private void pumpStderr(final BufferedReader stderr) {
        try {
            String line;
            while ((line = stderr.readLine()) != null) {
                synchronized (stderrLock) {
                    stderrTail.addLast(line);
                    while (stderrTail.size() > STDERR_TAIL_LINES) {
                        stderrTail.removeFirst();
                    }
                }
            }
        } catch (final IOException ignored) {
            // Stream closed during shutdown.
        }
    }

    private void abort(final String reason) {
        closed = true;
        try {
            writer.close();
        } catch (final IOException ignored) {
            // Best-effort.
        }
        if (process.isAlive()) {
            process.destroyForcibly();
        }
        failPending(reason);
    }

    private void failPending(final String message) {
        for (final Map.Entry<Long, CompletableFuture<JsonObject>> entry : pending.entrySet()) {
            final CompletableFuture<JsonObject> future = entry.getValue();
            pending.remove(entry.getKey());
            future.completeExceptionally(new GeometryKernelException(new GeometryError(
                    GeometryError.Code.KERNEL_CRASH, "kernel", message, null, true, Map.of())));
        }
    }

    private static GeometryKernelException failure(final String op, final String message) {
        return new GeometryKernelException(new GeometryError(
                GeometryError.Code.KERNEL_CRASH, op, message, null, true, Map.of()));
    }

    private static GeometryKernelException errorOf(final JsonObject response, final String op) {
        final JsonObject raw = response.has("error") && response.get("error").isJsonObject()
                ? response.getAsJsonObject("error") : new JsonObject();
        final String codeName = raw.has("code") ? raw.get("code").getAsString() : "INTERNAL";
        GeometryError.Code parsedCode;
        try {
            parsedCode = GeometryError.Code.valueOf(codeName);
        } catch (final IllegalArgumentException unknown) {
            parsedCode = GeometryError.Code.INTERNAL;
        }
        final GeometryError.Code code = parsedCode;
        final String message = raw.has("message") ? raw.get("message").getAsString() : "";
        final String hint = raw.has("hint") && !raw.get("hint").isJsonNull()
                ? raw.get("hint").getAsString() : null;
        final boolean retryable = raw.has("retryable") && raw.get("retryable").getAsBoolean();
        final Map<String, String> details = new java.util.LinkedHashMap<>();
        if (raw.has("details") && raw.get("details").isJsonObject()) {
            for (final Map.Entry<String, JsonElement> entry
                    : raw.getAsJsonObject("details").entrySet()) {
                details.put(entry.getKey(), entry.getValue().toString());
            }
        }
        final String errorOp = raw.has("op") && !raw.get("op").isJsonNull()
                ? raw.get("op").getAsString() : op;
        return new GeometryKernelException(new GeometryError(code, errorOp, message, hint,
                retryable, details));
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        try {
            if (process.isAlive()) {
                final JsonObject request = new JsonObject();
                request.addProperty("id", nextId.incrementAndGet());
                request.addProperty("op", "shutdown");
                synchronized (writeLock) {
                    writer.write(gson.toJson(request));
                    writer.newLine();
                    writer.flush();
                }
                process.waitFor(2, TimeUnit.SECONDS);
            }
        } catch (final Exception ignored) {
            // Best-effort shutdown.
        } finally {
            closed = true;
            try {
                writer.close();
            } catch (final IOException ignored) {
                // Best-effort.
            }
            if (process.isAlive()) {
                process.destroy();
                try {
                    if (!process.waitFor(2, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                    }
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    process.destroyForcibly();
                }
            }
            failPending("SMLib sidecar closed");
        }
    }
}
