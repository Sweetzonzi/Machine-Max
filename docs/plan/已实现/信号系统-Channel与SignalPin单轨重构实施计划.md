# 信号系统：`Channel` 与 `SignalPin` 单轨重构实施计划

> **状态**：已实现（P1–P5 落地并通过自动化回归，客户端实机验收待完成）。记录于 2026-12-23。
> **适用范围**：Machine-Max `common/mech/signal/` 信号基础设施、全仓子系统信号收发与发现接口、`WarheadSubsystem` 保险与引爆双引脚试点、`AbstractGroundControllerSubsystem` 驾驶归属门控、`ControlBinding` / `AbstractGuiAction` 引脚化，以及 ARMS-Core `MechaControllerSubsystem` 与 `ArmsCore` 的配套调用点同步。
> **关联文档**：[信号系统-操作权与越级优先级设计](信号系统-操作权与越级优先级设计.md) · [信号系统-事件车道设计](信号系统-事件车道设计.md) · [信号系统-Part级名字解析与子系统封装](信号系统-Part级名字解析与子系统封装.md) · [武器系统-瞄准开火合成控制信号](武器系统-瞄准开火合成控制信号.md) · [信号系统-控制组终端直投备忘](../计划中/信号系统-控制组终端直投备忘.md) · `../ARMS-Core/docs/机娘武器管理与操控布局设计备忘.md`

本文源码短路径均相对 Machine-Max 仓库根 `src/main/java/io/github/sweetzonzi/machine_max/`；跨仓库路径以 `../ARMS-Core/` 开头。

---

## 1. 问题、目标与边界

### 1.1 现行信号系统的三处结构摩擦

1. **单一字符串频道同时承担路由、语义与值形态**：`ISignalReceiver#getSignalInputChannels` 按扁平频道名索引 `SignalChannel`（`ConcurrentHashMap<ISignalSender, Object>`），一个发送者在一条频道上只有一个值槽。当同一子系统需要多维控制（例如弹头同时需要布尔保险与手动引爆事件、灯光同时需要开关与亮度）或一条频道承载多种按键时，频道缺少值类型与车道契约，只能靠堆叠频道名或写死特例。
2. **持续值与一次性指令同槽互踩**：`AbstractGroundControllerSubsystem#updateRegularInputs` 将持续按住型输入（`CLUTCH`、`HAND_BRAKE`）与一次性边沿输入（`UP_SHIFT`、`DOWN_SHIFT`、`TOGGLE_ENGINE`）共用 `RegularInputSignal` 写入同一 `(channel, sender)` 槽。按住离合时触发升挡会覆写离合状态，消费后写入 `EmptySignal.INSTANCE` 会顺带清掉同槽的持续输入。`WarheadSubsystem#onSignalUpdated` 同样被迫在值车道手动写回 `EmptySignal.INSTANCE` 模拟一次性点火。
3. **总线存储与业务广播混写**：`ISignalSender#deliverSignal` 与 `SubsystemController#onSignalUpdated` 将经过总线的普通业务信号一并写入 `signalStorage`，同时 `ISignalBus` 没有区分「供 MoLang 查询的共享存储写入」与「向子系统广播的控制信号」。

### 1.2 实施目标（单轨硬切）

基于全仓实测调用面（Machine-Max 生产侧 `sendSignal*` 约 40 余处分布于 ~12 个类、`onSignalUpdated` 生产类 ~10 个、`emitSignal` 9 处、内容包 JS 脚本 0 份；ARMS-Core 仅 `MechaControllerSubsystem` 4 处），本计划采用**单轨硬切**，不长期维护无 `pin` 旧轨：

1. **二维正交寻址**：`Channel` + `SignalPort` 专职线束连通、只读发现、权限域、跨内容包频道转译与动画事件名；`SignalPin` 专职子系统接收端的强类型功能口与值/事件车道。所有发送与事件投递调用均显式携带 `(channel, pin)`。
2. **保留档位与防分裂**：`VALUE` 槽键收口为 `(channel, pinId)`，既彻底隔离同频道下不同引脚，又完整保留到达频道名用于三键排序（越级量 → 档位 → 稳定发送者身份）。单操作者独占子系统（车控、有瞄准武器站）建立「主引脚定归属、附属引脚跟归属」门控。
3. **两个真实样板闭环验证**：
   - **`WarheadSubsystem`**：落位布尔保险引脚 `armed`（`VALUE`，经 `SynchedEntityData` 同步至客户端并持久化）与手动引爆引脚 `detonate`（`EVENT`），消除值车道清槽写法并在同频道并存验证两车道。
   - **`AbstractGroundControllerSubsystem`**：将 `RegularInputSignal` 杂烩拆为独立驾驶引脚并接入 `currentOwner` 门控，消除同槽覆写与低档位乘员越权拉手刹/换挡/熄火。
4. **内容包零破坏过渡**：所有现存零件的连接点（`signal_targets`、`signal_translations`）、交互区、动力链输出、既有灯光零件、既有武器控制器与 20 份 `control_groups/*.json` 保持直接可载入，无需批量修改 JSON。

### 1.3 非目标（留给后续切片）

以下项目属于后续切片，不在本计划实施范围内：

- `ControlGroup` 的 `weapon_1_targets`～`weapon_4_targets` 四槽泛化与 `WeaponControllerSubsystem` 的 `DIRECT` 无瞄准模式；
- 实例级终端直投 `(partUuid, subsystemName, pinId)`（衔接 `信号系统-控制组终端直投备忘.md`）；
- `LightingSubsystem` 亮度同步与连续滑条标定；
- `KeyCategory` 跨模组冲突上下文抽离与 AUI 慢配置面板编排界面；
- ARMS-Core 的四扳机、Smart RMB、轮盘与双手共持功能（本计划在 ARMS-Core 仅做 4 处发送签名同步编译）。

---

## 2. 核心设计：`Channel` × `SignalPin` 单轨模型

### 2.1 类型定义（遵循设计节制，不建无消费方接口）

在 `common/mech/signal/` 建立四个轻量类型：

1. **`SignalLane`（枚举）**：
   - `VALUE`：有状态值车道。按 `(channel, pinId, sender)` 存最新值，相同值不重复触发回调，释放时写 `EmptySignal.INSTANCE`。
   - `EVENT`：无状态事件车道。走 `EventDispatch` 即时回调，不写输入槽，不写 `signalStorage`，重复触发每次到达。
2. **`SignalPin<T>`（不可变 `record`）**：
   ```java
   public record SignalPin<T>(
           String id,
           Class<T> valueType,
           SignalLane lane,
           boolean playerControllable
   ) {
       public boolean acceptsValue(@Nullable Object value) {
           if (lane == SignalLane.EVENT) {
               return valueType == Void.class ? value == null : valueType.isInstance(value);
           }
           return value == EmptySignal.INSTANCE || valueType.isInstance(value);
       }
   }
   ```
   - `id`：小写下划线稳定标识，用于槽位键、序列化与查表。
   - `valueType`：运行时值类型契约；无负载脉冲事件使用 `Void.class`。
   - `lane`：静态锁定该引脚只能走值车道或事件车道。发送口对车道不匹配（如对 `EVENT` 引脚调用值发送、或对 `VALUE` 引脚调用 `emitSignal`）以及值类型不匹配在信任边界直接拦截并记错，不写入槽位。
   - `playerControllable`：标记该引脚是否面向玩家控制绑定/GUI 暴露（内部执行器引脚如 `wheel_control`、`target_rotation`、`fire_command`、总线内置引脚为 `false`）。
   - 本轮不提前引入尚无消费方的范围约束继承树（如 `ValueConstraint` / `EnumRange`）；连续滑条边界留待滑条设备接入时按需扩展。
3. **`SignalSlotKey`（不可变 `record`）**：
   ```java
   public record SignalSlotKey(String channel, String pinId) {}
   ```
   - 替代 `ConcurrentMap<String, SignalChannel>` 中的字符串键，作为 `ISignalReceiver#getSignalInputChannels()` 的统一键：`ConcurrentMap<SignalSlotKey, SignalChannel>`。
   - `SignalChannel`（`ConcurrentHashMap<ISignalSender, Object>`）本身结构保持不变。
4. **`SignalPins`（静态规范常量表与按名查找表）**：
   - 集中登记全部内置引脚常量并提供 `SignalPins.byId(String id)` 只读查询（供 `ControlBinding` / `AbstractGuiAction` 反序列化及发信查表使用）。
   - 同时保留两个**总线内置引脚**：
     - `SignalPins.STORAGE`（`"storage"`, `Object.class`, `VALUE`, `false`）：仅用于向 `local` / `global` 总线写入 MoLang 共享存储（`signalStorage`）。
     - `SignalPins.ANIM_EVENT`（`"anim_event"`, `Void.class`, `EVENT`, `false`）：仅用于向 `local` / `global` 总线触发 Spark-Core 动画事件。

### 2.2 接口签名变更

#### `ISignalReceiver`

- `ConcurrentMap<SignalSlotKey, SignalChannel> getSignalInputChannels()`
- `default List<SignalPin<?>> getSignalPins() { return List.of(); }`（子系统声明自身支持的引脚列表；总线与端口作为传输节点覆写 `acceptsPin(SignalPin<?>)` 返回 `true`）
- `default boolean acceptsPin(SignalPin<?> pin)`：默认检查 `getSignalPins()` 中是否包含该引脚（按 `id` 或实例匹配）
- `default SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender)`
- `default void onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender, @Nullable Object payload)`
- `default SignalChannel getSignalChannel(String channelName, SignalPin<?> pin)`
- `@Nullable default <T> T getSignalValueFrom(String channelName, SignalPin<T> pin, ISignalSender sender)`（内部处理 `EmptySignal` 与类型安全转换，无有效值时返回 `null`）
- `getAcceptedChannels()`、`acceptAllRoutingInput()`、`acceptAllBroadcastInput()` 语义保持不变：表达该接收者接入哪些**频道/域**。

#### `ISignalSender`

- **值车道发送（要求 `pin.lane() == SignalLane.VALUE`）**：
  - `void sendSignalToAllTargets(String channel, SignalPin<?> pin, Object value)`
  - `SignalResult sendSignalToTarget(String channel, SignalPin<?> pin, ISignalReceiver target, Object value)`
  - `SignalResult sendSignalToTarget(String channel, SignalPin<?> pin, String targetName, Object value)`
- **事件车道投递（要求 `pin.lane() == SignalLane.EVENT`）**：
  - `void emitSignal(String channel, SignalPin<?> pin, @Nullable Object payload)`
  - `void emitSignal(String channel, SignalPin<?> pin, String targetName, @Nullable Object payload)`
  - `void emitSignal(String channel, SignalPin<?> pin, ISignalReceiver target, @Nullable Object payload)`
- **统一释放清理**：
  - `void clearChannelOutputs(String channel)`：沿 `channel` 首跳表遍历目标（经端口/总线递归或按已写入槽位），将属于 `this` 发送者在到达频道下所有已存在的 `VALUE` 引脚槽位置为 `EmptySignal.INSTANCE` 并回调 `onSignalUpdated`；`resetSignalOutputs()` 委托逐频道调用 `clearChannelOutputs`。确保切组、离座、失活、摧毁时不残留任何附属引脚的旧值。
- **操作者身份查询（统一归属解析）**：
  - `@Nullable default LivingEntity getSignalOperator() { return null; }`
  - `SeatSubsystem` 覆写返回有效 `passenger`；`ARMS-Core` 的 `MechaControllerSubsystem` 覆写返回受控玩家宿主；`WarheadSubsystem`、车控等消费方统一调用 `sender.getSignalOperator()`，解除对 `instanceof SeatSubsystem` 的硬编码耦合。
- **只读发现 `resolveTargets`**：
  - 既有 `resolveTargets(outputChannel)` / `resolveTargets(outputChannel, includeBuses)` / `resolveTargets(outputChannel, firstHopNames, includeBuses)` 保持频道拓扑发现行为不变；
  - 补一个过滤重载 `resolveTargets(String outputChannel, SignalPin<?> pin)`（或由调用方按 `receiver.acceptsPin(pin)` 过滤），供需要按引脚筛终端的发现点使用。

#### `SignalPort`（仅转译频道，透传引脚）

- `SignalPort#acceptsPin(SignalPin<?>)` 返回 `true`（透明传输节点）。
- **值车道 `onSignalUpdated(channelName, pin, sender)`**：
  1. 用对侧端口 `other.translateChannel(channelName)` 计算 `targetChannelName`；**`pin` 原样保持，不做任何改名**。
  2. 查对侧 `other.getTargets().get(targetChannelName)`，对每个候选接收者检查：`receiver.acceptAllRoutingInput() || (receiver.getAcceptedChannels().contains(targetChannelName) && receiver.acceptsPin(pin))`。
  3. 从本端口 `signalInputChannels.get(new SignalSlotKey(channelName, pin.id()))` 读出 `sender` 对应值，若与对侧接收者 `SignalSlotKey(targetChannelName, pin.id())` 中同 `sender` 的旧值不同，则写入并回调 `receiver.onSignalUpdated(targetChannelName, pin, sender)`。
- **事件车道 `onSignalEvent(channelName, pin, sender, payload)`**：
  1. 同规则求 `targetChannelName`，过滤条件同步校验 `acceptsPin(pin)`。
  2. 调用 `EventDispatch.dispatch(receiver, targetChannelName, pin, sender, payload)` 继续推进。
- **释放传播**：当 `sender` 写入 `EmptySignal.INSTANCE` 到达本端口某 `(channelName, pin)` 时，按同一套值车道转译与过滤规则转发 `EmptySignal.INSTANCE` 至对侧接收者的 `(targetChannelName, pin)`。

#### `ISignalBus`、`AbstractPart` 与 `SubsystemController`

- `ISignalBus#acceptsPin(SignalPin<?>)` 返回 `true`（总线透明承载 `STORAGE`、`ANIM_EVENT` 与业务广播引脚）。
- **值车道**：
  - `pin == SignalPins.STORAGE`：`AbstractPart` / `SubsystemController` 将到达值写入自身 `signalStorage.put(channelName, value)`（仅更新存储，不向普通业务子系统广播，避免 MoLang 反馈值触发业务接收者）。
  - 其余业务 `VALUE` 引脚：**不写入 `signalStorage`**（消除 `AimInputSignal`、`MoveInputSignal` 等控制对象污染 MoLang 存储），调用 `broadcast(channelName, pin, value, originalSender)` 仅分发给满足 `(sub.acceptAllBroadcastInput() || sub.getAcceptedChannels().contains(channelName)) && sub.acceptsPin(pin)` 的订阅者。
  - 注意：`ISignalSender#deliverSignal` 不自动写入 `getSignalStorage()`，统一由总线自身在 `onSignalUpdated` 中按 `pin == SignalPins.STORAGE` 精确落盘（对比 §1.1 现行盲写）。
- **事件车道**：
  - `pin == SignalPins.ANIM_EVENT`：`AbstractPart#onSignalEvent` 调用 `triggerInteractionEvent(channelName)`，`SubsystemController#onSignalEvent` 调用 `assembly.broadcastInteractionEvent(channelName)`；随后按常规广播条件分发给接受 `(channelName, ANIM_EVENT)` 的订阅者。
  - 其余业务 `EVENT` 引脚（如 `DETONATE`、`SHIFT_UP`、`AMMO_SELECT`）：总线**不触发动画事件**，仅按 `(acceptAllBroadcastInput || getAcceptedChannels().contains(channelName)) && acceptsPin(pin)` 经 `EventDispatch` 分发给订阅子系统。
- **`EventDispatch` 重访抑环**：
  - `visited` 容器由 `Map<ISignalReceiver, Set<String>>` 扩展为 `Map<ISignalReceiver, Set<SignalSlotKey>>`，重访判据为 `(receiver, arrivedChannel, pinId)`。同一投递会话内，嵌套事件往同一接收者同频道的不同引脚可正常到达，同三元组重访立即抑制；频道翻译表与引脚集合均为有限集，终止性仍严格成立。

### 2.3 线程契约

- 保持既有双线程铁律不变：
  - 按名发送与按名 `emitSignal`（读首跳表）与 `clearChannelOutputs` 限主线程；
  - 物理线程只允许使用主线程已发布的不可变实例绑定快照调用 `sendSignalToTarget(channel, pin, targetInstance, value)` 与 `emitSignal(channel, pin, targetInstance, payload)`（且不得触发动画状态机）；
  - 物理线程产出的 MoLang 反馈（如 `AbstractSubsystem#publishFeedback`）在主线程 `onTick` 经 `SignalPins.STORAGE` 统一投递。

---

## 3. 全仓引脚词表与独占归属门控

### 3.1 全仓子系统与总线引脚清单

覆盖 Machine-Max 全部现有信号收发类及 ARMS-Core 适配点：

| 域 / 接收者 | 引脚常量（`pinId`） | 值类型 | 车道 | `playerControllable` | 主要发送者 | 说明 |
| :--- | :--- | :--- | :---: | :---: | :--- | :--- |
| **总线（`AbstractPart` / `SubsystemController`）** | `STORAGE` (`storage`) | `Object` | `VALUE` | `false` | `Engine`、`Motor`、`Gearbox`、`AbstractGroundController`、`Coupler`、`Seat`、`AbstractSubsystem#flushPublishedFeedback` | 写入总线 `signalStorage` 供 MoLang `local/global.get` 读取 |
| **总线（`AbstractPart` / `SubsystemController`）** | `ANIM_EVENT` (`anim_event`) | `Void` | `EVENT` | `false` | `InteractBox` | 驱动部件/装配体 Spark-Core 动画状态机事件 |
| **弹头（`WarheadSubsystem`）** | `ARMED` (`armed`) | `Boolean` | `VALUE` | `true` | `ControlBinding`、`GuiToggleAction`、脚本/测试 | 布尔保险：`true` 解保险、`false` 上保险；同步到客户端，见 §4 |
| **弹头（`WarheadSubsystem`）** | `DETONATE` (`detonate`) | `Void` | `EVENT` | `true` | `ControlBinding`、`GuiPulseAction`、脚本/测试 | 手动触发引信，仅在 `isArmed()` 时锁存，见 §4 |
| **地面车控（`AbstractGroundControllerSubsystem`）** | `MOVE` (`move`) | `MoveInputSignal` | `VALUE` | `false` | `AbstractControllableSubsystem`、`BasicAiSubsystem` | 移动主存在引脚，裁决车控唯一 `currentOwner` |
| **地面车控（`AbstractGroundControllerSubsystem`）** | `CLUTCH` (`clutch`) | `Boolean` | `VALUE` | `true` | `AbstractControllableSubsystem` | 离合按住（附属引脚，受 `currentOwner` 门控） |
| **地面车控（`AbstractGroundControllerSubsystem`）** | `HAND_BRAKE` (`hand_brake`) | `Boolean` | `VALUE` | `true` | `AbstractControllableSubsystem` | 手刹按住（附属引脚，受 `currentOwner` 门控） |
| **地面车控（`AbstractGroundControllerSubsystem`）** | `TOGGLE_HAND_BRAKE` (`toggle_hand_brake`) | `Void` | `EVENT` | `true` | `AbstractControllableSubsystem` | 驻车手刹切换（附属引脚，受 `currentOwner` 门控） |
| **地面车控（`AbstractGroundControllerSubsystem`）** | `SHIFT_UP` / `SHIFT_DOWN` (`shift_up` / `shift_down`) | `Void` | `EVENT` | `true` | `AbstractControllableSubsystem` | 升/降挡（附属引脚，受 `currentOwner` 门控） |
| **地面车控（`AbstractGroundControllerSubsystem`）** | `TOGGLE_ENGINE` (`toggle_engine`) | `Void` | `EVENT` | `true` | `AbstractControllableSubsystem` | 引擎启停切换（附属引脚，受 `currentOwner` 门控） |
| **动力源（`EngineSubsystem` / `MotorSubsystem`）** | `THROTTLE` (`throttle`) | `Float` | `VALUE` | `false` | `AbstractGroundControllerSubsystem` | 油门开度（同时接受 `MOVE` 引脚以兼容座位直连驱动） |
| **轮驱（`WheelDriverSubsystem`）** | `WHEEL_CONTROL` (`wheel_control`) | `WheelControlSignal` | `VALUE` | `false` | `CarControllerSubsystem`、`MotorbikeControllerSubsystem` | 车轮驱动与转向（同时接受 `MOVE` 引脚以兼容直连） |
| **履带驱（`TrackDriverSubsystem`）** | `TRACK_CONTROL` (`track_control`) | `TrackControlSignal` | `VALUE` | `false` | `TrackControllerSubsystem` | 履带牵引与制动 |
| **传动（`TransmissionSubsystem`）** | `DIFF_LOCK` (`diff_lock`) | `Boolean` | `VALUE` | `true` | `ControlBinding`、`GuiToggleAction` | 手动差速锁开关 |
| **武器控制器（`WeaponControllerSubsystem`）** | `AIM_FIRE` (`aim_fire`) | `AimInputSignal` | `VALUE` | `false` | `AbstractControllableSubsystem`、`BasicAiSubsystem`、ARMS `MechaControllerSubsystem` | 武器站主存在引脚，裁决唯一归属者与瞄准/开火 |
| **武器控制器（`WeaponControllerSubsystem`）** | `AMMO_SELECT` (`ammo_select`) | `KeyInputMapping` | `EVENT` | `true` | `AbstractControllableSubsystem` | 切弹种（事件车道，受 `currentOwner` 门控） |
| **炮塔驱动（`TurretDriverSubsystem`）** | `TARGET_ROTATION` (`target_rotation`) | `RotationSignal` | `VALUE` | `false` | `WeaponControllerSubsystem` | 炮塔俯仰/偏航伺服目标 |
| **发射器（`LauncherSubsystem`）** | `FIRE_COMMAND` (`fire_command`) | `LauncherSubsystem.FireCommand` | `VALUE` | `false` | `WeaponControllerSubsystem` | 发射器火控与射击命令 |
| **观瞄摄像机（`CameraSubsystem`）** | `TRACKING_TARGET` (`tracking_target`) | `Object`（`Vec3` / `AimInputSignal`） | `VALUE` | `false` | 视点跟踪源 | 目标跟踪点输入 |
| **灯光（`LightingSubsystem`）** | `POWER` (`power`) | `Boolean` | `VALUE` | `true` | `ControlBinding`、`GuiToggleAction` | 灯光开关 |
| **脚本子系统（`ScriptableSubsystem`）** | 自定义（放行全部引脚） | 任意 | `VALUE`/`EVENT` | — | 脚本 / 控制组 | 覆写 `acceptsPin` 为 `true` 并透传 `(channel, pin, sender)` 给 Hook，保持脚本扩展口 |

> 说明：仅参与只读发现、不读取输入槽的子系统（`SeatSubsystem`、`ItemStorageSubsystem`、`AmmoLoaderSubsystem`、`RegenAmmoRackSubsystem`、`SightSubsystem`、`CouplerSubsystem`）继续通过 `getAcceptedChannels()` 参与发现，无需额外声明无关引脚。

### 3.2 单操作者独占子系统的归属门控规则

为防止精细引脚拆分引发“甲在操控、乙按附属键拆台”的操作权分裂，对两类独占子系统建立同一条门控不变量：

1. **`AbstractGroundControllerSubsystem`（车控）**：
   - `updateMoveInputs()` 仅扫描 `MOVE` 引脚，按 `getControlInputKeys()` 档位与 `Signal#priority`（越级量降序 → 频道档位降序 → `ISignalSender#compareSenders` 升序）选出唯一胜出槽，记录 `ownerSender` 与 `ownerPriority`（无有效移动发送者时置 `null` / `-1`），并经 `ownerSender.getSignalOperator()` 解析 `controller` 实体。
   - **附属 `VALUE` 引脚（`CLUTCH`、`HAND_BRAKE`）**：主线程/物理步读取时，只接受满足 `sender == ownerSender || Signal.priorityOf(value) > ownerPriority`（或 `ownerSender == null` 时按常规优先序）的槽位。离合与手刹各自独立读取，彼此互不覆写。
   - **附属 `EVENT` 引脚（`TOGGLE_HAND_BRAKE`、`SHIFT_UP`、`SHIFT_DOWN`、`TOGGLE_ENGINE`）**：在 `onSignalEvent(channel, pin, sender, payload)` 到达时即时执行，但先校验门控：`ownerSender == null || sender == ownerSender || incomingPriority > ownerPriority`（`EVENT` 投递允许 `payload` 携带越级量，或由座位按 `controlGroupSet.priorityOf(channel)` 通过轻量封装/参数传入——本轮在 `onSignalEvent` 保持精简，可在 `EventDispatch` 中按常规事件校验发送者，对车控事件由发送端或 `priority` 比较核对；具体见 §3.3）。
2. **`WeaponControllerSubsystem`（武器站）**：
   - `AIM_FIRE` 引脚延续现有三键排序（`selectInputSlot`），选出唯一 `publishedControl`（含 `sender` 与 `priority`）。
   - `AMMO_SELECT`（`EVENT`）在 `onSignalEvent` 中校验：`publishedControl == null || sender == publishedControl.sender || priority > publishedControl.priority`，使低档位乘员无法在炮长在位时偷换主炮弹种；不设 `WeaponControllerSubsystem#AMMO_SWITCH_CHANNEL` 值槽轮询与手动清槽逻辑。

### 3.3 `EVENT` 车道的越级量传递

为让 `SHIFT_UP`、`TOGGLE_ENGINE`、`AMMO_SELECT` 这类 `EVENT` 引脚同样能识别车长越级（`ControlGroup#priorities`），`EventDispatch` 与 `onSignalEvent` 的处理遵循最小改动原则：
- 当 `ControlGroup#priorityOf(channel) > 0` 时，发送端不另造泛化事件包装类，直接由 `ISignalSender#getEventPriority(String channel)` 或在 `emitSignal` / `onSignalEvent` 签名增加 `int priority` 参数（缺省 0 的便捷重载）——**优先选择在 `onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender, @Nullable Object payload, int priority)` 直接传 `int priority` 原始类型**，零对象分配、零额外包装类，完全契合 `AGENTS.md` 设计节制。

---

## 4. 核心样板：`WarheadSubsystem`（`armed` + `detonate`）

### 4.1 静态属性与默认值

在 `WarheadSubsystemStaticAttr` 增加一个可选布尔字段：
- `default_armed`（JSON 字段名 `"default_armed"`，Java 字段 `defaultArmed`，缺省值 **`true`**）。
- 缺省 `true` 保证所有既有碰炸地雷、挂载炸弹零件与 `WarheadImpactGameTest` 现有行为零回归；需要出厂带保险的型号只需显式写 `"default_armed": false`。
- 同步更新 `WarheadSubsystemStaticAttr#CODEC` 及内置内容包 schema（`syncSchemas`）。

### 4.2 双端权威同步与存档持久化

按既有 `SynchedEntityData` 子系统同步机制（与 `DATA_DETONATE_AT_ID` 同构）增加同步项：

- **同步数据访问器**：
  ```java
  private static final EntityDataAccessor<Boolean> DATA_ARMED_ID =
          SynchedEntityData.defineId(WarheadSubsystem.class, EntityDataSerializers.BOOLEAN);
  ```
  - 在 `defineSynchedData(SynchedEntityData.Builder builder)` 中定义 `builder.define(DATA_ARMED_ID, defaultArmed)`（注：因 `defineSynchedData` 在父类构造期调用，需通过 `attr` 安全读取 `defaultArmed` 或在构造器末用 `synchedData.set(DATA_ARMED_ID, defaultArmed)` 落地初始值——需核对 `AbstractSubsystem` 构造顺序，确保构造时 `this.attr` 已赋值后再 `defineSynchedData` 即可直接读 `attr.getStaticAttribute().isDefaultArmed()`）。
  - 公开只读查询 `public boolean isArmed()` 与服务端写入 `public void setArmed(boolean armed)`；客户端只读同步值，不做写入。
  - 加入 `DATA_ARMED_ID` 会使 `WarheadSubsystem` 访问器数量 +1，因此同步将 `MMPayloadRegistry` 中 `sync` 协议组版本由 `sync:35.0.0` 升至 `sync:36.0.0`。
- **存档持久化**：
  - `TAG_ARMED = "armed"`；
  - `saveData(CompoundTag)` 写入 `data.putBoolean(TAG_ARMED, isArmed())`；
  - `loadData(CompoundTag)` 读取：`setArmed(data.contains(TAG_ARMED) ? data.getBoolean(TAG_ARMED) : staticAttr.isDefaultArmed())`，兼容旧存档与旧蓝图。

### 4.3 引脚声明与行为契约

`WarheadSubsystem#getSignalPins()` 返回 `List.of(SignalPins.ARMED, SignalPins.DETONATE)`：

1. **`SignalPins.ARMED`（`Boolean` / `VALUE`）**：
   - 服务端在 `onSignalUpdated(channelName, pin, sender)` 收到 `pin == SignalPins.ARMED` 且 `controlInputs.contains(channelName)` 时：按 `controlInputs` 频道顺序查当前首个有效 `Boolean` 信号值（忽略 `EmptySignal`）；查到则调用 `setArmed(value)` 并返回 `SignalResult.CONSUME`。
   - **断连/离座保持语义**：若全部来源释放为 `EmptySignal`（如玩家离座、结构断开），保持当前 `isArmed()` 状态不变，不自动拉保险也不自动解保险。
2. **`SignalPins.DETONATE`（`Void` / `EVENT`）**：
   - 服务端在 `onSignalEvent(channelName, pin, sender, payload, priority)` 收到 `pin == SignalPins.DETONATE` 且 `controlInputs.contains(channelName)` 时：调用 `latchDetonation(sender.getSignalOperator(), null, null, null)`。
   - 起爆只在事件车道处理：值车道不消费起爆信号，也不写回 `EmptySignal.INSTANCE` 清槽（对比 §1.1 现行值车道清槽写法）。
3. **保险门控与客户端表现**：
   - 碰撞引信、信号 `detonate` 事件与交互区 `onInteract` 三条起爆路径均收敛至锁存方法 `latchDetonation(...)`（替代现行私有方法 `WarheadSubsystem#arm`，避免与 `isArmed()` 混淆），在入口增加硬门控：`if (!isArmed()) return false;`。
   - **已锁存不可逆**：进入倒计时（`isLatched() == true`）后，再次写入 `setArmed(false)` 不取消已经启动的倒计时，与既有“引信锁存一次性”契约一致。
   - **客户端交互提示同步**：`isInteractable()` 收紧为 `isActive() && isArmed() && !isLatched()`。因 `DATA_ARMED_ID` 已同步到客户端，准星指向已上保险的弹头交互区时，客户端自动隐藏可交互提示，服务端点击复核同步拒绝。

### 4.4 MoLang 表现读数对齐

`WarheadSubsystem#readPresentationValue(String field)` 现状将 `"armed"` 映射为 `isLatched()`（已触发倒计时）。经检索，全仓内容包 JSON 与测试用例均尚无对 `warhead` 的 `armed` 读数依赖。为避免信号引脚 `armed`、同步状态 `isArmed()` 与 MoLang `armed` 同名异义，本计划将其统一收口为：

| MoLang 字段名 | 语义 | 取值 |
| :--- | :--- | :--- |
| `armed` | 保险状态（与 `DATA_ARMED_ID`、`SignalPins.ARMED` 同义） | `1.0` 已解保险、`0.0` 已上保险 |
| `latched` | 引信锁存状态（对应 `isLatched()`） | `1.0` 已触发（倒计时中或已到期）、`0.0` 尚未触发 |
| `fuse` | 距起爆剩余 tick（不变） | 非负 tick；无倒计时时缺读数（`Double.NaN`） |

同步更新 `content-check.gradle` 第 19 条词表（`'machine_max:warhead': ['armed', 'latched', 'fuse']`）以及 `Machine-Max_Builtin` 下的中英文 MoLang 零件文档，并执行 `./gradlew --offline syncDocs`。

---

## 5. `ControlBinding` / `AbstractGuiAction` 适配、协议版本与兼容性

### 5.1 `ControlBinding` 与 `AbstractGuiAction` 补齐 `pin` 字段

- `ControlBinding` 增加 `public final String pin`（JSON 可选字段 `"pin"`，缺省 `""`；网络 `STREAM_CODEC` 同步读写字符串）。
- `AbstractGuiAction`（及其子类 `GuiPulseAction`、`GuiToggleAction`、`GuiSliderAction`）同步增加 `public final String pin`（JSON 可选字段 `"pin"`，缺省 `""`；网络 `STREAM_CODEC` 同步读写字符串）。
- 投递逻辑（`AbstractControllableSubsystem#sendBindingSignal` 与 `GuiActionPayload#serverHandler`）：
  1. 按 `SignalPins.byId(pin)` 解析目标引脚（为空或未知 `pin` 时记一条 WARN 并安全跳过，不崩溃）。
  2. 严格按引脚车道投递：
     - `BindingAction.PRESS` / `GuiPulseAction`：要求 `pin.lane() == SignalLane.EVENT`，调用 `emitSignal(channel, pin, targetName, null, priority)`；
     - `BindingAction.HOLD`：要求 `pin.lane() == SignalLane.VALUE`，按下发 `Boolean.TRUE`（若 `valueType == Float.class` 发 `1.0f`），松开发 `EmptySignal.INSTANCE`；
     - `BindingAction.TOGGLE` / `GuiToggleAction`：要求 `pin.lane() == SignalLane.VALUE` 且接受 `Boolean`（或 `Float`），翻转后发 `Boolean`（或 `1.0f / 0.0f`）；
     - `GuiSliderAction`：要求 `pin.lane() == SignalLane.VALUE` 且接受 `Float`，发送 `slider.getValue()`。
- 协议版本同步：因 `ControlBinding.STREAM_CODEC` 与 `AbstractGuiAction.STREAM_CODEC` 线格式变化（由 `ControlGroupSetEditPayload` 使用，属 `misc` 注册表），同步升级 `misc:6.0.0 → misc:7.0.0`。

### 5.2 既有 `ControlGroup` JSON 与内容包零破坏映射

本轮不改动 20 份官方 `control_groups/*.json` 的字段形态，发送端（`AbstractControllableSubsystem`）按标准类目自动映射到固定引脚：

| 既有控制组表 | 自动投递的 `SignalPin` | 说明 |
| :--- | :--- | :--- |
| `move_targets` | `SignalPins.MOVE`（`VALUE`） | 自动携带 `ControlGroup#priorities` 越级量 |
| `regular_targets` | 按 `KeyInputMapping` 分别投递：`CLUTCH` / `HAND_BRAKE`（`VALUE`）或 `TOGGLE_HAND_BRAKE` / `SHIFT_UP` / `SHIFT_DOWN` / `TOGGLE_ENGINE`（`EVENT`） | 同一条 `crew_driver_regular` 频道下各引脚彻底隔离，互不覆写 |
| `view_targets` / `main_weapon_targets` / `secondary_weapon_targets` | `SignalPins.AIM_FIRE`（`VALUE`） | 沿用现有复合信号与三键排序，零改动 |
| 弹种切换按键（`NEXT/PREV/SELECT_AMMO_TYPE_*`） | `SignalPins.AMMO_SELECT`（`EVENT`，沿当前活动武器控制器的到达频道发送） | 替代 `AMMO_SWITCH_CHANNEL` 值槽，自动受 `WeaponController` 归属门控 |

### 5.3 ARMS-Core 配套同步（仅 4 处发送点）

`../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/mech/subsystem/MechaControllerSubsystem.java` 同步更新：
- 覆写 `getSignalOperator()` 返回有效控制玩家（`targetSensorObserver()`）；
- 投递 `AimInputSignal` 的 2 处调用传入 `SignalPins.AIM_FIRE`；
- 失权清频的 2 处改用 `sendSignalToTarget(channel, SignalPins.AIM_FIRE, controller, EmptySignal.INSTANCE)` 或 `clearChannelOutputs`。

---

## 6. 分步实施顺序

每一步保持全仓可编译、逻辑自洽：

1. **P1：信号层单轨原语（`common/mech/signal/` + 总线）**
   - 建立 `SignalLane`、`SignalPin`、`SignalSlotKey`、`SignalPins`；
   - 改造 `ISignalReceiver`、`ISignalSender`（含 `getSignalOperator`、`clearChannelOutputs`）、`ISignalBus`、`SignalPort`、`EventDispatch`；
   - 改造 `AbstractPart`、`SubsystemController`（区分 `STORAGE`、`ANIM_EVENT` 与业务引脚）及 `AbstractSubsystem`（`signalInputChannels` 键类型、`flushPublishedFeedback` 走 `STORAGE`）。
2. **P2：全仓存量收发点单轨迁移**
   - 迁移 `AbstractControllableSubsystem`、`SeatSubsystem`、`BasicAiSubsystem`、`WeaponControllerSubsystem`、`TurretDriverSubsystem`、`LauncherSubsystem`、`CarControllerSubsystem`、`MotorbikeControllerSubsystem`、`TrackControllerSubsystem`、`WheelDriverSubsystem`、`TrackDriverSubsystem`、`EngineSubsystem`、`MotorSubsystem`、`GearboxSubsystem`、`TransmissionSubsystem`、`CameraSubsystem`、`CouplerSubsystem`、`LightingSubsystem`、`ScriptableSubsystem`、`InteractBox`；
   - 同步迁移 `ControlBinding`、`AbstractGuiAction` 子类与 `GuiActionPayload`，升级 `misc:7.0.0`。
3. **P3：车控归属门控与驾驶引脚拆解（样板 1）**
   - `AbstractGroundControllerSubsystem` 实现 `MOVE` 主引脚定 `ownerSender / ownerPriority`，拆出 `CLUTCH` / `HAND_BRAKE` / `TOGGLE_HAND_BRAKE` / `SHIFT_UP` / `SHIFT_DOWN` / `TOGGLE_ENGINE` 独立处理并接入归属门控；
   - `WeaponControllerSubsystem` 迁移 `AMMO_SELECT` 为事件引脚并接入归属门控。
4. **P4：`WarheadSubsystem` 双引脚试点与同步（样板 2）**
   - `WarheadSubsystemStaticAttr` 增加 `default_armed`（缺省 `true`）；
   - `WarheadSubsystem` 增加 `DATA_ARMED_ID` 同步、NBT 读写、`SignalPins.ARMED` 与 `SignalPins.DETONATE` 处理、`isInteractable()` 保险门控与 `readPresentationValue` 对齐，升级 `sync:36.0.0`；
   - 更新 `content-check.gradle` 第 19 条、MoLang 文档与 schema（执行 `syncSchemas` 与 `syncDocs`）。
5. **P5：测试重写与跨仓回归**
   - 迁移既有单测与 GameTest 至新单轨签名，并加入 §7 所列专项契约用例；
   - 同步更新 ARMS-Core `MechaControllerSubsystem` 的 4 处调用点；
   - 跑通 MM `test`、`checkSchemas`、`checkDocs`、`checkContent`、`runGameTestServer` 以及 ARMS-Core 源码联调 `test`（`-ParmsUseUpstreamSources=true`）。

---

## 7. 自动化测试与验收矩阵

| 编号 | 覆盖层 | 验收场景与断言 | 落点 |
| :--- | :--- | :--- | :--- |
| T01 | JUnit 单测 | 同一频道、同一发送者写入两个不同 `VALUE` 引脚互不覆写；释放其一或调用 `clearChannelOutputs` 行为精确 | `SignalPinContractTest`（新建） |
| T02 | JUnit 单测 | `SignalPin` 车道与类型守卫：对 `EVENT` 引脚调值发送、对 `VALUE` 引脚调 `emitSignal`、或传入错误类型值均被拒绝不污染槽位 | `SignalPinContractTest` |
| T03 | JUnit 单测 | `SignalPort` 跨零件转发：仅转译 `channel`，`pin` 原样透传；`EventDispatch` 对同 `(receiver, channel, pin)` 抑环，对同 `(receiver, channel)` 不同 `pin` 放行 | `SignalPinContractTest` / `SignalTargetResolutionTest` |
| T04 | JUnit / GameTest | 总线隔离：`SignalPins.STORAGE` 写入 `signalStorage` 不广播给业务子系统；业务引脚广播给匹配 `(channel, pin)` 的订阅者且不污染 `signalStorage`；`SignalPins.ANIM_EVENT` 触发部件/装配体动画事件，业务事件不触发动画事件 | `PartSignalBusGameTest` |
| T05 | GameTest | `WarheadSubsystem` 保险关闭（`ARMED = false`）：同步至客户端后 `isArmed() == false` 且 `isInteractable() == false`；撞击引信面、发 `DETONATE` 事件、点击交互区均**不**锁存；存档重载保持保险关闭 | `WarheadImpactGameTest` |
| T06 | GameTest | `WarheadSubsystem` 同频道双引脚：同一 `warhead_control` 频道先写 `ARMED = true` 解保险，再发 `DETONATE` 事件立即锁存/起爆（无需清槽）；在倒计时中再写 `ARMED = false` 不取消已锁存的倒计时；同频道上混发其他引脚（如 `MOVE`）绝不误触发引爆 | `WarheadImpactGameTest` |
| T07 | GameTest | `WarheadSubsystem` 归属与离座保持：`ControlBinding`（`TOGGLE → armed`、`PRESS → detonate`）与 `GuiToggleAction` / `GuiPulseAction` 经座位触发时正确归属乘客；离座清频（`EmptySignal`）后保持当前 `isArmed()` 不突变 | `WarheadImpactGameTest` |
| T08 | GameTest | `AbstractGroundControllerSubsystem` 同频道无覆写：驾驶员按住 `CLUTCH` 同时触发 `SHIFT_UP` 事件，换挡生效且离合仍保持接合状态不被清空 | `CarControlFeedbackGameTest`（或新建驾驶引脚测试） |
| T09 | GameTest | 车控与武器站归属门控：驾驶员在位时低档位车长发 `HAND_BRAKE` / `SHIFT_UP` / `TOGGLE_ENGINE` 被拒；车长越级（`priority = 1`）或驾驶员离座后立即生效；炮长在位时低档位乘员发 `AMMO_SELECT` 被拒 | 车控 / 武器站 GameTest |
| T10 | 构建与联调 | MM 全量 `.\gradlew --offline test checkSchemas checkDocs checkContent runGameTestServer` 通过；ARMS-Core `.\gradlew --offline -ParmsUseUpstreamSources=true test` 通过 | CLI 全量回归 |

---

## 8. 开工前确认点

在动手修改代码前，请确认以下两处细节：

1. **MoLang `warhead` 表现字段语义对齐（§4.4）**：是否同意将 `readPresentationValue` 的 `armed` 由现行 `isLatched()` 切换为读取保险状态 `isArmed()`，并加入 `latched` 读取引信锁存状态 `isLatched()`（已核查全仓内容包与测试均无既有引用），使信号引脚、同步数据与 MoLang 三处 `armed` 同名同义？
2. **弹头交互区受保险约束（§4.3）**：已上保险（`isArmed() == false`）的弹头，交互区点击 `onInteract` 同样被拦截且客户端隐藏交互提示（必须先解保险才能手点起爆），是否符合预期？

---

## 9. 实施与验收记录（2026-12-23）

- **确认点决议**：§8 两项细节均已确认按方案实施；手刹在车控侧进一步分离为按住型 `SignalPins.HAND_BRAKE`（`VALUE`）与驻车切换型 `SignalPins.TOGGLE_HAND_BRAKE`（`EVENT`）。
- **核心落地**：
  - `common/mech/signal/`：`SignalLane`、`SignalPin`、`SignalPins`（21 个内置引脚）、`SignalSlotKey`、`SignalChannel`（每发送者值与越级量）、`ISignalReceiver`、`ISignalSender`（`getSignalOperator`、`clearChannelOutputs`、`resolveTargets(channel, pin)`、发送边界车道与类型守卫）、`ISignalBus`、`SignalPort`、`EventDispatch`；移除 `RegularInputSignal`。
  - 总线隔离：`AbstractPart` 与 `SubsystemController` 将 `SignalPins.STORAGE`、`SignalPins.ANIM_EVENT` 与业务引脚严格分流。
  - 车控与武器站：`AbstractGroundControllerSubsystem` 实现 `MOVE` 主引脚三键选主与 6 个附属驾驶引脚的归属门控；`WeaponControllerSubsystem` 迁出 `AMMO_SWITCH_CHANNEL`，改为 `SignalPins.AMMO_SELECT` 事件引脚并受 `AIM_FIRE` 归属门控；`AbstractControllableSubsystem` 抽出 `executeGuiAction` 并对 `AMMO_SELECT` 做按控制器去重。
  - 弹头样板：`WarheadSubsystemStaticAttr#defaultArmed`（缺省 `true`）、`WarheadSubsystem#DATA_ARMED_ID` 双端同步与 NBT `armed` 持久化、`ARMED`/`DETONATE` 双引脚、离座 `EmptySignal` 保持、`isInteractable()` 保险门控与 MoLang `armed`/`latched`/`fuse` 对齐。
  - 协议与配置：`ControlBinding` / `AbstractGuiAction` 子类与 `PanelConfigEditor` 补齐 `pin` 字段；协议组升至 `misc:7.0.0` 与 `sync:36.0.0`；`syncSchemas`、`syncDocs` 同步全包副本。
  - ARMS-Core 同步：`MechaControllerSubsystem`（`getSignalOperator` + 4 处 `SignalPins.AIM_FIRE` 发送/清理）与 `ArmsCore.ArmsSubsystemController#onSignalEvent`（仅 `SignalPins.ANIM_EVENT` 触发交互动画广播）。
- **自动化验证**：
  - Machine-Max：`.\gradlew --offline test checkSchemas checkDocs checkContent`（含 `SignalPinContractTest` 与迁移后的信号单测，共 923 项单测全绿）；`.\gradlew --offline runGameTestServer`（含 T04–T09 专项用例，144/144 项必需 GameTest 全绿）。
  - ARMS-Core：发布本地 `Machine-Max` 后执行 `.\gradlew --offline -Pspark_core_dir=__none__ test` 全绿（因本地离线缓存不含 `Spark-Core` 所需的 Kotlin `2.0.21` 插件，联调跳过 `Spark-Core` 源码替换、直接针对本次 `Machine-Max` 构建运行）。
  - 剩余项：客户端实机界面与手感验收（弹头保险交互提示隐藏/显隐、车控离合与双模式手刹手感）。
