package com.ovo.sablestopnow.client.anim;

import com.ovo.sablestopnow.sketch.Solid;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4d;
import org.joml.Vector3d;

/**
 * 渲染期的动画矩阵入口（**纯钩子，不持有动画数据**）。
 *
 * <p>为什么要有这一层：{@code SketchRenderer} 只负责“画”，不应该知道动画的存储/网络/分组。
 * 动画系统安装一个 {@link Source}，渲染器按“面”或“局部点”向它要矩阵；
 * 没安装时全部返回 {@code null}，渲染路径与改动前逐字节一致。
 *
 * <h2>约定</h2>
 * <ul>
 *   <li>返回的矩阵作用在 **plot 局部空间**（sublevel pose 之前）。</li>
 *   <li>返回 {@code null} = 单位矩阵（渲染器走原来的快路径）。</li>
 *   <li>同一帧内请返回**稳定、不可变**的矩阵实例；渲染器可能比较它。</li>
 *   <li>法线变换由渲染器用 {@link com.ovo.sablestopnow.anim.AnimationMath#normalMatrix(Matrix4d)}
 *       现算（每面一次，不是每顶点一次）。</li>
 * </ul>
 */
public final class AnimationRender {

    /** 渲染器向动画系统要矩阵的接口。 */
    public interface Source {
        /**
         * 某个实例的 `Placed` 第 {@code faceIndex} 个渲染面的矩阵（定义局部空间）。
         * {@code instanceId == null} 兼容旧的无实例调用，返回 null。
         */
        @Nullable
        default Matrix4d forFace(@Nullable java.util.UUID instanceId, Solid.Placed placed, int faceIndex) {
            return null;
        }

        @Nullable
        default Matrix4d forFace(Solid.Placed placed, int faceIndex) {
            return forFace(null, placed, faceIndex);
        }

        @Nullable
        default Matrix4d forPoint(@Nullable java.util.UUID instanceId, Solid.Placed placed,
                                  double x, double y, double z) {
            return null;
        }

        @Nullable
        default Matrix4d forPoint(Solid.Placed placed, double x, double y, double z) {
            return forPoint(null, placed, x, y, z);
        }

        /** 每帧开始（渲染器在 {@code RenderLevelStageEvent} 里调一次）。 */
        default void beginFrame() {
        }
    }

    private static volatile Source source;

    private AnimationRender() {
    }

    /** 安装/替换数据源（P2 用）；传 {@code null} 等于关闭动画。 */
    public static void install(@Nullable final Source newSource) {
        source = newSource;
    }

    public static void clear() {
        source = null;
    }

    public static boolean active() {
        return source != null;
    }

    /** 每帧清缓存（没有 source 时是空操作）。 */
    public static void beginFrame() {
        final Source s = source;
        if (s != null) {
            s.beginFrame();
        }
    }

    @Nullable
    public static Matrix4d forFace(@Nullable final java.util.UUID instanceId,
                                   final Solid.Placed placed, final int faceIndex) {
        final Source s = source;
        if (s == null || placed == null || placed.solid() == null) {
            return null;
        }
        return s.forFace(instanceId, placed, faceIndex);
    }

    @Nullable
    public static Matrix4d forFace(final Solid.Placed placed, final int faceIndex) {
        return forFace(null, placed, faceIndex);
    }

    @Nullable
    public static Matrix4d forPoint(@Nullable final java.util.UUID instanceId,
                                    final Solid.Placed placed,
                                    final double x, final double y, final double z) {
        final Source s = source;
        if (s == null || placed == null || placed.solid() == null) {
            return null;
        }
        return s.forPoint(instanceId, placed, x, y, z);
    }

    @Nullable
    public static Matrix4d forPoint(final Solid.Placed placed,
                                    final double x, final double y, final double z) {
        return forPoint(null, placed, x, y, z);
    }

    @Nullable
    public static Matrix4d forPoint(final Solid.Placed placed, final Vector3d p) {
        return p == null ? null : forPoint(placed, p.x, p.y, p.z);
    }

    @Nullable
    public static Matrix4d forPoint(@Nullable final java.util.UUID instanceId,
                                    final Solid.Placed placed, final Vector3d p) {
        return p == null ? null : forPoint(instanceId, placed, p.x, p.y, p.z);
    }

    /** 点变换；{@code m == null} 时返回原点的副本。 */
    public static Vector3d apply(@Nullable final Matrix4d m, final Vector3d p) {
        return m == null ? new Vector3d(p) : m.transformPosition(new Vector3d(p));
    }
}
