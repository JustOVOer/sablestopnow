package com.ovo.sablestopnow.anim;

/** 动画驱动方式。 */
public enum AnimationMode {
    /** 收到一次信号：1→2 再 2→1，结束回到状态1。 */
    PULSE("pulse"),
    /** 收到一次信号：在两个状态之间切换。 */
    TOGGLE("toggle"),
    /** 0–15 信号 → 0–1 位置（或手动连续拖动）。 */
    ANALOG("analog"),
    /** CC 任意模式：位置/旋转/单步时间/缓动全部由 CC 设置。 */
    CC("cc");

    private final String id;

    AnimationMode(final String id) {
        this.id = id;
    }

    public String id() {
        return this.id;
    }

    public static AnimationMode fromId(final String value) {
        if (value != null) {
            for (final AnimationMode mode : values()) {
                if (mode.id.equals(value)) {
                    return mode;
                }
            }
        }
        return PULSE;
    }
}
