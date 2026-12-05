--[[
  柳州公交 19 路 · 车内报站 HUD（ComputerCraft: Tweaked 测试示例）

  用途：快速验证 sable_terminal 的文字/图形画布。
  站名为示例数据，可直接改 STATIONS。

  用法（CC 电脑）：
    1. 在模型上创建文字特征，放置控制终端并右键绑定；
    2. 把本文件复制到电脑，例如 /hud19.lua；
    3. 在 Lua 里：
         local hud = dofile("/hud19.lua")
         hud.draw()
         hud.depart()   -- 出发
         hud.arrive()   -- 到站（自动前进一站）
         hud.reset()    -- 重置到起点

  布局：
    左上角线路号 / 顶部线路名 + 当前站
    中部从左到右箭头
    箭头下方按 3 列排列全部站点，当前站高亮背景
]]

local M = {}

local ROUTE = "19"
local ROUTE_NAME = "柳州公交"
local STATIONS = {
  "火车站", "鱼峰路", "文惠路口", "五星步行街", "中医院",
  "龙城路", "广场路", "弯塘路", "三中路口", "白沙客运站",
  "胜利立交", "雀儿山公园", "柳北文化广场", "鹧鸪江路口", "香兰公交站",
}

local WHITE = 0xFFFFFFFF
local GRAY = 0xFFB0BEC5
local YELLOW = 0xFFFFD54F
local RED = 0xFFD32F2F
local BLUE = 0xFF1565C0
local BG = 0x00000000 -- 默认透明；需要深色底板时改成 0xFF0B1020

local current = 1
local status = "待发车"
local term = nil

local function ensureTerm()
  if term == nil then
    term = peripheral.find("sable_terminal")
  end
  if term == nil then
    error("找不到 sable_terminal：请把电脑贴着控制终端，并确认终端已绑定屏幕", 0)
  end
  local size = term.getSize()
  if (size.width or 0) <= 0 then
    -- 第一次调用时自动尝试最近的 body/屏幕；失败再报错。
    if not term.bindBody("nearest") or not term.bindScreen("nearest") then
      error("终端还没有绑定屏幕：先创建文字特征，再右键控制终端", 0)
    end
    size = term.getSize()
  end
  return term, size.width, size.height
end

local function stationListTop(height)
  return math.max(11, math.floor(height * 0.38))
end

local function emitOps(t, ops)
  -- 新版本：一个 submit 调用提交整帧，避免每条 draw 都等服务器主线程。
  if t.submit then
    t.submit(ops)
    return
  end
  -- 旧版本兜底
  for _, op in ipairs(ops) do
    local cmd = op[1]
    if cmd == "clear" then
      t.clear(op[2])
    elseif cmd == "background" then
      t.setBackground(op[2])
    elseif cmd == "text" then
      t.drawText(op[2], op[3], op[4], op[5], op[6], op[7])
    elseif cmd == "rect" then
      t.drawRect(op[2], op[3], op[4], op[5], op[6], op[7])
    elseif cmd == "point" then
      t.drawPoint(op[2], op[3], op[4], op[5], op[6])
    elseif cmd == "line" then
      t.drawLine(op[2], op[3], op[4], op[5], op[6], op[7], op[8])
    end
  end
  t.flush()
end

-- UTF-8 字符数：站名字体大小按“最长站名的字符数”算，不能按 #name（字节数）
local function charCount(s)
  local n = 0
  for _ in s:gmatch("[%z\1-\127\194-\244][\128-\191]*") do
    n = n + 1
  end
  return n
end

-- 空心圈：用 12 段折线画在箭头对应位置
local function addRing(add, cx, cy, radius, color)
  local segments = 12
  for k = 0, segments - 1 do
    local a0 = (math.pi * 2 * k) / segments
    local a1 = (math.pi * 2 * (k + 1)) / segments
    add("line",
        cx + math.cos(a0) * radius, cy + math.sin(a0) * radius,
        cx + math.cos(a1) * radius, cy + math.sin(a1) * radius,
        color, 1)
  end
end

function M.draw()
  local t, w, h = ensureTerm()
  local ops = {}
  local function add(...) ops[#ops + 1] = { ... } end

  add("clear", BG)

  -- 左上角线路号
  add("rect", 0, 0, 18, 8, RED)
  add("text", 1, 0, ROUTE, WHITE, 7, false)

  -- 线路名
  add("text", 20, 1, ROUTE_NAME, 0xFFE3F2FD, 4, false)

  -- 当前站（右上角）
  local cur = STATIONS[current] or "?"
  local statusText = "当前 " .. cur
  local statusX = math.max(34, w - 27)
  add("text", statusX, 1, statusText, YELLOW, 3.5, false)

  -- 运行状态（第二行，避免和线路名/箭头重叠）
  add("text", 20, 5, status, GRAY, 3, false)

  -- 中部：从左到右箭头
  local arrowY = math.max(9, math.floor(h * 0.30))
  add("line", 2, arrowY, w - 5, arrowY, YELLOW, 1)
  add("line", w - 5, arrowY, w - 9, arrowY - 3, YELLOW, 1)
  add("line", w - 5, arrowY, w - 9, arrowY + 3, YELLOW, 1)

  -- 箭头下方：站名竖向排版，从左到右排成一列列。
  -- 字号同时受“站数量（列宽）”和“最长站名（竖向高度）”限制。
  local top = arrowY + 4
  local count = #STATIONS
  local maxNameLen = 1
  for _, name in ipairs(STATIONS) do
    maxNameLen = math.max(maxNameLen, charCount(name))
  end
  local colW = math.max(2, math.floor((w - 2) / count))
  local size = math.max(1.4, math.min(4.0,
      colW * 0.90, (h - top - 1) / maxNameLen))
  local ringRadius = math.max(1.4, math.min(2.6, colW * 0.45))

  for i, name in ipairs(STATIONS) do
    local x0 = 1 + (i - 1) * colW
    local cx = x0 + colW * 0.5
    if i == current then
      -- 当前站窄背景条；空心圈画在箭头上
      add("rect", x0, top - 0.5, colW - 1, h - top, BLUE)
    end
    add("text", cx - size * 0.45, top, name,
        i == current and WHITE or GRAY, size, true)
    if i == current then
      addRing(add, cx, arrowY, ringRadius, WHITE)
    end
  end

  emitOps(t, ops)
  return true
end

-- 出发：显示运行态，不自动前进
function M.depart()
  status = "运行中"
  return M.draw()
end

-- 到站：前进一站并重绘；终点站停住
function M.arrive()
  if current < #STATIONS then
    current = current + 1
    status = "已到站"
  else
    status = "终点站"
  end
  return M.draw()
end

-- 重置：回到起点、待发车
function M.reset()
  current = 1
  status = "待发车"
  return M.draw()
end

-- 可选：手动跳到某一站（1 开始）
function M.setStation(index)
  index = tonumber(index) or 1
  current = math.max(1, math.min(#STATIONS, math.floor(index)))
  status = "已到站"
  return M.draw()
end

function M.current()
  return current, STATIONS[current], status
end

return M
