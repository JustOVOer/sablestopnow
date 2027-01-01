package com.ovo.sablestopnow.geometry.api;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 索引三角网格：逆时针朝外，单位方块。
 * {@code positions} 长度为 3*nv；{@code indices} 长度为 3*nt。
 *
 * @param positions      顶点位置
 * @param indices        三角形索引
 * @param normals        可选：每三角形 3 个角法线（9*nt）
 * @param triangleFaceIds 可选：每三角形一个面 id（nt）
 * @param faceRanges     可选：逐面三角形范围
 */
public record TessellatedMesh(double[] positions, int[] indices,
                              @Nullable double[] normals,
                              @Nullable int[] triangleFaceIds,
                              @Nullable List<FaceRange> faceRanges) {

    /** 连续的一组面内三角形。 */
    public record FaceRange(int faceId, int triangleStart, int triangleCount) {
    }
}
