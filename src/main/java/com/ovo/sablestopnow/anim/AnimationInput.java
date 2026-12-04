package com.ovo.sablestopnow.anim;

/** 控制来源。手动与红石输入**互斥**（见设计文档 Q5）。 */
public enum AnimationInput {
    /** 右键 / 长按拖动。 */
    MANUAL("manual"),
    /** Create 无线红石。 */
    LINK("link");

    private final String id;

    AnimationInput(final String id) {
        this.id = id;
    }

    public String id() {
        return this.id;
    }

    public static AnimationInput fromId(final String value) {
        if (value != null) {
            for (final AnimationInput input : values()) {
                if (input.id.equals(value)) {
                    return input;
                }
            }
        }
        return MANUAL;
    }
}
