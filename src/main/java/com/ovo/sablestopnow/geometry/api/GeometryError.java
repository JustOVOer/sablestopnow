package com.ovo.sablestopnow.geometry.api;

import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * 结构化错误：失败不能返回"看起来成功但无效"的 B-rep。
 */
public record GeometryError(Code code, String op, String message,
                            @Nullable String hint, boolean retryable,
                            Map<String, String> details) {

    public enum Code {
        BAD_REQUEST,
        UNSUPPORTED,
        INVALID_PROFILE,
        AXIS_CROSSES_PROFILE,
        BOOLEAN_FAILED,
        EMPTY_RESULT,
        FILLET_FAILED,
        EDGE_NOT_FOUND,
        EDGE_AMBIGUOUS,
        RESULT_NOT_SOLID,
        INVALID_RESULT,
        KERNEL_TIMEOUT,
        KERNEL_CRASH,
        UNKNOWN_HANDLE,
        INTERNAL
    }

    public GeometryError {
        message = message == null ? "" : message;
        details = Map.copyOf(details == null ? Map.of() : details);
    }

    public GeometryError(final Code code, final String op, final String message) {
        this(code, op, message, null, false, Map.of());
    }
}
