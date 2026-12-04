package com.ovo.sablestopnow.mixin.input;

import com.llamalad7.mixinextras.sugar.Local;
import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.client.StaffEnhanceClientHandler;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在 MouseHandler.onPress / onScroll / turnPlayer 上拦截鼠标。
 *
 * <p>多选模式下右键=加入/Shift+右键=移出、左/中键禁用（吞掉整次 onPress，Simulated 的
 * PhysicsStaffMouseHandler 与 vanilla 都不会再收到），从而接管原手杖交互。非增强态一律放行。
 * turnPlayer 的捕获方式与航空学 MouseHandlerMixin 一致（取 LocalPlayer.turn 前的局部量），
 * 用于整组拖拽的 TAB 旋转并取消视角转动。
 */
@Mixin(MouseHandler.class)
public class MouseHandlerStaffEnhanceMixin {

    @Inject(method = "onPress", at = @At("HEAD"), cancellable = true)
    private void sablestopnow$staffEnhancePress(final long windowPointer, final int button, final int action,
                                                final int modifiers, final CallbackInfo ci) {
        try {
            // 模型视图优先：各图层的根容器铺满全屏且 consume=true，会把"点在模型空地"也吞掉
            // （实测 [ui-diag] model.top=root(consume=true) 且完全没有 [mouse] leftPress）
            // ⇒ 只在**没点中任何控件**时抢在 UI 之前，面板按钮/输入框照旧归 UI ✓
            if (com.ovo.sablestopnow.client.model.ModelMode.isOn()
                    && !com.ovo.sablestopnow.client.model.ModelUi.pointerOverWidget()) {
                if (com.ovo.sablestopnow.client.model.ModelInput.handleMouse(button, action, modifiers)) {
                    ci.cancel();
                    return;
                }
            }
            if (com.ovo.sablestopnow.client.gui.lib.Ui.handleMouse(button, action, modifiers)) {
                ci.cancel();
                return;
            }
            if (com.ovo.sablestopnow.client.model.ModelInput.handleMouse(button, action, modifiers)) {
                ci.cancel();
                return;
            }
            // 动画：手动右键（脉冲/切换/模拟拖拽）—— 在这里吞掉，避免原版“使用物品”
            if (com.ovo.sablestopnow.client.anim.AnimClient.onPress(button, action)) {
                ci.cancel();
                return;
            }
            if (StaffEnhanceClientHandler.handleMouse(button, action, modifiers)) {
                ci.cancel();
            }
        } catch (final Throwable t) {
            // ⚠ 必须是 ERROR：运行期实际日志级别是 INFO，原先写成 DEBUG 等于把异常彻底吞掉，
            // 输入处理器一旦抛错就完全查不出原因（配合模式边栏「闪一下就没」就是这么被掩盖的）。
            SablestopNow.LOGGER.error("Staff enhance mouse handler threw", t);
        }
    }

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void sablestopnow$staffEnhanceScroll(final long windowPointer, final double xOffset, final double yOffset,
                                                 final CallbackInfo ci) {
        try {
            if (com.ovo.sablestopnow.client.gui.lib.Ui.handleScroll(yOffset)) {
                ci.cancel();
                return;
            }
            if (com.ovo.sablestopnow.client.model.ModelInput.handleScroll(yOffset)) {
                ci.cancel();
                return;
            }
            if (StaffEnhanceClientHandler.handleScroll(yOffset)) {
                ci.cancel();
            }
        } catch (final Throwable t) {
            SablestopNow.LOGGER.error("Staff enhance scroll handler threw", t);
        }
    }

    /**
     * 整组拖拽旋转输入：取 MouseHandler.turnPlayer 中 LocalPlayer.turn 调用前的 yaw/pitch 局部量
     * （与航空学同源同量级），TAB 按住时旋转整组并取消视角转动。
     */
    @Inject(method = "turnPlayer", cancellable = true,
            at = @At(value = "INVOKE", shift = At.Shift.BEFORE, target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V"))
    private void sablestopnow$staffEnhanceTurn(final double d, final CallbackInfo ci,
                                               @Local(ordinal = 4) final double yaw,
                                               @Local(ordinal = 5) final double pitch,
                                               @Local(ordinal = 0) final int pitchScale) {
        try {
            // 动画模拟拖拽：锁鼠标视角并累计角度
            if (com.ovo.sablestopnow.client.anim.AnimClient.handleLook(yaw, pitch * pitchScale)) {
                ci.cancel();
                return;
            }
            if (StaffEnhanceClientHandler.handleLookMove(yaw, pitch * pitchScale)) {
                ci.cancel();
            }
        } catch (final Throwable t) {
            SablestopNow.LOGGER.error("Staff enhance turn handler threw", t);
        }
    }
}
