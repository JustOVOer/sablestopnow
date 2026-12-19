package com.ovo.sablestopnow.client.anim;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationClientState;
import com.ovo.sablestopnow.anim.AnimationKey;
import com.ovo.sablestopnow.anim.ModelGroups;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4d;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 把动画系统接到 {@link AnimationRender} 上：按实例取矩阵，定义分组缓存共享。
 */
public final class AnimationRenderSource implements AnimationRender.Source {

    /** instanceId -> 每分量复合矩阵（每帧清空）。 */
    private final Map<UUID, Matrix4d[]> frameCache = new HashMap<>();
    private final java.util.Set<AnimationKey> loggedInvalid = new java.util.HashSet<>();

    @Override
    public void beginFrame() {
        this.frameCache.clear();
    }

    @Override
    @Nullable
    public Matrix4d forFace(@Nullable final UUID instanceId, final Solid.Placed placed,
                            final int faceIndex) {
        if (instanceId == null || placed == null || placed.solid() == null) {
            return null;
        }
        final UUID partId = placed.solid().body();
        final ModelGroups.Body groups = groupsOf(partId);
        if (groups == null) {
            return null;
        }
        final int component = groups.componentOfFace(placed, faceIndex);
        if (component < 0) {
            return null;
        }
        if (com.ovo.sablestopnow.client.model.ModelMode.isOn()) {
            // 预览矩阵在定义局部空间；所有引用同一实例的渲染都适用。
            return AnimUi.previewMatrix(partId, component);
        }
        return matricesOf(instanceId, partId, groups)[component];
    }

    @Override
    @Nullable
    public Matrix4d forPoint(@Nullable final UUID instanceId, final Solid.Placed placed,
                             final double x, final double y, final double z) {
        if (instanceId == null || placed == null || placed.solid() == null) {
            return null;
        }
        final UUID partId = placed.solid().body();
        final ModelGroups.Body groups = groupsOf(partId);
        if (groups == null) {
            return null;
        }
        final int component = groups.componentOfPoint(placed,
                new org.joml.Vector3d(x, y, z));
        if (component < 0) {
            return null;
        }
        if (com.ovo.sablestopnow.client.model.ModelMode.isOn()) {
            return AnimUi.previewMatrix(partId, component);
        }
        return matricesOf(instanceId, partId, groups)[component];
    }

    // ================================================================

    @Nullable
    private ModelGroups.Body groupsOf(final UUID partId) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        return ModelGroups.cached(SolidClientState.placedOfPart(mc.level, partId));
    }

    private Matrix4d[] matricesOf(final UUID instanceId, final UUID partId,
                                  final ModelGroups.Body groups) {
        final Matrix4d[] cached = this.frameCache.get(instanceId);
        if (cached != null && cached.length == groups.componentCount()) {
            return cached;
        }
        final Matrix4d[] out = new Matrix4d[groups.componentCount()];
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            this.frameCache.put(instanceId, out);
            return out;
        }
        for (final Animation animation : AnimationClientState.ofPart(partId)) {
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
                if (this.loggedInvalid.add(new AnimationKey(instanceId, animation.id()))) {
                    SablestopNow.LOGGER.warn("[anim-invalidate] id={} instance={} groups={}/{}",
                            animation.id().toString().substring(0, 8),
                            instanceId.toString().substring(0, 8), match.length, countValid(match));
                }
                continue;
            }
            if (!any) {
                continue;
            }
            final Matrix4d m = AnimationClientState.matrixOf(instanceId, animation);
            for (final int id : match) {
                out[id] = out[id] == null ? new Matrix4d(m) : new Matrix4d(m).mul(out[id]);
            }
        }
        this.frameCache.put(instanceId, out);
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
     * 某个实例某分量的复合矩阵（定义局部空间）。
     *
     * @param overrideId 只把该动画替换成 overrideT，其余动画用运行期 t
     */
    @Nullable
    public static Matrix4d componentMatrix(final UUID instanceId, final UUID partId,
                                           final int component,
                                           @Nullable final UUID overrideId,
                                           final double overrideT) {
        if (instanceId == null || partId == null || component < 0) {
            return null;
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return null;
        }
        final ModelGroups.Body groups = ModelGroups.cached(
                SolidClientState.placedOfPart(mc.level, partId));
        if (component >= groups.componentCount()) {
            return null;
        }
        Matrix4d out = null;
        boolean affected = false;
        for (final Animation animation : AnimationClientState.ofPart(partId)) {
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
            final Matrix4d m = override
                    ? animation.matrixAt(overrideT)
                    : AnimationClientState.matrixOf(instanceId, animation);
            out = out == null ? new Matrix4d(m) : new Matrix4d(m).mul(out);
        }
        return out == null && affected ? new Matrix4d() : out;
    }

    /** 旧签名：仅当该定义在当前维度只有一个可见实例时兼容使用。 */
    @Nullable
    public static Matrix4d componentMatrix(final UUID partId, final int component,
                                           @Nullable final UUID overrideId,
                                           final double overrideT) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || partId == null) {
            return null;
        }
        final ResourceLocation dim = mc.level.dimension().location();
        final java.util.List<PartInstance> instances = PartClientState.instancesOfPart(dim, partId);
        if (instances.isEmpty()) {
            return componentMatrix(partId, partId, component, overrideId, overrideT);
        }
        PartInstance only = null;
        int count = 0;
        for (final PartInstance instance : instances) {
            if (instance.visible()) {
                only = instance;
                count++;
            }
        }
        if (count != 1) {
            return null;
        }
        return componentMatrix(only.id(), partId, component, overrideId, overrideT);
    }
}
