package com.ovo.sablestopnow.geometry.api;

import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidMesh;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * 应用层几何门面：UI、服务端、蓝图与客户端状态只通过它取几何。
 *
 * <p>迁移期（S1）的输入/输出仍是现有的 {@link Solid} / {@link Sketch} /
 * {@link Solid.Placed} 类型，由 {@code geometry.legacy.LegacyGeometryBackend}
 * 原样转发现有实现，保证行为不变。S2/S3 会逐步把这里的兼容方法替换成
 * {@code BodyPlan}/{@code EvaluatedSolid} 与精确内核契约，但调用方不需要知道
 * 底层是 CSG/Manifold 还是 smlibpy。
 *
 * <p>带 {@code Legacy compatibility} 标记的方法只是为了在分离阶段把旧内核依赖
 * 收敛到一个入口，后续阶段会删除或迁到内核接口。
 */
public interface ModelGeometryBackend {

    BackendInfo info();

    /** 把一批实体求值成渲染/碰撞共用的布局结果；等价于旧的 {@code Solid.placeAll}。 */
    List<Solid.Placed> placeAll(Collection<Solid> solids, Collection<Sketch> sketches);

    /** 只对选中特征求值（克隆预览）；等价于旧的 {@code Solid.evaluateSelected}。 */
    List<Solid.SelectedEval> evaluateSelected(Collection<Solid> solids, Collection<Sketch> sketches,
                                              Collection<UUID> selectedIds);

    /** 克隆/预览用的单个特征包围盒；{@code null} 表示无法计算。 */
    @Nullable
    double[] featureBounds(Solid solid, Collection<Solid> bodySolids, Collection<Sketch> sketches);

    /**
     * Legacy compatibility：2D 轮廓并集三角化（原 Manifold 兜底）。
     *
     * @return 三角面列表；原生库不可用或输入无效时返回 {@code null}
     */
    @Nullable
    List<double[][]> triangulateContours(List<double[]> contours);

    /**
     * Legacy compatibility：共面三角形 2D 并集（原 {@code ManifoldBridge.unionContours}）。
     *
     * @return 环列表；失败时返回 {@code null}
     */
    @Nullable
    List<List<double[]>> unionContours(List<double[]> contours);

    /**
     * Legacy compatibility：原生整圈/部分回转（原 {@code ManifoldBridge.revolve}）。
     *
     * @return 回转网格；失败时返回 {@code null}
     */
    @Nullable
    SolidMesh.Mesh revolveContours(List<double[]> contours, int segments, double degrees);

    /**
     * Legacy compatibility：从网格棱查相邻面法线与凸凹。
     *
     * @return {@code {n1x,n1y,n1z,n2x,n2y,n2z,convex?1:0}}；找不到返回 {@code null}
     */
    @Nullable
    double[] filletEdgeInfo(SolidMesh.Mesh mesh, Vector3dc a, Vector3dc b);

    /** Legacy compatibility：从网格棱查两个相邻面法线。 */
    @Nullable
    Vector3d[] filletFaceNormals(SolidMesh.Mesh mesh, Vector3dc a, Vector3dc b);

    /** Legacy compatibility：圆角楔块的象限探测（求值用 CSG 点测试，预览用盒）。 */
    int filletQuadrant(Predicate<Vector3d> inside, Vector3d a, Vector3d b,
                       Vector3d n1, Vector3d n2, double radius, double[] quadrantData);

    /** 生成圆角预览楔块三角面。 */
    List<Vector3d[]> filletPreviewTriangles(FilletPreviewSpec spec);
}
