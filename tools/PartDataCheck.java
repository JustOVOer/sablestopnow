// 离线门禁：零件库数据层（InstanceTransform / PartDefinitionData / PartInstanceData /
// PartValidation / PartMigration 纯逻辑 / 单实例兼容）。
//
// 需要 Minecraft NBT/SavedData 与 JOML 类，走完整 classpath。
// 最后一行固定输出 PART_DATA_CHECK=OK checks=N failures=0 供 verify-all.ps1 grep。

import com.ovo.sablestopnow.anim.Animation;
import com.ovo.sablestopnow.anim.AnimationData;
import com.ovo.sablestopnow.anim.AnimationInput;
import com.ovo.sablestopnow.anim.AnimationMath;
import com.ovo.sablestopnow.anim.AnimationMode;
import com.ovo.sablestopnow.anim.AnimationNames;
import com.ovo.sablestopnow.geom.BodyFaceRef;
import com.ovo.sablestopnow.part.AssemblyMate;
import com.ovo.sablestopnow.part.AssemblyMateKind;
import com.ovo.sablestopnow.part.AssemblyMateSolver;
import com.ovo.sablestopnow.part.BodyGeomRef;
import com.ovo.sablestopnow.part.CollisionKey;
import com.ovo.sablestopnow.part.MateEndpoint;
import com.ovo.sablestopnow.part.MateGeom;
import com.ovo.sablestopnow.part.MateGeomKind;
import com.ovo.sablestopnow.part.MateGeometryMath;
import com.ovo.sablestopnow.part.PartGeomRef;
import com.ovo.sablestopnow.server.AssemblyMateData;
import com.ovo.sablestopnow.part.EditContext;
import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.compat.blueprint.ModelBlueprintNbt;
import com.ovo.sablestopnow.part.PartDefinitionCodec;
import com.ovo.sablestopnow.part.PartDefinitionData;
import com.ovo.sablestopnow.part.PartFavorite;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartInstanceData;
import com.ovo.sablestopnow.part.PartMigration;
import com.ovo.sablestopnow.part.PartNbtCopy;
import com.ovo.sablestopnow.part.PartOperation;
import com.ovo.sablestopnow.part.PartOperationMath;
import com.ovo.sablestopnow.part.PartPlacementMath;
import com.ovo.sablestopnow.part.PartValidation;
import com.ovo.sablestopnow.sketch.Extrude;
import com.ovo.sablestopnow.sketch.Features;
import com.ovo.sablestopnow.sketch.Sketch;
import com.ovo.sablestopnow.sketch.SketchData;
import com.ovo.sablestopnow.sketch.SketchPlane;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidAppearance;
import com.ovo.sablestopnow.sketch.SolidData;
import com.ovo.sablestopnow.sketch.TopoData;
import com.ovo.sablestopnow.sketch.TopoRef;
import net.minecraft.nbt.CompoundTag;
import org.joml.Matrix4d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class PartDataCheck {

    private static int checks;
    private static int failures;

    private PartDataCheck() {
    }

    private static void check(final boolean condition, final String label) {
        checks++;
        if (!condition) {
            failures++;
            System.out.println("  FAIL " + label);
        }
    }

    private static void near(final double actual, final double expected, final double eps,
                             final String label) {
        check(Math.abs(actual - expected) <= eps,
                label + ": expected " + expected + " actual " + actual);
    }

    private static Sketch sketch(final UUID owner, final String name) {
        return new Sketch(UUID.randomUUID(), owner, name,
                SketchPlane.base(SketchPlane.Base.FRONT, new Vector3d()));
    }

    public static void main(final String[] args) {
        System.out.println("=== part data layer checks ===");
        testInstanceTransform();
        testBodyFaceGeometry();
        testDefinitions();
        testInstances();
        testPruneDoesNotTouchDefinitions();
        testStaleBodies();
        testValidation();
        testMigrationMerge();
        testInstanceKeysAndCommunicationNames();
        testEditContext();
        testDefinitionCopyRemap();
        testPlacementMath();
        testOperationMath();
        testOperationsData();
        testMateGeometry();
        testAssemblyMateSolver();
        testAssemblyMateData();
        testDefinitionExchangeHashAndCopy();
        testBlueprintV2Remap();

        System.out.println("=== " + checks + " checks, " + failures + " failures ===");
        System.out.println("PART_DATA_CHECK=" + (failures == 0 ? "OK" : "FAIL")
                + " checks=" + checks + " failures=" + failures);
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void testInstanceTransform() {
        final InstanceTransform identity = InstanceTransform.IDENTITY;
        check(identity.isIdentity(), "identity is identity");
        near(identity.matrix().determinant(), 1.0, 1e-12, "identity det");

        final Quaterniond rot = new Quaterniond().rotationY(Math.toRadians(90.0));
        final InstanceTransform t = new InstanceTransform(1.5, -2.0, 3.25,
                rot.x, rot.y, rot.z, rot.w, true);
        near(t.matrix().determinant(), -1.0, 1e-9, "mirrored det = -1");
        final InstanceTransform back = t.inverse().compose(t);
        check(back.isIdentity(), "inverse * t = identity (with mirror)");
        final InstanceTransform inv = t.compose(t.inverse());
        check(inv.isIdentity(), "t * inverse = identity (with mirror)");

        final Vector3d p = new Vector3d(2.0, 5.0, -1.0);
        final Vector3d world = t.apply(p);
        final Vector3d local = t.inverse().apply(world);
        near(local.x, p.x, 1e-9, "inverse point x");
        near(local.y, p.y, 1e-9, "inverse point y");
        near(local.z, p.z, 1e-9, "inverse point z");

        final InstanceTransform fromMatrix = InstanceTransform.fromMatrix(t.matrix());
        check(fromMatrix.approxEquals(t, 1e-9), "fromMatrix(matrix(t)) roundtrip");
        near(fromMatrix.mirrored() ? -1.0 : 1.0, -1.0, 0.0, "fromMatrix keeps mirrored");

        final CompoundTag tag = t.save();
        final InstanceTransform loaded = InstanceTransform.load(tag);
        check(loaded.approxEquals(t, 1e-12), "InstanceTransform NBT roundtrip");

        boolean threw = false;
        try {
            InstanceTransform.fromMatrix(new Matrix4d().scale(2.0));
        } catch (final IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "non-orthonormal matrix rejected");

        final InstanceTransform composed = InstanceTransform.translation(1, 2, 3)
                .compose(InstanceTransform.translation(4, 5, 6));
        final Vector3d origin = composed.apply(new Vector3d());
        near(origin.x, 5.0, 1e-12, "compose translation x");
        near(origin.y, 7.0, 1e-12, "compose translation y");
        near(origin.z, 9.0, 1e-12, "compose translation z");
    }

    private static void testBodyFaceGeometry() {
        final net.minecraft.core.BlockPos block = new net.minecraft.core.BlockPos(0, 0, 0);
        final net.minecraft.core.Direction face = net.minecraft.core.Direction.UP;
        final Vector3d center = BodyFaceRef.faceCenter(block, face);
        near(center.x, 0.5, 1e-12, "face center x");
        near(center.y, 1.0, 1e-12, "face center y");
        near(center.z, 0.5, 1e-12, "face center z");
        final Vector3d c0 = BodyFaceRef.faceCorner(block, face, 0);
        final Vector3d c1 = BodyFaceRef.faceCorner(block, face, 1);
        final Vector3d c2 = BodyFaceRef.faceCorner(block, face, 2);
        final Vector3d c3 = BodyFaceRef.faceCorner(block, face, 3);
        near(c0.x, 0.0, 1e-12, "corner0 x");
        near(c0.z, 0.0, 1e-12, "corner0 z");
        near(c1.x, 1.0, 1e-12, "corner1 x");
        near(c2.z, 1.0, 1e-12, "corner2 z");
        near(c3.x, 1.0, 1e-12, "corner3 x");
        near(c3.z, 1.0, 1e-12, "corner3 z");
        final Vector3d e0 = BodyFaceRef.faceEdgeMidpoint(block, face, 0);
        near(e0.x, 0.5, 1e-12, "edge0 midpoint x");
        near(e0.z, 0.0, 1e-12, "edge0 midpoint z (u edge, not diagonal)");
        final Vector3d e1 = BodyFaceRef.faceEdgeMidpoint(block, face, 1);
        near(e1.x, 1.0, 1e-12, "edge1 midpoint x");
        near(e1.z, 0.5, 1e-12, "edge1 midpoint z");
        final Vector3d dir0 = BodyFaceRef.faceEdgeDirection(face, 0);
        near(dir0.x, 1.0, 1e-12, "edge0 direction = +u");
    }

    private static void testDefinitions() {
        final UUID id = UUID.randomUUID();
        final UUID feature = UUID.randomUUID();
        final PartDefinition def = PartDefinition.create(id, "Gear")
                .withFavorites(List.of(new PartFavorite(UUID.randomUUID(), "Main", List.of(feature))));
        final PartDefinitionData data = new PartDefinitionData();
        check(data.putIfAbsent(def), "first putIfAbsent succeeds");
        check(!data.putIfAbsent(PartDefinition.create(id, "Other")), "duplicate id ignored");
        check(data.nameUsed("Gear", null), "nameUsed finds Gear");
        check(!data.nameUsed("Gear", id), "nameUsed excludes self");

        final CompoundTag tag = data.save(new CompoundTag(), null);
        final PartDefinitionData loaded = PartDefinitionData.load(tag, null);
        final PartDefinition back = loaded.byId(id);
        check(back != null, "definition loaded");
        if (back != null) {
            check("Gear".equals(back.name()), "definition name roundtrip");
            check(back.favorites().size() == 1, "favorites count roundtrip");
            check(back.favorites().get(0).featureIds().equals(List.of(feature)),
                    "favorite feature id roundtrip");
        }
        final CompoundTag bad = new CompoundTag();
        bad.putString("definitions", "not a list");
        check(PartDefinitionData.load(bad, null).all().isEmpty(), "bad definitions tag -> empty");
    }

    private static void testInstances() {
        final PartInstanceData data = new PartInstanceData();
        final UUID body = UUID.randomUUID();
        final UUID part = UUID.randomUUID();
        final PartInstance first = data.createRoot(body, part, "Instance A",
                InstanceTransform.translation(1, 2, 3));
        check(first.instanceNo() == 1, "first instanceNo = 1");
        check(first.bodyId().equals(body) && first.partId().equals(part), "instance body/part");
        check(first.visible() && !first.translucent() && first.draggable() && first.mateEnabled(),
                "default instance flags");
        check(first.isRoot(), "default driver is root");
        check(data.instancesOfBody(body).size() == 1, "instancesOfBody");
        check(data.instancesOfPart(part).size() == 1, "instancesOfPart");

        check(data.removeInstance(first.id()), "remove instance");
        final PartInstance second = data.createRoot(body, part, "Instance B",
                InstanceTransform.IDENTITY);
        check(second.instanceNo() == 2, "instanceNo is not reused after delete");
        check(data.allocateInstanceNo(body) == 3, "next allocation = 3");

        data.setAnimationState(second.id(), UUID.randomUUID(), 0.5);
        final UUID anim = UUID.randomUUID();
        data.setAnimationState(second.id(), anim, 0.25);
        near(data.animationState(second.id(), anim, 0.0), 0.25, 0.0, "animation state stored");

        final UUID opId = UUID.randomUUID();
        final CompoundTag params = new CompoundTag();
        params.putDouble("spacing", 1.5);
        data.putOperation(new PartOperation(opId, body, PartOperation.Kind.PATTERN,
                List.of(second.id()), List.of(UUID.randomUUID()), params));
        check(data.operationsOfBody(body).size() == 1, "operation stored");

        final CompoundTag tag = data.save(new CompoundTag(), null);
        final PartInstanceData loaded = PartInstanceData.load(tag, null);
        final PartInstance back = loaded.byId(second.id());
        check(back != null, "instance loaded");
        if (back != null) {
            check(back.instanceNo() == 2, "instanceNo roundtrip");
            check(back.transform().approxEquals(second.transform(), 1e-12), "transform roundtrip");
            near(loaded.animationState(second.id(), anim, 0.0), 0.25, 0.0,
                    "animation state roundtrip");
            check(loaded.nextInstanceNo(body) == 4, "nextInstanceNo roundtrip");
        }
        check(loaded.operations().get(opId) != null, "operation roundtrip");
        if (loaded.operations().get(opId) != null) {
            near(loaded.operations().get(opId).paramsCopy().getDouble("spacing"), 1.5, 0.0,
                    "operation params roundtrip");
        }

        final CompoundTag bad = new CompoundTag();
        bad.putString("instances", "not a list");
        check(PartInstanceData.load(bad, null).all().isEmpty(), "bad instances tag -> empty");
    }

    private static void testPruneDoesNotTouchDefinitions() {
        final UUID body = UUID.randomUUID();
        final PartDefinitionData definitions = new PartDefinitionData();
        definitions.put(PartDefinition.create(body, "Bracket"));
        final PartInstanceData instances = new PartInstanceData();
        final PartInstance inst = instances.createRoot(body, body, "Bracket",
                InstanceTransform.IDENTITY);
        instances.setAnimationState(inst.id(), UUID.randomUUID(), 0.4);

        check(instances.pruneBodies(Set.of(body)) == 1, "prune removes one instance");
        check(instances.all().isEmpty(), "instances empty after prune");
        check(definitions.byId(body) != null,
                "definition survives body/instance prune");
        check(instances.animationStatesOf(inst.id()).isEmpty(),
                "pruned instance animation state gone");
    }

    private static void testStaleBodies() {
        final UUID a = UUID.randomUUID();
        final UUID b = UUID.randomUUID();
        final UUID c = UUID.randomUUID();
        check(PartInstanceData.staleBodies(List.of(a, b), List.of(a, b, c)).isEmpty(),
                "all alive -> nothing stale");
        final Set<UUID> stale = PartInstanceData.staleBodies(List.of(a, b), List.of(a));
        check(stale.size() == 1 && stale.contains(b), "only b stale");
        check(PartInstanceData.staleBodies(List.of(a, b), List.of()).isEmpty(),
                "empty alive guard");
        check(PartInstanceData.staleBodies(List.of(a, b), null).isEmpty(),
                "null alive guard");
    }

    private static void testValidation() {
        final UUID ownerA = UUID.randomUUID();
        final UUID ownerB = UUID.randomUUID();
        final SketchData sketches = new SketchData();
        final SolidData solids = new SolidData();

        final Sketch skA = sketch(ownerA, "A");
        sketches.put(skA);
        final Solid solidA = Solid.create(ownerA, skA.id(), 1, Extrude.Params.oneSided(2.0));
        solids.put(solidA);
        check(PartValidation.validateSolid(solidA, solids.all(), sketches.all()) == null,
                "same-definition solid valid");

        final Sketch skB = sketch(ownerB, "B");
        sketches.put(skB);
        final Solid solidB = Solid.create(ownerB, skB.id(), 1, Extrude.Params.oneSided(2.0));
        solids.put(solidB);

        final Solid crossSketch = Solid.create(ownerA, skB.id(), 2, Extrude.Params.oneSided(1.0));
        check(PartValidation.validateSolid(crossSketch, solids.all(), sketches.all()) != null,
                "cross-definition sketch rejected");

        solids.put(crossSketch);
        final Solid crossMirror = new Solid(UUID.randomUUID(), ownerA, skA.id(), 2,
                new Solid.Shape.Mirror(0, 0, 0, 1, 0, 0, List.of(solidB.id()), null),
                SolidAppearance.EMPTY);
        check(PartValidation.validateSolid(crossMirror, solids.all(), sketches.all()) != null,
                "cross-definition mirror source rejected");

        solids.put(crossMirror);
        final List<String> cross = PartValidation.findCrossOwnerRefs(
                solids, sketches, new AnimationData(), new TopoData());
        check(cross.size() >= 2, "findCrossOwnerRefs reports cross refs");
    }

    private static void testMigrationMerge() {
        final UUID bodyA = UUID.randomUUID();
        final SketchData legacySketches = new SketchData();
        final SolidData legacySolids = new SolidData();
        final AnimationData legacyAnimations = new AnimationData();
        final TopoData legacyTopo = new TopoData();

        final Sketch skA = sketch(bodyA, "LegacySketch");
        legacySketches.put(skA);
        final Solid solidA = Solid.create(bodyA, skA.id(), 1, Extrude.Params.oneSided(2.0));
        legacySolids.put(solidA);
        final UUID refId = UUID.randomUUID();
        legacyTopo.put(new TopoRef(refId, TopoRef.Kind.POINT, bodyA,
                List.of(solidA.id()), new double[]{1, 2, 3}));
        final UUID filletId = UUID.randomUUID();
        legacyTopo.bindFillet(filletId, List.of(refId));

        final SketchData globalSketches = new SketchData();
        final SolidData globalSolids = new SolidData();
        final AnimationData globalAnimations = new AnimationData();
        final TopoData globalTopo = new TopoData();
        final PartDefinitionData definitions = new PartDefinitionData();
        final PartInstanceData instances = new PartInstanceData();

        final PartMigration.Summary first = PartMigration.mergeLegacy(
                legacySketches, legacySolids, legacyAnimations, legacyTopo,
                globalSketches, globalSolids, globalAnimations, globalTopo,
                definitions, instances);
        check(first.owners() == 1, "migration owners = 1");
        check(first.definitionsCreated() == 1, "migration creates 1 definition");
        check(first.instancesCreated() == 1, "migration creates 1 default instance");
        check(first.conflicts() == 0, "first migration no conflicts");
        check(first.crossRefs().isEmpty(), "first migration no cross refs");
        check(globalSketches.all().containsKey(skA.id()), "legacy sketch merged");
        check(globalSolids.all().containsKey(solidA.id()), "legacy solid merged");
        check(globalTopo.byId(refId) != null, "legacy topo ref merged");
        check(globalTopo.filletEdges().containsKey(filletId), "legacy fillet binding merged");

        final PartDefinition def = definitions.byId(bodyA);
        check(def != null, "definition id = legacy body id");
        check(def != null && defaultNameMatches(def.name(), bodyA), "default definition name");
        final List<PartInstance> bodyInstances = instances.instancesOfBody(bodyA);
        check(bodyInstances.size() == 1, "default instance exists");
        if (!bodyInstances.isEmpty()) {
            final PartInstance inst = bodyInstances.get(0);
            check(inst.partId().equals(bodyA), "default instance partId = legacy body");
            check(inst.bodyId().equals(bodyA), "default instance bodyId = legacy body");
            check(inst.instanceNo() == 1, "default instanceNo = 1");
            check(inst.transform().isIdentity(), "default instance transform = identity");
            check(inst.visible() && inst.draggable() && inst.mateEnabled() && !inst.translucent(),
                    "default instance flags");
        }

        // 重复迁移必须幂等：不重复加实例，不重复加定义。
        final PartMigration.Summary second = PartMigration.mergeLegacy(
                legacySketches, legacySolids, legacyAnimations, legacyTopo,
                globalSketches, globalSolids, globalAnimations, globalTopo,
                definitions, instances);
        check(second.definitionsCreated() == 0, "second migration creates no definition");
        check(second.instancesCreated() == 0, "second migration creates no instance");
        check(second.conflicts() == 2, "second migration reports duplicate sketch/solid");
        check(instances.instancesOfBody(bodyA).size() == 1, "repeat migration is idempotent");

        // 旧跨定义引用：保留数据，但摘要里必须报告。
        final UUID bodyB = UUID.randomUUID();
        final Sketch skB = sketch(bodyB, "LegacyB");
        legacySketches.put(skB);
        final Solid solidB = Solid.create(bodyB, skB.id(), 1, Extrude.Params.oneSided(1.0));
        legacySolids.put(solidB);
        final Solid cross = new Solid(UUID.randomUUID(), bodyA, skA.id(), 2,
                new Solid.Shape.Mirror(0, 0, 0, 1, 0, 0, List.of(solidB.id()), null),
                SolidAppearance.EMPTY);
        legacySolids.put(cross);

        final SketchData globalSketches2 = new SketchData();
        final SolidData globalSolids2 = new SolidData();
        final PartMigration.Summary crossSummary = PartMigration.mergeLegacy(
                legacySketches, legacySolids, legacyAnimations, legacyTopo,
                globalSketches2, globalSolids2, new AnimationData(), new TopoData(),
                new PartDefinitionData(), new PartInstanceData());
        check(globalSolids2.all().containsKey(cross.id()), "cross-ref legacy data preserved");
        check(!crossSummary.crossRefs().isEmpty(), "cross-ref migration reports warning");
    }

    private static Animation sampleAnimation(final UUID partId, final String ccName,
                                             final String channelName, final int nameNo) {
        return new Animation(UUID.randomUUID(), partId, nameNo, 0, List.of(),
                0, 0, 0, AnimationMath.IDENTITY_FRAME,
                0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0,
                1, 1, 1, 0.5, 0.5, 0.5, 0.5, 0, 1,
                AnimationMode.PULSE, AnimationInput.MANUAL, false,
                "", "", channelName, List.of(), List.of(), true, 0.0, ccName);
    }

    private static void testInstanceKeysAndCommunicationNames() {
        final UUID body = UUID.randomUUID();
        final UUID part = UUID.randomUUID();
        final PartInstance instance1 = PartInstance.root(UUID.randomUUID(), part, body,
                1, "A", InstanceTransform.IDENTITY, 0);
        final PartInstance instance2 = PartInstance.root(UUID.randomUUID(), part, body,
                2, "B", InstanceTransform.IDENTITY, 1);
        final Animation animation = sampleAnimation(part, "door", "ctrl", 1);

        check("door#1".equals(AnimationNames.ccName(animation, instance1)),
                "cc effective name instance 1");
        check("door#2".equals(AnimationNames.ccName(animation, instance2)),
                "cc effective name instance 2");
        check("ctrl#1".equals(AnimationNames.channelName(animation, instance1)),
                "channel effective name instance 1");
        check("ctrl#2".equals(AnimationNames.channelName(animation, instance2)),
                "channel effective name instance 2");
        final Animation blank = sampleAnimation(part, "", "", 3);
        check("anim_3#1".equals(AnimationNames.ccName(blank, instance1)),
                "blank cc name uses anim_<nameNo> base");
        check("#1".equals(AnimationNames.channelName(blank, instance1)),
                "blank channel name gets #instanceNo suffix");

        final UUID feature = UUID.randomUUID();
        final CollisionKey k1 = new CollisionKey(body, instance1.id(), feature);
        final CollisionKey k2 = new CollisionKey(body, instance2.id(), feature);
        check(!k1.equals(k2), "same feature across instances has distinct collision key");
        check(k1.hashCode() != k2.hashCode() || !k1.equals(k2),
                "collision key hash/equality distinguishes instances");
        final java.util.HashSet<CollisionKey> keys = new java.util.HashSet<>();
        keys.add(k1);
        keys.add(k2);
        check(keys.size() == 2, "hash set keeps both instance collision keys");
        final com.ovo.sablestopnow.anim.AnimationKey a1 =
                new com.ovo.sablestopnow.anim.AnimationKey(instance1.id(), animation.id());
        final com.ovo.sablestopnow.anim.AnimationKey a2 =
                new com.ovo.sablestopnow.anim.AnimationKey(instance2.id(), animation.id());
        check(!a1.equals(a2), "animation runtime key distinguishes instances");
    }

    private static void testEditContext() {
        final UUID def = UUID.randomUUID();
        final UUID inst = UUID.randomUUID();
        final UUID body = UUID.randomUUID();

        final EditContext normal = EditContext.normal();
        check(normal.kind() == EditContext.Kind.NORMAL_WORLD, "edit context normal kind");
        check(!normal.canSketch(), "normal world without instance cannot sketch");
        check(normal.sketchOwner() == null, "normal world without instance has no sketch owner");
        check(normal.renderBody() == null, "normal world without instance has no render body");

        final EditContext normalActive = EditContext.normalInstance(def, inst, body);
        check(normalActive.canSketch(), "normal world with active instance can sketch");
        check(def.equals(normalActive.sketchOwner()), "normal owner = active instance partId");
        check(body.equals(normalActive.renderBody()), "normal render body = active instance body");

        final EditContext inPlace = EditContext.worldInPlace(def, inst, body);
        check(inPlace.kind() == EditContext.Kind.WORLD_INPLACE, "world in-place kind");
        check(inPlace.canSketch(), "world in-place with instance can sketch");
        check(def.equals(inPlace.sketchOwner()), "world in-place owner = active definition");
        check(body.equals(inPlace.renderBody()), "world in-place render body = instance body");

        final EditContext space = EditContext.partSpace(def);
        check(space.kind() == EditContext.Kind.PART_SPACE, "part space kind");
        check(space.canSketch(), "part space can sketch without instance");
        check(def.equals(space.sketchOwner()), "part space owner = current definition");
        check(space.renderBody() == null, "part space has no real render body");
        check(!EditContext.partSpace(null).canSketch(), "part space without definition cannot sketch");

        boolean rejected = false;
        try {
            new EditContext(EditContext.Kind.WORLD_INPLACE, null, inst, body);
        } catch (final IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "world in-place rejects instance without definition");
    }

    private static void testDefinitionCopyRemap() {
        final UUID oldPart = UUID.randomUUID();
        final UUID newPart = UUID.randomUUID();
        final Sketch sk = sketch(oldPart, "CopySketch");
        final UUID oldSketch = sk.id();
        final UUID newSketch = UUID.randomUUID();
        final Solid solid = Solid.create(oldPart, oldSketch, 1, Extrude.Params.oneSided(2.0));
        final UUID oldSolid = solid.id();
        final UUID newSolid = UUID.randomUUID();
        final Animation anim = sampleAnimation(oldPart, "door", "ctrl", 1);
        final UUID oldAnimation = anim.id();
        final UUID newAnimation = UUID.randomUUID();
        final java.util.Map<UUID, UUID> map = new java.util.LinkedHashMap<>();
        map.put(oldPart, newPart);
        map.put(oldSketch, newSketch);
        map.put(oldSolid, newSolid);
        map.put(oldAnimation, newAnimation);

        final CompoundTag sketchTag = SketchData.writeSketch(sk);
        PartNbtCopy.remapUuids(sketchTag, map);
        final Sketch copiedSketch = SketchData.readSketch(sketchTag);
        check(copiedSketch != null, "copied sketch decodes");
        check(copiedSketch != null && copiedSketch.id().equals(newSketch),
                "copied sketch has fresh id");
        check(copiedSketch != null && copiedSketch.body().equals(newPart),
                "copied sketch owner remapped to new definition");

        final CompoundTag solidTag = SolidData.writeSolid(solid);
        PartNbtCopy.remapUuids(solidTag, map);
        final Solid copiedSolid = SolidData.readSolid(solidTag);
        check(copiedSolid != null, "copied solid decodes");
        check(copiedSolid != null && copiedSolid.id().equals(newSolid),
                "copied solid has fresh id");
        check(copiedSolid != null && copiedSolid.body().equals(newPart),
                "copied solid owner remapped");
        check(copiedSolid != null && copiedSolid.sketchId().equals(newSketch),
                "copied solid sketch reference remapped");

        final CompoundTag animTag = AnimationData.writeAnimation(anim);
        PartNbtCopy.remapUuids(animTag, map);
        final Animation copiedAnim = AnimationData.readAnimation(animTag);
        check(copiedAnim != null, "copied animation decodes");
        check(copiedAnim != null && copiedAnim.id().equals(newAnimation),
                "copied animation has fresh id");
        check(copiedAnim != null && copiedAnim.body().equals(newPart),
                "copied animation owner remapped");
        check(copiedAnim != null && copiedAnim.ccName().equals("door"),
                "copied animation keeps cc base name");
        check(copiedAnim != null && copiedAnim.channelName().equals("ctrl"),
                "copied animation keeps channel base name");

        // 未映射 UUID 的标签不能被动到（材质/数值/其他定义 id）
        final UUID untouched = UUID.randomUUID();
        final CompoundTag other = new CompoundTag();
        other.put("id", net.minecraft.nbt.NbtUtils.createUUID(untouched));
        PartNbtCopy.remapUuids(other, map);
        check(net.minecraft.nbt.NbtUtils.loadUUID(other.get("id")).equals(untouched),
                "unmapped uuid unchanged by copy remap");
    }

    private static void testPlacementMath() {
        final Quaterniond z = PartPlacementMath.baseOrientation(new Vector3d(0, 0, 1));
        final Vector3d mappedZ = z.transform(new Vector3d(0, 0, 1));
        near(mappedZ.z, 1.0, 1e-9, "base orientation keeps +Z on +Z normal");
        final Vector3d normal = new Vector3d(1, 2, 3).normalize();
        final Quaterniond base = PartPlacementMath.baseOrientation(normal);
        final Vector3d mapped = base.transform(new Vector3d(0, 0, 1));
        near(mapped.dot(normal), 1.0, 1e-9, "base orientation maps local +Z to hit normal");

        final Quaterniond spun = PartPlacementMath.composeOrientation(normal,
                PartPlacementMath.spin(new Quaterniond(), 1));
        final Vector3d spunZ = spun.transform(new Vector3d(0, 0, 1));
        near(spunZ.dot(normal), 1.0, 1e-9, "Q/E spin keeps local +Z aligned with hit normal");
        final Quaterniond tilted = PartPlacementMath.composeOrientation(normal,
                PartPlacementMath.tilt(new Quaterniond(), 0, 1));
        final Vector3d tiltedZ = tilted.transform(new Vector3d(0, 0, 1));
        near(tiltedZ.dot(normal), 0.0, 1e-9, "R tilt moves local +Z into the hit plane");

        final double[] cube = {-0.5, -0.5, -0.5, 0.5, 0.5, 0.5};
        final Vector3d fit = PartPlacementMath.fitTranslation(new Vector3d(0, 0, 0),
                new Vector3d(0, 1, 0), cube, null);
        near(fit.y, 0.5, 1e-9, "fit translation puts bottom face on hit plane (cube)");
        final double[] aabb = PartPlacementMath.transformedBounds(cube,
                PartPlacementMath.composeOrientation(new Vector3d(0, 1, 0), new Quaterniond()),
                fit);
        near(aabb[1], 0.0, 1e-9, "fitted cube min Y touches hit plane");
        final Vector3d empty = PartPlacementMath.fitTranslation(new Vector3d(1, 2, 3),
                new Vector3d(0, 1, 0), null, null);
        near(empty.x, 1.0, 1e-12, "empty definition origin x = hit x");
        near(empty.y, 2.0, 1e-12, "empty definition origin y = hit y");
        near(empty.z, 3.0, 1e-12, "empty definition origin z = hit z");

        final List<double[]> colliders = List.of(new double[] {-1, 0, -1, 1, 0.5, 1});
        final PartPlacementMath.FitResult moved = PartPlacementMath.solve(
                new Vector3d(0, 0, 0), new Vector3d(0, 1, 0), cube,
                new Quaterniond(), colliders, 0.25, 4.0);
        check(moved.valid(), "placement solve moves out of collision");
        near(moved.shift(), 0.5, 1e-9, "placement shift reaches non-overlapping offset");
        near(moved.transform().y(), 1.0, 1e-9, "shifted instance translation along normal");

        final List<double[]> wall = List.of(new double[] {-1, -10, -1, 1, 10, 1});
        final PartPlacementMath.FitResult blocked = PartPlacementMath.solve(
                new Vector3d(0, 0, 0), new Vector3d(0, 1, 0), cube,
                new Quaterniond(), wall, 0.25, 2.0);
        check(blocked.blocked(), "placement solve reports blocked past max shift");
        check(blocked.transform() == null, "blocked placement has no transform");

        final PartPlacementMath.FitResult emptyHit = PartPlacementMath.solve(
                new Vector3d(4, 5, 6), new Vector3d(0, 1, 0), null,
                new Quaterniond(), colliders, 0.25, 4.0);
        check(emptyHit.valid(), "empty definition solve is valid");
        near(emptyHit.transform().x(), 4.0, 1e-12, "empty definition placement x");
        near(emptyHit.transform().y(), 5.0, 1e-12, "empty definition placement y");
        near(emptyHit.transform().z(), 6.0, 1e-12, "empty definition placement z");
    }

    private static void testOperationMath() {
        final InstanceTransform identity = InstanceTransform.IDENTITY;
        final CompoundTag cloneParams = PartOperationMath.defaultParams(PartOperation.Kind.CLONE);
        final InstanceTransform cloned = PartOperationMath.cloneTransform(identity, cloneParams, null);
        near(cloned.x(), 2.0, 1e-9, "clone default tx = 2");
        final InstanceTransform mirroredSource = new InstanceTransform(1, 0, 0,
                0, 0, 0, 1, true);
        final InstanceTransform clonedMirror = PartOperationMath.cloneTransform(
                mirroredSource, cloneParams, null);
        check(clonedMirror.mirrored(), "clone preserves mirrored linear part");
        near(clonedMirror.x(), 3.0, 1e-9, "clone translation adds to source position");

        final CompoundTag rotParams = PartOperationMath.defaultParams(PartOperation.Kind.CLONE);
        rotParams.putDouble("tx", 0.0);
        rotParams.putDouble("rz", 90.0);
        final InstanceTransform rotated = PartOperationMath.cloneTransform(identity, rotParams,
                new Vector3d(1, 0, 0));
        near(rotated.x(), 1.0, 1e-9, "clone rotation around centroid x");
        near(rotated.y(), -1.0, 1e-9, "clone rotation around centroid y");
        check(!rotated.mirrored(), "clone rotation keeps handedness");

        final CompoundTag pat = PartOperationMath.defaultParams(PartOperation.Kind.PATTERN);
        pat.putInt("n1", 2);
        pat.putInt("n2", 2);
        check(PartOperationMath.slotCount(PartOperation.Kind.PATTERN, pat) == 3,
                "pattern 2x2 has 3 non-base slots");
        final Vector3d off1 = new Vector3d();
        check(PartOperationMath.patternOffset(pat, 1, off1), "pattern slot 1 valid");
        near(off1.z, 2.0, 1e-9, "pattern slot 1 uses second direction");
        check(PartOperationMath.patternOffset(pat, 2, off1), "pattern slot 2 valid");
        near(off1.x, 2.0, 1e-9, "pattern slot 2 uses first direction");
        check(PartOperationMath.patternOffset(pat, 3, off1), "pattern slot 3 valid");
        near(off1.x, 2.0, 1e-9, "pattern slot 3 x = d1*s1 + d2*s2");
        near(off1.z, 2.0, 1e-9, "pattern slot 3 z = d1*s1 + d2*s2");
        check(!PartOperationMath.patternOffset(pat, 0, off1), "pattern base slot 0 is not generated");
        check(PartOperationMath.patternTransform(identity, pat, 0) == null,
                "pattern slot 0 transform rejected");
        final InstanceTransform patResult = PartOperationMath.patternTransform(
                InstanceTransform.translation(5, 0, 0), pat, 2);
        near(patResult.x(), 7.0, 1e-9, "pattern transform adds offset to source translation");

        final CompoundTag mirrorParams = PartOperationMath.defaultParams(PartOperation.Kind.MIRROR);
        mirrorParams.putDouble("ox", 2.0);
        final InstanceTransform reflected = PartOperationMath.mirrorTransform(identity, mirrorParams);
        check(reflected.mirrored(), "mirror of root instance flips mirrored flag");
        near(reflected.x(), 4.0, 1e-9, "mirror across x=2 maps origin to x=4");
        final InstanceTransform backAgain = PartOperationMath.mirrorTransform(reflected, mirrorParams);
        check(backAgain != null && backAgain.approxEquals(identity, 1e-9),
                "mirroring twice restores original transform");

        final CompoundTag withBindings = cloneParams.copy();
        final UUID bi = UUID.randomUUID();
        final UUID bs = UUID.randomUUID();
        PartOperationMath.setBindings(withBindings,
                List.of(new PartOperationMath.Binding(bi, bs, 0)));
        final CompoundTag loadedBindings = withBindings.copy();
        final List<PartOperationMath.Binding> read = PartOperationMath.bindings(loadedBindings);
        check(read.size() == 1 && bi.equals(read.get(0).instanceId())
                && bs.equals(read.get(0).sourceId()) && read.get(0).slot() == 0,
                "operation bindings NBT roundtrip");
        final CompoundTag incoming = new CompoundTag();
        incoming.putDouble("tx", 9.0);
        final CompoundTag merged = PartOperationMath.mergeParams(withBindings, incoming);
        near(merged.getDouble("tx"), 9.0, 1e-12, "operation param merge updates tx");
        check(PartOperationMath.bindings(merged).size() == 1,
                "operation param merge preserves bindings");
    }

    private static void testOperationsData() {
        final PartInstanceData data = new PartInstanceData();
        final UUID body = UUID.randomUUID();
        final UUID part = UUID.randomUUID();
        final PartInstance src = data.createRoot(body, part, "Src",
                InstanceTransform.translation(1, 0, 0));
        final UUID cloneOpId = UUID.randomUUID();
        final CompoundTag cloneParams = PartOperationMath.defaultParams(PartOperation.Kind.CLONE);
        final PartOperation cloneOp = new PartOperation(cloneOpId, body,
                PartOperation.Kind.CLONE, List.of(src.id()), List.of(), cloneParams);
        data.putOperation(cloneOp);
        check(data.reconcileOperation(cloneOpId), "reconcile creates clone result");
        final PartOperation created = data.operations().get(cloneOpId);
        check(created != null && created.resultInstanceIds().size() == 1,
                "clone op has one result");
        final UUID cloneResultId = created.resultInstanceIds().get(0);
        PartInstance cloneResult = data.byId(cloneResultId);
        check(cloneResult != null && cloneOpId.equals(cloneResult.driver()),
                "clone result driver points to op");
        check(cloneResult != null && !cloneResult.draggable() && !cloneResult.mateEnabled(),
                "linked result defaults: not draggable, no mates");
        near(cloneResult.transform().x(), 3.0, 1e-9, "clone result transform derived from source");

        data.put(src.withTransform(InstanceTransform.translation(5, 0, 0)));
        data.recomputeDrivenTransforms();
        cloneResult = data.byId(cloneResultId);
        near(cloneResult.transform().x(), 7.0, 1e-9, "source move propagates to linked result");

        final PartInstance independent = data.makeIndependent(cloneResultId);
        check(independent != null && independent.driver() == null,
                "make independent clears driver");
        check(independent != null && independent.draggable() && independent.mateEnabled(),
                "make independent restores draggable/mate flags");
        near(data.byId(cloneResultId).transform().x(), 7.0, 1e-9,
                "make independent keeps current transform");
        check(!data.operations().containsKey(cloneOpId),
                "operation removed when its last binding is made independent");
        data.put(src.withTransform(InstanceTransform.translation(9, 0, 0)));
        data.recomputeDrivenTransforms();
        near(data.byId(cloneResultId).transform().x(), 7.0, 1e-9,
                "independent result no longer follows source");

        // 阵列：参数变化时增减结果，源移动只跟已绑定结果。
        final PartInstance src2 = data.createRoot(body, part, "PatternSrc",
                InstanceTransform.translation(0, 0, 0));
        final UUID patOpId = UUID.randomUUID();
        final CompoundTag patParams = PartOperationMath.defaultParams(PartOperation.Kind.PATTERN);
        patParams.putInt("n1", 2);
        patParams.putInt("n2", 1);
        data.putOperation(new PartOperation(patOpId, body, PartOperation.Kind.PATTERN,
                List.of(src2.id()), List.of(), patParams));
        check(data.reconcileOperation(patOpId), "reconcile pattern creates result");
        check(data.operations().get(patOpId).resultInstanceIds().size() == 1,
                "pattern 2x1 has one result");
        final UUID patResult1 = data.operations().get(patOpId).resultInstanceIds().get(0);
        final CompoundTag patParams2 = data.operations().get(patOpId).paramsCopy();
        patParams2.putInt("n1", 3);
        data.putOperation(new PartOperation(patOpId, body, PartOperation.Kind.PATTERN,
                List.of(src2.id()), data.operations().get(patOpId).resultInstanceIds(), patParams2));
        check(data.reconcileOperation(patOpId), "reconcile pattern grows results");
        check(data.operations().get(patOpId).resultInstanceIds().size() == 2,
                "pattern 3x1 has two results");
        final UUID patResult2 = data.operations().get(patOpId).resultInstanceIds().get(1);
        near(data.byId(patResult1).transform().x(), 2.0, 1e-9, "pattern result 1 at spacing 2");
        near(data.byId(patResult2).transform().x(), 4.0, 1e-9, "pattern result 2 at spacing 4");
        data.makeIndependent(patResult1);
        data.put(src2.withTransform(InstanceTransform.translation(1, 0, 0)));
        data.recomputeDrivenTransforms();
        near(data.byId(patResult1).transform().x(), 2.0, 1e-9,
                "detached pattern result stays put");
        near(data.byId(patResult2).transform().x(), 5.0, 1e-9,
                "remaining pattern result follows source");
        data.removeInstanceCascade(src2.id());
        check(!data.operations().containsKey(patOpId),
                "deleting operation source cascade-deletes operation");
        check(data.byId(patResult1) != null && data.byId(patResult1).driver() == null,
                "cascade keeps already-independent result");
        check(data.byId(patResult2) == null,
                "cascade deletes still-linked result");

        // 镜像：结果保留 mirrored；使独立后仍保留 mirrored。
        final UUID mirrorOpId = UUID.randomUUID();
        final CompoundTag mirrorParams = PartOperationMath.defaultParams(PartOperation.Kind.MIRROR);
        mirrorParams.putDouble("nx", 1.0);
        data.putOperation(new PartOperation(mirrorOpId, body, PartOperation.Kind.MIRROR,
                List.of(src.id()), List.of(), mirrorParams));
        check(data.reconcileOperation(mirrorOpId), "reconcile mirror creates result");
        final UUID mirrorResultId = data.operations().get(mirrorOpId).resultInstanceIds().get(0);
        check(data.byId(mirrorResultId).transform().mirrored(),
                "mirror result instance has mirrored transform");
        final PartInstance mirrorIndependent = data.makeIndependent(mirrorResultId);
        check(mirrorIndependent != null && mirrorIndependent.transform().mirrored(),
                "making mirrored result independent preserves mirrored flag");

        // 删除操作级联（源保留）。
        final UUID cloneOp2 = UUID.randomUUID();
        data.putOperation(new PartOperation(cloneOp2, body, PartOperation.Kind.CLONE,
                List.of(src.id()), List.of(),
                PartOperationMath.defaultParams(PartOperation.Kind.CLONE)));
        data.reconcileOperation(cloneOp2);
        final UUID clone2Result = data.operations().get(cloneOp2).resultInstanceIds().get(0);
        check(data.removeOperationCascade(cloneOp2), "remove operation cascade");
        check(data.byId(clone2Result) == null, "operation cascade removes result instance");
        check(data.byId(src.id()) != null, "operation cascade keeps source instance");

        // NBT 往返：操作/绑定/驱动实例/缓存变换全部保留。
        final UUID roundOp = UUID.randomUUID();
        data.putOperation(new PartOperation(roundOp, body, PartOperation.Kind.PATTERN,
                List.of(src.id()), List.of(),
                PartOperationMath.defaultParams(PartOperation.Kind.PATTERN)));
        data.reconcileOperation(roundOp);
        final UUID roundResult = data.operations().get(roundOp).resultInstanceIds().get(0);
        final CompoundTag saved = data.save(new CompoundTag(), null);
        final PartInstanceData loaded = PartInstanceData.load(saved, null);
        check(loaded.operations().containsKey(roundOp), "operation NBT roundtrip");
        check(loaded.byId(roundResult) != null
                        && roundOp.equals(loaded.byId(roundResult).driver()),
                "driven instance NBT roundtrip keeps driver");
        check(loaded.operations().get(roundOp).resultInstanceIds().contains(roundResult),
                "operation binding/result NBT roundtrip");
        near(loaded.byId(roundResult).transform().x(), 11.0, 1e-9,
                "driven transform roundtrip follows current source transform");
    }

    // ============ P5：新配合几何 / 求解器 / 数据 ============

    private static PartInstance mateInstance(final UUID id, final UUID body, final UUID part,
                                             final InstanceTransform transform,
                                             final boolean mateEnabled) {
        return new PartInstance(id, part, body, 1, "inst", transform,
                true, false, true, mateEnabled, null, 0);
    }

    private static MateEndpoint partEndpoint(final PartInstance inst, final MateGeom local) {
        return MateEndpoint.ofPart(new PartGeomRef(inst.id(), inst.partId(),
                UUID.nameUUIDFromBytes(("feat:" + inst.id()).getBytes()), local,
                local.fingerprint(), true));
    }

    private static MateEndpoint bodyEndpoint(final UUID body, final MateGeom geom) {
        return MateEndpoint.ofBody(new BodyGeomRef(body, 0, 0, 0, "up", -1,
                0, 0, 0, 1, 1, 1, geom));
    }

    private static List<Vector3d> circlePoints(final Vector3d center, final Vector3d normal,
                                               final double radius, final int n) {
        final Vector3d u = MateGeom.point(center).withDirection(normal).perpendicular();
        final Vector3d v = new Vector3d(normal).normalize().cross(u).normalize();
        final List<Vector3d> out = new java.util.ArrayList<>();
        for (int i = 0; i < n; i++) {
            final double a = Math.PI * 2.0 * i / n;
            out.add(new Vector3d(center).fma(Math.cos(a) * radius, u)
                    .fma(Math.sin(a) * radius, v));
        }
        return out;
    }

    private static void testMateGeometry() {
        final Vector3d center = new Vector3d(1.0, -2.0, 3.5);
        final Vector3d normal = new Vector3d(0.0, 0.0, 1.0);
        final List<Vector3d> circle = circlePoints(center, normal, 2.0, 24);
        final MateGeom fitted = MateGeometryMath.fitCircle(circle, normal);
        check(fitted != null && fitted.kind() == MateGeomKind.CIRCLE, "circle fit succeeds");
        if (fitted != null) {
            near(fitted.origin().distance(center), 0.0, 1e-6, "circle fit center");
            near(fitted.radius(), 2.0, 1e-6, "circle fit radius");
            near(Math.abs(fitted.direction().dot(normal)), 1.0, 1e-6, "circle fit normal");
        }
        final List<Vector3d> nonCyclic = List.of(new Vector3d(0, 0, 0), new Vector3d(2, 0, 0),
                new Vector3d(2, 1, 0), new Vector3d(0, 3, 0));
        check(MateGeometryMath.fitCircle(nonCyclic, normal) == null,
                "non-cyclic quadrilateral rejected as circle");
        final List<Vector3d> triangle = List.of(new Vector3d(0, 0, 0), new Vector3d(2, 0, 0),
                new Vector3d(0, 2, 0));
        check(MateGeometryMath.fitCircle(triangle, normal) == null,
                "triangle with <4 points rejected as circle");
        final List<Vector3d> ellipse = new java.util.ArrayList<>();
        for (int i = 0; i < 16; i++) {
            final double a = Math.PI * 2.0 * i / 16.0;
            ellipse.add(new Vector3d(Math.cos(a) * 2.0, Math.sin(a) * 1.0, 0.0));
        }
        check(MateGeometryMath.fitCircle(ellipse, normal) == null,
                "ellipse rejected as circle");

        // 已知圆柱：轴 z、半径 1.5、长度 3。
        final List<Vector3d> cylPts = new java.util.ArrayList<>();
        final List<Vector3d> cylNormals = new java.util.ArrayList<>();
        for (int z = 0; z <= 3; z++) {
            for (int i = 0; i < 16; i++) {
                final double a = Math.PI * 2.0 * i / 16.0;
                final double nx = Math.cos(a);
                final double ny = Math.sin(a);
                cylPts.add(new Vector3d(0.5 + nx * 1.5, -1.0 + ny * 1.5, z));
                cylNormals.add(new Vector3d(nx, ny, 0.0));
            }
        }
        final MateGeom cyl = MateGeometryMath.fitCylinder(cylPts, cylNormals);
        check(cyl != null && cyl.kind() == MateGeomKind.CYLINDER_AXIS, "cylinder fit succeeds");
        if (cyl != null) {
            near(cyl.radius(), 1.5, 1e-5, "cylinder fit radius");
            near(Math.abs(cyl.direction().z), 1.0, 1e-5, "cylinder fit axis z");
            near(cyl.origin().x, 0.5, 1e-5, "cylinder fit center x");
            near(cyl.origin().y, -1.0, 1e-5, "cylinder fit center y");
            near(cyl.length(), 3.0, 1e-5, "cylinder fit length");
        }
        final List<Vector3d> planePts = new java.util.ArrayList<>();
        final List<Vector3d> planeNormals = new java.util.ArrayList<>();
        for (int x = 0; x < 3; x++) {
            for (int y = 0; y < 3; y++) {
                planePts.add(new Vector3d(x, y, 0));
                planeNormals.add(new Vector3d(0, 0, 1));
            }
        }
        check(MateGeometryMath.fitCylinder(planePts, planeNormals) == null,
                "planar normals rejected as cylinder");
        final List<Vector3d> spherePts = new java.util.ArrayList<>();
        final List<Vector3d> sphereNormals = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            final double lat = Math.PI * (i + 0.5) / 12.0;
            for (int j = 0; j < 8; j++) {
                final double lon = Math.PI * 2.0 * j / 8.0;
                final Vector3d n = new Vector3d(Math.sin(lat) * Math.cos(lon),
                        Math.sin(lat) * Math.sin(lon), Math.cos(lat));
                spherePts.add(new Vector3d(n).mul(2.0));
                sphereNormals.add(n);
            }
        }
        check(MateGeometryMath.fitCylinder(spherePts, sphereNormals) == null,
                "sphere rejected as cylinder");

        // 镜像实例：点/方向/平面法线符号按行列式 -1 的反射变换。
        final InstanceTransform mirror = new InstanceTransform(1, 2, 3, 0, 0, 0, 1, true);
        near(mirror.matrix().determinant(), -1.0, 1e-9, "mirror transform det -1");
        final MateGeom point = MateGeom.point(new Vector3d(1, 0, 0)).apply(mirror);
        near(point.origin().x, 0.0, 1e-9, "mirrored point x");
        near(point.origin().y, 2.0, 1e-9, "mirrored point y");
        near(point.origin().z, 3.0, 1e-9, "mirrored point z");
        final MateGeom line = MateGeom.line(new Vector3d(1, 0, 0),
                new Vector3d(1, 0, 0), 1.0).apply(mirror);
        near(line.origin().x, 0.0, 1e-9, "mirrored line origin x");
        near(line.direction().x, -1.0, 1e-9, "mirrored line direction flips x");
        final MateGeom plane = MateGeom.plane(new Vector3d(1, 0, 0),
                new Vector3d(1, 0, 0), 0.5).apply(mirror);
        near(plane.direction().x, -1.0, 1e-9, "mirrored plane normal flips x");

        // 候选提取：圆形边界 → CIRCLE；方形边界 → 非圆。
        final UUID feature = UUID.randomUUID();
        final List<Vector3d> poly = circlePoints(new Vector3d(), normal, 1.0, 24);
        final List<double[]> segs = new java.util.ArrayList<>();
        final List<Vector3d[]> tris = new java.util.ArrayList<>();
        for (int i = 0; i < poly.size(); i++) {
            final Vector3d a = poly.get(i);
            final Vector3d b = poly.get((i + 1) % poly.size());
            segs.add(new double[] {a.x, a.y, a.z, b.x, b.y, b.z});
            tris.add(new Vector3d[] {new Vector3d(), a, b});
        }
        final Features.Face circleFace = new Features.Face(0, Features.Kind.PLANAR,
                new Vector3d(), normal, tris, segs, Math.PI);
        final List<MateGeometryMath.Candidate> circleCandidates =
                MateGeometryMath.candidates(feature, List.of(circleFace), List.of());
        final MateGeometryMath.Candidate circleCandidate = circleCandidates.stream()
                .filter(c -> c.geom().kind() == MateGeomKind.CIRCLE).findFirst().orElse(null);
        check(circleCandidate != null, "circle face exposes CIRCLE candidate");
        if (circleCandidate != null) {
            near(circleCandidate.geom().radius(), 1.0, 1e-5, "candidate circle radius");
        }
        final List<double[]> sqSegs = new java.util.ArrayList<>();
        final List<Vector3d[]> sqTris = new java.util.ArrayList<>();
        final Vector3d[] sq = {new Vector3d(0, 0, 0), new Vector3d(2, 0, 0),
                new Vector3d(2, 2, 0), new Vector3d(0, 2, 0)};
        for (int i = 0; i < 4; i++) {
            final Vector3d a = sq[i];
            final Vector3d b = sq[(i + 1) % 4];
            sqSegs.add(new double[] {a.x, a.y, a.z, b.x, b.y, b.z});
            sqTris.add(new Vector3d[] {new Vector3d(), a, b});
        }
        final Features.Face squareFace = new Features.Face(0, Features.Kind.PLANAR,
                new Vector3d(1, 1, 0), normal, sqTris, sqSegs, 4.0);
        final List<MateGeometryMath.Candidate> squareCandidates =
                MateGeometryMath.candidates(UUID.randomUUID(), List.of(squareFace), List.of());
        check(squareCandidates.stream().noneMatch(c -> c.geom().kind() == MateGeomKind.CIRCLE),
                "square face exposes no CIRCLE candidate");
        check(squareCandidates.stream().anyMatch(c -> c.geom().kind() == MateGeomKind.PLANE),
                "square face exposes PLANE candidate");
        check(squareCandidates.stream().anyMatch(c -> c.geom().kind() == MateGeomKind.LINE),
                "square face exposes LINE candidates");

        // 圆柱侧面：CURVED 面 → CYLINDER_AXIS。
        final List<Vector3d[]> cylTris = new java.util.ArrayList<>();
        for (int i = 0; i < 16; i++) {
            final double a0 = Math.PI * 2.0 * i / 16.0;
            final double a1 = Math.PI * 2.0 * (i + 1) / 16.0;
            final Vector3d p00 = new Vector3d(Math.cos(a0) * 1.5, Math.sin(a0) * 1.5, 0);
            final Vector3d p10 = new Vector3d(Math.cos(a1) * 1.5, Math.sin(a1) * 1.5, 0);
            final Vector3d p01 = new Vector3d(Math.cos(a0) * 1.5, Math.sin(a0) * 1.5, 2);
            final Vector3d p11 = new Vector3d(Math.cos(a1) * 1.5, Math.sin(a1) * 1.5, 2);
            cylTris.add(new Vector3d[] {p00, p10, p11});
            cylTris.add(new Vector3d[] {p00, p11, p01});
        }
        final Features.Face curved = new Features.Face(0, Features.Kind.CURVED,
                new Vector3d(), new Vector3d(1, 0, 0), cylTris, List.of(), 12.0);
        final List<MateGeometryMath.Candidate> cylinderCandidates =
                MateGeometryMath.candidates(UUID.randomUUID(), List.of(curved), List.of());
        final MateGeometryMath.Candidate cylinderCandidate = cylinderCandidates.stream()
                .filter(c -> c.geom().kind() == MateGeomKind.CYLINDER_AXIS).findFirst().orElse(null);
        check(cylinderCandidate != null, "curved cylinder face exposes CYLINDER_AXIS");
        if (cylinderCandidate != null) {
            near(cylinderCandidate.geom().radius(), 1.5, 1e-4, "cylinder candidate radius");
        }

        // R9 拾取回归：圆角产生的细圆柱面（半径 0.05、长度 0.24）以前用
        // |径向偏差| + |轴向偏移| 当分数，只有轴向中点 ±tol 的一小条能算“面上”，
        // 其余位置都被边界线/圆抢走。现在轴向位置不应再影响圆柱面优先级。
        final MateGeom filletCyl = MateGeom.cylinderAxis(new Vector3d(0, 0, 0),
                new Vector3d(0, 0, 1), 0.05, 0.24);
        near(MateGeometryMath.surfaceDistance(new Vector3d(0.05, 0, 0), filletCyl),
                0.0, 1e-9, "cylinder surface distance at mid");
        near(MateGeometryMath.surfaceDistance(new Vector3d(0, 0.05, 0.12), filletCyl),
                0.0, 1e-9, "cylinder surface distance at axial end");
        near(MateGeometryMath.surfaceDistance(new Vector3d(0.05, 0, 0.20), filletCyl),
                0.08, 1e-9, "cylinder surface distance beyond axial end");
        check(MateGeometryMath.pickPriority(MateGeomKind.CYLINDER_AXIS, 1.0, 0.06, false) == 0,
                "cylinder face keeps face priority at any axial score");
        check(MateGeometryMath.pickPriority(MateGeomKind.PLANE, 0.5, 0.06, false) == 0,
                "plane face keeps face priority");
        check(MateGeometryMath.pickPriority(MateGeomKind.LINE, 0.05, 0.06, false) == 1,
                "line priority in default mode when near");
        check(MateGeometryMath.pickPriority(MateGeomKind.LINE, 0.20, 0.06, false) == 4,
                "line priority in default mode when far");
        check(MateGeometryMath.pickPriority(MateGeomKind.POINT, 0.05, 0.06, false) == 2,
                "point priority in default mode when near");
        check(MateGeometryMath.pickPriority(MateGeomKind.LINE, 0.05, 0.06, true) == 0,
                "Alt line priority flips above face");
        check(MateGeometryMath.pickPriority(MateGeomKind.CIRCLE, 0.05, 0.06, true) == 0,
                "Alt circle priority flips above face");
        check(MateGeometryMath.pickPriority(MateGeomKind.POINT, 0.05, 0.06, true) == 1,
                "Alt point priority sits below line/circle");
        check(MateGeometryMath.pickPriority(MateGeomKind.PLANE, 0.0, 0.06, true) == 2,
                "Alt plane priority drops below point");
        check(MateGeometryMath.pickPriority(MateGeomKind.CYLINDER_AXIS, 0.0, 0.06, true) == 2,
                "Alt cylinder priority drops below point");

        // 射线到棱线/圆边的距离：掠射时“面交点→棱”会滑出很远，射线→棱仍然很近。
        final MateGeometryMath.RayNearest segNear = MateGeometryMath.rayToSegment(
                new Vector3d(0, 0, 5), new Vector3d(0, 0, -1),
                new Vector3d(1, -1, 0), new Vector3d(1, 1, 0));
        near(segNear.distance(), 1.0, 1e-9, "ray to segment distance");
        near(segNear.along(), 5.0, 1e-9, "ray to segment depth");
        final MateGeometryMath.RayNearest segClamp = MateGeometryMath.rayToSegment(
                new Vector3d(0, 0, 5), new Vector3d(0, 0, -1),
                new Vector3d(1, -1, 0), new Vector3d(1, -0.5, 0));
        near(segClamp.distance(), Math.hypot(1.0, 0.5), 1e-9,
                "ray to segment clamps to endpoint");
        final MateGeometryMath.RayNearest grazing = MateGeometryMath.rayToSegment(
                new Vector3d(1, 0, 0.1), new Vector3d(-1, 0, -0.02).normalize(),
                new Vector3d(0, -1, 0), new Vector3d(0, 1, 0));
        check(grazing.distance() < 0.1 && grazing.along() > 0.0,
                "ray to edge stays close at grazing angle: d=" + grazing.distance()
                        + " t=" + grazing.along());
        final MateGeometryMath.RayNearest circleNear = MateGeometryMath.rayToCircle(
                new Vector3d(1.2, 0, 5), new Vector3d(0, 0, -1),
                new Vector3d(), new Vector3d(0, 0, 1), 1.0);
        near(circleNear.distance(), 0.2, 1e-9, "ray to circle distance");
        near(circleNear.along(), 5.0, 1e-9, "ray to circle depth");
        final MateGeometryMath.RayNearest circleBig = MateGeometryMath.rayToCircle(
                new Vector3d(2.2, 0.1, 5), new Vector3d(0, 0, -1),
                new Vector3d(), new Vector3d(0, 0, 1), 2.0);
        near(circleBig.distance(), Math.hypot(2.2, 0.1) - 2.0, 1e-3,
                "ray to big circle refined between samples");
        near(MateGeometryMath.pickTolerance(4.0), 0.1, 1e-9, "pick tolerance grows with depth");
        near(MateGeometryMath.pickTolerance(0.5), 0.06, 1e-9, "pick tolerance minimum");
    }

    private static void testAssemblyMateSolver() {
        final UUID body = UUID.randomUUID();
        final UUID part = UUID.randomUUID();
        final UUID fA = UUID.randomUUID();
        final UUID fB = UUID.randomUUID();

        // 点-点重合：B 移到 A，A 不动，同定义的另一实例 C 不被误改。
        final PartInstance a = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(4, 5, 6), true);
        final PartInstance b = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(10, 20, 30), true);
        final PartInstance c = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(7, 8, 9), true);
        final MateEndpoint pa = MateEndpoint.ofPart(new PartGeomRef(a.id(), part, fA,
                MateGeom.point(new Vector3d()), "", true));
        final MateEndpoint pb = MateEndpoint.ofPart(new PartGeomRef(b.id(), part, fB,
                MateGeom.point(new Vector3d()), "", true));
        final AssemblyMate coincident = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, pa, pb, 0.0, false);
        AssemblyMateSolver.SolveResult res = AssemblyMateSolver.solveBody(body,
                List.of(a, b, c), List.of(coincident));
        check(res.converged(), "point-point coincident converges");
        near(res.transforms().get(b.id()).x(), 4.0, 1e-5, "point-point B x");
        near(res.transforms().get(b.id()).y(), 5.0, 1e-5, "point-point B y");
        near(res.transforms().get(b.id()).z(), 6.0, 1e-5, "point-point B z");
        near(res.transforms().get(a.id()).x(), 4.0, 1e-12, "coincident keeps anchor A");
        near(res.transforms().get(c.id()).x(), 7.0, 1e-12, "same-definition other instance C untouched");
        check(AssemblyMateSolver.status(coincident, List.of(a, b, c))
                == AssemblyMateSolver.Status.ACTIVE, "active mate status");

        // 点-面重合（body 锚点）。
        final PartInstance bp = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(3, 4, 5), true);
        final MateEndpoint pointB = MateEndpoint.ofPart(new PartGeomRef(bp.id(), part, fB,
                MateGeom.point(new Vector3d()), "", true));
        final MateEndpoint bodyPlaneZ = bodyEndpoint(body,
                MateGeom.plane(new Vector3d(0, 0, 0), new Vector3d(0, 0, 1), 1.0));
        final AssemblyMate pointPlane = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, pointB, bodyPlaneZ, 0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(bp), List.of(pointPlane));
        check(res.converged(), "point-plane coincident converges");
        near(res.transforms().get(bp.id()).z(), 0.0, 1e-5, "point-plane locks normal translation");
        near(res.transforms().get(bp.id()).x(), 3.0, 1e-6, "point-plane preserves in-plane x");
        near(res.transforms().get(bp.id()).y(), 4.0, 1e-6, "point-plane preserves in-plane y");

        // 线-线重合：方向对齐且位置共线。
        final PartInstance la = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance lb = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(5, 2, 3), true);
        final MateEndpoint lineA = MateEndpoint.ofPart(new PartGeomRef(la.id(), part, fA,
                MateGeom.line(new Vector3d(), new Vector3d(1, 0, 0), 2.0), "", true));
        final MateEndpoint lineB = MateEndpoint.ofPart(new PartGeomRef(lb.id(), part, fB,
                MateGeom.line(new Vector3d(), new Vector3d(0, 1, 0), 2.0), "", true));
        final AssemblyMate lineCoincident = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, lineA, lineB, 0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(la, lb), List.of(lineCoincident));
        check(res.converged(), "line-line coincident converges");
        final InstanceTransform lbT = res.transforms().get(lb.id());
        final Vector3d lbDir = lbT.applyDirection(new Vector3d(0, 1, 0));
        near(Math.abs(lbDir.x), 1.0, 1e-4, "line-line direction aligned x");
        near(lbT.y(), 0.0, 1e-4, "line-line collinear y");
        near(lbT.z(), 0.0, 1e-4, "line-line collinear z");
        near(lbT.x(), 5.0, 1e-4, "line-line slides freely along x");

        // 面-面重合（含反转法线）。
        final PartInstance fa = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance fb = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(0, 0, 2), true);
        final MateEndpoint planeA = MateEndpoint.ofPart(new PartGeomRef(fa.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true));
        final MateEndpoint planeB = MateEndpoint.ofPart(new PartGeomRef(fb.id(), part, fB,
                MateGeom.plane(new Vector3d(0, 0, 1), new Vector3d(0, 0, 1), 1.0), "", true));
        final AssemblyMate planeCoincident = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, planeA, planeB, 0.0, true);
        res = AssemblyMateSolver.solveBody(body, List.of(fa, fb), List.of(planeCoincident));
        check(res.converged(), "plane-plane coincident flip converges");
        final InstanceTransform fbT = res.transforms().get(fb.id());
        final Vector3d fbOrigin = fbT.apply(new Vector3d(0, 0, 1));
        near(fbOrigin.z, 0.0, 1e-4, "plane-plane origin lands on anchor plane");
        final Vector3d fbN = fbT.applyDirection(new Vector3d(0, 0, 1));
        check(fbN.z < -0.999, "plane-plane flip reverses normal");

        // 距离：点-点、点-面（含 flip 侧）。
        final PartInstance da = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance db = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(5, 0, 0), true);
        final AssemblyMate distPP = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.DISTANCE,
                MateEndpoint.ofPart(new PartGeomRef(da.id(), part, fA,
                        MateGeom.point(new Vector3d()), "", true)),
                MateEndpoint.ofPart(new PartGeomRef(db.id(), part, fB,
                        MateGeom.point(new Vector3d()), "", true)), 2.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(da, db), List.of(distPP));
        check(res.converged(), "point-point distance converges");
        near(res.transforms().get(db.id()).x(), 2.0, 1e-5, "point-point distance x=2");
        near(AssemblyMateSolver.residual(distPP,
                java.util.Map.of(da.id(), da, db.id(), db), res.transforms()), 0.0, 1e-5,
                "point-point distance residual ~0");

        final PartInstance dp = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(1, 1, 3), true);
        final MateEndpoint dpEnd = MateEndpoint.ofPart(new PartGeomRef(dp.id(), part, fB,
                MateGeom.point(new Vector3d()), "", true));
        final AssemblyMate distPF = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.DISTANCE, dpEnd, bodyPlaneZ, 1.5, false);
        res = AssemblyMateSolver.solveBody(body, List.of(dp), List.of(distPF));
        check(res.converged(), "point-plane distance converges");
        near(res.transforms().get(dp.id()).z(), 1.5, 1e-5, "point-plane distance z=1.5");
        final AssemblyMate distPFNeg = distPF.withFlip(true);
        res = AssemblyMateSolver.solveBody(body, List.of(dp), List.of(distPFNeg));
        check(res.converged(), "point-plane distance flip converges");
        near(res.transforms().get(dp.id()).z(), -1.5, 1e-5, "point-plane distance flip z=-1.5");
        // R6-9：距离允许负数（有符号偏移；不需要反转复选框）。
        final AssemblyMate distPFNegativeValue = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.DISTANCE, dpEnd, bodyPlaneZ, -1.5, false);
        res = AssemblyMateSolver.solveBody(body, List.of(dp), List.of(distPFNegativeValue));
        check(res.converged(), "point-plane negative distance converges");
        near(res.transforms().get(dp.id()).z(), -1.5, 1e-5,
                "point-plane negative distance z=-1.5");
        near(AssemblyMateSolver.residual(distPFNegativeValue,
                java.util.Map.of(dp.id(), dp), res.transforms()), 0.0, 1e-5,
                "point-plane negative distance residual ~0");

        // 角度：线-线 90°、线-面 45°。
        final PartInstance aa = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance ab = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(2, 0, 0), true);
        final AssemblyMate angleLL = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.ANGLE,
                MateEndpoint.ofPart(new PartGeomRef(aa.id(), part, fA,
                        MateGeom.line(new Vector3d(), new Vector3d(1, 0, 0), 2.0), "", true)),
                MateEndpoint.ofPart(new PartGeomRef(ab.id(), part, fB,
                        MateGeom.line(new Vector3d(), new Vector3d(1, 0, 0), 2.0), "", true)),
                90.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(aa, ab), List.of(angleLL));
        check(res.converged(), "line-line angle 90 converges");
        final Vector3d abDir = res.transforms().get(ab.id())
                .applyDirection(new Vector3d(1, 0, 0));
        near(Math.abs(abDir.x), 0.0, 1e-4, "line-line angle 90 perpendicular");
        near(AssemblyMateSolver.residual(angleLL,
                java.util.Map.of(aa.id(), aa, ab.id(), ab), res.transforms()), 0.0, 1e-5,
                "line-line angle residual ~0");

        final PartInstance al = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final MateEndpoint alEnd = MateEndpoint.ofPart(new PartGeomRef(al.id(), part, fB,
                MateGeom.line(new Vector3d(), new Vector3d(1, 0, 0), 2.0), "", true));
        final AssemblyMate angleLP = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.ANGLE, bodyPlaneZ, alEnd, 45.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(al), List.of(angleLP));
        check(res.converged(), "line-plane angle 45 converges");
        final Vector3d alDir = res.transforms().get(al.id())
                .applyDirection(new Vector3d(1, 0, 0));
        near(Math.abs(alDir.z), Math.sin(Math.toRadians(45.0)), 1e-4,
                "line-plane angle 45 = sin45 component");
        // R6-9：角度允许负数（向反方向旋转，残差按幅值收敛）。
        final AssemblyMate angleLLNeg = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.ANGLE,
                MateEndpoint.ofPart(new PartGeomRef(aa.id(), part, fA,
                        MateGeom.line(new Vector3d(), new Vector3d(1, 0, 0), 2.0), "", true)),
                MateEndpoint.ofPart(new PartGeomRef(ab.id(), part, fB,
                        MateGeom.line(new Vector3d(), new Vector3d(1, 0, 0), 2.0), "", true)),
                -45.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(aa, ab), List.of(angleLLNeg));
        check(res.converged(), "line-line negative angle converges");
        near(AssemblyMateSolver.residual(angleLLNeg,
                java.util.Map.of(aa.id(), aa, ab.id(), ab), res.transforms()), 0.0, 1e-5,
                "line-line negative angle residual ~0");
        final Vector3d abDirNeg = res.transforms().get(ab.id())
                .applyDirection(new Vector3d(1, 0, 0));
        near(Math.abs(abDirNeg.y), Math.sin(Math.toRadians(45.0)), 1e-4,
                "line-line negative angle = 45 degree magnitude");
        final AssemblyMate angleLPNeg = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.ANGLE, bodyPlaneZ, alEnd, -45.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(al), List.of(angleLPNeg));
        check(res.converged(), "line-plane negative angle converges");
        near(AssemblyMateSolver.residual(angleLPNeg,
                java.util.Map.of(al.id(), al), res.transforms()), 0.0, 1e-5,
                "line-plane negative angle residual ~0");

        // 同心：圆心移到轴上，沿轴平移自由；镜像实例保留 mirrored。
        final PartInstance ca = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance cb = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(2, 3, 4), true);
        final AssemblyMate concentric = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.CONCENTRIC,
                MateEndpoint.ofPart(new PartGeomRef(ca.id(), part, fA,
                        MateGeom.circle(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true)),
                MateEndpoint.ofPart(new PartGeomRef(cb.id(), part, fB,
                        MateGeom.circle(new Vector3d(), new Vector3d(1, 0, 0), 1.0), "", true)),
                0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(ca, cb), List.of(concentric));
        check(res.converged(), "circle concentric converges");
        final InstanceTransform cbT = res.transforms().get(cb.id());
        near(cbT.x(), 0.0, 1e-4, "concentric x=0");
        near(cbT.y(), 0.0, 1e-4, "concentric y=0");
        near(cbT.z(), 4.0, 1e-4, "concentric axial translation free");
        final Vector3d cbDir = cbT.applyDirection(new Vector3d(1, 0, 0));
        near(cbDir.z, 1.0, 1e-4, "concentric normals aligned");

        final PartInstance cm = new PartInstance(UUID.randomUUID(), part, body, 2, "mirror",
                new InstanceTransform(2, 3, 4, 0, 0, 0, 1, true),
                true, false, true, true, null, 1);
        final AssemblyMate concentricMirror = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.CONCENTRIC,
                MateEndpoint.ofPart(new PartGeomRef(ca.id(), part, fA,
                        MateGeom.circle(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true)),
                MateEndpoint.ofPart(new PartGeomRef(cm.id(), part, fB,
                        MateGeom.circle(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true)),
                0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(ca, cm), List.of(concentricMirror));
        check(res.converged(), "mirrored instance concentric converges");
        check(res.transforms().get(cm.id()).mirrored(), "mirrored instance keeps mirrored factor");

        // 实例作 A、结构面作 B：结构面仍是锚点，实例被移动。
        final PartInstance orderTest = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(1, 2, 3), true);
        final AssemblyMate reversed = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT,
                MateEndpoint.ofPart(new PartGeomRef(orderTest.id(), part, fB,
                        MateGeom.point(new Vector3d()), "", true)),
                bodyPlaneZ, 0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(orderTest), List.of(reversed));
        check(res.converged(), "part-first body anchor resolves");
        near(res.transforms().get(orderTest.id()).z(), 0.0, 1e-5,
                "body endpoint is always fixed anchor");
        near(res.transforms().get(orderTest.id()).x(), 1.0, 1e-5,
                "body-anchored keeps in-plane x");

        // 禁用 / 参与配合关闭 ⇒ SUPPRESSED 或 DISABLED，不移动。
        final PartInstance suppressedInst = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(2, 0, 0), false);
        final AssemblyMate suppressed = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT,
                bodyEndpoint(body, MateGeom.plane(new Vector3d(), new Vector3d(0, 0, 1), 1.0)),
                MateEndpoint.ofPart(new PartGeomRef(suppressedInst.id(), part, fB,
                        MateGeom.point(new Vector3d()), "", true)), 0.0, false);
        check(AssemblyMateSolver.status(suppressed, List.of(suppressedInst))
                == AssemblyMateSolver.Status.SUPPRESSED, "mateEnabled=false suppresses mate");
        res = AssemblyMateSolver.solveBody(body, List.of(suppressedInst), List.of(suppressed));
        check(res.converged() && res.transforms().get(suppressedInst.id()).x() == 2.0,
                "suppressed mate leaves instance unchanged");
        check(AssemblyMateSolver.status(suppressed.withEnabled(false), List.of(suppressedInst))
                == AssemblyMateSolver.Status.DISABLED, "disabled mate status");

        // 过约束 / 冲突：不产生 NaN、不修改位姿、列出冲突项。
        final PartInstance ka = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance kb = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(5, 5, 5), true);
        final MateEndpoint kA = MateEndpoint.ofPart(new PartGeomRef(ka.id(), part, fA,
                MateGeom.point(new Vector3d()), "", true));
        final MateEndpoint kB = MateEndpoint.ofPart(new PartGeomRef(kb.id(), part, fB,
                MateGeom.point(new Vector3d()), "", true));
        final AssemblyMate conflict1 = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, kA, kB, 0.0, false);
        final AssemblyMate conflict2 = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.DISTANCE, kA, kB, 3.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(ka, kb),
                List.of(conflict1, conflict2));
        check(!res.converged(), "over-constrained mates report non-convergence");
        check(!res.conflicts().isEmpty(), "over-constrained mates report conflict entries");
        check(Double.isFinite(res.transforms().get(kb.id()).x())
                && Double.isFinite(res.transforms().get(kb.id()).y())
                && Double.isFinite(res.transforms().get(kb.id()).z()),
                "conflict result has no NaN");
        near(res.transforms().get(kb.id()).x(), 5.0, 1e-9,
                "conflict leaves original transform unchanged (no fling)");

        // 拖动投影：点贴在法线 z 上的平面，法线平移被投影掉，面内自由移动保留。
        final PartInstance dragged = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(1, 2, 0), true);
        final AssemblyMate dragMate = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT,
                bodyEndpoint(body, MateGeom.plane(new Vector3d(), new Vector3d(0, 0, 1), 1.0)),
                MateEndpoint.ofPart(new PartGeomRef(dragged.id(), part, fB,
                        MateGeom.point(new Vector3d()), "", true)), 0.0, false);
        res = AssemblyMateSolver.projectDrag(body, List.of(dragged), List.of(dragMate),
                dragged.id(), InstanceTransform.translation(3, 4, 5));
        check(res.converged(), "drag projection converges");
        near(res.transforms().get(dragged.id()).x(), 3.0, 1e-5, "drag keeps free x");
        near(res.transforms().get(dragged.id()).y(), 4.0, 1e-5, "drag keeps free y");
        near(res.transforms().get(dragged.id()).z(), 0.0, 1e-5, "drag constrained z projected out");

        // 未参与任何配合的自由实例拖动保持候选位姿。
        final PartInstance free = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        res = AssemblyMateSolver.projectDrag(body, List.of(free), List.of(),
                free.id(), InstanceTransform.translation(9, 8, 7));
        check(res.converged(), "free drag converges");
        near(res.transforms().get(free.id()).x(), 9.0, 1e-9, "free drag preserves proposed x");

        // 相切：圆-圆（外切/内切）、圆-线、圆柱-面、圆柱-圆柱。
        final PartInstance tanCA = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance tanCB = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(5, 0, 0), true);
        final AssemblyMate tangentCC = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.TANGENT,
                MateEndpoint.ofPart(new PartGeomRef(tanCA.id(), part, fA,
                        MateGeom.circle(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true)),
                MateEndpoint.ofPart(new PartGeomRef(tanCB.id(), part, fB,
                        MateGeom.circle(new Vector3d(), new Vector3d(1, 0, 0), 2.0), "", true)),
                0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(tanCA, tanCB), List.of(tangentCC));
        check(res.converged(), "circle-circle tangent converges");
        near(res.transforms().get(tanCB.id()).x(), 3.0, 1e-4, "circle-circle external tangent x=3");
        near(res.transforms().get(tanCB.id()).y(), 0.0, 1e-4, "circle-circle tangent y=0");
        res = AssemblyMateSolver.solveBody(body, List.of(tanCA, tanCB),
                List.of(tangentCC.withFlip(true)));
        check(res.converged(), "circle-circle internal tangent converges");
        near(res.transforms().get(tanCB.id()).x(), 1.0, 1e-4, "circle-circle internal tangent x=1");

        final PartInstance tanLA = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance tanLB = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final AssemblyMate tangentCL = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.TANGENT,
                MateEndpoint.ofPart(new PartGeomRef(tanLA.id(), part, fA,
                        MateGeom.circle(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true)),
                MateEndpoint.ofPart(new PartGeomRef(tanLB.id(), part, fB,
                        MateGeom.line(new Vector3d(), new Vector3d(1, 0, 0), 2.0), "", true)),
                0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(tanLA, tanLB), List.of(tangentCL));
        check(res.converged(), "circle-line tangent converges");
        near(Math.abs(res.transforms().get(tanLB.id()).y()), 1.0, 1e-4,
                "circle-line tangent distance = radius");

        final PartInstance tanPA = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(0, 0, 2), true);
        final AssemblyMate tangentCP = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.TANGENT, bodyPlaneZ,
                MateEndpoint.ofPart(new PartGeomRef(tanPA.id(), part, fB,
                        MateGeom.cylinderAxis(new Vector3d(), new Vector3d(0, 0, 1), 0.5, 2.0),
                        "", true)), 0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(tanPA), List.of(tangentCP));
        check(res.converged(), "cylinder-plane tangent converges");
        near(res.transforms().get(tanPA.id()).z(), 0.5, 1e-4,
                "cylinder-plane tangent axis distance = radius");
        final Vector3d tanAxis = res.transforms().get(tanPA.id())
                .applyDirection(new Vector3d(0, 0, 1));
        near(tanAxis.z, 0.0, 1e-4, "cylinder-plane tangent axis parallel to plane");

        final PartInstance tanZA = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance tanZB = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(3, 4, 5), true);
        final AssemblyMate tangentZZ = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.TANGENT,
                MateEndpoint.ofPart(new PartGeomRef(tanZA.id(), part, fA,
                        MateGeom.cylinderAxis(new Vector3d(), new Vector3d(0, 0, 1), 1.0, 2.0),
                        "", true)),
                MateEndpoint.ofPart(new PartGeomRef(tanZB.id(), part, fB,
                        MateGeom.cylinderAxis(new Vector3d(), new Vector3d(0, 0, 1), 2.0, 2.0),
                        "", true)), 0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(tanZA, tanZB), List.of(tangentZZ));
        check(res.converged(), "cylinder-cylinder tangent converges");
        near(res.transforms().get(tanZB.id()).x(), 1.8, 1e-4, "cylinder-cylinder tangent x=1.8");
        near(res.transforms().get(tanZB.id()).y(), 2.4, 1e-4, "cylinder-cylinder tangent y=2.4");
        near(res.transforms().get(tanZB.id()).z(), 5.0, 1e-4,
                "cylinder-cylinder keeps axial position");
        check(AssemblyMateSolver.compatible(AssemblyMateKind.TANGENT,
                MateGeomKind.CIRCLE, MateGeomKind.LINE), "tangent circle-line compatible");
        check(!AssemblyMateSolver.compatible(AssemblyMateKind.TANGENT,
                MateGeomKind.LINE, MateGeomKind.PLANE), "tangent without circle rejected");

        // 已有配合的零件：新配合若把已固定件作为活动端，应自动改移自由的一侧。
        final PartInstance fixedOne = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(1, 2, 3), true);
        final PartInstance freeOne = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(10, 4, 5), true);
        final MateEndpoint fixedPoint = MateEndpoint.ofPart(new PartGeomRef(fixedOne.id(), part, fA,
                MateGeom.point(new Vector3d()), "", true));
        final MateEndpoint freePoint = MateEndpoint.ofPart(new PartGeomRef(freeOne.id(), part, fB,
                MateGeom.point(new Vector3d()), "", true));
        final AssemblyMate groundFixed = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneZ, fixedPoint, 0.0, false);
        final AssemblyMate freeFirst = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, freePoint, fixedPoint, 0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(fixedOne, freeOne),
                List.of(groundFixed, freeFirst));
        check(res.converged(), "new mate moves free part instead of grounded movable endpoint");
        near(res.transforms().get(freeOne.id()).x(), 1.0, 1e-4, "free part follows fixed x");
        near(res.transforms().get(freeOne.id()).y(), 2.0, 1e-4, "free part follows fixed y");
        near(res.transforms().get(freeOne.id()).z(), 0.0, 1e-4, "free part follows fixed z");
        near(res.transforms().get(fixedOne.id()).z(), 0.0, 1e-4,
                "grounded part stays on its body mate");

        // 面-面距离：把已固定面作为原 movable 时，移动另一面仍保持原距离语义。
        final PartInstance distFixed = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance distFree = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(5, 0, 2), true);
        final MateEndpoint distFixedPlane = MateEndpoint.ofPart(new PartGeomRef(
                distFixed.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true));
        final MateEndpoint distFreePlane = MateEndpoint.ofPart(new PartGeomRef(
                distFree.id(), part, fB,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true));
        final AssemblyMate groundPlane = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneZ, distFixedPlane, 0.0, false);
        final AssemblyMate planeDistSwapped = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.DISTANCE, distFreePlane, distFixedPlane, 1.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(distFixed, distFree),
                List.of(groundPlane, planeDistSwapped));
        check(res.converged(), "plane-plane distance moving free anchor converges");
        near(res.transforms().get(distFree.id()).z(), -1.0, 1e-4,
                "plane-plane distance moved free part to the constrained side");
        final AssemblyMate planeDistNegative = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.DISTANCE, distFreePlane, distFixedPlane, -1.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(distFixed, distFree),
                List.of(groundPlane, planeDistNegative));
        check(res.converged(), "plane-plane negative distance converges");
        near(res.transforms().get(distFree.id()).z(), 1.0, 1e-4,
                "plane-plane negative distance flips side to z=+1");

        // 已有相切配合且只部分约束的零件：与已完全锁死的零件新增配合时，
        // 应移动约束更少（相切）的那一侧，而不是硬拉锁死的零件。
        final MateEndpoint bodyPlaneX = bodyEndpoint(body,
                MateGeom.plane(new Vector3d(), new Vector3d(1, 0, 0), 1.0));
        final MateEndpoint bodyPlaneY = bodyEndpoint(body,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 1, 0), 1.0));
        final PartInstance locked = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final PartInstance tangentPart = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(4, 5, 6), true);
        final MateEndpoint lockedX = MateEndpoint.ofPart(new PartGeomRef(locked.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(1, 0, 0), 1.0), "", true));
        final MateEndpoint lockedY = MateEndpoint.ofPart(new PartGeomRef(locked.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 1, 0), 1.0), "", true));
        final MateEndpoint lockedZ = MateEndpoint.ofPart(new PartGeomRef(locked.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true));
        final MateEndpoint tangentCylinder = MateEndpoint.ofPart(new PartGeomRef(
                tangentPart.id(), part, fB,
                MateGeom.cylinderAxis(new Vector3d(), new Vector3d(0, 0, 1), 0.5, 1.0),
                "", true));
        final MateEndpoint tangentPlane = MateEndpoint.ofPart(new PartGeomRef(
                tangentPart.id(), part, fB,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true));
        final AssemblyMate lockX = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneX, lockedX, 0.0, false);
        final AssemblyMate lockY = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneY, lockedY, 0.0, false);
        final AssemblyMate lockZ = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneZ, lockedZ, 0.0, false);
        final AssemblyMate tangentToBody = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.TANGENT, bodyPlaneZ, tangentCylinder, 0.0, false);
        final AssemblyMate extraMate = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, tangentPlane, lockedX, 0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(locked, tangentPart),
                List.of(lockX, lockY, lockZ, tangentToBody, extraMate));
        check(res.converged(), "new mate on tangent-constrained part moves the less-constrained side");
        near(res.transforms().get(tangentPart.id()).x(), 0.0, 1e-4,
                "tangent part aligns to new coincident mate");
        near(res.transforms().get(tangentPart.id()).z(), 0.5, 1e-4,
                "tangent part keeps cylinder tangent to body plane");
        near(res.transforms().get(locked.id()).x(), 0.0, 1e-6,
                "fully locked part stays fixed");

        // R7-3：只剩最后一个自由度（直线拖动）且旋转被两个机身面锁住时，新配合与已固定
        // 元素相连、且两平面法线反向（相向面）：默认 flip 不可解，反向 flip 应能沿剩余
        // 自由度收敛（服务端/预览会自动尝试反向对齐并保存实际 flip）。
        final MateEndpoint bodyPlaneX2 = bodyEndpoint(body,
                MateGeom.plane(new Vector3d(), new Vector3d(1, 0, 0), 1.0));
        final MateEndpoint bodyPlaneY2 = bodyEndpoint(body,
                MateGeom.plane(new Vector3d(0, 5, 0), new Vector3d(0, 1, 0), 1.0));
        final PartInstance oneDof = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final MateEndpoint oneDofX = MateEndpoint.ofPart(new PartGeomRef(oneDof.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(1, 0, 0), 1.0), "", true));
        final MateEndpoint oneDofZ = MateEndpoint.ofPart(new PartGeomRef(oneDof.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true));
        final MateEndpoint oneDofDown = MateEndpoint.ofPart(new PartGeomRef(oneDof.id(), part, fB,
                MateGeom.plane(new Vector3d(), new Vector3d(0, -1, 0), 1.0), "", true));
        final AssemblyMate lockRotX = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneX2, oneDofX, 0.0, false);
        final AssemblyMate lockRotZ = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneZ, oneDofZ, 0.0, false);
        final AssemblyMate antiParallelBody = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.DISTANCE, oneDofDown, bodyPlaneY2, 2.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(oneDof),
                List.of(lockRotX, lockRotZ, antiParallelBody.withFlip(true)));
        check(res.converged(), "1-DOF locked-rotation anti-parallel body distance converges");
        near(res.transforms().get(oneDof.id()).y(), 3.0, 1e-4,
                "1-DOF part slides along its free line to satisfy anti-parallel distance");
        near(AssemblyMateSolver.residual(antiParallelBody.withFlip(true),
                java.util.Map.of(oneDof.id(), oneDof), res.transforms()), 0.0, 1e-5,
                "anti-parallel distance residual ~0 with flipped alignment");

        // 同样的“另一个元素已固定”是另一个零件实例（3 个机身面完全锁死）。
        final PartInstance fixedPart = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.translation(0, 10, 0), true);
        final MateEndpoint fixedX = MateEndpoint.ofPart(new PartGeomRef(fixedPart.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(1, 0, 0), 1.0), "", true));
        final MateEndpoint fixedZ = MateEndpoint.ofPart(new PartGeomRef(fixedPart.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true));
        final MateEndpoint fixedUp = MateEndpoint.ofPart(new PartGeomRef(fixedPart.id(), part, fB,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 1, 0), 1.0), "", true));
        final MateEndpoint bodyPlaneY10 = bodyEndpoint(body,
                MateGeom.plane(new Vector3d(0, 10, 0), new Vector3d(0, 1, 0), 1.0));
        final AssemblyMate lockFixedX = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneX2, fixedX, 0.0, false);
        final AssemblyMate lockFixedZ = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneZ, fixedZ, 0.0, false);
        final AssemblyMate lockFixedY = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneY10, fixedUp, 0.0, false);
        final PartInstance oneDof2 = mateInstance(UUID.randomUUID(), body, part,
                InstanceTransform.IDENTITY, true);
        final MateEndpoint oneDof2X = MateEndpoint.ofPart(new PartGeomRef(oneDof2.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(1, 0, 0), 1.0), "", true));
        final MateEndpoint oneDof2Z = MateEndpoint.ofPart(new PartGeomRef(oneDof2.id(), part, fA,
                MateGeom.plane(new Vector3d(), new Vector3d(0, 0, 1), 1.0), "", true));
        final MateEndpoint oneDof2Down = MateEndpoint.ofPart(new PartGeomRef(oneDof2.id(), part, fB,
                MateGeom.plane(new Vector3d(), new Vector3d(0, -1, 0), 1.0), "", true));
        final AssemblyMate lock2X = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneX2, oneDof2X, 0.0, false);
        final AssemblyMate lock2Z = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, bodyPlaneZ, oneDof2Z, 0.0, false);
        final AssemblyMate antiParallelPart = AssemblyMate.create(UUID.randomUUID(), body,
                AssemblyMateKind.COINCIDENT, oneDof2Down, fixedUp, 0.0, false);
        res = AssemblyMateSolver.solveBody(body, List.of(fixedPart, oneDof2),
                List.of(lockFixedX, lockFixedZ, lockFixedY, lock2X, lock2Z,
                        antiParallelPart.withFlip(true)));
        check(res.converged(), "1-DOF part anti-parallel coincident to fixed part converges");
        near(res.transforms().get(oneDof2.id()).y(), 10.0, 1e-4,
                "1-DOF part slides to fixed part plane along its free line");
        near(res.transforms().get(fixedPart.id()).y(), 10.0, 1e-6,
                "fully fixed mate target part stays fixed");

        // 定义编辑后的引用严格重匹配：同 featureId+几何才有效。
        final List<Vector3d> ring = circlePoints(new Vector3d(), new Vector3d(0, 0, 1), 1.0, 24);
        final List<double[]> ringSegs = new java.util.ArrayList<>();
        final List<Vector3d[]> ringTris = new java.util.ArrayList<>();
        for (int i = 0; i < ring.size(); i++) {
            final Vector3d p = ring.get(i);
            final Vector3d q = ring.get((i + 1) % ring.size());
            ringSegs.add(new double[] {p.x, p.y, p.z, q.x, q.y, q.z});
            ringTris.add(new Vector3d[] {new Vector3d(), p, q});
        }
        final Features.Face ringFace = new Features.Face(0, Features.Kind.PLANAR,
                new Vector3d(), new Vector3d(0, 0, 1), ringTris, ringSegs, Math.PI);
        final UUID rematchFeature = UUID.randomUUID();
        final List<MateGeometryMath.Candidate> cands = MateGeometryMath.candidates(
                rematchFeature, List.of(ringFace), List.of());
        final MateGeometryMath.Candidate circleCand = cands.stream()
                .filter(cand -> cand.geom().kind() == MateGeomKind.CIRCLE).findFirst().orElse(null);
        check(circleCand != null, "rematch candidate circle found");
        if (circleCand != null) {
            check(MateGeometryMath.match(rematchFeature, circleCand.geom(), cands) != null,
                    "same featureId + geometry rematches");
            check(MateGeometryMath.match(rematchFeature,
                            circleCand.geom().withRadius(circleCand.geom().radius() + 0.25), cands)
                            == null,
                    "changed geometry fails rematch");
            check(MateGeometryMath.match(UUID.randomUUID(), circleCand.geom(), cands) == null,
                    "different featureId fails rematch");
        }
    }

    private static void testAssemblyMateData() {
        final UUID body = UUID.randomUUID();
        final UUID instance = UUID.randomUUID();
        final UUID part = UUID.randomUUID();
        final UUID feature = UUID.randomUUID();
        final PartGeomRef partRef = new PartGeomRef(instance, part, feature,
                MateGeom.line(new Vector3d(1, 2, 3), new Vector3d(0, 1, 0), 2.0),
                "fp-line", true);
        final BodyGeomRef bodyRef = new BodyGeomRef(body, 4, 5, 6, "north", 2,
                0, 0, 0, 1, 1, 1,
                MateGeom.plane(new Vector3d(4, 5, 6), new Vector3d(0, 0, -1), 0.5));
        final AssemblyMate mate = new AssemblyMate(UUID.randomUUID(), body, 7,
                AssemblyMateKind.DISTANCE, MateEndpoint.ofPart(partRef),
                MateEndpoint.ofBody(bodyRef), 1.25, true, true, true, "D1");
        final CompoundTag mateTag = mate.save();
        final AssemblyMate loadedMate = AssemblyMate.load(mateTag);
        check(loadedMate != null, "AssemblyMate NBT roundtrip");
        if (loadedMate != null) {
            check(loadedMate.kind() == AssemblyMateKind.DISTANCE, "mate kind roundtrip");
            check(loadedMate.number() == 7, "mate number roundtrip");
            near(loadedMate.value(), 1.25, 1e-12, "mate value roundtrip");
            check(loadedMate.flip() && loadedMate.enabled() && loadedMate.valid(),
                    "mate flags roundtrip");
            check(loadedMate.a().part() != null
                    && loadedMate.a().part().instanceId().equals(instance)
                    && loadedMate.a().part().partId().equals(part)
                    && loadedMate.a().part().featureId().equals(feature),
                    "mate endpoint IDs roundtrip");
            near(loadedMate.a().part().geom().origin().x, 1.0, 1e-12, "mate geom roundtrip");
            check(loadedMate.b().body() != null && loadedMate.b().body().blockX() == 4
                    && "north".equals(loadedMate.b().body().face()),
                    "body face descriptor roundtrip");
            check("fp-line".equals(loadedMate.a().part().fingerprint()),
                    "mate fingerprint roundtrip");
        }
        final AssemblyMateData data = new AssemblyMateData();
        data.put(mate);
        final UUID secondInstance = UUID.randomUUID();
        data.put(AssemblyMate.create(UUID.randomUUID(), body, AssemblyMateKind.COINCIDENT,
                bodyEndpoint(body, MateGeom.point(new Vector3d())),
                MateEndpoint.ofPart(new PartGeomRef(secondInstance, part, feature,
                        MateGeom.point(new Vector3d()), "", true)), 0.0, false));
        final AssemblyMateData loaded = AssemblyMateData.load(data.save(new CompoundTag(), null), null);
        check(loaded.all().size() == 2, "AssemblyMateData NBT roundtrip count");
        check(loaded.byId(mate.id()) != null, "AssemblyMateData byId after load");
        check(loaded.ofBody(body).size() == 2, "AssemblyMateData body index after load");
        check(loaded.nextNumber(body) > loaded.ofBody(body).stream()
                        .mapToInt(AssemblyMate::number).max().orElse(0),
                "AssemblyMateData nextNumber is above existing numbers");
        check(loaded.ofBody(body).stream().allMatch(m -> m.number() > 0),
                "loaded mates without number get normalized");
        check(loaded.removeForInstance(secondInstance) == 1,
                "AssemblyMateData removeForInstance removes referencing mate");
        check(loaded.all().size() == 1, "AssemblyMateData keeps unrelated mate");
        check(loaded.pruneDangling(body, List.of(UUID.randomUUID())) == 1,
                "AssemblyMateData pruneDangling removes missing endpoint");
        check(loaded.all().isEmpty(), "AssemblyMateData empty after prune");
    }

    private static boolean defaultNameMatches(final String name, final UUID id) {
        return name != null && name.startsWith("Part-")
                && name.endsWith(id.toString().substring(0, 8));
    }

    // ================================================================
    // P6：定义导入导出内容 hash / 副本重映射 / 蓝图 v2 重映射
    // ================================================================

    private static CompoundTag exchangeDefTag(final UUID defId, final String name,
                                              final UUID sketchId, final UUID solidId,
                                              final UUID favId, final UUID favFeature,
                                              final String sketchName) {
        final CompoundTag tag = new CompoundTag();
        tag.putUUID("id", defId);
        tag.putString("name", name);
        final CompoundTag fav = new CompoundTag();
        fav.putUUID("id", favId);
        fav.putString("name", "收藏夹");
        final net.minecraft.nbt.ListTag favFeatures = new net.minecraft.nbt.ListTag();
        favFeatures.add(net.minecraft.nbt.NbtUtils.createUUID(favFeature));
        fav.put("features", favFeatures);
        final net.minecraft.nbt.ListTag favs = new net.minecraft.nbt.ListTag();
        favs.add(fav);
        tag.put("favorites", favs);

        final Sketch sketch = new Sketch(sketchId, defId, sketchName,
                SketchPlane.base(SketchPlane.Base.FRONT, new Vector3d()));
        final net.minecraft.nbt.ListTag sketches = new net.minecraft.nbt.ListTag();
        sketches.add(SketchData.writeSketch(sketch));
        tag.put("sketches", sketches);

        final Solid solid = new Solid(solidId, defId, sketchId, 1,
                new Solid.Shape.Extrusion(Extrude.Params.oneSided(1.0)), SolidAppearance.EMPTY);
        final net.minecraft.nbt.ListTag solids = new net.minecraft.nbt.ListTag();
        solids.add(SolidData.writeSolid(solid));
        tag.put("solids", solids);
        return tag;
    }

    private static void testDefinitionExchangeHashAndCopy() {
        final UUID d1 = UUID.randomUUID();
        final UUID d2 = UUID.randomUUID();
        final UUID sk = UUID.randomUUID();
        final UUID so = UUID.randomUUID();
        final UUID fav = UUID.randomUUID();
        final CompoundTag a = exchangeDefTag(d1, "NameA", sk, so, fav, so, "草图1");
        final CompoundTag b = exchangeDefTag(d2, "NameB", sk, so, fav, so, "草图1");
        final String ha = PartDefinitionCodec.contentHash(a);
        final String hb = PartDefinitionCodec.contentHash(b);
        check(!ha.isEmpty(), "definition content hash is non-empty");
        check(ha.equals(hb), "content hash ignores root id/name and owner body");
        final CompoundTag bDifferent = b.copy();
        bDifferent.putString("name", "AnotherName");
        check(PartDefinitionCodec.contentHash(bDifferent).equals(ha),
                "content hash ignores definition display name");
        final CompoundTag changed = exchangeDefTag(d2, "NameB", sk, so, fav,
                UUID.randomUUID(), "草图1");
        check(!PartDefinitionCodec.contentHash(changed).equals(ha),
                "content hash changes when favorite feature changes");

        // 列表顺序不影响 hash（加入第二张草图并交换顺序）。
        final UUID sk2 = UUID.randomUUID();
        final Sketch sketch2 = new Sketch(sk2, d1, "草图2",
                SketchPlane.base(SketchPlane.Base.RIGHT, new Vector3d()));
        final CompoundTag orderA = a.copy();
        final net.minecraft.nbt.ListTag listA =
                orderA.getList("sketches", net.minecraft.nbt.Tag.TAG_COMPOUND);
        listA.add(SketchData.writeSketch(sketch2));
        final CompoundTag orderB = b.copy();
        final net.minecraft.nbt.ListTag listB = new net.minecraft.nbt.ListTag();
        listB.add(SketchData.writeSketch(new Sketch(sk2, d2, "草图2",
                SketchPlane.base(SketchPlane.Base.RIGHT, new Vector3d()))));
        final net.minecraft.nbt.ListTag oldList =
                orderB.getList("sketches", net.minecraft.nbt.Tag.TAG_COMPOUND);
        for (int i = 0; i < oldList.size(); i++) {
            listB.add(oldList.getCompound(i));
        }
        orderB.put("sketches", listB);
        check(PartDefinitionCodec.contentHash(orderA).equals(PartDefinitionCodec.contentHash(orderB)),
                "content hash independent of entry order");

        // 复制定义：根 id/owner/内部引用/收藏夹全部换新。
        final UUID d3 = UUID.randomUUID();
        final PartDefinitionCodec.CopyResult copy = PartDefinitionCodec.copyForNewId(
                a, d1, d3, "NameA-副本", UUID::randomUUID);
        check(copy.id().equals(d3), "copy result id");
        check(copy.remap().containsKey(d1) && copy.remap().get(d1).equals(d3),
                "copy remap maps old definition id");
        final CompoundTag copied = copy.tag();
        check(copied.getUUID("id").equals(d3), "copy root id replaced");
        final CompoundTag copiedSketch = copied.getList("sketches",
                net.minecraft.nbt.Tag.TAG_COMPOUND).getCompound(0);
        final CompoundTag copiedSolid = copied.getList("solids",
                net.minecraft.nbt.Tag.TAG_COMPOUND).getCompound(0);
        final CompoundTag copiedFav = copied.getList("favorites",
                net.minecraft.nbt.Tag.TAG_COMPOUND).getCompound(0);
        check(copiedSketch.getUUID("body").equals(d3), "copy sketch owner replaced");
        check(copiedSolid.getUUID("body").equals(d3), "copy solid owner replaced");
        check(!copiedSketch.getUUID("id").equals(sk), "copy sketch id replaced");
        check(!copiedSolid.getUUID("id").equals(so), "copy solid id replaced");
        check(copiedSolid.getUUID("sketch").equals(copiedSketch.getUUID("id")),
                "copy solid sketch ref points to new sketch id");
        final net.minecraft.nbt.ListTag copiedFavFeatures = copiedFav.getList("features",
                net.minecraft.nbt.Tag.TAG_INT_ARRAY);
        check(copiedFavFeatures.size() == 1 && net.minecraft.nbt.NbtUtils.loadUUID(
                        copiedFavFeatures.get(0)).equals(copiedSolid.getUUID("id")),
                "copy favorite feature ref points to new solid id");
        check(!copiedFav.getUUID("id").equals(fav), "copy favorite id replaced");
        check(!PartDefinitionCodec.contentHash(copied).equals(ha),
                "copy content hash differs because internal ids changed");
    }

    private static void testBlueprintV2Remap() {
        check(ModelBlueprintNbt.FORMAT_V1 == 1 && ModelBlueprintNbt.FORMAT == 2,
                "blueprint format constants v1/v2");
        final UUID oldBody = UUID.randomUUID();
        final UUID newBody = UUID.randomUUID();
        final UUID oldDef = UUID.randomUUID();
        final UUID newDef = UUID.randomUUID();
        final UUID oldInst = UUID.randomUUID();
        final UUID oldResult = UUID.randomUUID();
        final UUID oldOp = UUID.randomUUID();
        final UUID oldFeature = UUID.randomUUID();
        final UUID newFeature = UUID.randomUUID();
        final UUID oldMate = UUID.randomUUID();

        final CompoundTag body = new CompoundTag();
        final net.minecraft.nbt.ListTag instances = new net.minecraft.nbt.ListTag();
        instances.add(PartInstance.root(oldInst, oldDef, oldBody, 1, "src",
                InstanceTransform.translation(10.0, 20.0, 30.0), 0).save());
        instances.add(new PartInstance(oldResult, oldDef, oldBody, 2, "res",
                InstanceTransform.translation(12.0, 20.0, 30.0), true, false, false, false,
                oldOp, 1).save());
        body.put(ModelBlueprintNbt.INSTANCES_TAG, instances);

        final CompoundTag mirrorParams = PartOperationMath.defaultParams(PartOperation.Kind.MIRROR);
        mirrorParams.putDouble("ox", 10.0);
        mirrorParams.putDouble("oy", 20.0);
        mirrorParams.putDouble("oz", 30.0);
        PartOperationMath.setBindings(mirrorParams,
                List.of(new PartOperationMath.Binding(oldResult, oldInst, 0)));
        final net.minecraft.nbt.ListTag operations = new net.minecraft.nbt.ListTag();
        operations.add(new PartOperation(oldOp, oldBody, PartOperation.Kind.MIRROR,
                List.of(oldInst), List.of(oldResult), mirrorParams).save());
        body.put(ModelBlueprintNbt.OPERATIONS_TAG, operations);

        final PartGeomRef partRef = new PartGeomRef(oldInst, oldDef, oldFeature,
                MateGeom.point(new Vector3d(1.0, 2.0, 3.0)), "fp", true);
        final BodyGeomRef bodyRef = new BodyGeomRef(oldBody, 100, 101, 102, "up", -1,
                0, 0, 0, 1, 1, 1,
                MateGeom.plane(new Vector3d(100.5, 102.0, 102.5),
                        new Vector3d(0, 1, 0), 0.5));
        final AssemblyMate mate = new AssemblyMate(oldMate, oldBody, 1,
                AssemblyMateKind.COINCIDENT, MateEndpoint.ofPart(partRef),
                MateEndpoint.ofBody(bodyRef), 0.0, false, true, true, "");
        final net.minecraft.nbt.ListTag mates = new net.minecraft.nbt.ListTag();
        mates.add(mate.save());
        body.put(ModelBlueprintNbt.MATES_TAG, mates);

        final java.util.Map<UUID, UUID> defMap = java.util.Map.of(oldDef, newDef);
        final java.util.Map<UUID, UUID> internal = java.util.Map.of(oldFeature, newFeature);
        final CompoundTag remapped = ModelBlueprintNbt.remapV2Body(
                body, newBody, 5.0, -3.0, 7.0, defMap, internal, UUID::randomUUID);

        final PartInstance inst = PartInstance.load(remapped.getList(ModelBlueprintNbt.INSTANCES_TAG,
                net.minecraft.nbt.Tag.TAG_COMPOUND).getCompound(0));
        final PartInstance res = PartInstance.load(remapped.getList(ModelBlueprintNbt.INSTANCES_TAG,
                net.minecraft.nbt.Tag.TAG_COMPOUND).getCompound(1));
        check(inst != null && res != null, "v2 remap instances loadable");
        if (inst != null && res != null) {
            check(!inst.id().equals(oldInst) && !inst.id().equals(res.id()),
                    "v2 remap creates fresh unique instance ids");
            check(inst.partId().equals(newDef), "v2 remap instance part maps definition");
            check(inst.bodyId().equals(newBody), "v2 remap instance body replaced");
            near(inst.transform().x(), 15.0, 1e-9, "v2 instance transform x translated");
            near(inst.transform().y(), 17.0, 1e-9, "v2 instance transform y translated");
            near(inst.transform().z(), 37.0, 1e-9, "v2 instance transform z translated");
            check(res.driver() != null && !res.driver().equals(oldOp),
                    "v2 remap driver operation id replaced");
        }
        final PartOperation op = PartOperation.load(remapped.getList(
                ModelBlueprintNbt.OPERATIONS_TAG, net.minecraft.nbt.Tag.TAG_COMPOUND)
                .getCompound(0));
        check(op != null, "v2 remap operation loadable");
        if (op != null && inst != null && res != null) {
            check(!op.id().equals(oldOp), "v2 remap operation id replaced");
            check(op.bodyId().equals(newBody), "v2 remap operation body replaced");
            check(op.sourceInstanceIds().equals(List.of(inst.id())),
                    "v2 remap operation sources point to new instance");
            check(op.resultInstanceIds().equals(List.of(res.id())),
                    "v2 remap operation results point to new result instance");
            near(op.paramsCopy().getDouble("ox"), 15.0, 1e-9, "v2 mirror plane ox translated");
            near(op.paramsCopy().getDouble("oy"), 17.0, 1e-9, "v2 mirror plane oy translated");
            near(op.paramsCopy().getDouble("oz"), 37.0, 1e-9, "v2 mirror plane oz translated");
            final List<PartOperationMath.Binding> bindings =
                    PartOperationMath.bindings(op.paramsCopy());
            check(bindings.size() == 1
                    && bindings.get(0).instanceId().equals(res.id())
                    && bindings.get(0).sourceId().equals(inst.id()),
                    "v2 remap operation bindings point to new instances");
        }
        final AssemblyMate got = AssemblyMate.load(remapped.getList(
                ModelBlueprintNbt.MATES_TAG, net.minecraft.nbt.Tag.TAG_COMPOUND).getCompound(0));
        check(got != null, "v2 remap mate loadable");
        if (got != null && inst != null) {
            check(!got.id().equals(oldMate), "v2 remap mate id replaced");
            check(got.bodyId().equals(newBody), "v2 remap mate body replaced");
            check(got.a().isPart() && got.a().part().instanceId().equals(inst.id()),
                    "v2 remap mate part instance mapped");
            check(got.a().part().partId().equals(newDef), "v2 remap mate part definition mapped");
            check(got.a().part().featureId().equals(newFeature),
                    "v2 remap mate feature id mapped for copied definition");
            near(got.a().part().geom().origin().x, 1.0, 1e-9,
                    "v2 mate part geometry stays definition-local");
            check(got.b().isBody() && got.b().body().bodyId().equals(newBody),
                    "v2 remap mate body endpoint mapped");
            check(got.b().body().blockX() == 105 && got.b().body().blockY() == 98
                    && got.b().body().blockZ() == 109,
                    "v2 remap body endpoint block coords translated");
            near(got.b().body().geom().origin().x, 105.5, 1e-9,
                    "v2 remap body endpoint geom origin translated x");
            near(got.b().body().geom().origin().y, 99.0, 1e-9,
                    "v2 remap body endpoint geom origin translated y");
            near(got.b().body().geom().origin().z, 109.5, 1e-9,
                    "v2 remap body endpoint geom origin translated z");
        }
    }
}
