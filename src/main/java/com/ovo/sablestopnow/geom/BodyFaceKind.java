package com.ovo.sablestopnow.geom;

/** 通用方块面/棱/点候选种类（与具体配合类型无关）。 */
public enum BodyFaceKind {
    VERTEX,
    EDGE,
    EDGE_CENTER,
    FACE,
    FACE_CENTER,
    BODY_CENTER,
    BODY_AXIS,
    BODY_PLANE;

    public boolean isBlockLevel() {
        return this == VERTEX || this == EDGE || this == EDGE_CENTER
                || this == FACE || this == FACE_CENTER;
    }

    public boolean hasDirection() {
        return this == EDGE || this == FACE || this == BODY_AXIS || this == BODY_PLANE;
    }
}
