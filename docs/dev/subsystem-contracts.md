# 子系统专题契约与插桩参考

> 对应源码目录：`src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/`。全局继承层级、类型登记、同步底线与反模式见同目录 [AGENTS.md](../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/AGENTS.md)。

## 一、核心类分组索引

- **基类与控制**：`AbstractSubsystem`、`AbstractControllableSubsystem`、`BasicSubsystem`、`SubsystemController`、`attr/{SubsystemKinds,SubsystemCodecs,WorkingState,static_attr/,dynamic_attr/}`
- **接口**：`ISubsystemHost`、`IAmmoConsumer`、`IAmmoSupplier`、`IAmmoTransporter`、`ITorqueProvider`、`ITargetLockHost`
- **动力与传动**：`EngineSubsystem`、`MotorSubsystem`（`coupleTorque=0`）、`GearboxSubsystem`、`TransmissionSubsystem`、`BatterySubsystem`（未登记）
- **驱动与执行**：`WheelDriverSubsystem`、`TrackDriverSubsystem`、`JointDriverSubsystem`、`TurretDriverSubsystem`
- **控制与观瞄**：`CarControllerSubsystem`、`TrackControllerSubsystem`、`MotorbikeControllerSubsystem`、`WeaponControllerSubsystem`、`SeatSubsystem`、`CameraSubsystem`、`SightSubsystem`、`TargetLock`、`TargetLockSensor`
- **武器与供弹**：`LauncherSubsystem`、`LauncherAmmo`、`LauncherFeed`、`LauncherEffects`、`LauncherRecoil`、`WeaponEvent`、`ReloadJob`、`AmmoRef`、`AmmoPath`、`ReloadCrewSelection`、`LoaderRoster`、`ReloadSoundMarkers`、`AmmoLoaderSubsystem`、`RegenAmmoRackSubsystem`、`AmmoRackSubsystem`、`WarheadSubsystem`
- **功能与防护**：`ItemStorageSubsystem`、`ItemDisplaySubsystem`、`LightingSubsystem`、`ReactiveArmorSubsystem`、`ScriptableSubsystem`（未登记）
- **注意**：`SignalConvertSubsystem` 未登记为类型（`codec()` 返回 `null`），内容包不可引用。

## 二、表现读数（`readPresentationValue(field)`）

子系统按精确小写字段名公开只读数值，由 `getPresentationValue`（缺样本折 0.0）与 `hasPresentationValue` 包装供 MoLang `local.subsystem_value` / `local.has_subsystem_value` 调用。**实现只许读并发安全快照或同步值，不得发信号**（物理线程也可求值）。字段词表与 `content-check.gradle` 第 19 条同步维护：

- **车控**（`AbstractGroundControllerSubsystem` 物理步末冻结 `ControlSample`）：`steering`、`throttle`、`brake`、`speed`（车身纵向格/秒，前正后负，离座后按物理步递减至停）。
- **动力源**（引擎与电动机统一字段）：`rpm`（同步转速折算绝对值 RPM）、`load`（物理步实际油门开度 `[0,1]`，与 FMOD `load` 同源）。
- **变速箱**：`gear`（负倒挡/0 空挡/正前进挡，由 `gearNames` 派生而非 `ratios` 下标；比率 0 的空挡由 `isDrivelineEngaged()` 断开动力通路并令自动换挡按方向回最低挡）、`clutch`（`1`/`0`，与 `clutch_outputs` 同源同向）。
- **状态位**：锁扣 `coupled`、座位 `occupied`、发射器 `ready`（轮射 `fireReady`）、弹头 `armed` / `latched` / `fuse`（无倒计时缺读数）、再生弹药架 `ammo` / `regen_progress`（空闲为 `0`）。换装状态 `swapping` 不进词表。

## 三、被毁粒子、爆反与关节/锁扣力

- **被毁粒子**：型号顶层 `"particles": { "on_destroyed": [...] }`（最多 4 条），由 `AbstractSubsystemAttr#getDestroyedParticles()` 读取，在 `DATA_DESTROYED_ID` 摧毁边沿触发。喷发窗口由粒子 JSON `spawn_rate` 配合 `variable.emitter_age` 控制，`active_time` 须晚于「窗口 + 最大粒子寿命」。发射器绑在保留定位器 `AbstractSubsystem#HITBOX_CENTER_LOCATOR`（`hitbox_center`，基类默认交出命中箱世界中心；覆写 `getLocatorTransform` 的子类须将未知定位器名委托 `super`）。修复至 `RECOVERY_RATIO` 或拆离时软停。
- **反应装甲样例**：`machine_max:reactive_armor_brick` + 材质 `machine_max:reactive_armor`（及美系 `arat_ii_tile` / `arat_ii`）：`onHit` 判进砖穿深达到 `trigger_penetration` 即失效，材质 `decay_rha == rha` 保持等效厚度恒定，零件侧每砖配带 `condition` 与 `subsystem` 的命中箱。
- **关节与锁扣力**：门/盖类动画关节的力只来自连接点弹簧/阻尼与 `joint_driver` 伺服；动画片段结束后是否松手取决于 `loop`（`ONCE` 松手，见 `JointTargetSampler#hasDriveTarget`）；锁扣吸力由 `max_capture_force` 决定（为 0 时不施力）。

## 四、武器、火控、供弹与弹头契约

- **开火频道与复合信号**：发射器 `control_inputs` 按 `weapon.<class>` / `weapon.<class>.<model>` 命名（列表顺序即优先级）；武器控制器 `control_outputs` 采用分裂频道（分离 `weapon_control` 瞄准与开火频道）。主/副武器控制走 `SignalPins.AIM_FIRE`（携带 `AimInputSignal`，`view_targets` 恒发 `firing=false`）；切弹经事件车道 `SignalPins.AMMO_SELECT` 去重投递并受 `AIM_FIRE` 归属门控保护。
- **炮塔随动**：每组生效期间必须有一台火控收到该组瞄准（基础组常驻或 `view_targets` 补投 `firing=false`）；**一台驱动同一时刻只由一台火控驱动**（驱动线不做仲裁）。
- **主线程顺序与轮射**：`SubsystemController.tick` 在成员更新后按「显式选弹 → 逐管准备 → 所有站 `prepareAim` → 所有站 `scheduleFire` → 所有管 `tickFiring` → 采样库存」执行。武器站按「越级量降序 → 频道档位降序 → 发送者稳定序」仲裁唯一来源，只合并同来源/代次/意图的扳机；物理线程消费冻结的 `FireCommand`（含射手、站、执行点与获准位姿）。轮射由 `RippleSequence` 按整组装配下标轮转，成功扣弹才消耗机会并启动 `ripple_interval`。
- **目录、作业与显示**：按不可变 `AmmoBeltSpec` 分组，以 `AmmoRef`（`subPartId` + 子系统声明序）指认代表架。`LauncherFeed` 受理并由人员/机械槽/预留共享同一 `ReloadJob`（按对象身份释放）；每刻最多推进一个正时长阶段，零时长即刻交付；存档仅保存实际库存，读档重新受理。`LauncherAmmo.State` 下发绝对余量/膛内/待发弹种，客户端不维护预留或人员认领。`SubsystemSyncPayload` 每批次合并状态末值并按序消费 `WeaponEvent`，全量落地不重放历史事件。
- **殉爆归属**：统一取 `AbstractSubsystem#getCookoffDamageEvent()`（`LauncherSubsystem` 读炮闩模块，弹药架读基类 `lastDamageEvent`）的 causing entity（`getLastDamageAttacker()`），不另存攻击者字段。
- **弹头双引脚**：`WarheadSubsystem` 声明 `SignalPins.ARMED`（`Boolean` 值引脚，同步键 `DATA_ARMED_ID`，NBT 键 `armed`，默认 `default_armed = true`，全来源 `EmptySignal` 时保持现状）与 `SignalPins.DETONATE`（`Void` 事件引脚）；碰撞引信、信号引爆与 `onInteract` 均受 `isArmed()` 门控，已锁存倒计时不因重新上保险取消。

## 五、视点发现、目标获取与锁定

- **视点双来源**：座位静态 `camera_discovery_targets` 与活动武器控制器同名字段均经 `AbstractSubsystem#resolveViewpoints` 只读解析，合成 `getViewCandidates()`（静态在前，活动控制器在后；独立观察镜归车长座位静态声明，随武器存亡的镜归火控声明）。`findActiveWeaponViewpoint()` 供炮镜快捷键使用，不读 `allow_cycle`。
- **目标获取能力（`ViewpointTargeting`）**：`camera` / `sight` / `seat` 静态属性可选 `targeting` 块（`SeatSubsystemAttr` 安装级可覆盖）；缺省为纯观察，不自动补能力。块存在时 `search_range` 必填且有限为正；`identify_range` / `lock_range` 各自可选且不超过 `search_range`；`night_vision` ∈ `[0, 1]`（缺省 0）；`reference_silhouette_area` 缺省 `2.0`。尺寸由 `Target#visualExtent(Vec3)` 与 `TargetAcquisition` 计算，照明由 `TargetLighting` 采样七点世界光 + 登记灯具（`LightingSubsystem#snapshotLamp` 仅读权威状态）+ 自发光。座位按客户端 `activeCamera` / 服务端最近 `ViewInputPayload` 选定获取源。
- **目标锁定（`ITargetLockHost` / `TargetLock`）**：座椅或控制中枢各持唯一 `TargetLock`；`TargetLockSensor` 客户端求值、服务端按身份复核并冻结距离；切换视点保留有效锁定。宿主主线程 `onTick` 调 `targetLock().tick()`，服务端经 `onTargetLockChanged` 同步可空身份；WC 默认手瞄，开启 `track_locked_target` 时按锁定点驱动机构；停用/离座/拆卸须**先清输入再清锁**。

## 六、AI 驾驶与调试插桩

- **`basic_ai` 驾驶块**：型号是否含 `drive` 块（`cornering_margin` / `braking_margin` / `chase_speed`）是驾驶与追击唯一准入；`PursuitDriver` 每 0.5 s 重画直追线经 `AutoDriver#retarget` 接入，走 `autopilot_move` 频道（席位有人时让位），`/mm autodrive` 优先并清追击。车控 `min_steering_radius` 与 `lateral_acceleration` 成对标定（`R(v) = max(v²/a, minR)`），小型车体须单配车控定义。
- **动力链插桩（`PowertrainTrace`）**：`/mm debug powertrainlog start|stop`（权限 4），格式 `[PDBG][S|C][step=<物理步>][motor|transmission|wheel] 字段=值`（电动机每步记，传动/轮驱动每 5 步抽样），关闭仅一次 volatile 读；排查无出力看轮驱动 `tq_out` 与 `roll`。
- **武器链路插桩（`WeaponTrace`）**：`/mm debug weaponlog start|stop`（权限 4），格式 `[WDBG][S|C][t=<游戏时间>] 事件 字段=值`，覆盖开火（`fire-*`/`projectile`）、路由（`route`）、装填（`reload-*`/`belt-*`）、客户端镜像（`reload-mirror*`/`sync-belt`/`sync-chamber`，下一发弹种直接看 `head=`）、表现（`fx-fire`）与扳机门/清输入（`trigger-*`/`input-clear`）。
