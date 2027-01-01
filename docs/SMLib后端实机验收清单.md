# SMLib 后端实机验收清单

> 适用版本：当前开发树（1.21.1 / NeoForge / Java 21）。
> **当前默认后端仍是 legacy**；SMLib 与 shadow 都是内部测试开关。实机通过前不得切换默认。

## 1. 准备可测试的 Windows x64 平台 jar

运行时 zip 由已准备好的自包含 Python 目录生成：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\package-smlib-runtime.ps1 `
  -PythonDir .dsh-tmp\embed-slim -OutZip .dsh-tmp\smlib-runtime-win-x64.zip
```

构建带内嵌运行时的平台 jar：

```powershell
cmd /c "gradlew.bat build --offline -Psablestopnow.smlibRuntimeZip=.dsh-tmp\smlib-runtime-win-x64.zip -Psablestopnow.smlibPlatform=windows-x86_64"
```

产物：

```text
build\libs\aeronautics-tweaks-toolkit-<version>-windows-x86_64.jar
```

jar 内应包含：

```text
sablestopnow/smlib/windows-x86_64/runtime.zip
LICENSE.md
THIRD-PARTY-NOTICES.md
```

建议在**独立的测试实例**中验收，不要直接用有存档的主实例。

## 2. 启用后端

### 方式 A：平台 jar + 启动器 JVM 参数（推荐）

把平台 jar 放入测试实例的 `mods`，在启动器 JVM 参数中加入：

```text
-Dsablestopnow.geometry.backend=smlib
```

如果要做双后端影子对比，改为：

```text
-Dsablestopnow.geometry.backend=shadow
```

shadow 模式：legacy 负责渲染，SMLib 作为候选后端同步计算并只记录差异。

### 方式 B：开发机 `runClient`

```powershell
$env:JAVA_TOOL_OPTIONS = '-Dsablestopnow.geometry.backend=smlib'
cmd /c "gradlew.bat runClient --offline -Psablestopnow.smlibRuntimeZip=.dsh-tmp\smlib-runtime-win-x64.zip -Psablestopnow.smlibPlatform=windows-x86_64"
```

shadow 模式把环境变量中的 `smlib` 换成 `shadow`。

> 开发运行且未传 `smlibRuntimeZip` 时，可在启动参数中用
> `-Dsablestopnow.smlib.python=<python>` 和
> `-Dsablestopnow.smlib.sidecar=<sidecar.py>` 指定外部 Python（仅测试用）。

## 3. 日志观察

SMLib 模式在 `System.err` 输出：

```text
[sablestopnow][smlib] fallback legacy: ...
```

- 没有出现 fallback 行：本次模型求值走的是 SMLib。
- 出现 fallback 行：本次调用回退 legacy；请把该行完整内容一起报告。
- 日志最多打印 20 条 fallback，之后只提示一次抑制。

shadow 模式在 `System.err` 输出：

```text
[sablestopnow][shadow] ...
```

出现差异日志时请复制完整内容，包含 `Placed` 索引、体积或包围盒差异。

## 4. 验收清单

### 4.1 启动与旧存档

- [ ] 旧存档可正常打开（含 2e7 级远坐标模型）
- [ ] 已有小圆角 0.05 / 0.07 的模型正常显示
- [ ] 零件视图、模型视图、蓝图预览可打开
- [ ] 没有模型消失、几何碎片、悬空线框或明显破面

### 4.2 特征

- [ ] 拉伸 / 旋转材料
- [ ] 切割 / 旋转切割（含在不同 index 的材料上）
- [ ] 圆角：
  - [ ] 点击材料棱
  - [ ] 点击切割体表面后创建圆角
  - [ ] 镜像 / 阵列产物上的圆角
  - [ ] 镜像 / 阵列源列表包含圆角特征
- [ ] 镜像
- [ ] 阵列
- [ ] 克隆（仅材料 / 含切割 / 含圆角 / 多材料）
- [ ] 多材料 body
- [ ] 带外观贴图的模型

### 4.3 视觉与贴图

- [ ] 平面侧面贴图方向与平铺正常
- [ ] 封盖贴图正常（不应出现三角形向一点拉伸）
- [ ] 圆柱 / 圆孔贴图沿曲面平铺
- [ ] 圆锥 / 球 / 圆环面贴图正常
- [ ] 圆角带贴图正常（不应全黑或压到边框）
- [ ] 没有明显 UV 接缝/拉伸异常

### 4.4 拾取、配合、动画、碰撞

- [ ] 悬停面 / 棱 / 顶点高亮正确（面优先，Alt 反转）
- [ ] R9-1 场景：圆角圆柱面端部 / 边界可选
- [ ] 配合创建、编辑后重匹配、蓝图预览正常
- [ ] 动画分组（ModelGroups）与动画播放正常
- [ ] 碰撞代理与物理表现稳定
- [ ] 帧率/加载耗时可接受，没有渲染线程同步 sidecar 调用

### 4.5 shadow 模式

- [ ] 使用 shadow 模式跑一组真实模型
- [ ] `[sablestopnow][shadow]` 无差异日志
- [ ] 若出现差异日志，记录完整文本与对应模型

## 5. 已知限制（验收时请注意）

- 默认后端仍是 legacy；SMLib 只在显式 `-Dsablestopnow.geometry.backend=smlib` 时启用。
- 2027-01-01 实机反馈第一轮修复后，本地三份存档离线回放均 0 次 legacy fallback：
  圆角直接走 SMLib（组合多棱、凸凹混合、曲线链、近极限半径微缩重试），切割对共面
  刀面/退化旋转切割/整圈贴轴轮廓做了容错，精确圆弧扫角保留端点。仍以实际游戏日志
  为准。
- 旧存档中若某条圆角 EdgeRef 指向前序切割/圆角已经删除的棱，新后端会跳过该棱并打印
  `[sablestopnow][smlib] skipped stale fillet edge: ...`，不会让整个 body 回退；请留意
  模型是否有圆角确实缺失。
- 指向 Clone 产物的 Fillet EdgeRef 按旧后端语义忽略。
- 缺草图/空精确轮廓的材料或切割按旧语义跳过，不再整体回退；sidecar 启动/运行失败仍会
  整体回退 legacy。
- UV 尚未实机视觉验证；B 样条 / 自由曲面仍用三平面兜底。
- UI 的圆角预览/象限探测/旋转预览仍走 legacy 兼容方法（求值与导入/创建已走 SMLib）；
  曲面外观及预览仍需实机确认。
- Linux / macOS 运行时 zip 尚未制作与实机验证。

## 6. 反馈格式

请提供：

1. 后端模式：`smlib` 或 `shadow`
2. 存档/模型说明（可脱敏，说明包含哪些特征）
3. 是否出现 `[sablestopnow][smlib] fallback legacy` 日志，若有请全文复制
4. shadow 模式下的差异日志
5. 截图或录屏（贴图、圆角、拾取、动画、碰撞）
6. 复现步骤与是否可稳定复现
7. 日志文件位置（如启动器日志、`logs/latest.log`、`logs/debug.log`）

## 7. 本机打包冒烟验证记录（2027-01-01）

- 平台 jar：`build/libs/aeronautics-tweaks-toolkit-1.1.1-windows-x86_64.jar`
  （36,969,690 字节）
- jar 内确认存在：
  - `sablestopnow/smlib/windows-x86_64/runtime.zip`
  - `LICENSE.md`
  - `THIRD-PARTY-NOTICES.md`
- 使用全新 `user.home` 验证 jar 内嵌运行时被重新解压，不设置任何 Python 系统属性：
  - `SmlibKernelCheck`：`OK checks=20`
  - `SmlibBackendCheck`：`OK checks=94`
  - `SmlibParityCheck`：`OK checks=157`
- 以上验证只说明离线/无外部 Python 路径可运行；**仍需要真实游戏内验收**。

## 8. 实机反馈修复第一轮离线验证（2027-01-01，尚未重建平台 jar）

- 用户实机（`-Dsablestopnow.geometry.backend=smlib`）确认 JVM 系统属性与游戏子进程内嵌
  sidecar 生效；旧模型圆角大量触发 `[sablestopnow][smlib] fallback legacy: FILLET_FAILED`，
  随后日志抑制；反馈切割偶有残留面、CTM 边框只在悬停后出现且高亮滞后。
- 修复后离线回放本地存档：
  - `新的世界2`：0 次 fallback
  - `新的世界`：0 次 fallback
  - `New World (1)`：0 次 fallback；复杂模型 `7a3d91b1` 有 20+ 个已失效圆角棱被跳过并
    打印 `skipped stale fillet edge` warning
- 测试：Python 68 项（能力 47 + 桥接 8 + sidecar 13）全过；`SmlibBackendCheck` 117 项；
  `SmlibParityCheck` 157 项；均使用外部 venv sidecar 与实机存档数据。
- **运行时缓存**：内嵌运行时解压目录已从 `...-v1` 升为 `...-v2`（`SmlibRuntimeResolver.CACHE_FORMAT`），
  避免继续加载修复前的旧 `sidecar.py`；重开游戏首次求值模型时会自动重新解压。
- **待办**：用 2027-01-01 23:31 之后重建的 `build/libs/...windows-x86_64.jar`（或 runClient）
  在真实客户端确认圆角、切割、CTM 边框/高亮、UV 与预览；平台 jar 已包含新运行时。
