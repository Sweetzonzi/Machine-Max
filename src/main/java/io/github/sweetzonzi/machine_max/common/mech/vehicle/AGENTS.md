# common/mech/vehicle/ — 载具聚合根

公共部件和子零件位于 `../part/`，宿主契约与连接记录位于 `../assembly/`。本包负责载具的生命周期、拓扑、放置、履带和同步关注范围。

## 结构

```
vehicle/
├── VehicleCore.java            # 实现 IPartAssembly 的载具宿主
├── VehicleAssemblyHelper.java  # 组装与连接点匹配
├── VehicleAssemblyServerHelper.java
├── VehiclePlacementService.java
├── PartPlacementCollision.java # 放置时的占位检测
├── CollisionManager.java       # 实体碰撞冲量管理
├── buoyancy/                   # 客户端车体与履带水线 VehicleWaterContact
├── data/                       # VehicleData、BlueprintData、AssemblyData 与做旧配置
├── event/                      # 载具结构、分裂与履带事件
├── fitting/                    # 配件与履带型号
├── roi/                        # 载具关注范围与同步分级
└── track/                      # 履带装配、材料扇区、动力与水面作用
```

## 快速定位

| 任务 | 文件 | 说明 |
|------|------|------|
| 修改载具生命周期 | `VehicleCore.java` | 聚合根：创建、销毁、合并、分裂、物理世界注册 |
| 修改拓扑图 | `../assembly/AssemblyTopology.java` | 管理成员、平行边、同件动态自环和连通分量。VehicleCore 执行拆分与合并 |
| 修改零件物理体 | `../part/SubPart.java`、`../part/AerodynamicsHandler.java`、`../part/buoyancy/BuoyancyHandler.java` | 刚体、碰撞形状、气动力、浮力 |
| 修改装配/耐久 | `../part/regular/RegularPart.java` | 供料、制造进度、耐久传递 |
| 修改部件类型数据 | `../part/regular/RegularPartType.java` | JSON Codec + StreamCodec，注册名→数据查找 |
| 新增连接器类型 | `../part/connector/AbstractConnector.java` | 继承、实现关节类型和信号端口 |
| 修改碰撞逻辑 | `../part/collision/CollisionHandler.java` | 地形高度场、实体碰撞、Create 兼容 |
| 修改碰撞特效 | `../part/collision/CollisionEffectManager.java` | 火花/声音/轮子快照 |
| 修改装甲和伤害 | `../part/damage/SubPartArmor.java`、`../part/damage/SubPartDamageHandler.java` | `SubPart` 接收弹道协议调用，并在整批结算后确认摧毁状态 |
| 修改命中表现 | `../part/damage/SubPartDamageHandler.java`、`../part/damage/ImpactFlash.java`、`../../../network/handler/SubPartHitEffectHandler.java` | 服务端按单次接触耗能或原始伤害估算亮度。客户端按碰撞箱身份取材质 `visual.particles`、`visual.impact_light` 与 `sounds`，击穿时再叠加弹种声 `sounds.fmod.hit_armour` |
| 新增属性字段 | `../part/attr/SubPartAttr.java` | 加字段 + JSON Codec |
| 新增事件 | `event/`、`../part/event/` | 载具与履带事件放在载具包，连接点与子零件事件放在公共部件包 |
| 修改交互框 | `../part/interact/InteractBox.java` | 玩家右键交互：结构变化与载具入世时用 `resolveTargets(channel, true)` 把 `signal_targets` 分成两档——到达总线的频道是事件线（点击经 `emitSignal` 沿实际接线投递），到达子系统的终端是交互目标（点击按声明序调 `onInteract`）；激活 = MoLang 门控 ∧（有事件线 ∨ 任一终端 `isInteractable()`） |
| 修改实体碰撞 | `CollisionManager.java` | 实体碰撞冲量映射 |
| 修复物理线程崩溃 | `VehicleCore.java` | 勿用运动学模式冻结参与关节的刚体；见「已知问题」 |

## 关键类关系

```
VehicleCore (IPartAssembly)
  ├── 持有 RegularPart（模型、动画、MoLang 上下文和涂装由 AbstractPart 管理）
  │     └── 每个部件持有一个或多个 SubPart
  │           ├── 刚体（Bullet Physics via Spark-Core）
  │           ├── N 个 AbstractConnector（连接点）
  │           ├── N 个子系统（SubsystemController 管理）
  │           └── N 个 HitBox / InteractBox
  └── AssemblyTopology<RegularPart>
        ├── partNet 按安装序管理普通部件，边为存档中的动态配对
        └── JointGraph 按子零件展开内部连接与动态配对
```

## 约定

- **线程模型**：Javadoc 标注 `主线程` vs `物理线程`。物理线程操作入队到 `ConcurrentLinkedQueue`。
- **拓扑图线程安全**　主线程操作实时图。物理线程按 UUID 访问只读并发索引 `partMap`，需要稳定的连接关系时取 `getTopology().joints()` 快照。
- **累加器模式**：物理线程入队伤害/冲击/完整性变更；主线程在 `DestroyableObject.postTick()` 的 `settleAccumulatedDamage()` 与连接点的 `handleAccumulated*()` 中清空。
- **Volatile 快照**：`CollisionEffectManager.latestWheelSnapshot` — 物理写，主读。
- **同步数据**：`SynchedEntityData` + 增量同步（byte 255 终结符）。
- **伤害传递链**　`SubPart` 结算命中，`AbstractPart.assemblyDamage` 按部件种类折算，`IPartAssembly.onPartDamage` 将结果交给宿主。载具由 `VehicleCore` 累计伤害。
- **连接器对偶性**：一次连接涉及 2 个 Connector（同类型配对），每个 SubPart 持有一组。
- **序列化**：使用 Mojang Codec（JSON） + StreamCodec（网络）。`data/` 包处理全量序列化。
- **公共动画体归属**：`AbstractPart<T> implements IAnimatable<AbstractPart<?>>`，独占共享 `ModelPose`；由 `VehicleCore` 驱动 `AbstractPart.onTick()`（主线程发布）/ `AbstractPart.onPrePhysicsTick()`（物理线程混合），双端运行且两侧同门控（`inLoadedChunk`）。`setChanged()` 唯一发布者。
- **信号寻址**：`ISignalReceiver.getSignalAddress()` 参与路由，`getName()` 仅身份/日志。保留地址 `"local"` = Part、`"global"` = 装配体。
- **交互区只发不收**：`InteractBox` 不是信号接收者。解析分两档：结果里出现总线实例的频道是**事件线**，点击时经事件车道的 `emitSignal(频道, null)` 沿实际接线投递（`local` 到所属 Part、`global` 到装配体总线并由宿主广播全零件、连接点名到对侧），不写信号槽、不走值车道的 `broadcast`；终端子系统仍按声明序直接调 `onInteract`（`CONSUME` 结束，`FAIL`/`PASS` 继续试下一个）。事件先投、子系统后问，`CONSUME` 不吃掉事件。激活 = `condition` 的 MoLang 门控成立，且至少一条频道到达总线或至少一个 `isInteractable()` 的终端子系统——判据读解析结果而不是配置字面量；客户端据此显示提示，服务端复核。门/盖一类内容统一发 `interact` 一个频道、目标写自己零件的轴与锁扣两个连接点：含义由对侧连接点表解释（门轴把 `interact` 转译成控制器事件名并落 `local`；锁扣直接收 `interact` 交给锁扣子系统），零件因此不必知道自己在车上触发哪个控制器；多个交互区共用一对连接点、对侧按名分发时（如 AE86 车壳→车架→座位）发送侧必须保留各自的具名频道，否则几条线在那一颗连接点上合流。
- **交互区放哪个零件：只管生命周期，不管凑不凑得到**：`fast` 是玩家包围盒与交互区体积的接触判定，`accurate` 是射线命中交互区体积，两者都只看交互区的世界位置，与它挂在哪个零件上无关（`accurate` 另有一条：射线上的任何零件碰撞箱都会排在交互区前面，`getAccurateInteractBox` 遇到非交互区即返回，所以它只适合用在玩家已经身处其中的位置，如座位、货箱）。因此"放哪里"的实际判据只有两条：
  - **提示该随谁消失**：交互区跟着所属子零件销毁，所以放进"它没了这提示就该没"的那个零件——通常是持有目标子系统的车体/座舱，而不是可被打掉的车壳。
  - **接线成本**：同一零件里的目标是一条纯具名引用（`"interact": ["subsystem.…"]`），不依赖连接点配对；跨零件要写连接点名并在对侧配到达频道表，漏配或没接上时交互区静默完全不激活（提示不亮、射线也选不中，只有 F3+B 能看到框还在）。
  跨零件只在"想出提示的那个零件本身就是可拆的独立件、拆掉它就该没有提示"时才值得，典型是可卸下的车门零件。
- **Molang 命名空间**：`local.*` = Part（耐久取 `rootSubPart`、按名寻址连接点/子系统），`global.*` = 装配体（HP/能源/信号存储）。
- **涂装 Part 级统一**：`AbstractPart.applyTexture()` 只做本地状态变更，广播由调用方负责（`SprayCanItem` / `PartPaintPayload`）。
- **乘员碰撞箱与车内伤害路由**：`common/entity/SeatedPassengerBounds.java` 按 `SeatSubsystem#getSeatPointWorldTransform()` 无状态派生坐姿外接 AABB 与敞篷遮挡终点（经 `EntityMixin` 的 `makeBoundingBox` 与 `baseTick` 兜底自愈）；`PartInteractHandler#hurt` 放行 `BFDamageApi.hasContextFor` 标记的本管线伤害，其余外部伤害委托 `MMVehicleEntity#shieldPassenger`（密闭座无条件吸收、敞篷座按零件射线跳过座位自身 `HitBox` 判遮挡）。

## 反模式

- **严禁在主线程直接操作物理体**：始终使用 `getPhysicsLevel().submitImmediateTask(PPhase.ALL/PRE, ...)`。
- **严禁在 `partNet` 之外使用 `synchronized`**。拓扑锁集中在 AssemblyTopology 内部。共享集合使用并发集合。
- **严禁混用 JME 和 JOML**：物理用 JME，渲染用 JOML。通过 `SparkMathKt.*` 转换。
- **严禁忽略 `DestroyableRigidObject.updateLock`**：同步期间置 `true` 防反馈循环。
- **严禁在遍历 SubPart 列表时修改**：使用快照迭代器或 `CopyOnWriteArraySet`。
- **不要把 `SubPart` 恢复成世界实体**：载具原版身份由每个 `VehicleCore` 唯一的 `MMVehicleEntity` 承担；模型与精确命中仍按 SubPart 处理。

## 已知问题

- **运动学刚体接约束入世后步进 = 崩溃**（`VehicleCore.java`）。关节两端都是运动学刚体时，多线程构建下一次步进即崩在物理线程的岛屿划分阶段（根因：归岛用的并查集按定义跳过运动学体、其 island tag 恒为 `-1`，而该值被无保护地当作下标用；碰撞检测本身不受影响，只有关节归岛会拿到 `-1`；单线程构建不编译该管理器，故不崩）。规制：**不要用运动学模式冻结参与关节的刚体**——需要停住刚体时用 `setLinearFactor` / `setAngularFactor` 归零（刚体保持动态）；另**加约束时两端应当已在碰撞世界中，移出刚体前先摘掉引用它的约束**。症状、根因与其他可能路径见仓库根 `AGENTS.md` 及 `docs/plan/已实现/物理-运动学刚体接约束入世后步进崩溃.md`。
- **耦合扭矩禁用**：`MotorSubsystem.coupleTorque = 0`，轮子停止时振荡。

## 公共部件 API

公共机械基础位于 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/AbstractPart.java#AbstractPart`；RegularPart 持有普通部件的材料、制造和载具专属规则。VehicleCore 的拓扑只接受 RegularPart，SubPart 与公共子系统通过公共行为契约访问部件。

类型注册、完整／骨架恢复、暂存校验发布、宿主代理及测试方式见 `docs/部件公共基础接入.md`。该路径以仓库根为基准。动画由装配体安排，每个主线程发布相位和物理混合步各执行一次。
