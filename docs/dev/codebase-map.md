# Machine-Max 代码结构与快速定位地图

> 根目录包前缀：`io.github.sweetzonzi.machine_max`；Java 源码在 `src/main/java/`，Kotlin 源码在 `src/main/kotlin/`。

## 一、依赖项目概览

版本号以 `gradle.properties` 为准：

| 项目 | 用途 |
| --- | --- |
| Spark-Core | Bullet 物理引擎封装、实体注册框架、世界阴影事件 |
| BallisticsFramework | 终端/外部弹道计算 API |
| ApricityUI (AUI) | 载具控制面板与物品描述 Web UI 框架（`jarJar` 内嵌） |
| JEI / Jade / KotlinForForge / AzureLib / GeckoLib / Create | 编译与兼容层依赖 |

## 二、Java 源码树（`src/main/java/io/github/sweetzonzi/machine_max/`）

```
├── MachineMax.java                  # Mod 入口，ObjectRegister 中枢
├── common/                          # 服务端/共通逻辑
│   ├── mech/                        # 核心域 — 见 common/mech/AGENTS.md
│   │   ├── assembly/                # IPartAssembly、AssemblyTopology、JointGraph、JointFrames、ConnectionData
│   │   ├── part/                    # AbstractPart、SubPart、regular/、attr/、buoyancy/、collision/、connector/、damage/、data/、event/、interact/
│   │   ├── vehicle/                 # VehicleCore、data/、event/、track/、roi/ — 见 vehicle/AGENTS.md
│   │   ├── subsystem/               # 已开放子系统与 attr/{SubsystemKinds,SubsystemCodecs,WorkingState,dynamic_attr,static_attr} — 见 subsystem/AGENTS.md
│   │   ├── projectile/              # SoA 投射物系统 — 见 projectile/AGENTS.md
│   │   ├── signal/                  # 信号系统 — 见 signal/AGENTS.md
│   │   ├── control/                 # ControlBinding、ControlGroup、GuiAction
│   │   ├── energy/                  # EnergyGrid、MechPower、IEnergyStorage、powertrain/
│   │   ├── nav/                     # 世界采样、刚体簇包络与异步多段导航
│   │   └── molang/                  # MechMolangContext
│   ├── control/                     # 纯控制算法（可脱离游戏单测）：PID/PD、SteeringAssist、WrenchAllocator、aim/、view/、drive/、nav/
│   ├── item/                        # PartItem、AssemblyItem、WeldingTorch、Crowbar、Blueprint、prop/
│   ├── block/                       # Fabricator、ResearchTable、TotalStation、RoadBase
│   ├── entity/                      # MMVehicleEntity、MMProjectileEntity、PartHitHandler、SeatedPassengerBounds
│   ├── menu/                        # FabricatingMenu、ItemStorageSubsystemMenu、VehicleNamingMenu 等
│   ├── recipe/                      # ResearchRecipe、FabricatingRecipe
│   ├── attachment/                  # VehicleAssemblyAttachment、BlueprintAttachment、ControlPreference
│   ├── registry/                    # MMDamageTypes、MMMenus、MMTags
│   └── visual/                      # PartAnimatable、VehicleAnimatable、Hud*、VisualEffectHelper
├── client/                          # 客户端渲染、输入、GUI — 见 client/AGENTS.md
│   ├── render/                      # renderer/、gui/{screen,hud,hud3d,panel,tooltip,animation}、post/、fbo/、renderable/、MMRenderTypes
│   ├── input/                       # KeyBinding、RawInputHandler、CameraController
│   ├── compat/                      # jade/、jei/
│   ├── event/ & network/            # 客户端事件与 ClientResearchHandler
│   └── MachineMaxClient.java / ClientSetup.java / MMClientConfig.java
├── network/                         # payload/{assembly,fabrication,projectile,research}、handler/、MMPayloadRegistry — 见 network/AGENTS.md
├── mixin/ & mixin_native/ & mixin_interface/
├── util/                            # MMMath、Easing、SpringDamper、terrain/
├── external/                        # MMDynamicRes、CommentRemover、js/（Rhino 桥接，整体注释停用）
├── datagen/                         # MMLanguageRegistry — 见 datagen/AGENTS.md
└── compat/create/                   # Create 兼容层
```

## 三、Kotlin 源码树（`src/main/kotlin/io/github/sweetzonzi/machine_max/`）

- `common/registry/`：14 个注册文件（`MMItems`、`MMBlocks`、`MMEntities`、`MMAttachments`、`MMBlockEntities`、`MMDataComponents`、`MMDataRegistries`、`MMCodecs`、`MMCreativeTabs`、`MMCommands`、`MMPackModuleRegistries`、`MMResources`、`MMSounds`、`MMVisualEffects`）。
- `common/resource/modules/`：13 个内容包模块（`PartModule`、`SubsystemModule`、`ConnectorModule`、`AssemblyModule`、`BlueprintModule`、`MaterialModule`、`ControlGroupModule`、`HudModule`、`HudLayoutModule`、`DocumentModule`、`FittingModule`、`ProjectileModule`、`TemplateModule`）。
- `common/command/`：`ResearchCommand`、`VehicleCommand`。
- `common/util/sound/`：`MotorSoundSynthesizer`、`PistonEngineSoundSynthesizer`。
- `datagen/MMGenerator.kt`：数据生成入口。

## 四、任务快速定位表

| 任务 | 位置 | 说明 |
| --- | --- | --- |
| 修改部件物理/气动/浮力/装甲 | `common/mech/part/` | SubPart、连接点、损伤结算 |
| 修改装配体与载具拓扑 | `common/mech/assembly/`、`common/mech/vehicle/` | AssemblyTopology 管结构，VehicleCore 管拆装与履带 |
| 新增子系统类型 | `common/mech/subsystem/attr/SubsystemKinds.java` | 继承 AbstractSubsystem，初始化期 `SubsystemKinds.register` 登记双 Codec |
| 新增网络包 | `network/payload/` + `MMPayloadRegistry.java` | 按功能子目录归类，主线程处理 |
| 新增 GUI/HUD / 修复渲染 | `client/render/gui/`、`client/render/renderer/` | Screen/HUD/AUI；VehicleWorldRenderer 渲染载具主画面与阴影 |
| 修复屏幕空间后处理/深度 | `client/render/post/` | 深度快照、光照、折射，见 `client/render/post/AGENTS.md` |
| 修复碰撞/能源/信号/投射物 | `common/mech/{part/collision,energy,signal,projectile}/` | 各有对应子模块 `AGENTS.md` |
| 修改自动驾驶与运动规划 | `common/control/{drive,nav}/`、`common/mech/nav/` | 纯 Java 规划核与 PathTracker/SpeedEnvelope；台架在 `src/test/.../control/` |
| 新增物品/方块/实体 | `src/main/kotlin/.../common/registry/` | `MMItems.kt` / `MMBlocks.kt` / `MMEntities.kt` |
| 新增内容包数据与配方 | `src/main/resources/spark_modules/`、`common/recipe/` | 13 个第一方包 + 模板包 |
| 修改 MoLang / 输入控制 | `common/mech/molang/`、`client/input/` + `common/mech/control/` | `MechMolangContext`；键盘 → 网络包 → 信号系统 |
