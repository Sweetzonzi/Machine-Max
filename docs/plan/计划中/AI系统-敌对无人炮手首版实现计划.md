# Machine-Max AI 系统：敌对无人炮手首版实现计划

> **状态**：计划中，尚未实施。
> **定位**：供编码 Agent 按阶段实现的首版执行计划；总体职责与后续演进参见 [AI系统-无人炮手总体设计备忘](AI系统-无人炮手总体设计备忘.md)，首版行为边界以本计划为准。
>
> 源码路径均相对 Machine-Max 仓库根目录。实现时先核对当前分支的签名与生命周期；不要为匹配本计划重构无关控制器、信号、弹道或载具代码。

日期：2026-11-29。

## 一、目标与完成定义

实现一个可装在载具上的 `machine_max:ai_gunner` 子系统，使敌对无人炮手能够在服务端发现玩家、选择并保持一个目标、向已有武器控制器持续提交当前瞄准点与开火请求。玩家可以用现有载具受击路径攻击其载具。

交付完成须同时满足：

1. AI 仅在服务端主线程扫描和决定目标，不创建实体，不触碰客户端类或物理线程状态。
2. AI 使用 `EntityTarget` 包装原版玩家实体；`EntityTarget.entity()` 可还原被包装的实体。
3. AI 通过现有信号路由向 WeaponController 提交世界瞄准点和开火状态；目标失效后停止开火。
4. GameTest 覆盖选敌、目标保持、失效释放及信号输出；至少一条运行期验收证明 AI 投射物能伤害玩家。
5. 类型注册、静态/安装属性 Codec、内容包 schema 与 schema 副本保持一致。

## 二、首版硬边界

| 项目 | 首版行为 |
| --- | --- |
| 目标类别 | 仅原版玩家；忽略其他实体 |
| 玩家过滤 | 只选存活、非观察者且非创造模式玩家 |
| 探测 | 服务端范围查询；按直线距离复核；要求 AI 子部件参考点到玩家瞄准点之间没有方块遮挡 |
| 选敌 | 无当前目标时选最近者；当前目标仍合格就保持，不按每次扫描结果抖动切换 |
| 瞄准 | 使用玩家当前世界位置的身体瞄准点；不预测、不提前量 |
| 开火 | 有效目标存在时保持开火请求；WeaponController 的瞄准容差与现有发射门继续生效 |
| 丢失目标 | 释放当前目标、撤销开火请求，并清除 AI 提交的旧瞄准输入 |
| 敌我 | 所有合格玩家都是敌人；不查队伍、不查阵营，不做通用 IFF |
| 实体化 | 不注册或生成 LivingEntity/代理实体；AI 不作为世界实体 tick 或加载区块 |
| 弹药与弹道 | 不选弹种、不算提前量、不改变武器控制器和投射物模型 |

扫描距离由 AI 型号静态属性配置，必须是有限正数。扫描间隔用正整数 tick，默认 5 tick。视线检查首版固定开启，不暴露“隔墙感知”开关。瞄准点取玩家当前包围盒中心，调用 `Target.point(1)` 表示本 tick 末位置。

## 三、现状与接入点

- `common/mech/target/Target.java` 定义 `label()`、`point(Number)`、`isLockable()`；目前 `VehicleCore` 与 `HitBox` 实现该接口，Javadoc 关于“实体由 mixin 实现”的表述已不符合本计划，落地时改为 `EntityTarget` 适配器。
- `common/mech/subsystem/WeaponControllerSubsystem.java#selectAimInput` 接受 `ViewInputSignal`、`Vec3` 或 JME `Vector3f`；开火输入接受 `Boolean.TRUE`，松火可发 `Boolean.FALSE`。火控容差仍由其静态属性控制。
- `WeaponControllerSubsystem#operatorOf` 只从 `SeatSubsystem` 解析 `LivingEntity`。AI 来源当前没有乘员归属，投射物 shooter/owner 为 `null`；首版不创建代理实体，必须验证投射物伤害链仍能命中玩家，并将击杀归属记为未支持。
- `common/mech/subsystem/AbstractSubsystem.java#onTick` 在载具子系统主线程 tick 中运行；AI 覆写时仍须调用 `super.onTick()`，然后仅在服务端、未摧毁且处于工作状态时做业务更新。
- 安装与静态属性由 `subsystem/attr/SubsystemKinds.java` 成对登记；安装属性引用 `definition`，静态属性保存型号数值。遵循 `WeaponControllerSubsystemAttr` / `WeaponControllerSubsystemStaticAttr` 的配对模式。
- 信号发送复用 `ISignalSender`、`setTargetFromNames()` 和已有 `control_outputs` 接线。WeaponController 已有 `crew_gunner_aim` 与 `crew_gunner_fire` 默认输入频道；AI 首版按这两个频道发值，不加网络包。
- GameTest 位于 `src/main/java/**/common/gametest/`，用单独 batch；纯逻辑测试位于 `src/test/java/`。Gradle 命令统一带 `--offline`。

## 四、建议代码与数据落点

实现前按现有包结构增删文件，建议职责如下：

| 职责 | 建议落点 |
| --- | --- |
| 实体目标适配 | `common/mech/target/EntityTarget.java` |
| AI 子系统 | `common/mech/subsystem/AiGunnerSubsystem.java` |
| 安装属性（型号引用、输出目标映射） | `common/mech/subsystem/attr/dynamic_attr/AiGunnerSubsystemAttr.java` |
| 静态属性（扫描距离、扫描间隔） | `common/mech/subsystem/attr/static_attr/AiGunnerSubsystemStaticAttr.java` |
| 纯选敌规则（仅当能减少真实重复/可测逻辑时再抽类） | `common/mech/target/` 或 `common/mech/subsystem/`，不预建通用策略框架 |
| 逻辑单测 | `src/test/java/io/github/sweetzonzi/machine_max/common/mech/target/` 与 `.../subsystem/` |
| 服务端接线 GameTest | `src/main/java/io/github/sweetzonzi/machine_max/common/gametest/AiGunnerGameTest.java`，batch 使用独立名称 |
| 类型 schema | `Machine-Max_Builtin/.../docs/{zh_cn,en_us}/schemas/subsystem/{dynamic,static}/` |
| 示例型号定义 | `Machine-Max_Builtin` 的子系统定义目录；仅添加可接线的最小型号，不新建敌方实体或完整载具模型 |

子系统类型 ID 固定为 `machine_max:ai_gunner`。安装属性沿用 `BasicSubsystemDynamicAttr` 的通用 `definition`，并提供 `control_outputs` 频道到本 Part 子系统名的映射；静态属性沿用 Basic 耐久/音效属性，并增加 `scan_range` 与 `scan_interval_ticks`。示例接线：

```json
"control_outputs": {
  "crew_gunner_aim": ["main_weapon"],
  "crew_gunner_fire": ["main_weapon"]
}
```

型号的 WeaponController 必须在 `aim_inputs` / `fire_inputs` 中接收对应频道；内容包作者可通过其现有静态属性配置完成接线。动态属性 `getTargetNames()` 返回 `control_outputs`，由现有信号首跳解析建立目标，不另造发现或网络机制。

## 五、分阶段实施

### P0：锁定信号与生命周期接线

- 核对 `ISignalSender` 的实际发送方法、信号更新线程约定、子系统目标名解析时点及 `WeaponControllerSubsystem` 输入选择顺序。
- 确认 AI `onTick()` 发送 `ViewInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD)` 到 `crew_gunner_aim`；发送 `Boolean.TRUE` 到 `crew_gunner_fire`。
- 无目标时发送 `EmptySignal.INSTANCE` 清除本 AI 的瞄准槽，并发送 `Boolean.FALSE` 清除本 AI 的开火请求。不得只停止写入而让信号槽残留旧值。
- 确认对象被摧毁、停用、移除或卸载时也会撤销开火状态；使用现有生命周期钩子，不引入新的全局 tick 监听器。

**完成判据**：信号合同与接线可由现有火控消费，不改火控优先级/操作员归属语义。

### P1：实现 EntityTarget

- 新建不可变包装器，持有非空 `Entity` 字段并暴露 `entity()`。
- `label()` 返回原版显示名；`point(partialTick)` 返回身体瞄准点的世界坐标并遵守插值参数；`isLockable()` 对死亡或已移除实体返回 `false`。
- 包装器不实现序列化，不注册实体类型，不实现 Mixin，不把敌我关系放进目标对象。
- 当前目标保持使用底层 Entity 身份；每次扫描重建包装器不得导致目标身份抖动。
- 更新 `Target.java` Javadoc 和 `docs/plan/进行中/武器系统-目标粒度与锁定单元设计.md` §2.1，使其明确原版实体经 `EntityTarget` 适配；同步更新表格身份/交付说明。

**完成判据**：单测覆盖实体提取、标签、瞄准点、死亡与移除的 lockable 结果；已有 VehicleCore/HitBox 目标测试不回归。

### P2：属性、子系统与类型登记

- 新增安装属性与静态属性，各自提供单例 Codec，并在 `SubsystemKinds` 用唯一 ID 成对登记。
- 静态属性校验 `scan_range` 有限且大于 0；`scan_interval_ticks >= 1`。检查默认值与构造器边界，禁止 NaN/Infinity 或无意义范围。
- 新增 `AiGunnerSubsystem`，使用现有基础子系统耐久/激活/摧毁生命周期。除必要的当前目标、扫描计数和信号输出外，不建通用 AI 状态树。
- 保证子系统 attach 时现有 `setTargetFromNames()` 能解析 `control_outputs`；目标缺失时内容错误或沿用仓库既有的诊断行为，不做静默的第二套路由。
- 新增 zh_cn / en_us 静态与安装属性 schema，只改 `Machine-Max_Builtin` 的源 schema，随后运行 `syncSchemas` 同步副本与技能快照。
- 提供一个最小子系统型号定义，演示 `scan_range` 与 `scan_interval_ticks`；不添加阵营字段或玩家过滤配置。

**完成判据**：内容解码能实例化 AI；错误值被 Codec 拒绝；`checkSchemas` 与 `checkContent` 通过。

### P3：服务端发现与目标保持

- 仅在服务端主线程扫描；通过 `ServerLevel` 的实体空间查询查找范围 AABB 内的玩家，再用宿主 SubPart 参考点的球形距离精确过滤。
- 忽略死亡、已移除、观察者与创造模式玩家；对候选执行从 AI 子部件参考点至玩家身体瞄准点的方块碰撞射线检查。首版不处理车辆刚体遮挡、视锥、夜视或光学倍率。
- 仅在配置扫描间隔到达时查找新候选；当前目标每 tick 检查存活、移除、同维度、距离和视线。仍有效就保持；失效才从当前候选中选最近者。
- 目标为 `EntityTarget`，目标点每 tick 读取当前实体位置，不缓存坐标，不生成 `Reading` 或丢失目标记忆。
- Level 卸载或宿主 detach 时清空当前目标与扫描状态，不跨 Level 保存实体引用。

**完成判据**：纯选择规则单测覆盖最近目标、同距确定性决胜、目标保持、越界/死亡释放；GameTest 覆盖范围、遮挡、过滤和 Level 生命周期。

### P4：火控输出与伤害链验收

- 有有效目标时每 tick 发送当前 `EntityTarget.point(1)` 对应的 `ViewInputSignal` 与 `Boolean.TRUE`。不检查 AI 自己的瞄准角，不做提前量。
- 目标无效或 AI 不工作时立即清除瞄准输入并写 `Boolean.FALSE`。确保清除只撤销 AI sender 的槽，不覆盖其他操作者/发送者的输入。
- 不修改 `WeaponControllerSubsystem#operatorOf`、`FireCommand#shooter` 或伤害来源来伪造 LivingEntity。此版本接受 AI 投射物 owner 为 `null`。
- 测试中确认 WeaponController 收到瞄准与开火状态、WeaponController 容差门照常生效、AI 子系统关闭后不再发射。
- 运行期至少验证一发 AI 投射物实际降低玩家生命值或触发当前伤害系统等价的可观察结果。若 owner 为 null 导致伤害不能成立，停止扩展并先报告归属链阻塞；不要自行添加代理实体。

**完成判据**：GameTest 信号接线断言通过；真实伤害链验收通过；目标丢失后不会继续开火。

### P5：文档、内容与全量回归

- 增补一个最小内容包接线示例，明确 AI 的 `control_outputs`、WeaponController 的 `aim_inputs` / `fire_inputs`、扫描距离和扫描间隔如何配对。
- 更新两份 AI 设计文档、`Target` 目标粒度设计和 `docs/plan/README.md` 的状态/索引；未完成的实机项目继续标为待验收，不提前归档为已实现。
- 执行纯逻辑测试、GameTest、schema 与内容检查；记录失败用例与环境条件，不修复无关的既有失败。

## 六、测试矩阵

| 层级 | 验证项 | 预期 |
| --- | --- | --- |
| JUnit | EntityTarget 包装、瞄准点、有效性 | 始终透传被包装实体；实体无效后不可锁 |
| JUnit | 目标选择 | 最近目标确定；当前目标有效时不切换；无有效目标返回空 |
| JUnit | 配置边界 | 距离有限且为正；间隔至少 1 tick |
| GameTest | 服务端范围扫描 | 范围内有效玩家被选中，范围外玩家不被选中 |
| GameTest | 玩家目标筛选 | 生物/载具实体不作为 AI 目标；观察者与创造模式玩家被忽略 |
| GameTest | 可见性与状态变化 | 方块遮挡时释放；目标死亡/移除/离开范围时停止开火 |
| GameTest | 信号接线 | `ViewInputSignal` 与开火 true 到达 WeaponController；释放时 aim 清空且 fire false |
| 运行期 | 实际投射物命中玩家 | 玩家受伤；瞄准容差仍由 WeaponController 控制发射 |
| 内容校验 | 类型、Codec、schema、示例定义 | `checkSchemas`、`checkContent` 通过 |

GameTest 使用 `src/main/java/.../common/gametest/`，batch 名不得与其它模组共享；优先复用已有空平台结构。纯逻辑测试放 `src/test/java/`，禁止把测试类放在 `mixin` 包。

## 七、验证命令

```powershell
.\gradlew --offline test
.\gradlew --offline runGameTestServer
.\gradlew --offline checkSchemas
.\gradlew --offline checkContent
```

如任一命令受开发客户端或上游 jar 文件锁影响，遵守仓库 `AGENTS.md` 的并发纪律，不要结束用户正在运行的游戏进程。最后用 `runClient` 做至少一轮实际对战：玩家进入扫描区、遮挡与离开范围、AI 停用、投射物伤害及玩家攻击载具。

## 八、范围外与暂停条件

- 不实现阵营、友军判断、玩家队伍兼容、AI 对 AI、通用实体类别配置。
- 不实现独立传感器子系统、`Track`、`Reading`、目标速度估计、提前量、弹种选择、行为树、脚本、导航或动态规避。
- 不创建 LivingEntity 乘员/代理；不改变原版怪物仇恨；不承诺 AI 击杀归属或原版击杀统计。
- 如果现有信号槽不能在目标丢失时只清理 AI 自己的输入、如果实体空间查询无法稳定在 GameTest 中执行，或如果 owner 为 null 使玩家无法受伤，先停在对应阶段并报告最小阻塞，不用更换架构掩盖问题。

## 修订记录

| 版本 | 日期 | 内容 |
| --- | --- | --- |
| v1 | 2026-11-29 | 按敌对无人炮手对玩家的 PvE 场景制定实现步骤、数据接线、测试矩阵与明确非目标。 |
