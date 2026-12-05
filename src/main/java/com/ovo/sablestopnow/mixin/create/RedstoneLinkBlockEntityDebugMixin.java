package com.ovo.sablestopnow.mixin.create;

import com.ovo.sablestopnow.SablestopNow;
import com.simibubi.create.content.redstone.link.RedstoneLinkBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.HashMap;
import java.util.Map;

/** 临时诊断：记录接收端最终拿到的红石信号。 */
@Mixin(RedstoneLinkBlockEntity.class)
public class RedstoneLinkBlockEntityDebugMixin {

    private static final Map<Integer, Integer> LAST = new HashMap<>();

    @Inject(method = "setSignal", at = @At("HEAD"))
    private void sablestopnow$setSignal(final int value, final CallbackInfo ci) {
        try {
            final int id = System.identityHashCode(this);
            final Integer last = LAST.put(id, value);
            if (last == null || last != value) {
                SablestopNow.LOGGER.info(
                        "[anim-create] block setSignal={} id={}",
                        value, id);
            }
        } catch (final Throwable ignored) {
            // 诊断
        }
    }
}
