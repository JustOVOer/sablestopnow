package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.gui.lib.Button;
import com.ovo.sablestopnow.client.gui.lib.Checkbox;
import com.ovo.sablestopnow.client.gui.lib.Container;
import com.ovo.sablestopnow.client.gui.lib.Label;
import com.ovo.sablestopnow.client.gui.lib.Separator;
import com.ovo.sablestopnow.client.gui.lib.TextField;
import com.ovo.sablestopnow.client.gui.lib.Widget;
import com.ovo.sablestopnow.client.model.FeatureNames;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.model.ModelUi;
import com.ovo.sablestopnow.part.EditContext;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.part.PartFavorite;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartNetworking;
import com.ovo.sablestopnow.sketch.Solid;
import com.ovo.sablestopnow.sketch.SolidClientState;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 零件 tab / 零件库 / 新建零件 / 收藏夹 / 放置预览左栏（P3 + P4）。
 *
 * <p>零件库与定义数据全局共享；本类只负责浏览与发起服务端操作。
 */
public final class PartUi {

    /** 零件 tab 上边栏功能入口（点击 tab 时不自动展开任何一项）。 */
    public enum Function { NONE, NEW, LIBRARY, FAVORITES }

    private static Function function = Function.NONE;
    private static int functionPage;
    private static UUID selectedDefinition;
    private static String draftName = "";
    private static String renameDraft = "";
    private static UUID renameDraftFor;
    private static String lastStatus = "";
    private static boolean lastStatusError;

    @Nullable
    private static UUID selectedFavorite;
    @Nullable
    private static UUID selectedFavoriteFor;
    private static String favoriteDraftName = "";
    private static String favoriteRenameDraft = "";
    @Nullable
    private static UUID favoriteRenameFor;

    /** 树状展开状态：定义节点 / 收藏夹节点（跨左栏重建保持）。 */
    private static final java.util.Set<UUID> expandedDefinitions = new java.util.HashSet<>();
    private static final java.util.Set<UUID> expandedFavorites = new java.util.HashSet<>();

    private static <T extends Widget> T node(final T widget, final int indent) {
        widget.marginLeft = indent;
        widget.marginRight = 2;
        if (widget.prefW != Widget.FILL) {
            widget.prefW = Widget.FILL;
        }
        return widget;
    }

    private PartUi() {
    }

    public static void selectDefinition(final UUID id) {
        if (selectedDefinition == null ? id != null : !selectedDefinition.equals(id)) {
            selectedFavorite = null;
            favoriteRenameFor = null;
            favoriteDraftName = "";
        }
        selectedDefinition = id;
        renameDraftFor = null;
    }

    public static UUID selectedDefinition() {
        return selectedDefinition;
    }

    public static void setLibraryOpen(final boolean open) {
        if (open) {
            function = Function.LIBRARY;
            ModelUi.showLeftPanel();
        }
    }

    public static void selectFunction(@Nullable final Function next) {
        function = next == null ? Function.NONE : next;
        ModelUi.showLeftPanel();
        ModelUi.forceRefreshTop();
        ModelUi.forceRefreshLeft();
    }

    public static void resetFunction() {
        function = Function.NONE;
    }

    /** 左栏底部“取消”：清空当前零件面板状态并关闭。 */
    public static void cancelPanel() {
        function = Function.NONE;
        lastStatus = "";
    }

    /**
     * 左栏底部“完成”：保存当前零件面板里可提交的内容（新建名称/重命名），
     * 返回后由 ModelUi 关闭左栏。
     */
    public static boolean commit() {
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc == null ? null : mc.level;
        if (function == Function.NEW) {
            final String name = draftName == null ? "" : draftName.trim();
            if (!name.isEmpty()) {
                PartNetworking.sendAction("create_space", UUID.randomUUID(),
                        PartNetworking.ZERO, name, null);
                draftName = "";
                setStatus("part.new.created_space", false);
            }
            return true;
        }
        final PartDefinition selected = selectedDefinition == null ? null
                : PartClientState.definition(selectedDefinition);
        if (selected != null && function == Function.LIBRARY
                && renameDraft != null && !renameDraft.trim().isEmpty()
                && !renameDraft.trim().equals(selected.name())) {
            PartNetworking.sendAction("rename", selected.id(), PartNetworking.ZERO,
                    renameDraft.trim(), null);
            setStatus("part.library.renamed", false);
        }
        if (selected != null && function == Function.FAVORITES) {
            final PartFavorite fav = selectedFavorite == null ? null
                    : liveFavorite(selected.id(), selectedFavorite);
            if (fav != null && favoriteRenameDraft != null
                    && !favoriteRenameDraft.trim().isEmpty()
                    && !favoriteRenameDraft.trim().equals(fav.name())) {
                PartNetworking.sendInstanceAction("favorite_rename", selected.id(),
                        fav.id(), favoriteRenameDraft.trim(), new CompoundTag());
                setStatus("part.favorites.renamed", false);
            }
        }
        return true;
    }

    public static Function function() {
        return function;
    }

    public static void requestRename(final UUID id) {
        selectDefinition(id);
        function = Function.LIBRARY;
        renameDraftFor = null;
        setStatus("part.library.rename_hint", false);
        ModelUi.switchTab(com.ovo.sablestopnow.client.model.ModelTools.TAB_PART);
        ModelUi.showLeftPanel();
        ModelUi.forceRefreshLeft();
    }

    public static void selectFavorite(final UUID definitionId, final UUID favoriteId) {
        selectDefinition(definitionId);
        selectedFavorite = favoriteId;
        selectedFavoriteFor = definitionId;
        favoriteRenameFor = null;
        function = Function.FAVORITES;
        ModelUi.showLeftPanel();
        ModelUi.forceRefreshLeft();
    }

    public static void setStatus(final String key, final boolean error) {
        lastStatus = key;
        lastStatusError = error;
    }

    public static void buildTop(final Container row) {
        // 与模型 tab 特征键完全同款：36x44 竖向键、上动图下文字、< > 翻页。
        final com.ovo.sablestopnow.client.gui.lib.PagedRow pager =
                new com.ovo.sablestopnow.client.gui.lib.PagedRow(36, 44, 3, 14);
        pager.page(functionPage);
        pager.onPageChanged(p -> functionPage = p);
        pager.addItem(ModelUi.animatedFunctionButton("part.top.new", "function/part_new.png",
                () -> selectFunction(Function.NEW), "part.new.hint",
                function == Function.NEW));
        pager.addItem(ModelUi.animatedFunctionButton("part.top.library", "function/part_library.png",
                () -> selectFunction(Function.LIBRARY), "part.library.hint",
                function == Function.LIBRARY));
        pager.addItem(ModelUi.animatedFunctionButton("part.top.favorites", "function/part_favorites.png",
                () -> selectFunction(Function.FAVORITES), "part.favorites.hint",
                function == Function.FAVORITES));
        if (ClientPartEditContext.current().kind() != EditContext.Kind.NORMAL_WORLD) {
            pager.addItem(ModelUi.animatedFunctionButton("part.top.exit", "function/part_exit.png",
                    () -> {
                        exitEditingContext();
                        ModelUi.forceRefreshLeft();
                    }, "part.exit.hint", false));
        }
        row.add(pager);
        // 容器自身高度必须覆盖 44px 按钮；否则 hboxWrap 只量 15px，
        // 父容器 hitTest 只在上 15px 生效 ⇒ 点击图标下方文字区域无反应。
        row.prefH = 44;
    }

    public static void exitEditingContext() {
        final EditContext current = ClientPartEditContext.current();
        if (current.kind() == EditContext.Kind.PART_SPACE) {
            ClientPartEditContext.leavePartSpace();
        } else {
            final PartInstance active = ClientPartEditContext.activeInstanceObject();
            if (active != null) {
                ClientPartEditContext.setActiveInstance(active);
            } else {
                ClientPartEditContext.reset();
            }
            ModelUi.forceRefreshTree();
        }
        ModelUi.forceRefreshTop();
        ModelUi.forceRefreshLeft();
    }

    public static void buildLeft(final Container body) {
        if (PartPlacement.active()) {
            buildPlacementLeft(body);
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc == null ? null : mc.level;
        final EditContext ctx = ClientPartEditContext.current();
        body.add(new Label(Component.translatable("part.left.title")).shadow(true));
        body.add(new Label(() -> {
            final UUID def = ctx.activeDefinition();
            final PartDefinition definition = def == null ? null : PartClientState.definition(def);
            if (definition == null) {
                return Component.translatable("part.context.normal");
            }
            return Component.translatable(switch (ctx.kind()) {
                case PART_SPACE -> "part.context.space";
                case WORLD_INPLACE -> "part.context.world";
                default -> "part.context.normal";
            }, definition.name());
        }).color(0xFFB9C0EE));
        if (ctx.kind() != EditContext.Kind.NORMAL_WORLD) {
            body.add(new Button(Component.translatable("part.context.exit"), PartUi::exitEditingContext)
                    .width(Widget.FILL));
        }
        body.add(new Separator());
        switch (function) {
            case NEW -> buildNewPanel(body);
            case LIBRARY -> buildLibraryPanel(body, level);
            case FAVORITES -> buildFavoritesPanel(body, level);
            case NONE -> body.add(new Label(Component.translatable("part.left.choose_function"))
                    .color(0xFF8FA0D8).overflow(Label.Overflow.WRAP));
        }
        if (!lastStatus.isEmpty()) {
            body.add(new Label(Component.translatable(lastStatus))
                    .color(lastStatusError ? 0xFFFF6655 : 0xFF88DD99));
        }
    }

    /** 上边栏「新建零件」功能面板。 */
    private static void buildNewPanel(final Container body) {
        body.add(new Label(Component.translatable("part.new.title")).color(0xFF8FA0D8));
        final TextField nameField = new TextField(draftName);
        nameField.maxLength(64);
        nameField.placeholder("part.new.name_placeholder");
        nameField.changed(value -> draftName = value);
        body.add(nameField);
        body.add(new Button(Component.translatable("part.new.in_space"), () -> {
            final String name = draftName == null ? "" : draftName.trim();
            if (name.isEmpty()) {
                setStatus("part.new.name_required", true);
                ModelUi.forceRefreshLeft();
                return;
            }
            final UUID id = UUID.randomUUID();
            PartNetworking.sendAction("create_space", id, PartNetworking.ZERO, name, null);
            draftName = "";
            setStatus("part.new.created_space", false);
            ModelUi.forceRefreshLeft();
        }).width(Widget.FILL));
        body.add(new Button(Component.translatable("part.new.in_world"), () -> {
            final String name = draftName == null ? "" : draftName.trim();
            if (name.isEmpty()) {
                setStatus("part.new.name_required", true);
                ModelUi.forceRefreshLeft();
                return;
            }
            final UUID bodyId = ModelMode.selectedModel();
            if (bodyId == null) {
                setStatus("part.new.no_body", true);
                ModelUi.forceRefreshLeft();
                return;
            }
            final UUID id = UUID.randomUUID();
            PartNetworking.sendAction("create_world", id, PartNetworking.ZERO, name, bodyId);
            draftName = "";
            setStatus("part.new.created_world", false);
            ModelUi.forceRefreshLeft();
        }).width(Widget.FILL));
    }

    /** 上边栏「零件库」功能面板：树状展开（零件 → 相关功能按键）。 */
    private static void buildLibraryPanel(final Container body, final Level level) {
        final EditContext ctx = ClientPartEditContext.current();
        body.add(new Label(Component.translatable("part.library.title")).color(0xFF8FA0D8));
        if (selectedDefinition == null) {
            selectedDefinition = ctx.activeDefinition();
        }
        final List<PartDefinition> definitions = new ArrayList<>(PartClientState.definitions().values());
        definitions.sort(Comparator.comparing(PartDefinition::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(def -> def.id().toString()));
        if (definitions.isEmpty()) {
            body.add(new Label(Component.translatable("part.library.empty")).color(0xFF8FA0D8));
        }
        for (final PartDefinition definition : definitions) {
            final UUID id = definition.id();
            final int refs = PartClientState.referenceCount(id);
            final boolean selected = id.equals(selectedDefinition);
            final boolean expanded = expandedDefinitions.contains(id);
            final Button row = new Button(Component.literal(
                    (expanded ? "▼ " : "▶ ") + definition.name()
                            + Component.translatable("part.library.count", refs).getString()),
                    () -> {
                        if (selected && expanded) {
                            expandedDefinitions.remove(id);
                        } else {
                            if (!selected) {
                                selectDefinition(id);
                            }
                            expandedDefinitions.add(id);
                        }
                        ModelUi.forceRefreshLeft();
                    });
            row.prefW = Widget.FILL;
            row.toggled = selected && expanded;
            row.secondaryAction = () -> PartContextMenu.openDefinition(id,
                    com.ovo.sablestopnow.client.gui.lib.Ui.mouseX(),
                    com.ovo.sablestopnow.client.gui.lib.Ui.mouseY());
            body.add(row);
            if (expanded) {
                buildSelected(body, definition, level, 10);
            }
        }
    }

    /** 上边栏「收藏夹」功能面板：树状结构（零件定义 → 收藏夹 → 操作/特征）。 */
    private static void buildFavoritesPanel(final Container body, final Level level) {
        final EditContext ctx = ClientPartEditContext.current();
        body.add(new Label(Component.translatable("part.favorites.title")).color(0xFF8FA0D8));
        if (selectedDefinition == null) {
            selectedDefinition = ctx.activeDefinition();
        }
        final List<PartDefinition> definitions = new ArrayList<>(PartClientState.definitions().values());
        definitions.sort(Comparator.comparing(PartDefinition::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(def -> def.id().toString()));
        if (definitions.isEmpty()) {
            body.add(new Label(Component.translatable("part.library.empty")).color(0xFF8FA0D8));
            return;
        }
        body.add(new Label(Component.translatable("part.favorites.pick_definition"))
                .color(0xFFB9C0EE));
        for (final PartDefinition definition : definitions) {
            final UUID defId = definition.id();
            final boolean selected = defId.equals(selectedDefinition);
            final boolean expanded = expandedDefinitions.contains(defId);
            final Button row = new Button(Component.literal(
                    (expanded ? "▼ " : "▶ ") + definition.name()
                            + " [" + definition.favorites().size() + "]"), () -> {
                if (selected && expanded) {
                    expandedDefinitions.remove(defId);
                } else {
                    if (!selected) {
                        selectDefinition(defId);
                    }
                    expandedDefinitions.add(defId);
                }
                ModelUi.forceRefreshLeft();
            });
            row.prefW = Widget.FILL;
            row.toggled = selected && expanded;
            body.add(row);
            if (!expanded) {
                continue;
            }
            if (definition.favorites().isEmpty()) {
                body.add(node(new Label(Component.translatable("part.tree.no_favorites"))
                        .color(0xFF8FA0D8), 10));
            }
            if (selectedFavoriteFor == null || !selectedFavoriteFor.equals(defId)) {
                selectedFavoriteFor = defId;
                selectedFavorite = null;
                favoriteRenameFor = null;
            }
            for (final PartFavorite favorite : definition.favorites()) {
                final UUID favId = favorite.id();
                final boolean favSelected = favId.equals(selectedFavorite);
                final boolean favExpanded = expandedFavorites.contains(favId);
                final Button favRow = new Button(Component.literal(
                        (favExpanded ? "▼ " : "▶ ") + favorite.name()
                                + " [" + favorite.featureIds().size() + "]"), () -> {
                    if (favSelected && favExpanded) {
                        expandedFavorites.remove(favId);
                    } else {
                        selectedFavorite = favId;
                        selectedFavoriteFor = defId;
                        expandedFavorites.add(favId);
                    }
                    favoriteRenameFor = null;
                    ModelUi.forceRefreshLeft();
                });
                favRow.prefW = Widget.FILL;
                favRow.toggled = favSelected && favExpanded;
                favRow.secondaryAction = () -> PartContextMenu.openFavorite(defId, favId,
                        com.ovo.sablestopnow.client.gui.lib.Ui.mouseX(),
                        com.ovo.sablestopnow.client.gui.lib.Ui.mouseY());
                body.add(node(favRow, 10));
                if (favExpanded) {
                    buildFavoriteActions(body, definition, favorite, level, 20);
                }
            }
            body.add(new Separator());
            final TextField newName = node(new TextField(favoriteDraftName), 10);
            newName.maxLength(64);
            newName.placeholder("part.favorites.name_placeholder");
            newName.changed(v -> favoriteDraftName = v);
            body.add(newName);
            final Button create = node(new Button(Component.translatable("part.favorites.create"), () -> {
                final UUID favId = UUID.randomUUID();
                final String name = favoriteDraftName == null ? "" : favoriteDraftName.trim();
                PartNetworking.sendInstanceAction("favorite_create", defId, favId,
                        name.isEmpty() ? "收藏夹" : name, new CompoundTag());
                selectedFavorite = favId;
                selectedFavoriteFor = defId;
                expandedFavorites.add(favId);
                expandedDefinitions.add(defId);
                favoriteRenameFor = null;
                favoriteDraftName = "";
                ModelUi.forceRefreshLeft();
            }), 10);
            create.width(Widget.FILL);
            body.add(create);
        }
    }

    /** 放置预览左栏：状态/法线/快捷键提示（实际交互由 ModelInput / PartPlacement 处理）。 */
    public static void buildPlacementLeft(final Container body) {
        body.add(new Label(Component.translatable("part.placement.title")).shadow(true));
        final PartDefinition def = PartPlacement.definitionId() == null ? null
                : PartClientState.definition(PartPlacement.definitionId());
        body.add(new Label(Component.literal(def == null ? "?" : def.name())).color(0xFFCFD8FF));
        body.add(new Label(() -> Component.translatable(PartPlacement.statusKey()))
                .color(0xFFFFCC55));
        body.add(new Label(() -> {
            final var n = PartPlacement.localNormal();
            if (n == null) {
                return Component.translatable("part.placement.no_normal");
            }
            return Component.translatable("part.placement.normal",
                    String.format(java.util.Locale.ROOT, "%.2f, %.2f, %.2f", n.x, n.y, n.z));
        }).color(0xFFB9C0EE).overflow(Label.Overflow.WRAP));
        body.add(new Label(() -> Component.translatable("part.placement.shift",
                String.format(java.util.Locale.ROOT, "%.2f", PartPlacement.shift())))
                .color(0xFF8FA0D8));
        body.add(new Separator());
        body.add(new Label(Component.translatable("part.placement.keys"))
                .color(0xFFCFD8FF).overflow(Label.Overflow.WRAP));
        body.add(new Button(Component.translatable("part.placement.spin_cw"), () -> {
            PartPlacement.rotateSpin(1);
        }).width(Widget.FILL));
        body.add(new Button(Component.translatable("part.placement.spin_ccw"), () -> {
            PartPlacement.rotateSpin(-1);
        }).width(Widget.FILL));
        body.add(new Button(Component.translatable("part.placement.tilt_x"), () -> {
            PartPlacement.rotateTilt(0, 1);
        }).width(Widget.FILL));
        body.add(new Button(Component.translatable("part.placement.tilt_y"), () -> {
            PartPlacement.rotateTilt(1, 1);
        }).width(Widget.FILL));
        body.add(new Button(Component.translatable("part.placement.confirm"), PartPlacement::confirm)
                .width(Widget.FILL));
        body.add(new Button(Component.translatable("part.placement.cancel"), PartPlacement::cancel)
                .width(Widget.FILL));
    }

    private static void buildSelected(final Container body, final PartDefinition definition,
                                      final Level level, final int indent) {
        final UUID id = definition.id();
        final UUID activeInstance = ClientPartEditContext.activeInstance();
        final PartInstance activeObj = activeInstance == null ? null
                : (level == null ? null : PartClientState.instance(level.dimension().location(), activeInstance));
        final boolean isActive = activeObj != null && activeObj.partId().equals(id);
        body.add(node(new Label(Component.translatable("part.library.selected", definition.name()))
                .color(0xFFCFD8FF), indent));
        if (renameDraftFor == null || !renameDraftFor.equals(id)) {
            renameDraftFor = id;
            renameDraft = definition.name();
        }
        final TextField rename = node(new TextField(renameDraft), indent);
        rename.maxLength(64);
        rename.placeholder("part.library.rename_placeholder");
        rename.changed(value -> renameDraft = value);
        body.add(rename);
        body.add(node(new Button(Component.translatable("part.library.rename"), () -> {
            final String value = renameDraft == null ? "" : renameDraft.trim();
            if (!value.isEmpty()) {
                PartNetworking.sendAction("rename", id, PartNetworking.ZERO, value, null);
                setStatus("part.library.renamed", false);
            }
            ModelUi.forceRefreshLeft();
        }), indent).width(Widget.FILL));
        body.add(node(new Button(Component.translatable("part.library.copy"), () -> {
            PartNetworking.sendAction("copy", id, UUID.randomUUID(), "", null);
            setStatus("part.library.copied", false);
            ModelUi.forceRefreshLeft();
        }), indent).width(Widget.FILL));
        body.add(node(new Button(Component.translatable("part.library.enter_space"), () -> {
            ClientPartEditContext.enterPartSpace(id);
        }), indent).width(Widget.FILL));
        if (isActive) {
            body.add(node(new Button(Component.translatable("part.library.edit_in_world"), () -> {
                ClientPartEditContext.enterWorldInPlace(id, activeObj.id(), activeObj.bodyId());
            }), indent).width(Widget.FILL));
        }
        // 快捷放置：与右键“创建实例”共用放置预览（§5.6 / §10.1 #18）。
        body.add(node(new Button(Component.translatable("part.library.create_instance"), () -> {
            // 按钮语义是“在选中结构上放置”；有选中结构时限制目标，没有时允许任意结构表面。
            PartPlacement.start(id, ModelMode.selectedModel());
            setStatus("part.placement.started", false);
            ModelUi.forceRefreshLeft();
        }), indent).width(Widget.FILL));

        final int refs = PartClientState.referenceCount(id);
        if (refs > 0) {
            body.add(node(new Label(Component.translatable("part.library.referenced", refs))
                    .color(0xFFFFCC55), indent));
            int shown = 0;
            for (final PartClientState.InstanceRef ref : PartClientState.instanceRefsOfPart(id)) {
                if (shown++ >= 6) {
                    break;
                }
                body.add(node(new Label(Component.literal("· " + ref.instance().name()
                        + " @ " + shortId(ref.instance().bodyId())
                        + " [" + ref.dimension().toString() + "]"))
                        .color(0xFFB9C0EE), indent));
            }
            body.add(node(new Button(Component.translatable("part.library.delete"), () -> {
                setStatus("part.library.delete_blocked", true);
                ModelUi.forceRefreshLeft();
            }), indent).width(Widget.FILL));
        } else {
            body.add(node(new Button(Component.translatable("part.library.delete"), () -> {
                PartNetworking.sendAction("delete", id, PartNetworking.ZERO, "", null);
                setStatus("part.library.delete_requested", false);
                ModelUi.forceRefreshLeft();
            }), indent).width(Widget.FILL));
        }
    }

    /** 收藏夹节点展开后的操作与特征勾选（定义级、只含特征；§5.9）。 */
    private static void buildFavoriteActions(final Container body, final PartDefinition definition,
                                             final PartFavorite favorite, final Level level,
                                             final int indent) {
        final UUID defId = definition.id();
        if (favoriteRenameFor == null || !favoriteRenameFor.equals(favorite.id())) {
            favoriteRenameFor = favorite.id();
            favoriteRenameDraft = favorite.name();
        }
        final TextField rename = node(new TextField(favoriteRenameDraft), indent);
        rename.maxLength(64);
        rename.placeholder("part.favorites.name_placeholder");
        rename.changed(v -> favoriteRenameDraft = v);
        body.add(rename);
        body.add(node(new Button(Component.translatable("part.favorites.rename"), () -> {
            final String value = favoriteRenameDraft == null ? "" : favoriteRenameDraft.trim();
            if (!value.isEmpty()) {
                PartNetworking.sendInstanceAction("favorite_rename", defId, favorite.id(),
                        value, new CompoundTag());
            }
            ModelUi.forceRefreshLeft();
        }), indent).width(Widget.FILL));
        body.add(node(new Button(Component.translatable("part.favorites.delete"), () -> {
            PartNetworking.sendInstanceAction("favorite_delete", defId, favorite.id(), "",
                    new CompoundTag());
            selectedFavorite = null;
            favoriteRenameFor = null;
            expandedFavorites.remove(favorite.id());
            ModelUi.forceRefreshLeft();
        }), indent).width(Widget.FILL));
        body.add(node(new Label(Component.translatable("part.favorites.features_hint"))
                .color(0xFF8FA0D8).overflow(Label.Overflow.WRAP), indent));
        final List<Solid> solids = new ArrayList<>(SolidClientState.ofPart(defId));
        solids.sort(Comparator.comparingInt(Solid::index));
        for (final Solid solid : solids) {
            final Checkbox cb = node(new Checkbox(() -> {
                final PartFavorite live = liveFavorite(defId, favorite.id());
                return live != null && live.featureIds().contains(solid.id());
            }, on -> toggleFavoriteFeature(defId, favorite.id(), solid.id(), on),
                    () -> Component.literal(FeatureNames.of(solid, true))), indent);
            body.add(cb);
        }
    }

    @Nullable
    private static PartFavorite liveFavorite(final UUID defId, final UUID favId) {
        final PartDefinition def = PartClientState.definition(defId);
        if (def == null || favId == null) {
            return null;
        }
        for (final PartFavorite fav : def.favorites()) {
            if (fav.id().equals(favId)) {
                return fav;
            }
        }
        return null;
    }

    private static void toggleFavoriteFeature(final UUID defId, final UUID favId,
                                              final UUID featureId, final boolean on) {
        final PartFavorite live = liveFavorite(defId, favId);
        if (live == null) {
            return;
        }
        final List<UUID> next = new ArrayList<>(live.featureIds());
        if (on) {
            if (!next.contains(featureId)) {
                next.add(featureId);
            }
        } else {
            next.remove(featureId);
        }
        final CompoundTag data = new CompoundTag();
        data.put("features", PartNetworking.uuidList(next));
        PartNetworking.sendInstanceAction("favorite_set_features", defId, favId, "", data);
    }

    private static String shortId(final UUID id) {
        return id == null ? "?" : id.toString().substring(0, 8);
    }

    /** 左栏重建指纹：定义列表、选中项、收藏夹内容、当前编辑上下文与引用数。 */
    public static String signature() {
        final StringBuilder sb = new StringBuilder();
        sb.append(selectedDefinition).append('|').append(function)
                .append('|').append(lastStatus).append('|').append(lastStatusError)
                .append('|').append(ClientPartEditContext.current())
                .append('|').append(selectedFavorite).append('|').append(selectedFavoriteFor)
                .append('|').append(PartPlacement.signature());
        for (final PartDefinition def : PartClientState.definitions().values()) {
            sb.append('|').append(def.id()).append(':').append(def.name())
                    .append(':').append(PartClientState.referenceCount(def.id()));
            for (final PartFavorite fav : def.favorites()) {
                sb.append(':').append(fav.id()).append('=').append(fav.name()).append('[');
                for (final UUID f : fav.featureIds()) {
                    sb.append(f).append(',');
                }
                sb.append(']');
            }
            if (def.id().equals(selectedDefinition)) {
                sb.append("|solids:");
                for (final Solid solid : SolidClientState.ofPart(def.id())) {
                    sb.append(solid.id()).append(',');
                }
            }
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null) {
            final var dim = mc.level.dimension().location();
            final PartInstance active = ClientPartEditContext.activeInstance() == null ? null
                    : PartClientState.instance(dim, ClientPartEditContext.activeInstance());
            sb.append('|').append(active == null ? "-" : active.bodyId() + ":" + active.partId());
        }
        return sb.toString();
    }
}
