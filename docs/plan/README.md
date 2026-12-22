# 计划与设计文档索引

本目录存放 Machine-Max 的计划与设计文档，按**实现状态**分为三个子目录。每份文档的头部都有一行状态声明（`**状态**`、`**文档状态**` 或 `> 状态：`），与本索引一致；判定依据写在每行的「判定依据」列，可逐条回代码复核。

## 判据

| 子目录 | 含义 | 判定依据 |
| --- | --- | --- |
| `已实现/` | 文档描述的能力已在代码中落地 | 仓库内存在对应类/文件，且入口在运行路径上 |
| `进行中/` | 部分落地，或只到原型/骨架阶段 | 一半的类已存在，或只有资源原型而无逻辑接入 |
| `计划中/` | 尚未实现，或为分析提案、上游问题记录 | 代码中不存在文档描述的类型 |

三类的划分只看代码现状，与文档的写作完备程度无关。实机画面与玩法的验收结论不进本判据，`已实现/` 的文档可以在状态行里单独标注「实机验收待完成」。文档只要还有未实现的阶段、字段或交付项，就放在 `进行中/`；`已实现/` 只保留全部交付项已落地、仅剩实机验收的文档。

## 已实现

| 文档 | 判定依据 |
| --- | --- |
| [AI系统-basic_ai游戏内目标关系编辑实施计划](已实现/AI系统-basic_ai游戏内目标关系编辑实施计划.md) | MUTE-7 精确维护口打开 AUI 规则表，支持可搜索候选与整行拖拽。覆盖按实例保存并同步，菜单复用规则 Codec；专用服与双客户端验收待补。 |
| [AI系统-basic_ai维护面板与交战策略实施计划](已实现/AI系统-basic_ai维护面板与交战策略实施计划.md) | 单设备两栏维护面板：实例交战距离和开火节奏、只读探测上限、独立启停、耐久和可旋转的三维定位；游戏内画面与交互待验收。 |
| [载具系统-结构生成载具实施计划](已实现/载具系统-结构生成载具实施计划.md) | 自然生成把车位写入区块待办，加载后强制放置，登记即消费；`/place structure` 在结构放好后直接登记，不写待办。验收见 §5 |
| [载具系统-结构生成载具磨损随机化实施计划](已实现/载具系统-结构生成载具磨损随机化实施计划.md) | 结构车位加可选 `wear` 段，按绝对值抽样耐久与陈旧度（车辆级两条轴 + 件级区间内抖动），连带写入组装进度、材料供给、子系统耐久与连接点完整性；`0` 的语义是整件解体，`destroyed` 不写；种子只取世界种子、坐标与模板 id，模板实例不被修改；侵蚀时钟默认值提到 7 游戏日（168000）。单测与 GameTest 清单见文档 §9 |
| [界面-载具模型与座位HUD的AUI接入设计](已实现/界面-载具模型与座位HUD的AUI接入设计.md) | `VehicleModelElement` 绘制三轴投影模型和座位标记，`HudVehicleSnapshot` 提供 `vehicle.*` 查询，随附内容包通过第三人称座椅布局显式挂载内置座位图。游戏内画面与性能待验收。 |
| [界面-车内换座与座位布局HUD调研](已实现/界面-车内换座与座位布局HUD调研.md) | 交付范围 P0–P2 已落地：`VehicleCore#getAllSeats()` / `#nextSeat()`（结构顺序）、`SeatSubsystem#isAvailable()`、`SeatSwitchHelper`、`SeatSwitchPayload` / `SeatSwitchResultPayload`、`SeatSubsystem` 占用同步、四套 builtin 座位图页面，以及按住换座键按 `1`–`9` 的编号直选；座位图由 AUI 页面 + `VehicleModelElement` 承载。P3 打磨项与 P4 可选扩展不在交付范围，见文档 §六 末。 |
| [PDA蓝图终端-详细设计文档](已实现/PDA蓝图终端-详细设计文档.md) | 提交 `271bb934`；`client/render/gui/pda/` 与 `PdaItem` 已落地 |
| [PDA蓝图终端-接口设计文档](已实现/PDA蓝图终端-接口设计文档.md) | 与详细设计同批落地（提交 `271bb934`）；注册项、数据组件、网络包字段均按本文口径实现 |
| [伤害结算相位与装配体投递修改计划](已实现/伤害结算相位与装配体投递修改计划.md) | 提交 `20355f6a`；`settleAccumulatedDamage` 移至 `postTick`，`SubPartHitDamage` 携带完整批次 |
| [制造蓝图-配方与物品拆分设计](已实现/制造蓝图-配方与物品拆分设计.md) | 零件配方与通用制造配方已拆分，两类蓝图物品与装配侧清单均已落地 |
| [动画系统-Part作为动画体重构设计](已实现/动画系统-Part作为动画体重构设计.md) | `Part implements IAnimatable<Part>`；模型/动画/Pose 控制器已上移到 `Part` |
| [抓取系统-详细设计文档](已实现/抓取系统-详细设计文档.md) | `common/mech/grab/` 下 `GrabManager`、`GrabConstraint`、`GrabPhysics` 已落地 |
| [抓取系统-接口设计文档](已实现/抓取系统-接口设计文档.md) | `common/mech/grab/` 已落地；分层与职责边界按本文实现，方法签名见代码 |
| [手动零件组装客户端权威重构计划](已实现/手动零件组装客户端权威重构计划.md) | 装配预览与选择状态存于客户端；服务端只在放置时收包校验 |
| [相机系统-镜头抖动重构设计](已实现/相机系统-镜头抖动重构设计.md) | `CameraShakeController` 承担抖动求解，`DesaturateEffect` 走后期处理管线 |
| [观瞄系统-第三人称参考姿态跟随平滑实施计划](已实现/观瞄系统-第三人称参考姿态跟随平滑实施计划.md) | 逻辑焦点与武器目标即时更新，第三人称显示相机朝向独立追赶，目标环按实际相机投影偏移；代码、自动化测试与客户端验收均完成，`FOLLOW_SECONDS = 0.05` 秒为调教确认值 |
| [观瞄系统-第三人称瞄准点与相机焦点实施计划](已实现/观瞄系统-第三人称瞄准点与相机焦点实施计划.md) | 修订后的方向分离、偏置目标投影与 C 键相机回轨已落地；`test`、schema 与内容包校验通过，G1—G9 客户端实机验收待完成 |
| [武器系统-投射物拦截与受击判定计划](已实现/武器系统-投射物拦截与受击判定计划.md) | 四阶段各自一个提交（`cbe211dc`、`1467d475`、`f67044a3`、`a7153e82`） |
| [武器系统-武器控制器火控与HUD预测设计](已实现/武器系统-武器控制器火控与HUD预测设计.md) | 静态型号、正解标记、单管自动补偿与武器 HUD 查询已接入，K17 独立主炮型号已在单客户端验证 |
| [武器系统-爆炸系统接口设计](已实现/武器系统-爆炸系统接口设计.md) | `common/mech/explosion/` 的类与签名按本文口径实现 |
| [武器系统-碰炸引信与爆炸战斗部实现备忘](已实现/武器系统-碰炸引信与爆炸战斗部实现备忘.md) | 提交 `90fd8fef`；`warheads` 字段与固定碰炸引信已落地 |
| [武器系统-伤害归属实现备忘](已实现/武器系统-伤害归属实现备忘.md) | 弹丸 owner 经 `FireCommand#shooter` 传入（来源 `SeatSubsystem.passenger`），`DamageSource` 带 causing/direct entity；命中起爆经 `EffectContext` 与 `detonate(..., attacker)` 归属，殉爆继承导致殉爆那一击的起因实体（`AbstractSubsystem#getLastDamageAttacker`）；带归属的死亡消息由 `mixin/DamageSourceMixin` 切到 `.player` 键，不新增伤害类型；同载具过滤与载具记功未做；`gradlew --offline test` 与 `runGameTestServer`（含 `damageSourceCarriesTheShooterAsCausingEntity`、`cookoffSourceFollowsTheMagazineModule`、`chamberedRoundDetonatesWithTheBreech`）通过，实机验收待完成 |
| [武器系统-制导组件实现备忘](已实现/武器系统-制导组件实现备忘.md) | 提交 `c1c0db71`；`GuidanceLaw`、`PurePursuitGuidance`、`AuthorityLimits` 已落地 |
| [武器系统-装弹机装填语义与供给绑定重构计划](已实现/武器系统-装弹机装填语义与供给绑定重构计划.md) | `feed` / `magazine` 分块（含 `reload_round_by_round`）、`dockedConsumers` 对接状态机与 `claimedByOther` 控制器独占绑定均已落地，T01—T20 服务端用例通过；客户端画面与 HUD 进度环的实机验收待完成 |
| [研究台界面-研发分组与蓝图库统一重构计划](已实现/研究台界面-研发分组与蓝图库统一重构计划.md) | 提交 `87615e1e`；研究台树形界面与研发分组已在 AUI 上实现 |
| [蓝图库-玩家设计保存与取用设计](已实现/蓝图库-玩家设计保存与取用设计.md) | `BlueprintLibraryClient` 与客户端 `saved_blueprints/*.json` 已落地 |
| [观瞄系统-炮镜HUD自定义分划设计](已实现/观瞄系统-炮镜HUD自定义分划设计.md) | 分划行为与炮镜跟随语义已落地；资源形态为 `huds/*.json` 样式 + `hud_layouts/*.json` 布局，由 `HudModule` / `HudLayoutModule` 载入，客户端 `CustomHud` 渲染 |
| [观瞄系统-主武器落点HUD](已实现/观瞄系统-主武器落点HUD.md) | `SightHud#render` 在 `sight_hud` 层绘制期望目标大环与每根有效发射器的落点小环；落点由 `LauncherSubsystem#findAimHit` 沿发射点与火控修正后的出射方向同时查询物理快照与方块地形，出射方向按 `getInterpolatedEffectiveFireDirection` 在当前/上一快照间球面插值，`ScreenProjectionUtil#worldToScreenOffset` 按当前相机与视场投影；离线 `compileJava` 与 `test` 通过，实机画面验收待完成 |
| [载具下车位置选择-实现计划](已实现/载具下车位置选择-实现计划.md) | 零件 JSON 的下车 locator 与上车位置缓存均已接入乘客落点选择 |
| [内容包诊断-SparkCore适配实现](已实现/内容包诊断-SparkCore适配实现.md) | Spark-Core `e526385d`（v1.4）；`MMDynamicRes` 只留注册表与索引，14 个模块去 catch、JSON 解码走 `PackCodec`，配方/研发经 `SparkPackIssues.report` 上报，领域层抛 `PackContentException`；构建、`runData`、`runServer` 与坏文件探针已验证 |
| [界面-内容包AUI页面加载可行性调查](已实现/界面-内容包AUI页面加载可行性调查.md) | `DocumentModule` 在客户端把内容包 `documents/` 写入 `CLIENT_PACK`（`apricityui:apricity/<key>`），HUD/手册/PDA 共用，`LOCAL_ONLY` 不参与服务端同步；AUI 自动重载并在 `onFinish` 补一次 `HTML.scan()`；客户端实机验收待完成 |
| [内容包分层与命名](已实现/内容包分层与命名.md) | `spark_modules/` 下九个第一方包按 `builtin → kit → 车包` 三层划分并统一 `Machine-Max_` 目录名；`sdkfz` 拆成六个包、`official` 改名 `civilian`、5 件独立道具并入 builtin、每个包自带 schema 副本；`runServer` 加载的部件与子系统数量与拆分前一致 |
| [观瞄系统-HUD专用MoLang上下文设计](已实现/观瞄系统-HUD专用MoLang上下文设计.md) | `client/render/gui/hud/molang/` 下 `HudMolangContext`、`WeaponHudMolangContext`、`HudRuntimeElement`、`HudBallisticTable`、`HudPageBinding` 与 `HudAnimationExpressions.kt` 均已落地，由 `CustomHud#tick` 调度 |
| [武器系统-武器控制器HUD样式与布局设计](已实现/武器系统-武器控制器HUD样式与布局设计.md) | `HudWeaponSnapshot`、`WeaponHudElement` 已落地；控制器宿主、候选并集与 `selection_visibility` 显隐在 `CustomHud` |
| [武器系统-瞄准开火合成控制信号](已实现/武器系统-瞄准开火合成控制信号.md) | 已实现：武器控制器的两张输入表合成一张 `control_inputs`，`ViewInputSignal` 改名 `AimInputSignal` 并携带扳机位，频道类目 `fire` → `control`、`secondary_fire` → `secondary_control`；扳机位取归属者在全部被接受频道上的或，武器站额外接受 `crew_any_control`（民用车的武器站终端），`crew_driver_aim` 改名 `crew_driver_control` 并移入主武器类目；11 条退出武器控制的 aim 频道与它们的越级量条目一并删除，越级量键 27 → 17；炮塔随动由该组喂到的那台火控负责——K17 的导弹组用 `view_targets` 补投只瞄信号，让主炮火控继续驱动炮塔；`crew_driver_control` 接到武器站火控的输入表末位，驾驶员的控制因此是低优先级；`checkContent` 与 schema 同批改，`syncSchemas` 重写 13 份副本；GameTest 按新模型重建（142 项中 140 项通过，两项 AE86 车控反馈为改造前既有失败） |
| [部件系统-公共基础抽象实施计划](已实现/部件系统-公共基础抽象实施计划.md) | `common/mech/part/` 下 `AbstractPart`、`AbstractPartType`、`PartKind(s)`、`PartFactory`、`PartDefinitions`、`PartCreationContext` 与 `vehicle/RegularPart`、`RegularPartType`、`RegularPartData` 齐备；现状 API 见 `docs/部件公共基础接入.md`；§1.3 的 BodyPart 等条目属 ARMS-Core 后续任务 |
| [履带系统-内容包模块与类型注册设计](已实现/履带系统-内容包模块与类型注册设计.md) | `FittingModule` / `FittingType` / `TrackType`、`MMDataComponents.FITTING_TYPE`、`TrackLinkData.track_type`、`MMDynamicRes.FITTING_TYPES` 双端表与协议版本均已落地；单节模型渲染与履带口径的接触/装甲在 `TrackRenderer`、`TrackAttr` |
| [履带系统-数据模型设计](已实现/履带系统-数据模型设计.md) | `TrackAttr`、`FittingVisual` 的字段与 Codec 已落地，材料复用 `track_steel`，接触与装甲口径、单节模型渲染同前条 |
| [渲染-屏幕空间光照物理化设计](已实现/渲染-屏幕空间光照物理化设计.md) | `screen_space_light.fsh` 含线性空间 `1/d²` + 四窗 + 朝向响应 + 有界合成曲线、沿视线积分的空气散射光晕与屏幕空间单轴镜头拉丝（枪口火光缺省不画拉丝）；逐槽上传 `LightView[128]`、`LightColor[128]`、`LightScreen[128]`、`LightAux[128]`、`LightOccl[64]`（星芒的臂长与臂根亮度在光源表里算好）；标定值为首轮锚点，实机观感待按 §4.4 复核 |
| [渲染-屏幕空间遮挡S3设计](已实现/渲染-屏幕空间遮挡S3设计.md) | 已接入min/max深度层级、透视正确 `1/z` 插值、原始像素有限厚度求交与首次命中遮挡；默认每条/每像素总查询预算各256，未知放光；合成深度 GPU 探针已通过；临时 F6 截取同帧的不同预算、64/128点全路径与旧算子对照，多距离游戏验收待做。星芒用光心判定、光晕用逐像素 `t_hit`；逐盏 `SCREEN_RAY` 编码为预留能力 |
| [武器系统-弹药标签与弹链显示设计](已实现/武器系统-弹药标签与弹链显示设计.md) | 历史快照（基线 `4c74444b`）；弹药标签判定在 `BreechModuleAttr.isAmmoCompatible`，弹链在 `WeaponControllerSubsystem#beltOf`；运行期读取由 `CustomHud` 接管 |
| [载具系统-部件摧毁状态与组装重力重构计划](已实现/载具系统-部件摧毁状态与组装重力重构计划.md) | 提交 `e90f2e42`、`2d7c4da9`、`b1d667e4`；`AbstractPart` 持有 `destroyTime` / `tickDestroyState` / `applyGravity`，`RegularPart` 以 `assembling` 命名，`RegularPartData` 含 `destroyed` / `destroy_time`，协议升到 `sync:2.7.0` / `misc:1.3.0`；GameTest 全绿，五条实机验收已于 2026-10-29 通过 |
| [HUD上下文实现与验收](已实现/HUD上下文实现与验收.md) | 上下文、快照、绑定与物理步推进已进入代码，`gradlew --offline build` 含 81 项单测通过；进世界画面与控制组交互的实机验收另行跟踪 |
| [K17动态武器HUD组件接入](已实现/K17动态武器HUD组件接入.md) | 三个 WC 的样式、布局与 `documents/weapon_hud_components/` 页面均就位；`WeaponHudComponentsTest` 覆盖数据绑定与外观变量；面板在 320×240–3840×2160 下的越界与重叠由 `runClient` 验收 |
| [界面-创造栏零部件筛选实施计划](已实现/界面-创造栏零部件筛选实施计划.md) | `client/render/gui/creative/` 下 `CreativePartBrowser`、`SeriesPickerWidget` 与 `CreativeModeInventoryScreenMixin`、`CreativeModeTabsMixin` 已落地，两个目标创造页启用搜索栏与外侧筛选控件；68 份零件定义/106 个变体写入 series 标签，30 条系列译名与 7 条界面文本已生成；T01—T05 通过。实机验收 U01—U16 待执行，结果与偏差见该文 §12 |
| [武器系统-推力分段与变质量计划](已实现/武器系统-推力分段与变质量计划.md) | T1–T6 全部落地（2026-11-06）：`external.thrust` 为段数组（`force` / `start` / `duration` / `propellant_mass`），整表折算进弹道库 `ThrustProfile`，多段积分、段间空隙与燃烧期质量流失生效，装药在解码期校验；`external.mass` 明确为弹体基础质量。builtin 与其余十个包的 schema 副本、技能快照，以及随包 Blockbench 插件 `0.5.15` 的内嵌快照均已同步 |
| [信号系统-子系统发现与投递重构实施计划](已实现/信号系统-子系统发现与投递重构实施计划.md) | P1—P5 分五次提交；`resolveTargets` 只读发现、物理反馈主线程投递、结构变化重建首跳表并清空信号存储、执行器改读输入槽、供给登记改只读发现均已落地；`runGameTestServer` 68 项通过，T11 客户端实机验收待完成 |
| [信号系统-Part信号总线实施计划](已实现/信号系统-Part信号总线实施计划.md) | `AbstractPart` 实现 `ISignalBus`，用独立订阅集合提供 `local` 广播，`SubsystemController` 保持 `global`；订阅随构造/销毁自动订退，结构变化只清临时信号；`SignalTargetResolutionTest` 覆盖 local 展开用例，`PartSignalBusGameTest` 9 项、`runGameTestServer` 65 项通过，ARMS-Core `classes` 成功 |
| [信号系统-操作权与越级优先级设计](已实现/信号系统-操作权与越级优先级设计.md) | P1—P4、P6 已实施：`Signal#priority`（默认 0、`withPriority` 协变返回、`priorityOf` 兜底裸值）与 `ControlGroup.priorities`（按频道的稀疏非负整数表、负值解码即错、活动子组按键覆盖基础组）落地，`WeaponControllerSubsystem#selectInputSlot` 让瞄准、开火扫描与标准化指令三处按"越级量 → 档位 → 稳定身份"取唯一来源；频道名统一为 `crew_<role>_<category>[_<device>]`，17 份预设、13 个武器控制器、4 处 Java 默认列表、3 份连接点接线与 5 份模板的内嵌快照全部迁完，补 `mtlb_commander`；`checkContent` 增加"越级量键必须是这一组会发出的频道"（18 条键），新增 `SignalPriorityContractTest`，`runGameTestServer` 60 条通过。P5（战机前后座等内容用例）与 P7（驾驶读取点接入排序）未实施 |
| [信号系统-Part级名字解析与子系统封装](已实现/信号系统-Part级名字解析与子系统封装.md) | S1—S7 全部落地：具名目标作用域是 Part（`setTargetFromNames` 聚合整个 Part）、`SubPart#subsystems` 封装为 `ownSubsystems` / `findOwnSubsystem` / `findSubsystem` / `installSubsystem`、按名查找只有 `AbstractPart` 的 `findSubsystem` / `findConnector` / `findInteractBox`（无常驻索引）、`checkContent` 与 `PartSignalNameUniquenessTest` 补三类名字唯一性判据、座位定序只由结构决定（`VehicleCore#getAllSeats()` / `#nextSeat()`）、9 个网络载荷（子系统、座位/视点、连接点）按 `(子零件 ID, 声明序序号)` 寻址并提升 `input:3.0.0` / `sync:9.0.0` / `misc:2.0.0`（`SubsystemInteractPayload` 保持交互区名）；`StructureSequenceGameTest`、`PartSignalBusGameTest#namedTargetsResolveAcrossSubParts`、`PartSignalNameUniquenessTest`、`SeatSwitchGameTest` 与 `runGameTestServer` 66 项全绿 |
| [子系统-下游类型注册开放与内置迁移计划-静态表方案](已实现/子系统-下游类型注册开放与内置迁移计划-静态表方案.md) | `SubsystemKinds`（21 条已开放内置登记、`Kind` 两侧 Codec、`seal`）、`SubsystemCodecs` 两个分派 Codec、基类 final `getType()` 与解码期型号绑定均已落地；两张子系统 NeoForge 注册表、48 项 `RegisterEvent` 登记与 `SubsystemTypes` 枚举已删除，50 处 `getType()` 覆写移除；顶层 schema 的 `type` 采用 21 项枚举 + 外部分支。`joint_driver`、`scriptable`、`battery` 的字段契约未定稿，登记被注释掉、schema 也不提供（编辑器与运行时都按未知类型拒绝）；`SubsystemKindDispatchTest` 8 项、`runGameTestServer` 56 项、`build` 通过 |
| [观瞄系统-武器控制器视点发现与视点候选合并计划](已实现/观瞄系统-武器控制器视点发现与视点候选合并计划.md) | 已实现：武器控制器用 `camera_discovery_targets` 声明自己负责的视点，座椅的 `getViewCandidates()` = 静态列表 ∪ 当前活动武器控制器的发现结果（按实例去重、配对到首次发现它的控制器），五个读点（座椅 tick、切换、退回判据、服务端校验、机构配对）统一读它；发现表按「同 Part 具名 / 跨 Part 连接点名 / 跨 Part `global`」三种写法取值，`checkContent` 补四条判据（第四条按模板装配体反查「这台视点有没有声明者」）；迁移只做 M1A2 SEP，镜头归武器的（炮手镜、机枪镜、遥控武器站镜）由对应火控声明（`main_controller` / `loader_mg_controller` / `aa_controller` / `rws_controller`），车长周视镜作为席位设备留在座位静态声明；T01—T14 由 `ViewpointDiscoveryGameTest` 与既有的 `CameraDiscoveryGameTest` / `SignalPipelineGameTest` 覆盖，T11 为 `checkContent` 的手工注入验证；`test`、`runGameTestServer`（119 项，视点用例全绿）、`checkSchemas`、`checkContent` 通过，客户端画面验收待完成 |
| [观瞄系统-目标锁定宿主通用化实施计划](已实现/观瞄系统-目标锁定宿主通用化实施计划.md) | MM 已实现。`SeatSubsystem` 和非座椅测试宿主共用 `ITargetLockHost`、`TargetLock` 与 `TargetLockSensor`。玩家绑定决定本地观测和 HUD，`input:11.0.0` 按子零件 ID 和子系统序号寻址。ARMS-Core 的实际中枢接入单独实施。 |
| [载具系统-锁扣子系统实施计划](已实现/载具系统-锁扣子系统实施计划.md) | 锁扣的实现与验证已完成：同件动态配对、跨件拓扑与持久化、重扣门控、状态输出和桑塔纳车门/盖板接线；自动化判据及客户端声音、铰链叠加与 G1–G5 人工验收通过 |
| [载具系统-锁扣分离冲量设计](已实现/载具系统-锁扣分离冲量设计.md) | P0–P3 全部落地；四个静态字段、主动解扣与意外脱锁冲量、桑塔纳标定及 §9 G1–G2 测试通过 |
| [武器系统-AmmoBelt与发射器装填第一阶段重构计划](已实现/武器系统-AmmoBelt与发射器装填第一阶段重构计划.md) | 第一阶段 P1–P5 已实施并经持续实际使用验证；§10 列的是后续扩展，不属于该阶段缺口 |
| [物理-运动学刚体接约束入世后步进崩溃](已实现/物理-运动学刚体接约束入世后步进崩溃.md) | 项目侧规避方案已落地，上游 issue 已提交；归档复现描述、根因分析与验证记录 |
| [物理系统-WorldSnapshot纳入PAWN查询计划](已实现/物理系统-WorldSnapshot纳入PAWN查询计划.md) | PAWN 快照查询与实体移除 GameTest 通过；客户端确认玩家阻挡放置、爆炸伤害实体正常。Bullet 与业务层排序、代理过滤及爆炸聚合去重经代码核验；卸载清理链经代码审查，无需专项测试 |
| [信号系统-事件车道设计](已实现/信号系统-事件车道设计.md) | 事件车道与值车道并行：`onSignalEvent`、`emitSignal` 三档重载、`broadcastEvent`、投递会话 `EventDispatch`（按「接收者 × 到达频道」重访判定终止环路）、两个总线覆写；`resolveTargets` 的投递点一档、`SignalPort#onSignalEvent` 的跨零件转发、`SubsystemController#acceptAllRoutingInput`；交互区按解析结果分事件线与交互目标两档并据此判定激活；`checkContent` 增交互区事件线规则。车道只在单端内投递，跨端一致由消费方自己同步，不做镜像。`test`、`runGameTestServer`、`checkContent` 通过，实机验收待完成 |
| [命令-载具召唤命令设计](已实现/命令-载具召唤命令设计.md) | `VehicleCommand#summon` 按模板 id 在接地锚点召唤载具：`ResourceLocationArgument.id()` + `suggestResource` 补全、`Vec3Argument.vec3(false)` 字面坐标、`AngleArgument.angle()` 朝向、`force` 字面量跳过落点校验；几何与入世走 `VehiclePlacementService`，落点判定拆成 `PlacementRejection` 枚举（边界／建造高度／区块／方块／占位）由 `findRejection` 返回、`canPlace` 退化为判空；九条消息键经 `MMLanguageRegistry` 生成。`compileJava`／`compileKotlin`／`test`／`runData` 通过，十五条人工验收待完成 |
| [AI系统-basic_ai字段组织与能力第二版计划](已实现/AI系统-basic_ai字段组织与能力第二版计划.md) | 类型登记为 `machine_max:basic_ai`，`BasicAiSubsystem` / `BasicAiSubsystemAttr` / `BasicAiSubsystemStaticAttr` / `BasicAiGameTest` 同批改名落地；型号字段分块为 `observe` / `decide`（`engage_range`、`fire_allocation`），安装侧用平铺的 `aim_outputs`（与其它子系统的 `*_outputs` 同形），投递与清理遍历该表，频道名只由内容给出；交战距离门外只跟瞄不开火、缺省等于扫描半径；两份型号 JSON、`mute_7_hull` 接线、四份 schema 与 `syncSchemas` 副本同批更新；`test`、`checkSchemas`、`checkContent` 通过 |
| [AI系统-basic_ai目标关系配置实施计划](已实现/AI系统-basic_ai目标关系配置实施计划.md) | 安装侧 `orient.target_relations` 落地：`TargetRelationRule` 提供队伍／实体类型／类型标签／任意活物（`any`）／原版敌意分类（`hostility`：`enemy` / `neutral` / `passive`，按 `Enemy` 与 `NeutralMob` 标记）五种选择器，规则是平铺的 `type` + `relation` + 该类型参数、由 `type` 分派（与伤害修改器的条件对象同一种写法），缺／未知 `type`、该类型缺参数与非法取值拒收；`BasicAiSubsystemAttr.AiOrient` 区分缺省与空表、错误带 `orient.target_relations[下标]`；`BasicAiSubsystem#relationTo` 先取初筛关系（有表按序匹配、无表一律敌对），再对创造模式玩家过运行期调试开关这道门禁，扫描、保持与火控计时不变；内置 MUTE-7 安装项改为战争机器预设（玩家、村民、流浪商人、铁傀儡与敌意生物初筛敌对，创造模式玩家仍由开关放行）；Builtin 中英文安装 schema 补字段说明与示例并经 `syncSchemas` 同步；`BasicAiOrientCodecTest` 与 `mmBasicAi` GameTest（23 条）通过，`checkSchemas`、`checkContent` 通过 |
| [武器系统-零件内置碰炸弹头设计备忘](已实现/武器系统-零件内置碰炸弹头设计备忘.md) | `machine_max:warhead` 已登记（`SubsystemKinds`），`WarheadSubsystem` 与两侧属性类、`fuze` / `charge` 两个模块属性类落地；三条触发途径（引信框碰撞、`control_inputs` 的手动起爆频道、交互区直连），`fuze.delay` 倒计时（同步 + 存档 + 主线程到期结算，不足一个 tick 的零头靠宿主速度外推起爆点），倒计时期间引信被毁立即诱爆、装药被毁转殉爆；builtin 带 `machine_max:impact_test_warhead`（`default` / `delayed` 两个变体）与 `machine_max:landmine` 两个样件；`checkContent` 拦"引用 warhead 型号但没有 `module=fuze` 命中箱"并登记弹头的接受频道表；`WarheadImpactGameTest` 固定起爆即消耗、消耗后永不恢复（含存档往返）、倒计时、损坏分流与手动频道的一次性消费。实机已确认落地与碾压都会起爆。样件数值是演示用默认值，不做标定 |
| [MoLang-子系统本地状态查询实施计划](已实现/MoLang-子系统本地状态查询实施计划.md) | `AbstractSubsystem#readPresentationValue` 与两个读取包装器、`MechMolangContext` 与 `HudMolangContext` 的 `local.subsystem_value`／`local.has_subsystem_value`、车控 `steering`／`throttle`／`brake`／`speed`、引擎／电动机的 `rpm`／`load`、变速箱 `gear`／`clutch`、锁扣 `coupled`、座位 `occupied`、发射器 `ready`、弹头 `armed`／`fuse` 与再生弹药架 `ammo`／`regen_progress`、HUD 的子系统读数在求值时刻现查（`HudPartSnapshot` 只留根耐久、连接点、信号存储与装配体数值）、AE86 与另外四套第一方零件动画的直读迁移（踏板、刹车灯与表针按消费骨骼归属逐处判定，跨零件条件与 HUD 页面保留频道）、`clutch_outputs` 与读数同向、`content-check` 第 19 条与 Wiki 5.10 均已落地；`test`、`checkContent` 与 GameTest 用例通过（两项 AE86 车控反馈是基线既有失败，`interactionunlocksandconsumes` 是基线同样复现的偶发失败），客户端与多人实机验收待完成，见该文 §8 |
| [载具系统-座位乘员同步与交互区解耦备忘](已实现/载具系统-座位乘员同步与交互区解耦备忘.md) | `DATA_PASSENGER_ID` 是乘员身份与占用的唯一来源；客户端按座位内待解析 id 重建映射，不使用全局绑定表；交互/离座回声不写权威状态。`test`、GameTest（185）通过，双客户端实机验收待完成 |
| [武器系统-投射物烟迹与发射烟设计](已实现/武器系统-投射物烟迹与发射烟设计.md) | 尾迹＝一弹一发射器＋`IParticleAnchor` 跟随：`BallisticProjectile` 的客户端 `preTick` 起一次、`destroy()` 停，锚点位姿直接返回每 tick 被整体替换的 `transform`；弹种侧新增 `visual.trail_particles`，发射窗口写进 `spawn_rate` 表达式、`active_time` 只做实例回收（晚于最后一批粒子死亡）。四份粒子定义在 builtin，`70mm_cinder7_he` 与 `152mm_9m133_atgm` 各接两条开火粒子加一条尾迹；`checkContent` 新增弹种粒子可达性校验（负向验证通过）。游戏内画面验收见 §5.2 |
| [载具系统-侵蚀贴图叠加渲染实施计划](已实现/载具系统-侵蚀贴图叠加渲染实施计划.md) | Part 连续陈旧度、完整存档/增量同步、近远景二值叠加绘制与 mini_ev 五种底色 × 16 档测试贴图已实现；Blockbench 烘焙生成器、内容包完整性检查、贴花 pass 顺序及 Iris/画面/性能验收均已完成 |
| [载具系统-统一载具实体代理与命中路由重构计划](已实现/载具系统-统一载具实体代理与命中路由重构计划.md) | P0 影响面审计（§11：42 个源码文件的引用与处置）与 P1—P6 已落地：`MMVehicleEntity` 统一代理承接 SubPart 命中、爆炸分派、原版目标与骑乘，`MMPartEntity` 已清理；原版生物实机乘坐、客户端同步、下车候选与离座清理验收完成，代理已投入实际使用 |
| [武器系统-弹药三角色接口拆分计划](已实现/武器系统-弹药三角色接口拆分计划.md) | 已实施（M0—M2）：弹药侧拆成接收者／提供者／运输者三个接口（`IAmmoConsumer`／`IAmmoSupplier`／`IAmmoTransporter`），接收者按"运输者 + 提供者"的一条路路由，人工段的主人由运输者类型决定；受理拆成"取执行资源 → 取预留"两步，退弹与当前弹种改读当前路的提供者，代价由运输者的 `estimateTicks` 统一回答；`AmmoRef`／作业身份按结构序号寻址，协议组 `sync:11.0.0`；被占着的独占运输者不是候选、路不带频道、客户端按整对解析路由；装填手的键与类型改名为 `loader_*`／`LoaderRoster`（M0 独立提交）。契约、决策记录与实施记录见正文 |
| [武器系统-装弹机与弹药架拆分迁移清单](已实现/武器系统-装弹机与弹药架拆分迁移清单.md) | P2 已实施：三类型（`regen_ammo_rack`／`ammo_loader`／`ammo_rack`）落地，25 条供弹边、14 份定义拆成 28 份、8 个命中箱、4 份模板 10 条初始状态全部迁完，schema 与语言文件同步；`classes`／`checkSchemas`／`checkContent` 与 GameTest 通过，重扫 25／25／0／0（§10.1 是迁移快照）。此后的人力直取落地（主计划 §10.1 的 S22）把 Sd.Kfz.234 的 50mm 炮与 M1A2 SEP 的 120mm 炮改为直接向弹药架取弹，现行实例数为 25 个架、21 个机构。未纳入：`modules.*` 存档折算、机构几何与人工段标定（作业状态、机构占用、实际架预留、双端本地推进、结束结果、阶段化音效与只读客户端 HUD 已落地，见主计划 §10.1 的 S12／S18—S22） |
| [兼容-TACZ子弹命中部件计划](已实现/兼容-TACZ子弹命中部件计划.md) | 已实施，实机已确认打装甲掉耐久；T02–T06、T09、T10 待手测：两个混入分别改写 `EntityUtil#getHitResult` 的结论与在 `EntityKineticBullet#onHitEntity` 落弹前写入 `IProjectileMixin` 四字段——只命中包围盒不算命中（子弹继续飞、不消耗穿透），命中部件时伤害仍走既有 `#hurtProjectile`；另在 TaCZ 的两个候选收集点放过残骸（`isAlive` 改判为 `canBeHitByProjectile` 或原值），并把载具的命中一律按受击而非击杀结算，`MMVehicleEntity` 的存活语义不动；枪击击杀事件与 `ServerMessageGunKill` 改由 `TaczGunKill#postVehicleKill` 在 `VehicleCore#onPartDamage` 的跨零结算处代发一次（命中瞬间伤害还在队列里，判不出致命那一发；判定类 `TaczCompat` 不含 TaCZ 类型，缺席时只有它会被加载）；独立 mixin config 以 `required: false` + `defaultRequire: 0` 注册，`neoforge.mods.toml` 把 TaCZ 声明为 optional + AFTER。ARMS-Core 的非载具装配体不在本期范围 |
| [载具系统-车门与舱盖开合适配实施计划](已实现/载具系统-车门与舱盖开合适配实施计划.md) | 内容侧已按 §5 施工：新增 `door_latch` 与 `translation_joint_driver` 两份型号、桑塔纳六处改引用，Kluo / Wine Fox / Van / Senna GTR 共 15 处可开合件接入关节驱动与锁扣（Senna 走三跳转发、Van 滑门用平动型号），桑塔纳模板补 6 对锁扣。首轮验收发现 Van 前门方向、Van 滑门速度、三车盖板与 Senna 车门闭合四类问题，修正已按 §12.6 落地（新增 `rotation_joint_driver_heavy`）；第二轮验收又修正了 Van 后备箱盖开向、Van 前门交互模式与 Senna 车门开合延时（§12.8）；第三轮验收把 Senna 车门的倾斜轴改由父骨骼承担、开片段写成单轴 ±80°（§12.9）；第四轮验收给 Senna 与 Kluo／Wine Fox 的快速上座区加了按车门状态的门控，锁扣带 `state_outputs`（扣合状态输出，跨零件走 `global.get`，§12.10）；Van 的车门改走两根连接点后，车架 `hull_locator_chassis` 的「门频道 → 座位」路由与四个座位连接点的门频道转译表一并清掉（§12.11）。`checkContent`、`checkSchemas` 通过，游戏内验收 K1–K12 通过 |

## 进行中

| 文档 | 当前进度 |
| --- | --- |
| [动画系统-装配体物理动画与IK接入计划](进行中/动画系统-装配体物理动画与IK接入计划.md) | MM 按实际连接汇总各 Part 的动画姿态，Spark 求解 IK，JointDriver 逐轴执行。ARMS 普通腿和轮足常规型已接入腰射和精瞄时的右臂跟瞄，支持跟随主武器锁定目标。受击回正、换装与多机负载待实机验证。 |
| [网络同步-装配体合包与分级跟踪实施方案](进行中/网络同步-装配体合包与分级跟踪实施方案.md) | MM 车辆和 ARMS-Core 机体各自注册载荷，复用 MM 的 `AssemblySync`。子件和宿主已合包，整组静止时复用位姿，八车稳态 160 包/秒。ROI 管理、生命周期、子系统合包和分级跟踪待实施。 |
| [模型表面查询与骨骼贴花实现计划](进行中/模型表面查询与骨骼贴花实现计划.md) | Spark-Core P1—P3 已通过定向测试；P4 通用绘制与 Machine-Max 纯模型夹具已实现，客户端结果见计划 §10.5；P5 载具接入、P6 弹孔同步及 P7 兼容与测量待实施 |
| [界面-战果横幅与研发奖励重构计划](进行中/界面-战果横幅与研发奖励重构计划.md) | 已接入部件命中、普通实体击杀、维修与经验；按玩家合批下行，10 分换 1 RP，零头保留。开发客户端已验收基础显示，结构类战果与发布 jar 的验收待完成。 |
| [子系统-储物面板实施计划](进行中/子系统-储物面板实施计划.md) | 首版已接入：原版容器、整行整列滚动、固定玩家背包和共用载具定位预览。无需修改 AUI 或迁移内容包；游戏内显示、鼠标操作和联网场景待用户验收。 |
| [部件系统-变体缩放与动画定位器实施计划](进行中/部件系统-变体缩放与动画定位器实施计划.md) | P1（`VariantAttr.scale` 与全部几何、轮惯量、schema）、P2（共享绘制换基 `getRenderModelToBodyLocal`、3D HUD 旁路、关节目标改用 `getModelToBodyLocal`）、P4（灯光 `follow_animation` 与画面 locator 采样）、P3 插件工程级 `config.scale` 与导出写入/导入冲突提示均已落地；`build`（含 `test`、`checkSchemas`、`checkDocs`、`checkContent`）与 `runGameTestServer`（179/179，含 `VariantScaleGameTest` 4 项）通过，插件仓库 `npm test` 656/656 通过。ARMS 接入、客户端画面与内外射线边界验收未做 |
| [载具系统生命周期与同步设计](进行中/载具系统-生命周期与同步设计.md) | 服务端摘挂已通过本地单人验收。客户端摘挂和全值补发已实现，实机验收待做（§8）；不启用自动停用或按玩家距离跟踪。 |
| [载具系统-放置旋转与结构生成复用计划](进行中/载具系统-放置旋转与结构生成复用计划.md) | 玩家载具预览旋转、服务端放置请求与验证、静态/动态碰撞拒绝、无玩家实例化入口已落地；P0 标定、结构生成调用方、GameTest 与实机验收待完成 |
| [相机系统-载具速度差分与瞄准点枢轴震动实施计划](进行中/相机系统-载具速度差分与瞄准点枢轴震动实施计划.md) | 投射物冲击弹簧已接入；载具 `ΔV` 主线程采样、独立响应模型、目标枢轴旋转与同帧位姿合成待实施和客户端验收 |
| [载具系统-爆反附加装甲与命中钩子实施计划](进行中/载具系统-爆反附加装甲与命中钩子实施计划.md) | T01—T09 已落地：`AbstractSubsystem#onHit` 与结算期调用、`ExplosionInstance#rayTestRigid` 改用 `findPickableHitBox`、`machine_max:reactive_armor` 类型（阈值引爆、不按伤害磨损）、26 块爆反瓦改用美系基础包的 ARAT II 型号（`arat_ii` 材质：`decay_rha` 与 `rha` 相同 → 恒定 78 mm、加性两段 −30／−320；`arat_ii_tile` 型号）、子系统 `hidden: false` 让损坏状态在 HUD 可见、builtin 参考实现 `machine_max:reactive_armor_brick` 与材质 `machine_max:reactive_armor`、schema 与 22 条类型计数同步；`ReactiveArmorHitGameTest` 5 项、`checkSchemas`／`checkContent` 通过；GameTest 待型号迁移后重跑。仍待 §9.2 的实机项 G2—G7 与 §11 的 D3、D5 两个数值标定 |
| [界面-载具状态HUD数据接入设计](进行中/界面-载具状态HUD数据接入设计.md) | builtin 透视／全息／俯视／名单四种样式、vehicle.seats 重复集合、乘员实体名称查询已交付；AUI 绑定与布局回归通过，客户端画面待验收；通用共享值、定制耐久条和真实履带几何待实施 |
| [控制分配-作动器wrench分配设计](进行中/控制分配-作动器wrench分配设计.md) | `util/WrenchAllocator` 批量阻尼伪逆／批量钉界基线已实现，14 项数学、8 项上下文与 4 项裸 Bullet 测试、86 组 NumPy SVD 对照通过；内核微基准覆盖 16／32／64 器件，输入与求解缓冲统一在 Workspace，动态更新方向后的填充求解实测 0 B/步。完整飞控、响应与游戏接线未完成，结果与范围见该文 §11.5 |
| [履带系统-物理实现设计文档](进行中/履带系统-物理实现设计文档.md) | `TrackLink` / `TrackAttr` / `TrackEnvelope2D` / `TrackMemberRef` / `TrackLinkData` 已落地；纯物理 JUnit（ratio/轴/启停/长跑/拆约束）、`VehicleData` 序列化、生命周期、履带列表（无名字）、`FittingItem` / `TrackItem` 的铺设闭合流程、摩擦/装甲/张力、滚动/命中音效覆盖已接入；长度耐久（`durabilityPerLink` / `lengthPerLink` + 包络推导 N 与最大耐久）、关键事件同步、客户端履带节渲染与 X 角速度相位已落地；铺设草稿在客户端持有，闭合前画出候选包络预览（按手里的同型号履带够不够染色，每步提示报需多少节 / 持有多少节），闭合经 `TrackCloseRequestPayload` 交服务端逐项校验；履带型号已数据驱动（`fittings/` + `FittingModule` / `FittingType` / `TrackType`），近处按槽位逐节绘制型号模型、远处与模型不可用时回退程序化；型号 → 物品由 `FittingItems` 派发，物品栏优先 `visual.icon` 的 2D 图标、缺图标回退 3D 型号模型，独立配件创造栏按型号生成条目，履带另在零部件创造页按型号标签归入机动类别（其他配件种类不收录）；用料按节数记录（`TrackLink.linkCount()`），暂不消耗物品；履带控制阶段 A / B（`AbstractGroundControllerSubsystem` + `TrackControllerSubsystem` + `TrackDriverrSubsystem`，单流）已落地，阶段 C / D 未实现；纯 2D 原型：凸包基线 9/9 场景 + 157/157 断言 + 300/300 随机，有序非凸 7/7 场景 + 18/18 用例 + 321/321 断言（`prototype/track-envelope-2d/`）；周期节（公母带）与逐节骨骼已落地（`link_bones`、按 `i % K` 取槽、节数按周期取整、骨骼名与模板节数的内容校验），K > 1 的外观已用临时 K=2 双骨骼模型实机验收；`gradlew check` 通过（含 `checkSchemas` 与全量 JUnit） |
| [履带系统-控制与驱动子系统设计](进行中/履带系统-控制与驱动子系统设计.md) | 进行中（v5）；单流八方向意图、外侧锚定的带速上限、驱动/制动预算选择与正反向关节物理回归已接入。共享基类、属性注册与内容包 schema 已落地；阶段 C / D（双流转向、多履带实机验收、HUD）未实现 |
| [武器系统-组件化投射物与类型体系设计](进行中/武器系统-组件化投射物与类型体系设计.md) | 作为投射物体系总纲：类型派发（阶段 A）、制导组件、碰炸引信与战斗部均已落地；光束武器与引信多样化未实现 |
| [AUI载具控制面板实现计划](进行中/AUI载具控制面板实现计划.md) | `vehicle_control.html` 与面板控件已就位；`ControlDataAccessor` 优先读取当前座椅的真实 `ControlGroupSet`，无真实数据时回退 `FOR_GUI_TEST`。`RawInputHandler` 中的打开入口整段注释（Tab 已改绑控制组轮换），面板当前无法从游戏内打开 |
| [渲染-屏幕空间光照通用化设计](进行中/渲染-屏幕空间光照通用化设计.md) | P1（通用通路、光源表、曳光来源与 `screen_space_light` 链）、P2（内容包 `light` 火光参数、`sync:2.2.0` 同步、客户端火光状态与 `ExplosionLightSource`、光源表影响体剔除）、枪口火光（内容包 `visual.muzzle_flash`、`MuzzleFlashLightSource`、优先级 15）已落地；P4 车灯球光已落地；P5 锥光已落地（角窗、纵向收尾、能量口径、每槽 24 个 float 的打包、`beam` 走 `setSpot`），实机画面验收待做；S3 表面项已落地，多距离验收待做 |
| [渲染-屏幕空间遮挡逐光源近场豁免设计](进行中/渲染-屏幕空间遮挡逐光源近场豁免设计.md) | 已落地：逐盏**近场半径** `near_radius`（`LightAux` 第二位，缺省 0.5 m）同时用于表面项亮度平台、光晕垂距、星芒照度、S3 采样区间上端与曳光 S2 容差；曳光的值取内容 `visual.tracer_light_near_radius`。`averagedLightVisibility` 按两端 `1/z` 权重把米制半径换成屏幕参数（`t1 ≤ 0.06` 时整段豁免、读 0 次深度）；单测与 GPU 探针的两端（`r = 0`、`r ≥ d`）通过，透视边界与实机验收待做 |
| [界面-HUD样式挂载与布局设计](进行中/界面-HUD样式挂载与布局设计.md) | V1 已落地并实机验收：`HudStyle`/`ModelHudStyle`/`HudElement`/`HudLayout`、`HUD_STYLES`/`HUD_LAYOUTS`、`huds` 与 `hud_layouts` 两个内容包模块；宿主分组 `HudView`/`IHudHost` 覆盖座椅、相机/瞄具与武器控制器。V2-b AUI 载体已落地：`AuiHudStyle`（`aui_hud`）、`HudAnchor` 与元素 `anchor`、每元素独立 `Document`、`CustomHud` 按布局顺序手动绘制，待实机验收。V2-a（`hud.*` 上下文、`data-mm-*` 绑定，`HudPageBinding`）与 V3（`WeaponHudElement`、`weapon.*`）已落地并在 `CustomHud` 接线；V4（玩家覆盖与编辑页）未实现 |
| [观瞄系统-视点与瞄准控制实施记录](进行中/观瞄系统-视点与瞄准控制实施记录.md) | P0–P6 的实现面均已接入并跑通自动化用例：实体视点、第三人称跟随/自由、固定炮镜期望目标、完整目标上报、WC 持久目标、机构适配与相机路由。剩余：设备模型骨骼读取观察角的接线、多人一致观察角同步（明确为后续 TODO）、客户端与多人实机验收 |
| [观瞄系统-视点与瞄准控制重构方案](进行中/观瞄系统-视点与瞄准控制重构方案.md) | `AbstractViewpointSubsystem`、`ThirdPersonViewpoint`、`SightSubsystem`/`CameraSubsystem` 平级重构与第一方内容接线均已落地；模型骨骼接线与客户端动态体验未完成，进度细节见上一行的实施记录 |
| [武器系统-投射物曳光光照设计](进行中/武器系统-投射物曳光光照设计.md) | S1（逐像素光照）、S2（光源级遮挡）与 S4（法线响应，随共享着色器）已落地，待游戏内实测标定；S3 表面项已在共享着色器落地（多距离验收待做）。F1（爆炸波前折射的遮挡修复）已落地并实测通过；曳光链已并入通用 `screen_space_light` 通路 |
| [武器系统-投射物模型渲染设计](进行中/武器系统-投射物模型渲染设计.md) | `visual.model` / `visual.texture` 两个字段已落地（`9m133_kornet` 解析到 `Machine-Max_Soviet_Basic_Kit` 的弹体模型 `models/projectile/9m133.geo.json`，待游戏内验收）；朝向修正、缩放（`model_scale` / `model_rotation` / `model_lod_distance`）与投射物动画驱动未实现 |
| [碰撞系统-撞碎与压溃实现计划](进行中/碰撞系统-撞碎与压溃实现计划.md) | P0（纯函数/材质门/服务端系数）、P1（Level 收集与诊断）、P2（即时与聚合判定、共享耐久、部件伤害投递、删块与快照补偿）代码已接入并通过离线测试，等待游戏内验收；P3 标定与兼容待做。每 Level 每子步一轮 Post 接触聚合，撞击资格取材质 `impact_min_speed`，`C_J/C_D/approachEpsilon` 在服务端配置；已移除方块的后续接触在 Conceived 与 Processed 两处禁用，可爬方块清单与局部高度场共用同一判据；压溃与零件间、生物路径迁移不排期 |
| [交互-部件精确准星拾取与渲染包围盒设计](进行中/交互-部件精确准星拾取与渲染包围盒设计.md) | P0–P2 已落地：`common/mech/ray/` 的 `RayHit`／六个结果 record／`RayHitResolver`／`RayQueryContext`，`BlockRayHit` 让方块地形与物理快照按 fraction 合并进同一次查询（`RayQueryContext.withTerrain()`），`SubPart.findPickableHitBox` 与 `InteractBoxes.findInteractBox` 的严格子形状索引，`ProjectileUtilMixin` 与 `PartHitHandler` 的统一求交与同输入复核，`MMPartEntity` 完整 AABB 与 `TrackRenderer.cullingAabb` 的主动轮履带剔除；离线 `compileJava` 与 `test` 通过。P3 客户端/多人运行期验收与 Eyesight 结果发布修正待做 |
| [载具系统-殉爆机制设计](进行中/载具系统-殉爆机制设计.md) | 第十五版；`cookoff` 贡献字段与 Codec、装弹机库存与发射器膛内单发的摧毁触发、实际库存合成、命中事件化结算、连接点主线程应用、Level 级冲量统一发布与波前末段裁剪均已接入；截断半径改由伤害等值线给出（§3.5），粒子与屏幕空间火光由同一半径派生；`CookoffComposition` / `CookoffContribution` 附单元测试，模块伤害与膛内单发殉爆走 GameTest；剩余数值标定与运行期验收见 §8 |
| [载具系统-殉爆半径与表现尺度设计](进行中/载具系统-殉爆半径与表现尺度设计.md) | 已落地：截断半径 `R = clamp(√(D/1.5), 1 m, 128 m)`，冲量与穿深不参与；`particle_scale = clamp(R/10, 0.25, 6)`；火光 `2R` 半径、`2R` tick 寿命、`r = max(0.75, R/4)`、`I = E_s·r²`，`r` 走 `light.near_radius`（只走网络线格式，起爆包 +4 字节、`sync:28.0.0`）。单测 23 项与全仓 873 项通过；满弹仓 GameTest 与实机验收待做 |
| [载具系统-横向跟踪与自动驾驶实施计划](进行中/载具系统-横向跟踪与自动驾驶实施计划.md) | P0 已实现并通过运动学台架（T0~T6，17 个 JUnit 用例）：`common/control/drive/` 的包络反解表（按半径采 256 档）、参考构建与速度剖面、跟踪器（前馈＋反馈＋横摆阻尼＋转向偏置）、制动估计与制动包络；实测 T1 超调 7.3%、T2 稳态 RMS 0.003 m、T3 弯中反向 0 次、T6 低附着 RMS 0.24 m。两个常数由台架反推：`damping` 1.0（阻尼项把有效阻尼压到 `ζ/√(1+c)`）、`yaw_rate_filter` 0.12 s。驾驶输入契约（§2.2）已落地：`ShiftDirection`（车控包内的纯函数）是两张方向表的唯一实现（行驶看车速、停下时无人看油门符号、有人看挡位比率符号），`ControlPreference.hasHumanDriver` 按操作者是不是玩家一拍定身份并派生字节形状、裁剪与换挡权，`CarControllerSubsystem` 追加 `autopilot_move` 输入频道；验收为 `ShiftDirectionTest`（3 例）与 `AutopilotDriveInputGameTest`（T11、T12 的自动换挡半边）。P1a 适配层（`AutoDriver`：位姿与车速 → 六字节驾驶输入，转向符号翻在出口）与 P1b 驾驶环（`BasicAiSubsystem` 每 tick 找车控、按同步位姿换算控制点、投递指令、人类在座时让位、跑完或叫停后刹车到停）已落地，实机 T7（直道、定圆、蛇形两档速度）与 T8（玩家在座让位、离座后接管）通过，`/mm autodrive` 提供直道、整圆、蛇形与 `stop`/`status`。P2 追击制导（`PursuitDriver`：直追线每 0.5 s 重画、换参考保留跟踪器历史、按转向需求与制动距离折速；`BasicAiSubsystem` 门外起步、进到交战门里侧减去容差停车、目标再出门重新起步；`drive` 块带 `chase_speed`）已落地，判据为 `PursuitDriverTest`（8 例，含 90°/180° 初始航向误差与以 2 m/s 后退的目标）与 `BasicAiPursuitGameTest`，并在 MUTE-7 上实机验收通过；同一批为该车族建了专用车控型号 `mute_steel:mute_7_car_controller`（满舵 2.0 格、侧向加速度 20 m/s²）；P3（规划器）、P4（标定）未实现 |

| [动画系统-事件触发动画设计](进行中/动画系统-事件触发动画设计.md) | 事件触发动画的当前接口已落地，Spark-Core 状态机侧已接入；§6 的后续待办未实现 |
| [动画系统-Part动画资源绑定实施计划](进行中/动画系统-Part动画资源绑定实施计划.md) | 独立动画集/控制器集键、绑定生命周期、Variant 的 `animations`/`controllers` 配置与桑塔纳接入已落地并通过离线构建与内容检查；实机验收待用户启动客户端 |
| [动画系统-JointDriver多级关节采样备忘](进行中/动画系统-JointDriver多级关节采样备忘.md) | MM 按驱动端骨骼范围采样，统一三轴目标方向，十扇车门开位目标通过验证。ARMS 完整骨架已在隔离工程验证，待正式包接入。 |
| [子系统-模块化损坏与子模块设计](进行中/子系统-模块化损坏与子模块设计.md) | `ModularSubsystem`、`SubModule`、`AbstractModuleAttr` 已落地；首期仅火炮接入 `BarrelModuleAttr` / `BreechModuleAttr` / `CapacitorModuleAttr`，其余子系统的模块化接入与后续阶段未实现 |
| [武器系统-爆炸波前视觉设计](进行中/武器系统-爆炸波前视觉设计.md) | 第一期的屏幕空间折射已落地（`blast_distortion` 着色器 + `BlastDistortionEffect`）；第二期的世界内薄壳辉光未实现 |
| [武器系统-爆炸系统详细设计](进行中/武器系统-爆炸系统详细设计.md) | §十七 阶段 A–J 已落地；阶段 K/L 待上游通用 Effect 体系 |
| [武器系统-投射物弹道预测与区块预载设计](进行中/武器系统-投射物弹道预测与区块预载设计.md) | 提交 `836194ea`、`db503f23`；`common/mech/trajectory/` 下 `TrajectoryStep`、`ChunkCoverage`、`ElevationFilter`、`TerrainPreload` 已接入 `ProjectileManager#preTick` 与 `LauncherSubsystem#onTick` 的首段，四组纯 JUnit 通过；未做 `needsReplan`，`reactivations` 未接入，两条 GameTest 待落地 |
| [武器系统-装弹机模块化损伤实施计划](进行中/武器系统-装弹机模块化损伤实施计划.md) | P1–P4 已接入：`feed` / `magazine` 两个模块与模块恢复门槛、`pass_damage=false` 时模块伤害落地的入口修正、实时供给门控与交付清理、再生门控、退弹边界、库存殉爆入口与弹仓受击定位、旧存档比例分摊、`sync:2.8.0`。P5 部分完成：2S38 的 `magazine` / `feed` 命中箱标注与 builtin schema、各包副本已落地，其余第一方载具待标注；P6 实机与标定验收待做；普通装弹机仅做公共接口适配 |
| [武器系统-武器HUD信息分级与视角形态需求分析](进行中/武器系统-武器HUD信息分级与视角形态需求分析.md) | 需求分析，部分落地：逐管读数、弹链余量、装填阶段与三视角布局字段已进入代码；四款具名呈现（`minimal` / `standard` / `scope` / `full`）、可用总数含膛内、逐管「等待供弹」、炮镜装填环与 full 技术面板未实现 |
| [武器系统-目标粒度与锁定单元设计](进行中/武器系统-目标粒度与锁定单元设计.md) | `Target`（`label`/`point(partialTick)`/`isLockable`）与 `VehicleCore` / `HitBox` 两个实现、`HitBoxAttr.lockable` 显式准入（默认 false，需再满足子系统存活与条件激活）、`HitBox.isLockable()`（模块优先于子系统）、指示器物品与创造栏条目、HUD 标注层（每辆可锁载具一个框 + 其上可锁命中框各一个，屏幕空间标记、按 tick 插值、边长固定 28 像素）、右键锁定与释放（命中不可锁部位时退回整辆载具，每 tick 轮询手持物）、锁定点替换瞄准上行点均已落地，`build` 与 `runGameTestServer` 通过；第一方内容暂未声明 `lockable`，因此只有载具框；传感器 `Reading` 接入、跨端表示与传输（§八）、实体与方向目标未实现；待游戏内验收 |
| [履带系统-结构耐久与用料改造](进行中/履带系统-结构耐久与用料改造.md) | P0–P4 已落地；仍待断带音效资源、实机相位/断口标定及命中数表复核 |
| [载具系统-装甲破片实施计划](进行中/载具系统-装甲破片实施计划.md) | P0–P3 已落地：材质 `armor.spall`、内置 `machine_max:steel_spall`、`machine_max:steel_spall_heavy` 与 `machine_max:machine_spall`（金色曳光短线、显式关掉曳光光照）、十份产片材质（均质钢、结构钢、铝合金、内构、三种复合阵列、爆反承载板，取值见计划 §2.1）与三份不产片的爆反材质、命中箱 `overwrite.armor.spall` 的逐字段覆写、52 个 ≥100 mm 均质钢命中箱改用重片、单束上限 30 片、HE 战斗部的 `spall_penetration_multiplier: 2`、Builtin schema 与 `checkContent` 的产片检查、`ArmorSpall` 的判定与生成（判定在 `hurt` 内、入口事件之后，生成点在命中点、按上下文命中箱 id 登记起步豁免，`PRE` 相位创建）、`ExplosionInstance` 的倍率投递；数量曲线与单束上限由 `ArmorSpallTest` 固定，产片覆写的逐字段合并由 `SpallOverwriteTest` 固定，落地链由 `ArmorSpallGameTest` 的十个用例固定（含碰撞穿深 0、破片寿命退场与同穿深等速），`runGameTestServer` 全绿。P4 实机标定按 §7 清单执行 |
| [AI系统-basic_ai目标评分与载具代理速度镜像实施计划](进行中/AI系统-basic_ai目标评分与载具代理速度镜像实施计划.md) | P1–P5 代码已接入：目标评分、周期复评、载具代理速度镜像及现场维护面板。自动化覆盖评分、存档、网络 Codec 和实例运行行为；单客户端从 MUTE-7 维护口完成提交、重开、取消及恢复继承。代理客户端表现与双客户端验收待做，英文译文待审核。 |
| [AI系统-无人炮手总体设计备忘](进行中/AI系统-无人炮手总体设计备忘.md) | 总体架构备忘：记录 AI、感知/传感器、Target/Reading、阵营/IFF、可组合决策与火控提前量的职责边界及待决项；含 §6.3 `basic_ai` 类型／环节／能力三轴与 OODA 字段表、§7.2 提前量能力档与解算归属、§7.4 感知距离／交战距离／武器射程的分工；首版计划在 `计划中/`，第二版的落地记录在 `已实现/` |
| [武器系统-双端装填预测与同步校正实施方案](进行中/武器系统-双端装填预测与同步校正实施方案.md) | P1—P4 已落地：声明／安装序贯穿持久化和拓扑变更、两端自主受理、`nextJobId` 的 postTick 确认、共享资源域重建、即时多次交付与整数相位防连点；首版无历史回放、付费产出只保证状态正确。P5（输入镜像与去重）与 P6（集成、双客户端与带宽验收）未开始，已知局限见 §16、剩余项见 §17；含外审复核、文件清单、P0—P6／P2a 与 26 项验收场景。 |
| [武器系统-装弹机与弹药架拆分、装填及操作员接入计划](进行中/武器系统-人工与机械装填及操作员接入计划.md) | P2 拆分与内容迁移已完成（S11）；P3a 已交付 Launcher 作业（S12）；P3b 第一步已交付作业只读口、唯一实际占用、按身份释放、统一收尾与失效占用惰性清理（S18）；P4 同步层已交付实际架弹药预留、`SupplierRef` 二项引用、作业分配与槽位拥有者下行、两端本地推进与 tick 收尾统一应用（S19）；P4 双端闭环已交付客户端本地交付与本地射击循环、带原 `jobId` 的结束结果、200 tick 暂停超时（S20）；人工段已交付座位装填频道、乘员能力、按预计完成时间选人、阶段切换与阶段化音效（S21）；人力直取路径已交付发射器型号的完整人力流程、发射器侧用人表、弹药架作为交付目标与发射器侧人工段音效（S22）；装填作业通过一个可选快照（`ReloadJobSync`）整包下行，机构型号的 `reload_time` 放开为有限非负、0 表示没有机械段，落地时协议组为 `sync:8.0.0`（当前值见 `network/MMPayloadRegistry.java`）。尚待实施：物品架预留、`modules.*` 存档折算，以及 §2.1 等价 reload_time 的核对；§5.6 交接损伤存档，§7.1 覆盖 25 处配置迁移；不前置独立过渡修补，依赖 Part 总线 |
| [履带系统-重力下垂渲染实现方案](进行中/履带系统-重力下垂渲染实现方案.md) | 已接入客户端渲染与服务端轮面支撑同步：固定切点的四次曲线表现自由跨段松弛、接地侧按轮面支撑限垂；游戏内画面标定见 §7 |
| [观瞄系统-视点目标获取能力与特征设计计划](进行中/观瞄系统-视点目标获取能力与特征设计计划.md) | P1–P4 已实施并通过自动化：逐观察者参考面积（临时缺省 2 格²）、OBB／AABB 投影与中性几何、七点照明／车灯／自发光／夜视、座位 360° 虚拟观瞄与锁定生命周期、两张候选表、按当前 tick 判定识别与既有身份载荷输入。发现态未识别不写文案，锁定／预览未识别显示“未知”，不保存识别记忆；超出有效锁定距离的下一候选保留并显示 `TOO FAR`，不发送锁定请求。意图圈仅在视角跟踪模式锁定时跟随目标，非跟踪模式保持玩家带偏置的观察焦点，候选按该焦点排序；武器瞄准点仍持续跟随锁定目标实时点。锁归座位，记录所有者与冻结 `holdRange`；切视角／切设备不脱锁，经另一获取源重新锁定才替换三项。临时内容标定已落地：实体观瞄统一 128 发现／128 锁定／64 识别（内置 `gunner_sight` 仅 128 发现／64 识别、不锁定）；第一方车长、炮手岗位座位安装级给 64 发现／32 识别。不改网络载荷或协议版本；实体观瞄按最大有效范围与可转包络判定，实际方向与当前倍率接入（P5）排在 HUD 后暂缓；正式型号细调与实机清单待办 |
| [载具系统-浮力盒与流体静力实施计划](进行中/载具系统-浮力盒与流体静力实施计划.md) | 已接入 `buoyancy_boxes`、独立条件、可配置最低点数、Spark-Core 分层采样和 `BuoyancyHandler` 施力。内置货箱与 MT-LB 已配置，分舱拆装、多车压测和多人实机验收待完成。 |
| [武器系统-载具命中回放设计](进行中/武器系统-载具命中回放设计.md) | 射手复用 `SubPartHitEffectPayload`、弹道、战果和装配体同步。`HitReplayHud` 已接入连射、内构、破片及多车爆炸小窗，双客户端与持续负载验收待完成。 |
| [碰撞系统-底盘地面模式连续倾斜参考面与惰性判定备忘](进行中/碰撞系统-底盘地面模式连续倾斜参考面与惰性判定备忘.md) | 代码与单测已按方案 A 落地：Spark-Core `2.0.1` 补齐 `LocalHeightField` 越界返回 `-Infinity`、`coversBlock` 与 `ClimbRange#climbableEndY` 并由 MM 切换依赖统一复用；MM 落地 `TerrainGeometry#bottomPlane`（含质心旋转校正、闭式上下界、翻车 $u_y < 0.2$ 停用、轮面标量退化）与 `LazyGroundCache`（零预扫、单步列缓存、2 槽懒分配高度场）；全量 887 项单测通过，待游戏内实机验收 |

## 计划中

| 文档 | 现状 |
| --- | --- |
| [载具系统-电钻与自定义连接点实施计划](计划中/载具系统-电钻与自定义连接点实施计划.md) | 设计完成，尚未实施。电钻按物理命中框的生效材料创建外部 Simple 连接点，补土只填空闲自定义孔；实例按序保存孔位，回收为零部件物品时清空。 |
| [AI系统-敌对无人炮手首版实现计划](计划中/AI系统-敌对无人炮手首版实现计划.md) | 实施中：AI 子系统、玩家扫描与目标保持、`EntityTarget` Mixin 接口、Codec/schema、信号接线、创造模式测试开关及 AI GameTest 用例已落地；真实投射物伤害与客户端实机对战验收待完成 |
| [载具系统-乘员碰撞箱与车内伤害路由计划](计划中/载具系统-乘员碰撞箱与车内伤害路由计划.md) | 待审阅、未实施；乘员改用坐姿碰撞箱（`0.6 × 0.9`，`EntityEvent.Size`，座位绑定/解绑时刷新）；`block_damage` 维持完全阻挡（伤害无条件转给座位零件，载具耐久即乘员存活），敞篷座改为从伤害来源向乘员眼睛打零件射线判遮挡；MM 投射物与爆炸按 `hasContextFor` 放行；明确保留穿甲弹线杀伤与破片现有数值 |
| [载具系统-部件附魔与词条系统备忘](计划中/载具系统-部件附魔与词条系统备忘.md) | 备忘，未细化：词条寄存在原版附魔注册表的空 `effects` JSON，效果由 Java 按 `ResourceKey` 分派；铭文物品 + 铁砧铭刻（附魔书与空白铭板）+ 数据包注册表映射表把原版与模组附魔接进来；部件存档存 `(id, level)`；4 个 hook；未决项见文 §8 |
| [MoLang-共享值与信号互通设计](计划中/MoLang-共享值与信号互通设计.md) | 调查与存储探针完成，功能待实施；确认 Part 变量表与信号存储共用，实测 Spark 编译变量桥接断层；通用 local／global 读写复用现有容器，实际信号输出复用来源槽、路由和物理反馈边界 |
| [MoLang-变量桥接与共享值修复实施方案](计划中/MoLang-变量桥接与共享值修复实施方案.md) | 详细调查与隔离候选对照完成，生产代码未实施；列出 Spark 实时绑定、类型与单次副作用修复，Machine-Max 共享接口和履带查询，以及文件级批次和回归判据 |
| [子系统-下游类型注册开放与内置迁移计划](计划中/子系统-下游类型注册开放与内置迁移计划.md) | 已否决，未实施。记录 A 路线（两张 NeoForge Codec 注册表 + 各自 DeferredRegister）的设计与验收口径，保留作对照；实现采用静态表方案，见 `已实现/子系统-下游类型注册开放与内置迁移计划-静态表方案.md`，否决理由见该文附录 A |
| [动力系统-动力图与支路控制实施计划](计划中/动力系统-动力图与支路控制实施计划.md) | 待审阅、未实施；v2 已吸收外审 E1—E12 及后续七项句级意见，定位见正文 §15；由 SubsystemController 持图，机械消息直接传 producer 对象，保留 MechPower 载荷；P0—P7 覆盖路径解析、反馈资格、确定性更新、支路换挡、功率预算与简化双流验收 |
| [武器系统-光束系统详细设计](计划中/武器系统-光束系统详细设计.md) | 设计阶段；代码中尚无 `RayProjectileType` / `RayManager` / `RayLauncherSubsystem` |
| [感知系统-Reading与目标估计设计](计划中/感知系统-Reading与目标估计设计.md) | 初步设计；代码中尚无 `Reading` 相关类型，目标目前仍以裸坐标点传递 |
| [武器系统-爆炸系统破坏期性能与优化建议](计划中/武器系统-爆炸系统破坏期性能与优化建议.md) | 建议稿；破坏期成本模型与优化候选项均未实施 |
| [信号系统-控制组终端直投备忘](计划中/信号系统-控制组终端直投备忘.md) | 待细化方向：控制组加一个默认空的 `terminal_targets`，按频道直达 `(part UUID, 子系统名)` 的终端，用于精细武器选择；追加/覆盖语义、与发现的一致性、权限与 schema 暴露面未定；依赖 Part 级名字解析先落地 |

## 未纳入本目录

| 文件 | 说明 |
| --- | --- |
| `docs/武器系统-弹药命名规范.md` | 内容包作者的**推荐标准**，不是计划或设计文档，因此不参与三态划分 |
| `docs/部件公共基础接入.md` | 公共部件基础与模板的现行 API 说明，是 `部件系统-公共基础抽象实施计划` 的落地侧文档 |
| `docs/AUI性能边界.md` | AUI 框架能力与性能调研报告，不是计划或设计文档。调研对象为 AUI v1.1.6-dev，项目当前依赖 1.2.8，结论需复核（§8.5 的 #3、#8、#10 在 1.2.7 上已不成立；这些核对尚未按 1.2.8 重做） |
| `docs/glossary.md` | 自动生成的术语表 |
| `docs/wiki/` | 用户向 Wiki 站点，由 `docs/mkdocs.yml` 的 `docs_dir: wiki` 驱动，与本目录无关 |

## 已知待办

- `AbstractModuleAttr` 的类 Javadoc 含「不再使用 Codec dispatch」这类以旧实现为前提的表述，缺少同一文档内的基线，违反仓库的文档自包含规范，需要改写为对当前事实的绝对陈述。
