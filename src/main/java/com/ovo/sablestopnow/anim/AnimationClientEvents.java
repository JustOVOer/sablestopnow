package com.ovo.sablestopnow.anim;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.client.anim.AnimationRender;
import com.ovo.sablestopnow.client.anim.AnimationRenderSource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** 动画的客户端接线：每 tick 平滑 t；断线清镜像；安装渲染矩阵源。 */
@EventBusSubscriber(modid = SablestopNow.MOD_ID, value = Dist.CLIENT)
public final class AnimationClientEvents {

    static {
        // 客户端专用：Source 里会读 Minecraft/客户端状态
        AnimationRender.install(new AnimationRenderSource());
    }

    private AnimationClientEvents() {
    }

    @SubscribeEvent
    public static void onClientTick(final ClientTickEvent.Post event) {
        AnimationClientState.tick();
    }

    @SubscribeEvent
    public static void onLoggingOut(final ClientPlayerNetworkEvent.LoggingOut event) {
        AnimationClientState.clear();
    }
}
