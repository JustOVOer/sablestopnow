package com.ovo.sablestopnow.anim;

import com.ovo.sablestopnow.part.PartInstance;
import org.jetbrains.annotations.Nullable;

/**
 * 实例级有效通信名：基础通信名后加 {@code #<instanceNo>}（§4.5.2 / §10.2）。
 */
public final class AnimationNames {

    private AnimationNames() {
    }

    public static String ccName(final Animation animation, @Nullable final PartInstance instance) {
        final String base = animation.ccNameOrDefault();
        return instance == null ? base : base + "#" + instance.instanceNo();
    }

    public static String channelName(final Animation animation,
                                     @Nullable final PartInstance instance) {
        final String base = animation.channelName();
        return instance == null ? base : base + "#" + instance.instanceNo();
    }
}
