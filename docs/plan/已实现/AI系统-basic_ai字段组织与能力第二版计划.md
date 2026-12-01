# Machine-Max AI 系统：basic_ai 字段组织与能力第二版计划

> **状态**：已实现（2026-12-01）。类型 `machine_max:basic_ai`、型号字段 `observe` / `decide.engage_range` / `decide.fire_allocation`、安装侧 `aim_outputs` 均已进入代码；`engage_range` 缺省等于扫描半径，因此缺省行为与分块前一致。火控解算、提前量、驾驶与组网协同不在本版，设计见 [AI系统-无人炮手总体设计备忘](../计划中/AI系统-无人炮手总体设计备忘.md) §6.3 / §7.2 / §7.4。
> **定位**：承接首版 `ai_gunner`；首版记录见 [AI系统-敌对无人炮手首版实现计划](../计划中/AI系统-敌对无人炮手首版实现计划.md)。
>
> 源码路径均相对 Machine-Max 仓库根目录。实现时先核对当前分支的签名与生命周期；不要为匹配本计划重构无关控制器、信号、弹道或载具代码。

日期：2026-12-01。

## 一、目标与完成定义

把 `machine_max:ai_gunner` 改名为 `machine_max:basic_ai`，并把型号字段按 OODA 分块为 `observe` 与 `decide`（`engage_range` 与 `fire_allocation`），安装侧接线使用平铺的 `aim_outputs`。缺省行为与首版一致：双端扫描、最近可见目标保持、点射节奏、向火控投递瞄准点与扳机位；写出 `decide.engage_range` 后，交战距离外的目标只跟瞄、不请求开火。

交付完成须同时满足：

1. 类型 ID、类名、属性类、型号 JSON 的 `type`、内容引用、schema 与测试名称改为 `basic_ai`；旧 ID `machine_max:ai_gunner` 不再被接受，型号 ID 保持。
2. 型号 JSON 使用 `observe` / `decide.engage_range` / `decide.fire_allocation`；安装项顶层只有 `type`、`definition`、`aim_outputs`（频道 → 目标列表，与其它子系统的 `control_outputs`、`rotation_outputs` 同形）与可选的 `orient`。
3. 子系统按 `aim_outputs` 声明的频道投递与清理，不在代码里固定频道名。
4. 缺省行为不变：扫描范围、间隔、目标选择与保持、点射节奏、空信号释放与 `activatePhysics()` 唤醒与首版一致；`decide.engage_range` 缺省等于扫描半径，只有显式配小时才在门外只跟瞄不开火。
5. `test`、`checkSchemas`、`checkContent`、`runGameTestServer` 通过；已知无关失败单独记录。

## 二、硬边界

| 项目 | 本版行为 |
| --- | --- |
| 类型 | 只把 `ai_gunner` 改名为 `basic_ai`，不新增类型 |
| 字段 | 把已有旋钮移入 `observe` / `decide.fire_allocation`，另新增一项交战距离 `decide.engage_range`；不新增 `orient` / `act` / `target_priority` / `coordination` / `navigation` |
| 提前量 | 不实现；`act` 块不建；瞄准点仍是目标当前点 |
| 火控解算 | 不实现；不新增 Target / Reading 输入 |
| 驾驶与协同 | 不实现 |
| 角色键 | 不引入；炮手／驾驶员只是实例名与显示名 |
| 状态机与行为树 | 不实现；不为它们抽公共基类 |
| 行为 | 选敌、节奏、容差门与发射器不改；交战门只改扳机位 |
| 存档 | 不迁移；类型与型号不进存档，实例名不变 |
| 兼容 | 旧内容里的 `machine_max:ai_gunner` 不再被接受；第一方内容同批更新，仓库内没有第三方内容包 |

## 三、目标数据形状

### 3.1 型号（静态）

```jsonc
{
  "$schema": "../../docs/zh_cn/schemas/subsystem/subsystem_static_attr.schema.json",
  "type": "machine_max:basic_ai",
  "basic_durability": 20,
  "pass_damage": false,
  "observe": {
    "scan_range": 32.0,
    "scan_interval_ticks": 5
  },
  "decide": {
    "engage_range": 20.0,
    "fire_allocation": {
      "burst_ticks": 13,
      "burst_pause_ticks": 30
    }
  }
}
```

`decide` 可整块缺省，缺省即发现即开火（交战门等于扫描半径）且持续射击；`burst_ticks` / `burst_pause_ticks` 的默认值与首版一致（都为 0）。`engage_range` 缺省或写 0 表示跟随 `observe.scan_range`；写正数时解码期要求不大于扫描半径，大于时按内容错误拒绝——那段区间里不会出现目标。

### 3.2 安装（动态）

```jsonc
{
  "type": "machine_max:basic_ai",
  "definition": "machine_max:basic_ai_gunner",
  "aim_outputs": {
    "crew_gunner_control": ["connector.machine_max.hull_turret_axis"]
  }
}
```

输出按信号族平铺成 `<族>_outputs` 字段，本版只有瞄准族 `aim_outputs`。驾驶族落地时新增 `move_outputs`、常规输入族落地时新增 `regular_outputs`，每个字段同样是「频道 → 目标列表」的一级表。

### 3.3 命名

- 类型：`machine_max:basic_ai`。
- 型号：`machine_max:basic_ai_gunner`、`mute_steel:standard_ai_gunner` 保持。型号是角色预设，不必跟着类型改名。
- 实例名与显示名保持不变，不因类型改名而改；`subsystem.mute_steel.ai_core` 仍可用。类型名写机制，实例名由内容作者按角色或机制命名。
- 类名：`BasicAiSubsystem`、`BasicAiSubsystemAttr`、`BasicAiSubsystemStaticAttr`、`BasicAiGameTest`。

## 四、代码落点

| 职责 | 落点 |
| --- | --- |
| 类型登记 | `common/mech/subsystem/attr/SubsystemKinds.java` |
| 子系统 | `common/mech/subsystem/BasicAiSubsystem.java`（由 `AiGunnerSubsystem` 改名） |
| 安装属性 | `common/mech/subsystem/attr/dynamic_attr/BasicAiSubsystemAttr.java` |
| 静态属性 | `common/mech/subsystem/attr/static_attr/BasicAiSubsystemStaticAttr.java` |
| 命令 | `common/command/AiCommand.kt` 的 import 与调用 |
| 服务端测试 | `common/gametest/BasicAiGameTest.java`，batch 用独立名称 |
| 内容 | 两份型号 JSON 与 `mute_7_hull.json` |
| schema | `Machine-Max_Builtin/.../docs/{zh_cn,en_us}/schemas/subsystem/{dynamic,static}/` 与分派 schema |

### 4.1 安装属性

- 安装属性直接持有 `Map<String, List<String>> aimOutputs`，字段名 `aim_outputs`（频道 → 目标名列表）。`getTargetNames()` 返回这张表；将来加 `move_outputs` / `regular_outputs` 时各加一个同名字段，不建分组 record。
- 删除 `CONTROL_CHANNEL` 常量；`onTick` 遍历 `aim_outputs` 的全部频道投递 `AimInputSignal`；`clearPublishedControls` 遍历同一组频道写 `EmptySignal`。
- `hasPublishedControls` 保留为单能力标记；多个能力时再拆成每能力标记，本版不做。
- schema 用 `additionalProperties: false` 拦住旧字段名与拼错的族名；`checkContent` 的未知族检查列为可选加固，不作为完成条件。

### 4.2 静态属性

- `ObserveAttr(scanRange, scanIntervalTicks)`：沿用现有校验（有限正数、≤4096；1..1200）。
- `DecideAttr(float engageRange, FireAllocationAttr fireAllocation)`：`engage_range` 接受 0（跟随扫描半径）与有限正数至 4096；`DecideAttr` 可缺省，缺省时交战门取 0、点射各项取 0。
- `FireAllocationAttr(burstTicks, burstPauseTicks)`：沿用 0..1200 校验。
- 跨块校验挂在型号属性的 `MapCodec.validate` 上：`engage_range` 大于 0 时不得大于 `observe.scan_range`，失败按内容错误拒绝。
- `BasicAiSubsystemStaticAttr` 组合 `BasicAttr` + `ObserveAttr` + `DecideAttr` + `BasicSoundAttr`。用嵌套 `MapCodec`，不建 codec 框架。
- 在静态属性上保留便捷 getter（`getScanRange()`、`getScanIntervalTicks()`、`getEngageRange()`、`getBurstTicks()`、`getBurstPauseTicks()`），内部委托给嵌套 record；`getEngageRange()` 负责把 0 解析成扫描半径，子系统因此只读到一个确定距离。

### 4.3 子系统

- 只改名与字段路径；扫描、选敌、保持、点射、释放与 `activatePhysics()` 逻辑不变。
- `getTargetNames()` 返回 `attr.getAimOutputs()`；投递与清理都遍历这张表。
- 交战门在读到的距离上判一次：门外把扳机位置假、瞄准点照发，并跳过点射相位推进；保持与选敌仍用扫描半径。
- Javadoc 只写 `basic_ai` 与新的字段路径。

## 五、内容与 schema

- `basic_ai_gunner.json`、`standard_ai_gunner.json` 使用 `type: machine_max:basic_ai` 与 `observe` / `decide.fire_allocation` 字段。
- `mute_7_hull.json`：`type`、`aim_outputs`。
- schema：`ai_gunner_static_attr.schema.json` / `ai_gunner_dynamic_attr.schema.json` 改名为 `basic_ai_*`，更新 `subsystem_static_attr.schema.json` / `subsystem_dynamic_attr.schema.json` 的枚举与 `allOf`。只改 `Machine-Max_Builtin` 的源 schema，然后跑 `./gradlew syncSchemas`。
- 语言键不变：类型没有显示名，实例名不变；`subsystem.machine_max.ai_gunner` 可以保留为示例实例名。
- `checkSchemas` 校验副本与技能快照；`checkContent` 校验内容引用。

## 六、测试

- `AiGunnerGameTest` 改名为 `BasicAiGameTest`，batch 用独立名称 `mmBasicAi`。
- 改名时已存在的 8 条用例按新字段构造属性；`CONTROL_CHANNEL` 常量改成本地 `crew_gunner_control`，断言仍走火控的输入槽。
- 新增一条行为用例固定交战距离门：目标在扫描半径内、交战距离外时仍有瞄准点而扳机位为假，进到门内即请求开火。用例的两个距离都读自型号静态属性，并先断言该型号确实把 `engage_range` 配在 `scan_range` 以内，不固定任何调校数值。
- 信号投递与清理由现有用例覆盖；`aim_outputs` 的表内容在夹具里断言。
- 全量 `runGameTestServer` 覆盖本批次：`mmBasicAi` 与其余用例同批通过。

## 七、迁移与兼容

- 类型 ID 与型号 ID 都不进存档；子系统数据按实例名存（`SubPartData`），实例名不变，因此旧存档不需要迁移。
- 旧内容里的 `machine_max:ai_gunner` 在解码期按未知类型失败，不会静默落成无功能子系统；这是本次改名的主要兼容代价，仓库内没有第三方内容包。
- 若内容把接线写成别的字段名（例如早前的 `control_outputs`），运行时会忽略该字段、AI 没有输出；schema 的 `additionalProperties: false` 会在编辑器里拦住。第一方内容同批改净，不留这种半迁移状态。
- schema 副本由 `syncSchemas` 生成；`checkSchemas` 保证仓库内副本与技能快照一致。

## 八、分阶段实施

### P0：改名与字段分块

- 类型登记、类名、属性类、GameTest、命令、内容 JSON 全部改名为 `basic_ai`。
- 静态属性拆 `observe` / `decide`（`engage_range`、`fire_allocation`）；安装属性改 `aim_outputs`。
- schema 改名与枚举更新，跑 `syncSchemas`。
- 缺省行为不变，GameTest 通过。

### P1：去掉硬编码频道

- 删除 `CONTROL_CHANNEL`；投递与清理遍历 `aim_outputs` 的全部频道。
- 夹具与断言改用频道常量；确认空信号只清本 AI 的槽。

### P2：文档与全量回归

- 更新备忘录 §6.3 / §7.2 的实施状态、`docs/plan/README.md` 索引与首版计划的状态行。
- 跑 `test`、`checkSchemas`、`checkContent`、`runGameTestServer`；记录结果与已知失败。

## 九、验证命令

```powershell
.\gradlew --offline test
.\gradlew --offline checkSchemas
.\gradlew --offline checkContent
.\gradlew --offline runGameTestServer
```

## 十、范围外与后续

- 火控解算、`act.aim` 提前量档位、Target / Reading 输入、驾驶与导航、组网协同、状态机与行为树：均不在本版，设计见总体设计备忘 §6.3 / §7.2 / §7.4。
- 交战距离门 `decide.engage_range` 在本版交付；按目标类别分档的交战距离、最小交战距离、从武器弹道档案自动取有效射程不在本版，理由见备忘录 §7.4。
- 本版只建立“类型改名 + 字段分块”的地基；后续能力按备忘录的能力表逐项加字段，不提前建空块。

## 修订记录

| 版本 | 日期 | 内容 |
| --- | --- | --- |
| v1 | 2026-12-01 | 初版：`ai_gunner` → `basic_ai` 改名、型号字段移入 `observe` / `decide.fire_allocation`、安装侧 `outputs.aim`，行为不变；火控解算与提前量只引用备忘录。 |
| v2 | 2026-12-01 | 实现完成：类型登记改为 `machine_max:basic_ai`，`BasicAiSubsystem` / `BasicAiSubsystemAttr` / `BasicAiSubsystemStaticAttr` / `BasicAiGameTest` 随之改名；静态属性按 `observe` / `decide.fire_allocation` 分块（嵌套块用 `Codec`，外层仍是 `MapCodec`），安装属性改 `outputs.aim` 并删除 `CONTROL_CHANNEL`，投递与清理遍历该表；两份型号 JSON、`mute_7_hull` 接线、四份 schema 与 `syncSchemas` 副本同批更新；`test`、`checkSchemas`、`checkContent` 通过，`runGameTestServer` 143 项全绿（`mmBasicAi` 8 项）。 |
| v3 | 2026-12-01 | 增补交战距离门：`decide.engage_range`（缺省等于扫描半径、解码期要求不大于扫描半径、门外只跟瞄且不推进点射相位）进入代码，`mute_steel:standard_ai_gunner` 配 20/32 作为样例；schema、备忘录 §6.3 / 新 §7.4 与 GameTest 同批更新，新增 `tracksTargetOutsideEngageRangeWithoutFiring`。 |
| v4 | 2026-12-01 | 安装侧接线改为平铺的 `aim_outputs`：删掉 `AiOutputs` 分组 record，频道 → 目标表直接挂在安装属性上，与其它子系统的 `control_outputs` / `rotation_outputs` 同一种构形；驾驶族与常规输入族将来分别用 `move_outputs`、`regular_outputs`。正文与示例同步改写，`mute_7_hull.json`、Builtin 中英 schema、`syncSchemas` 副本与 `BasicAiGameTest` 夹具同批更新。 |
