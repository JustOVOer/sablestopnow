package com.ovo.sablestopnow.mixin.create;

import com.ovo.sablestopnow.SablestopNow;
import com.simibubi.create.content.redstone.link.LinkBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.HashMap;
import java.util.Map;

/** 临时诊断：记录 LinkBehaviour 是否真的接收了网络强度。 */
@Mixin(LinkBehaviour.class)
public class LinkBehaviourDebugMixin {

    private static final Map<Integer, Integer> LAST_APPLIED = new HashMap<>();
    private static boolean warnedIgnored;

    @Inject(method = "setReceivedStrength", at = @At("HEAD"))
    private void sablestopnow$received(final int strength, final CallbackInfo ci) {
        try {
            final LinkBehaviour self = (LinkBehaviour) (Object) this;
            if (!self.newPosition) {
                if (strength != 0 && !warnedIgnored) {
                    warnedIgnored = true;
                    SablestopNow.LOGGER.info(
                            "[anim-create] recv IGNORED strength={} newPosition=false loc={}",
                            strength, self.getLocation());
                }
                return;
            }
            final int id = System.identityHashCode(self);
            final Integer last = LAST_APPLIED.put(id, strength);
            if (last == null || last != strength) {
                SablestopNow.LOGGER.info(
                        "[anim-create] recv APPLY strength={} listening={} loc={}",
                        strength, self.isListening(), self.getLocation());
            }
        } catch (final Throwable ignored) {
            // 诊断
        }
    }
}
