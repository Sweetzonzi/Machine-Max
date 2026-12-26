# common/mech/projectile/ — 数据驱动投射物系统

**范围**: 投射物类型定义、SoA 管理器、弹道投射物、运动学触发体、制导与战斗部组件、BallisticsFramework 弹道集成。

**文件数**: 16 个 | **总行数**: 6401 行

## 结构

```
projectile/
├── BallisticProjectile.java          # 弹道投射物（1325行）：SoA 运动 + 命中解析 + 伤害发起/伤害目标 + 尾迹粒子锚点
├── ProjectileManager.java            # SoA 管理器（2460行），三趟主循环 + 地形预载入口
├── ProjectileHitBox.java             # 运动学触发体宿主（125行）：PhysicsHost + BFHitResolver
├── ProjectileType.java               # 投射物类型抽象基类（724行），JSON Codec dispatch
├── MuzzleFlashLight.java             # 枪口火光参数（155行）：按弹种配置 + 口径折算
├── MuzzleFlashSink.java              # 枪口火光登记出口（30行），由客户端实现注入
├── type/
│   └── BallisticProjectileType.java  # 飞行弹丸类型（661行）：外弹道 / 终点效应 / 受击 / 命中检测 / 制导 / 战斗部
└── component/
    ├── effect/                       # 战斗部世界效果（WorldEffect / ExplosionWorldEffect ...）
    └── guidance/                     # 制导律（GuidanceLaw / PurePursuitGuidance ...）
```

## 快速定位

| 任务 | 文件 | 说明 |
|------|------|------|
| 新增投射物类型 | `type/BallisticProjectileType.java` | 在 `spark_modules/**/projectiles/*.json` 中定义，通过 ProjectileModule 加载 |
| 修改 SoA 循环 | `ProjectileManager.java` | 三趟主循环：推进、触发体位姿同步、命中判定与分派 |
| 修改命中逻辑 | `BallisticProjectile.java` | `onTerrainHit()` / `onPartHit()` / `onEntityHit()` |
| 修改弹道模型 | `BallisticProjectile.java` | 速度-伤害幂函数，速度-穿深模型 |
| 修改受击语义 | `BallisticProjectile.java` | `getRHA()` / `getArmorLevel()` / `isArmorPenetrated()` / `hurt()`，配置来自 `vulnerability` 块 |
| 修改触发体 | `ProjectileHitBox.java` | 零质量运动学刚体；`syncPosition()` 由趟二调用 |
| 修改命中检测原语 | `type/BallisticProjectileType.java` | `hit_detection`（`ray` / `sweep`）与其在趟三的分派 |
| 新增制导律 | `component/guidance/` | 实现 `GuidanceLaw`，并在其 CODEC 的 dispatch 中注册 |
| 新增战斗部效果 | `component/effect/` | 实现 `WorldEffect`，并在其 CODEC 的 dispatch 中注册 |
| 集成 BallisticsFramework | `ProjectileManager.java` | BFHurtAPI 分步命中处理 |
| 给弹种挂 3D 模型 | `ProjectileType.VisualProperties` 的 `model` / `texture` | 模型名与贴图路径；索引取值在 `BallisticProjectile.getDefaultModelIndex()` |
| 给弹种挂尾迹粒子 | `ProjectileType.VisualProperties` 的 `trail_particles` | 飞行段跟随弹体的粒子列表；时长与形态全在粒子 JSON 里 |

## SoA 架构说明

`ProjectileManager` 使用 **Structure of Arrays** 而非传统的 Array of Structures：

```java
// SoA（当前实现）
float[] posX, posY, posZ;     // 位置
float[] velX, velY, velZ;     // 速度
int[] typeIndex;               // 投射物类型索引
// ... 更多原始数组

// swap-remove 删除：
// 将尾部元素覆盖到待删位置，count--，O(1) 无碎片
```

**优势**：缓存友好、批量操作高效、无 GC 压力。
**约束**：所有数组长度一致，通过共享 `count` 变量管理。新增字段必须在 `addProjectileInternal()`、`swapRemove()` 与 `ensureCapacity()` 中同步操作。

## 弹道管线

```
物理线程（Bullet 步进，100Hz）：
  ProjectileManager.prePhysicsTick(physicsLevel)
    ├── forEachPrePhysicsTick()          # 各投射物 prePhysicsTick()
    ├── updateProjectiles(physicsLevel)  # 仅服务端，三趟
    │     ├── 趟一 推进：死条目清扫 → 暂停恢复 → 运动积分（重力/阻力/推力/制导）→ 写回 SoA
    │     ├── 趟二 同步：把持有触发体的条目按 SoA 位姿刷新物理体积
    │     └── 趟三 判定：命中查询（rayTest / sweepTest）→ 归一化 HitEntry → 排序 → 分派
    └── publishSnapshots(physicsLevel)   # 每步末原子替换一张只读快照表（弹种/位置/速度/burnTime/tickCount）

主线程（20tps）：
  ProjectileManager.preTick()
    ├── tickAndPreTick()      # 寿命递减 + 各投射物 preTick()；寿命到期同样经 destroy() 出列
    ├── tryRecreateEntities() # 重建因区块卸载丢失的 MMProjectileEntity
    └── 分端：
          ├── 客户端 → clientExtrapolate()       # 死条目清理扫描（保留一次供渲染）+ 5 子步自主外推
          └── 服务端 → preloadProjectileTerrain() # 读快照表，走一轮弹道视界并预约地形
                                                 #（实现在 common/mech/trajectory/TerrainPreload，见
                                                 # docs/plan/进行中/武器系统-投射物弹道预测与区块预载设计.md）
  ProjectileManager.postTick()
    ├── cleanOrphanedEntities()      # 延迟清理代理实体
    ├── flushProjectileEntities()    # 生成包（ProjectilesSpawnPayload）
    ├── flushPendingHitSyncs()       # 命中包
    ├── flushPendingDetonations()    # 战斗部世界效果
    ├── flushAuthoritativeState()    # 制导弹权威位姿快照
    └── postTickAndSync()            # 各投射物 postTick() + SoA 回写
```

趟二与趟三的先后顺序是硬约束：触发体的位姿必须在同一物理步的任何命中查询之前全部写完，否则攻击弹会按目标上一物理步的位置求交。

## 受击与拦截

投射物既是伤害发起方也是伤害目标，两个方向的开关彼此正交：

| 维度 | 由谁表达 | 取值与效果 |
|------|----------|-----------|
| 能否被别人击中损毁 | `vulnerability` 块的有无 | 有 → 持有 `ProjectileHitBox` 触发体、可掉 `durability`、耐久归零即损毁；无 → 不持有触发体、`getMaxDurability()` 为 1、`hurt` 恒 false |
| 自己如何探测别人 | `hit_detection` | `ray`（质心射线，命中阈值只有目标半径）/ `sweep`（自身半径球扫掠，阈值 = 攻击弹半径 + 目标半径） |

代码里的唯一判据是 `BallisticProjectile.isInterceptable()`（等价于 `getProjectileType().getVulnerability() != null`），触发体创建、HUD 与验证都走它。

`vulnerability.rha` 是硬门槛而非软阈值：命中管线先判穿甲，未击穿时默认的 `calculateFinalDamage` 返回 0，`hurt` 因此在 `amount <= 0f` 处早退，耐久不减少。要让某型拦截弹打得动某型目标，就把它配到能击穿对应厚度。

## 伤害归属

归属只由一条链承担：武器控制器按控制信号优先级取首个有乘员座位的乘员；没有时回退到载具 `MMVehicleEntity`。该攻击来源经 `FireCommand#shooter` 落到 `BallisticProjectile.owner`，再落进 `BFDamageContext.source` 的 causing entity。

- **`owner` 是构造参数**（`BallisticProjectileType#create(level, pos, vel, owner)`），服务端发射时写入；它可以是玩家/乘员，也可以是载具 LivingEntity 代理。客户端经 spawn 包重建的弹丸恒为 `null`，归属不进任何网络包。
- **伤害源两层**：`source(type, direct = getProxyEntity(), causing = owner)`。`direct` 是代理实体 `MMProjectileEntity`（区块卸载被回收时为 `null`），`causing` 是射手——与原版箭矢同口径。
- **代理实体同步 owner**：`createProjectileEntity` 调原版 `Projectile#setOwner`，外部模组经 `getOwner()` 也读得到射手。
- **起爆归属**：`flushPendingDetonations()` 把 `PendingDetonation` 里的 owner 与投射物搬进 `EffectContext`（`ownerEntity` / `directEntity` / `sourceObject`），`ExplosionWorldEffect` 再传给 `detonate(..., attacker)`。
- **飞行中被击毁**的弹药，殉爆归属是**打爆它那一击**的 causing entity，不是本弹的 owner（见 `BallisticProjectile#settleAccumulatedDamage`）。
- **不另建归属通道**：不要为 HUD、脚本或调试再加一份"当前射手"字段；需要读归属就读 `BallisticProjectile#getOwner()` 或伤害上下文里的 `DamageSource`。

## 约定

- **SoA 数组同步**：添加/删除投射物时，所有数组必须同步操作。
- **登记顺序**：`addProjectileInternal` 先写完整 SoA 数组，再登记 `projectileObjIds`，再进 `levelDestroyableObjects`，最后 volatile 写 `count`。主线程按 `containsProjectile(id)` 区分投射物与普通可摧毁对象，索引晚于对象表发布会让一次恰好落在登记期间的主线程 tick 把新弹交给 `preTick`/`postTick`（那两条路径读的是 SoA 侧才写的缓存寿命，读到 0 即判死）。`BallisticProjectile` 构造期就把 `cachedLifetime` 写成弹种寿命，`getLifetime()` 因此不会是未初始化的 0。
- **线程分离**：`updateProjectiles()` 在物理线程调用；`preTick()` / `postTick()` 在主线程。
- **命中队列**：物理线程入队到 `ConcurrentLinkedQueue`（`pendingHitSyncs` / `pendingDetonations`），主线程在 `flushPending*()` 中清空。
- **乘员受击**：在座乘员的包围盒由 `SeatedPassengerBounds` 按座椅锚点无状态派生，命中直接走物理几何判定；事件层（`PartInteractHandler#hurt`）通过 `BFDamageApi.hasContextFor` 放行本管线伤害，只处理非本管线外部伤害。
- **类型分派**：JSON 的 `"type"` 字段唯一取值为 `"ballistic"`，由 `ProjectileType.CODEC` 的 dispatch 路由到 `BallisticProjectileType`；`typeIndex` 索引到 `ProjectileManager.typeCache`（`BallisticProjectileType[]`）。
- **双重角色**：`BallisticProjectile` 既是伤害发起方（实现 `BFDamageHandler`），也是伤害目标（经 `DestroyableObject` 实现 `BFHurtTarget`）。
- **触发体只在服务端创建**：客户端不建刚体；触发体随 `destroy()` 摘除，因此三条出列路径都收敛到同一个清理点。
- **碰撞组**：触发体是 `CollisionGroups.PROJECTILE`、`collideWith = NONE`。射线与扫掠查询**不检查碰撞掩码**，可见性由每个调用方自己的组白名单决定。
- **BallisticsFramework 集成**：使用 `BFDamageApi.hurt()`，命中目标经 `BFDamageApi.resolveHitTarget()` 解析，上下文通过 `BFDamageContext.Builder` 构造。
- **推进段表**：`external.thrust` 是**数组**，元素字段 `force` / `start` / `duration` / `propellant_mass`（N / s / s / kg，`start` 自发射瞬间起算，窗口 `[start, start + duration)`）；缺省与空数组都表示无推力。**整表生效**：`BallisticProjectileType#getThrustProfile()` 把每一段折算成弹道库 `ThrustProfile.Segment` 后一次构造剖面，段间空隙由 `forceAt` 返回 0、自然滑行，`hasThrust()` 取折算后的 `isActive()`。段的有效性、排序与重叠拒绝都在 `ThrustProfile` 的构造器里，MM 侧不复制判据；重叠配置在 `setRegistryKey()` 折算时被捕获，记一条点名弹种的 error 并按无推力处理。**装药**（`propellant_mass`，缺省 0 = 该段质量恒定）在窗口内匀速烧掉：`TrajectoryStep#step` 每步取 `massAt(burnTime, cfg.mass())` 作为阻力与推力的共同分母，于是段内加速度随弹丸变轻而上升；`external.mass` 因此是**弹体基础质量**，出膛质量 = 本值 + 装药合计。负装药与"装药合计 ≥ `mass`"在解码期被 `ExternalProperties#CODEC` 的 `flatXmap` 拒绝（`PackCodec` 转成带内容包路径的错误）。单对象写法（含 `ignition_delay`）不接受，解码期以「期望列表」失败。字段语义与验收见 `docs/plan/已实现/武器系统-推力分段与变质量计划.md` §零。
- **曳光渲染与姿态**：投射物的 `transform` 旋转分量是渲染姿态，由 `ProjectileManager.postTickAndSync()` 每 tick 写成速度方向（局部前向取 `-Z`，与 `getFrontVector()` 一致）；`ClientProjectileRenderer` 从 `DestroyableObject.getWorldPositionMatrix(partialTick)` 同时取起点位置与方向（平移 lerp + 旋转 slerp），方向因此帧间平滑，投射物模型（`ProjectileEntityRenderer`）也随之沿速度指向。曳光线沿局部 `+Z`（飞行方向的反向）延伸，长度受当前样对已呈现位移加上此前飞行距离估值（飞行时长 × 当前速率）的限制。`visual.tracer_length` 给出米数上限，默认为 2，设为 0 只隐藏线段。
- **投射物模型**：弹种的 `visual.model` 给出模型名（`spark_modules/<包>/<命名空间>/models/projectile/` 下的文件名去掉 `.json`，如 `machine_max:9m133.geo`），`visual.texture` 给出贴图全路径（如 `machine_max:textures/projectile/9m133.png`）。两个字段都可缺省：`model` 缺省时按弹种注册键查找同名模型，因此内容包把模型文件命名成弹种名即可零配置接入；`texture` 缺省时按 `textures/projectile/<模型名>.png` 推导，模型名带 `.geo` 时推导结果也带 `.geo`，贴图文件名与模型名不一致时必须显式配置。取值在 `BallisticProjectile.getDefaultModelIndex()` 与 `getModelController()`，渲染在 `ProjectileEntityRenderer`（遍历 `OModel` 骨骼、`RenderType.entityTranslucent`、以 `getWorldPositionMatrix(partialTick)` 定位与定向）。`BallisticProjectile` 虽然实现 `IAnimatable`，但投射物的 `AnimController` 没有任何驱动点（`AnimApplier` 只处理 `IEntityAnimatable` 实体），因此模型当前以静态姿态渲染，模型里的动画不会播放。
- **枪口火光**：开火时的枪口光斑同样由屏幕空间后处理承担，来源是 `client/render/post/MuzzleFlashLightSource`（状态 `MuzzleFlashLightState`，优先级 `MUZZLE_FLASH = 15`，遮挡 `SOURCE_DEPTH`，只否决星芒），参数按弹种配置在 `visual.muzzle_flash` 子对象里（`ProjectileType.MuzzleFlash`）。**七个可选字段**：`enabled`（默认 true）、`radius`（默认 `-1` = 按 `external.caliber` 折算 `2 m + 15 cm/mm`，上限 48 m；显式值取 `(0, 64]`；次口径弹如 `120mm_m829_apfsds` 的 26 mm 弹芯折算偏小，该弹种已写显式 20 m）、`color`（默认暖白 `[255,200,120]`）、`intensity`（光源在 1 m 处的辐照度，`[0,4096]`，默认 90）、`glow`（空气散射光晕的倍率，非负、无上界，默认 1）、`glare`（镜头拉丝的倍率，非负、无上界，**默认 0**；驱动量是相机处的 `I/d²`，见物理化设计 §3.7。枪口焰在画面上是有张角的扩展光源，拉丝只在亚像素点光源上成立，所以缺省不画）、`duration_ticks`（`[1,40]`，默认 40 ≈2 s，为观察近场受光放大；观感标定值是 6）。仓库内各弹种按口径写入了显式 `intensity`（7.62 → 9.9、12.7 → 9.9、30 → 42.3、50 → 90.3、100 → 90、120 → 400），首轮锚点与反解方法见 `docs/plan/已实现/渲染-屏幕空间光照物理化设计.md` §4.2。共通侧只做"读弹种配置 + 按口径折算"（`MuzzleFlashLight#emit`），登记通过 `MuzzleFlashSink` 注入的客户端实现完成，**参数不进网络**；触发点是发射器 `onTick` 的客户端分支（每 tick 至多一条，强度不按发数累加）与调试物品 `FlareTestItem` 的客户端分支。字段与默认值见 `docs/plan/进行中/渲染-屏幕空间光照通用化设计.md` §2.4，设计取舍见同文 §8.6。
- **尾迹粒子**：弹种的 `visual.trail_particles` 是飞行段跟随弹体的粒子列表（缺省空 = 不冒烟）。`BallisticProjectile` 实现 `IParticleAnchor`：`preTick()` 的客户端分支在首次 tick 起一次发射器（`ParticleEffects.burstPersistent(level, id, this, "trail")`），锚点位姿直接返回 `transform` 字段（缩放恒 1、旋转是速度姿态，局部 `-Z` 是弹头指向），速度返回 `getLinearVelocity()` 供 `emitter_local_space.velocity` 继承；`destroy()` 在摘触发体之前对全部实例调 `ParticleEffects.stopEmitting`（软停：只断新粒子，已铺在空中的烟留在原地散完，实例排空后由引擎回收），因此三条出列路径都收口在同一个地方，且命中瞬间不会把整条烟带一起抹掉。**时长与形态全部由内容包决定**：`spawn_rate` 是发射速率（当前两份定义 240 / 170 颗每秒，不写窗口表达式，尾迹覆盖整个飞行段），`active_time` 只负责兜底回收、取一个明确长于任何一次飞行的时间（当前 17 / 31 秒，晚于两个弹种自己的 `max_lifetime` 8 / 25 秒再加上最大粒子寿命 6.0 / 5.0 秒），代码不读推力或燃烧时间。想按燃烧时间断烟就在 `spawn_rate` 里写 `variable.emitter_age` 的表达式。`spawn_rate` 要 ≥ 40/s，同 tick 才会发射不止一颗，引擎也才会把出生位姿摊在旧位姿到新位姿之间；摊开之后相邻出生点相距 `弹速 / spawn_rate`，这个间距要小于单块尺寸才接得成连续的带——70 mm 火箭巡航约 148 m/s 配 240 /s 得 0.62 m，导弹约 110 m/s 配 170 /s 得 0.65 m。参数与验收见 `docs/plan/已实现/武器系统-投射物烟迹与发射烟设计.md`。
- **曳光光照**：曳光对周围车体与方块的世界空间光照由屏幕空间后处理承担（曳光来源 `client/render/post/ProjectileTracerLightSource`、光源表 `client/render/post/ScreenSpaceLightBuffer` 与效果 `ScreenSpaceLightEffect`；三层划分见 `docs/plan/进行中/渲染-屏幕空间光照通用化设计.md`，字段语义见 `docs/plan/进行中/武器系统-投射物曳光光照设计.md` §11.1）。**七个可选字段，缺省回到既有语义**：`tracer_light_enabled`（缺省 `tracer_alpha > 0`）、`tracer_light_radius`（缺省按 `external.caliber`（**毫米**）折算 `3 m + 2 cm/mm`，上限 8 m；显式值取 `(0, 64]` 且不受 8 m 上限约束）、`tracer_light_near_radius`（光源自身的球半径，`[0, 64]`，缺省 0.5 m；`1/d²` 在它以内按平台取平，同时是 S3 在光心一端的排除长度与 S2 的绝对容差。它与弹体半长同量级，而弹长不从口径折算，因此由内容给；下调它会让贴脸更亮，要让观感不变需按 `E_s·r²` 一起重标 `tracer_light_intensity`，见 `docs/plan/进行中/渲染-屏幕空间遮挡逐光源近场豁免设计.md` §3）、`tracer_light_color`（缺省回退 `tracer_color`）、`tracer_light_intensity`（光源在 1 m 处的辐照度，缺省 3.0；再乘超时淡出，缺省门禁下还乘 `tracer_alpha / 255`，显式声明 `tracer_light_enabled` 后透明度不参与光强）、`tracer_glow`（空气散射光晕的倍率，非负、无上界，缺省 1；曳光在缺省倍率下的光晕不可见，要可见需写到 10 以上，见物理化设计 §3.6）、`tracer_glare`（镜头拉丝的倍率，非负、无上界，缺省 1；弹丸是厘米级的燃烧体，在 1 m 以外张角都在 1° 以下，拉丝只在贴近掠过时出现、随弹丸一闪即灭，见物理化设计 §3.7）。仓库内各弹种按 §4.2 的锚点写入了显式值（7.62 → 3.0、12.7 → 0~3.0、30 → 4.5~6.6、50 → 5.5~7.0、57 → 6.0~8.0、100 → 5~8、120 → 3.85~8、125 → 5~8、152 → 15.9、`flare_illum` → 1524）。`tracer_glow` 没有弹种写显式值，全部取缺省 1.0；`tracer_glare` 只有 `flare_illum` 写了 2.5（臂长按开方、臂根亮度按线性一起放大：30 m 处 9.4° → 14.8°、臂根 0.22 → 0.55，白昼天空下也压得住背景），其余弹种取缺省 1.0。验收载体是官方内容包的 `machine_max:flare_illum` 与调试物品 `machine_max:flare_test`（见该设计文档 §15.6）。
- **客户端死条目保留一 tick**：`deadRetained` 让死条目多留一次清理扫描，`postTickAndSync()` 在这个 tick 把命中点用作普通位姿插值的右端样本。出膛即命中时左端是出膛点，飞行时长为零，线长仅由已插值的位移限制。保留时长由该标记而非 `lifetime` 决定：死条目的寿命恒定不变。

## 反模式

- **严禁主线程直接写入 SoA 数组**：所有位置/速度变更必须在物理线程完成。
- **严禁破坏数组一致性**：添加/删除时漏操作一个数组 = 数据错位 Bug。
- **严禁在主线程调用 `updateProjectiles()`**：服务端积分必须在物理线程（Bullet 步进）内。
- **严禁把触发体建在客户端**：位姿无人刷新、判定无人查询，只是白占一个刚体。
- **严禁绕过 BFHurtAPI**：统一弹道管线，不要直接调用 `entity.hurt()`。
- **严禁混 JME/JOML**：物理侧用 JME，渲染侧用 JOML。

## 参考文件

- `docs/wiki/5-物理与战斗机制/5.7-投射物.md` — 投射物系统现行说明
- `docs/plan/进行中/武器系统-投射物弹道预测与区块预载设计.md` — 飞行期间的地形区块预载（开火瞬间的首段预约 + 每 tick 一轮的视界行走 + 高程索引过滤），主体已接入，余 `needsReplan` 与两条 GameTest
- `docs/plan/已实现/武器系统-投射物拦截与受击判定计划.md` — 投射物拦截与受击判定计划
- `docs/plan/进行中/武器系统-组件化投射物与类型体系设计.md` — 组件化投射物、引信与战斗部设计
- `docs/plan/已实现/武器系统-制导组件实现备忘.md` — 制导组件实现备忘
- `docs/wiki/4-子系统详解/4.8-武器系统.md` — 武器子系统与弹药供给/装填
