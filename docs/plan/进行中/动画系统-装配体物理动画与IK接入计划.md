# 装配体物理动画与 IK 接入计划

**状态**　进行中。2026-12-20。MM 支持跨部件位置和位姿 IK，ARMS 普通腿与轮足常规型已接入战斗模式右臂跟瞄。已在服务端 GameTest 检查关节指令和任务释放，实机受击、换装与多机负载待验证。

**首个交付场景**　常规型进入战斗模式后低持枪，腰射和精瞄时右臂沿主武器的执行指向举枪，在关节可达范围内保持屈肘。躯干和右臂同步播放动作，IK 只修正右肩和右肘。跟瞄时打偏前臂，刚体可以让位，随后由电机和弹簧带回。退回低持枪或退出战斗模式时，手臂平滑回到当前播放进度对应的动作。

## 1. 联动部件的动画约定

首版要求参与同一联动动作的 Part 选用**同一动画集、同一片段**，同步播放相位、速度及混合权重，包括进出场过渡。此项由内容作者和动作编排保证。MM 不比较资源 ID、播放时间或控制器对象，也不因动画不同拒绝装配。未参与联动的 Part 可独立播放自己的动作。

每个 Part 保有自己的 `AnimController`、`ModelPose` 和模型倍率。每个物理子步，各 Part 独立混合一次，按自身的骨骼范围提供局部关节目标。即使共用一份整机模型，也无须共用运行时姿态或合并骨名表。

以常规型左臂为例，胸部和手臂共同播放包含 `LeftArm` 和 `LeftForeArm` 的动作。两个关节各自读取所属部件的一段骨骼链。

| 物理关节 | 读取哪个 Part 的姿态 | 取样范围，含两端 | 逻辑骨架中承载该入关节的节点 |
|---|---|---|---|
| 左肩 | 躯干的胸部 | `ARMS_Chest` 到 `LeftArm` 上的 `left_shoulder_socket` | 左臂的 `upper_arm` |
| 左肘 | 左臂的上臂 | `ARMS_LeftUpperArm` 到 `LeftForeArm` 上的 `left_elbow_socket` | 左臂的 `forearm` |

肩部运动由上臂刚体传给前臂。固定肘轨道、只改变肩轨道时，肘的局部动画目标应保持不变。若只有左臂播放挥拳，躯干里的肩驱动就读不到这次挥拳的肩轨道。因此挥拳动作需要同时发给躯干和左臂。

ARMS 的 [MechaPlayAnimAction](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/control/presentation/MechaPlayAnimAction.java) 对每个目标分别创建动画实例。[MultiAnimStateMachine.findAnimation](../../../../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/animation/state/MultiAnimStateMachine.kt) 按目标自己的动画集、宿主回退集、内置集依次选取整条片段。不同动画集里的同名片段可以包含不同动作。命中一个片段后，缺少的骨骼轨道不会从下一套动画集拼入。

**后续独立议题**　跨 Part 分发局部动作、按骨骼分支指定作用范围、跨动画集的局部覆盖和遮罩。首版保留现有播放接口。这些扩展应落实在形成基础姿态的输入端。

## 2. 谁提供姿态，谁执行目标

```text
躯干 Part 的 ModelPose   左臂 Part 的 ModelPose   其它有任务的 Part
         │  肩                 │  肘                    │
         └───────────────┬─────┴────────────────────────┘
                         ↓
           MM 按驱动端的局部挂点采样关节量
                         ↓
          SkeletonInstance.basePose  本步基础姿态
                         ↓
          Spark 求解 IK  ←  宿主提交末端目标和权重
                         ↓
          SkeletonInstance.pose      本步最终姿态
                         ↓
           JointDriver 逐轴读取、限位、执行或释放
                         ↓
             ARMS 预测支撑 → Bullet 求解 → 刚体实际姿态
```

| 所有者 | 负责的工作 |
|---|---|
| Part | 运行本部件的动画层并混合局部变换。装饰骨、手腕动画等留在模型中 |
| MM 装配体 | 从实际连接建立骨架，汇总各 Part 的局部关节量，维护绑定和本步有效轴，提供逐关节的最终目标 |
| Spark-Core | 维护逻辑骨架、正向运动学（FK）、约束、权重、迭代预算和跨步修正。接收局部关节量和末端任务 |
| ARMS-Core 或 MM 任务发起者 | 选择可参与的最高关节、末端点、参照系、跟踪对象、权重和优先级。手臂指向、落脚、持枪瞄准等语义由各自的调用方解释 |
| [JointDriverSubsystem](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointDriverSubsystem.java) | 读取当前关节目标并管理 Bullet 驱动。负责接管和释放、驱动力、速度、刚度、阻尼及电机状态，不承担链搜索和求解器选择 |

**读取规则**　有装配体任务的关节，从本步最终姿态取目标。该姿态中的基础量来自驱动端 Part。装配体没有绑定任务或关节不在参与范围时，沿用直接读取 Part 的路径。两条路径共用同一套局部采样和应用逻辑。每个关节每步只采样一次、只提交一份最终目标。无需把解写回各 Part 的 `ModelPose`，渲染随实际刚体运动。

## 3. 绑定逻辑骨架

[IPartAssembly](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/assembly/IPartAssembly.java) 的两种宿主都有 [SubsystemController](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/SubsystemController.java)。控制器通过 `ik()` 按需创建 [AssemblyIK](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/AssemblyIK.java)，使用 Spark 的 [Skeleton](../../../../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/animation/skeleton/Skeleton.kt) 和 [SkeletonInstance](../../../../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/animation/skeleton/SkeletonInstance.kt)。无任务的装配体不分配骨架。调用方用 `bindPosition(root, end, tip)` 指定最高驱动连接点、末端 SubPart 和相对其质心的局部点。`bindPose(root, end, tip, orientation)` 还接收相对末端刚体的局部四元数，可以提交纯旋转或位置与旋转组合目标。位姿链的 `tip` 传空时取末关节子侧枢轴，末关节旋转只改变该挂点的朝向。绑定失败返回空值。任务组合稳定时复用骨架和工作区。

1. **从连接关系取节点和边。** 节点对应实际 SubPart，边来自同装配内已配对并装入物理空间的 connector 和 `New6Dof`。同时包含 Part 内部和跨 Part 的连接。只看 Part 级图会漏掉肘、膝。运行时按对象身份定位，同名骨骼和左右变体可以并存。
2. **任务只指明范围和末端。** 从最高参与的驱动连接点到末端 SubPart 自动寻找唯一路径。以肩为界时，胸是只读参照，上臂是 `rig.bind(anchor, upperArmIndex, positionOnly)` 的根。`bindPosition` 传 `true`，`bindPose` 传 `false`。手臂的肘由路径自动包含。内容作者无需逐节列链或指定算法。
3. **只开放可驱动的轴。** IK 只能修改有效 `joint_driver` 的 `axes` 中允许参与求解的轴，受安装限位约束。参与权重为零时保留本步动画。固定连接保留安装变换，锁定轴保留锁定值。路径中仅知道当前姿态的轴可以只读参与 FK。遇到无明确姿态来源、多个控制器争用、含闭环的歧义路径时停用受影响的任务，保留正常动画。
4. **独立分支可以同时工作。** 固定底座上的两条机械臂可以共享只读祖先。互不相连的树各自绑定。按稳定的业务优先级提交任务，若一项会改动另一项依赖的祖先，检查 `CONFLICT` 并保留先提交任务的结果。不要依赖集合遍历顺序。首版只允许一个任务控制腰部。
5. **末端点必须有实际来源。** 常规型的 `LeftHandLocator` 是骨名。绑定时把该骨的枢轴换算到前臂刚体质心系，作为固定手部测量点 `hand`。手腕保留视觉动画。使用模型 locator 的任务应先用 [SubPart.hasLocator](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/SubPart.java) 校验，缺名时禁用绑定并指出缺失项，避免把单位变换误当末端点。

## 4. 物理子步的读写顺序

[VehicleCore.prePhysicsTick](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/VehicleCore.java) 与 [ArmsCore.prePhysicsTick](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/ArmsCore.java) 都在部件混合结束后应用关节目标。ARMS 在 `AssemblyIK.sample()` 后提交跟瞄与落脚任务，统一调用 `rig.solve()` 和 `SubsystemController.applyAnimationTargets()`。不需要在采样后读取基础姿态的调用方可用 `SubsystemController.postAnimationPhysicsTick()` 完成采样、求解和应用。沿用宿主现有的加载、入场、销毁和权威端条件。服务端在现有物理线程上完成整条链的求解。ARMS 客户端仅消费同步来的身体位姿并运行表现层动画。

物理线程在 `SubsystemController.prePhysicsTick()` 开始清理上步残留，在部件动画混合前调用 `Chain.requestPose()` 声明挂点或用 `Chain.submit(IKTarget)` 提前提交已知目标。目标位置使用最高驱动端的刚体局部坐标，向量在本步求解结束前保持不变。只提交本步有效的任务。宿主在 `Chain.isValid()` 为假时重新查找末端与绑定。

| 次序 | 操作 | 时序要求 |
|---|---|---|
| 1 | 宿主准备任务意图 | 在 [AbstractPart.onPrePhysicsTick](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/AbstractPart.java) 执行前，为涉及的动画体申请 `requireFullPose`，保证本步采样不被视觉 LOD 跳过。所有使用者都退出后才能恢复该动画体的 LOD 策略 |
| 2 | 所有 Part 各自推进并混合动画 | 读取 `getPhysicsLocalTransform`，不读渲染插值，不额外调用 `physTick()` |
| 3 | 装配体调用 `rig.beginStep()` 并准备基础姿态 | 写入同一子步的关节量、变换贡献及关节权重。每个显式轴节点写完 `basePose.coordinates(i)` 后调用 `basePose.compose(i)` |
| 4 | 确定目标，依次 `submit`，统一 `solve` | 只在目标依赖本步基础末端位置时提前执行 `basePose.fk()`。用胸、腹等近处参照系计算目标，大世界坐标用双精度先相减再转局部系。所有任务按同一份基础姿态求值 |
| 5 | 驱动器读取最终坐标和本步有效轴 | 同一轴的最终值只写一次。沿用 `applyTarget` 的限位逻辑，将一致的数值写入 [AdvancedConnector.animationTarget](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/connector/AdvancedConnector.java)、启用的弹簧平衡点及伺服目标 |
| 6 | 宿主消费指令，物理世界步进 | ARMS 在驱动写入后调用 [MechaControl.updateRootConstraint](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/control/MechaControl.java) 预测支撑。物理步进后读取实际刚体，客户端沿用宿主的位姿同步 |

装配体上一次求解的 `pose` 可能还留在工作区。驱动器只能消费与当前子步、当前关节实例匹配的结果。整个装配体或某条链跳过求解时，也要使上一子步的贡献失效。对暂停后恢复、传送和切换对象的任务调用 `chain.clearHistory()`。

### 4.1 采样与坐标

[JointPose](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointPose.java) 负责在 Bullet 轴号和骨架坐标槽之间换算。复用 [JointTargetSampler](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointTargetSampler.java) 的 `locatorBoneChain`、`animatedLocator`、`sample` 和 `servoTarget`。从驱动侧 locator 沿父链取到本 SubPart 的 `start_bone`，含两端。沿用现有的空起始骨、无效父链、倍率和质心规则。挂点和旋转约定见 [JointDriver 多级关节采样备忘](../进行中/动画系统-JointDriver多级关节采样备忘.md)。

把本步动画采样出的指令按 Bullet 的六轴坐标填入基础姿态，平移为米、旋转为弧度。对于有动画贡献的轴，不用受力后的实际关节角覆盖动画。父侧是刚体 A、子侧是 B 时，直接从 `New6Dof.getFrameTransform` 取 A、B 两端安装帧。[AbstractConnector.attachJoint](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/connector/AbstractConnector.java) 已完成安装轴换基。以 XYZ 关节为例，`q` 依次对应 X、Y、Z、XR、YR、ZR。

```text
G_B = G_A · frameA · T(q0, q1, q2) · Rz(−q5) · Ry(−q4) · Rx(−q3) · inverse(frameB)
```

- [SkeletonPose.compose](../../../../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/animation/skeleton/SkeletonPose.kt) 按声明顺序右乘旋转。按驱动生效时的旋转顺序倒排，旋转轴取负。XYZ 对应 `−Z、−Y、−X`，坐标槽映射到 Bullet 的 `5、4、3`。平移沿父安装帧的正向 X、Y、Z。保持每个坐标槽与 Bullet 轴号的显式映射，不能依赖配置表遍历顺序。
- 接管首步用驱动器将采用的旋转顺序。纯平动驱动沿用安装顺序。直接读关节实际限位，YR 的方向处理已经在安装时完成。下限大于上限表示自由轴，映射为无界。基础量和输出均使用同一套限位。写回使用 `pose.coordinates(i)`，无需再次分解欧拉角。
- 首批可写链沿 A → B 绑定。反向经过关节需要交换安装帧并对整个相对变换求逆，参考 [JointTargetPose.compose](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/control/JointTargetPose.java)。平移与旋转同时存在时，求逆会改变两者的顺序。首版对不支持的反向可写路径给出明确诊断。

### 4.2 权重与接管

| 决定的问题 | 数据来源 | 零值的含义 |
|---|---|---|
| 片段有没有提供局部变换 | 采样范围中有效片段的 `OAnimation.hasTransform(boneName)`，保留 `hasDriveTarget` 的播放窗口 | 没有动画贡献。只含 `ik_weight` 的条目不能触发接管 |
| 某个关节能否参与 IK | 驱动端 `animController.ikWeight(locator.getBone().getName())`，含模型默认值和本步动画权重 | IK 不能改动该关节，已有动画继续生效 |
| 本步追踪目标的程度 | 宿主给 `IKTarget` 的位置与朝向权重。可读取指定动画体的 `getScalars().curve(name, 0f)`，限在 0 到 1 | 对应目标分量不参与。两个分量都为零时可省略该任务 |

同一动作若在多个 Part 中播放，一条目标曲线只指定一个读取源。举例来说，落脚曲线可以从腿部读取一次，抬脚时接近 0，着地时接近 1。肩和肘的关节参与权重分别来自躯干的 `LeftArm` 和手臂的 `LeftForeArm`。关节权重不改变执行器刚度。

对每个驱动器，将采样范围内的实际变换贡献展开到其配置轴。Spark 的 `contributedAxes(i)` 使用平移位 0～2、旋转位 3～5，按物理分量取位。装配体在交给驱动器前完成两者的合并。

```text
本步接管轴 = 可用的配置轴 ∩ (动画贡献轴 ∪ IK 贡献轴)
```

- 同时有两种贡献的轴读取已混合的最终坐标。只含动画的轴读取本步动画坐标。到达目标、数值未变的轴也可能有 IK 贡献，不能用 `isChanged` 决定是否接管。
- 纯 IK 任务没有变换轨道时，在本次接管开始时记录一次合法的实际关节姿态，作为基础值保持到片段接手或任务结束。这样受到冲击时，偏转不会逐步累积进跟踪目标。无法取得合法的基础量时跳过该任务。
- 失去 IK 贡献且动画有效时，当步跟随动画。两种贡献都消失时，按轴清空 `animationTarget`、恢复连接点弹簧预设和接管前的电机参数，最后一轴退出时恢复旋转顺序。关节被换装时，旧实例的状态不能写到新实例上。

### 4.3 预算和失效

由 Spark 自动选择求解器，按链热启动。多轴旋转链追位置时通常走阻尼最小二乘（DLS），默认冷启动最多 6 轮，采用历史修正时最多 2 轮。显式弯曲参考点、介于 0 和 1 之间的关节权重、纯朝向及可动滑轨会影响求解路径。渐入渐出优先调整目标权重。确需限量时用 `iterationBudget` 指定正整数，它控制每链迭代次数，无法保证整个物理步的墙钟耗时。

`ITERATION_LIMIT` 或 `STALLED` 时消费本步最优合法姿态。下一子步重新读取动画和目标，允许求解器评估历史修正。冲突、无自由度和无效输入的任务没有写入权。其它成功任务的贡献要保留。

结构变化时只发布失效信息，物理线程确认实际连接就绪后重建受影响的绑定。成员转移、断开重接、变体或模型换代、关节实例、安装帧、有效轴序及限位变化都需要复核。停用和损坏遵循驱动器的 `isActive()` 与宿主的有效性条件。无任务时不进行装配体 FK，不扫描整车的骨骼。

### 4.4 ARMS 首例 · 战斗模式右臂跟随瞄准意图点

[普通腿](../../../../ARMS-Core/src/main/resources/spark_modules/arms_core.builtin/arms_core/arms_frames/regular.json) 和 [轮足](../../../../ARMS-Core/src/main/resources/spark_modules/arms_core.builtin/arms_core/arms_frames/regular_wheel.json) 都以 [ArmsFrame.AimArm](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/part/ArmsFrame.java) 声明任务。未声明 `aim_arm` 的素体不创建跟瞄控制器。

```json
{
  "aim_arm": {
    "sub_part": "chest",
    "connector": "right_shoulder_socket",
    "hand_bone": "RightHandLocator",
    "muzzle_locator": "shotgun_aim",
    "reach": 0.9
  }
}
```

`sub_part` 和 `connector` 在核心 Part 上寻址，必须是装配图中已连接的高级连接点。[ArmAim](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/control/ArmAim.java) 在对侧 Part 的各 SubPart 中寻找唯一持有 `hand_bone` 的刚体。缺失或重名时停用该任务并给出提示。`muzzle_locator` 必须在手骨所属刚体上存在。`reach` 范围为 (0, 1]，缺省 0.9。有炮口时按该比例和两段臂长计算偏好的屈肘角。省略炮口时只跟踪手点，以该比例限制手点到肩的最大距离。

**输入。** 跟瞄要求 [ArmsCore#getOperatorMode](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/ArmsCore.java) 为 `OperatorMode.COMBAT`，并且持枪姿态为腰射或精瞄。三维 `lookWorld` 由 [MechaInputPayload](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/network/payload/MechaInputPayload.java) 经 [MechaInputHandler](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/MechaInputHandler.java) 校验控制权并写入 [输入快照](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/control/MechaConditionSnapshot.java)。右键精瞄控制镜头与交互，服务端通过 `BIT_AIM` 判定精瞄姿态。`facingWorld` 只有水平方向，其他视角也可能填入该字段。自由回望的 `glanceWorld` 只影响头部。

**瞄准点。** [MechaPicker](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/client/camera/MechaPicker.java) 已将第三人称相机的观察点换算成从玩家眼位出发的方向。上行包只带方向，命中距离留在客户端。战斗模式下，服务端主线程每游戏刻从有效控制者眼位沿上行的 `lookWorld` 经 [ArmAim.aimPoint](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/control/ArmAim.java) 查询一次：先以方块轮廓截断，再取沿途更近的可选实体；样例取首个命中位置为世界点 `T`，射线在 64 格内落空就用远端点。中枢的武器信号源用同一方法求 `AimInputSignal.aimPoint`。物理子步在 MM 处理完主武器指令后读取 `WeaponControllerSubsystem#getTargetPosition`，让右臂跟随控制器采纳的锁定目标和火控修正。缺少本臂主武器指令时回退到手瞄点。目标对象仅在主线程读取。联机时服务端取样与客户端准星圆环可能有时间差。

**炮口与屈肘。** [ArmAimPose](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/control/ArmAimPose.java) 在胸部质心系求解，`bindPose` 的位置取肘枢轴，朝向取前臂上的 `shotgun_aim`。其局部 −Z 沿肘到手的方向，位置与发射器使用的 `shotgun` 重合。手骨枢轴用于测量前臂长度。根据 `reach` 和余弦定理计算偏好的屈肘角，固定此角时整臂绕肩转动。炮口射线与以肩为球心、肩到目标距离为半径的球相交，把交点转到目标点即可同时得到肘的位置与炮口朝向。肩后摆受限时减小屈肘角，无法配出肘点时只提交旋转。

验收从肩肘驱动目标还原炮口位置与肘到手的世界方向，测量它同炮口到目标向量的夹角。发射器修正、控制器瞄准容差、锁定点与射击行为独立于手臂姿态任务。

腰射或精瞄时 IK 权重用 0.12 秒从 0 渐入到 1，退回低持枪或退出战斗时保持最后一个有效目标点并用 0.12 秒渐出到 0，期间动画持续推进。方向无效、目标与肩重合、死亡、失去控制权、中枢停用或断臂时立即跳过任务，清理目标和求解历史。

## 5. 实施与验收

### 5.1 依赖与源码入口

跨仓链接按三个仓库位于同一父目录编写。MM 的 [SubsystemKinds](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/attr/SubsystemKinds.java) 已注册 `joint_driver`。跨仓联调需要包含 `AssemblyIK.bindPose` 的 Machine-Max 源码或对应构建产物。版本坐标见 [Machine-Max 配置](../../../gradle.properties) 与 [ARMS-Core 配置](../../../../ARMS-Core/gradle.properties)。

源码联调时，MM 根目录使用 `-PmmUseUpstreamSources=true`，ARMS 根目录使用 `-ParmsUseUpstreamSources=true`。可用以下命令核实编译类路径中的 `project :Spark-Core`。

```powershell
# Machine-Max
.\gradlew.bat --offline -PmmUseUpstreamSources=true dependencyInsight --configuration compileClasspath --dependency spark-core-neoforge

# ARMS-Core
.\gradlew.bat --offline -ParmsUseUpstreamSources=true :dependencyInsight --configuration compileClasspath --dependency spark-core-neoforge :Machine-Max:dependencyInsight --configuration compileClasspath --dependency spark-core-neoforge
```

### 5.2 分批交付

[JointPoseTest](../../../src/test/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointPoseTest.java) 覆盖六种轴序、预旋转、平移、锁定轴和自由轴。[RegularFrameGameTest](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/gametest/RegularFrameGameTest.java) 的 `rightArmFollowsAimInCombat` 与 `wheelArmAimsAtNearBlock` 用战斗模式、玩家眼位和关节指令核对近远目标的炮轴指向和屈肘角、右肩与右肘接管、非参与关节和退出过渡，`positionTasksReleaseIndependently` 检查无动画时双臂独立接管、逐侧退出及预设恢复。下表包含后续实机验收目标。

| 批次 | 工作 | 可观察的验收结果 |
|---|---|---|
| 1 · MM 目标采样与执行 | 将 [JointDriverSubsystem](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointDriverSubsystem.java) 中与挂点和片段有关的采样逻辑放到可独立调用的位置，保留现有逐轴执行和释放入口 | 无 IK 的同一输入产生相同目标。仅有标量轨道不接管，单次片段结束会释放，保持末帧按权重工作。车门、滑轨和纯弹簧均可直接使用 |
| 2 · MM 装配体骨架 | 从两端安装帧和实际驱动轴建立绑定，接入 `postAnimationPhysicsTick()`。用固定底座和两个关节构造测试装置 | 六种旋转顺序、非零预旋转、不同倍率、平移和锁定轴的 FK 可与 Bullet 对照。独立分支能同时工作，争用同一关节时按确定顺序处理。没有目标时不残留上步贡献 |
| 3 · ARMS 战斗模式右臂跟随瞄准意图 | 从[常规型装配](../../../../ARMS-Core/src/main/resources/spark_modules/arms_core.builtin/arms_core/arms_frames/regular.json)解析躯干、上臂和前臂。腰射或精瞄时左右扫动、俯仰、切换近墙和远景、锁定移动目标并清锁，最后退出战斗 | 由肩肘指令还原炮口位置与轴线，检查近处视差、远处指向及屈肘姿态。右肩右肘共同工作，肘局部角不重复叠加肩角。IK 不写腰和左臂。受击能偏转并回正，退出后接回本步动画，停用后恢复预设 |
| 4 · 生命周期和开销 | 测试断臂、重新安装、切换目标、传送、资源重载、低 LOD 和混装 | 不向失效关节写值，不沿用另一条手臂的历史。未参与联动的部件能播放独立片段。对比无任务、单臂、双臂与多装配体的物理步耗时和分配量 |

单测用可独立构造的几何和动画片段，覆盖采样边界、轴映射、接管与释放。不要把某个内容包的固定角度、资源数量或特定题材写成通用算法的断言。复用 [JointTargetSamplerTest](../../../src/test/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointTargetSamplerTest.java)、[JointDriverDoorGameTest](../../../src/main/java/io/github/sweetzonzi/machine_max/common/gametest/JointDriverDoorGameTest.java) 和 [RegularFrameGameTest](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/gametest/RegularFrameGameTest.java) 的验证入口。

实机记录同一时间基准下的请求目标、权重混合后的目标、最终关节指令 FK 和求解后的刚体末端。前两项之差反映动作混合，中间两项之差反映几何和预算，后两项之差反映跟踪延迟、力矩限制与接触。单独统计动画采样、IK、JNI 写入、地形查询和 Bullet 步进的耗时。

### 5.3 离线依据与后续任务

离线坐标台架用 `bullet_dp` 23.1.0 对照 MM 采样、Spark FK 和 ARMS 的双向姿态还原。每种旋转顺序各测一组带预旋转、平移及多轴旋转的安装帧，矩阵元素最大差约为 `3 × 10⁻⁷`。这项检查只验证坐标换算。

在[常规型模型](../../../../ARMS-Core/src/main/resources/spark_modules/arms_core.builtin/arms_core/models/part/regular.json)的 [run 片段](../../../../ARMS-Core/src/main/resources/spark_modules/arms_core.builtin/arms_core/animations/part/regular/walk.animation.json)上，以 0.7 倍率取含首尾的 17 个关键时间，分别测试左右手、普通腿和轮腿。固定上游参照，以 `LeftHandLocator` 或 `RightHandLocator` 骨枢轴为手部测量点，目标向参照系 −Z 移 50 mm，鞋底盒底面中心和轮轴中心向 +Y 移 50 mm。102 个单链样本在默认预算首步均进入 1 mm 位置容差。限制每步一轮、保持同一目标四步后也均进入容差。这组数据用于选择首版预算，不覆盖实际碰撞、动态跟踪、混合切换或游戏帧耗。预算细节和持续追踪试验见 [Spark-Core 逻辑骨架与 IK 计划](../../../../Spark-Core/docs/plan/已实现/skeleton_ik_plan.md)。

左臂指向测试比较了三种伸臂比例。取同一组 `run` 关键时间，以胸部局部 −Z 为正前方，偏航和俯仰各取 −30°、0°、30°，每个比例共 153 组。每组清空历史，以完整位置权重追踪肩前的固定目标，后续步保持基础姿态和目标，使用默认预算。按关节指令还原手部位置，统计误差在 1 mm 以内的组数。

| 肩到目标的距离 / 臂长 | 第 1 步 | 第 2 步 | 第 4 步 |
|---|---:|---:|---:|
| 80% | 144 | 153 | 153 |
| 90% | 137 | 153 | 153 |
| 100% | 59 | 134 | 153 |

样例取 90%，常规型在 0.7 倍率下约为 0.50 m。需要让肘部多弯一些时可试用 80%。表中结果只反映静态目标的几何求解，受击回正、连续扫动和退出过渡需实机验证。

以下任务需要结合刚体的实际响应验收。

- **持枪瞄准。** 常规型的 `AllGun` 和 `RightHandLocator` 位于前臂的不同分支。[LauncherSubsystem](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/LauncherSubsystem.java) 从刚体静态挂点的局部 −Z 取发射方向。以肘点和枪口朝向描述持枪任务，另用运动中的实际枪口验证瞄准和发射。
- **落脚和轮足。** 普通腿的脚踝只有视觉动画。[LocomotionAssembly](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/control/LocomotionAssembly.java) 按小腿碰撞几何最低点预测站高。上述样本中抬高鞋底中心 50 mm，两个碰撞盒的最低点高度变化范围为 8.84～76.88 mm。[MechaCharacter](../../../../ARMS-Core/src/main/java/io/github/sweetzonzi/arms_core/common/control/MechaCharacter.java) 在驱动写入后才查询整机地面。逐脚落点需要独立取样，跟踪支撑相的接触点，并协调双腿共同升降与根约束的站高补偿。轮腿以轮心和半径描述支撑，保留车轮自转及实际接触牵引。
