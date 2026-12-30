# Machine-Max — AGENTS.md

NeoForge 1.21.1 数据驱动载具模组（Kotlin 声明 + Java 逻辑，Gradle 8.9，JDK 21），基于 Bullet 物理（Spark-Core）、BallisticsFramework 弹道与 ApricityUI（`jarJar` 内嵌）。版本号与依赖锁定见 `gradle.properties`。

## 常用命令（日常默认 `--offline`）

```powershell
.\gradlew --offline build              # 构建 JAR（自动执行 syncSchemas/syncDocs 与 check）
.\gradlew --offline test               # JUnit 纯逻辑单测（排除 probeTest）
.\gradlew --offline probeTest          # 手工探针与引擎标定（src/test/.../probe/）
.\gradlew --offline runGameTestServer  # NeoForge 服务端 GameTest（全必需，失败非零退出）
.\gradlew --offline runClient          # 客户端运行（含 mods-client/ 与 AutoJS）
.\gradlew --offline runServer          # 专用服务端运行（仅加载 mods/）
.\gradlew --offline runData            # 重新生成 src/generated/resources/
.\gradlew --offline syncSchemas        # 从 builtin 生成 schema 副本与技能快照（checkSchemas 校验）
.\gradlew --offline syncDocs           # 从 builtin 镜像共享 molang/ 与 hud.md（checkDocs 校验）
.\gradlew --offline checkContent       # 校验内容包模板/资源/信号/视点/名字键/配方（check 依赖）
```

- **版本与源码联调**：日常并行开发默认使用固定版本二进制依赖，各工作树独立使用 `build/` 与 `run/`。修改涉及上游（Spark-Core / BallisticsFramework）时在 MM 根加 `-PmmUseUpstreamSources=true`；联调 MM 与 ARMS-Core 时在 ARMS-Core 根跑 `.\gradlew --offline -ParmsUseUpstreamSources=true :Machine-Max:check check`。**仅在用户明确要求时调整模组或依赖版本号**；未对外发布版本获用户允许时可按原版本号覆盖发布到本机 Maven Local（已发布版本严禁同坐标覆写）。多工作树并发锁错、AutoJS 端口（`$env:AUTOJS_PORT`）与 `mods/` 挂载细节见 [mm-dev-workflow](skills/mm-dev-workflow/SKILL.md)。

## 硬红线与反模式（必须遵守）

- **严禁混用 JME 与 JOML 数学**：物理侧用 JME（`com.jme3.math.*`），渲染侧用 JOML（`org.joml.*`），一律经 `SparkMathKt.*` 转换。
- **严禁主线程直接操作物理体**：使用 `getPhysicsLevel().submitImmediateTask(PPhase.ALL/PRE, ...)`。物理线程写入伤害/冲击/完整性经 `ConcurrentLinkedQueue` 累加，主线程在 `settleAccumulatedDamage()` 与 `handleAccumulated*()` 中结算。
- **严禁对参与关节的刚体使用运动学模式（物理线程崩溃）**：多线程 Bullet 归岛跳过运动学体（island tag = `-1`），步进即在 `btSimulationIslandManagerMt` 触发 `EXCEPTION_ACCESS_VIOLATION`。需要停住刚体时改用 `VehicleCore.freezePhysicsForTerrainWait()` 或线/角因子归零；加约束前两端刚体须已入世，移出刚体前先摘掉引用它的约束（见 [崩溃根因记录](docs/plan/已实现/物理-运动学刚体接约束入世后步进崩溃.md)）。
- **严禁在 `partNet` 之外使用 `synchronized`**：`AssemblyTopology` 仅在 `partNet` 上同步结构修改与关节快照，其余共享状态使用并发集合或 `volatile`。
- **严禁共通代码引用客户端类**：`net.minecraft.client.*`、`com.mojang.blaze3d.*` 与 `client/` 类不得出现在共通类（`common/`、`network/`、`external/`、`util/` 等）的方法/字段描述符或 `new`/`checkcast` 中，否则专用服务器类校验即抛 `invalid dist DEDICATED_SERVER` 崩溃。客户端行为放 `client/` 处理器转发或由客户端入口注入钩子。
- **严禁忽略 `DestroyableRigidObject.updateLock`**：服务端写同步数据时置 `true` 防止反馈循环。
- **严禁绕过 `AbstractSubsystem` 生命周期与 `static_attr` 配对**：覆写 `tick`/`prePhysicsTick`/`postPhysicsTick` 须调用 `super`；每种子系统类型须配对应 JSON 静态属性类。
- **严禁未修复根因前启用 `MotorSubsystem.coupleTorque`**：当前硬编码为 `0`（防轮子停转振荡）。

## 核心约定

- **语言分工与注册**：Kotlin 写注册表（`MM*.kt`）、数据生成与内容包模块；Java 写核心/物理/网络/渲染。注册统一走 `MachineMax.REGISTER`（`ObjectRegister`）。
- **中文 Javadoc 与线程标注**：新增/修改方法使用中文 Javadoc（含 `@param` 含义/单位/范围与 `@return` 边界/失败语义），并标注调用线程（`主线程` vs `物理线程`）。
- **呈现位姿两路取法**：`DestroyableObject#getPresentationPosition()` / `#getPresentationRotation()` 返回 MC/JOML 副本（可跨 tick 持有，服务端退化为真值）；喂给 JME 物理接口的写点直接读 `transform` 字段零拷贝。
- **Bedrock 动画符号与旋转顺序**：从 `.animation.json` 还原 Blockbench 编辑器值按旋转 `(-x, -y, z)`、位移 `(-x, y, z)`（Spark `OBoneAnimation` 已还原，勿重复取反）。BB 内禀 `ZYX` 等价于 Bullet `New6Dof` 外禀 `XYZ`（`Rz · Ry · Rx`）；`joint_driver.rotation_order` 默认 `XYZ`，车轮/履带驱动用 `XZY`。详见 [6.2 模型与动画](docs/wiki/6-内容包制作教程/6.2-模型与动画.md)。
- **信号寻址与动画体归属**：路由一律用 `ISignalReceiver.getSignalAddress()`（保留地址 `"local"` = Part、`"global"` = 装配体），`getName()` 仅身份/日志。公共动画体归 `AbstractPart<T>`，`SubPart` 负责刚体与骨骼子树，公共部件 API 详见 [docs/部件公共基础接入.md](docs/部件公共基础接入.md)。

## 工程纪律要点（完整规程见对应技能）

- **设计节制**：一个实现不配接口；重复三次再抽；不建只搬运字段的中间 record 与纯领域对象的静态工具类；防御留在信任边界（Codec/网络/native/跨线程/外部输入），单查询不叠多级回退；无消费方的抽象不进入代码。详见 [mm-code-discipline](skills/mm-code-discipline/SKILL.md)。
- **测试纪律**：严禁为过测试放宽/删除产品校验、改断言、`@Disabled`、放宽生产可见性或将内容包清单/数值硬编码进单测；既有红灯先做原始工作树基线对比；规则与夹具成对交付。详见 [mm-code-discipline](skills/mm-code-discipline/SKILL.md)。
- **文档自包含**：所有文档与注释不得以旧版本为前提（无「不再/改为/原…」等差分残留），编辑后必须按 [mm-doc-audit](skills/mm-doc-audit/SKILL.md) 执行全文触发词扫描与汇报。
- **内容包维护**：改 schema 或共享文档只改 `Machine-Max_Builtin` 后跑 `syncSchemas` / `syncDocs`；改内容包必跑 `checkContent`。详见 [mm-content-pack-maintenance](skills/mm-content-pack-maintenance/SKILL.md)。

## 技能与按需阅读索引

### 项目技能（`skills/`，经 `.agents/skills` 联接自动发现）

| 技能 | 触发场景 |
| --- | --- |
| [mm-doc-audit](skills/mm-doc-audit/SKILL.md) | 编辑任何文档、Wiki、AGENTS.md 或注释后的自包含性扫描与汇报 |
| [mm-code-discipline](skills/mm-code-discipline/SKILL.md) | 新建抽象/接口/设计稿评审、修复红灯测试与提交前自检 |
| [mm-content-pack-maintenance](skills/mm-content-pack-maintenance/SKILL.md) | 内容包分层、`syncSchemas`/`syncDocs`/`checkContent` 排障与随包插件同步 |
| [mm-dev-workflow](skills/mm-dev-workflow/SKILL.md) | 多工作树构建、源码联调、Maven Local 发布、JAR 锁、AutoJS 端口、`mods/` 挂载 |
| [autojs](skills/autojs/SKILL.md) | 在运行中客户端执行脚本验收（动手前必读第 3/5 节与 [SOURCE.md](skills/autojs/SOURCE.md)） |
| [blockbench-content-pack](skills/blockbench-content-pack/SKILL.md) | Blockbench 模型适配为内容包部件与导出校验 |
| [machine-max-aui-hud](skills/machine-max-aui-hud/SKILL.md) | 基于 AUI 与 MoLang 的动态 HUD 设计与排查 |
| [machine-max-powertrain-calibration](skills/machine-max-powertrain-calibration/SKILL.md) | 动力链、悬挂与行驶阻力标定 |
| [spark-profiler](skills/spark-profiler/SKILL.md) | 离线解析 `.sparkprofile` 定位 CPU 热点与 TPS 下降 |

### 代码地图、子模块指南与设计参考

| 场景 | 入口 |
| --- | --- |
| 查完整 Java/Kotlin 目录树与任务快速定位 | [docs/dev/codebase-map.md](docs/dev/codebase-map.md) |
| 载具核心域 / 聚合根 / 物理组装 | [common/mech/AGENTS.md](src/main/java/io/github/sweetzonzi/machine_max/common/mech/AGENTS.md)、[vehicle/AGENTS.md](src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/AGENTS.md) |
| 子系统 / 信号 / 投射物 / 网络 | [subsystem/AGENTS.md](src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/AGENTS.md)、[signal/AGENTS.md](src/main/java/io/github/sweetzonzi/machine_max/common/mech/signal/AGENTS.md)、[projectile/AGENTS.md](src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/AGENTS.md)、[network/AGENTS.md](src/main/java/io/github/sweetzonzi/machine_max/network/AGENTS.md) |
| 客户端渲染、输入、GUI 与屏幕空间后处理 | [client/AGENTS.md](src/main/java/io/github/sweetzonzi/machine_max/client/AGENTS.md)、[client/render/post/AGENTS.md](src/main/java/io/github/sweetzonzi/machine_max/client/render/post/AGENTS.md) |
| 多语言翻译键纪律 | [datagen/AGENTS.md](src/main/java/io/github/sweetzonzi/machine_max/datagen/AGENTS.md) |
| 计划索引、术语表、命名词表与 Wiki | [docs/plan/README.md](docs/plan/README.md)、[docs/glossary.md](docs/glossary.md)、[docs/内容包命名词表.md](docs/内容包命名词表.md)、[docs/武器系统-弹药命名规范.md](docs/武器系统-弹药命名规范.md)、[docs/AUI性能边界.md](docs/AUI性能边界.md)、`docs/wiki/` |
