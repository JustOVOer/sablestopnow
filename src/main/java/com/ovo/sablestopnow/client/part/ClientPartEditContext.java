package com.ovo.sablestopnow.client.part;

import com.ovo.sablestopnow.client.model.ModelCamera;
import com.ovo.sablestopnow.client.model.ModelMode;
import com.ovo.sablestopnow.client.model.ModelUi;
import com.ovo.sablestopnow.part.EditContext;
import com.ovo.sablestopnow.part.PartClientState;
import com.ovo.sablestopnow.part.PartDefinition;
import com.ovo.sablestopnow.part.PartInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * P3 客户端编辑上下文管理器：包住 {@link EditContext}，负责 UI/相机/渲染的当前状态。
 *
 * <p>进入零件空间或世界内编辑都会先确保模型模式打开，再切换上下文；
 * 退出模型模式时自动回到普通世界。
 */
public final class ClientPartEditContext {

    private static EditContext current = EditContext.normal();

    /** 进入零件空间前的上下文（退出后恢复，§5.4）。 */
    private static EditContext previousBeforeSpace;
    /** 进入零件空间前的相机视角（退出时恢复，否则世界画面停在原点附近看不见结构）。 */
    private static ModelCamera.View previousBeforeSpaceView;

    /** 服务端在新建零件/实例后回的聚焦请求；定义/实例同步还没到时先挂起。 */
    private static EditContext pending;

    private ClientPartEditContext() {
    }

    public static EditContext current() {
        return current;
    }

    public static boolean isPartSpace() {
        return current.kind() == EditContext.Kind.PART_SPACE;
    }

    public static boolean isWorldInPlace() {
        return current.kind() == EditContext.Kind.WORLD_INPLACE;
    }

    public static boolean hasActiveInstance() {
        return current.activeInstance() != null;
    }

    @Nullable
    public static UUID activeDefinition() {
        return current.activeDefinition();
    }

    @Nullable
    public static UUID activeInstance() {
        return current.activeInstance();
    }

    @Nullable
    public static UUID activeBody() {
        return current.activeBody();
    }

    @Nullable
    public static UUID sketchOwner() {
        return current.sketchOwner();
    }

    public static void reset() {
        pending = null;
        previousBeforeSpace = null;
        previousBeforeSpaceView = null;
        current = EditContext.normal();
    }

    /** 普通世界里从树/世界选中实例：只记录激活实例，不切换模式。 */
    public static void setActiveInstance(final PartInstance instance) {
        if (instance == null) {
            current = EditContext.normal();
            return;
        }
        if (current.kind() == EditContext.Kind.PART_SPACE) {
            return;
        }
        current = EditContext.normalInstance(instance.partId(), instance.id(), instance.bodyId());
    }

    @Nullable
    public static PartInstance activeInstanceObject() {
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc == null ? null : mc.level;
        if (level == null || current.activeInstance() == null) {
            return null;
        }
        return PartClientState.instance(level.dimension().location(), current.activeInstance());
    }

    public static void enterPartSpace(final UUID definitionId) {
        if (definitionId == null) {
            return;
        }
        PartPlacement.resetSilent();
        AssemblyMateUi.resetSilent();
        if (!ModelMode.isOn()) {
            ModelMode.setOn(true);
        }
        if (current.kind() != EditContext.Kind.PART_SPACE) {
            previousBeforeSpace = current;
            previousBeforeSpaceView = ModelCamera.captureView();
        }
        current = EditContext.partSpace(definitionId);
        pending = null;
        ModelMode.setTool(com.ovo.sablestopnow.client.model.ModelTools.NONE);
        ModelMode.clearPicks();
        ModelCamera.focusPart(definitionId);
        ModelUi.refreshTreeNow();
        ModelUi.forceRefreshLeft();
    }

    public static void enterWorldInPlace(final UUID definitionId, final UUID instanceId,
                                         final UUID bodyId) {
        if (definitionId == null || instanceId == null || bodyId == null) {
            return;
        }
        PartPlacement.resetSilent();
        AssemblyMateUi.resetSilent();
        if (!ModelMode.isOn()) {
            ModelMode.setOn(true);
        }
        current = EditContext.worldInPlace(definitionId, instanceId, bodyId);
        pending = null;
        ModelMode.selectModel(bodyId);
        ModelCamera.focus(bodyId);
        ModelUi.refreshTreeNow();
        ModelUi.forceRefreshLeft();
    }

    public static void leavePartSpace() {
        if (current.kind() == EditContext.Kind.PART_SPACE) {
            final EditContext restore = previousBeforeSpace;
            final ModelCamera.View restoreView = previousBeforeSpaceView;
            previousBeforeSpace = null;
            previousBeforeSpaceView = null;
            current = restore == null ? EditContext.normal() : restore;
            if (current.activeBody() != null) {
                ModelMode.selectModel(current.activeBody());
            }
            // 恢复进入零件空间前的相机视角；没有快照时至少聚焦回选中的结构。
            if (restoreView != null) {
                ModelCamera.restoreView(restoreView);
            } else if (ModelMode.selectedModel() != null) {
                ModelCamera.focus(ModelMode.selectedModel());
            }
            ModelUi.refreshTreeNow();
            ModelUi.forceRefreshTop();
            ModelUi.forceRefreshLeft();
        }
    }

    /**
     * 服务端新建定义/实例后的聚焦。定义/实例还没同步到客户端时挂起，
     * 由 {@link #resolvePending()} 在下一次 UI tick 应用。
     */
    public static void requestFocus(final String mode, final UUID definitionId,
                                    final UUID instanceId, final UUID bodyId) {
        final EditContext next;
        if ("part_space".equals(mode)) {
            next = EditContext.partSpace(definitionId);
        } else if ("world_inplace".equals(mode)) {
            next = EditContext.worldInPlace(definitionId, instanceId, bodyId);
        } else {
            next = EditContext.normalInstance(definitionId, instanceId, bodyId);
        }
        pending = next;
        resolvePending();
    }

    public static void resolvePending() {
        if (pending == null) {
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        final Level level = mc == null ? null : mc.level;
        if (level == null || pending.activeDefinition() == null) {
            return;
        }
        final ResourceLocation dim = level.dimension().location();
        final PartDefinition definition = PartClientState.definition(pending.activeDefinition());
        if (definition == null) {
            return;
        }
        if (pending.kind() == EditContext.Kind.PART_SPACE) {
            final EditContext apply = pending;
            pending = null;
            enterPartSpace(apply.activeDefinition());
            return;
        }
        if (pending.activeInstance() == null
                || PartClientState.instance(dim, pending.activeInstance()) == null) {
            return;
        }
        final EditContext apply = pending;
        pending = null;
        if (apply.kind() == EditContext.Kind.WORLD_INPLACE) {
            enterWorldInPlace(apply.activeDefinition(), apply.activeInstance(), apply.activeBody());
        } else {
            current = EditContext.normalInstance(apply.activeDefinition(), apply.activeInstance(),
                    apply.activeBody());
            if (apply.activeBody() != null) {
                ModelMode.selectModel(apply.activeBody());
            }
            ModelUi.refreshTreeNow();
            ModelUi.forceRefreshLeft();
        }
    }
}
