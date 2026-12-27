# 多武器指向环 HUD

> **状态**　MM 1.0.10 的默认准星。普通座椅与实体视点的实机覆盖范围见文末。

`client/render/gui/hud/SightHud.java#render` 在 `sight_hud` 层绘制操作者的期望目标大环和各受控发射管的指向小环。实体相机、固定炮镜和座椅第三人称观察均适用。普通座椅第一人称采用原版界面。隐藏 GUI、离座、座椅停用或宿主零件离场时不绘制。

本文的 Java 源码短路径均相对 `src/main/java/io/github/sweetzonzi/machine_max/`。

## 武器范围

`client/render/gui/hud/WeaponReticles.java` 按 `common/mech/control/IWeaponControlHost.java#getActiveWeaponControllers(slot)` 汇总四槽选中的武器站。站的胜出信号必须来自本地宿主，发射管的胜出指令必须来自该站。停用、损毁、离场的站和管不参与。空膛、装填中和松开扳机时也显示。炮镜机构和弹道预测可独立选用参考武器。

同一根发射管按实例去重并保留所属槽。只有一个槽有受控管时，小环没有短刻。多槽时，第 1 至 4 槽分别在正右、正左、左上、右上画短刻。槽数在屏幕裁剪前确定。同槽多管共用刻向，多槽共用一管显示多个短刻。

座椅在客户端用 `common/mech/subsystem/SeatSubsystem.java#getPassenger` 按同步乘员 ID 核对操作者。测距和对准状态只取本刻有效的发射管与武器站。没有胜出来源、缺少期望点、退选、换人或离座均立即隐藏该管的小环。

## 落点与投影

小环表示该管此刻的散布中心线。跟踪锁定点的武器站按插值枪口到锁定点的距离投影。其余情况取直射线上首个外部表面的距离。

客户端主线程在 `ClientTickEvent.Post` 调用 `WeaponReticles#sample`。需要测距的管各调用一次 `common/mech/subsystem/LauncherSubsystem.java#findAimHit`。该方法以 `getMuzzleWorldPosition` 和 `getEffectiveFireDirection` 为起点和方向，同时查询物理快照与方块地形，跳过本装配体几何。

测距结果按 `fraction() × AimMath.AIM_DISTANCE_METERS` 折成米。没有命中时取 `AimMath.AIM_DISTANCE_METERS`。渲染帧复用本刻距离和对准判定。

`WeaponReticles#render` 按相机的 `partialTick` 调用 `common/mech/part/SubPart.java#getLerpedLocatorWorldTransform` 采样发射点，并调用 `common/mech/subsystem/LauncherSubsystem.java#getInterpolatedEffectiveFireDirection` 取同一插值时刻的射向。`common/mech/subsystem/LauncherFireDirectionSamples.java#onSnapshotReady` 保存两次快照的射向，`common/mech/subsystem/LauncherAimCorrection.java#interpolateDirection` 负责球面插值。

`util/ScreenProjectionUtil.java#worldToScreenOffset` 把该点投影到屏幕，采用当前相机位置与朝向、`client/input/CameraController.java#getCurrentFov` 和 GUI 尺寸。投影的输入是世界点，第三人称相机与枪口之间的位置差因此作为真实视差进入结果：近处目标的圆环落在它自己的表面上。点落在相机后方、数值无效、投影超出屏幕边界时跳过该环。

散布、重力下坠和平台速度由弹道预测单独处理。`SightHud#renderTargetRing` 独立绘制期望目标。期望目标离屏或缺失时，视野内的出射指向小环可以显示。

物理快照滞后一次物理步，画面使用插值后的渲染位姿；出射方向按同一快照节拍插值，载具快速横移或转动时，圆环位置和方向相对可见车身最多差一个物理步。

## 外观

两类圆环使用 `src/main/resources/assets/machine_max/textures/gui/aim_ring.png` 及其 `.mcmeta` 过滤设置。大环以 16×16 GUI 像素绘制，可见外半径 6；小环以 8×8 GUI 像素绘制，可见外半径 3。浮点平移保留亚像素位置，绘制尺寸不随炮镜倍率缩放，点的屏幕位置随当前视场角投影。

每根管按本站静态容差判断是否对准期望点。重叠处普通轮廓和对准提亮各只合成一次。两管同心时共用一个轮廓，各槽短刻只在本槽有管对准时提亮。短刻不影响实际投影坐标。

## 验证

本节测试源码相对 `src/test/java/io/github/sweetzonzi/machine_max/`。

- 离线 `compileJava` 与 `test` 通过。
- `common/mech/subsystem/LauncherAimCorrectionTest.java#directionInterpolationKeepsUnitLengthAndEndpoints` 与 `#oppositeDirectionInterpolationStaysFinite` 固定方向插值的端点、单位长度、中点与反向退化处理。
- `client/render/gui/hud/WeaponRingLayerTest.java` 覆盖单槽多管、共享槽位、同心混合对准、屏外裁剪、换帧清空和亚像素分离。
- MM 1.0.9 单人集成服，K17 炮手座。座椅第三人称和实体炮镜下，主炮与并列机枪各有指向环。只选并列机枪时没有短刻，两槽同选时主炮在右、机枪在左。清空选槽后小环消失。多槽设计见[逻辑瞄准设计 §9.8](../进行中/武器系统-逻辑瞄准与开火容差设计.md)。
- 待继续观察高倍率炮镜、不同 GUI 缩放和多人换座时的可辨识度。
