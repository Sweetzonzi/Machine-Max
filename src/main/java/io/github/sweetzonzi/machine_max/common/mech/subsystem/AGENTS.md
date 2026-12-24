# subsystem/ — 子系统实现

**范围**: 25 种已开放子系统类型（另有 2 个开发中未登记类型、1 个未登记占位）、属性体系、基类层级。

## 结构

```
subsystem/
├── AbstractSubsystem.java              # 基类：耐久度、信号、能源、保存/加载
├── AbstractControllableSubsystem.java  # 增加玩家控制输入处理
├── BasicSubsystem.java                 # 最小实现（仅可破坏）
├── SubsystemController.java            # 驱动所有子系统的 tick，管理 EnergyGrid
├── 接口
│   ├── ISubsystemHost.java             # 子系统宿主接口
│   ├── IAmmoConsumer.java              # 弹药接收者：作业、发现与路由
│   ├── IAmmoSupplier.java              # 弹药提供者：库存、预留、交付
│   ├── IAmmoTransporter.java           # 弹药运输者：本段时长、执行资源、推进量
│   └── ITorqueProvider.java            # 扭矩提供接口
├── attr/
│   ├── SubsystemKinds.java             # 类型登记表：25 条已开放登记、下游登记入口、封表
│   ├── SubsystemCodecs.java            # 安装属性与静态属性的分派 Codec
│   ├── WorkingState.java               # 工作状态枚举
│   ├── static_attr/                    # 型号 JSON 驱动静态属性（每个已登记类型一份）
│   └── dynamic_attr/                   # 运行时动态属性（与静态属性一一配对）
│
├── 动力与传动
│   ├── EngineSubsystem.java            # 内燃机，RPM 扭矩曲线
│   ├── MotorSubsystem.java             # 电动机（coupleTorque=0，暂禁用）
│   ├── GearboxSubsystem.java           # 多级变速箱
│   ├── TransmissionSubsystem.java      # 分动箱/差速器
│   └── BatterySubsystem.java           # 电池储能
│
├── 驱动与执行
│   ├── WheelDriverSubsystem.java       # 车轮驱动 + 转向伺服
│   ├── JointDriverSubsystem.java       # 通用关节作动器
│   └── TurretDriverSubsystem.java      # 方位/俯仰伺服
│
├── 控制与交互
│   ├── CarControllerSubsystem.java     # 车辆控制输入解释
│   ├── MotorbikeControllerSubsystem.java # 摩托车控制
│   ├── WeaponControllerSubsystem.java  # 武器瞄准与开火指令
│   ├── SeatSubsystem.java              # 乘客座位，输入路由
│   ├── ITargetLockHost.java            # 持锁子系统提供操作权、获取源和身份同步
│   ├── TargetLock.java                 # 服务端持锁、客户端解析、观测和按键预览
│   ├── TargetLockSensor.java           # 双端共用的目标获取条件与排序
│   └── CameraSubsystem.java            # 车载摄像头
│     └── SightSubsystem.java           # 瞄准镜（继承 AbstractViewpointSubsystem）
│
├── 武器系统
│   ├── LauncherSubsystem.java          # 投射物发射器（炮闩/导弹架/火箭管），接收者：作业与路由
│   ├── ReloadJob.java                  # 一条装填作业的身份、冻结分配、阶段与进度，归 Launcher
│   ├── ReloadJobKey.java               # 作业身份：(宿主 SubPart ID, 发射器序号, 运输者, 提供者)
│   ├── AmmoRef.java                    # 弹药端身份：宿主 SubPart ID + 子系统声明序序号
│   ├── AmmoPath.java                   # 一条路：运输者 + 提供者
│   ├── ReloadCrewSelection.java        # 人工段选人的纯比较（取最小、三层决胜）
│   ├── LoaderRoster.java               # 人力运输者与用人：座位发现、认领与释放、时间倍率
│   ├── ReloadSoundMarkers.java         # 进度音效表的纯计算：阈值解析、区间越过、固定阈值上的标记
│   ├── AmmoLoaderSubsystem.java        # 自动装弹机：机械运输者（放行条件、占用、人工准备段）
│   ├── RegenAmmoRackSubsystem.java     # 再生弹药架：提供者（数字库存、弹药预留与自身再生）
│   └── AmmoRackSubsystem.java          # 物品弹药架：物品容器（往返 WIP）
│
├── 功能与存储
│   ├── ItemStorageSubsystem.java       # 物品存储容器
│   ├── LightingSubsystem.java          # 客户端车灯（表面光 + 锥形光柱）
│   └── ScriptableSubsystem.java        # JavaScript 驱动逻辑
│
└── 注意：SignalConvertSubsystem 没有登记为类型（只有 SignalConvertSubsystemStaticAttr.java
    与 SignalConvertSubsystemAttr.java，两侧 codec() 返回 null），内容包引用不到它
```

## 快速定位

| 任务 | 文件 | 说明 |
|------|------|------|
| 新增子系统类型 | `attr/SubsystemKinds.java` | 继承 AbstractSubsystem，模组初始化期登记安装与静态两个 Codec |
| 修复引擎行为 | `EngineSubsystem.java` | RPM 扭矩曲线、声音状态 |
| 修复电动机 | `MotorSubsystem.java` | coupleTorque=0（已知 Bug） |
| 修复变速箱 | `GearboxSubsystem.java` | 自动换挡、减速比逻辑 |
| 修复载具控制 | `CarControllerSubsystem.java` | 油门、转向、制动 PID |
| 修复座位交互 | `SeatSubsystem.java` | 乘客登乘、输入信号 |
| 修复电池 | `BatterySubsystem.java` | 充放电、网格集成 |
| 修复发射器 | `LauncherSubsystem.java` | 弹药消耗、投射物类型 |
| 修复装弹机（机械运输者） | `AmmoLoaderSubsystem.java` | 执行资源、放行条件与人工准备段；计时与交付不在这里 |
| 修复人力直取（没有装弹机的手工装填） | `LauncherSubsystem.java` | 发射器型号的 `human_reload_time`、`loader_*` 用人表与人工段音效 |
| 修复弹药架（提供者） | `RegenAmmoRackSubsystem.java` | 库存、预留、交付与再生、库存殉爆 |
| 新增静态属性 | `attr/static_attr/` | JSON 编解码，按类型定义 |
| 新增动态属性 | `attr/dynamic_attr/` | 运行时可变状态 |

## 约定

- **类型登记在模组初始化期，内容包装载开始时封表**：一条 `SubsystemKinds.Kind` 同时给出该类型的安装属性 Codec 与静态属性 Codec，两侧配对由登记项本身保证。内建 26 条规范登记随 `SubsystemKinds` 类初始化完成；下游在自己的模组初始化阶段调用 `SubsystemKinds.register(id, new SubsystemKinds.Kind(安装Codec, 静态Codec))`。`SubsystemModule.onStart` 首次执行时封表，此后的登记抛异常。遗留类型 ID `machine_max:track_drive` 只作解码别名解析到规范登记 `machine_max:track_driver`，编码与 `nameOf` 始终给出规范 ID。
- **开发中的类型不登记**：`scriptable`、`battery` 的字段契约仍在定稿（属性类标 `@ApiStatus.Experimental`），`SubsystemKinds` 里对应的 `register` 被注释掉，解码按「未知类型」拒绝；schema 也不提供这两个类型。契约定稿后取消注释即可，两侧 Codec 与登记结构不用改。
- **类型身份由登记项派生**：`getType()` 是基类的 final 方法，按 `codec()` 的实例身份反查登记 ID；具体属性类只声明自己的 `CODEC` 单例与 `createSubsystem` 工厂，不声明类型常量、也不覆写 `getType`。型号绑定比较两侧派生 ID 的值，发生在安装属性的解码构造器里（`getStaticAttr`）。
- **继承链**：`AbstractSubsystem` → `AbstractControllableSubsystem` → 具体类型。
- **信号 I/O**：全部实现 `ISignalReceiver`/`ISignalSender`。输入槽表为 `ConcurrentMap<SignalSlotKey, SignalChannel>`，按 `(channel, pinId)` 分槽；子系统通过 `getSignalPins()` 声明接受的功能引脚，寻址名由 `getSignalAddress()` 提供（子系统名），保留目标名 `"local"` = Part、`"global"` = 装配体。反馈输出（`*_outputs`）经 `SignalPins.STORAGE` 写入总线键值存储（供 MoLang 读取），业务控制输入输出按对应业务 `SignalPin` 投递。两个总线的 `acceptAllRoutingInput` 与 `acceptsPin` 均为 true：经连接器到达 `global`/`local` 的任意频道与业务引脚由总线按订阅者自己的接受频道与引脚声明分发。
- **能不能被点：`isInteractable()`**：默认 `false`——能被玩家交互是一种能力声明，只有提供可直接使用功能的类型才覆写（座位：`!occupied && isActive()`；储物：`isActive()`）。交互区靠它决定提示该不该亮，点击的最终裁决仍是 `onInteract` 的 `SignalResult`：一扇门通往多个座位时，被占的座位由 `FAIL` 让位、由交互区继续试下一个。实现里只许读两端同步值（客户端每 tick 会问一次），不得做服务端独有的写操作。
- **表现读数：`readPresentationValue(field)`**：子系统按精确小写字段名公开只读数值，`getPresentationValue` 把缺样本折成 `0.0`、`hasPresentationValue` 区分「零」与「没读数」。两个 `final` 包装器供 MoLang `local.subsystem_value` / `local.has_subsystem_value` 调用，因此实现只许读并发安全的快照或同步值、不得发送信号。车控四项（`steering`/`throttle`/`brake`/`speed`）由 `AbstractGroundControllerSubsystem` 在物理步末冻结成一份 `ControlSample` 整体发布——主线程的交互区门控表达式与物理线程的骨骼动画读同一份样本，不分别读 `actualSteering` 等可变字段。`speed` 是车身纵向速度（格/秒，正为前进、负为倒车），与 `vehicle_speed` 频道同源同号；它与前两项的归零口径不同：不随驾驶输入归零，离座后仍按物理步递减到停。引擎与电动机公开同一个 `rpm`（本端已有同步转速换算成每分钟转数后取绝对值，倒拖与反转都给正数）与同一个 `load`（本步实际施加的油门开度，`[0,1]`，物理线程每步发布快照，与 FMOD 工况音的 `load` 参数同源），作者不必为两种动力源记两套字段名。变速箱公开 `gear`：负数倒挡、`0` 空挡、正数前进挡，序号由 `gearNames` 派生，与频道发出的档位名指同一个位置，不是 `ratios` 的下标；比率 `0` 的挡位是空挡，选得到也读得出，但动力通路在那断开——`isPowerPathConnected` 与 `distributePower` 走同一个 `isDrivelineEngaged()` 判定，动力源按踩下离合器处理（拿不到反馈、自由升速），下游收到空功率；自动换挡遇到当前比率为 0 时不拿发动机转速折算输出轴转速，按方向回到最低挡。字段词表同时写在 `content-check.gradle` 第 19 条里，新增公开字段时两处一起改。状态位读数是同一套契约的另一半：变速箱 `clutch`（接合量 `1`/`0`，含换挡窗口与自动换挡，与 `clutch_outputs` 频道同源同向）、锁扣 `coupled`、座位 `occupied`、发射器 `ready`（读的就是轮射挑管的 `fireReady` 那一位）、弹头 `armed`（保险状态 `1`/`0`，与 `DATA_ARMED_ID`、`SignalPins.ARMED` 同义）、`latched`（引信锁存状态 `1`/`0`，对应 `isLatched()`）与 `fuse`（剩余 tick，无倒计时时缺读数）、再生弹药架 `ammo`（权威同步库存）与 `regen_progress`（再生/回充进度，空闲为 `0`，与显示层的 `getRegenProgress()` 在空闲相位不同）。这些字段只读同步值或只读 volatile 快照，因此物理线程也能求值；换装状态 `swapping` 不进词表——它要摸本管逐 tick 变动的弹药内容。
- **被毁粒子写在型号顶层 `particles` 块**：`"particles": { "on_destroyed": ["machine_max:burning_smoke"] }`（最多 4 条，空数组表示不喷）让子系统被摧毁后持续喷烟，读它的是 `AbstractSubsystemAttr#getDestroyedParticles()`，触发点是同步数据的摧毁边沿（`onSyncedDataUpdated(DATA_DESTROYED_ID)`）。喷多久由粒子定义自己的喷发窗口承载（`spawn_rate` 里按 `variable.emitter_age` 收口，第一方燃烧烟喷 300 s），型号配置里没有时长字段；`emitter_lifetime_once.active_time` 只负责回收实例（第一方 306 s = 300 s 窗口 + 5 s 最大粒子寿命 + 1 s 余量），它到期会把发射器连同在场粒子一起删掉，因此必须晚于「窗口 + 最大粒子寿命」，而"停止出生"只能由 `spawn_rate` 归零表达。修复到恢复门槛（`RECOVERY_RATIO`）或子系统随宿主拆离时软停，已经出生的粒子按各自寿命散完。发射器绑在子系统自己身上、定位器名用保留值 `AbstractSubsystem#HITBOX_CENTER_LOCATOR`（`hitbox_center`）：基类的 `getLocatorTransform` 每 tick 交出本子系统命中箱的世界中心（多块取平均，没有命中箱时取宿主呈现位置），因此内容包不必为喷烟点配 locator。发射器朝向固定为世界轴，粒子定义不声明 `emitter_local_space` 时粒子存世界坐标——车开走时旧烟留在原地、新烟跟着命中箱走。真正提供定位器的类型（发射器）覆写 `getLocatorTransform` 时要把不认识的名字交回 `super`，否则这些型号的被毁烟找不到发射点。
- **武器开火控制频道命名**：发射器 `control_inputs` 遵循「类型 + 可选型号」——基础频道 `weapon.<class>`（如 `weapon.mg` 机枪、`weapon.autocannon` 机关炮、`weapon.gun` 直射火炮），可选型号频道 `weapon.<class>.<model>`（如 `weapon.autocannon.2a42`），用于专用火控计算机；列表顺序即优先级。主/副武器角色由座位控制组 `mainWeaponTargets`/`secondaryWeaponTargets` 布线决定，不在频道名中体现。weapon_controller 的 `control_outputs` 采用「分裂频道」：保留 turret_driver 瞄准频道，另加类型开火频道（避免和炮塔瞄准绑定耦合）。
- **控制频道承载一条复合信号与事件切弹**：主/副武器控制信号分别发到控制组 `main_weapon_targets`/`secondary_weapon_targets` 声明的频道（岗位频道 `crew_<岗位>_control` 与 `crew_<岗位>_secondary_control`，设备频道再加设备词），在 `SignalPins.AIM_FIRE` 引脚上携带 `AimInputSignal`（含原始瞄准点、相对角、模式、可空目标、扳机位与越级量）。扳机位由表决定：`view_targets` 投递 `firing=false`（CITV 这类只瞄设备据此永不发火），主武器表取主扳机，副武器表取副扳机。座位每 tick 投递一次，另在扳机状态变化时补发；首个瞄准到达之前按下扳机只记状态，由第一帧瞄准随那次投递带出。弹种切换指令（`NEXT_AMMO_TYPE`/`PREV_AMMO_TYPE`/`SELECT_AMMO_TYPE_*`）在事件车道经 `SignalPins.AMMO_SELECT` 沿各活动主武器控制器的到达频道去重投递（附带该频道越级量），不占用 `AIM_FIRE` 值槽，且在武器控制器侧受 `AIM_FIRE` 归属门控保护。
- **弹头保险与双引脚控制**：`WarheadSubsystem` 声明 `SignalPins.ARMED`（`Boolean` 值引脚）与 `SignalPins.DETONATE`（`Void` 事件引脚）；保险状态经 `DATA_ARMED_ID` 双端同步并持久化为 NBT 键 `armed`（缺省取静态属性 `default_armed`，默认 `true`）。全部 `ARMED` 来源释放为 `EmptySignal` 时保持当前保险状态。碰撞引信、信号 `DETONATE` 与交互区 `onInteract` 均受 `isArmed()` 门控，`isInteractable()` 为 `isActive() && isArmed() && !isLatched()`；已锁存的倒计时不因重新上保险取消。
- **炮塔随动由该组喂到的那台火控负责**：机构只由收到控制信号的那台武器控制器驱动——它把瞄准点按各驱动器自己的枢轴与参考体换算成 `RotationSignal`，写进 `control_outputs` 声明的 `weapon_control`。切到另一个武器组后上一台收不到信号，随即把机构输入槽写成空信号，方向机与高低机锁在当时的角上。因此**每一组生效期间都要有一台火控收到该组的瞄准**，否则那一组的瞄准带不动炮塔、只能按原角度看，实机表现是"切到这个组以后方向机不动了"。两种写法：基础组直接声明那台火控的输入频道（基础组频道不随切组撤回，M1A2 的炮长每一组都在驱动炮塔）；或在该组的 `view_targets` 里补投一条只瞄信号（K17 的导弹组把 `crew_gunner_control` 以 `firing=false` 投给主炮火控，炮塔跟着瞄准点走、机关炮不响）。**一台驱动同一时刻只由一台火控驱动**——驱动线不做排序（见 `signal/AGENTS.md`），两台同时投递时选中谁是未定义的。`weapon_control` 的目标按拓扑写：整座炮塔只有一台火控时写 `global`，只驱动本零件内的机构时写 `local`，要钉死范围时点名具体子系统（M1A2 的主炮火控点名方向机与高低机两台）。
- **瞄准权与扳机位**：`WeaponControllerSubsystem` 扫完全部 `control_inputs` 频道，按"越级量（`Signal#priority`）降序 → 档位（列表长度 − 下标）降序 → `ISignalSender#compareSenders` 升序"选唯一生效来源；扳机位取该发送者在全部被接受频道上的扳机位的或。一台武器站同一时刻只有一个瞄准/扳机来源，合并扳机不会把瞄准权让给下一位。列表顺序是频道默认档位（默认操作者在前、接管方在后、`crew_any_*` 兜底），临时抢占靠越级量。全部越级量为 0 时与"按列表顺序取第一个有效信号"逐位等价。读取只在物理步做一次（`onPrePhysicsTick`），瞄准点、扳机与排序结果因此同线程定值。
- **开火归属**：开火时，武器控制器按同一排序遍历全部有效控制信号发送者，取首个有存活乘员的 `SeatSubsystem.passenger`；若没有，就取当前 `VehicleCore.getActorEntity()`，代理不存在时才为空。它随 `LauncherSubsystem.FireCommand#shooter` 下发并成为每发弹丸的 owner（见 `common/mech/projectile/AGENTS.md` 的「伤害归属」）。因此攻击来源可能不同于胜出的瞄准信号发送者。客户端恒为 null：乘员引用仅在服务端读取，归属只供服务端伤害结算使用。
- **basic_ai 的驾驶块是驾驶与追击的唯一准入**：`drive` 块同时决定“能不能开”与“开多快”（`cornering_margin`、`braking_margin`、`chase_speed`）。没写这一块的型号只瞄准开火；写了就自己把车开到交战门里侧再停。驾驶与瞄准是两条独立循环：没有目标时车停着、炮照打。追击按 `common/control/drive/PursuitDriver` 的直追线接近（每 0.5 s 重画一次，换参考走 `AutoDriver#retarget` 而不重启跟踪器），进到交战门里侧减去容差（交战门的 10%，夹在 2~10 格且不超过一半）就刹停；目标再跑出交战门才重新起步。命令侧装的参考优先于追击，`/mm autodrive` 装参考时清空追击状态。驾驶输入走 `autopilot_move`，席位有人时整段让位。车实际转多紧由车控型号的 `min_steering_radius` 与 `lateral_acceleration` 决定，两者成对定：半径给低速段定下限，侧向加速度给全速段封顶满舵需求（`R(v) = max(v²/a, minR)`），只压半径会把满舵的侧向加速度需求推到轮胎给不出的量级。车体小的型号要单独一份车控定义（MUTE-7 是 `mute_steel:mute_7_car_controller`，2.0 格 / 20 m/s²），共享的 `machine_max:default_car_controller` 按公路轿车量级写。
- **轮射把机会给能打的管**：`WeaponControllerSubsystem#fireRipple` 每 `ripple_interval`（秒）只让一根管开火，选的是"从轮转位置开始第一根此刻能打的"——依据是 `LauncherSubsystem#isFireReady()`（"膛内或可回充弹链有弹且不在换装中"由发射器在主线程每 tick 写成的一份快照，物理步只读这一位，不碰发射器的可变弹药状态）。装填中的管只让位一轮，一根都不能打时该物理步不下开火指令、轮转位置原地不动，下一物理步再试。**间隔的计数单位是物理子步**：本方法在 `onPrePhysicsTick` 里，它由 `PhysicsLevelTickEvent.Pre` 按子步驱动，一游戏 tick 跑 `tps/20` 个（服务端 100 Hz、客户端 `ClientPhysicsLevel` 60 Hz），所以秒换算要走 `getPhysicsLevel().getTps()`，不能按每游戏 tick 一步折算。轮转位置是 `aimedLaunchers` 的下标，`aimedLaunchers` 每物理步按瞄准门重建，因此它不绑定某根管：结构变化或瞄准门增减成员后，同一个下标可能指向另一根管。两端各跑一份同条件的选择，客户端据此决定炮口特效落在哪根管上。
- **殉爆归属**：起爆定位、穿透豁免与归属共用一个事件来源 `AbstractSubsystem#getCookoffDamageEvent()`（基类读子系统级 `lastDamageEvent`；`LauncherSubsystem` 读炮闩模块、`RegenAmmoRackSubsystem` 与 `AmmoRackSubsystem` 沿用基类的子系统级记录），归属取该事件上下文里的 causing entity（`getLastDamageAttacker()`）。殉爆因此记在"打坏弹药架的那一击"头上，并沿伤害链继续传递。不要为殉爆另存一份攻击者字段——伤害上下文早已记录完整 `BFDamageContext`。
- **功率流**：`Engine/Motor` (IMechPowerProducer) → `Gearbox` → `Transmission` → `WheelDriver/JointDriver`，通过连接器的 MechPowerPort 传递。
- **能源网格**：`BatterySubsystem` 同时实现 `IEnergyProducer` 和 `IEnergyConsumer`。`EnergyGrid` 每 tick 平衡。
- **保存/加载**：在 `AbstractSubsystem` 中重写 `saveData()`/`loadData()` 进行 NBT 持久化。
- **命中钩子分两级**：`SubPart#settleAccumulatedDamage` 对每笔未被入口取消、未被履带吸收的命中先调 `AbstractSubsystem#onHit`，再在金额为正时调 `onHurt`。`onHit` 与金额无关，只表达"被命中了"，是"被打到就失效"这类判定的唯一入口（`ReactiveArmorSubsystem` 的阈值引爆）；金额、取消与耐久记账仍归 `onHurt`。`onHit` 默认空实现，不要在里面扣耐久——那会让零伤害与碰撞冲击变成磨损源。
- **爆反的参考实现**：`Machine-Max_Builtin` 的 `machine_max:reactive_armor_brick`（`subsystems/reactive_armor/reactive_armor_brick.json`）配材质 `machine_max:reactive_armor`（`materials/reactive_armor.json`）是这一机制的可抄写样例：子系统负责"进砖穿深达到 `trigger_penetration` 即失效"，材质把 `decay_rha` 写成与 `rha` 相同、让等效厚度恒定，并用加性两段（动能 −20、化学能再 −230）表达早期爆反的拦截；零件侧每块砖一个带 `condition` 与 `subsystem` 的命中箱。美系基础包的 `machine_max:arat_ii`（材质，动能 −30、化学能合计 −350）与 `machine_max:arat_ii_tile`（型号）是同形状的真实型号样例，M1A2 的 26 个框只引用这两个 id。
- **线程**：`onCollideWithBlock()` 在物理线程调用；`onInteract()` 在主线程调用。
- **结构变化两阶段**：`SubsystemController.onVehicleStructureChanged()` 先对所有子系统调用 `onVehicleStructurePreChanged()`，再统一调用 `onVehicleStructureChanged()`。**清空拓扑缓存写第一阶段，重新发现写第二阶段**——两者挤在同一趟里时，后清空的子系统会把先发现的结果抹掉（发射器清两张发现表、装弹机重新给出喂弹线就属于这一对）。
- **视点发现有两个来源**：座位读自己安装块的 `camera_discovery_targets`（静态声明），武器控制器读同名字段（它负责的镜头）。两者都经 `AbstractSubsystem#resolveViewpoints` 做只读解析（同装配体、按实例去重、不写信号槽）；座位把两路合成 `getViewCandidates()`（静态在前，其后按活动集合顺序，配对取首次发现它的活动控制器），切换、退回判据、服务端校验与固定炮镜的机构配对都读这一份。`getDiscoveredCameras()` 保留原义：它只表达内容声明了什么，不表达此刻能看什么。第一方内容把随武器存亡的镜头（炮手镜、并列机枪镜、遥控武器站镜）交给对应火控声明；车长席自己的独立观察设备由车长座位的静态声明保留，不随某台火控的活动状态或存亡变化：2S38 与 K17 的车长镜 `commander_sight`、M1A2 的 CITV `commander_citv`、T-90A 与 59 式的车长昼间镜 `commander_day_sight` 都写在各车车长座位的 `camera_discovery_targets`，各自的武器控制器发现表均不包含这些视点。`findActiveWeaponViewpoint()` 按当前控制组主武器优先、副武器其次返回第一台有效视点，供炮镜快捷键使用，不读取 `allow_cycle`。
- **视点目标获取能力按型号声明**：`AbstractViewpointSubsystemStaticAttr#targeting` 与 `SeatSubsystemStaticAttr#targeting` 共用可选 `ViewpointTargeting`；`camera`、`sight` 与 `seat` 的静态属性 Codec 都接受同名 JSON 块，`SeatSubsystemAttr` 安装属性还可用同名可选块覆盖型号默认（省略沿用静态定义）。整块缺省是纯观察：实体视点只能观察缩放，座位虚拟观察者不发现、不识别、不建立新锁但保留旧锁；代码不按子系统类型或座位内设备自动补缺省能力。块存在时 `search_range` 必填且有限为正；`identify_range` 与 `lock_range` 可选，存在时各自有限为正且不超过 `search_range`，两者互不依赖且无大小顺序；`night_vision` 缺省 `0`，位于 `[0, 1]`；`reference_silhouette_area` 缺省 `2.0` 格²，有限且大于 0，只属于观察者的距离标定。三个距离是各自参考目标、白天、各自标定倍率下的基准值，不声明视场。`Target#visualExtent(Vec3)` 对载具和命中框用局部碰撞几何的有向包围盒投影，对实体用世界 AABB 投影；无有效几何或方向返回 `0`，`TargetAcquisition` 把 `0` 映射为中性尺寸系数并统一计算逐观察者 `σ_vis`、倍率因子与有效距离。`TargetLighting` 采样七点世界光、全部已登记装配体的激活灯具与目标侧自发光，按同一公式在双端得到照明系数；`LightingSubsystem#snapshotLamp` 只读权威开关、定位器与静态属性，不读取客户端动画、光晕或星芒。座位每个 tick 只读当前确认获取源：客户端取 `activeCamera`（空为座位 360° 虚拟观察者），服务端取最近一次有效 `ViewInputPayload` 记录的来源；实体观瞄按自身配置、最大有效范围与可转方向包络求值，虚拟观察者固定座位锚点、360°、无缩放并保留世界遮挡。实际观瞄方向与当前倍率接入排在 HUD 之后，当前实体求值按最大可达范围与可转包络口径。当前临时试玩值：内置 `machine_max:gunner_sight` 为 `128` 发现、`64` 识别、不锁定；其余带 `targeting` 的实体观瞄统一 `128` 发现、`128` 锁定、`64` 识别；第一方车长、炮手岗位座位在安装属性写 `64` 发现、`32` 识别、不锁定；参考面积均省略而取缺省 `2.0`。
- **锁定宿主**。座椅或控制中枢实现 `ITargetLockHost`，每个子系统持有唯一的 `TargetLock`。宿主提供有效观察源、虚拟锚点、自身排除、操作权与持锁来源校验。`TargetLockSensor` 在客户端对当前宿主求值，服务端按请求身份复核。获取成功时一并提交目标、取得锁定的设备和冻结距离。保持阶段只检查目标、宿主、获取设备与距离，切换视点时保留有效锁定。
- **接入与释放**。宿主在主线程 `onTick` 调用 `targetLock().tick()`，服务端在 `onTargetLockChanged` 同步可空身份，客户端把该字段交给 `acceptSyncedIdentity`。取点调用 `point(partialTick)`。座椅传递有效目标对象和手动点。WC 默认手瞄，静态型号显式开启 `track_locked_target` 时，主线程采样有效锁定目标驱动机构。手瞄测距从参考发射器的发射点出发，已锁定的目标仍可用于独立预测。物理线程只读解析后的指向。停用、离座或拆卸时先清输入再清锁，避免重发已失权的扳机。
- **弹药三角色**：弹药侧分三个角色——接收者 `IAmmoConsumer`（`LauncherSubsystem`：作业、两张发现表、路由、终态收尾）、提供者 `IAmmoSupplier`（库存、可分配数量、整次作业预留、交付规格、兑现出的弹链、退弹；`RegenAmmoRackSubsystem` 是唯一实现，物品架随物品往返接入）、运输者 `IAmmoTransporter`（本段时长、执行资源、本 tick 推进量；`AmmoLoaderSubsystem` 机械、`LoaderRoster` 人力）。一条作业对应一条路 `AmmoPath(transporter, provider)`；路由两张发现表在路由时现算，不缓存。
- **身份按结构序号寻址**：`AmmoRef` = 宿主 SubPart ID + 子系统声明序序号（`SubPart#subsystemIndex`），与其它网络载荷的子系统寻址同一口径；`NONE` 在运输者位表示人力运输者、在提供者位表示没有提供者。作业身份 `ReloadJobKey` = 宿主 SubPart ID + 发射器序号 + 运输者 `AmmoRef` + 提供者 `AmmoRef`，四个结构值由两端各自算出同一个键，不含计数器；作业上的 `round` 是"本管第几次受理"，只作样本与收据的先后标记，不进任何账本；按受理推进而不是按交付推进——中止的作业同样占一个轮次，否则它的终态收据会与紧接着受理的新作业撞号。名字仍是存档键与日志身份，不进这两个引用。`ofProvider`／`ofTransporter` 两个具名工厂各断言自己那一侧。
- **受理两步，都由接收者发起**：先向运输者取执行资源（`claim`：人力运输者认领乘员；无人工段的机械运输者取机械槽；有人工段的机械运输者在人工段里认领乘员，结束时 `claimForMachineStage` 补槽），再向提供者取整次作业的预留（`reserve(key)` → `Grant(spec, q)`）。任一步失败撤销先取得的那一份（`releaseClaim`），不建作业、不开始计时。提供者不认识接收者，预留与兑现只按作业身份记账。
- **两端走同一套业务流程**：`LauncherSubsystem#tickReload` 同时服务两端——受理、选人、推进、交付与收尾都在同一个入口里，没有"客户端作业为空就返回"的独立镜像路径。端别只出现在四处：权威发布（`JOB_SPEC`／`JOB_PROGRESS`／`JOB_RESULTS`、库存与累计量）、真实能源付费、世界副作用与投射物创建。收尾只有两处按端别分开：服务端在"不再需要这一份"与"路已不可达"时立刻收尾，客户端的作业只按本地交付、权威关于同一轮次的结束结果、改认另一份作业与摧毁边沿结束（`reloadRoute()` 因此允许客户端退回作业上冻结的那一对路）。`tickBeltRecharge` 两端都跑，付费那一档在客户端只放行免费回充（`payRechargeEnergy` 对非零金额返回 false）。
- **撤销归一**：正常收尾只有接收者在写提供者的预留表——`finishReloadJob` 先 `transporter.releaseClaim`（乘员与机械槽）再 `provider.releaseReservation`，两者都按作业冻结的那一对身份解析目标，不读当前指认（客户端的指认与作业分两批到达，作业存续而指认还没落地是正常情况）。运输者的 `releaseClaim` 不碰预留；唯一例外是它的失效清理：消费者已被摧毁或停用、再没有机会收尾时按身份代撤销，否则那份预留会永久占住库存。
- **本地作业只经收尾消失**：作业字段只有 `beginReloadJob` 写成新值、`finishReloadJob` 清空，别处一律不直接赋值。换作业（权威样本变成另一份作业）、分叉重建、权威结束结果与摧毁边沿都先收尾再改写。权威样本变空不收尾本地作业：两端的受理差一拍是常态（本端刚为这一发建好预测，权威那条要后一个业务 tick 才受理），那一拍里的快照就是空的，在这里收尾会杀掉一条正在推进的预测，本端于是赶不上服务端那一发——表现出来就是"投射物飞出去了，客户端这一发没有声音与炮口特效"（`fire-end … reason=no-round`）。这一条对本端自己受理的预测尤其必要：那份作业的占用与预留服务端从未受理过，不会有任何权威消息来释放它。
- **改认权威作业即在本端受理**：客户端按权威快照重建作业时，先向快照里的运输者取执行资源、向提供者取整次作业的预留，再按快照的轮次与进度基线建作业（`adoptSyncedJob`）；取不到就不建，记 `reload-mirror-skip`。只建作业不取这两份资源的话，作业下一 tick 就被「承诺分两半」判失效（`reload-end … delivered=false progress=0`），本端只剩"权威受理、本端不预测"的降级态。账本键是结构三元组，改认不改键；同一身份上只是轮次差一拍的那一档就地改轮次（`reload-rekey`），不重建作业，采纳成功时把本管受理计数改成权威这一条的轮次。
- **清输入分两档**：`AbstractControllableSubsystem#clearInputSignals` 把控制组的全部输出频道置空、丢弃两路扳机状态与缓存的瞄准（离座、切组、失活、摧毁、装机变化、视点设备失效）；`#clearViewSignals` 只清记录中的视点身份、缓存的瞄准与视点频道，扳机与油门保持（换视点、换主武器控制器）。后者专供客户端相机路径：那两种时刻扳机与油门仍按着，用全清会让"按住"只在本端消失，服务端继续开火，那几发就成了"投射物飞出去、本端没有声音与炮口特效"。通道值是按边沿写的，清掉之后只有下一次按键边沿才能恢复，因此这不是一 tick 的抖动；视点频道上的复合信号同样只有下一次瞄准投递才回来，而瞄准每 tick 都投，所以那一档只丢一帧。
- **承诺分两半**：接收者每 tick 问两侧——运输者的 `holdsCommitment`（占用或乘员资源还在吗）与提供者的 `holdsReservation(key, q)`（那份预留还在吗），任一为假立刻按失效收尾，不等暂停上限。换人不属于承诺消失（人工段换人只换执行者，进度与预留保持）；占用不可抢占（独占运输者在受理时就拒绝别的消费者）。人员离场只释放认领并暂停，200 tick 未交付才收尾。
- **代价只有一个读口**：`IAmmoTransporter#estimateTicks(consumer, provider)` 回答"沿这条路还要多久拿到下一份"——人工段乘岗位倍率 `P` 与有效时间倍率 `A_eff`、机械段按基准；作业已在本路上时报本阶段剩余（人工段再加整段机械时长）。接收者的 `ticksToNextRound(AmmoPath)` 只是转发，武器控制器的候选排序与换路判定都读它。估价是一次只读选人，同一次选路内同一条路只算一次（调用方的局部缓存，随调用丢弃）。
- **路由硬条件与换路**：候选必须同时满足四条——运输者可工作、提供者可工作、炮闩接受提供者的交付规格、运输者没被别人的作业占着；缺一不是"更差的候选"而是"不是候选"。当前路每 tick 单独判一次有效性（仍能由两张表合成、两者都可工作），不成立就统一收尾再丢指认。换路只在候选严格更早、或当前路已不合法时发生；缺弹等待只按本 tick 的可分配库存判定（`estimateTicks` 报 `Integer.MAX_VALUE`），再生时间不折算。
- **打空的一份要换新**：本管需不需要一份新弹药由"没有已装、或已装那一份已经打空"判定（`LauncherSubsystem#needsBelt`）。可回充的一份打空后同样要换——换一份付的是运输者那一段（`reload_time`，秒级），而等它自己按 `regen_per_minute` 把一整条补回来要按发数乘回充间隔，长得多；回充因此只承担两件事：停火间隙把打掉的位置补齐，以及换不到新的一份时（提供者没有可分配库存）继续供弹。打空的那一份在**受理换新的那一刻**就退回提供者（`acceptNewJob` → `releaseSpentBelt`，记 `belt-release`），换新在途时本管的已装为空：它若留在原位，自身回充补出来的一发会让 `needsBelt` 判成假、作业被"不再需要这一份"收尾、下一秒又打空重开，两份在同一格里来回。空的一份走的是同一条退还，不走丢弃——去处与有弹的那一份相同（当前路的提供者 → 本装配体其它提供者），提供者按余量记账，余量为 0 时收下不改库存。只有所有提供者都收不下（都已不可储存）时才记警告丢弃。交付落地时本管通常已经空手；`acceptDelivery` 仍按"挂着一份就先换下"处理，兜住客户端在换新在途时被权威旧样本送回来的一份（记 `belt-replace`）。
- **路由单位是路，不是机器**：退膛、换装旧份与当前弹种都只认当前路的提供者；去处两级——当前路的提供者 → 本装配体其它提供者（按 `getRoutes()` 逐台询问一次）→ 记警告并丢弃。弹链只有提供者能收，去处不经运输者转发，也没有第三级兜底。
- **双端同步与整对解析**：发射器下发两个引用 `ROUTE_TRANSPORTER`（`NONE` = 人力运输者）与 `ROUTE_PROVIDER`（`NONE` = 没有路由），客户端按整对解析与替换：任一解析失败就保留上一帧的整对，不产生"新运输者 + 旧提供者"的混合路。**选路两端都跑**（`WeaponControllerSubsystem#routeAmmoToLaunchers`）：指认是受理作业的起点，客户端等权威下发就只能晚一个业务 tick 受理，服务端那一份已经在推进，本端只好改认、镜像作业于是永远晚一拍。两端的判据与输入相同（发现结果、本端占用表、本端库存与估价），因此选出同一对、同一个结构键；受理本身仍可能差一个单程——开火与切弹这类输入要经回声才回到本端——这一拍由"弹药内容按本端时间线投影"与"终态的两种匹配分开处理"兜住。权威那一对只在服务端的选择变化时下发：与本端相同则落下来是空操作（`setCurrentRoute` 比对相等即返回），不同则以权威为准并收尾本端的在途预测——预测的弹种错了比丢一拍进度更糟，随后由作业快照把作业重建在权威那一对上。作业的冻结分配 `ReloadJobSpec` 里同样是一对 `AmmoRef`（运输者、提供者）；作业上冻结的那一对是权威，路只是指认。
- **双端字段与 tick 收尾边界**：发射器把作业拆成两支可选样本下发——冻结分配 `JOB_SPEC`（`ReloadJobSpec`：轮次、运输者、提供者、冻结规格、预留份额）与动态样本 `JOB_PROGRESS`（`ReloadJobProgress`：轮次、进度基线、本阶段时长、阶段），空值即没有作业；结束结果是一份独立的 `JOB_RESULTS` 列表。分配只在受理、收尾与全量补推时写，换段与换人重定时只写动态样本（`pushReloadJobProgress`），避免为了一次进度变化重发白字节级的交付规格。两支样本的轮次必须一致才算一份作业；配不上时客户端本轮不应用，也不清本地作业。动态样本里的**基线是写它的那一 tick 末尾的进度**：客户端要到下一个业务 tick 才开始按它累计，而受理与换段都发生在 tick 中途，那一刻的进度还差本 tick 那一次推进。起点早一拍，镜像作业就永远比服务端晚一拍交付——而服务端在交付那一 tick 就开火了，本端因此总是赶不上那一发（补回这一拍的两条落点见"终态的两种匹配分开处理"与"弹药内容按本端时间线投影"）。因此写盘时置一次草稿标记，`LauncherSubsystem#onPostTick` 在 tick 收尾把样本定稿成当时的进度（`settleProgressBaseline`）；作业推进本身不写样本，没有多出逐 tick 的广播。客户端的同步回调只记"哪几项变了"，由 `AbstractSubsystem#onPostTick()` 按"路由 → 作业 → 弹药内容"的顺序落地，因此一次收到的多项变化不会在模拟中途被逐项应用。服务端在采集全量快照前调用 `refreshSyncBaseline()` 把只在离散时刻写过的进度基线刷成当前值。
- **交付结果的先后顺序**：结束结果是一串有界的有序列表（`JOB_RESULTS_ID`，值类型 `ReloadJobResults`：每份带原轮次与已交付／未交付结论），在 tick 收尾先于作业字段应用。一轮服务端 tick 可以结束不止一条作业——零时长作业受理即交付、紧接着受理下一条并同样交付——一对标量只能留下最后一次，前一条的终态客户端就看不到了；列表让这一轮的多条终态都按序落地。客户端按轮次水位逐条应用，只保留最近 8 条，被裁掉的一定是早已确认过的旧结果。
- **终态的两种匹配分开处理**：轮次等于**当前本地作业**时，这条终态就是它自己的结局；轮次等于**刚才本地交付过的那一条**时，本端已经自己走到了终点，终态只是收据。两者可以同时成立（本端替上一轮交过一发、下一轮已经在手），因此不能压成一个"是否匹配本机"的判断：收据只许动弹药内容，不许结束正在推进的那一条作业。
  - 匹配到当前作业且判为已交付时，本端**按本端受理时取得的那份预留把这一份兑现掉**（`reload-terminal-deliver`，走 `deliver()` 同一条路，交付内容因此与权威那份同规格）。权威的终态可以先到，本端这条预测还差一两 tick 没走完；只按已交付收尾会让本端什么也没交，而同一批里的膛内样本已经是打空的那一发（服务端在交付那一 tick 就开火并清膛），本端于是既没有弹也没有作业——那一发只剩投射物飞出去、没有声音与炮口特效。
  - 匹配到当前作业且判为未交付时按未交付收尾，不动弹药内容。
  - 收据那一支只在此刻为未交付时动内容：按权威值收回弹药内容并清掉收据（`reload-retract`）。轮次不退回（它按受理计）。取消、200 tick 超时、库存撤销及失效终止统一下发未交付结束。强制外部减库存时按 `ReloadJobKey` 元组升序从最大键起整笔撤销预留（`trimReservationsToStock`），保留份额不静默缩小。
- **弹药内容按本端时间线投影**：`CHAMBERED_ID` 与 `BELT_ID` 是权威自己那一 tick 末尾的值，而本端时间线比权威晚一个单程。权威的空膛样本说的是"它已经把这发打掉了"，权威更小的余量说的是"它替本端先打掉了这几发"——照抄就把本端还要打的那几发抹掉，表现是投射物飞出去了、本端没有声音与炮口特效。因此两项内容都只落地**本端产不出来的差异**：
  - 膛内：空样本不清本端膛内的弹（`sync-chamber … keep=local`），非空样本一律覆盖（换装、换弹种这类本端产不出来的变化由此落地）。撤回是另一回事，走 `force = true` 无条件按权威收口（`reload-retract`）。
  - 已装：`AmmoBelt#sampleOverrides(local, synced, shortfallBound)` 只在本端没有副本、内容换了另一份（交付规格不同）、权威余量变大、或余量<b>少了超过本端在途射击的上界</b>时落地，其余保留本端副本（`sync-belt … keep=local`）。在途上界是 `LauncherSubsystem#inFlightShotBound()`：把一个单程的延迟上限按射速折成发数（`SHIFT_CEILING_TICKS = 6` tick，见那里的注释）。差额在界内解释得成"本端还没打的那几发"，超出界就不是了——只可能是权威做过的强制减少（管理员清弹、殉爆），权威样本变空同理（只剩末几发才留）。余量变大只可能来自本端不预测的动作——付费回充（`payRechargeEnergy` 在客户端只放行免费回充）与外部退弹回收；这一档不设界，因为付费回充一次只补一发，与在途噪声同量级，判掉了就再也补不上，而误收多发会被下一份样本收回。
- **两端资源账本**：`RegenAmmoRackSubsystem` 的预留表、本端库存与三项累计量（产出／收回／交付）在两端都维护，因此 `reserve`／`deliverReserved`／`releaseReservation`／`returnBelt`／`holdsReservation` 在客户端也是真实的状态变更，只是不产生物品、不扣真实能源。客户端收到权威样本时按"权威 N + 未确认产出 + 未确认收回 − 未确认交付"重算本端库存；库存代次（`STOCK_EPOCH_ID`，殉爆等非预测变更时递增）变化或投影越界即放弃本端尾部、整体改认权威值。再生状态（进度／整批／延迟）只在离散点下发，客户端按字段跟随。`AmmoLoaderSubsystem` 的 `claimedJobs` 同理两端维护：`claim` 在客户端按本端作业表决定能否认领，独占与并发判定、`getAdvanceTicks`、`holdsCommitment`、`isClaimedByOther` 都读本端表。两张表都不跨端下发：`R` 与槽位归属只由本端作业的受理与收尾改变，条目的去留由出口纪律按作业身份决定。需要付费的产出仍只由服务端完成（客户端没有能源支出预测）。
- **人员的候选与认领**：座位下发装填候选 `SeatSubsystem.LoaderCandidate`（人物 UUID、可用标记、有效时间倍率，三个同步字段），客户端**不读 `passenger` 引用**，也不能从 `occupied` 推出一个倍率 1.0 的装填手。倍率是合成结果：装填速度记在实体属性 `machine_max:crew_reload_speed` 上，药水层按"急迫减挖掘疲劳"的净等级折算，`CrewReloadAttachment#effectiveMultiplier()` 是唯一的读口。`LoaderRoster` 的候选过滤、代价计算与 `ReloadCrewSelection` 比较在两端用同一套代码，只有"认领记在哪里"分端——服务端记在人物实体的 `CrewReloadAttachment` 上，客户端按人物 UUID 记在 `ObjectManager` 的客户端 Level 表（`claimCrew`／`crewHolds`／`crewClaimedByOther`／`releaseCrewClaim`，Level 卸载时整体丢弃）。两边的存活判据相同（消费者未摧毁失活、认领的作业身份仍等于当前作业），释放只认 UUID + 原作业身份，因此换座后同一个人在新装配体取得的认领不会被旧作业的结果摘掉。
- **弹药池是 HUD 索引**：`WeaponControllerSubsystem` 的池按交付规格分组，条目是"一条路 + 规格 + 实时数量"（`RouteEntry`），不含逐消费者的代价——池是控制器级共享的，存进去等于把某根管的估计贴到所有管上。路由不读池，它从 `launcher.getRoutes()` 取候选并现算代价。`selectedBelt` 的轮切两端都做：`NEXT_AMMO_TYPE`／`PREV_AMMO_TYPE` 经回声广播成两端各一份相同载荷，判据与切换顺序是同一套代码；服务端把结果经同步值下发**交付规格本身**（不是池内下标），客户端以它收口，收到时池可能还没建好，因此先暂存、建池后再落地。
- **增量只发变化，挂入前补全量**：`packDirty()` 不会发出载入后从未变动的初值。`ObjectManager#sendClientActivation` 在发挂入通知前通过 `SubsystemController#snapshotSyncedValues` 采集全量值。客户端先登记载具和子零件 ID，再处理补发；重挂复用已登记副本。
- **发送单元是控制器的一轮批次**：`SubsystemSyncPayload` 的头部只有装配体身份，条目按 `(子零件 ID, 声明序序号)` 寻址。服务端在两趟收尾（全部 `onPostTick`）之后由 `SubsystemController#flushSync(UUID)` 统一采样并一次发出——`AbstractSubsystem#packDirtyValues()` 只取脏值，发送由控制器统一负责，因此靠后的收尾写进的值同样进入本轮批次。客户端把条目按 `(子零件 ID, 序号, 数据项 ID)` 并入 `SyncValueBuffer`（同一字段后到覆盖先到，条目数上界是本装配体已定义的同步字段总数），通常由 `postTick()` 开头按宿主聚合后每个子系统 `assignValues` 一次，载具挂入前也会先落地缓冲值：不会在业务模拟中途被逐项写入，也不会因为网络积压而堆积内存。同步值是**值表而不是事件流**，所以头部不携带代次、批次序号、采样步或 `full` 标记——全量补推与变化广播是同一种包，差别只在覆盖的字段多少；跨批次合并安全的前提是"服务端采样与发送成对发生"加"连接内有序"，后到的批次一定采样更晚。这条前提由 `SyncBoundaryGameTest` 的"全量键集覆盖增量键集"与"同字段末值生效"两条用例固定。
- **全量补推不得改动同步状态**：快照取自 `AbstractSubsystem.forEachSyncedValue()`（只读遍历 `SynchedEntityData.itemsById`，该字段由 `META-INF/accesstransformer.cfg` 放宽为 public），只给此次挂入的接收方发送（补发给单个玩家，或广播给同维度玩家）。不得改用 `SynchedEntityData.set(..., force=true)` 强制标脏：那会把脏标记留给下一次 `packDirty()`，让维度内其他玩家收到无谓的包。
- **自定义同步数据序列化器**：注册在 `MMEntityDataSerializers`（NeoForge 的 `ENTITY_DATA_SERIALIZERS` 注册表，线号为 `256 + 注册表内 id`）。`SynchedEntityData.defineId` 在子系统静态初始化里执行，因此注册文件必须持有序列化器**实例**、注册时交出同一实例，不能从 `DeferredHolder` 取。装填作业的两支样本走的就是这条路（`optional_reload_job_spec`，值为 `Optional<ReloadJobSpec>`；`optional_reload_job_progress`，值为 `Optional<ReloadJobProgress>`；`reload_job_results`，值为 `ReloadJobResults`）。
- **动力链插桩**：`PowertrainTrace` 默认关闭，`/mm debug powertrainlog start|stop`（权限级 4）切换，开关是进程内的静态量，单人游戏一条命令同时打开两端。记录形如 `[PDBG][S|C][step=<物理步>][<节点>] 字段=值`，节点是 `motor`／`transmission`／`wheel`；步号取各子系统自己的 `physicsTickCount`，同一端相邻节点的记录因此能按步号对齐（一秒内上百步，时间戳分辨不出来）。高频节点按 `stride` 抽步：电动机每步都记，传动与轮驱动每 5 步一条。只描述事实、不参与判定，关闭时整条调用只多一次 volatile 读。字段口径：电动机 `in rot/thr/tqmax/tqeng/damp/net` 与 `out rot/power`；传动 `in p/w/lock/nfb/ratios`、`push=lock|open n p_each w_out`，无输出时写 `push=empty reason=…`；轮驱动 `sig/p/w/tq_raw/tq_clamp/brake/hbrake/tq_out/roll/support/maxf/maxw`，能出力的那一档再记一条 `drive inv_i/target/capped`。判"轮上为什么没有力"看 `tq_out` 与 `roll` 两个数：扭矩被钳、刹车吃满、目标轴速为零分别落在不同的字段上。
- **武器链路插桩**：`WeaponTrace` 默认关闭，`/mm debug weaponlog start|stop`（权限级 4）切换。打开后每条记录形如 `[WDBG][S|C][t=<游戏时间>] 事件 字段=值`，端别与游戏时间由 `WeaponTrace.log` 补齐，事件文本由调用点给出。覆盖的事件：开火 `fire-begin`／`fire-shot`（`ammo=` 记这一发实际打出的弹种，`n>1` 时只记第一发）／`fire-end`／`projectile`，路由 `route`，装填 `reload-start`／`reload-stage`／`reload-retime`／`reload-pause`／`reload-stall`／`reload-deliver`／`belt-release`／`belt-replace`／`reload-end`，客户端镜像 `reload-mirror`／`reload-mirror-skip`／`reload-mirror-stale`／`reload-mirror-stage`／`reload-rekey`／`reload-progress-mismatch`／`reload-retract`／`reload-local-deliver`／`reload-terminal-deliver`／`reload-result`／`sync-belt`／`sync-chamber`（`keep=local` 表示这条样本表达的是本端在途的那几发，按投影留在本端；`sync-belt` 的 `bound=` 是这一次比对的在途上界，`local=`／`synced=` 是两份余量读数，`head=` 是两端各自算出的下一发弹种，`rech=` 是各自回充的零碎进度与延迟 tick——头部弹种由余量按模式取模推出，而回充会在射击之外改余量、两端的回充又各由本端推进，因此`head=` 不同就意味着两份余量不同，而余量不同不一定换型（差额正好是模式总发数的整数倍时头部弹种不变），"下一发是哪一型"直接看 `head=`），客户端表现 `fx-fire`，以及武器控制器的扳机门 `trigger-down`／`trigger-up`／`trigger-aim`／`trigger-noaim`、控制输入的释放 `input-clear`（只记被丢弃的非空频道）。开关是进程内的静态量：单人游戏里客户端与服务端同进程，一条命令同时打开两端；专用服务器接独立客户端时，每一侧各自打开。关闭时不写日志，逐发路径上只多一次 volatile 读。
- **关节与锁扣的力诊断**：门、盖一类动画关节的力来源只有两处——连接点的弹簧/阻尼与 `joint_driver` 写的伺服。执行器在片段走完后是否松手由片段的 `loop` 决定（`ONCE` 松手，保持末帧与循环持续给目标），见 `JointTargetSampler#hasDriveTarget`；锁扣的吸力由型号的 `max_capture_force` 决定，为 0 时不施加任何力。

## 反模式

- **严禁绕过 AbstractSubsystem 生命周期**：始终在 tick/prePhysicsTick/postPhysicsTick 中调用 super。
- **严禁忽略 `coupleTorque` 禁用**：MotorSubsystem 硬编码为 0（振荡问题）。未修复根因前不得重新启用。
- **严禁子系统缺少 static_attr**：每个子系统类型都需要对应的 JSON 加载用静态属性类。
- **严禁直接改 `allSubsystems`**：它是控制器持有的 volatile 只读有序快照，成员变化只能经 `addSubsystems`／`removeSubsystems`／`discardUninitialized` 这些统一发布点整份替换。遍历方拿到的是调用时刻那一份，因此在遍历中新增或删除成员不会生效，也不会看到发布到一半的集合。
