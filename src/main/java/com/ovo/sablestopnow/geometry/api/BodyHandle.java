package com.ovo.sablestopnow.geometry.api;

/**
 * 会话内的不透明实体句柄（值语义操作返回新句柄，不修改输入句柄）。
 * 重启/崩溃后全部失效；不是持久化 ID，不能写进存档。
 */
public record BodyHandle(long id, String backendId) {
}
