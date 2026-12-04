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

    private record CachedBody(List<Solid.Placed> source, ModelGroups.Body groups) {
    }

    private final Map<UUID, CachedBody> groupsCache = new HashMap<>();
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
        return component < 0 ? null : matricesOf(body, groups)[component];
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
        return component < 0 ? null : matricesOf(body, groups)[component];
    }

    // ================================================================

    @Nullable
    private ModelGroups.Body groupsOf(final UUID body) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        final List<Solid.Placed> source = SolidClientState.placedOfBody(mc.level, body);
        final CachedBody cached = this.groupsCache.get(body);
        if (cached != null && cached.source == source) {
            return cached.groups;
        }
        final long t0 = System.nanoTime();
        final ModelGroups.Body built = ModelGroups.build(source);
        this.groupsCache.put(body, new CachedBody(source, built));
        SablestopNow.LOGGER.info("[anim-group] body={} placed={} comps={} ms={}",
                body.toString().substring(0, 8), source.size(), built.componentCount(),
                built.millis());
        // 分组变了：这一帧的矩阵作废
        this.frameCache.remove(body);
        return built;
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
}
