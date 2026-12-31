# network/ — 网络同步

**范围**：全部网络载荷、协议组注册（`MMPayloadRegistry`）与处理器（`handler/`）。各载荷的二进制线格式、弹痕/维修段头、锁定与履带闭合服务端校验细则见 [docs/dev/network-protocol-reference.md](../../../../../../../../docs/dev/network-protocol-reference.md)。

## 快速定位

| 任务 | 文件 | 说明 |
| --- | --- | --- |
| 新增载荷 / 查协议组版本 | `MMPayloadRegistry.java` | 注册到 8 个协议组之一；不兼容变更必须升对应组版本 |
| 载具/装配体同步 | `payload/assembly/AssemblySync.java`、`VehicleAssemblySyncPayload.java` | 挂入快照、增量车况与附属宿主复用的子件编解码 |
| 投射物/命中表现 | `payload/projectile/*`、`payload/SubPartHitEffectPayload.java`、`handler/SubPartHitEffectHandler.java` | 弹种表、生成/命中包与客户端声光回放 |
| 履带闭合请求 | `payload/assembly/TrackCloseRequestPayload.java` | 上行闭合请求（客户端草稿在 `client/track/TrackLayingClient.java`） |
| 锁定 / 子系统 / 研究 / PDA | `TargetLock*Payload`、`SubsystemSyncPayload`、`payload/research/*`、`handler/pda/PdaPayloadHandler.java` | 对应模块上下行载荷与主线程处理器 |

## 核心约定

- **8 个协议组**（以 `MMPayloadRegistry.java` 为准）：`input:17.0.0`（控制）、`sync:49.0.0`（世界状态）、`beam:1.0.0`（光束）、`research:7.0.0`（进度与战果）、`misc:10.0.0`（GUI/制造/蓝图）、`pda:1.0.0`（终端）、`vehicle_paint:1.0.0`（涂装）、`ai_relations:4.0.0`（目标关系编辑）。线格式或共享结构发生不兼容变化时同步升级受影响组版本号。
- **登记、挂入与 ROI 分离**：`VehicleInterestPayload` / `VehiclePositionsPayload` 管理观察者关注范围；`VehicleCreatePayload` 登记结构与 ID，`VehicleActivityPayload` 控制客户端副本挂入/摘除（首次挂入前先补全量运行时状态，重挂复用副本不重发整车结构）。结构变动全维度广播，运行增量经 `VehicleRoiManager` 分发。
- **结构序号寻址**：子系统与连接点网络载荷按 `(subPartId, 声明序序号)` 定位（`SubPart#subsystemAt`、`SubPart#getConnector(int)`，弹药端 `AmmoRef` 同口径）；填孔会压缩后续孔位序号，结构编辑必须先于依赖新序号的状态到达，越界整批拒收。`SubsystemInteractPayload` 保留 `(subPartId, 交互区名)`。
- **推进器读数**　`SubsystemSyncPayload` 的字段表同步每台设备的步末推力、固定段状态和成功点火次数。全量建立基线，增量按次数差播放。中途安装时由部件存档提供初始计数。
- **业务处理一律在主线程**：经 `MainThreadPayloadHandler`（或 `PayloadRegistrar` 默认 `MAIN`）切到主线程，已调度方法勿再 `enqueueWork`；双向载荷使用 `DirectionalPayloadHandler`。
- **下行载荷与客户端处理器解耦**：载荷类只负责数据、编解码与发送；双端注册处绑定的共通处理器签名与静态初始化不得引用客户端专属类，独立客户端处理器仅在客户端侧分支转发。
- **连接点拓扑与状态分离**：结构连接/解扣走 `ConnectionData`，完整度通过所属子件条目中的连接点序号和字段表同步。

## 反模式

- **严禁添加物理线程载荷处理器**：全部业务处理器必须在主线程运行。
- **严禁在双端注册处直接引用客户端类方法引用**：会触发专用服务器 `invalid dist DEDICATED_SERVER`。
- **严禁变更线格式而遗漏对应协议组版本号升级**。
