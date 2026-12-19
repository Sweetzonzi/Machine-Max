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
│   ├── ConnectorSyncPayload.java   # 连接器状态同步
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
| 修复命中表现 | `payload/SubPartHitEffectPayload.java` + `handler/SubPartHitEffectHandler.java` | 包携带命中数据与归一化光强；处理器只在客户端查内容包并播放音效、粒子和点光 |
| 修复履带闭合 / 铺设预览 | `payload/assembly/TrackCloseRequestPayload.java` | 闭合请求上行（载具 UUID + 型号 id + 按铺设顺序的成员表）；草稿与预览在 `client/track/TrackLayingClient.java` |

## 约定

- **6 个协议组**：`input:11.0.0`（控制）、`sync:33.0.0`（世界状态）、`research:5.0.0`（进度）、`misc:6.0.0`（GUI/制造/蓝图）、`pda:1.0.0`（终端）、`ai_relations:4.0.0`（目标关系编辑）。`SubsystemSyncPayload` 的头部只有装配体身份，条目按 `(子零件 ID, 声明序序号, 变化值)` 组织，不携带代次、序号、采样步或全量标记——同步值是值表，客户端按字段合并（详见 `common/mech/subsystem/AGENTS.md` 的「发送单元是控制器的一轮批次」）。`common/mech/subsystem/EngineSubsystem.java#SOUND_THROTTLE_ID` 经子系统同步向客户端提供 FMOD 工况音的油门开度。`common/mech/subsystem/LauncherSubsystem.java` 的作业拆成两支可选样本：`JOB_SPEC_ID`（`common/mech/subsystem/ReloadJobSpec.java`：轮次、运输者、提供者、冻结规格、预留份额）与 `JOB_PROGRESS_ID`（`common/mech/subsystem/ReloadJobProgress.java`：轮次、进度基线、本阶段时长、阶段），空值即没有作业，两支样本的轮次必须一致；分配只在受理、收尾与全量补推时写，换段与换人重定时只写动态样本。它们经自定义序列化器 `optional_reload_job_spec`／`optional_reload_job_progress` 编解码：稳定装填期间服务端不写进度，两端各自累计，客户端在 `onPostTick` 统一应用，换段时用新的时长与基线重设进度而不是回退；`JOB_RESULTS_ID` 是一串有界的有序结束结果（`common/mech/subsystem/ReloadJobResults.java`：每份带原轮次与是否已交付，序列化器 `reload_job_results`），只在收尾时追加：同一轮可以结束不止一条作业（零时长作业连续受理、交付），一对标量只留得下最后一次；客户端按轮次水位逐条应用，据此结束轮次匹配的本地作业。弹药端的预留表与机械槽表不跨端下发：两端的 `R` 与槽位归属各由本端预留表／占用表求和或读取，条目的去留由接收者按作业身份收尾（见 `common/mech/subsystem/AGENTS.md` 的「本地作业只经收尾消失」）。`common/mech/vehicle/track/TrackLinkData.java#STREAM_CODEC` 依次编码 clockwise 铺设绕向、`track_type` 型号 id 与 `link_count` 节数，载具同步与蓝图取出载荷均传输这三个字段。
- **载具按观察者跟踪**。`VehicleInterestPayload` 提交本维度的视觉候选，`VehiclePositionsPayload` 只刷新视野判定中心。结构变动全维度广播，运行增量经 `VehicleRoiManager` 分发给已建立基线的玩家。首次跟踪先全量后挂入，客户端摘下时保留结构和 ID。外部宿主独立管理接收范围。
- **锁定请求**。`TargetLockPayload` 和 `TargetLockClearPayload` 均以两个 VarInt 指定持锁子系统的 `subPartId` 和 `subsystemIndex`，只有锁定请求后接 `TargetIdentity`。服务端在发包者所在世界解析可交互的子零件，按声明序定位 `ITargetLockHost` 并调用 `isControlledBy(player)`。无效地址和越权请求直接丢弃。锁定由 `TargetLock` 按该宿主当前确认的观察源复核，清锁不检查获取能力或锁定间隔。座椅只用有效 `ViewInputPayload` 确认的设备或虚拟来源。下行由各宿主同步可空目标身份，座椅使用 `DATA_TARGET_LOCK_ID` 与 `optional_target_identity`。持锁来源与冻结距离仅在服务端，本地观测列表不传输。
- **载具登记与挂入分开**：`VehicleCreatePayload` 逐车登记结构和 ID，`VehicleActivityPayload` 控制接收方的副本是否挂入。挂入前先补发已有运行时载荷；重挂不重发整车结构。
- **结构序号寻址**：子系统与连接点的载荷不传名字，地址是 `(varint 子零件 ID, varint 声明序序号)`。序号是对象在所属 `SubPart` 容器里的声明序位置（`SubPart#subsystemIndex`／`#connectorIndex`），接收方用 `SubPart#subsystemAt`／`#connectorAt` 反查。容器只整体清空、不部分删减，位置对存活对象稳定；序号不额外传输，两端解同一份内容定义所以构造序相同。越界即整包丢弃并记日志，不回退按名字再查（依据见 `docs/plan/已实现/信号系统-Part级名字解析与子系统封装.md` §3.6）。交互区不序号化：`InteractBoxes` 由物理线程读（`LivingEntityEyesightAttachment` 的射线与碰撞回调）、主线程在销毁时清空，是并发容器且没有声明序；`SubsystemInteractPayload` 保持 `(子零件 ID, 交互区名)`。名字仍是存档键、翻译键与日志身份；弹药端的 `AmmoRef` 同样按结构序号编码（宿主 SubPart ID + 声明序序号），与子系统载荷同一口径；作业身份 `ReloadJobKey` 由两个 `AmmoRef` 与发射器的结构地址拼成，不含任何计数器。
- **业务处理在主线程**：由 `MainThreadPayloadHandler` 切换线程（`PayloadRegistrar` 的默认线程也是 `MAIN`）。解码和外层收包入口可以在网络线程；已由注册层调度的业务方法不必再 `enqueueWork`。无物理线程处理器。
- **下行表现包与处理器分开**：载荷只定义数据、编解码和发送。双端注册绑定共通处理器，其签名和静态初始化不依赖客户端专属类型。爆炸与命中表现通过侧别判断后直接执行；需要独立客户端类时（如研究界面），只在客户端接收时转发，不在双端注册处绑定客户端类的方法引用。
- **双向载荷**：使用 `DirectionalPayloadHandler` 分离客户端/服务端方法。
- **普通部件制造状态**：`network/payload/assembly/PartAssemblyProgressSyncPayload.java#STREAM_CODEC` 通过一个 SubPart ID 定位所属部件；ID、组装比例、材料项数、组装形态共 13 字节，接收时通过 `common/mech/ObjectManager.java#getDestroyableObject` 查对象。这里的源码路径均以 `src/main/java/io/github/sweetzonzi/machine_max/` 为基准。
- **普通部件存档布局**：`common/mech/vehicle/data/RegularPartData.java#STREAM_CODEC` 在组装形态之后依次写 `destroyed` 布尔与 `destroy_time` 整数，末尾写子零件状态映射和连续 `staleness`；字段扩展与 `sync`/`misc` 两个协议组的版本号必须同一次提交。
- **履带闭合请求**：`network/payload/assembly/TrackCloseRequestPayload.java` 上行（客户端 → 服务端），内容是载具 UUID、型号 id 与按铺设顺序排列的成员引用（`TrackMemberRef`，主动轮在首位）。铺设草稿只存在于客户端（`client/track/TrackLayingClient.java`）：开始、追加、撤销与逐步提示都在本地完成，预览读同一份成员表，闭合时客户端只发这一个「要哪些轮子」的结论，成员表一变就重发、同一份 0.5 s 内只发一次。草稿绑在手上的那件履带物品上——换成别的物品或别的型号就作废，型号取开始铺设时解析出的那个。服务端不保存草稿，收到后重做全部判定——手持物品型号与请求一致、载具与型号可解析、成员按序存在且仍属这条载具、有轮半径、未被任何履带占用、无重复、数量在 `TrackLink.MIN_MEMBERS`..32 之间、玩家在载具 6 m 内（取最近的成员，长车体上不会因为另一端远而被拒）——任一不成立即整包拒绝并记一条 WARN，不交给 `TrackLink.assemble` 静默过滤，否则玩家会按预览的 N 个轮子付费却只得到 N−1 个；判定通过后按 `assemble → 扣料 → 注册` 建带。
- **装配体同步**由各宿主在主线程收集。`ObjectManager.onPostTick` 结算子件后，MM 只发运行中车辆的 `VehicleAssemblySyncPayload`。附属模组自行注册载荷，调用 `AssemblySync.collectChanges` 一次，和宿主状态一起发。公共段携带 UUID 和 VarInt 条目头。低位是 `REPEAT_POSE`，其余位是本包的子件条目数。每项含运行时 ID 和以 `255` 结尾的字段表。成员及整组位姿不变时只发变化字段，客户端为全组复用上一份权威位姿并推进一次。首次、结构变化、位姿变化、宿主要求复位及每 20 tick 校正都带完整位姿。挂入使用不消费脏位的 `AssemblySync.snapshot`。客户端按宿主和序列化器核对整批后应用。
- **状态同步**：VehicleCore HP、SubPart 耐久度、子系统耐久度/激活状态、连接器完整性通过 `SynchedEntityData` + 定向载荷同步。

## 反模式

- **严禁添加物理线程载荷处理器**：所有处理器必须在主线程运行。
- **严禁破坏协议版本兼容性**：Research 处于 5.0.0 是有原因的。
- **连接器状态寻址**。`ConnectorSyncPayload` 使用 SubPart 运行时 ID 和连接器声明序号。结构连接和解扣使用 `ConnectionData` 描述两端身份。
