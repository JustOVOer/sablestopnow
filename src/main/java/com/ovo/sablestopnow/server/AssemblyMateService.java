package com.ovo.sablestopnow.server;

import com.ovo.sablestopnow.SablestopNow;
import com.ovo.sablestopnow.geometry.GeometryRuntime;
import com.ovo.sablestopnow.part.AssemblyMate;
import com.ovo.sablestopnow.part.AssemblyMateKind;
import com.ovo.sablestopnow.part.AssemblyMateNetworking;
import com.ovo.sablestopnow.part.AssemblyMateSolver;
import com.ovo.sablestopnow.part.BodyGeomRef;
import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.MateEndpoint;
import com.ovo.sablestopnow.part.MateGeom;
import com.ovo.sablestopnow.part.MateGeometryMath;
import com.ovo.sablestopnow.part.PartGeomRef;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartInstanceData;
import com.ovo.sablestopnow.part.PartNetworking;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchData;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 服务端权威的新装配配合服务（P5）。
 *
 * <p>只处理同一 body 内的零件实例与所在结构面。客户端提交的几何必须与当前定义
 * 重新计算出的候选严格匹配（featureId + 几何），否则拒绝；求解器收敛后才写入
 * 实例变换；冲突 / 过约束的创建或启用会整体回滚，不留下坏配合阻塞后续拖动。
 */
public final class AssemblyMateService {

    private AssemblyMateService() {
    }

    public record SolveApply(AssemblyMateSolver.SolveResult solve, boolean changed) {
    }

    // ============ 创建 / 更新 / 启停 / 删除 ============

    public static void apply(final ServerLevel level, final ServerPlayer player,
                             final AssemblyMate incoming) {
        if (level == null || incoming == null) {
            return;
        }
        final AssemblyMateData data = AssemblyMateData.get(level);
        final AssemblyMate existing = data.byId(incoming.id());
        if (existing != null && !existing.bodyId().equals(incoming.bodyId())) {
            feedback(player, "part.mate.error.body_mismatch", true, "");
            return;
        }
        if (incoming.bodyId() == null || incoming.kind() == null
                || !PartLibraryService.bodyPresent(level, incoming.bodyId())) {
            SablestopNow.LOGGER.warn("[mate] apply rejected (body missing): body={} kind={} present={}",
                    incoming.bodyId(), incoming.kind(),
                    incoming.bodyId() != null && PartLibraryService.bodyPresent(level, incoming.bodyId()));
            feedback(player, "part.mate.error.body_missing", true, "");
            return;
        }
        final Validation checked = validateEndpoints(level, incoming);
        if (checked.error() != null) {
            SablestopNow.LOGGER.warn("[mate] apply rejected ({}): body={} kind={} a={} b={}",
                    checked.error(), incoming.bodyId(), incoming.kind(),
                    incoming.a().isPart() ? incoming.a().part().geom().describe() : incoming.a().body().describe(),
                    incoming.b().isPart() ? incoming.b().part().geom().describe() : incoming.b().body().describe());
            feedback(player, checked.error(), true, "");
            return;
        }
        double value = incoming.value();
        if (incoming.kind() == AssemblyMateKind.DISTANCE) {
            if (!Double.isFinite(value) || Math.abs(value) > 4096.0) {
                feedback(player, "part.mate.error.value", true, "");
                return;
            }
        } else if (incoming.kind() == AssemblyMateKind.ANGLE) {
            if (!Double.isFinite(value) || Math.abs(value) > 180.0) {
                feedback(player, "part.mate.error.value", true, "");
                return;
            }
        } else {
            value = 0.0;
        }
        final int number = existing != null ? existing.number() : data.nextNumber(incoming.bodyId());
        final AssemblyMate normalized = new AssemblyMate(incoming.id(), incoming.bodyId(), number,
                incoming.kind(), checked.mate().a(), checked.mate().b(), value, incoming.flip(),
                incoming.enabled(), true, normalizeName(incoming.name()));
        data.put(normalized);
        SolveApply solved = solveAndApply(level, normalized.bodyId());
        AssemblyMate effective = normalized;
        if (!solved.solve().converged()
                && (normalized.kind() == AssemblyMateKind.COINCIDENT
                        || normalized.kind() == AssemblyMateKind.DISTANCE
                        || normalized.kind() == AssemblyMateKind.ANGLE)) {
            // R7-3：另一侧已经固定（旋转锁死）时，相向两面的法线是反向的，默认 flip 会要求
            // 零件旋转 180° 而失败。默认方向失败时自动尝试反向对齐（CAD 里同款自动对齐），
            // 收敛则把实际 flip 保存下来，后续拖动/求解不再冲突。
            final AssemblyMate autoAligned = normalized.withFlip(!normalized.flip());
            data.put(autoAligned);
            final SolveApply retry = solveAndApply(level, normalized.bodyId());
            if (retry.solve().converged()) {
                effective = autoAligned;
                solved = retry;
                SablestopNow.LOGGER.info(
                        "[mate] apply auto-aligned flip id={} body={} kind={} flip={}",
                        autoAligned.id().toString().substring(0, 8), autoAligned.bodyId(),
                        autoAligned.kind(), autoAligned.flip());
            } else {
                // 冲突 / 过约束：不保存这次尝试（否则冲突配合会留在右树并让后续所有拖动/求解都失败）。
                if (existing != null) {
                    data.put(existing);
                } else {
                    data.remove(normalized.id());
                }
                AssemblyMateNetworking.broadcast(level);
                SablestopNow.LOGGER.warn("[mate] apply rolled back id={} body={} kind={} a={} b={} conflicts={}",
                        normalized.id().toString().substring(0, 8), normalized.bodyId(),
                        normalized.kind(), endpointDesc(normalized.a()), endpointDesc(normalized.b()),
                        conflictDetail(solved.solve()));
                feedback(player, "part.mate.conflict", true, conflictDetail(solved.solve()));
                return;
            }
        }
        SablestopNow.LOGGER.info("[mate] apply id={} body={} kind={} value={} flip={} converged={} changed={} iters={}",
                effective.id().toString().substring(0, 8), effective.bodyId(),
                effective.kind(), effective.value(), effective.flip(), solved.solve().converged(),
                solved.changed(), solved.solve().iterations());
        AssemblyMateNetworking.broadcast(level);
        if (solved.changed()) {
            PartNetworking.broadcastInstances(level);
        }
        feedback(player, existing == null ? "part.mate.applied" : "part.mate.updated",
                false, "");
    }

    public static void setEnabled(final ServerLevel level, final ServerPlayer player,
                                  final UUID mateId, final boolean enabled) {
        if (level == null || mateId == null) {
            return;
        }
        final AssemblyMateData data = AssemblyMateData.get(level);
        final AssemblyMate mate = data.byId(mateId);
        if (mate == null) {
            feedback(player, "part.mate.error.missing", true, "");
            return;
        }
        data.put(mate.withEnabled(enabled));
        SolveApply solved = null;
        if (enabled) {
            solved = solveAndApply(level, mate.bodyId());
        }
        if (solved != null && !solved.solve().converged()) {
            data.put(mate);
            AssemblyMateNetworking.broadcast(level);
            feedback(player, "part.mate.conflict", true, conflictDetail(solved.solve()));
            return;
        }
        AssemblyMateNetworking.broadcast(level);
        if (solved != null && solved.changed()) {
            PartNetworking.broadcastInstances(level);
        }
        feedback(player, enabled ? "part.mate.enabled" : "part.mate.disabled", false, "");
    }

    public static void delete(final ServerLevel level, final ServerPlayer player,
                              final UUID mateId) {
        if (level == null || mateId == null) {
            return;
        }
        final AssemblyMateData data = AssemblyMateData.get(level);
        if (!data.remove(mateId)) {
            feedback(player, "part.mate.error.missing", true, "");
            return;
        }
        AssemblyMateNetworking.broadcast(level);
        feedback(player, "part.mate.deleted", false, "");
    }

    // ============ 求解 / 拖动投影 ============

    public static SolveApply solveAndApply(final ServerLevel level, final UUID bodyId) {
        final PartInstanceData instances = PartInstanceData.get(level);
        final List<PartInstance> list = instances.instancesOfBody(bodyId);
        final List<AssemblyMate> mates = AssemblyMateData.get(level).ofBody(bodyId);
        final AssemblyMateSolver.SolveResult result =
                AssemblyMateSolver.solveBody(bodyId, list, mates);
        if (!result.converged()) {
            SablestopNow.LOGGER.warn("[mate] solve failed body={} iterations={} conflicts={}",
                    bodyId, result.iterations(), conflictDetail(result));
        }
        boolean changed = false;
        if (result.converged()) {
            for (final PartInstance inst : list) {
                final InstanceTransform next = result.transforms().get(inst.id());
                if (next != null && !inst.transform().approxEquals(next, 1.0e-9)) {
                    instances.put(inst.withTransform(next));
                    changed = true;
                }
            }
            if (changed) {
                instances.recomputeDrivenTransforms();
                SolidCollisionService.markDirty(level, bodyId);
            }
        }
        return new SolveApply(result, changed);
    }

    /**
     * 启动 / 登录时自愈旧存档里的冲突配合：若某个 body 的全部配合无法收敛，尝试逐条移除
     * 最近创建的配合直到剩余约束可解（优先移除“最后加进来的那条过约束”）。
     */
    public static void sanitizeAll(final MinecraftServer server) {
        if (server == null) {
            return;
        }
        for (final ServerLevel level : server.getAllLevels()) {
            final AssemblyMateData data = AssemblyMateData.get(level);
            if (data.all().isEmpty()) {
                continue;
            }
            final PartInstanceData instanceData = PartInstanceData.get(level);
            final Set<UUID> bodies = new LinkedHashSet<>();
            for (final AssemblyMate mate : data.all().values()) {
                bodies.add(mate.bodyId());
            }
            boolean levelChanged = false;
            for (final UUID bodyId : bodies) {
                final List<AssemblyMate> mates = data.ofBody(bodyId);
                if (mates.size() < 2) {
                    continue;
                }
                final List<PartInstance> instances = instanceData.instancesOfBody(bodyId);
                if (AssemblyMateSolver.solveBody(bodyId, instances, mates).converged()) {
                    continue;
                }
                final List<AssemblyMate> sorted = new ArrayList<>(mates);
                sorted.sort(Comparator.comparingInt(AssemblyMate::number).reversed());
                boolean repaired = false;
                for (final AssemblyMate candidate : sorted) {
                    final List<AssemblyMate> remaining = new ArrayList<>(mates);
                    remaining.removeIf(m -> m.id().equals(candidate.id()));
                    if (!AssemblyMateSolver.solveBody(bodyId, instances, remaining).converged()) {
                        continue;
                    }
                    data.remove(candidate.id());
                    levelChanged = true;
                    repaired = true;
                    SablestopNow.LOGGER.warn(
                            "[mate] startup repair removed conflicting mate id={} number={} body={}",
                            candidate.id().toString().substring(0, 8), candidate.number(), bodyId);
                    final SolveApply applied = solveAndApply(level, bodyId);
                    if (applied.changed()) {
                        PartNetworking.broadcastInstances(level);
                    }
                    break;
                }
                if (!repaired) {
                    SablestopNow.LOGGER.warn(
                            "[mate] startup repair could not resolve conflicts for body={}; leaving data",
                            bodyId);
                }
            }
            if (levelChanged) {
                AssemblyMateNetworking.broadcast(level);
            }
        }
    }

    /**
     * 拖动一个实例：把候选位姿交给求解器投影，收敛时一次性写入所有受影响实例。
     * 返回 {@code null} 表示不收敛（调用方应拒绝且不写入任何实例）。
     */
    @Nullable
    public static SolveApply projectDragAndApply(final ServerLevel level, final PartInstance target,
                                                 final InstanceTransform proposed) {
        if (level == null || target == null || proposed == null) {
            return null;
        }
        final PartInstanceData instances = PartInstanceData.get(level);
        final UUID bodyId = target.bodyId();
        final List<PartInstance> list = instances.instancesOfBody(bodyId);
        final List<AssemblyMate> mates = AssemblyMateData.get(level).ofBody(bodyId);
        AssemblyMateSolver.SolveResult result =
                AssemblyMateSolver.projectDrag(bodyId, list, mates, target.id(), proposed);
        if (!result.converged()) {
            // 旧存档可能残留冲突配合（旧版本冲突时仍保存）。拖动时忽略冲突项重试，
            // 避免一个坏配合把整个装配体的拖动全部锁死。
            final Set<UUID> bad = new HashSet<>();
            for (final AssemblyMateSolver.Conflict conflict : result.conflicts()) {
                if (conflict.mateId() != null) {
                    bad.add(conflict.mateId());
                }
            }
            if (bad.isEmpty()) {
                return null;
            }
            final List<AssemblyMate> filtered = new ArrayList<>();
            for (final AssemblyMate mate : mates) {
                if (!bad.contains(mate.id())) {
                    filtered.add(mate);
                }
            }
            if (filtered.size() == mates.size()) {
                return null;
            }
            result = AssemblyMateSolver.projectDrag(bodyId, list, filtered, target.id(), proposed);
            if (!result.converged()) {
                return null;
            }
        }
        boolean changed = false;
        for (final PartInstance inst : list) {
            final InstanceTransform next = result.transforms().get(inst.id());
            if (next != null && !inst.transform().approxEquals(next, 1.0e-9)) {
                instances.put(inst.withTransform(next));
                changed = true;
            }
        }
        if (changed) {
            instances.recomputeDrivenTransforms();
            SolidCollisionService.markDirty(level, bodyId);
        }
        return new SolveApply(result, changed);
    }

    // ============ 级联 / 定义变化 / 清理 ============

    public static void onInstanceDeleted(final ServerLevel level, final UUID bodyId,
                                         final UUID instanceId) {
        if (level == null || bodyId == null || instanceId == null) {
            return;
        }
        final AssemblyMateData data = AssemblyMateData.get(level);
        int removed = data.removeForInstance(instanceId);
        if (removed > 0) {
            AssemblyMateNetworking.broadcast(level);
        }
    }

    public static void pruneDangling(final ServerLevel level, final UUID bodyId) {
        if (level == null || bodyId == null) {
            return;
        }
        final Set<UUID> alive = new HashSet<>();
        for (final PartInstance inst : PartInstanceData.get(level).instancesOfBody(bodyId)) {
            alive.add(inst.id());
        }
        if (AssemblyMateData.get(level).pruneDangling(bodyId, alive) > 0) {
            AssemblyMateNetworking.broadcast(level);
        }
    }

    /** 复制为独立定义等导致实例引用定义变化：相关配合全部失效（等待重选端点）。 */
    public static void invalidateMatesForInstance(final ServerLevel level, final UUID instanceId) {
        if (level == null || instanceId == null) {
            return;
        }
        final AssemblyMateData data = AssemblyMateData.get(level);
        boolean changed = false;
        for (final AssemblyMate mate : new ArrayList<>(data.all().values())) {
            if (!mate.referencesInstance(instanceId)) {
                continue;
            }
            final MateEndpoint a = invalidateEndpoint(mate.a(), instanceId);
            final MateEndpoint b = invalidateEndpoint(mate.b(), instanceId);
            final AssemblyMate next = mate.withEndpoints(a, b, mate.value(), mate.flip())
                    .withValid(false);
            data.put(next);
            changed = true;
        }
        if (changed) {
            AssemblyMateNetworking.broadcast(level);
        }
    }

    private static MateEndpoint invalidateEndpoint(final MateEndpoint endpoint,
                                                   final UUID instanceId) {
        if (endpoint != null && endpoint.isPart()
                && endpoint.part().instanceId().equals(instanceId)) {
            return MateEndpoint.ofPart(endpoint.part().withValid(false));
        }
        return endpoint;
    }

    /**
     * 定义几何变化后：在所有维度重算相关零件候选，同 featureId + 同指纹才保持有效；
     * 否则标红失效等待重选（不按坐标最近静默换目标）。
     */
    public static void refreshDefinitionMates(final MinecraftServer server, final UUID partId) {
        if (server == null || partId == null) {
            return;
        }
        final ServerLevel overworld = server.overworld();
        if (overworld == null) {
            return;
        }
        // 没有任何配合引用这个定义时无需重算几何候选（避免每次保存特征都跑一遍 CSG/特征图）。
        boolean relevant = false;
        for (final ServerLevel level : server.getAllLevels()) {
            for (final AssemblyMate mate : AssemblyMateData.get(level).all().values()) {
                if (mate.referencesPart(partId)) {
                    relevant = true;
                    break;
                }
            }
            if (relevant) {
                break;
            }
        }
        if (!relevant) {
            return;
        }
        final List<MateGeometryMath.Candidate> candidates = candidatesForPart(overworld, partId);
        if (candidates.isEmpty()) {
            SablestopNow.LOGGER.warn("[mate] definition has no reconstructed candidates for part={}",
                    partId);
        }
        for (final ServerLevel level : server.getAllLevels()) {
            final AssemblyMateData data = AssemblyMateData.get(level);
            boolean changed = false;
            for (final AssemblyMate mate : new ArrayList<>(data.all().values())) {
                if (!mate.referencesPart(partId)) {
                    continue;
                }
                final MateEndpoint a = refreshEndpoint(mate.a(), partId, candidates);
                final MateEndpoint b = refreshEndpoint(mate.b(), partId, candidates);
                boolean valid = true;
                if (a != null && a.isPart() && a.part().partId().equals(partId)) {
                    valid &= a.part().valid();
                }
                if (b != null && b.isPart() && b.part().partId().equals(partId)) {
                    valid &= b.part().valid();
                }
                // 其它零件端点的既有 valid 也要保留。
                if (a != null && a.isPart() && !a.part().partId().equals(partId)) {
                    valid &= a.part().valid();
                }
                if (b != null && b.isPart() && !b.part().partId().equals(partId)) {
                    valid &= b.part().valid();
                }
                final AssemblyMate next = mate.withEndpoints(a, b, mate.value(), mate.flip())
                        .withValid(valid);
                if (!sameMate(mate, next)) {
                    data.put(next);
                    changed = true;
                }
            }
            if (changed) {
                AssemblyMateNetworking.broadcast(level);
            }
        }
    }

    private static MateEndpoint refreshEndpoint(final MateEndpoint endpoint, final UUID partId,
                                                final List<MateGeometryMath.Candidate> candidates) {
        if (endpoint == null || !endpoint.isPart()
                || !endpoint.part().partId().equals(partId)) {
            return endpoint;
        }
        final PartGeomRef ref = endpoint.part();
        final MateGeometryMath.Candidate match = MateGeometryMath.match(ref.featureId(),
                ref.geom(), candidates);
        if (match == null) {
            return MateEndpoint.ofPart(ref.withValid(false));
        }
        return MateEndpoint.ofPart(new PartGeomRef(ref.instanceId(), ref.partId(),
                ref.featureId(), match.geom(), match.fingerprint(), true));
    }

    private static boolean sameMate(final AssemblyMate a, final AssemblyMate b) {
        return a.kind() == b.kind() && a.value() == b.value() && a.flip() == b.flip()
                && a.enabled() == b.enabled() && a.valid() == b.valid()
                && a.number() == b.number() && a.bodyId().equals(b.bodyId())
                && a.a().save().equals(b.a().save())
                && a.b().save().equals(b.b().save());
    }

    // ============ 校验 ============

    public static List<MateGeometryMath.Candidate> candidatesForPart(final ServerLevel level,
                                                                     final UUID partId) {
        if (level == null || partId == null) {
            return List.of();
        }
        final List<Solid> solids = SolidData.get(level).ofPart(partId);
        if (solids.isEmpty()) {
            return List.of();
        }
        final List<Sketch> sketches = SketchData.get(level).ofPart(partId);
        final List<Solid.Placed> placed = GeometryRuntime.backend().placeAll(solids, sketches);
        return MateGeometryMath.allCandidates(placed);
    }

    private record Validation(AssemblyMate mate, @Nullable String error) {
    }

    private static Validation validateEndpoints(final ServerLevel level, final AssemblyMate mate) {
        final MateEndpoint a = mate.a();
        final MateEndpoint b = mate.b();
        if (!a.isPart() && !b.isPart()) {
            return new Validation(mate, "part.mate.error.need_part");
        }
        if (a.isPart() && b.isPart()
                && a.part().instanceId().equals(b.part().instanceId())) {
            return new Validation(mate, "part.mate.error.same_instance");
        }
        if (!AssemblyMateSolver.compatible(mate.kind(), a.geom().kind(), b.geom().kind())) {
            return new Validation(mate, "part.mate.error.unsupported");
        }
        final Map<UUID, List<MateGeometryMath.Candidate>> cache = new HashMap<>();
        final MateEndpoint checkedA = validateEndpoint(level, mate.bodyId(), a, cache);
        final MateEndpoint checkedB = validateEndpoint(level, mate.bodyId(), b, cache);
        if (checkedA == null || checkedB == null) {
            return new Validation(mate, "part.mate.error.endpoint");
        }
        // 服务端重新识别并规范化几何/指纹，客户端数据不可信。
        return new Validation(mate.withEndpoints(checkedA, checkedB, mate.value(), mate.flip()),
                null);
    }

    @Nullable
    private static MateEndpoint validateEndpoint(final ServerLevel level, final UUID bodyId,
                                                  final MateEndpoint endpoint,
                                                  final Map<UUID, List<MateGeometryMath.Candidate>> cache) {
        if (endpoint == null) {
            return null;
        }
        if (endpoint.isBody()) {
            final BodyGeomRef body = endpoint.body();
            if (body == null || !body.bodyId().equals(bodyId)
                    || !finite(body.geom())) {
                return null;
            }
            return endpoint;
        }
        final PartGeomRef ref = endpoint.part();
        final PartInstance inst = PartInstanceData.get(level).byId(ref.instanceId());
        if (inst == null || !inst.bodyId().equals(bodyId)
                || !inst.partId().equals(ref.partId())
                || inst.driver() != null || !inst.mateEnabled()) {
            return null;
        }
        final List<MateGeometryMath.Candidate> candidates = cache.computeIfAbsent(ref.partId(),
                id -> candidatesForPart(level, id));
        MateGeometryMath.Candidate match = MateGeometryMath.match(ref.featureId(),
                ref.geom(), candidates);
        if (match == null) {
            // 建模/客户端缓存可能有极小数值差异：创建配合时按同 featureId+同几何类型取最近候选，
            // 并用服务端重建几何规范化；之后定义编辑的自动重匹配仍走严格 match。
            match = MateGeometryMath.matchLoose(ref.featureId(), ref.geom(), candidates);
            if (match != null) {
                SablestopNow.LOGGER.info("[mate] endpoint normalized by loose match: feature={} kind={}",
                        ref.featureId().toString().substring(0, 8), ref.geom().kind());
            }
        }
        if (match == null) {
            SablestopNow.LOGGER.warn("[mate] endpoint not found in rebuilt geometry: feature={} kind={} geom={} candidates={}",
                    ref.featureId().toString().substring(0, 8), ref.geom().kind(), ref.geom().describe(),
                    candidates.size());
            return null;
        }
        return MateEndpoint.ofPart(new PartGeomRef(ref.instanceId(), ref.partId(),
                ref.featureId(), match.geom(), match.fingerprint(), true));
    }

    private static boolean finite(final MateGeom geom) {
        return geom != null && geom.origin() != null && geom.direction() != null;
    }

    private static String endpointDesc(final MateEndpoint endpoint) {
        if (endpoint == null) {
            return "?";
        }
        if (endpoint.isPart()) {
            return "part:" + endpoint.part().instanceId().toString().substring(0, 8)
                    + ":" + endpoint.part().geom().describe();
        }
        return "body:" + endpoint.body().face() + ":" + endpoint.body().geom().describe();
    }

    private static String normalizeName(final String raw) {
        if (raw == null) {
            return "";
        }
        final String trimmed = raw.trim();
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }

    private static String conflictDetail(final AssemblyMateSolver.SolveResult result) {
        final StringBuilder sb = new StringBuilder();
        for (final AssemblyMateSolver.Conflict conflict : result.conflicts()) {
            if (conflict.mateId() == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(conflict.mateId().toString(), 0, 8);
            sb.append(" r=").append(String.format(java.util.Locale.ROOT, "%.4f",
                    conflict.residual()));
        }
        return sb.toString();
    }

    private static void feedback(final ServerPlayer player, final String key,
                                 final boolean error, final String detail) {
        AssemblyMateNetworking.sendFeedback(player, key, error, detail);
        if (player != null && error) {
            final net.minecraft.network.chat.MutableComponent msg =
                    net.minecraft.network.chat.Component.translatable(key);
            if (detail != null && !detail.isEmpty()) {
                msg.append(net.minecraft.network.chat.Component.literal(" · " + detail));
            }
            player.displayClientMessage(msg, false);
        }
    }
}
