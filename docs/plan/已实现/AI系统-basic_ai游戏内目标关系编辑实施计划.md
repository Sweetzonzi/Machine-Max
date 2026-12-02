# AI 系统：basic_ai 游戏内目标关系编辑实施计划

- **状态**：已实现；专用服与双客户端验收待补。
- **日期**：2026-12-02。
- **实施仓库**：Machine-Max（NeoForge 1.21.1）。Blockbench 插件只作本地源码参考。

## 1. 目标与边界

玩家走到车旁，用 Machine-Max 的交互键点中 AI 维护口，即可编辑这台 `machine_max:basic_ai` 的目标关系表。无所有权、队伍权限、认领、道具或停机前置条件；野生敌车和别人部署的车也可以改。打开、浏览、取消菜单都不影响作战，只有服务端接受提交才换规则。能否接近并点中维护口就是玩法门槛。

菜单用 AUI HTML/CSS 呈现，直接编辑现有规则，不另设玩法档位、第二套匹配逻辑、原始 JSON 输入、远程入口或全局阵营。内容作者通过现有 `interact_boxes` 配置维护口；未接维护口的 AI 没有新入口。伤害与误伤、开火节奏、索敌范围、旁观者过滤、创造模式调试门禁都保持原样。首个交付内容是 MUTE-7，不恢复旧载具控制面板的入口。

## 2. 现有入口

下列 Java 路径以 `src/main/java/io/github/sweetzonzi/machine_max/` 为根。

| 源码 | 复用点 |
| --- | --- |
| `common/mech/subsystem/attr/dynamic_attr/TargetRelationRule.java`、`BasicAiSubsystemAttr.AiOrient` | 五支选择器、四种关系、Codec、有序表及缺省与空表语义。 |
| `common/mech/subsystem/BasicAiSubsystem.java` | `matchRelation` 是唯一规则求值入口；`relationTo` 另过创造模式门禁；`resetTargeting` 清目标和本 AI 的输出。两端都运行 `onTick`。 |
| `common/mech/vehicle/interact/InteractBox.java`、`common/attachment/LivingEntityEyesightAttachment.java`、`network/payload/SubsystemInteractPayload.java` | 交互区接线、射线选取、点击分发。`InteractBox#canInteract()` 只判可用性，不证明请求者在现场。 |
| `common/mech/subsystem/ItemStorageSubsystem.java`、`common/registry/MMMenus.java`、`client/render/gui/MMGuiManager.java` | 参考 `openMenu` 与 Menu/Screen 注册，不照抄储物菜单的有效性判据。AUI 负责界面，不替换服务端菜单会话。 |
| `AbstractSubsystem#saveData/loadData`、`common/mech/vehicle/data/SubPartData.java`、`common/mech/part/AbstractPart.java` | 既有子系统运行数据保存和恢复，按子系统声明名寻址。 |
| `SubsystemController`、`network/payload/SubsystemSyncPayload.java` | 批量增量同步、新跟踪和重新挂入时的全量补推。 |

Blockbench 源码参照：兄弟仓库 `Machine-Max_BlockbenchPlugin` 的 `src/ui/components/RuleListEditor.vue.js`、`src/doc/rule_spec.js`、`src/lib/rule_edit.js`、`src/ui/SubsystemPanel.vue.js`。插件从规则 schema 派生列和下拉，支持增删、调序及缺省与空表区分；实体 ID、标签 ID、队伍名目前是文本框。游戏端沿用这种交互结构，不移植 Vue 或通用 schema 表单层。还需固定一个回归场景：插件的 `onBranchChange` 发出单条规则，写回却按整表接收，结果是 `[]`；游戏中切换类型只能替换当前行。

### 2.1 Machine-Max 的 AUI 和配置编辑先例

| 本地源码 | 可沿用的做法 | 不直接复用的部分 |
| --- | --- | --- |
| `client/render/gui/screen/VehicleControlScreen.java`、`client/render/gui/panel/PanelConfigEditor.java`、`assets/apricityui/apricity/machine_max/vehicle_control/vehicle_control.html` 与 `vehicle_control_tab03.css` | HTML 排版、独立样式、Java 绑定 AUI `Document`、列表与详情控件、工作副本一次提交整份配置；窗口尺寸变化时保留 Document，以及关闭或移除时回收。资源路径以 `src/main/resources/` 为根。 | `RawInputHandler` 的旧面板入口已停用。AI 页面不挂旧 Tab、3D 预览、座椅、全局静态编辑状态或 `FOR_GUI_TEST`。 |
| `PanelConfigEditor#onSaveConfig` → `ControlDataAccessor#saveControlSet` → `network/payload/ControlGroupSetEditPayload.java` → `AbstractControllableSubsystem#setControlGroupSet` | 一次提交有类型的完整集合；服务端主线程检查来源；换配置后清理旧控制信号。 | 控制组写入要求玩家目前控制该座椅，AI 是现场交互；不用该载荷。旧面板提交时先改本地副本并立即显示 `SAVED`，AI 必须等服务端回执、走世界同步。 |
| `AbstractControllableSubsystem#saveData/loadData` | 复用子系统级 `CompoundTag` 和 `Codec` 这一存档方式。 | 控制组的 `saveData` 确实写入 `control_group_set`，但 `loadData` 中相应解码被注释，不能作为持久化已闭环的例子。AI 的加载和同步须实接，并穿过世界重载测试。 |
| `client/render/gui/screen/BlueprintResearchScreen.java#bindSearchInput` 与 `PdaScreen.java` | 主动使用中的 AUI 界面：HTML 骨架、Java DOM 绑定、`input` 事件局部过滤、无暂停、明确的发包边界。优先参照其实际运行路径而非旧面板设计稿。 | 普通 `ApricityScreen` 本身不持有本功能所需的服务端菜单会话；不能只调用 `setScreen` 或 AUI 通用打开入口。 |

## 3. 规则状态与持久化

### 3.1 一份规则，两种来源

`BasicAiSubsystemAttr#getOrient()` 是只读的内容包默认值。每台 `BasicAiSubsystem` 持有独立的覆盖 `Optional<List<TargetRelationRule>>`，实际生效前用 `List.copyOf` 冻结。选择与求值次序：

```text
有实例覆盖 → 用实例表（包括 []）
无实例覆盖 → 用内容包默认表（可能缺省，也可能是 []）
有效表缺省 → 按当前无表规则，候选活物初筛为 hostile
有效表存在 → 从第一行起查找；首条命中决定关系，未命中为 unknown
```

四种关系均可编辑，显式 `unknown` 同样会结束匹配；只有 `hostile` 进入已有目标筛选和火控流程。例如「红队 → 友方」在「玩家 → 敌对」之上时红队玩家不被锁定，两行对调则以玩家规则为准。「恢复内容包默认」是清除实例覆盖；「清空规则」再应用是写入 `[]`，任何目标都不被选中。手动编辑出碰巧等于默认的表也属于实例覆盖。

存档和传输复用 `TargetRelationRule.CODEC` 与现有整表入口（可用 `AiOrient.CODEC`），保留内容解码逐条定位报错的能力。菜单编辑 `TargetRelationRule` 及现有选择器，参数未填完只存在于草稿。不要在界面或网络层新增关系语义、手写第二套规则解码器，或更改安装 schema、`aim_outputs`、型号数据。

### 3.2 保存、同步与生效时序

| 环节 | 实现契约 |
| --- | --- |
| 保存／恢复 | 在 `BasicAiSubsystem#saveData/loadData` 保留 `super` 调用。建议键 `target_relations_override`，值用 `NbtOps` 编成包含 `target_relations` 的复合标签。覆盖缺省时省略键（传入复用标签时也清除该键），空表实写。缺键继承内容包；坏标签整表回退为继承，输出带宿主和子系统身份的警告，不部分加载。初始化只装状态，不在接线就绪前发信号。 |
| 双端同步 | 为 `BasicAiSubsystem` 加一个访问器，优先沿用 `EntityDataSerializers.COMPOUND_TAG`：`{}` 表示继承，含 `target_relations` 表示覆盖。使用新标签实例，禁止在位修改。网络应用阶段解析一次成不可变快照，不在 `onTick` 解码。客户端遇到坏同步值时保留现值；不从菜单草稿预测世界状态。通过现有子系统增量和全量机制下发，不另建广播。 |
| 规则切换 | 服务端在确认提交的主线程步骤原子换表，并调用现有 `resetTargeting()`，清目标、扫描倒计时、点射相位，向本 AI 的瞄准输出写 `EmptySignal`；不动其他来源。客户端接收不同覆盖时在主线程做同样清理，下一个正常 AI tick 按新表选目标。等值提交不重置；已射出的弹丸不回收。 |
| 生命周期 | 世界保存／加载、收纳实车再放出应保留实例覆盖。骨架蓝图的放置按既有 `readAdditionalData=false`，采用安装默认；不改蓝图格式，也不要求导出时剥除状态。保留 `DATA_CREATIVE_HOSTILE`。 |

创建数据与全量补推都要覆盖晚加入客户端；已有副本用增量改变有效表。新增同步访问器和菜单载荷分别按 `MMPayloadRegistry` 当时的版本升级 `sync` 和 `misc`，并同步 `network/AGENTS.md` 的相关说明。不要改其他协议组。

## 4. 维护口、会话与校验

1. **角色与入口。** 内容侧用 `accurate` 交互区接到 AI，沿用 `onInteract(LivingEntity)`。`BasicAiSubsystem#isInteractable` 只检查 AI 尚存在且未摧毁；不把 `isActive()`、是否有目标或规则表是否为空当门槛。
2. **开菜单。** 服务端使用请求自身的玩家，按现有方式处理交互区点击。AI 菜单复用 `LivingEntityEyesightAttachment#getAccurateInteractBox()` 的范围和遮挡判定，确认当前选中的区连到要打开的 AI。不另做射线或盒距离计算。
3. **提交。** 菜单绑定打开者和原 AI。目标仍能交互、玩家仍活着且非旁观并与目标同维度时，当前菜单可以提交。打开后不再要求瞄准维护口，也不因离开距离或单纯更改接线而关菜单。

| 消息 | 契约 |
| --- | --- |
| 打开 | 复用 `openMenu` 额外数据：会话标识、`(SubPart ID, 声明序序号)`、服务端确认的覆盖快照。内容默认取客户端安装属性；等客户端副本到达前显示加载状态、禁用提交，不把「没就绪」当成空表。 |
| 应用／恢复 | 单一上行：`containerId`、该次打开的会话标识、操作（设置整表／清除覆盖）、按操作携带规则表。服务端从玩家当前的菜单实例取目标，不接受上行另给载具或子系统地址。核对菜单类型、ID、会话、有效性及数据后整表应用。多人可同时编辑，最后一次有效提交生效，不做编辑锁和合并。 |
| 回执 | 仅回编辑者，携带同一会话标识；成功后关闭。可恢复的拒绝保留草稿并给本地化原因；会话已失效则关闭。客户端一次只等待一次提交，旧回执不能关掉新菜单。其他玩家通过子系统同步看到已提交结果；任何世界同步都不覆盖编辑中的草稿。 |

菜单打开与提交共用由 `AiOrient.CODEC` 派生的 `StreamCodec`，用 128 KiB 的 NBT 解码预算，不另传 JSON 字节数组。上行的可选字段缺省表示取消；提交缺省表表示恢复默认，提交显式空表表示清空。玩家覆盖上限为 64 行、单个匹配参数 256 个 UTF-8 字节，由服务端提交和存档读取路径检查；内容包的安装默认不受此限。超限或无效的输入不会应用部分规则。候选清单不是权限表，已消失但语法合法的引用可以保留。所有状态改动在游戏主线程。

## 5. AUI 界面与候选

### 5.1 页面与会话分层

- **服务端会话：** `BasicAiRelationsMenu` 是 Machine-Max 自己的无槽位 `AbstractContainerMenu`，通过 `openMenu` 建立 §4 的会话。它不加载 HTML 或任何客户端 AUI 类型。注册到 `MMMenus` 与 `MMGuiManager`，关闭由原版菜单生命周期收尾；AUI 回调只发 §4 的消息，不能直接改 AI。
- **客户端页面：** `BasicAiRelationsScreen` 保留上述菜单的 `MenuAccess`，只承载 AUI `Document` 与会话内草稿。优先采用 `AbstractContainerScreen<BasicAiRelationsMenu>` + AUI Document 的薄桥接，复用旧面板和现用界面的 Document 生命周期；全屏壳不绘制物品栏，不用原版控件另做一套列表。以 Machine-Max 实际锁定的 AUI `1.3.0` 验证绘制与输入入口。兄弟仓库源码不等于运行依赖版本；即便当前源码有 `ApricityContainerScreen`，其基类与 AUI 自己的 Menu 和槽位布局耦合，不能未经验证就拿它替代本项目菜单。
- **资源：** 建议 `src/main/resources/assets/apricityui/apricity/machine_max/ai_relations/{ai_relations.html,ai_relations.css}`，逻辑路径 `machine_max/ai_relations/ai_relations.html`。HTML/CSS 管页面骨架与样式，Java 管草稿、选项与绑定。不走为只读 HUD 设计的 `data-mm-*`／MoLang，也不需要新脚本运行层。用 DOM `setTextContent` 渲染名称、ID 和错误，有动态 HTML 时须转义。样式沿用研究界面和旧配置页的紧凑版式，资源独立、不耦合旧面板 CSS。
- **生命周期与输入：** 每次会话创建一个 Document；尺寸／GUI 缩放改变保留草稿、搜索词及选中行。资源重载时绑定新节点、从已有草稿重画，不重复绑定同一动作；关闭、服务端收回或切换 Screen 时只释放该次 Document、焦点和回调。界面不暂停单人世界。输入由 AUI 和 Screen 各处理一次；首先由打开的选择器消费 Escape，未打开选择器时 Escape 才丢弃未提交草稿并关菜单。验证滚轮、按键与搜索焦点不会漏到世界或车辆控制；`RawInputHandler` 有只针对 `VehicleControlScreen` 的门，若新页出现穿透，只补必要的屏蔽，保留已按下动作的释放，不复活旧入口。

P2 开头先用锁定版本和一个无槽位测试菜单跑通最小实机页：显示 HTML、点击一次只触发一次、搜索能输入、列表能滚动、关闭后 Document 消失且服务端菜单关闭，再接业务控件。只验证可用的 AUI API，不能把浏览器正常、兄弟仓库有类或旧样式存在当作实机通过；若该版本的容器承载方式不适配，调整客户端桥接，不绕开服务端会话、不升级 AUI 依赖。

### 5.2 规则表与搜索控件

布局为「顺序｜匹配类型｜参数｜关系｜行操作」，列表可滚动，支持添加、删除、上移和下移。顶部标识目标 AI 与数据来源，底部放清空、恢复默认、取消与应用；长 ID 不得把行操作挤出屏幕。初次打开显示有效表；缺省显示独立状态。编辑、调序、清空与恢复默认预览只动草稿，应用才发送。没有默认规则表时也能直接创建显式空表，不要求加入占位行。

| `type` | 参数 | 选项来源与保存值 |
| --- | --- | --- |
| `team` | `name` | 当前连接同步到的计分板队伍；按显示名和内部名搜索，保存内部名。没队伍时显示无候选。 |
| `entity_type` | `id` | `BuiltInRegistries.ENTITY_TYPE` 注册键；显示本地化名称与完整 ID，均可搜索，包含 `minecraft:player` 与模组类型。不要实例化实体来判 `LivingEntity`，也不以 `MobCategory.MISC` 粗筛；实际识别范围由 AI 的原有候选过滤决定。 |
| `entity_type_tag` | `id` | 当前连接已加载的实体类型标签，例如 `BuiltInRegistries.ENTITY_TYPE.getTagNames()` 的 `TagKey#location`；界面可加 `#`，保存的 ID 不加。包含数据包与模组标签。 |
| `hostility` | `value` | 用 `TargetRelationRule.Hostility` 给出敌意／中立／被动，保存 `enemy`／`neutral`／`passive`。 |
| `any` | 无 | 任意活物，不渲染参数控件。 |

匹配类型、关系与 `hostility` 用有限下拉；实体、标签、队伍共用一个按当前行切换的搜索面板，参照研究界面的 AUI 文本输入 `input` 事件和 Java 过滤，结果区独立滚动。在 AUI 上验证 `<select>` 的下拉和遮挡；搜索面板不依赖浏览器 `<datalist>` 或网页原生弹层。搜索词只参与筛选，选中候选才改草稿值；输入时更新结果列表，不重建输入框导致光标跳动。打开菜单时取候选快照，进入参数选择器时可刷新；不扫描世界实体、不遍历数据包文件、不为每行复制全量候选。专用服验证队伍和标签同步；只有某一来源在客户端确实缺失时才考虑为该类补一条有界下行。已存的实体、标签或队伍消失时显示原值和「当前不可用」，允许原样应用、另选或删除。规则匹配继续读实体当前队伍与标签，不缓存标签成员或目标关系。

切换匹配类型只重建选中行，保留该行的关系并清掉旧参数；`entity_type` 和 `entity_type_tag` 虽然都叫 `id`，也不串值。新行和切换类型后的行可暂处「未选择参数」，有未完成行时禁用应用，不替玩家选第一个合法候选。静态选项由现有枚举和选择器派生。菜单、参数提示、关系和错误加入 `zh_cn`、`en_us`；错误和缺失状态不能只靠颜色传达。

## 6. MUTE-7 接线

在 `src/main/resources/spark_modules/Machine-Max_Mute_Steel/mute_steel/` 内完成：

1. `parts/mute_7/mute_7_hull.json` 的 `sub_part.machine_max.main` 新增 `interact_boxes` 项 `interact.mute_steel.ai_maintenance`，`interact_mode: accurate`，`bone` 指向维护口骨骼，`signal_targets` 通过一条频道直指 `subsystem.mute_steel.ai_core`；不接总线事件，不以 AI 锁定或开火门控。格式看 BuiltIn 的 `parts/prop/container_16x16x8.json`。
2. `models/part/mute_7/mute_7.geo.json` 的维护口体积与 `AiCoreHitBox` 同中心，六面各外扩 1 个模型单位，不添加可见模型。`AiCoreHitBox` 仍只用于损伤判定；实际能否点中取决于站位和装甲遮挡。
3. 包内 `lang/zh_cn.json`、`lang/en_us.json` 添加交互名。保留默认 `orient.target_relations` 和 `aim_outputs`；不改模板、世界生成配置或在做的结构资源来实现菜单。

## 7. 实施批次与验收

| 批次 | 交付与退出条件 |
| --- | --- |
| P1 规则状态 | 先打通实例状态、存档、下行与清理路径，使用测试直接驱动规则应用，不依赖 UI；完成 T1–T5 的自动化部分。 |
| P2 现场菜单 | 先跑通 §5.1 的 AUI 最小页，再接通服务端现场校验、菜单、请求与回执，加入搜索候选。用最小测试夹具验证 T6–T10 与 T13；保留专用服验证记录。 |
| P3 MUTE-7 | 接模型与交互区、补双语，跑通 T11–T12 和全量检查；在正式入口复验 T13。记录未跑的车道，不以单测代替实机。 |

| 编号 | 验收场景 | 车道 |
| --- | --- | --- |
| T1 | 默认有表、默认空表、默认缺省；实例覆盖、空覆盖、恢复默认。重排改变优先级，显式 `unknown` 短路，创造模式门禁与旁观者过滤不变。 | `BasicAiOrientCodecTest`、`BasicAiGameTest` |
| T2 | 五类规则、四种关系与行序往返；NBT 缺键、空表、坏键、超限无部分应用；既有内容 JSON 可解码。 | JUnit、GameTest |
| T3 | 已有瞄准/扳机位时应用：立即清旧目标、点射相位和本 AI 输入；不清其他来源；等值提交不打断点射。 | `BasicAiGameTest` |
| T4 | 同配置两台只变一台；保存重载、实车收纳重放保留；骨架蓝图采用安装默认。已消失但语法合法的引用可往返。 | GameTest、实机 |
| T5 | 已有客户端收到增量；晚加入和停用后重挂拿到全量；空表及恢复默认两端一致。 | 同步测试、双客户端专用服 |
| T6 | 非所有者近身点正确区可开；开关菜单不影响 AI，空表后可再开。超距、遮挡、旁观、错误区名、伪造触发者、AI 已摧毁均不开。 | `InteractBoxGameTest` 扩展或等价服务端用例、专用服 |
| T7 | 拒绝菜单关闭、换维度、部件拆除或切到另一台后发来的旧请求；不能改原对象或新对象。已打开的菜单不因车驶远而失效。有效菜单上的业务拒绝保留草稿。 | 服务端用例、专用服 |
| T8 | 消息编解码、空表与恢复操作、会话标识、超行数/字节数、非法结构与缺参；拒绝不应用部分规则。 | JUnit、服务端处理用例 |
| T9 | 三行表中只切中间行 `entity_type → entity_type_tag → any`，两侧规则、顺序与该行关系均保留，旧 ID 不串用；增删、调序、取消、空表和恢复各自生效。 | 草稿逻辑测试、客户端 |
| T10 | 原版/模组实体、计分板队伍、自定义类型标签可搜索；重开更新候选，缺失引用保留；保存的是 ID 或内部名，不是显示名。 | 专用服 |
| T11 | 完整 MUTE-7 带装甲可从正常站位选中维护口，不改变原受击箱。生存玩家接近在线敌车并提交空表才停火，恢复默认可重新索敌。 | `checkContent`、`runClient`、专用服 |
| T12 | 两个玩家同时打开，无锁，后一次有效提交生效；中英文在小窗口可滚动，长 ID、缺失项与错误不重叠。 | 双客户端专用服 |
| T13 | 锁定版本实机中改变 GUI 缩放、调整窗口与重载页面：保留规则草稿且没有重复事件。滚动与文本输入不串到载具控制；选择器 Escape 只收起选择器；菜单关闭、目标失效或换界面后不留下 AUI 遮挡、焦点、旧回调或服务端可写会话；打开时单人世界不暂停。 | `runClient`、专用服 |

Machine-Max 根目录，Java 21，日常执行带 `--offline`：

```powershell
.\gradlew --offline test --tests '*BasicAi*'
.\gradlew --offline test checkContent
.\gradlew --offline runGameTestServer
.\gradlew --offline runClient
```

实际改了 schema 才运行 `syncSchemas` 与 `checkSchemas`。单测使用自造规则和夹具，不固定 MUTE-7 的默认条数、顺序、几何尺寸或战斗数值；真实内容接线走 `checkContent` 和实机。分清既有失败与本次回归。不为本任务编改 Blockbench 插件、ARMS-Core、上游框架、构建脚本或未提交的结构资源。

### 当前实施与验证

- 已接入规则覆盖、NBT 和同步、现场菜单与 AUI 草稿页、MUTE-7 的 AI 交互区。靠近车体，对准 AI 核心周围，出现「AI 维护口」提示时按互动键（默认 `F`）。编辑的是实例，面板打开时 AI 照常行动。
- 维护口与实例覆盖接入后，`test checkContent runGameTestServer` 通过（175 项必要 GameTest）。测试覆盖清空后撤回 AI 输出、空表存档往返、恢复默认和实例隔离，以及维护口接线与停机可用性，不对模型几何设断言。
- 改用派生 `StreamCodec` 后，`test --tests '*BasicAi*' --tests '*InteractBox*'` 共 52 项通过，覆盖取消、恢复默认与空表的网络区分、解码预算和拖拽位移。游戏内拖拽效果已由玩家确认；不同 GUI 缩放以及专用服双客户端的菜单关闭与同步尚未完整验收。
