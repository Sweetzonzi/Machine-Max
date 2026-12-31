# common/mech/subsystem/ — 子系统实现

**范围**：已登记子系统类型、属性体系与基类层级。完整类分组、武器/供弹/视点/锁定/表现读数/插桩日志专题契约见 [docs/dev/subsystem-contracts.md](../../../../../../../../../../docs/dev/subsystem-contracts.md)。

## 快速定位

| 任务 | 文件 | 说明 |
| --- | --- | --- |
| 新增子系统类型 | `attr/SubsystemKinds.java` | 继承 `AbstractSubsystem`，模组初始化期登记安装与静态双 Codec |
| 属性与编解码 | `attr/static_attr/`、`attr/dynamic_attr/`、`attr/SubsystemCodecs.java` | JSON 静态型号与运行时动态属性一一配对 |
| 动力与传动 | `EngineSubsystem`、`MotorSubsystem`、`GearboxSubsystem`、`TransmissionSubsystem`、`BatterySubsystem` | 扭矩/转速流、换挡与能源网格 |
| 推进器 | `ThrusterSubsystem`、`ThrusterCycle`、`ThrusterInputs`、`ThrusterMount`、`ThrusterForces` | 单台控制、曲线、输入、挂点与整机冲量合计 |
| 车辆与武器控制 | `CarControllerSubsystem`、`TrackControllerSubsystem`、`WeaponControllerSubsystem`、`SeatSubsystem` | 操纵、座位输入路由与火控 |
| 发射器与供弹 | `LauncherSubsystem`、`LauncherFeed`、`LauncherAmmo`、`AmmoLoaderSubsystem`、`RegenAmmoRackSubsystem`、`LoaderRoster` | 扣弹、选路作业、机械/人力运输与弹药架 |
| 观瞄与目标锁 | `CameraSubsystem`、`SightSubsystem`、`ITargetLockHost`、`TargetLock`、`TargetLockSensor` | 视点发现、目标获取与双端锁定 |

## 核心约定

- **类型登记与封表**：`SubsystemKinds.Kind` 配对声明安装 Codec 与静态 Codec；下游模组在初始化期调用 `SubsystemKinds.register`，`SubsystemModule.onStart` 首次执行时封表，此后登记抛异常。遗留 ID `machine_max:track_drive` 仅作解码别名映射到 `machine_max:track_driver`。开发中类型（`scriptable`、`battery`，标 `@ApiStatus.Experimental`）不登记且不提供 schema；`SignalConvertSubsystem` 未登记。
- **类型身份派生**：`getType()` 为基类 `final` 方法，按 `codec()` 实例身份反查登记 ID；具体属性类不覆写 `getType()`，型号绑定校验在安装属性解码构造器完成。
- **继承链与线程**：`AbstractSubsystem` → `AbstractControllableSubsystem` → 具体类型。`onCollideWithBlock()` 在物理线程调用，`onInteract()` 在主线程调用；NBT 持久化覆写 `saveData()`/`loadData()`。
- **信号 I/O**：输入槽按 `SignalSlotKey(channel, pinId)` 分槽；子系统经 `getSignalPins()` 声明接受引脚，`getSignalAddress()` 提供路由名；反馈输出经 `SignalPins.STORAGE` 写总线键值存储（供 MoLang 读）。
- **交互能力声明 `isInteractable()`**：默认 `false`，仅可直接交互的类型覆写（座位 `!occupied && isActive()`、储物/展示 `isActive()`、弹头 `isActive() && isArmed() && !isLatched()`）。实现**只许读双端同步值**（客户端每 tick 调用），不得做服务端写操作；点击最终裁决归 `onInteract` 返回的 `SignalResult`。
- **命中钩子两级分派**：`SubPart#settleAccumulatedDamage` 先调 `onHit`（与伤害金额无关，供爆反阈值失效等判定），金额为正再调 `onHurt`；不要在 `onHit` 中扣耐久。
- **结构变化两阶段**：`SubsystemController.onVehicleStructureChanged()` 先全体调用 `onVehicleStructurePreChanged()`（**清空拓扑缓存**），再全体调用 `onVehicleStructureChanged()`（**重新发现**），两者不得混在同一阶段。
- **操作与设备**　换视点或换主武器控制器用 `clearViewSignals()`，保留按住的扳机与油门。离座、切组、失活、摧毁和装机变化用 `clearInputSignals()` 释放直接操作。停用、离座、拆卸时**先清输入再清目标锁**。开关与滑条随宿主持有，空座或切组保持，宿主停用、损毁、拆卸或替换方案时释放。恢复输出时只发设备值，禁止重放脉冲。
- **增量同步与全量补推**：`packDirty()` 不发未变动的初值；挂入前 `ObjectManager#sendClientActivation` 经 `SubsystemController#snapshotSyncedValues` 补推全量。全量快照只读遍历 `AbstractSubsystem.forEachSyncedValue()`（`SynchedEntityData.itemsById` 经 AT 放宽），**严禁用 `SynchedEntityData.set(..., force=true)` 标脏**（会污染后续 `packDirty()`）。
- **推进器**　权威宿主在控制器运行前调用 `beginPhysicsStep(owner, dt)`，在求解前回调的 finally 中调用 `endPhysicsStep()`。控制器按 `getThrusters()` 的安装序发令，`tryIgnite()` 预检整付，`setThrottleForStep` 的显式零也覆盖来源油门。普通设备发信号后统一报功率，电网结算一次，再交付冲量。动画只读取 `thrust`、`load`、`igniting`。
- **批次**　`SubsystemSyncPayload` 携带变化字段和有序的 `WeaponEvent`。推进器用 `SynchedEntityData` 同步实际推力、固定段状态和成功点火次数。全量只恢复基线，增量以次数差触发首闪与声音。
- **序列化器实例一致**：`MMEntityDataSerializers` 经 NeoForge 注册，`defineId` 与注册必须使用同一实例（`belt_display`、`ammo_state`、`optional_reload_job_progress`）。

## 反模式

- **严禁绕过 `AbstractSubsystem` 生命周期**：覆写 `tick` / `prePhysicsTick` / `postPhysicsTick` 须调用 `super`。
- **严禁启用 `MotorSubsystem.coupleTorque`**：当前硬编码为 `0`（防停轮振荡），未修根因前勿启用。
- **严禁子系统缺少配对 `static_attr`**：每种已登记类型须配 JSON 静态属性类。
- **严禁直接修改 `allSubsystems`**：它是控制器持有的 volatile 只读快照，只能经 `addSubsystems` / `removeSubsystems` / `discardUninitialized` 整份替换。
