package com.ovo.sablestopnow.anim;

import com.ovo.sablestopnow.SablestopNow;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** 动画的服务端接线：每 tick 推进、登录/换维度同步、停服清理。 */
@EventBusSubscriber(modid = SablestopNow.MOD_ID)
public final class AnimationServerEvents {

    private AnimationServerEvents() {
    }

    @SubscribeEvent
    public static void onServerTick(final ServerTickEvent.Post event) {
        for (final ServerLevel level : event.getServer().getAllLevels()) {
            try {
                AnimationService.tick(level);
            } catch (final Throwable t) {
                SablestopNow.LOGGER.error("[anim] tick failed level={}", level.dimension().location(), t);
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedIn(final PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof final ServerPlayer player) {
            AnimationNetworking.sendAllTo(player);
        }
    }

    @SubscribeEvent
    public static void onPlayerChangedDimension(final PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof final ServerPlayer player) {
            AnimationNetworking.sendCurrentTo(player);
        }
    }

    @SubscribeEvent
    public static void onServerStopped(final ServerStoppedEvent event) {
        AnimationService.clear();
    }
}
