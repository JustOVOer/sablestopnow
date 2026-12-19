package com.ovo.sablestopnow.part;

import net.minecraft.server.level.ServerLevel;

import java.util.UUID;

/**
 * P1 单实例兼容层：旧 UI/网络仍以 body id 作为 owner 时，同时补齐全局定义与默认实例。
 *
 * <p>迁移完成后，老路径第一次给某个此前没有模型数据的 body 保存草图/特征/动画时调用。
 * 新代码（P2/P3）应显式使用 partId/instanceId，不再依赖这个便利入口。
 */
public final class PartCompat {

    private PartCompat() {
    }

    public static PartDefinition ensureOwner(final ServerLevel level, final UUID owner) {
        if (level == null || owner == null) {
            return null;
        }
        final PartDefinitionData definitions = PartDefinitionData.get(level);
        final boolean existed = definitions.byId(owner) != null;
        final PartDefinition definition = definitions.computeIfAbsent(owner, PartDefinition.defaultName(owner));
        // 只有旧路径首次创建定义时才补默认实例；已有定义（包括 P2+ 的新定义）
        // 绝不能按 owner 当成 body 自动生成实例。
        if (!existed) {
            PartInstanceData.get(level).ensureDefaultInstance(owner, owner, definition.name());
        }
        return definition;
    }
}
