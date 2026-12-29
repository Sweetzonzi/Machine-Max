# 用 Bullet 联立旋转轴与刚体关节

这是隔离的接口验证。先读 [RearDrive.java](RearDrive.java)，它是完整的 Java 调用方。[Demo.java](Demo.java) 还演示了双动力源、双流转向、单侧轮地接触和未知轮矩反拖。这里的类在 `lab` 包中，Spark-Core 2.1.7 的随包库没有这些 JNI 入口。

## 先例

- [AGX PowerLine](https://www.algoryx.se/documentation/complete/agx/html/doc/UserManual/source/agxpowerline.html) 用一维运动变量、连接约束和连接三维关节的 Actuator 表达任意拓扑。[DriveTrain](https://www.algoryx.se/documentation/complete/agx/tags/latest/doc/UserManual/source/agxdrivetrain.html) 展示了差速器接到两个轮铰的方式。这里借鉴的是对象边界。其内部迭代顺序不能从公开示例推断。
- Project Chrono 的 [ChShaft](https://github.com/projectchrono/chrono/blob/main/src/chrono/physics/ChShaft.cpp#L131-L135) 向系统登记一维变量。[ChShaftBodyRotation](https://api.projectchrono.org/classchrono_1_1_ch_shaft_body_rotation.html) 连接标量轴和刚体转动。[ChLinkMotorRotationDriveline](https://api.projectchrono.org/classchrono_1_1_ch_link_motor_rotation_driveline.html) 暴露两个转动端口，提醒调用者处理支撑反力。[两驱传动实现](https://github.com/projectchrono/chrono/blob/main/src/chrono_vehicle/wheeled_vehicle/driveline/ChShaftsDriveline2WD.cpp#L51-L93) 连接传动轴、锥齿轮、差速器和横跨左右半轴的锁止离合。
- 游戏引擎 [Jolt 的轮式车辆控制器](https://github.com/jrouwe/JoltPhysics/blob/master/Jolt/Physics/Vehicle/WheeledVehicleController.cpp#L405-L521) 联立发动机与轮速，用前帧纵向冲量估算尚未知的地面负载，随后再处理轮地约束。它说明游戏车辆可以分阶段求解。这里的轮是独立刚体，希望本步反拖进入转子，所以把图解放进每轮速度迭代。

## 在本机运行

需要 Windows x64、Visual Studio x64 C++ 工具、JDK 21、同级 Libbulletjme 仓库中固定的 23.2.0 提交、同级 Spark-Core 中的接触补丁，以及 Maven Local 的 Spark-Core 2.1.7。在 Machine-Max 根目录运行。

~~~powershell
.\tools\powertrain-impulse\rotary-api\run.ps1
~~~

首次构建会把源码归档到 `build/rotary-api-lab`，只应用已有 compound 接触补丁，编译普通 Libbulletjme 加一个新翻译单元 [RotaryBridge.cpp](RotaryBridge.cpp)。后续复用原生目标文件。更换工具链、源码或接触补丁时传 `-BuildBase`。Java 类和 DLL 在独立 JVM 使用，不写入游戏目录和 Maven Local。请勿在已加载随包库的 JVM 内再次装载该 DLL。

## Java 的约定

[RotaryGraph.java](RotaryGraph.java) 只提供旋转端口、有界或无界的线性速度关系、一步输入与一步输出。

1. 装配完成后，物理线程在步外创建 Builder 并绑定现有刚体。图持有 Java 对象的强引用。先销毁图，再释放关节和刚体。关闭图后同一空间可以接入下一张图。
2. `rotor(I,x,y,z)` 给转子一个真实转动惯量，单位 kg·m²，轴是安装体局部单位向量。台架转子从绝对静止开始。内部状态保存沿轴的绝对角速度，对外的 `omega` 是相对壳体角速度。传动关闭时源扭矩仍会给转子和壳体施加方向相反的冲量。
3. `axle(joint,index,sign)` 引用 New6Dof 的滚动轴。A 为安装体，B 为轮体，正转速取 `sign × axis · (ωB − ωA)`。轴取自本子步已计算的关节坐标。参数 index 用旋转轴编号 0–2，区别于 MotorParam 的 3–5。台架用 +X，MM 接入时必须按实际关节框架和装配方向定符号。已有刚体提供轮惯量。
4. `rigid(...)` 表达理想齿轮等速度约束。`clutch(...)` 允许有限反力，第一项系数固定为 +1，容量按其所在轴的 N·m 指定。零容量即断开，正负反拖均可。速度系数同时决定反向冲量映射。开放差速器一行就能同时约束平均速度和等矩，锁止或限滑可以另加一行 `left − right`。
5. `torque` 和 `capacity` 只写预分配的 Java 数组，同槽最后一次写入生效。物理子步开始前 `submit()`，结束后 `read()`。每图每步两次图数据 JNI 调用。未设置的源矩与容量归零。读取函数使用本地输出数组，迭代中没有 Java 回调。固定步长取自 Bullet 的求解信息。
6. `impulse(port)` 是所有图内约束在该端口交付的净角冲量，单位 N·m·s。除以 `dt()` 得到本步平均扭矩。它不含外加源矩、地面接触和图外制动。`multiplier(row)` 是该行的有符号累计冲量，`slip(row)` 是步末速度差。饱和时有滑差是允许的。Post 只读回结果。
7. `gearedClutch(η, ...)` 在离合下游接一段无惯量齿轮。η = 1 与 `clutch(...)` 等价。η 小于 1 时多占一行，按本步实际冲量与齿轮转速计算损耗。不得把多个独立混合端口都解释为同一段啮合。

本例的开差把无惯量变速段和主离合合成一行，令 G 为输入转速除以左右轮平均转速。系数为 `[1, −G/2, −G/2]`。若行冲量为 p，发动机收到 −p，每个车轮收到 Gp/2。发动机源矩和离合容量各自独立，松油仍允许地面反拖。多源双流见 [dualFlow](Demo.java#L136)，它只改了端口和行，没有添加传动类型专用的 C++ 分支。

## 求解器具体做什么

单线程 Libbulletjme 在 `jmePhysicsSpace::createPhysicsSpace` 显式分配 SI 求解器。台架在步外沿用其 `setSolverType` 的所有权方式，安装 [Solver](RotaryBridge.cpp#L280)。正式版宜由 Spark 在创建支持该功能的世界时选择求解器。不要把这段释放旧求解器的代码移植到所有权不明的世界。

- Setup 先执行 Bullet 的准备工作，再按刚体与关节身份找出本批求解对象，计算当前轴、真实逆惯量和共用壳体产生的交叉响应。将源冲量施加一次。图内不创建代理刚体。
- 设端口相对转速向量为 u，约束矩阵为 C，端口正冲量引起的转速变化为 K 乘冲量。K 包含两个端口共用安装体时的交叉项。令 H = C K Cᵀ。在一次迭代中，当前 u 已包含上一轮累计的图冲量 p 和最新的外部作用。
- 在每轮 `solveSingleIteration` 中求新的累计冲量 x。理想传动最小化 ½ xᵀ H x − xᵀ(Cu + Hp)，有界行满足 |xᵢ| ≤ h Tᵢ。有损齿轮的损耗界取决于同次求解的离合冲量，另行枚举粘着、正驱、反拖和过零条件。按 −Cᵀ(x−p) 更新转子和 Bullet 求解速度，随后执行基类的关节、接触、摩擦迭代。图的残差也进入提前终止判断。
- Finish 在 Bullet 释放临时池前保存结果。记录的速度以该子步求解轴为准。Post 只读一次。若缺步、重复、没有匹配的求解批或行不相容，拒绝交付结果。台架失败时应终止该试验，未实现事务回滚。

## 验证

Windows x64，双精度单线程。开差 G=4，转子 0.30 kg·m²，壳体 100 kg·m²，两轮各 1 kg·m²。除特殊说明外每步 10 ms。

| 测试 | 结果 |
|---|---|
| 空挡 100 N·m | 转子 +1、壳体 −1、轮端 0 N·m·s |
| 离合 3 N·m | 行冲量 0.03 N·m·s，仍有正滑差 |
| 提交后左轮外加 +2 N·m·s | 左右驱动各 −0.700321 N·m·s，差速 2 rad/s，飞轮相对壳体当步 +1.156697 rad/s，总轴向角动量约 2 N·m·s |
| 两源汇合再双流分配 | 100 步，辅助源离合第 51 步断开，支路冲量归零。检查两条混合速度关系与主轴、转向轴冲量 |
| 生命周期 | 拒绝重复提交、重复读、冗余约束与冲突马达，验证 5 ms 容量换算、下一步输入清零和重新挂接 |

单侧接地另用一个水平静态小平台，只让左轮落地，三刚体初速度均为 (0,−1,2) m/s，重力和源矩均为零。逐次核对只有左轮和平台产生一个接触点。右轮悬空。每行独立从同一初态推进一步。

| 平台摩擦系数 | 步内迭代 | 飞轮相对速度 rad/s | 左右各自驱动冲量 N·m·s | 行滑差 rad/s |
|---:|---:|---:|---:|---:|
| 0 | 50 | 0 | 0 | 0 |
| 1 | 1 | 0 | 0 | −5.71429 |
| 1 | 2 | 1.65242 | −1.00046 | −2.89130 |
| 1 | 50 | 3.35723 | −2.03263 | 约 0 |

表中使用理想传动。第一次接触出现在第一次图求解之后，第二轮图已经可以响应。设置公共齿轮效率 0.95 时，摩擦系数 1 的同一台架在第 2、50 轮读到飞轮相对转速 1.59181800、3.25838874 rad/s。接地反拖按飞轮绝对动量增量与轮端折回的冲量之比校验。

[MeshProbe.java](MeshProbe.java) 测量同一份额外惯量在输入端和输出端的影响，检查齿轮正反向功率、负速比、单步反转、离合滑磨、静止承载和差速器两侧等大反向功率。离合下游齿轮的折算端速为 v。传入冲量 p、折回输入侧的输出冲量 q 满足正驱 q = ηp，反拖 p = ηq。齿面耗散取 (p − q) 乘步首步末平均 v。一步内直接反向时令 q = p，允许该步低估损耗。[实施计划第 4 节](../../../docs/plan/进行中/动力系统-Bullet联合求解与动态拆装实施计划.md) 给出零速条件及核算范围。

## 迁入项目时的边界

- MM 保留内容包接线、驾驶逻辑、源特性、换挡、能量系统和控制分配。由 MM 将各部件翻译成端口与约束，普通轮子只登记关节和方向。当前 WheelDriverSubsystem 的滚动马达必须让出驱动权限。台架禁止同轴马达、弹簧及限位。正式制动须有独立、可辨识的有界行。悬挂和转向仍由原关节负责。
- `RearDrive` 直接注册 PhysicsTickListener 方便独立演示。游戏中沿用现有 PhysicsLevel 和 ObjectManager 的 Pre、Post。PhysicsLevel 当前在 Pre 事件后还会执行 PRE 队列和实体事件。建议先写命令，在所有任务完成后再校验拓扑并批量提交，在 Post 事件发布前收回结果。避免事件之后拆除的关节仍参与本步。不要重复调用 world.update。
- 真实游戏以世界和图代次管理注册表。安装、拆分、换挡和断裂在安全边界变更，按稳定轴身份迁移状态，重置受影响行的暖启动。活动传动连接的动态刚体需要在归岛阶段合并。遍历求解批时处理多图同岛、同批多岛和零刚体纯转子分量，不可跨岛直接写速度。当前台架只允许每个空间一张图、共用动态壳体、同一岛、至少一个轮端，驱动时强制唤醒。
- 台架限制 8 个端口、4 条独立行、固定速比、单位角因子。枚举小型活动集验证接口语义。量产需验证数值尺度、任意规模、多安装体、独立制动、损坏、睡眠、多个世界和跨平台二进制能力检查。转子只建轴向自旋。实车需分清壳体已含的惯量和转子自旋惯量，检验三维进动及轴向变化。尚未跑 Minecraft、越障或 CPU 成本回归。
