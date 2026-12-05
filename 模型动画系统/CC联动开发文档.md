# ComputerCraft 联动 · 开发文档

> 状态：**可行性研究完成，待开工**
> 目标版本：Minecraft 1.21.1 / NeoForge 21.1.248 / CC: Tweaked **1.122.0**
> 关联文档：`模型动画系统/设计文档.md`（动画/文字本体）
> 本文是 CC 联动的**唯一实施基准**：接口、数据、阶段、验收都以这里为准。

---

## 0. 结论与范围

| 能力 | 可行性 | 说明 |
| --- | --- | --- |
| CC 触发动画（脉冲/切换/模拟） | **高** | 动画服务端权威，CC 外设方法直接调 `AnimationService` |
| 动画状态作为 CC 输入 | **高** | `getState/getOutput` + `queueEvent` |
| 文字做成自定义屏幕 | **高（简化版）** | 文字特征已有平面/宽高；加终端缓冲 + `TermMethods` 即可 |
| 文字做成“真 monitor”（多块合并/触摸/完整终端） | **中** | 需要 CC monitor 内部协议/多块逻辑，第一版不做 |
| Sable 子结构内的 CC 电脑/终端 | **中低** | plot/world 坐标与方块实体能力需实测；第一版终端放世界、绑定 body |

**已确认的设计选择（本轮）**

1. CC 版本直接按 **1.122.0** 源码/API 做；锁定 jar，不追最新。
2. 新增**动画终端方块**（Animation Terminal），右键绑定一个 Sable body；CC 电脑贴着终端使用。
3. 文字屏幕做**自定义屏幕**：文字特征 + CC `TermMethods` 终端缓冲；不实现完整 monitor 多块/触摸。

---

## 1. 环境与依赖

### 1.1 CC: Tweaked 版本

- 1.21.1 NeoForge 最新：**1.122.0**（2026-11-19，beta；Modrinth 项目 `cc-tweaked`）。
- 也提供 1.120.2/1.121.0，但 1.122.0 才有 `BlockPeripheral`（`@since 1.122.0`）。
- **决定**：锁 **1.122.0**；如果以后要兼容 1.120/1.121，外设直接实现 `IPeripheral`（不实现 `BlockPeripheral`）即可兼容，但 `PeripheralCapability` 的注册方式需一起验证。

### 1.2 本地开发依赖

- 把 `cc-tweaked-1.21.1-forge-1.122.0.jar` 放进 `lib/`，`build.gradle` 增加：

```groovy
compileOnly files('lib/cc-tweaked-1.21.1-forge-1.122.0.jar')
// 运行时由 run/mods/ 提供；不要 implementation，避免打进正式产物
```

- `run/mods/` 放同一个 jar（不要同时 `implementation` + `run/mods`，防止重复 mod）。
- 集成代码必须**CC 不存在时安全降级**：
  - 不在 mod 构造期直接加载任何 `dan200...` 类；
  - 用 `ModList.get().isLoaded("computercraft")` 判断，只有加载了才 `modBus.addListener(CCIntegration::registerCapabilities)`；
  - 独立包 `compat/computercraft`，类加载隔离。
- **离线 probe** 无法加载 CC：编译门禁即可；CC 行为必须实机/专用服测试。

### 1.3 关键 API 源码位置（1.122.0）

| 用途 | 源码 |
| --- | --- |
| 外设接口 | `projects/common-api/src/main/java/dan200/computercraft/api/peripheral/IPeripheral.java` |
| 方块外设（1.122 新） | `projects/common-api/src/main/java/dan200/computercraft/api/peripheral/block/BlockPeripheral.java` |
| NeoForge 能力注册 | `projects/forge/src/examples/.../ForgeExampleMod.java`、`projects/forge/src/main/java/dan200/computercraft/ComputerCraft.java` |
| 终端方法基类 | `projects/core/src/main/java/dan200/computercraft/core/apis/TermMethods.java` |
| 终端缓冲 | `projects/core/src/main/java/dan200/computercraft/core/terminal/Terminal.java` |
| 官方 monitor 外设 | `projects/common/src/main/java/dan200/computercraft/shared/peripheral/monitor/MonitorPeripheral.java` |

参考链接：

- [IPeripheral](https://tweaked.cc/mc-1.21.x/javadoc/dan200/computercraft/api/peripheral/IPeripheral.html)
- [peripheral 包：注册方式](https://tweaked.cc/mc-1.21.x/javadoc/dan200/computercraft/api/peripheral/package-summary.html)
- [LuaFunction](https://tweaked.cc/mc-1.21.x/javadoc/dan200/computercraft/api/lua/LuaFunction.html)
- [CC: Tweaked 1.122.0 源码 tag](https://github.com/cc-tweaked/CC-Tweaked/tree/v1.21.1-1.122.0)

### 1.4 API 事实（按源码核对）

- `IPeripheral` 只有 `getType()` / `equals(IPeripheral)` 两个抽象方法；方法通过 `@LuaFunction` 注解发现。
- `@LuaFunction(mainThread = true)` 必须用于所有接触世界/动画服务的方法。
- NeoForge 注册：

```java
modBus.addListener((RegisterCapabilitiesEvent event) ->
    event.registerBlockEntity(PeripheralCapability.get(),
        ModBlockEntities.ANIMATION_TERMINAL.get(),
        (be, side) -> be.peripheral()));
```

- `TermMethods` 是 public 抽象类，继承后自动获得 `write/clear/clearLine/scroll/getSize/getCursorPos/setCursorPos/setTextColour/setBackgroundColour/blit/...`。
- `MonitorPeripheral` 就是 `extends TermMethods implements IPeripheral`，`getType()` 返回 `"monitor"`；说明自定义屏幕可以复用同一套终端方法。
- `Terminal` 提供 `getLine/getTextColourLine/getBackgroundColourLine/getWidth/getHeight/...`，可直接读取终端内容。

> ⚠ `TermMethods` / `Terminal` 位于 `dan200.computercraft.core`，属于 CC 的**内部实现**（不是 `api` 包）。1.122.0 可用，但升级 CC 时要重新核对。

---

## 2. 总体架构

```
CC 电脑（服务端 Lua）
   │ peripheral.call / monitor 方法
   ▼
动画终端方块实体（Animation Terminal BE）
   ├─ 绑定 body（Sable 结构 UUID）
   ├─ AnimationPeripheral（IPeripheral）
   │    ├─ listAnimations/getState/getOutput
   │    └─ pulse/toggle/setAnalog/setState
   ├─ 事件：anim_state / anim_event
   │
   └─（可选）文字屏幕绑定：TextScreenPeripheral（TermMethods）
        └─ Terminal 缓冲 → 同步到 Shape.Text / 屏幕渲染
```

**服务端权威**：CC 方法都在主服务端线程执行，直接调 `AnimationService`，不引入新的自定义网络包。文字屏幕更新走现有 `SolidNetworking`/`SolidData`。

---

## 3. 动画终端方块（Animation Terminal）

### 3.1 方块/方块实体

| 项 | 设计 |
| --- | --- |
| registry id | `sablestopnow:animation_terminal` |
| 方块 | 简单立方体，无朝向也可；模型/贴图先用占位（或复用现有终端风格） |
| 方块实体 | `AnimationTerminalBlockEntity` |
| 绑定数据 | `body` UUID（必填）、`owner` UUID、`textFeatureId`（可选） |
| 掉落/保存 | BE NBT：`body`、`owner`、`textFeatureId`；破坏时清空 peripheral |
| CC 能力 | `PeripheralCapability.get()` 返回 `AnimationPeripheral` |

### 3.2 绑定流程（第一版）

1. 玩家放置动画终端；
2. 手持终端右键一个 Sable 结构的面（或模型视图里点面）→ 记录 `body`；
3. 未绑定的终端外设返回空列表并在 `getType()` 后提示 `bind first`；
4. Shift+右键清空绑定；
5. 终端可随时重新绑定，已绑定的 CC 电脑通过 `attachment` 事件感知。

> 第一版**不把 CC 电脑放在 Sable 子结构里**；终端方块放世界，绑定 body。避免 CC 的方块实体/坐标在 plot 内出问题。

### 3.3 Lua API（动画）

命名以稳定、可脚本化为准；id 用 UUID 字符串，列表同时返回 `name`。

| 方法 | 返回 | 说明 |
| --- | --- | --- |
| `listAnimations()` | array of table | `{ id, name, mode, input, order, valid }` |
| `getState(idOrName)` | table | `{ t, output, running, mode, input, valid }`；无效/不存在返回 `nil` |
| `getOutput(idOrName)` | int 0–15 | 输出强度 |
| `pulse(idOrName)` | boolean | 仅 `input=manual && mode=pulse`；等价右键 |
| `toggle(idOrName)` | boolean | 仅 `input=manual && mode=toggle` |
| `setAnalog(idOrName, value)` | boolean | 仅 `input=manual && mode=analog`；`value` 0–1 或 0–15 二选一，文档固定为 **0–15** |
| `setState(idOrName, 0|1)` | boolean | 手动模拟/切换的统一入口；内部给目标 t |

**权限/校验**：

- 动画必须属于终端绑定的 `body`；
- 动画必须 `valid`；
- 触发只允许 `input=manual`（红石输入动画由红石控制，避免双主控）；
- 距离：终端与动画枢轴的世界距离 ≤ 配置上限（默认 32 格）；结构移动后每 tick 重算；
- `owner` 可选：非 owner 只能读，不能写（第一版建议 owner-only 写）。

### 3.4 事件

每 tick 或在状态机变化时，通过 `IComputerAccess.queueEvent` 推给已 attach 的电脑：

```lua
-- 通道名与参数
"anim_state", id, t, output, running
"anim_event", id, event  -- "pulse_start" / "pulse_end" / "toggle_on" / "toggle_off" / "analog"
"anim_attach", bodyId, bodyName
```

- `t` 变化用 0.05 粒度/变化阈值，避免每 tick 刷事件；
- 电脑可用 `os.pullEvent("anim_state")`，也可以轮询 `getState`；
- attach/detach 用 `AttachedComputerSet`（CC API）保证线程安全。

### 3.5 Java 骨架

```java
public final class CCIntegration {
    public static void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(PeripheralCapability.get(),
                ModBlockEntities.ANIMATION_TERMINAL.get(),
                (be, side) -> be.peripheral());
        event.registerBlockEntity(PeripheralCapability.get(),
                ModBlockEntities.TEXT_SCREEN.get(),
                (be, side) -> be.peripheral());
    }
}

public final class AnimationPeripheral implements IPeripheral {
    private final AnimationTerminalBlockEntity terminal;
    private final AttachedComputerSet computers = new AttachedComputerSet();

    @Override public String getType() { return "anim_terminal"; }

    @LuaFunction(mainThread = true)
    public final List<Map<String, Object>> listAnimations() { ... }

    @LuaFunction(mainThread = true)
    public final boolean pulse(String idOrName) { ... }

    @LuaFunction(mainThread = true)
    public final boolean setAnalog(String idOrName, double value15) { ... }

    @Override public void attach(IComputerAccess computer) { computers.add(computer); }
    @Override public void detach(IComputerAccess computer) { computers.remove(computer); }
    @Override public boolean equals(IPeripheral other) {
        return other instanceof AnimationPeripheral p && p.terminal == terminal;
    }
}
```

> 所有方法内部只改服务端状态；不要在 Lua 线程直接触碰 `Level`/`BlockEntity`。

---

## 4. 文字屏幕（自定义 screen）

### 4.1 目标

文字特征同时是一个**可写的终端屏幕**：

- CC 程序 `peripheral.find("monitor")` 或 `peripheral.wrap` 得到它；
- 标准 `write/clear/setCursorPos/getSize/setTextColour/setBackgroundColour/scroll` 可用；
- 屏幕内容显示在文字特征所在平面，并跟随动画组移动；
- 第一版**不做**多块 monitor 合并/触摸事件/`monitor_touch`。

### 4.2 方块/绑定

两种入口，按实现成本选：

- **A（推荐）**：文字屏幕终端方块放在世界，右键一个已有 `Shape.Text` 绑定；`textFeatureId` 存 BE；
- **B**：放置屏幕终端时自动在该面创建一个 `Shape.Text`，终端拥有它；删除终端同时删文字。

第一版建议 A：文字特征已经存在，绑定即可；也方便用户先调文字平面/大小。

### 4.3 终端缓冲

- 每个 `TextScreenPeripheral` 持有 `Terminal(width, height, colour=true)`；
- `width/height` 由文字矩形决定：
  - `cols = max(4, floor(w / (scale * CHAR_W)))`
  - `rows = max(2, floor(h / (scale * LINE_H)))`
  - 初版固定 32×16 也可，后续按 w/h；
- `TermMethods` 自动提供标准方法；`getTerminal()` 返回该 buffer；
- 终端变化 → BE 标记 dirty → 服务端 tick（1 tick 合并）把快照写回 `Shape.Text`/屏幕数据，发 `SolidNetworking.sendSave`。

### 4.4 屏幕数据与渲染

**方案（第一版）**：扩展 `Solid.Shape.Text` 的可选屏幕字段：

```text
screenCols, screenRows
screenLines: List<String>       -- 每行文本
screenFg: byte[] / List<int>    -- 每字符前景色（0–15 调色板索引）
screenBg: byte[] / List<int>    -- 每字符背景色
screenCursorX/Y, cursorBlink     -- 可选
```

- `Shape.Text.text()` 继续保存“纯文本”用于无屏幕时的旧行为；
- 有屏幕数据时，`SketchRenderer.drawTextFeatures` 按字符单元画，使用 CC 调色板颜色；
- 没有屏幕数据时保持当前多行文字渲染；
- 屏幕跟随动画走现有的 `attachedMatrixForText` 路径；
- 终端快照的 NBT 体积：32×16 文本约 512B + 颜色 1KB，`SolidNetworking` 全量保存可接受；若过大再改独立 `TextScreenData` + 差异同步。

### 4.5 `getType()` 的选择

- 返回 `"monitor"`：现成 CC 程序可直接 `peripheral.find("monitor")`，`TermMethods` 方法齐全；但程序可能假设多块 monitor/`monitor_resize`/`monitor_touch`，需要文档说明不支持；
- 返回 `"anim_screen"`：更诚实，但现成程序不会自动找到。
- **决定**：第一版返回 `"monitor"`，同时 `getAdditionalTypes()` 加 `"anim_screen"`（如果 1.122 API 支持）；文档标注“单块、无触摸”。

### 4.6 屏幕与动画

- 屏幕数据属于 `Shape.Text`，文字本身已能跟随动画组；
- 动画终端和文字屏幕可以是同一个方块，也可以是两个 block：
  - 第一版拆成两个 block 更简单：`animation_terminal`（控制）+ `text_screen`（显示）；
  - 如果希望“一个终端搞定”，后续把两个 peripheral 挂在同一个 BE 上（CC 一个方块只能返回一个 primary peripheral，除非用 `getAdditionalTypes`/generic）。
- **决定**：第一版**两个 block**，互不阻塞；`text_screen` 绑定 `Shape.Text`。

### 4.7 屏幕 peripheral 骨架

```java
public final class TextScreenPeripheral extends TermMethods implements IPeripheral {
    private final TextScreenBlockEntity screen;
    private final Terminal terminal;

    public TextScreenPeripheral(TextScreenBlockEntity screen) {
        this.screen = screen;
        this.terminal = new Terminal(screen.cols(), screen.rows(), true,
                screen::markDirty);
    }

    @Override public String getType() { return "monitor"; }

    @Override public Terminal getTerminal() { return terminal; }

    @Override public void attach(IComputerAccess computer) { screen.addComputer(computer); }

    @Override public void detach(IComputerAccess computer) { screen.removeComputer(computer); }

    @Override public boolean equals(IPeripheral other) {
        return other instanceof TextScreenPeripheral p && p.screen == screen;
    }
    // write/clear/setCursorPos/getSize/... 由 TermMethods 提供
}
```

屏幕变化后由 BE 在服务端 tick 中把 `Terminal` 快照写回绑定的 `Shape.Text`，再 `SolidNetworking.sendSave`。

---

## 5. 数据与网络

| 数据 | 位置 | 同步 |
| --- | --- | --- |
| 动画数据/状态 | 现有 `AnimationData` / `AnimationService` | 现有 `AnimationNetworking` |
| 终端绑定 | BE NBT | 方块实体同步（CC 服务端用；客户端渲染面板需要时再发） |
| 屏幕快照 | `Shape.Text` 扩展 NBT | 现有 `SolidNetworking` 全量保存 |
| CC 电脑 attach 列表 | 内存 `AttachedComputerSet` | 不持久化 |

- 所有 CC 写操作发生在服务端主线程；不使用客户端包。
- 屏幕更新合并到每 tick 最多一次，避免 CC `write` 高频导致网络风暴。
- 动画事件推送只在变化时，避免 20 Hz 刷事件。

---

## 6. Sable / 线程 / 安全

- **线程**：`@LuaFunction(mainThread = true)`；`AnimationService`、`SolidNetworking` 只能主线程调用。
- **坐标**：终端在世界的世界坐标；动画枢轴是 plot 局部，需要 `ServerSubLevel.logicalPose()` 投影后再算距离/绑定；不要直接比较。
- **结构移动**：终端绑定的是 body UUID，body 移动后终端仍绑定；距离每 tick 用当前 pose 重算。
- **安全**：
  - 默认 owner-only 写；
  - 只允许绑定 body 的动画；
  - 红石输入动画不接受 CC 触发（避免双主控）；
  - 可配置最大距离、是否允许非 owner 读。
- **CC 不存在**：整个 `compat/computercraft` 包不加载；方块/物品仍可存在但无外设（或方块本身也只在 CC 加载时注册？第一版方块可始终注册，外设能力仅 CC 时注册）。

---

## 7. 文件规划

```text
src/main/java/com/ovo/sablestopnow/compat/computercraft/
  CCIntegration.java              -- ModList 判断 + RegisterCapabilitiesEvent
  AnimationTerminalBlock.java
  AnimationTerminalBlockEntity.java
  AnimationPeripheral.java        -- IPeripheral + @LuaFunction
  AnimationTerminalEvents.java    -- attach/detach 事件、tick 推送
  TextScreenBlock.java
  TextScreenBlockEntity.java
  TextScreenPeripheral.java       -- extends TermMethods implements IPeripheral
  TextScreenSync.java             -- Terminal 快照 → Shape.Text
  CcTextPalette.java              -- CC 16 色 → ARGB
```

资源：

```text
assets/sablestopnow/blockstates/animation_terminal.json
assets/sablestopnow/models/block/animation_terminal.json
assets/sablestopnow/textures/block/animation_terminal.png
（text_screen 同理）
```

语言文件追加 `block.sablestopnow.animation_terminal`、`text_screen`、终端 UI 提示。

---

## 8. 实施阶段（带验收）

### C0 依赖与空外设（0.5 天）

- [ ] `lib/` + `run/mods` 放 CC 1.122.0
- [ ] `build.gradle` compileOnly
- [ ] `CCIntegration` 按 `ModList.isLoaded` 注册 `RegisterCapabilitiesEvent`
- [ ] 不装 CC 启动不崩
- [ ] 空 `IPeripheral` 可被 `peripheral.getType()` 看到

### C1 动画终端方块 + 绑定（1 天）

- [ ] block/BE/模型/语言
- [ ] 右键绑定 body、Shift 清除、NBT 持久化
- [ ] `listAnimations/getState` 只返回绑定 body 的有效动画
- [ ] 终端距离/权限校验

### C2 触发与状态（1 天）

- [ ] `pulse/toggle/setAnalog/setState` 调服务端状态机
- [ ] 只允许 manual 输入
- [ ] 事件 `anim_state/anim_event`
- [ ] CC 脚本：脉冲、切换、模拟 0–15 全部生效

### C3 文字屏幕（2 天）

- [ ] `TextScreen` block/BE/绑定 `Shape.Text`
- [ ] `TextScreenPeripheral extends TermMethods`，`getType="monitor"`
- [ ] `Terminal` 尺寸/缓冲/颜色
- [ ] 快照回写 + 1 tick 合并
- [ ] 渲染按字符/颜色，随文字/动画移动
- [ ] CC 脚本 `write/clear/setCursorPos/colors` 可见

### C4 兼容与打磨（1–2 天）

- [ ] Sable 结构移动后终端距离/绑定仍正确
- [ ] 多电脑 attach/detach、事件不丢
- [ ] 专用服务器无客户端渲染依赖
- [ ] 屏幕高频写入性能/网络体积
- [ ] 文档 + 示例 CC 程序

### C5（可选，不做进第一版）

- [ ] 多块 monitor 合并/触摸 `monitor_touch`
- [ ] 完整调色板/blit/光标闪烁
- [ ] 终端与文字屏幕同一 block 的双 peripheral
- [ ] CC 电脑放在 Sable 子结构内

---

## 9. Lua 示例

```lua
-- 动画控制
local term = peripheral.find("anim_terminal")
local list = term.listAnimations()
for _, a in ipairs(list) do
  print(a.id, a.name, a.mode, a.input, a.valid)
end
term.pulse(list[1].id)
term.toggle(list[1].id)
term.setAnalog(list[1].id, 15)

-- 屏幕
local mon = peripheral.find("monitor")
mon.clear()
mon.setCursorPos(1, 1)
mon.write("Hello from CC")
mon.setTextColour(colours.red)
mon.write("!")
print(mon.getSize())
```

---

## 10. 测试清单

1. **无 CC**：启动客户端/专用服，模组正常，方块存在但 `peripheral` 不可用。
2. **空终端**：未绑定 body → `listAnimations()` 空、写操作返回 false/提示。
3. **绑定**：右键结构面 → `anim_attach`；重进世界 NBT 仍绑定。
4. **触发**：pulse/toggle/setAnalog 与右键/树 UI 状态一致；只对 manual 生效。
5. **状态输入**：`getState/getOutput` 与动画实际 t/输出一致；事件在变化时到达。
6. **屏幕**：`write/clear/setCursorPos/颜色` 可见；文字特征不在视野时也能更新；重登保留。
7. **屏幕 + 动画**：屏幕所在文字被动画组带动，屏幕内容跟随。
8. **Sable**：结构移动后终端仍绑定/距离正确；终端放世界，不放在子结构内（第一版）。
9. **专用服**：两个玩家、CC 电脑 attach/detach 正常。
10. **性能**：屏幕每秒 100 次 write 不产生每 tick 全量网络；事件不刷屏。

---

## 11. 风险与待确认

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| CC 1.122.0 是 beta | API 变动 | 锁 jar；集成包隔离；升级时先跑编译/接口核对 |
| `TermMethods/Terminal` 在 `core` | 非稳定 API | 锁版本；备选自己实现 `write/clear` 方法 |
| Sable plot/world 坐标 | 终端距离/绑定错位 | 终端放世界；绑定 body UUID；用 `logicalPose` 投影 |
| 文字屏幕 NBT 体积 | 网络/存档膨胀 | 先 32×16；超限改独立 `TextScreenData` + 差异同步 |
| 一个方块只能一个 primary peripheral | 动画+屏幕同块受限 | 第一版两个 block |
| CC 程序假设真 monitor | 多块/触摸不兼容 | `getType="monitor"` 但文档标注单块/无触摸；后续补 |

**待确认（开工前）**

1. 终端方块是否要合成配方？还是仅创造/调试获取？
2. 绑定操作：右键面 vs 模型视图点面；第一版建议右键面。
3. 动画终端是否也显示当前绑定 body 的名字/状态（GUI）？第一版可只做聊天提示。
4. 文字屏幕默认尺寸：固定 32×16 还是按文字矩形计算？建议按矩形计算，最小 8×4。
5. owner-only 写是否够？是否需要 OP/团队权限。

---

## 12. 变更记录

| 日期 | 版本 | 内容 |
| --- | --- | --- |
| 2026-12-05 | v0.1 | 可行性研究：确认 CC 1.122.0、动画终端方案、自定义 `TermMethods` 屏幕；核对源码/API；给出阶段、接口、风险与测试清单 |
