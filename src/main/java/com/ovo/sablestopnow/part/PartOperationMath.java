package com.ovo.sablestopnow.part;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 零件级克隆 / 阵列 / 镜像的纯变换逻辑 + 关联绑定读写（P4，可离线测试）。
 *
 * <p>操作结果实例以 {@code driver=operation.id} 关联；持久化参数中额外保存
 * {@code bindings}（instance/source/slot），因此：
 * <ul>
 *   <li>源实例变换变化时只需重算已有绑定的结果变换；</li>
 *   <li>“使独立”移除绑定后不会被后续重算重新生成；</li>
 *   <li>编辑操作参数时只增删缺少/超范围的槽位。</li>
 * </ul>
 * 不支持实例缩放：克隆的缩放输入在参数里保留但被忽略并固定为 1。
 */
public final class PartOperationMath {

    public static final String BINDINGS = "bindings";

    private PartOperationMath() {
    }

    /** 一个结果绑定：结果实例、源实例、槽位编号。 */
    public record Binding(UUID instanceId, UUID sourceId, int slot) {
    }

    /** 创建操作时的默认参数（无 bindings）。 */
    public static CompoundTag defaultParams(final PartOperation.Kind kind) {
        final CompoundTag params = new CompoundTag();
        switch (kind) {
            case CLONE -> {
                params.putDouble("tx", 2.0);
                params.putDouble("ty", 0.0);
                params.putDouble("tz", 0.0);
                params.putDouble("rx", 0.0);
                params.putDouble("ry", 0.0);
                params.putDouble("rz", 0.0);
            }
            case PATTERN -> {
                params.putDouble("d1x", 1.0);
                params.putDouble("d1y", 0.0);
                params.putDouble("d1z", 0.0);
                params.putInt("n1", 2);
                params.putDouble("s1", 2.0);
                params.putDouble("d2x", 0.0);
                params.putDouble("d2y", 0.0);
                params.putDouble("d2z", 1.0);
                params.putInt("n2", 1);
                params.putDouble("s2", 2.0);
            }
            case MIRROR -> {
                params.putDouble("ox", 0.0);
                params.putDouble("oy", 0.0);
                params.putDouble("oz", 0.0);
                params.putDouble("nx", 1.0);
                params.putDouble("ny", 0.0);
                params.putDouble("nz", 0.0);
            }
        }
        return params;
    }

    /** 槽位数量（不含源本体）：0 = 该操作无有效结果。 */
    public static int slotCount(final PartOperation.Kind kind, final CompoundTag params) {
        if (kind == null || params == null) {
            return 0;
        }
        return switch (kind) {
            case CLONE -> 1;
            case MIRROR -> 1;
            case PATTERN -> {
                final int n1 = clampCount(params.getInt("n1"));
                final int n2 = clampCount(params.getInt("n2"));
                yield Math.max(0, n1 * n2 - 1);
            }
        };
    }

    /** PATTERN 槽位 1..N 对应的 (i,j,偏移)，slot=0 是源本体（不生成）。 */
    public static boolean patternOffset(final CompoundTag params, final int slot,
                                        final Vector3d out) {
        if (params == null || out == null || slot <= 0) {
            return false;
        }
        final int n1 = clampCount(params.getInt("n1"));
        final int n2 = clampCount(params.getInt("n2"));
        if (n1 < 1 || n2 < 1 || slot >= n1 * n2) {
            return false;
        }
        final int i = slot / n2;
        final int j = slot % n2;
        final Vector3d d1 = new Vector3d(
                finite(params.getDouble("d1x"), 1.0),
                finite(params.getDouble("d1y"), 0.0),
                finite(params.getDouble("d1z"), 0.0));
        final Vector3d d2 = new Vector3d(
                finite(params.getDouble("d2x"), 0.0),
                finite(params.getDouble("d2y"), 0.0),
                finite(params.getDouble("d2z"), 1.0));
        normalize(d1);
        normalize(d2);
        final double s1 = finite(params.getDouble("s1"), 0.0);
        final double s2 = finite(params.getDouble("s2"), 0.0);
        out.set(d1).mul(s1 * i);
        out.fma(s2 * j, d2);
        return true;
    }

    /** 生成某源实例在给定槽位的结果变换。groupCentroid 仅 CLONE 使用（体局部）。 */
    public static InstanceTransform resultTransform(final PartOperation.Kind kind,
                                                    final CompoundTag params,
                                                    final InstanceTransform source,
                                                    final Vector3d groupCentroid,
                                                    final int slot) {
        if (kind == null || params == null || source == null) {
            return null;
        }
        return switch (kind) {
            case CLONE -> cloneTransform(source, params, groupCentroid);
            case PATTERN -> patternTransform(source, params, slot);
            case MIRROR -> mirrorTransform(source, params);
        };
    }

    /** 克隆：绕源组质心旋转（X/Y/Z 欧拉角，度），再平移；不支持缩放。 */
    public static InstanceTransform cloneTransform(final InstanceTransform source,
                                                   final CompoundTag params,
                                                   final Vector3d groupCentroid) {
        if (source == null) {
            return null;
        }
        final double tx = finite(params == null ? 0.0 : params.getDouble("tx"), 0.0);
        final double ty = finite(params == null ? 0.0 : params.getDouble("ty"), 0.0);
        final double tz = finite(params == null ? 0.0 : params.getDouble("tz"), 0.0);
        final double rx = Math.toRadians(finite(params == null ? 0.0 : params.getDouble("rx"), 0.0));
        final double ry = Math.toRadians(finite(params == null ? 0.0 : params.getDouble("ry"), 0.0));
        final double rz = Math.toRadians(finite(params == null ? 0.0 : params.getDouble("rz"), 0.0));
        final Vector3d center = groupCentroid == null
                ? new Vector3d(source.x(), source.y(), source.z()) : groupCentroid;
        final Matrix4d m = new Matrix4d();
        m.translation(tx, ty, tz);
        m.translate(center.x, center.y, center.z);
        m.rotateX(rx);
        m.rotateY(ry);
        m.rotateZ(rz);
        m.translate(-center.x, -center.y, -center.z);
        m.mul(source.matrix());
        return safeFromMatrix(m);
    }

    /** 阵列：结果 = 源平移 offset（方向归一化后乘以间距）。 */
    public static InstanceTransform patternTransform(final InstanceTransform source,
                                                     final CompoundTag params,
                                                     final int slot) {
        if (source == null) {
            return null;
        }
        final Vector3d offset = new Vector3d();
        if (!patternOffset(params, slot, offset)) {
            return null;
        }
        final Matrix4d m = new Matrix4d().translation(offset.x, offset.y, offset.z)
                .mul(source.matrix());
        return safeFromMatrix(m);
    }

    /** 镜像：把整个实例变换（含已有镜像标志）关于体局部平面 (o, n) 反射。 */
    public static InstanceTransform mirrorTransform(final InstanceTransform source,
                                                    final CompoundTag params) {
        if (source == null || params == null) {
            return null;
        }
        final Vector3d o = new Vector3d(
                finite(params.getDouble("ox"), 0.0),
                finite(params.getDouble("oy"), 0.0),
                finite(params.getDouble("oz"), 0.0));
        final Vector3d n = new Vector3d(
                finite(params.getDouble("nx"), 1.0),
                finite(params.getDouble("ny"), 0.0),
                finite(params.getDouble("nz"), 0.0));
        if (n.lengthSquared() < 1.0e-12) {
            return null;
        }
        n.normalize();
        return reflect(source, o, n);
    }

    /** 关于平面 (point o, unit normal n) 反射一个实例变换。 */
    public static InstanceTransform reflect(final InstanceTransform source,
                                            final Vector3d o, final Vector3d n) {
        if (source == null || o == null || n == null || n.lengthSquared() < 1.0e-12) {
            return null;
        }
        final Vector3d normal = new Vector3d(n).normalize();
        // F(p) = S p + 2 (o·n) n，其中 S = I - 2 n n^T。
        final Matrix4d f = new Matrix4d().identity();
        f.m00(1.0 - 2.0 * normal.x * normal.x);
        f.m01(-2.0 * normal.x * normal.y);
        f.m02(-2.0 * normal.x * normal.z);
        f.m10(-2.0 * normal.y * normal.x);
        f.m11(1.0 - 2.0 * normal.y * normal.y);
        f.m12(-2.0 * normal.y * normal.z);
        f.m20(-2.0 * normal.z * normal.x);
        f.m21(-2.0 * normal.z * normal.y);
        f.m22(1.0 - 2.0 * normal.z * normal.z);
        final double on = o.dot(normal);
        f.m30(2.0 * on * normal.x);
        f.m31(2.0 * on * normal.y);
        f.m32(2.0 * on * normal.z);
        final Matrix4d result = f.mul(source.matrix());
        return safeFromMatrix(result);
    }

    private static InstanceTransform safeFromMatrix(final Matrix4d matrix) {
        try {
            return InstanceTransform.fromMatrix(matrix);
        } catch (final IllegalArgumentException ignored) {
            return null;
        }
    }

    // ============ bindings NBT ============

    public static List<Binding> bindings(final CompoundTag params) {
        final List<Binding> out = new ArrayList<>();
        if (params == null) {
            return out;
        }
        final ListTag list = params.getList(BINDINGS, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            final CompoundTag b = list.getCompound(i);
            if (!b.hasUUID("instance") || !b.hasUUID("source")) {
                continue;
            }
            final UUID instance = b.getUUID("instance");
            final UUID source = b.getUUID("source");
            if (instance != null && source != null) {
                out.add(new Binding(instance, source, b.getInt("slot")));
            }
        }
        return out;
    }

    public static void setBindings(final CompoundTag params, final List<Binding> bindings) {
        if (params == null) {
            return;
        }
        final ListTag list = new ListTag();
        if (bindings != null) {
            for (final Binding b : bindings) {
                if (b == null || b.instanceId() == null || b.sourceId() == null) {
                    continue;
                }
                final CompoundTag t = new CompoundTag();
                t.put("instance", NbtUtils.createUUID(b.instanceId()));
                t.put("source", NbtUtils.createUUID(b.sourceId()));
                t.putInt("slot", b.slot());
                list.add(t);
            }
        }
        params.put(BINDINGS, list);
    }

    /** 把一个参数副本（保留 bindings）与另一个来源合并：用于服务端更新操作参数。 */
    public static CompoundTag mergeParams(final CompoundTag existing, final CompoundTag incoming) {
        final CompoundTag out = existing == null ? new CompoundTag() : existing.copy();
        if (incoming != null) {
            for (final String key : incoming.getAllKeys()) {
                if (!BINDINGS.equals(key)) {
                    out.put(key, incoming.get(key).copy());
                }
            }
        }
        return out;
    }

    private static int clampCount(final int raw) {
        return Math.max(1, Math.min(64, raw));
    }

    private static double finite(final double value, final double fallback) {
        return Double.isFinite(value) ? value : fallback;
    }

    private static void normalize(final Vector3d v) {
        if (v.lengthSquared() < 1.0e-12) {
            v.set(0, 0, 0);
        } else {
            v.normalize();
        }
    }
}
