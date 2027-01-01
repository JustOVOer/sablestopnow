package com.ovo.sablestopnow.geometry.api;

/** 内核操作失败时抛出；所有失败都带结构化 {@link GeometryError}。 */
public final class GeometryKernelException extends RuntimeException {

    private final GeometryError error;

    public GeometryKernelException(final GeometryError error) {
        super(error.op() + ": " + error.code() + " - " + error.message());
        this.error = error;
    }

    public GeometryError error() {
        return error;
    }
}
