package com.ovo.sablestopnow.server;

import net.minecraft.server.level.ServerLevel;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 刚被本模组的运动学操作（模型拖动、旧配合/耦合搬运、缩放等）移动过的物理结构豁免表。
 *
 * <p>这些操作使用 teleport，会在那一 tick 造成很大的表观速度；若不豁免，开启
 * “超速自动锁定”时会把刚拖动的结构立刻钉死。本类不依赖任何配合实现。
 */
public final class KinematicMoveTracker {

    /** 豁免期（tick）：20 tick = 1 秒，足够跨过 teleport 之后那次扫描。 */
    public static final long EXEMPT_TICKS = 20L;

    private static final Map<UUID, Long> MOVED = new HashMap<>();

    private KinematicMoveTracker() {
    }

    public static void markMoved(final ServerLevel level, final UUID... bodies) {
        if (level == null || bodies == null) {
            return;
        }
        final long until = level.getGameTime() + EXEMPT_TICKS;
        for (final UUID body : bodies) {
            if (body != null) {
                MOVED.put(body, until);
            }
        }
    }

    public static boolean isMoved(final ServerLevel level, final UUID body) {
        if (level == null || body == null) {
            return false;
        }
        final Long until = MOVED.get(body);
        if (until == null) {
            return false;
        }
        if (level.getGameTime() >= until) {
            MOVED.remove(body);
            return false;
        }
        return true;
    }

    public static void clear() {
        MOVED.clear();
    }
}
