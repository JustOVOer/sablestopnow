package com.ovo.sablestopnow.mixin.toolgun;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.compat.blueprint.ToolgunBlueprintCompat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * 在 Toolgun 把原生蓝图 root 编码成文件之前，追加模型 sidecar。
 *
 * <p>为什么不改 {@code CapturedBlueprintArchive} 的返回值：encode 是
 * root 真正变成字节数组的唯一出口，在它之前改 root 最不容易漏掉
 * （也不会影响 Toolgun 自己的 preview/material 逻辑）。
 */
@Mixin(targets = "com.enxv.aeronauticsstructuretool.blueprint.capture.NativeBlueprintCaptureService")
public abstract class ToolgunCaptureMixin {

    @WrapOperation(
            method = "capture",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/enxv/aeronauticsstructuretool/blueprint/codec/BlueprintArchiveCodec;encode(Lnet/minecraft/nbt/CompoundTag;)[B"
            ),
            require = 0
    )
    private static byte[] sablestopnow$attachModelSidecar(
            final CompoundTag root,
            final Operation<byte[]> original,
            @Local(argsOnly = true) final ServerLevel level) {
        return sablestopnow$decorateAndEncode(root, original, level);
    }

    /**
     * Toolgun 的便携结构打印机从已存储的子结构生成预览时走这个入口；
     * 同一套 sidecar 逻辑也要覆盖，否则“打印预览→放置”会丢模型。
     */
    @WrapOperation(
            method = "captureStoredPreview",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/enxv/aeronauticsstructuretool/blueprint/codec/BlueprintArchiveCodec;encode(Lnet/minecraft/nbt/CompoundTag;)[B"
            ),
            require = 0
    )
    private static byte[] sablestopnow$attachStoredModelSidecar(
            final CompoundTag root,
            final Operation<byte[]> original,
            @Local(argsOnly = true) final ServerLevel level) {
        return sablestopnow$decorateAndEncode(root, original, level);
    }

    private static byte[] sablestopnow$decorateAndEncode(
            final CompoundTag root,
            final Operation<byte[]> original,
            final ServerLevel level) {
        try {
            ToolgunBlueprintCompat.decorateSave(level, root);
        } catch (final Throwable t) {
            // 兼容层绝不能阻断蓝图保存。
            SablestopNow.LOGGER.warn(
                    "[blueprint-model] Toolgun capture hook failed: {}", t.toString());
        }
        return original.call(root);
    }
}
