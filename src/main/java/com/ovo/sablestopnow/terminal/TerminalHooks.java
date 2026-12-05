package com.ovo.sablestopnow.terminal;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 控制终端每 tick 的扩展点。
 *
 * <p>主包不能直接引用 CC 类型（CC 是可选依赖）。CC 集成包在加载时注册一个
 * tick 回调；没有 CC 时列表为空，方块实体照常运行。
 */
public final class TerminalHooks {

    private static final List<Consumer<ControlTerminalBlockEntity>> TICKS =
            new CopyOnWriteArrayList<>();
    private static final List<Consumer<ControlTerminalBlockEntity>> REMOVED =
            new CopyOnWriteArrayList<>();

    private TerminalHooks() {
    }

    public static void register(final Consumer<ControlTerminalBlockEntity> tick) {
        if (tick != null) {
            TICKS.add(tick);
        }
    }

    public static void registerRemoved(final Consumer<ControlTerminalBlockEntity> removed) {
        if (removed != null) {
            REMOVED.add(removed);
        }
    }

    public static void removed(final ControlTerminalBlockEntity terminal) {
        for (final Consumer<ControlTerminalBlockEntity> hook : REMOVED) {
            try {
                hook.accept(terminal);
            } catch (final RuntimeException e) {
                com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                        "[terminal] cc remove hook failed: {}", e.toString());
            }
        }
    }

    public static void tick(final ControlTerminalBlockEntity terminal) {
        for (final Consumer<ControlTerminalBlockEntity> hook : TICKS) {
            try {
                hook.accept(terminal);
            } catch (final RuntimeException e) {
                // 一个外设出错不能拖垮整个方块实体的落盘/tick。
                com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                        "[terminal] cc tick hook failed: {}", e.toString());
            }
        }
    }
}
