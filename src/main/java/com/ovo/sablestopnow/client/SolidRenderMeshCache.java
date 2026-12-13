package com.ovo.sablestopnow.client;

import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidMesh;
import com.ovo.sablestopnow.sketch.SolidUv;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * 渲染用 UV 网格缓存。
 *
 * <p>为什么需要：{@code drawTexturedSolid} 每帧都会对每个带贴图实体调用
 * {@link SolidUv#applyTiled} / {@link SolidUv#applyForRender}，而这两个方法
 * 会新建整份顶点表和索引表。一个几万三角面的模型每帧会产生大量临时对象和 GC。
 *
 * <p>几何/材质不变时，UV 结果完全一样，可以直接复用。缓存键包含：
 * 网格实例（按**身份**弱引用）、每格几张、UV 策略、贴图/图集子矩形、投影法线。
 *
 * <p>⚠ 这里绝不能用 {@code Mesh} 当 {@link WeakHashMap} 的键：{@code Mesh.hashCode()}
 * 会遍历全部顶点/索引，每帧每个实体算一次就直接把渲染线程拖死。
 *
 * <p>只在客户端渲染线程访问；资源重载时必须 {@link #invalidate()}。
 */
public final class SolidRenderMeshCache {

    /** 每个网格最多保留几种材质/UV 组合，防止材质编辑器来回切时无限增长。 */
    private static final int MAX_VARIANTS_PER_MESH = 6;

    private record Key(double blocksPerTile, boolean meshUv, boolean repeat,
                       @Nullable ResourceLocation texture,
                       @Nullable SolidTextureCache.Faces faces,
                       @Nullable org.joml.Vector3d planeNormal) {
    }

    /** 按身份比较的弱键：哈希只算一次，不碰 Mesh 的深度 hashCode。 */
    private static final class MeshId extends WeakReference<SolidMesh.Mesh> {
        private final int hash;

        MeshId(final SolidMesh.Mesh mesh) {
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

    private static final Map<MeshId, Map<Key, SolidMesh.Mesh>> CACHE = new WeakHashMap<>();

    private SolidRenderMeshCache() {
    }

    /** 资源重载/图集换位置时清空。 */
    public static void invalidate() {
        CACHE.clear();
    }

    /**
     * 取（或构建）渲染网格。
     *
     * @param repeatTex REPEAT 贴图路线；null = 图集子矩形路线
     */
    public static SolidMesh.Mesh meshFor(final Solid.Placed placed,
                                         final SolidMesh.Mesh mesh,
                                         final SolidTextureCache.Faces faces,
                                         final double blocksPerTile,
                                         final boolean meshUv,
                                         @Nullable final ResourceLocation repeatTex) {
        if (mesh == null || mesh.isEmpty()) {
            return mesh;
        }
        final Key key = new Key(blocksPerTile, meshUv, repeatTex != null, repeatTex, faces,
                placed.planeNormal());
        final MeshId id = new MeshId(mesh);
        Map<Key, SolidMesh.Mesh> variants = CACHE.get(id);
        if (variants != null) {
            final SolidMesh.Mesh cached = variants.get(key);
            if (cached != null) {
                return cached;
            }
        } else {
            variants = new LinkedHashMap<>(4, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(final Map.Entry<Key, SolidMesh.Mesh> eldest) {
                    return size() > MAX_VARIANTS_PER_MESH;
                }
            };
            CACHE.put(id, variants);
        }
        final SolidMesh.Mesh out = repeatTex != null
                ? SolidUv.applyTiled(mesh, blocksPerTile, meshUv)
                : SolidUv.applyForRender(mesh, placed.planeNormal(), blocksPerTile,
                        faces == null ? null : faces.capUp(),
                        faces == null ? null : faces.capDown(),
                        faces == null ? null : faces.side(), meshUv);
        variants.put(key, out);
        return out;
    }
}
