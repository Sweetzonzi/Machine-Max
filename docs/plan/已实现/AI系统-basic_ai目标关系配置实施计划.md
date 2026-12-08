# AI 系统：`basic_ai` 目标关系配置实施计划

> 状态：已实现（2026-12-01）。安装侧 `orient.target_relations` 的严格解码、`BasicAiSubsystem#relationTo` 的顺序判别与旧行为回退、Builtin 中英文安装 schema 与 `syncSchemas` 副本均已落地；五种选择器（队伍、实体类型、类型标签、任意活物、原版敌意分类）由 Codec 单测与 `mmBasicAi` GameTest 覆盖，换队与创造开关口径也在其中。多人实机验收待完成。

## 1. 本次交付

给每台 `basic_ai` 一张可选、有序的目标关系表，只在零件的子系统安装项上配置。型号不声明规则，也没有型号到安装的继承。每次判别接收一个 `Target`，返回现有的 `TargetRelation` 四值之一，不把候选集合拆成四份，也不把关系挂在目标对象上。同型号的两台 AI 也能把同一个目标判成不同关系。

| 关系 | 本版 `basic_ai` 行为 |
| --- | --- |
| `FRIENDLY` | 已知友方，不选为交战目标 |
| `NEUTRAL` | 已知中立，不选为交战目标 |
| `HOSTILE` | 可进入既有选目标和火控流程，仍受可见性、保持和距离限制 |
| `UNKNOWN` | 未识别，或规则明确要求按未知处理，不选为交战目标 |

这次只替换 `BasicAiSubsystem#relationTo(Target)` 的判别策略。沿用 `EntityTarget`，扫描仍仅产生 `LivingEntity` 目标。不引入阵营注册表、观察者/身份上下文、`Reading`、IFF、伪装、装配体归属、自建投射物扫描，也不改手动锁定、实际伤害或误伤判定。本文确定的是首版 `orient` 格式，取代[总体备忘 §6.3](../进行中/AI系统-无人炮手总体设计备忘.md)表里的 `orient.targets` 等占位设想；现有 `observe` / `decide` / `aim_outputs` 仍按[第二版字段计划](AI系统-basic_ai字段组织与能力第二版计划.md)处理。

## 2. 内容格式

### 2.1 安装项

在零件的 `subsystems` 安装项里写 `orient.target_relations`，`orient` 与 `definition`、`aim_outputs` 同级。`definition` 仍引用静态型号，静态型号继续只提供既有的 `observe`、`decide` 等属性，不读取 `orient`。例如：

```json
{
  "type": "machine_max:basic_ai",
  "definition": "mute_steel:standard_ai_gunner",
  "orient": {
    "target_relations": [
      { "type": "team", "relation": "friendly", "name": "blue" },
      { "type": "team", "relation": "hostile", "name": "red" },
      { "type": "entity_type", "relation": "neutral", "id": "minecraft:villager" },
      { "type": "entity_type_tag", "relation": "hostile", "id": "mute_steel:base_defense_targets" }
    ]
  },
  "aim_outputs": {
    "crew_gunner_control": ["connector.machine_max.hull_turret_axis"]
  }
}
```

`mute_steel:base_defense_targets` 是示例名字，需要作者另行定义原版实体类型标签；写进规则不会创建标签。这个顺序意味着红队村民是敌方，蓝队内即使有命中标签的实体也是友方，无队伍村民即使命中标签仍为中立，未命中任何规则的实体为未知。要让村民无论进哪一队都保持中立，就把村民规则提到两条队伍规则之前。

内置 `MUTE-7` 的 `subsystem.mute_steel.ai_core` 安装项带一张表：`minecraft:player`、`minecraft:villager`、`minecraft:wandering_trader`、`minecraft:iron_golem` 与 `hostility: enemy` 一律判为敌对，其余活物按未知处理——这台车被设定成危险的自动战争机器。玩家是初筛敌对，创造模式玩家仍要过运行期调试开关：开关关闭时不成为目标，`/mm ai hostile creative_players true` 打开后才会被瞄；旁观者由候选过滤挡掉。删掉 `target_relations` 即保留旧行为；要明确禁止这台 AI 选择任何目标，写 `"target_relations": []`。

### 2.2 规则约定

每条规则是一个平铺对象：`type` 必填、决定按哪一项匹配，`relation` 必填、给出命中后的关系，该类型自己的参数也写在同一层（`{"type":"team","relation":"hostile","name":"red"}`）。`type` 取下面五个值之一。这与伤害修改器的条件对象（`DamageModifier.Condition`）同一种写法：判别靠 `type`，不靠"出现了哪个字段"。数组顺序即优先级，第一次匹配立即返回，包括显式的 `unknown`；没有隐含的「队伍比标签优先」，也不能在一条规则里组合条件、否定或多个匹配依据——「其余全部」用 `type: any` 表达，把它写在例外规则之后。

| `type` | 匹配数据 | 参数 |
| --- | --- | --- |
| `team` | 目标**当前**的原版计分板队伍名 | `name`：精确、区分大小写，非空且不能只含空白；用内部名称而非显示名。无队伍时不匹配，不比较观察者属于哪一队 |
| `entity_type` | 目标实体的注册类型 ID | `id`：完整资源 ID，例如 `minecraft:villager`；不看显示名、Java 类的继承关系或实体自己的标签 |
| `entity_type_tag` | 目标注册类型属于哪个原版实体类型标签 | `id`：完整资源 ID，例如 `mute_steel:base_defense_targets`，不加 `#`；不是 `/tag` 给单个实体加的标签 |
| `any` | 任意活物 | 除 `type` 与 `relation` 外没有参数，写 `{"type": "any", "relation": "hostile"}`。放在表尾即「其余全部」，要留例外就把例外写在它前面 |
| `hostility` | 目标在原版代码里的敌意分类 | `value`：`enemy` / `neutral` / `passive`，见下 |

`hostility` 读代码判据而不是实体类型标签：`enemy` 是实现了 `Enemy` 标记的怪物体系（`Monster` 及其全部子类，加上史莱姆、恶魂、幻翼、潜影贝、疣猪兽、末影龙这些直接实现者），`neutral` 是只在被激怒后反击的 `NeutralMob`（狼、蜜蜂、铁傀儡、北极熊、僵尸猪灵、末影人），`passive` 是两者都不是的动物与村民。三类按顺序判定，同时属于前两类的僵尸猪灵、末影人算 `enemy`。这是按类型分类，不读激怒状态，也不等于「此刻会主动攻击」：没被激怒的僵尸猪灵、末影人同样落在 `enemy` 一档。原版没有敌意标签，实体类型标签只按族群与机制划分（`#minecraft:zombies` 含 husk、`#minecraft:undead`、`#minecraft:raiders` 等），要按标签圈选仍用 `entity_type_tag`；`#minecraft:arthropod` 含蜜蜂、`#minecraft:aquatic` 含鱼与海龟，拿它们当敌对分类会误伤。

「打所有怪、不碰动物和村民，队友永远不打」的写法是把例外写前面、`any` 留表尾：

```json
"target_relations": [
  { "type": "team", "relation": "friendly", "name": "blue" },
  { "type": "hostility", "relation": "unknown", "value": "passive" },
  { "type": "any", "relation": "hostile" }
]
```

这个例子里 `neutral` 一档会落到 `any` 变成敌对；若中立生物也不该打，就在 `any` 之前补一条 `{ "type": "hostility", "relation": "unknown", "value": "neutral" }`。

`relation` 只接受小写的 `friendly`、`neutral`、`hostile`、`unknown`。队伍名和资源 ID 不自动修剪、补命名空间或改大小写。队伍目前不存在、语法合法的类型未注册、标签目前没有成员等都只是**不匹配**，不在解码时要求目标世界已加载。这样队伍可晚建，也能引用可选模组提供的实体类型。非法 ID 不属于这种情况，必须报错。

## 3. 缺省、空表与无效值

| 安装表 | 生效策略 |
| --- | --- |
| 缺省 | 旧行为：通过候选过滤的普通生物按敌对；创造模式玩家再走下面的游戏模式门禁 |
| `[]` | 所有目标均判为 `UNKNOWN`，不选任何目标 |
| 非空表 | 按顺序匹配，未命中返回 `UNKNOWN` |
| 无效 | 该安装项走现有加载错误流程，禁止吞掉错误后当成无表 |

`orient` 缺省或为 `{}` 均表示没声明规则；`null`、错类型或拼错 `orient` 内的字段均报错。编码时允许把空 `orient` 归一化成缺省，但 `target_relations: []` 必须原样保留。

**玩家目标另有一道游戏模式门禁。** 规则表与旧 PvE 判别给出的只是初筛关系：目标若是创造模式玩家，还要看运行期调试开关 `/mm ai hostile creative_players`——开关关闭时一律收敛为中立，表里明确写了玩家敌对也一样，因为初筛只回答“这类目标算不算敌方”，游戏模式回答“这个玩家此刻能不能打”。开关打开后才按初筛结果生效；生存、冒险模式玩家不受这道门禁影响。旁观者更早就被候选过滤挡掉，隐身等门槛在两种模式都生效，命中敌对规则也不能绕过。仍按原版及现有火控流程处理伤害，规则不授予伤害权限。

## 4. Java 落点

下表路径均相对于 `src/main/java/io/github/sweetzonzi/machine_max/`。保留 `TargetRelation` 在 `common/mech/target/`，避免让通用目标接口或枚举依赖 `basic_ai` 配置。

| 文件 | 改动 |
| --- | --- |
| `common/mech/subsystem/attr/dynamic_attr/TargetRelationRule.java`（新增） | 不可变单条规则，持有关系与一个带类型的选择器。选择器是 `sealed interface`，五个实现各自声明一个 `MapCodec`；规则 Codec 由 `Codec.dispatch` 按 `type` 分派，分派到的 codec 与 `relation` 拼在同一张 map 上，因此 JSON 里 `type`、`relation` 与该类型的参数是平级字段。队伍名存字符串，类型存 `ResourceLocation`，标签存 `TagKey<EntityType<?>>`，任意活物无参数，敌意分类存 `Hostility` 枚举。提供规则 Codec 和 `matches(LivingEntity)`；关系的 JSON 小写映射留在这个 Codec，不要求修改公共枚举 |
| `common/mech/subsystem/attr/dynamic_attr/BasicAiSubsystemAttr.java` | 安装 Codec 增加 `orient`，用值类型 `AiOrient` 存 `Optional<List<TargetRelationRule>>`。构造时做不可变拷贝，保留顺序和缺省/空表的区分。保留已有无规则构造入口，委托到缺省配置 |
| `common/mech/subsystem/BasicAiSubsystem.java` | `relationTo(Target)` 先按安装属性给出初筛关系（无表一律敌对、有表按顺序匹配），再对玩家目标过创造模式门禁。不做跨层选表，不缓存单个实体的分类结果 |

`BasicAiSubsystemStaticAttr`、型号 Codec、静态 schema 和 `machine_max:basic_ai` 类型登记均不改；安装项继续经 `SubsystemCodecs.INSTALL_CODEC` 分派。

### 4.1 严格解码

安装项的 `orient` 解码器先确认对象结构，并区分「没写字段」与「写了 `null`」；`target_relations` 的数组解码逐条解析并给错误补上 `orient.target_relations[索引]` 前缀。单条规则的 Codec 先在规则对象上读 `type`，再按该类型把 `relation` 与该类型的参数一起解出。因此缺 `type`、未知 `type`、缺 `relation`、缺该类型的参数、非字符串值、空队伍名、非法/未带命名空间的资源 ID、`#` 前缀、未知关系都由相应 Codec 报出并指出失败字段。

未知字段按 Codec 的默认口径忽略（与伤害修改器的条件对象一致），因此运行期只校验结构与取值；schema 的 `additionalProperties: false` 负责在编辑器里拦住拼错的字段名。安装项顶层的校验方式不变。

先用真实加载路径的 `DynamicOps` 验证字段存在性，尤其是 JSON 的显式 `null`；若普通可选字段 Codec 读不到它，就在这一块的读取器中检查原始键的存在性。报错至少指出失败字段，规则内错误要带 `orient.target_relations[索引]`；外层沿用现有内容加载器报告文件或安装位置。使用保持顺序的整表解码，不允许跳过坏行或接纳部分结果。自动校验覆盖完整安装项，不只测试单条规则。

### 4.2 每次判别读取什么

`BasicAiSubsystem#relationTo(Target)` 的控制流如下，示意中 `targetRelations` 来自该安装项的 `AiOrient`，`creativeHostile` 是运行期调试开关：

```java
private TargetRelation relationTo(Target target) {
    if (!(target instanceof EntityTarget entityTarget)
            || !(entityTarget.entity() instanceof LivingEntity living)) {
        return TargetRelation.UNKNOWN;
    }
    return gateCreativePlayer(living, matchRelation(living));
}

private TargetRelation matchRelation(LivingEntity living) {
    if (targetRelations.isEmpty()) return TargetRelation.HOSTILE;
    for (TargetRelationRule rule : targetRelations.get()) {
        if (rule.matches(living)) return rule.relation();
    }
    return TargetRelation.UNKNOWN;
}

private TargetRelation gateCreativePlayer(LivingEntity living, TargetRelation relation) {
    if (relation != TargetRelation.HOSTILE) return relation;
    if (!(living instanceof Player player) || !player.isCreative()) return relation;
    return creativeHostile ? relation : TargetRelation.NEUTRAL;
}
```

`team` 用 `living.getTeam()` 和队伍的内部名比对，`entity_type` 用 `living.getType()` 的注册 ID 比对，`entity_type_tag` 对 `living.getType()` 查当前标签成员，`any` 恒为命中，`hostility` 对目标查 `Enemy` / `NeutralMob` 两个代码标记。只保留解析好的选择器，不把队伍对象、标签成员集或实体分类存进安装属性。判别仍在本端主线程进行；已有实例下一次判断时可看到其本端已更新的队伍和标签数据。本计划不增加安装 JSON 的热重载，不承诺将新表推给已经创建的 AI。

### 4.3 接入现有保持与输出

1. 首次扫描、当前目标每 tick 校验、在交战距离外的周期重扫，继续经现有 `isVisibleHostile` 统一用 `relationTo`。扫描半径、距离排序、视线判断、保持和火力分配不因加规则改变。
2. 当前目标换队等原因变为非敌对时，下一次本端 `onTick` 校验立即走 `dropTarget()`，重置扫描计时与点射相位。同一 tick 尝试重选：有替补则发新目标的瞄准信号，没有则用现有 `EmptySignal` 只撤销本台 AI 的输出，不清别的控制来源。
3. 当前目标已经在交战距离内且仍有效时，继续保持，不因新出现一个更近的敌方而重置点射。当前目标在交战距离外时，仍按现有扫描间隔优先寻找交战距离内的可见敌方；重选前只跟瞄，不发开火请求。
4. 两端仍各自执行已有的目标与瞄准流程，实际射击结果以服务端为准。不新增关系枚举同步或目标快照。实现时核对规则随安装项沿既有内容路径到达客户端，并用多人验收确认。若任一端丢表或把 `[]` 变成缺省，要修现有内容路径，不能当成正常的旧行为。队伍同步在途时可有短暂画面差异，收到更新后的本端 tick 应收敛。

## 5. 施工顺序

| 阶段 | 交付与退出条件 |
| --- | --- |
| P0 · 安装格式 | 安装 Codec、安装规则值类型；旧 JSON 可读；格式错误有路径，缺省/空表往返不混淆。先完成解码和规则顺序单测 |
| P1 · 行为接入 | `relationTo` 使用安装表，保留旧行为分支；不改候选、保持和火控计时。新增真实世界 GameTest 验证队伍、实体类型、标签、保持与替换 |
| P2 · 内容工具 | 只改 Builtin 中英文的安装 schema `schemas/subsystem/dynamic/basic_ai_dynamic_attr.schema.json`，补 `orient.target_relations`、规则 `type` 的枚举与各类型参数约束、未命中说明。用 `syncSchemas` 更新模板、生成副本、技能快照及相关清单，不手改副本。将示例整理进内容作者说明；不改变已有无人炮手型号或安装项的玩法 |
| P3 · 验收 | 通过 §6 的 Codec/内容检查、AI 用例和多人手测后更新索引状态；若其它测试有既有失败，记录具体用例和对照结果，不计作本功能通过的证据 |

## 6. 验收判据

### 6.1 编解码和内容检查

| 用例 | 必须看到的结果 |
| --- | --- |
| 旧安装；显式空 `orient` | 用原格式型号成功构建安装项；字段缺省仍走旧行为，空 `orient` 可归一化 |
| 非空表、空表分别往返 | 规则顺序、关系、选择器不丢；空表重读后仍存在，不恢复旧行为 |
| 多条规则都命中；显式 `unknown` 在前 | 第一条决定结果；把两条对调后结果改变，`unknown` 不继续匹配 |
| `orient: null`、`target_relations: null`、错误类型、漏字段、缺 `type` 或缺 `relation`、该类型缺参数及非法 ID | 安装 Codec 报错，不产出可安装的降级属性；错误能定位到字段或数组行 |
| 合法但不存在的资源 ID / 队伍名 | 能读入；运行时不匹配，可继续尝试下一条规则，不会掉回旧行为 |
| `any` 与 `hostility` | `type: any` 命中剩余全部、让位给写在它前面的规则；`type` 写成未知值、`hostility` 的 `value` 大小写不符或是未知分类，都按解码错误拒收 |

Codec 纯逻辑用例放 `src/test/java`。通过 `SubsystemCodecs.INSTALL_CODEC` 验证安装分派路径；解析所需的原格式型号在测试中以专用 ID 准备，避免固定第一方内容数值。`checkSchemas` 检查副本同步，`checkContent` 做仓库内容回归，不能拿两者替代 Codec 拒收测试。

### 6.2 GameTest 与多人验收

在 `BasicAiGameTest` 复用现有装配、目标生成和火控信号断言，以 `AimInputSignal`、扳机位、`EmptySignal` 为判据，不要求真实伤害。给测试队伍和类型标签使用独立名字；队伍和调试开关恢复现场。测换队时把扫描间隔设得足够长，以区分「逐 tick 失效」与「碰巧到下一轮扫描」。

| 场景 | 验收 |
| --- | --- |
| 更近的目标友方/中立/未知，同视野内较远目标敌对 | 选中敌方。再分别测明确的队伍、精确类型、标签选择器、`any` 兜底与 `enemy` / `neutral` / `passive` 三档，以及多条条件命中时的顺序 |
| 同一目标面对两台引用同一型号、安装表不同的 AI | 两台可分别判为友方与敌方，结果不串到另一台 |
| 正在交战的目标由红换蓝，无替补 / 有替补 | 下一次 AI tick 立即撤销本台输出，或直接发给替补；不留下旧扳机信号，替补从新点射段起步 |
| 敌对但不可见，或不符合原有候选条件 | 不被选中；规则不绕过原有过滤 |
| 旧行为与显式表各测创造模式开关 | 开关关闭时两种安装都不瞄创造模式玩家，表里写了玩家敌对也不例外；开关打开后两种都按初筛结果瞄准；生存模式玩家始终不受开关影响；未命中规则的目标仍是未知 |
| 交战门外保持目标，门内出现新敌方；门内已有有效目标 | 旧的门内优先重扫用例与点射/保持用例继续通过；不选门内友方、不因规则表重置仍有效的门内目标 |
| 专用服带自定义安装表、实体类型标签，客户端加入 | 服务端与客户端完成内容同步后使用同一安装表；分别验证非空表及 `[]`，再用原版计分板换队观察目标切换。复查 MUTE-7：带表时按表把玩家、村民、流浪商人、铁傀儡与敌意生物判为敌对；把 `orient` 整块删掉后行为与加表前一致 |

实现后的开发验收命令：

```powershell
.\gradlew --offline syncSchemas
.\gradlew --offline test checkSchemas checkContent
.\gradlew --offline runGameTestServer
```

## 7. 留给后续的边界

- **玩家自定义：** 安装表可以作为该实例的内容预设。以后可在实例上编辑并保存整表覆盖；重置只移除实例覆盖，回到安装表。安装没写表时重置回旧行为，不能用 `[]` 代替重置。首版不加玩家配置 UI、实例存档字段、网络消息或编辑权限；后续单独定义服务端校验、授权和同步。
- **识别来源：** 将来若真的有 IFF 或伪装信号，`orient` 可加与 `target_relations` 平行的 `identification`，管理接受哪些身份依据、怎样处理缺失或冲突证据；规则仍负责把判别依据映射成关系。首版不直接读取虚构的「真实阵营」，也不提前给这些字段设占位 Codec。
- **规则容器：** 不加 `target_relations.rules`，因为本版没有旁边的配置项。等确实出现与整表同级的设置（比如可配的未命中策略），再决定独立字段还是版本迁移；此版未命中固定为 `UNKNOWN`，不预留空包装或隐含兜底。

## 8. 实施记录

2026-12-01 落地，与本文 §4 的落点一致：

| 交付 | 落地位置与判据 |
| --- | --- |
| 规则值类型 | `common/mech/subsystem/attr/dynamic_attr/TargetRelationRule.java`：不可变规则 + 五种选择器（队伍内部名、实体注册类型 ID、实体类型标签、任意活物、原版敌意分类 `Enemy` / `NeutralMob` / 其余）+ 单条规则 Codec；选择器是 `sealed interface`，各实现自带 `MapCodec`，规则 Codec 由 `Codec.dispatch` 按 `type` 分派，`type` / `relation` / 参数平铺在规则对象上；关系与敌意分类的小写 JSON 映射留在该 Codec，公共枚举不变 |
| 安装项格式 | `BasicAiSubsystemAttr`：嵌套 `AiOrient` 存 `Optional<List<TargetRelationRule>>`，区分「没写」与「写了空表」；`orient` 块拒绝未知字段与显式 `null`，规则内错误带 `orient.target_relations[下标]`；保留无规则构造入口 |
| 判别接入 | `BasicAiSubsystem#relationTo` 先取初筛关系（有表按序匹配、未命中 `UNKNOWN`；无表一律敌对），再对创造模式玩家过运行期调试开关这道门禁。扫描半径、候选过滤、保持、点射与火控计时不变 |
| 内容工具 | Builtin 中英文 `basic_ai_dynamic_attr.schema.json` 补 `orient.target_relations`、规则 `type` 的枚举与各类型参数约束、示例；`syncSchemas` 更新其余内容包的副本、技能快照与 `bundle-manifest.json` |
| 自动校验 | `BasicAiOrientCodecTest`：旧安装、空 `orient` 归一、非空表与空表往返、顺序与各类型参数保真、规则平铺编码（`type` / `relation` / 参数同级、无 `selector` 外壳）、`type` 只收五个取值、各类型缺参数拒收、敌意分类只收三个小写取值、显式 `null`／缺 `type` 或 `relation`／非法 ID 拒收与行号定位；`BasicAiGameTest` 增加 13 条用例，覆盖队伍、精确类型、类型标签、`any` 兜底、`enemy` / `neutral` / `passive` 三档、同型号两张表、换队（有／无替补与点射相位）、创造模式门禁（有表与无表两侧、生存玩家对照）与候选门槛 |

验收结果：

- `./gradlew --offline test checkSchemas checkContent`：通过。
- `./gradlew --offline runGameTestServer`：`mmBasicAi` 批次 23 条全部通过。本次运行的 2 条失败是 `ae86PublishesCabinFeedback` 与 `ae86atPublishesCabinFeedback`，两者在本次改动前的工作树（HEAD `fd4cf989`）同样失败，属基线既有失败；同一批次在另外几次运行里可以全绿，因此这两条只记基线、不计入本功能的通过证据。
- 多人实机验收（专用服务器 + 独立客户端、计分板换队）未做。

同日追加 `any` 与 `hostility` 两个选择器：`TargetRelationRule` 增加 `AnySelector`（只认 `true`）、`HostilitySelector` 与 `Hostility` 枚举（`Enemy` 优先于 `NeutralMob`），规则契约从三种选择器扩到五种；Builtin 中英 schema 的 `oneOf` 增加两支，示例改为「队伍例外 + 中立按未知 + `any` 兜底」；`BasicAiOrientCodecTest` 与 `BasicAiGameTest` 同步补齐。内置 MUTE-7 的安装项同期由无表改为战争机器预设（玩家、村民、流浪商人、铁傀儡与敌意生物敌对，其余未知）。

同一轮还把玩家目标改成「初筛 + 游戏模式门禁」两段：`relationTo` 先用规则表或旧行为给出初筛关系，再对创造模式玩家查运行期调试开关，开关关闭时一律收敛为中立，表里写了玩家敌对也不例外；生存与冒险模式玩家不受影响。`legacyRelationTo` 因此并入「初筛一律敌对 + 门禁」这一条路径，`BasicAiGameTest` 的创造开关用例改写成两侧对照（有表与无表在开关关闭时都不瞄、打开后都瞄），并新增生存玩家对照，`mmBasicAi` 批次因此从 22 条增到 23 条。

2026-12-02 把规则的选择器从「五个并列键恰好写一个」改为 `relation` + `selector`，选择器用 `type` 判别、由 `Codec.dispatch` 分派到该类型的 `MapCodec`，与 `DamageModifier.Condition` 同一种写法：`any` 不再带 `true` 参数，`hostility` 的分类写在 `value` 里，`team` / `entity_type` / `entity_type_tag` 的参数分别是 `name` / `id` / `id`。示例、Builtin 中英 schema、MUTE-7 安装项、`BasicAiOrientCodecTest` 与 `BasicAiGameTest` 的规则串同批改写。运行期因此只校验结构与取值，未知字段按 Codec 默认口径忽略——拼错的字段名由 schema 的 `additionalProperties: false` 在编辑器里拦住；数组下标前缀仍由 `AiOrient` 的逐条解码补上。

同日再把规则外壳压平：`type`、`relation` 与该类型的参数是同一个对象上的平级字段，规则里没有 `selector` 子对象（`{"type":"team","relation":"hostile","name":"red"}`）。`Codec.dispatch` 在规则对象上读 `type`，再把分派到的 codec 与 `relation` 拼成同一张 map，`relation` 因此只解一次；`Selector.CODEC` 失去消费方后被删除，分派由 `TargetRelationRule.CODEC` 承担，`any` 的规则写成 `{"type":"any","relation":"hostile"}`。Builtin 中英 schema 的规则项改为五支 `oneOf`（每支 `type` 常量 + `relation` + 自身参数，`additionalProperties: false`），`relation`、队伍名、资源 ID 与敌意分类抽进 `definitions` 复用。MUTE-7 安装项、`BasicAiGameTest` 与 `BasicAiOrientCodecTest` 的规则串同批改写，并新增「规则编码为平铺对象」一条用例；按旧嵌套形状写的规则在解码期因缺 `type` 被拒，该形状列入拒收表。

验收：`./gradlew --offline test checkSchemas checkContent` 通过；`./gradlew --offline runGameTestServer` 的 173 条用例里 `mmBasicAi` 23 条全绿，失败的 2 条为基线既有（`ae86PublishesCabinFeedback`、`ae86atPublishesCabinFeedback`）。