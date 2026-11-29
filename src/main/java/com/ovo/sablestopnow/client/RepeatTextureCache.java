package com.ovo.sablestopnow.client;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.opengl.GL11;

import java.util.HashMap;
import java.util.Map;

/**
 * **独立 REPEAT 贴图缓存**：把图集里的某张方块贴图拷出来，注册成一张**自己的、可平铺**的纹理。
 *
 * <h2>为什么必须这么做（这是贴图问题的根本解法）</h2>
 * 方块贴图打在**图集**里，UV 一超过 [0,1] 就采到相邻的别的贴图，所以**不能靠纹理自身的 repeat 平铺**。
 * 项目此前只能把 UV 折进该贴图在图集里的子矩形（对 UV 取小数 `frac`），而那带来一个**必然的错误**：
 *
 * <blockquote>
 * `frac` 必须发生在 **fragment 采样前的最后一刻**；做在顶点/CPU 阶段时，
 * 三角形内部会在**两个不同的贴图周期之间做线性插值** → 结果必然是垃圾
 * （用户实测："四个角的 `frac` 各自回绕、插值出垃圾"、"大面积单色 / 三角块"）。
 * </blockquote>
 *
 * <p>把贴图拷成一张带 **REPEAT** 环绕的独立纹理之后，`frac` **整个消失**：
 * UV 可以自由超过 1，平铺、无缝，而且 mipmap 更干净（图集的 mip 会混进邻块）。
 *
 * <h2>取图路径（不是"猜 PNG 文件名"）</h2>
 * 从**精灵内容**取原图：{@code TextureAtlasSprite.contents().getOriginalImage()}。
 * 这样对"模型引用别的 mod 的贴图""拼接过的精灵"都成立，不需要反查模型 JSON。
 *
 * <h2>⚠ 已知边界（诚实登记）</h2>
 * <ul>
 *   <li><b>动画贴图</b>（水/岩浆/火）：精灵每帧都在变，这里拷的是静态原图 → 结果是静止的。
 *       这类方块应回退到图集路线（见 {@link #isAnimated}）。</li>
 *   <li>每种方块一张 GL 纹理。方块贴图 16×16，内存可忽略；
 *       代价是**打断批处理**（同一模型用到几种贴图就几次 draw call）。</li>
 * </ul>
 */
public final class RepeatTextureCache {

    private RepeatTextureCache() {
    }

    private static final Map<String, ResourceLocation> CACHE = new HashMap<>();
    /** 连接材质的“无边框底图 + 边框环”两张动态纹理。 */
    public record Connected(ResourceLocation base, ResourceLocation border,
                            ResourceLocation bandH, ResourceLocation bandV,
                            float borderU, float borderV) {
    }

    private static final Map<String, Connected> CONNECTED = new HashMap<>();
    private static final Map<String, Boolean> HAS_CONNECTED = new HashMap<>();

    /** 这个方块是否存在 {@code <贴图>_connected.png}（Create 机壳等）✓。 */
    public static boolean hasConnectedVariant(@Nullable final String blockId) {
        if (blockId == null || blockId.isBlank()) {
            return false;
        }
        final Boolean cached = HAS_CONNECTED.get(blockId);
        if (cached != null) {
            return cached;
        }
        boolean found = false;
        try {
            final Minecraft mc = Minecraft.getInstance();
            final TextureAtlasSprite sprite = SolidTextureCache.previewSprite(blockId);
            if (sprite != null) {
                final ResourceLocation tex = sprite.contents().name();
                String path = tex.getPath();
                if (!path.startsWith("textures/")) {
                    path = "textures/" + path;
                }
                if (path.endsWith(".png")) {
                    path = path.substring(0, path.length() - 4);
                }
                final ResourceLocation sibling = ResourceLocation.fromNamespaceAndPath(
                        tex.getNamespace(), path + "_connected.png");
                found = mc.getResourceManager().getResource(sibling).isPresent();
                if (!found) {
                    final ResourceLocation id = ResourceLocation.tryParse(blockId);
                    if (id != null) {
                        final ResourceLocation fallback = ResourceLocation.fromNamespaceAndPath(
                                id.getNamespace(),
                                "textures/block/" + id.getPath() + "_connected.png");
                        found = mc.getResourceManager().getResource(fallback).isPresent();
                    }
                }
                com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                        "[ctm] detect {} sprite={} sibling={} found={}",
                        blockId, tex, sibling, found);
            }
        } catch (final Throwable ignored) {
        }
        HAS_CONNECTED.put(blockId, found);
        return found;
    }

    /**
     * **失败也要记**（负缓存）。
     *
     * <p>⚠ 漏了它会变成性能黑洞：{@link #of} 在渲染循环里**每帧每个实体**都会被调用，
     * 而失败的原因（动画贴图、拷贝失败）是**稳定**的 —— 不记住就意味着每帧都重新解析
     * 方块模型、遍历动画帧。用户报的"MSPT 十几万"里有我这一份责任。
     */
    private static final java.util.Set<String> FAILED = new java.util.HashSet<>();

    /**
     * 取得（必要时创建）某方块贴图的 REPEAT 版本。
     *
     * @return 可直接给 {@code RenderType.entityCutoutNoCull(...)} 用的贴图位置；失败返回 null
     */
    @Nullable
    public static ResourceLocation of(@Nullable final String blockId) {
        if (blockId == null || blockId.isBlank() || FAILED.contains(blockId)) {
            return null;
        }
        final ResourceLocation cached = CACHE.get(blockId);
        if (cached != null) {
            return cached;
        }
        try {
            final Minecraft mc = Minecraft.getInstance();
            final TextureAtlasSprite sprite = SolidTextureCache.previewSprite(blockId);
            if (sprite == null) {
                FAILED.add(blockId);
                return null;
            }
            if (isAnimated(sprite)) {
                // 动画贴图拷成静态图会"冻住"，不如让调用方回退到图集路线
                FAILED.add(blockId);
                return null;
            }
            final NativeImage src = sprite.contents().getOriginalImage();
            if (src == null) {
                FAILED.add(blockId);
                return null;
            }
            final int w = src.getWidth();
            final int h = src.getHeight();
            // ⚠ 必须**拷贝**：DynamicTexture 会接管并最终 close 掉这张图，
            //   而 src 属于精灵、是共享的 —— 直接传进去会把图集里的图关掉（灾难性）。
            final NativeImage copy = new NativeImage(src.format(), w, h, false);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    copy.setPixelRGBA(x, y, src.getPixelRGBA(x, y));
                }
            }
            final DynamicTexture tex = new DynamicTexture(copy);
            tex.upload();
            final ResourceLocation loc = mc.getTextureManager().register(
                    "sablestopnow_repeat/" + blockId.replace(':', '_').replace('/', '_'), tex);
            // ⚠ **显式设 REPEAT**：不想依赖 DynamicTexture 内部要不要写 clamp。
            //   研究报告指出 `.mcmeta` 的 clamp 在 1.21.1 是否生效"文档自相矛盾"，
            //   所以这里不靠任何间接行为，直接设 GL 参数。
            GlStateManager._bindTexture(tex.getId());
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
            // 16 像素 = 1 方块：用 NEAREST，避免线性过滤在贴图接缝处混出软边
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GlStateManager._bindTexture(0);
            CACHE.put(blockId, loc);
            return loc;
        } catch (final Throwable t) {
            // 失败就返回 null，让调用方回退到图集路线 —— 贴图做不出来不该把渲染弄崩
            FAILED.add(blockId);
            return null;
        }
    }

    /** 这个方块的贴图是不是动画（有多个唯一帧）。 */
    private static boolean isAnimated(final TextureAtlasSprite sprite) {
        try {
            return sprite.contents().getUniqueFrames().count() > 1;
        } catch (final Throwable t) {
            return false;
        }
    }

    /** 资源重载时清空（GL 纹理已被释放，缓存必须跟着失效）。 */
    public static void clear() {
        CACHE.clear();
        CONNECTED.clear();
        HAS_CONNECTED.clear();
        FAILED.clear();
    }

    /**
     * 连接材质的**边框拆分** ✓
     *
     * <p>方块模型给的是“全边框”贴图（例如 Create 机壳的金属外框）。
     * 这里从同一张原图的**边缘像素**得到两块：
     * <ul>
     *   <li>{@code base}：把最外圈像素用相邻内圈像素填平 ⇒ 无边框底图；</li>
     *   <li>{@code border}：只保留最外圈，中心透明 ⇒ 沿模型面边缘贴的边框环。</li>
     * </ul>
     * 等价于“全边框 − 无边框 = 边框”，但不需要额外资源包。
     */
    @Nullable
    public static Connected connected(@Nullable final String blockId) {
        if (blockId == null || blockId.isBlank() || FAILED.contains(blockId)) {
            return null;
        }
        final Connected cached = CONNECTED.get(blockId);
        if (cached != null) {
            return cached;
        }
        try {
            final Minecraft mc = Minecraft.getInstance();
            final TextureAtlasSprite sprite = SolidTextureCache.previewSprite(blockId);
            if (sprite == null || isAnimated(sprite)) {
                FAILED.add(blockId);
                return null;
            }
            final NativeImage src = sprite.contents().getOriginalImage();
            if (src == null) {
                FAILED.add(blockId);
                return null;
            }
            final int w = src.getWidth();
            final int h = src.getHeight();
            final int seedB = Math.max(1, Math.min(w, h) / 16);
            final NativeImage loadedConnected = loadConnectedImage(mc, sprite, blockId);
            final int[] tile = loadedConnected == null ? null
                    : chooseBorderlessTile(loadedConnected, w, h);
            final int tileCols = loadedConnected == null ? 1 : Math.max(1, loadedConnected.getWidth() / w);
            final int tileRows = loadedConnected == null ? 1 : Math.max(1, loadedConnected.getHeight() / h);
            final NativeImage base = new NativeImage(src.format(), w, h, false);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    final int sx = Math.max(seedB, Math.min(w - 1 - seedB, x));
                    final int sy = Math.max(seedB, Math.min(h - 1 - seedB, y));
                    final int basePx;
                    if (loadedConnected != null && tile != null
                            && loadedConnected.getWidth() >= tileCols * w
                            && loadedConnected.getHeight() >= tileRows * h) {
                        basePx = loadedConnected.getPixelRGBA(tile[0] * w + x, tile[1] * h + y);
                    } else if (loadedConnected != null
                            && loadedConnected.getWidth() == w
                            && loadedConnected.getHeight() == h) {
                        basePx = loadedConnected.getPixelRGBA(x, y);
                    } else {
                        basePx = src.getPixelRGBA(sx, sy);
                    }
                    base.setPixelRGBA(x, y, basePx);
                }
            }
            // ★ 边框厚度也要从“有边框 − 无边框”里测，不能假设固定 1px。
            //   Create 机壳的铜框是 2px；固定 1px 会只剩半圈。
            final int b = detectBorderWidth(src, base);
            final NativeImage ring = new NativeImage(src.format(), w, h, false);
            int borderPixels = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    final boolean edge = x < b || y < b || x >= w - b || y >= h - b;
                    int ringPx = 0;
                    if (edge) {
                        // ★ 边框 = 有边框原图 − 无边框底图（只比较边缘带）
                        final int srcPx = src.getPixelRGBA(x, y);
                        if (pixelDiff(srcPx, base.getPixelRGBA(x, y)) > 24) {
                            ringPx = srcPx;
                            borderPixels++;
                        }
                    }
                    ring.setPixelRGBA(x, y, ringPx);
                }
            }
            if (borderPixels == 0) {
                // 原图本身和 _connected 底图完全相同（没有可提取的边框）：
                // 退回到“原图最外圈”，至少让显式连接材质仍有边框。
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        if (x < b || y < b || x >= w - b || y >= h - b) {
                            ring.setPixelRGBA(x, y, src.getPixelRGBA(x, y));
                        }
                    }
                }
            }
            if (loadedConnected != null) {
                loadedConnected.close();
            }
            final String key = blockId.replace(':', '_').replace('/', '_');
            final ResourceLocation baseTex = registerRepeat(mc, "sablestopnow_ctm_base/" + key, base);
            final ResourceLocation borderTex = registerRepeat(mc, "sablestopnow_ctm_border/" + key, ring);
            // ★★ 单向边框带（用户要求）：CTM 边框应当等价于
            //   「上下两边有边框、左右联通的贴图」−「无边框贴图」。
            //   直接用整圈 ring 沿边平铺时，每个格子长度都会把**转角**也贴上来
            //   （左/右边框在上下边框带里的那几列），看起来一段一个拐角、很不连贯。
            //   ⇒ 这里把上下带两端的转角列用**相邻的非角列**填平、左右带同理，
            //     得到的 bh / bv 沿边方向是连续可平铺的。
            final int bx0 = Math.min(b, w / 2);
            final int bx1 = Math.max(bx0, w - 1 - b);
            final int by0 = Math.min(b, h / 2);
            final int by1 = Math.max(by0, h - 1 - b);
            final NativeImage bandHImg = new NativeImage(src.format(), w, h, false);
            final NativeImage bandVImg = new NativeImage(src.format(), w, h, false);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    if (y < b || y >= h - b) {
                        // 上下带：x 夹到非转角区（避掉左右边框的拐角像素）
                        final int cx = Math.max(bx0, Math.min(bx1, x));
                        bandHImg.setPixelRGBA(x, y, ring.getPixelRGBA(cx, y));
                    }
                    if (x < b || x >= w - b) {
                        // 左右带：y 夹到非转角区（避掉上下边框的拐角像素）
                        final int cy = Math.max(by0, Math.min(by1, y));
                        bandVImg.setPixelRGBA(x, y, ring.getPixelRGBA(x, cy));
                    }
                }
            }
            final ResourceLocation bandH = registerRepeat(mc,
                    "sablestopnow_ctm_border_h/" + key, bandHImg);
            final ResourceLocation bandV = registerRepeat(mc,
                    "sablestopnow_ctm_border_v/" + key, bandVImg);
            final Connected out = new Connected(baseTex, borderTex, bandH, bandV,
                    (float) b / (float) w, (float) b / (float) h);
            CONNECTED.put(blockId, out);
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[ctm] generated borderless/border for {} {}x{} b={} borderPixels={}",
                    blockId, w, h, b, borderPixels);
            return out;
        } catch (final Throwable t) {
            com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                    "[ctm] failed to build connected texture for {}: {}", blockId, t.toString());
            FAILED.add(blockId);
            return null;
        }
    }

    /** 读取同名 {@code _connected.png}（存在时直接作为无边框底图）。 */
    @Nullable
    private static NativeImage loadConnectedImage(final Minecraft mc,
                                                  final TextureAtlasSprite sprite,
                                                  final String blockId) {
        try {
            final ResourceLocation tex = sprite.contents().name();
            String path = tex.getPath();
            if (!path.startsWith("textures/")) {
                path = "textures/" + path;
            }
            if (path.endsWith(".png")) {
                path = path.substring(0, path.length() - 4);
            }
            ResourceLocation loc = ResourceLocation.fromNamespaceAndPath(
                    tex.getNamespace(), path + "_connected.png");
            var res = mc.getResourceManager().getResource(loc);
            if (res.isEmpty()) {
                final ResourceLocation id = ResourceLocation.tryParse(blockId);
                if (id != null) {
                    loc = ResourceLocation.fromNamespaceAndPath(id.getNamespace(),
                            "textures/block/" + id.getPath() + "_connected.png");
                    res = mc.getResourceManager().getResource(loc);
                }
            }
            if (res.isPresent()) {
                try (java.io.InputStream in = res.get().open()) {
                    return NativeImage.read(in);
                }
            }
        } catch (final Throwable ignored) {
        }
        return null;
    }

    /** 两张 NativeImage 像素的 RGBA 通道差之和（边框提取阈值用）。 */
    private static int pixelDiff(final int a, final int b) {
        return Math.abs(((a >>> 24) & 0xFF) - ((b >>> 24) & 0xFF))
                + Math.abs(((a >>> 16) & 0xFF) - ((b >>> 16) & 0xFF))
                + Math.abs(((a >>> 8) & 0xFF) - ((b >>> 8) & 0xFF))
                + Math.abs((a & 0xFF) - (b & 0xFF));
    }

    /** 从“有边框 − 无边框”的差异里测连续边框厚度（像素）。 */
    private static int detectBorderWidth(final NativeImage src, final NativeImage base) {
        final int w = src.getWidth();
        final int h = src.getHeight();
        final int max = Math.max(1, Math.min(w, h) / 4);
        int best = 1;
        for (int depth = 0; depth < max; depth++) {
            int total = 0;
            int diff = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    final int dist = Math.min(Math.min(x, w - 1 - x),
                            Math.min(y, h - 1 - y));
                    if (dist != depth) {
                        continue;
                    }
                    total++;
                    if (pixelDiff(src.getPixelRGBA(x, y), base.getPixelRGBA(x, y)) > 24) {
                        diff++;
                    }
                }
            }
            // 边框内圈至少 90% 像素都不同；Create 机壳第 2 圈是 100%，
            // 第 3 圈开始混入木纹差异（约 84%），于是厚度停在 2px。
            if (total > 0 && diff >= total * 0.9) {
                best = depth + 1;
            } else {
                break;
            }
        }
        return Math.max(1, best);
    }

    /** 从 Create 的 CTM 图集里挑“四周都连接”的无边框 tile：边缘与内圈最接近。 */
    @Nullable
    private static int[] chooseBorderlessTile(final NativeImage img,
                                              final int tw, final int th) {
        final int cols = img.getWidth() / tw;
        final int rows = img.getHeight() / th;
        if (cols <= 1 && rows <= 1) {
            return null;
        }
        int bestI = -1;
        int bestJ = -1;
        long bestDiff = Long.MAX_VALUE;
        for (int j = 0; j < rows; j++) {
            for (int i = 0; i < cols; i++) {
                boolean opaque = true;
                long diff = 0;
                int count = 0;
                for (int y = 0; y < th; y++) {
                    for (int x = 0; x < tw; x++) {
                        final int argb = img.getPixelRGBA(i * tw + x, j * th + y);
                        final int a = (argb >>> 24) & 0xFF;
                        if (a < 40) {
                            opaque = false;
                        }
                        final int ix = Math.max(1, Math.min(tw - 2, x));
                        final int iy = Math.max(1, Math.min(th - 2, y));
                        final int inner = img.getPixelRGBA(i * tw + ix, j * th + iy);
                        final boolean edge = x == 0 || y == 0 || x == tw - 1 || y == th - 1;
                        if (edge) {
                            diff += Math.abs(((argb >>> 16) & 0xFF) - ((inner >>> 16) & 0xFF))
                                    + Math.abs(((argb >>> 8) & 0xFF) - ((inner >>> 8) & 0xFF))
                                    + Math.abs((argb & 0xFF) - (inner & 0xFF));
                            count++;
                        }
                    }
                }
                if (opaque && count > 0 && diff < bestDiff) {
                    bestDiff = diff;
                    bestI = i;
                    bestJ = j;
                }
            }
        }
        return bestI < 0 ? null : new int[] {bestI, bestJ};
    }

    static ResourceLocation registerRepeat(final Minecraft mc, final String name,
                                           final NativeImage image) {
        final DynamicTexture tex = new DynamicTexture(image);
        tex.upload();
        final ResourceLocation loc = mc.getTextureManager().register(name, tex);
        GlStateManager._bindTexture(tex.getId());
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GlStateManager._bindTexture(0);
        return loc;
    }
}
