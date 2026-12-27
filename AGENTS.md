# Machine-Max — 智能体指南

**生成日期:** 2026-06-08 · **分支:** 1.21.1 · **版本:** 1.0.4

## 概览

基于 NeoForge 1.21.1 的 Minecraft 载具模组。Kotlin + Java 混合，Gradle 8.9（Groovy DSL），JDK 21。
采用数据驱动的部件化载具组装、实时物理模拟（Bullet 物理引擎，通过 Spark-Core 集成）、25 种已开放子系统类型、内容包扩展机制。

## 版本与源码联调

- **日常并行开发默认使用固定版本的二进制依赖。** 各工作树独立使用自己的 `build/` 和 `run/`。即使同级源码目录齐全，也不要让 `runClient` 等日常任务自动启用源码联调。
- **修改影响其他项目的代码或内容时，用源码联调。** 联调 MM 和 ARMS-Core 时，在 ARMS-Core 根目录运行 `.\gradlew --offline -ParmsUseUpstreamSources=true :Machine-Max:check check`。联调客户端或 GameTest 时保留该开关，任务换为 `runClient` 或 `runGameTestServer`。联调 Spark-Core、BallisticsFramework 时，在 MM 根目录运行 `.\gradlew --offline -PmmUseUpstreamSources=true check`。
- **只有用户明确要求时才调整模组或依赖版本号。** 联调和更新本地制品时保持 `gradle.properties#mod_version` 和 `../ARMS-Core/gradle.properties#machine_max_version` 不变。不要为区分本地构建或刷新下游缓存自行升版。
- **同版本覆盖仅限 Maven Local。** 目标版本尚未对外发布且用户明确允许覆盖时，可将联调验证通过的内容按原版本号覆盖发布到本机 Maven Local。仅写入 Maven Local 不算对外发布。已对外发布的版本不得用不同内容覆盖同一坐标。用户已授权的范围内无需重复确认，升版或远程发布需单独授权。

## 依赖项目

| 项目                                                                       | 版本            | 用途                   |
| ------------------------------------------------------------------------ | ------------- | -------------------- |
| [Spark-Core](https://github.com/SolarMoonQAQ/Spark-Core)                 | 1.0.1051      | Bullet 物理引擎封装、实体注册框架、世界阴影事件 |
| [BallisticsFramework](https://github.com/Sweetzonzi/BallisticsFramework) | 1.0.0.alpha.15 | 终端/外部弹道计算 API        |
| [ApricityUI (AUI)](https://github.com/Sweetzonzi/AUI)                    | 1.3.0         | 载具控制面板 Web UI 框架，经 `jarJar` 内嵌进发布 jar |

构建时也依赖 JEI、Jade、KotlinForForge、AzureLib、GeckoLib、Create（兼容层）。

## 项目结构

```
io.github.sweetzonzi.machine_max/
├── MachineMax.java                  # Mod 入口，ObjectRegister 中枢（21 个 TODO）
├── common/                          # # 服务端/共通逻辑
│   ├── mech/                        # ★ 核心域 — 见 common/mech/AGENTS.md
│   │   ├── assembly/                # IPartAssembly、AssemblyTopology、JointGraph、JointFrames 与 ConnectionData
│   │   ├── part/                    # 公共部件 AbstractPart、子零件 SubPart 与部件工厂
│   │   │   ├── regular/             # RegularPart、RegularPartType、RegularPartData
│   │   │   ├── attr/                # SubPartAttr、VariantAttr、连接点与命中箱属性
│   │   │   ├── buoyancy/            # 浮力采样几何、浮箱条件与施力
│   │   │   ├── collision/           # CollisionHandler、CollisionEffectManager
│   │   │   ├── connector/           # AbstractConnector、AdvancedConnector、SimpleConnector
│   │   │   ├── damage/              # 子零件装甲、伤害结算、破片与冲量
│   │   │   ├── data/                # 子零件与自定义连接点状态、弹道扩展
│   │   │   ├── event/               # 连接点与子零件事件
│   │   │   └── interact/            # HitBox、InteractBox、InteractBoxes
│   │   ├── vehicle/                 # 载具宿主 VehicleCore，见 vehicle/AGENTS.md
│   │   │   ├── data/                # VehicleData、BlueprintData、AssemblyData
│   │   │   ├── event/               # 载具与履带事件
│   │   │   └── track/               # 履带装配与物理
│   │   ├── subsystem/               # 25 种已开放子系统实现 — 见 subsystem/AGENTS.md
│   │   │   └── attr/                # SubsystemKinds（类型登记表）、SubsystemCodecs（分派）、WorkingState
│   │   │       ├── dynamic_attr/    # 运行时动态属性类（25 个已开放类型各一份，另有 2 个开发中与 1 个占位）
│   │   │       └── static_attr/     # JSON 驱动静态属性类（与动态属性一一配对）
│   │   ├── projectile/              # 数据驱动投射物系统（SoA 数组）— 见 projectile/AGENTS.md
│   │   ├── signal/                  # 信号系统：Signal, SignalChannel, ISignalBus ... — 见 signal/AGENTS.md
│   │   ├── control/                 # 控制绑定系统：ControlBinding, ControlGroup, GuiAction ...
│   │   ├── energy/                  # 能源系统：EnergyGrid, MechPower, IEnergyStorage ...
│   │   └── molang/                  # MoLang 表达式上下文：MechMolangContext
│   ├── control/                     # 控制算法（不依赖绑定表，可脱离游戏单测）
│   │   ├── PDController, PIDController, SteeringAssist, WrenchAllocator, RotationalMotorControl
│   │   ├── aim/                     # 关节指向几何与解算：JointAimGeometry, AimMath ...
│   │   ├── view/                    # 视角解算：ViewMath
│   │   ├── drive/                   # 横向跟踪与自动驾驶：PathTracker, ReferencePath, SpeedEnvelope ...
│   │   └── nav/                     # 纯 Java 混合 A* 载具规划核：HybridAStarPlanner, NavGrid, AnalyticCurves ...
│   ├── item/                        # PartItem, AssemblyItem, WeldingTorch, Crowbar, Blueprint ...
│   │   └── prop/                    # 物品属性类
│   ├── block/                       # Fabricator, ResearchTable, TotalStation, RoadBase
│   ├── entity/                      # MMVehicleEntity, MMProjectileEntity, PartHitHandler ...
│   ├── menu/                        # FabricatingMenu, ItemStorageSubsystemMenu, VehicleNamingMenu ...
│   ├── recipe/                      # ResearchRecipe, FabricatingRecipe
│   ├── attachment/                  # VehicleAssemblyAttachment, BlueprintAttachment, ControlPreference ...
│   ├── registry/ (Java)             # MMDamageTypes, MMMenus, MMTags
│   └── visual/                      # PartAnimatable, VehicleAnimatable, AnimatableParams,
│                                    # HudStyle, ModelHudStyle, AuiHudStyle, HudElement,
│                                    # HudLayout, HudAnchor, HudView, IHudHost,
│                                    # RenderableBoundingBox, SubPartAnimatable, VisualEffectHelper
├── client/                          # # 客户端渲染、输入、GUI — 见 client/AGENTS.md
│   ├── render/
│   │   ├── renderer/                # VehicleWorldRenderer（载具主画面和阴影）, block/投射物渲染器
│   │   ├── gui/                     # Screen、HUD、3D HUD、动画、面板、控件
│   │   │   ├── screen/              # VehicleControlScreen, FabricatingScreen 等 6 个屏幕
│   │   │   ├── hud/                 # AssemblyHud, CustomHud, InteractHud
│   │   │   ├── hud3d/               # AssemblyHud3D 等 3D HUD
│   │   │   ├── panel/               # 载具信息面板等
│   │   │   ├── tooltip/             # AuiTooltipRenderer：蓝图/装配体的 AUI 悬浮说明
│   │   │   └── animation/           # GUI 动画工具
│   │   ├── renderable/              # ModelAnimatable, GuiAnimatable
│   │   └── MMRenderTypes.java       # 自定义渲染类型
│   ├── input/                       # KeyBinding, RawInputHandler, CameraController
│   ├── compat/                      # Jade / JEI 客户端兼容
│   │   ├── jade/                    # Jade 插件
│   │   └── jei/                     # JEI 插件
│   ├── event/                       # 客户端事件
│   ├── network/                     # ClientResearchHandler
│   ├── MachineMaxClient.java        # 客户端入口
│   ├── ClientSetup.java             # 视觉特效初始化
│   └── MMClientConfig.java          # 客户端设置
├── network/
│   ├── payload/                     # 39 个网络载荷
│   │   ├── assembly/                # 14 个组装相关载荷
│   │   ├── fabrication/             # 4 个制造相关载荷
│   │   ├── projectile/              # 2 个投射物载荷
│   │   └── research/                # 6 个研究系统载荷
│   ├── handler/research/            # 6 个研究系统处理器
│   ├── AGENTS.md                    # 子模块智能体指南
│   └── MMPayloadRegistry.java       # 载荷注册中心
├── mixin/                           # 12 个 Mixin（6 服务端 + 6 客户端）
├── mixin_native/                    # 针对本项目自身类的 AOP Mixin（machine_max.native.mixins.json 注册）
├── mixin_interface/                  # 3 个 Mixin 接口（IClientLevelMixin, IEntityMixin, IProjectileMixin）
├── util/                            # 通用工具：MMMath、Easing、SpringDamper、地形（terrain/）等
├── external/                        # 外部资源与嵌入式引擎
│   ├── js/                          # JS 桥接（早期 Rhino 实现，当前整体注释停用）
│   │   └── hook/                    # AxisHook, EventToJS, KeyHooks
│   ├── MMDynamicRes.java            # Spark-Core 资源加载
│   └── CommentRemover.java          # 注释移除工具
├── datagen/                         # 数据生成器
│   ├── MMGenerator.kt               # 入口（Kotlin）
│   ├── MMLanguageRegistry.java      # 语言翻译器总线
│   └── AGENTS.md                    # 翻译键智能体指南
└── compat/create/                   # Create mod 兼容层
    ├── CreateCompat.java
    ├── CreateCollisionInfo.java
    └── CreateCollisionResolver.java
```

### Kotlin 源码树（`src/main/kotlin/` — 独立于 Java 源）

```
io.github.sweetzonzi.machine_max/
├── common/
│   ├── registry/                    # 14 个注册文件
│   │   ├── MMItems.kt              # 物品注册
│   │   ├── MMBlocks.kt             # 方块注册
│   │   ├── MMEntities.kt           # 实体注册
│   │   ├── MMAttachments.kt        # 实体附件注册
│   │   ├── MMBlockEntities.kt      # 方块实体注册
│   │   ├── MMDataComponents.kt     # 数据组件注册
│   │   ├── MMDataRegistries.kt     # 数据注册表
│   │   ├── MMCodecs.kt             # 编解码器
│   │   ├── MMCreativeTabs.kt       # 创造模式标签页
│   │   ├── MMCommands.kt           # 命令注册
│   │   ├── MMPackModuleRegistries.kt # 内容包模块注册
│   │   ├── MMResources.kt          # 资源注册
│   │   ├── MMSounds.kt             # 音效注册
│   │   └── MMVisualEffects.kt      # 视觉特效注册
│   ├── resource/modules/            # 13 个内容包模块（数据驱动加载）
│   │   ├── PartModule.kt           # 部件模块
│   │   ├── SubsystemModule.kt      # 子系统模块
│   │   ├── ConnectorModule.kt      # 连接器模块
│   │   ├── AssemblyModule.kt       # 装配体模块
│   │   ├── BlueprintModule.kt      # 蓝图模块
│   │   ├── MaterialModule.kt       # 材质模块
│   │   ├── ControlGroupModule.kt   # 控制组模块
│   │   ├── HudModule.kt            # HUD 样式模块
│   │   ├── HudLayoutModule.kt      # HUD 布局模块
│   │   ├── DocumentModule.kt       # AUI 文档资源模块（含物品描述页面）
│   │   ├── FittingModule.kt        # 载具配件型号模块
│   │   ├── ProjectileModule.kt     # 投射物模块
│   │   └── TemplateModule.kt       # 模板模块
│   ├── command/                     # 2 个命令文件
│   │   ├── ResearchCommand.kt
│   │   └── VehicleCommand.kt
│   └── util/sound/                  # 声音合成器
│       ├── MotorSoundSynthesizer.kt
│       └── PistonEngineSoundSynthesizer.kt
└── datagen/
    └── MMGenerator.kt              # 数据生成入口
```

## 快速定位

| 任务         | 位置                                             | 说明                                        |
| ---------- | ---------------------------------------------- | ----------------------------------------- |
| 修改部件物理     | `common/mech/part/`                            | SubPart、连接点、气动力、浮力和装甲 |
| 修改装配体契约   | `common/mech/assembly/`                        | IPartAssembly、ConnectionData |
| 修改载具拓扑     | `common/mech/assembly/`、`common/mech/vehicle/`  | AssemblyTopology 管理结构，VehicleCore 负责拆装和履带 |
| 新增子系统类型    | `common/mech/subsystem/attr/SubsystemKinds.java` | 继承 AbstractSubsystem，模组初始化期用 `SubsystemKinds.register` 登记安装与静态两个 Codec |
| 新增网络包      | `network/payload/` + `MMPayloadRegistry.java`  | 按功能子目录归类                                  |
| 新增 GUI/HUD | `client/render/gui/`                           | Screen、HUD、hud3d、panel                    |
| 新增物品/方块/实体 | `common/registry/`（Kotlin）                     | MMItems.kt, MMBlocks.kt, MMEntities.kt    |
| 新增内容包数据    | `src/main/resources/spark_modules/`            | `Machine-Max_*` 十一个第一方包，见「内容包分层」 |
| 新增配方       | `common/recipe/` + `spark_modules/.../recipe/` | 两部分配合                                     |
| 修复渲染       | `client/render/renderer/`                      | VehicleWorldRenderer 遍历已登记载具的 SubPart |
| 修复碰撞       | `common/mech/part/collision/`               | CollisionHandler + CollisionEffectManager |
| 修复输入/控制    | `client/input/` + `common/mech/control/`       | 键盘 → 网络包 → 信号系统                           |
| 修改自动驾驶跟踪   | `common/control/drive/`                        | PathTracker、ReferencePath、SpeedEnvelope（含倒车段）；台架在 `src/test/.../control/drive/` |
| 修改载具运动规划   | `common/control/nav/`、`common/mech/nav/`      | 纯 Java 规划核（HybridAStarPlanner、NavGrid 等）+ 世界采样/刚体簇包络/异步多段导航；台架与 GameTest 在 `control/nav/` 与 `AutopilotNavGameTest` |
| 修复能源系统     | `common/mech/energy/`                          | EnergyGrid 直流总线                           |
| 修改信号系统     | `common/mech/signal/`                          | SignalChannel, ISignalReceiver/Sender     |
| 修改投射物      | `common/mech/projectile/`                      | ProjectileManager（SoA）、BFDamageApi        |
| 修改 molang  | `common/mech/molang/`                          | MechMolangContext                         |
| 修改方块实体     | `client/render/renderer/block/`                | Fabricator、ResearchTable、TotalStation     |

## 命令

```bash
./gradlew build              # 构建模组 JAR
./gradlew runClient          # 启动客户端
./gradlew runServer          # 启动专用服务器
./gradlew runGameTestServer  # 运行 NeoForge 游戏测试
./gradlew runData            # 重新生成 src/generated/resources/
./gradlew syncSchemas        # 生成内容包 schema 副本与技能快照（构建会自动跑，见「内容包 schema 同步」）
./gradlew checkSchemas       # 校验入库的副本与快照（check 依赖它）
./gradlew syncDocs           # 生成内容包共享文档副本（构建会自动跑，见「内容包共享文档同步」）
./gradlew checkDocs          # 校验共享文档副本（check 依赖它）
./gradlew checkContent       # 校验装配体/蓝图对齐、资源引用与履带配方（check 依赖它，见「内容包引用检查」）
```

### 构建与运行中的客户端并发

多个 Machine-Max 工作树只改本项目时，可以各用自己的 `build/` 和 `run/`，共同读取 Maven Local 中固定版本的 Spark-Core、BallisticsFramework JAR。日常构建默认解析 `gradle.properties` 锁定的二进制版本，不需要额外参数；只有要和上游源码联调时才传 `-PmmUseUpstreamSources=true`。AUI 在两种模式下都通过 Maven 解析。

准备固定制品时，先核对上游源码版本与下游锁定版本一致。缺失的制品可按锁定版本补齐。已有制品按「版本与源码联调」中的授权条件处理。Maven Local 由各工作树共享，避免并发写入同一坐标。

在 MM 根目录按需执行对应制品的发布命令。更新 MM 供 ARMS-Core 使用时只执行第一条。

```powershell
.\gradlew --offline publishToMavenLocal
.\gradlew --offline -PmmUseUpstreamSources=true :Spark-Core:publishToMavenLocal
.\gradlew --offline -PmmUseUpstreamSources=true :BallisticsFramework:publishToMavenLocal
```

发布后在下游根目录用默认二进制模式运行 `.\gradlew --offline check`。涉及客户端启动时再运行 `.\gradlew --offline runClient`，确认实际加载了 Maven Local 的 JAR。MM 各工作树的日常命令如下。

```powershell
.\gradlew --offline build
.\gradlew --offline runGameTestServer
.\gradlew --offline runClient
```

只有需要临时隔离到自定义 Maven 仓库时，才使用以下可选覆盖；IDEA 的 Gradle 运行配置同样无需为默认模式添加参数：

```powershell
$upstream = 'D:/Files/Project_MinecraftMods/Machine-Max/repo/mm-upstream-01'
.\gradlew --offline "-PmmUpstreamRepo=$upstream" build
.\gradlew --offline "-PmmUpstreamRepo=$upstream" runGameTestServer
.\gradlew --offline "-PmmUpstreamRepo=$upstream" runClient
```

默认二进制模式的任务列表不应出现 `:Spark-Core:` 或 `:BallisticsFramework:`。自定义仓库覆盖仅用于临时隔离，不是日常构建要求。它不会改变其它项目的配置；例如 ARMS-Core 若仍直接引用某棵 MM 源码树，仍可能占用那一棵的 MM 产物。联调上游代码请用源码模式，以下文件锁排查适用于该模式：

`:Spark-Core:jar` 或 `:BallisticsFramework:jar` 报下面这种错时**不是代码问题**，是并发：

```
> Task :Spark-Core:jar FAILED
> Unable to delete file '…\Spark-Core\build\libs\SparkCore-1.21.1-neoforge-<版本>.jar'
```

那两个 jar 正在某个 JVM 的类路径上被映射，Windows 不允许删除，Gradle 于是无法原地重建。来源只有几种：有人开着 `runClient` / `runServer` / `runGameTestServer`，或者另一个 agent / 另一个 Gradle 进程正在构建同一棵树。

- **先判断再动手**：`Get-CimInstance Win32_Process -Filter "ProcessId=<pid>" | Select-Object CommandLine` 看命令行——带 `clientRunProgramArgs` 是开发期客户端，带 `runGameTestServer` 是游戏测试服务端。不要为了跑构建去杀用户正在玩的客户端：它拿着旧类，杀掉等于丢测试现场。
- **处理**：等那个进程退出再跑 `check` / `build`。只想跑单测或内容检查时加 `-x :Spark-Core:jar -x :BallisticsFramework:jar`——两个兄弟项目的源码没改时，磁盘上那份 jar 仍然可用，跳过的只是重新打包。
- `checkContent` / `checkSchemas` 不碰这两个 jar，任何时候都能跑。
- **同一台机器只有一个 AutoJS 端点**：`runClient` 里的 AutoJS 默认绑 `127.0.0.1:25585`，进程级固定端口，先启动的那个占用；后启动的客户端只在日志里留一条 `Could not bind the MCP endpoint … Address already in use`，界面照常、脚本全无。此时任何 `eval_js` / `command` 都打到**占用端口的那个客户端**，可能是另一个工作树的会话，也可能是用户正在玩的主树存档——多工作树并跑时必须给每个 run 单独指定端口：

  ```powershell
  $env:AUTOJS_PORT = '25586'; .\gradlew --offline runClient   # 也可 -Dautojs.port=25586；0 让系统分配，实际端口由 status 报出
  ```

  发脚本前先确认端口属于自己这一棵：`Get-NetTCPConnection -LocalPort 25586 -State Listen | Select-Object OwningProcess` 取 PID，再 `Get-CimInstance Win32_Process -Filter "ProcessId=<pid>"` 看命令行里的工作树路径。客户端进程的命令行里**看不到** `net.minecraft.client.main.Main`（主类写在 `build/moddev/clientRunProgramArgs.txt`），按主类名筛进程会漏掉正在跑的客户端。

### 开发期 mod 目录（两个）

开发期用的第三方 jar 放在仓库根，按「哪些 run 需要它」分两个目录，各自是一个私有配置（`canBeConsumed = false`，不属于任何 variant）：

| 目录 | 内容 | 落点 | 哪些 run 加载 |
|------|------|------|---------------|
| `mods/` | 双端都要：Curios、SuperbWarfare | 私有配置 `devServerMods` → main 的 `runtimeClasspath` | `runClient`、`runServer`、`runGameTestServer`、`runData` |
| `mods-client/` | runClient 专用：DistantHorizons、Iris、Sodium、AutoJS（MCP 客户端验收） | 私有配置 `devClientMods` → `runClient` 任务的 `classpathProvider` | 只有 `runClient` |

- **AutoJS 由 Gradle 提供**：`autojs_version` 锁定版本，通过 `devClientMods` 从 Sighs Maven 解析；不需要手动下载或提交 jar，也只进入 `runClient`。它的随包文档随 jar 发布，已原样收进 [`skills/autojs/`](skills/autojs/SKILL.md)，动手之前先读，见「技能包」。
- **jar 不入库**：三份目录都只提交各自的 `README.md`，`.gitignore` 忽略其中的 `*.jar`；clone 之后按 README 里的清单自行下载放置（版本以 README 为准）。目录为空或整个不存在时，对应的 run 只是少加载几个 mod。ARMS-Core 用的是同一套目录布局与同两条挂载规则。
- **判据是 jar 在不在该 run 的 JVM 类路径上**。run 的类路径就是 main 的 `runtimeClasspath`：moddev 的 `RunGameTask.exec()` 执行 `classpath(getClasspathProvider())`，`classpathProvider` 由 `ModDevRunWorkflow#setupRunInGradle` 用 `sourceSet.runtimeClasspath` 填充。FML 的开发期 mod 发现读的也是这条类路径——`UserdevLocator` 用 `DevEnvUtils` 在系统类加载器上枚举 `META-INF/neoforge.mods.toml`，即 `java.class.path`。
- **不能挂 `<run>AdditionalRuntimeClasspath`**：那条配置（`RunModel` 为每个 run 建的同名配置）只被 `WriteLegacyClasspath` 写进 `build/moddev/<run>LegacyClasspath.txt`，由 `BootstrapLauncher` 读取后建 MC-BOOTSTRAP 模块层，并用它取代 `java.class.path`。写在那里的 jar 不属于任何 run 的类路径，因此不会被当作 mod 扫描；同一个 jar 若同时出现在模块层与 mod 列表里，还会让同一个包被两层导出。
- **两个目录都不能写进 `runtimeOnly`**：文件依赖没有坐标，声明在 `runtimeOnly` 上会作为 root component 进入 `runtimeElements`，随复合构建原样传给下游项目（如 ARMS-Core）的每一个 run。DistantHorizons 会在 `ServerAboutToStart` 里把服务器强转 `DedicatedServer`，让下游的 `GameTestServer` 在启动阶段以 `ClassCastException` 退出。`runtimeClasspath` 只用于解析、不属于任何 variant，挂它不受此影响。
- **仅客户端模组只能挂 run 任务**：`runServer`、`runData`、`runGameTestServer` 与 `runClient` 共用 main 的 `runtimeClasspath`，所以 `mods-client/` 加在 `runClient` 的 `classpathProvider` 上。这条挂法只覆盖 Gradle 发起的 run：从 IDE 发起时类路径由 IDE 模块给出（四个 run 共用一份），`gradlew createClientLaunchScript` 生成的启动脚本也取 source set 的 `runtimeClasspath`，两者都只带 `mods/`。
- **GeckoLib 与 Spark 不放 `mods/`**：两者的 jar 与其它来源的同名模块同时在类路径上时，ModLauncher 在模块解析阶段中止，服务端起不来——
  `java.lang.module.ResolutionException: Modules geckolib and geckolib.neoforge export package … to module mixinextras.neoforge`。
  GeckoLib 在源码模式下由 Spark-Core 的 Maven 依赖提供，默认二进制模式下由 MM 的 `repositories.gradle` 提供。Spark 性能分析器是可选模组：源码模式会传递 Spark-Core `mods/` 里的 profiler JAR（如果有）；默认二进制模式不会传递这个本地文件。需要 profiler 时先看 Mod List，避免重复加载；`mods-disabled/` 不参与任何 run。
- 顺序要求：两个私有配置必须在 `build.gradle` 里先声明（`repositories.gradle` 由 `apply from` 在本文件之后执行，那里只填内容）。
- 核对办法：`run/logs/latest.log` 里 `ModDiscoverer` 打出的 Mod List 是最终生效的 mod 集合；`build/moddev/{client,server,data,gameTestServer}LegacyClasspath.txt` 只是 MC-BOOTSTRAP 模块层的清单（由 `gradlew write<Run>LegacyClasspath` 刷新），其中出现某个 jar 不代表它会被当成 mod 载入。

## 内容包分层

`src/main/resources/spark_modules/` 下是十三个第一方内容包（外加 `Machine-Max_Pack_Template` 空骨架）。目录名统一 `Machine-Max_` 前缀；包 id 统一 `machine_max:<小写名>`，只用于标识包自身。包内第一层子目录是内容命名空间，一个包可以有多个——内容 id 由 `<命名空间>/<文件名>` 决定，与包 id 无关：

| 层 | 目录 | id | 承担 |
| --- | --- | --- | --- |
| L0 | `Machine-Max_Builtin` | `machine_max:builtin` | 引擎基元、子系统 / 连接器 / 材质 / 音效 / 粒子 / HUD、新人货架，以及货箱、黄金马桶等题材无关的独立成品件 |
| L1 | `Machine-Max_Soviet_Basic_Kit` | `machine_max:soviet_basic_kit` | 苏系共用型谱：2A42 / 2A90 机关炮、2A46M 125mm 坦克炮、9M133 反坦克导弹、PKTM / NSVT 机枪、Kontakt-5 反应装甲瓦（材质 `kontakt5` 与型号 `kontakt5_tile`）与配套弹种 |
| L1 | `Machine-Max_German_Basic_Kit` | `machine_max:german_basic_kit` | 德系共用型谱：KwK39 50mm 火炮、MG34 机枪与配套弹种 |
| L1 | `Machine-Max_US_Basic_Kit` | `machine_max:us_basic_kit` | 美系共用型谱：M256 120mm 坦克炮、M2HB 12.7mm 重机枪、M240 7.62mm 通用机枪、ARAT II 反应装甲瓦（材质 `arat_ii` 与型号 `arat_ii_tile`）、`abrams` FMOD bank 与配套弹种 |
| L1 | `Machine-Max_China_Basic_Kit` | `machine_max:china_basic_kit` | 中系共用型谱：59 式 100mm 线膛炮、54 式 12.7mm 高射机枪、59 式 7.62mm 并列机枪与配套弹种；硬依赖苏系 kit，复用 12.7×108 / 7.62×54R 弹种 |
| L1 | `Machine-Max_Civilian` | `machine_max:civilian` | 13 款民用载具（集合包，不单独建 kit） |
| L2 | `Machine-Max_2S38`、`_K17`、`_MTLB`、`_Sdkfz234` | `machine_max:2s38` 等 | 单车 / 车族：几何、挂点、接线、装配体、蓝图、模板、配方、HUD |
| L2 | `Machine-Max_M1A2_SEP`、`_T90A`、`_Type59` | `machine_max:m1a2_sep` 等 | 单车：几何、挂点、接线、装配体、蓝图、模板、配方、HUD；武器与弹种取自对应 kit |
| — | `Machine-Max_Pack_Template` | `machine_max:template` | 空骨架，供作者复制 |

依赖链是 `车包 → kit → builtin`：载具包只声明最具体的那一册，链上的定义自动带入。跨包引用（车包直接用 builtin 的座椅、某个车包用兄弟车包的加装件）靠「所有包先读完再统一注册」成立，`dependencies` 只决定加载顺序与同 id 覆盖。

内容 id 由 `<namespace>/<文件名>` 决定，与所在包无关，所以搬动文件不改 id，存档、蓝图、研发进度都不受影响。

目录名不带版本号：`SparkPackResourceLoader` 用目录名生成 `spark_modules/<目录名>.zip`，一旦改名，旧 zip 会留下并与新 zip 指向同一个 id，实际生效的那份取决于目录遍历顺序。退役名的副本由 `MMRetiredPackCleanup` 在启动时删除。

## 内容包 schema 同步

内容包的 `docs/<lang>/schemas/` 带部件、子系统、配方的 JSON Schema，供作者在编辑器里补全与校验。**手写的只有 `Machine-Max_Builtin` 那一份**，其余由 `./gradlew syncSchemas` 生成：

| 角色 | 路径 | 入库 | 内容 |
|------|------|------|------|
| 源 | `src/main/resources/spark_modules/Machine-Max_Builtin/machine_max/docs/{en_us,zh_cn}/schemas/` | 是 | 手写 |
| 副本 | 其余每个包的同名路径（`Machine-Max_Pack_Template` 的 namespace 是 `namespace`） | 只有模板包 | 逐语言字节复制 |
| 技能快照 | `skills/blockbench-content-pack/references/schemas/` | 是 | 取 builtin 的 `zh_cn`，只含 `.json` |
| 清单 | `skills/blockbench-content-pack/bundle-manifest.json` 的 `schemas` 块 | 是 | 文件清单、字节数、`sha256` |

```bash
./gradlew syncSchemas            # 写盘：副本 + 技能快照 + 清单
./gradlew syncSchemas -PdryRun   # 只列出将变更的文件
./gradlew checkSchemas           # 只读校验；check 依赖它，CI 的 build 因此也会跑
```

- **副本必须留在源码树里，但不是入库文件**。包内 JSON 的 `$schema` 是指向本包 `docs/` 的相对路径（`parts/x.json` 用 `../docs/…`，`subsystems/<组>/x.json` 用 `../../docs/…`），作者打开包里的文件就该有补全；第一方包同时是新作者的样例，从 jar 解出来的 pack zip 也带着副本。所以副本由 `syncSchemas` 写进 `src/`，`.gitignore` 只让 builtin 与模板包两份进版本库——其余包的副本是纯生成物，入库只会带来上千文件的 diff 与生成物冲突。
- **构建自动补齐**：`processResources` 依赖 `syncSchemas`，干净 clone 直接 `build` / `runClient` / `runGameTestServer` 都能打出带副本的包，不会静默少文件。
- **改 schema 只改 builtin**，然后跑 `./gradlew syncSchemas`。模板包那份副本会随 builtin 变化被重写，提交前看一眼 `git status` 有没有它。
- **不需要登记清单**：目标由 `schema-sync.gradle` 的 `discoverTargets` 按目录发现——除 builtin 外，`spark_modules/<包>/<命名空间>/` 各一个目标。新增内容包或命名空间不用改脚本。
- **写盘统一 LF**：`.gitattributes` 对 `src/main/resources/spark_modules/**/docs/**/schemas/**` 与技能快照声明 `text eol=lf`；比较前把 CRLF 归一化，所以判定结果与 `core.autocrlf` 无关。技能快照的 `sha256` 按 LF 字节计算。
- **只同步 `*.json`**。`schemas/` 下的 `.md`（`How_to_Use_JSON_Schema.md`、`如何使用JSON模板.md`）是各内容包自己的示例文档，按包保留。
- **清单的 `revision` / `bundled_on` 记的是快照最后一次变化**，不是本次构建时间：副本没变就不重写，避免每次构建把入库文件弄脏。

### 随包 Blockbench 插件

`skills/blockbench-content-pack/assets/plugins/machine_max_bb_plugin.js` 是插件仓库
`dist/machine_max_bb_plugin.js` 的随包副本。`bundle-manifest.json` 的 `plugin` 块记录来源
revision / version / bytes / sha256，`SKILL.md` 的“版本”与“全部 N 个 JSON”文案需与清单一致。

- **该资产不由 `syncSchemas` 生成**。插件发布后，在插件仓库运行
  `node scripts/sync-skill-bundle.js --apply`（默认写本仓库的
  `skills/blockbench-content-pack`），或对照插件 `dist` 更新同样字段。
- **提交固定只含三个文件**：`assets/plugins/machine_max_bb_plugin.js`、
  `bundle-manifest.json`、`SKILL.md`；提交信息沿用
  `chore(skill): 随包 Blockbench 插件更新至 <version>`。
- **与 schema 快照是两条独立链路**：插件资产跟随插件发布，`references/schemas/` 跟随
  `./gradlew syncSchemas`；不要用一次提交顺手覆盖另一边来掩盖漏跑。
- 上游存在他人未提交改动时先与插件维护者确认，不要把无关改动卷进该提交。

## 内容包共享文档同步

`docs/<lang>/molang/**/*.md` 与 `docs/<lang>/hud.md` 手写的只有 `Machine-Max_Builtin` 那一份，其他内容包里的同名副本由 `./gradlew syncDocs` 生成：

```bash
./gradlew syncDocs            # 写盘：覆盖已存在的副本
./gradlew syncDocs -PdryRun   # 只列出将变更的文件
./gradlew checkDocs           # 只读校验；check 依赖它，CI 的 build 因此也会跑
```

- **只同步这两类**：`molang/` 是 MoLang 查询词表，`hud.md` 是 HUD 查询与布局说明，两者都只描述模组能力、与具体包无关。各包自己的教程页（`第一个最简零部件.md` 等）、`Blockbench-MCP.md`、`fmod.md` 按包维护，不参与同步。
- **目标按目录发现，不用登记**：目标里已经有 `docs/<lang>/molang/` 就整体镜像（新增、覆盖、删除都跟随源），已经有 `docs/<lang>/hud.md` 就覆盖该文件；两者都没有的包不会凭空多出一套文档。
- **副本入库**，所以 `checkDocs` 在版本库里就能发现漂移；`processResources` 依赖 `syncDocs`，干净 clone 直接 `build` / `runClient` / `runGameTestServer` 都会先补齐。
- **改共享文档只改 builtin**，然后跑 `./gradlew syncDocs`，把生成的副本一起提交。手改副本会在下一次 `checkDocs`（或 CI 的 `build`）上失败。
- 为什么要有这一步：查询词表写进文档就等同于契约，副本漂移等于对一部分作者教错写法——`local.has_subsystem('engine')` 这类只写类型名的示例静默返回 0，既不报错也不刷日志。

## 内容包引用检查

```bash
./gradlew checkContent     # 只读校验；check 依赖它，CI 的 build 因此也会跑
```

读各包的 JSON 与 `data/machine_max/recipe/fittings/` 下的原版合成配方，查编译期发现不了、进游戏才表现为「物品在但放不出车」「紫黑格子 / 空模型」「打中装甲不出火花、不出烟尘」「坐进去以后按什么键都没反应」或「合出来的履带铺不上车」的问题：

| 检查 | 判据 |
|------|------|
| 模板 ↔ 装配体 ↔ 载具蓝图 | 每份装配体 / 蓝图的 `template` 指向存在的模板，且与自身文件名同名。**反方向不要求**：没有装配体与蓝图的模板不进创造栏，只供结构车位与 `/mm vehicle summon` |
| JSON 里的资源引用 | 按运行期资源 id 核对：`<命名空间>:…png` 必须落在该命名空间内容目录的同名相对路径上，`<命名空间>:…geo` 必须在该命名空间的 `models/` 下递归找到同名文件。命名空间取所有内容包的命名空间（`machine_max`、`mute_steel`、`2s38` 等），外部 mod 的命名空间跳过。文件存在但挂在别的命名空间上同样判失败 |
| 碰撞箱的命中火花引用 | 材质的 `particles` 段按键声明表现粒子（`hit_pen` / `hit_un_pen` …），每个值按 `<namespace>:<文件名>` 在 `particles/**/*.particle.json` 里找；客户端解析不到定义时静默跳过，因此只能在这里拦 |
| 粒子定义之间的事件引用 | 粒子 JSON 的 `events` 里用 `particle_effect` 生成另一个效果时，`effect` 同样按 `<namespace>:<文件名>` 在 `particles/**/*.particle.json` 里找；拼错只会让子效果不出现，日志里没有痕迹 |
| 粒子颜色字面量的位数 | `.particle.json` 里以 `#` 开头的字符串必须是 `#RGB`、`#RRGGBB` 或 `#AARRGGBB`（Alpha 在前）。位数不对时引擎不报错，只取前 6 位当 RGB、把 alpha 留在 1，粒子于是既不淡出、颜色还落进另一个色域（`#0046424050` 表现为不透明的深青绿烟） |
| 音效事件引用 | 所有 `sound_id` 按 `<命名空间>:<事件名>` 在内容包的 `sounds/sounds.json` 与 `assets/<命名空间>/sounds.json` 的键里找；引用到没注册的事件时客户端解析不到音频缓冲，那一处静默无声、不报错也不刷日志。只核对内容命名空间里的事件（`minecraft:` 与外部 mod 的事件离线无法核对，跳过）；基础名没注册、只有 `<事件名>_interior` 有录音是合法配置——车内换成该变体、车外静音，弹壳音就是这么配的 |
| 座位控制组预设 | 任何 JSON 里出现的 `control_group_preset`（只由座位安装块的 `SeatSubsystemAttr` 读取）按 `<namespace>:<control_groups/ 下的文件名>` 在全部包合并后的索引里找；拼错时 `SeatSubsystem` 构造器打一条 WARN 就按空控制组继续，乘员按什么键都没反应，控制面板里也列不出组 |
| 连接点信号表 | `signal_targets` 的目标若是本变体内的子系统，按该类型的接受频道字段（座位的 `interact_inputs`、引擎与变速箱的 `control_inputs`、武器控制器的 `control_inputs` 等）核对到达频道，不在列表里时 `SignalPort` 转发会静默丢弃；`signal_translations` 的每个目标频道必须在同一张 `signal_targets` 里；内部连接点（`"internal": true`）两端同属一个 Part，不得配置这两张表——同件直连写子系统名即可 |
| 交互区目标 | 交互区的 `signal_targets` 必须落在本变体内的子系统或连接点上（跨零件写连接点名），或写动画事件保留地址 `local` / `global`。交互区只发不收：解析结果里出现总线实例的频道是事件线，点击时经事件车道沿实际接线投递（`local` 到所属部件、`global` 交给装配体广播全载具部件、连接点名到对侧），不写槽、重复点击每次都到达；终端子系统再按声明序直接调 `onInteract`（`CONSUME` 结束，`FAIL`/`PASS` 继续）。目标写成另一个交互区或不存在的名字时解析不出终端；同一条频道不得同时写 `local` 与 `global`（一次点击会把同一个事件投两遍）；既没有事件线也没有可交互子系统时，交互区会静默地完全不激活——提示不亮、射线也选不中 |
| 交互区跨零件事件线 | 目标写连接点名的交互区频道要跨零件，去哪个零件、到达频道叫什么由对侧连接点的 `signal_translations` / `signal_targets` 决定。两种形状按拓扑选：**直连**——交互区有自己的连接点对（门/盖各自的轴与锁扣），发送侧统一发 `interact`，车体门轴把它转译成控制器事件名（`event.<名>`）并以 `local` 交给本件状态机（状态机在别的零件时落 `global`），车体锁扣直接以 `interact` 指向锁扣子系统；**透传**——多个交互区共用一对连接点、对侧要按名分发（AE86 车壳→车架→座位），发送侧必须保留各自的具名频道，否则四条线在那一颗连接点上合流、分不出是谁点的。按模板的 `connections` 配对逐个核对：对侧没有把到达频道写进 `signal_targets` 时端口静默丢弃，点击表现为"动画有、锁扣不解"或"提示亮、按下没反应"；落总线的到达频道还要能对上某份控制器的 `event.<名>`；同一变体内多个交互区送往同一连接点的频道不得重名；反方向也查——零件进了模板、它的事件线连接点却没有被任何模板配对时同样判失败 |
| 履带临时配方 | `recipe/fittings/*.json` 的 `result.components["machine_max:fitting_type"]` 必须指向 `type` 为 `track` 的 `fittings/<名>.json`，且每个第一方履带型号恰好有一条配方；型号写错时配方照常加载，游戏里只表现为物品铺不上、模型回落默认型号 |
| 名字键的构形与译文 | 子零件 / 子系统 / 连接点 / 交互区 / 控制组五类名字必须是 `<类别>.<命名空间>.<名字>` 三段（名字段不含点），且在该命名空间的合并语言表里有 `zh_cn` 与 `en_us` 条目。名字直接交给 `Component.translatable`，缺一条就原样显示 `connector.machine_max.axis`（装配 HUD 的连接点提示、载具信息面板、交互提示都吃这些键）。语言表按命名空间合并，所以 `machine_max` 命名空间的名字写在 builtin 那一份才保证别的包也查得到 |
| 名字引用的可达性 | 名字除了是键位，还会被当字符串引用：变体里的 `condition` MoLang 与 `subsystem` / `connector` / `signal_targets` / `control_outputs`，动画的 `local.has_connector` / `connector_offset` / `subsystem_destroyed` 等查询，模板的 `advConnectorName` / `simplePointConnectorName`。解析不到时条件恒假、动画查询恒为 0、装配体少一组约束，全都没有日志。作用域：变体内按本变体，动画按引用它的变体并集，模板按全部包并集；音效 id（`sounds/*.json` 的键也形如 `subsystem.gearbox.up.light`）不算名字 |
| 转向轮布局 | 装了 `car_controller` 的变体里，转向轮（连接点 `yr` 有行程）不能全挤在同一根轴上。`CarControllerSubsystem` 拿非转向轮的平均位置当转向中心（全是转向轮时用全部轮的平均位置），纵向距离为 0 时阿克曼转角也恒为 0——车能开能刹，打方向没有反应。全是转向轮但分布在不同轴上（八轮全转的装甲车）是允许的，用模型定位器量纵向跨度区分。运行时这一档还有一层兜底：全是转向轮、且每根轴到它们均值的纵向偏移都不足 0.5 格时改用宿主子零件的质心当转向中心（刚体局部原点，也就是这个零件在模型里的几何中心）并打一条 WARN，代价是转弯半径翻倍，质心恰好也在这根轴上时照样打不动；第一方内容仍按错误拦，第三方包不跑 `checkContent`，只能靠这条日志发现漏装后轮驱动 |
| 视点发现表 | 座位与武器控制器的 `camera_discovery_targets` 按两个方向都查。**写出去的**：`subsystem.` 必须在本变体内解析到一台 camera / sight（解到别的类型时发现结果为空、名字写错只记一条建表期错误日志），`connector.` 必须存在于本变体，`local` / `global` 与连接点名的频道必须在某台视点的 `discovery_inputs` 里（接收侧按接受频道筛选，写错永远命中不了），`camera_sight` 是默认接受频道、写它等于「全车所有视点」因此判失败。**收到没收到**：每台视点都要在模板拼出的装配体里有一个声明者——本零件内的具名目标，或它 `discovery_inputs` 里某条频道在装配体某处被广播；两条都落空时这面镜子永远不进候选，切换键跳过它、镜内 HUD 不出现、没有日志。反查按装配体而不是按零件（座位在车体、镜在炮塔是常见形态），所以只在模板外的加装件里声明同样判失败 |

- **为什么要求同名**：创造栏两个页签按 `assemblies/`、`blueprints/` 的条目生成物品，物品里存的是**该条目 id**，`AssemblyItem` / `VehicleBlueprintItem` 放置时再拿这个 id 去查同名条目取 `template`。`template` 多带了 `.json` 后缀、指向不存在的模板、或与条目 id 不同名，物品都在但取不到 `template`，放置失败。**模板不需要有装配体**：两份清单里没有它的模板照常加载，结构车位与 `/mm vehicle summon` 按模板 id 直接放车，只是不出现在创造栏——野生载具与敌对变体就用这条，它们只需要模型与初始状态，不需要物品、名字键与说明页。
- **索引按所有包合并**：内容 id 是 `<namespace>/<路径>`，与所在包无关，车包引用 kit 或 builtin 的贴图、模型是正常用法。按包隔离会把这些引用判成缺失。
- **描述页面缺失不判失败**：蓝图 / 装配体的 `tooltip` 指向 `documents/tooltips/` 下的 AUI 页面，文件缺失只影响悬浮说明（回退为原版 tooltip），不影响放置；缺失会在客户端日志留下 `[AUI Tooltip]` 警告。
- **控制组预设的 id 取文件名**：`ControlGroupModule.read` 只用文件名拼 `<namespace>:<名>`，子目录不参与；索引按同一条规则建。**不挂预设**是保留值 `machine_max:empty`（`AbstractSubsystemAttr.NO_CONTROL_GROUP_PRESET`），它从不落地成文件，引用它不算缺失。
- **跳过 `docs/`**：schema 副本由 `syncSchemas` 生成，见「内容包 schema 同步」。

## 技能包（`skills/`）

`skills/` 下的五个技能同时服务两类使用者——内容包作者与项目开发本身：`blockbench-content-pack`（模型适配与导出校验）、`machine-max-aui-hud`（AUI HUD 与 MoLang）、`machine-max-powertrain-calibration`（动力链标定与性能回归）、`spark-profiler`（sparkprofile 解析与热点定位）、`autojs`（在运行中的游戏里跑脚本做客户端验收）。每个技能一个目录，入口是该目录的 `SKILL.md`，frontmatter 的 `name` 必须与目录名一致；脚本、引用文档都放在同一目录下。

- **唯一来源是 `skills/<name>/`**，随仓库入库。仓库内外都不放第二份副本——副本必然在下一次改进后漂移。本项目撰写的四个技能按这条维护；`autojs` 是唯一例外，见下一条。
- **`autojs` 的内容是上游原文**：`skills/autojs/SKILL.md` 逐字节取自 AutoJS 发布 jar 的根目录（作者 MerrySnow，GPL-3.0），来源坐标、版本、字节数与 `sha256` 记在同目录的 [`SOURCE.md`](skills/autojs/SOURCE.md)。它跟着 jar 走，`gradle.properties` 的 `autojs_version` 一变就按 `SOURCE.md` 里的脚本重新导出并同步哈希；不要手工编辑它，否则下一轮核对分不清是上游改动还是本地补充。项目侧踩过的坑写在 `SOURCE.md` 末尾，不写进 `SKILL.md`。
- **用 AutoJS 之前先读它**：第 3 节是 `AutoJS.*` 现成封装（`command` / `summon` / `move` / `background` / `state` / `ui` / `read`），第 5 节是引擎限制（KubeJS 的 Rhino 不暴露 `getClass()` 与部分方法、没有 `globalThis`、没有 `async`/`await`）。不读这两节就动手，等于把已经写好的东西重做一遍再撞同一批坑：本仓库踩过的具体有——`/mm` 才是命令根、玩家输入只能在客户端侧驱动（`AutoJS.move`，服务端推 `ServerPlayer` 位置基本不动）、`KeyMapping.set` 会被客户端物理覆盖而 `AutoJS.move` 会接管键盘。
- **注册是本地目录联接，不入库**。DSH 扫描的项目技能根是 `<项目根>/.dsh/skills` 与 `<项目根>/.agents/skills`，本仓库用后者，一条联接把整个 `skills/` 挂上去：

  ```powershell
  New-Item -ItemType Directory .agents -Force
  New-Item -ItemType Junction -Path .agents\skills -Target .\skills
  ```

  ```bash
  # 等效的 cmd 写法（Git Bash 里用双斜杠转义）
  cmd //c "mkdir .agents 2>nul & mklink /J .agents\skills .\skills"
  ```

  目录联接不需要管理员权限或开发者模式，`.gitignore` 忽略 `/.agents/`。克隆之后重建这一条即可；`git clean -xdf` 会把它一并删掉，删掉后技能只是暂时不可见，内容不受影响。
- **不提交链接**：目录联接是机器本地的重解析点，git 存不成链接，提交 `.agents/skills` 只会把 `skills/` 的每个文件再复制进索引。改用文件符号链接能入库，但要求 `core.symlinks=true` 与符号链接权限，未开开发者模式的 Windows 会把它检出成普通文本文件，整棵树静默失效。内容已经全部在 `skills/` 里，需要借仓库传递的只有这一步注册动作，因此写在这里。
- **新增技能**：建 `skills/<name>/SKILL.md` 并写好 frontmatter，联接会自动列出它，不需要改其它配置。
- **别的 agent 目录不是来源**：`~/.codex/skills`、`~/.workbuddy/skills` 之类的个人链接只服务那些 agent。DSH 侧能否看到它们取决于本机 `@michengai/dsh-skills-manager` 的来源开关，不是本仓库的注册方式。
- 核对：`ls .agents/skills` 列出的目录应与 `skills/` 一致，且 `git check-ignore -v .agents/skills` 有命中。

## 约定

- **Kotlin 声明，Java 逻辑**：注册表文件（MM\*.kt）、数据生成器、资源模块用 Kotlin；载具核心、物理、网络、渲染用 Java。
- **ObjectRegister 模式**：单一 `MachineMax.REGISTER` 字段通过 Spark-Core 处理所有 NeoForge 注册。
- **线程标注**：方法 Javadoc 标注调用线程 — `主线程`（20tps）vs `物理线程`（Bullet 物理步进）。
- **中文代码注释**：新增或修改的方法使用中文 Javadoc 和行内注释。Javadoc 以完整的多行说明描述职责、必要的约束及副作用；每个参数用 `@param` 说明含义、单位及有效范围（适用时），非 void 方法用 `@return` 说明返回值、边界及失败语义。
- **内容包一切**：部件、子系统、连接器、配方、蓝图全在 JSON 中定义，位于 `spark_modules/` 下。
- **双数学库**：物理使用 JME（`com.jme3.math.*`），渲染使用 JOML（`org.joml.*`）。通过 `SparkMathKt.*` 转换。
- **呈现位姿的两条取法**：客户端可毁对象的位姿由 `common/mech/PoseDelayBuffer.java` 按客户端 tick 播放（见 `common/mech/DestroyableObject.java#presentationPose`）。`#getPresentationPosition()` / `#getPresentationRotation()` 交出 Minecraft 侧原生类型（`net.minecraft.world.phys.Vec3` / `org.joml.Quaternionf`）的副本，供实体摆放、载具形心与相机使用，可跨 tick 持有；需要喂 jme 物理接口的写点（`setPhysicsLocation` / `setPhysicsRotation` / `lerp(lastTransform, transform, partial)`）读 `transform` 字段本身，那一路零拷贝零转换。服务端没有缓冲，两个 getter 退化为同步数据里的真值。
- **控制绑定管线**：RawInputHandler → KeyBinding → 网络载荷 → 服务端信号系统。
- **动画体在公共部件**：`AbstractPart<T> implements IAnimatable<AbstractPart<?>>`（共享 `ModelPose`、`local.*` Molang、涂装）；`SubPart` 负责刚体与骨骼子树，唯一 `MMVehicleEntity` 遍历渲染 SubPart 并承接原版实体交互，精确命中仍由物理射线解析。
- **读 Bedrock 动画先还原 Blockbench 编辑器值**。从 `.animation.json` 推断作者意图时，旋转按 `(-x, -y, z)` 还原，位移按 `(-x, y, z)` 还原。Van 左前门文件中的 `[0, 80, 0]` 对应编辑器局部 Y **−80°**。Blockbench 的 `compileBedrockKeyframe` 在导出时转换符号，Spark 的 `OBoneAnimation` 已还原，读取编辑器或 Spark 姿态时勿重复取反。判断实际开向还要看父骨骼、绑定姿态和铰链轴，勿凭 JSON 或 Bullet 伺服读数的正负翻转动画。详见[模型与动画教程](docs/wiki/6-内容包制作教程/6.2-模型与动画.md)。
- **Blockbench 与 Bullet 的等价旋转顺序写法相反**。BB 的局部轴（内禀）`ZYX` 与 Bullet `New6Dof` 的固定轴（外禀）`XYZ` 都对应 `Rz · Ry · Rx`。`JointTargetSampler` 按 BB 顺序合成姿态，换入关节帧后按 Bullet 顺序分解。`joint_driver.rotation_order` 默认 `XYZ`，纯平动驱动保留关节已有顺序。车轮和履带驱动用 `XZY`。校验顺序要用多轴复合姿态，单轴屈膝无法区分两种顺序。
- **信号寻址**：路由用 `ISignalReceiver.getSignalAddress()`，保留地址 `"local"` = Part、`"global"` = 装配体；`getName()` 仅身份/日志。

## 文档编辑规范

### 自包含性检查（编辑任何文档后、报告完成前必做）

**适用范围**：`docs/`、`docs/wiki/`、各 `AGENTS.md`、`src/main/resources/spark_modules/*/docs/`，以及代码注释与 Javadoc。
`docs/plan/已实现/武器系统-爆炸系统详细设计.md` 首部的「**本文自包含**」声明只覆盖了「不要求先读别的文档」；本节补齐另一半——**也不要求读过本文的旧版本**。

**失效模式**：编辑留下的「差分残留」——句子的成立以读者知道修改前的内容为前提。
典型：`文件名不再使用 X`、`掩体仍然生效`、`A 取消，改为 B`、`（原 foo()）`、`比之前更简单`。

**唯一判据**：假设读者只拿到当前文件的最终版本，从未看过历史版本、git diff、PR 描述或本次对话，该句是否仍能被无歧义地理解与验证？不能 → 违规，必须修复。

**第一步：机械扫描（不要凭记忆）** 对本次编辑的文件检索触发词，形成候选清单再逐条判断：

```bash
rg -n '不再|不再需要|不再依赖|仍然|依旧|仍旧|照旧|还是|取消|移除|删除|改成|改为|换成|替换为|新增|补充|之前|原先|原来|本来|以前|原有|旧版|过去|同上|如前所述|见上文|（原|曾用名|变更前|变更后' <文件>
```

结构性触发（无触发词也要查）：

- 无基线的比较级（更快、更简单、更稳）——比什么？
- 悬空代词回指（它／该方案／上述做法）指向已删除内容
- 章节交叉引用（§9.2、见 2.6）指向已删除或已重编号的章节
- 表格中的「变更前/变更后」列、"建议改为…"（隐含最初的做法）
- 代码注释与 Javadoc 中的 `现在不再…`／`改为…`

**第二步：判定分级**

| 级别        | 特征                                             | 处理                                    |
| --------- | ---------------------------------------------- | ------------------------------------- |
| A 必须改     | 以旧状态为基线描述新状态                                   | 改成对当前事实的绝对陈述                          |
| B 需重写或搬家   | 版本对比对「从旧版升级」的读者有价值                             | 移入文末「修订记录 / 迁移说明」小节，正文只留当前事实          |
| C 合法保留    | 基线在同一文档内已给出（同句或前文）；或「之前/之后」指**系统运行时**时序而非文档版本；或该节主题就是版本差异（修订记录、迁移指南、对比章节） | 保留，并在汇报中注明基线在哪                        |

词表命中 ≠ 违规：`在 tick 之前`、`取消订阅`、`命中后不再判定` 都是合法用法；本规范自身反引号内的引例同理不计入命中。
词表未命中 ≠ 安全：先看结构，再看用词。

**第三步：修复写法（按优先级）**

1. **绝对化** —— 删掉对比，只陈述当前事实及其成立理由
   `文件名不再使用 X` → `文件名使用随机 UUID（<uuid>.json，与 VehicleData.uuid 无关）`
2. **就地补基线** —— 把被对比项写进同一句，让对比自足
   `掩体仍然生效` → `管理员关闭地形破坏后，掩体削弱仍按穿透折减生效`
3. **搬家** —— 对比信息只在「版本演进」语境下有意义时，移入文末修订记录

**检查范围**：扫描全文触发词（成本低），不止本次改动的段落——自包含声明、简介、章节编号经常在离改动很远处失效。

**禁止**：

- 只删触发词不管语义（`不再使用 X` → `使用 X`，而现状其实是 Y）
- 把 A 类"保留信息"改写成 B 类（把 diff 抄进正文）
- 顺手扩写无关章节——除修复点外不动内容
- 汇报「已检查无问题」却不给证据

**完成条件（汇报格式）**

1. 命中清单：`文件:行` + 原句
2. 逐条处理：改写后的句子 / 已移入修订记录 / 判 C 类并说明基线出处
3. C 类判定有争议时，一律改写为自足表述

**一句话版**（塞进简短 prompt 时用）：文档不得以自身的旧版本为前提。写完通读一遍：凡出现「不再/仍然/改为/之前/取消/（原…）」等对照词，判断该对照的基线是否在同一份文档里给出；没有就给基线、改成绝对陈述、或移到文末修订记录。

## 反模式（本项目特有）

- **严禁混用 JME 和 JOML 数学**：物理用 `com.jme3.math.*`，渲染用 `org.joml.*`。始终通过 `SparkMathKt.*` 转换。
- **严禁在** **`partNet`** **之外使用** **`synchronized`**。AssemblyTopology 在 `partNet` 上同步结构修改和关节快照构造，保护 Guava `MutableNetwork`。其他所有共享状态使用 `ConcurrentHashMap`、`ConcurrentLinkedQueue`、`volatile` 或 `CopyOnWriteArraySet`。
- **严禁在主线程直接操作物理体**：使用 `getPhysicsLevel().submitImmediateTask(PPhase.ALL/PRE, ...)`。
- **严禁忽略** **`DestroyableRigidObject.updateLock`**：服务端→同步数据期间置为 `true`，防止反馈循环。
- **严禁绕过 AbstractSubsystem 生命周期**：始终在 tick/prePhysicsTick/postPhysicsTick 中调用 super。
- **子系统必须配套 static\_attr**：每种子系统类型都需要对应的 JSON 加载用静态属性类。
- **严禁共通代码引用客户端类**：`net.minecraft.client.*`、`com.mojang.blaze3d.*` 以及本项目 `client/` 包下的类，都不得出现在共通类（`common/`、`network/`、`external/`、`util/` 等）的方法描述符、字段描述符、`new`/`checkcast` 目标里。专用服务器加载共通类时，类校验会解析描述符里的类型；一旦命中就抛 `Attempted to load class ... for invalid dist DEDICATED_SERVER` 并中止启动，与那段代码是否真的执行过无关——形如 `Minecraft.setScreen(Screen)` 的形参类型、或 `AttachmentType.factory` 里把 `LocalPlayer` 传给 `LivingEntity` 形参，都会命中。客户端行为要么放在 `client/` 包的处理器里由共通类转发（`ClientResearchHandler`），要么由客户端入口注入钩子（`PdaItem.setScreenOpener`）。
- **没有消费方的抽象不进入代码**：接口、record/状态类与回退分支的准入见「设计节制（反过度包装）」。

## 设计节制（反过度包装）

代码生成模型倾向于预建抽象、包装中间对象、为内部不变量加防御分支。本项目对这类负债的准入如下，代码与 `docs/plan/` 设计稿同样适用。

### 准入规则

1. **一个实现不配接口。** 接口或抽象类至少要有两个真实实现，或两个调用方对同一操作有不同实现需求。只有一个实现时直接用类；"以后可能替换"不构成理由。
2. **重复两次可以忍，第三次再抽。** 两处相似先保留；第三处出现再提取共享类型或方法。单次调用不包装成"共享核心"。
3. **中间对象只在跨边界冻结数据时出现。** 记录/状态类的字段若只是从已有对象搬一遍，删掉该类型，把方法放回数据所有者。例如可拾取判定属于 `SubPart.findPickableHitBox`，不另建 `(hitBox, active, auxiliary)` 三字段状态。
4. **静态工具类只放无领域所有者的纯函数。** 子形状索引→HitBox、交互区映射属于 `SubPart` / `InteractBoxes`；数学、编码、字符串处理才进 `util`。只有 static 方法、参数全是领域对象的类，拆回领域对象。
5. **事件本身就是投递单元。** 跨线程队列直接放事件（如 `SubPartDamageEvent.Pre`），需要的新标记加在事件上；不套命中 record。确实需要冻结跨 tick 数据时才复制，并在复制处注释冻结理由。
6. **防御检查留给信任边界。** 构造器与框架已保证的非空、已校验的索引、同线程已同步的数据，不在每层重复 `requireNonNull`、越界回退或空集合兜底。需要防御的是：JSON/Codec、网络包、native 返回值、跨线程发布、外部 mod 输入，以及物理/坐标数值的有限性。
7. **回退只保留一条。** 同一查询不要叠"取不到扩展→用最强碰撞箱""索引不合法→取第一个元素""无选择→用默认对象"多级兜底；每级写清触发条件与日志，否则删掉。
8. **没有消费方的类型与分支不写。** 计划文档已承诺的公共结果层级按契约保留；新类型、新 `else` 分支必须有调用方或验收项对应。本条的判据针对**抽象**；给常见形状起短名字的静态工厂、规范常量与便捷重载不在此列，见下节。
9. **同一份数据在同一调用链上不出现第三个同义对象。** 输入→事件/结果→消费三段足够；出现第三层时停下来确认中间层是否真被读取。

### 「抽象」与「拼写」

上一条判的是抽象。另有一类代码常被误判进来——给最常写的那条路起个短名字。两者的判据不同：

| | 抽象：类型、接口、状态类、可替换实现 | 拼写：静态工厂、规范常量、常见形状的便捷重载 |
| --- | --- | --- |
| 判据 | 有没有第二个实现，或第二个需求不同的调用方 | 这个形状会不会被反复写；它是不是只有一个语义 |
| 例子 | 只有一个实现 → 直接用类 | `BallisticConfig.simple(...)`、`MechPower.EMPTY`、`AuthorityLimits.DEFAULT` |

拼写不引入新状态、不引入行为分支，只是把常见的括号与魔数收进一个名字，所以"现在只有一个调用方"不构成删掉它的理由。反向的误判同样要避免：给一个"以后可能换实现"的接口补个短名字，不会让它变成合规的抽象。

为已发布的 API 保留的废弃重载属于版本策略，按各库自己的版本约定判定，不套用本节。

### 提交前自检

- 我新建的接口有几个实现？只有一个 → 直接用类或方法。
- 新建的 record/状态类，字段是否从已有对象抄来？是 → 删掉，方法放回原对象。
- 这段防御的失败条件，入口或框架是否已排除？是 → 删掉。
- 这个抽象是否有已排期的第二调用方？没有 → 不建。
- 这个短名字服务的是谁？常见形状（`simple` / `EMPTY` / `of`）→ 允许；一个并不存在的第二实现 → 不建。
- 删掉它要改几处？不超过两处且无排期需求 → 删掉比保留便宜。

设计文档提出新类型时同样按本节准入；没有第二实现/消费方的抽象写成"待定"，不列为必然交付。节制不降低信任边界与运行期验收的强度：外部输入、线程安全、物理数值与存档兼容仍须防御，并尽量用测试或 GameTest 固定。

## 测试纪律（测试为契约服务）

测试固定的是**契约**，不是「当前实现恰好能跑」。出现红灯时按顺序判断：规则本身对不对 → 夹具或断言是不是过时 → 最后才考虑移动生产代码里的判定位置，并且必须能说明移动后强度没有降低。

### 禁止

1. **为了测试通过而放宽或删除产品校验**：把解码期拒绝降级为发布期剔除、把错误降级为警告、把必填改可选、把上界删掉、给校验加 `if (isTest)` 之类的旁路。
2. **为了测试通过而改断言或跳过用例**：跟着实现改期望值、删失败断言、把精确断言换成「不崩溃即可」、`@Disabled`、把失败用例挪进别的生命周期或别的任务。
3. **为了测试通过而改生产代码的可见性与形状**：`private` → `public`、加测试专用构造器或静态开关、为可 mock 把领域对象拆成接口。测试需要缝时先确认契约是否本来就该暴露。
4. **保留「只有放宽规则才合法」的夹具**：夹具在收紧后的规则下解不出对象时，按新规则重建它（必要时注入最小依赖，例如测试里放一个 stub 模型）；不得为迁就夹具而放宽规则本身。
5. **在断言里固定实现的偶然值**：内部魔数、缓存结构、事件顺序的细节。校验类测试断言错误类型、翻译键/消息组件与失败项数量，不断言日志文本或堆栈。
6. **在单测里固定内容包的构成、份数与数值**：某个包有哪些零件与子系统、它们叫什么、HUD 页面多少像素、装弹几秒、轮座扛几发，都是内容作者随时会改的东西；改内容不该让单测变红。需要守的内容规则要能从数据自身推出（「每个引用都指向存在的文件」「摩擦向量的第三分量等于第二」「模板里的比例必须是满值」），按 `MaterialFrictionConventionTest` 的形态遍历全部内容；推不出来的规则属于设计标定，不进单测。内容包 JSON 一律经 `src/test/.../testing/ContentFiles` 读，它按加载器与 `checkContent` 同样的 JSONC 口径解析。

### 要求

1. **规则与夹具的关系是单向的**：规则由产品语义决定，夹具跟随规则。
2. **单测表达不了的契约下沉**：依赖真实内容包、模型索引或服务端生命周期的契约用 `runGameTestServer` 固定，不因「单测写不出来」而降低校验强度。
3. **既有失败先做基线对比**：改动后的失败若与本次无关，先 `git stash` 在原始工作树上重跑同一目标确认，再在汇报里列出用例名；不要顺手改绿，也不要当作本次引入的问题上报。
4. **删除生产代码前先查消费者**：某个 API 的唯一消费者是测试时，那是测试在表达契约；先把契约搬到新的落点，再删实现。
5. **收紧规则要成对交付**：规则、夹具与文档写在同一次改动里，夹具漏改等同于测试没跑。

### 提交前自检

- 这个期望值是契约要求的，还是我刚从实现里反推出来的？
- 我改的是夹具还是生产代码？如果动了生产代码的判定，是哪条产品规则本身错了？
- 收紧规则后，夹具还能解出合法对象吗？不能的话，该重建夹具还是规则定错了？
- 这些失败是我引入的吗？做过基线对比吗？

## 独特风格

- **ConcurrentLinkedQueue 累加器模式**：物理线程入队伤害/冲击/完整性变更；主线程在 `settleAccumulatedDamage()`（零件在 `postTick`、投射物在 `preTick`）与连接点的 `handleAccumulated*()` 中清空。
- **Volatile 快照模式**：`CollisionEffectManager.latestWheelSnapshot` — 物理线程写入，主线程读取，仅取最新值。
- **SoA 投射物数组**：`ProjectileManager` 使用原始类型数组（`posX[]`、`velX[]` 等），swap-remove O(1) 删除。
- **双数学转换文件**：9 个文件同时导入 JME 和 JOML（MMMath, PosRot, VehicleAnimatable 等）。
- **信号回调重构**：直送模式代替绕圈回调，支持多跳传播。
- **对象管理器模式**：`ObjectManager` 按维度注册 VehicleCore，支持 `getAllObjects()` / `getVehicleByUUID()`。

## 补充说明

- **复合构建**：默认不 include 上游源码，直接解析 `gradle.properties` 锁定版本的 Maven 制品（优先 Maven Local）；只有显式设置 `-PmmUseUpstreamSources=true` 才 include `../Spark-Core`、`../BallisticsFramework`，且源码目录缺失会报错。CI 显式设置该开关，并将两个仓库检出到 `_deps/`，通过 `ORG_GRADLE_PROJECT_spark_core_dir` / `ORG_GRADLE_PROJECT_ballistics_framework_dir` 指定路径，因此 CI 编的是上游源码；分支名写死在 workflow 里，改分支需同步。AUI 走 `maven.sighs.cc` 的 `com.sighs:ApricityUI-neoforge-1.21.1` 并以 `jarJar` 内嵌进发布 jar，`metadata.json` 声明 `[1.3.0,)`；玩家另装独立 AUI 时 FML 直接采用已装那份（只按 mod id 判断、不比较版本），低于 1.3.0 会让内嵌版失效。
- **自动化测试**：`.\gradlew --offline test` 跑 JUnit；`.\gradlew --offline probeTest` 跑 `src/test/.../probe/` 下的手工探针（引擎行为标定、一次性实验、依赖本机重建 native 的测量，不参与 `test`）；`.\gradlew --offline runGameTestServer` 跑 `common/gametest/` 下的服务端 GameTest（部件构造与恢复、类型边界、信号发现与投递、结构序号、弹药路由、损坏状态、座位顺序），全部为必需用例，失败即非零退出。GameTest 写在 `src/main` 是硬要求：GameTestServer 从 mod 的 classes 扫描 `@GameTestHolder`，`src/test` 不在任何 run 的类路径上；反过来纯逻辑检查留在 `src/test`。客户端画面走 runClient 验收；公共 API 与覆盖边界见 `docs/部件公共基础接入.md`。
- **`runServer` 只加载 `mods/`**：客户端专属 jar 放在 `mods-client/`，只有 `runClient` 加载（分工见「命令」一节）。专用服务器仍会连带载入不分端的 `implementation` 声明依赖（JEI、AUI、加速渲染、KubeJS 等），这些是编译期就需要的东西，不影响启动。
- **CI 使用 JDK 17**，构建目标 Java 21 字节码。
- **21 个 TODO 在 MachineMax.java** — 包含蓝图存储、网络包重构、炮塔控制、机甲外骨骼、通用分层作动器控制等完整路线图。
- **运动学刚体接约束入世后步进 = 物理线程崩溃（已定位）**：已入碰撞世界的刚体被切成运动学模式后若被关节连接，多线程构建的下一次步进即崩在 `btSimulationIslandManagerMt` 的归岛阶段（`EXCEPTION_ACCESS_VIOLATION` in `bulletjme.dll`，线程 `Server PhysicsThread`）。根因是归岛用并查集按定义跳过静态/运动学刚体，其 island tag 为 `-1` 而被无保护地当作下标。**纪律**：不要用运动学模式冻结参与关节的刚体，改用 `VehicleCore.freezePhysicsForTerrainWait()` / `unfreezePhysicsForTerrainWait()` 或平动/转动系数归零；加约束时两端刚体应已在碰撞世界中，移出刚体前先摘掉引用它的约束（Spark-Core 的 `addJoint()` 只打 WARNING、`removePhysicsBody()` 不摘约束）。症状、根因推导、其他触发路径与上游 issue 草稿见 [`docs/plan/已实现/物理-运动学刚体接约束入世后步进崩溃.md`](docs/plan/已实现/物理-运动学刚体接约束入世后步进崩溃.md)。
- **耦合扭矩禁用**：`MotorSubsystem.coupleTorque = 0`，因轮子停止时振荡。
- **CI/CD**：GitHub Actions（`build.yml` — push/PR 自动构建；`pages.yml` — 文档发布到 GitHub Pages）。
- **打包说明**：内容包随 jar 发布——`SparkPackResourceLoader` 启动时把 `src/main/resources/spark_modules/` 下的包目录打包成 `<gamedir>/spark_modules/<目录名>.zip`。十一个第一方包整目录带上即可；目录改名的旧 zip 由 `MMRetiredPackCleanup` 清理。发布产物只带游戏运行期需要的内容：`jar` 与 `sourcesJar` 排除 `common/gametest/` 与 `*.bbmodel`——前者由开发期的 `runGameTestServer` 从 classes 目录加载，后者是 Blockbench 工程源文件，游戏读的是它导出的 `.geo.json`。

## 参考文件

- `docs/plan/README.md` — 计划与设计文档索引，按已实现／进行中／计划中三态划分
- `docs/部件公共基础接入.md` — 公共部件 API、类型注册、恢复与验证方式
- `docs/武器系统-弹药命名规范.md` — 内容包弹种的推荐命名标准
- `docs/内容包命名词表.md` — 内容包名字键（子零件 / 子系统 / 连接点 / 交互区 / 控制组）的构形、方位词、编号与用语，附现存量与整改批次
- `docs/glossary.md` — 自动生成的术语表
- `docs/wiki/` — MkDocs Wiki 站点（快速上手、载具系统指南、子系统详解、物理与战斗机制、内容包制作）
- `docs/AUI性能边界.md` — AUI 能力与性能调研（基于 1.1.6-dev，结论需按当前 1.2.8 复核）
- `src/main/resources/spark_modules/Machine-Max_Builtin/machine_max/docs/zh_cn/Blockbench-MCP.md` — Blockbench MCP 服务器的安装与连接参数（英文版在同级 `en_us/`）


## 公共部件 API

公共机械基础位于 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/AbstractPart.java#AbstractPart`；RegularPart 持有普通部件的材料、制造和载具专属规则。VehicleCore 的拓扑只接受 RegularPart，SubPart 与公共子系统通过公共行为契约访问部件。

类型注册、完整／骨架恢复、暂存校验发布、宿主代理及测试方式见 `docs/部件公共基础接入.md`。该路径以仓库根为基准。动画由装配体安排，每个主线程发布相位和物理混合步各执行一次。
