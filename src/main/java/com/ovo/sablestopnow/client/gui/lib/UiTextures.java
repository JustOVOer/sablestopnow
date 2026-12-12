package com.ovo.sablestopnow.client.gui.lib;

import net.minecraft.resources.ResourceLocation;

/**
 * 贴图资源的唯一清单。
 *
 * <p>贴图由 {@code tools/gen_oreui_assets.py} 从 Ore UI-ify（MIT, by Sodie）
 * 裁切/调色生成，路径固定为 {@code assets/sablestopnow/textures/gui/oreui/}。
 * 控件只引用这里的常量，避免路径散落。
 */
public final class UiTextures {

    private static final String ROOT = "textures/gui/oreui/";

    public static final ResourceLocation BUTTON_NORMAL = tex("button_normal");
    public static final ResourceLocation BUTTON_HOVER = tex("button_hover");
    public static final ResourceLocation BUTTON_PRESSED = tex("button_pressed");
    public static final ResourceLocation BUTTON_DISABLED = tex("button_disabled");
    public static final ResourceLocation BUTTON_ACTIVE = tex("button_active");

    public static final ResourceLocation PANEL = tex("panel");
    public static final ResourceLocation PANEL_DARK = tex("panel_dark");
    public static final ResourceLocation TITLE = tex("title");

    public static final ResourceLocation INPUT_NORMAL = tex("input_normal");
    public static final ResourceLocation INPUT_FOCUSED = tex("input_focused");

    public static final ResourceLocation TAB_ACTIVE = tex("tab_active");
    public static final ResourceLocation TAB_INACTIVE = tex("tab_inactive");
    public static final ResourceLocation TAB_ARROW_UP = tex("tab_arrow_up");

    public static final ResourceLocation TREE_ROOT = tex("tree_root_normal");
    public static final ResourceLocation TREE_ROOT_HOVER = tex("tree_root_hover");
    public static final ResourceLocation TREE_ROOT_SELECTED = tex("tree_root_selected");

    public static final ResourceLocation CHECKBOX_OFF = tex("checkbox_off");
    public static final ResourceLocation CHECKBOX_ON = tex("checkbox_on");
    public static final ResourceLocation CHECKBOX_HOVER = tex("checkbox_hover");
    public static final ResourceLocation CHECKBOX_ON_HOVER = tex("checkbox_on_hover");
    public static final ResourceLocation SWITCH_OFF = tex("switch_off");
    public static final ResourceLocation SWITCH_ON = tex("switch_on");

    public static final ResourceLocation SLIDER_TRACK = tex("slider_track");
    public static final ResourceLocation SLIDER_TRACK_HIGHLIGHTED = tex("slider_track_highlighted");
    public static final ResourceLocation SLIDER_FILL = tex("slider_fill");
    public static final ResourceLocation SLIDER_FILL_HIGHLIGHTED = tex("slider_fill_highlighted");
    public static final ResourceLocation SLIDER_HANDLE = tex("slider_handle");
    public static final ResourceLocation SLIDER_HANDLE_HIGHLIGHTED = tex("slider_handle_highlighted");
    public static final int SLIDER_W = 200;
    public static final int SLIDER_H = 20;
    public static final int SLIDER_BORDER = 3;
    public static final int SLIDER_HANDLE_W = 8;
    public static final int SLIDER_HANDLE_H = 20;

    public static final ResourceLocation SCROLL_TRACK = tex("scroll_track");
    public static final ResourceLocation SCROLL_THUMB = tex("scroll_thumb");

    public static final ResourceLocation CHEVRON_DOWN = tex("chevron_down");
    public static final ResourceLocation CHEVRON_UP = tex("chevron_up");
    public static final ResourceLocation CHEVRON_RIGHT = tex("chevron_right");
    public static final ResourceLocation CHEVRON_SMALL = tex("chevron_small");

    public static final ResourceLocation SKETCH_SELECT = tex("sketch_select");
    public static final ResourceLocation SKETCH_LINE = tex("sketch_line");
    public static final ResourceLocation SKETCH_RECTANGLE = tex("sketch_rectangle");
    public static final ResourceLocation SKETCH_CIRCLE = tex("sketch_circle");
    public static final ResourceLocation SKETCH_ARC = tex("sketch_arc");
    public static final ResourceLocation SKETCH_BEZIER = tex("sketch_bezier");
    public static final ResourceLocation SKETCH_CONSTRUCTION = tex("sketch_construction");

    // ---- 源贴图尺寸 / 九宫格边界 ----
    public static final int BUTTON_W = 200;
    public static final int BUTTON_H = 20;
    public static final int BUTTON_BORDER = 4;
    public static final int BUTTON_COMPACT_BORDER = 2;

    public static final int PANEL_BORDER = 4;
    public static final int TITLE_BORDER = 4;

    public static final int INPUT_W = 200;
    public static final int INPUT_H = 20;
    public static final int INPUT_LEFT = 1;
    public static final int INPUT_TOP = 3;
    public static final int INPUT_RIGHT = 1;
    public static final int INPUT_BOTTOM = 1;

    public static final int TAB_W = 64;
    public static final int TAB_H = 16;
    public static final int TAB_BORDER = 3;
    public static final int TAB_ARROW_W = 11;
    public static final int TAB_ARROW_H = 6;

    public static final int TREE_ROOT_W = 64;
    public static final int TREE_ROOT_H = 12;
    public static final int TREE_ROOT_LEFT = 4;
    public static final int TREE_ROOT_RIGHT = 14;
    public static final int TREE_ROOT_TOP = 2;
    public static final int TREE_ROOT_BOTTOM = 2;

    public static final int ICON_W = 20;
    public static final int ICON_H = 20;

    private UiTextures() {
    }

    private static ResourceLocation tex(final String name) {
        return ResourceLocation.fromNamespaceAndPath("sablestopnow", ROOT + name + ".png");
    }
}
