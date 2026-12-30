# 推进器与喷口验收

[试驾指南](../../../src/main/resources/spark_modules/Machine-Max_Builtin/machine_max/docs/zh_cn/推进器与喷口.md) · [实施计划](../../plan/已实现/子系统-推进器与喷口实施计划.md) · [接口与公式](../../子系统-推进器与喷口设计备忘.md)

在 `machine_max:thruster_sled` 上安装两台独立的 `machine_max:main_jet`。左侧主挂点 `jet_left` 带 `jet_left_aux`，右侧只有 `jet_right`。直推时两台设备、三个喷口，左右两台各输出 1 000 N。`thruster_pulse` 变体用两台 `machine_max:pulse_jet` 测试单次冲量与同步。

| 驾驶端，双侧满推 | 旁观端，同一次满推 |
|---|---|
| ![驾驶端的三个持续喷口](pilot.png) | ![旁观端看到滑橇的尾焰](observer.png) |
| **两台点火** | **左侧损坏，右侧满推** |
| ![旁观端的瞬时闪焰](ignition.png) | ![左侧停止并冒烟，右侧独立工作](damage.png) |

## 字段同步回归

推进器的三项读数使用 `sync:44.0.0` 的子系统字段表，联机两端需同协议。

[跟踪测试](../../../src/main/java/io/github/sweetzonzi/machine_max/common/gametest/VehicleRoiGameTest.java)的 `mountedThrusterPublishesSuccessfulCounts` 在观察者已跟踪的车辆上加装纯脉冲滑橇。两次点火后观察到的同步计数依次为 1、2，步末推力保持为零。[计数测试](../../../src/test/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/ThrusterSyncTest.java)独立验证批内合并、重复样本和进入跟踪时的基线。本页双客户端图片记录的是送审构建的视觉效果。

## 送审构建的环境和复测入口

- Minecraft 1.21.1、NeoForge 21.1.219、Java 21。MM `1.21.1` 起点 `30b8e0972`，推进器实现 `06084ca9c`，石墙测试夹具 `7a6d6d2b5`。送审基线 `731fe3dd7`，包含物品展示、手刹和驾驶配置。合并后的实现 `1b65ce013`，客户端入座交互修复 `9dc8cbf1d`。双客户端采样对应 `5664d3346` 的输入与表现资源。送审构建使用 `sync:45.0.0`。
- Spark-Core `1e334e69`、BallisticsFramework `48dc16b3`、VoxelCarve 1.4.0。MM 版本与依赖版本保持工程配置。ARMS-Core `f08fa2ea` 与 `daead01e` 共用同一份本地接入补丁，分别为 `89be42e` 和 `b37829b`。MM 无 ARMS 依赖。
- Gradle 8.12 锁定二进制依赖与 Gradle 8.9 源码联调（`-PmmUseUpstreamSources=true`）均完成 `syncSchemas syncDocs check build runGameTestServer`。两条路径各通过 1 240 项 JUnit、7 项着色器诊断和 241 项 GameTest，其中推进器批次 9 项。本轮源码联调与锁定依赖的完整服务端用时分别为 35.17 s 和 34.40 s。这两次均在普通测试环境执行，没有计时插桩。在两种依赖环境中，三次分配、四种安装和八步供能共 15 行台架读数完全一致。另以 `-PmmTaczGameTest=true` 加载 TaCZ，兼容性专项 1 / 1 通过。
- ARMS 源码联合检查通过，664 项 JUnit 成功。ARMS 专用服在原版及三次联调均为 64/68，失败明细见文末。

下表在 MM 根目录执行。`check` 包括内容引用、测试夹具、schema、文档镜像、JUnit 和着色器诊断。启动两个客户端时用独立的游戏目录、玩家名和端口。服务端测装配与状态，守恒测试在 Bullet 求解前采样。

| 批次 | 可复测命令 | 覆盖 |
|---|---|---|
| A | `.\gradlew --offline test --tests '*AssemblyDynamicsTest'` | 单体、不等质量、纯力偶、偏心、锁轴、远坐标、无效输入 |
| B | `.\gradlew --offline test --tests '*SubsystemEffectsCodecTest'` | 普通型号、全部第一方发动机、手写 AI、发射器、相机、固定瞄具、物品展示 |
| C | `.\gradlew --offline test --tests '*ThrusterCodecTest'` | 型号、安装分派、方向归一化、输入优先级与负例 |
| D | `.\gradlew --offline test --tests '*ThrusterCycleTest' --tests '*EnergyGridPaymentTest'` | 预付、斜坡积分、按实供降额、续燃与牵引预留 |
| E | `.\gradlew --offline test --tests '*ThrusterSyncTest' --tests '*ThrusterParticleTest'` | 计数与基线、坏包、扬尘、弹着初值、共享模板与软停 |
| F | `.\gradlew --offline syncSchemas syncDocs check build`、`.\gradlew --offline runGameTestServer`、`.\gradlew --offline runClient` | 第一方内容、完整服务端和下述两端场景 |

ARMS 在同级检出对应 MM 时使用 `.\gradlew --offline -ParmsUseUpstreamSources=true :Machine-Max:check check`、`.\gradlew --offline -ParmsUseUpstreamSources=true runGameTestServer` 和 `.\gradlew --offline -ParmsUseUpstreamSources=true runClient`。本次独立工作树名为 `MMX-thruster`，使用 `-Pmachine_max_dir=../MMX-thruster` 与 `:MMX-thruster:check`，并显式开启 `-PmmUseUpstreamSources=true`。接入包括运动控制中枢的三组公共属性和权威物理步作用域。ARMS 的动作授权、空中闪避、无敌与冷却由下游单独开发。

[Wiki 试驾](../../wiki/4-子系统详解/4.2-动力系统.md)和[作者配置](../../wiki/6-内容包制作教程/6.5-子系统定义.md)各有中英文页面。MkDocs 构建后从页面提取物品命令、型号和安装 JSON，两种语言的命令与参数一致，安装项与第一方定义相同。

## A 与 D　冲量、力臂和能源

[独立台架](../../../src/test/java/io/github/sweetzonzi/machine_max/common/mech/assembly/AssemblyDynamicsTest.java)先关闭重力和外部接触。在求解器运行前，分别于刚体写入前后，把各体的动量差与自旋、轨道角动量差分别相加。表中误差为实际向量与目标向量之差的范数。阈值为 `ε × max(1, 目标向量范数)`，双精度取 `1e−9`，Bullet 交付取 `1e−4`。

| 试验 | 线冲量误差（N·s） | 角冲量误差（N·m·s） |
|---|---:|---:|
| 双精度旋转非等轴惯量 | 0 | 1.8841 × 10⁻¹⁵ |
| Bullet 非主轴，近原点 | 5.9605 × 10⁻⁸ | 1.0243 × 10⁻⁷ |
| 整组平移 25 000 000 m | 5.9605 × 10⁻⁸ | 1.0243 × 10⁻⁷ |
| 装配台架四种施力组合的最大值 | 1.90734863 × 10⁻⁶ | 2.62260443 × 10⁻⁷ |
| 单台供能与续燃八个物理步的最大值 | 7.1526 × 10⁻⁶ | 1.0927 × 10⁻⁵ |

1 kg 和 3 kg 两体分得 2 和 6 N·s，速度增量均为 2 m/s。对称双体偏心受力与等效冲量的结果一致。纯力偶下左右 Z 向线冲量为 −1 和 1 N·s，自转角冲量各 −1 N·m·s，总线动量不变。

[装配台架](../../../src/main/java/io/github/sweetzonzi/machine_max/common/gametest/ThrusterGameTest.java)使用两个真实部件和同一台偏心设备的四种配置。每行从静止开始，目标油门 1，点火序号 0，段号 −1。每步 0.1 s，实供 2 000 W，储能各减少 200 J。`r` 相对于整机质心。局部偏心另以宿主质心为原点。

| 施力范围与位置 | r（m） | Jz（N·s） | Ly（N·m·s） |
|---|---|---:|---:|
| `sub_part + center` | (−0.8, 0, 0) | 100 | 80 |
| `sub_part + locator` | (0.2, 0, −1.3125) | 100 | −20 |
| `assembly + center` | (0, 0, 0) | 100 | 0 |
| `assembly + locator` | (0.2, 0, −1.3125) | 100.0000019073 | −20.0000002623 |

以下是供能夹具左台 `probe_first` 的速度差采样，力臂 +1 m。该型号油门立即响应，点火从 1 200 J 储能中整付。表中供电只计持续通道。第 1 步后先存档再恢复，测试储能重设为 1 200 J，续燃不扣电。完整部件二进制往返另测第一方滑橇，实物只接续余段，结构蓝图的序号为 0 且空闲。

| 步 | 时长 s | 目标 | 序号 | 段 | 实供 W | Jz（N·s） | Ly（N·m·s） |
|---|---:|---:|---:|---:|---:|---:|---:|
| 1 竞争点火 | 0.15 | 0 | 1 | 1 | 0 | 800 | −799.9999891 |
| 2 续燃 | 0.05 | 0 | 1 | −1 | 0 | 40.0000006 | −40.0000009 |
| 3 忙时请求已丢弃 | 0.05 | 0 | 1 | −1 | 0 | 0 | 0 |
| 4 限功率 | 0.20 | 1 | 1 | −1 | 1 000 | 99.9999970 | −100.0000059 |
| 5 直接命令优先 | 0.10 | 0 | 1 | −1 | 0 | 0 | 0 |
| 6 总线接管 | 0.10 | 0.8 | 1 | −1 | 1 600 | 80.0000072 | −80.0000018 |
| 7 释放来源 | 0.10 | 0 | 1 | −1 | 0 | 0 | 0 |
| 8 余额不足 | 0.10 | 0 | 1 | −1 | 0 | 0 | 0 |

- **成员与资格**　已安装的三体环按动态质量分配，禁用或摘下关节不改变安装归属。刚体离开物理空间或充当运动学代理时跳过。步中拓扑实例变化不重定向已采样的整机冲量。转移到另一宿主后，已付段、待发请求和油门均清空。平动受限时拒绝整机出力，单体仅检查自身锁轴。整机交付失败时退回首步预付，解除锁轴后可重新点火。
- **连续通道**　100 kg、1 000 N、0.2 s，满供与半供分别增速 2 与 1 m/s。开度上限 0.8 时满供为 800 N。直接指令 0 优先于总线，下一步回到总线，释放来源后目标归零。
- **点火与读档**　两台各请求 1 200 J，储能仅 1 200 J 时按安装序只接受第一台。余额 840 J 时两台都拒绝。首步 0.15 s 交付 800 N·s，段号 1 剩 0.05 s。保存恢复后只交付 40 N·s，序号 1，不重付。若第二步为 0.1 s 并接满油门，得到 52.5 N·s，其中连续部分耗电 25 J。用 13 种分步数从 1 至 20 000 重算总冲量，全部为 840 N·s，绝对误差在 10⁻⁸ 内。
- **控制分配**　同一个双列工作区依次请求 2 000、8 000、1 800 N。第二步左侧点火已占整步，扣除固定贡献后指令为 `[0, 0.8]`，保留 1 866.67 N 与 4 533.33 N·m 残差。末段只占半步，左列恢复为 500 N 上限，指令约 `[0.99992, 0.89998]`。没有追加力去填残差。

## B、C 与 F　内容和数据

物品展示 `machine_max:item_display` 的型号使用相同的三组公共属性。6 项装备架 GameTest 覆盖装载、整叠互换、双人竞争、收纳、拆卸与摧毁。预览渲染的 9 项单测覆盖亮度、目标选择、透明度及顶点写入。上游 [731fe3dd7 的构建](https://github.com/Sweetzonzi/Machine-Max/actions/runs/52559396133)中，预览倍率为 0.4，测试按 0.65 的输出值校验。将两组输入分别配对，255 / 128 的顶点 alpha 在 0.65 时为 166 / 83，在 0.4 时为 102 / 51。另测默认值的输出介于全透明与不透明之间。保留渲染参数。

通用参数只含耐久、传伤、限制伤害和隐藏。声音、粒子与参数平级。缺省、只配声音、只配粒子、同时配置的往返各仅产生一个相应顶层键。摧毁粒子列表四项通过，五项拒绝。相机分组后外层 12 项，纯观察、独立外部跟踪以及本机锁定分别覆盖。

`checkContent` 遍历 102 份部件定义、157 个变体、26 处子系统粒子引用、201 处音效引用和 22 处子系统读数调用。`checkThrusterFixtures` 覆盖骨骼分界、主挂点和附加挂点及资源引用负例。中、英两套 JSON Schema 各用完整滑橇、五个型号和四个安装正例及 14 个负例核对。技能快照共 95 个 JSON。发布包不含 GameTest 类。

## E　同步与客户端复核

使用两个独立游戏目录，驾驶端运行集成服务端，旁观端通过回环地址加入。记录两端的同步字段及 Spark 发射器实例。服务端物理频率 100 Hz。点火首帧与持续推力分开统计。

| 操作 | 服务端与两端实测 |
|---|---|
| 同帧按下并松开两个方括号键 | 两台序号均为 1。旁观端稍后加入只取得基线 1 / 1，历史闪焰为 0 |
| 按住约 1 s，插入三次按键重复 | 每台只从 1 递增到 2 |
| 在同一游戏刻对纯脉冲左台连续发两次事件 | 游戏刻 3678，物理步 18376、18377、18378 依次读到序号 0、1、2，交付 0、15、15 N·s。服务端产生两次点火。驾驶端和旁观端各收到两次，左台两个挂点各闪两次，每端共四个闪焰实例，每个首轮 8 颗。右台序号 0，持续推力两台均为 0 |
| 重投重复序号、越界安装序号和错误类型 | 两端没有新发射器。全量、纯字段、纯武器与混合批次另有编解码断言 |
| 两侧同时满推，随后松键 | 两端各读到 1 000 / 1 000 N，负载 1 / 1。每端三个持续发射器，停喷排空后为 0 / 0 |
| 两侧各 100 N，旁观端离开约 340 格再返回 | 旁观端发射器数 3 → 0 → 3，返回时实例身份全部刷新，无历史闪焰 |
| 两侧各 110 N，单独重载旁观端资源 | 驾驶端三个实例身份保持，旁观端三个实例全部刷新，点火序号保持 3 / 3。松键排空后两端均为 0 |
| 左侧耐久归零，保持双侧油门，再松开并修复 | 读数 0 / 1 000 N，左侧冒烟，右侧持续工作。修复后烟雾软停，最终两端发射器均为 0，点火序号保持 3 / 3 |

**复现同刻双脉冲**　两端先进入同一滑橇的跟踪范围。取脉冲变体的左台为 `left`，同件右台为 `right`。在测试服物理线程连续两个 PRE 回调中各调用一次 `left.onSignalEvent("jet", SignalPins.IGNITE, right, null, 0)`。记录每次回调前与下一步的服务端 tick、物理步号、`sequence` 和 `deliveredImpulse()`。只把三个采样点都落在同一游戏刻的试次计入此项。两端独立读取 `ParticleEmitterManager.getActiveEmitters()`，筛选 `machine_max:thruster_flash`，按实例 ID 和挂点计数。每端两组位置各有两个实例，软停后等待末批粒子消散。单步内的直接请求与事件冲突另由 `pulseAndBusRequestsHaveOneStepScope` 覆盖。

粒子隔离测试使用 `80 * v.mm_load` 和 0.05 s 步长。两个独立环境的首步出生数是 1 / 3，次步为 4 / 0，软停 14 步后清空。单次 `8 * variable.mm_load` 在 0.75 时生成 6 颗。`dust_sand` 首步 1 / 4，次步各增 1。弹着参数在首颗粒子的形状计算前生效。滑橇实际尾焰模板采用 `152 * v.mm_load`。

两端的资源管理器均能解析 `machine_max:projectile.fire.mini` 和 `machine_max:subsystem.motor.elec_3000`，权重各为 1。测试客户端主音量为零，仅验证资源与触发路径，未做主观听感验收。

### 交互键、展示位与存档

同一世界放置一台滑橇和一个 [快捷装备架](../../../src/main/resources/spark_modules/Machine-Max_Builtin/machine_max/parts/prop/equipment_rack.json)，开启默认的 `F` 交互和换手。下图由同一客户端在同一视角截取。

| 空展示位，手持钻石镐瞄准 | 放上整件钻石镐 |
|---|---|
| ![半透明预览](rack-preview.png) | ![放入后的展示](rack-filled.png) |

- **储物**　主手钻石镐的损耗值为 22，副手有 3 颗绿宝石。放入镐后，主手为空。手持 17 个木桶交换，取回的镐仍有 22 点损耗。空手再取便得到全部 17 个木桶。再放回木桶。上述每一步，客户端与集成服务端的主手、副手、展示位记录一致。
- **共用键**　主手 5 个铁锭，副手 3 颗绿宝石。在 `3ce26c12a` 对准空座按 `F` 时，入座与换手同时发生。[输入处理](../../../src/main/java/io/github/sweetzonzi/machine_max/client/input/RawInputHandler.java)按交互区内首个可交互目标判断。若为展示位或空座，同键的换手点击由本次交互消耗。`9dc8cbf1d` 实测按 `F` 入座后两手物品位置和数量保持不变，离座对空按 `F` 可以换手。单独绑定 `G` 可以换手，`F` 可入座。将两项同时绑定到鼠标侧键，向客户端投递鼠标按下事件，成功入座且没有残余换手点击。测试后恢复默认键位。
- **跨进程读档**　保存含有 17 个木桶的装备架和两台各已点火一次的滑橇。完整关闭客户端，在修复版重新进入该存档。两端都读到 17 个木桶、序号 1 / 1、推力 0 / 0。再次在一帧内按下并松开两侧点火键，两台的序号到达 2 / 2。满推时双侧各 1 000 N，客户端有三个持续发射器，松键后两端推力和客户端发射器数均为零。离座后交替交换 5 个铁锭与 17 个木桶，副手始终保留 3 颗绿宝石。

### 石墙削切与异步寻路回归

源码联调的一次 GameTest 运行中有 239 / 241 项通过。石墙用例没有观察到削切，绕墙用例超时时的状态为“规划中”。相同代码在新世界复跑通过 241 / 241 项。

[绕墙用例](../../../src/main/java/io/github/sweetzonzi/machine_max/common/gametest/AutopilotNavGameTest.java)的“规划中”在石墙校准后和上游合入后各出现过一次，两轮均为 240 / 241。绕墙代码、120 刻超时和断言保持不变。用独立源码副本和临时编译输入记录后台线程提交、开始、返回及主线程轮询时间。上游单跑导航 3 / 3，完整对照 232 / 232。推进器完整对照两轮均为 241 / 241，后台计算用时 22.10 和 22.26 ms，从提交到读到驾驶指令分别为 26.33 和 27.64 ms。带计时的四轮未复现超时，失败原因尚未确认。计时代码不进入提交或发布包。

[石墙回归](../../../src/main/java/io/github/sweetzonzi/machine_max/common/gametest/ProjectileTerrainHitGameTest.java)的墙面位于模板 z = 3。爆心取整块中心时 z = 1.5，实际距离 1.5 m。边缘粗糙度随世界位置变化。用爆炸优化基线 `c788beb61` 和本分支在同一专用服交替计算，每次对比整块破坏数、部分削切数、完好石块数及剩余实心比例的总损失。128 个位置和 8 种距离共 1 024 对，1.5 m 处有 10 次未削切。再测 2 048 个位置和 3 种距离，共 6 144 对，每次起爆前断言 9 块石头均完好。1.2 m、1.1 m 和 1.0 m 分别有 8、0 和 0 次未削切，1.0 m 的最小损失约为 0.03076 块，1.1 m 约为 0.00464 块。两轮配对的四个指标均一致，均无整块破坏。

用例取 `helper.absoluteVec(new Vec3(2.5, 2.5, 2.0))`，距墙面 1.0 m。保留 45 mm 基础穿深等全部爆炸参数、种子 2026、两项破坏断言及 15 刻等待。爆炸实现没有改动。

## ARMS 联调边界与对照

ARMS 使用 Gradle 8.8。原版组合为 MM `30b8e0972` 与 ARMS `f08fa2ea`。联调 A、B 对应该版本的 ARMS 与推进器实现，联调 C 对应合并后的 MM 与采用第二组标定的 ARMS `daead01e`。每轮使用独立世界、独立物理线程与每游戏刻等待完整物理轮的默认配置。联调保持各项断言和容差，验证中枢的声音、粒子、锁定参数往返。实体 `regular` 根刚体所在分量为 67 kg。两种零载荷入口都成功，回调结束后查询返回空。

| 测试 | 原版 | 联调 A | 联调 B | 联调 C |
|---|---|---|---|---|
| 全部 GameTest | 64 / 68 | 64 / 68 | 64 / 68 | 64 / 68 |
| `standAcrossSnow` | steady=0，both=0 | steady=0，both=0 | steady=0，both=0 | steady=0，both=0 |
| `standAtSlabEdgeStraightensLegs` | phase=0，ground=0.42853 | phase=0，ground=0.44064 | phase=0，ground=0.42686 | phase=0，ground=0.44003 |
| `walkAcrossSlabs` | Z=73.53879，rises=0 | Z=73.53894，rises=0 | Z=73.53735，rises=0 | Z=73.50855，rises=0 |
| `walkCurvesSmoothlyWhileTurning` | minSwingSideLat=−0.010683 | −0.010742 | −0.010727 | −0.010691 |

上表四项在四轮中均失败，未出现额外失败。ARMS 的 `common/control/MechaCharacter.java` 在逐足支撑启用时走 `followSoles`，`rise` 为空。[半砖用例](https://github.com/Sweetzonzi/ARMS-Core/blob/f08fa2ea21d4128b6a50eb325bdf8485016fc78c/src/main/java/io/github/sweetzonzi/arms_core/common/gametest/StepProfileGameTest.java#L344)的 `rises == 1` 依赖 `rise` 非空时写入的上阶标记。其余三项保留观测值，未据此改动步态实现或阈值。

M18 客户端联调在 `f08fa2ea` 上使用 `arms_core:m18_exosuit`。五个部件、零台推进器。前进、冲刺、闪避、松开后，两端依次读到 `walk/jog → drive/sprint → walk/dodge → walk/idle`。离地时请求闪避，空中和落地后均未进入 `dodge`。100 Hz 物理线程对三组单次跳跃各采样 173 步。短按峰值 0.710–0.776 m，长按 0.898–0.904 m，每次只有一个连续助推区间，最后均回到起跳高度。

ARMS `daead01e` 将 M18 每条腿的水平冲量、起跳冲量和助推力分别设为 950 N·s、300 N·s 和 700 N。联调 C 使用相同的无喷口机体。两端均记录到 `walk/jog → drive/sprint → walk/dodge`，持续按前进时闪避结束后回到 `walk/jog`，松开后回到 `walk/idle`。在空中发起闪避，两端均未进入 `dodge`，落地后没有补发。为覆盖落地，每次跳跃记录 300 个物理步。三组交替短按与长按的峰值分别为 1.838–1.840 m 和 2.316–2.317 m，每次只有一个助推区间，最终回到起跳高度。
