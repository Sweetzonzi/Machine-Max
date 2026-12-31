# 信号系统详细频道表与路由参考

> 对应源码目录：`src/main/java/io/github/sweetzonzi/machine_max/common/mech/signal/`。双车道流图、核心约定与反模式见同目录 [AGENTS.md](../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/signal/AGENTS.md)。

## 一、包内文件职责

- 核心类型：`Signal`、`EmptySignal`、`SignalResult`、`SignalLane`（`VALUE` / `EVENT`）、`SignalPin`、`SignalPins`（21 个内置强类型引脚）、`SignalSlotKey`（`(channel, pinId)`）。
- 通信接口与通道：`ISignalSender`、`ISignalReceiver`、`ISignalBus`、`SignalChannel`（`extends ConcurrentHashMap`，维护发送者值与越级量 `priority`）、`SignalPort`（仅转译 `channel`，原样透传 `pin` 与 `priority`）、`EventDispatch`（按 `(receiver, SignalSlotKey)` 重访判定与线程内深度计数）。
- 复合信号载荷：`MoveInputSignal`、`TrackControlSignal`、`AimInputSignal`、`RotationSignal`、`MotorControlSignal`、`WheelControlSignal`。

## 二、频道命名文法与内置频道表

频道名是下划线分隔的扁平字符串，引擎不做语法解析（仅作键比较）；点号归寻址名（`subsystem.<ns>.<name>`、`interact.<ns>.<name>`、`weapon.<class>.<model>`），两类不共用解析入口。

### 乘员输入频道（`crew_<role>_<category>[_<device>]`）

- `role`：`driver` / `commander` / `gunner` / `loader` / `any`
- `category`：`aim`（`view_targets`，只瞄）/ `control`（`main_weapon_targets`，主扳机）/ `secondary_control`（`secondary_weapon_targets`，副扳机）/ `move` / `regular`
- `device`：`main_gun` / `coax762` / `csamm` / `rws` / `citv` / `aa` / `port_mg` / `aft_mg` / `atgm`
- **三段 vs 四段**：三段岗位频道用于自带主武器与通用加装件（同名即命中）；四段设备频道用于同一岗位的第二台及以后已知设备。详见 `docs/plan/已实现/信号系统-操作权与越级优先级设计.md` 与 `docs/plan/已实现/武器系统-瞄准开火合成控制信号.md`。

| 频道 | 引脚与值类型 | 说明 |
| --- | --- | --- |
| `crew_driver_move` / `crew_commander_move` | `SignalPins.MOVE`（`MoveInputSignal`，`VALUE`） | 移动控制输入，裁决地面车控唯一归属者 |
| `crew_driver_regular` / `crew_commander_regular` | `CLUTCH` / `HAND_BRAKE`（`Boolean`，`VALUE`）；`TOGGLE_HAND_BRAKE` / `SHIFT_UP` / `SHIFT_DOWN` / `TOGGLE_ENGINE`（`Void`，`EVENT`） | 驾驶常规操作，受 `MOVE` 归属门控保护 |
| `crew_gunner_control` / `crew_commander_control` / `crew_any_control` | `SignalPins.AIM_FIRE`（`AimInputSignal`，`VALUE`）；`SignalPins.AMMO_SELECT`（`KeyInputMapping`，`EVENT`） | 武器主决策与受归属门控保护的切弹事件 |
| `crew_gunner_secondary_control` 等 | `SignalPins.AIM_FIRE`（`AimInputSignal`，`VALUE`） | 同岗位副武器线，`firing` 取副扳机 |
| `crew_gunner_control_coax762` 等 | `SignalPins.AIM_FIRE`（`AimInputSignal`，`VALUE`） | 同岗位第二台设备 |
| `crew_commander_aim_citv` | `SignalPins.AIM_FIRE`（`AimInputSignal`，`VALUE`） | 只瞄设备：`firing` 恒为 `false` |

### 执行器与内部线

| 频道 | 方向 | 引脚与说明 |
| --- | --- | --- |
| `weapon_control` / `aim_drive_<设备>` | 武器控制器 → 炮塔驱动器 | `SignalPins.TARGET_ROTATION`（`RotationSignal`） |
| `car_control` / `move_control` | 车控 → 动力源 / 轮履驱动器 | `THROTTLE`（`Float`）、`WHEEL_CONTROL`、`TRACK_CONTROL` |
| `diff_lock_control` | 座位 → 变速箱 / 分动箱 | `SignalPins.DIFF_LOCK`（`Boolean`） |
| `warhead_ignite` 等弹头频道 | 座位 / 按键 / GUI → 弹头 | `SignalPins.ARMED`（`Boolean`，`VALUE`）与 `SignalPins.DETONATE`（`Void`，`EVENT`） |

## 三、终端发现、控制组与交互区细节

- **只读终端发现（`resolveTargets`）**：沿首跳表、端口与总线解析返回不可变「到达频道 → 终端列表」，不写槽、不建频道、不触发回调。
  - `resolveTargets(outputChannel)`（默认 `includeBuses = false`）：仅叶子终端，供镜头/车控/火控发现。
  - `resolveTargets(outputChannel, true)`：叶子 + 途经总线实例（不含端口），供事件线与交互区激活判定。
  - `resolveTargets(outputChannel, firstHopNames)`：按白名单过滤首跳表（正交于 `includeBuses`），支持同名频道多控制组各自查询。
- **直接操作**　基础组与活动子组合并后按目标投递。离座、切组或视点失效时，`clearInputSignals` 释放移动、离合、手刹、瞄准、扳机和 `HOLD`。换视点或换主武器控制器时，`clearViewSignals` 只释放视点输出和缓存瞄准，保留按住的扳机与油门。
- **设备设定**　`gui_actions` 的开关和滑条在接线就绪时发布初值，按键 `TOGGLE` 首次操作后持有输出。每个发送者按频道、引脚和首跳目标名保留最后一次设定及其越级量。离座和切组保持设定，空座的 `false` 也参与仲裁。乘员接管时同步面板。接线刷新、启用或修复后按当前目标表恢复设定。宿主停用、损毁、拆卸或整套方案替换时释放相应出口。保持范围限于运行中的实例。
- **瞬时事件**　`PRESS` 和 `PULSE` 仅在操作时投递一次，接管与接线刷新均不触发。
- **视点发现频道**：`camera_discovery_targets` 与视点 `discovery_inputs` 配对；禁止写默认频道 `camera_sight`。同 Part 直连子系统名不过滤频道，跨 Part 经连接点与 `global` 按接收侧声明筛选。
- **目标名解析域与序号分工**：`setTargetFromNames` 现场遍历发送者所属整件 `Part` 的 `subParts`；子系统/连接点/交互区三类名字在 Part 内共用命名空间且唯一（`VariantAttr#validateUniqueNames` 校验）。单子零件查询用 `SubPart#findOwnSubsystem`，跨子零件用 `AbstractPart#findSubsystem` / `#findConnector` / `#findInteractBox`。网络载荷对子系统与连接点改走 `(subPartId, 声明序序号)`（见 `docs/plan/已实现/信号系统-Part级名字解析与子系统封装.md` §3.6），交互区保持交互区名。
- **Part 订阅生命周期**：`AbstractPart` 构造时 `SubPart#installSubsystem` 订阅所属 Part，`SubPart#destroy` 退订；结构变化只清 `signalInputChannels` 与 `signalStorage`，不退订。
- **交互区（`InteractBox`）选址与布线**：
  - `InteractBox` 只发不收，结构变化与入世时用 `resolveTargets(channel, true)` 拆成「事件线（含总线实例）」与「交互目标（终端子系统）」。点击先逐条 `emitSignal(频道, SignalPins.ANIM_EVENT, null)`，再按序调 `onInteract`（`CONSUME` 结束，`FAIL`/`PASS` 继续；`CONSUME` 不吞事件）。激活判据：`condition` MoLang 成立 ∧（有事件线 ∨ 任一终端 `isInteractable()`）。
  - 门/盖类独立可拆件通过连接点发 `interact` 由对侧连接点表转译；多交互区共用一对连接点透传时（如车壳→车架→座位）须保留各自具名频道。
  - 交互区归属只由两件事决定：提示随哪个零件销毁、同零件具名直连免接线成本（`accurate` 射线遇到任何非交互区碰撞箱即截断，适合玩家已身处其中的座位/货箱）。
