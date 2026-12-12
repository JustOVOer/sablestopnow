# CC 外设使用文档

适用：SableStopNow 的 `sablestopnow:control_terminal` 控制终端 + CC: Tweaked。

CC 是**可选**的：没装 CC 时模组、动画、文字屏幕都照常工作，只是没有外设。

---

## 1. 方块与绑定

### 1.1 找外设

```lua
local term = peripheral.find("sable_terminal")
assert(term, "没有找到 sable_terminal")
```

附加类型还有 `anim_terminal`，旧脚本兼容：

```lua
local term = peripheral.find("anim_terminal") or peripheral.find("sable_terminal")
```

### 1.2 body（物理结构）

把控制终端放在 Sable 物理结构上，它会自动绑定所在结构。也可以手动：

```lua
term.bindBody("nearest")          -- 64 格内最近结构
term.bindBody("<body-uuid>")      -- 指定结构
print(term.listBodies())
```

### 1.3 屏幕

文字特征必须先在模组里创建。左栏可以填写「CC 外设注册名」，默认是 `screen_<序号>`。

```lua
term.bindScreen("screen_9")       -- 按名字，跨 body 查找
term.bindScreen("nearest")        -- 同 body/最近文字
print(term.listScreens())         -- {name, ccName, id, body, ...}
print(term.getSize())             -- 宽, 高（像素）
```

`bindScreen` 找到文字后会把终端 body 校正到文字所在 body，所以即使 Sable
split/合并后 body 对不上，也不影响按名字绑定。

---

## 2. 动画基础

### 2.1 列出动画

```lua
for _, a in ipairs(term.listAnimations()) do
  print(a.name, a.id, a.mode, a.input, a.t, a.output, a.running)
end
```

常用字段：

| 字段 | 含义 |
| --- | --- |
| `name` / `ccName` | 左栏填的 CC 注册名，空则 `anim_<n>` |
| `id` | UUID |
| `mode` | `pulse` / `toggle` / `analog` / `cc` |
| `input` | `manual` / `link` |
| `t` | 0–1 进度 |
| `output` | 0–15 红石输出 |
| `running` | 是否在过渡 |
| `rx,ry,rz,tx,ty,tz` | 当前 CC 姿态（其它模式为 0） |
| `poseMoving` | CC 姿态是否在移动 |
| `easing` | CC 当前缓动 |

### 2.2 非 CC 模式的快捷控制

```lua
term.pulse("anim_1")              -- 脉冲
term.toggle("anim_1")             -- 切换
term.setAnalog("anim_1", 8)       -- 模拟 0–15
term.setState("anim_1", 1)        -- 0=状态1，1=状态2
print(term.getState("anim_1"))       -- 返回 table
print(term.getState("anim_1").running)
print(term.isRunning("anim_1"))      -- 返回 boolean，推荐用于 if
print(term.getOutput("anim_1"))
```

> `getState` 返回的是 table，`if not term.getState("anim_1")` **永远是 false**。
> 判断脉冲是否结束请用 `term.isRunning("anim_1")` 或 `getState(...).running`。

轮询时一定要让出 tick，否则 Lua 循环会占满电脑线程：

```lua
while true do
  if not term.isRunning("anim_4") then
    -- 脉冲结束：这里做一次到站处理
  end
  sleep(0.05)
end
```

更推荐**事件驱动**，完全不需要轮询，CC 电脑也不会被高频率的
`getState/isRunning` 拖慢：

```lua
while true do
  local _, id, _, _, running = os.pullEvent("anim_state")
  if not running then
    -- 这个动画刚结束
  end
end
```

事件里的 `id` 是动画 UUID；可以先：

```lua
local doorId = term.getState("door_left").id
```

这些方法仍要求对应模式和输入权限。

---

## 3. CC 任意模式

在动画左栏把模式选成 **CC任意**（英文 `CC Free`）。此模式下：

- 右键、脉冲/切换/模拟、红石都不再控制它；
- 只接受外设 `setPose`；
- 可以任意设置**旋转**、**位置**、**单步时长**、**缓动方式**，不是只在两个状态之间插值。

### 3.1 setPose

```lua
term.setPose(name,
  rx, ry, rz,        -- 目标旋转，单位：度
  tx, ty, tz,        -- 目标位置，plot 局部坐标
  time,              -- 单步时长，单位：秒；0 = 立即
  easing)            -- 缓动名
```

示例：

```lua
local a = "anim_1"

-- 1 秒内平滑转到：绕 Z 转 90°，并沿 X 移动 2 格
term.setPose(a, 0, 0, 90, 2, 0, 0, 1.0, "ease_in_out")

-- 0.25 秒后回到初始姿态
sleep(0.25)
term.setPose(a, 0, 0, 0, 0, 0, 0, 0.8, "smoothstep")
```

别名：`term.ccPose(...)`、`term.movePose(...)`。

### 3.2 坐标语义

和普通动画的**状态2**完全一致：

- 旋转：模型物体坐标系欧拉角，单位度，顺序 `先 X，再 Y，再 Z`；
- 位置：`plot` 局部空间里，沿动画坐标系 `F` 的平移，不是世界坐标；
- 枢轴：动画的状态2 枢轴/坐标系；
- 缩放：仍使用动画状态2 的 `sx/sy/sz`；
- 角度不取模：`0 → 720` 会经过两整圈。

### 3.3 缓动名

| 名称 | 效果 |
| --- | --- |
| `linear` | 线性 |
| `ease_in` | 慢进快出 |
| `ease_out` | 快进慢出 |
| `ease_in_out` | 两端慢、中间快 |
| `smoothstep` | 平滑 S 曲线 |

默认 `linear`。

### 3.4 查询当前姿态

```lua
local p = term.getPose("anim_1")
print(p.rx, p.ry, p.rz)
print(p.tx, p.ty, p.tz)
print(p.moving, p.easing)
```

### 3.5 连续动作

每次 `setPose` 都从**当前实际姿态**出发，所以可以连续排队：

```lua
term.setPose(a, 0, 0, 90, 0, 0, 0, 1.0, "ease_in_out")
sleep(1.0)
term.setPose(a, 0, 90, 90, 1, 0, 0, 1.0, "ease_in_out")
sleep(1.0)
term.setPose(a, 0, 0, 0, 0, 0, 0, 1.0, "smoothstep")
```

---

## 4. 屏幕绘制

### 4.1 推荐：一次 submit 提交整帧

CC 的每个 `mainThread` 调用都要排服务器线程，逐条 draw 约 0.05s/次。
`submit` 把整帧压成一次调用，服务器只构建一次屏幕、只同步一次：

```lua
local w, h = term.getSize()

term.submit({
  { "clear", 0x00000000 },                       -- 透明背景
  { "rect", 0, 0, 18, 8, 0xFFD32F2F },
  { "text", 1, 0, "19", 0xFFFFFFFF, 7, false },
  { "line", 2, 12, w - 5, 12, 0xFFFFD54F, 1 },
  { "text", 4, 14, "柳州", 0xFFE3F2FD, 3, true },
})
```

### 4.2 submit 命令

```lua
{ "clear", [背景色] }
{ "background", 背景色 }

{ "text", x, y, 文本, argb [, size [, vertical]] }
{ "rect", x, y, w, h, argb [, mode] }
{ "point", x, y, argb [, size [, mode]] }
{ "line", x1, y1, x2, y2, argb [, thickness [, mode]] }

{ "pulse"|"toggle", idOrName }
{ "analog", idOrName, 0..15 }
{ "state", idOrName, 0|1 }
{ "pose", idOrName, rx,ry,rz,tx,ty,tz [, time [, easing]] }
```

- 坐标单位是**屏幕像素**，左上角 `(0,0)`；
- 颜色是 ARGB，例如 `0xFFFF0000` 红色；
- `mode` 默认 `over`，可传 `sub`（用背景色擦除）；
- `vertical=true` 时文字逐字竖排；
- `submit` 是**整帧替换**；要增量绘制再用旧方法。

### 4.3 旧式单条 API

```lua
term.clear(0x00000000)
term.setBackground(0x00000000)
term.drawText(1, 1, "文字", 0xFFFFFFFF, 6, false)
term.drawRect(0, 0, 10, 5, 0x80FF0000, "over")
term.drawPoint(5, 5, 0xFFFFFFFF, 1, "over")
term.drawLine(0, 0, 20, 20, 0xFFFFFFFF, 1, "over")
term.flush()
```

### 4.4 背景与擦除

- 默认背景**透明**；
- `clear(0)` 保持透明；
- `clear(0xFF101018)` 设置不透明深色；
- 不透明背景下 `sub` 才会用背景色擦除。

### 4.5 中文

Lua 文件直接写 UTF-8 中文即可；外设在 `drawText`/`submit` 入口会还原
CC 字节串（ISO-8859-1/Windows-1252 → UTF-8）。

---

## 5. 事件

```lua
while true do
  local event, p1, p2 = os.pullEvent()
  if event == "anim_state" then
    -- 动画状态变化
  elseif event == "anim_attach" then
    -- body/屏幕绑定变化
  end
end
```

### 5.1 同时监听多个动画

所有动画共用一个 `anim_state` 事件名，用 UUID 分发即可：

```lua
local handlers = {}

local function watch(name, fn)
  local s = term.getState(name)
  if not s then error("找不到动画 " .. name) end
  handlers[s.id] = { name = name, fn = fn }
end

watch("anim_4", function(running)
  if not running then
    now = now + 1
    draw()
  end
end)

watch("anim_5", function(running)
  if not running then
    now = now - 1
    draw()
  end
end)

while true do
  local event, id, t, output, running = os.pullEvent()
  if event == "anim_state" then
    local h = handlers[id]
    if h then h.fn(running, t, output) end
  end
end
```

注意：

- 不要在循环里为每个动画各调用一次阻塞的 `os.pullEvent("anim_state")`；
- `anim_state` 在 t 每 tick 变化时都会发，只处理 `running=false`；
- **不同动画不隔离 Lua 状态**。如果 `anim_4` 做 `+1`、`anim_5` 做 `-1`，
  两次脉冲都结束时站号会加一再减一，看起来没变化；
- 方向键/两个模型如果是独立 HUD，请用各自独立的 `now`；
- 如果两个动画属于同一个动作，让两个 handler 做同一方向，或只让一个驱动。

---

## 6. 完整示例

```lua
local term = peripheral.find("sable_terminal")
assert(term)

local a = "anim_1"
local ae = "anim_1"

-- 动画：设置 CC 模式后连续动作
local function moveTo(rx, ry, rz, tx, ty, tz, seconds, easing)
  term.setPose(a, rx, ry, rz, tx, ty, tz, seconds, easing)
end

-- 屏幕：整帧提交
local function draw()
  term.submit({
    { "clear", 0x00000000 },
    { "text", 2, 2, "CC", 0xFFFFFFFF, 6, false },
    { "text", 2, 10, "任意姿态", 0xFF80D8FF, 4, false },
    { "rect", 0, 0, 2, 2, 0xFF00E676 },
  })
end

draw()
moveTo(0, 0, 90, 2, 0, 0, 1.0, "ease_in_out")
```

---

## 7. 排错

| 现象 | 检查 |
| --- | --- |
| `peripheral.find` 为 nil | 方块没放/CC 未安装/外设未注册 |
| `bindScreen` 找不到 | 文字左栏注册名；日志 `[terminal] bind screen failed` |
| 动画没反应 | 模式是否为对应模式；CC 模式必须用 `setPose` |
| `setPose` 返回 false | 名称、body、距离、模式是否为 `cc` |
| 文字乱码 | 用最新外设版本；中文直接写 UTF-8 |
| 屏幕黑底 | `clear(0)` 或 `submit` 里 `{"clear", 0}` |
| 逐条 draw 很慢 | 改用 `submit` |
| 两个动画结束后 HUD 没变化 | 两个 handler 对同一个 `now` 做了 `+1` 和 `-1`，互相抵消；改成独立状态或只保留一个方向 |

日志关键字：

```text
[terminal] bind screen=...
[terminal] getSize ... -> WxH
[terminal] lua flush screen=... ops=... ok=true
```
