# common/mech/signal/ — 信号系统

**范围**：强类型信号引脚（`SignalPin`）、值/事件双车道、通道与端口路由、两级总线与操作权仲裁。完整内置频道表、`resolveTargets` 重载与交互区布线细则见 [docs/dev/signal-reference.md](../../../../../../../../../../docs/dev/signal-reference.md)。

## 双车道信号流

```
值车道（VALUE，写输入槽）：
  ISignalSender ──(channel, pin, value, priority)──► 首跳表（直连 / SignalPort 仅转译 channel / ISignalBus）
    └── ISignalBus（local = AbstractPart，global = SubsystemController）
          ├── pin == SignalPins.STORAGE ──► 写总线 signalStorage（MoLang 读，不广播业务订阅者）
          └── 业务 VALUE 引脚 ──► 匹配频道与引脚的订阅者 SignalChannel[(channel, pinId)] → onSignalUpdated()

事件车道（EVENT，瞬时脉冲，不写槽、不进 MoLang）：
  ISignalSender#emitSignal(channel, pin, payload, priority) ──► 同一首跳表
    ├── SignalPort ──► 仅转译 channel，原样透传 pin 与 priority
    └── ISignalBus#broadcastEvent ──► 总线自身（ANIM_EVENT 触发动画）+ 匹配订阅者 onSignalEvent()
```

事件环路按 `(接收者, SignalSlotKey(到达频道, pinId))` 在 `EventDispatch` 投递会话中去重终止。

## 核心约定

- **单轨强类型引脚**：所有发送/发射入口必须同时传 `(channel, pin)`，在发送边界校验 `lane` 与 `acceptsValue`，非法调用静默拒绝并记错误日志。
- **信号直送与 `SignalChannel`**：`SignalChannel extends ConcurrentHashMap`，按发送者保存值与越级量 `priority`；输入槽表按 `SignalSlotKey(channel, pinId)` 隔离同频道的不同引脚。`ISignalSender#clearChannelOutputs(channel)` 释放本发送者在该频道的全部 `VALUE` 槽；`getSignalOperator()` 统一提供操作者实体。
- **三键排序与主引脚归属门控**：控制器读主输入引脚时按「越级量降序 → 频道档位降序 → 发送者稳定序（`ISignalSender#compareSenders`）」选出唯一归属者：
  - `WeaponControllerSubsystem` 以 `SignalPins.AIM_FIRE` 定归属（同归属跨频道扳机取或），并以此门控 `SignalPins.AMMO_SELECT` 事件。
  - `AbstractGroundControllerSubsystem` 以 `SignalPins.MOVE` 定归属，门控离合/手刹/换挡/启停等附属引脚。
- **驱动线不做仲裁**：`TurretDriverSubsystem#getTarget()` 按 `control_inputs` 顺序取首个 `RotationSignal`（`RotationSignal#withPriority` 返回自身）。**一台驱动同一时刻只能有一个火控发布者**；开火线（`FireCommand`）由 `LauncherSubsystem#getWinningFireCommand` 走三键排序，可多火控共享。
- **无值标记 `EmptySignal`**：表示「来源仍在、当前无值」（离座、松键、释放执行器）；事件车道不使用 `EmptySignal`。
- **同 Part 一律具名直连**：`setTargetFromNames` 作用域为整个 Part（跨子零件可达），内部连接点（`"internal": true`）禁止配 `signal_targets` / `signal_translations`（`checkContent` 判失败）；连接点只用于跨 Part。
- **端口表在接收侧**：`SignalPort` 转发与 `resolveTargets` 均读取**对侧（接收方零件）**连接点的 `signal_translations` 与 `signal_targets`，并校验接收者接受列表。
- **交互区只发不收**：`InteractBox` 不实现 `ISignalReceiver`，不可作为信号目标；点击先沿事件线 `emitSignal(频道, ANIM_EVENT, null)`，再按序调用终端 `onInteract`。
- **线程约束**：按名 `emitSignal` 仅在主线程；物理步只按实例发给不触碰动画状态机的接收者。

## 反模式

- **严禁在信号处理中阻塞**：`onSignalUpdated` / `onSignalEvent` 在主线程同步运行，避免耗时操作。
- **严禁构造信号循环**：接收方处理信号时不得把同一信号回发给发送方。
- **严禁绕过操作权越级量**：高越级量输入（如车长越权/玩家输入）必须优先于低越级量来源。
- **严禁以 `getName()` 做信号路由**：路由名必须取 `ISignalReceiver#getSignalAddress()`，保留地址为 `"local"` 与 `"global"`。
