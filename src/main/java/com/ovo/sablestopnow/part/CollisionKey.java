package com.ovo.sablestopnow.part;

import java.util.Objects;
import java.util.UUID;

/**
 * 多实例碰撞表的复合键：{@code (instanceId, featureId)}，并携带所属 body 便于按 body 清理。
 *
 * <p>同一零件定义被放置两次时，特征 id 相同而实例 id 不同；若仍以 featureId 单独为键，
 * 第二个实例会覆盖第一个实例的碰撞体/质量记录。
 */
public record CollisionKey(UUID bodyId, UUID instanceId, UUID featureId) {

    public CollisionKey {
        Objects.requireNonNull(bodyId, "bodyId");
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(featureId, "featureId");
    }
}
