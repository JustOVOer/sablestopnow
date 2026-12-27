# 模型视图 GUI 资源化（Ore UI 风格）——设计与进度

> **本文件是本轮的唯一上下文锚点。** 下次会话（包括压缩后）先读本文件，再读代码。
> 当前状态：**资源化与六轮修正实现完成；`gradlew build`/`verify-all` 通过；等待最终实机验收。**
> 文档版本：v1.1（2026-12-12）。
> 目标：把整个 GUI 从“程序画矩形/渐变/圆角”迁移为“Ore UI-ify 风格贴图 + 九宫格拉伸”，**不改变交互逻辑**，窗口缩放/三栏避让逻辑保持不变。

---

## 0. 已确认决策（不要再问）

用户 2026-12-12 的答复，按编号固定：

| # | 决策 |
|---|---|
| **1B** | **整个 `gui.lib` 全站换皮**：模型视图、设置页、手杖相关弹层、动画/草图编辑器等所有使用 `client/gui/lib` 的界面一起迁移。 |
| **2A** | 配色按当前深普蓝：面板底 `#1A2168`、暗底 `#141B58`、按钮 `#232B78`、hover `#2E3AA8`、pressed `#111744`、边框 `#4A56A8`、强调 `#3A6FD8`、title 淡蓝 `#AFC0F2`、树根/tab 米白 `#E8E2D2`。 |
| **3A** | 三个栏都加淡蓝 title 条：左“编辑”、右“树状图”、顶“模型视图”，深蓝字。顶栏允许为 title 增高（**66 → 78px**）。 |
| **4A** | 只有**当前 tab** 用米白 + 向上箭头变体；未选中 tab 用普通蓝色按钮贴图，仍留在顶栏内。 |
| **5A** | 所有 `depth=0` 的物理结构根节点都用米白右箭头变体，左侧伸出右边栏 **5px**；右侧箭头是装饰、不参与点击；hover/选中各一档。 |
| **6** | 这个风格的按钮是立体的：**按下后视觉高度变化**（向下 1px、高度 -1px，模拟下沉），pressed 贴图用 normal 压暗 + 反转高光生成；**扫光保持现状**（仍是左→右刷过、保留确定绿/删除红/其它浅蓝的语义色）。 |
| **7A** | 草图图元按键改成**纯图标 + hover tooltip**；图标 20×20，白色线稿 + 淡蓝高光；共 7 个：选择、直线、矩形、圆、圆弧、贝塞尔、辅助线。 |
| **8A** | 资源包确认为 **MIT**。裁切/调色后的派生 PNG **随仓库提交**，在 `THIRD-PARTY-NOTICES.md` 与本文登记来源与 MIT 原文。 |

### 不变量（硬性）

1. **不改逻辑**：输入、命中、撤销、选择、布局、窗口缩放、三栏避让、折叠动画、tab 切换、树选择全部保持原行为。
2. **不改世界渲染**：草图/模型的世界空间渲染不受影响，只改 GUI 层。
3. **GUI 随窗口缩放**：`CollapsiblePanel.fraction(...)`、`UiLayer` dock/padding 保持原样。
4. **按钮命中矩形不变**：按下只改**绘制矩形**，不改 `x/y/w/h` 与 `hit()`。
5. **扫光不变**：`sweepClock`、`SWEEP_SECONDS`、`FADE_SECONDS`、`autoSweepColor()` 的语义保留（第二轮只把触发时机从按下改到抬起，见 §0.1）。
6. **贴图最近邻**：像素风不糊；所有缩放走九宫格，不整体拉伸小图。
7. **先用文档、再改代码**：任何设计变化先追加到本文件 §3/§4，再动代码。

---

## 0.1 第二轮修正（2026-12-12，用户 11 条）

用户逐条反馈，按原编号固定；实现完成一项就在右侧打勾。

| # | 要求 | 实现方式 | 状态 |
|---|---|---|---|
| 1 | hover 要变浅色，不要高亮外框 | 重新生成 `button_hover.png`：以 normal 为底，整体提亮，保留原深色边框，去掉 highlighted 的亮白外框。 | [x] |
| 2 | 切换式按键不要高亮，改成按下样式 | `Button.toggled` 与 `held` 共用 pressed 贴图与 `y+1 / h-1` 下沉；toggled 不再用 active 亮色。 | [x] |
| 3 | 边栏额外阴影去掉 | `Panel.render` 删除 `x+1,y+2` 的半透明阴影；贴图自带立体感。 | [x] |
| 4 | 扫光从按下触发改成抬起触发 | `mouseDown` 不再启动 sweep；`mouseUp` 在命中按钮内时启动 sweep。 | [x] |
| 5 | 米白按键更白 | `IVORY` 主色由 `#E8E2D2` 提到 `#F2EFE6`，hover 再亮一档。 | [x] |
| 6 | 草图辅助线模式开关改成切换式 | `constructionTool` 保持 `toggled`，自动走第 2 条的“按下”外观；并配切换图标。 | [x] |
| 7 | 草图图标用 1px 清晰线条，去毛刺 | 图标改为 20×20 原生绘制，1px 线宽、无阴影/无抗锯齿；`iconSource(20,20)`，按 20px 原尺寸画。 | [x] |
| 8 | 按键颜色稍亮，与背景区分 | 按钮主色提到 `#2C358C`（面板仍 `#1A2168`）；pressed `#111744`。 | [x] |
| 9 | 所有米白元素基于原 button；右箭头 45° 等腰直角三角形、无分隔线、保留立体；上箭头也 45° | 树根/tab 的米白底改为从 `button.png` 调色派生；右箭头用连续 45° 三角帽，删除竖分隔线；上箭头改成 45° 三角形。 | [x] |
| 10 | 开关类用资源包开关；打勾类用立体风格，勾选后中心绿色正方形 | `Checkbox` 增加 `Style.SWITCH/CHECK`；开关直接用 `icon/toggle_on/off.png`；打勾用 `widget/checkbox*.png`，先旋转 45° 再缩到 12×12。 | [x] |
| 11 | 全部记入文档，一项项对着改 | 本节 + §5 进度日志；每改一项更新状态。 | [x] |

### 0.2 第三轮修正（2026-12-12，用户补充）

| # | 要求 | 实现 |
|---|---|---|
| 12 | checkbox 贴图先旋转 45° 再转目标分辨率 | `gen_oreui_assets.py` 对 `widget/checkbox*.png` 旋转 45°、alpha 阈值、再 12×12；勾选后中心是绿色方块（旋转后的白色中心）。 |
| 13 | 数值滑动条使用 `slider_handle.png` / `slider_handle_highlighted.png` / `slider_highlighted.png` | `Slider` 使用 pack 的 200×20 `slider.png` 轨道与 8×20 手柄；hover/drag 切到 highlighted 变体（重新调色保证可见）。 |
| 14 | 米白贴图凹槽里箭头与本体同色，斜线要直，更白 | 树根 body/arrow 使用同一 ivory 色；内凹线延伸到箭头斜边；45° 三角；`IVORY` 提到 `#F2EFE6`。 |
| 15 | 草图辅助线/其他图元改成切换式 | `sketchToolButton` 再次点击同一工具回到 `SELECT`；`constructionTool` 同一布尔切换；toggled 走按下样式。 |
| 16 | 上边栏“功能触发点 / 模型动画 / 文字”动图用 1px 清晰线条重绘 | `feature_sheets()` 生成 18×18 × 24 帧、1px 线；`featureIconButton` 对这三项使用 18px 帧，其余仍是 36px。 |
| 17 | 树状图展开小箭头不要字母 V | 用 `chevron_down.png` / `chevron_right.png`（旋转 90° 的同一图形）。 |

### 0.3 第四轮修正（2026-12-12）

| # | 要求 | 实现 |
|---|---|---|
| 18 | 草图图元图标做成互斥切换，像动画模式选择 | 所有图元按钮 `toggled = session.tool()==value`；点另一个图元只保留一个按下，再点同一工具回到 `SELECT`。 |
| 19 | 辅助线绘制改成开关形式 | 从图元按钮行移出，改为 `Checkbox` + `Switch` 风格（`model.sketch.construction`）。 |
| 20 | 右侧树展开箭头更小，展开时旋转动画 | `TreeView.Chevron` 用 7×4 下箭头，按 `open` 进度在 -90°（收起）到 0°（展开）之间旋转。 |
| 21 | 左栏菜单进入/离开滑动 | `Widget.renderOffsetX` 只改绘制；左栏内容（body 的直接子元素）先向右滑出旧内容（130ms），重建后从左侧滑入新内容；面板/title/底部按钮不移动。 |
| 22 | 上边栏 tab 常驻左下角 | 顶栏改为 `dock` 布局：工具行 `TOP`，Tabs `BOTTOM`，宽度仍随窗口变化。 |
| 23 | 树箭头用均匀粗细的直线 | `TreeView.Chevron` 改用 `UiVector.line` 画两条抗锯齿线段（1px 均匀），随 open 进度旋转。 |
| 24 | 左栏滑动只动内容元素，不动整栏 | 左栏 body 的直接子元素写 `renderOffsetX`；面板、title、底部完成/取消固定不动。 |

### 0.3.1 上边栏 tab 3D 动图（2026-12-20，P5 期间）

| 项 | 要求/实现 |
|---|---|
| 需求 | NextStage 请注意 #1：上边栏 tab 动图画 3D，导出时 1px 线条，尺寸 36px；1px 指**屏幕像素**不是逻辑像素。 |
| 资源 | `tools/gen_tab_icons.py` 为 5 个 tab（零件/装配体/模型/视图/调试）生成 24 帧 × 36×36 横向 sprite sheet；3D 线框场景逐帧透视旋转；无抗锯齿、线宽 1px。 |
| 明暗两版 | `textures/gui/tab/<id>.png`（未选中蓝底亮线稿）与 `<id>_active.png`（选中米白底深色线稿）。 |
| 渲染 | `Tabs.Tab.iconSheet/iconSheetActive` + `Tabs.iconFrameIndex` 乒乓播放（与 `Button` 一致：悬停播放，移开显示最后一帧完成态）；`UiDraw.crisp` 最近邻；36px 帧绘制为 18 逻辑像素（GUI scale 2 下 = 36 屏幕像素，100% 1:1，1px 源线 = 1 屏幕像素）。 |
| 布局 | tab 行高 15→20，`TOP_H` 78→84；tab 宽度自动加图标宽度；未选中/选中 tab 图标随 active 切 sheet。 |
| 验证 | `gradlew build --offline` 成功；`verify-all` PASS（类型检查/GUI lint/outline/lang/mixin/PartDataCheck 307）；`tools/gen_tab_icons.py` 自带尺寸/透明/边距断言；实机视觉待用户回归。 |

### 0.3.2 实机反馈第一轮修复（2026-12-20，用户 #1/#4/#5）

| 项 | 要求/实现 |
|---|---|
| 零件/装配体功能键统一动图 | 上边栏零件 tab（新建零件/零件库/收藏夹/放置/退出编辑）与装配体 tab（配合/放置/实例/克隆/阵列/镜像）改用 `ModelUi.animatedFunctionButton`：与模型 tab 特征键同款 36×44 竖向键、18 逻辑像素图标、36×36×24 帧、悬停播放、`< >` 翻页。 |
| 新动图资源 | `tools/gen_function_icons.py` 生成 `textures/gui/function/*.png` 共 6 张 3D 线稿 sheet（part_new/part_library/part_favorites/part_exit/mate/instance_props）；放置入口已按第二轮反馈移回零件库，不再占用上边栏；克隆/阵列/镜像复用 feature 目录已有 24 帧 sheet。 |
| 独立功能入口 | 点击 tab 只切页并显示“请点击上方功能入口”；`PartUi.Function` / `AssemblyUi.Function` 保存当前功能，按键点击后才由左栏构建对应面板；库/收藏夹/新建/配合/实例/克隆/阵列/镜像拆分独立；`ModelUi.forceRefreshTop` 刷新选中态；右键/树入口显式设置功能。 |
| 树首子项刷新 | `TreeView.RowWidget.rebind` 同步缩进与 `chevron.visible`；`ModelUi` 记录 `TREE_WAS_LEAF`，叶节点第一次出现子项自动展开，修复创建首个特征后无展开键/需重进问题。 |
| 验证 | `gradlew build --offline` 成功；`verify-all` PASS（lang 1223/1223 未定义 0）；零件空间天空/原点轴/悬停高亮详见零件系统文档 §0.0 实机反馈修复节；待用户复测。 |

### 0.3.3 实机反馈第二轮修复（2026-12-20，用户 #1/#2/#3/#5）

| 项 | 要求/实现 |
|---|---|
| 上边栏按键命中区 | `PartUi` / `AssemblyUi` 的工具行容器 `prefH` 设为 44（按钮实际高度）；修复旧值 15 导致 `Container.hitTest` 只覆盖顶部图标区、文字区点击落到后面 Panel 的问题。 |
| 文字泛蓝/状态泄漏 | `LevelRendererPartSpaceMixin` 天空改用 `GameRenderer::getPositionShader`，天空后重置 `shaderColor`；finally 补做原版 `renderLevel` 结尾清理（depthMask(true)、disableBlend、defaultBlendFunc、FogRenderer.setupNoFog、shaderColor 白）。 |
| 退出世界恢复 | `ModelCamera.View` 快照（target/distance/yaw/pitch/roll）进入零件空间前保存、退出恢复；`ClientPartEditContext.leavePartSpace` 恢复视角并刷新顶栏/左栏/树。 |
| 放置入口归位 | 移除零件/装配体上边栏“放置”键及 `function/part_place.png`（function 动图 6 张，生成器同步）；放置保留在零件库/右键。 |
| 放置预览与坐标 | `PartPlacement.pickSurface` 改用 `ModelPick.BoxHit.baseHit()` 的体局部坐标（不再二次逆变换）；`PartPlacement.signature()` 去掉悬停/阻塞/状态瞬态字段，法线变化不再触发左栏重建动画；预览与落盘实例位置一致、可见可选。 |
| 验证 | `gradlew build --offline` 成功、`verify-all` PASS；详见零件系统文档 §0.0 第二轮修复节；待用户复测。 |


### 0.3.4 实机反馈第三轮修复（2026-12-26，用户 R3-1–R3-8）

| 项 | 要求/实现 |
|---|---|
| 配合元素/流程 | `GeomPick` 直接按 `Features` 重建面/棱/点拾取；`AssemblyMateUi` 改为先选两端再按 `AssemblyMateSolver.compatible` 在左栏列出可用类型，点类型后才显示距离/角度/反转；底部“完成”提交并关闭。 |
| 真实面高亮 | `AssemblyMateRenderer` 重写为真实重建面三角形半透明填充 + 边界线（颜色比模型悬停更深），结构面四角填充；不再绘制抽象线框（蓝色线框已移除）。 |
| 配合生效 | 服务端 `AssemblyMateService.apply/validateEndpoint` 增加日志与 `matchLoose` 创建时规范化；修复 `AssemblyMateUi.buildLeft` 捕获可变 `draftKind` 的重置后渲染 NPE；成功写回实例并广播。 |
| 零件拖动 | `ModelInput` 左键直接拖 `BoxPick` 命中的零件实例（Alt 兼容）；新增 `dragPreviewFor` 本地预测变换，`SketchRenderer` 即时显示，松手等服务端同步追平。 |
| 克隆/阵列/镜像预览 | `AssemblyUi.previewInstances()` 每帧按源选择+草稿参数用 `PartOperationMath` 算预览实例；`SketchRenderer` 半透明渲染；参数输入实时更新，创建后关闭面板显示真实结果。 |
| 完成/取消关闭左栏 | `ModelUi` 新增 `showLeftPanel/hideLeftPanel/leftPanelVisible`；零件/装配体各面板底部完成=保存并收起、取消=收起；模型特征工具（零件空间草图/拉伸/圆角等）不会被抢占；顶部功能键/树右键/`switchTab` 重新打开。 |
| 右键菜单悬停 | `MenuList.MenuRow.update` 改为每帧按屏幕矩形几何判断悬停并立即高亮（accentHover 背景 + 亮色左条 + 白字）；世界右键改走 `PartContextMenu.openWorld`。 |
| 验证 | `gradlew build --offline` BUILD SUCCESSFUL；`verify-all` VERIFY_ALL=PASS（lang zh/en=1231/1231 未定义 0、PART_DATA_CHECK 307/0、GUI spec 111/layout 3/lang 156）；详见零件系统文档 §0.0 第三轮修复节；待用户复测。 |

### 0.3.5 实机反馈第四轮修复（2026-12-26，用户 R4-1–R4-7）

| 项 | 要求/实现 |
|---|---|
| 配合描边 | `AssemblyMateRenderer.lineA` 改为 `SKETCH_GRID` 四边形粗带（宽度随相机距离 `max(0.045, dist*0.012)`），不再依赖 1px 的 GL 线宽；面填充透明度同步提高。 |
| 配合无效根因 | 服务端 `MateGeometryMath.candidates` 用异步 `Features.of` 首次得到空图 ⇒ 所有端点被拒；新增 `Features.ofNow` 同步构建/取缓存并在 MateGeometryMath 使用；服务端日志带 `[mate]` 与 candidates 数量。 |
| 创建按钮 | `AssemblyMateUi` 新增 `part.mate.create` 创建配合按钮（选类型后可用），提交保存并关闭功能界面；底部完成等效。 |
| 左栏关闭语义 | `ModelUi.hideLeftPanel` 不再隐藏左栏，只刷新基础页；所有完成/取消先重置功能为 `NONE`；不再整个左栏消失（用户 R4-4/R4-7 澄清）。 |
| 克隆/阵列/镜像视图选源 | `AssemblyUi.isSourcePickActive/toggleSourceFromView/selectedSourceIds`；`ModelInput` 左键松开未拖动时切换视图中实例的源；进入功能切工具为 NONE；`AssemblyMateRenderer` 对选中源实例淡橙填充+粗边、悬停实例淡黄高亮。 |
| 右键菜单按钮式高亮/按下 | `MenuList.MenuRow` 重写为与 `Button` 同一套贴图/悬停/按下/松开扫光与“松开在项内才触发”；新增 `UiRoot.hitWithPopups`，`Ui.handleMouse` 与 `ModelUi.pointerOverWidget/Panel` 认弹出层并正确派发松开。 |
| 验证 | `gradlew build --offline` BUILD SUCCESSFUL；`verify-all` VERIFY_ALL=PASS（lang zh/en=1236/1236 未定义 0、PART_DATA_CHECK 307/0、SKETCH_SOLVER 51/MODEL 2483/DATA 193、GUI spec 111/layout 3/lang 156）；详见零件系统文档 §0.0 第四轮修复节。 |

### 0.3.6 实机反馈第五轮修复（2026-12-26，用户 R5-1–R5-12）

| 项 | 要求/实现 |
|---|---|
| 拖动跟手 | `ModelInput` 实例拖动改为抓取点世界射线-平面求交，1:1 跟随光标；不再用固定的像素比例系数。 |
| 配合编号 | `AssemblyMate` 新增持久化 `number`，创建时按装配体递增、删除不回填；右树与右键菜单统一显示 `#N`。 |
| 面高亮 | 填充透明度提高；`MateGeometryMath.sourceFace` 同 feature 最近面兜底；`drawGeom` 平面回退也填充；配合点击优先级修正根因。 |
| 防穿透/去重高亮 | `GeomPick` 仅模型未命中才返回结构方块，并用 `BoxPick.nearest` 复核遮挡；配合选点期间抑制 `FeatureHover` 悬停高亮。 |
| 左栏精简 | `AssemblyMateUi` 移除左栏配合列表，统一由右树管理；选 0/1 端时也显示清空重选按钮。 |
| 右树右键/标题 | 新增 `PartContextMenu.openMate`（编辑、启停、定位、删除）；`MenuList.Entry.header` 使用无按钮底的纯文字标题。 |
| 创建动画 | 新增 `PartMotionAnimator`：提交配合前快照位姿，收到服务端新位姿后 0.45s 缓动渲染（位置+四元数）。 |
| 选结构流程 | `AssemblyMateUi.awaitingBody`：未选结构点配合后等待，点击模型/结构或右树选择结构自动清除红字并进入选元素。 |
| 点击优先级 | `GeomPick`：面/圆柱面 > 线/圆边 > 点；按住 Alt 反转优先级以选取线/圆边/点。 |
| 相切配合 | 新增 `AssemblyMateKind.TANGENT`，支持圆-圆（flip 内外切）、圆-线、圆-面、圆-圆柱、圆柱-圆柱、圆柱-线、圆柱-面；左栏自动出现“相切”。 |
| 验证 | `gradlew build --offline` BUILD SUCCESSFUL；`verify-all` VERIFY_ALL=PASS（lang zh/en=1240/1240 未定义 0、PART_DATA_CHECK 326/0、SKETCH_SOLVER 51/MODEL 2483/DATA 193、GUI spec 111/layout 3/lang 156）；详见零件系统文档 §0.0 第五轮修复节。 |

### 0.3.7 实机反馈第五轮补充修复（2026-12-27，R5-2/R5-3 + R5-13–R5-17）

| 项 | 要求/实现 |
|---|---|
| 编号双 `#` | `part.mate.tree_label` 改为 `%s · %s`；`displayName` 的编号已带 `#`，显示 `#1 · 重合`。 |
| 面高亮重做 | `AssemblyMateRenderer` 改由 `SketchRenderer` 在零件实体批次提交后调用，高亮改回与模型 `FeatureHover` 同款（`SKETCH_GRID` 填充 + `SKETCH_LINES_ON_TOP` 边界），解决面上高亮只出现在结构方块遮挡处与边缘异常。 |
| 冲突回滚 | `AssemblyMateService.apply/setEnabled` 冲突时回滚并广播；拖动忽略旧冲突项；服务器启动 `sanitizeAll` 清理旧过约束配合，避免锁死所有零件拖动。 |
| 配合半透明预览动画 | `AssemblyMateUi.updatePreview` 每帧推进预览：首次目标从原位缓动，左栏类型/参数/反转变化时从当前预览位姿缓动到新目标（0.35s ease-out）；预览实例 0.72 透明；点击创建后把终点 hold 到服务端同步到达，不再播放第二段动画。 |
| 应用修改按钮 | 编辑已有配合时左栏提交按钮改为“应用修改”，并移到参数/反转/提示之后。 |
| 右树悬停高亮元素 | `ModelUi.syncFeatureHover` 识别 `mate:`/`materef:` 行；`AssemblyMateRenderer` 高亮该配合的两个端点元素（面/棱/点/结构面），不再整件染色。 |
| 已有配合后再配配合 | `AssemblyMateSolver.solveFrom` 改为按约束分数选活动端（相连配合数 + 接地权重 50），优先移动约束更少的一侧；分数相同失败时逐个翻转 part-part 活动端重试；面-面距离移动原 anchor 时用等价投影；失败日志附两端端点描述。修复相切零件 `cc37e47d` 与锁死零件新建配合仍拉错侧的问题。 |
| 验证 | `gradlew build --offline` BUILD SUCCESSFUL；`verify-all` VERIFY_ALL=PASS（lang zh/en=1242/1242 未定义 0、PART_DATA_CHECK 337/0、SKETCH_SOLVER 51/MODEL 2483/DATA 193、GUI spec 111/layout 3/lang 156）；详见零件系统文档 §0.0 第五轮补充修复节。 |


### 0.3.8 实机反馈第六轮修复（2026-12-27，R6-1–R6-9）

| 项 | 要求/实现 |
|---|---|
| 草图基准板正视 | `SketchClient.click` 在 `CHOOSING_PLANE → EDITING` 后调用 `alignCameraTo` + `centerCameraOnSketch`，点击坐标轴三块基准板也自动正视。 |
| XYZ 轴标签 | `SketchRenderer.drawPartSpaceAxisLabels` 改为原生名字标签式 billboard（Y 轴取负、居中、字号 0.065），三轴末端清晰显示正立 X/Y/Z。 |
| 世界内零件特征线框预览 | `FeaturePreview` 支持 owner 为零件定义 id：找不到结构 id 时用 `renderBodyForPart` + `poseForRenderBody` 解析含实例变换的合成位姿；草图预览 `subPose` 同步改合成位姿；模型工具 owner 统一改用 `hit.partId()`。 |
| 零件库/收藏夹树状结构 | `PartUi` 新增展开状态与缩进节点：零件库“定义 → 功能按键”，收藏夹“定义 → 收藏夹 → 操作/特征勾选”。 |
| 镜像/阵列世界参考物 | `AssemblyUi` 新增 `RefPick` 拾取模式与按钮，世界点击平面/基准面（镜像）或线/棱（阵列方向），按实例变换换算到结构局部系；`ModelInput` 左键优先处理，Esc 取消。 |
| 零件镜像生效 | 装配体镜像轴模式平面改为“源组质心 + 轴 × 偏移”（默认偏移 1），不再过 plot 原点把实例反射到 -2e7；支持视图参考平面；模型级镜像 owner/合成位姿修正。 |
| 左栏动画仅在界面变化时播放 | `refreshLeftPanel` 只在 `menuChanged` 或旧菜单滑出结束后滑入，同菜单内容更新不播动画并归零偏移；`leftMenuKey` 收敛为面板身份（含 `PartUi/AssemblyUi.function()`，移除 selectedModel/配合高亮 id 等内部状态）。 |
| 配合距离/角度负数 | `AssemblyMateUi`/`AssemblyMateService` 允许负距离与负角度（角度 ±180）；`AssemblyMateSolver` 有符号距离/角度投影与残差；`PartDataCheck` 新增负值断言，共 347/0。 |
| 验证 | `gradlew build --offline` BUILD SUCCESSFUL；`verify-all` VERIFY_ALL=PASS（lang zh/en=1256/1256 未定义 0、PART_DATA_CHECK 347/0、SKETCH_SOLVER 51/MODEL 2483/DATA 193、GUI spec 111/layout 3/lang 156）；详见零件系统文档 R6 清单与 §0.0 第六轮修复节。 |

### 0.3.9 实机反馈第七轮修复（2026-12-27，R7-1–R7-5）

| 项 | 要求/实现 |
|---|---|
| 草图尺寸数字显示 | `SketchHud.sketchPose(owner)` 统一解析草图 owner 渲染位姿（零件空间恒等；世界内编辑用 `renderBodyForPart` + `poseForRenderBody` 合成位姿，含实例变换）；尺寸数字、角度文字、约束图标、原点轴、吸附/辅助线覆盖层、基准面编号投影全部改用该位姿。 |
| 左栏树样式统一 | `PartUi` 新增 `TreeRow`（与右侧 `TreeView` 同款：根行米白 `TREE_ROOT_*` 九宫格、子行纯文字+hover/select 底色、`chevron_small` 展开箭头、按深度缩进）；零件库/收藏夹树行改为 TreeRow，输入框/复选框保持原 GUI 库控件。 |
| 单自由度配合失败 | 相向面法线反向 + 零件旋转锁死时默认 flip 要求 180° 旋转导致冲突；`AssemblyMateUi.draftTargets` 与 `AssemblyMateService.apply` 默认失败时自动尝试反向 flip，服务端保存实际 flip；`PartDataCheck` 新增 1 自由度锁旋转场景，共 353/0。 |
| 视图点选零件右树高亮 | 新增 `ModelUi.selectInstanceFromView(instanceId)`：设置 `activeInstance`、同步当前定义、展开 `model:<body>` 与 `inst:<body>:<instance>` 并刷新右树/左栏；`ModelInput` 左键点选实例时调用。 |
| 世界内编辑草图正视 | `SketchClient.toWorldNormal` 改用 `poseForRenderBody(renderBodyForPart(body))` 合成位姿变换局部法线（含实例旋转/镜像），进入世界内草图正对该平面。 |
| 验证 | `gradlew build --offline` BUILD SUCCESSFUL；`verify-all` VERIFY_ALL=PASS（lang zh/en=1256/1256 未定义 0、PART_DATA_CHECK 353/0、SKETCH_SOLVER 51/MODEL 2483/DATA 193、GUI spec 111/layout 3/lang 156）；详见零件系统文档 R7 清单与 §0.0 第七轮修复节。 |

### 0.3.10 实机反馈第八轮修复（2026-12-27，R8-1）

| 项 | 要求/实现 |
|---|---|
| 动画系统选择模型 | P3 后动画 owner=partId，但新建动画入口仍传物理结构 body id，导致 `placedOfPart` 为空、模型组列表为空且点面选不中；`ModelUi.startAnimationTool` 新增 `resolveAnimationOwner()`（零件空间取 activeDefinition、世界取激活实例 partId、仅选结构根时按结构实例推断、旧数据回退 body id）；`AnimUi` 改走 `placedOfPart`/`ofPart`，`onModelClick` 用 `hit.partId()`（回退 `hit.body()`）比较 owner。 |
| 树/预览衔接 | `ModelUi.activateScopeFromKey` 正确解析 `anim:<action>:<body>:<instance>:<animId>` 并同步激活实例；`AnimRenderer.poseForPart` 零件空间返回恒等位姿、世界优先激活实例位姿。动画数据/运行期/网络/渲染/触发/红石/CC 原有逻辑保持不变。 |
| 按钮无反应补充修复 | `ModelUi.shortId` 改为 null 安全（日志里 `activeInstance` 为 null 不再抛 NPE 吞掉点击）；模型动画按键在零件编辑空间与世界模型模式均可点，世界里未选中零件时提示 `model.anim.no_body`（请先选择一个零件 / Select a part first），不再自动猜结构内首个零件。 |
| 验证 | `gradlew build --offline` BUILD SUCCESSFUL；`verify-all` VERIFY_ALL=PASS（lang zh/en=1256/1256 未定义 0、PART_DATA_CHECK 353/0、SKETCH_SOLVER 51/MODEL 2483/DATA 193、GUI spec 111/layout 3/lang 156）；详见零件系统文档 R8 清单与 §0.0 第八轮修复节。 |

### 0.3.11 P6 导入导出与蓝图 v2 界面（2026-12-27）

| 项 | 要求/实现 |
|---|---|
| 零件库导入树节点 | 零件库顶部新增可展开「导入零件定义」TreeRow；展开时请求服务端 `world/sablestopnow/parts/*.nbt` 文件列表，按文件名逐行 TreeRow 点击导入，并提供刷新项；目录提示/空列表提示/结果状态均使用左栏样式与中英文 key。 |
| 导出入口 | 定义操作树新增「导出定义」；定义右键菜单导出由 P6 占位改为可用，调用 `PartNetworking.exportDefinition`，服务端写文件后返回文件列表与结果提示（左栏状态 + 聊天提示）。 |
| 状态同步 | `PartClientState` 保存文件列表、最近消息/错误、最近导入定义 id 与 epoch；`PartUi.signature` 纳入这些状态触发左栏重建；导入成功后自动选中定义并收起文件列表。 |
| 蓝图 v2 | Photomancy/Toolgun 事件入口不变，`ModelBlueprintCodec` 内部升级 format=2（定义+实例+操作+配合、稳定 id/hash/副本、body 局部平移、v1 兼容）；见《蓝图模型兼容-设计与进度.md》。 |
| 验证 | `gradlew build --offline` BUILD SUCCESSFUL；`verify-all` VERIFY_ALL=PASS（lang zh/en=1267/1267 未定义 0、PART_DATA_CHECK 399/0、SKETCH_SOLVER 51/MODEL 2483/DATA 193、GUI spec 111/layout 3/lang 156）；详见零件系统文档 §0.0 P6 节。 |

### 0.4 第二轮配色补充

| 名称 | Hex | 说明 |
|---|---|---|
| button | `#2C358C` | 比面板亮，保证按钮从背景里跳出来 |
| buttonHover | `#3A4AB0` | 整体提亮，不再加亮白外框 |
| buttonPress | `#111744` | 按下/切换共用 |
| panel | `#1A2168` | 三栏底 |
| ivory | `#F2EFE6` | 树根/tab 的米白 |
| ivoryHover | `#FBFAF4` | 米白 hover |
| switchOn | `#4F9A3A` | 开关滑块（绿色） |
| checkGreen | `#57C86A` | 勾选框中心方块 |

### 0.5 第五轮修正（2026-12-12）

| # | 要求 | 实现 |
|---|---|---|
| 25 | 左栏滑入/滑出有“先滑入、抽搐弹出、再滑入”的抖动 | `tickRefresh` 改为**先处理到期重建、再 tick/应用偏移**，避免新内容先用 offset=0 画一帧；动画未收敛时不再叠加新动画。 |
| 26 | 展开箭头太模糊，直接上贴图 | 树箭头改回 `chevron_small.png`（7×4 原生贴图、最近邻、不缩放），仍随 `open` 进度旋转。 |
| 27 | 动画太慢 | 左栏滑出等待 130→80ms，`LEFT_SLIDE` 速度 18→30；树展开动画 15→22。 |
| 28 | 点“编辑”调出的菜单没有动画 | 新增 `leftPanelInitialized`，不再用 `lastLeftSignature==null` 判断首次构建；`forceRefreshLeft()` 清空指纹时仍会触发菜单滑入/滑出。 |




---

## 1. 资源包与许可

- 源文件：`OREUI风格界面设计/Ore_UI-ify_v1.1.zip`
- 用户展开目录：`OREUI风格界面设计/assets/minecraft/textures/gui/sprites/{icon,widget}/`
  （toggle/checkbox/slider 直接从该目录取）。
- `pack.mcmeta` 描述：`Imagined from Bedrock's OreUI (by Sodie)`
- 用户确认：**MIT 协议**。
- 本项目：MIT（`LICENSE.md`），兼容。
- 派生方式：读取 zip 内 PNG → 保留 alpha/立体高光 → 按 §2A 调色 → 输出到
  `src/main/resources/assets/sablestopnow/textures/gui/oreui/`。
- 生成脚本：`tools/gen_oreui_assets.py`（可重复生成；PNG 与脚本都入库）。
- 声明：`THIRD-PARTY-NOTICES.md` 增加 “Ore UI-ify” 一节，附 MIT 原文与版权归属。

### 1.1 关键素材

| 源素材 | 尺寸 | 用途 | 源 mcmeta |
|---|---|---|---|
| `widget/button.png` | 200×20 | 按钮 normal | `nine_slice border=4` |
| `widget/button_highlighted.png` | 200×20 | 按钮 hover | `border=4` |
| `widget/button_disabled.png` | 200×20 | 按钮 disabled | `border=4` |
| `widget/text_field.png` | 200×20 | 输入框 normal | `border 1/3/1/1` |
| `widget/text_field_highlighted.png` | 200×20 | 输入框 focused | 同上 |
| `widget/slider.png` | 200×20 | 滑条轨道 | `border=3` |
| `widget/slider_highlighted.png` | 200×20 | 滑条 hover 轨道 | 同上 |
| `widget/slider_handle.png` | 8×20 | 滑条手柄 | `border 2/2/2/3` |
| `widget/slider_handle_highlighted.png` | 8×20 | 滑条 hover 手柄 | 同上 |
| `widget/scroller.png` | 6×32 | 滚动条滑块 | 九宫格 |
| `icon/toggle_on.png` / `toggle_off.png` | 26×14 | 开关（原图直接用） | — |
| `widget/checkbox*.png` | 56×56 | 复选框（旋转 45° → 12×12） | — |
| `container/creative_inventory/tab_top_*` | 26×32 | tab 参考 | 直接缩放/裁切 |
| `popup/background.png` | 236×34 | 菜单/弹窗底 | `border=6` |
| `advancements/window.png` | 256×256 | 大弹窗参考 | — |
| 各 `icon/*.png` | 16×16 | 通用图标参考 | — |

包内**没有**、需要生成/重绘的：
- pressed 按钮（由 normal 压暗 + 高光反转）
- 米白右箭头树根行 / 上箭头 tab（3 个状态）
- 7 个草图图元图标
- 展开/收起、下拉箭头的小 chevron（若不复用现有程序线条）

---

## 2. 调色板与贴图映射

### 2.1 颜色（ARGB 取色基准）

| 名称 | Hex | 用途 |
|---|---|---|
| panel | `#1A2168` | 面板底 |
| panelDark | `#141B58` | 列表/输入框暗底 |
| panelLight | `#262E86` | 行 hover/浅底 |
| button | `#2C358C` | 按钮 normal（比面板亮一档） |
| buttonHover | `#3A4AB0` | 按钮 hover（整体提亮、无外框） |
| buttonPress | `#111744` | 按钮 pressed / 切换按下 |
| border | `#4A56A8` | 外框/弱边 |
| accent | `#3A6FD8` | 选中/强调 |
| title | `#AFC0F2` | 三栏 title 条 |
| titleText | `#101A4A` | title 条上的字 |
| ivory | `#F2EFE6` | 树根/tab |
| ivoryHover | `#FBFAF4` | 树根/tab hover |
| ivoryLine | `#A8A8A8` | 内凹线/灰边 |
| switchOn | `#4F9A3A` | 开关滑块（绿色） |
| checkGreen | `#57C86A` | 勾选框中心方块 |
| text | `#FFFFFF` | 正文 |
| textDim | `#B9C0EE` | 次要 |
| textOnIvory | `#1A1A1A` | 米白上的字 |

### 2.2 贴图生成规则

源贴图基本是中性灰。保留每个像素的相对明度做“明度 → 蓝色渐变映射”，而不是整个乘一个蓝色：

- 蓝色按钮：`L30→#111744`、`L49→#181E5C`、`L72→#232B78`、`L90→#2C378C`、`L109→#3A4AA8`、`L124→#4A56A8`、`L255→#DCE4FF`
- title 淡蓝：`L30→#7D8EC9`、`L49→#8FA0D8`、`L72→#AFC0F2`、`L90→#C2D0FA`、`L109→#D7E1FF`、`L255→#FFFFFF`
- 米白：`L30→#6E6A60`、`L49→#9A9588`、`L72→#C9C3B4`、`L90→#D8D2C3`、`L109→#E8E2D2`、`L124→#F2EDE0`、`L255→#FFFFFF`

其余 alpha 原样保留。pressed 从 normal 生成：下移 1px 的亮边压暗、整体再压一档。

### 2.3 九宫格

- 普通按钮/面板：`border=4`（源尺寸 200×20；高度不足时上下边各取 2/3，中心留 1px）。
- 小控件（12–14px 高）：**compact 变体** `border=2`，避免边框吃光中心。
- 输入框：`left=1, top=3, right=1, bottom=1`。
- 树根行：水平三段：左帽 3px、中间 tile、右箭头 10px；高度固定 12px。
- Tab：水平九宫格 + 单独的向上箭头 overlay；箭头不随宽度拉伸。
- 所有贴图设置 `setFilter(false,false)`（最近邻）。

---

## 3. 代码结构

新增/修改（逻辑不变，只改绘制）：

| 文件 | 改动 |
|---|---|
| `client/gui/lib/UiTextures.java` | **新增**：全部 `ResourceLocation`、状态枚举、九宫格边界常量。 |
| `client/gui/lib/UiDraw.java` | **新增** `nineSlice(...)`、`image(...)`、`texturedButton(...)`、`texturedPanel(...)`、`texturedTitle(...)`、`texturedTab(...)`、`texturedTreeRoot(...)`、`texturedInput(...)`、`texturedCheckbox(...)`、`texturedSlider(...)`、`texturedScrollbar(...)`、`texturedTooltip(...)`；保留旧方法作 fallback/程序线使用。 |
| `client/gui/lib/UiTheme.java` | 新增 `title`、`titleText`、`ivory`、`ivoryLine`、`textOnIvory` 等字段；保留旧颜色。 |
| `client/gui/lib/Button.java` | 按 `held/hover/toggled/enabled` 选贴图；按下绘制矩形 `y+1, h-1`，文字/图标同步下移 1px；扫光完全保持。 |
| `client/gui/lib/Panel.java` | 贴图底 + 淡蓝 title 条；`titleH` 保持 14。 |
| `client/gui/lib/CollapsiblePanel.java` | 折叠按钮改贴图按钮；面板本体沿用 Panel。 |
| `client/gui/lib/Tabs.java` | 底栏贴图；当前 tab 米白+上箭头；未选中蓝色；宽度/命中不变。 |
| `client/gui/lib/TreeView.java` | 树背景/滚动条贴图；`depth==0` 行画米白右箭头根行（左伸 5px，越过 scissor 先在树层画背景，再画行内容）。 |
| `client/gui/lib/TextField.java` | 输入框贴图 normal/focused；文字/光标坐标不变。 |
| `client/gui/lib/Checkbox.java` | `Style.CHECK`（打勾，pack checkbox 旋转 45° 后 12×12）与 `Style.SWITCH`（pack toggle_on/off 26×14）；默认 CHECK，开关类显式 `.switchStyle()`。 |
| `client/gui/lib/Slider.java` | pack `slider.png` 轨道 + `slider_handle.png` 手柄；hover/drag 切 highlighted 变体。 |
| `client/gui/lib/ScrollPane.java` | 滚动条 track/thumb 贴图。 |
| `client/gui/lib/MenuList.java`/`Dropdown.java`/`ComboBox.java` | 菜单/下拉底贴图；箭头用 `chevron_down.png`。 |
| `client/gui/lib/UiRoot.java` | tooltip 底贴图。 |
| `client/model/ModelUi.java` | 顶栏/左右栏改 title；草图图元按钮改 `icon` + `tooltip`；`TOP_H=78`；`layoutSidesBelowTop()` 继续用 `TOP_H`；草图工具点击再点同一切回 `SELECT`；trigger/animation/text 使用 18×18 1px 动图帧。 |
| `textures/gui/feature/{trigger,animation,text}.png` | 24 帧 18×18 sprite sheet，1px 线、无阴影。 |
| `tools/gen_oreui_assets.py` | 从 pack 裁切/旋转/调色/重绘；checkbox 旋转 45°、toggle 使用原图、slider 使用原图、树根/tab/图标/动图生成。 |

### 3.1 Button 状态机（不改逻辑）

```
enabled == false       -> button_disabled.png   (视觉 y, h)
held == true           -> button_pressed.png    (视觉 y+1, h-1)
toggled == true        -> button_active.png     (视觉 y, h)
hover > 0              -> normal + hover 贴图叠加 alpha
otherwise              -> button_normal.png
```

- 按下时**不**改 `x/y/w/h`，只改 `drawY = y + 1`、`drawH = h - 1`、文字 `ty + 1`。
- 按下时原 `y..y+1` 画一条深色“凹槽”贴图/1px 阴影，强化下沉感。
- 扫光用 `drawY/drawH` 作为裁剪/填充矩形，仍然从左到右、淡出、语义色不变。

### 3.2 树根行

- `TreeView.render` 在 `renderChildren` 之前，遍历 `rows` 中 `depth==0 && visible` 的行：
  - 背景从 `x - 5` 画到 `x + w + 3`，高度 `row.h`。
  - 用 `tree_root_normal/hover/selected.png` 水平 3 段绘制。
  - 只在该行完整位于树可视区内时画，避免上下溢出。
- `RowWidget.render` 对 `depth==0` 跳过自己的旧矩形底色；内容/箭头/点击不变。
- 右侧箭头是纹理的一部分，不注册命中。

### 3.3 Tab

- `Tabs` 底栏贴图；每个 tab 背景按 active/inactive 选贴图。
- active：米白 `tab_active.png` + `tab_arrow_up.png`（箭头在顶部，宽 7px，居中偏左），文字 `textOnIvory`。
- inactive：蓝色 compact 按钮贴图，文字 `textDim`。
- 选中指示条（旧 `accent` 底）删除，改由 active 贴图表意；hover 仍用轻微亮色覆盖。
- `tabW`/`padX`/点击矩形不变；箭头 overlay 不影响命中。

### 3.4 三栏 title

- `TOP_H = 78`（原 66 + 12）。
- 顶栏 Panel：`drawTitle=true`、`title("model.top.title")`，浅蓝 title 条。
- 左栏：`drawTitle=true`、`title("model.left.title")`；删掉 body 里重复的 `Label`（纯视觉去重）。
- 右栏：沿用 `title("model.tree.title")`，改浅蓝条。
- `layoutSidesBelowTop()`、HUD 的 `TOP_H + 6` 自动跟随；窗口缩放逻辑不变。

### 3.5 草图图元按钮

- `sketchToolButton(...)` 增加 `icon(UiTextures.sketchIcon(tool))`、`iconSize=20`，`tooltipKey` 指向现有/新增标签。
- 按钮不再显示文字，`buildToolRows` 按图标宽度装箱；点击/选中逻辑不变。
- 7 个图标：`sketch_select/line/rectangle/circle/arc/bezier/construction`，32×32 PNG，最近邻绘制到 20×20。
- 辅助线按钮（`constructionTool`）也走同一套图标。

---

## 4. 验收清单

### 4.1 资源/构建

- [ ] 生成脚本可重复运行，输出全部 PNG。
- [ ] 贴图全部在 `src/main/resources/assets/sablestopnow/textures/gui/oreui/`。
- [ ] `THIRD-PARTY-NOTICES.md` 有 Ore UI-ify / Sodie / MIT 原文。
- [ ] `gradlew build` 通过。
- [ ] `verify-all.ps1` 通过（GUI lint 不因新绘制报错）。

### 4.2 视觉/实机

- [ ] 按钮：normal / hover / pressed / disabled / active 五态可辨；按下有 1px 下沉；扫光仍左→右、文字变深、确定绿/删除红。
- [ ] 三栏：淡蓝 title 条、深蓝字；左“编辑”、右“树状图”、顶“模型视图”。
- [ ] tab：当前页米白上箭头，其它蓝色；切换/命中不变。
- [ ] 树根：米白右箭头、左侧伸出 5px、hover/选中变化；右侧箭头不抢点击。
- [ ] 输入框：normal/focused 贴图；光标、选区、滚动不变。
- [ ] 复选框/滑条/滚动条/下拉/菜单/tooltip：贴图正常。
- [ ] 草图图元：7 个纯图标、hover 出名称、选中高亮；点击工具行为不变。
- [ ] 窗口缩放：三栏比例、折叠、避让、tab/树命中都不变。
- [ ] 没有因为新增绘制触发 `GUI_LINT`/raw drawing 检查。

### 4.3 性能/边界

- [ ] 1920×1017（GUI scale 2）与 854×480 小窗口都正常。
- [ ] 高 GUI scale 下贴图不糊、不出现九宫格接缝。
- [ ] 折叠到 14px 窄条时 title/按钮不溢出。
- [ ] 树根行在滚动/展开动画时不闪、不被裁剪。

---

## 5. 进度日志

| 日期 | 提交 | 内容 | 验证 |
|---|---|---|---|
| 2026-12-12 | `1208e1d` | 文档：登记 1B/2A/3A/4A/5A/6/7A/8A、调色板、素材表、代码结构、验收清单 | 仅文档 |
| 2026-12-12 | `1208e1d` | 资源层：生成 Ore UI 调色贴图（按钮/面板/输入框/tab/树根/开关/checkbox/slider/滚动条/图标/三张动图） | `gen_oreui_assets.py` 可重复运行 |
| 2026-12-12 | `1208e1d` | 控件层：Button 五态+按下下沉+抬起扫光；Panel 去阴影；Tabs 米白上箭头；TreeView 根行/箭头；TextField/Checkbox/Slider/Menu/Dropdown/Tooltip 贴图化 | `gradlew build` 编译通过 |
| 2026-12-12 | `1208e1d` | 模型视图：三栏淡蓝 title、顶栏 78px、草图图元 20×20 1px 图标、工具切换式、trigger/animation/text 18×18 动图 | 实机截图检查（模型视图三栏/树/按钮/工具） |
| 2026-12-12 | 本轮提交 | 第四轮：图元互斥切换、辅助线开关、树箭头旋转动画、左栏滑出/滑入、tab 固定左下角 | `gradlew build` 成功；`verify-all` PASS |
| 2026-12-12 | 本轮提交 | 第五轮：树箭头改为 7×4 原生贴图；左栏滑动先重建再应用偏移，消除“抽搐弹出” | `gradlew build` 成功；`verify-all` PASS |
| 2026-12-12 | 本轮提交 | 第六轮：滑出 80ms/速度 30、树展开 22；`leftPanelInitialized` 修复“编辑菜单无动画” | `gradlew build` 成功；`verify-all` PASS |
| 2026-12-20 | 本轮提交 | 上边栏 tab 3D 动图：5 个 tab 各 2 套 36×36×24 帧线稿（亮/暗），悬停乒乓；`TOP_H=84`、tab 高 20；资源生成脚本 `tools/gen_tab_icons.py` | `gradlew build --offline` 成功；`verify-all` PASS |
| 2026-12-26 | 本轮提交 | 第五轮实机反馈 R5-1–R5-12：拖动 1:1、配合编号、面填充、防穿透、左栏精简、右树配合右键、纯文字菜单标题、配合创建动画、自动选结构、清空按钮、点击优先级、相切配合 | `gradlew build --offline` 成功；`verify-all` PASS（PART_DATA_CHECK 326/0） |
| 2026-12-27 | 本轮提交 | 第五轮补充：R5-2 编号双 # 修复、R5-3 面高亮改用模型 FeatureHover 同款渲染并修正绘制顺序、R5-13 冲突回滚与拖动恢复、R5-14 配合即时预览、R5-15 应用修改按钮、R5-16 右树悬停配合高亮零件 | `gradlew build --offline` 成功；`verify-all` PASS（lang 1242/1242、PART_DATA_CHECK 326/0） |
| 2026-12-27 | 本轮提交 | 第五轮补充 2：R5-14 预览改为半透明+缓动动画、创建后不再播第二段动画；R5-16 改为高亮配合元素；R5-17 求解器活动端按约束分数自适应（相切零件继续创建配合不再拉锁死侧）；失败日志补充端点描述 | `gradlew build --offline` 成功；`verify-all` PASS（PART_DATA_CHECK 337/0） |
| 2026-12-27 | 本轮提交 | 第六轮实机反馈 R6-1–R6-9：基准板草图自动正视、XYZ 轴标签正立、世界内编辑零件特征线框预览（合成位姿 + owner 修正）、零件库/收藏夹树状展开、装配体镜像/阵列世界参考物拾取、镜像默认平面过源组质心+偏移、左栏仅菜单变化播放滑入、配合距离/角度支持负数 | `gradlew build --offline` 成功；`verify-all` PASS（lang 1256/1256、PART_DATA_CHECK 347/0） |
| 2026-12-27 | 本轮提交 | 第七轮实机反馈 R7-1–R7-5：草图尺寸数字/约束图标/原点轴 HUD 改用合成位姿（R7-1）、左栏零件库/收藏夹树改用右侧树同款 TreeRow 样式（R7-2）、单自由度锁旋转时相向面配合自动反向对齐（R7-3）、视图点选零件设置激活实例并展开右树高亮（R7-4）、世界内编辑零件草图正视改用含实例变换的合成位姿（R7-5） | `gradlew build --offline` 成功；`verify-all` PASS（lang 1256/1256、PART_DATA_CHECK 353/0） |
| 2026-12-27 | 本轮提交 | 第八轮实机反馈 R8-1：动画编辑器与零件系统衔接（新建动画按零件定义 id 解析 owner、`AnimUi` 改用定义局部 `placedOfPart` 与 `hit.partId()` 选组、动画树行 key 解析激活实例、`AnimRenderer` 零件空间/激活实例位姿），保持动画原有定义级+实例级逻辑 | `gradlew build --offline` 成功；`verify-all` PASS（lang 1256/1256、PART_DATA_CHECK 353/0） |
| 2026-12-27 | 本轮提交 | 第八轮补充：模型动画按钮无反应（`shortId(null)` NPE）修复；世界模型模式也可点，未选零件时提示“请先选择一个零件”，不再自动猜首个零件 | `gradlew build --offline` 成功；`verify-all` PASS（lang 1256/1256、PART_DATA_CHECK 353/0） |
| 2026-12-27 | 本轮提交 | P6：零件定义服务端文件导入导出（零件库导入树/定义导出/右键导出/文件列表与冲突副本）；蓝图 v2（定义+实例+操作+新配合，稳定 id/hash/副本，body 局部坐标平移，v1 兼容） | `gradlew build --offline` 成功；`verify-all` PASS（lang 1267/1267、PART_DATA_CHECK 399/0） |

> 追加规则：每完成一步就加一行；不要删除旧行。

---

## 6. 交接提示

1. 先读 §0 决策和 §3 代码结构；不要重新问用户。
2. 资源生成脚本是唯一贴图来源；不要手改 PNG 后忘记脚本。
3. 逻辑改动是红线：只允许改 `render/measure` 和视觉字段；命中、布局、状态机不动。
4. 按钮的“按下下沉”只改绘制矩形，不改 `x/y/w/h`；扫光不要重写。
5. 树根行必须绕过 `TreeView` 的 scissor 先画背景，否则左伸 5px 会被裁掉。
6. 顶栏高度从 66→78→84（P5 tab 动图 18 逻辑像素 + 20px tab 行）后，检查 HUD/侧栏/小窗口避让。
