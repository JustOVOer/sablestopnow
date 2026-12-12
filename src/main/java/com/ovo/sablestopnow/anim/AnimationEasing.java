package com.ovo.sablestopnow.anim;

/** CC 任意模式每一步的平滑方式。 */
public enum AnimationEasing {
    LINEAR("linear") {
        @Override public double apply(final double u) { return u; }
    },
    EASE_IN("ease_in") {
        @Override public double apply(final double u) { return u * u; }
    },
    EASE_OUT("ease_out") {
        @Override public double apply(final double u) { return 1.0 - (1.0 - u) * (1.0 - u); }
    },
    EASE_IN_OUT("ease_in_out") {
        @Override public double apply(final double u) {
            return u < 0.5 ? 2.0 * u * u : 1.0 - 2.0 * (1.0 - u) * (1.0 - u);
        }
    },
    SMOOTHSTEP("smoothstep") {
        @Override public double apply(final double u) { return u * u * (3.0 - 2.0 * u); }
    };

    private final String id;

    AnimationEasing(final String id) {
        this.id = id;
    }

    public String id() {
        return this.id;
    }

    public abstract double apply(double u);

    public static AnimationEasing fromId(final String value) {
        if (value != null) {
            for (final AnimationEasing easing : values()) {
                if (easing.id.equalsIgnoreCase(value)) {
                    return easing;
                }
            }
        }
        return LINEAR;
    }
}
