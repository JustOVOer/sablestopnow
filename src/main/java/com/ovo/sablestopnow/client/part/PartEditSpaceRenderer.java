package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.SketchRenderer;
import com.ovo.sablestopnow.client.model.ModelRenderer;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/**
 * 零件编辑空间渲染入口：mixin 取消世界 renderLevel 后，只调用这里画当前定义。
 *
 * <p>坐标空间直接使用定义局部系（相机可由模型轨道相机控制），不渲染世界、
 * 物理结构、其他零件与世界上其它事件。
 */
public final class PartEditSpaceRenderer {

    private PartEditSpaceRenderer() {
    }

    public static boolean active() {
        return ClientPartEditContext.isPartSpace();
    }

    public static void render(final RenderLevelStageEvent event) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }
        ModelRenderer.frameUpdate(mc, event.getProjectionMatrix(), event.getCamera());
        SketchRenderer.onRenderLevel(event);
    }
}
