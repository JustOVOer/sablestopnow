package com.ovo.sablestopnow.geometry.api;

/** 实体变换；不支持剪切/非等比缩放。 */
public sealed interface TransformSpec
        permits TransformSpec.Mirror, TransformSpec.Translate, TransformSpec.Rotate, TransformSpec.Scale {

    record Mirror(Vec3 planePoint, Vec3 planeNormal) implements TransformSpec {
    }

    record Translate(Vec3 offset) implements TransformSpec {
    }

    record Rotate(Vec3 axisPoint, Vec3 axisDir, double angleRad) implements TransformSpec {
    }

    /** 等比缩放；与 Clone 的语义一致。 */
    record Scale(Vec3 center, double factor) implements TransformSpec {

        public Scale {
            if (!Double.isFinite(factor) || factor == 0.0) {
                throw new IllegalArgumentException("scale factor must be finite and non-zero");
            }
        }
    }
}
