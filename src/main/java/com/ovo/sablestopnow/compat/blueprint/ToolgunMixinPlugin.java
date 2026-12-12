package com.ovo.sablestopnow.compat.blueprint;

import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Toolgun 兼容 Mixin 的开关。
 *
 * <p>Toolgun 的目标类是第三方 jar 里的类：未安装时如果强行 apply，轻则日志
 * 刷 "target not found"，重则因为 target 不存在让启动链出问题。这里在
 * Mixin 配置层直接拒绝，比在 Mixin 类里写 try/catch 更早、更干净。
 */
public final class ToolgunMixinPlugin implements IMixinConfigPlugin {

    private static final Logger LOGGER = LoggerFactory.getLogger("sablestopnow");
    private static final String TOOLGUN_MOD_ID = "create_aeronautics_toolgun";

    @Override
    public void onLoad(final String mixinPackage) {
        LOGGER.info("[blueprint-model] Toolgun mixin config loaded, enabled={}", toolgunLoaded());
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(final String targetClassName, final String mixinClassName) {
        return toolgunLoaded();
    }

    @Override
    public void acceptTargets(final Set<String> myTargets, final Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(final String targetClassName, final ClassNode targetClass,
                         final String mixinClassName, final IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(final String targetClassName, final ClassNode targetClass,
                          final String mixinClassName, final IMixinInfo mixinInfo) {
    }

    private static boolean toolgunLoaded() {
        try {
            return LoadingModList.get().getModFileById(TOOLGUN_MOD_ID) != null;
        } catch (final Throwable ignored) {
            // 极早期调用/加载器实现差异：退回 ModList，再不行就当成未安装。
        }
        try {
            return ModList.get().isLoaded(TOOLGUN_MOD_ID);
        } catch (final Throwable ignored) {
            return false;
        }
    }
}
