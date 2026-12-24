# common/mech/signal/ — 信号系统

**范围**: 信号类型定义、信号通道、信号端口、发送/接收接口、信号总线。

**文件数**: 19 个 | **总行数**: ~1550 行

## 结构

```
signal/
├── Signal.java                  # 信号抽象基类（携带泛型值 T 与 priority）
├── EmptySignal.java             # 值车道的无值标记：来源仍在、当前没有值
├── SignalResult.java            # 信号处理结果
├── SignalLane.java              # 信号车道枚举：VALUE（持续状态槽）/ EVENT（瞬时脉冲）
├── SignalPin.java               # 强类型功能引脚定义（id / valueType / lane / playerControllable）
├── SignalPins.java              # 全仓 21 个内置引脚规范常量与按名注册表
├── SignalSlotKey.java           # 值车道槽键与事件重访键：(channel, pinId)
│
├── ISignalSender.java           # 信号发送接口：单轨 (channel, pin) 值/事件投递、getSignalOperator、clearChannelOutputs 与终端发现
├── ISignalReceiver.java         # 信号接收接口：getSignalAddress() 路由名、getSignalPins() 引脚声明与值/事件回调
├── ISignalBus.java              # 信号总线接口：broadcast（按频道与引脚过滤写槽）+ broadcastEvent（按频道与引脚过滤事件分发）
│
├── SignalChannel.java           # 信号通道（extends ConcurrentHashMap，维护每发送者值与越级量 priority）
├── SignalPort.java              # 信号端口：仅转译 channel，原样透传 pin 与 priority
├── EventDispatch.java           # 事件投递会话：按 (receiver, SignalSlotKey) 重访判定与线程内深度计数
│
├── MoveInputSignal.java         # 移动输入信号（前进/后退/左/右/跳跃/潜行）
├── TrackControlSignal.java      # 履带控制信号
├── AimInputSignal.java          # 一次完整的武器控制决策（瞄准点＋扳机位）
├── RotationSignal.java          # 旋转/角度信号
├── MotorControlSignal.java      # 马达控制信号
├── WheelControlSignal.java      # 车轮控制信号
```

## 快速定位

| 任务 | 文件 | 说明 |
|------|------|------|
| 查阅或定义内置引脚 | `SignalPins.java` / `SignalPin.java` | 定义强类型引脚（`id`、`valueType`、`SignalLane`、`playerControllable`）与查表 |
| 新增复合信号值类型 | `Signal.java` | 继承 `Signal<T>`，配合对应 `SignalPin<T>` 使用 |
| 修改信号路由 | `SignalPort.java` | 仅转译 `channel`，原样透传 `pin` 与 `priority`；值与事件车道共用同一套表 |
| 修改信号通道 | `SignalChannel.java` | 线程安全的发送者→值映射与每发送者越级量表 |
| 实现信号发送 | `ISignalSender.java` | 实现 `getTargetNames()` / `getTargets()`，所有发送/发射入口均显式指定 `(channel, pin)` |
| 实现信号接收 | `ISignalReceiver.java` | 实现 `getSignalAddress()`、`getSignalPins()` 与 `onSignalUpdated()` / `onSignalEvent()` |
| 添加总线方法 | `ISignalBus.java` | `AbstractPart`（local）与 `SubsystemController`（global）各持一份订阅集合 |
| 发一次性事件 | `ISignalSender#emitSignal` | 携带 `(channel, pin, payload, priority)` 的不写槽投递；环路判定在 `EventDispatch` |
| 查投递点或按引脚发现 | `ISignalSender#resolveTargets` | `resolveTargets(channel, true)` 含总线实例；`resolveTargets(channel, pin)` 按引脚筛终端 |

## 信号流

```
输入源（SeatSubsystem / BasicAiSubsystem / InteractBox / 物理反馈）
  │  (channel, pin, value, priority)
  ▼
首跳表（具名直连 / SignalPort 仅转译 channel / ISignalBus）
  │
  ▼
ISignalBus（local = AbstractPart，global = SubsystemController）
  ├── pin == SignalPins.STORAGE → 写入总线 signalStorage（供 MoLang 读取，不广播给业务订阅者）
  ├── 业务 VALUE 引脚 → 按订阅集合筛选 (acceptAllBroadcast || acceptedChannels) && acceptsPin(pin)
  │                    按 (channel, pin) 写入接收者 SignalChannel 并触发 onSignalUpdated(channel, pin, sender)
  └── 下游子系统按 SignalSlotKey(channel, pin.id()) 读取并执行
```

事件车道共用同一张线网，不写输入槽与存储表：

```
任意 ISignalSender（交互区、座位、控制器）
  │  emitSignal(channel, pin, payload, priority)
  ▼
首跳表（与值车道同一张）
  ├── SignalPort → 对侧转译 channel、原样透传 pin 与 priority
  └── ISignalBus#broadcastEvent
        ├── 总线自身 onSignalEvent()（仅 pin == SignalPins.ANIM_EVENT 触发部件/装配体动画事件）
        └── 按 (acceptAllBroadcast || acceptedChannels) && acceptsPin(pin) 分发订阅者
```

重访判定按「接收者 × `SignalSlotKey(到达频道, pin.id())`」在投递会话里执行：同槽环路与菱形接线只投一次，同一接收者在同频道收到不同事件引脚各投一次。

## 信号通道约定

频道名是下划线分隔的扁平字符串，引擎不解析它：频道只作为 `ConcurrentHashMap` 的键做整串比较（`SignalChannel`），唯一的例外是接收者按自己声明的列表顺序挑第一个有效信号。点号属于**寻址名**——`subsystem.<命名空间>.<名字>`、`interact.<命名空间>.<名字>`、`weapon.<类别>.<型号>`——由 `ISignalSender#setTargetFromNames` 与交互区一类代码消费，两类字符串不共用解析入口。

乘员输入频道（座位写、控制器读）一律是 `crew_<role>_<category>` 岗位频道或 `crew_<role>_<category>_<device>` 设备频道：

| 段 | 取值 |
|----|------|
| `role` | `driver` / `commander` / `gunner` / `loader` / `any` |
| `category` | `aim`（view_targets，只瞄设备）/ `control`（main_weapon_targets，主扳机）/ `secondary_control`（secondary_weapon_targets，副扳机）/ `move` / `regular` |
| `device` | `main_gun` / `coax762` / `csamm` / `rws` / `citv` / `aa` / `port_mg` / `aft_mg` / `atgm` |

| 频道 | 引脚与值类型 | 说明 |
|------|----------|------|
| `crew_driver_move` / `crew_commander_move` | `SignalPins.MOVE`（`MoveInputSignal`，`VALUE`） | 移动控制输入，裁决地面车控唯一归属者 |
| `crew_driver_regular` / `crew_commander_regular` | `CLUTCH` / `HAND_BRAKE`（`Boolean`，`VALUE`）；`TOGGLE_HAND_BRAKE` / `SHIFT_UP` / `SHIFT_DOWN` / `TOGGLE_ENGINE`（`Void`，`EVENT`） | 同频道多引脚隔离的驾驶常规操作，受 `MOVE` 归属门控保护 |
| `crew_gunner_control` / `crew_commander_control` / `crew_any_control` | `SignalPins.AIM_FIRE`（`AimInputSignal`，`VALUE`）；`SignalPins.AMMO_SELECT`（`KeyInputMapping`，`EVENT`） | 武器主决策（指向、扳机、越级量）与受归属门控的切弹事件 |
| `crew_gunner_secondary_control` 等 | `SignalPins.AIM_FIRE`（`AimInputSignal`，`VALUE`） | 同一岗位的副武器线，`firing` 取副扳机 |
| `crew_gunner_control_coax762` 等 | `SignalPins.AIM_FIRE`（`AimInputSignal`，`VALUE`） | 同一岗位的第二台设备，一台一条 |
| `crew_commander_aim_citv` | `SignalPins.AIM_FIRE`（`AimInputSignal`，`VALUE`） | 只瞄设备：`firing` 恒为 false，控制器因此永不发火 |

三段与四段的区别是"目标定不定"：三段同名即命中（装配体内谁声明谁收），四段点名一台已知设备。加装件（`m153_crows`、PKT 机枪塔）只声明岗位频道，装到哪台车由宿主的座位预设决定；自带主武器留岗位频道，同一岗位的第二台及以后设备用设备频道。完整规则、字表与替换清单见 `docs/plan/已实现/信号系统-操作权与越级优先级设计.md`，复合信号本身的契约见 `docs/plan/已实现/武器系统-瞄准开火合成控制信号.md`。

**扳机位在信号里，不另开频道**：一条 `AimInputSignal` 同时给出手动瞄准点、可空目标和扳机位，所以"谁瞄准"与"谁开火"由同一个槽位决定。座位按表决定扳机位——`view_targets` 投递 `firing=false`（CITV 这类只瞄设备据此永不发火）、`main_weapon_targets` 取主扳机、`secondary_weapon_targets` 取副扳机；每 tick 投递一次，另在扳机状态变化时补发。

**三键排序与主引脚归属门控**：控制器读取主输入引脚时按「越级量降序 → 频道档位降序（列表长度 − 下标）→ 发送者稳定身份升序（`ISignalSender#compareSenders`）」选出唯一归属者：
- `WeaponControllerSubsystem` 以 `SignalPins.AIM_FIRE` 定归属者；同归属者在全部被接受频道上的扳机位取或；`SignalPins.AMMO_SELECT` 事件经归属门控校验（无归属、同发送者或严格更高越级量才放行）。
- `AbstractGroundControllerSubsystem` 以 `SignalPins.MOVE` 定归属者；附属引脚（`CLUTCH`、`HAND_BRAKE`、`TOGGLE_HAND_BRAKE`、`SHIFT_UP`、`SHIFT_DOWN`、`TOGGLE_ENGINE`）经同一归属门控校验，防止低档位乘员越权干预。
- 越级量在 `VALUE` 车道由 `SignalChannel` 按发送者记录（复合 `Signal` 与裸值均支持），在 `EVENT` 车道由 `emitSignal` 随 `int priority` 传递；座位在出口按 `ControlGroupSet#priorityOf(channel)` 写入。全部越级量为 0 时退化为「按列表顺序取第一个有效信号」。

执行器与内部线不做乘员寻址：

| 频道 | 方向 | 引脚与说明 |
|------|------|------|
| `weapon_control` | 武器控制器 → 炮塔驱动器 | `SignalPins.TARGET_ROTATION`（`RotationSignal`），火控伺服角目标 |
| `car_control` / `move_control` | 车控 → 动力源 / 轮履驱动器 | `THROTTLE`（`Float`）、`WHEEL_CONTROL`（`WheelControlSignal`）、`TRACK_CONTROL`（`TrackControlSignal`） |
| `aim_drive_<设备>` | 武器控制器 → 炮塔驱动器 | `SignalPins.TARGET_ROTATION`（`RotationSignal`），单台设备的瞄准驱动 |
| `diff_lock_control` | 座位 → 变速箱 / 分动箱 | `SignalPins.DIFF_LOCK`（`Boolean`），手动差速锁 |
| `warhead_ignite` 等弹头频道 | 座位 / 按键绑定 / GUI 动作 → 弹头 | `SignalPins.ARMED`（`Boolean`，`VALUE`）布尔保险与 `SignalPins.DETONATE`（`Void`，`EVENT`）手动引爆 |

**驱动线不做仲裁**：`TurretDriverSubsystem#getTarget()` 按 `control_inputs` 顺序取槽里的第一个 `RotationSignal`，没有"越级量 → 档位 → 身份"这套排序，而 `RotationSignal#withPriority` 直接返回自身（执行器线不参与乘员排序）。因此**一台驱动同一时刻只该有一个发布者**：两台火控同时往同一条 `weapon_control` 投递时，生效的是哪一份取决于那台驱动输入槽的迭代序，两台火控的瞄准点不同就会指向不确定的那一个。开火线不受这条约束——`LauncherSubsystem#getWinningFireCommand` 对 `FireCommand` 做同一套三键排序，多台火控可以共享一条开火频道。要让某个武器组在切组后继续带动炮塔，就把瞄准喂给它那台驱动的现有发布者（在座位侧用 `view_targets` 投一条只瞄信号），而不是让第二台火控也去驱动同一台。

玩家交互不写信号槽：`InteractBox` 只发不收；结构解析时它用 `resolveTargets(channel, true)` 把 `signal_targets` 分成两档——**到达总线的频道是事件线**，点击时经 `emitSignal(频道)` 沿实际接线投递（`local` 到所属 Part、`global` 到装配体总线、连接点名到对侧）；**到达子系统的终端是交互目标**，点击时按声明序直接调 `onInteract`（见下面「交互区只发不收」）。

## 约定

- **SignalChannel extends ConcurrentHashMap**：线程安全地保存每发送者的信号值与越级量 `priority`；接收者的输入槽表按 `SignalSlotKey(channel, pinId)` 键控，使同频道下不同 `VALUE` 引脚彻底隔离。
- **单轨强类型引脚**：所有发送/发射调用必须同时指定 `(channel, pin)`，在发送边界校验 `SignalPin#lane()` 与 `SignalPin#acceptsValue(value)`，错车道或错类型静默拒绝并记录错误日志，不污染任何输入槽。
- **信号直送模式**：发送方把值写入接收方对应 `(channel, pin)` 的 `SignalChannel` 并按发送者身份分槽，随后同步调用 `onSignalUpdated(channel, pin, sender)`；没有独立的回传通道。`ISignalSender#clearChannelOutputs(channel)` 精准释放本发送者在该频道上已写入的全部 `VALUE` 引脚槽位。
- **多跳传播与操作者解析**：一个子系统的输出信号可作为另一个子系统的输入，形成信号链；`ISignalSender#getSignalOperator()` 统一提供当前操作者实体（座位返回当前乘客、机娘中枢返回玩家宿主）。
- **越级量**：`VALUE` 车道由 `SignalChannel` 按发送者保存越级量，`EVENT` 车道由 `emitSignal` 透传 `int priority`。`SignalPort` 仅转译 `channel`，原样透传 `pin` 与 `priority`。
- **两级 ISignalBus 隔离存储、动画事件与业务广播**：`AbstractPart` 提供 `local`，`SubsystemController` 提供 `global`。`SignalPins.STORAGE` 仅写入总线 `signalStorage`（供 MoLang 查询），不广播给业务订阅者；业务 `VALUE` 引脚仅按 `(acceptAllBroadcastInput || acceptedChannels.contains(channel)) && acceptsPin(pin)` 广播给订阅者，不写入总线 `signalStorage`；`SignalPins.ANIM_EVENT` 触发部件/装配体动画事件，业务 `EVENT` 引脚仅按频道与引脚条件分发给订阅者，不触发动画事件。两者的 `acceptAllRoutingInput` 与 `acceptsPin` 均为 true，`acceptAllBroadcastInput` 为 false。
- **无值标记**：`EmptySignal` 表示"该来源仍在、当前没有值"：座椅无人、按键松开、执行器被释放时，发送方把它写进该来源的槽，接收方据此回到"未按下"或保持状态（如 `WarheadSubsystem#ARMED` 在全部来源释放为 `EmptySignal` 时保持当前保险状态）。
- **事件车道**：`ISignalSender#emitSignal(channel, pin, ..., payload, priority)` 沿首跳表投递一次事件，不写输入槽与存储表、不进 Molang、不去重、不持久化；`ISignalBus#broadcastEvent` 先通知总线自身，再按频道与引脚条件分发订阅者。`SignalPort#onSignalEvent` 仅转译 `channel` 并原样透传 `pin` 与 `priority`。环路靠 `(接收者, SignalSlotKey(到达频道, pin.id()))` 重访判定终止（`EventDispatch`）。线程：按名 emit 只在主线程；物理步只按实例发给不触碰动画状态机的接收者。
- **寻址名与身份名分离**：路由使用 `ISignalReceiver.getSignalAddress()`；`getName()` 仅用于日志/身份，不参与路由。保留地址 `"local"` = Part、`"global"` = 装配体（`SubsystemController`）。
- **总线存储写入入口**：需要写入 Part / SubsystemController 键值存储（供 MoLang `local.get` / `global.get` 读取）的反馈信号统一通过 `SignalPins.STORAGE` 投递；`AbstractSubsystem#flushPublishedFeedback` 默认走 `SignalPins.STORAGE`。
- **Part 订阅随结构自动订退**：结构构造期 `AbstractPart` 按声明序为每个子零件调用 `SubPart#installSubsystem`，子系统在这一步进入容器并订阅所属 Part，`SubPart#destroy`（含构造失败回收）退出。显式退订不改变物理归属与 global 订阅；结构变化只清 `signalInputChannels` 与 `signalStorage`，不退订。
- **只读终端查询**：`resolveTargets(outputChannel)` 从首跳表沿端口与总线解析全部终端，返回不可变的「到达频道 → 终端列表」；不写信号槽、不建频道、不触发 `onSignalUpdated`。镜头、车控、火控的执行器发现都用它，发现过程不发空信号。`includeBuses = true` 的一档（`resolveTargets(outputChannel, true)`）返回**投递点**：叶子 + 途经的总线实例本身，端口永远不出现；两者的差集恰好是总线实例。事件线与交互区的激活判据读这一档——一条频道只到达 `local` / `global` 时，事件在总线上就会产生动作，总线本身就是终点；值车道的执行器发现仍用缺省的叶子一档。同名频道的两个控制组可以各查各的：`resolveTargets(outputChannel, firstHopNames)` 只用列出的那几条首跳，名字按给定顺序保留、表里没有的直接跳过，空列表即「这条频道在本组不到达任何终端」；白名单与布尔轴是两个正交参数，可组合使用。首跳的键就是配置里的目标名（子系统名、`"local"`、`"global"`、连接点名；交互区名只可能出现在交互区自己的表里），所以带白名单的重载是对首跳表做过滤，不重新按名解析。
- **执行器读输入槽**：火控把 `RotationSignal` / `LauncherSubsystem.FireCommand` 作为信号值，经实例重载写入炮塔/发射器的到达频道；执行器按自己的 `control_inputs` 顺序读取当前槽，`EmptySignal` 表示该来源已释放。结构变化清空输入槽后不需要逐个目标调用释放 setter。
- **视点发现频道**：座位与武器控制器的 `camera_discovery_targets` 用频道名表达“这台视点归谁”，视点在自己的 `discovery_inputs` 里声明同名频道。`camera_sight` 是视点未声明时的默认接受频道，写进发现表等于全车所有视点，因此禁止。同 Part 写子系统名时频道不参与过滤（直连终端直接收下），跨 Part 的连接点名与 `global` 两条线路按接收侧声明筛选——频道写错时发现结果为空且没有日志，`checkContent` 因此要求广播频道至少被一台 camera / sight 声明。
- **控制组按自己的声明投递**：控制组的类目出口（`setMoveInputSignal`、`setAimInputSignal`、主／副武器扳机与常规输入）遍历 base 与活动子组合并后的「频道 → 目标名」，逐个 `sendSignalToTarget(channel, name, value)`；首跳表本身是 base 与全部子组的并集，所以缺省行为与「发给该频道全部首跳」一致，而两组把同一频道指向不同接收者时各发各的。清空有两档：`clearInputSignals`（离座、切组、失活、摧毁、装机变化、视点设备失效）按并集把可能发过的全部频道置空；`clearViewSignals` 只置空视点频道并丢掉缓存的瞄准，扳机与油门保持，换视点、换主武器控制器时用它——那两种时刻扳机和油门多半还按着，一并清掉会让"按住"只在本端消失，而服务端的频道里那条控制信号还在，它会按那个值一路打到下一次按键边沿。
- **目标名解析作用域是 Part**：`setTargetFromNames` 在建首跳表时聚合发送者所属**整个 Part** 的子系统 / 交互区 / 连接点（一趟 `subParts` 现场遍历，不设常驻索引），三类名字共用一套命名空间、在 Part 内唯一（解码期 `VariantAttr#validateUniqueNames` 强制）。三类里交互区只当节点名（命名唯一性与 `SubsystemInteractPayload` 的寻址），不是信号目标——`getReceiversFromNames` 碰到它会记一条错误日志，因为交互区只发不收。跨子零件的具名目标因此可达；`getReceiversFromNames` 的形参签名保持不变（JS Hook 契约），改造只更换传入的表内容。名字通路只保证"两个对象同属一个 Part"，不保证线路连通；需要"线断了信号就断"时写连接点名走 `SignalPort`。`global`（`SubsystemController` 总线按每个订阅者声明的接受列表广播）与 `SignalPort`（`signal_targets` 加频道转译）是另外两条通路。首跳表在 `onAttach`、换组、结构变化与载具入世时整体重建，配置里删掉的频道不会留在表中。按名读取子零件的口是 `SubPart#findOwnSubsystem`（存档恢复、MoLang、能源端口按 `(子零件, 名字)` 定位），跨 Part 全域解析走 `AbstractPart#findSubsystem` / `#findConnector` / `#findInteractBox`。网络载荷对子系统与连接点不走名字：它们按 `(子零件 ID, 声明序序号)` 寻址（`SubPart#subsystemIndex` / `#subsystemAt` 等），理由与约束见 `docs/plan/已实现/信号系统-Part级名字解析与子系统封装.md` §3.6；交互区活表是并发容器且没有声明序（物理线程读、主线程销毁时清空），`SubsystemInteractPayload` 保持交互区名。
- **同 Part 内一律具名直连**：既然名字在 Part 内全域可达，同一 Part 里的连线（含跨子零件，如炮塔里的火控与并列机枪）就写子系统名，不经连接点。内部连接点（`"internal": true`）由 `AbstractPart#autoAttachInternalConnectors` 按「高级 + 简单、不同子零件、几何对齐」自动配对，两端必然同 Part，`AbstractConnector#attach` 拒绝 internal 与非 internal 混合配对；在它上面配 `signal_targets` / `signal_translations` 只会多一条几何配对依赖，配不上时整条线静默断开；`checkContent` 把这种写法判为失败。连接点只用于跨 Part。
- **端口的表在接收侧**：`SignalPort#onSignalUpdated` 用 `owner.attachedConnector.signalPort` 的 `signal_translations` 与 `signal_targets` 投递，即信号到达哪一侧端口，就用**对侧**（接收方零件）连接点的两张表。因此在端口表里读到的键是"跨过关节之后本零件要收的到达频道"，投递前还要过接收者的 `getAcceptedChannels()`（`acceptAllRoutingInput()` 为真时跳过）。`resolveTargets` 走同一套（`ISignalSender#resolveSignalLine` 同样先 `other.translateChannel` 再查 `other.getTargets()`），所以发现与投递不会给出两套答案。事件车道是同一套规则的第二个入口：`SignalPort#onSignalEvent` 做同样的转译、查表与接受过滤，区别只是不做值比较、不写输入槽，然后交给 `EventDispatch` 继续（总线先收再分发、另一条端口继续转发、叶子直接回调）。
- **交互区只发不收**：`InteractBox` 不实现 `ISignalReceiver`，点击路径不写任何人的输入槽，也不会在槽里留下一个持有实体的交互值。结构变化与载具入世时它用 `resolveTargets(channel, true)` 把 `signal_targets` 分成两档：**事件线**（结果里出现总线实例——`local` / `global`，或经连接点到达的对侧总线）与**交互目标**（终端子系统，按频道与声明序展平、去重）。点击先逐条 `emitSignal(频道, SignalPins.ANIM_EVENT, null)` 投事件线——事件名就是频道名，沿实际接线走，不受 `CONSUME` 影响，不写输入槽；再按交互目标表序逐个调 `onInteract`：`CONSUME` 结束，`FAIL`/`PASS` 继续试下一个。激活条件是 MoLang 门控成立，且至少有一条频道到达总线或至少一个终端 `isInteractable()`——判据读解析结果而不是配置字面量，跨零件的事件线没接上就不亮提示。门控由主线程每 tick 求值。物理线程只做几何筛选，提示与服务端点击复核均在主线程。交互区名仍只是节点名，不能写作信号目标。门/盖一类内容统一发 `interact` 一个频道：到达对侧连接点后由那两张表决定含义（门轴把 `interact` 转译成控制器事件名、目标 `local` 或 `global`；锁扣不转译、直接指向锁扣子系统）；多个交互区共用一对连接点、对侧按名分发时（AE86 车壳→车架→座位），发送侧必须保留各自的具名频道，`checkContent` 因此禁止同一变体内多个交互区往同一连接点送同名频道。

## 反模式

- **严禁在信号处理中阻塞**：`handleSignal()` 应在主线程执行，避免长时间操作。
- **严禁信号循环**：多跳传播可能形成环路。接收方处理信号时不应将同一信号发回发送方。
- **严禁忽略信号优先级**：高优先级控制信号（如玩家输入）必须优先于低优先级信号（如自动驾驶脚本）。
- **严禁在物理线程走按名发送**：物理步只允许向已绑定的执行器实例发送命令；普通配置线路、状态复位与发现都在主线程完成。事件车道同理——物理步只用 `emitSignal(channel, 实例, payload)`，按名重载要读首跳表。物理步算出的反馈先 `publishFeedback` 发布，由本端主线程 `onTick` 经普通发送入口投递。

## 参考文件

- 直送模式与终端查询的实现见 `ISignalSender` / `SignalChannel`，接线约定见仓库根 `AGENTS.md` 的「独特风格」与「反模式」两节。
