package com.ovo.sablestopnow.geometry.eval;

import com.ovo.sablestopnow.sketch.Features;
import com.ovo.sablestopnow.sketch.SolidMesh;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 精确拓扑图缓存：几何后端在 bake 时把 {@link Features.Graph} 按渲染网格实例注册；
 * {@code Features.of/ofNow} 命中后直接使用精确拓扑，不再从三角网格重建。
 *
 * <p>键只按网格**身份**比较（绝不调用 {@code SolidMesh.Mesh.hashCode()}，它会遍历
 * 全部顶点/索引），弱引用保证网格被回收后缓存项自动消失。
 */
public final class GeometryTopologyCache {

    private static final class MeshId extends WeakReference<SolidMesh.Mesh> {
        private final int hash;

        private MeshId(final SolidMesh.Mesh mesh) {
            super(mesh);
            this.hash = System.identityHashCode(mesh);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(final Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof final MeshId that)) {
                return false;
            }
            final SolidMesh.Mesh mine = get();
            return mine != null && mine == that.get();
        }
    }

    private static final Map<MeshId, Features.Graph> CACHE =
            Collections.synchronizedMap(new WeakHashMap<>());

    private GeometryTopologyCache() {
    }

    public static void register(final SolidMesh.Mesh mesh, final Features.Graph graph) {
        if (mesh == null || graph == null) {
            return;
        }
        CACHE.put(new MeshId(mesh), graph);
    }

    public static Features.Graph get(final SolidMesh.Mesh mesh) {
        if (mesh == null) {
            return null;
        }
        return CACHE.get(new MeshId(mesh));
    }

    public static void clear() {
        CACHE.clear();
    }
}
