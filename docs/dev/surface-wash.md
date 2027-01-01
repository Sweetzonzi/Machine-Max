# 地表冲刷效果 API

[SurfaceWash](../../src/main/java/io/github/sweetzonzi/machine_max/client/render/SurfaceWash.java) 在客户端主线程查询地表并驱动 Spark 世界空间粒子。效果只读客户端世界，空气流向、航迹和粒子都不参与物理结算。共通代码通过客户端安装的回调交付参数，示例见 [LauncherEffects](../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/LauncherEffects.java) 和 [ClientSetup](../../src/main/java/io/github/sweetzonzi/machine_max/client/ClientSetup.java)。

## 选择入口

| 场景 | 调用 | 参数约定 |
| --- | --- | --- |
| 旋翼下洗 | `rotor.flow(level, hub, down, strength, radius)` | 取桨毂呈现坐标、吹风方向和桨盘半径，半径限制在 0 到 8 格 |
| 推进器工作 | `jet.flow(level, nozzle, exhaust, strength, 0)` | 排气方向指向受吹表面，通常与作用在机体上的推力反向 |
| 推进器点火 | `SurfaceWash.burst(level, origin, direction, strength)` | 固定在触发位置，沿排气方向吹扫五刻 |
| 火炮开火 | `SurfaceWash.blast(level, origin, direction, strength)` | 每批确认事件触发一次，冲刷从炮口向地面各方扩展五刻 |
| 装配体掠地 | `AssemblyEffects.submit(owner, position, velocity)` | 宿主提交用于粗筛的位置与世界速度。航迹和风声共用装配体物理几何 |
| 自管几何掠地 | `trail.flyby(level, origin, velocity, span)` | 传底面中心、世界速度（格每秒）及水平投影面积平方根（格）。仅有世界轴对齐盒时可用 `flyby(level, bounds, velocity)` |

坐标使用世界空间的 `Vec3`，方向传非零向量。持续源各自持有一个 `new SurfaceWash()`，在客户端世界刻或 `ClientTickEvent.Post` 的 `HIGHEST` 阶段提交。一个实例每刻只消费最后一份有效样本。漏报一刻会停喷，拆卸时可调用 `stop()`。已出生的粒子在世界中自然消散。

## 标定与采样

`strength` 在 0 到 1 之间，决定粒子大小、密度和最远 12 格的探测范围。推进器把实际推力与归一化负载换算为强度，点火冲量按一刻折算。火炮取确认批次首发的弹种和同步炮管状态，按相对炮口的单发总动能估算强度。10 千焦到 10 兆焦之间按对数增长，低端静默，高端饱和。炮口闪光开关独立控制光照。

持续气流与点火各用三条轮换外圈射线和一条轴线。炮口冲击先测下方地表高度，再从炮口向三个扇区分别探测，逐刻扩大半径并轮换方位。炮前最强，侧后方较弱，墙面能遮挡同方向的冲刷。车体后坐引起的接触扬尘独立计算。

## 装配体航迹

[AssemblyEffects](../../src/main/java/io/github/sweetzonzi/machine_max/client/render/AssemblyEffects.java) 按当前世界和宿主实例去重。载具在 `VehicleCore.preTick()` 更新形心与平均速度后提交，ARMS-Core 的机体及镜像在 `MechaPoseDelayTick` 推进呈现样本后提交。接入其他宿主时，用 `new AssemblyTopology<>(this, this::getRootSubPart)` 指定参考件，通过 `getAssemblyGeometry()` 返回 `topology.geometry()`，并在客户端维度刻末前提交运动。共通代码通过客户端回调交付运动。

宿主在所属维度的 `PhysicsSnapshotReadyEvent` 最高优先级监听器内调用 `getAssemblyGeometry().invalidatePhysics()`。客户端刻末，`AssemblyEffects` 只为通过筛选且结构有效的宿主读取 `getPhysicsGeometry()`，与观瞄共享最近一次成功快照。物理掉步时航迹可落后于模型，直到下次发布。缺件、换装或离场时断开历史。详见[装配体几何缓存](../plan/已实现/装配体-整体音效特效与几何缓存设计.md)。

水平速度系数在 22 到 80 格每秒之间从零线性升至一。将物理局部盒按参考根的完整朝向投影到水平面，取面积平方根为等效边长 `s`。纯偏航保持尺度不变，横滚可以改变投影。尺度系数为 `min(1, 1.3 × s / (s + 3))`。两项相乘决定探测距离、粒子大小和出生率。净空从物理世界盒底面中心向下量，0.4 格内抑制航迹，超过 1.2 格时仅随探测距离衰减。

水面抛洒飞沫、泡沫和薄雾，干燥的沙地等松散地表向两侧扬尘。接水浮箱、湿泥、硬质路面或淋雨地面不产生掠地尘带。同材质的连续地表沿前后两次采样点之间插值出生，跨岸、遇到遮挡或发生大幅跳跃时切断插值。

## 整体声音

每个活动宿主至多有一个随动风声源，取世界盒中心、世界速度和形状体积的立方根调节位置与音量。听者在粗筛点 32 格内且速度超过 16 格每秒时开启。相对听者高速通过 14 格内的最近点时播放一次掠过声，离开 20 格范围可再次触发。首次跟踪和瞬移不补播。两种声音都走中立生物音量通道，独立于粒子档位。

## 粒子预算

所有来源在镜头 64 格内按距离共享预算。全部粒子档每刻处理至多 16 个来源，减少档至多 6 个，最少档关闭。水面模板 `wash_spray`、`wash_foam`、`wash_mist` 和地表模板 `wash_dust` 通过 `v.mm_wash` 读取出生率倍率，瞬态冲击可超过 1。`v.mm_flyby` 在航迹模式下为 1，粒子沿局部 X 轴向两侧展开，局部正 Z 指向航向后方。
