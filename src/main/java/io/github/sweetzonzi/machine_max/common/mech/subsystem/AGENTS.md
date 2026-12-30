# subsystem/ — 子系统实现

**范围**: 已登记的子系统类型（另有 2 个开发中未登记类型、1 个未登记占位）、属性体系、基类层级。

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
│   ├── SubsystemKinds.java             # 类型登记表：内建类型、下游登记入口、封表
│   ├── SubsystemCodecs.java            # 安装属性与静态属性的分派 Codec
│   ├── WorkingState.java               # 工作状态枚举
│   ├── static_attr/                    # 型号 JSON 驱动静态属性（每个已登记类型一份）
│   └── dynamic_attr/                   # 运行时动态属性（与静态属性一一配对）
│
├── 动力与传动
│   ├── EngineSubsystem.java            # 内燃机，RPM 扭矩曲线
│   ├── MotorSubsystem.java             # 电动机（coupleTorque=0，暂禁用）
│   ├── ThrusterSubsystem.java          # 单台固定轴推进器的控制、持久化与事件交接
│   ├── ThrusterCycle.java              # 固定曲线、开度积分与功率需求
│   ├── ThrusterInputs.java             # 按来源和频道仲裁，直接命令只在本步有效
│   ├── ThrusterMount.java              # 轴向、力臂与施力预检
│   ├── ThrusterForces.java             # 按物理连通分量合并交付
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
│   ├── LauncherSubsystem.java          # 逐发提交、瞄准和物理出膛
│   ├── LauncherAmmo.java               # 库存和显示值编码
│   ├── LauncherFeed.java               # 选弹、受理、推进与收尾
│   ├── LauncherEffects.java            # 客户端确认表现
│   ├── WeaponEvent.java                # 有序开火段和装填声音标记
│   ├── ReloadJob.java                  # 服务端作业实例、阶段和资源归属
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
│   ├── ItemDisplaySubsystem.java       # 物品展示，单槽整叠交换和定位器展示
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
| 修复发射器 | `LauncherSubsystem.java`、`LauncherFeed.java`、`LauncherAmmo.java`、`LauncherEffects.java`、`LauncherRecoil.java` | 扣弹与出膛、选路与作业、库存、客户端声光、逻辑后坐 |
| 修复装弹机（机械运输者） | `AmmoLoaderSubsystem.java` | 执行资源、放行条件与人工准备段；计时与交付不在这里 |
| 修复人力直取 | `LoaderRoster.java`、`LauncherFeed.java` | 发射器型号的 `human_reload_time`、`loader_*` 座位与人员占用 |
| 修复弹药架（提供者） | `RegenAmmoRackSubsystem.java` | 库存、预留、交付与再生、库存殉爆 |
| 新增静态属性 | `attr/static_attr/` | JSON 编解码，按类型定义 |
| 新增动态属性 | `attr/dynamic_attr/` | 运行时可变状态 |

## 约定

- **类型登记在模组初始化期，内容包装载开始时封表**：一条 `SubsystemKinds.Kind` 同时给出该类型的安装属性 Codec 与静态属性 Codec，两侧配对由登记项本身保证。内建类型登记随 `SubsystemKinds` 类初始化完成；下游在自己的模组初始化阶段调用 `SubsystemKinds.register(id, new SubsystemKinds.Kind(安装Codec, 静态Codec))`。`SubsystemModule.onStart` 首次执行时封表，此后的登记抛异常。遗留类型 ID `machine_max:track_drive` 只作解码别名解析到规范登记 `machine_max:track_driver`，编码与 `nameOf` 始终给出规范 ID。
- **开发中的类型不登记**：`scriptable`、`battery` 的字段契约仍在定稿（属性类标 `@ApiStatus.Experimental`），`SubsystemKinds` 里对应的 `register` 被注释掉，解码按「未知类型」拒绝；schema 也不提供这两个类型。契约定稿后取消注释即可，两侧 Codec 与登记结构不用改。
- **类型身份由登记项派生**：`getType()` 是基类的 final 方法，按 `codec()` 的实例身份反查登记 ID；具体属性类只声明自己的 `CODEC` 单例与 `createSubsystem` 工厂，不声明类型常量、也不覆写 `getType`。型号绑定比较两侧派生 ID 的值，发生在安装属性的解码构造器里（`getStaticAttr`）。
- **继承链**：`AbstractSubsystem` → `AbstractControllableSubsystem` → 具体类型。
- **信号 I/O**：全部实现 `ISignalReceiver`/`ISignalSender`。输入槽表为 `ConcurrentMap<SignalSlotKey, SignalChannel>`，按 `(channel, pinId)` 分槽；子系统通过 `getSignalPins()` 声明接受的功能引脚，寻址名由 `getSignalAddress()` 提供（子系统名），保留目标名 `"local"` = Part、`"global"` = 装配体。反馈输出（`*_outputs`）经 `SignalPins.STORAGE` 写入总线键值存储（供 MoLang 读取），业务控制输入输出按对应业务 `SignalPin` 投递。两个总线的 `acceptAllRoutingInput` 与 `acceptsPin` 均为 true：经连接器到达 `global`/`local` 的任意频道与业务引脚由总线按订阅者自己的接受频道与引脚声明分发。
- **能不能被点：`isInteractable()`**：默认 `false`——能被玩家交互是一种能力声明，只有提供可直接使用功能的类型才覆写（座位：`!occupied && isActive()`；储物与物品展示：`isActive()`）。交互区靠它决定提示该不该亮，点击的最终裁决仍是 `onInteract` 的 `SignalResult`：一扇门通往多个座位时，被占的座位由 `FAIL` 让位、由交互区继续试下一个。实现里只许读两端同步值（客户端每 tick 会问一次），不得做服务端独有的写操作。
- **表现读数：`readPresentationValue(field)`**：子系统按精确小写字段名公开只读数值，`getPresentationValue` 把缺样本折成 `0.0`、`hasPresentationValue` 区分「零」与「没读数」。两个 `final` 包装器供 MoLang `local.subsystem_value` / `local.has_subsystem_value` 调用，因此实现只许读并发安全的快照或同步值、不得发送信号。车控四项（`steering`/`throttle`/`brake`/`speed`）由 `AbstractGroundControllerSubsystem` 在物理步末冻结成一份 `ControlSample` 整体发布——主线程的交互区门控表达式与物理线程的骨骼动画读同一份样本，不分别读 `actualSteering` 等可变字段。`speed` 是车身纵向速度（格/秒，正为前进、负为倒车），与 `vehicle_speed` 频道同源同号；它与前两项的归零口径不同：不随驾驶输入归零，离座后仍按物理步递减到停。引擎与电动机公开同一个 `rpm`（本端已有同步转速换算成每分钟转数后取绝对值，倒拖与反转都给正数）与同一个 `load`（本步实际施加的油门开度，`[0,1]`，物理线程每步发布快照，与 FMOD 工况音的 `load` 参数同源），作者不必为两种动力源记两套字段名。变速箱公开 `gear`：负数倒挡、`0` 空挡、正数前进挡，序号由 `gearNames` 派生，与频道发出的档位名指同一个位置，不是 `ratios` 的下标；比率 `0` 的挡位是空挡，选得到也读得出，但动力通路在那断开——`isPowerPathConnected` 与 `distributePower` 走同一个 `isDrivelineEngaged()` 判定，动力源按踩下离合器处理（拿不到反馈、自由升速），下游收到空功率；自动换挡遇到当前比率为 0 时不拿发动机转速折算输出轴转速，按方向回到最低挡。字段词表同时写在 `content-check.gradle` 第 19 条里，新增公开字段时两处一起改。状态位读数是同一套契约的另一半：变速箱 `clutch`（接合量 `1`/`0`，含换挡窗口与自动换挡，与 `clutch_outputs` 频道同源同向）、锁扣 `coupled`、座位 `occupied`、发射器 `ready`（读的就是轮射挑管的 `fireReady` 那一位）、弹头 `armed`（保险状态 `1`/`0`，与 `DATA_ARMED_ID`、`SignalPins.ARMED` 同义）、`latched`（引信锁存状态 `1`/`0`，对应 `isLatched()`）与 `fuse`（剩余 tick，无倒计时时缺读数）、再生弹药架 `ammo`（权威同步库存）与 `regen_progress`（再生/回充进度，空闲为 `0`，与显示层的 `getRegenProgress()` 在空闲相位不同）。这些字段只读同步值或只读 volatile 快照，因此物理线程也能求值；换装状态 `swapping` 不进词表——它要摸本管逐 tick 变动的弹药内容。
- **被毁粒子写在型号顶层 `particles` 块**：`"particles": { "on_destroyed": ["machine_max:burning_smoke"] }`（最多 4 条，空数组表示不喷）让子系统被摧毁后持续喷烟，读它的是 `AbstractSubsystemAttr#getDestroyedParticles()`，触发点是同步数据的摧毁边沿（`onSyncedDataUpdated(DATA_DESTROYED_ID)`）。喷多久由粒子定义自己的喷发窗口承载（`spawn_rate` 里按 `variable.emitter_age` 收口，第一方燃烧烟喷 300 s），型号配置里没有时长字段；`emitter_lifetime_once.active_time` 只负责回收实例（第一方 306 s = 300 s 窗口 + 5 s 最大粒子寿命 + 1 s 余量），它到期会把发射器连同在场粒子一起删掉，因此必须晚于「窗口 + 最大粒子寿命」，而"停止出生"只能由 `spawn_rate` 归零表达。修复到恢复门槛（`RECOVERY_RATIO`）或子系统随宿主拆离时软停，已经出生的粒子按各自寿命散完。发射器绑在子系统自己身上、定位器名用保留值 `AbstractSubsystem#HITBOX_CENTER_LOCATOR`（`hitbox_center`）：基类的 `getLocatorTransform` 每 tick 交出本子系统命中箱的世界中心（多块取平均，没有命中箱时取宿主呈现位置），因此内容包不必为喷烟点配 locator。发射器朝向固定为世界轴，粒子定义不声明 `emitter_local_space` 时粒子存世界坐标——车开走时旧烟留在原地、新烟跟着命中箱走。真正提供定位器的类型（发射器）覆写 `getLocatorTransform` 时要把不认识的名字交回 `super`，否则这些型号的被毁烟找不到发射点。
- **武器开火控制频道命名**：发射器 `control_inputs` 遵循「类型 + 可选型号」——基础频道 `weapon.<class>`（如 `weapon.mg` 机枪、`weapon.autocannon` 机关炮、`weapon.gun` 直射火炮），可选型号频道 `weapon.<class>.<model>`（如 `weapon.autocannon.2a42`），用于专用火控计算机；列表顺序即优先级。主/副武器角色由座位控制组 `mainWeaponTargets`/`secondaryWeaponTargets` 布线决定，不在频道名中体现。weapon_controller 的 `control_outputs` 采用「分裂频道」：保留 turret_driver 瞄准频道，另加类型开火频道（避免和炮塔瞄准绑定耦合）。
- **控制频道承载一条复合信号与事件切弹**：主/副武器控制信号分别发到控制组 `main_weapon_targets`/`secondary_weapon_targets` 声明的频道（岗位频道 `crew_<岗位>_control` 与 `crew_<岗位>_secondary_control`，设备频道再加设备词），在 `SignalPins.AIM_FIRE` 引脚上携带 `AimInputSignal`（含原始瞄准点、相对角、模式、可空目标、扳机位与越级量）。扳机位由表决定：`view_targets` 投递 `firing=false`（CITV 这类只瞄设备据此永不发火），主武器表取主扳机，副武器表取副扳机。座位每 tick 投递一次，另在扳机状态变化时补发；首个瞄准到达之前按下扳机只记状态，由第一帧瞄准随那次投递带出。弹种切换指令（`NEXT_AMMO_TYPE`/`PREV_AMMO_TYPE`/`SELECT_AMMO_TYPE_*`）在事件车道经 `SignalPins.AMMO_SELECT` 沿各活动主武器控制器的到达频道去重投递（附带该频道越级量），不占用 `AIM_FIRE` 值槽，且在武器控制器侧受 `AIM_FIRE` 归属门控保护。
- **弹头保险与双引脚控制**：`WarheadSubsystem` 声明 `SignalPins.ARMED`（`Boolean` 值引脚）与 `SignalPins.DETONATE`（`Void` 事件引脚）；保险状态经 `DATA_ARMED_ID` 双端同步并持久化为 NBT 键 `armed`（缺省取静态属性 `default_armed`，默认 `true`）。全部 `ARMED` 来源释放为 `EmptySignal` 时保持当前保险状态。碰撞引信、信号 `DETONATE` 与交互区 `onInteract` 均受 `isArmed()` 门控，`isInteractable()` 为 `isActive() && isArmed() && !isLatched()`；已锁存的倒计时不因重新上保险取消。
- **炮塔随动由该组喂到的那台火控负责**：机构只由收到控制信号的那台武器控制器驱动——它把瞄准点按各驱动器自己的枢轴与参考体换算成 `RotationSignal`，写进 `control_outputs` 声明的 `weapon_control`。切到另一个武器组后上一台收不到信号，随即把机构输入槽写成空信号，方向机与高低机锁在当时的角上。因此**每一组生效期间都要有一台火控收到该组的瞄准**，否则那一组的瞄准带不动炮塔、只能按原角度看，实机表现是"切到这个组以后方向机不动了"。两种写法：基础组直接声明那台火控的输入频道（基础组频道不随切组撤回，M1A2 的炮长每一组都在驱动炮塔）；或在该组的 `view_targets` 里补投一条只瞄信号（K17 的导弹组把 `crew_gunner_control` 以 `firing=false` 投给主炮火控，炮塔跟着瞄准点走、机关炮不响）。**一台驱动同一时刻只由一台火控驱动**——驱动线不做排序（见 `signal/AGENTS.md`），两台同时投递时选中谁是未定义的。`weapon_control` 的目标按拓扑写：整座炮塔只有一台火控时写 `global`，只驱动本零件内的机构时写 `local`，要钉死范围时点名具体子系统（M1A2 的主炮火控点名方向机与高低机两台）。
- **瞄准权与扳机位**：主线程在 `SubsystemController.tick` 的成员更新结束后，按所有站 `prepareAim`、所有站 `scheduleFire`、所有管 `tickFiring` 的顺序执行。武器站按越级量降序、`control_inputs` 频道档位降序和发送者稳定身份升序选唯一来源。只合并同来源、代次和意图的已按下扳机。各管独立仲裁胜出的站。物理线程只消费已发布的跟瞄指令与已扣弹的队列，按步推进伺服、转向和后坐并发布实测位姿。
- **开火归属**：服务端主线程优先取胜出输入的有效操作者，无人操控时使用载具代理。每发扣弹时冻结 `FireCommand` 的射手、武器站、执行点和本发获准位姿。物理出膛使用该发绑定的归属。
- **basic_ai 的驾驶块是驾驶与追击的唯一准入**：`drive` 块同时决定“能不能开”与“开多快”（`cornering_margin`、`braking_margin`、`chase_speed`）。没写这一块的型号只瞄准开火；写了就自己把车开到交战门里侧再停。驾驶与瞄准是两条独立循环：没有目标时车停着、炮照打。追击按 `common/control/drive/PursuitDriver` 的直追线接近（每 0.5 s 重画一次，换参考走 `AutoDriver#retarget` 而不重启跟踪器），进到交战门里侧减去容差（交战门的 10%，夹在 2~10 格且不超过一半）就刹停；目标再跑出交战门才重新起步。命令侧装的参考优先于追击，`/mm autodrive` 装参考时清空追击状态。驾驶输入走 `autopilot_move`，席位有人时整段让位。车实际转多紧由车控型号的 `min_steering_radius` 与 `lateral_acceleration` 决定，两者成对定：半径给低速段定下限，侧向加速度给全速段封顶满舵需求（`R(v) = max(v²/a, minR)`），只压半径会把满舵的侧向加速度需求推到轮胎给不出的量级。车体小的型号要单独一份车控定义（MUTE-7 是 `mute_steel:mute_7_car_controller`，2.0 格 / 20 m/s²），共享的 `machine_max:default_car_controller` 按公路轿车量级写。
- **轮射把机会给能打的管**：主线程在装填后按整组装配下标轮转，从游标开始挑选第一根归本控制器、通过总偏角判定且有待发弹的管。成功提交首发时，`RippleSequence` 移动游标并开始 `ripple_interval`，按 20 游戏刻/秒计时并保留不足一刻的余量。未扣弹时不消耗机会。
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
- **武器主线程顺序**　所有子系统先完成输入。服务端依次提交显式选弹、逐管准备、武器站统一声明瞄准、选管调度、扣弹提交，最后采样库存。客户端只保持瞄准和显示，不回放输入扣弹、认领或交付。宿主在 SubsystemController.tick() 返回后读取本站 getCommittedShotsThisTick()，物理队列只负责后续真实出膛。
- **目录与目标**　以不可变的 AmmoBeltSpec 分组，使用 AmmoRef 的子零件号和子系统声明序号指认代表架。管保留自己的目标，切换站、槽或乘员都不重选。显式命令同站取最后一次合法值，跨站按优先级、管上频道序和发送者稳定序裁决。等资源时可以打存量，整链换装受理后才锁枪。
- **服务端作业**　LauncherFeed 按实际路径受理，人员、机械槽和预留都持有同一 ReloadJob，只按对象身份释放。人工完成释放人员，等机械槽时维持 100%。每刻最多推进一个正时长阶段。每次成功扣弹后可再尝试一次受理，零时长立即交付。存盘只保留实际库存，读档重新受理。
- **清输入分两档**：`AbstractControllableSubsystem#clearInputSignals` 把控制组的全部输出频道置空、丢弃两路扳机状态与缓存的瞄准（离座、切组、失活、摧毁、装机变化、视点设备失效）；`#clearViewSignals` 只清记录中的视点身份、缓存的瞄准与视点频道，扳机与油门保持（换视点、换主武器控制器）。后者专供客户端相机路径：那两种时刻扳机与油门仍按着，用全清会导致客户端无法观察到仍按下的输入，直到下次按键边沿才能恢复。确认开火表现独立于输入。视点频道上的复合信号同样只有下一次瞄准投递才回来，而瞄准每 tick 都投，所以那一档只丢一帧。
- **供弹显示**　LauncherAmmo.State 下发绝对余量、膛内和实际待发弹种，Display 只在规格或引用变化时刷新。HUD 用参考管 readyRound() 读实际弹种。ReloadJobProgress 是可空的进度样本，暂停冻结，显示到顶不交付。实存与可分配数都由服务端架采样，客户端不维护预留表或乘员认领。
- **增量只发变化，挂入前补全量**：`packDirty()` 不会发出载入后从未变动的初值。`ObjectManager#sendClientActivation` 在发挂入通知前通过 `SubsystemController#snapshotSyncedValues` 采集全量值。客户端先登记载具和子零件 ID，再处理补发；重挂复用已登记副本。
- **推进器**　权威宿主在控制器运行前调用 `beginPhysicsStep(owner, dt)`，在求解前回调的 finally 中调用 `endPhysicsStep()`。控制器按 `getThrusters()` 的安装序发令，`tryIgnite()` 预检整付，`setThrottleForStep` 的显式零也覆盖来源油门。普通设备发信号后统一报功率，电网结算一次，再交付冲量。动画只读取 `thrust`、`load`、`igniting`。
- **批次**　SubsystemSyncPayload 在每次业务结算后发送变化值、有序的 WeaponEvent 和独立的 IgnitionEvent。点火按每台设备全量基线之后的序号消费，先处理事件再推进到本批末值。SyncValueBuffer 只合并状态末值，逐发与声音事件在整批校验后按序消费。全量标记单独落地并恢复持续声，不重放历史事件。
- **全量补推不得改动同步状态**：快照取自 `AbstractSubsystem.forEachSyncedValue()`（只读遍历 `SynchedEntityData.itemsById`，该字段由 `META-INF/accesstransformer.cfg` 放宽为 public），只给此次挂入的接收方发送（补发给单个玩家，或广播给同维度玩家）。不得改用 `SynchedEntityData.set(..., force=true)` 强制标脏：那会把脏标记留给下一次 `packDirty()`，让维度内其他玩家收到无谓的包。
- **序列化器**　MMEntityDataSerializers 通过 NeoForge 注册，必须在 defineId 和注册时使用同一实例。弹链显示、弹药状态和装填样本分别使用 belt_display、ammo_state 和 optional_reload_job_progress。
- **动力链插桩**：`PowertrainTrace` 默认关闭，`/mm debug powertrainlog start|stop`（权限级 4）切换，开关是进程内的静态量，单人游戏一条命令同时打开两端。记录形如 `[PDBG][S|C][step=<物理步>][<节点>] 字段=值`，节点是 `motor`／`transmission`／`wheel`；步号取各子系统自己的 `physicsTickCount`，同一端相邻节点的记录因此能按步号对齐（一秒内上百步，时间戳分辨不出来）。高频节点按 `stride` 抽步：电动机每步都记，传动与轮驱动每 5 步一条。只描述事实、不参与判定，关闭时整条调用只多一次 volatile 读。字段口径：电动机 `in rot/thr/tqmax/tqeng/damp/net` 与 `out rot/power`；传动 `in p/w/lock/nfb/ratios`、`push=lock|open n p_each w_out`，无输出时写 `push=empty reason=…`；轮驱动 `sig/p/w/tq_raw/tq_clamp/brake/hbrake/tq_out/roll/support/maxf/maxw`，能出力的那一档再记一条 `drive inv_i/target/capped`。判"轮上为什么没有力"看 `tq_out` 与 `roll` 两个数：扭矩被钳、刹车吃满、目标轴速为零分别落在不同的字段上。
- **武器链路插桩**：`WeaponTrace` 默认关闭，`/mm debug weaponlog start|stop`（权限级 4）切换。打开后每条记录形如 `[WDBG][S|C][t=<游戏时间>] 事件 字段=值`，端别与游戏时间由 `WeaponTrace.log` 补齐，事件文本由调用点给出。覆盖的事件：开火 `fire-begin`／`fire-shot`（`ammo=` 记这一发实际打出的弹种，`n>1` 时只记第一发）／`fire-end`／`projectile`，路由 `route`，装填 `reload-start`／`reload-stage`／`reload-retime`／`reload-pause`／`reload-stall`／`reload-deliver`／`belt-release`／`belt-replace`／`reload-end`，客户端镜像 `reload-mirror`／`reload-mirror-skip`／`reload-mirror-stale`／`reload-mirror-stage`／`reload-rekey`／`reload-progress-mismatch`／`reload-retract`／`reload-local-deliver`／`reload-terminal-deliver`／`reload-result`／`sync-belt`／`sync-chamber`（`keep=local` 表示这条样本表达的是本端在途的那几发，按投影留在本端；`sync-belt` 的 `bound=` 是这一次比对的在途上界，`local=`／`synced=` 是两份余量读数，`head=` 是两端各自算出的下一发弹种，`rech=` 是各自回充的零碎进度与延迟 tick——头部弹种由余量按模式取模推出，而回充会在射击之外改余量、两端的回充又各由本端推进，因此`head=` 不同就意味着两份余量不同，而余量不同不一定换型（差额正好是模式总发数的整数倍时头部弹种不变），"下一发是哪一型"直接看 `head=`），客户端表现 `fx-fire`，以及武器控制器的扳机门 `trigger-down`／`trigger-up`／`trigger-aim`／`trigger-noaim`、控制输入的释放 `input-clear`（只记被丢弃的非空频道）。开关是进程内的静态量：单人游戏里客户端与服务端同进程，一条命令同时打开两端；专用服务器接独立客户端时，每一侧各自打开。关闭时不写日志，逐发路径上只多一次 volatile 读。
- **关节与锁扣的力诊断**：门、盖一类动画关节的力来源只有两处——连接点的弹簧/阻尼与 `joint_driver` 写的伺服。执行器在片段走完后是否松手由片段的 `loop` 决定（`ONCE` 松手，保持末帧与循环持续给目标），见 `JointTargetSampler#hasDriveTarget`；锁扣的吸力由型号的 `max_capture_force` 决定，为 0 时不施加任何力。

## 反模式

- **严禁绕过 AbstractSubsystem 生命周期**：始终在 tick/prePhysicsTick/postPhysicsTick 中调用 super。
- **严禁忽略 `coupleTorque` 禁用**：MotorSubsystem 硬编码为 0（振荡问题）。未修复根因前不得重新启用。
- **严禁子系统缺少 static_attr**：每个子系统类型都需要对应的 JSON 加载用静态属性类。
- **严禁直接改 `allSubsystems`**：它是控制器持有的 volatile 只读有序快照，成员变化只能经 `addSubsystems`／`removeSubsystems`／`discardUninitialized` 这些统一发布点整份替换。遍历方拿到的是调用时刻那一份，因此在遍历中新增或删除成员不会生效，也不会看到发布到一半的集合。
