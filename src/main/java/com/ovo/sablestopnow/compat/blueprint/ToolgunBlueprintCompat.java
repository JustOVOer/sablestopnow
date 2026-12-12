package com.ovo.sablestopnow.compat.blueprint;

import com.ovo.sablestopnow.SablestopNow;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Create Aeronautics: Toolgun 的原生蓝图格式接入。
 *
 * <p>Toolgun 没有像 Photomancy 那样的通用 sidecar 事件（0.3.9 只硬编码了
 * Synaxis 的两个焊接事件），所以这里直接在它的原生根 NBT 上加一个
 * {@value #SIDECAR_TAG} 键。读取时只读这个键，不碰它的 plot/sublevel 数据。
 *
 * <p>本类只被 Mixin 调用；Mixin 用字符串 target，不把 Toolgun 变成编译期
 * 依赖。Toolgun 未安装时它的两个 target 类不存在，由 mixin 插件整体拒绝。
 */
public final class ToolgunBlueprintCompat {

    /** 写在 Toolgun 原生根 NBT 上的键。Toolgun 会原样保留未知键。 */
    public static final String SIDECAR_TAG = "sablestopnow_model";
    private static final String RESTORED_TAG = "sablestopnow_model_restored";

    private static final String SUBLEVELS = "sublevels";
    private static final String SUBLEVEL_ID = "sublevel_id";
    private static final String ORIGINAL_SUBLEVEL_ID = "original_sublevel_id";

    private ToolgunBlueprintCompat() {
    }

    /**
     * 在 Toolgun 把 root 编码成文件前，把模型 sidecar 塞进去。
     *
     * @param level 源维度
     * @param root  Toolgun 的原生蓝图根 tag（就地修改）
     */
    public static void decorateSave(final ServerLevel level, final CompoundTag root) {
        if (level == null || root == null || root.isEmpty()) {
            return;
        }
        try {
            final ListTag sublevels = root.getList(SUBLEVELS, Tag.TAG_COMPOUND);
            final List<ModelBlueprintCodec.FrameRef> frames = new ArrayList<>();
            for (int i = 0; i < sublevels.size(); i++) {
                final CompoundTag sublevel = sublevels.getCompound(i);
                // 活结构捕获有 original_sublevel_id；Toolgun 的
                // captureStoredPreview 只有 sublevel_id（源就是存储结构本身），
                // 两者都接受，便携结构打印机也能带上模型。
                final UUID source;
                if (sublevel.hasUUID(ORIGINAL_SUBLEVEL_ID)) {
                    source = sublevel.getUUID(ORIGINAL_SUBLEVEL_ID);
                } else if (sublevel.hasUUID(SUBLEVEL_ID)) {
                    source = sublevel.getUUID(SUBLEVEL_ID);
                } else {
                    continue;
                }
                final UUID blueprint = sublevel.hasUUID(SUBLEVEL_ID)
                        ? sublevel.getUUID(SUBLEVEL_ID) : null;
                frames.add(new ModelBlueprintCodec.FrameRef(-1, blueprint, source, null));
            }
            final CompoundTag model = ModelBlueprintCodec.capture(level, frames);
            if (model.isEmpty()) {
                root.remove(SIDECAR_TAG);
                return;
            }
            root.put(SIDECAR_TAG, model);
            SablestopNow.LOGGER.info(
                    "[blueprint-model] Toolgun sidecar captured: sublevels={}",
                    model.getList(ModelBlueprintNbt.BODIES_TAG, Tag.TAG_COMPOUND).size());
        } catch (final RuntimeException e) {
            // 兼容层失败必须让 Toolgun 继续正常保存；丢掉模型总比丢整张蓝图好。
            SablestopNow.LOGGER.warn(
                    "[blueprint-model] Toolgun sidecar capture failed: {}", e.toString());
            root.remove(SIDECAR_TAG);
        }
    }

    /**
     * Toolgun 放置成功后，按蓝图局部 UUID 找回新子结构并挂模型。
     *
     * @param level            目标维度
     * @param root             原生蓝图根 tag
     * @param loadedSublevels  Toolgun 的 {@code Map<UUID, LoadedSubLevel>}；
     *                         键是蓝图局部 {@code sublevel_id}
     */
    public static void restore(final ServerLevel level, final CompoundTag root,
                               @Nullable final Map<?, ?> loadedSublevels) {
        if (level == null || root == null || root.isEmpty()
                || loadedSublevels == null || loadedSublevels.isEmpty()) {
            return;
        }
        if (root.getBoolean(RESTORED_TAG)) {
            return;
        }
        final CompoundTag sidecar = root.getCompound(SIDECAR_TAG);
        if (sidecar.isEmpty()) {
            return;
        }
        final int restored = ModelBlueprintCodec.restore(level, sidecar, bodyTag -> {
            if (!bodyTag.hasUUID(ModelBlueprintNbt.BLUEPRINT_TAG)) {
                return null;
            }
            final UUID blueprint = bodyTag.getUUID(ModelBlueprintNbt.BLUEPRINT_TAG);
            return placedInfo(loadedSublevels.get(blueprint));
        });
        if (restored > 0) {
            root.putBoolean(RESTORED_TAG, true);
        } else {
            SablestopNow.LOGGER.warn(
                    "[blueprint-model] Toolgun blueprint had model sidecar but no body could be attached");
        }
    }

    /**
     * {@code LoadedSubLevel} 是 Toolgun 的内部 record；这里用反射取
     * {@code subLevel().getUniqueId()} 和 plot 存储原点，避免把 Toolgun
     * 加进编译期依赖。
     */
    @Nullable
    private static ModelBlueprintCodec.PlacedBody placedInfo(@Nullable final Object loaded) {
        if (loaded == null) {
            return null;
        }
        try {
            final Method subLevel = loaded.getClass().getMethod("subLevel");
            final Object sub = subLevel.invoke(loaded);
            if (sub == null) {
                return null;
            }
            final Method uniqueId = sub.getClass().getMethod("getUniqueId");
            final Object value = uniqueId.invoke(sub);
            if (!(value instanceof UUID uuid)) {
                return null;
            }
            return new ModelBlueprintCodec.PlacedBody(uuid, plotOrigin(sub));
        } catch (final ReflectiveOperationException | RuntimeException e) {
            SablestopNow.LOGGER.warn(
                    "[blueprint-model] could not read placed sublevel: {}", e.toString());
            return null;
        }
    }

    @Nullable
    private static BlockPos plotOrigin(final Object sub) {
        try {
            final Object plot = sub.getClass().getMethod("getPlot").invoke(sub);
            final Object bounds = plot.getClass().getMethod("getBoundingBox").invoke(plot);
            final int x = (int) bounds.getClass().getMethod("minX").invoke(bounds);
            final int y = (int) bounds.getClass().getMethod("minY").invoke(bounds);
            final int z = (int) bounds.getClass().getMethod("minZ").invoke(bounds);
            return new BlockPos(x, y, z);
        } catch (final ReflectiveOperationException | RuntimeException e) {
            SablestopNow.LOGGER.warn(
                    "[blueprint-model] could not read placed plot origin: {}", e.toString());
            return null;
        }
    }
}
