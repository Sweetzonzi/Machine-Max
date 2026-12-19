# client/ — 渲染、输入、GUI

**范围**: 客户端渲染、玩家输入、HUD、屏幕、摄像头控制。

## 结构

```
client/
├── render/
│   ├── VehicleLightSampling.java # 载具灯门禁、定位器与视空间采样
│   ├── renderer/                 # 实体/方块实体渲染器
│   │   ├── VehicleWorldRenderer.java # 独立于实体代理的载具主画面与阴影
│   │   ├── PartAssemblyRenderer.java # 装配阶段渲染
│   │   ├── TrackRenderer.java        # 履带节绘制 + 带速相位
│   │   ├── TrackLayingPreview.java   # 履带铺设预览：读 TrackLayingClient 的快照画候选包络
│   │   ├── Hud3DRenderer.java        # 3D HUD 渲染
│   │   ├── ClientProjectileRenderer.java
│   │   ├── ProjectileEntityRenderer.java
│   │   ├── LightSourceRenderer.java  # 锥形光柱渲染
│   │   ├── CustomModelItemRenderer.java
│   │   ├── BlockEntityItemRenderer.java
│   │   ├── MMRenderHandler.java
│   │   └── block/                    # 方块实体渲染器
│   │       ├── FabricatorBlockEntityRenderer.java
│   │       ├── ResearchTableBlockEntityRenderer.java
│   │       └── TotalStationBlockEntityRenderer.java
│   ├── gui/
│   │   ├── screen/               # 6 个游戏屏幕
│   │   │   ├── VehicleControlScreen.java  # AUI 载具控制面板
│   │   │   ├── FabricatingScreen.java     # 制造屏幕
│   │   │   ├── BlueprintResearchScreen.java
│   │   │   ├── ItemStorageSubsystemScreen.java
│   │   │   ├── VehicleNamingScreen.java
│   │   │   └── WelcomeScreen.java
│   │   ├── research/             # 研究台界面：树数据装配与渲染（6 个文件）
│   │   │   ├── ResearchTreeData.java        # 研发树数据装配
│   │   │   ├── ResearchTreeNode.java        # 树节点模型
│   │   │   ├── ResearchTreeView.java        # 树渲染与交互
│   │   │   ├── ResearchDetailRenderer.java  # 右侧详情渲染
│   │   │   ├── BlueprintLibraryTreeData.java # 蓝图库树数据装配
│   │   │   └── ResearchHtml.java            # 界面 HTML 片段工具
│   │   ├── hud/                  # HUD 叠加层
│   │   │   ├── AssemblyHud.java
│   │   │   ├── CustomHud.java
│   │   │   ├── InteractHud.java
│   │   │   └── ... (共 5 个)
│   │   ├── hud3d/                # 3D HUD
│   │   │   └── AssemblyHud3D.java (822 行)
│   │   ├── panel/                # 载具信息面板（7 个文件）
│   │   ├── animation/            # GUI 动画工具（4 个文件）
│   │   ├── renderable/           # GUI 可渲染元素
│   │   ├── MMGuiManager.java     # GUI 管理器
│   │   ├── MMGuis.java           # GUI 注册
│   │   └── VehicleInfoPanelManager.java
│   ├── post/                     # 屏幕空间后处理（深度与 PostChain 的坑见 post/AGENTS.md）
│   ├── fbo/                      # 离屏渲染目标（OffscreenFbo：检查器、CCTV）
│   ├── renderable/               # ModelAnimatable, GuiAnimatable, AuiHudAnimatable（HUD 元素实例）
│   ├── toast/                    # Toast 通知
│   └── MMRenderTypes.java        # 自定义渲染类型
├── input/
│   ├── RawInputHandler.java      # 键盘/鼠标 → 网络载荷
│   ├── CameraController.java     # 基于座位的摄像机，偏航/俯仰夹持、第三人称跟随转动低通
│   ├── KeyBinding.java           # 按键绑定
│   ├── MMKeyMapping.java         # 按键映射
│   └── MouseButtonMapping.java   # 鼠标按键映射
├── compat/
│   ├── jade/                     # Jade 插件（2 个文件）
│   └── jei/                      # JEI 插件（5 个文件）
├── event/                        # 客户端事件（2 个文件）
├── track/
│   └── TrackLayingClient.java     # 履带铺设草稿（客户端持有）+ 闭合请求 + 预览快照
├── network/
│   ├── ClientRewardFeedback.java  # 战果批次的客户端反应入口：横幅与提示音并列分发
│   └── ClientResearchHandler.java # 客户端研究系统处理器
├── sound/
│   └── RewardAudio.java           # 战果提示音；事件由战果自报，这里只管同批去重与混音
├── MachineMaxClient.java          # 客户端入口
├── ClientSetup.java               # 视觉特效初始化
└── MMClientConfig.java            # 客户端设置
```

## 快速定位

| 任务 | 文件 | 说明 |
|------|------|------|
| 修复载具渲染 | `render/renderer/VehicleWorldRenderer.java`、`SubPartRenderer.java` | 按客户端载具表逐 SubPart 提交，不等待代理绑定 |
| 修复 3D 装配 HUD | `render/gui/hud3d/AssemblyHud3D.java` | 822 行，摄像头控制、部件放置 |
| 修复 GUI 屏幕 | `render/gui/screen/*.java` | FabricatingScreen, BlueprintResearchScreen 等 |
| 修复 HUD 叠加层 | `render/gui/hud/*.java` | AssemblyHud, CustomHud, InteractHud |
| 修复输入处理 | `input/RawInputHandler.java` | 键盘/鼠标 → 网络载荷 |
| 修复摄像头 | `input/CameraController.java` | 座位摄像机、分轴稳定、FOV 过渡、跟随转动低通 |
| 新增渲染类型 | `render/MMRenderTypes.java` | LINES_ALWAYS_VISIBLE, SOLID_ALWAYS_VISIBLE |
| 修复后处理 / 深度问题 | `render/post/` | 先读 `render/post/AGENTS.md`：深度快照时机、链目标格式、GL 状态还原 |
| 修复方块实体渲染 | `render/renderer/block/*.java` | Fabricator, ResearchTable, TotalStation |
| 修复履带铺设 / 预览 | `track/TrackLayingClient.java` + `render/renderer/TrackLayingPreview.java` | 草稿只在客户端持有，闭合走 `TrackCloseRequestPayload`；预览用同一份成员表画候选包络 |
| 新增 JEI/Jade 集成 | `compat/jei/` 或 `compat/jade/` | 客户端配方/信息显示 |
| 客户端网络处理 | `network/ClientResearchHandler.java` | 研究系统客户端处理 |

## 约定

- **渲染数学仅用 JOML**：`org.joml.*`。服务端物理数据是 JME — 渲染前通过 `SparkMathKt.*` 转换。
- **SubPart 渲染模式**：线框（装配）、全纹理（完成）、淡入（新部件）、命中闪白、销毁淡出。
- **载具渲染阶段**：主画面在 `AFTER_ENTITIES` 绘制；投影订阅 Spark-Core 的 `RenderWorldShadowEvent`，用阴影视锥和阴影缓冲，不刷批次。两者共用从物理快照按 tick 更新的剔除盒，各自按阶段视锥逐 SubPart 剔除；主动轮还并入整条履带的缓存包络。`MMVehicleEntity` 的原版渲染器不提交模型，近远景细节依据相机距离选择，不读代理的跟踪状态。
- **输入管线**：RawInputHandler → KeyBinding → 网络载荷 → 服务端信号系统。客户端要释放输出时分两档：`CameraController` 换视点/换主武器控制器只用 `clearViewSignals()`（扳机与油门还按着），离座与换世界才用 `clearInputSignals()`；用错档会让"按住"只在本端消失，服务端继续开火，那几发就成了"投射物飞出去、本端没有声音与炮口特效"。
- **VisualEffectHelper**（位于 `common/visual/VisualEffectHelper.java`）：存储客户端只渲染对象（附着点、包围盒、投射）。
- **3D HUD**：使用 `Hud3DRenderer` 配合自定义姿态栈和顶点消费者。
- **HUD 的取值分工**：跨 tick 采样已足够的值走 `HudPartSnapshot`——宿主根耐久、连接点枢轴、两侧信号存储、装配体 HP 与能源，由 `CustomHud#tick` 每客户端 tick 采一次再发布；子系统读数（在位、耐久、开关、损毁与 `local.subsystem_value`）由 `HudMolangContext` 在求值时刻按名现查宿主零件。新增子系统字段只需在子系统里覆写 `readPresentationValue`，客户端没有第二份词表要对齐。
- **目标接触标记与当刻识别**：`TargetDesignatorHandler` 每个客户端 tick 从当前座位获取源（`activeCamera` 或座位 360° 虚拟观察者）分别取得发现、锁定和此刻满足识别门的结果；`SEARCH_CANDIDATES` 供 HUD 接触标记，并在当前来源有锁定能力时作为下一候选排序表；`LOCK_CANDIDATES` 是其中通过有效锁定距离门的子集，用于区分 `NEXT` 与 `TOO FAR` 并约束短按请求。超出锁定距离的发现目标保留在候选序列中显示 `TOO FAR`，短按不发请求；两者都不读取服务端候选布尔值。识别结果只在当 tick 有效，不保存跨 tick 记忆：目标离开识别门、失去接触、换座或离座后，下一次判定立即按当前结果呈现。`TargetDesignatorHud` 对未识别发现目标不显示名称（仅保留冷白色标记），对未识别的锁定／下一候选用 `hud.machine_max.target_unknown` 显示“未知”；步行手持指示器没有传感器识别门，仍直接显示目标名称；既有锁定即使不在当前发现表也独立绘制并在离镜后继续跟随。`TargetPresentation` 是发现与角色文案的唯一分流口，未识别分支不读取 `Target#label`。候选排序与 `SightHud` 意图大圈共用 `CameraController.getRenderedAimIntentPointWorld()`：仅视角跟踪模式锁定时取锁定目标的偏移插值点，非跟踪模式保持玩家带偏置的观察焦点，武器 `expectedPoint`／火控仍跟随锁定目标实时点。
- **后处理的世界深度只在 `AFTER_LEVEL` 有效**：更晚读主目标深度，无光影会话下拿到的是被抹平的远平面、光影会话下却看似正常。硬约束、会静默出错的点与诊断配方见 `render/post/AGENTS.md`。

## 反模式

- **严禁在渲染代码中使用 JME 数学**：客户端仅用 JOML。服务端数据必须转换。
- **严禁从客户端渲染器调用仅服务端方法**：检查 `level.isClientSide`。
- **严禁忽略 `ModelAnimatable` 弃用**：迁移到 `SubPartAnimatable`。
