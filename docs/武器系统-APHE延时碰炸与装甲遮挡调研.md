# APHE 延时碰炸与装甲遮挡调研

2026-12-26 · Machine-Max `1.21.1` 工作区 · Git 基准 `41608ccb14` · Spark-Core `2.1.4` · BallisticsFramework `1.0.0.alpha.17`

**投射物总纲已设计命中后延时。建议 APHE 用截止时刻弹丸到达的位置作为候选爆心，在引信端沿末段弹道检查一次落点。** 贴到或陷进下一层时，优先把爆心放在该层来向侧的空隙里。朝车外的爆炸射线应当能撞回入射板，隔板和对侧装甲也应当独立遮挡。整发弹丸的穿透记录不能直接用作爆炸豁免表。

**弹药架在单箱车体里殉爆时，保留舱内爆心。** 第 4.6 节验证了从车外反查箱壁出口的方法。波前到达车壁时才判穿甲，舱内目标可以先受击。

本文区分代码现状、离线几何实测与玩法建议。示例参数只用于说明游戏中的事件顺序。弹种 JSON 目前无法启用延时碰炸。

## 1. 设计和代码各支持到哪一步

| 问题 | 查证结果 |
| --- | --- |
| 可以配置命中后多久炸吗？ | [投射物总纲 §4.3.2](plan/进行中/武器系统-组件化投射物与类型体系设计.md#L250) 的 `hit_delay` 在解除保险后，首次命中有效装甲达到 `sensitivity_rha` 的目标时锁定延时，单位为秒。后续命中不重置。单独的 `type: delay` 从出膛计时。 |
| 可以用延时控制爆心吗？ | [总纲 §4.3.5–§4.3.7](plan/进行中/武器系统-组件化投射物与类型体系设计.md#L318) 保留已触发的载体，明确采用命中点和碰撞后速度，时间精度细到物理步内。它没有要求首先击穿，也没有规定延时内穿过多层装甲时怎样修正落点。 |
| 为什么配不出 APHE？ | [弹种 Codec](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/type/BallisticProjectileType.java#L109) 读取 `warheads`，未读取 `fuze`。[零件与实体命中](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/BallisticProjectile.java#L1370) 先走动能结算，带战斗部就强制停止。[地形穿行](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/BallisticProjectile.java#L1030) 在首个实心切片即停。[实现备忘 §2](plan/已实现/武器系统-碰炸引信与爆炸战斗部实现备忘.md#L24) 明确只交付固定碰炸。 |
| 现有的延时和殉爆能复用吗？ | [零件弹头的延时](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/WarheadSubsystem.java#L563) 由零件宿主驱动。弹种根部 `cookoff` 表示发射药的殉爆贡献。例如 [100mm_br412_ap](../src/main/resources/spark_modules/Machine-Max_China_Basic_Kit/machine_max/projectiles/100mm_br412_ap.json) 有 `cookoff`，没有正常起爆用的 `warheads`。 |

两款游戏给出不同的调参方式。[《战争雷霆》弹药说明](https://wiki.warthunder.com/weapon/2544-tank-ammunition)按触发厚度和触发后行程描述 APHE，裙板有机会提前触发引信。[《战舰世界》穿甲说明](https://wiki.worldofwarships.com/Ship:Armor_Penetration)按触发门槛和时间描述引信，弹丸可能穿出目标才爆炸。建议 MM 沿用总纲的秒制，让穿后余速决定行程。同一延时下，余速越低，爆心越靠近入射板。

## 2. 59 式车体截面的离线实测

[车体定义](../src/main/resources/spark_modules/Machine-Max_Type59/type59/parts/type59_hull.json#L51)中，主子零件有 **16 个命中箱共用 `id = part`**，包括左右上侧板。发动机用 `engine`。[模型](../src/main/resources/spark_modules/Machine-Max_Type59/type59/models/part/type59.geo.json#L93466)上的三个箱子都直接挂在 `CheTi`，无旋转。取这三个箱子组装一个复合刚体，沿资源局部 X 正向，从右上侧板打向左上侧板。

```text
沿弹道距首次接触的距离（格，示意图未按比例绘制）

0           0.0821          0.2000       0.3283                2.3803
|  右上侧板  |                 ●           |     发动机     |       | 左上侧板
                            爆心示例
```

使用 JDK 21、Windows x64 双精度 Libbulletjme 23.2.0、Spark-Core 的 `WorldSnapshot.rayTestDp`。模型坐标除以 16，取 Y = 26.5/16、Z = 40/16。每个起点用 [BlastRayGenerator](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/BlastRayGenerator.java#L37) 生成 4096 条长度 4 格的射线，种子 42。表中统计每个箱子的几何命中数，一条射线可穿过多个箱子。**未执行装甲穿深、能量折减或扣血，数字不代表伤害。**

| 爆心相对入射板的位置 | 入射板 | 发动机 | 对侧板 |
| --- | ---: | ---: | ---: |
| 外表面前 0.001 格 | 2037 | 691 | 38 |
| 恰在外表面 | 0 | 694 | 38 |
| 板厚中点 | 0 | 753 | 40 |
| 内表面后 0.100 格 | 1121 | 1035 | 41 |
| 从首次接触点前进 0.200 格 | 1016 | 1087 | 42 |
| 从首次接触点前进 0.400 格，落在发动机内 | 453 | 0 | 51 |

在内表面后 0.100 格处，正向射线先碰到 0.1462 格外的发动机，反向射线碰到 0.1000 格外的入射板。模拟把 `part` 预置到每条 [BlastRay 的去重集合](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/BlastRay.java#L105)，可交给穿甲判定的候选从 **1121 / 1035 / 41** 变为 **0 / 1035 / 0**。这会同时放过两侧板。

探针还暴露了相反的风险。在这组箱体和射线参数下，从板面或板内出发没有报出入射板，从发动机内部出发也没有报出发动机。**没有查到交点，不能证明起点处没有材料。** 这组数据只覆盖静止的三个箱子，其他形状、运动目标和完整载具需在游戏内验证。

## 3. 建议的 APHE 触发和运动规则

建议在 `hit_delay` 上提供一个可选的 `require_penetration`，默认关闭，APHE 示例开启。这个字段是本文提案。下例是拟议的弹种片段，需和正常的 `warheads` 列表配合。

```json
{
  "fuze": {
    "time_safety": -1,
    "triggers": [
      { "type": "hit_delay", "sensitivity_rha": 5, "delay": 0.0005, "require_penetration": true }
    ]
  }
}
```

- **首次触发需要同时满足三个条件**。保险已解除，单次命中的有效 RHA 达标，弹道库给出 `PENETRATED`。对载具取本次 [SubPartArmor.getRHA(ctx)](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/damage/SubPartArmor.java#L61)，含材质、耐久和适用的角度修正。未达门槛的薄板只结算动能，未触发时被挡停按哑弹处理，跳弹按反射轨迹续飞。普通碰炸保持任意有效命中即炸，纯动能弹只走直接命中。
- **击穿结论取自 BF 当前层回调的 `ctx.penetrationResult()`**。BF 可在 `BLOCKED` 后触发 `onSpall`。[弹丸的主回调](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/BallisticProjectile.java#L756)分别处理穿透、挡停、跳弹。不能用产片、掉血、存在新速度或穿透去重键来推断击穿，也不要重掷跳弹。
- **倒计时内再次命中只影响运动**。再穿透就用新余速，跳弹就按新方向查询，挡停就留在阻挡面的来向一侧等到期。截止时间固定，起爆后截断后续直击与地形破坏。若穿出车体才到期，允许车外爆炸。

### 物理步内如何定位

以一段匀速运动为例，首段命中时刻为 `步起点时间 + hitFraction × 步长`，截止时刻为 `首次合格命中时刻 + delay`。每段只推进到下一次碰撞、截止时刻、物理步末三者中最早的一个。无中途碰撞时，爆心就是 `命中点 + 穿后速度 × 延时秒数`。跨步时保留截止时刻，后续步使用正常飞行积分。

上图假设余速 400 格/秒，延时 0.5 毫秒对应 0.200 格，在两箱之间。延时 1 毫秒时，弹丸约在 0.821 毫秒先碰到发动机，必须先判这一击。直接外推 0.400 格会跳过发动机表面，还可能漏掉发动机的爆炸受击。总纲示例的 0.03 秒按同样余速、无遮挡计算是 12 格，不能当作车内起爆的默认值。

[ProjectileManager 的第三趟](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/ProjectileManager.java#L1645)按整步预测线段收集候选，[命中后](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/ProjectileManager.java#L1959)对续飞弹更新速度，未重算这段的终点。建议有延时引信的弹丸在每次命中处消耗已走时间，并重算剩余可达距离。直线减速可复用排序候选，按段距离和当段速度求时间。变向须重新查询，尾段地形也要裁到实际终点。不能沿用首段的时间比例给所有命中计时。

### 起爆前沿末段弹道检查一次

建议先在引信端修正爆心。直击结算和引信截止时间按实际运动处理，修正只影响交给战斗部的位置。举例说，弹丸已经击穿发动机的入射面，但延时到期时还在发动机箱内，可以把爆心放在发动机跟前。这样会放弃模拟该模块深处的起爆位置，换取模块和来向装甲都能被普通爆炸射线命中。

1. 从末段弹道上确认处于空隙的点，沿飞行方向查到候选爆心。可复用[本步已有的射线命中](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/ProjectileManager.java#L1625)。几何候选须在[按穿透区去重](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/ProjectileManager.java#L1896)前取得。若已有结果未覆盖末段或只做了有半径的扫掠，补一次中心线查询。只读几何，不重复派发直击。
2. 候选点在空隙里就保留。若被挡停、恰好贴到下一层入口或落在该层实体内，取该层入口 `H`、末段单位方向 `d` 和入口前沿弹道的连续净空长度 `g`，令 `爆心 = H − d × min(ε, g/2)`。回退从入口量起，防止小幅回退后依然埋在模块里。探测末端可以越过候选点一点以捕捉端点接触，严格位于候选点之后的目标不参与结算。
3. 一次正查只给出入口。若延时内允许连续穿透，结合已确认的出射位置，或只对命中的箱子用局部坐标检查候选点是否在箱内。已经完全穿出的层不限制爆心。无条件遇到第一层就退会让长延时弹也总在第一层前炸。
4. 若到期时弹丸还在首块装甲内、两层之间没有可用空隙，或起点就在实体内且没有可靠入口，按第 4.5 节的材料内起爆处理。不能硬把爆心推到板后或拉回车外。回退解决爆炸射线的起点问题，回穿遮挡按第 4.3 节独立判定。

第 2 节截面中，取入射板出口后 0.001 格为空隙起点，探测末端延长 0.001 格，回退上限也取 0.001 格。下表的距离从入射板外表面量起。探针用已知箱面判断是否穿出，统计量为 4096 条射线对发动机的几何命中次数。

| 候选位置（格） | 修正位置（格） | 修正前命中 | 修正后命中 |
| --- | ---: | ---: | ---: |
| 0.200000，舱内空隙 | 0.200000 | 1087 | 1087 |
| 0.328113，距发动机还有 0.0002 格 | 0.328113 | 2047 | 2047 |
| 0.328313，恰在发动机表面 | 0.327313 | 0 | 2035 |
| 0.400000，发动机内部 | 0.327313 | 0 | 2035 |
| 2.200000，已穿出发动机 | 2.200000 | 1356 | 1356 |

在 0.400000 格这组，修正后还有 573 条射线能撞回入射板。只查到恰好贴面的端点时，Bullet 没有报出发动机，延长探测段能找到该面。0.001 格是本次样例值，实际取值需考虑坐标精度、掠射角度和快照位姿差。

## 4. 舱内起爆时，哪一侧需要重判穿甲

**作者用 `id` 决定穿透分组。弹丸和每条爆炸射线各自去重。弹丸打穿一块板，只能证明弹丸能经过这块板，回射的爆炸要靠自身穿深打出去。** 穿深不足时该方向终止，穿透成功才按剩余能量继续传播。车外是否受波及取决于射线路径和爆炸强度。

[HitBoxAttr.id](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/attr/HitBoxAttr.java#L26) 和 [SubPart.getPenetrationZoneId](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/SubPart.java#L1469) 允许同一个子零件的命中箱共用穿透区。保持作者选定的分组，包括全部命中箱同 ID 的情况。弹丸的 `penetratedKeys` 还含[发射器防自碰](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/LauncherSubsystem.java#L2562)与自身触发体，跳弹也可能写入。定位穿过的板只能依据 BF 确认击穿时的实际接触。

[投射物起爆](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/ProjectileManager.java)给 `EffectContext.ignoredPenetrations` 传空集，建议 APHE 也传空集。[ExplosionInstance 的豁免逻辑](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/ExplosionInstance.java#L217)会把豁免键写进每条射线的终身去重集合，无法表达传播方向，也无法区分同组的殉爆源和车体。

### 4.1 方向只用于识别具体板件的局部接触

弹道库确认击穿时，记录子零件、具体子形状、局部命中点、入射方向和法线。由弹道与该形状的交点确定出射面，不能用等效装甲厚度推算几何出口。平行板取指向弹丸来向的单位法线 `n`，方向满足 `n · 入射速度 < 0`。比较时把爆炸射线单位方向 `d` 与 `n` 放在同一坐标系。移动或旋转的装甲按快照位姿还原局部几何。非平行面需要核对真实出射面，几何不确定时保留正常判定。

```text
车外           入射板            舱内                     对侧板
弹丸 ────────→ │    │ ──────────→ ●                       │    │
             ← n    │  ← 回射 ────┘──── 向前传播 ─────────→ │    │
                     回射要重判                           正常判定
```

| 空间关系 | 建议处理 |
| --- | --- |
| `d · n > ε`，射线朝来向侧，实际撞回该板 | 用爆炸射线到达此处的剩余穿深判定。爆心恰在内表面且方向进入材料时，用局部几何补齐 Bullet 漏报的零距离接触。爆心与板之间有间隔时，必须按真实交点排序，射线从边缘掠过就不碰板。 |
| `d · n < −ε`，射线朝舱内，爆心贴在这块板的出射面 | 只跳过这一具体子形状在出射点附近的离板重复接触。跳过发生在 `markStruck` 前，不登记分组键。射线接着撞到对侧板、隔板或其他命中箱时正常处理。 |
| 近切向、法线无效、出射面不明，或爆心已经离板 | 照真实几何判定。不能按射线方向豁免整个穿透区。 |
| 爆心确实埋在实体材料里，或被下一层挡停 | 材料内部显式检查起点包含关系，按材料内起爆处理。挡停时取该层来向侧，进入该层的射线要判穿甲。 |

`ε` 是方向容差，贴面另用空间距离容差。只在波前起步时处理近零距离接触，不能在后续每个传播段的起点重复放行。每块已穿装甲只解释它自身的接触。无须模拟永久弹孔。

**不能直接用爆炸命中回调里的法线算这个点积。** [收集几何命中](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/ExplosionInstance.java#L434)时法线统一朝爆心，和射线点积恒小于等于零。[爆炸穿甲上下文](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/ExplosionInstance.java#L481)直接使用 `−d` 作为法线，点积恒为 −1。入射面方向必须来自弹丸的那次命中。

### 4.2 方向对照实测

沿用第 2 节的三箱截面与种子，入射方向为 +X，入射面法线约为 −X。爆心在入射板内表面后 0.100 格。表中统计送往穿甲判定的候选，假设前面的目标允许传播。

| 规则 | 入射板 | 发动机 | 对侧板 |
| --- | ---: | ---: | ---: |
| 给所有射线豁免 `part` | 0 | 1035 | 0 |
| 对所有同 ID 的板，仅按入射面法线放行向前的射线 | 1121 | 1035 | 0 |
| 仅处理入射板出射点的离板重复接触 | 1121 | 1035 | 41 |

爆心恰在入射板内表面时，4096 条射线中有 2047 条朝材料内部，快照对这块板返回 0 次命中。用已知箱面和方向生成贴面候选后，这 2047 条都能进入穿甲判定。爆心离开内表面 0.001 格时，实际命中该板的是 2037 条。这个差值说明方向只在局部贴面条件下足以确定接触。

### 4.3 全部命中箱同 ID 时的回穿

另做一组对照，只在探针里把发动机和两块侧板视作同一组。把爆心放在对侧板朝舱内 0.100 格处。能碰到入射板的 41 条射线都先经过发动机。假设发动机允许传播，[当前的同键早退](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/ExplosionInstance.java#L479)会把这 41 次回穿判定全部跳过。即使没有继承弹丸的豁免键，也存在这种情况。

建议把**回穿遮挡**和**同组伤害去重**分开。射线首次撞上实际穿过的那块板并朝来向侧回穿时，哪怕它已经结算过同组内构，也要检验这块板能否挡住爆炸。同组已结算时只决定这条射线终止或折减后续能量，不重复登记伤害、冲量或破片。每条射线对同一具体板的这次回穿只判一次，跨波前步也要去重。其他同组命中按作者设定处理。这是 APHE 的拟议遮挡例外，弹丸自己的穿透分组和普通殉爆豁免保持各自语义。

### 4.4 Bullet 能从内部打到背面吗

**三角网格默认可以命中背面。MM 的箱形装甲从内部向外发射时，不能依靠这个开关找到出口。** 爆心位于舱内空隙时，它在车体内部，却在各块装甲的实体箱外。射线撞上侧板朝舱内的一面，走的就是普通的从箱外进入检测。只有爆心贴面或被具体子形状包住时，才需要专门处理起点。

Bullet 的[三角形回调](https://sources.debian.org/src/bullet/3.24%2Bdfsg-5/src/BulletCollision/NarrowPhaseCollision/btRaycastCallback.cpp)根据顶点绕序区分正反面。[凸体分支](https://raw.githubusercontent.com/bulletphysics/bullet3/master/src/BulletCollision/CollisionDispatch/btCollisionWorld.cpp)则用零半径的点做凸体投射，默认算法 [btSubsimplexConvexCast](https://bytedeco.org/javacpp-presets/bullet/apidocs/org/bytedeco/bullet/BulletCollision/btSubsimplexConvexCast.html) 要求起点没有重叠。[MM 的复合碰撞体](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/attr/SubPartAttr.java#L234)由箱、球、圆柱、胶囊等凸子形状组成。板件的内侧也有朝外的几何法线。

在第 2 节的本机运行库上，分别建独立的 `PhysicsSpace` 和 `WorldSnapshot`，两者的默认 `rayTestFlags` 都是 4。前者放一片法线为 +X 的静态三角形，用穿过三角形中心的线段从两侧查询。后者使用第 2 节的复合刚体，分别从侧板箱和发动机箱的中心发射 4096 条长度 4 格的射线，只统计起点所在的子形状。

| 射线选项 | 三角形正面命中法线 | 三角形背面命中法线 | 侧板箱内向外命中 | 发动机箱内向外命中 |
| --- | --- | --- | ---: | ---: |
| 默认 `SubSimplexRaytest` | +X | −X | 0 | 0 |
| 默认加 `FilterBackfaces` | +X | 无命中 | 0 | 0 |
| 默认加 `KeepUnflippedNormal` | +X | +X | 0 | 0 |
| `GjkRaytest` | +X | −X | 0 | 0 |

`FilterBackfaces` 会剔除背面，`KeepUnflippedNormal` 保留三角形的绕序法线。选用 GJK 时，侧板贴面向内的 2047 条射线有了返回值，从箱中心出发的出口命中数为零。以上选项作用于整个碰撞空间，建议保留共享快照的默认值。

### 4.5 从外向内反查出口的适用范围

以爆心为 A，沿射线取一点 B。**已知 A 在某一凸子形状内、B 在该形状外**，从 B 向 A 查询并匹配同一个快照刚体和子形状，反查命中比例为 `f` 时，出口位于 `A + (B − A) × (1 − f)`。此处保留几何外法线，供出入方向判定使用。反查得到的出口与弹丸入射时记录的面可以不同。

默认选项下，用第 4.4 节的相同方向反查，得到以下结果。

| 起点和线段 | 正查 | 反查 | 对传播的意义 |
| --- | ---: | ---: | --- |
| 侧板箱、发动机箱各自中心，长 4 格 | 各 0 | 各 4096 | 反查出口距与箱面解析解的最大偏差小于 0.000001 格。 |
| 两个箱各自中心，长 0.01 格 | 各 0 | 各 0 | 两端都在箱内，当前波前段没有穿过边界。 |
| 侧板内表面，向板里 2047 条，长 4 格 | 0 | 2047 | 反查得到远端出口，起点处就已进入材料。 |
| 侧板内表面，向舱内 2049 条，长 4 格 | 0 | 566 | 566 个返回点距爆心均小于 0.000001 格，属于离板接触。 |
| 侧板内表面后 0.100 格，长 4 格 | 1121 | 1121 | 同一批射线，正查命中入口，反查命中更远的出口。同一块板只应拦一次。 |

**反查也有形状限制。** 另建一组绕 Z 轴旋转 37° 的子形状，从各自中心沿相同的 4096 个方向取 4 格长线段。薄箱、单球 `MultiSphere`、圆柱、胶囊的正查命中数均为零。前三者反查各命中 4096 次，胶囊只有 3954 次。单独建一个只含该胶囊的复合刚体复测，结果也是 3954 次。胶囊沿局部 X 轴，半径 0.25 格，圆柱段长 1 格。这个样例说明，即使端点在外，也不能用反查无命中来认定传播路径为空。

**当第 3 节的落点修正无法找到空隙，或爆炸源本身位于实体内时，建议按爆心位置选择查询方式。**

1. 起爆时在快照里对爆心附近做一次包围盒粗筛。复合刚体包围盒内可能有大片空舱，须用快照刚体与子形状的变换，把爆心投到每个有效子形状的局部坐标，再判外部、贴面或内部。核对 `findPickableHitBox`，按具体子形状记录结果。一个爆心可以同时落在多个子形状内。
2. 外部使用[现有正向查询](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/ExplosionInstance.java#L404)。贴面时看出射面的外法线，射线进入材料就补零距离候选，离开材料就略过该面的起点接触。棱角处用射线在箱内是否有正长度区间判定。第 4.1 节的入射面法线负责辨认回穿方向。
3. 对包住爆心的实体装甲或模块，在传播起点就登记一次材料接触，按爆炸自身能力判定遮挡。不能等到波前走出箱体才让模块受击。箱形可沿用[弹丸的逐轴求交思路](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/ProjectileManager.java#L2189)，在局部空间保留完整进入、离开参数与对应面。现有方法把参数裁到当前线段且只返回入口，需要单独保留出口。几何距离与内容包配置的等效装甲值各有用途，不能直接互换。
4. 球、圆柱和胶囊也优先用局部几何求交。若用反查辅助定位出口，从该子形状包围盒外发射，筛掉其他刚体和子形状。反查漏报时保留已确认的起点遮挡。按实际距离将交点归入[当前波前段](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/ExplosionInstance.java#L323)，超出本段的出口不能提前触发。出口只描述同一段材料的终点，不额外扣穿深。无需对每条射线的每一段做双向查询。

### 4.6 弹药架在单箱车体内殉爆

**建议把包住弹药架的整块车体箱当作舱壁，在射线离开车体的位置判一次装甲。** 射线在车内走过的距离用于爆炸衰减，车壁抗力取该命中箱的装甲配置。爆心位于舱内是预期结果，不做第 3 节的落点回退。APHE 已击穿代表整座车舱的箱壁时，也应允许爆心留在舱内。单靠几何无法识别一个箱子代表车舱或实心材料，不能把所有包住爆心的模块都视为舱壁。

[普通弹药架](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/AmmoRackSubsystem.java#L125)和[再生弹药架](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/RegenAmmoRackSubsystem.java#L600)共用[起爆定位](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/AbstractSubsystem.java#L588)。[殉爆设计 §4.1.3](plan/进行中/载具系统-殉爆机制设计.md#L332)要求只放过定位所依据的那一个箱子。[实际豁免键](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/AbstractSubsystem.java#L624)是子零件与穿透区 ID 的组合，同一个子零件上的弹药架和车体若共用 ID，反查得到的车壁会被 `markStruck` 跳过。不同子零件使用相同 ID 不会发生这种冲突。

**单箱实测。** 在独立的 `WorldSnapshot` 里建一个 3 × 2 × 6 格的车体箱，弹药架中心相对车体中心偏移 (0.5, 0, −1) 格。种子 42，测试范围 6 格。按[殉爆参数](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/CookoffComposition.java#L291)取近场半径 1 格、波速 20 格/秒，对应 126 条射线、[每步 1 格](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/ExplosionParams.java#L226)。另用 4096 条射线加密采样。

| 车体姿态 | 射线数 | 由内正查命中车体 | 分段反查找到出口 | 同子零件同 ID 预置豁免后可判车壁 | 仅跳过独立弹药架后可判车壁 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 无旋转 | 126 | 0 | 126 | 0 | 126 |
| 绕 Z 轴转 37° | 126 | 0 | 126 | 0 | 126 |
| 无旋转 | 4096 | 0 | 4096 | 0 | 4096 |
| 绕 Z 轴转 37° | 4096 | 0 | 4096 | 0 | 4096 |

四组反查均未重复计入出口，与箱面解析解的最大距离差小于 0.000001 格。另做一条沿局部 +X、出口恰在第 1 格的轴向射线。无旋转时，直接反查相邻两段均漏报。把反查起点沿传播方向多放 0.001 格，能在第一段找到出口。延长量仅用于查询，实际波前的传播距离保持不变。

**接入建议**

1. 只对包住爆心的有效车体子形状补出口。两端都在车内时，波前尚未撞到车壁。可用箱体局部逐轴求交，或从波前段末端稍外侧向段起点反查。若反查返回比例 `f`，本段长 `L`、探测延长量 `δ`，出口距本段起点为 `(1 − f) × (L + δ)`。匹配快照刚体和子形状，按实际段长裁剪，段末接触只归入一步。移动时按本步快照核对姿态。
2. 把出口和正查得到的舱内零件、实体、地形放进[同一命中序列](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/ExplosionInstance.java#L334)。按传播距离处理，车壁用射线到达时的剩余能力[判穿甲](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/ExplosionInstance.java#L492)。未穿则终止，已穿则折减能量再向外传播。
3. 按实际子零件和命中箱名识别独立弹药架，只跳过源架。车壁与已受击的舱内件同组时，保留车壁的遮挡检查，按作者的 ID 去重伤害。若同一个实体箱同时代表车体和弹药架，建议保留它的车壁出口判定，只豁免源架重复受伤。需区分定位用的[最厚箱回退](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/AbstractSubsystem.java#L500)和确实关联到弹药架的箱子。

另将车壁移到距爆心 0.65 格处做单步顺序对照。舱内目标距爆心 0.45 格，车外目标距爆心 0.90 格。指定车壁未穿时，舱内目标先命中，车外目标未命中。指定穿透时，车外目标收到折减后的射线。该实验复用了 `BlastRay` 的去重和传播状态，使用相同宿主下的分组字符串模拟键相等关系，穿透结果与折减系数由探针指定，未调用 BF 结算实际装甲。

## 5. 接入与验收

- **物理线程**保存每发的截止时刻、当前运动状态。实体异步受击时停在实际命中点，保留命中时刻和速度。回调返回后按这次命中决议，已过期则在可确认的位置起爆，不能从主线程返回时重新计时。地形路径也要区分瞬发和延时，不能让 `hasWarheads()` 直接决定停弹。
- **主线程**消费已冻结的爆心和射手归属，沿 `PendingDetonation → EffectContext → ExplosionManager` 起爆。物理线程随起爆请求传入第 4.1 节所列的局部击穿记录。主线程在[快照就绪](../src/main/java/io/github/sweetzonzi/machine_max/common/mech/explosion/ExplosionManager.java#L178)时核对。移动载具要验证物理命中与爆炸快照之间的位置差。正常起爆、受击殉爆和寿命清理只能有一个终态。
- **客户端**分别表达首次穿透和弹丸在爆心结束。现有[命中包](../src/main/java/io/github/sweetzonzi/machine_max/network/payload/projectile/ProjectilesHitPayload.java#L146)会把非地形命中送进回放，空中到期不能凭空制造一次装甲命中。

| 验收场景 | 要观察的结果 |
| --- | --- |
| 普通 HE、纯 AP、APHE 命中薄板 / 厚板未穿 / 跳弹 | HE 首碰即炸，AP 只结算动能，要求击穿的 APHE 仅在达标且击穿时启动计时。 |
| 同一物理步内依次遇到外板、发动机和隔板 | 在发动机前到期时没有弹丸直击发动机的事件，爆炸可以打中它。先碰发动机时按余速继续，下一层挡停则在该层来向侧等到期。 |
| 同一场景跨物理步，或起爆时刻恰逢下一层接触 | 跨步位置连续。建议首次触发的直击先结算，已启动的倒计时与下一层接触同刻时起爆优先，每发正常起爆至多一次。 |
| 末段落在下一层入口前、入口上、实体内或已穿出 | 入口前和已穿出时保持原位，贴入口和陷入时只退入已确认的空隙。额外探测不产生重复直击，不重置引信。 |
| 爆心在板外、贴面、板内、板后、发动机内部 | 验证入射板的遮挡、舱内可达性和包住爆心的模块受击。用共用与独立穿透区各测一遍，检查对侧板。 |
| 旋转箱体、贴棱角、首个波前段两端都在箱内、胶囊反查漏报 | 贴面离开时不自挡。材料内起爆从首段判定遮挡，跨段抵达出口不重复扣穿深。 |
| 射线先穿过同组内构，再回穿弹丸穿过的板 | 板能拦住余下爆压，未穿时板外目标不受该射线影响，穿透时折减能量。该射线只记一份同组受击。 |
| 单箱车体内的弹药架殉爆，源架与车体分组或共组，箱壁恰在波前段末 | 源架不自挡，舱内命中按距离生效，出口判一次车壁装甲。未穿时该射线不波及车外，穿透时按剩余能量传播。 |
| 行驶中的车体、实体回调延迟、飞行中被击毁 | 对比车体局部爆心、服务端伤害与客户端回放。受击殉爆按击毁者归属，不重复执行正常战斗部。 |

上表是拟议的 GameTest 和客户端验收范围。此次实测限于第 2 至 4 节的几何查询、落点修正、方向筛选与去重对照，未运行完整爆炸伤害结算。
