# network/ — 网络同步

**范围**: 所有网络载荷类、协议注册、载荷处理器。

## 结构

```
network/
├── MMPayloadRegistry.java          # 将所有载荷注册到 6 个协议组
├── payload/
│   ├── assembly/                   # 车辆生命周期、拓扑、状态与公共子件数据段
│   │   ├── AssemblySync.java       # MM 与附属宿主复用的子件表与编解码
│   │   └── VehicleAssemblySyncPayload.java # 车况与全部子件
│   ├── fabrication/                # 制造相关载荷 4 个
│   ├── projectile/                 # 投射物载荷 2 个
│   ├── research/                   # FreeRpSync, ResearchCompleteRequest 等 6 个
│   ├── ControlBindingPayload.java  # 按键绑定同步
│   ├── ControlGroupSetEditPayload.java
│   ├── ControlPreferencePayload.java
│   ├── GuiActionPayload.java       # GUI 动作
│   ├── MovementInputPayload.java   # 玩家移动输入
│   ├── RegularInputPayload.java    # 常规动作输入
│   ├── ScriptablePayload.java      # 脚本子系统数据
│   ├── SubPartHitEffectPayload.java # 命中表现数据、编解码与服务端广播
│   ├── SubsystemInteractPayload.java # 子系统交互
│   ├── SubsystemSyncPayload.java   # 子系统状态同步
│   ├── TargetLockClearPayload.java # 按子零件 ID 与子系统序号请求宿主清锁
│   ├── TargetLockPayload.java      # 按宿主地址与目标身份请求锁定
│   └── ViewInputPayload.java       # 视角输入
└── handler/
    ├── ExplosionDetonateHandler.java # 在客户端登记波前、火光、粒子和音效
    ├── SubPartHitEffectHandler.java # 校验命中条目并在客户端回放
    ├── pda/PdaPayloadHandler.java  # PDA 上行请求，业务留在 PdaDepositService
    └── research/                   # 研究系统载荷处理器
```

## 快速定位

| 任务 | 文件 | 说明 |
|------|------|------|
| 新增载荷 | `MMPayloadRegistry.java` | 选择正确的协议组注册 |
| 修复载具同步 | `payload/assembly/VehicleAssemblySyncPayload.java` | 挂入快照与逐 tick 车况、子件同步 |
| 修复输入延迟 | `payload/MovementInputPayload.java` | TODO: 测试输入延迟 |
| 修复研究同步 | `payload/research/*` + `handler/research/*` | 双向同步，版本 5.0.0 |
| 修复组装同步 | `payload/assembly/*.java` | 创建登记、摘挂通知、结构同步 |
| 修复投射物同步 | `payload/ProjectileSpawnPayload.java` | 服务端→客户端生成 + 命中特效 |
| 修复命中表现 | `payload/SubPartHitEffectPayload.java`、`handler/SubPartHitEffectHandler.java`、`client/network/ClientSubPartHits.java` | 按载具订阅分发命中，客户端维护子件弹痕并按距离和预算播放声光 |
| 修复履带闭合 / 铺设预览 | `payload/assembly/TrackCloseRequestPayload.java` | 闭合请求上行（载具 UUID + 型号 id + 按铺设顺序的成员表）；草稿与预览在 `client/track/TrackLayingClient.java` |

## 约定

- **8 个协议组**：`input:14.0.0`（控制）、`sync:49.0.0`（世界状态）、`beam:1.0.0`（光束）、`research:7.0.0`（进度与战果）、`misc:9.0.0`（GUI/制造/蓝图）、`pda:1.0.0`（终端）、`vehicle_paint:1.0.0`（涂装）、`ai_relations:4.0.0`（目标关系编辑）。装配体同步通过头部低位区分全量和增量，按子零件 ID 与声明序定位子系统。`common/mech/subsystem/EngineSubsystem.java#SOUND_THROTTLE_ID` 经子系统同步向客户端提供 FMOD 工况音的油门开度。发射器状态复用子系统字段，装填进度使用可空的 `ReloadJobProgress`。作业、预留、人员与机械槽只在服务端维护。`common/mech/vehicle/track/TrackLinkData.java#STREAM_CODEC` 依次编码 clockwise 铺设绕向、`track_type` 型号 id 与 `link_count` 节数，载具同步与蓝图取出载荷均传输这三个字段。
- **载具按观察者跟踪**。`VehicleInterestPayload` 提交本维度的视觉候选，`VehiclePositionsPayload` 只刷新视野判定中心。结构变动全维度广播，运行增量经 `VehicleRoiManager` 分发给已建立基线的玩家。首次跟踪先全量后挂入，客户端摘下时保留结构和 ID。外部宿主独立管理接收范围。
- **锁定请求**。`TargetLockPayload` 和 `TargetLockClearPayload` 均以两个 VarInt 指定持锁子系统的 `subPartId` 和 `subsystemIndex`，只有锁定请求后接 `TargetIdentity`。服务端在发包者所在世界解析可交互的子零件，按声明序定位 `ITargetLockHost` 并调用 `isControlledBy(player)`。无效地址和越权请求直接丢弃。锁定由 `TargetLock` 按该宿主当前确认的观察源复核，清锁不检查获取能力或锁定间隔。座椅只用有效 `ViewInputPayload` 确认的设备或虚拟来源。下行由各宿主同步可空目标身份，座椅使用 `DATA_TARGET_LOCK_ID` 与 `optional_target_identity`。持锁来源与冻结距离仅在服务端，本地观测列表不传输。
- **载具登记与挂入分开**：`VehicleCreatePayload` 逐车登记结构和 ID，`VehicleActivityPayload` 控制接收方的副本是否挂入。挂入前先补发已有运行时载荷；重挂不重发整车结构。
- **结构序号寻址**。子系统和连接点都按所属子零件及序号定位。`SubPart#subsystemAt` 查询子系统声明序，`SubPart#getConnector(int)` 查询预设声明序后接动态孔创建序。填孔会压缩后续孔位序号，结构编辑须先于使用新顺序的状态到达。序号越界时整批拒收。交互区不序号化：`InteractBoxes` 由物理线程读（`LivingEntityEyesightAttachment` 的射线与碰撞回调）、主线程在销毁时清空，是并发容器且没有声明序；`SubsystemInteractPayload` 保持 `(子零件 ID, 交互区名)`。名字仍是存档键、翻译键与日志身份；弹药端的 `AmmoRef` 同样按结构序号编码（宿主 SubPart ID + 声明序序号），与子系统载荷同一口径。作业只在服务端按实例持有。
- **推进器读数**　`SubsystemSyncPayload` 的字段表同步每台设备的步末推力、固定段状态和成功点火次数。全量建立基线，增量按次数差播放。中途安装时由部件存档提供初始计数。
- **武器批次**　ProjectileTablePayload 在装配体和弹丸之前建立弹种编号。零号表示空值。SubsystemSyncPayload 的全量单独应用，增量只合并字段，FIRE 和 MARK 保持先后顺序。弹丸生成包按数字编号和三个 double 编码，只合并连续且位置完全相同的原点。
- **业务处理在主线程**：由 `MainThreadPayloadHandler` 切换线程（`PayloadRegistrar` 的默认线程也是 `MAIN`）。解码和外层收包入口可以在网络线程；已由注册层调度的业务方法不必再 `enqueueWork`。无物理线程处理器。
- **下行表现包与处理器分开**：载荷只定义数据、编解码和发送。双端注册绑定共通处理器，其签名和静态初始化不依赖客户端专属类型。爆炸与命中表现通过侧别判断后直接执行；需要独立客户端类时（如研究界面），只在客户端接收时转发，不在双端注册处绑定客户端类的方法引用。
- **双向载荷**：使用 `DirectionalPayloadHandler` 分离客户端/服务端方法。
- **部件状态**。`payload/assembly/AssemblySync.java#collectMember` 按 `SubPart#orderedConnectors` 顺序采集有变化的连接点。每个部件只在 `rootSubPart` 上携带做旧进度，普通部件的根子件还可携带组装比例、材料项数和组装形态。快照含全部当前值，增量按做旧档位与制造状态变化独立发送。
- **普通部件存档布局**　`common/mech/part/regular/RegularPartData.java#STREAM_CODEC` 在组装形态后依次写 `destroyed`、`destroy_time`、纹理名、子件状态映射和 `staleness`。结构登记与蓝图流不传弹痕。实车存档的 `hit_decals` 以子件名索引资源表和位姿。字段扩展与 `sync`、`misc` 两个协议组的版本号必须同一次提交。
- **载具弹痕**　`SubPartHitEffectPayload` 对当前载具的订阅者逐片发送，每片至多 64 条。包头为子件编号和计数 VarInt，计数的第 7 位表示仅回放。每项为碰撞箱骨骼名排序索引 VarInt、结果与反馈字节、可选投射物编号 VarInt、留痕及闪光字节。留痕位占最高位，闪光占低 7 位。获准留痕时编码质心系位置和入射、法线两个八面体方向。每轴单位为 1/1024 格，首轴为 -32768 时后随三个 float，各方向占 4 字节。其他接触写世界轴偏移及喷射向量各三个 float。近战与外部投射物的局部接触省略编号，解码值为零，直接按 0.09 格基础短边计算。两端在留痕时按命中箱有效材料选图，挂入快照和实车存档保留最终纹理及位姿，长短边均可达到 1.25 格。
- **跟踪与维修**　`ProjectilesHitPayload` 只负责弹道校正与回放所需的碰撞信息。`VehicleAssemblySyncPayload` 在车况表后写 VarInt 段头，低位表示挂入快照，高位为子件数。快照按子件编号发送队列长度、非空队列的资源表及有序位姿。每个子件独立保留最近 64 条，空表清空。维修增量按子件编号发送队首清理数，64 表示清空。若有待发维修，在下一批该部件的留痕接触前发送。单独的维修通知不改变位姿基线。
- **履带闭合请求**：`network/payload/assembly/TrackCloseRequestPayload.java` 上行（客户端 → 服务端），内容是载具 UUID、型号 id 与按铺设顺序排列的成员引用（`TrackMemberRef`，主动轮在首位）。铺设草稿只存在于客户端（`client/track/TrackLayingClient.java`）：开始、追加、撤销与逐步提示都在本地完成，预览读同一份成员表，闭合时客户端只发这一个「要哪些轮子」的结论，成员表一变就重发、同一份 0.5 s 内只发一次。草稿绑在手上的那件履带物品上——换成别的物品或别的型号就作废，型号取开始铺设时解析出的那个。服务端不保存草稿，收到后重做全部判定——手持物品型号与请求一致、载具与型号可解析、成员按序存在且仍属这条载具、有轮半径、未被任何履带占用、无重复、数量在 `TrackLink.MIN_MEMBERS`..32 之间、玩家在载具 6 m 内（取最近的成员，长车体上不会因为另一端远而被拒）——任一不成立即整包拒绝并记一条 WARN，不交给 `TrackLink.assemble` 静默过滤，否则玩家会按预览的 N 个轮子付费却只得到 N−1 个；判定通过后按 `assemble → 扣料 → 注册` 建带。
- **装配体同步**由各宿主在主线程收集。`ObjectManager.onPostTick` 结算子件后，MM 只发运行中车辆的 `VehicleAssemblySyncPayload`。附属模组自行注册载荷，调用 `AssemblySync.collectChanges` 一次，和宿主状态一起发。公共段携带 UUID 和 VarInt 条目头。低位是 `REPEAT_POSE`，其余位是本包的子件条目数。每项以 VarLong 编码子件 ID 和三位标记，后接以 `255` 结尾的字段表，再依标记读取连接点、做旧、制造状态。成员及整组位姿不变时只发变化字段，客户端为全组复用上一份权威位姿并推进一次。首次、结构变化、位姿变化、宿主要求复位及每 20 tick 校正都带完整位姿。挂入使用不消费脏位的 `AssemblySync.snapshot`。客户端按宿主和序列化器核对整批后应用。
- **状态同步**：VehicleCore HP、SubPart 耐久度、子系统耐久度/激活状态、连接器完整性通过 `SynchedEntityData` + 定向载荷同步。

## 反模式

- **严禁添加物理线程载荷处理器**：所有处理器必须在主线程运行。
- **战果协议**。`research:7.0.0` 的实体命中与击杀按分数、可选实体 ID 编码。有 ID 时写可选宿主子零件 ID，宿主存在时写可选座椅声明序号。每个可选项由存在位和非负 VarInt 表示。宿主仅发给同维度且允许回放的责任玩家，座位序号仅在内构模式发送。战果类型和编码发生不兼容变化时须同步升级协议版本。
- **连接点拓扑与状态分开处理**。结构连接和解扣使用 `ConnectionData` 描述两端身份。完整度通过所属子件条目中的连接点序号和字段表同步。
