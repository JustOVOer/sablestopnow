package com.ovo.sablestopnow.mixin.toolgun;

import com.llamalad7.mixinextras.sugar.Local;
import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.compat.blueprint.ToolgunBlueprintCompat;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/**
 * Toolgun 放置流程恢复模型。
 *
 * <p>注入点是 {@code restorePostLoadFeatures} 的 RETURN：它已经拿到
 * {@code level / root / loadedSublevels} 三个参数，且发生在 sublevel、
 * 方块实体和运行时 contraption 恢复之后。用参数捕获而不是局部变量表，
 * Toolgun 小版本改局部变量名/顺序时不会静默失效。
 *
 * <p>用 {@code require = 0}：Toolgun 版本变化导致方法/参数变化时，
 * 宁可不补模型，也不要让整个蓝图打印失败。
 */
@Mixin(targets = "com.enxv.aeronauticsstructuretool.blueprint.placement.NativeBlueprintPlacementService")
public abstract class ToolgunPlacementMixin {

    @Inject(method = "restorePostLoadFeatures", at = @At("RETURN"), require = 0)
    private static void sablestopnow$restoreModel(
            final CallbackInfo ci,
            @Local(argsOnly = true) final ServerLevel level,
            @Local(argsOnly = true) final Map<?, ?> loadedSublevels,
            @Local(argsOnly = true) final CompoundTag root) {
        try {
            ToolgunBlueprintCompat.restore(level, root, loadedSublevels);
        } catch (final Throwable t) {
            // 模型恢复失败不能把已经放好的蓝图 rollback 掉。
            SablestopNow.LOGGER.warn(
                    "[blueprint-model] Toolgun placement hook failed: {}", t.toString());
        }
    }
}
