package com.ovo.sablestopnow.part;

import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationData;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchData;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidData;
import com.ovo.sablestopnow.sketch.TopoData;
import com.ovo.sablestopnow.sketch.TopoRef;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 零件定义内部引用校验。
 *
 * <p>旧存档允许历史遗留的跨 body 引用（迁移时只警告并保留，保证不丢数据）；
 * 新提交的数据必须满足“引用只指向同一个零件定义”，否则拒绝保存。
 */
public final class PartValidation {

    private PartValidation() {
    }

    @Nullable
    public static String validateSolid(final Solid solid, final Map<UUID, Solid> allSolids,
                                       final Map<UUID, Sketch> allSketches) {
        if (solid == null) {
            return "solid is null";
        }
        final UUID owner = solid.body();
        final boolean placeholderSketch = solid.shape() instanceof Solid.Shape.Plane
                || solid.shape() instanceof Solid.Shape.TriggerPoint
                || solid.shape() instanceof Solid.Shape.Text;
        if (!placeholderSketch) {
            final Sketch sketch = allSketches.get(solid.sketchId());
            if (sketch == null) {
                return "missing sketch " + solid.sketchId();
            }
            if (!sketch.body().equals(owner)) {
                return "sketch owner mismatch: solid=" + owner + " sketch=" + sketch.body();
            }
        }
        final Solid.Shape shape = solid.shape();
        if (shape instanceof final Solid.Shape.Fillet fillet) {
            for (final Solid.Shape.EdgeRef edge : fillet.edges()) {
                final String bad = checkOwner(allSolids, owner, edge.solidId(), "fillet edge");
                if (bad != null) {
                    return bad;
                }
            }
        } else if (shape instanceof final Solid.Shape.Mirror mirror) {
            final String bad = checkList(allSolids, owner, mirror.sources(), "mirror source");
            if (bad != null) {
                return bad;
            }
            final String planeBad = checkOwner(allSolids, owner, mirror.planeSolidId(), "mirror plane");
            if (planeBad != null) {
                return planeBad;
            }
        } else if (shape instanceof final Solid.Shape.Pattern pattern) {
            final String bad = checkList(allSolids, owner, pattern.sources(), "pattern source");
            if (bad != null) {
                return bad;
            }
        } else if (shape instanceof final Solid.Shape.Clone clone) {
            final String bad = checkList(allSolids, owner, clone.sources(), "clone source");
            if (bad != null) {
                return bad;
            }
        } else if (shape instanceof final Solid.Shape.Plane plane) {
            final String bad = checkOwner(allSolids, owner, plane.sourceSolid(), "plane source");
            if (bad != null) {
                return bad;
            }
        } else if (shape instanceof final Solid.Shape.TriggerPoint trigger) {
            final String bad = checkOwner(allSolids, owner, trigger.sourceSolid(), "trigger source");
            if (bad != null) {
                return bad;
            }
        } else if (shape instanceof final Solid.Shape.Text text) {
            final String bad = checkOwner(allSolids, owner, text.sourceSolid(), "text source");
            if (bad != null) {
                return bad;
            }
        }
        return null;
    }

    private static String checkList(final Map<UUID, Solid> all, final UUID owner,
                                    final List<UUID> ids, final String label) {
        if (ids == null) {
            return null;
        }
        for (final UUID id : ids) {
            final String bad = checkOwner(all, owner, id, label);
            if (bad != null) {
                return bad;
            }
        }
        return null;
    }

    private static String checkOwner(final Map<UUID, Solid> all, final UUID owner,
                                     @Nullable final UUID refId, final String label) {
        if (refId == null) {
            return null;
        }
        final Solid target = all.get(refId);
        if (target != null && !target.body().equals(owner)) {
            return label + " crosses definitions: " + refId + " owner=" + target.body()
                    + " expected=" + owner;
        }
        return null;
    }

    /** 扫描当前全局库里的所有跨定义引用（只用于迁移告警/诊断）。 */
    public static List<String> findCrossOwnerRefs(final SolidData solids,
                                                  final SketchData sketches,
                                                  final AnimationData animations,
                                                  final TopoData topo) {
        final List<String> out = new ArrayList<>();
        final Map<UUID, Solid> byId = new HashMap<>();
        final Map<UUID, Sketch> sketchById = new HashMap<>();
        if (sketches != null) {
            for (final Sketch sketch : sketches.all().values()) {
                if (sketch != null && sketch.id() != null) {
                    sketchById.put(sketch.id(), sketch);
                }
            }
        }
        if (solids != null) {
            for (final Solid solid : solids.all().values()) {
                if (solid != null && solid.id() != null) {
                    byId.put(solid.id(), solid);
                }
            }
            for (final Solid solid : byId.values()) {
                final String bad = validateSolid(solid, byId, sketchById);
                if (bad != null) {
                    out.add("solid " + solid.id() + ": " + bad);
                }
            }
        }
        if (topo != null) {
            for (final TopoRef ref : topo.refs().values()) {
                for (final UUID contributor : ref.contributors()) {
                    final Solid target = byId.get(contributor);
                    if (target != null && ref.bodyId() != null
                            && !target.body().equals(ref.bodyId())) {
                        out.add("topo " + ref.id() + ": contributor " + contributor
                                + " owner=" + target.body() + " expected=" + ref.bodyId());
                    }
                }
            }
        }
        if (animations != null) {
            for (final Animation animation : animations.all().values()) {
                for (final var group : animation.groups()) {
                    for (final UUID featureId : group.featureIds()) {
                        final Solid target = byId.get(featureId);
                        if (target != null && !target.body().equals(animation.body())) {
                            out.add("animation " + animation.id() + ": feature " + featureId
                                    + " owner=" + target.body() + " expected=" + animation.body());
                        }
                    }
                }
            }
        }
        return out;
    }
}
