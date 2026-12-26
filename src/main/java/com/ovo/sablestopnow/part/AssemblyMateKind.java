package com.ovo.sablestopnow.part;

import java.util.Locale;

/** 新装配体内部配合类型（§6）。 */
public enum AssemblyMateKind {
    COINCIDENT,
    DISTANCE,
    ANGLE,
    CONCENTRIC,
    TANGENT;

    public String id() {
        return name().toLowerCase(Locale.ROOT);
    }

    public String labelKey() {
        return "part.mate.kind." + id();
    }

    public boolean needsValue() {
        return this == DISTANCE || this == ANGLE;
    }

    public static AssemblyMateKind byId(final String raw) {
        if (raw == null) {
            return null;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (final RuntimeException ignored) {
            return null;
        }
    }
}
