package com.ovo.sablestopnow.anim;

import java.util.Objects;
import java.util.UUID;

/** 动画运行期的稳定键：{@code (instanceId, animationId)}。 */
public record AnimationKey(UUID instanceId, UUID animationId) {

    public AnimationKey {
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(animationId, "animationId");
    }
}
