package com.ovo.sablestopnow.part;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * 数据落点辅助：全局零件库统一写 Overworld 的 DataStorage，实例表仍按维度存。
 *
 * <p>不直接暴露到网络或渲染层；调用方只需要 {@code get(level)}。
 */
public final class PartStorage {

    private PartStorage() {
    }

    public static ServerLevel root(final ServerLevel level) {
        final MinecraftServer server = level.getServer();
        if (server == null) {
            return level;
        }
        final ServerLevel overworld = server.overworld();
        return overworld == null ? level : overworld;
    }

    public static <T extends SavedData> T global(final ServerLevel level,
                                                 final SavedData.Factory<T> factory,
                                                 final String id) {
        final ServerLevel root = root(level);
        return root.getChunkSource().getDataStorage().computeIfAbsent(factory, id);
    }
}
