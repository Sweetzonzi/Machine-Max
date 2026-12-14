# 动画系统-JointDriver 多级关节采样备忘

> **状态**　进行中。2026-12-15，Machine-Max 已按驱动端骨骼范围采样，统一三轴转角约定，四款民用车的十扇 Y 轴车门已通过开位目标测试。ARMS 完整骨架已在隔离工程验证，正式包等待接入含修正的 MM 制品。

**预期行为**　髋关节带动大腿刚体转动时，膝关节只需执行相对大腿的屈伸。固定膝动画、单独改变髋动画，膝关节的局部马达目标应保持不变。肩与肘、腰与颈也有相同的采样边界。

## 复现与实测

ARMS-Core 的 `arms_core:regular` 和 `arms_core:regular_wheel` 共用模型与动画集。左髋的驱动器位于腹部，左膝的驱动器位于大腿。完整骨架的普通腿分支如下，轮足对应 `LeftLowerLegArmor` 和 `left_wheel_knee_socket`。

```text
LeftLeg                       髋动画骨，含 left_hip_socket
└─ ARMS_LeftThigh             大腿 start_bone，含 left_hip_plug
   └─ LeftLowerLeg            膝动画骨，含 left_knee_socket
      └─ ARMS_LeftShin        小腿 start_bone，含 left_knee_plug
```

在服务端物理线程将 `run` 固定在 `t = 0`，混合权重 1，变体 `scale = 0.7`。读取 Spark 物理姿态，左髋局部 X 转角为 **+32.5°**，左膝为 **−12.5°**。执行 `JointDriverSubsystem.onPostAnimationPhysicsTick()` 后，读取 `joint.get(MotorParam.ServoTarget, 3)` 并将弧度转为度。下表记录 XR 马达指令，刚体的实际跟踪角未参与测量。

| 大腿起始骨的父级 | 普通腿左膝 | 轮足左膝 |
| --- | ---: | ---: |
| `LeftLeg`，完整动画父链 | +18.04° | +18.04° |
| `MRoot`，隔离髋动画 | −11.29° | −11.29° |
| `LeftLeg`，完整父链，按驱动端范围采样并独立计算旋转 | −12.50° | −12.50° |

前两行使用从模型根采样的 MM 1.0.1 制品，第三行使用本次源码构建。三行的模型倍率、动画与连接器定义相同。

## 采样边界与倍率

[JointDriverSubsystem](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointDriverSubsystem.java) 对同一段骨骼链判断动画贡献和采样姿态。[JointTargetSampler](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointTargetSampler.java) 从 socket 所在骨向上取到驱动端 `start_bone`，含两端。空起始骨覆盖整模，指定起始骨不在父链上时释放驱动。髋关节通过大腿刚体传递运动，膝驱动只读取大腿范围内的局部增量。仅有髋轨道时，膝驱动恢复接管前的马达状态。

[SubPartAttr.addLocator](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/SubPartAttr.java) 与物理采样共用起始骨坐标约定。对每根骨，挂点绕枢轴依次缩放、旋转、平移，方向单独累乘旋转四元数。模型倍率只乘一次位置，最后用实际尺寸的质心逆变换进入刚体局部空间。对含 `0.7` 倍缩放的矩阵直接调用 `getNormalizedRotation` 会把缩放混进角度，解释了隔离髋部后的 1.21° 残差。不能靠补偿曲线消除此误差。

## 编辑器、文件和关节各自的角度

Blockbench 的 Bedrock 骨骼预览和 Bullet 刚体都按右手定则旋转。绕 +Y 转 +90° 会把 +Z 转到 +X。`ZYX` 指欧拉角的合成顺序。对列向量，`Rz · Ry · Rx` 中最右侧的 `Rx` 先作用。以下各层的数值可以不同。

1. **编辑器与文件**。Blockbench `8fe8d9d9` 的 `js/outliner/types/group.js` 使用 `THREE.Object3D`，`js/io/format.ts` 默认 `ZYX`。`js/animations/timeline_animators.js` 将关键帧角度按原符号叠到骨骼。`js/animations/keyframe.js` 的 `compileBedrockKeyframe` 导出旋转 `(-x, -y, z)`。Spark 的 `OBoneAnimation.getAnimRotAt` 对 X、Y 再取一次负，`BonePose` 按 `rotateZYX` 合成，恢复编辑器角度。
2. **安装坐标与关节坐标**。[AbstractConnector.attachJoint](../../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/connector/AbstractConnector.java) 在 A、B 两端的安装朝向上都右乘 `Ry(π)`。换基使 X、Z 基轴反向，保留 Y 基轴。`JointTargetSampler.sample` 先把挂点的相对旋转换入该关节帧，再按关节指定的旋转顺序分解。
3. **刚体姿态与马达读数**。Libbulletjme `78b76008` 的 `btGeneric6DofSpring2Constraint.cpp` 取两端世界关节帧的相对旋转 `A⁻¹B`。`btGetMatrixElem(m, i)` 访问 `m[i % 3][i / 3]`。以 XYZ 关节为例，`matrixToEulerXYZ` 取 `asin(m[2][0])`，纯 `Ry(+30°)` 得到 −30°。MM 的 `servoTarget` 对 `sample` 分解出的三个转角统一取负。平移沿用关节帧分量。多轴运动须先换基、再按指定顺序分解，不能直接对文件欧拉角套单轴规则。

对齐的单轴铰链上，X、Z 的两次反号相抵，Y 只有关节读数的一次反号。这解释了 `adjustJoint` 为何只对旋转限位中的 `yr` 使用 `[-hi, -lo]`，并取负平衡角。`getPivotRotation` 把 Bullet 读数转为度。`applyServoTarget` 将目标钳在实际关节限位内。

| 对齐的 Y 轴铰链 | Blockbench 编辑器 | Bedrock 动画 JSON | Spark 局部角 | Bullet 伺服目标 | 期望 B 相对 A 转角 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 正向测试 | +30° | −30° | +30° | −30° | +30° |
| Van 左前门 | −80° | +80° | −80° | +80° | −80° |
| Van 右前门 | +80° | −80° | +80° | −80° | +80° |

## 偏航台架对照

常规型测试片段的 Bedrock Y 为 +30°，Spark 局部角为 −30°。髋部限位 ±65°，两个方向均可达。肩部含 −18° 的 Z 预旋转，三个角轴共同驱动。隔离工程取出常规型关节帧、限位、初始朝向与目标，在 Bullet 双刚体台架固定 A，关闭重力和互撞，按 0.01 s 步长运行 200 步，以 B 的四元数与动画期望朝向求最短角差。

| 部位 | 三轴统一取负的 XR / YR / ZR 目标（度） | 三轴统一取负的姿态误差 | 仅 XR、ZR 取负的姿态误差 |
| --- | --- | ---: | ---: |
| 左髋 | 0 / +30 / 0 | < 0.00001° | 60.00° |
| 左肩 | −10.11577 / +28.39375 / +2.56533 | < 0.00001° | 56.79° |

## 验证与下游接入

- [JointTargetSamplerTest](../../../src/test/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointTargetSamplerTest.java) 覆盖正负髋角、三种倍率 `0.7 / 1 / 1.5`、空起始骨、带朝向的质心、预旋转、平移行程与骨骼缩放。`./gradlew --offline probeTest --tests '*JointDriverServoProbe'` 在原生 Bullet 上核对马达读数与刚体偏航的符号。
- [JointDriverDoorGameTest](../../../src/main/java/io/github/sweetzonzi/machine_max/common/gametest/JointDriverDoorGameTest.java) 装配 Santana、Van、Kluo 和 Wine Fox，检查十扇门的开门片段能使伺服目标落在非零开位限位。此项测量不覆盖锁扣释放和受力后的实际行程。
- ARMS 的 `RegularFrameGameTest.sampleKnee` 在隔离副本使用完整 Blockbench 父链。`run` 和 `walk` 各按 `t = i × 动画长度 / 48` 采样，`i` 取 0 到 47。普通腿与轮足的 XR 目标相对 Spark 左膝局部角的最大误差分别为 `run` 0.00000684° 以内、`walk` 0.00000342° 以内。膝部单次片段结束时髋部权重保持 1，膝马达和伺服都恢复为关闭，目标恢复为测试预设的 0.14 rad。此项测量只验证指令，实机步态受负载、力矩与速度上限影响。
- 正式接入时让 ARMS 使用包含采样修正的 MM 制品。`tools/prepare_regular_model.py` 应保留 `ARMS_Chest`、左右 `ARMS_*UpperArm`、左右 `ARMS_*Thigh` 的原始父级，`regular_torso.json` 的 `abdomen.end_bones` 排除两侧大腿，`chest.end_bones` 排除两侧上臂。将 `RegularFrameGameTest.checkKnee` 的首帧容差收紧至 0.001°，再检查游戏内动作。

## 内容包迁移

MM 统一跟随编辑器姿态。曾为抵消 YR 反向而反做动画的包，需要在 Blockbench 中把开门动作调到实际希望的方向，再导出动画。以 Van 为例，[左前门限位](../../../src/main/resources/spark_modules/Machine-Max_Civilian/machine_max/connectors/van/van_left_front_door_axis_hull.json) 为 `[-80°, 0°]`，[开门片段](../../../src/main/resources/spark_modules/Machine-Max_Civilian/machine_max/animations/part/van/van.animation.json) 的 `LeftFrontDoorHinge` 在文件里应写 `[0, 80, 0]`。若写 `[0, -80, 0]`，马达目标会被 `[0°, 80°]` 钳到闭位。已按编辑器正确方向制作的片段无需加工。倾斜轴或多轴机构应按最终姿态核对，避免批量翻转所有 Y 通道。
