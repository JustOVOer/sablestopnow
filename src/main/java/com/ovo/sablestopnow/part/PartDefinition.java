package com.ovo.sablestopnow.part;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 零件库里唯一且编号不变的零件定义。
 *
 * <p>草图/特征/动画/拓扑引用与内容 hash 都不直接塞在这里：它们仍由全局的
 * {@code SketchData/SolidData/AnimationData/TopoData} 持有，owner 等于本 id。
 * 这个 record 只保存定义层元数据（名称与收藏夹）。
 */
public record PartDefinition(UUID id, String name, List<PartFavorite> favorites) {

    public PartDefinition {
        Objects.requireNonNull(id, "part definition id");
        name = name == null || name.isBlank() ? defaultName(id) : name.trim();
        favorites = favorites == null ? List.of() : List.copyOf(favorites);
    }

    public static PartDefinition create(final UUID id, final String name) {
        return new PartDefinition(id, name, List.of());
    }

    public static String defaultName(final UUID id) {
        return "Part-" + id.toString().substring(0, 8);
    }

    public PartDefinition withName(final String next) {
        return new PartDefinition(id, next, favorites);
    }

    public PartDefinition withFavorites(final List<PartFavorite> next) {
        return new PartDefinition(id, name, next);
    }
}
