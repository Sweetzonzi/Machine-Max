# common/mech/ — 载具核心域

**范围**: 载具物理、组装、子系统、信号、控制绑定、能源、投射物。

## 结构

```
common/mech/
├── assembly/                   # IPartAssembly、AssemblyTopology、JointGraph、JointFrames 与 ConnectionData
├── part/                       # AbstractPart、SubPart、部件种类与工厂
│   ├── regular/                # RegularPart、RegularPartType、RegularPartData
│   ├── attr/                   # 变体、子零件、连接点、碰撞箱与材质属性
│   ├── buoyancy/               # 浮力几何、浮箱条件与施力
│   ├── collision/              # 碰撞结算与表现
│   ├── connector/              # 连接点及其约束
│   ├── damage/                 # 装甲、命中队列、破片与冲量
│   ├── data/                   # SubPartData、CustomConnectorData、MMDamageExtensions
│   ├── event/                  # 连接点与子零件事件
│   └── interact/               # HitBox、InteractBox、InteractBoxes
├── vehicle/                    # 载具宿主和载具专用行为，见 vehicle/AGENTS.md
│   ├── buoyancy/               # 客户端车体与履带水线 VehicleWaterContact
│   ├── data/                   # VehicleData、BlueprintData、AssemblyData
│   ├── event/                  # 载具与履带事件
│   ├── fitting/                # 配件类型
│   ├── roi/                    # 载具关注范围
│   └── track/                  # 履带装配与物理
├── subsystem/                  # 24 种已开放子系统 — 见 subsystem/AGENTS.md
│   └── attr/                   # SubsystemKinds（类型登记表）、SubsystemCodecs、WorkingState、动态/静态属性
├── signal/                     # 信号系统 — 见 signal/AGENTS.md
├── control/                    # 控制绑定：ControlBinding, ControlGroup, ControlGroupSet, GuiAction ...
├── energy/                     # 能源系统：EnergyGrid, MechPower, IEnergyStorage ...
├── projectile/                 # 数据驱动投射物系统 — 见 projectile/AGENTS.md
├── molang/                     # MoLang 表达式上下文：MechMolangContext
├── ObjectManager.java          # 按维度注册 VehicleCore
├── DestroyableObject.java      # 可破坏对象基类
└── DestroyableRigidObject.java # 可破坏物理对象基类
```

## 快速定位

| 任务 | 文件 | 说明 |
|------|------|------|
| 修改载具拓扑 | `assembly/AssemblyTopology.java`、`vehicle/VehicleCore.java` | 成员、连接和分量由拓扑管理，合并与分裂由宿主执行 |
| 修改装配体契约 | `assembly/IPartAssembly.java` | 成员管理、连接、伤害通告和物理激活 |
| 修改物理体 | `part/SubPart.java` | 刚体、碰撞、气动力、浮力和弹道协议入口 |
| 修改组装/配方 | `part/regular/RegularPart.java` | 供料、制造进度和耐久传递 |
| 新增连接器类型 | `part/connector/AbstractConnector.java` | 关节（New6Dof）、信号端口、完整性 |
| 修改碰撞 | `part/collision/CollisionHandler.java` | 地形、实体、载具间碰撞和 Create 兼容 |
| 修改命中与装甲 | `part/damage/SubPartDamageHandler.java`、`part/damage/SubPartArmor.java` | 子零件命中结算和穿甲规则 |
| 新增信号类型 | `signal/Signal.java` | 继承基础类，注册到 ISignalReceiver/Sender |
| 添加控制绑定 | `control/ControlBinding.java` | 按键 → 网络包 → 信号映射 |
| 修改能源网格 | `energy/EnergyGrid.java` | 直流总线、优先级负载卸载 |
| 新增投射物行为 | `projectile/ProjectileManager.java` | SoA 数组、rayTest、BFDamageApi |
| 修改 MoLang 上下文 | `molang/MechMolangContext.java` | `local.*`（Part）/ `global.*`（装配体）表达式，供动画/粒子/HUD 使用 |
| 修复物理线程崩溃 | `vehicle/VehicleCore.java` | 勿用运动学模式冻结参与关节的刚体；移出刚体前先摘约束 |

## 约定

- **线程模型**：Javadoc 标注 `主线程`（20tps）vs `物理线程`（Bullet 物理步进）。
- **累加器模式**：物理线程入队到 `ConcurrentLinkedQueue`；主线程在 `settleAccumulatedDamage()` 与 `handleAccumulated*()` 中清空。
- **Volatile 快照**：`CollisionEffectManager.latestWheelSnapshot` — 物理写，主读。
- **双数学库**：物理用 JME（`com.jme3.math.*`），渲染用 JOML（`org.joml.*`）。通过 `SparkMathKt.*` 转换。
- **SignalChannel extends ConcurrentHashMap**：通过继承实现线程安全。
- **EnergyGrid**：生产/消费者用 `CopyOnWriteArraySet`；供应比例用 `ConcurrentMap`。
- **机械功率流**：Engine/Motor → Gearbox → Transmission → WheelDriver/JointDriver，通过连接器上的 MechPowerPort 传递。
- **公共动画体归属**：`AbstractPart<T> implements IAnimatable<AbstractPart<?>>`（共享 `ModelPose`），`SubPart` 只负责刚体与骨骼子树渲染；动画 tick 由 `VehicleCore` 驱动、双端且两侧同门控。
- **信号寻址**：`ISignalReceiver.getSignalAddress()` 参与路由，保留地址 `"local"` = Part、`"global"` = 装配体；`getName()` 仅身份/日志。
- **下发的载具数据取内存现状**：登录补发与客户端维度请求都调 `ObjectManager.snapshotVehicles(Level)`，按 `levelVehicles` 当场序列化；`levelVehicles` 与 `LEVEL_VEHICLES` 存的是同一个集合，但后者只在载具增删与世界存档时重写，焊接、拆件都不刷新，读它会把旧结构发给新加入的客户端。持久化与重启恢复仍用 `LEVEL_VEHICLES`。
- **活跃资格按本端 Level 管理**：双端的载具、子零件和客户端位姿推进都读本端活跃表。`VehicleCreatePayload` 只登记结构与 ID；`VehicleActivityPayload` 控制接收方副本的摘挂。服务端提交激活后先发运行时全值（包括默认值，不消费脏标记），再发挂入通知。

## 反模式

- **严禁在主线程直接操作物理体**：使用 `getPhysicsLevel().submitImmediateTask(PPhase.ALL/PRE, ...)`。
- **严禁在 `partNet` 之外使用 `synchronized`**。拓扑锁位于 AssemblyTopology，保护结构修改与关节图快照构造。其余共享集合使用并发集合。
- **严禁混用 JME 和 JOML**：始终通过 `SparkMathKt.*` 转换。
- **严禁忽略 `DestroyableRigidObject.updateLock`**：服务端→同步数据期间置 `true`，防止反馈循环。

## 公共部件 API

公共机械基础位于 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/AbstractPart.java#AbstractPart`；RegularPart 持有普通部件的材料、制造和载具专属规则。VehicleCore 的拓扑只接受 RegularPart，SubPart 与公共子系统通过公共行为契约访问部件。

类型注册、完整／骨架恢复、暂存校验发布、宿主代理及测试方式见 `docs/部件公共基础接入.md`。该路径以仓库根为基准。动画由装配体安排，每个主线程发布相位和物理混合步各执行一次。
