package com.ovo.sablestopnow.client;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import org.jetbrains.annotations.Nullable;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * **OptiFine / Continuity CTM 资源包格式**读取器（不依赖任何 CTM mod）。
 *
 * <p>支持路径：{@code assets/<ns>/optifine/ctm/**\/*.properties}
 * 以及 {@code tiles=0-4} / {@code tiles=0,1,2} 这种编号 tile。
 *
 * <p>阶段二只需要“边框”：从 CTM tile 集合里拼出完整边框环，并生成
 * 一张无边框底图。完整的 4/8 邻接 tile 选择留给下一步；这里先保证
 * 材质包里明确给出的边框能被模型面边界使用。
 *
 * <p>优先级：Create 自有 {@code _connected.png} 路径由
 * {@link RepeatTextureCache} 处理，调用方应优先使用它；本类只作为
 * 没有 Create 资源时的 CTM 格式回退。
 */
public final class OptifineCtm {

    private OptifineCtm() {
    }

    /** 一张无边框底图 + 一张透明中心的边框环。 */
    public record Border(ResourceLocation base, ResourceLocation border,
                         float borderU, float borderV, String rule) {
    }

    private record Rule(ResourceLocation properties, String method,
                        List<ResourceLocation> tiles, Set<String> matchTiles,
                        Set<String> matchBlocks, Set<String> faces) {
    }

    private static final List<Rule> RULES = new ArrayList<>();
    private static final Map<String, Rule> RULE_CACHE = new HashMap<>();
    private static final Map<String, Border> BORDER_CACHE = new HashMap<>();
    private static final Set<String> FAILED = new HashSet<>();
    private static boolean loaded;

    /** 资源重载时清空（旧 sprite / 旧贴图都可能失效）。 */
    public static void clear() {
        RULES.clear();
        RULE_CACHE.clear();
        BORDER_CACHE.clear();
        FAILED.clear();
        loaded = false;
    }

    /** 资源重载后预扫描一遍，日志里能立刻看到材质包 CTM 规则数量。 */
    public static void preload() {
        load();
    }

    /**
     * 给一个方块 id 找 OptiFine/Continuity CTM 边框；没有匹配或生成失败返回 null。
     */
    @Nullable
    public static Border border(@Nullable final String blockId) {
        if (blockId == null || blockId.isBlank() || FAILED.contains(blockId)) {
            return null;
        }
        final Border cached = BORDER_CACHE.get(blockId);
        if (cached != null) {
            return cached;
        }
        Rule rule = RULE_CACHE.get(blockId);
        if (rule == null && !RULE_CACHE.containsKey(blockId)) {
            rule = find(blockId);
            RULE_CACHE.put(blockId, rule);
        }
        if (rule == null) {
            return null;
        }
        try {
            final Border built = build(blockId, rule);
            if (built != null) {
                BORDER_CACHE.put(blockId, built);
            } else {
                FAILED.add(blockId);
            }
            return built;
        } catch (final Throwable t) {
            FAILED.add(blockId);
            com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                    "[ctm-pack] border build failed for {}: {}", blockId, t.toString());
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Properties 扫描 / 匹配
    // ------------------------------------------------------------------

    private static void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        try {
            final Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            Map<ResourceLocation, Resource> found = mc.getResourceManager()
                    .listResources("optifine/ctm",
                            loc -> loc.getPath().endsWith(".properties"));
            if (found.isEmpty()) {
                // 少数资源管理器/整合包把 optifine 目录映射得比较奇怪；退一步扫 optifine。
                found = mc.getResourceManager().listResources("optifine",
                        loc -> loc.getPath().contains("/ctm/")
                                && loc.getPath().endsWith(".properties"));
            }
            for (final Map.Entry<ResourceLocation, Resource> e : found.entrySet()) {
                try (InputStream in = e.getValue().open()) {
                    final Properties props = new Properties();
                    props.load(in);
                    final String method = props.getProperty("method", "ctm")
                            .trim().toLowerCase(Locale.ROOT);
                    if (!supported(method)) {
                        continue;
                    }
                    final List<ResourceLocation> tiles =
                            tileLocations(e.getKey(), props.getProperty("tiles"));
                    if (tiles.isEmpty()) {
                        continue;
                    }
                    final Set<String> matchTiles = split(props.getProperty("matchTiles"));
                    final Set<String> matchBlocks = split(props.getProperty("matchBlocks"));
                    if (matchTiles.isEmpty() && matchBlocks.isEmpty()) {
                        continue;
                    }
                    RULES.add(new Rule(e.getKey(), method, tiles,
                            matchTiles, matchBlocks, split(props.getProperty("faces"))));
                } catch (final Throwable t) {
                    // 单个坏 properties 不应影响其它包
                }
            }
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[ctm-pack] loaded {} OptiFine/Continuity CTM rules", RULES.size());
        } catch (final Throwable t) {
            com.ovo.sablestopnow.SablestopNow.LOGGER.warn(
                    "[ctm-pack] scan failed: {}", t.toString());
        }
    }

    @Nullable
    private static Rule find(final String blockId) {
        load();
        if (RULES.isEmpty()) {
            return null;
        }
        final List<String> hints = hints(blockId);
        int bestScore = 0;
        Rule best = null;
        for (final Rule rule : RULES) {
            final int score = score(rule, blockId, hints);
            if (score > bestScore) {
                bestScore = score;
                best = rule;
            }
        }
        if (best != null) {
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[ctm-pack] match block={} rule={} method={} tiles={} faces={}",
                    blockId, best.properties, best.method, best.tiles.size(), best.faces);
        }
        return best;
    }

    private static int score(final Rule rule, final String blockId,
                             final List<String> hints) {
        int score = 0;
        if (matchesBlock(rule.matchBlocks, blockId)) {
            score += 4;
        }
        for (final String entry : rule.matchTiles) {
            if (matchesTile(entry, hints)) {
                score = Math.max(score, 5);
            }
        }
        return score;
    }

    private static boolean matchesBlock(final Set<String> patterns, final String blockId) {
        if (patterns.isEmpty()) {
            return false;
        }
        final String full = blockId.toLowerCase(Locale.ROOT);
        final String path = full.contains(":") ? full.substring(full.indexOf(':') + 1) : full;
        for (final String raw : patterns) {
            String p = raw.toLowerCase(Locale.ROOT).trim();
            if (p.isEmpty() || p.startsWith("#")) {
                continue; // 标签暂时不展开
            }
            if (p.equals(full) || p.equals(path)) {
                return true;
            }
            if (p.indexOf('*') >= 0) {
                final String regex = Pattern.quote(p).replace("*", "\\E.*\\Q");
                if (full.matches(regex) || path.matches(regex)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesTile(final String raw, final List<String> hints) {
        String entry = raw.toLowerCase(Locale.ROOT).trim();
        if (entry.isEmpty()) {
            return false;
        }
        if (entry.equals("all") || entry.equals("*")) {
            return true;
        }
        if (entry.startsWith("~") || entry.startsWith("!")) {
            entry = entry.substring(1);
        }
        entry = normalizeTexture(entry);
        for (final String hint : hints) {
            final String h = normalizeTexture(hint);
            if (h.equals(entry) || h.endsWith("/" + entry)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeTexture(String s) {
        s = s.toLowerCase(Locale.ROOT).trim();
        final int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(colon + 1);
        }
        if (s.startsWith("textures/")) {
            s = s.substring("textures/".length());
        }
        if (s.endsWith(".png")) {
            s = s.substring(0, s.length() - 4);
        }
        return s;
    }

    private static List<String> hints(final String blockId) {
        final LinkedHashSet<String> out = new LinkedHashSet<>();
        final String full = blockId.toLowerCase(Locale.ROOT);
        out.add(full);
        final String path = full.contains(":") ? full.substring(full.indexOf(':') + 1) : full;
        out.add(path);
        out.add(path + "_side");
        out.add(path + "_top");
        out.add(path + "_bottom");
        out.add(path + "_end");
        out.add(path + "_front");
        out.add(path + "_back");
        try {
            final TextureAtlasSprite sprite = SolidTextureCache.previewSprite(blockId);
            if (sprite != null) {
                String p = sprite.contents().name().getPath();
                if (p.startsWith("textures/")) {
                    p = p.substring("textures/".length());
                }
                if (p.endsWith(".png")) {
                    p = p.substring(0, p.length() - 4);
                }
                out.add(p);
                final int slash = p.lastIndexOf('/');
                out.add(slash >= 0 ? p.substring(slash + 1) : p);
            }
        } catch (final Throwable ignored) {
        }
        return new ArrayList<>(out);
    }

    // ------------------------------------------------------------------
    // tiles 路径 / 生成边框
    // ------------------------------------------------------------------

    private static List<ResourceLocation> tileLocations(final ResourceLocation props,
                                                        @Nullable final String raw) {
        final List<ResourceLocation> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        final String path = props.getPath();
        final int slash = path.lastIndexOf('/');
        final String parent = slash >= 0 ? path.substring(0, slash) : "";
        final Set<Integer> indices = new LinkedHashSet<>();
        for (final String token : raw.trim().split("[,\\s]+")) {
            if (token.isEmpty()) {
                continue;
            }
            final String t = token.trim();
            if (t.matches("\\d+")) {
                indices.add(Integer.parseInt(t));
            } else if (t.matches("\\d+-\\d+")) {
                final String[] p = t.split("-", 2);
                final int a = Integer.parseInt(p[0]);
                final int b = Integer.parseInt(p[1]);
                for (int i = Math.min(a, b); i <= Math.max(a, b); i++) {
                    indices.add(i);
                }
            } else {
                // 少数包直接写文件名/路径；按 properties 所在目录解析。
                String name = t;
                if (name.endsWith(".png")) {
                    name = name.substring(0, name.length() - 4);
                }
                final ResourceLocation loc = name.contains(":")
                        ? ResourceLocation.tryParse(name + ".png")
                        : ResourceLocation.fromNamespaceAndPath(props.getNamespace(),
                                (parent.isEmpty() ? "" : parent + "/") + name + ".png");
                if (loc != null) {
                    out.add(loc);
                }
            }
        }
        for (final int index : indices) {
            out.add(ResourceLocation.fromNamespaceAndPath(props.getNamespace(),
                    (parent.isEmpty() ? "" : parent + "/") + index + ".png"));
        }
        return out;
    }

    @Nullable
    private static Border build(final String blockId, final Rule rule) throws Exception {
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return null;
        }
        final List<NativeImage> images = new ArrayList<>();
        int w = 0;
        int h = 0;
        try {
            for (final ResourceLocation tile : rule.tiles) {
                final var res = mc.getResourceManager().getResource(tile);
                if (res.isEmpty()) {
                    continue;
                }
                try (InputStream in = res.get().open()) {
                    final NativeImage img = NativeImage.read(in);
                    if (images.isEmpty()) {
                        w = img.getWidth();
                        h = img.getHeight();
                    }
                    if (img.getWidth() != w || img.getHeight() != h) {
                        img.close();
                        continue;
                    }
                    images.add(img);
                }
            }
            if (images.isEmpty() || w <= 0 || h <= 0) {
                return null;
            }
            // 16x16 tile 的边框通常 1px；大图按比例放大。
            int b = Math.max(1, Math.min(w, h) / 16);
            b = Math.min(b, Math.max(1, (Math.min(w, h) - 1) / 2));
            int baseIdx = 0;
            long bestEdge = Long.MAX_VALUE;
            for (int i = 0; i < images.size(); i++) {
                final long score = edgeScore(images.get(i), b);
                if (score < bestEdge) {
                    bestEdge = score;
                    baseIdx = i;
                }
            }
            // 底图：取边框最少的 tile，再把边缘带填成内圈像素，保证无边框。
            final NativeImage src = images.get(baseIdx);
            final NativeImage base = new NativeImage(w, h, false);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    final int sx = Math.max(b, Math.min(w - 1 - b, x));
                    final int sy = Math.max(b, Math.min(h - 1 - b, y));
                    base.setPixelRGBA(x, y, src.getPixelRGBA(sx, sy));
                }
            }

            // 边框：每个边缘像素从“边缘与内圈差异最大”的 tile 取。
            final NativeImage border = new NativeImage(w, h, false);
            int borderPixels = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    if (!edge(x, y, w, h, b)) {
                        continue;
                    }
                    final int ix = Math.max(b, Math.min(w - 1 - b, x));
                    final int iy = Math.max(b, Math.min(h - 1 - b, y));
                    int bestDiff = 0;
                    int bestPx = 0;
                    for (final NativeImage img : images) {
                        final int px = img.getPixelRGBA(x, y);
                        final int diff = pixelDiff(px, img.getPixelRGBA(ix, iy));
                        if (diff > bestDiff) {
                            bestDiff = diff;
                            bestPx = px;
                        }
                    }
                    if (bestDiff > 24) {
                        border.setPixelRGBA(x, y, bestPx);
                        borderPixels++;
                    }
                }
            }
            if (borderPixels == 0) {
                return null;
            }
            final String key = Integer.toHexString(
                    (rule.properties + "|" + blockId).hashCode());
            final ResourceLocation baseTex = RepeatTextureCache.registerRepeat(
                    mc, "sablestopnow_ctm_pack_base/" + key, base);
            final ResourceLocation borderTex = RepeatTextureCache.registerRepeat(
                    mc, "sablestopnow_ctm_pack_border/" + key, border);
            com.ovo.sablestopnow.SablestopNow.LOGGER.info(
                    "[ctm-pack] border block={} rule={} {}x{} b={} pixels={}",
                    blockId, rule.properties, w, h, b, borderPixels);
            return new Border(baseTex, borderTex,
                    (float) b / (float) w, (float) b / (float) h,
                    rule.properties.toString());
        } finally {
            for (final NativeImage img : images) {
                try {
                    img.close();
                } catch (final Throwable ignored) {
                }
            }
        }
    }

    private static long edgeScore(final NativeImage img, final int b) {
        final int w = img.getWidth();
        final int h = img.getHeight();
        long score = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (!edge(x, y, w, h, b)) {
                    continue;
                }
                final int ix = Math.max(b, Math.min(w - 1 - b, x));
                final int iy = Math.max(b, Math.min(h - 1 - b, y));
                score += pixelDiff(img.getPixelRGBA(x, y), img.getPixelRGBA(ix, iy));
            }
        }
        return score;
    }

    private static boolean edge(final int x, final int y, final int w, final int h,
                                final int b) {
        return x < b || y < b || x >= w - b || y >= h - b;
    }

    private static int pixelDiff(final int a, final int b) {
        return Math.abs(((a >>> 24) & 0xFF) - ((b >>> 24) & 0xFF))
                + Math.abs(((a >>> 16) & 0xFF) - ((b >>> 16) & 0xFF))
                + Math.abs(((a >>> 8) & 0xFF) - ((b >>> 8) & 0xFF))
                + Math.abs((a & 0xFF) - (b & 0xFF));
    }

    private static Set<String> split(@Nullable final String raw) {
        final Set<String> out = new LinkedHashSet<>();
        if (raw == null) {
            return out;
        }
        for (final String s : raw.trim().split("[,\\s]+")) {
            if (!s.isBlank()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    private static boolean supported(final String method) {
        return method.equals("ctm") || method.equals("ctm_compact")
                || method.equals("horizontal") || method.equals("vertical")
                || method.equals("top") || method.equals("fix_sides");
    }
}
