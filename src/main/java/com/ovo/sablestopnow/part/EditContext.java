package com.ovo.sablestopnow.part;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 当前编辑上下文（§5.5）：零件编辑空间 / 世界内编辑 / 普通世界。
 *
 * <p>草图归属只认这里：
 * <ul>
 *   <li>零件空间：{@code activeDefinition}；</li>
 *   <li>世界内编辑：{@code activeInstance.partId}；</li>
 *   <li>普通世界：必须有激活实例，否则不允许生成草图。</li>
 * </ul>
 *
 * <p>纯数据记录，方便离线测试，不依赖 Minecraft 客户端类。
 */
public record EditContext(Kind kind,
                          @Nullable UUID activeDefinition,
                          @Nullable UUID activeInstance,
                          @Nullable UUID activeBody) {

    public enum Kind {
        /** 单独打开零件定义；世界不渲染。PART_SPACE 允许没有实例。 */
        PART_SPACE,
        /** 在装配上下文里编辑当前实例引用的定义；世界仍渲染。 */
        WORLD_INPLACE,
        /** 普通世界；只有激活了实例才允许草图归属。 */
        NORMAL_WORLD
    }

    public EditContext {
        Objects.requireNonNull(kind, "edit context kind");
        if (kind != Kind.PART_SPACE && activeInstance != null && activeDefinition == null) {
            throw new IllegalArgumentException("instance context requires definition");
        }
    }

    public static EditContext normal() {
        return new EditContext(Kind.NORMAL_WORLD, null, null, null);
    }

    public static EditContext normalInstance(final UUID definition, final UUID instance,
                                            final UUID body) {
        return new EditContext(Kind.NORMAL_WORLD, definition, instance, body);
    }

    public static EditContext partSpace(final UUID definition) {
        return new EditContext(Kind.PART_SPACE, definition, null, null);
    }

    public static EditContext worldInPlace(final UUID definition, final UUID instance,
                                           final UUID body) {
        return new EditContext(Kind.WORLD_INPLACE, definition, instance, body);
    }

    /** 当前上下文是否允许创建草图（普通世界必须有激活实例）。 */
    public boolean canSketch() {
        if (kind == Kind.PART_SPACE) {
            return activeDefinition != null;
        }
        return activeDefinition != null && activeInstance != null;
    }

    /** 草图的归属定义；不允许时为 null（调用方应给出提示而不是生成无归属草图）。 */
    @Nullable
    public UUID sketchOwner() {
        return canSketch() ? activeDefinition : null;
    }

    /** 该上下文里渲染子结构 id；零件空间没有真实结构，返回 null。 */
    @Nullable
    public UUID renderBody() {
        return kind == Kind.PART_SPACE ? null : activeBody;
    }
}
