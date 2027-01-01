package com.ovo.sablestopnow.geometry.api;

/**
 * 几何后端身份信息（供日志、握手和能力判断使用）。
 *
 * @param id             稳定后端标识，例如 {@code legacy} / {@code smlib}
 * @param implementation 具体实现标识
 * @param version        实现版本
 * @param legacy         是否为迁移期的旧 CSG/Manifold 后端
 */
public record BackendInfo(String id, String implementation, String version, boolean legacy) {
}
