# MoLang 子系统本地状态查询实施计划

> **状态**：已实施（2026-12-01）。查询契约、首批读数、五套第一方零件动画的直读迁移、内容检查与 Wiki 均已落地；`./gradlew --offline check`（含 `test` 与 `checkContent`）通过，新增 GameTest 用例通过，`runGameTestServer` 仍因两项基线失败的 AE86 用例非零退出。实施与验证记录见 §8；仍缺多人实机与客户端画面验收。
> **日期**：2026-12-01
> **范围**：Part 内子系统的只读数值查询、第一方座舱与仪表动画的直读迁移、内容检查与双端验收。装配体共享与信号投递只定边界。

## 1. 基线与目标

`local.subsystem_durability(name)`、`local.subsystem_active(name)` 等查询已经通过 `MechMolangContext` 取得当前 Part，再用 `AbstractPart#findSubsystem` 在本件各 SubPart 中按名查找。`VariantAttr#validateUniqueNames` 保证同一 Part 变体内名字唯一；不同 Part 可有同名实例，同一动画集也可供多个变体复用。

AE86 底盘声明了 `subsystem.machine_max.car_controller`，方向盘和踏板却通过 `global.get('steering')`、`global.get('throttle')`、`global.get('brake')` 读取车控在主线程发送的值。发入 `local` 或 `global` 总线后，动画读到的只是频道键对应的扁平值，不能指定来源实例。车速、引擎转速等全车键也服务独立仪表，例如内置 `modern_optics/speed.html`，不能随本地动画一起撤掉。

交付口径：**按本件实例名和字段名读取数值；只服务本件动画的字段无需配置频道。** 子系统显式公开字段，不反射 getter、不暴露可变对象、不查整车同名实例。现有耐久和状态查询、JSON 输出字段及其默认目标、`local.get`／`global.get` 保持兼容。不引入遥测注册表、独立网络包或字符串查询。

## 2. 查询契约

### 2.1 内容作者接口

| 查询 | 当前有有限数值 | 未绑定、实例缺失、字段不支持、本端无样本或读数非有限 |
| --- | --- | --- |
| `local.subsystem_value(name, field)` | 返回数值，合法的 `0.0` 原样返回 | `0.0` |
| `local.has_subsystem_value(name, field)` | `1.0`，包括合法的 `0.0` | `0.0` |

- `name` 是当前变体中的完整实例键，例如 `subsystem.machine_max.car_controller`。查找复用 `findSubsystem`，可跨本件的 SubPart。`field` 是文档列出的精确小写键，不按显示名、类型名或频道名猜测。
- `has_subsystem_value` 表示**本端当前有可用读数**，不是“类型声明了这个字段”，也不保证样本足够新。停用或离座不一律判缺值：方向盘回中是有效的零，已知的转速也可能在停机后持续一段时间。
- `0` 是合理表现时直接读，不要求先判。只有停车时应显示 `0`、无样本时应显示 `—` 这类情况才需要 `has`。取值已把缺失折叠为 `0.0`，`??` 无法区分缺失与有效的零。两个绑定各读一次，不承诺同一份样本或跨字段事务。
- 运行时温和回退，不逐帧刷日志。字面量错误交给 §6 的内容检查。`local.has_subsystem(name)` 继续判断实例存在；损毁仍用 `local.subsystem_destroyed(name)`，不从数值查询的零推断。

AE86 方向盘直接写：

```molang
local.subsystem_value('subsystem.machine_max.car_controller', 'steering') * 225
```

### 2.2 Java 接线

`AbstractSubsystem` 只提供一个可覆写入口，两个公开方法共同遵守有限数值规则。Java 的有效性方法返回 `boolean`；`MechMolangContext` 在绑定处转为 `1.0`／`0.0`，与 `local.has_subsystem` 一致。

```java
protected double readPresentationValue(String name) {
    return Double.NaN;
}

public final double getPresentationValue(String name) {
    double value = readPresentationValue(name);
    return Double.isFinite(value) ? value : 0.0;
}

public final boolean hasPresentationValue(String name) {
    return Double.isFinite(readPresentationValue(name));
}
```

`NaN` 只在 Java 内部表示不可读，不进入 MoLang、共享键或网络数据。子类按字段名显式分派，未知字段交给父类。每次调用从当次上下文定位 Part 和实例，不跨重绑缓存对象，不为首期预建索引。访问器只读，不发送信号、不写同步字段、不修改物理状态。

## 3. 字段与采样边界

| 类型 | 字段 | 数值与有效条件 |
| --- | --- | --- |
| `car_controller`、`motorbike_controller` | `steering` | 平滑后的有效驾驶转向量 `[-1, 1]`；无驾驶输入或控制器失效时回中。需要实际轮角的连杆应读关节 `local.connector_rotation`，不是这个字段。 |
| `car_controller`、`motorbike_controller` | `throttle` | 踏板开度 `[0, 1]`；沿用车控反馈的绝对值，无驾驶输入或控制器失效时归零。不是倒车方向或发动机节气门开度。 |
| `car_controller`、`motorbike_controller` | `brake` | 平滑后的行车制动量 `[0, 1]`；离座按车控已有行为衰减，失效时归零。与手刹分别处理。 |
| `car_controller`、`motorbike_controller` | `speed` | 车身纵向速度，单位格/秒，正为前进、负为倒车。与 `vehicle_speed` 频道同源同号（本步开头的 `-局部 z` 线速度），一并冻结进车控样本。归零口径与前三项不同：驾驶输入归零与控制器停用都不改它，它读的是车身状态而不是控制请求量。 |
| `engine`、`motor` | `rpm` | 复用两者已有的同步转速（`getRotSpeed`，rad/s），换算成每分钟转数并取绝对值，允许停机滑转。两种动力源同名同口径，作者不必为动力源类型记两套字段名。作为已有同步值的对照，不迁移仪表的 `engine_speed` 频道。 |
| `engine`、`motor` | `load` | 本步实际施加到该动力源上的油门开度 `[0, 1]`：引擎复用已限幅的 `throttleInput`（与 FMOD 工况音的 `load` 参数同源），电动机取电门输入的绝对值。没有输入、断油、换挡窗口与失效时为 0，踩满为 1。物理线程每步发布一份快照，两端可读。 |
| `gearbox` | `gear` | 档位序号：负数倒挡（`-1` 最靠近空挡）、`0` 空挡、正数前进挡。由 `gearNames` 派生，与 `*_outputs` 发出的档位名指同一个位置，不是 `ratios` 的下标；`ratios` 里没有 0 的型号没有空挡位置。比率 0 的位置同时断开动力通路（`isDrivelineEngaged`：离合器接合、无换挡窗口、当前比率非 0 三个条件同时成立），动力源按空转处理、下游收到空功率。 |
| `gearbox` | `clutch` | 离合器接合量 `1`／`0`。分离有三种来源——踩下踏板、换挡窗口、自动换挡——读数不区分它们，只报动力是否连通；因此 `0` 是合法读数，不是缺样本。与 `clutch_outputs` 频道同源同向（接合发 `1`、分离发 `0`），两条路径不会给出相反的方向。 |
| `coupler` | `coupled` | 锁扣是否锁上，`1`／`0`。读同步值，两端同源；未锁上是合法零。锁扣的配对、吸力与分离判定不在读数范围内。 |
| `seat` | `occupied` | 座位是否有人，`1`／`0`。这是两端一致的占用位（服务端权威、客户端随同步值跟随），不读只有服务端有值的乘员引用；空座是合法零。 |
| `launcher` | `ready` | 此刻能否打出下一发，`1`／`0`。读的就是火控轮射挑管用的 `fireReady` 快照：已启用、未摧毁、不在整份换装中，且膛内或可回充弹链有弹。整份换装的状态不进词表——它要摸本管逐 tick 变动的弹药内容，只在业务线程可读；HUD 要分开显示就用 `weapon.*` 那一套。 |
| `warhead` | `armed`、`fuse` | `armed` 是引信锁存位（`1` 已触发：倒计时中或已到期）。`fuse` 是距起爆还剩多少 tick，由 `onTick` 在两端各采样一次写进 volatile 字段——剩余量要减游戏时间，而游戏时间由主线程维护，物理线程直接算会读到不确定的值；没有倒计时时 `fuse` 缺读数而不是 0，两者因此差一个业务 tick 的采样相位。 |
| `regen_ammo_rack` | `ammo`、`regen_progress` | `ammo` 取权威同步库存，不用叠加了本端预测的运行态计数，HUD 因此不会与真实库存差一个单程。`regen_progress` 是当前再生动作的完成比例（整批回充报这一批、逐发再生报这一发），没有再生动作时为 0——与显示层的 `getRegenProgress()` 不同，后者在空闲时报"余量／容量"的储备水平；储备水平由 `ammo` 与型号容量表达。 |

`AbstractGroundControllerSubsystem#sendControlOutputs` 在主线程发车控反馈：转向和油门受 `moveInput != null` 门控，油门取绝对值，刹车读 `actualBrake`；失效走输出复位。直读与反馈共用数值口径；反馈在原定相位按配置线路投递，停用复位使用 `EmptySignal`。采样频率可以不同，验收比较同一工况的来源、方向、幅度和归零行为，不要求逐渲染帧相等。手刹、挡位、其他控制器按实际消费者扩展，共用计算可放在地面车控基类，查询字段只挂到验收覆盖的类型。

### 3.1 物理线程与运行端

1. `VehicleCore#prePhysicsTick` 先推进子系统，再推进 Part 动画。车控完成本步控制计算后提供表现样本；若主线程也要消费同一组量，物理线程冻结一次不可变样本并整体发布。查询不从主线程临时拼读 `moveInput` 和若干可变控制字段，也不触碰 native 刚体。明确初始、离座、停用和恢复后的样本有效性。
2. `MovementInputPayload` 只把输入转发给当时在场的客户端，不能据此认定晚加入者已有平滑控制量。先验证驾驶者、旁观者、晚加入以及重新活跃的载具。若远端无法重建正在使用的读数，AE86 迁移前只为缺失的字段接入现有子系统同步：物理步发布、服务端主线程写同步值、纳入登录／激活全量及增量，客户端按已有边界应用。远端样本只服务表现，不参与驾驶控制；驾驶者保留本端响应，远端不以“本地没有输入”覆盖已收到的权威样本。尚无样本时走 §2 的缺省，不把空样本当作已确认回中。若涉及同步字段布局，核对协议版本与兼容策略。
3. 查询本身不产生同步。HUD 与 Part 动画、粒子共用同一套查询：`HudMolangContext` 的 `local.subsystem_*`、`local.subsystem_value` 与 `local.has_subsystem_value` 在求值时刻由宿主子系统反查零件、按名现查实例；`HudPartSnapshot` 只收根耐久、连接点枢轴、两侧信号存储与装配体 HP／能源。服务端条件即使使用同名绑定，也只读本端可用状态，不能依赖客户端表现样本。

## 4. 跨 Part 共享与信号输出

| 消费场景 | 路径 | 约束 |
| --- | --- | --- |
| 本件骨骼或程序动画 | `local.subsystem_value` | 按本件实例读，不发布频道。 |
| 通用仪表、别件的纯表现 | 保留公共读数键；未来可用作者约定的 `global.set` 和 `global.get` | 按装配体共享最近值。需明确谁发布、何时清理；多来源用分开的键，或由一个发布者明确聚合规则。 |
| 指定相邻附件、驱动子系统、通知事件 | 保留具名投递、连接点转译或显式 `global` 总线 | 保留来源槽、订阅与接收回调。如 `toggle_light` 需要灯光子系统收到信号，写共享表不触发它。 |

例如 T-90A 的左右履带都配置了 `track_speed`、`track_force`。来源槽能区分两侧，扁平键不表达“左”“右”或“平均”。这类值适合按本件实例读，或按两侧分别发布；不能把扁平表最终留下的值当作约定的来源。

`global.set` 在当前代码中尚无绑定，见 [MoLang 变量桥接与共享值修复实施方案](../计划中/MoLang-变量桥接与共享值修复实施方案.md)。本期查询不以该方案为前置。未来 setter 只写本端共享表，不投递、不跨端同步，也不自动过期。偶尔慢一拍的纯表现可由明确的常驻程序入口发布；骨骼采样受 LOD 和播放状态影响，不能承担必须按时刷新的写入。拆装、失活和来源消失要有清理与重新发布规则，业务判定或稳定遥测用业务更新相位。出现实际的多字段外接需求后，再考虑统一的「字段 → 频道与目标」配置，沿用现有路由。

## 5. 迁移范围与实施批次

四个阶段均已完成，落地文件与验证结果见 §8。

| 阶段 | 文件或入口 | 交付判据 |
| --- | --- | --- |
| P1：查询契约 | `AbstractSubsystem`、`MechMolangContext`、查询回归测试 | 一个覆写入口、两个只读绑定；本件可跨 SubPart，不串同名 Part 实例，缺值与有效零可区分。 |
| P2：首批读数 | `CarControllerSubsystem`、`AbstractGroundControllerSubsystem`、`EngineSubsystem`、`MotorSubsystem`；需要时复用 `SubsystemController` 的同步边界 | 按 §3 固定数值语义，证明读取与输出线路无关。若实测有远端缺样本且无法重建，先补齐再交付 P3。 |
| P3：迁移与说明 | 第一方 `ae86.animation.json`、`content-check.gradle`、Wiki「5.10 Molang 表达式」 | 只迁 AE86 共用动画集的方向盘与两块踏板；普通和全地形底盘均受检。保留正式车型的输出配置和默认频道；HUD 页面按 AUI 文档现读，第一方仪表不改写。 |
| P4：状态位读数 | `GearboxSubsystem`、`CouplerSubsystem`、`SeatSubsystem`、`LauncherSubsystem`、`WarheadSubsystem`、`RegenAmmoRackSubsystem` | 只收「本端已有同步值或现有快照」的字段；需要新增同步、物理线程发布或改协议的一律不做（换装状态、伺服角、履带转速属这一类）。读数一律读同步值或只读 volatile 快照，物理线程可求值。 |
| P5：第一方直读迁移 | 五套第一方零件动画（`jeep`、`kluo`、`senna_gtr`、`wine_fox`、`santana`）；`CarControllerSubsystem` 的 `speed` | 判定按**消费骨骼归哪一件零件**：骨骼与该值的发布子系统同在一件的调用点改直读，踏板、刹车灯、转速表针与车速表针都属这一类；转速与车速分别读 `rpm` 与 `speed`，不读 `engine_speed`／`vehicle_speed` 频道。骨骼与发布者分属两件的条件（`senna_*_door_latched`）与 HUD 示例页（宿主是座位或视点零件）不迁，继续读频道。 |

保留 AE86 的骨骼、轴向和倍率：方向盘取 `steering * 225`，踏板取 `-1.0 * 对应读数`。证明直读不依赖频道时，测试配置将 `steering_outputs`、`throttle_outputs`、`brake_outputs` 显式置为 `{}`；省略字段会触发 Codec 的默认目标，不算无频道测试。兼容性用保留配置另测。以后若要收缩默认输出或第一方的个别接线，应先盘点直接读取这些键或接收其信号的地方，不能只检查刚迁移的一份动画。

## 6. 验证与完成判据

| 车道 | 核对内容 | 通过标准 |
| --- | --- | --- |
| JUnit：`./gradlew --offline test` | 默认实现、有效零、负值、非有限值；缺实例、未知字段、本端无样本；同 Part 跨 SubPart、上下文重绑；MoLang 编译与解释 | 两个绑定遵循 §2。非有限值不会漏到表达式。重绑后只读当前宿主，`has` 可直接作三元条件。 |
| 内容：`./gradlew --offline checkContent` | 扩展既有动画集／变体引用检查：核对字面量实例名、已知类型及字段，并给出文件、片段、变体和键。 | 有明确错误时报告，不能只按变体名字并集接受引用；可选字段允许走 `has` 回退，动态参数留给运行时。 |
| 信号兼容：现有 GameTest，必要时补针对用例 | 保留配置和显式空配置分别测试投递、停用复位、直读及两个同名来源。 | 保留配置按原路线执行；空表现输出不影响直读；同名实例按各自 Part 返回。 |
| 客户端：`./gradlew --offline runClient`，另测专用服务端与旁观客户端 | 两种 AE86 底盘转向、倒车给油、制动、离座、停用恢复；驾驶中晚加入或重新激活；拆装后核对作用域。 | 驾驶者有本端响应，旁观者可读到正在发生的动作；离座方向盘回中、刹车按契约衰减；无频道也能播放，公共仪表保留原读数。 |

内容检查只为内置首批字段维护小范围词表，附正反例保证它与运行时一致。共享动画中允许某变体缺可选字段；只对能静态确认不受保护的字面量调用做硬错误，无法判断复杂分支时给提示，不为此另写通用表达式分析器。验收记录区分源码检查、自动测试与多人实机。P3 完成要求查询、频道兼容与客户端观测均通过。

## 7. 基线定位

下列 `common/mech/` 路径相对于 Machine-Max 的 `src/main/java/io/github/sweetzonzi/machine_max/`。

- `common/mech/molang/MechMolangContext.java`：当前 Part、子系统状态和扁平信号的查询入口。
- `common/mech/part/AbstractPart.java`：本件名字解析、动画相位和 Part 信号存储。
- `common/mech/subsystem/AbstractGroundControllerSubsystem.java`：车控采样、失效与输出；同目录 `SubsystemController.java` 负责同步和装配体信号接收。
- `common/mech/signal/ISignalSender.java`：来源槽、扁平存储及接收回调的投递边界。
- `src/main/resources/spark_modules/Machine-Max_Civilian/machine_max/animations/part/ae86/ae86.animation.json`：首期迁移目标；两份底盘定义在同包的 `parts/ae86/`。

## 8. 实施与验证记录

### 8.1 落地清单

| 交付项 | 位置 | 形态 |
| --- | --- | --- |
| 查询契约 | `AbstractSubsystem#readPresentationValue`、`#getPresentationValue`、`#hasPresentationValue` | 一个 `protected` 覆写入口按字段名分派，两个 `final` 包装器负责有限值折叠与有效性判定 |
| 绑定 | `MechMolangContext#localSubsystemValue`、`#localHasSubsystemValue` | `@QueryBinding` 两个字符串参数，返回 `0.0`／`1.0`；每次都按 `findSubsystem` 现查 |
| HUD 绑定 | `HudMolangContext#local_subsystem_*`、`#local_subsystem_value`、`#local_has_subsystem_value` | 与动画侧同名同口径：宿主子系统反查零件后按名现查，不读 `HudPartSnapshot` |
| HUD 快照收缩 | `HudPartSnapshot#capture` | 只留根耐久、连接点枢轴、两侧信号存储与装配体 HP／能源；五项子系统读数不进快照 |
| 车控样本 | `AbstractGroundControllerSubsystem` 的 `ControlSample` 与 `presentationSample` | 物理步末冻结一份样本整体发布；`CarControllerSubsystem` 把 `steering`／`throttle`／`brake`／`speed` 映射到它 |
| 车控车速读数 | `ControlSample.speed`、`#presentationSpeed`、`CarControllerSubsystem#readPresentationValue` | 车速随同一份样本冻结发布，读数取本步开头的 `-局部 z` 线速度，与 `vehicle_speed` 频道同源同号；主线程与物理线程读到同一份 |
| 第一方直读迁移 | `Machine-Max_Civilian` 的 `jeep`／`kluo`／`senna_gtr`／`wine_fox`／`santana` 动画 | 踏板、刹车灯与表针读 `local.subsystem_value`：`throttle`／`brake`／`clutch` 直读车控与变速箱；转速表针读动力源的 `rpm`（已是 rev/min 的绝对值，表达式里不做单位换算）；车速表针读车控的 `speed`（带符号，表达式里取 `math.abs`）。两套频道照常下发，跨零件与 HUD 的消费者读法不变；桑塔纳的 `clutch_outputs` 保留 |
| 动力读数 | `EngineSubsystem#readPresentationValue`、`MotorSubsystem#readPresentationValue` | 两者都公开 `rpm`（由已有同步转速换算成每分钟转数并取绝对值）与 `load`（本步施加的油门开度，物理线程发布快照） |
| 档位读数 | `GearboxSubsystem#readPresentationValue` | `gear` 把同步档位换算成序号：负数倒挡、0 空挡、正数前进挡，与 `gearNames` 同源；动力通路另由 `isDrivelineEngaged()` 判定，比率 0 的挡位不折算输出转速，而是断开动力源与下游 |
| AE86 迁移 | `Machine-Max_Civilian/machine_max/animations/part/ae86/ae86.animation.json` | 方向盘与两块踏板改读 `local.subsystem_value`；骨骼、轴向、倍率不变，输出配置与 `handbrake` 等其余接线保留 |
| 状态位读数 | 六个类型的 `readPresentationValue` 覆写、`WarheadSubsystem#fuseRemainingTicks`、`LauncherSubsystem#isFireReady` | `clutch`／`coupled`／`occupied`／`ready`／`armed` 都是 0 或 1 的同步值；`fuse` 在 `onTick` 里按游戏时间采样成 volatile 字段；`ammo`／`regen_progress` 只取同步值与本端型号参数，不读预测出来的运行态 |
| 离合器频道同向 | `GearboxSubsystem#onTick`、`Machine-Max_Civilian` 的 `santana_hull.json` 与 `santana.animation.json` | `clutch_outputs` 与读数同向：接合发 `1`、分离发 `0`。桑塔纳的频道名是 `clutch_engaged`，踏板动画取 `1 - 读数`，视觉与接合量口径一致 |
| 内容检查 | `content-check.gradle` 第 19 条 | 核实例名、类型、字段与引号；词表与外层校验说话方式见该节注释 |
| 文档 | Wiki `5-内容包制作教程/5.10-Molang表达式.md` | 记录两个绑定的签名、字段表、`has` 与 `??` 的区别、单引号实参限制，并按新写法改写了方向盘案例 |

读数口径：`steering` 与 `throttle` 只在有驾驶输入且控制器有效时取实际控制量，否则归零；`brake` 取平滑后的行车制动量，离座后按车控已有行为衰减，控制器失效时归零。样本在首个物理步之前为空（`has` 为 `0`）；此后停在业务零上仍然是有效读数。

### 8.2 与计划的差异

1. **`AbstractSubsystem` 的契约测试下沉到 GameTest。** `AbstractSubsystem` 的静态初始化会定义同步数据访问器，纯 JUnit 环境没有原版引导时直接失败（`EntityDataSerializers` → `BuiltInRegistries` 报 *Not bootstrapped*）；在 JUnit 里补一次 `Bootstrap.bootStrap()` 又会在 NeoForge 环境下失败（`LoadingModList.get()` 为 null）。因此 JUnit 只固定绑定层的表达式契约，子系统级契约由 `CarControlFeedbackGameTest#directReadingsFollowTheControllerSample` 在真实服务端上覆盖。
2. **新增用例用独立零件而不是整车。** 两条 AE86 车控反馈用例在仓库基线上就失败（断言处 `global`／`local` 频道均为 `0`；`git stash` 后单跑同样两项失败，见 §8.3），因此不能承载新判据。新用例按内容 id 造两份零件，手工投递物理步，固定「空样本 → 驾驶中 → 反向给油 → 松开输入 → 停用」五种状态，并顺带核对跨零件读不到同名实例。
3. **双引号实参单独拦截。** 实测给这两个绑定的字符串实参写双引号时，整条表达式静默求值为 `0`（Spark-Core 编译器只认单引号实参）。这属于同一类「查询恒为 0、没有日志」，因此内容检查把它判成错误，Wiki 也写明。
4. **「无频道」证明方式。** 计划里写的显式 `{}` 配置需要临时改内容包，属于人工验收项；自动化用例改为固定「直读与输出线路无关」本身：新用例的零件没有任何输出目标，读数依旧成立。
5. **旁观端的读数来源（源码结论，未做实机）。** 样本在两端各自按本端物理步生成：车控的驾驶输入由 `MovementInputPayload.serverHandler` 在投递时广播给同维度的全部客户端，客户端收到后写入同一张控制输入表，再按本端物理步复算平滑量。晚加入者因此在一个单程内拿到同一份输入，而不是一份空样本。这条只经源码与既有链路推断，多人实机仍待验收（§8.3）。
6. **HUD 的子系统读数在求值时刻现查。** 五项子系统读数（在位、耐久、上限、开关、损毁）若按客户端 tick 摊平进 `HudPartSnapshot`，新增字段就要在客户端复制一份词表，存在性与开关读数也停在最近一次采样上。这五项取「宿主子系统 → 零件 → 按名现查」时，HUD 与动画读同一份实现，新字段自动对 HUD 可见；同步值在客户端 tick 内不变，现查与快照读到同一个值，物理线程按步发布的表现读数现查更鲜。前提是求值都在客户端主线程或渲染线程上——`HudRuntimeElement` 的 `ThreadLocal` 上下文与 `pinFrame()` 让同一轮求值共用一份输入，`frame` 本身是 `volatile` 的不可变快照。冻结帧语义因此只覆盖留在快照里的字段。
7. **状态位读数的覆盖边界。** 五个状态位（`clutch`／`coupled`／`occupied`／`ready`／`armed`）的正负两态都依赖真实运行态：锁扣要两块零件在物理世界里配对，座位要有人，发射器要有弹或作业，弹头要被打中触发。GameTest 因此只固定「映射成立、零是合法读数、换装状态确实不在词表里」这三件事，正相位留给实机验收；变速箱的 `clutch` 例外——它可以由测试直接改接合位，所以顺带把频道方向也核了（独立零件的首跳表要手工走一次 `setTargetFromNames`，平时由装配体在 `onAttach` 时建）。`warhead` 没有第一方零件样例，连零相位也只能靠类契约——它的读数实现只有两个分支，都读同步值与 `onTick` 采样出的 volatile 字段。
8. **`clutch_outputs` 与读数同向。** 接合发 `1`、分离发 `0`，与 `local.subsystem_value` 的 `clutch` 同源。配置了这张表的内容包要按这个值域核对消费端的方向；第一方只有桑塔纳配置了它，频道 `clutch_engaged` 与踏板动画（取 `1 - 读数`）都在这一批里落地。
9. **直读与频道的判据是消费骨骼的归属，不是绑定了几份零件。** 一套动画被多个零件绑定并不构成迁移障碍：动画元素驱动的那根骨骼在哪个零件的骨骼子树里，那个零件又持有发布这个值的子系统，直读就成立——不含该骨骼的零件本来也驱动不了它，读到 `0` 没有视觉后果。按这条判据，五套第一方动画的踏板、刹车灯与表针都在持有车控或动力源的那一件壳／底盘上：kluo 的 `Ym`（油门）、`Sc`（刹车）、`PointerArmor`、`PointerSpeed` 都在 `AllHull` 子树里，保险杠、车门、机盖是 `Root` 下的兄弟子树；senna 的 `Sc`／`Ym`／`ZhiZhen`／`*Scp` 只出现在 `senna_gtr_chassis.geo`，两个 hull 零件的模型里没有这些骨骼；jeep、wine_fox、santana 的踏板与表针同理。真正跨零件的只有 `senna_*_door_latched`（锁扣在车尾零件、条件写在车架上）与 HUD 示例页（宿主是座位、瞄准镜或视点零件），继续读频道。`throttle`／`brake`／`vehicle_speed`／`engine_speed` 的输出配置因此可以原样留着不动：它们仍会按原线路投递，只是第一方的骨骼动画不再需要它们。
10. **`engine_speed` 频道与 `rpm` 读数差一次换算，`vehicle_speed` 频道与 `speed` 读数差一次取绝对值。** 频道发的是 `getRotSpeed()`（rad/s），按频道读的表达式要靠 `*30/math.pi` 折成 rev/min；`rpm` 读数本身就是 rev/min 且已取绝对值，因此直读表达式里没有这一步、也不需要 `math.abs`，表盘量程（9000 rev/min 满偏）不变。`speed` 与 `vehicle_speed` 一样带符号（倒车为负），表达式里的 `math.abs` 保留。
11. **桑塔纳的三块踏板按负角驱动。** 它们是第一方唯一用 `rotation`（而不是 `position`）驱动的踏板，绕各自位于顶部的铰链转；踩下时踏板向车头方向摆，X 轴因此取负角。数值口径不变：读数 `0` 是抬起位（旋转 `0°`），油门与制动踩到底分别是 `15°`／`12°`，离合器取接合量的补（踩下即分离）、`18°`。这个方向无法在单测里表达，由实机验收确认。

### 8.3 验证结果

| 车道 | 命令 | 结果 |
| --- | --- | --- |
| 单元测试 | `./gradlew --offline test` | 通过。`PresentationValueTest` 2 项固定绑定层表达式契约；`HudMolangContextTest#subsystemReadingsAreQueriedLiveInsteadOfFromTheSnapshot` 固定 HUD 侧的五项与两个表现读数绑定不读快照（快照里留着的同名键不影响结果），根耐久仍取快照。子系统级读数（含车控样本，见下一行）由 GameTest 覆盖 |
| 内容检查 | `./gradlew --offline checkContent` | 通过，报告 `17 处子系统读数调用`；把字段名改成 `throttle_input`、实例名改成不存在的键各跑一次，均按预期报错 |
| 服务端 GameTest | `./gradlew --offline runGameTestServer` | 160 项。新增的 `gearboxclutchreadsengagement`、`seatoccupiedreadsboardingstate`、`couplerreadslatchstate`、`weaponreadingsfollowtheirownsnapshots` 通过；`directreadingsfollowthecontrollersample` 的车速相位固定「读数等于本步 `-局部 z` 线速度、MoLang 同值、控制器停用后不归零」。本次运行失败项只剩两份 AE86 车控反馈（断言处 `active=false`，基线既有、间歇复现），`interactionunlocksandconsumes` 与 `removedentityproxyleavessnapshot` 本次通过。HUD 侧是客户端类，GameTest 覆盖不到 |
| 客户端 / 多人 | `./gradlew --offline runClient` | **未执行**。转向、倒车给油、制动、离座、停用恢复、驾驶中晚加入与旁观读数、显式 `{}` 输出配置下的播放，HUD 页面上 `local.subsystem_value` 的读数与 `local.has_subsystem` 的存在性，状态位读数的实机相位（桑塔纳离合踏板动画、门/盖锁扣、座位占用、发射器 `ready`、弹头倒计时），以及五套第一方动画迁移后的实机表现（踏板行程、刹车灯、转速与车速表针指向），均待人工验收。桑塔纳三块踏板的转动方向已在实机上核对出反向并改成负角（见 §8.2 第 11 条），需要复验一次 |
