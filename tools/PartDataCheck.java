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
import com.ovo.sablestopnow.part.CollisionKey;
import com.ovo.sablestopnow.part.EditContext;
import com.ovo.sablestopnow.part.InstanceTransform;
import com.ovo.sablestopnow.part.PartDefinition;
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

    private static boolean defaultNameMatches(final String name, final UUID id) {
        return name != null && name.startsWith("Part-")
                && name.endsWith(id.toString().substring(0, 8));
    }
}
