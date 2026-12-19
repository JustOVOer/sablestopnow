package com.ovo.sablestopnow.part;

import com.mojang.logging.LogUtils;
import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationData;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchData;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import com.ovo.sablestopnow.sketch.TopoData;
import com.ovo.sablestopnow.sketch.TopoRef;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.slf4j.Logger;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 旧版“按维度、以 body 为 owner 的模型数据” → 全局零件库 + 每维度默认实例的一次性迁移。
 *
 * <p>旧文件（{@code sablestopnow_sketches/solids/animations/topology}）保留在磁盘作备份；
 * 全局表使用新的 {@code *_global} 文件 id，因此不会改写旧文件，也可以重复启动安全跳过。
 *
 * <p>本类只读取旧文件并补全局定义/默认实例，旧 Sketch/Solid/Animation/Topo 记录里的
 * owner（body 字段）就是旧 body UUID，正好等于新定义 id，无需逐字段重写。
 */
public final class PartMigration {

    private static final Logger LOGGER = LogUtils.getLogger();

    private PartMigration() {
    }

    /** 服务器启动/周期检查入口：对所有已加载维度做幂等迁移。返回是否有维度发生了迁移。 */
    public static boolean ensureServer(final MinecraftServer server) {
        if (server == null) {
            return false;
        }
        boolean migrated = false;
        for (final ServerLevel level : server.getAllLevels()) {
            migrated |= ensureLevel(level);
        }
        return migrated;
    }

    /** 某个维度首次加载/启动时执行一次；已迁移则立即返回 false。 */
    public static boolean ensureLevel(final ServerLevel level) {
        if (level == null) {
            return false;
        }
        final PartInstanceData instanceData = PartInstanceData.get(level);
        if (instanceData.legacyMigrated()) {
            return false;
        }
        migrateLevel(level, instanceData);
        return true;
    }

    private static boolean migrateLevel(final ServerLevel level, final PartInstanceData instanceData) {
        final var storage = level.getChunkSource().getDataStorage();
        final SketchData legacySketches = storage.computeIfAbsent(
                new SavedData.Factory<>(SketchData::new, SketchData::load, null), SketchData.ID);
        final SolidData legacySolids = storage.computeIfAbsent(
                new SavedData.Factory<>(SolidData::new, SolidData::load, null), SolidData.ID);
        final AnimationData legacyAnimations = storage.computeIfAbsent(
                new SavedData.Factory<>(AnimationData::new, AnimationData::load, null), AnimationData.ID);
        final TopoData legacyTopo = storage.computeIfAbsent(
                new SavedData.Factory<>(TopoData::new, TopoData::load, null), TopoData.ID);

        final SketchData globalSketches = SketchData.get(level);
        final SolidData globalSolids = SolidData.get(level);
        final AnimationData globalAnimations = AnimationData.get(level);
        final TopoData globalTopo = TopoData.get(level);
        final PartDefinitionData definitions = PartDefinitionData.get(level);

        final Summary summary = mergeLegacy(legacySketches, legacySolids, legacyAnimations, legacyTopo,
                globalSketches, globalSolids, globalAnimations, globalTopo, definitions, instanceData);

        instanceData.setLegacyMigrated(true);

        if (!summary.crossRefs().isEmpty()) {
            LOGGER.warn("[part-migration] {} legacy cross-definition reference(s) detected; data preserved:",
                    summary.crossRefs().size());
            final int shown = Math.min(summary.crossRefs().size(), 10);
            for (int i = 0; i < shown; i++) {
                LOGGER.warn("[part-migration]   {}", summary.crossRefs().get(i));
            }
        }
        LOGGER.info("[part-migration] dim={} owners={} defsCreated={} instancesCreated={} conflicts={} crossRefs={}",
                level.dimension().location(), summary.owners(), summary.definitionsCreated(),
                summary.instancesCreated(), summary.conflicts(), summary.crossRefs().size());
        return summary.owners() > 0;
    }

    /** 合并摘要（纯逻辑，可离线测试）。 */
    public record Summary(int owners, int definitionsCreated, int instancesCreated,
                          int conflicts, List<String> crossRefs) {
    }

    /**
     * 纯逻辑合并：把某维度的旧表并入全局表，并补齐定义与默认实例。
     */
    public static Summary mergeLegacy(final SketchData legacySketches, final SolidData legacySolids,
                                      final AnimationData legacyAnimations, final TopoData legacyTopo,
                                      final SketchData globalSketches, final SolidData globalSolids,
                                      final AnimationData globalAnimations, final TopoData globalTopo,
                                      final PartDefinitionData definitions,
                                      final PartInstanceData instanceData) {
        final Set<UUID> owners = new LinkedHashSet<>();
        int conflicts = 0;

        for (final Sketch sketch : legacySketches.all().values()) {
            if (sketch == null || sketch.id() == null || sketch.body() == null) {
                continue;
            }
            owners.add(sketch.body());
            if (!globalSketches.putIfAbsent(sketch)) {
                conflicts++;
            }
        }
        for (final Solid solid : legacySolids.all().values()) {
            if (solid == null || solid.id() == null || solid.body() == null) {
                continue;
            }
            owners.add(solid.body());
            if (!globalSolids.putIfAbsent(solid)) {
                conflicts++;
            }
        }
        for (final Animation animation : legacyAnimations.all().values()) {
            if (animation == null || animation.id() == null || animation.body() == null) {
                continue;
            }
            owners.add(animation.body());
            if (!globalAnimations.putIfAbsent(animation)) {
                conflicts++;
            }
        }
        for (final TopoRef ref : legacyTopo.refs().values()) {
            if (ref == null || ref.id() == null) {
                continue;
            }
            if (ref.bodyId() != null) {
                owners.add(ref.bodyId());
            }
            globalTopo.putIfAbsent(ref);
        }
        for (final Map.Entry<UUID, List<UUID>> entry : legacyTopo.filletEdges().entrySet()) {
            globalTopo.bindFilletIfAbsent(entry.getKey(), entry.getValue());
        }

        int definitionsCreated = 0;
        int instancesCreated = 0;
        for (final UUID owner : owners) {
            final boolean hadDefinition = definitions.byId(owner) != null;
            final PartDefinition definition = definitions.computeIfAbsent(
                    owner, PartDefinition.defaultName(owner));
            if (!hadDefinition) {
                definitionsCreated++;
            }
            final boolean hadInstance = instanceData.instancesOfBody(owner).stream()
                    .anyMatch(instance -> instance.partId().equals(owner));
            if (!hadInstance) {
                instanceData.ensureDefaultInstance(owner, owner, definition.name());
                instancesCreated++;
            }
        }

        final List<String> crossRefs = PartValidation.findCrossOwnerRefs(
                globalSolids, globalSketches, globalAnimations, globalTopo);
        return new Summary(owners.size(), definitionsCreated, instancesCreated, conflicts, crossRefs);
    }
}
