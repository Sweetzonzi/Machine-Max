# common/mech/projectile/ — 数据驱动投射物系统

**范围**：SoA 投射物管理器、弹道投射物、运动学触发体、制导/战斗部组件与 BallisticsFramework 集成。推进段表、3D 模型、尾迹粒子、枪口火光与曳光光照字段详表见 [docs/dev/projectile-reference.md](../../../../../../../../../../docs/dev/projectile-reference.md)。

## 快速定位

| 任务 | 文件 | 说明 |
| --- | --- | --- |
| SoA 主循环与地形预载 | `ProjectileManager.java` | 三趟物理主循环、快照发布与主线程队列刷新 |
| 弹道、命中与受击语义 | `BallisticProjectile.java` | `onTerrainHit`/`onPartHit`/`onEntityHit`、`BFDamageHandler` + `BFHurtTarget` |
| 投射物类型与字段 | `ProjectileType.java`、`type/BallisticProjectileType.java` | JSON `"type": "ballistic"`、外弹道/终点/受击/命中检测/视觉配置 |
| 运动学触发体 | `ProjectileHitBox.java` | 零质量运动学刚体（`PhysicsHost` + `BFHitResolver`），仅服务端创建 |
| 制导律 / 战斗部效果 | `component/guidance/`、`component/effect/` | 实现 `GuidanceLaw` / `WorldEffect` 并在对应 CODEC dispatch 注册 |

## SoA 架构与三趟管线

`ProjectileManager` 以原始数组（`posX[]`、`velX[]`、`typeIndex[]` 等）存储数据并用 swap-remove 做 O(1) 删除。**新增 SoA 字段必须在 `addProjectileInternal()`、`swapRemove()`、`ensureCapacity()` 三处同步维护**。

```
物理线程（100 Hz）：ProjectileManager.prePhysicsTick(physicsLevel)
  ├── forEachPrePhysicsTick()
  ├── updateProjectiles(physicsLevel)  # 仅服务端，三趟顺序不可颠倒
  │     ├── 趟一 推进：死条目清扫 → 运动积分（重力/阻力/推力/制导）→ 写回 SoA
  │     ├── 趟二 同步：将全部 ProjectileHitBox 刷新到本步 SoA 位姿
  │     └── 趟三 判定：rayTest / sweepTest → HitEntry 排序 → BFDamageApi 分派
  └── publishSnapshots(physicsLevel)   # 步末原子发布只读快照表

主线程（20 tps）：
  ├── preTick()：寿命递减 → tryRecreateEntities → 客户端外推(5子步) / 服务端地形预载
  └── postTick()：清理代理实体 → flush 生成/命中/战斗部/制导权威包 → postTickAndSync
```

**硬约束**：趟二（同步全部触发体）必须在趟三（任何命中查询）之前完成，否则拦截弹会按目标上一物理步位姿求交。

## 受击、拦截与伤害归属

- **受击开关与探测原语正交**：`BallisticProjectile.isInterceptable()`（等价于 `vulnerability != null`）控制是否持有 `ProjectileHitBox` 与可掉耐久；`hit_detection`（`ray` / `sweep`）控制自身如何探测目标。`vulnerability.rha` 是硬穿甲门槛，未击穿时默认伤害为 0。
- **伤害归属唯一链**：武器控制器按优先级取首个有乘员座位的乘员（无则回退 `MMVehicleEntity`）→ `FireCommand#shooter` → `BallisticProjectile.owner`（构造参数，客户端恒 `null`，不进网络）→ `BFDamageContext.source(type, direct = proxyEntity, causing = owner)`；同步写入代理实体 `Projectile#setOwner` 与起爆 `EffectContext`。飞行中被击毁殉爆归属为**击毁它的那一击**的 causing entity。不要另建归属字段。

## 关键约定

- **登记顺序**：`addProjectileInternal` 严格按「写完整 SoA 数组 → 登记 `projectileObjIds` → 进 `levelDestroyableObjects` → volatile 写 `count`」执行；构造期初始化 `cachedLifetime` 防主线程误判到期。
- **跨线程队列**：物理线程命中与起爆入队 `ConcurrentLinkedQueue`（`pendingHitSyncs` / `pendingDetonations`），主线程在 `postTick()` 清空。
- **乘员受击**：在座乘员包围盒由 `SeatedPassengerBounds` 按座椅锚点无状态派生；`PartInteractHandler#hurt` 通过 `BFDamageApi.hasContextFor` 放行本管线伤害。
- **碰撞组与清理**：`ProjectileHitBox` 仅服务端创建、属 `CollisionGroups.PROJECTILE` 且 `collideWith = NONE`（射线/扫掠按调用方组白名单过滤），统一随 `destroy()` 摘除。
- **客户端死条目保留**：`deadRetained` 让死条目多留一 tick 供 `postTickAndSync()` 以命中点作为位姿插值右端，保留时长不由 `lifetime` 控制。

## 反模式

- **严禁主线程直接写 SoA 数组或调用 `updateProjectiles()`**。
- **严禁破坏 SoA 数组同步**（漏改任一数组即数据错位）。
- **严禁在客户端创建 `ProjectileHitBox`**。
- **严禁绕过 `BFDamageApi.hurt()` 直接调 `entity.hurt()`**。
- **严禁混用 JME 与 JOML**。

## 参考文档

- [docs/dev/projectile-reference.md](../../../../../../../../../../docs/dev/projectile-reference.md) — 推进段、模型、尾迹、枪口火光与曳光光照字段详表
- `docs/wiki/5-物理与战斗机制/5.7-投射物.md`
- `docs/plan/进行中/武器系统-投射物弹道预测与区块预载设计.md`、`docs/plan/已实现/武器系统-投射物拦截与受击判定计划.md`、`docs/plan/进行中/武器系统-组件化投射物与类型体系设计.md`、`docs/plan/已实现/武器系统-制导组件实现备忘.md`
