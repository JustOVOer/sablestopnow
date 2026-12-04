package com.ovo.sablestopnow.anim;

import java.util.List;
import java.util.UUID;

/**
 * 动画选中的一个**模型组**（三角面级连通分量）的持久化引用。
 *
 * <p>不存三角面下标：几何一改下标就漂移，会静默动到错误的面上。这里存的是
 * **几何指纹** + 统计量；运行时重新标注后按指纹匹配，匹配不到就把动画判为失效
 * （右树标红、要求重选，见设计文档 Q1）。
 *
 * @param fingerprint 排序后三角形质心/包围盒的稳定哈希（含 bbox，区分同形不同位的副本）
 * @param tris        三角形数（快速校验）
 * @param bbox        {minX,minY,minZ,maxX,maxY,maxZ}，量化后精确比较
 * @param featureIds  贡献这个分量的特征 id（展开显示/诊断用）
 * @param anchor      分量质心（兜底/诊断）
 */
public record AnimGroupRef(long fingerprint, int tris, double[] bbox,
                           List<UUID> featureIds, double[] anchor) {

    public AnimGroupRef {
        bbox = bbox == null ? new double[6] : bbox.clone();
        featureIds = featureIds == null ? List.of() : List.copyOf(featureIds);
        anchor = anchor == null ? new double[3] : anchor.clone();
    }

    @Override
    public double[] bbox() {
        return this.bbox.clone();
    }

    @Override
    public double[] anchor() {
        return this.anchor.clone();
    }
}
