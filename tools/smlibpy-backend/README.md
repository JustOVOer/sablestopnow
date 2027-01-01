# SMLibPy 后端测试、sidecar 原型与 S3 生产候选

本目录是 `docs/几何后端分离与SMLibPy接入方案.md` 的配套测试程序和 Python sidecar
候选实现。当前它仍不接入 Gradle 构建，mod 运行时也还没有引用；Java 侧
`SmlibKernel` 客户端在 S3 后续步骤接入。

目标：先用手上现有的全部功能去验证候选后端 `smlibpy 0.6.2`，并把未来中间层
最容易踩的坑钉住：

- 草图的线/圆弧/圆/三次贝塞尔/带孔/多区域 → 拉伸；
- 单面、对称、双向拉伸的接口映射；
- 旋转（任意面内轴、整圈/部分、偏移轴、圆→圆环面）；
- 拉伸切割、旋转切割、整圈切割、并/交/多刀、分割成多个实体、空结果；
- 圆角：直线棱、多个棱/角、圆弧棱、凹棱、0.05/0.07 格小半径；
- 镜像/平移/旋转/等比缩放（对应克隆、阵列、镜像）；
- 拓扑：面类型/面积/法线/环、棱类型/端点/圆弧中心/凸凹、面名与历史选择；
- 渲染所需网格：全局面网格、逐面分组、逐角法线、绝对弦高容差；
- 精确体积/表面积/惯性（必须与近似网格体积分开）；
- 精确射线求交；
- NURBS 数据（平面/圆柱/圆锥/球/圆环/贝塞尔拉伸）；
- `.smp` 无损往返（仅作能力验证，存档仍以特征参数为准）；
- 2e7 坐标下的精度问题及“局部标准坐标系”的必要性；
- 一个 stdio sidecar 原型：协议帧、坐标换算、句柄生命周期、跨重启恢复、
  批量网格传输与错误返回。

## 环境与运行

已验证环境：Windows x64、Python 3.14.7、`smlibpy 0.6.2`（`cp314-win_amd64`
wheel）。包要求 Python >= 3.10，发布包提供 Windows / Linux / macOS 的
CPython 3.10–3.15 wheel。

```powershell
# 仓库根目录；venv 放在已被 .gitignore 忽略的 .dsh-tmp 下
python -m venv .dsh-tmp\smlibpy-venv
.dsh-tmp\smlibpy-venv\Scripts\python.exe -m pip install -r tools\smlibpy-backend\requirements.txt

# 全部测试（当前 68 项：能力 47 + 原型桥接 8 + S3 生产 sidecar 13）
.dsh-tmp\smlibpy-venv\Scripts\python.exe -m unittest discover -s tools\smlibpy-backend -p "test_*.py" -v
```

只跑几何能力、原型桥接或 S3 sidecar：

```powershell
.dsh-tmp\smlibpy-venv\Scripts\python.exe -m unittest discover -s tools\smlibpy-backend -p "test_capabilities.py" -v
.dsh-tmp\smlibpy-venv\Scripts\python.exe -m unittest discover -s tools\smlibpy-backend -p "test_bridge_contract.py" -v
.dsh-tmp\smlibpy-venv\Scripts\python.exe -m unittest discover -s tools\smlibpy-backend -p "test_sidecar.py" -v
```

需要网络下载 wheel / numpy 才能首次安装；运行测试不需要网络。

## 文件

| 文件 | 作用 |
|---|---|
| `requirements.txt` | 固定 `smlibpy==0.6.2`（numpy 自动作为依赖） |
| `test_capabilities.py` | 逐项验证现有功能对应的 smlibpy 能力、数值正确性和接口数据 |
| `sidecar_prototype.py` | 仅测试用的 JSON-lines stdio sidecar 原型 |
| `test_bridge_contract.py` | 启动真实子进程验证握手、坐标换算、句柄、错误与重启语义 |
| `sidecar.py` | S3 生产候选：JSON-lines 协议、握手、精确保留 Line/Arc/Circle/Bezier 的 Profile2D、局部标准坐标系、extrude/revolve/boolean/transform/fillet/bake/measure/release |
| `test_sidecar.py` | S3 sidecar 契约测试（13 项）：握手、孔板大坐标、旋转、布尔/空结果、变换、圆角与 bake、精确圆弧/贝塞尔、错误/释放/stdout 隔离、开放轮廓闭合、组合近极限圆角、凸凹混合圆角、闭合圆棱接缝无关、失效 EdgeRef 跳过 |

## 已确认的数据（本机、0.6.2、Python 3.14）

- `smlibpy` 协议：`MIT AND Apache-2.0 AND OFL-1.1`（包装 MIT，SMLib 内核
  Apache-2.0，字体 OFL；测试中通过包元数据断言）。
- 运行依赖：`numpy>=1.24`；清理 `__pycache__`、去掉 pip 后，`smlibpy + numpy`
  约 71.28 MB（smlibpy 22.94 + smlibpy.libs 0.90 + numpy 23.67 + numpy.libs 23.49
  + metadata 0.28；不含 Python 解释器）。`python -c "import smlibpy"` 冷启动约
  1.1–1.2 s（本机）。
- 发布打包实测（Windows x64，CPython 3.14.7 embeddable + 上述依赖）：整个目录解压
  95.93 MB，deflate zip 35.44 MB；embeddable Python 实际跑过全部 59 项能力测试。
  删除未使用的 mcp/skill、numpy f2py/testing/include、部分 CPython DLL/工具后，可降到
  解压 78.05 MB / zip 29.97 MB，59 项能力测试仍全部通过。
  只装依赖时 wheels 下载为 smlibpy 9.42 MB + numpy 14.28 MB = 23.70 MB。
- 许可提醒：smlibpy 0.6.2 是宽松许可（MIT + Apache-2.0 + OFL-1.1）。本项目自身已在
  2027-01-01 统一为 **MIT**（`LICENSE.md` / `mod_license` / jar 元数据一致）；发布包仍需
  随附 smlibpy/SMLib/numpy/（若打包）Python/Lato 的许可与 NOTICE，详见设计文档 §6.0.A。
- 典型耗时（本机，第二次及以后）：
  - 10×8×4 板 - Φ4 通孔：约 20–30 ms；加 0.05 格圆角约再 30 ms；
  - 20×16 圆角板 - 6 个孔 + 建面：约 60–190 ms（随机器负载波动）；
  - 该模型 1548 三角面：`tessellate` 约 130–270 ms，`face_meshes` 单独再花
    116–250 ms（生产桥应只调用一次分组网格，并缓存结果）；
  - `is_valid()` 约 30 ms，`check()` 约 140 ms（不要在每帧或每次求值都做）。
- sidecar 原型：20 次 ping 中位约 0.1–0.3 ms；单次 272 三角面 + 逐角法线的 JSON
  网格响应约 45 KB；进程启动约 1.2–2.0 s（随负载波动）。

## 测试中钉住的必要约束

1. **坐标规范化是硬性要求。** 在 `z≈2.0e7` 的模型坐标直接对 0.05 格圆角做
   `fillet`，0.6.2 会报 `KernelError`（"radius may be too large"）；把同一个
   形体的建模全部放在原点附近、最后再平移回 2e7，则 0.01–0.5 格圆角全部成功，
   体积和拓扑稳定。大于约 0.1 的布尔在 2e7 能过，但 0.02 的细刀切割会失败。
   ⇒ 中间层必须为每个零件定义维护一个局部标准坐标系；句柄内部存局部 B-rep，
   只在与前端交换时做平移。
2. **网格容差必须是绝对值。** smlibpy 默认容差取包围盒对角线的 0.1%；一个
   20 格模型的默认容差就是 0.02 格，大于 0.05/0.07 的圆角尺度。渲染默认应传
   绝对容差（建议 0.001–0.002 格、角度 15°），不能沿用相对默认值。
3. **物理质量的体积不能用网格体积。** 0.01 容差下三角网格体积与精确体积相差
   约 0.03%–0.1%，且依赖容差。必须用 `Part.volume` 的精确积分。
4. **`Edge.center()` 不是圆弧中心。** 圆弧/圆的中心是 `Edge.arc_center`；
   `Edge.center()` 是曲线上的参数中点。`Face.center()` 对曲面也可能不在面上，
   需要保证在面上时用 `Face.interior_point()`。
5. **边→相邻面没有公开 API。** 需要在协议层用 `Face.outer_wire()/inner_wires()`
   的边遍历生成邻接；`part.edges()` 不直接给出相邻面。
6. **逐顶点 UV 不能走 `Face.uv_at()`。** 18 个面各求一次就约 200 ms；逐三角
   顶点求 UV 不可接受。UV（沿轮廓弧长/旋转方向）应留在 Java 侧按面的语义
   （平面/圆柱/圆锥/圆环/拉伸/旋转）计算，或后续给 sidecar 增加批量参数化
   API；不能每帧或逐顶点过 Python。
7. **面/边编号只在自己的一次构建结果内有效。** SMLib 有 `new()/derived_from()/
   joining()` 历史标记，但没有可持久化的拓扑 ID。现有存档里的 `EdgeRef`
   （端点+法线+折线）必须由适配层在目标 B-rep 上按几何匹配解析；`sourceFace`
   继续沿用现有的几何回退方案。
8. **结果可能是空或非流形。** 完全切空的差集返回 0 面、`is_valid()==False`
   的 `Part`，不抛异常；布尔可能产生多个 `solids()`（当前渲染/动画网格可容纳）。
   中间层必须明确 `EMPTY` / `MULTI_SOLID` 语义。
9. **曲面/实体类型覆盖。** 平面、圆柱、圆锥、球、圆环、拉伸面都由内核精确表示，
   `Face.nurbs()` 可导出有理 NURBS；贝塞尔拉伸面是次数 (1,3) 的精确拉伸面。
10. **sidecar 隔离 stdout。** 原型先把 fd 1 复制为协议通道，再把原 fd 1 重定向到
    stderr，防止未来内核/依赖的 printf 污染帧。测试覆盖了此行为（否则原生代码
    一次输出就会让 JSON-lines 解析失败）。

## Java 客户端与端到端检查（S3）

Java 侧已新增 `geometry/smlib/SmlibKernelClient.java` 与 `SmlibKernel.java`，用 JSON-lines
协议启动并调用上面的 `sidecar.py`。开发/测试需要给 JVM 传：

```powershell
-Dsablestopnow.smlib.python=<python.exe>
-Dsablestopnow.smlib.sidecar=<repo>\tools\smlibpy-backend\sidecar.py
```

端到端 harness 是 `tools/SmlibKernelCheck.java`；`tools/verify-all.ps1` 的 `smlib` 块会在
本地 venv、`build/classes/java/main`、Gson 与 annotations 可用时自动编译并运行它
（20 项检查），缺失时打印 SKIP。开发路径使用外部 Python；发布路径使用下面的内嵌运行时。

S4 过渡后端 `SmlibGeometryBackend` 的 harness 是 `tools/SmlibBackendCheck.java`（117 项），
在同一 `smlib` 块中运行（需要 JOML 与 merged Minecraft artifact）；它把真实 Sketches/
Solids（多材料+cut+fillet、index 切割作用范围、Mirror/Pattern/Clone 副本、Clone 选中
材料/Cut/圆角子集、Fillet+Mirror、指向切割 id 的 Fillet 重新归属、镜像/阵列产物上的
Fillet、镜像/阵列的圆角源、Clone 产物上的 Fillet 引用（忽略）、Circle 拉伸圆柱、
Cone/Sphere/Torus 合成 UV）
交给 SMLib 后端并检查
`Placed` 网格/线框/体素碰撞盒、以及
`GeometryTopologyCache` 注册后 `Features.ofNow` 是否直接命中精确拓扑图。UV 由
`GeometryUvPolicy` 生成（平面侧面按草图法线对齐、圆柱面 radius*解缠角度+轴向 v、其他面
圆锥/球/圆环按轴/半径/主半径映射、其余三平面兜底；封盖仍由渲染侧平面投影）；harness 检查
box 侧面 UV 非零、半径 1 圆柱 u 跨度约 2π，以及合成 Cone/Sphere/Torus 面的 6 个有限 UV
值且两轴跨度 >0.05；尚未做实机视觉验证。内部开关为 `-Dsablestopnow.geometry.backend=smlib`；默认仍是
legacy，且不支持的特征整体回退 legacy。

**实机反馈修复第一轮（2027-01-01）**：真实存档离线回放暴露的圆角/切割问题已在
sidecar 与 `SmlibGeometryBackend` 修复：曲线 EdgeRef 按几何采样距离匹配（忽略旧网格
接缝，支持跨圆弧+样条链、被前序圆角截短/包含的棱与失效棱跳过并告警）；`TANGENT_CHAIN`
用 SMLib 原生 `tangent_chain()`，`propagate=False`；多棱/凸凹混合直接一次
`Part.fillet`；半径贴近几何极限时用 1e-4/5e-4/1e-3 相对容差重试；切割端面共面时外伸
0.02，布尔结果按 `[target-tool, target]` 体积区间校验并拒绝静默不切/异常小体积，失败
按 1.0005/1.002/1.005 扩张重试；旧整圈 `RevolutionCut` 轮廓贴轴的退化情形微移轴心后
重试；`Sketch.arcSweep` 接近 180° 时保留实际端点扫角。三份本地实机存档离线回放均为
0 次 legacy fallback（`新的世界2`、`新的世界`、`New World (1)`）；`New World (1)` 有 20+ 个
已不存在的圆角棱被跳过并记录 warning。仍需重建平台 jar 后在实机确认 CTM/高亮与外观，
且 UI 圆角/旋转预览等 legacy 曲面兼容路径尚未迁移。

S5 影子对比工具 `tools/SmlibParityCheck.java`（157 项，14 个场景）在同一 `smlib` 块中运行：
对同一套真实 Solid/Sketch 分别调用 `GeometryRuntime.legacy()` 与 `SmlibGeometryBackend`，
比较 `Placed` 数量/顺序/view id/index/shape 类、网格体积（相对差 ≤1e-5）和网格包围盒
（各轴 ≤1e-4）；当前结果 `SMLIB_PARITY_CHECK=OK checks=157`。进程内影子开关
`-Dsablestopnow.geometry.backend=shadow` 已可用（legacy 渲染 + Smlib 候选比较日志）；
但尚未实机/旧存档对比验证。

## 内嵌运行时打包（Windows x64 已实测；脚本支持其他平台目录）

`tools/package-smlib-runtime.ps1` 把准备好的 embeddable Python 目录 + `sidecar.py`
压成 `runtime.zip`，再由 `build.gradle` 放进平台 jar：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File tools\package-smlib-runtime.ps1 `
  -PythonDir .dsh-tmp\embed-slim -OutZip .dsh-tmp\smlib-runtime-win-x64.zip

cmd /c "gradlew.bat build --offline -Psablestopnow.smlibRuntimeZip=.dsh-tmp\smlib-runtime-win-x64.zip -Psablestopnow.smlibPlatform=windows-x86_64"
```

产物是 `build/libs/aeronautics-tweaks-toolkit-<version>-windows-x86_64.jar`，内含
`sablestopnow/smlib/windows-x86_64/runtime.zip`。`SmlibRuntimeResolver` 会把它解压到
用户目录缓存后启动；不设任何 Python 系统属性时，`SmlibKernelCheck` 直接用内嵌运行时
通过全部 20 项检查。本机 runtime.zip 为 32,288,577 字节，jar 为 36,929,995 字节。
打包脚本已通用化：`-PythonDir` 会按 `python.exe` / `python3` / `python` 自动识别
解释器（也可用 `-PythonExecutable` 显式指定），`-OutZip` 可指向任意平台文件名。
对准备好的 Linux/macOS 自包含 Python 目录可用同样的命令打包，再用对应的
`-Psablestopnow.smlibPlatform=linux-x86_64|linux-aarch64|macos-x86_64|macos-aarch64`
构建平台 jar；`SmlibRuntimeResolver` 解压时会为非 Windows 文件补可执行位。
**实际 Linux/macOS 运行时目录/zip 仍未制作，也未在对应系统实机验证**；Windows x64
路径已重新跑通（zip 32,288,577 字节）。

## 与生产代码的边界

本目录的 Python 源码不参与 Gradle 编译；`sidecar.py` 会被打进 `runtime.zip`。
`sidecar_prototype.py` 只是更早的测试原型。Java `SmlibKernel` 客户端/内嵌运行时
解析、sidecar 进程崩溃后下一次调用自动重启、请求超时后杀死 sidecar 已落地；
`sidecar_slow.py` 仅用于 `SMLIB_TIMEOUT_CHECK` 测试（不打包进玩家运行时）。取消/请求
优先级、长度前缀或二进制数组帧、Linux/macOS 运行时、实机挂载与 S4 消费端接入仍未完成。真正的中间层设计、分离点、迁移阶段和
风险清单见 `docs/几何后端分离与SMLibPy接入方案.md`；实机验收步骤与反馈格式见
`docs/SMLib后端实机验收清单.md`。
