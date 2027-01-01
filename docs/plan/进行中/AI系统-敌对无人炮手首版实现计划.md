# Machine-Max AI 系统：敌对无人炮手首版实现计划

> **状态**：实施中。基础 AI 子系统、`EntityTarget` Mixin 接口、内容属性与 schema、双端目标扫描和信号接线已落地。客户端已确认枪口火光和枪声，真实投射物伤害及其余对战场景待验收。
> **定位**：供编码 Agent 按阶段实现的首版执行计划；总体职责与后续演进参见 [AI系统-无人炮手总体设计备忘](../进行中/AI系统-无人炮手总体设计备忘.md)，首版行为边界以本计划为准。
> **第二版**：类型已改名为 `machine_max:basic_ai`，型号字段按 `observe` / `decide.fire_allocation` 分块，安装侧改平铺的 `aim_outputs`，落地记录见 [AI系统-basic_ai字段组织与能力第二版计划](../已实现/AI系统-basic_ai字段组织与能力第二版计划.md)。本文正文里的 `machine_max:ai_gunner`、`AiGunnerSubsystem` 与平铺的 `scan_range` / `burst_ticks` 记录的是首版当时的类型与字段形状。
>
> 源码路径均相对 Machine-Max 仓库根目录。实现时先核对当前分支的签名与生命周期；不要为匹配本计划重构无关控制器、信号、弹道或载具代码。

日期：2026-11-29。

## 一、目标与完成定义

实现一个可装在载具上的 `machine_max:ai_gunner` 子系统，使无人炮手能够在双端各自发现扫描范围内的可见活物、选择并保持一个目标、向已有武器控制器持续提交当前瞄准点与开火请求。玩家可以用现有载具受击路径攻击其载具。该子系统用于 PvE 靶车：它攻击一切可见活物，包括玩家与生物。

交付完成须同时满足：

1. AI 在双端各自的主线程扫描与保持目标，不创建实体、不操作物理线程状态；客户端由本地信号驱动武器表现，服务端负责真实投射物和伤害。
2. 原版实体通过 Mixin 实现 `EntityTarget`；AI 使用 `EntityTarget.of(entity)` 取得接口视图，并可经 `entity()` 直接访问原版实体。
3. AI 通过现有信号路由向 WeaponController 提交世界瞄准点和开火状态；目标失效后停止开火。
4. GameTest 覆盖选敌、目标保持、失效释放及信号输出；至少一条运行期验收证明 AI 投射物能伤害玩家。
5. 类型注册、静态/安装属性 Codec、内容包 schema 与 schema 副本保持一致。

## 二、首版硬边界

| 项目 | 首版行为 |
| --- | --- |
| 目标类别 | 一切可见的 `LivingEntity`，玩家与生物同等对待，不区分类型 |
| 玩家过滤 | 只对玩家生效：存活、非观察者；创造模式玩家默认忽略，由服务端调试开关控制 |
| 探测 | 双端各自进行本地 Level 范围查询；按直线距离复核；要求 AI 子部件参考点到目标瞄准点之间没有方块遮挡；隐身目标不可见 |
| 选敌 | 无当前目标时选最近且视线通畅者；当前目标仍合格就保持，不按每次扫描结果抖动切换 |
| 瞄准 | 使用目标当前世界位置的身体瞄准点；不预测、不提前量 |
| 开火 | 有效目标存在时按型号的点射节奏请求开火：`burst_ticks` 个 tick 连打、`burst_pause_ticks` 个 tick 停火，停火段同样每 tick 投递瞄准点；WeaponController 的瞄准容差与现有发射门继续生效 |
| 丢失目标 | 释放当前目标、撤销开火请求，并清除 AI 提交的旧瞄准输入 |
| 敌我 | 所有合格活物都是敌人；不查队伍、不查阵营，不做通用 IFF；不排除本车乘员，按 PvE 靶车使用 |
| 实体化 | 不注册或生成 LivingEntity/代理实体；AI 不作为世界实体 tick 或加载区块 |
| 弹药与弹道 | 不选弹种、不算提前量、不改变武器控制器和投射物模型 |
| 网络与表现 | 双端各自投递本地控制信号；客户端按现有发射器预测播放粒子、动画和音效。AI 不需要逐发特效包或逐 tick 瞄准包；真实投射物继续走现有批量同步 |

扫描距离由 AI 型号静态属性配置，必须是有限正数。扫描间隔用正整数 tick，默认 5 tick。视线检查首版固定开启，不暴露“隔墙感知”开关。瞄准点取目标当前包围盒中心，调用 `Target.point(1)` 表示本 tick 末位置。

点射节奏同样由静态属性给出，两个字段都是 0 至 1200 的整数：`burst_ticks` 是每轮连打持续的游戏 tick 数，取 0 表示持续射击；`burst_pause_ticks` 是两轮之间的停火 tick 数，取 0 表示不停火。停火段不撤销瞄准点——炮塔在间歇里继续收敛，下一轮起手就压在目标上；发射器则按现有扳机释放路径收尾循环音效与炮口特效，不需要新的发射器状态。

## 三、现状与接入点

- `common/mech/target/Target.java` 定义 `label()`、`point(Number)`、`isLockable()`；`VehicleCore` 与 `HitBox` 直接实现该接口，原版实体由 `mixin/EntityMixin.java` 注入 `EntityTarget` 接口。
- `common/mech/subsystem/WeaponControllerSubsystem.java#selectControlInput` 接受 `AimInputSignal`（狙击点与扳机位在一条信号里），也接受 `Vec3` 或 JME `Vector3f` 作为"只瞄不开火"的点。火控容差仍由其静态属性控制。
- `WeaponControllerSubsystem#operatorOf` 只从 `SeatSubsystem` 解析 `LivingEntity`。AI 来源当前没有乘员归属，投射物 shooter/owner 为 `null`；首版不创建代理实体，必须验证投射物伤害链仍能命中玩家，并将击杀归属记为未支持。
- `common/mech/subsystem/AbstractSubsystem.java#onTick` 在载具子系统主线程 tick 中运行；AI 覆写时调用 `super.onTick()`，双端均在未摧毁且处于工作状态时进行目标扫描与控制信号输出。服务端调试开关通过子系统同步值下发，增量只发变化。
- 安装与静态属性由 `subsystem/attr/SubsystemKinds.java` 成对登记；安装属性引用 `definition`，静态属性保存型号数值。遵循 `WeaponControllerSubsystemAttr` / `WeaponControllerSubsystemStaticAttr` 的配对模式。
- 信号发送复用 `ISignalSender`、`setTargetFromNames()` 和已有 `control_outputs` 接线。WeaponController 的默认控制输入含 `crew_gunner_control`；AI 按这一条频道发复合信号，不加网络包。
- GameTest 位于 `src/main/java/**/common/gametest/`，用单独 batch；纯逻辑测试位于 `src/test/java/`。Gradle 命令统一带 `--offline`。

## 四、建议代码与数据落点

实现前按现有包结构增删文件，建议职责如下：

| 职责 | 建议落点 |
| --- | --- |
| 实体目标接口与访问器 | `common/mech/target/EntityTarget.java`；Mixin 接入复用 `mixin/EntityMixin.java` |
| AI 子系统 | `common/mech/subsystem/AiGunnerSubsystem.java` |
| 安装属性（型号引用、输出目标映射） | `common/mech/subsystem/attr/dynamic_attr/AiGunnerSubsystemAttr.java` |
| 静态属性（扫描距离、扫描间隔、点射节奏） | `common/mech/subsystem/attr/static_attr/AiGunnerSubsystemStaticAttr.java` |
| 纯选敌规则（仅当能减少真实重复/可测逻辑时再抽类） | `common/mech/target/` 或 `common/mech/subsystem/`，不预建通用策略框架 |
| 逻辑单测 | `src/test/java/io/github/sweetzonzi/machine_max/common/mech/target/` 与 `.../subsystem/` |
| 服务端接线 GameTest | `src/main/java/io/github/sweetzonzi/machine_max/common/gametest/AiGunnerGameTest.java`，batch 使用独立名称 |
| 类型 schema | `Machine-Max_Builtin/.../docs/{zh_cn,en_us}/schemas/subsystem/{dynamic,static}/` |
| 示例型号定义 | `Machine-Max_Builtin` 的子系统定义目录；仅添加可接线的最小型号，不新建敌方实体或完整载具模型 |

子系统类型 ID 固定为 `machine_max:ai_gunner`。安装属性沿用 `BasicSubsystemDynamicAttr` 的通用 `definition`，并提供 `control_outputs` 频道到本 Part 子系统名的映射；静态属性沿用 Basic 耐久/音效属性，并增加 `scan_range`、`scan_interval_ticks`、`burst_ticks` 与 `burst_pause_ticks`。示例接线：

```json
"control_outputs": {
  "crew_gunner_control": ["main_weapon"]
}
```

型号的 WeaponController 必须在 `control_inputs` 中接收对应频道；内容包作者可通过其现有静态属性配置完成接线。动态属性 `getTargetNames()` 返回 `control_outputs`，由现有信号首跳解析建立目标，不另造发现或网络机制。

## 五、分阶段实施

### P0：锁定信号与生命周期接线

- 核对 `ISignalSender` 的实际发送方法、信号更新线程约定、子系统目标名解析时点及 `WeaponControllerSubsystem` 输入选择顺序。
- 确认 AI `onTick()` 发送 `AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD, true, 0)` 到 `crew_gunner_control`。
- 无目标时向同一条复合频道发送 `EmptySignal.INSTANCE` 清除本 AI 的槽位：瞄准点与扳机位在同一份信号里，一次写空即同时撤销两者。不得只停止写入而让信号槽残留旧值。
- 确认对象被摧毁、停用、移除或卸载时也会撤销开火状态；使用现有生命周期钩子，不引入新的全局 tick 监听器。

**完成判据**：信号合同与接线可由现有火控消费，不改火控优先级/操作员归属语义。

### P1：实现 EntityTarget Mixin 接口

- 新建 `EntityTarget extends Target` 接口，提供 `of(Entity)` 与 `entity()`，由现有 `EntityMixin` 实现；不创建包装实例、不注册实体类型。
- `label()` 返回原版显示名；`point(partialTick)` 返回插值后的实体包围盒中心；`isLockable()` 对死亡或已移除生物返回 `false`，非生物实体检查移除状态。
- 接口不实现序列化，不把敌我关系放进目标对象；目标身份仍是原版实体自身。
- 更新 `Target.java` Javadoc 和 `docs/plan/进行中/武器系统-目标粒度与锁定单元设计.md` §2.1，使其明确原版实体通过 Mixin 实现 `EntityTarget`。

**完成判据**：单测覆盖实体提取、标签、瞄准点、死亡与移除的 lockable 结果；已有 VehicleCore/HitBox 目标测试不回归。

### P2：属性、子系统与类型登记

- 新增安装属性与静态属性，各自提供单例 Codec，并在 `SubsystemKinds` 用唯一 ID 成对登记。
- 静态属性校验 `scan_range` 有限且大于 0；`scan_interval_ticks >= 1`。检查默认值与构造器边界，禁止 NaN/Infinity 或无意义范围。
- 新增 `AiGunnerSubsystem`，使用现有基础子系统耐久/激活/摧毁生命周期。除必要的当前目标、扫描计数和信号输出外，不建通用 AI 状态树。
- 保证子系统 attach 时现有 `setTargetFromNames()` 能解析 `control_outputs`；目标缺失时内容错误或沿用仓库既有的诊断行为，不做静默的第二套路由。
- 新增 zh_cn / en_us 静态与安装属性 schema，只改 `Machine-Max_Builtin` 的源 schema，随后运行 `syncSchemas` 同步副本与技能快照。
- 提供一个最小子系统型号定义，演示 `scan_range` 与 `scan_interval_ticks`；不添加阵营字段或玩家过滤配置。

**完成判据**：内容解码能实例化 AI；错误值被 Codec 拒绝；`checkSchemas` 与 `checkContent` 通过。

### P3：双端本地发现与目标保持

- 双端各自主线程通过 `Level` 的实体空间查询查找范围 AABB 内的活物，再用宿主 SubPart 参考点的球形距离精确过滤。
- 忽略死亡、已移除、隐身目标，以及观察者与默认配置下的创造模式玩家；对候选执行从 AI 子部件参考点至目标身体瞄准点的方块碰撞射线检查。候选先按距离排序，再逐个检测视线，第一个可见者即当选。首版不处理车辆刚体遮挡、视锥、夜视或光学倍率。
- 客户端预测仅基于本端已跟踪的实体、载具位姿和方块状态，因此目标、开火时机及弹药表现可能与服务端暂时不同；不要求逐发严格一致。
- 仅在配置扫描间隔到达时查找新候选；当前目标每 tick 检查存活、移除、同维度、距离和视线。仍有效就保持；失效才从当前候选中选最近者。
- 目标为 `EntityTarget`，目标点每 tick 读取当前实体位置，不缓存坐标，不生成 `Reading` 或丢失目标记忆。
- Level 卸载或宿主 detach 时清空当前目标与扫描状态，不跨 Level 保存实体引用。

**完成判据**：纯选择规则单测覆盖最近目标、同距确定性决胜、目标保持、越界/死亡释放；GameTest 覆盖范围、遮挡、过滤和 Level 生命周期。

### P4：火控输出与伤害链验收

- 有有效目标时每 tick 发送当前 `EntityTarget.point(1)` 对应的 `AimInputSignal`；扳机位取型号的点射节奏（`burst_ticks` 为 0 时恒为真），停火段的信号同样带当前瞄准点，只是扳机位为假。不检查 AI 自己的瞄准角，不做提前量。
- 客户端复用 `LauncherSubsystem` 的本地发射相位推进和音画处理；真实投射物与真实伤害仅由服务端产生。
- 目标无效或 AI 不工作时立即清除瞄准输入：向同一条复合频道写 `EmptySignal.INSTANCE`，瞄准点与扳机位一起撤销。确保清除只撤销 AI sender 的槽，不覆盖其他操作者/发送者的输入。
- 不修改 `WeaponControllerSubsystem#operatorOf`、`FireCommand#shooter` 或伤害来源来伪造 LivingEntity。此版本接受 AI 投射物 owner 为 `null`。
- 测试中确认 WeaponController 收到瞄准与开火状态、WeaponController 容差门照常生效、AI 子系统关闭后不再发射。
- 运行期至少验证一发 AI 投射物实际降低玩家生命值或触发当前伤害系统等价的可观察结果。若 owner 为 null 导致伤害不能成立，停止扩展并先报告归属链阻塞；不要自行添加代理实体。

**完成判据**：GameTest 信号接线断言通过；真实伤害链验收通过；目标丢失后不会继续开火。

### P5：文档、内容与全量回归

- 增补一个最小内容包接线示例，明确 AI 的 `control_outputs`、WeaponController 的 `control_inputs`、扫描距离和扫描间隔如何配对。
- 更新两份 AI 设计文档、`Target` 目标粒度设计和 `docs/plan/README.md` 的状态/索引；未完成的实机项目继续标为待验收，不提前归档为已实现。
- 执行纯逻辑测试、GameTest、schema 与内容检查；记录失败用例与环境条件，不修复无关的既有失败。

## 六、测试矩阵

| 层级 | 验证项 | 预期 |
| --- | --- | --- |
| GameTest | EntityTarget Mixin 接口、瞄准点、有效性 | 接口视图返回同一实体；实体无效后不可锁 |
| JUnit | 目标选择 | 最近目标确定；当前目标有效时不切换；无有效目标返回空 |
| JUnit | 配置边界 | 距离有限且为正；间隔至少 1 tick |
| GameTest | 服务端范围扫描 | 范围内有效活物被选中，范围外活物不被选中 |
| GameTest | 目标筛选 | 非玩家活物同样是合法目标；隐身活物、观察者与创造模式玩家被忽略 |
| GameTest | 可见性与状态变化 | 方块遮挡时释放；目标死亡/移除/离开范围时停止开火 |
| GameTest | 信号接线 | 带扳机位的 `AimInputSignal` 到达 WeaponController；释放时槽位写成空信号 |
| GameTest | 点射节奏 | 连打段每 tick 扳机位为真；停火段扳机位为假而瞄准点仍在更新；一轮走完从连打重新起手 |
| 运行期 | 实际投射物命中玩家 | 玩家受伤；瞄准容差仍由 WeaponController 控制发射 |
| 运行期 | 客户端 AI 开火表现 | `/mm debug weaponlog start` 开启追踪后，两端分别出现 `fire-shot`，客户端出现 `fx-fire`；实际播放枪口粒子与音效，停止开火后表现结束 |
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

## 当前实施记录

- 已落地 `ai_gunner` 子系统、安装/静态属性 Codec、类型登记、内置型号、语言键与同步到各内容包及技能包的 schema。
- 已落地双端本地活物扫描、范围与方块遮挡过滤、最近目标选择与保持、失效目标切换、瞄准/开火信号输出，以及只清理 AI 自身发送者槽的释放逻辑。
- 目标类别是一切可见 `LivingEntity`，玩家与生物同等对待；隐身活物、旁观者与默认配置下的创造模式玩家被排除。候选先按距离排序，再逐个检测视线，第一个可见者即当选，避免对每个候选都打一条射线。
- 有目标时每 tick 调用装配体的 `activatePhysics()` 唤醒刚体，与座位发送输入的做法一致；休眠中的炮塔不会响应伺服。
- 原版实体由 `EntityMixin` 实现 `EntityTarget`；`EntityTarget.of(entity)` 返回接口视图，`entity()` 直接取回原版实体。GameTest 已断言返回同一实体及包围盒中心瞄准点。
- 调试命令 `/mm ai hostile creative_players [true|false]` 可在当前运行期控制是否让 AI 敌视创造模式玩家；省略参数时查询状态，默认关闭；旁观者始终排除。开关经既有子系统同步边界下发到客户端。
- 2026-11-30：隔离运行目录内曾通过全部 136 项 GameTest；提交前复跑 135 项通过，门锁捕获用例 `captureforcepullsonlyinsiderange` 失败。两次运行的 `mmAiGunner` 5 项和 `mmM1A2MountWiring` 4 项均通过。Mute Steel 登记为第一方叶子包、同步 schema 并补齐 `machine_max.series.mute_7` 的中英文翻译后，678 项 JUnit、`checkSchemas` 与 `checkContent` 全部通过。
- 客户端对战中已确认 MUTE-7 武器站开火时有枪口火光和枪声。
- 2026-11-30：`test checkSchemas checkContent` 通过；`runGameTestServer` 全量 138 项中 `mmAiGunner` 批次 7 项通过，`captureforcepullsonlyinsiderange` 与 `ae86publishescabinfeedback` 失败（同批次的既有失败项，与目标类别和刚体唤醒改动无关）。
- 2026-11-30：开火改为型号级点射节奏。`AiGunnerSubsystem#advanceBurst()` 按 `burst_ticks` / `burst_pause_ticks` 循环给出扳机位，停火段仍每 tick 投递瞄准点让炮塔继续收敛，重新取得目标时相位归零。MUTE-7 的 `mute_steel:standard_ai_gunner` 配 13 tick 连打 + 30 tick 停火（750 RPM 下约 8 发一轮、30% 占空比），`machine_max:basic_ai_gunner` 取默认值保持持续射击。`AiGunnerGameTest` 增加 `burstRhythmAlternatesFireAndPause`，节奏长度读自被测型号的静态属性，不固定调校数值。
- **schema 待补**：`docs/*/schemas/subsystem/static/ai_gunner_static_attr.schema.json` 尚未加入 `burst_ticks` 与 `burst_pause_ticks`，其顶层是 `additionalProperties: false`，因此编辑器会把 `standard_ai_gunner.json` 里的这两个字段标成未知属性。加载与运行不受影响（`checkContent` 不按 schema 校验）。补齐方式仍是只改 `Machine-Max_Builtin` 的源 schema，再跑 `./gradlew syncSchemas`。
- **仍待完成**：集成验收 AI 请求经过 WeaponController 和真实发射器后确实使玩家受伤；再做一次客户端实机对战，验收玩家攻击载具、目标遮挡/离开范围及 AI 停用。信号槽收到瞄准与开火请求不等同于投射物伤害验收。

## 修订记录

| 版本 | 日期 | 内容 |
| --- | --- | --- |
| v1 | 2026-11-29 | 按敌对无人炮手对玩家的 PvE 场景制定实现步骤、数据接线、测试矩阵与明确非目标。 |
| v2 | 2026-11-29 | 记录首版基础实现与当前验证结果；将真实伤害链和客户端实机验收保留为未完成项。 |
| v3 | 2026-11-30 | AI 双端执行本地逻辑以驱动发射表现；服务端保持投射物与伤害权威。 |
| v4 | 2026-11-30 | 目标类别为一切可见活物，加入隐身过滤与按距离排序的视线早退；有目标时每 tick 唤醒装配体刚体；定位为 PvE 靶车。 |
| v5 | 2026-11-30 | 开火改为型号级点射节奏：`burst_ticks` 与 `burst_pause_ticks` 控制连打与停火，停火段继续投递瞄准点；补一条节奏 GameTest。 |
