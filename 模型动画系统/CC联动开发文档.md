# ComputerCraft 联动 · 开发文档

> 状态：**v0.4 统一外设 + 自绘屏幕 + CC 注册名 + 结构自动绑定已实现，编译通过，待实机验证**
> 目标版本：Minecraft 1.21.1 / NeoForge 21.1.248 / CC: Tweaked **1.120.2（可选）**
> 说明：1.122.0 要求 NeoForge 21.1.265+，而本整合包固定在 21.1.248，因此编译/测试用
> 1.120.2。我们只用 `IPeripheral` / `PeripheralCapability` / `LuaFunction` 等稳定 API，
> 不依赖 1.122 才有的 `BlockPeripheral`；以后升级 CC 只需复核接口。
> 关联文档：`模型动画系统/设计文档.md`（动画/文字本体）
> **玩家/脚本使用说明见：[CC外设使用文档.md](CC外设使用文档.md)**（API、示例、CC任意模式、排错）
> 本文是 CC 联动的**唯一实施基准**：接口、数据、阶段、验收都以这里为准。

---

## 0. 结论与范围

| 能力 | 结论 | 说明 |
| --- | --- | --- |
| CC 触发动画（脉冲/切换/模拟/CC任意） | 做 | 服务端权威，外设方法直接调 `AnimationService` |
| 动画状态作为 CC 输入 | 做 | `getState/getOutput` + `anim_state` 事件 |
| 文字/图形屏幕 | 做（自绘，不用 CC monitor） | 由本模组提供画布数据与 3D 渲染 |
| 动画与屏幕同一外设 | 做 | 一个方块、一个 `IPeripheral`、一套 API |
| CC 是硬依赖 | **不做** | 没有 CC 时本模组完整运行；只有 CC 能力不注册 |
| 多块 monitor / 触摸 / 完整终端协议 | 不做 | 第一版单屏幕，不模拟 CC monitor |
| CC 电脑放进 Sable 子结构 | 暂不做 | 终端放世界，绑定 body；避免坐标/能力未验证 |

### 0.1 本轮确定的语义

1. **统一外设**：新增 `sablestopnow:control_terminal`（控制终端）。一个方块实体、
   一个 `IPeripheral`，同时暴露动画控制与画布绘制。不再拆 `animation_terminal`
   和 `text_screen` 两个方块。
2. **CC 可选**：`compileOnly` 编译；运行时用 `ModList.isLoaded("computercraft")`
   判断，只有装了 CC 才注册 `PeripheralCapability`。所有 CC 类型隔离在
   `compat/computercraft` 包，未装 CC 时不加载。
3. **屏幕由我们渲染**：屏幕不是 CC 的 `Terminal`/`TermMethods`，而是
   `Solid.Shape.Text` 上新加的可选 `Screen` 数据。CC 通过外设方法往 `Screen`
   里追加图元，客户端按 3D 平面渲染。这样支持任意位置、任意颜色、任意大小、
   横/竖排版、长方形/单点/线段，以及图元对文字的**覆盖/擦除**。
4. **屏幕跟随动画**：屏幕数据挂在文字特征上，沿用
   `AnimationClientState.attachedMatrixForText(solid)`，随所属连通分量的动画移动。
5. **兼容旧文字**：`Shape.Text.screen == null` 时保持现有纯文字渲染；
   只有 CC 绑定并写入后才有 `Screen`。文字编辑器会保留 `screen` 字段，不会因为
   改文字把它清掉。

---

## 1. 环境与依赖（可选 CC）

### 1.1 版本

- 1.21.1 NeoForge 最新 CC 是 **1.122.0**（2026-11-19，beta），但它要求
  NeoForge **21.1.265+**；本整合包固定在 21.1.248，直接装会启动失败。
- **实际锁定 1.120.2**（alpha，要求 NeoForge 21.1.9+）。外设只实现
  `IPeripheral` / `PeripheralCapability` / `LuaFunction` / `AttachedComputerSet`，
  这些在 1.120.2 已稳定，不依赖 1.122 才有的 `BlockPeripheral`。
- 以后升级 CC 或 NeoForge 时，先核对 `PeripheralCapability` 与 `LuaFunction`
  的签名；外设包是隔离的，升级不会影响主模组启动。

### 1.2 依赖方式

```groovy
// build.gradle
compileOnly files('lib/cc-tweaked-1.21.1-forge-1.120.2.jar')
// 不 implementation / 不 jarJar：正式产物里不能带 CC
```

- `lib/cc-tweaked-1.21.1-forge-1.120.2.jar` 只用于编译。
- `run/mods/` 放同一 jar，仅开发环境运行；正式包不包含。
- `neoforge.mods.toml` 增加 **optional** 依赖：

```toml
[[dependencies.sablestopnow]]
modId = "computercraft"
type = "optional"
versionRange = "[1.120.2,)"
ordering = "AFTER"
side = "BOTH"
```

### 1.3 无 CC 时的安全降级

- 方块、物品、方块实体、画布数据**始终注册**；没有 CC 也能放置、右键绑定、
  甚至通过命令/后续 UI 使用画布（只是没有 Lua 入口）。
- 主类只在 `ModList.get().isLoaded("computercraft")` 为真时调用
  `CCIntegration.register(modEventBus)`；该调用指向独立类，JVM 不会在分支外
  提前解析 `dan200.*`。
- `CCIntegration` 内的 `RegisterCapabilitiesEvent` 监听器只在 CC 存在时注册。
- 客户端/服务端都没有 `dan200` 类被无条件加载。

### 1.4 关键 API 事实（源码核对）

- `IPeripheral` 抽象方法只有 `getType()` / `equals(IPeripheral)`；方法用
  `@LuaFunction` 标注。
- 所有接触世界/动画服务的方法必须 `@LuaFunction(mainThread = true)`。
- NeoForge 注册：
  ```java
  event.registerBlockEntity(PeripheralCapability.get(),
      ModTerminal.BLOCK_ENTITY.get(),
      (be, side) -> be == null ? null : CCIntegration.peripheral(be));
  ```
- `AttachedComputerSet` 用于线程安全地记录 attach 的电脑。
- 不使用 `TermMethods`/`Terminal`（内部 API，且我们的画布不是终端协议）。

参考：
- [IPeripheral](https://tweaked.cc/mc-1.21.x/javadoc/dan200/computercraft/api/peripheral/IPeripheral.html)
- [LuaFunction](https://tweaked.cc/mc-1.21.x/javadoc/dan200/computercraft/api/lua/LuaFunction.html)
- [CC: Tweaked 1.120.2 源码](https://github.com/cc-tweaked/CC-Tweaked/tree/v1.21.1-1.120.2)

---

## 2. 总体架构

```
CC 电脑（服务端 Lua）
   │ peripheral.call(...)
   ▼
ControlTerminalBlockEntity（控制终端）
   ├─ body UUID          —— 绑定一个 Sable 子结构
   ├─ screenId UUID      —— 绑定该结构上的一个 Shape.Text
   ├─ Screen 工作副本    —— 画布图元，改动后每 tick 落盘/同步
   ├─ Animation API      —— list/get/pulse/toggle/setAnalog/setState
   └─ Canvas API         —— clear/text/rect/point/line/getSize
        │
        ▼
SolidData（服务端权威）→ SolidNetworking 全量/增量同步
        │
        ▼
SketchRenderer.drawTextFeatures（3D 平面，双层、跟随动画）
```

- **服务端权威**：CC 方法都在主服务端线程执行；画布改动先写 BE 工作副本，
  BE tick 合并后写 `SolidData` 并 `SolidNetworking.broadcast(level)`。
- **不新增 CC 专用网络包**：复用现有实体同步；第一版画布图元上限 1024，
  单次全量同步可接受。若实测网络压力大，再改为独立 `ScreenSyncPayload`。
- **终端放世界**：不要求在 Sable 子结构内；绑定 body 后所有几何通过
  `logicalPose` 投影。

---

## 3. 控制终端方块

### 3.1 注册

| 项 | 值 |
| --- | --- |
| block id | `sablestopnow:control_terminal` |
| block entity | `ControlTerminalBlockEntity` |
| item | `BlockItem`，创造模式物品栏可获取 |
| 外设类型 | `sable_terminal`，additional type `anim_terminal` |
| 硬度/抗性 | 2.0 / 6.0，需镐 |
| 模型 | 单方块 `cube_all`，贴图 `sablestopnow:block/control_terminal` |

### 3.2 绑定流程

第一版不依赖复杂 GUI：

1. 放置终端。
2. **右键**：若未绑定 body，自动绑定 64 格内最近的 Sable 子结构；
   若已绑定 body 但未绑定屏幕，自动绑定该 body 上距离最近的一个文字特征。
   **如果终端本身就在物理结构上（方块坐标落在 Sable plot 网格内），
   tick 会默认绑定它所在的 body**，优先于“最近结构”；世界里的普通方块不会误绑。
   绑定 body 后，若还没有屏幕，tick / 第一次 `getSize()` 会自动绑定该 body 上最近的
   文字特征；CC 脚本不需要先手动 `bindScreen`。多屏幕时仍可用 `bindScreen` 显式覆盖。
3. **Shift + 右键**：清空 body/screen 绑定。
4. CC 也可显式绑定：
   - `bindBody(id)`：UUID 或 `"nearest"`；
   - `bindScreen(id)`：屏幕 UUID、该 body 上的序号，或 `"nearest"`。
5. 聊天栏给出绑定结果；CC 可用 `status()` 查询。

> 终端绑定的是 body UUID；body 移动/旋转/缩放后仍绑定，距离每 tick 现算。

### 3.3 方块实体数据

```text
body: UUID?           -- 绑定的 Sable body
screenId: UUID?       -- 绑定的 Shape.Text
owner: UUID?          -- 放置者（第一版只记录，写权限默认 owner-only）
screen: Screen?       -- 画布工作副本（NBT 持久化，防崩档丢失未 flush 内容）
```

- `screen` 工作副本在 `loadAdditional` 时恢复；`flush` 后与 `SolidData` 一致。
- 破坏终端不删除它绑定的文字特征（屏幕数据留在 `SolidData`）。

---

## 4. 画布数据模型（由本模组提供）

### 4.1 为什么不用 CC monitor

- CC `monitor` 是字符终端，只有 16 色、字符格、`write/clear`；不能任意位置、
  任意大小、任意颜色，也不能画自由图形。
- 我们的屏幕直接渲染在 3D 模型平面上，需要跟随动画、双层防 z-fighting，
  这些 CC monitor 协议都不提供。
- 因此 `Screen` 是本模组自己的数据，CC 只是它的一个写入端。

### 4.2 虚拟坐标

- 画布使用**虚拟像素**坐标，原点 `(0,0)` 在屏幕左上角，`x` 向右、`y` 向下。
- 默认高度 `32`；宽度按屏幕物理宽高比计算：
  ```
  width  = clamp(round(32 * w / h), 8, 256)
  height = 32
  ```
  这样像素近似正方形，文字不会被拉伸。
- 所有图元坐标/尺寸单位都是虚拟像素；范围外的图元会被裁剪到画布。
- `getSize()` 返回 `{ width, height }`。

### 4.3 图元（`Screen.Op`）

全部是**不可变 record**，按追加顺序渲染，后画的覆盖先画的：

| 类型 | 字段 | 说明 |
| --- | --- | --- |
| `TextOp` | `x, y, text, argb, size, vertical` | 文字；`size` 为行高（虚拟像素）；`vertical=false` 横排，`true` 竖排 |
| `RectOp` | `x, y, w, h, argb, mode` | 实心长方形 |
| `PointOp` | `x, y, size, argb, mode` | 单点（方形像素） |
| `LineOp` | `x1, y1, x2, y2, argb, thickness, mode` | 线段（带宽度） |

**颜色**：`argb` 32 位；CC 传 `0xRRGGBB` 时自动补 `0xFF000000`。
**模式**：
- `over`（或 `add` 的别名）：正常覆盖；
- `sub`：**擦除**。因为不引入离屏 framebuffer，第一版擦除 = 用画布背景色
  重绘该图元。屏幕背景**默认透明**（0x00000000）；要擦除时先
  `clear(0xFFFFFFFF)`/`clear(0xFF101018)` 给不透明背景，再使用 `sub`。
  `clear(0)` 明确保持透明；非 0 的 `0xRRGGBB` 自动补 alpha。

> 这是第一版明确的取舍：真正的逐像素离屏合成需要 framebuffer/纹理回读，
> 会显著增加渲染复杂度和性能风险。`over + sub` 已能满足“文字上叠加/挖空”
> 的常见用法。默认透明；HUD 示例默认也透明，需要底板时显式 clear 深色。

### 4.4 文字排版

- 横排：`x,y` 是文字左上角；`\n` 换行；行高 = `size`。
- 竖排：每个 Unicode 码点占一行，向下排列；列宽按该字符实际宽度。
- `size` 缺省 8；范围 `1..256`。
- 颜色缺省白色；文字透明 alpha 为 0 时按不透明处理（避免“传 RGB 看不见”）。

### 4.5 数据上限

- 画布 `8 ≤ width ≤ 256`，`8 ≤ height ≤ 256`。
- 图元最多 **1024** 条；超出返回 false。
- 单条文字最多 4096 字符。
- 顺序保留；不支持 z-index/图层，后画即在上。

### 4.6 NBT

`Shape.Text` 末尾新增 `Screen screen`：

```text
screen: {
  w, h, bg,
  ops: [
    { type:"text", x, y, text, argb, size, vertical },
    { type:"rect", x, y, w, h, argb, mode },
    { type:"point", x, y, size, argb, mode },
    { type:"line", x1, y1, x2, y2, argb, thickness, mode }
  ]
}
```

- `screen` 缺失 = 旧文字，按原样渲染。
- `Shape.Text` 的现有字段（平面、w/h、text、argb、scale、rotation、源面）不变。
- 新增可选 `ccName`：文字在 CC 外设里的注册名，空 = 自动 `screen_<index>`。
- `SolidData.writeSolid/readSolid` 负责读写；网络全量同步天然复用。
- 文字编辑器修改内容/颜色/缩放/旋转时，必须保留 `t.screen()`/`t.ccName()`。
- **文字左栏编辑统一入口**：右侧树不再单独挂「编辑文字…」行；
  文字特征和其他特征一样只使用统一的「编辑」子行，进入后复用文字落下后的
  左栏编辑器（内容/颜色/缩放/旋转/CC 注册名）。
  旧 `TextNoteEditScreen` 只保留给旧的草图文字，不再用于 `Shape.Text` 特征。
- 动画记录同样新增 `ccName`：空 = 自动 `anim_<nameNo>`，NBT/网络一起走。

---

## 5. 屏幕渲染（客户端）

### 5.1 渲染位置

沿用 `SketchRenderer.drawTextFeatures`：

- 先算文字所在连通分量的动画矩阵 `attachedMatrixForText(solid)`；
- 再乘 Sable `renderPose()`；
- 屏幕左上角 = `o + v*h`，`u/v/n` 为动画后的平面基向量；
- 正反两面各画一次，法线偏移 `±0.012`；背面用
  `x=-u, y=-v, z=+n` 并平移到右边缘，保证背面文字也正读；
- 必须在实体批次 `endBatch()` 之后绘制。

### 5.2 绘制顺序

1. 背景矩形（若 alpha > 0）；
2. 按 `ops` 顺序逐条，**每条图元在局部 z 上递增 0.00006 格**（朝向观察者）：
   - `rect/point/line` 画到 `POSITION_COLOR` 四边形批次；
   - `text` 用 `Font.drawInBatch` 画到字体批次；
   - 每画完一条立即 `endBatch()`，保证文字与图形**严格按追加顺序**叠加；
   - `sub` 图形用 `screen.backgroundArgb()` 作为颜色，覆盖为背景色。
   同平面共面 + 深度写会导致整块文字 z-fighting；tiny layer 偏移是文字同款
   “平面上下错开”的屏幕内部版本。
3. 正反两面各走一遍（两面本身也已有 ±0.012 法线偏移）。

> 不能先画完所有图形再画所有文字：`sub` 需要在文字之后擦除，顺序必须保真。

### 5.3 坐标映射

- `pxU = t.w()/screen.width()`，`pxV = t.h()/screen.height()`；
- 屏幕局部点 `(x,y)` → `(x*pxU, y*pxV)`，再经朝向矩阵映射到世界；
- 文字缩放：`fontScale = size / 9 * pxV`（Minecraft 字体行高 9）；
- 长方形/线段宽度使用同一 `pxV`，避免非等比拉伸。

### 5.4 动画跟随

- 整个屏幕（背景 + 所有图元）作为一个整体套用文字特征所属连通分量的
  动画矩阵；屏幕内部图元不再单独匹配动画。
- 只含 A 的动画不会带动 B 上的屏幕，沿用文字现有的分量匹配逻辑。

---

## 6. 统一外设 API

`getType()` 返回 `"sable_terminal"`；`getAdditionalTypes()` 返回
`Set.of("anim_terminal")`。以下方法全部 `@LuaFunction(mainThread = true)`。

### 6.1 状态/绑定

| 方法 | 返回 | 说明 |
| --- | --- | --- |
| `status()` | table | `{ body, screen, bound }` |
| `listBodies()` | array | `{ id, name, distance }`，按距离升序 |
| `bindBody(idOrNearest)` | boolean | 绑定 body；`"nearest"` 自动选 64 格内最近 |
| `getBody()` | string/nil | 当前 body UUID |
| `listScreens()` | array | `{ id, index, name, ccName, width, height, canvasWidth, canvasHeight, bound }` |
| `bindScreen(idOrNameOrIndexOrNearest)` | boolean | 绑定屏幕；优先匹配文字左栏的 CC 注册名 |
| `getScreen()` | string/nil | 当前屏幕 UUID |

### 6.2 动画

| 方法 | 返回 | 说明 |
| --- | --- | --- |
| `listAnimations()` | array | `{ id, name, ccName, displayName, no, mode, input, order, valid, t, output, running }` |
| `getState(idOrName)` | table/nil | 同上单条；不存在返回 nil。**table 永远为真** |
| `isRunning(idOrName)` | boolean | 脉冲/过渡是否仍在进行；推荐用于 `if not ...` |
| `getOutput(idOrName)` | int | 0–15；不存在/无效返回 0 |
| `pulse(idOrName)` | boolean | 仅 `input=manual && mode=pulse` |
| `toggle(idOrName)` | boolean | 仅 manual + toggle |
| `setAnalog(idOrName, v)` | boolean | 仅 manual + analog；`v` 0–15 |
| `setState(idOrName, 0|1)` | boolean | manual 的统一入口；analog 写 0/1，toggle 按目标切换，pulse 仅在 1 时触发 |

- `idOrName` 优先匹配左栏填写的 **CC 外设注册名**（`ccName`），也接受 UUID、
  `动画序号` 数字字符串、`anim_<n>` / `animation_<n>`。重名时按显示顺序取第一条。
- 动画左栏有「CC 外设注册名」输入框，默认预填 `anim_<编号>`，留空时外设按此规则兜底。
- 只允许触发 `input=manual`；红石输入动画不接受 CC 触发，避免双主控。
- 权限：第一版只记录 `owner`，**不做写权限拦截**（CC 外设方法拿不到玩家身份，
  无法可靠判断 owner；后续可在终端 UI/命令里补）。`owner` 仍写入 NBT，供以后用。
- 距离：终端与动画枢轴世界距离 ≤ 64 格；结构移动后每 tick 重算。

### 6.3 画布

| 方法 | 返回 | 说明 |
| --- | --- | --- |
| `getSize()` | table | `{ width, height }` |
| `clear([argb])` | boolean | 清空图元；可选设置背景色（默认 `0xFF101018`） |
| `setBackground(argb)` | boolean | 只改背景色 |
| `drawText(x, y, text, argb[, size[, vertical]])` | boolean | 别名 `text` |
| `drawRect(x, y, w, h, argb[, mode])` | boolean | 别名 `rect` |
| `drawPoint(x, y, argb[, size[, mode]])` | boolean | 别名 `point` |
| `drawLine(x1, y1, x2, y2, argb[, thickness[, mode]])` | boolean | 别名 `line` |
| `flush()` | boolean | 立即落盘/同步（正常每 tick 也会自动 flush） |
| `submit(commands)` | table | **整帧批量提交**：一次 Lua 调用完成 clear/文字/图形/动画命令，最后只 flush 一次 |

- 文字左栏有「CC 外设注册名」输入框，默认预填 `screen_<序号>`；
  `bindScreen` 可传这个名字。名字在**整个维度**查找，找到后会把终端 body
  校正到文字所在结构（应对 Sable split/合并后 body 暂时不对）。
- **性能**：CC 的 `@LuaFunction(mainThread=true)` 每次都要排到服务器线程，
  逐条 draw 实测约 0.05s/次。`submit(commands)` 把整帧压成一次调用，服务器
  线程里只构建一次 `Screen`、只 flush/广播一次；HUD 已改用这个入口。
- `mode`：`"over"`（默认）/ `"add"`（同 over）/ `"sub"`（擦除为背景色）。
- **颜色参数是 Lua number → Java double**：`0xFFRRGGBB` 可能超过 `Integer.MAX_VALUE`，
  所以外设方法不直接收 `int`，而是在边界截成 32 位；`0xRRGGBB` 会自动补 alpha。
- `drawPoint` 的参数顺序是 `x, y, argb[, size[, mode]]`（argb 必填，size 缺省 1）。
- 未绑定屏幕时，第一次画布调用会尝试自动绑定该 body 上最近的文字特征；
  没有文字特征则返回 false 并在日志说明。
- 画布方法只改 BE 工作副本；返回 true 表示“已接受”，不表示已同步到客户端。

### 6.4 事件

`AttachedComputerSet` 中的电脑会收到：

```lua
"anim_state", id, t, output, running
"anim_attach", bodyId, screenId
```

- `anim_state` 只在 t 变化超过 0.02、output 或 running 变化时发送；
- 没有电脑 attach 时不产生事件；
- 绑定变化时发 `anim_attach`。

---

## 7. 文件规划

```text
src/main/java/com/ovo/sablestopnow/terminal/
  ModTerminal.java                 -- block/item/BE 注册
  ControlTerminalBlock.java        -- 右键绑定、ticker、codec
  ControlTerminalBlockEntity.java  -- body/screen/NBT/工作副本/flush
  TerminalHooks.java               -- CC tick/remove 钩子（主包不依赖 CC）

src/main/java/com/ovo/sablestopnow/sketch/
  Screen.java                      -- 画布数据/图元/NBT
  Solid.java                       -- Shape.Text 增加 screen 字段
  SolidData.java                   -- 读写 screen

src/main/java/com/ovo/sablestopnow/compat/computercraft/
  CCIntegration.java               -- ModList 判断、能力注册、peripheral 缓存
  ControlTerminalPeripheral.java   -- IPeripheral + Lua API + 事件

模型动画系统/cc/
  柳州公交19路.lua                 -- 车内报站 HUD 测试示例（出发/到站/重置）
```

资源：

```text
assets/sablestopnow/blockstates/control_terminal.json
assets/sablestopnow/models/block/control_terminal.json
assets/sablestopnow/models/item/control_terminal.json
assets/sablestopnow/textures/block/control_terminal.png
```

语言文件：

```text
block.sablestopnow.control_terminal
item.sablestopnow.control_terminal
terminal.sablestopnow.bound_body
terminal.sablestopnow.bound_screen
terminal.sablestopnow.cleared
terminal.sablestopnow.no_body
terminal.sablestopnow.no_screen
```

---

## 8. 实施阶段

### C0 可选依赖与注册（已完成）

- [x] 下载 CC 1.120.2 jar 到 `lib/` 和 `run/mods/`
- [x] `build.gradle` compileOnly
- [x] `neoforge.mods.toml` optional 依赖
- [x] 控制终端 block/item/BE 注册
- [x] 无 CC 启动不崩；有 CC 时能力注册日志出现

### C1 画布数据与渲染（已完成）

- [x] `Screen` + 四种图元 + NBT
- [x] `Shape.Text.screen` 字段与兼容
- [x] `SketchRenderer` 按顺序渲染、双层、跟随动画
- [x] 文字编辑器保留 screen

### C2 动画 API（已完成）

- [x] `list/get/pulse/toggle/setAnalog/setState`
- [x] manual-only、距离校验（owner 记录但 CC 第一版不阻塞写）
- [x] `anim_state` / `anim_attach` 事件

### C3 画布 API（已完成）

- [x] `clear/setBackground/getSize`
- [x] `drawText/drawRect/drawPoint/drawLine`
- [x] `over/sub` 语义
- [x] 每 tick flush + `SolidNetworking.broadcast`

### C4 实机验证（用户）

- [x] 无 CC 启动（GameTestServer 已加载 `control_terminal`，无 CC 集成日志/崩溃）
- [x] 装 CC 1.120.2 后启动，日志出现 `ComputerCraft detected`
- [ ] 电脑贴终端能 `peripheral.getType()`（需在游戏内放电脑）
- [ ] 动画触发/读取
- [ ] 屏幕文字/图形/颜色/横竖排
- [ ] `sub` 擦除文字
- [ ] 结构移动/动画后屏幕跟随
- [ ] 正反两面可见，不被模型遮挡

### C5 后续（不做进第一版）

- [ ] 多块屏幕合并、触摸
- [ ] 独立 `ScreenSyncPayload`，避免全量实体同步
- [ ] 终端 GUI（绑定列表/预览）
- [ ] 真正的离屏 framebuffer 合成
- [ ] CC 电脑放进 Sable 子结构

---

## 9. Lua 示例

```lua
local term = peripheral.find("sable_terminal")
if not term then error("no terminal") end

-- 绑定最近的 body 和屏幕
term.bindBody("nearest")
term.bindScreen("nearest")
print(textutils.serialise(term.getSize()))

-- 动画
for _, a in ipairs(term.listAnimations()) do
  print(a.id, a.name, a.mode, a.input, a.t, a.output)
end
term.pulse(term.listAnimations()[1].id)

-- 画布
term.clear(0xFF101018)
term.drawRect(0, 0, term.getSize().width, 3, 0xFF00AAFF)
term.drawText(2, 5, "Hello", 0xFFFFFFFF, 8, false)
term.drawText(2, 14, "竖排", 0xFFFFCC55, 8, true)
term.drawRect(30, 5, 20, 10, 0xFF000000, "sub") -- 擦掉一块文字
term.drawLine(0, 30, 63, 30, 0xFFFF5555, 1)
term.flush()
```

### 9.1 报站 HUD 测试示例

文件：[柳州公交19路.lua](cc/柳州公交19路.lua)

- 左上角线路号 `19`
- 顶部线路名 + 当前站
- 中部从左到右箭头
- 箭头下方每个站名**竖向排版**，按从左到右一列列排列
- 当前站有窄背景条，并在箭头对应位置画一个**空心小圆圈**
- `hud.depart()` / `hud.arrive()` / `hud.reset()` 分别对应出发/到站/重置
- 站名是示例数据，直接改 `STATIONS` 即可

```lua
local hud = dofile("/hud19.lua")
hud.draw()
hud.depart()
hud.arrive()
hud.reset()
```

---

## 10. 测试清单

1. **无 CC**：客户端/专用服启动，方块可放置，右键绑定正常，日志无 `NoClassDefFoundError`。
2. **有 CC**：电脑贴终端，`peripheral.getType()` 返回 `sable_terminal`。
3. **绑定**：右键自动绑定最近 body/screen；Shift 右键清空；重进世界 NBT 保留。
4. **动画**：pulse/toggle/setAnalog 与右键/树 UI 状态一致；只对 manual 生效。
5. **状态**：`getState/getOutput` 与实际 t/output 一致；`anim_state` 不刷屏。
6. **画布文字**：任意位置/颜色/大小/横竖排可见；中文正常。
7. **画布图形**：rect/point/line 可见；`sub` 能把文字擦成背景色。
8. **顺序**：先文字后 `sub` 能擦；先 `sub` 后文字不会擦。
9. **跟随**：结构移动/动画后屏幕整体跟随，屏幕内图元不漂移。
10. **双层**：正面/背面都能看到；模型遮挡关系正确。
11. **持久化**：退出重进，屏幕内容保留。
12. **性能**：每秒 100 次 draw 不产生每 tick 全量网络风暴（第一版允许 1 tick 合并一次）。

---

## 11. 风险与取舍

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| CC 1.120.2 是 alpha | API 变动 | 锁 jar；集成包隔离；升级先核对 |
| `sub` 不是真正离屏擦除 | 透明背景下擦不掉 | 第一版用背景色覆盖；文档明确；后续 framebuffer |
| 全量 `SolidData` 同步 | 高频绘制网络压力 | 1 tick 合并；图元上限 1024；后续独立包 |
| 自动绑定选错 body/screen | 多结构场景误绑 | 聊天提示；Lua 显式 `bindBody/bindScreen` |
| 终端放世界 | 结构移动后终端不动 | 绑定 body，距离每 tick 现算；不要求跟着结构 |
| 文字编辑器覆盖 screen | 屏幕数据丢失 | 编辑器构造 `Text` 时保留 `t.screen()` |
| 屏幕图元随动画旋转 | 背面文字镜像 | 沿用文字正反两套基向量，背面从右边缘起画 |

---

## 12. 变更记录

| 日期 | 版本 | 内容 |
| --- | --- | --- |
| 2026-12-05 | v0.1 | 可行性研究：CC 1.122.0、动画终端、`TermMethods` 屏幕 |
| 2026-12-05 | v0.2 | 按用户要求改为**统一控制终端**、**CC 可选**、**自绘画布**（任意文字/颜色/大小/横竖排 + 矩形/点/线 + 叠加/擦除）；确定 `Screen` 数据模型、渲染顺序与实施阶段 |
| 2026-12-05 | v0.3 | 锁定 CC 1.120.2（1.122 要求 NeoForge 21.1.265+）；实现控制终端方块/外设、`Screen` NBT、画布渲染、颜色用 double 传入避免 Lua ARGB 溢出；无 CC 启动与 CC 检测均已验证 |
| 2026-12-05 | v0.4 | 文字/动画左栏增加「CC 外设注册名」（默认 `screen_<n>` / `anim_<n>`，外设优先按该名查找）；控制终端在 Sable 子结构上时自动绑定所在 body；新增柳州公交19路车内报站 HUD Lua 测试示例（出发/到站/重置） |
| 2026-12-05 | v0.5 | 修 HUD 无反应：绑定 body 后自动绑定最近文字屏幕；`getSize/flush` 增加诊断日志。修「编辑文字…」：右侧树入口改为复用左栏编辑器，不再调用旧 `TextNoteEditScreen` |
| 2026-12-05 | v0.6 | HUD 根因：终端在 Sable plot 内时 `bindNearestScreen` 仍用 `logicalPose` 把文字 plot 坐标投到世界，距离巨大 ⇒ 永远绑不上屏幕。现在同时算 plot 直接距离和 world 投影距离取较小值；`getSize` 日志确认 `screen=none -> 0x0`，修复后应变成 `screen=xxxxxxxx` |
| 2026-12-05 | v0.7 | ①文字不再有单独「编辑文字…」行，统一走特征「编辑」子行 → 左栏文字编辑器；②`bindScreen("screen_9")` 改为跨 body 按名字查找，找到后把终端 body 校正到文字所在结构；③`bindScreen/listScreens/listAnimations` 首次调用先 `ensureBody`，避免 body 还没绑就返回空 |
| 2026-12-05 | v0.8 | 实测确认终端自动绑定 body `f3bf6593`，而文字 `screen_9` 在另一个 body `30bb0de4`；`bindNearestScreen` 之前只搜终端 body，所以 HUD 永远 `screen=none`。现在“最近屏幕”也跨 body 搜索，找到后把终端 body 校正到文字 body；`bindScreen("screen_9")` 同样跨 body 校正 |
| 2026-12-05 | v0.9 | 截图确认两问题：①屏幕背景默认黑（程序未启动就黑底）→ 默认背景改透明，`clear(0)` 保持透明；②文字/图形同平面 z-fighting → 每条图元加 0.00006 格局部 z 层偏移；③中文变 `æŸ³` → 在 `drawText` 入口按 ISO-8859-1/Windows-1252 回收字节并严格 UTF-8 解码 |
| 2026-12-05 | v0.10 | 性能：逐条 draw 每次约 0.05s（CC mainThread 排队）。新增 `submit(commands)` 整帧批量入口：一次 Lua 调用处理 clear/text/rect/point/line/pulse/toggle/analog/state，服务器线程只构建一次 Screen、只 flush/广播一次；HUD 改为 `submit` + 旧版回退。层偏移方向修正为向观察者 `-z`，并迁移旧 `0xFF101018` 深色默认背景 |
| 2026-12-05 | v0.11 | HUD 站点布局：站名改小一号、竖排，15 站从左到右排成 15 列；当前站箭头位置画空心小圆圈，保留窄背景条 |
| 2026-12-05 | v0.12 | ①HUD 字号按**最长站名字符数**和**站数量（列宽）**自动缩放；②屏幕刷新不再全量 `SOLID_SYNC`，改为 `ScreenSyncPayload` 只同步一个画布；`Solid.placementHash()` 排除 Screen/文字样式，placed/CTM 缓存不失效，修“每次刷新 CTM 边框闪一下” |
| 2026-12-05 | v0.13 | 新增动画模式 **CC任意（`cc`）**：`setPose(id, rx,ry,rz,tx,ty,tz, time, easing)` 任意控制旋转/位置/单步时间/缓动，坐标与状态2 相同；新增 `getPose`，状态包同步姿态；`submit` 支持 `{"pose",...}`；玩家文档见 `CC外设使用文档.md` |
