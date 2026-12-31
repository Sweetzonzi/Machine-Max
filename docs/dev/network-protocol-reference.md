# 网络载荷线格式与同步协议参考

> 对应源码目录：`src/main/java/io/github/sweetzonzi/machine_max/network/`。协议组总览、线程边界与反模式见同目录 [AGENTS.md](../../src/main/java/io/github/sweetzonzi/machine_max/network/AGENTS.md)。

## 一、核心载荷线格式细则

- **装配体同步（`AssemblySync` / `VehicleAssemblySyncPayload`）**：
  - 由各宿主在主线程收集；MM 在 `ObjectManager.onPostTick` 后发 `VehicleAssemblySyncPayload`，附属模组自行注册载荷并调一次 `AssemblySync.collectChanges`。
  - 公共段：UUID + VarInt 条目头（低位 `REPEAT_POSE`，其余位为子件条目数）。每项含子件 VarLong ID、三位标记、以 `255` 结尾的字段表，再按标记读连接点（`AssemblySync#collectMember` 按 `SubPart#orderedConnectors` 序）、做旧（仅 `rootSubPart`）、制造状态。
  - 成员及整组位姿不变时置 `REPEAT_POSE` 复用上份权威位姿并推进一次；首次、结构变化、位姿变化、复位及每 20 tick 校正带完整位姿。挂入使用不消费脏位的 `AssemblySync.snapshot`。
- **载具弹痕与维修**
  - `SubPartHitEffectPayload` 对当前载具的订阅者逐片发送，每片至多 64 条。包头为子件编号和计数 VarInt，计数的第 7 位表示仅回放。每项为碰撞箱骨骼名排序索引 VarInt、结果与反馈字节、可选投射物编号 VarInt、留痕及闪光字节。留痕位占最高位，闪光占低 7 位。获准留痕时编码质心系位置和入射、法线两个八面体方向。每轴单位为 1/1024 格，首轴为 -32768 时后随三个 float，各方向占 4 字节。其他接触写世界轴偏移及喷射向量各三个 float。近战与外部投射物的局部接触省略编号，解码值为零，直接按 0.09 格基础短边计算。两端在留痕时按命中箱有效材料选图，挂入快照和实车存档保留最终纹理及位姿，长短边均可达到 1.25 格。
  - `ProjectilesHitPayload` 只负责弹道校正与回放所需的碰撞信息。`VehicleAssemblySyncPayload` 在车况表后写 VarInt 段头，低位表示挂入快照，高位为子件数。快照按子件编号发送队列长度、非空队列的资源表及有序位姿。每个子件独立保留最近 64 条，空表清空。维修增量按子件编号发送队首清理数，64 表示清空。若有待发维修，在下一批该部件的留痕接触前发送。单独的维修通知不改变位姿基线。
- **普通部件存档与蓝图布局（`RegularPartData#STREAM_CODEC`）**
  - 组装形态后依次写 `destroyed`、`destroy_time`、纹理名、子件状态映射和 `staleness`。结构登记与蓝图流不传弹痕。实车存档的 `hit_decals` 以子件名索引资源表和位姿。两组协议使用 `sync:49.0.0`、`misc:10.0.0`。
- **控制组与设备目标值**
  - 切组使用 `ControlGroupSelectPayload`，三个 VarInt 依次为子件 ID、子系统序号和活动子组索引（-1 只启用基础组）。服务端使用该宿主的控制组集合，设备动作由整套集合共享。配置编辑器通过 `ControlGroupSetEditPayload` 提交完整配置。
  - `GuiActionPayload` 依次编码上述宿主地址、动作序号 VarInt、动作类型字节、目标值 float 和动作请求序号 VarInt。服务端校验实际操作者，客户端按动作序号和请求序号匹配最新回执，接管快照与脉冲的请求序号为 0。开关按 0 或 1 赋值，滑条按实际量程限制范围和步长，脉冲只发一次无负载事件。接管座位和处理设备请求时，服务端向操作者发送对应开关及滑条目标值，客户端只更新控件状态。
- **武器批次与同步字段**：
  - `ProjectileTablePayload` 在装配体与弹丸之前建立弹种数字编号（0 号为空）。`SubsystemSyncPayload` 全量单独落地，增量合并末值并按序消费 `FIRE` / `MARK` 事件；弹丸生成包仅合并连续且原点完全相同的条目。
  - `EngineSubsystem#SOUND_THROTTLE_ID` 同步 FMOD 油门开度；`TrackLinkData#STREAM_CODEC` 依次编码 `clockwise`、`track_type`、`link_count`。
- **锁定请求（`TargetLockPayload` / `TargetLockClearPayload`）**：
  - 以两个 VarInt 指定 `(subPartId, subsystemIndex)`，锁定请求后接 `TargetIdentity`。服务端校验可交互子零件与 `isControlledBy(player)`，无效或越权静默丢弃；锁定按确认观察源复核，清锁不校验获取能力。下行同步可空目标身份（座椅用 `DATA_TARGET_LOCK_ID`），持锁来源与冻结距离仅在服务端。
- **履带闭合请求（`TrackCloseRequestPayload`）**：
  - 上行携带载具 UUID、型号 id 与按铺设序排列的 `TrackMemberRef`（主动轮首位）；草稿与预览仅存在于客户端 `client/track/TrackLayingClient.java`（绑在手持履带物品上，成员表变化重发、同份 0.5 s 节流）。
  - 服务端不存草稿，收到后重做全部校验（手持物品型号一致、载具/型号有效、成员按序在载具内且有轮半径/未被占用/无重复、数量在 `TrackLink.MIN_MEMBERS`..32、玩家距最近成员 ≤ 6 m），任一不成立即整包拒绝并打 WARN（不静默过滤），通过后按 `assemble → 扣料 → 注册` 建带。
- **战果协议（`research:7.0.0`）**：
  - 实体命中/击杀按分数、可选实体 ID、可选宿主子零件 ID、可选座椅声明序编码（均以存在位 + 非负 VarInt）。宿主仅发给同维度允许回放的责任玩家，座椅序号仅在内构模式发送。
