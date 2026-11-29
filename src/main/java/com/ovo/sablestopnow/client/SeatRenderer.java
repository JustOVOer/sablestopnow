package com.ovo.sablestopnow.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.entity.SeatEntity;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * 座位实体的**空渲染器**：它不可见，只需要注册一个渲染器占位
 * （否则原版会为没注册渲染器的实体打一条 "No renderer registered" 警告）。
 */
@EventBusSubscriber(modid = SablestopNow.MOD_ID, value = Dist.CLIENT)
public final class SeatRenderer {

    private SeatRenderer() {
    }

    @SubscribeEvent
    public static void onRegisterRenderers(final EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(SeatEntity.TYPE.get(), Render::new);
    }

    private static final class Render extends EntityRenderer<SeatEntity> {

        private Render(final EntityRendererProvider.Context context) {
            super(context);
        }

        @Override
        public void render(final SeatEntity entity, final float entityYaw,
                           final float partialTick, final PoseStack poseStack,
                           final MultiBufferSource buffer, final int packedLight) {
            // 不可见
        }

        @Override
        public ResourceLocation getTextureLocation(final SeatEntity entity) {
            return ResourceLocation.withDefaultNamespace("textures/misc/white.png");
        }
    }
}
