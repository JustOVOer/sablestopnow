package com.ovo.sablestopnow.part;

import com.ovo.sablestopnow.server.SolidCollisionService;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * 按定义反向查找引用它的实例，把所有维度里的相关 body 标脏。
 *
 * <p>P1 只有默认实例（instance.bodyId == owner），这里仍按 {@code PartInstanceData}
 * 真实查表，所以 P2 多实例/跨维度时无需改调用点。
 */
public final class PartInvalidation {

    private PartInvalidation() {
    }

    public static void markDirtyBodiesOfPart(@Nullable final MinecraftServer server,
                                             final UUID partId) {
        if (server == null || partId == null) {
            return;
        }
        boolean matchedAny = false;
        for (final ServerLevel level : server.getAllLevels()) {
            final PartInstanceData instances = PartInstanceData.get(level);
            final var list = instances.instancesOfPart(partId);
            for (final PartInstance instance : list) {
                matchedAny = true;
                SolidCollisionService.markDirty(level, instance.bodyId());
            }
        }
        // 兼容尚未迁移/尚未补默认实例的旧路径：partId 仍被当作 body id 时也要标脏。
        if (!matchedAny) {
            for (final ServerLevel level : server.getAllLevels()) {
                SolidCollisionService.markDirty(level, partId);
            }
        }
    }
}
