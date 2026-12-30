# client/ — 渲染、输入、GUI

**范围**：客户端渲染、玩家输入、HUD/3D HUD、Screen 界面、摄像机控制与后处理入口。完整目录树见 [docs/dev/codebase-map.md](../../../../../../../../docs/dev/codebase-map.md)。

## 快速定位

| 任务 | 文件 | 说明 |
| --- | --- | --- |
| 载具主画面与阴影 | `render/renderer/VehicleWorldRenderer.java`、`SubPartRenderer.java` | 按客户端载具表逐 SubPart 提交，不依赖实体代理绑定 |
| 屏幕空间后处理与深度 | `render/post/` | **修改前必读 [render/post/AGENTS.md](render/post/AGENTS.md)** |
| 离屏目标与自定义渲染类型 | `render/fbo/OffscreenFbo.java`、`render/MMRenderTypes.java` | CCTV/检查器 FBO、`*_ALWAYS_VISIBLE` 渲染类型 |
| GUI / HUD / 3D HUD | `render/gui/{screen,research,hud,hud3d,panel}/` | AUI 面板、研究台界面、自定义 HUD 与 `AssemblyHud3D` |
| 输入与摄像机 | `input/RawInputHandler.java`、`input/CameraController.java` | 键鼠采集、座位摄像机、分轴稳定与 FOV 过渡 |
| 履带铺设草稿与预览 | `track/TrackLayingClient.java`、`render/renderer/TrackLayingPreview.java` | 草稿仅在客户端持有，闭合走 `TrackCloseRequestPayload` |
| JEI / Jade / 战果反馈 | `compat/{jei,jade}/`、`network/ClientRewardFeedback.java`、`sound/RewardAudio.java` | 兼容插件、战果横幅与混音去重 |

## 核心约定

- **渲染数学仅用 JOML**（`org.joml.*`），服务端 JME 数据一律经 `SparkMathKt.*` 转换。
- **载具渲染阶段**：主画面在 `AFTER_ENTITIES` 绘制，阴影订阅 Spark-Core 的 `RenderWorldShadowEvent`（不刷批次）；两者共用按 tick 从物理快照更新的剔除盒逐 SubPart 剔除（主动轮并入履带缓存包络），`MMVehicleEntity` 原版渲染器不提交模型。
- **输入释放分两档**：`CameraController` 换视点或换主武器控制器只调 `clearViewSignals()`（保留按住的扳机与油门），离座与换世界才调 `clearInputSignals()`；错用全清会导致本端松开而服务端继续开火。
- **HUD 取值分工**：`CustomHud#tick` 每客户端 tick 采集 `HudPartSnapshot`（根耐久、连接点枢轴、信号存储、装配体 HP/能源）；子系统读数由 `HudMolangContext` 求值时现查宿主零件的 `readPresentationValue`，客户端不维护第二份词表。
- **锁定宿主与目标观测**：本地玩家 `IEntityMixin` 分开记录外部控制子系统与自身锁定宿主（附属模组调 `machine_Max$bindIntrinsicLockHost` / `unbindIntrinsicLockHost`，座椅接管期间保留自身绑定）；生效宿主切换作废观测、手势与跟踪状态。`TargetDesignatorHandler` 在 Post 阶段仅调度生效宿主的 `TargetLock.updateContacts`（座椅按渲染瞄准点排序，自身宿主按相机光轴排序）；短按不跳过超距首选、长按 500 ms 清锁，未识别目标显示「未知」。
- **后处理深度边界**：世界深度仅在 `AFTER_LEVEL` 有效，详见 [render/post/AGENTS.md](render/post/AGENTS.md)。

## 反模式

- **严禁在渲染代码中使用 JME 数学**。
- **严禁从客户端渲染器调用仅服务端方法**（检查 `level.isClientSide`）。
- **严禁继续使用已弃用的 `ModelAnimatable`**（使用 `SubPartAnimatable`）。
