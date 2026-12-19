package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.gui.lib.Button;
import com.ovo.sablestopnow.client.gui.lib.Container;
import com.ovo.sablestopnow.client.gui.lib.Label;
import com.ovo.sablestopnow.client.gui.lib.Layouts;
import com.ovo.sablestopnow.client.gui.lib.Separator;
import com.ovo.sablestopnow.client.gui.lib.TextField;
import com.ovo.sablestopnow.client.gui.lib.Widget;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.model.ModelUi;
import com.ovo.sablestopnow.part.EditContext;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.part.PartInstance;
import com.ovo.sablestopnow.part.PartInstanceData;
import com.ovo.sablestopnow.part.PartNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * 零件 tab / 零件库 / 新建零件（P3）。
 *
 * <p>零件库与定义数据全局共享；本类只负责浏览与发起服务端 CRUD。
 */
public final class PartUi {

    private static UUID selectedDefinition;
    private static boolean libraryOpen = true;
    private static String draftName = "";
    private static String renameDraft = "";
    private static UUID renameDraftFor;
    private static String lastStatus = "";
    private static boolean lastStatusError;

    private PartUi() {
    }

    public static void selectDefinition(final UUID id) {
        selectedDefinition = id;
        renameDraftFor = null;
    }

    public static UUID selectedDefinition() {
        return selectedDefinition;
    }

    public static void setStatus(final String key, final boolean error) {
        lastStatus = key;
        lastStatusError = error;
    }

    public static void buildTop(final Container row) {
        row.add(new Button(Component.translatable("part.top.new"), () -> {
            libraryOpen = true;
            ModelUi.forceRefreshLeft();
        }).tooltipKey("part.new.hint").width(Widget.FILL));
        row.add(new Button(Component.translatable("part.top.library"), () -> {
            libraryOpen = !libraryOpen;
            ModelUi.forceRefreshLeft();
        }).width(Widget.FILL));
        if (ClientPartEditContext.current().kind() != EditContext.Kind.NORMAL_WORLD) {
            row.add(new Button(Component.translatable("part.top.exit"), () -> {
                exitEditingContext();
                ModelUi.forceRefreshLeft();
            }).width(Widget.FILL));
        }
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
        ModelUi.forceRefreshLeft();
    }

    public static void buildLeft(final Container body) {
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
            body.add(new Button(Component.translatable("part.context.exit"), () -> {
                exitEditingContext();
            }).width(Widget.FILL));
        }
        body.add(new Separator());

        // ---- 新建零件 ----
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

        // ---- 零件库 ----
        body.add(new Separator());
        body.add(new Label(Component.translatable("part.library.title")).color(0xFF8FA0D8));
        if (!libraryOpen) {
            body.add(new Button(Component.translatable("part.library.open"), () -> {
                libraryOpen = true;
                ModelUi.forceRefreshLeft();
            }).width(Widget.FILL));
        } else {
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
                final int refs = PartClientState.referenceCount(definition.id());
                final boolean selected = definition.id().equals(selectedDefinition);
                final Button row = new Button(Component.literal(
                        (selected ? "▶ " : "") + definition.name()
                                + Component.translatable("part.library.count", refs).getString()),
                        () -> {
                            selectDefinition(definition.id());
                            ModelUi.forceRefreshLeft();
                        });
                row.prefW = Widget.FILL;
                body.add(row);
                if (selected) {
                    buildSelected(body, definition, level);
                }
            }
        }
        if (!lastStatus.isEmpty()) {
            body.add(new Label(Component.translatable(lastStatus))
                    .color(lastStatusError ? 0xFFFF6655 : 0xFF88DD99));
        }
    }

    private static void buildSelected(final Container body, final PartDefinition definition,
                                      final Level level) {
        final UUID id = definition.id();
        final UUID activeInstance = ClientPartEditContext.activeInstance();
        final boolean isActive = activeInstance != null
                && isInstanceOf(id, activeInstance);
        body.add(new Label(Component.translatable("part.library.selected", definition.name()))
                .color(0xFFCFD8FF));
        if (renameDraftFor == null || !renameDraftFor.equals(id)) {
            renameDraftFor = id;
            renameDraft = definition.name();
        }
        final TextField rename = new TextField(renameDraft);
        rename.maxLength(64);
        rename.placeholder("part.library.rename_placeholder");
        rename.changed(value -> renameDraft = value);
        body.add(rename);
        body.add(new Button(Component.translatable("part.library.rename"), () -> {
            final String value = renameDraft == null ? "" : renameDraft.trim();
            if (!value.isEmpty()) {
                PartNetworking.sendAction("rename", id, PartNetworking.ZERO, value, null);
                setStatus("part.library.renamed", false);
            }
            ModelUi.forceRefreshLeft();
        }).width(Widget.FILL));
        body.add(new Button(Component.translatable("part.library.copy"), () -> {
            PartNetworking.sendAction("copy", id, UUID.randomUUID(), "", null);
            setStatus("part.library.copied", false);
            ModelUi.forceRefreshLeft();
        }).width(Widget.FILL));
        body.add(new Button(Component.translatable("part.library.enter_space"), () -> {
            ClientPartEditContext.enterPartSpace(id);
        }).width(Widget.FILL));
        body.add(new Button(Component.translatable(isActive
                ? "part.library.edit_in_world" : "part.library.create_instance"), () -> {
            final Level lv = Minecraft.getInstance().level;
            if (lv == null) {
                return;
            }
            if (isActive) {
                final PartInstance instance = PartClientState.instance(
                        lv.dimension().location(), activeInstance);
                if (instance != null) {
                    ClientPartEditContext.enterWorldInPlace(id, instance.id(), instance.bodyId());
                    return;
                }
            }
            final UUID bodyId = ModelMode.selectedModel();
            if (bodyId == null) {
                setStatus("part.library.no_active_instance", true);
                ModelUi.forceRefreshLeft();
                return;
            }
            PartNetworking.sendAction("create_instance", id, PartNetworking.ZERO,
                    definition.name(), bodyId);
            setStatus("part.library.instance_requested", false);
            ModelUi.forceRefreshLeft();
        }).width(Widget.FILL));
        final int refs = PartClientState.referenceCount(id);
        if (refs > 0) {
            body.add(new Label(Component.translatable("part.library.referenced", refs))
                    .color(0xFFFFCC55));
            int shown = 0;
            for (final PartClientState.InstanceRef ref : PartClientState.instanceRefsOfPart(id)) {
                if (shown++ >= 6) {
                    break;
                }
                body.add(new Label(Component.literal("· " + ref.instance().name()
                        + " @ " + shortId(ref.instance().bodyId())
                        + " [" + ref.dimension().toString() + "]"))
                        .color(0xFFB9C0EE));
            }
            body.add(new Button(Component.translatable("part.library.delete"), () -> {
                setStatus("part.library.delete_blocked", true);
                ModelUi.forceRefreshLeft();
            }).width(Widget.FILL));
        } else {
            body.add(new Button(Component.translatable("part.library.delete"), () -> {
                PartNetworking.sendAction("delete", id, PartNetworking.ZERO, "", null);
                setStatus("part.library.delete_requested", false);
                ModelUi.forceRefreshLeft();
            }).width(Widget.FILL));
        }
    }

    private static boolean isInstanceOf(final UUID definitionId, final UUID instanceId) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null || instanceId == null) {
            return false;
        }
        final PartInstance instance = PartClientState.instance(
                mc.level.dimension().location(), instanceId);
        return instance != null && instance.partId().equals(definitionId);
    }

    private static String shortId(final UUID id) {
        return id == null ? "?" : id.toString().substring(0, 8);
    }

    /** 左栏重建指纹：定义列表、选中项、当前编辑上下文与引用数。 */
    public static String signature() {
        final StringBuilder sb = new StringBuilder();
        sb.append(selectedDefinition).append('|').append(libraryOpen)
                .append('|').append(lastStatus).append('|').append(lastStatusError)
                .append('|').append(ClientPartEditContext.current());
        for (final PartDefinition def : PartClientState.definitions().values()) {
            sb.append('|').append(def.id()).append(':').append(def.name())
                    .append(':').append(PartClientState.referenceCount(def.id()));
        }
        final Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.level != null) {
            final ResourceLocation dim = mc.level.dimension().location();
            final PartInstance active = ClientPartEditContext.activeInstance() == null ? null
                    : PartClientState.instance(dim, ClientPartEditContext.activeInstance());
            sb.append('|').append(active == null ? "-" : active.bodyId() + ":" + active.partId());
        }
        return sb.toString();
    }
}
