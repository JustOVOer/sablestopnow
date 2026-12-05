package com.ovo.sablestopnow.mixin.create;

import com.ovo.sablestopnow.SablestopNow;
import com.simibubi.create.content.redstone.link.IRedstoneLinkable;
import com.simibubi.create.content.redstone.link.RedstoneLinkNetworkHandler;
import net.minecraft.world.level.LevelAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

/** 临时诊断：只记录变化/和动画代理有关的 Create 网络调用，避免刷屏。 */
@Mixin(RedstoneLinkNetworkHandler.class)
public class RedstoneLinkNetworkHandlerDebugMixin {

    private static final Map<Integer, Integer> LAST_TX = new HashMap<>();
    private static final Map<Long, Boolean> LAST_RANGE = new HashMap<>();

    @Inject(method = "updateNetworkOf", at = @At("HEAD"))
    private void sablestopnow$updateHead(final LevelAccessor level, final IRedstoneLinkable linkable,
                                         final CallbackInfo ci) {
        try {
            if (linkable == null || !Proxy.isProxyClass(linkable.getClass())) {
                return;
            }
            final int tx = linkable.getTransmittedStrength();
            final int id = System.identityHashCode(linkable);
            final Integer last = LAST_TX.put(id, tx);
            if (last == null || last != tx) {
                SablestopNow.LOGGER.info(
                        "[anim-create] proxy tx={} listening={} loc={}",
                        tx, linkable.isListening(), linkable.getLocation());
            }
        } catch (final Throwable ignored) {
            // 诊断不能影响 Create
        }
    }

    @Inject(method = "withinRange", at = @At("RETURN"))
    private static void sablestopnow$rangeReturn(final IRedstoneLinkable first,
                                                 final IRedstoneLinkable second,
                                                 final CallbackInfoReturnable<Boolean> cir) {
        try {
            if (!isProxy(first) && !isProxy(second)) {
                return;
            }
            final boolean result = Boolean.TRUE.equals(cir.getReturnValue());
            final long key = ((long) System.identityHashCode(first) << 32)
                    ^ (System.identityHashCode(second) & 0xffffffffL);
            final Boolean last = LAST_RANGE.put(key, result);
            if (last == null || last != result) {
                SablestopNow.LOGGER.info(
                        "[anim-create] range result={} a={}@{} b={}@{}",
                        result, describe(first), loc(first), describe(second), loc(second));
            }
        } catch (final Throwable ignored) {
            // 诊断
        }
    }

    private static boolean isProxy(final IRedstoneLinkable linkable) {
        return linkable != null && Proxy.isProxyClass(linkable.getClass());
    }

    private static String describe(final IRedstoneLinkable linkable) {
        if (linkable == null) {
            return "null";
        }
        if (isProxy(linkable)) {
            return "ANIM_PROXY";
        }
        return linkable.getClass().getSimpleName();
    }

    private static String loc(final IRedstoneLinkable linkable) {
        try {
            return linkable == null ? "null" : String.valueOf(linkable.getLocation());
        } catch (final Throwable t) {
            return "?";
        }
    }
}
