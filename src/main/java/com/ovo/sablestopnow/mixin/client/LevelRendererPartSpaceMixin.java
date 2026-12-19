package com.ovo.sablestopnow.mixin.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.ovo.sablestopnow.client.part.PartEditSpaceRenderer;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 零件编辑空间的真实渲染隔离：激活时取消整个世界 renderLevel，只绘制当前定义。
 *
 * <p>不是“透明面板遮罩”：世界/实体/方块实体/天空/其他零件在这个分支里根本不执行。
 */
@Mixin(value = LevelRenderer.class, priority = 3000)
public abstract class LevelRendererPartSpaceMixin {

    @Inject(method = "renderLevel", at = @At("HEAD"), cancellable = true)
    private void sablestopnow$partSpaceIsolation(final DeltaTracker deltaTracker,
                                                 final boolean renderBlockOutline,
                                                 final Camera camera,
                                                 final GameRenderer gameRenderer,
                                                 final LightTexture lightTexture,
                                                 final Matrix4f frustumMatrix,
                                                 final Matrix4f projectionMatrix,
                                                 final CallbackInfo ci) {
        if (!PartEditSpaceRenderer.active()) {
            return;
        }
        // 全屏不透明背景，避免残影；世界 pass 完全跳过。
        RenderSystem.clearColor(0.055f, 0.065f, 0.085f, 1.0f);
        RenderSystem.clear(16640, Minecraft.ON_OSX);
        // 复制正常 renderLevel 一开始对 modelView 栈的处理（原方法被取消，不会替我们做）。
        RenderSystem.getModelViewStack().pushMatrix();
        RenderSystem.getModelViewStack().identity();
        RenderSystem.getModelViewStack().mul(frustumMatrix);
        RenderSystem.applyModelViewMatrix();
        try {
            final PoseStack poseStack = new PoseStack();
            final RenderLevelStageEvent synthetic = new RenderLevelStageEvent(
                    RenderLevelStageEvent.Stage.AFTER_ENTITIES,
                    (LevelRenderer) (Object) this, poseStack, frustumMatrix, projectionMatrix,
                    0, deltaTracker, camera, null);
            PartEditSpaceRenderer.render(synthetic);
        } finally {
            RenderSystem.getModelViewStack().popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
        ci.cancel();
    }
}
