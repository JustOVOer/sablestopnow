package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.gui.lib.MenuList;
import com.ovo.sablestopnow.client.gui.lib.Ui;
import com.ovo.sablestopnow.client.gui.lib.UiLayer;
import com.ovo.sablestopnow.client.model.BoxPick;
import com.ovo.sablestopnow.client.model.FeatureHover;
import com.ovo.sablestopnow.client.model.ModelCamera;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.model.ModelTools;
import com.ovo.sablestopnow.client.model.ModelUi;
import com.ovo.sablestopnow.part.AssemblyMate;
import com.ovo.sablestopnow.part.AssemblyMateClientState;
import com.ovo.sablestopnow.part.AssemblyMateNetworking;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.part.PartFavorite;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartNetworking;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3d;

import java.util.List;
import java.util.UUID;

/**
 * P4 三处右键菜单：世界、树、零件库（§5.8）。
 *
 * <p>菜单项根据上下文置灰；导出属于 P6，此处只保留禁用占位。
 */
public final class PartContextMenu {

    private PartContextMenu() {
    }

    // ============ 世界右键 ============

    public static void openWorld(final Minecraft mc, final int x, final int y) {
        final Level level = mc == null ? null : mc.level;
        if (level == null) {
            return;
        }
        UUID instanceId = null;
        UUID bodyId = null;
        UUID solidId = null;
        Vector3d faceWorldNormal = null;
        Solid hoveredSolid = null;

        final FeatureHover.Hit fh = FeatureHover.get();
        if (fh != null && fh.instanceId() != null) {
            instanceId = fh.instanceId();
            bodyId = fh.body();
            solidId = fh.solidId();
            final PartInstance inst = PartClientState.instance(level.dimension().location(), instanceId);
            final ClientSubLevel sub = BoxPick.sub(level, bodyId);
            if (inst != null && sub != null && sub.renderPose() != null) {
                final Pose3dc pose = ClientPartInstances.pose(sub.renderPose(), inst);
                if (pose != null && fh.localNormal() != null) {
                    faceWorldNormal = pose.transformNormal(fh.localNormal(), new Vector3d()).normalize();
                }
            }
        } else {
            final BoxPick.Hit bh = BoxPick.nearest(mc);
            if (bh != null) {
                instanceId = bh.instanceId();
                bodyId = bh.body();
                faceWorldNormal = new Vector3d(bh.worldNormal()).normalize();
            }
        }
        if (instanceId == null) {
            // 后备：结构方块面 → 该结构激活/唯一实例
            final var hit = ModelMode.hovered();
            if (hit != null && hit.body() != null) {
                bodyId = hit.body().getUniqueId();
                final List<PartInstance> list = PartClientState.instancesOfBody(
                        level.dimension().location(), bodyId);
                final UUID active = ClientPartEditContext.activeInstance();
                for (final PartInstance inst : list) {
                    if (inst.id().equals(active)) {
                        instanceId = inst.id();
                        break;
                    }
                }
                if (instanceId == null && list.size() == 1) {
                    instanceId = list.get(0).id();
                }
            }
        }
        if (instanceId == null) {
            ModelUi.openContextMenu(mc, x, y);
            return;
        }
        if (solidId != null) {
            hoveredSolid = SolidClientState.byId(level, solidId);
        }
        openInstanceInternal(level, instanceId, bodyId, hoveredSolid, faceWorldNormal,
                ModelUi.LAYER_TREE, x, y);
    }

    // ============ 树右键 ============

    public static void openInstance(final UUID bodyId, final UUID instanceId, final int x, final int y) {
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc == null ? null : mc.level;
        if (level == null || instanceId == null) {
            return;
        }
        openInstanceInternal(level, instanceId, bodyId, null, null, ModelUi.LAYER_TREE, x, y);
    }

    private static void openInstanceInternal(final Level level, final UUID instanceId,
                                             @Nullable final UUID bodyHint,
                                             @Nullable final Solid hoveredSolid,
                                             @Nullable final Vector3d faceWorldNormal,
                                             final String layerId, final int x, final int y) {
        final PartInstance inst = PartClientState.instance(level.dimension().location(), instanceId);
        if (inst == null) {
            return;
        }
        final UUID bodyId = inst.bodyId();
        final PartDefinition def = PartClientState.definition(inst.partId());
        final String defName = def == null ? shortId(inst.partId()) : def.name();
        final MenuList menu = new MenuList(140);
        menu.add(MenuList.Entry.header(Component.literal(
                inst.name() + " #" + inst.instanceNo() + " · " + defName)));
        menu.add(MenuList.Entry.separator());

        // 正视此面 / 居中
        if (faceWorldNormal != null) {
            menu.add(MenuList.Entry.of("part.menu.normal_face",
                    () -> alignToWorldNormal(faceWorldNormal)));
        } else if (ModelMode.hoveredRef() != null && bodyId.equals(ModelMode.hoveredRef().body())) {
            menu.add(MenuList.Entry.of("part.menu.normal_face",
                    () -> ModelUi.normalTo(ModelMode.hoveredRef())));
        } else {
            menu.add(new MenuList.Entry(Component.translatable("part.menu.center_body"),
                    () -> ModelCamera.centerOn(bodyId)));
        }
        menu.add(MenuList.Entry.of("part.menu.enter_space", () -> {
            PartUi.selectDefinition(inst.partId());
            ClientPartEditContext.enterPartSpace(inst.partId());
        }));
        menu.add(MenuList.Entry.of("part.menu.edit_world",
                () -> ClientPartEditContext.enterWorldInPlace(inst.partId(), inst.id(), bodyId)));
        final MenuList.Entry editFeat = MenuList.Entry.of("part.menu.edit_feature",
                () -> editHoveredFeature(bodyId, inst, hoveredSolid));
        editFeat.enabled = hoveredSolid != null;
        menu.add(editFeat);
        menu.add(MenuList.Entry.of("part.menu.create_instance",
                () -> PartPlacement.start(inst.partId(), bodyId)));
        menu.add(MenuList.Entry.of("part.menu.add_mate", () -> {
            ModelMode.selectModel(inst.bodyId());
            AssemblyUi.openMates();
            ModelUi.switchTab(ModelTools.TAB_ASSEMBLY);
            AssemblyMateUi.setHighlightedMate(null);
            AssemblyMateUi.begin();
            ModelUi.showLeftPanel();
            ModelUi.forceRefreshLeft();
            ModelUi.forceRefreshTree();
        }));
        menu.add(MenuList.Entry.of("part.menu.toggle_visible", () -> {
            final CompoundTag data = new CompoundTag();
            data.putBoolean("visible", !inst.visible());
            PartNetworking.sendInstanceAction("set_props", inst.id(), null, "", data);
        }));
        menu.add(MenuList.Entry.of("part.menu.isolate",
                () -> PartNetworking.sendInstanceAction("isolate_instance", inst.id(), null, "",
                        new CompoundTag())));
        menu.add(MenuList.Entry.separator());
        // 零件级克隆/阵列/镜像入口（§10.1 #15：装配体 tab + 实例右键都提供）。
        menu.add(MenuList.Entry.of("part.menu.clone_instance",
                () -> AssemblyUi.prepareFromInstance(inst, com.ovo.sablestopnow.part.PartOperation.Kind.CLONE)));
        menu.add(MenuList.Entry.of("part.menu.pattern_instance",
                () -> AssemblyUi.prepareFromInstance(inst, com.ovo.sablestopnow.part.PartOperation.Kind.PATTERN)));
        menu.add(MenuList.Entry.of("part.menu.mirror_instance",
                () -> AssemblyUi.prepareFromInstance(inst, com.ovo.sablestopnow.part.PartOperation.Kind.MIRROR)));
        menu.add(MenuList.Entry.separator());
        final MenuList.Entry independent = MenuList.Entry.of("part.menu.make_independent", () -> {
            PartNetworking.sendInstanceAction("make_independent", inst.id(), null, "",
                    new CompoundTag());
            AssemblyUi.setStatus("part.properties.made_independent", false);
        });
        independent.enabled = inst.driver() != null;
        menu.add(independent);
        menu.add(MenuList.Entry.of("part.menu.copy_definition", () -> {
            PartNetworking.sendInstanceAction("copy_instance_definition", inst.id(),
                    UUID.randomUUID(), "", new CompoundTag());
            AssemblyUi.setStatus("part.properties.copy_requested", false);
        }));
        menu.add(MenuList.Entry.of("part.menu.delete_instance", () -> {
            PartNetworking.sendInstanceAction("delete_instance", inst.id(), null, "",
                    new CompoundTag());
            AssemblyUi.setStatus("part.properties.deleted", false);
        }));
        menu.add(MenuList.Entry.of("part.menu.view_refs", () -> {
            PartUi.selectDefinition(inst.partId());
            PartUi.setLibraryOpen(true);
            PartUi.setStatus("part.library.refreshed", false);
            ModelUi.switchTab(ModelTools.TAB_PART);
        }));
        show(layerId, menu, x, y);
    }

    private static void editHoveredFeature(final UUID bodyId, final PartInstance inst,
                                           @Nullable final Solid solid) {
        if (solid == null) {
            return;
        }
        ModelMode.selectModel(bodyId);
        ClientPartEditContext.enterWorldInPlace(inst.partId(), inst.id(), bodyId);
        ModelUi.editFeatureById(solid.id());
    }

    private static void alignToWorldNormal(final Vector3d normal) {
        if (normal == null || normal.lengthSquared() < 1.0e-9) {
            return;
        }
        final Vector3d n = new Vector3d(normal).normalize();
        final double yaw = Math.toDegrees(Math.atan2(n.x, -n.z));
        final double pitch = Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, n.y))));
        ModelCamera.alignTo((float) yaw, (float) pitch);
        ModelMode.prompt("model.prompt.normal_to");
    }

    // ============ 零件库 / 定义右键 ============

    public static void openDefinition(final UUID definitionId, final int x, final int y) {
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc == null ? null : mc.level;
        if (definitionId == null || level == null) {
            return;
        }
        final PartDefinition def = PartClientState.definition(definitionId);
        if (def == null) {
            return;
        }
        final int refs = PartClientState.referenceCount(definitionId);
        final MenuList menu = new MenuList(140);
        menu.add(MenuList.Entry.header(Component.literal(
                def.name() + " · " + refs)));
        menu.add(MenuList.Entry.separator());
        menu.add(MenuList.Entry.of("part.menu.place", () -> {
            PartUi.selectDefinition(definitionId);
            PartPlacement.start(definitionId, null);
            PartUi.setStatus("part.placement.started", false);
        }));
        menu.add(MenuList.Entry.of("part.menu.copy_definition", () -> {
            PartNetworking.sendAction("copy", definitionId, UUID.randomUUID(), "", null);
            PartUi.setStatus("part.library.copied", false);
        }));
        menu.add(MenuList.Entry.of("part.menu.rename", () -> PartUi.requestRename(definitionId)));
        menu.add(MenuList.Entry.of("part.menu.enter_space", () -> {
            PartUi.selectDefinition(definitionId);
            ClientPartEditContext.enterPartSpace(definitionId);
        }));
        final PartInstance activeInst = currentInstanceOf(level, definitionId);
        final MenuList.Entry editWorld = MenuList.Entry.of("part.menu.edit_world", () -> {
            if (activeInst != null) {
                ClientPartEditContext.enterWorldInPlace(definitionId, activeInst.id(),
                        activeInst.bodyId());
            } else {
                PartPlacement.start(definitionId, null);
            }
        });
        editWorld.enabled = activeInst != null;
        menu.add(editWorld);
        menu.add(MenuList.Entry.of("part.menu.create_instance", () -> {
            PartUi.selectDefinition(definitionId);
            PartPlacement.start(definitionId, null);
            PartUi.setStatus("part.placement.started", false);
        }));
        final MenuList.Entry export = MenuList.Entry.of("part.menu.export", () -> {
        });
        export.enabled = false;
        export.shortcut = "P6";
        menu.add(export);
        menu.add(MenuList.Entry.of("part.menu.view_refs", () -> {
            PartUi.selectDefinition(definitionId);
            PartUi.setLibraryOpen(true);
            PartUi.setStatus("part.library.refreshed", false);
            ModelUi.switchTab(ModelTools.TAB_PART);
        }));
        final MenuList.Entry delete = MenuList.Entry.of("part.menu.delete_definition", () -> {
            if (PartClientState.referenceCount(definitionId) == 0) {
                PartNetworking.sendAction("delete", definitionId, PartNetworking.ZERO, "", null);
                PartUi.setStatus("part.library.delete_requested", false);
            } else {
                PartUi.setStatus("part.library.delete_blocked", true);
            }
        });
        delete.enabled = refs == 0;
        menu.add(delete);
        show(ModelUi.LAYER_TREE, menu, x, y);
    }

    @Nullable
    private static PartInstance currentInstanceOf(final Level level, final UUID defId) {
        final UUID active = ClientPartEditContext.activeInstance();
        for (final PartInstance inst : PartClientState.instancesOfPart(
                level.dimension().location(), defId)) {
            if (inst.id().equals(active)) {
                return inst;
            }
        }
        final List<PartInstance> list = PartClientState.instancesOfPart(
                level.dimension().location(), defId);
        return list.isEmpty() ? null : list.get(0);
    }

    // ============ 右树配合右键菜单 ============

    public static void openMate(final UUID bodyId, final UUID mateId, final int x, final int y) {
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc == null ? null : mc.level;
        if (level == null || mateId == null) {
            return;
        }
        final AssemblyMate mate = AssemblyMateClientState.byId(
                level.dimension().location(), mateId);
        if (mate == null) {
            return;
        }
        final MenuList menu = new MenuList(140);
        menu.add(MenuList.Entry.header(AssemblyMateUi.displayName(mate)));
        menu.add(MenuList.Entry.separator());
        menu.add(MenuList.Entry.of("part.mate.edit", () -> {
            ModelMode.selectModel(mate.bodyId());
            AssemblyUi.openMates();
            AssemblyMateUi.edit(mate);
            ModelUi.switchTab(ModelTools.TAB_ASSEMBLY);
            ModelUi.showLeftPanel();
            ModelUi.forceRefreshTop();
            ModelUi.forceRefreshLeft();
            ModelUi.forceRefreshTree();
        }));
        menu.add(MenuList.Entry.of(mate.enabled() ? "part.mate.disable" : "part.mate.enable",
                () -> {
                    AssemblyMateNetworking.sendSetEnabled(mate.id(), mate.bodyId(),
                            !mate.enabled());
                    ModelUi.forceRefreshLeft();
                    ModelUi.forceRefreshTree();
                }));
        menu.add(MenuList.Entry.of("part.mate.locate", () -> {
            ModelMode.selectModel(mate.bodyId());
            AssemblyMateUi.setHighlightedMate(mate.id());
            if (ModelMode.isOn()) {
                ModelCamera.focus(mate.bodyId());
            }
            ModelUi.forceRefreshLeft();
            ModelUi.forceRefreshTree();
        }));
        menu.add(MenuList.Entry.separator());
        menu.add(MenuList.Entry.of("part.mate.delete", () -> {
            if (AssemblyMateUi.isEditing(mate.id())) {
                AssemblyMateUi.resetSilent();
                if (ModelTools.MATE_PICK.equals(ModelMode.tool())) {
                    ModelMode.setTool(ModelTools.NONE);
                }
            }
            if (mate.id().equals(AssemblyMateUi.highlightedMateId())) {
                AssemblyMateUi.setHighlightedMate(null);
            }
            AssemblyMateNetworking.sendDelete(mate.id(), mate.bodyId());
            ModelUi.forceRefreshLeft();
            ModelUi.forceRefreshTree();
        }));
        show(ModelUi.LAYER_TREE, menu, x, y);
    }

    public static void openFavorite(final UUID definitionId, final UUID favoriteId,
                                    final int x, final int y) {
        if (definitionId == null || favoriteId == null) {
            return;
        }
        final MenuList menu = new MenuList(112);
        menu.add(MenuList.Entry.of("part.favorites.rename", () -> {
            PartUi.selectFavorite(definitionId, favoriteId);
            PartUi.setStatus("part.favorites.rename_hint", false);
            ModelUi.switchTab(ModelTools.TAB_PART);
        }));
        menu.add(MenuList.Entry.of("part.favorites.delete", () -> {
            PartNetworking.sendInstanceAction("favorite_delete", definitionId, favoriteId, "",
                    new CompoundTag());
            PartUi.selectFavorite(definitionId, null);
        }));
        show(ModelUi.LAYER_TREE, menu, x, y);
    }

    private static void show(final String layerId, final MenuList menu, final int x, final int y) {
        UiLayer layer = Ui.layer(layerId);
        if (layer == null || !layer.visible) {
            layer = null;
            for (final String fallback : List.of(ModelUi.LAYER_TREE, ModelUi.LAYER_LEFT,
                    ModelUi.LAYER_TOP)) {
                final UiLayer candidate = Ui.layer(fallback);
                if (candidate != null && candidate.visible) {
                    layer = candidate;
                    break;
                }
            }
        }
        if (layer == null) {
            return;
        }
        menu.openAt(x, y);
        layer.root.openPopup(menu, null);
        Ui.toFront(layer);
    }

    private static String shortId(final UUID id) {
        return id == null ? "?" : id.toString().substring(0, 8);
    }
}
