package com.ovo.sablestopnow.geometry.api;

import org.joml.Vector3d;

import java.util.List;

/**
 * 圆角预览请求：UI 已完成的拾取、象限判定与 runout 选择，后端只负责生成预览三角面。
 *
 * @param points     棱折线（单段棱 2 个点；曲线链为整条折线）
 * @param n1         第一参考法线（盖面法线）
 * @param n2         第二参考法线（存档方向）
 * @param radius     圆角半径
 * @param quadrant1  {@code q1}，±1
 * @param quadrant2  {@code q2}（相对存档 {@code n2}），±1
 * @param taperStart 起点是否做 runout
 * @param taperEnd   终点是否做 runout
 * @param chain      true = 扫掠链；false = 单段棱柱
 */
public record FilletPreviewSpec(List<Vector3d> points, Vector3d n1, Vector3d n2,
                                double radius, int quadrant1, int quadrant2,
                                boolean taperStart, boolean taperEnd, boolean chain) {

    public FilletPreviewSpec {
        points = List.copyOf(points);
    }
}
