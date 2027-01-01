# 立体几何后端分离与 SMLibPy 接入方案

> 状态：**2027-01-01：许可已统一为 MIT；S0 完成；S1 门面/legacy/外部调用点已落地；S2 进行中：精确 Profile2D、GeometryKernel 契约 DTO、GeometryOutputAdapter 与 FeatureEvaluator.evaluateSelected 已落地，剩余 FeatureEvaluator 的 placeAll 编排与 legacy kernel；S3 已有 Python sidecar、Java SmlibKernel/客户端与 Windows x64 内嵌运行时 jar（20 项 Java 端到端检查全过），sidecar 进程死亡后下一次调用会自动重启，请求超时会杀死 sidecar；S4 已有过渡后端 SmlibGeometryBackend（多材料+cut+fillet+Mirror/Pattern/Clone + Java 侧 UV 第一阶段，默认 legacy，`-Dsablestopnow.geometry.backend=smlib` 内部开关，117 项检查全过）并让 `Features.of/ofNow` 直接消费其精确拓扑图；S5 已有 legacy-vs-Smlib 影子对比工具 SmlibParityCheck（157 项，14 个场景）与进程内影子开关 `-Dsablestopnow.geometry.backend=shadow`；实机验收清单见 `docs/SMLib后端实机验收清单.md`。实机反馈第一轮已修圆角/切割/退化旋转切割/精确圆弧等（3 份本地存档离线回放 0 次 legacy fallback，Python 68 项、BackendCheck 117 项、ParityCheck 157 项全过），详见 §7 末尾“S5 实机反馈修复第一轮”。**
> 日期：2027-01-01
> 关联需求：`NextStage/original_requirements.txt` 后端第 1 条（CSG/Manifold 后端分离）。
> 本轮结论：**可以引入 `smlibpy 0.6.2`，但不能把它当 Java 库直接塞进进程；必须经过
> “操作级中间层 + 独立 Python sidecar + 局部标准坐标系”。** 现有的草图、特征树、
> 装配/零件、UI 都不需要重写，需要拔掉的不是“全部几何代码”，而是
> **基础体生成 + 布尔 + 圆角 + 拓扑/网格/精确测量** 这一整块内核。
>
> 配套测试：`tools/smlibpy-backend/`（68 项全部通过：能力 47 + 原型桥接 8 + S3 sidecar 13，详见 §9）。
>
> **发布硬约束（2027-01-01 用户确认）**：最终发布的 mod 必须是玩家下载正确版本后
> 放进 `mods` 文件夹即可使用；**不能要求玩家自行安装 Python/Node，也不应依赖首次
> 启动联网下载运行时**。因此：
> - **按 OS/架构分发不同 jar**：每个平台 jar 自带运行时。Python sidecar 方案最快
>   落地（Windows x64 实测：未剪枝 35.44 MB / 剪枝后 29.97 MB 压缩；Linux/macOS
>   需另做各自运行时包）。
> - **单一通用 jar**：jar 内自带各目标平台原生库。这是 native JNI/JNA 路线，开发
>   工作量最大，但体积、启动和“拖入即用”体验最优；需要先做 Windows x64 原型。
> - **`smlibwasm` 目前不能作为发布方案**：必须把 JS/WASM 宿主一起稳定打进 jar 并
>   实测；目前没有 Java 宿主支持，Node sidecar 的运行时包比 Python 方案还大。
> - 外部 Python/Node 只用于开发与测试，不再是发布候选方案。
>
> **开工前最终确认（2027-01-01）**：发布形态 **A 已确定**——按 OS/架构分发自带
> Python 运行时的 mod jar。默认执行项与待解决项见下方“开工前确认清单”。

---

## 迁移要点速览

> 目标：把“操作/UI 已调好的前端”与“实体内核后端”分开，先零行为变化地分离
> CSG/Manifold，再用 smlibpy 精确 B-rep 内核替换整个实体几何后端。
> S0 只做方案/测试；S1 起开始改生产代码（门面 + legacy 分离，保持行为不变）。

| 归属 | 迁移要点 |
|---|---|
| **必须搬进后端** | 从精确 2D 轮廓生成实体（拉伸/旋转）；布尔（差/并/交、多刀、整圈）；圆角（直棱/圆弧棱/凹棱/多棱角部）；镜像/平移/旋转/等比缩放；精确拓扑（面/棱/顶点/环/邻接/解析参数）；分级三角网格；精确体积/面积/惯性；可选射线求交 |
| **必须留在前端** | 草图求解/约束/2D 轮廓提取、特征树顺序/依赖/操作语义、零件/装配/实例、UI/选择交互、渲染批处理与材质、UV 贴图映射、碰撞代理（盒子/体素/凸分解）、物理/动画/网络/存档 |
| **特征语义（留在 Java）** | `FeatureEvaluator` 从 `Solid.placeAll/evaluateSelected` 抽出：切割按 index 只作用上方材料；圆角按 `EdgeRef` 归属到具体实体/镜像/阵列/克隆；镜像/阵列/克隆复制评估后的源几何；`evaluateSelected` 只求选中特征；草图未同步/无区域时保持现有降级 |
| **接口** | 应用层门面 `ModelGeometryBackend.evaluate(...)`（返回兼容 `Placed` + 拓扑/精确测量）；内核接口 `GeometryKernel`：`extrude / revolve / booleanOp / fillet / transform / bake / measure / release` |
| **分离点** | `Solid` 拆出几何部分；`Csg/CsgMesh/ManifoldBridge/PlanarMerge/FilletCutter/FilletGeom` → `geometry.legacy`；`Extrude/Revolve` 的基础体生成迁后端；`SketchProfiles` 保留并新增精确曲线环；`Features` 改为消费后端拓扑；`ModelUi/CloneTool` 预览/包围盒改走门面；`SolidClientState/AssemblyMateService/ModelBlueprintCodec/碰撞服务` 只认门面 |
| **前端必须补** | 精确 `Profile2D`（线/圆/弧/贝塞尔，不采样）；Java 侧按面语义计算 UV（smlibpy 无网格 UV 且逐顶点 `uv_at` 太慢）；碰撞代理由前端网格生成；`EdgeRef` 用几何匹配 B-rep 棱；面/棱编号只在一轮求值内有效 |
| **后端必须处理** | 局部标准坐标系（2e7 坐标下 0.05 圆角/细刀布尔失败）；绝对网格容差；会话句柄/内容缓存；sidecar 协议/stdout 隔离/重启/版本握手；空结果/多实体/精确体积 |
| **阶段** | S0 本轮（审计/接口/测试）→ S1 纯分离旧后端（零行为变化）→ S2 FeatureEvaluator + 精确轮廓 → S3 smlibpy sidecar → S4 拓扑/渲染/UV/碰撞/预览接入 → S5 影子对比/实机/默认切换/清理 legacy |

## 发布视角速答（2027-01-01 实测，先看这里）

| 问题 | 结论 |
|---|---|
| **许可是否符合** | **已统一为 MIT（2027-01-01 用户确认）。** 之前仓库里 `LICENSE.md` 是误放的 PolyForm Shield 1.0.0、`gradle.properties` 是 MDK 默认 `All Rights Reserved`、`THIRD-PARTY-NOTICES.md` 写 MIT；现已全部改为 MIT，构建产物的 `mods.toml` 也声明 `license = "MIT"`，jar 内带 `LICENSE.md` 与 `THIRD-PARTY-NOTICES.md`。第三方组件 smlibpy（MIT）+ SMLib（Apache-2.0）+ numpy（BSD-3）+ Python（PSF）+ Lato（OFL-1.1）仍保留各自许可/NOTICE，不把它们错误宣称为单一 MIT。详见 §6.0.A。 |
| **兼容性** | **可以作为 Minecraft mod 的独立 sidecar 使用，不是 JVM 库。** Python 3.10–3.15；wheel 覆盖 Windows x86_64、Linux x86_64/aarch64、macOS 11+ x86_64/arm64，无 Windows ARM64/32 位。Java 21/NeoForge 1.21.1 无 classpath 冲突；客户端与专用服务器各需一份运行时。本机已用 Windows x64 + CPython 3.14.7 embeddable 跑过 59 项能力测试；Linux/macOS 仅确认有 wheel，未实机。详见 §6.0.B。 |
| **加入后体积** | 发布硬约束下必须自带运行时：Windows x64 自包含 sidecar **解压 95.93 MB / zip 35.44 MB**；安全剪枝后 **78.05 / 29.97 MB**（59 项能力测试仍通过）。当前 mod jar 4.71 MB；替换旧 Manifold 后带未剪枝 sidecar 约 **38–39 MB**，剪枝后约 **33–34 MB**（按平台拆 jar）。仅装依赖（用户自备 Python）的 23.70 MB wheel / 71.28 MB 解压仅作开发参考，**不符合发布硬约束**。单一通用 jar 若带全部平台 Python 运行时约 >150 MB 压缩，不推荐；若必须单 jar，走 native JNI。详见 §6.0.C / §6.0.D / §6.0.E。 |

---

## 开工前确认清单（2027-01-01，压缩上下文前必读）

### 已确认

- **发布形态 A**：每个 OS/架构一个自带 Python 运行时的 mod jar。玩家只下载正确
  平台对应的 jar，拖进 `mods` 即可使用；不要求玩家装 Python/Node，不做首次启动
  联网下载运行时。
- **首版默认平台**：Windows x64（当前开发/测试机与打包实测平台）；Linux x64、
  Linux aarch64、macOS x64/arm64 随后补各自运行时包；客户端与专用服务器使用
  同一个平台 jar；单人 integrated server 可以共用一个 sidecar。
- **开发/测试可使用外部 Python**；发布 jar 必须内嵌运行时（Python sidecar，按平台
  拆包，后续可按剪枝清单控制在约 30 MB 压缩/平台）。
- **S0 已完成**：接口、分离点、迁移方案与 smlibpy 0.6.2 可行性/55 项测试/Windows
  运行时打包验证；生产代码尚未改。
- **项目许可证 = MIT（2027-01-01 用户确认）**：`LICENSE.md` 已换成 MIT
  （Copyright (c) 2026 JustOVOer），`gradle.properties` 的 `mod_license=MIT`；
  `THIRD-PARTY-NOTICES.md` / `README*` 对齐；jar 内已带 `LICENSE.md` 与
  `THIRD-PARTY-NOTICES.md`；`TEMPLATE_LICENSE.txt` 只属于 NeoForge MDK 模板。

### 默认执行（如无异议，开工按此；有异议请在压缩上下文前指出）

1. **替换范围**：整套实体内核（基础体+布尔+圆角+变换+精确拓扑/网格/测量），不只
   换布尔/Manifold；原因见 §0.2（否则基础体是三角网格，NURBS 在入口丢失）。
2. **语义归属**：特征顺序/依赖/切割作用范围/圆角 `EdgeRef` 归属/镜像/阵列/克隆/
   `evaluateSelected` 留在 Java 的 `FeatureEvaluator`；UV 贴图、碰撞代理（盒子/
   体素/凸分解）、渲染、物理、动画留在前端；后端输出精确拓扑、网格和精确体积。
3. **接口分层**：应用层门面 `ModelGeometryBackend` + 内核接口 `GeometryKernel`；
   S1 先用 `LegacyGeometryBackend` 包住现有实现（零行为变化），S3 再接 SMLib
   sidecar；UI/服务器/蓝图只认门面。
4. **服务器碰撞**：S1 保留当前“原始基元”行为；“改用已求值几何”作为独立修复条目，
   不在分离提交中顺手改。
5. **S1 顺序**：建立 `geometry.api/legacy` 包与门面 → 把 CSG/Manifold/Fillet/
   PlanarMerge 收敛到 legacy → 路由预览/bounds/服务端调用 → 加依赖检查 →
   跑 `verify-all` 与既有测试、对照基线。之后再进入 S2（FeatureEvaluator + 精确
   轮廓）、S3（smlibpy sidecar）、S4（拓扑/UV/碰撞接入）、S5（影子/实机/切换/
   清理 legacy）。
6. **上下文/记忆同步**：每完成一个阶段或关键修复，更新本文件 §7 与本任务的
   Engramory 项目笔记（`SableStopNow几何后端迁移`）；上下文压缩前后先读这两处。

### 发布前必须解决/待确认

- ~~仓库自身许可声明冲突~~ **已解决（2027-01-01）**：项目自身许可已统一为 MIT；
  仍需在 S3/S5 随包补齐 smlibpy / SMLib(Apache-2.0) / numpy(BSD) / Python(PSF) /
  Lato(OFL) 的第三方许可/NOTICE（§6.0.A），但不再是项目自身许可不明。
- Linux/macOS 运行时包与全平台打包排期（首版先 Windows x64）。
- 以上默认执行项若有异议，请在开工前提出；否则按默认执行。

### 下次开工第一步（压缩上下文后从这里继续）

读本文件顶部 + 本节 + §7，再读 Engramory 项目笔记；确认最新提交与工作树。
**S1 已完成**：`geometry.api` 门面、`GeometryRuntime`、`LegacyGeometryBackend`、
旧类迁入 `geometry.legacy`、UI/服务端/蓝图/Features/Revolve/SketchProfiles 走门面、
`GeometryBoundaryCheck.ps1`、`verify-all` PASS。**S1 过渡例外**：`Solid.java` 内部仍
直接引用 legacy（边界检查显式例外），随 S2 抽 FeatureEvaluator 时移除。
**S2 已完成**：`SketchProfiles.findExactProfile`（Line/Arc/Circle/Bezier 精确保留）、
`geometry.api` 的 `Profile2D/Region2D/Curve2D`、`GeometryKernel` 与全部请求/输出/错误
DTO、`GeometryOutputAdapter`（网格逐角法线 / Features.Graph）、
`FeatureEvaluator.evaluateSelected`/`selectedBounds`（克隆子集语义与缓存已迁出）、离线
`GeometryContractCheck`（57 项）通过；`verify-all -Only sketch` PASS。
**S2 剩余**：`FeatureEvaluator` 的 `placeAll` 特征编排、legacy kernel 实现。
**S3 已进展**：Python sidecar 候选通过 8 项测试；Java `SmlibKernel` 客户端/内核已完成，
Java→sidecar 20 项检查通过；Windows x64 内嵌运行时已打包进平台 jar，并从 jar 内解出后
再次通过 20 项检查。**S4 过渡后端 `SmlibGeometryBackend` 已支持多材料+cut+fillet+Mirror/Pattern/Clone（94 项检查），
经 `-Dsablestopnow.geometry.backend=smlib` 内部开关启用；默认仍是 legacy。`Features.of/ofNow`
已优先消费后端注册的精确拓扑图，UV/拾取/动画/碰撞消费者仍待接入。** 下一步是
Linux/macOS 运行时、进程监督强化、S2 剩余的 FeatureEvaluator.placeAll/LegacyGeometryKernel，
以及 S4 的 UV/拾取/动画/碰撞适配接入；仍不得在实机验收前切换默认后端或移除 legacy。

---

## 0. 先回答三个问题

### 0.1 能不能引入 smlibpy？

**能。** 在本机（Windows x64 / Python 3.14.7）安装 `smlibpy 0.6.2` 后，已用测试覆盖
当前功能的全部成形方式、布尔、圆角、镜像/阵列/克隆、拓扑、逐面网格、精确测量、
NURBS 数据与 sidecar 协议。组件许可为 **MIT（smlibpy 包装）+ Apache-2.0（SMLib 内核）**
（字体另带 OFL-1.1；numpy 为 BSD-3；打包 Python 时另带 PSF 声明）。这些均为宽松许可，
没有 GPL/LGPL copyleft，可用于公开发布的 Minecraft mod；**但本项目仓库自身的许可声明
目前互相冲突（`LICENSE.md`=PolyForm Shield 1.0.0、`gradle.properties`=All Rights Reserved、
`THIRD-PARTY-NOTICES.md` 写 MIT），发布前必须先统一**，详见 §6.0.A。
旧 `docs/nurbs-unification-design.md` 里“不能引第三方 NURBS 内核”的结论对 OCCT / SISL
成立，但对 Apache-2.0 的 SMLib 不成立，应按本文更新。

但有两个非技术性前提必须承认：

1. **它只有 Python 绑定，没有 Java 绑定。** 需要启动 Python 子进程（sidecar），
   或者以后另做 SMLib 的 JNI 包装。直接把 `smlibpy` 放进 Minecraft JVM 不可行。
2. **运行体积与外部依赖。** 清理 `__pycache__` 后 `smlibpy + numpy` 约 71.3 MB；
   自包含 Windows x64 sidecar（另带 CPython 3.14.7 embeddable）解压 95.93 MB、
   压缩 zip 35.44 MB；安全剪枝后解压 78.05 MB / 压缩 29.97 MB；冷导入约 1.1–1.2 秒。
   按顶部发布硬约束，**发布版必须自带运行时**；Python sidecar 只能以“按 OS/架构
   自带运行时的 jar”形态发布，是否接受平台分包、还是必须单一通用 jar（走 native
   JNI）需拍板。完整数字见 §6.0，路线对比见 §6.0.E。

### 0.2 应该分离到什么程度？

**建议把整套“草图轮廓 → 实体”的实体内核都交给后端**，不只是把布尔和 Manifold 换掉：

- 拉伸/旋转的**基础实体**必须由后端从 2D 轮廓直接生成精确 B-rep；否则如果继续由
  现有 Java 代码生成三角网格，再送给 smlibpy，后端拿到的只是多面体，NURBS 精确性在
  入口就丢了。
- 因此后端的接口应覆盖：**拉伸、旋转、布尔（差/并/交）、圆角、变换（镜像/平移/
  旋转/等比缩放）、网格化、精确拓扑、精确测量**。
- 前端保留：**草图求解、轮廓提取、特征顺序/依赖/选择语义、零件与装配、渲染提交、
  贴图映射、碰撞代理、物理、动画、网络与存档**。

### 0.3 现有操作逻辑是否要重写？

**不要。** 现有 `Solid.placeAll` 里最宝贵的部分是“哪些切割作用于哪些材料、圆角作用
在谁的棱、镜像/阵列/克隆复制哪些特征、序号语义”等**应用级规则**。这些规则应留在
Java，后端只提供几何原语。`Solid.placeAll` 具体实现要拆，但拆分目标是把“算几何”
换成内核调用，不是让 Python 重新实现特征树。

---

## 1. 本轮范围与依据

本轮只做：

1. 盘点当前几何实现、所有调用方、预览/服务端等间接路径；
2. 定义后端接口（两层：应用层门面 + 内核操作接口）；
3. 给出分离点、目标包结构、分阶段迁移与验收方案；
4. 用 `tools/smlibpy-backend/` 的 55 项测试确认 smlibpy 0.6.2 能覆盖当前功能；
5. 评价 smlibpy 的运行时、许可、坐标精度、拓扑、UV、性能等约束。

本轮不做：

- 不修改任何 `src/main/java` 生产代码；
- 不改 `verify-all.ps1` 的默认门禁（Python 测试不强制加入 Gradle/CI，等后端落地后再
  决定是否加可选块）；
- 不实现生产级 sidecar 协议/打包，不在存档格式里写后端数据。

依据：用户 2027-01-01 的指示“先确认接口、分离点和方案，并确认可以引入 smlibpy，
先不动代码，不过可以写测试程序”。旧需求原文“只分离、不改逻辑”仍然约束第一阶段；
替换 smlibpy 是第二阶段及之后的事，不得把两件事混在一个提交里。

---

## 2. 现状审计

### 2.1 数据流与几何入口

```text
Sketch（2D 约束/图元/平面）
   │  SketchProfiles.findLoops/nest（采样成多边形环、含孔/多区域）
   ▼
Solid 特征记录（Extrusion / Revolution / Cut / RevolutionCut / Fillet /
               Mirror / Pattern / Clone / Plane / TriggerPoint / Text）
   │
   ├── Solid.placeAll（客户端渲染、服务端配合验证、蓝图）
   │     ├─ Extrude/SolidMesh.build、Revolve.mesh            （基础体网格/盒子）
   │     ├─ Csg / CsgMesh                                   （csg.js BSP）
   │     ├─ ManifoldBridge（JNA 原生 Manifold）              （差集/整圈旋转体/2D）
   │     ├─ PlanarMerge（Manifold 2D 合并 + UV 保留）
   │     ├─ FilletCutter / FilletGeom（扫掠圆角、阶梯盒）
   │     ├─ Solid.ensureOutward/mergePlanarFaces/...        （大量修补）
   │     └─ MeshRepair.fillSmallHoles
   │     → Placed { boxes, edges, mesh, planeNormal }
   │
   ├── Solid.evaluateSelected（克隆工具预览）
   │
   ├── Solid.mesh / Solid.orientedBoxes / Solid.volume
   │     └─ 服务器碰撞（SolidCollisionService / VoxelCollisionService）
   │
   └── 直接调用点：ModelUi（旋转、圆角预览）、CloneTool、Revolve.mesh 等
        └─ 绕过 placeAll 的“几何生成”调用

消费方（都不能因为换后端而破）
├─ 渲染：SolidClientState → SketchRenderer → SolidUv / SolidRenderMeshCache
├─ 拓扑/拾取：Features（网格重建 Graph）→ GeomPick / MateGeometryMath / FeatureHover /
│             AssemblyMateRenderer / TriggerClient
├─ 动画：ModelGroups、AnimClient（按网格连通分量、按三角形命中的动画组）
├─ 放置：PartPlacement（用 Placed.boxes 求包围盒/碰撞）
├─ 服务端配合校验：AssemblyMateService（Solid.placeAll → Features.ofNow）
├─ 蓝图：ModelBlueprintCodec（Solid.placeAll）
└─ 零件实例：SolidClientState 按零件定义/body 缓存 + 实例变换
```

关键事实：当前 `Solid.Placed` 是**渲染/碰撞/拾取的兼容 DTO**，并不是几何真相；很多
消费者会从 `mesh` 再反推拓扑（`Features`），这是没有 B-rep 拓扑时的权宜之计。换用
smlibpy 后，**拓扑应由 B-rep 直接给出**，而不是继续从三角网格猜。

### 2.2 已实现、必须保持的功能矩阵

| 分类 | 当前实现位置 | 关键行为/参数 | 对后端的要求 |
|---|---|---|---|
| 草图图元 | `Sketch.EntityKind` | LINE / CIRCLE / ARC / BEZIER（POINT 不参与轮廓）；construction/reference 不进轮廓；支持辅助线 | 接收精确 2D 线/圆弧/圆/三次贝塞尔；可以三角化但必须保留精确曲线 |
| 轮廓 | `SketchProfiles.findLoops`, `nest` | 端点焊接 1e-4；圆单独成环；外环/孔；多分离区域；开链丢弃；采样 RENDER=48/32、COLLISION=8 | 需要外环+孔+多区域；不能再用多边形近似代替精确轮廓（否则圆弧→圆柱/圆环面丢失） |
| 拉伸 | `Extrude`, `SolidMesh.build` | ONE_SIDED / SYMMETRIC / TWO_SIDED；深度范围；任意草图平面 | 用局部平面映射出三种深度模式；生成精确柱面/拉伸面 |
| 旋转 | `Revolve`, `Revolve.mesh` | 平面内任意轴（axisU/V+dirU/V）、角度 0.1–360、方向正负、整圈/部分、圆→圆环面 | 任意面内轴、正负角、整圈/部分；轴穿过轮廓要报错 |
| 切割 | `Shape.Cut`, `Shape.RevolutionCut` | 拉伸/旋转切割；按 `index` 只切它上方的材料；同一 body 的切割收集 | 布尔差集；多工具；整圈切割直接支持（旧后端需要拆半圈） |
| 圆角 | `Shape.Fillet`, `EdgeRef` | 等半径；直线/曲线棱（曲线存折线+两面法线）；多个棱一起；凸/凹；圆弧棱 | 能够用几何选择器匹配 B-rep 棱；多棱联合圆角；凹棱/圆弧棱/小半径 |
| 镜像 | `Shape.Mirror` | 平面点+法线；源特征；跟随基准面；反射后的切割/圆角 | 镜像变换；反射后保持实体有效/NURBS 精确 |
| 阵列 | `Shape.Pattern` | 1–3 个方向 × 次数 × 间距；产物不单列树行 | 平移变换；多个副本（可用多个 handle/一次批量） |
| 克隆 | `Shape.Clone` | 平移+绕公共中心三轴旋转+等比缩放；只取选中特征；`evaluateSelected` | 刚体变换+等比缩放；可对选中特征单独求值 |
| 基准面/触发点/文字 | `Shape.Plane/TriggerPoint/Text` | 不产生实体；引用源实体/面；按面高亮/触发 | 无需内核实体；但其面/点引用来自拓扑输出 |
| 拓扑 | `Features`（从网格重建） | 平面/曲面、面法线/区域、边界环、棱、顶点；供拾取和配合 | B-rep 直接给出精确面/棱/顶点/环/邻接；可构建现有 `Features.Graph` |
| 渲染网格 | `SolidMesh.build`, `Revolve.mesh`, `SolidUv` | 顶点位置/法线/UV（方块单位）；侧面沿轮廓弧长、旋转沿角度弧长；逐面高亮/贴图 | 分级 LOD 三角网格；逐角法线；面分组；**UV 由前端算** |
| 物理 | `Solid.orientedBoxes`, `Solid.volume`, `SolidCollision` | OBB/体素；质量用解析体积；碰撞代理与视觉分开 | 精确体积、bbox、组件数；网格供前端生成碰撞代理 |
| 配合/拾取 | `MateGeometryMath`, `GeomPick` | 面/圆柱轴/线/圆/点；优先级 面>线>点，Alt 反转 | 精确面类型（plane/cylinder/…）、面法线/轴向/半径/棱中心/凸凹/邻面 |
| 动画 | `ModelGroups`, `AnimClient` | 按焊接顶点连通分量、按面序号/三角形命中 | 网格位置/索引；允许顶点重复，但要保留面序号语义和连通件 |
| 缓存/异步 | `SolidClientState` | 按定义/body 的几何签名，后台 worker，last-good | 请求必须可异步、可合并/取消；缓存按内容 |

### 2.3 几何实现与耦合点清单

> 这里是“拔哪几根线”的清单。`Solid.java` 同时存数据与几何，是最大的一处。

| 文件 / 类 | 与旧后端的耦合 | 建议归属 |
|---|---|---|
| `sketch/Solid.java` | 顶部 import `Csg`/`CsgMesh`；`placeAllLocked` / `evaluateSelectedLocked` 内混有特征顺序语义、基础体生成、切割/圆角、布尔失败回退、平面合并、镜像/阵列/克隆、补洞；反射调用 `ManifoldBridge` | 数据记录/序列化保留在领域层；“几何部分”拆到 `geometry.eval` 与 `geometry.legacy`；特征顺序/依赖语义放到独立 `FeatureEvaluator` |
| `sketch/csg/Csg.java`（csg.js 移植） | `Solid` 内的所有布尔、交集、并集、朝向修补 | 整体移到 `geometry.legacy`；新后端不依赖它 |
| `sketch/csg/CsgMesh.java` | 网格↔CSG 多边形、UV 保留、`sharpEdges`、`bounds` | 同上；`CloneTool` 目前也直接用它算 bounds，要改走门面 |
| `client/manifold/ManifoldBridge.java` | JNA + 打包的 `manifold.dll`；`difference/revolve/unionAndTriangulate/triangulateContours/unionContours/planar merge` | 整体移到 `geometry.legacy`；SMLib 后端不需要它，后续阶段删除 |
| `client/manifold/PlanarMerge.java` | 依赖 `Csg` + `ManifoldBridge`，共面三角形合并/UV 回填 | 移到 legacy；SMLib 不需要（B-rep 合并面由内核完成） |
| `sketch/Extrude.java`、`sketch/SolidMesh.java` | 基础体网格生成；`boxesOf`/`prismEdges`/`prismSideFaces`/`chordBoxes` 同时供预览、碰撞和渲染 | 基础体生成 → 内核/legacy；**碰撞代理与预览线框**留在前端适配器（消费后端网格/轮廓） |
| `sketch/Revolve.java` | 旋转网格生成；内部优选 `ManifoldBridge.revolve`；供渲染、碰撞、预览 | 基础体生成 → 内核/legacy；轴参数解析/碰撞代理保留前端 |
| `sketch/FilletCutter.java`、`FilletGeom.java` | 扫掠圆角、边缘信息、圆角阶梯盒；`ModelUi` 直接调用做预览 | legacy 后端/预览 old path；新后端用 `fillet` 一次性生成结果并用其结果做预览 |
| `sketch/SketchProfiles.java` | 轮廓提取（前端保留）；但 `triangulate` 的兜底调用 `ManifoldBridge.triangulateContours` | 轮廓提取保留并升级为精确曲线输出；2D 三角化/面生成改走后端 `tessellate` 或由 legacy 提供 |
| `sketch/Features.java` | 从网格重建面/边；`unionContours` 反射调用 `ManifoldBridge` | 消费后端拓扑；临时保留 legacy 网格重建作为回退；不再直接依赖 Manifold |
| `sketch/SolidCollision.java` | 从网格体素化/OBB；纯前端物理代理 | 留在前端；输入改为后端的精确/分级网格与精确体积 |
| `sketch/SolidUv.java`、`SketchRenderer.java`、`SolidRenderMeshCache.java` | 消费网格 UV/法线/面分组 | 留在前端；接入后端网格后保持贴图行为（需专门验收，见 §4.4） |
| `client/model/ModelUi.java` | 直接调用 `Revolve.mesh`、`FilletCutter.*`、`SolidMesh.build` 做预览 | 预览改为门面/后端 `bake`（可共用缓存）；UI 交互代码保留 |
| `client/model/CloneTool.java` | 直接调用 `Solid.evaluateSelected`、`SolidMesh.build`、`Revolve.mesh`、`CsgMesh.bounds` | 改为门面；不再 import legacy CSG |
| `sketch/SolidClientState.java` | 已有后台 worker + 签名缓存；调用 `Solid.placeAll` | 保留机制，只把求值调用换成门面；请求加入 revision/取消 |
| `server/SolidCollisionService.java`、`server/VoxelCollisionService.java` | 直接用 `solid.orientedBoxes/mesh/volume`（当前不是 `placeAll` 后的结果） | 改用门面/精确结果；这是需要单独确认的行为差异（见 §2.5） |
| `server/AssemblyMateService.java`、`ModelBlueprintCodec` | 调用 `Solid.placeAll`、`Features.ofNow` | 保持调用门面；后端失败时按现有错误语义处理 |

### 2.4 特殊的现状：预览与服务端是“隐藏调用方”

如果只改 `Solid.placeAll`，换后端后会出现“最终结果正确、但预览还是旧的”或“客户端
正确、服务器碰撞还是旧的”。必须一起进清单：

- `ModelUi` 里旋转预览直接 `Revolve.mesh`；圆角预览直接用 `FilletCutter.edgeInfo/
  sweep/sweepQ2/runoutProfile`；这些必须改走统一的 `preview/bake` 接口，否则圆角/旋转
  的预览与最终 B-rep 会不一致。
- `CloneTool` 用 `Solid.evaluateSelected` 取几何、用 `CsgMesh.bounds` 取包围盒。
- 服务器 `SolidCollisionService` / `VoxelCollisionService` 目前使用**原始基元**的
  `solid.mesh` / `solid.orientedBoxes` / `solid.volume`，没有走 `Solid.placeAll` 的
  切割/圆角结果；且 `usesVoxelPath` 对所有有草图实体返回 true。换后端时若顺手改成
  “已求值 B-rep”，碰撞/质量会发生变化——这是**行为变更**，应与“分离/换内核”分开
  验收与提交。第一阶段必须保留现状，第二阶段把它作为单独条目明确修复。
- 服务端没有渲染线程，但同样不能阻塞服务器 tick；sidecar 请求应当异步/可取消。

### 2.5 审计结论

1. 旧后端不是单独两个文件，而是**分散在 `Solid` 的大量方法 + 几个 helper** 里；
   真正要划出的边界是“几何原语与派生数据”，不是按类名切。
2. 当前没有任何后端接口抽象；`Features` 的存在本身证明了旧后端缺少精确拓扑输出。
3. 现有操作逻辑（特征顺序、依赖、镜像/阵列/克隆、圆角选中对象）必须原样保留；
   建议保留在 Java 的 `FeatureEvaluator` 中，通过内核接口调用几何操作。
4. 预览、碰撞、服务端配合是三个最容易漏的调用面，方案必须显式覆盖。

---

## 3. 目标架构与边界

### 3.1 两层接口

```text
┌──────────────────────────────────────────────────────────────────────┐
│ 前端/应用层（保留）                                                  │
│  Sketch 求解、轮廓/基准面、特征树顺序/依赖、零件/装配、UI、渲染提交、   │
│  贴图 UV、碰撞代理、物理、动画、网络、存档                             │
│                                                                      │
│  FeatureEvaluator（从 Solid.placeAll 拆出，保持在 Java）              │
│      把特征列表编排成：创建基础体 → 应用切割 → 应用圆角 → 变换/副本     │
│      处理 index/引用/选择语义，不直接做几何算法                         │
└───────────────────────────────┬──────────────────────────────────────┘
                                │ GeometryKernel（操作级接口，见 §4）
┌───────────────────────────────▼──────────────────────────────────────┐
│ 几何后端（可替换）                                                   │
│  ┌─────────────────────┐   ┌──────────────────────────────────────┐  │
│  │ LegacyKernel        │   │ SmlibKernel                          │  │
│  │ 现有 Csg/Manifold/  │   │ Java bridge ↔ Python sidecar         │  │
│  │ FilletCutter/...    │   │ smlibpy 0.6.2 (SMLib NURBS B-rep)    │  │
│  └─────────────────────┘   └──────────────────────────────────────┘  │
│  统一输出：BRep 句柄、精确拓扑、分级三角网格、精确测量、错误码         │
└──────────────────────────────────────────────────────────────────────┘
```

同时保留一个**应用层门面**（临时到第二阶段）：

```java
// 仅示意，不是本轮新增文件
interface ModelGeometryBackend {
    List<EvaluatedSolid> evaluate(BodyPlan plan, EvaluateOptions options);
}
```

- **阶段一**：`LegacyModelGeometryBackend` 直接包住现有 `Solid.placeAll`，以“零行为变
  化”完成拔线；UI/服务端只依赖门面。
- **阶段二**：把门面内部的“编排”抽成 `FeatureEvaluator`，让它只调用
  `GeometryKernel`；`LegacyKernel` 与 `SmlibKernel` 实现同一内核接口。此后 UI 不再
  直接碰任何几何实现。
- 这样既满足“先分离、不改逻辑”，又不会让 Python 重复实现特征树语义。

### 3.2 为什么不能只替换布尔/Manifold

当前基础实体是 Java 生成的三角网格（拉伸/旋转），如果把它送入 smlibpy：

- 输入是多面体，smlibpy 只能得到一个逼近的 faceted B-rep；
- 圆弧/圆/贝塞尔 → 圆弧面、圆柱、圆环面的精确性在入口就丢失；
- 后续圆角、布尔也都在近似体上做，NURBS 的意义消失；
- 且现有网格可能不封闭/有 UV 顶点重复，转换会引入更多健壮性问题。

因此：**基础体生成、圆角、布尔必须在同一个精确 B-rep 后端内完成**。前端的
`Sketch → Profile2D` 可以继续做，但必须输出精确曲线，而不是只输出采样点。

### 3.3 前端保留职责（明确不搬）

- 草图求解/约束/变量、2D 轮廓环提取与嵌套；但需新增“精确曲线版轮廓”输出
  （当前 `SketchProfiles.Profile` 只有采样点 `points`，这是 §7 的前置工作）。
- 特征记录/持久化、特征顺序与依赖校验、树 UI、收藏夹。
- 选择/拾取的交互逻辑（面>线>点、Alt 反转优先级）；但几何数据由后端拓扑提供。
- 渲染批处理、VBO/UV 缓存、纹理、材质、CTM 边框；后端的网格是输入。
- 碰撞代理（OBB/体素/凸分解）、物理挂载、质量分配（用后端精确体积）。
- 装配配合求解、零件/实例变换、动画、网络、蓝图。

### 3.4 后端必须拥有（明确搬走）

- 从 2D 精确轮廓生成实体：拉伸、旋转（含孔/多区域）。
- 布尔：差、并、交；多工具；多实体结果；空结果检测。
- 圆角：至少等半径、直棱/圆弧棱/凹棱、多棱联合角部处理。
- 变换：镜像/平移/旋转/等比缩放（克隆、阵列、镜像）。
- B-rep 派生数据：精确拓扑（面/边/顶点/环/邻接/表面类型与参数）、分级三角网格、
  精确体积/面积/惯性、射线求交（可选但推荐）。
- 不负责：UV 贴图坐标、碰撞盒/体素、流体/物理求解、草图约束。

---

## 4. 后端接口（v1）

> 下面是**语义契约**，不是本轮要写的 Java 文件。实现时 Java 侧用 record/接口，
> Python sidecar 用 JSON/二进制协议对应同一组字段；字段名以 `snake_case` 在协议层
> 可映射成 `camelCase`。

### 4.1 两层接口总览

#### A. 应用层门面（Java 内部接口）

```java
public interface ModelGeometryBackend {
    BackendInfo info();
    List<EvaluatedSolid> evaluate(BodyPlan plan, EvaluateOptions options);
}
```

- `BodyPlan`：当前特征列表（含已解析的草图平面/图元、Solid 记录、依赖关系），由
  应用层/FeatureEvaluator 提供。
- `EvaluatedSolid`：至少兼容现有 `Solid.Placed` 的 `boxes/edges/mesh/planeNormal`，
  另带 `List<TopologyInfo> / exactVolume / solidCount / status`；渲染、拾取、碰撞、
  动画都从这里取。
- 该门面只用于 Java 内部调用；不要求 Python 理解整个特征树。若采用 Python 实现
  门面，则阶段二会退化成“在 Python 重写特征语义”，不推荐。

#### B. 内核操作接口（`smlibpy` 实际实现的边界）

```java
public interface GeometryKernel extends AutoCloseable {
    BackendInfo info();
    BodyHandle extrude(Profile2D profile, Frame3 frame, ExtrudeSpec spec);
    BodyHandle revolve(Profile2D profile, Frame3 frame, RevolveSpec spec);
    BodyHandle booleanOp(BooleanOp op, BodyHandle target, List<BodyHandle> tools);
    BodyHandle fillet(BodyHandle target, List<EdgeSelector> edges, double radius);
    BodyHandle transform(BodyHandle source, TransformSpec transform);
    BakeResult bake(BodyHandle body, BakeSpec spec);   // 一次给出拓扑+网格+测量
    MeasureInfo measure(BodyHandle body);
    void release(BodyHandle body);
}
```

约定：

- **所有操作返回新句柄，不修改输入句柄**（值语义）；这让预览、缓存、重试、撤销
  都简单。输入句柄保持有效，直到 `release` 或进程结束。
- 句柄是**会话内**不透明 token，不是持久 ID；重启/崩溃后全部失效。持久化只存
  `Solid` 特征参数；重开存档时重新构建。
- 每个请求带 `requestId` / 可选 `cacheKey` / 前端 `revision`；后端可按内容哈希复用
  结果，也可直接返回缓存句柄。过期结果由前端按 revision 丢弃。
- 所有坐标在接口上是**模型坐标系（方块）**；后端适配器负责内部标准化（§4.7）。
- `bake` 是主输出路径，**不要**把 `tessellate`、`topology`、`measure` 分成每帧的
  多次往返；一次 `bake` 同时返回需要的输出。
- 失败必须返回结构化错误（§4.5），不得返回“看起来成功但无效”的 B-rep。

### 4.2 请求数据

#### `Frame3` / 坐标系

```text
Frame3 { origin: Vec3, u: Vec3, v: Vec3, n: Vec3 }   // 右手系，n = u × v；单位向量
```

- 单位：1 = 1 个 Minecraft 方块；不做毫米换算。
- 现有 `SketchPlane(origin, axisU, axisV)` 可直接映射；n 取 u×v。
- 草图 `(u,v)` 平面坐标 → 模型坐标：`origin + u*U + v*V`。

#### `Profile2D`（必须精确，不是采样点）

```text
Profile2D { regions: [Region2D] }
Region2D  { outer: [Curve2D], holes: [[Curve2D]] }
Curve2D = Line2      { a: Vec2, b: Vec2 }
        | Arc2       { center: Vec2, radius: double, startAngleRad: double,
                       sweepAngleRad: double }      // 带符号，可整圈
        | Circle2    { center: Vec2, radius: double }
        | Bezier2    { p0,c1,c2,p3: Vec2 }          // 当前 Sketch.BEZIER
        | NurbCurve2 { degree, knots, poles, weights? }  // 为将来自由曲线预留
```

- 现有 `Sketch` 图元是可精确映射的：LINE→Line2，CIRCLE→Circle2，ARC（圆心+起点+
  终点+扫向）→Arc2，BEZIER→Bezier2。**不要**先采样成多边形再发。
- 环方向必须统一（外环/孔），嵌套关系由前端决定（`SketchProfiles.nest` 的精确
  曲线版）；后端不能在不知道内/外环时把孔当外环。
- 当前 `SketchProfiles.findLoops` 只返回 `Profile.points`（已采样），所以需要增加
  “精确环提取”：保留原来的端点焊接/开链丢弃逻辑，但每段输出 `Curve2D` 而不是把
  弧/贝塞尔展开为折线。这是后端替换前必须完成的前端改造（列在 §7 Phase 2）。
- 退化/自交/开链：前端先过滤或报错；后端返回 `INVALID_PROFILE` 或 `BOUNDARY_OPEN`。
- 贝塞尔为三次多项式；未来有有理/自由曲线时用 `NurbCurve2`（smlibpy 的
  `Bezier(weights=...)` / NURBS 数据）。

#### 拉伸/旋转参数

```text
ExtrudeSpec { depthMin: double, depthMax: double }   // 沿 frame.n；已归一化 dMin<dMax
RevolveSpec { axisPoint2D: Vec2, axisDir2D: Vec2, angleRad: double } // 带符号；整圈 ±2π
```

- 现有 `Extrude.Params.depthRange()` 直接映射到 `ExtrudeSpec`。**接口不做**“单面/
  对称/双向”枚举；前端把模式归一化成 `depthMin/depthMax`，后端只需要“从偏移平面
  拉一段”。已实测：把草图平面沿 n 平移 `depthMin`，再拉伸 `depthMax-depthMin`，
  可以得到非对称双向（如 -1..3）。
- 现有 `Revolve.Params` 的轴（axisU/V + dirU/V）映射为平面内轴；方向位决定
  `angleRad` 的符号（前端归一化）。整圈时允许直接传 `±2π`；smlibpy 内核能直接处理
  整圈，不需要旧后端的“拆两个半圈”。
- 当前不支持 taper/draft；字段先不预留，未来扩展时加可选 `taperDeg`，不要假造。

#### 棱选择 `EdgeSelector`

现有 `Solid.Shape.EdgeRef` 是持久化过的几何锚点：源实体 id + 两端点 + 两面法线 +
（曲线）折线。新接口不应依赖会话拓扑 ID：

```text
EdgeSelector {
  a: Vec3, b: Vec3,                  // 端点（模型坐标）
  polyline: [Vec3],                  // 曲线棱的采样折线；直线为空
  faceNormal1: Vec3, faceNormal2: Vec3, // 相邻面法线，可为零向量
  role: ONE_EDGE | TANGENT_CHAIN     // 曲线折线可映射为一条边/相切链
}
```

- 后端在当前 B-rep 中解析：按端点/中间采样点/法线匹配一条 B-rep 边或一条相切
  链；如果找不到、找到多条无法消歧，返回 `EDGE_NOT_FOUND` / `EDGE_AMBIGUOUS`。
- 不允许“随便找最近一条边”的静默回退；旧系统圆角失败会标红/不生效，新后端也要
  保持显式失败。
- 交互中刚拾取到的棱也可以用拓扑 `EdgeInfo.id` 传（同一 build 内有效）；保存到
  特征里时仍写现有 `EdgeRef` 几何锚点，保持存档兼容。

#### 变换 `TransformSpec`

```text
TransformSpec = Mirror   { planePoint: Vec3, planeNormal: Vec3 }
              | Translate{ offset: Vec3 }
              | Rotate   { axisPoint: Vec3, axisDir: Vec3, angleRad: double }
              | Scale    { center: Vec3, factor: double }  // 等比；与 Clone 一致
```

- 镜像后体积/法线/绕序必须有效（smlibpy 已测）。
- 阵列/克隆的多个副本由 FeatureEvaluator 对源句柄逐个 `transform` 或请求批量；
  接口可以提供批量优化，但语义等价于逐个新句柄。
- 不接受剪切/非等比缩放（当前系统没有）。

### 4.3 输出数据

#### `BakeSpec`

```text
BakeSpec {
  tessellation?: {
    chordTolerance: double,        // 绝对值，单位方块；不要传“包围盒比例”
    angleDeg: double,
    maxEdge?: double,
    includeNormals: bool,
    includeFaceIds: bool
  },
  topology?: bool,
  measures?: bool,
  wireframe?: { chordTolerance: double, angleDeg: double }
}
```

- 推荐预设：
  - `RENDER`：`chordTolerance=0.002`、`angleDeg=15`（本机 20×16 圆角板+6 孔约
    1548 三角面）；
  - `PREVIEW`：`chordTolerance=0.01`、`angleDeg=20`（更快，交互拖动时可降级）；
  - `PICK`：直接复用 `RENDER` 的 `faceIds` 与拓扑；不要单独生成一套几何；
  - `COLLISION` 代理不需要内核专用网格，前端用 `bake` 的网格/精确体积生成。
- **不要使用 smlibpy 的默认相对容差**：它在 0.6.2 是包围盒对角线 × 0.1%；20 格
  模型的默认容差就有 0.02 格，比当前存档里 0.05/0.07 的圆角还大。
- `includeNormals` 返回逐三角形 3 个角法线；平面/曲面都使用解析法线（smlibpy
  `tessellate`/`face_meshes` 已有）。
- 网格以“逐面一组三角形”的形式输出，面 id 对应 `Topology.faces[].id`；这样悬停、
  高亮、配合、CTM 都可直接定位面，不需要从网格重新分组。
- **不返回 UV**（见 §4.4）。

#### `TopologyInfo`

现有消费者需要的数据（从 `Features.Graph`、`GeomPick`、`MateGeometryMath`、
`TriggerClient` 的实际字段反推）：

```text
TopologyInfo {
  faces: [FaceInfo], edges: [EdgeInfo], vertices: [VertexInfo],
  faceAdjacency? / edgeAdjacency?  // 可选；edge.adjacentFaceIds 足够
}
FaceInfo {
  id: int, kind: PLANE|CYLINDER|CONE|SPHERE|TORUS|EXTRUSION|REVOLUTION|BSPLINE|OTHER,
  area: double, interiorPoint: Vec3,   // 保证在面上；不能返回可能在面外的曲面质心
  planar: bool,
  plane?: { point, normal },           // 平面
  axis?: { origin, direction },        // 圆柱/圆锥/球/圆环/回转面
  radius?: double, majorRadius?: double, coneAngleDeg?: double,
  outerLoop: [edgeId], innerLoops: [[edgeId]]
}
EdgeInfo {
  id: int, kind: LINE|CIRCLE|ELLIPSE|BSPLINE|OTHER,
  start: Vec3, end: Vec3, length: double,
  closed: bool,
  arc?: { center: Vec3, radius: double, axis?: Vec3, startAngle, sweep }, // 圆/弧
  convexity: CONVEX|CONCAVE|SMOOTH,
  adjacentFaces: [faceId],
  polyline: [Vec3]                      // 线框/高亮采样
}
VertexInfo { id: int, position: Vec3 }
```

- **面/棱 `id` 只在一次 bake 结果内有效**；不是持久拓扑命名。需要跨重建稳定的引用
  仍用现有 `EdgeRef` 几何锚点和面的几何回退。
- `face.id` 可以按后端返回顺序编号；前端 `Features.Face.id` 可用它。旧存档里
  `TriggerPoint.sourceFace` / `Text.sourceFace` 依赖面序号：`TriggerClient` 已有
  “按包含该点的面回退”的机制；`Text` 的 `sourceFace` 仅作提示。切换后要回归这两项，
  不应假设面序与旧网格重建一致。
- 曲面面的 `interiorPoint` 必须用 `Face.interior_point()`，不能用 `Face.center()`
  （后者可能落在面外）；圆弧中心必须用 `Edge.arc_center`，不能用 `Edge.center()`
  （后者是曲线上的点）。这两条已用测试钉住。
- **边→相邻面** smlibpy 0.6.2 没有公开 API；bridge 必须遍历 `Face.outer_wire()/
  inner_wires()` 建立邻接，合并 seam 边的重复出现，输出 `adjacentFaces`。
- 面的几何类型和参数用于配合：圆柱面必须给轴向+半径+轴段（直接替代旧
  `fitCylinder`）；圆棱必须给中心+半径+法线，满足 `MateGeom` 的
  `CYLINDER_AXIS/LINE/CIRCLE/POINT/PLANE`。旧 R9-1 的拾取优先级逻辑（面/圆柱 >
  线 > 点，Alt 反转）在新数据上应保留。
- 历史查询（smlibpy 的 `new/derived_from/joining`）可用于特征高亮或调试；不要把它
  当持久化 ID 或存档格式。

#### `TessellatedMesh`

```text
TessellatedMesh {
  positions: float/double[3*nv], indices: int[3*nt],
  normals: float[3*3*nt]?,      // 每三角形 3 个角法线
  triangleFaceIds: int[nt],
  // 可选：perFaceMeshRanges，便于直接构造 Features 面/动画分量
}
```

- 索引三角形，逆时针朝外（与现有 `SolidMesh` 一致）；`SolidMesh.Mesh` 可保留为
  前端类型，由 adapter 填充。
- 渲染器当前支持“四边形或三角形”；新网格只输出三角形即可（`SolidUv` 对
  三角形走退化第四点的路径）。`ModelGroups`/`AnimClient` 也按三角形处理。
- 逐角法线比逐顶点法线更贴合 CAD 硬边；平面面内法线一致，曲面面内平滑。
- 面分组、连通分量：后端返回 `topology` 的 face ids；`ModelGroups` 仍按焊接顶点
  计算连通分量即可（注意 `face_meshes` 会产生重复顶点，其焊接容差 1e-4 与现有
  `Features`/`ModelGroups` 一致；测试已确认三角形面结构可承载）。
- 如果后端返回多实体，`triangleFaceIds` 仍然唯一对应面；`solids count` 给出组件数。

#### `MeasureInfo`

```text
MeasureInfo {
  volume: double, area: double, bbox: {min,max},
  center?: Vec3, massProperties?: {mass, center, inertia[3][3]},
  solidCount: int
}
```

- 物理质量必须用精确 `volume`（smlibpy 精确积分）。三角网格体积在不同容差下会偏
  0.03%–0.1%，**不能**替代；当前测试 `test_70` 同时断言二者。
- 单位密度按现有物理约定（`DENSITY`）由前端乘。
- 多实体时 `volume` 是总和，`solidCount` 用于日志/物理提示。

### 4.4 输出到现有 Java 结构的映射（不破坏消费者）

| 现有结构 | 新后端来源 | 说明 |
|---|---|---|
| `Solid.Placed.boxes` | 前端从 `mesh`/拓扑生成碰撞代理（AABB/OBB），或 legacy 路径直接生成 | 物理必须继续吃盒子/体素；前端 `SolidCollision` 已有算法。不是内核职责 |
| `Solid.Placed.edges` | `TopologyInfo.edges[].polyline` 或前端按精确曲线采样 | 渲染线框；采样密度沿用现有 48 段/弧长精度，以免线框闪烁 |
| `Solid.Placed.mesh` | `TessellatedMesh` → `SolidMesh.Mesh` | 顶点 + 法线 + UV；三角形即可；`SolidUv` 继续用 |
| `Solid.Placed.planeNormal` | 来自生成特征（拉伸/旋转面的草图法线） | 贴图面类别判定用；保留现有语义 |
| `Features.Graph` | `TopologyInfo` + `triangleFaceIds` | 新路径直接构造；旧 `Features` 网格重建保留为 legacy 回退 |
| `Features.Face.triangles` | 按面分组的三角形（逐面网格/索引） | 高亮、触发、配合拾取直接用 |
| `Features.Face.segments` | 平面面外/内环的直线边段 | 参考线/高亮边框；曲面不产参考线（现有语义） |
| `Features.Face.origin/normal` | `interiorPoint`/`normal` | 曲面的 origin 可能不在面上，现有实现也如此；新路径可给真实 interiorPoint |
| `MateGeom` 的 `CYLINDER_AXIS/CIRCLE/LINE/POINT/PLANE` | 直接由 `TopologyInfo` 面/棱参数构造 | 不再需要从网格 fitCylinder；可保留旧适配器路径作为测试对照 |
| `Solid.volume` / 物理质量 | `MeasureInfo.volume` | 精确积分 |
| `Solid.orientedBoxes` | 前端由网格/精确体积生成 | 现有凸分解/切盒算法继续使用；服务器需单独确认是否使用已求值几何（§2.4） |
| `ModelBlueprintCodec`（仅导出 `/smp` 等） | 不必须；若做后端缓存可由 `bake` 直接给网格 | 存档不存 B-rep，仍然存特征参数 |

#### 贴图 UV 的具体方案

这是换后端最容易出现“功能正常但贴图错了”的地方，必须单独立项：

- 现有 `SolidMesh.build` 的 UV 语义：侧面沿轮廓弧长/高度，旋转沿轮廓弧长/角度×参考
  半径；`SolidUv` 再按 `meshUv` 或 triplanar 映射到图集。
- smlibpy 0.6.2 不提供网格 UV；`Face.uv_at()` 对 18 个面各求一次约 200 ms，不能
  用于逐顶点（见 §6.4）。
- 建议：**UV 计算留在 Java 前端**，由 `TopologyInfo` 提供足够语义：
  - 平面：面内正交基 + 原点（现有平面投影公式）；
  - 圆柱/圆锥：轴 + 半径/半角 → 轮廓弧长/角度；
  - 圆环：主/次半径；
  - 拉伸/回转面：记录生成时的草图方向与参数，或在 adapter 里保存“来源特征”的
    映射参数；
  - 修剪过的面：按面环裁剪后的顶点仍在同一参数化下取 UV；
  - 无合适语义的自由曲面退回现有 triplanar，并记入补丁说明。
- 如果旧版 `Features.Face` 不能携带这些参数，可在 `GeometryOutputAdapter` 中按面的
  几何类型重建 `UvPolicy`，而不是改渲染 API。
- 验收必须包含：贴图在顶/底盖面、侧面、圆角圆柱面、旋转体、布尔切割面、镜像/
  阵列/克隆副本上的可见结果（用户实际存档场景）。

### 4.5 错误模型

```text
Error { code, op, message, hint?, retryable?, details? }
```

推荐错误码：

| code | 场景 | 前端处理 |
|---|---|---|
| `BAD_REQUEST` | 缺字段、非有限数、非法半径/尺寸 | 编程错误；显示日志/拒绝操作 |
| `UNSUPPORTED` | 后端不支持某曲线/面/选项 | 能力协商；拒绝或选 legacy |
| `INVALID_PROFILE` | 轮廓开链/自交/退化/无区域 | 特征标错，提示玩家修草图 |
| `AXIS_CROSSES_PROFILE` | 旋转轴穿过轮廓 | 特征标错，提示换轴 |
| `BOOLEAN_FAILED` | 内核布尔失败 | 标错；可回退 legacy（若启用） |
| `EMPTY_RESULT` | 差集/交集切空 | 与“无几何/特征未求值”区分；按约定处理 |
| `FILLET_FAILED` | 半径过大/角部不支持 | 标错，含 hint（smlibpy 会说明半径/边） |
| `EDGE_NOT_FOUND` / `EDGE_AMBIGUOUS` | `EdgeRef` 解析不到/多条 | 圆角失效标红，不静默退化 |
| `RESULT_NOT_SOLID` / `INVALID_RESULT` | `is_valid()==False` 或 `check()` 报错 | 标错；记录详情；不写回“好几何” |
| `KERNEL_TIMEOUT` / `KERNEL_CRASH` | sidecar 超时/进程退出 | 重启 sidecar；本请求失败；可整体回退 legacy |
| `INTERNAL` | 其他异常 | 日志 + trace；保持前端可用 |

- 错误响应不含部分无效结果（除非 `details` 附带诊断）。
- 当某个特征失败时，现有 `SolidClientState`/`Features` 已有“保留 last-good / 标红”
  机制；新后端要沿用，不要用零散几何让模型消失。
- `EMPTY_RESULT` 与 smlibpy 的“空 Part 0 面、`is_valid()==False`”需要适配层
  明确转换，不能把空 Part 当有效网格交给渲染。

### 4.6 句柄、缓存、版本与并发

- **不透明句柄**（`BodyHandle`）只在当前 sidecar 会话内有意义；`release` 后可复用
  内存，未知句柄返回 `UNKNOWN_HANDLE`。
- **按内容寻址缓存**：键 = `(backend id+version, op, args 的规范化哈希, 输入句柄
  内容哈希)`。前端已有 `SolidClientState` 的 body/定义级签名、`evaluateSelected`
  缓存；新后端在下层再做一次结果缓存，特别是 `bake`（网格/拓扑）。
- **revision/取消**：前端每次模型更新带递增 revision；后端可在同一 revision 内复用；
  新 revision 到来时旧请求结果被丢弃。取消可通过队列丢弃尚未执行/后续管道检查；
  正在执行的 smlibpy 调用不一定能中断，所以只保证“丢弃结果 + 不阻塞主线程”。
- **线程**：
  - 渲染线程/服务器 tick **绝不**同步调用后端；
  - 每个 JVM 一个 sidecar + 单请求队列（smlibpy/内核代码未必线程安全）；若后续需要
    客户端/服务器隔离或并行，可多进程池，接口按请求路由；
  - 请求带优先级（交互预览 > 后台预计算），可合并同内容请求。
- **启动**：冷启动约 1.2–2.0 s（本机 Python 3.14，随负载波动）；在加载世界/进入模型视图前预热，
  不放在第一帧同步执行。
- **崩溃恢复**：sidecar 崩溃/超时后自动重启；内存句柄全失效；未完成请求返回
  `KERNEL_CRASH/TIMEOUT`；前端用特征模型重新求值（或临时回退 legacy）。这正是
  sidecar 相对在 JVM 内运行原生库的优势：内核级崩溃不带走游戏进程。
- **版本**：握手校验协议版本、`smlibpy` 精确版本、Python 版本、后端能力；不匹配
  拒绝启动。固定测试版本 `0.6.2`；升级需重跑全部兼容测试。

### 4.7 局部标准坐标系（必须）

实测（§6.4）已经证明：在 2.0e7 坐标附近直接做 0.05 格圆角，smlibpy 0.6.2 会报
`KernelError`（半径过大）；把建模放在原点、最后平移回去则 0.01–0.5 格圆角全部
成功，体积误差在 1e-7 量级。当前存档里的零件定义局部坐标恰好就在 2.0e7 附近，
所以中间层**必须**有规范化约定：

- `BodyHandle` 内部保存 `(localBRep, frameOffset)`；`localBRep` 在原点附近；
- 接口层输入输出仍是模型坐标；adapter 在请求入口减 `frameOffset`，在响应出口加
  回来；所有选择器/棱坐标也按同一偏移换算；
- `frameOffset` 每个句柄固定，不随 `bake`/操作变化；前端不需要知道它。可在建第一
  个基础体时用 `Frame3.origin` 或草图包围盒中心取整得到；同一 body 链共享同一
  offset 保证引用一致。
- 任何后续内核操作都不要把 BRep 提前平移回 2e7 再继续做布尔/圆角；只对输出网格/
  顶点/中心做平移。
- 测试 `test_81` 验证“原点建模 + 平移回 2e7 仍有效、可网格化、可检查”；sidecar
  原型 `test_02` 验证带 offset 的请求经过桥后依然能完成 0.05 圆角。

补充：即使未来 smlibpy 内核修复了这个精度限制，保留局部坐标系仍能降低数值误差，
不应删除。

---

## 5. 分离点与代码迁移方案

### 5.1 目标包结构（S1 已落地部分 + 后续计划）

```text
src/main/java/com/ovo/sablestopnow/
  geometry/
    GeometryRuntime.java   门面进程入口；固定 legacy，S3 可切换后端
    api/       ModelGeometryBackend（应用层门面）、BackendInfo、FilletPreviewSpec；
               S2 再补 GeometryKernel/请求响应/错误模型
    eval/      S2：FeatureEvaluator（从 Solid.placeAll 抽出的顺序/依赖/选择语义）、
               Profile2D 精确轮廓适配、GeometryOutputAdapter、GeometryCache
    legacy/    LegacyGeometryBackend（S1 门面实现）
               Csg、CsgMesh、ManifoldBridge、PlanarMerge、FilletCutter、FilletGeom
    smlib/     S3：SmlibKernelClient（sidecar 协议）、SmlibGeometryKernel、
               SmlibCodec、进程监督/版本握手
```

- S1 实际落地（2027-01-01）：`api` + `GeometryRuntime` + `legacy` 扁平包；
  旧 CSG/Manifold/Fillet 类已实际移入 `geometry.legacy`，`sketch/csg` 与
  `client/manifold` 已删除。除 `geometry.legacy` 外的生产代码改为只经
  `GeometryRuntime.backend()` 调用；当前两个显式过渡例外是
  `geometry/GeometryRuntime.java` 与 `sketch/Solid.java`（后者内部几何在 S2 抽出，
  见 §7 S1/S2）。
- S2：引入 `eval`（FeatureEvaluator）和 `GeometryKernel`；`Solid.java` 的 legacy 例外
  在此时移除。
- S3：引入 `smlib`；UI/服务端仍只认门面。
- 包边界检查已实现为 `tools/GeometryBoundaryCheck.ps1` 并接入 `verify-all`；不拆
  Gradle 子模块，先靠包与检查脚本强制。后续需要时再拆模块（`ManifoldBridge` 的 JNA
  资源加载与 Minecraft 依赖分离成本更高）。

### 5.2 逐文件/方法的搬运清单

1. **`Solid.java`**
   - 保留：`Solid` record、`Shape` sealed 类型、序列化/网络相关、静态工厂、树分组、
     依赖辅助 keep；`Placed` 作为兼容 DTO 可保留（由 `GeometryOutputAdapter` 产生）。
   - 抽出到 `FeatureEvaluator`：
     - `placeAllLocked` 中的特征编排（切割按 index 收集、材料基础体求值顺序、
       圆角归属、镜像/阵列/克隆的 sources/变换、`useIndex` 语义、最后合并结果）。
     - `evaluateSelectedLocked` 的选中特征子集语义。
     - `filletEdgeBySolid/Mirror/Pattern` 的归属处理。
   - 抽到 legacy kernel 或输出适配器：
     - `Csg` 多边形累积、`manifoldDifference`、整圈旋转半体拆分、`applyFillets`、
       `mergePlanarFaces`、`cornerBlend`、`subtractBoxesMesh`、`subtractCutterMeshes`、
       `cutWithFillets`、`ensureOutward` 等几何修补必须在 legacy kernel 内；
     - 与几何无关的碰撞盒减法/边界辅助可随碰撞代理迁到前端或 legacy 临时保留。
   - 保留给前端：外观/UV/planeNormal/实体记录转换、`boxes` 的碰撞代理接口（但实现
     改为适配器输出或以新后端网格计算）。
   - 注意：不要移动 `Solid.Shape.EdgeRef` 的序列化格式与字段语义；它仍然是圆角选择
     的持久化锚点。

2. **旧内核类**
   - `sketch/csg/Csg.java`、`CsgMesh.java`、`client/manifold/ManifoldBridge.java`、
     `PlanarMerge.java`：整体移入 `geometry.legacy`（包名可保留子包，便于旧测试
     引用；或保留 shim 到 legacy）。`ManifoldBridge` 的 native 资源加载、JNA 绑定、
     异常回退都封装在 legacy 内；其他代码不再直接引用。
   - `FilletCutter.java`、`FilletGeom.java`：legacy 的圆角/碰撞实现；`ModelUi`
     的圆角预览调用改为门面请求（结果可复用）；新后端不调用它们。
   - `Extrude.java`、`Revolve.java`、`SolidMesh.java`：基础体网格/碰撞盒/预览几何
     生成暂时归 legacy/前端辅助；最终把“生成精确实体”移到内核，前端只保留轮廓到
     `Profile2D`、碰撞代理、渲染适配。
   - `SketchProfiles.java`：保留环提取/嵌套；移除反射调用 `ManifoldBridge`，改为
     调用门面/后端（或由 legacy kernel 提供 2D triangulate 兼容实现）。新增精确曲线
     环输出（§5.4）。
   - `Features.java`：保留缓存/异步/旧网格回退，但新增“从后端拓扑直接构造图”的
     路径；`unionContours`/Manifold 反射必须移除或归 legacy。
   - `SolidCollision.java`：留在前端，改输入来源；不要把它塞进后端。
   - `SolidUv.java` / `SketchRenderer.java` / `SolidRenderMeshCache.java`：不改渲染
     管线，只改网格/面分组/UV 来源适配；验收贴图。
   - `ModelUi.java` / `CloneTool.java`：直接几何计算全部走门面（预览、bounds、选中
     特征）；UI 状态机/交互代码不动。
   - `SolidClientState.java`：保留异步/缓存/按定义分组；调用门面并传 revision；
     错误/旧后端的 last-good 行为对齐。
   - `AssemblyMateService.java` / `SolidCollisionService.java` /
     `VoxelCollisionService.java`：接门面；服务器碰撞的“原始基元 vs 已求值”差异
     单独列验收，不要在第一批改动里改变它。

3. **测试/moved helpers**
   - `tools/SketchModelCheck.java` 等直接 import `Csg` 的测试继续测 legacy kernel；
     为 legacy 包名保留路径或更新 import，但不要删除这些回归测试，直到 legacy 被
     移除。
   - 新 `GeometryContractCheck`（将来 Java 版）和本目录 Python 测试分别覆盖两端。

### 5.3 必须由 FeatureEvaluator 保持的现有语义

迁移时逐条对照（源自 `Solid.placeAllLocked` 的审计）：

1. 同一 body 的 `Cut` / `RevolutionCut` 按 body 收集；只有 `target.index <
   cut.sourceIndex` 的材料才被切（“切割只作用于树中位于它上方的材料”）。
2. `Fillet` 只作用于 `EdgeRef.solidId` 指向的具体实体（不是整个 body）；镜像/阵列
   副本上的圆角在变换后的空间应用；圆角源本身被镜像/阵列也有对应转换。
3. `Mirror` / `Pattern` / `Clone` 复制的是**评估后**的源几何（含源上的切割/圆角），
   且不重复对其减同一切割导致双重减法；源特征类别和外观各自保留。
4. 阵列：方向 1–3 个、次数/间距（可负）的笛卡尔积；原点处的那一份由源特征自身
   输出，产物不单独成树行。镜像：平面由点+法线给出，若关联基准面特征则跟随该特征
   当前的 offset。
5. `Fillet` 的 `EdgeRef` 归属判定（镜像/阵列/克隆产物、非材料实体、切割体）按现有
   逻辑执行；失败不吞掉其他特征。
6. `Clone.evaluateSelected`：只勾材料特征时只取材料自己的几何；勾选切割/圆角时
   只对这些子集求值，不能把未选特征带入。
7. 草图/基准面未同步时：无草图 → 不生成几何；草图存在但无有效轮廓 → 保留实体并
   记录诊断（现有 `PlaceAll` 行为）。
8. 0 体积/空几何/补洞/平面合并等旧后端的修补行为在 legacy 阶段必须保持；在 SMLib
   后端阶段应通过 B-rep 精确性替代，而不是再套一层网格修补。

### 5.4 前端必须补的几何输入：精确轮廓

当前 `SketchProfiles.findLoops` 的返回值只有 `Profile.points`（采样点）和面积；
`Extrude/SolidMesh` 用这些多边形生成三角网格。SMLib 后端需要精确曲线输入：

- 新增（或扩展）一个只读的精确轮廓结构：`Region2D { outer: List<Curve2D>, holes:
  List<List<Curve2D>> }`，端点焊接/开链丢弃/嵌套判断沿用 `findLoops/nest` 的规则；
- 对每段保留原始类型：LINE→Line2；CIRCLE→Circle2；ARC→Arc2（含扫向/优弧）；
  BEZIER→Bezier2；
- `Sketch` 的显示/原有 `Profile` 采样仍保留，避免影响 UI/碰撞/旧测试；
- 采样容差与现有 `Sampling.RENDER/COLLISION` 解耦：精确曲线交给后端，前端采样只
  用于 2D 网格/碰撞代理；
- 需要处理的边界：端点焊接容差、反向拼接圆弧、圆心/半径退化、自交/开链、多个
  相同区域、孔的嵌套与方向。先用现有数学断言兜底，再加 Python 侧精确轮廓测试。

这条是“NURBS 精确性”能否真正兑现的关键；如果仍发送采样多边形，smlibpy 也能跑，
但只能得到多面体 B-rep，不能算真正引入 NURBS 后端。

### 5.5 2D 三角化/面

- 现有 `SketchProfiles.triangulate` 在特殊窄面时回退 `ManifoldBridge.triangulateContours`；
  新后端可用其 B-rep 直接生成盖面并 `bake` 网格，不需要前端 2D 三角化。
- legacy 阶段保留这条回退；切换到 SMLib 后，如果仍有前端需要 2D 三角化的地方
  （预览/box 分解），可以继续用纯 Java 三角化或 legacy 兼容实现，**不要把 2D
  三角化当成新后端必须接口**，除非性能测试显示需要。

---

## 6. SMLibPy 引入可行性

### 6.0 发布视角：许可、兼容性、体积（2027-01-01 实测）

#### A. 许可：项目自身已统一为 MIT，第三方声明仍需随包保留

1. **smlibpy 组件许可**
   - PyPI 元数据 `License-Expression: MIT AND Apache-2.0 AND OFL-1.1`。
   - smlibpy 包装：MIT（AWV Informatik AG）。
   - SMLib 内核、SM_API、SmPyLib：Apache-2.0（NVIDIA USD BRep，2020–2026）。
   - 内置 Lato 字体：OFL-1.1；smlibpy NOTICE 还包含 Brotli 的 MIT 声明。
   - 运行依赖 numpy：BSD-3-Clause（其 dist-info 内还有多项随包第三方许可）。
   - 若打包 CPython 解释器：PSF License 及 Python 自带第三方声明。
   - 以上均为宽松许可，**无 GPL/LGPL copyleft 传染**；可用于公开发布的 Minecraft mod，
     包括商业分发，但需履行署名、保留许可文本/NOTICE、Apache-2.0 的 NOTICE 与专利
     条款等义务。

2. **仓库许可已统一为 MIT（2027-01-01 用户确认，发布阻塞已解除）**
   - 用户确认：本项目许可证就是 **MIT**；之前是把 `TEMPLATE_LICENSE.txt`（只适用于
     NeoForge MDK 模板）误当成了项目许可证，并把 PolyForm Shield 1.0.0 文本误放进了
     `LICENSE.md`。
   - 当前已统一：
     - `LICENSE.md` = MIT，`Copyright (c) 2026 JustOVOer`；
     - `gradle.properties` 的 `mod_license=MIT`，构建产物 `mods.toml` 实测
       `license = "MIT"`；
     - jar 内带 `LICENSE.md` 与 `THIRD-PARTY-NOTICES.md`；
     - `THIRD-PARTY-NOTICES.md` 声明“本项目原创代码以 MIT 发布、第三方保持各自许可”；
     - `README.md` / `README_EN.md` 指向 `LICENSE.md` 并说明 `TEMPLATE_LICENSE.txt` 的
       适用范围；
     - `TEMPLATE_LICENSE.txt` 保留作为 NeoForge MDK 模板归属，不再被当成本项目许可。
   - 第三方组件（smlibpy/SMLib/numpy/Python/Lato 以及仍在包内的 Manifold/JNA 等）的
     许可和 NOTICE 仍必须保留，详见下方第 4 点。

3. **兼容性结论（技术性摘要，不是法律意见）**
   - 现已确定 **MIT**：与 smlibpy/MIT、SMLib/Apache-2.0、numpy/BSD、Python/PSF、
     Lato/OFL、JNA(Apache-2.0/LGPL-2.1 双许可)、Manifold(Apache-2.0) 全部兼容。
   - 随发行包保留作者版权、许可文本与 NOTICE 即可；第三方组件继续按各自许可，不能
     把整个包宣称为“只有 MIT”。
   - 历史备选（PolyForm Shield / All Rights Reserved）不再采用，仅作为排障背景保留在
     git 历史与本节旧提交中，不参与后续决策。

4. **需要随发布包附带的许可文件**
   - smlibpy wheel 内 `licenses/LICENSE`（MIT）、`licenses/NOTICE`（含 SMLib
     Apache-2.0、Lato OFL、Brotli MIT）；
   - `licenses/third_party/usd-brep/LICENSE`（Apache-2.0）；官方源另有
     `third_party/usd-brep/THIRD_PARTY_NOTICES.md`，建议一并补入（当前 wheel 未带该
     文件）；
   - Lato `OFL.txt`（若随 wheel 携带字体文件）；
   - numpy 的 `LICENSE.txt` 及 wheels 内的随包许可；
   - 若打包 CPython：Python `LICENSE.txt` 与随包第三方声明；
   - 旧 Manifold/JNA/Clipper2 等如仍保留，继续保留原声明；
   - 具体放置可合并进现有 `THIRD-PARTY-NOTICES.md`（并修正其中“MIT”口径）。
   - **已落地**：`THIRD-PARTY-NOTICES.md` §0 已列出 Python/smlibpy/USD BRep/numpy/
     Lato/Brotli 的版本、许可、版权与 `runtime.zip` 内随包路径；完整许可文本仍在
     `runtime.zip` 内随包分发。**仍缺**：上游 smlibpy 0.6.2 未携带的 USD BRep
     `third_party/usd-brep/THIRD_PARTY_NOTICES.md`，发布前需补齐。

#### B. 兼容性（目标：Minecraft 1.21.1 / NeoForge / Java 21）

| 维度 | 结论 / 限制 |
|---|---|
| JVM / Minecraft | 无 classpath、ABI 或 JNI 冲突：smlibpy 在独立 Python 进程运行。需要子进程创建、stdio 管道、解压/执行权限与监督重启。 |
| Python | 3.10–3.15；本轮在 CPython 3.14.7 上验证。smlibpy wheel 按 `cp310…cp315` 分别编译，必须与 Python 次版本匹配。numpy 2.6.0 要求 Python ≥3.12；若选 Python 3.10/3.11，需另行 pin 兼容的 numpy 版本。 |
| Windows | 仅 `win_amd64`（x64）wheel；本轮实测 CPython 3.14.7 embeddable 可正常导入并运行全部 59 项能力测试。无 Windows ARM64/32 位 wheel。 |
| Linux | x86_64 / aarch64 manylinux wheel；x86_64 为 manylinux_2_27/2_28，aarch64 为 manylinux_2_26/2_28；glibc 需满足对应最低版本。专用服务器需实际测试。 |
| macOS | 11+ x86_64/arm64 wheel。尚未实机；未签名/公证的 .pyd/二进制可能被 Gatekeeper/quarantine 拦截，正式发布前需处理签名、公证或安装指引。 |
| 启动器/环境 | sidecar 需从可写目录或缓存解压并执行；杀毒、沙箱、商店版启动器可能限制子进程。建议自带运行时以避开“用户未装 Python”的问题。 |
| 客户端/服务端 | 每个需要几何的 JVM/OS 都要 sidecar：客户端渲染/预览/拾取；专用服务器的碰撞、配合验证、蓝图也需要。单人 integrated server 可共享一个进程；专用服务器不能只依赖客户端。 |
| 版本 | smlibpy 0.6.2 是 Alpha（0.x）；必须 pin 版本、握手校验、崩溃/超时重启，并在升级时重跑全部 55 项测试。 |

补充：本轮已用 **CPython 3.14.7 embeddable + 清理后的 smlibpy 0.6.2 + numpy 2.6.0**
 实际运行 `test_capabilities.py` 59 项全部通过（约 5.3 s）。这说明 Windows x64 的
“自带 Python 运行时”打包路线技术上可行；Linux/macOS 尚未做同样的实际打包测试。

#### C. 体积（本机实测；Windows x64；2027-01-01）

当前 mod jar：`build/libs/aeronautics-tweaks-toolkit-1.1.1.jar` = **4,705,153 字节
（4.71 MB）**，其中旧 Manifold 两个 DLL 压缩后合计约 **1.56 MB**（raw 6.70 MB +
0.33 MB；若最终删除 Manifold，此部分可省）。

| 形式 | 实测/估算 |
|---|---|
| 仅 Python 依赖（不打包解释器） | smlibpy wheel 9.42 MB + numpy wheel 14.28 MB = **23.70 MB 下载**；清理 `__pycache__` 后解压 **71.28 MB**（smlibpy 22.94 + smlibpy.libs 0.90 + numpy 23.67 + numpy.libs 23.49 + metadata 0.28 MB）；不含用户 Python 解释器 |
| Windows x64 自包含 sidecar | CPython 3.14.7 embeddable zip **12.67 MB**（解压 24.65 MB）+ 依赖 71.28 MB = **解压 95.93 MB**；整个目录 deflate level 9 压缩后 **35.44 MB** |
| 若把 sidecar 存入 mod jar（替换旧 Manifold 后） | 约 4.71 − 1.56（删旧 Manifold 压缩体积）+ 35.44 ≈ **38–39 MB**（估算，未计新 Java bridge 的小幅增量） |
| 若 sidecar 单独分发 | mod jar 约 3.2–4.7 MB + 单独 sidecar zip 35.44 MB 下载 / 约 96 MB 解压占磁盘 |
| 全平台自包含（估算） | 每个平台都要独立 Python 运行时 + 对应 wheel。cp314 wheel 下载：Linux x86_64 27.12 MB、Linux aarch64 25.79 MB、macOS arm64 14.21 MB、macOS x86_64 16.57 MB、Windows 23.70 MB；再加各自 Python 运行时后，粗估每个平台压缩 30–45 MB，全部五平台约 150–200 MB。**不建议塞进同一个 jar**；应做按平台 sidecar / 首次下载 / 或以后改 native JNI |

说明：
- 压缩体积为对整个可运行目录做 zip deflate 的结果，与 mod jar 内嵌/外部 zip 的实际
  压缩率接近；实际 jar 还受条目结构影响，给出的是量级。
- 上述 71.28 MB 是清理 `__pycache__`、去掉 pip 后的**实际依赖文件**；首次导入生成
  `__pycache__` 会增加额外体积（运行时/安装后可忽略或预编译）。
- 以上只对 Windows x64 做了完整的“下载 Python + 运行时 + 依赖 + 压缩”实测；其他
  平台仅有 wheel 尺寸，Python 运行时大小和打包方式需逐平台确认。
- 结论：发布版必须自带运行时。**按 OS/架构分发不同 jar** 时，Windows x64 约
  30–35 MB 压缩增量可以接受（先发 Windows，再补 Linux/macOS 各自运行时包）；
  **单一通用 jar** 内带全部平台 Python 运行时约 >150 MB 压缩，不可取，若坚持单 jar
  应评估 native JNI。要求用户自备 Python 只可用于开发/测试，不符合发布硬约束。

#### D. 能不能“编译 Python”来减小体积？

**结论：普通意义的 Python 编译（`.pyc`/`compileall`）不会明显减小体积；Nuitka/PyInstaller
这类“打包/编译成可执行程序”也不解决主要占用。真正的大头是原生库，不是 Python 源码。**

1. **字节码编译（`compileall`、`__pycache__`、`-OO`）**：
   - Python 运行时本来就会把 `.py` 编译成字节码；分发预编译 `.pyc` 只省去首次编译，
     并不减少下载体积（`.pyc` 还可能比 `.py` 更大，`__pycache__` 不计则更小但源码本身
     在压缩包里占比很小）。
   - 去掉 docstring（`-OO`）等只影响少量纯 Python 文本，对 35 MB 的 bundle 是边际量。
2. **把 Python 变成可执行程序（Nuitka / PyInstaller / py2exe）**：
   - Nuitka 将 Python 层翻译成 C 并链接解释器，PyInstaller 是冻结打包（不真正编译
     Python 到机器码），py2exe 仅 Windows。
   - 它们能让玩家无需另装 Python、隐藏源码/减少部分标准库，但**仍然要带 CPython 运行时、
     smlibpy `_core.pyd` 和 numpy/OpenBLAS**；压缩后的体积通常仍在 30–40 MB 量级，
     能否更小需要针对 Python 3.14 + numpy 2.6 + smlibpy 原生扩展实测。
   - 需要额外验证：Python 3.14/NumPy 2.6 与所选打包工具/插件兼容性、原生扩展加载、
     子进程/IPC、启动时间、杀毒误报；许可声明仍必须随包分发（不能因为变成 exe 就丢）。
3. **本机实测的安全剪枝（不改 Python/不重编译）**：
   - 从 95.93 MB 解压 / 35.44 MB zip 的 Windows x64 bundle 中删除**未使用、不影响当前
     几何功能**的文件：`smlibpy/mcp`（3.91 MB，其中 3.78 MB 是网页资产）、`smlibpy/skill`
     （0.88 MB 文档）、`numpy/f2py`、`numpy/testing`、`numpy/_core/include`、numpy 的
     `tests` 目录；CPython 中不参与当前路径的 `pythonw.exe`、`python.cat`、`_wmi.pyd`、
     `winsound.pyd`、`_remote_debugging.pyd`、`sqlite3.dll`、`_sqlite3.pyd`、`_ssl.pyd`、
     `libssl-3.dll`。
   - 结果：**解压 78.05 MB / zip 29.97 MB**（相对 95.93/35.44 减少 17.88 MB 解压、
     5.47 MB 压缩，约 15%）；用该剪枝 bundle 跑 `test_capabilities.py` 59 项全部通过。
   - 注意：被剪掉的 `mcp`/`skill`/`f2py`/`ssl` 等当前无需；未来若要用 `smlibpy.mcp`、
     字体/文字功能、某些格式导入或 HTTPS，需要按需保留。**许可文件（LICENSE/NOTICE/
     OFL）绝不能剪掉。**
4. **剩余超过 30 MB 的主要原因（剪枝后仍存在）**：
   - `numpy.libs/scipy_openblas_64-*.dll`：**22.91 MB**（numpy.libs 23.49 MB 的绝大部分）；
   - `smlibpy/_core.cp314-win_amd64.pyd`：**16.04 MB**；
   - `python314.dll` 6.79 MB、`libcrypto-3.dll` 6.24 MB、`python314.zip` 4.14 MB。
   - 因此仅靠“编译 Python 包装层”不可能显著改变压缩后体积；纯 Python 的 smlibpy
     包装（除去 `_core`、mcp、skill）只有约 2.1 MB。
5. **真正能大幅瘦身的路线（按收益/成本排序）**：
   - **去掉/替换 OpenBLAS**（最大单一文件 22.91 MB）：需要确认 smlibpy 在几何路径是否
     真正需要 `numpy.linalg.solve/lstsq` 等 BLAS/LAPACK 功能；若不需要，可定制裁剪版
     numpy 或打补丁用纯 NumPy 基础 ufunc 替代，再测试全部 55 项。收益可能 6–10 MB 压缩
     （粗估），工作量中等、需维护分支；若无 BLAS 的 numpy 构建，smlibpy 的 `_core.pyd`
     与 Python 运行时仍在。
   - **改用 `smlibwasm`（WASM）**：官方文档称浏览器加载约 2.9 MB（brotli）；npm 0.6.2
     包解压 12.47 MB / zip 4.20 MB（wasm 文件 9.43 MB），不需要 Python/numpy/OpenBLAS；
     但 Java 侧没有现成宿主，Node sidecar 还要带 Node 运行时（详见 §6.0.E）。可作为研究项。
   - **native JNI 直连 SMLib C++ 内核**：去掉 Python/numpy/OpenBLAS，体积和启动都可能更优，
     但需要自己编译/维护多平台原生库并改桥接；远期选项。
   - **UPX 等二进制压缩**：可尝试进一步压缩 DLL，但可能引发杀毒误报、签名/加载问题；
     不建议作为首选，需逐平台验证。
   - **交付方式优化（零改动）**：按 OS/架构发布**自带运行时的 jar**（sidecar 随 jar
     内嵌，玩家只下载并拖入一个 jar）；每个平台承担约 30–35 MB 增量。不要要求玩家
     自备 Python（仅开发/测试可用）。
6. **建议**：
   - 不把“编译 Python”当作主要瘦身手段；先采用安全剪枝（约 −5.5 MB 压缩）或单独分发；
   - 若必须把体积做小，优先评估**无 OpenBLAS 的 numpy 需求**与 `smlibwasm`/JNI 两条路线；
     所有裁剪/编译版本必须重跑 55 项测试并保留许可文件；
   - 发布前把“剪枝清单/补丁”写进构建脚本与 `THIRD-PARTY-NOTICES.md`，避免以后升级
     smlibpy/numpy 时静默丢失功能。

#### E. smlibwasm 与 native JNI：代价、好处、区别

> 2027-01-01 初步实测：在 Node 24.20.0 上拉取
> `@classcad/smlibwasm 0.6.2`（license `MIT AND Apache-2.0 AND OFL-1.1`）并跑通了
> `Box`、`Rectangle.extrude`、`cut`、`tessellate` 等基本调用。官方文档只承诺浏览器和
> Node（Node ≥22.18），没有 Java 绑定；包信息和用法见
> <https://smlibpy.classcad.ch/docs/javascript/>。
> 这里只做原型验证，还没有把 55 项测试完整移植到 JS/WASM。

| 维度 | Python sidecar（现状） | smlibwasm | native JNI / JNA |
|---|---|---|---|
| 本质 | CPython 加载 smlibpy（C++ 扩展 + numpy） | 同一 SMLib 内核编译成 WebAssembly，JS/TS API 与 smlibpy 同名同形（camelCase） | 把 SMLib C/C++ 内核直接编译成动态库，用 JNI 或 JNA 暴露给 JVM |
| Java 接入 | mod 启动 Python 子进程；已有测试/协议 | 官方支持浏览器和 Node；**Java 没有现成宿主**。最容易落地的是 Node sidecar；若要在 JVM 内直跑，需要自己嵌 GraalJS+GraalWasm 或其它 JS/WASM 引擎 | 直接在同 JVM 进程内加载；项目已有 JNA + 原生库打包经验 |
| 运行时依赖 | Python 3.10–3.15 + smlibpy + numpy（OpenBLAS） | Node ≥22.18（若 Node sidecar）或无额外运行时（若自己嵌 JS/WASM 引擎） | 无 Python/Node/numpy；需要各平台原生动态库和 C++ 运行时（JNA 亦同） |
| 单平台体积（Windows x64 实测/估算） | 解压 95.93 MB / zip 35.44 MB；安全剪枝后 78.05 / 29.97 MB | npm 包解压 12.47 MB / zip 4.20 MB（wasm 9.43 MB）；但 Node 24.20.0 的 `node.exe` 单独 93.38 MB / zip 34.67 MB，因此 **Node sidecar 约 105.85 MB 解压 / 38.87 MB 压缩**，并未比 Python 剪枝版小 | 预计显著小于前两者；参考 smlibpy `_core.pyd` 16.04 MB 压缩后 6.61 MB。实际 JNI 库取决于编译裁剪，**尚未构建，不能报准确数字** |
| 启动 | Python sidecar 约 1.2–2.0 s（需预热） | Node 24.20.0 + smlibwasm：约 0.7 s（首次几何调用含 wasm 懒加载；Node 侧依赖用户已有/随包安装） | JVM 已启动，库加载快；初始化时间取决于内核，预计最低 |
| 调用性能 | Python ↔ 子进程 IPC + smlibpy Python 层 | wasm 计算通常接近原生但一般略慢；Node sidecar 仍有 IPC/JSON 或二进制传输 | 直接 JNI/JNA 调用，最低延迟、无跨进程搬运；但 JNI 边界/数组拷贝需设计 |
| 稳定性/崩溃 | 内核崩溃只影响子进程；sidecar 可重启 | wasm 有沙箱；官方 `KernelWorker` 可在崩溃后重启内核；Node 子进程本身也被隔离 | **内核 bug 会直接崩溃 Minecraft JVM**；需要自己复刻 smlibpy 的部分守卫或额外子进程隔离，这会抵消“无进程边界”的优势 |
| API/工程成熟度 | 参考实现；55 项测试已全过；有完整 Python 桥接层 | 与 smlibpy 同一 API/版本 0.6.2；核心几何/拓扑/网格已导出，但我们尚未移植全部 55 项测试 | 没有现成 Java 绑定；需要自己实现 profile→BRep、布尔/圆角、拓扑/网格分组、错误处理、内存/句柄生命周期等大量桥接逻辑。smlibpy 的 Python 层与 27 个内核补丁也是重要工作量 |
| 跨平台 | Windows/Linux/macOS（Python 解释器需打包或用户安装） | 一份 wasm 模块跨平台，但每个平台仍需 JS/WASM 宿主（Node 等） | 每个 OS/arch 各自编译、签名、测试（Windows x64、Linux x64/aarch64、macOS x64/arm64） |
| 维护/升级 | smlibpy 0.6.2 pin；和上游同步相对容易 | 同 smlibpy 源码构建 WASM；Node 版本/ESM/wasm 加载方式需跟踪 | 需维护 C++ fork、内核补丁、JNI/JNA ABI、各平台构建链；上游 SMLib 已 frozen，长期维护成本最高 |

**直白评价：**

- **smlibwasm 好用在“API”**：它几乎就是 smlibpy 的 JS 版本，已有同样的建模/布尔/
  圆角/拓扑/网格/测量接口，且没有 Python/numpy/OpenBLAS；Node 24 上跑通基本操作。
  **不好用在“Java 集成”**：它不是 Java 库，也不是浏览器里唯一运行方式。最容易做的是
  再开一个 Node sidecar，但这会把 Node 的 93 MB 可执行文件/约 35 MB 压缩包带回来，
  总包体反而比 Python 方案更大；如果考虑塞进 JVM 的 GraalJS/GraalWasm 或其它 WASM
  运行时，ESM、top-level await、动态 wasm 加载、KernelWorker、内存/性能都要自己验证，
  运行时 JAR 本身也可能很大，本轮没有验证。
- **native JNI/JNA 好用在“运行时”**：没有外部进程、没有 Python/Node/numpy/OpenBLAS，
  调用和启动最快，体积上限最小，最适合最终“像普通 mod 一样开箱即用”的目标。
  **不好用在“工程量和稳定性”**：这不是加一个依赖，而是要把 SMLib + 桥接层变成
  项目自己维护的多平台原生组件；现有 smlibpy 的 27 个内核补丁、Python API 里的
  校验/兜底/错误处理都要在 C++/Java 侧重做或移植。内核崩溃会带走游戏进程，必须
  用测试和/或子进程隔离兜住。
- **对比结论（按“拖入 mods 即用”的发布约束）**：
  1. **按平台分发 jar**（每个 jar 自带运行时）→ **Python sidecar 最容易按时发布**：
     55 项测试和 Windows x64 运行时打包已跑通；先发 Windows x64，再补 Linux/macOS
     运行时包。代价是玩家要下载对应 OS/架构的 jar、每个平台都带约 30–35 MB 压缩增量。
  2. **必须单一通用 jar 且要求小体积/快速启动** → **native JNI/JNA 直连**是正确
     方向。开发工作量大、需要多平台 C++ 构建和崩溃防护；建议先稳定后端接口/测试，
     再用 JNA + C ABI 验证 Windows x64，然后决定是否扩到全平台。单一 jar 内塞全部
     平台的 Python 运行时（>150 MB 压缩）不可取。
  3. **smlibwasm**：只有能证明一个可随 jar 打包、体积/启动可接受的 Java JS/WASM
     宿主时才进入发布候选；当前不满足“拖入即用”的现成方案。Node sidecar 的运行时
     包约 38.87 MB 压缩（比 Python 剪枝版还大），且要求玩家有/随包带 Node，故不选。
  4. **外部 Python/Node** 仅限开发/测试；`smlibpy` 的参考测试价值仍然保留，但发布
     形态必须自带运行时。
- **一个容易误判的点**：JNI 直连并不自动等于“更安全”。SMLib 是 C++ 内核，直接放进
  游戏进程意味着它的一次越界/断言失败会让整个 Minecraft 崩溃；如果为此再加子进程
  隔离，则仍然有进程边界，只是不用 Python/Node 运行时。是否值得取决于你们对
  崩溃隔离、体积和开发成本的取舍。

#### F. 方案 B（native JNI/JNA + 单一通用 jar）的具体难点

> 结论：B 的难点不是“把 C++ 函数调通”，而是把 **SMLib 内核 + smlibpy 的高层桥接
> 语义 + 多平台原生交付** 变成项目自己长期维护的组件。按风险排序：

1. **内核构建与补丁维护（最大的长期成本）**
   - SMLib 来自 NVIDIA USD BRep（Apache-2.0），上游已 frozen 在 v1.1.0-alpha；
     真正活跃的修复在 smlibpy 的源码树里，官方文档说明它对内核 **27 个源文件和
     1 个头文件**做了补丁。要得到正确行为，必须基于带补丁的内核构建，而不是直接
     `git clone` 未打补丁的上游。
   - smlibpy wheel 里的 `_core.pyd` 是 **pybind11 扩展，不是可给 JNI 直接加载的 C ABI
     库**；它内部还包含 SmPyLib / SM_API / ext 等层。B 需要自己把这些层（至少当前
     功能所需部分）做成新的原生动态库，并在 Windows/Linux/macOS 上分别编译。
   - 需要维护 C++ 构建链（CMake、编译器/ABI、C++ 运行时）、补丁差异和上游同步；
     上游冻结后如果发现新内核 bug，只能自己修或跟 smlibpy 的 fork 同步。
2. **重做 smlibpy 的高层桥接语义，不只是包一层 C API**
   - 当前 Python 的 `shapes.py` / `operations.py` / `mesh.py` 等做了大量工作：选项校验、
     轮廓/草图容差、拉伸/旋转参数归一化、圆角选取与报错、布尔失败检查、网格三角化
     与逐面分组、拓扑字段、精确测量、错误转换等。JNI 只绑定底层 C API 远远不够。
   - 需要把我们的 `GeometryKernel` 依赖的语义全部在 C++/Java 侧再实现并逐项对齐：
     - `EdgeRef`（端点+法线+曲线折线）→ B-rep 棱的几何解析、相切链/歧义报错；
     - 平面/圆柱/圆锥/圆环/拉伸面/回转面的解析参数、外/内环、边→面邻接；
     - 逐面三角网格（面 id、逐角法线）、空结果/多实体、精确 volume/area/inertia；
     - 0.05/0.07 小圆角、2e7 坐标局部化、绝对容差、失败特征与 last-good 等当前行为。
   - 55 项 Python 测试可以作为参考 oracle，但需要重写成 Java/native 版并补充 C++ 边界
     测试；如果只挑“够用”的子集实现，功能边界和未来扩展要提前定清楚。
3. **崩溃/断言会直接杀死 Minecraft JVM（最危险的运行时问题）**
   - Python sidecar 中内核崩溃只影响子进程；WASM 有沙箱/Worker 重启；native 直连时
     一次野指针、越界、断言失败或 C++ 异常穿越边界就是整个 Minecraft 进程退出。
   - smlibpy 本身带有若干 guard/子进程保护来处理内核风险操作；B 要么重新实现这些
     保护（部分靠进程隔离），要么接受崩溃风险并靠大量测试兜底。若要给所有危险操作
     都加子进程隔离，就会失去“无进程边界”的部分优势。
4. **JNI/JNA 的内存、句柄、异常与线程**
   - `Part`/BRep 句柄生命周期需要明确的 refcount/close/Cleaner；大量临时几何对象
     的 native 内存必须可控，否则会泄漏或把 JVM 堆外内存打爆。
   - JNI 边界要处理异常转换（C++ 异常不能穿过 JNI）、局部/全局引用、线程 attach、
     大数组（位置/索引/法线/拓扑）拷贝；高频调用通常要用 direct buffer 或提前批量化，
     不能每条边一次 JNI 往返。
   - SMLib 很可能不是线程安全的：仍要做单线程内核 + 串行队列、后台 worker；渲染线程
     和服务器 tick 绝不能阻塞在长几何调用上。取消长操作依然困难（通常只能丢弃结果）。
5. **多平台构建、签名与“单一通用 jar”交付**
   - 目标至少 Windows x64、Linux x64、Linux aarch64、macOS x64、macOS arm64；每套
     都要编译、测试、处理 C++ 运行时（Windows）、glibc 基线（Linux）、签名/公证
     （macOS）。CI 和交叉编译/实机测试会增加大量工作。
   - 单 jar 需要把各平台原生库都打进 jar，运行时按 `os/arch` 解压到可写缓存目录；
     还要处理只读 mods 目录、`java.io.tmpdir`、杀毒/沙箱、动态库加载路径、资源清理。
   - 原生库本身虽比 Python/Node 运行时小，但全平台一份一套，最终 jar 体积仍要等
     实际编译后测量（可能是 10 MB 级/平台，不是零成本）。
6. **构建、调试、性能与长期维护**
   - native 崩溃调 JVM 栈/转储、跨语言调试、ASAN/Valgrind 与 JVM 同进程都不如纯
     Java/Python 方便；测试矩阵和日志需要更完善。
   - JNI 只是边界，不是性能银弹：如果拓扑/网格数据逐字段拷贝，或者每次操作重新
     三角化，开销仍会回来；需要从第一天设计结果缓存和批量接口。
   - 需要固定 SMLib 源码/补丁版本，建立自己的 native 发布流程；上游没有承诺稳定性，
     升级要重新构建、重跑全部测试并检查 ABI。
7. **许可/声明与发布**
   - 编译带补丁的 SMLib 要保留 NVIDIA Apache-2.0 版权与 NOTICE、AWV 补丁/包装许可、
     Lato OFL 等；如果同时修改源码，还要保留补丁说明。B 不会绕开上一节提到的仓库
     自身许可冲突，发布前仍必须先统一。

**降低 B 难度的可行顺序：**

- 保留 Python 参考实现和 55 项测试作为 oracle；Java 侧只认稳定的 `GeometryKernel`
  接口，native 实现与 Python 实现并行验证。
- 只编译当前功能所需的内核子集（不编 USD/STEP/图片/字体等），先把 Windows x64 +
  一个最小 C ABI shim 做出来；优先用 JNA（项目已在 Manifold/ezpz 上使用）而不是
  从零写完整 JNI，调用热点/复杂对象再升级 JNI。
- 先覆盖“构建体→切割→圆角→网格/拓扑/测量”的主路径，再补镜像/阵列/克隆/预览；
  对已知高风险操作先保留子进程隔离或降级开关。
- 等接口与测试稳定后再扩平台/做单 jar 全平台打包；不要一开始就五平台 + 全 API。
- 进度上，这不是几天能完成的改动，更像一次独立的内核移植项目；如果按阶段推进，
  可以先以“Windows x64 JNA 原型能否达到体积/稳定性目标”作为 Go/No-Go 门槛。

### 6.1 依据与许可

- PyPI：`smlibpy 0.6.2`（2026-10-28 发布，Development Status 3 - Alpha），
  <https://pypi.org/project/smlibpy/0.6.2/>
- 文档：<https://smlibpy.classcad.ch/docs/kernel/>、<https://smlibpy.classcad.ch/docs/parts/>、
  <https://smlibpy.classcad.ch/docs/analysis/>
- 仓库：<https://github.com/awv-informatik/smlibpy>；内核来自
  <https://github.com/NVIDIA-Omniverse/usd-brep>（SMLib）。
- 包元数据许可表达式（测试中读取并断言）：`MIT AND Apache-2.0 AND OFL-1.1`。
  - smlibpy 包装：MIT；SMLib 内核：Apache-2.0；内置 Lato 字体：OFL-1.1（若只做
    几何、不用 `Text`，字体不是必需，但发布时不要漏 `NOTICE`）。
  - 若打包 Python 解释器 / numpy，还必须附带 PSF / BSD 等对应声明。把第三方
    声明补进 `THIRD-PARTY-NOTICES.md` / `THIRD_PARTY_NOTICES.md`。
- **本项目自身许可目前不是单一结论**：`LICENSE.md`、`gradle.properties`、
  `THIRD-PARTY-NOTICES.md` 互相矛盾，必须先统一（§6.0.A）。不管是 MIT、PolyForm
  Shield 还是 All Rights Reserved，smlibpy 这一组宽松许可组件都可以作为独立
  sidecar 随包分发，但必须完整保留其版权、许可文本和 NOTICE（不是 GPL/LGPL 那种
  传染性风险）。这与旧文档排除的 OCCT/SISL 不同。
- 版本是 0.x Alpha；**必须 pin 版本并在 CI/启动时校验**，只使用封装后且被测试
  钉住的 API，不能直接依赖私有 `_core`/私有函数（除非为性能明确评审并接受升级
  成本）。

### 6.2 功能映射与测试结果

`tools/smlibpy-backend/test_capabilities.py`（59 项）逐项验证：

| 当前功能 | smlibpy 用法（接口层对应） | 测试结果 |
|---|---|---|
| 线/圆/弧/贝塞尔轮廓 | `Polyline/Line/CenterArc/Bezier/Wire/make_face`；精确外环+孔 | 通过；圆/弧→精确圆柱/圆环面，贝塞尔拉伸面为次数 (1,3) |
| 外环 + 孔 + 多分离区域 | `Sketch` 2D 差/并 或 `make_face(..., holes)`；`extrude` | 通过；2 solids、体积与解析值一致 |
| 单面/对称/双向拉伸 | 草图平面偏移 + `extrude` | 通过；±深度映射正确，bbox/体积吻合 |
| 旋转（任意轴/整圈/部分/负向/偏移轴） | `revolve(Axis, angle)` | 通过；整圈 45π、部分 45π/4、偏移轴 30π；圆→圆环面精确 `torus` |
| 拉伸切割/旋转切割/整圈切割 | `-` 或 `cut`；多工具 | 通过；通孔 flush/protruding 体积相同且 strict valid；整圈切环产生 2 solids、体积 1449.20355 |
| 空切割/不交/分割 | 布尔返回空 Part / 多 solids | 通过；空结果 0 面 + `is_valid()==False`，需在 bridge 转为 `EMPTY_RESULT` |
| 圆角（直棱/多棱角部/小半径） | `fillet(edges, radius)` | 通过；单棱体积符合解析式；0.05/0.07 格通过；4 顶棱 r=1 体积 472.657833 |
| 圆角（圆弧棱/凹棱） | `fillet` | 通过；通孔圆棱 0.3 成功；L 形凹棱 0.5 成功 |
| 文件/名称/历史 | `named`、`new`、`derived_from`、`joining` | 通过；面名过布尔仍在；joining 返回 2 条圆棱 |
| 镜像/平移/旋转/等比缩放 | `mirror/translate/rotate/scale` | 通过；体积/包围盒/有效性正确 |
| 精确拓扑 | `Face/Edge/Vertex/Wire`、`geom_type`、`area`、`axis`、`arc_center`、`convexity`、`outer_wire/inner_wires` | 通过；面/棱/顶点数、圆半径/长度、面法线、凹棱可读；**邻接需遍历面环** |
| NURBS 数据 | `Face.nurbs()` | 通过；plane(1,1)、cylinder(2,1,有理)、cone/sphere/torus(2,2,有理)、Bezier 拉伸面(1,3) |
| 精确测量 | `volume/area/mass_properties` | 通过；解析值和惯性对照；网格体积不用于质量 |
| 射线求交 | `Part.raycast` | 通过；距离/命中面/法线准确 |
| 无损缓存格式 | `to_smp/from_smp` | 通过；体积/面数保持（仅验证能力，不作存档格式） |

sidecar 原型 `test_bridge_contract.py`（8 项）通过：握手、版本、协议帧、带 2e7
偏移的 0.05 圆角、272 三角面/逐面 id 的 JSON 传输、拓扑字段、类型错误、stdout
噪声隔离（Python stdout + fd1 原生写入）、重启后旧句柄失效、重新建模恢复、
ping 延迟。合计 **55 项全部通过**。

### 6.3 实测性能（本机 Windows，Python 3.14.7，0.6.2）

| 操作 | 耗时（稳定后） |
|---|---|
| 10×8×4 板减 Φ4 通孔（构建+布尔） | 约 20–30 ms |
| 再加 0.05 格圆角 | 约 30 ms |
| 20×16 圆角板 + 6 孔（18 面）构建 | 约 60–190 ms（随机器负载波动） |
| 该模型 `tessellate`（0.002 容差，1548 三角面） | 约 130–270 ms |
| 该模型 `face_meshes`（逐面分组，同一容差） | 约 116–250 ms |
| `is_valid()` / `check()` | 约 30 ms / 140 ms |
| `Face.uv_at` 每面一次 × 18 面 | 约 200 ms（**不可用于逐顶点**） |
| `import smlibpy` 冷启动 | 约 1.1–1.2 s；sidecar 进程整体启动约 1.2–2.0 s |
| sidecar 控制面 ping | 中位约 0.1–0.3 ms |
| 272 三角面 + 法线 JSON 响应 | 约 45 KB（不含法线的原型响应更小） |

结论：**模型构建本身很快，瓶颈在三角化/逐面分组**；因此必须：
- 按 revision/容差缓存 `bake` 结果；
- 不要同时调用 `tessellate` 和 `face_meshes`（二者各三角化一次；直接调用一次
  `face_meshes` 后合并，或后端内部提供合并接口/缓存）；
- 预览降低容差/角度，交互拖动时使用缓存或 LOD；
- 主线程/渲染线程零同步等待；sidecar 常驻；
- JSON 传输 45 KB/272 三角面尚可；大规模模型（上万三角面）如果每帧传输会
  成为瓶颈，因此必须缓存网格并只在 revision 变化时传一次；必要时再上二进制帧。

### 6.4 测试钉住的约束与坑

按重要性排序：

1. **坐标精度（必须做局部标准坐标系）**：
   - 原点处 0.01–0.5 格圆角均成功；2.0e7 附近直接对 0.05 格做圆角报
     `KernelError`（radius may be too large）。
   - 2.0e7 附近布尔：0.5/0.1/0.05 可过，0.02 细刀切割失败并返回
     `ModelingError`（result partly outside the part）。因此不应假设“只有圆角
     需要平移”；
   - 原点构建后平移回 2e7：`is_valid(strict=True)`、`check()==[]`、可网格化/测量，
     体积误差约 1e-7 相对量级（测试 `test_81`）。这证明规范化可行。
2. **绝对网格容差**：smlibpy 默认 0.1% 包围盒对角线；20 格模型 0.02 格，比 0.05
   圆角粗，会丢细节。显式传 0.001–0.002 格；这是接口必须字段。
3. **精确体积 vs 网格体积**：0.01 容差下 10×8×4 通孔板网格体积与精确值相差约
   0.03%–0.1%；物理质量用 `MeasureInfo.volume`。
4. **`Edge.center()` 不是圆弧中心**：`arc_center` 才是；`Face.center()` 对曲面可能
   不在面上，用 `interior_point()`。
5. **边→面邻接无公开 API**：需要面环遍历生成（测试 `test_62` 演示）。
6. **UV**：0.6.2 没有网格 UV；`Face.uv_at` 逐面 18 次约 200 ms，逐顶点不可行。
   UV 留前端按面语义计算。
7. **拓扑编号不可持久化**：`new/derived_from/joining` 只是一次构建内的历史标记；
   面/棱对象索引不保证跨编辑稳定。沿用 `EdgeRef` 几何锚点 + `sourceFace` 回退。
8. **空结果/多实体语义**：空 Part 不抛异常；布尔可产生多个 solids；前端必须区分
   `EMPTY_RESULT` 与 `MULTI_SOLID`，不要用 `is_valid()==False` 的 Part 覆盖旧几何。
9. **sidecar stdout 隔离**：必须把原生/Python 的标准输出重定向或隔离，否则一次
   printf 就会破坏 JSON-lines；原型用 `os.dup(1)` 保留协议 fd，再把原 fd1 指向
   stderr，测试通过。
10. **`Face` 没有 `tolerance` 属性**（`Edge` 有）；诊断/有效性检查的字段不同。
11. **`face_meshes` 一次调用只切分一次三角化结果**，但比 `tessellate` 单独调用贵
    （多一次逐面拆分/复制顶点）；生产实现要按需选择并缓存。
12. **不要每帧调用 `is_valid`/`check`**（数十到上百毫秒）。

### 6.5 smlibpy / 内核已知局限（与本项目相关）

来自官方 kernel 文档（<https://smlibpy.classcad.ch/docs/kernel/>）：

- 内核在接近极限的圆角仍会失败（例如 10 mm 立方体 r=4.99），复杂布尔后的圆角可能
  在拐角处报错并指明边/角；当前用户存档的 0.05–0.07 小半径已验证可过，但大量
  相交圆角仍需实机/模型语料回归。
- G2/G3 圆角三角交界处仅保证 G1（当前功能只要求等半径普通圆角，影响小）。
- 内核版本/封装仍在 0.x 演化；`check()` 等诊断接口/行为可能变，升级需重跑测试。
- 一些操作（如 shell/offset 的特定模式）会在独立进程运行以避免内核崩溃；我们的
  sidecar 本身已提供进程隔离，但单个请求仍可能超时/崩溃，必须有监督重启与失败
  回退。
- 官方文档明确指出本包有 27 个内核源码补丁，不能简单换成上游未补丁的 usd-brep。

### 6.6 引入方式比较

| 方式 | 做法 | 优点 | 代价/风险 |
|---|---|---|---|
| **A. Python sidecar（开发/测试用；发布时内嵌运行时）** | mod 启动 Python 子进程（venv/系统 Python 3.10–3.15 + smlibpy 0.6.2 + numpy），stdio JSON/binary 协议 | 最快验证；崩溃隔离；升级简单；不污染 JVM classpath | 外部 Python 环境只适合开发/测试；发布时必须把运行时随 jar 内嵌（按 OS/架构分包），进程启动/传输开销存在 |
| B. 按平台打包 sidecar | 每个 OS/架构带 CPython + numpy + smlibpy wheel，解压运行 | 用户体验好、无需装 Python | Windows x64 实测：解压 95.93 MB / 压缩 35.44 MB；多平台矩阵（Windows/Linux x64+arm64/macOS 11+）体积大（粗估全平台 >150 MB 压缩）；许可 NOTICE/升级维护；反病毒/启动延迟；Linux/macOS 无官方 Windows 式 embeddable，需独立 Python 分发或用户 Python |
| C. JNI 直连 SMLib C++ | 自己写 C++ JNI 层，跳过 smlibpy/numpy/Python | 无 Python 依赖、可能更快/更小 | 需要自行编译/维护多平台 native + Apache-2.0 声明；不是“引入 smlibpy”；工程量大，适合后期 |
| D. smlibwasm + JS/WASM 宿主 | 用 `smlibwasm` 的 WebAssembly 版本（Node sidecar，或自行嵌 JS/WASM 引擎） | 无 Python/numpy/OpenBLAS；API 与 smlibpy 一致；wasm 沙箱/Worker 隔离 | Node sidecar 实测约 105.85 MB 解压 / 38.87 MB 压缩（Node 24.20.0 + 包），不比 Python 剪枝版小；Java 内嵌宿主未验证。详见 §6.0.E |

**建议**：开发/测试阶段先用 **A 的外部 Python** 完成集成与回归，同时把 sidecar
协议与打包边界设计为可替换；**发布版**按顶部硬约束二选一：B（按 OS/架构发布自带
运行时的 jar，最快）或 C（native JNI，单 jar 体积/体验最优但工作量大）。D 目前不满足
“拖入即用”。不要把“先验证”和“最终分发体积方案”混在一起。

### 6.7 结论

- **技术上可以引入**：smlibpy 0.6.2 覆盖当前所有实体成形/布尔/圆角/变换/拓扑/
  网格/测量需求，且 NURBS/解析面带来精确拓扑和更干净的圆角/整圈旋转。
- **导入前提**：
  1. 以 sidecar 进程 + 操作级中间层接入，不能当 Java 库；
  2. 必须做局部标准坐标系与绝对网格容差；
  3. 必须重写/适配轮廓精确输出、UV 映射、碰撞代理和拓扑；这些留在 Java；
  4. 固定版本并保留 legacy 回退，先影子/双后端验证，再切默认；
  5. 发布前解决 Python 运行时/打包或走 native 方案。

---

## 7. 分阶段迁移计划（先分离，再替换）

> 时间只表示工作量级（粗估，不含用户实机等待）：S = 半天级，M = 1–3 天，L = 3–5 天。
> 每个阶段单独提交、单独验证；严格按照现有规则——没被用户确认前不要把条目打勾。

### S0（本轮完成）：审计 + 接口 + smlibpy 可行性测试

- 产出本文件、`tools/smlibpy-backend/` 55 项测试；
- 无生产代码改动；
- 验收：测试通过、文档确认；无 Java 行为变化。

### S1：只分离旧后端（零行为变化）—— 第一阶段完成，过渡例外见下

目标：建立门面 + 把 CSG/Manifold/Fillet 等旧几何搬进 legacy，**不换实现**。

本轮（2027-01-01）已完成：
1. 新增 `geometry.api`：`ModelGeometryBackend`、`BackendInfo`、`FilletPreviewSpec`；
   新增进程入口 `geometry.GeometryRuntime`。
2. 新增 `geometry.legacy.LegacyGeometryBackend`：原样转发现有的
   `Solid.placeAll/evaluateSelected`、`ModelUi` 圆角预览、`CloneTool` bounds、
   `Features/Revolve/SketchProfiles` 的 2D 原生兜底。
3. 旧类已实际迁入 `geometry.legacy`：`Csg`、`CsgMesh`、`ManifoldBridge`、
   `PlanarMerge`、`FilletCutter`、`FilletGeom`；旧目录 `sketch/csg`、
   `client/manifold` 删除，tools 引用同步更新。
4. 外部调用点改为只走门面：
   - `SolidClientState`、`ModelBlueprintCodec`、`AssemblyMateService` 的 `placeAll`；
   - `CloneTool` 的 `evaluateSelected` 与 `featureBounds`；
   - `ModelUi` 的圆角 edgeInfo/faceNormals/quadrant/preview；
   - `Features.unionContours`、`Revolve.manifoldRevolve`、
     `SketchProfiles.nativeTriangulate` 不再反射 Manifold，而是走 `GeometryRuntime`。
5. 新增 `tools/GeometryBoundaryCheck.ps1` 并接入 `verify-all`；当前扫描 326 个 Java
   文件，legacy 包外仅保留两个显式过渡例外：`geometry/GeometryRuntime.java`（门面
   引导）和 `sketch/Solid.java`（旧几何实现本体）。
6. `verify-all` 全量 PASS（2027-01-01）：`FULL_TYPECHECK=OK`、`mixin 26/0/0`、
   `lang 1267/1267`、`GEOMETRY_BOUNDARY=OK`、`SKETCH_SOLVER_CHECK=OK 51`、
   `SKETCH_MODEL_CHECK=OK 2483`、`SKETCH_DATA_CHECK=OK 193`、`PART_DATA_CHECK=OK 421`、
   `PARAM_CHECK=OK 23`、GUI 检查全部通过。

验收状态：
- 代码级回归：已完成并通过（见上）；未改任何求值参数/算法/回退路径。
- 依赖规则：`GEOMETRY_BOUNDARY=OK`（Solid 为文档化过渡例外）。
- 用户实机/截图回归：尚未做；S5 之前仍需按“旧存档/渲染/拾取/碰撞/动画/配合”验证。
- **剩余过渡项**：`Solid.java` 内部仍直接使用 legacy 类。按计划在 **S2 抽
  FeatureEvaluator/几何内核**时把这些引用一起移走，并删除
  `GeometryBoundaryCheck.ps1` 里的 `sketch/Solid.java` 例外；S1 不单独做这一步，
  以免在同一个提交里混入特征语义重排。

### S2：抽 FeatureEvaluator + 精确轮廓 + 内核接口

目标：让特征编排脱离几何实现，前端能输出精确 `Profile2D`，为双后端做准备。

任务：
1. 从 `placeAll` 抽出 `FeatureEvaluator`，按 §5.3 保持全部语义；
2. 定义 `GeometryKernel` 接口与 legacy 实现；
3. 在 `SketchProfiles` 增精确环输出（Line/Arc/Circle/Bezier），保持现有采样路径；
4. 定义 `BakeResult`/`TopologyInfo`/`TessellationSpec`/`Error`；
5. `GeometryOutputAdapter` 将内核输出转成 `Solid.Placed` 与 `Features.Graph`；
6. 旧 legacy kernel 的 `bake` 用现有 `SolidMesh`/`Csg`/`Features` 拼出相同数据；
7. 静态检查 legacy 包边界；新增 Java 侧接口契约测试（可选，离线）。

**已落地（2027-01-01，S2 第一阶段）**：
- 精确轮廓：`SketchProfiles.findExactProfile` 保留 `Line2/Arc2/Circle2/Bezier2`，
  复用旧 `nest` 的环/孔归属；旧 `findLoops` 采样路径完全未改。
- 几何契约 DTO：`Profile2D`、`Region2D`、`Curve2D` 四类曲线、`Vec2/Vec3/Frame3`、
  `BodyHandle`、`ExtrudeSpec`、`RevolveSpec`、`BooleanOp`、`TransformSpec`、
  `EdgeSelector`、`TessellationSpec`、`BakeSpec`、`TessellatedMesh`、`TopologyInfo`、
  `MeasureInfo`、`GeometryError`、`BakeResult`、`GeometryKernel`、`GeometryKernelException`。
- 离线契约测试：新增 `tools/GeometryContractCheck.java` 并接入 `verify-all`；
  当前 57 项通过（精确曲线/开链丢弃/辅助线忽略/构造 DTO 字段校验/空结果错误/
  `GeometryOutputAdapter` 网格与 Graph 映射/`FeatureEvaluator` 选中特征语义与缓存）。
- `GeometryOutputAdapter`（S2 部分）：`toMesh(TessellatedMesh)` 按逐角法线展开为
  `SolidMesh.Mesh`；`toGraph(UUID, TopologyInfo, TessellatedMesh)` 直接构造
  `Features.Graph`（面/边界线段/棱/顶点），无拓扑时返回空图。
- `FeatureEvaluator`（S2 部分）：新增 `geometry/eval/FeatureEvaluator.java`，迁出
  `evaluateSelected` 的选中子集语义、`selectedBounds` 与克隆预览缓存；
  `Solid.evaluateSelected` 与 `LegacyGeometryBackend.evaluateSelected` 均转发到它；
  `Solid.placeAll` 中的特征编排（切割 index/圆角 EdgeRef/镜像/阵列/克隆）仍在原处。
- **未完成**：`FeatureEvaluator.placeAll` 的特征编排仍未抽出（`Solid.java` 仍在边界
  白名单）；`LegacyGeometryKernel` 尚未实现；`GeometryOutputAdapter.toPlaced` 仍需等
  legacy kernel 输出后接入。
- 本轮验证：`.\gradlew.bat compileJava --offline` 成功；
  `verify-all.ps1 -NoProgress -Only sketch` → `VERIFY_ALL=PASS`，
  `GEOMETRY_CONTRACT_CHECK=OK checks=57 failures=0`。

验收（最终）：
- legacy 门面结果保持与 S1 基线一致；
- 精确轮廓的采样版本与原 `Profile` 在现有断言内一致，非采样曲线路径通过单元测试；
- 接口契约（字段完整性、空结果/错误）可离线测试。

### S3：SMLib sidecar 与 SmlibKernel

目标：实现 `SmlibKernel`，不默认切换，只允许显式选择/测试。

任务：
1. 生产级 sidecar（不是测试原型）：长度前缀/JSON 控制帧、批量数组（可先 JSON，
   大网格再二进制）、版本握手、能力协商、取消/超时、stdin/stdout 隔离、进程监督
   与重启、日志走 stderr/独立文件；
2. `SmlibKernel`：实现 extrude/revolve/boolean/fillet/transform/bake/measure；
   - 局部标准坐标系（§4.7）；
   - `EdgeSelector` 几何解析；
   - 绝对容差/分级 LOD；
   - 错误码映射（含空/多实体/无效）；
3. 轮廓精确转换：`Profile2D` → smlibpy `Wire/make_face`（线/圆/弧/贝塞尔、多区域、
   孔）；
4. 生产桥的 `bake` 返回逐面分组网格 + 拓扑 + 精确测量；
5. 缓存/队列/请求合并；
6. 加 `geometry.backend` 选择（内部配置/测试开关；release 默认 legacy 直到验收通过）；
7. 性能基准：如 20×16 圆角板+6 孔、带 0.05 圆角的孔板、当前存档样例；保存与旧
   legacy 耗时对照。

**已落地（2027-01-01，S3 第一阶段：Python sidecar 候选）**：
- 新增 `tools/smlibpy-backend/sidecar.py`：
  - JSON-lines 协议，请求带 `id`/`op`，响应含 `id`/`ok`/`result` 或结构化 `error`；
  - 启动时先复制协议 fd 再重定向 stdout，避免原生/库打印污染协议；
  - `hello` 握手校验 protocol=1、smlibpy 0.6.2、Python 版本范围；未握手拒绝几何操作；
  - 每个句柄存本地 B-rep + origin，模型坐标只在握手/bake/measure 处换算（2e7 坐标实测通过）；
  - 精确 Profile2D：Line/Circle/Arc/Bezier、多区域、孔 → `Wire`/`make_face`；
  - 操作：extrude、revolve、boolean（union/difference/intersection，多工具）、transform
    （translate/rotate/scale/mirror）、fillet（端点+p折线 EdgeSelector 匹配，ONE_EDGE/
    基础 TANGENT_CHAIN）、bake（topology + 逐面网格 + 精确 measure）、measure、release；
  - bake 结果按句柄+容差缓存；空结果/未知句柄/坏请求/无效轮廓映射为结构化错误码。
- 新增 `tools/smlibpy-backend/test_sidecar.py` 8 项测试；本目录 Python 测试现共 **63 项**
  （47 能力 + 8 原型桥接 + 8 sidecar），全部通过。
- **S3 第二阶段：Java 客户端与内核**：
  - `geometry/smlib/SmlibKernelClient.java`：启动外部 Python（开发/测试用，系统属性
    `sablestopnow.smlib.python`/`sablestopnow.smlib.sidecar` 或环境变量
    `SABLESTOPNOW_SMLIB_PYTHON`/`SABLESTOPNOW_SMLIB_SIDECAR`）；JSON-lines `hello`
    握手（protocol=1、smlibpy 0.6.2）；后台线程读响应/消费 stderr；按 id 的
    CompletableFuture + 超时；结构化错误映射；close 发送 shutdown/回收进程。
  - `geometry/smlib/SmlibKernel.java`：实现全部 `GeometryKernel` 操作并完成
    DTO↔协议映射（精确 Profile2D 四类曲线、Frame3、变换、EdgeSelector、BakeResult、
    TopologyInfo、TessellatedMesh、MeasureInfo）；sidecar 失败在 bake 中返回
    `BakeResult.failed`，其余操作抛 `GeometryKernelException`。
  - `tools/SmlibKernelCheck.java`：Java → 真实 Python sidecar 端到端 20 项检查（带孔板
    2e7 坐标、布尔差集、圆角、变换、bake 拓扑/网格/精确测量、精确圆弧/贝塞尔、旋转、
    错误码/释放）。已接入 `verify-all` 的可选 `smlib` 块（需本地 Python venv、
    `build/classes/java/main`、Gson 与 annotations jar；缺省时 SKIP）。
  - 实测：`SMLIB_KERNEL_CHECK=OK checks=20 failures=0`；全量 `verify-all` → `VERIFY_ALL=PASS`。
- **S3 第三阶段：内嵌运行时打包（Windows x64 已实测）**：
  - `tools/package-smlib-runtime.ps1` 把剪枝后的 embeddable Python + smlibpy/numpy +
    `sidecar.py` 打成 `runtime.zip`；本机产物 32,288,577 字节。
  - `build.gradle` 支持 `-Psablestopnow.smlibRuntimeZip=<zip>`（可选
    `-Psablestopnow.smlibPlatform=windows-x86_64`）把运行时打进
    `sablestopnow/smlib/<platform>/runtime.zip`，并把 jar classifier 设为平台名；
    Windows x64 产物 `build/libs/aeronautics-tweaks-toolkit-1.1.1-windows-x86_64.jar`
    约 36.9 MB。
  - `geometry/smlib/SmlibRuntimeResolver.java`：从 classpath 资源解压内嵌运行时到
    `~/.sablestopnow/smlib-runtime/...` 缓存（防 zip slip、Unix 可执行位、复用缓存）；
    `SmlibKernelClient.open()` 在未配置外部 Python 时自动使用内嵌运行时。
  - 实测：只用 `build/libs/...-windows-x86_64.jar` 启动 harness（不设置 Python/路径
    系统属性），内嵌运行时被解出并运行 → `SMLIB_KERNEL_CHECK=OK checks=20 failures=0`。
- 打包脚本通用化：`tools/package-smlib-runtime.ps1` 自动识别 `python.exe` / `python3` /
  `python`（可用 `-PythonExecutable` 显式指定），`-OutZip` 可指向任意平台；build.gradle
  的 `-Psablestopnow.smlibPlatform` 可传 `linux-x86_64` / `linux-aarch64` /
  `macos-x86_64` / `macos-aarch64`。Windows x64 路径已复测（zip 32,288,577 字节）；
  **Linux/macOS 运行时目录尚未制作、未实机验证**。
- **S3 仍待完成**：Linux/macOS 运行时与全平台打包；取消/请求优先级强化（超时强杀已落地：
  `SmlibKernelClient` 超时后关闭写端并 `destroyForcibly` sidecar，下一次 `placeAll` 自动
  重启；进程死亡后下一次 `placeAll` 也会自动重启）；长度前缀或二进制批量帧；生产环境日志/
  权限策略与实机挂载；`EdgeSelector` 法线消歧与完整 tangent chain、拓扑圆棱
  axis/start/sweep 等细化；S4 接入前不得切换默认后端。

验收：
- 本目录 63 项 Python 测试在 CI/开发机全过（版本 pin）；
- Java 集成测试/开发实机中：启用 SMLib 后端后，当前存档样例的全部特征可生成有效
  实体；体积与旧后端差异在约定容差内（见 §7.1）；
- sidecar 崩溃/重启、错误码、超时测试通过；主线程不阻塞；
- legacy 默认路径无回归。

### S4：拓扑/渲染/拾取/贴图/碰撞适配接入

目标：让现有消费者真正用上后端拓扑与网格。

任务：
1. `Features.of/ofNow` 优先用 `BakeResult.topology` 构造 `Features.Graph`，网格重建
   仅作 legacy/失败回退；移除 Manifold 反射；
2. `GeomPick`/`MateGeometryMath` 使用精确面和棱参数（圆柱面用后端轴/半径，圆棱用
   `arc_center`）；保留 R5-11 的面/线/点优先级与 Alt 反转；
3. 渲染：`SolidMesh.Mesh` 适配、逐面三角形、法线、面 id；
4. UV：实现 §4.4 的 Java 侧 `UvPolicy`（平面/圆柱/圆锥/圆环/拉伸/回转；自由曲面
   triplanar 回退）；不逐顶点调 `uv_at`；
5. 碰撞：前端用后端网格+精确体积生成代理；先保持服务器原有使用方式，修
   “原始基元 vs 已求值”另开条目；
6. 动画：`ModelGroups` 面 id/连通分量在重复顶点网格上的正确性；
7. 预览：`ModelUi` 的旋转/圆角预览走 `SmlibKernel` + 缓存，确认预览与最终一致；
8. 触发点/文字 `sourceFace` 回退验证。

**已落地（2027-01-01，S4 过渡第一阶段）**：
- 新增 `geometry/smlib/SmlibGeometryBackend.java`（实现 `ModelGeometryBackend`）：
  - 支持的 body：若干材料（Extrusion/Revolution）各自独立求值，可选 Cut/RevolutionCut
    （遵守 `material.index < cut.index` 作用范围）+ 可选 Fillet（按 `EdgeRef.solidId`
    归属到具体材料，curve 用 TANGENT_CHAIN，否则 ONE_EDGE）；指向 Cut/RevolutionCut/
    Plane/Fillet 或失效 id 的 EdgeRef 按旧后端语义用起点落在材料原始包围盒（0.05 容差、
    材料顺序首个）重新归属，无法归属的棱跳过；
  - Mirror/Pattern：源可为材料、Cut/RevolutionCut、Fillet 或非几何特征；源列表中的 Fillet
    特征会把归属源材料的棱按镜像反射（端点/曲线点/法线一起反射）或阵列平移应用到对应副本；
    body 可同时有 Fillet——主材料应用圆角，镜像/阵列副本按旧后端 `baseEvalOf` 取圆角前几何并
    使用 body 的全部切割（忽略 index 过滤）；通过 `TransformSpec.Mirror/Translate` 生成，再
    bake 为各自 `Placed`；阵列偏移按方向笛卡尔积跳过零偏移；指向镜像/阵列特征的 Fillet
    EdgeRef 在对应副本生成时应用（镜像保持已反射坐标，阵列按副本偏移平移，匹配旧后端）；
  - Clone：按旧后端 `evaluateSelected` 语义，只对选中的材料/Cut/RevolutionCut/Fillet 做
    子集求值（可多材料、可含切割/圆角；镜像/阵列/克隆源忽略）；公共中心取选中几何网格
    包围盒的并集中心；输出网格/线框/盒使用与旧后端相同的 `clonePoint/cloneMesh` 仿射变换，
    特征图用 `Features.transform` 复用源精确图；旋转矩阵匹配 JOML `rotationXYZ`（Rx·Ry·Rz）；
  - 通过 SMLibKernel 生成/布尔/圆角/bake；`GeometryOutputAdapter` 转 `Solid.Placed`；
    线框来自 `TopologyInfo.edges[].polyline`；碰撞盒暂由网格体素化生成（S4 后续替换）；
  - UV 第一阶段：新增 `GeometryUvPolicy` + `GeometryOutputAdapter.toMesh(mesh, topology,
    planeOrigin, planeNormal)`；平面侧面按材料草图法线对齐；圆柱面 radius*解缠角度 + 轴向 v；
    圆锥面用局部半径*角度 + 轴向高度；球面用 radius*(经度/纬度)；圆环面用
    majorRadius*绕轴角 + minorRadius*管截面角（角度在三角形内解缠）；封盖仍由渲染侧平面
    投影处理；B 样条/自由曲面及其他面三平面兜底；未做实机视觉验证；
  - 指向 Clone 产物的 Fillet EdgeRef 按旧后端语义忽略（不作用于主材料或克隆副本），
    不再导致整体回退；
  - 任何不支持情况（草图缺失、精确轮廓为空、sidecar 失败）整体回退 legacy，不在同一
    body 混合两套几何来源；
  - 精确面语义/拾取/拓扑消费者接入与实机视觉验证尚未完成，因此**默认仍是 legacy**。
- 内部开关：`GeometryRuntime.backend()` 支持系统属性
  `-Dsablestopnow.geometry.backend=smlib` 首次取用时懒加载 SMLib 后端；否则 legacy；
  打开失败回退 legacy。默认发布/实机验收前不得启用。
- 新增 `tools/SmlibBackendCheck.java`（94 项）：真实 Solid/Sketch（2×2×2 拉伸、1×1 通切、
  顶边 0.2 圆角、多材料+index 切割作用范围、Mirror 副本、Pattern 三副本、带缩放/旋转/
  平移的 Clone 副本、Clone 选中材料+切割+圆角子集求值副本、Fillet+Mirror+切割源组合、
  
  指向切割 id 的 Fillet 归属重映射、镜像/阵列产物上的 Fillet、镜像/阵列的圆角源、
  Clone 产物上的 Fillet 引用（忽略）、Circle 拉伸圆柱、Cone/Sphere/Torus 合成 UV、
  ModelGroups 连通分量与精确拓扑边段、sidecar 强制杀死后重启）→
  SMLibGeometryBackend → `Placed` 的网格体积/线框/盒/法线/UV/位置检查；
  接入 `verify-all` 的 `smlib` 块；另验证精确拓扑图注册与 `Features.ofNow` 直接命中该图。
- 精确拓扑消费：新增 `geometry/eval/GeometryTopologyCache.java`（网格身份弱引用缓存）。
  `SmlibGeometryBackend` bake 后把 `GeometryOutputAdapter.toGraph(...)` 注册到该缓存；
  `Features.of/ofNow` 在建网格特征图之前优先命中它，未注册的 legacy 路径行为不变。
- 实测：`SMLIB_BACKEND_CHECK=OK checks=94 failures=0`；全量 `verify-all` → `VERIFY_ALL=PASS`。

验收：
- 视觉/贴图/圆角/镜像/阵列/克隆/动画/触发点/放置/碰撞回归通过；
- 拾取测试覆盖 R9-1 场景（圆角圆柱面在端部/边界可选；Alt 选轮廓棱线/圆；默认
  面优先）；
- 没有渲染线程/服务器 tick 的同步 sidecar 调用；
- 网格/拓扑缓存命中时无重复三角化。

### S5：双后端影子验证 → 默认切换 → 清理

任务：
1. 开发/测试阶段同时启用 legacy 与 SMLib，影子计算/比较并记录差异（只在测试
   开关打开时）；对比体积/包围盒/有效性/拓扑语义/网格误差/关键面类型；
2. 用户实机测试通过后，将 SMLib 设为默认，保留 legacy 临时回退开关；
3. 修复实机问题（UV、碰撞、面序、边解析、性能、崩溃恢复）；
4. 删除 `geometry.legacy` 与 JNA/Manifold 原生库、`FilletCutter`/`FilletGeom`
   等旧几何实现和对应测试（或把仍有价值的测试改写成固定语料）；
5. 最终确定发布打包方案（§6.6）并补 `THIRD-PARTY-NOTICES`；
6. 更新所有相关文档。

**已落地（2027-01-01，影子验证工具）**：
- 新增 `tools/SmlibParityCheck.java`（157 项）：同一套真实 `Solid/Sketch`（box、cut、
  cut-owned Fillet 重归属、多材料+index 切割、Mirror、Pattern、Clone、Clone 选中材料+切割+圆角、
  Fillet+Mirror+切割源、镜像/阵列产物上的 Fillet、镜像/阵列的圆角源、Clone 产物上的
  Fillet 共 14 个场景）分别交给 `GeometryRuntime.legacy()` 与 `SmlibGeometryBackend`，比较
  `Placed` 数量/顺序/view id/index/shape 类、网格体积（相对差 ≤1e-5）、网格包围盒
  （各轴 ≤1e-4）；legacy 的 `[load]` 日志在 harness 内被静音。
- 已接入 `verify-all` 的 `smlib` 块；结果 `SMLIB_PARITY_CHECK=OK checks=157 failures=0
  maxVolumeRelDiff≈4.1e-7 maxBboxDiff≈8.9e-16`。
- 新增 `geometry/eval/ShadowGeometryBackend.java`（进程内影子开关）：
  `-Dsablestopnow.geometry.backend=shadow` 时以 legacy 为主后端渲染，同时把同一请求交给
  Smlib 候选后端，按相同容差比较并只写差异日志（`System.err` 前缀
  `[sablestopnow][shadow]`，最多 100 条）；候选抛错只记录并返回主结果。shadow 模式不改变
  渲染结果或存档格式。
- 验证：`SmlibParityCheck` 末尾用 `ShadowGeometryBackend` 包装跑 box 场景，返回 primary
  结果且无差异日志。
- 仍未做：真实游戏内/旧存档影子对比与用户实机验收；S5 任务 1 完成了可重复的自动对比
  与进程内开关，尚未做实机验证。
- 实机验收步骤、日志观察项与反馈格式见
  [`SMLib后端实机验收清单.md`](SMLib后端实机验收清单.md)。

验收：
- 用户实机通过；关闭 legacy 回退后构建/测试均通过；
- 旧存档打开、零件编辑、配合、蓝图、动画、碰撞、重新进世界正常；
- 净删除旧 JS/Manifold 库与 native dll，无遗留反射调用。

### 7.1 对比/验收容差建议

不要拿“面数、三角面数、面顺序”做逐字节比较（B-rep 合并/切分策略不同）。建议：

- 有效性：`is_valid(strict=True)` 且无致命 `check()` 问题；
- 体积：相对差 ≤ 1e-5–1e-4（简单解析形可到 1e-7；复杂圆角/布尔按 1e-4，需记录）；
- 包围盒：各轴 ≤ max(1e-4, 尺寸×1e-5)；
- 实体/组件数、孔数、关键面类型数量（平面/圆柱/圆环等）：必须一致或有明确理由；
- 表面积：相对差 ≤ 1e-4；
- 网格：弦高 ≤ 配置容差，包围盒接近精确 bbox，法线朝外，所有面有分组；
- 拓扑语义：孔洞有内环，凹棱/凸棱分类正确，圆棱的半径/中心/轴准确；
- 物理：质量用精确体积（与参考体积比 ≤1e-5）；碰撞代理数量上限；无 NaN；
- 性能：bake 结果缓存命中，交互流程不长时间阻塞（避免卡顿阈值按实机数据调）。

### 7.2 回滚策略

- 单个开关选择后端（`legacy` / `smlib`）；切换只影响几何求值，不影响存档格式；
- SMLib 后端有按请求的 legacy 回退策略（最好整体回退一个 body，避免同一 body 混合
  两套几何来源造成拓扑错配）；
- 失败特征沿用现有标红/保留 last-good 模式；
- sidecar 不可用时可自动禁用 SMLib 并记录日志；
- 合并前保留旧路径直到用户实机确认；清理提交在确认之后单独做。

---

## 8. 待确认的决策（需要你拍板）

**已确认（2027-01-01）**：项目自身许可为 **MIT**；许可冲突已修正（`LICENSE.md`、
`mod_license`、jar 元数据、`README*`、`THIRD-PARTY-NOTICES.md` 全部对齐）。
`THIRD-PARTY-NOTICES.md` 已新增 §0，列出 `runtime.zip` 内 Python 3.14.7、smlibpy 0.6.2、
USD BRep/SMLib、numpy 2.6.0、Lato 1.105、Brotli 字典的版本/许可与随包路径；完整文本随
`runtime.zip` 分发。仍缺上游 smlibpy 未携带的 USD BRep `THIRD_PARTY_NOTICES.md`，
发布前需补齐。

1. **正式发布的交付形态（已确认 2027-01-01）**：采用 **A：按 OS/架构分发自带
   Python 运行时的 jar**。首版先 Windows x64，后续补 Linux/macOS；玩家只需下载
   对应平台 jar 拖入 `mods`，不要求安装 Python/Node，不做首次联网下载。
   **B（单 jar native JNI）**暂不做；若未来必须单 jar，再按 §6.0.F 立项评估。
   （smlibwasm/Node 不满足当前发布形态，详见 §6.0.E。）
2. **替换范围**：确认按本文“整套实体内核（基础体+布尔+圆角+变换+拓扑/网格/测量）”
   替换，而不是只替换布尔/Manifold。**建议**：整套，否则 NURBS 精确性在入口丢失。
3. **物理代理**：确认“碰撞盒/体素/凸分解继续留在 Java 前端，后端只给网格和精确
   体积”；以及是否允许把服务器碰撞从“原始基元”改为“已求值结果”作为**另一个**
   独立修复（不在 S1 顺手做）。**建议**：是。
4. **UV 方案**：确认贴图 UV 继续由 Java 按面语义计算（而不是要求后端输出网格 UV）；
   对自由曲面继续用现有 triplanar 兜底。**建议**：是。
5. **多平台与打包优先级**：按已确认的 A，首版先 Windows x64 自包含 jar；Linux
   x64/aarch64、macOS x64/arm64 的运行时包与打包矩阵后续安排（需要时再确认目标
   平台优先级）。
6. **实机验收范围**：旧存档（含 2e7 坐标、0.05/0.07 圆角、镜面/阵列/克隆、配合、
   动画、碰撞）是否作为 S5 的硬门槛；**建议**：是。

---

## 9. 本轮测试与验证产物

### 9.1 测试命令与结果

```powershell
python -m venv .dsh-tmp\smlibpy-venv
.dsh-tmp\smlibpy-venv\Scripts\python.exe -m pip install -r tools\smlibpy-backend\requirements.txt
.dsh-tmp\smlibpy-venv\Scripts\python.exe -m unittest discover -s tools\smlibpy-backend -p "test_*.py" -v
```

本机结果（2027-01-01，最后一次全量运行；耗时随机器负载有波动）：

```text
Ran 55 tests in 24.581s
OK
[bridge] startup_ms=1793.2 ping_median_ms=0.107 ping_max_ms=0.232
[bridge] tessellation: tris=272 verts=280 tessellate_ms=28.0 pack_ms=2.4
[perf] representative pipeline (ms) build/mesh/face_meshes:
       [(109.3, 259.0, 260.7), (91.7, 201.6, 308.3)] tris=1548 faces=18
```

- 能力测试 59 项（`test_capabilities.py`）；桥接契约测试 8 项
  （`test_bridge_contract.py`）；共 55 项全过。
- 发布打包验证：CPython 3.14.7 `python-3.14.7-embed-amd64.zip`（12.67 MB）解压后
  与清理过的 `smlibpy 0.6.2 + numpy 2.6.0`（71.28 MB）组合，实测可导入并运行
  `test_capabilities.py` 全部 59 项（约 5.3 s）；整个目录 deflate zip 为 35.44 MB
  （解压 95.93 MB）。
- 测试程序的位置与运行说明见 `tools/smlibpy-backend/README.md`。
- 本轮未改 Java 生产代码；既有门禁仍已运行并全部通过：
  `VERIFY_ALL=PASS`（FULL_TYPECHECK=OK；GUI_LINT 7/8/6；OUTLINE 14；mixin 26/0/0；
  lang 1267/1267；SKETCH_MODEL 2483/0；PART_DATA 421/0 等）。新增的 Python 测试
  不接入 `verify-all` 默认门禁。

S1 验证（2027-01-01，实际改代码后）：
- 许可统一：`.\gradlew.bat build --offline --console=plain` 成功；jar 内
  `META-INF/neoforge.mods.toml` 的 `license = "MIT"`，jar 根目录包含
  `LICENSE.md` 与 `THIRD-PARTY-NOTICES.md`。
- 编译：`.\gradlew.bat compileJava --offline --console=plain` 成功。
- 静态边界：`powershell -NoProfile -ExecutionPolicy Bypass -File tools\GeometryBoundaryCheck.ps1`
  → `GEOMETRY_BOUNDARY=OK`（326 个 Java 文件；显式例外 `GeometryRuntime`、`Solid`）。
- 全量门禁：`powershell -NoProfile -ExecutionPolicy Bypass -File tools\verify-all.ps1 -NoProgress`
  → `VERIFY_ALL=PASS`；`SKETCH_MODEL_CHECK=OK checks=2483 failures=0`；
  `SKETCH_DATA_CHECK=OK checks=193 failures=0`；`GEOMETRY_BOUNDARY=OK`。
- 构建与打包：`.\gradlew.bat build --offline --console=plain` 成功；jar 内
  `license = "MIT"`，根目录有 `LICENSE.md` 与 `THIRD-PARTY-NOTICES.md`。
- Python 回归：`.dsh-tmp\smlibpy-venv\Scripts\python.exe -m unittest discover -s tools\smlibpy-backend -p "test_*.py"`
  → `Ran 55 tests ... OK`（2027-01-01）。
- 未做项：用户实机/截图回归；S5 前补做。

S2 第一阶段验证（2027-01-01，当前工作树）：
- 精确轮廓与内核契约 DTO 已加入 `geometry.api`；`SketchProfiles.findExactProfile` 保留
  Line/Arc/Circle/Bezier 类型，旧 `findLoops` 采样路径未改变。
- `.\gradlew.bat compileJava --offline --console=plain` 成功。
- `powershell -NoProfile -ExecutionPolicy Bypass -File tools\verify-all.ps1 -NoProgress -Only sketch`
  → `VERIFY_ALL=PASS`；`GEOMETRY_BOUNDARY=OK`（354 文件）；`GEOMETRY_CONTRACT_CHECK=OK checks=57 failures=0`。
- `GeometryOutputAdapter` 的网格/Graph 映射与 `FeatureEvaluator.evaluateSelected`
  已加入同一契约测试。

S3 第一阶段验证（2027-01-01，Python sidecar 候选）：
- 命令：`.dsh-tmp\smlibpy-venv\Scripts\python.exe -m unittest discover -s tools\smlibpy-backend -p "test_*.py"`
  → `Ran 63 tests ... OK`（47 能力 + 8 原型桥接 + 8 S3 sidecar）。
- `test_sidecar.py` 覆盖：握手门禁/版本不匹配、带孔板在 2e7 坐标下的精确体积/bbox、
  旋转体、布尔差集/空结果、四种变换、圆角 EdgeSelector 与 bake（拓扑/网格/精确测量）、
  精确圆弧/贝塞尔轮廓、错误码/release/stdout 隔离。
- 未做：内嵌运行时/打包；sidecar 尚未进入 jar 或 Gradle 运行路径。

S3 第二阶段验证（2027-01-01，Java SmlibKernel）：
- `tools/SmlibKernelCheck.java` 对真实 sidecar 运行 20 项检查，结果
  `SMLIB_KERNEL_CHECK=OK checks=20 failures=0`。
- 全量 `verify-all`：`VERIFY_ALL=PASS`（含 `SMLIB_KERNEL_CHECK=OK checks=20`、
  `GEOMETRY_BOUNDARY=OK` 356 文件、`FULL_TYPECHECK=OK`）。
- **内嵌运行时实测**：`tools/package-smlib-runtime.ps1` → 32,288,577 字节 runtime.zip；
  `gradlew build -Psablestopnow.smlibRuntimeZip=... -Psablestopnow.smlibPlatform=windows-x86_64`
  → `build/libs/aeronautics-tweaks-toolkit-1.1.1-windows-x86_64.jar`（36,969,690 字节），
  jar 内含 `sablestopnow/smlib/windows-x86_64/runtime.zip`、`LICENSE.md` 与
  `THIRD-PARTY-NOTICES.md`；使用全新 `user.home`、不设置任何 Python 系统属性时，
  `SmlibKernelCheck=OK 20`、`SmlibBackendCheck=OK 89`、`SmlibParityCheck=OK 157` 均由
  jar 内嵌运行时通过。
- 打包脚本已通用化（自动识别 python.exe/python3/python、OutZip/平台参数任意），Windows x64
  已复测 zip 32,288,577 字节；仍缺：实际 Linux/macOS 内嵌运行时制作与实机验证；取消/超时
  强杀/优先级与二进制帧强化（sidecar 进程崩溃后下一次 `placeAll` 自动重启已落地）。

S4 过渡第一阶段验证（2027-01-01，SmlibGeometryBackend）：
- `tools/SmlibBackendCheck.java` 对真实 sidecar 运行 94 项检查，结果
  `SMLIB_BACKEND_CHECK=OK checks=94 failures=0`：2×2×2 拉伸体积 8、1×1×2 通切后体积 6、
  顶边 0.2 圆角体积下降且 >5.9、多材料两两独立且 index 切割作用范围正确、Mirror 副本位于
  x=8..10、Pattern 三副本位于 x=0..2/3..5/6..8、Clone 缩放 2+绕 Z 转 90°+平移后体积 64
  且包围盒 x=10..14/y=-3..5/z=-0.5..1.5；Clone 选中材料+切割+圆角子集后体积 <6 且 >5.9、
  与源体积一致并平移到 x=5..7；Fillet+Mirror+切割源组合中主材料保留切割+圆角
  （体积略小于 6）、镜像副本只有切割（体积 6）位于 x=8..10；指向切割 id 的 Fillet 引用
  按端点包围盒重归属到材料并真正应用圆角（体积 <6 且 >5.9）；指向镜像/阵列产物的
  Fillet 引用在副本上生效（主材料保持体积 8，镜像副本体积 7.9..8，阵列两副本体积
  7.9..8）；镜像/阵列源列表包含 Fillet 时，主材料与副本体积均为 7.9..8（圆角随源复制）；
  线框/体素碰撞盒/法线/UV 来源均来自 SMLib 路径，且 `Features.ofNow` 直接返回注册的精确
  拓扑图（同一实例）；精确图包含 6 个平面面与 >=24 条边界线段；`ModelGroups.build` 对
  SMLib 网格识别出 1 个连通分量并能为面/点查询返回有效组件。
- UV 第一阶段验证：box 侧面 UV 非零且 u 跨度 >1.5；Circle 拉伸圆柱的 u 跨度落在
  (4,8)（半径 1 时约 2π），来自 `GeometryUvPolicy`（圆柱面 radius*解缠角度 + 轴向 v）；
  合成 CONE/SPHERE/TORUS 面各返回 6 个有限角 UV 值且两轴跨度均 >0.05；封盖仍由渲染侧
  平面投影；B 样条/自由曲面暂用三平面；未做实机视觉验证。
- 全量 `verify-all`：`VERIFY_ALL=PASS`（含 `SMLIB_KERNEL_CHECK=OK checks=20`、
  `SMLIB_BACKEND_CHECK=OK checks=94`、`SMLIB_TIMEOUT_CHECK=OK checks=3`、
  `FULL_TYPECHECK=OK`）。
- 进程监督验证：强制杀死 sidecar 后，下一次 `placeAll` 自动重开新 sidecar（kernel 实例
  更换），返回的网格仍来自 SMLib 路径且体积 8；使用 `sidecar_slow.py` 让请求挂起时，
  `SMLIB_TIMEOUT_CHECK=OK checks=3` 验证客户端超时后杀死进程并使 `alive()` 为 false。
  崩溃/超时/未知句柄会标记下次调用前重启；取消/请求优先级仍待完成。
- 支持多材料+cut+fillet+Mirror/Pattern（源可为材料/切割/非几何；body 可有 Fillet，主材料
  应用圆角、镜像/阵列副本取圆角前几何）+Clone（evaluateSelected 子集：材料/Cut/圆角，
  可多材料，输出用旧后端 clonePoint/cloneMesh 变换）+UV 第一阶段（平面侧面/圆柱面/
  三平面兜底）+镜像/阵列产物上的 Fillet+镜像/阵列的圆角源；Clone 产物上的 Fillet 引用
  按旧后端语义忽略；缺草图、精确轮廓为空等整体回退 legacy。默认仍不启用 SMLib 后端。
- 全量 `verify-all` 已重跑：`FULL_TYPECHECK=OK`、`OUTLINE_CHECK=OK 14`、`GEOMETRY_BOUNDARY=OK`、
  `PART_DATA_CHECK=OK 421`、`PARAM_CHECK=OK 23`、GUI 检查全部通过，`VERIFY_ALL=PASS`。
- 未做：FeatureEvaluator/legacy kernel 尚未实现；`GeometryOutputAdapter` 已实现
  mesh/Graph 映射，`toPlaced` 待 legacy kernel 输出接入。

S5 影子对比工具验证（2027-01-01，SmlibParityCheck）：
- 14 个场景（box / cut / cut-owned Fillet 重归属 / 多材料+index 切割 / Mirror / Pattern /
  Clone / Clone 选中材料+切割+圆角 / Fillet+Mirror+切割源 / 镜像产物 Fillet / 阵列产物
  Fillet / 镜像圆角源 / 阵列圆角源 / Clone 产物 Fillet）分别跑 legacy 与 Smlib 后端，结果
  `SMLIB_PARITY_CHECK=OK checks=157 failures=0 maxVolumeRelDiff≈4.1e-7 maxBboxDiff≈8.9e-16`；
  比较了 `Placed` 数量/顺序/view id/index/shape 类、网格体积与包围盒。
- 已接入 `verify-all`；当前仍是开发/测试阶段的离线影子对比，未做实机双后端开关或旧存档对比。

### 9.2 新增/修改的文件

- 新增：`docs/几何后端分离与SMLibPy接入方案.md`（本文件）
- 新增：`tools/smlibpy-backend/README.md`
- 新增：`tools/smlibpy-backend/requirements.txt`
- 新增：`tools/smlibpy-backend/test_capabilities.py`（47 tests）
- 新增：`tools/smlibpy-backend/test_bridge_contract.py`（8 tests）
- 新增：`tools/smlibpy-backend/sidecar_prototype.py`（测试原型）
- 更新：`docs/nurbs-unification-design.md`（修正“不引入第三方”旧结论的适用范围，
  指向本文）
- 更新：`docs/布尔运算-调研.md`、`docs/零件装配系统-可行性与方案.md`、
  `docs/几何特征重建与基准面草图.md`（指向本文/更新旧状态）
- **S0 阶段**未改任何 `src/` 或构建/运行时代码（历史记录）。
- **S1（2027-01-01）新增**：`geometry/GeometryRuntime.java`、
  `geometry/api/{ModelGeometryBackend,BackendInfo,FilletPreviewSpec}.java`、
  `geometry/legacy/LegacyGeometryBackend.java`、`tools/GeometryBoundaryCheck.ps1`。
- **S1 移动**：`sketch/csg/Csg.java`、`CsgMesh.java`、`client/manifold/ManifoldBridge.java`、
  `PlanarMerge.java`、`sketch/FilletCutter.java`、`FilletGeom.java` →
  `geometry/legacy/`。
- **S1 更新**：`SolidClientState`、`ModelBlueprintCodec`、`AssemblyMateService`、
  `CloneTool`、`ModelUi`、`Features`、`Revolve`、`SketchProfiles`、`Solid`、
  `tools/verify-all.ps1`、`tools/*`、`THIRD-PARTY-NOTICES.md`、`gradle.properties`、
  `build.gradle`、`LICENSE.md`、`README*.md`、`THIRD_PARTY_NOTICES.md`、`THIRD-PARTY-NOTICES.md`。
- **S2 第一阶段新增（当前工作树）**：`geometry/api/{Vec2,Vec3,Frame3,Curve2D,Line2,Circle2,Arc2,Bezier2,Region2D,Profile2D,BodyHandle,ExtrudeSpec,RevolveSpec,TransformSpec,BooleanOp,EdgeSelector,TessellationSpec,WireframeSpec,BakeSpec,TessellationSpec,TessellatedMesh,TopologyInfo,MeasureInfo,GeometryError,BakeResult,GeometryKernel,GeometryKernelException}.java`；
  `tools/GeometryContractCheck.java`；修改 `SketchProfiles`（新增 `findExactProfile`）与 `tools/verify-all.ps1`（契约测试 + 离线编译清单）。
- **S2 适配器**：`geometry/eval/GeometryOutputAdapter.java`（`TessellatedMesh` → `SolidMesh.Mesh`，`TopologyInfo` + mesh → `Features.Graph`）。
- **S2 特征语义**：`geometry/eval/FeatureEvaluator.java`（`evaluateSelected`/`selectedBounds`）；`Solid` 与 `LegacyGeometryBackend` 的对应入口改为转发。
- **S3 第一阶段**：`tools/smlibpy-backend/sidecar.py`（生产候选 Python sidecar）、`tools/smlibpy-backend/test_sidecar.py`（8 项测试）；更新 `tools/smlibpy-backend/README.md`。
- **S3 第二阶段**：`geometry/smlib/SmlibKernelClient.java`、`geometry/smlib/SmlibKernel.java`、`tools/SmlibKernelCheck.java`；更新 `tools/verify-all.ps1`（可选 `smlib` 端到端块）。
- **S3 第三阶段**：`geometry/smlib/SmlibRuntimeResolver.java`、`tools/package-smlib-runtime.ps1`；`build.gradle` 支持 `sablestopnow.smlibRuntimeZip`/`smlibPlatform` 和平台 jar classifier；打包脚本已自动识别 python.exe/python3/python 并支持任意平台 OutZip。
- **S3 进程监督第一阶段**：`SmlibKernel.alive()`；`SmlibGeometryBackend` 在崩溃/超时/未知句柄后下一次 `placeAll` 通过 factory 重新打开 sidecar；`SmlibBackendCheck` 增加强杀重启验证。
- **S3 超时强杀**：`SmlibKernelClient` 请求超时时关闭写端并 `destroyForcibly` sidecar；新增测试辅助 `tools/smlibpy-backend/sidecar_slow.py` 与 `tools/SmlibTimeoutCheck.java`（3 项检查，接入 `verify-all`）。
- **S4 过渡第一阶段**：`geometry/smlib/SmlibGeometryBackend.java`、`tools/SmlibBackendCheck.java`；`geometry/GeometryRuntime.java` 新增 `-Dsablestopnow.geometry.backend=smlib` 懒加载开关；`tools/verify-all.ps1` 新增 `SmlibBackendCheck`。
- **S4 拓扑消费第一阶段**：`geometry/eval/GeometryTopologyCache.java`；`Features.of/ofNow` 优先消费后端注册的精确拓扑图；`SmlibGeometryBackend` 在 bake 后注册该图。
- **S4 UV 第一阶段**：`geometry/eval/GeometryUvPolicy.java`；`GeometryOutputAdapter.toMesh(mesh, topology, planeOrigin, planeNormal)` 重载；`SmlibGeometryBackend` 的 bake 路径填充顶点 UV。
- **S5 影子对比第一阶段**：`tools/SmlibParityCheck.java`；`tools/verify-all.ps1` 的 `smlib` 块新增 legacy-vs-Smlib 对比工具。
- **S5 进程内影子开关**：`geometry/eval/ShadowGeometryBackend.java`；`GeometryRuntime` 支持 `-Dsablestopnow.geometry.backend=shadow`；`verify-all` 纯几何编译列表加入该文件。

### 9.3 重要结论摘要（给未来的自己）

- 旧后端是 **`Solid.placeAll` 里的几何 + 分散 helper**，不是只有 `Csg`/`Manifold`；
  拔线时需要改 9 个以上的调用面，特别是预览、服务器碰撞和 `Features`。
- 不能只换布尔/Manifold：否则基础体是网格，NURBS 会退化成 faceted B-rep。
- 对 smlibpy 而言，**坐标规范化**不是优化，是必要条件；2e7 下 0.05 圆角直接失败。
- 网格容差必须传绝对值；物理体积必须用精确积分；UV 不能从 Python 逐顶点取。
- SMLib 面/棱编号只能视为一次求值内的索引；存档继续使用特征参数和 `EdgeRef`。
- 测试环境：Python 3.14.7 + smlibpy 0.6.2；所有 63 项测试通过（47 能力 + 8 原型桥接 + 8 S3 sidecar）。
  S1 的分离与门面已落地；**S2 已完成精确 Profile2D、GeometryKernel 契约 DTO、
  GeometryOutputAdapter、离线契约测试与 FeatureEvaluator.evaluateSelected**；**S3 已完成
  Python sidecar 候选与 Java SmlibKernel/客户端，Java→sidecar 20 项检查通过，Windows x64
  内嵌运行时 jar 也已解出并跑通同样 20 项检查；S4 过渡后端 `SmlibGeometryBackend`
  已通过 94 项检查，默认 legacy，系统属性开关可启用，且 `Features.of/ofNow` 已能直接消费
  其注册的精确拓扑图**。下一步是 Linux/macOS 运行时与全平台打包、进程监督强化、S2 剩余的
  FeatureEvaluator.placeAll 与 LegacyGeometryKernel，以及 S4 的 UV/拾取/动画/碰撞消费者接入；
  仍不得在未实机验收前切换默认后端。

### S5 实机反馈修复第一轮（2027-01-01）

用户以 `-Dsablestopnow.geometry.backend=smlib` 启动实机，确认 JVM 属性与游戏子进程内的
内嵌运行时 sidecar 已生效。旧模型圆角出现大量 `FILLET_FAILED` → legacy 回退，同时反馈
切割偶尔残留一个面、CTM 边框只在鼠标悬停后出现且高亮滞后。用三份本地实机存档
（`新的世界2`、`新的世界`、`New World (1)`）的离线回放驱动修复：

- **圆角直接走 smlibpy**：不再移植旧 CSG/Manifold 的楔块特例。`TANGENT_CHAIN` 用 SMLib
  原生 `Edge.tangent_chain()` 展开（`propagate=False`，直线 `ONE_EDGE` 不被传播）；同一
  特征的多棱/凸凹混合交给一次 `Part.fillet`；曲线选择器按几何采样距离匹配，不依赖旧
  网格的接缝/采样，能匹配跨圆弧+贝塞尔链、被前序圆角截短或被包含的棱；半径恰在几何
  极限（旧存档 0.05/0.07/0.1，如板厚一半）时按 1e-4/5e-4/1e-3 相对容差微缩重试；
  前序特征已删除的旧 EdgeRef 由 Java 请求 `skip_unresolved=true` 跳过，由 sidecar 返回
  warnings 并在 Java 日志中记录，而不是整 body 回退 legacy。sidecar 默认仍是严格模式
  （不传该标志时 `EDGE_NOT_FOUND` 仍失败）。
- **切割**：
  - 挤出切割端面与当前目标投影边界重合（1e-4 内）时向外多伸 0.02，避免刀面与目标共面；
  - 布尔结果按 `[target-tool, target]` 体积区间校验，拒绝 SMLib 在退化刀具上返回的
    静默不改动或异常小体积；失败时按 1.0005/1.002/1.005 扩张刀具重试；
  - 同草图同区间（或更长）的切割直接判定材料被完全切掉；缺草图/空精确轮廓的材料与
    切割按旧后端语义跳过，不再触发整 body 回退；
  - 镜像/阵列副本的切割按材料 index 作用域处理：低于材料的切割不再把副本删掉（旧
    后端因盒近似保留的副本现在与主材料语义一致）；
  - 旧整圈 `RevolutionCut` 中轮廓贴轴的退化情形，微移轴心（约 1e-4 相对量）生成干净
    刀具后重试；布尔失败/无效结果不会再被当作成功。
- **精确圆弧**：`Sketch.arcSweep` 在接近 180° 时只选择方向，不再把扫角强制为精确 ±π，
  修复圆心/端点小偏差导致轮廓闭合差 1e-5 级、进而使整圈旋转切割轴判定失真的问题。
- **CTM/高亮**：上述修复使三份本地实机存档离线回放均为 **0 次 legacy fallback**；SMLib
  成功路径登记精确拓扑图（`GeometryTopologyCache`），`Features.of` 不再需要为这些模型
  异步重建 4 秒级特征图——预期解释并消除 CTM 边框只在悬停后出现/高亮滞后，仍需要重建
  平台 jar 后在真实客户端确认。
- **运行时缓存**：实机重开时发现 `~/.sablestopnow/smlib-runtime/smlibpy-0.6.2-<platform>-v1/`
  仍保存修复前的旧 `sidecar.py`（旧错误文本没有 selector 详情），导致客户端继续触发
  `EDGE_NOT_FOUND` 回退；因此把 `SmlibRuntimeResolver.CACHE_FORMAT` 升为 `v2`，并同步
  `THIRD-PARTY-NOTICES.md` 的缓存路径。平台 jar 内的 `runtime.zip` 已含新 sidecar，下次
  模型求值会重新解压到 v2 目录。
- **验证**：Python 68 项（能力 47 + 桥接 8 + sidecar 13）全过；
  `SMLIB_BACKEND_CHECK=OK checks=117`；`SMLIB_PARITY_CHECK=OK checks=157`；
  `新的世界2`、`新的世界`、`New World (1)` 离线回放 fallback 均为 0；`New World (1)`
  的 7a3d91b1 复杂模型有 20+ 个已不存在的旧圆角棱被跳过并记录 warning。
- **仍未完成**：重建 Windows 平台 jar 后重开实机确认 CTM/高亮；UI 圆角/旋转预览与
  `filletQuadrant/filletPreviewTriangles/revolveContours` 仍在 legacy 兼容方法，后续需
  继续用 smlibpy 替换；Linux/macOS 运行时与 USD BRep notices 仍未做。

---

## 10. 上下文压缩/长期同步约定

本工程会反复压缩上下文，按以下约定同步：

1. **唯一事实来源**：本文件 + `tools/smlibpy-backend/` 测试 + Engramory 项目笔记
   `SableStopNow几何后端迁移` + 当前 git 提交。不要只凭聊天记忆继续。
2. **每个阶段/关键修复结束**：在提交/推送前更新本文件 §7 的进度与“下一步”，
   更新项目记忆笔记的目标/进度/决定/阻碍/下一步；提交后再把最新提交号写进
   记忆笔记（或写“最新提交见 git log”以免过期）。
3. **上下文压缩前**：检查项目记忆笔记是否涵盖当前目标、已确认 A、项目许可已统一
   为 MIT、S1 已完成内容与 `Solid.java` 过渡例外、下一步 S2、55 项 Python 测试状态、
   `verify-all` 最新结果和文档路径；如有遗漏先更新再压缩。
4. **上下文压缩后第一件事**：读 Engramory 项目笔记 + 本文顶部“迁移要点/发布视角/
   开工前确认清单”+ §7；确认工作树状态与最新提交，然后从“下次开工第一步”继续。
5. **不要把当前状态写成永远有效**：版本号、测试数、commit 会在未来变化；以仓库
   文档与测试输出为准，记忆只做指针与定论。
6. **不要跨项目写项目细节到全局记忆**：当前项目没有独立的 `.engramory-memory/`
   库（只能用户创建），所以本项目笔记暂存全局库；若用户以后创建项目库，应把
   本项目状态迁到项目库并只保留通用反馈在全局库。

---

## 11. 参考资料

- smlibpy 0.6.2（PyPI）：<https://pypi.org/project/smlibpy/0.6.2/>
- smlibpy 文档：内核 <https://smlibpy.classcad.ch/docs/kernel/>、部件
  <https://smlibpy.classcad.ch/docs/parts/>、测量
  <https://smlibpy.classcad.ch/docs/analysis/>、概念
  <https://smlibpy.classcad.ch/docs/concepts/>
- smlibpy 仓库：<https://github.com/awv-informatik/smlibpy>
- SMLib 内核（usd-brep）：<https://github.com/NVIDIA-Omniverse/usd-brep>
- 项目既有文档：`docs/nurbs-unification-design.md`、`docs/布尔运算-调研.md`、
  `docs/几何特征重建与基准面草图.md`、`docs/模型性能优化-可行性与方案.md`、
  `docs/零件装配系统-可行性与方案.md`
