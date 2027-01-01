package com.ovo.sablestopnow.geometry;

import com.ovo.sablestopnow.geometry.api.ModelGeometryBackend;
import com.ovo.sablestopnow.geometry.eval.ShadowGeometryBackend;
import com.ovo.sablestopnow.geometry.legacy.LegacyGeometryBackend;

import java.util.Objects;

/**
 * 几何门面的进程级入口。默认固定为 legacy（CSG + Manifold）；内部/测试开关
 * {@code -Dsablestopnow.geometry.backend=smlib} 可在首次取用时选择 S3 的 SMLib
 * sidecar 后端，{@code =shadow} 则用 legacy 渲染、同时用 SMLib 影子计算并记录差异。
 * SMLib 后端打开失败或未配置运行时会记录错误并回退 legacy。
 *
 * <p>用反射加载可选后端，避免纯几何离线检查（没有 Gson/Python）被该类牵连。
 */
public final class GeometryRuntime {

    private static final ModelGeometryBackend LEGACY = new LegacyGeometryBackend();
    /** null 表示尚未按系统属性初始化；install() 可以提前固定后端。 */
    private static volatile ModelGeometryBackend backend;

    private GeometryRuntime() {
    }

    public static ModelGeometryBackend backend() {
        ModelGeometryBackend current = backend;
        if (current != null) {
            return current;
        }
        synchronized (GeometryRuntime.class) {
            current = backend;
            if (current == null) {
                current = createDefault();
                backend = current;
            }
            return current;
        }
    }

    private static ModelGeometryBackend createDefault() {
        final String choice = System.getProperty("sablestopnow.geometry.backend", "legacy");
        final String mode = choice == null ? "legacy" : choice.trim().toLowerCase(java.util.Locale.ROOT);
        final boolean shadow = "shadow".equals(mode);
        if (!"smlib".equals(mode) && !shadow) {
            return LEGACY;
        }
        try {
            final Class<?> type = Class.forName(
                    "com.ovo.sablestopnow.geometry.smlib.SmlibGeometryBackend");
            final Object opened = type.getMethod("open").invoke(null);
            if (opened instanceof final ModelGeometryBackend smlib) {
                final ModelGeometryBackend result = shadow
                        ? new ShadowGeometryBackend(LEGACY, smlib,
                                msg -> System.err.println("[sablestopnow][shadow] " + msg))
                        : smlib;
                if (result instanceof final AutoCloseable closeable) {
                    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                        try {
                            closeable.close();
                        } catch (final Exception ignored) {
                            // Best-effort sidecar shutdown.
                        }
                    }, "sablestopnow-smlib-shutdown"));
                }
                return result;
            }
            System.err.println("[sablestopnow] SMLib backend factory returned "
                    + (opened == null ? "null" : opened.getClass().getName())
                    + "; using legacy");
        } catch (final Throwable error) {
            System.err.println("[sablestopnow] SMLib backend unavailable, using legacy: " + error);
        }
        return LEGACY;
    }

    /** 仅供测试/后续阶段切换后端；传回 {@link #legacy()} 可恢复。 */
    public static void install(final ModelGeometryBackend next) {
        backend = Objects.requireNonNull(next, "next");
    }

    public static ModelGeometryBackend legacy() {
        return LEGACY;
    }
}
