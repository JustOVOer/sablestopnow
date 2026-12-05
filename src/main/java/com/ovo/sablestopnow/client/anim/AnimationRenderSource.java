package com.ovo.sablestopnow.client.anim;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationClientState;
import com.ovo.sablestopnow.anim.ModelGroups;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4d;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 把动画系统接到 {@link AnimationRender} 上：按**模型组**给每个面/点取复合矩阵。
 *
 * <p>两层缓存：
 * <ul>
 *   <li>分组：按 `SolidClientState.placedOfBody` 的**列表实例**缓存；几何不变就一直复用。</li>
 *   <li>矩阵：每帧一份（{@link #beginFrame()} 清空），由所有包含该分量的动画按 order 复合。</li>
 * </ul>
 */
public final class AnimationRenderSource implements AnimationRender.Source {

    private final Map<UUID, Matrix4d[]> frameCache = new HashMap<>();
    private final java.util.Set<UUID> loggedInvalid = new java.util.HashSet<>();

    @Override
    public void beginFrame() {
        this.frameCache.clear();
    }

    @Override
    @Nullable
    public Matrix4d forFace(final Solid.Placed placed, final int faceIndex) {
        if (placed == null || placed.solid() == null) {
            return null;
        }
        final UUID body = placed.solid().body();
        final ModelGroups.Body groups = groupsOf(body);
        if (groups == null) {
            return null;
        }
        final int component = groups.componentOfFace(placed, faceIndex);
        if (component < 0) {
            return null;
        }
        // 模型视图：默认状态1，只有正在编辑的动画走预览；正常游玩走运行期 t
        if (com.ovo.sablestopnow.client.model.ModelMode.isOn()) {
            return AnimUi.previewMatrix(body, component);
        }
        return matricesOf(body, groups)[component];
    }

    @Override
    @Nullable
    public Matrix4d forPoint(final Solid.Placed placed, final double x, final double y,
                             final double z) {
        if (placed == null || placed.solid() == null) {
            return null;
        }
        final UUID body = placed.solid().body();
        final ModelGroups.Body groups = groupsOf(body);
        if (groups == null) {
            return null;
        }
        final int component = groups.componentOfPoint(placed,
                new org.joml.Vector3d(x, y, z));
        if (component < 0) {
            return null;
        }
        if (com.ovo.sablestopnow.client.model.ModelMode.isOn()) {
            return AnimUi.previewMatrix(body, component);
        }
        return matricesOf(body, groups)[component];
    }

    // ================================================================

    @Nullable
    private ModelGroups.Body groupsOf(final UUID body) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        return ModelGroups.cached(SolidClientState.placedOfBody(mc.level, body));
    }

    private Matrix4d[] matricesOf(final UUID body, final ModelGroups.Body groups) {
        final Matrix4d[] cached = this.frameCache.get(body);
        if (cached != null) {
            return cached;
        }
        final Matrix4d[] out = new Matrix4d[groups.componentCount()];
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            this.frameCache.put(body, out);
            return out;
        }
        for (final Animation animation : AnimationClientState.ofBody(body)) {
            if (!animation.valid() || animation.groups().isEmpty()) {
                continue;
            }
            final int[] match = groups.match(animation.groups());
            boolean any = false;
            boolean missing = false;
            for (final int id : match) {
                if (id < 0) {
                    missing = true;
                } else {
                    any = true;
                }
            }
            if (missing) {
                if (this.loggedInvalid.add(animation.id())) {
                    SablestopNow.LOGGER.warn("[anim-invalidate] id={} body={} groups={}/{}",
                            animation.id().toString().substring(0, 8),
                            body.toString().substring(0, 8), match.length, countValid(match));
                }
                continue;
            }
            if (!any) {
                continue;
            }
            final double t = AnimationClientState.t(animation.id());
            if (t <= 1.0e-6) {
                continue;
            }
            final Matrix4d m = animation.matrixAt(t);
            for (final int id : match) {
                out[id] = out[id] == null ? new Matrix4d(m) : new Matrix4d(m).mul(out[id]);
            }
        }
        this.frameCache.put(body, out);
        return out;
    }

    private static int countValid(final int[] ids) {
        int n = 0;
        for (final int id : ids) {
            if (id >= 0) {
                n++;
            }
        }
        return n;
    }

    /**
     * 某个分量的**复合矩阵**（所有影响它的动画按 order 叠加）。
     * 用于高亮/轨迹/幽灵：只拿当前动画自己的矩阵会落在错误位置
     * （B 同时被上下两个动画影响时，会看到“原来的地方还有一个线框”）。
     *
     * @param overrideId 只把该动画替换成 overrideT（编辑/拖拽时用），其余动画用运行期 t
     */
    @Nullable
    public static Matrix4d componentMatrix(final UUID body, final int component,
                                           @Nullable final UUID overrideId,
                                           final double overrideT) {
        if (body == null || component < 0) {
            return null;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        final ModelGroups.Body groups = ModelGroups.cached(
                SolidClientState.placedOfBody(mc.level, body));
        if (component >= groups.componentCount()) {
            return null;
        }
        Matrix4d out = null;
        boolean affected = false;
        for (final Animation animation : AnimationClientState.ofBody(body)) {
            if (!animation.valid() || animation.groups().isEmpty()) {
                continue;
            }
            final int[] match = groups.match(animation.groups());
            boolean hit = false;
            boolean missing = false;
            for (final int id : match) {
                if (id < 0) {
                    missing = true;
                } else if (id == component) {
                    hit = true;
                }
            }
            if (missing || !hit) {
                continue;
            }
            affected = true;
            final boolean override = overrideId != null && overrideId.equals(animation.id());
            final double t = override ? overrideT : AnimationClientState.t(animation.id());
            if (t <= 1.0e-6) {
                continue;
            }
            final Matrix4d m = animation.matrixAt(t);
            out = out == null ? new Matrix4d(m) : new Matrix4d(m).mul(out);
        }
        // 所有影响该分量的动画都在状态1（t≈0）时矩阵是单位阵，但分量仍然
        // **可以被右键/高亮**；返回 null 会让命中/线框直接放弃。
        return out == null && affected ? new Matrix4d() : out;
    }
}
