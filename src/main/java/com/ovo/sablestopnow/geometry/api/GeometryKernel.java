package com.ovo.sablestopnow.geometry.api;

import java.util.List;

/**
 * 几何内核对外的操作契约。所有操作返回新句柄、不修改输入句柄；
 * 句柄是会话级不透明 token，不能持久化。
 *
 * <p>实现（S2 legacy、S3 smlib）负责局部坐标规范化与绝对网格容差；
 * 特征顺序/依赖/EdgeRef 归属仍由 Java 侧 FeatureEvaluator 决定。
 */
public interface GeometryKernel extends AutoCloseable {

    BackendInfo info();

    BodyHandle extrude(Profile2D profile, Frame3 frame, ExtrudeSpec spec);

    BodyHandle revolve(Profile2D profile, Frame3 frame, RevolveSpec spec);

    BodyHandle booleanOp(BooleanOp op, BodyHandle target, List<BodyHandle> tools);

    BodyHandle fillet(BodyHandle target, List<EdgeSelector> edges, double radius);

    BodyHandle transform(BodyHandle source, TransformSpec transform);

    /** 一次返回拓扑、网格与精确测量；失败返回带 {@link GeometryError} 的结果。 */
    BakeResult bake(BodyHandle body, BakeSpec spec);

    MeasureInfo measure(BodyHandle body);

    void release(BodyHandle body);

    @Override
    void close();
}
