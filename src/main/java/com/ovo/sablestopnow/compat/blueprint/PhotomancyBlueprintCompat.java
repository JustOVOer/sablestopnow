package com.ovo.sablestopnow.compat.blueprint;

import com.ovo.sablestopnow.SablestopNow;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintPlaceSession;
import dev.rew1nd.sableschematicapi.api.blueprint.BlueprintSaveSession;
import dev.rew1nd.sableschematicapi.api.blueprint.SableBlueprintEvent;
import dev.rew1nd.sableschematicapi.api.blueprint.SableBlueprintEventRegistry;
import dev.rew1nd.sableschematicapi.api.blueprint.SubLevelSaveFrame;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * Sable Photomancy 的公共 {@link SableBlueprintEvent} 接入。
 *
 * <p>Photomancy 原生只保存 plot 里的方块/方块实体；这里在
 * {@code AFTER_BLOCKS} 把本模组的模型 sidecar 塞进蓝图的
 * {@code global_extra_data}，并在放置完成后按“蓝图局部子结构 id”重新挂到
 * 新子结构上。
 *
 * <p>事件注册是进程级的静态注册表；只在 {@code sable_schematic_api}
 * 已加载时调用，未安装 Photomancy 的玩家不会触发本类加载。
 */
public final class PhotomancyBlueprintCompat implements SableBlueprintEvent {

    public static final ResourceLocation EVENT_ID =
            ResourceLocation.fromNamespaceAndPath(SablestopNow.MOD_ID, "model");

    private static final String MODEL_TAG = "model";
    private static final String RESTORED_TAG = "restored";

    /**
     * 注册事件。调用方必须先确认 Photomancy 已加载。
     */
    public static void register() {
        SableBlueprintEventRegistry.register(new PhotomancyBlueprintCompat());
        SablestopNow.LOGGER.info(
                "[blueprint-model] Sable Photomancy detected: model sidecar event registered");
    }

    private PhotomancyBlueprintCompat() {
    }

    @Override
    public ResourceLocation id() {
        return EVENT_ID;
    }

    @Override
    public void onSaveAfterBlocks(final BlueprintSaveSession session, final CompoundTag data) {
        final List<ModelBlueprintCodec.FrameRef> frames = new ArrayList<>();
        for (final SubLevelSaveFrame frame : session.frames()) {
            frames.add(new ModelBlueprintCodec.FrameRef(
                    frame.blueprintId(), null, frame.sourceUuid(), frame.blocksOrigin()));
        }
        final CompoundTag model = ModelBlueprintCodec.capture(session.level(), frames);
        if (!model.isEmpty()) {
            data.put(MODEL_TAG, model);
        }
    }

    @Override
    public void onPlaceAfterBlocks(final BlueprintPlaceSession session, final CompoundTag data) {
        if (data.getBoolean(RESTORED_TAG)) {
            return;
        }
        final CompoundTag model = data.getCompound(MODEL_TAG);
        if (model.isEmpty()) {
            return;
        }
        final int restored = ModelBlueprintCodec.restore(session.level(), model, bodyTag -> {
            final int sableId = bodyTag.getInt(ModelBlueprintNbt.SABLE_ID_TAG);
            final ServerSubLevel placed = session.placedSubLevel(sableId);
            if (placed != null) {
                var origin = session.placedBlockOrigin(sableId);
                if (origin == null) {
                    origin = ModelBlueprintCodec.plotOrigin(placed);
                }
                return new ModelBlueprintCodec.PlacedBody(placed.getUniqueId(), origin);
            }
            final java.util.UUID mapped = bodyTag.hasUUID(ModelBlueprintNbt.SOURCE_TAG)
                    ? session.mapSubLevel(bodyTag.getUUID(ModelBlueprintNbt.SOURCE_TAG))
                    : null;
            if (mapped == null) {
                return null;
            }
            // 极端回退：映射只给了 UUID，没有 plot 原点——模型可能留在旧坐标。
            return new ModelBlueprintCodec.PlacedBody(mapped, null);
        });
        if (restored > 0) {
            data.putBoolean(RESTORED_TAG, true);
        } else {
            SablestopNow.LOGGER.warn(
                    "[blueprint-model] Photomancy blueprint had model sidecar but no body could be attached");
        }
    }
}
