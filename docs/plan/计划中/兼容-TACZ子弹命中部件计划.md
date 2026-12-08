# 兼容-TACZ子弹命中部件计划

**状态**：已实施。Gradle 依赖（`gradle.properties` 的 `tacz_version`、`repositories.gradle` 的 `implementation`）与命中路由都在树上：四个开发 run 会把 TaCZ 当普通 mod 载入，TaCZ 在场时子弹打到载具按部件结算。实机已确认打装甲掉耐久、命中反馈正常（第 6 节 T01），其余手测项未做。残骸准入（3.5 候选准入）、枪击击杀代发（3.5 击杀分流）与「TaCZ 缺席时只有判定类被加载」都做过编译与 `runGameTestServer` 验证（T07/T08），但没有实机手感验收。

**本文自包含**：不要求读者先读任何其它文档，也不要求了解本文的任何旧版本。引用本仓库源码时按 `路径#符号` 给出坐标，引用 TaCZ 时按 `类#方法` 给出坐标（TaCZ 源码可从 CurseMaven 坐标 `curse.maven:timeless-and-classics-zero-1028108:9454361` 的 jar 反查，或在 TACZ 仓库 `1.21.1` 分支对照）。

## 1. 背景

### 1.1 TaCZ 的子弹判定链

TaCZ 的子弹 `com.tacz.guns.entity.EntityKineticBullet extends Projectile`，判定全部发生在服务端 `onBulletTick` 内（客户端只有曳光表现）：

```
EntityKineticBullet#tick
  → #onBulletTick                          （`if (!level().isClientSide())` 之内）
      startVec = position()
      endVec   = startVec + getDeltaMovement()
      BlockRayTrace.rayTraceBlocks            → 命中方块时把 endVec 截到方块命中点
      pierce <= 1 或 explosion
        ? EntityUtil#findEntityOnPath         → 单个 EntityResult（按距离取最近）
        : EntityUtil#findEntitiesOnPath       → EntityResult 列表（不排序）
          每个候选都经 EntityUtil#getHitResult：
              isBulletDamageIgnored             → 忽略名单
              队友判定（IGNORE_TEAM_FRIENDLY_FIRE）
              HitboxHelper.getFixedBoundingBox  → 实体包围盒 + 速度外扩 + 延迟补偿
              AABB#clip(startVec, endVec)       → 命中点（线段上的点）
          收集：if (entity.isAlive())            → 才算候选（见 3.5）
      → #onHitEntity（逐个结果）
          → EntityHurtByGunEvent.Pre
          → #tacAttackEntity
              hitPart.hurt(nonApSource, damage * (1 - armorIgnore))
              hitPart.hurt(apSource,    damage * armorIgnore)
          → pierce--；pierce < 1 或 explosion → discard()
      → #onHitBlock（endVec 上确实有方块命中时）
```

三条性质决定了兼容层的形状：

1. **整条链不碰原版命中设施**：不调用 `Projectile#onHit`、不发布 `ProjectileImpactEvent`、不使用 `ProjectileUtil`。`mixin/ProjectileMixin` 打在 `Projectile#onHit` 上，对一个从不被调用的方法是空转。
2. **命中结果是 TaCZ 自己的 `EntityResult`**，只有三个字段：`entity`、`hitVec`、`headshot`（`getEntity()` / `getHitPos()` / `isHeadshot()`）。它不含 SubPart、不含 HitBox、不含法线，构造器是 public 的。
3. **排序依据是 `startVec.distanceTo(hitVec)` 升序**。单目标路径边遍历边取最小；多目标路径 `findEntitiesOnPath` 内部不排序，由 `onBulletTick` 做一次部分选择排序，只保证前 `pierce` 位有序。`hitVec` 一定落在线段上，所以这个距离与射线参数单调等价。

### 1.2 本仓库现有的投射物路径

原版投射物打到载具代理时走：

```
ProjectileUtil 选中 MMVehicleEntity（包围盒 = 整车 getActorBounds()）
  → ProjectileImpactEvent
  → PartHitHandler#onProjectileHit     复核最近有效 SubPart，未命中则取消事件（箭继续飞）
  → 把命中点 / 法线 / HitBox / SubPart 写进 IProjectileMixin 的四个字段
  → MMVehicleEntity#hurt
  → #hurtProjectile                    读四个字段，构造 BFDamageContext，交 BFDamageApi#hurt(SubPart, ctx)
```

补充路径 `PartHitHandler#onProjectileTickPost` 只对「本 tick 没进统一求交、也没产生命中事件」的投射物执行，且第一行就 `if (projectile.isRemoved()) return`。

### 1.3 只按包围盒判定的后果：打得中、不掉耐久

TaCZ 的 AABB 求交会选中载具代理（整车包围盒，`isPickable()` 为真），`tacAttackEntity` 的两次 `hurt` 也确实落到 `MMVehicleEntity#hurt`，然后走进 `#hurtProjectile`。那里第一件事是读 `IProjectileMixin#machine_Max$getHitSubPart()`——TaCZ 不写这个字段，取到 `null` 后 `belongsTo` 校验失败，返回 `false`。两次调用各空一次，观感就是「打得中、不掉耐久」。

`PartHitHandler#onProjectileTickPost` 救不回来：TaCZ 在同一个 tick 内就 `discard()` 了子弹，兜底路径被 `isRemoved()` 早退。

`MMVehicleEntity` 没有实现 `BFHurtTarget` / `BFHitResolver`，BallisticsFramework 的 `BFHurtInterceptor` 五个分支全部落空，拦截器也不参与这条链。

## 2. 目标行为

| 场景 | 期望 |
| --- | --- |
| 射线命中代理包围盒、但在物理快照上没有命中任何 SubPart | 这个候选**视为未命中**：不产生伤害、不消耗 `pierce`、子弹继续飞，行为与原版箭在同样情形下一致 |
| 射线命中某个 SubPart | 精确命中点 / 法线 / HitBox / SubPart 写入 `IProjectileMixin`，伤害经既有 `#hurtProjectile` 结算；TaCZ 的 AP 拆分、距离衰减、爆头标志、爆炸弹逻辑、枪击事件全部保留 |
| 候选是普通生物或其它模组实体 | 原样放行，判定结果与安装本模组前完全一致 |
| 已摧毁载具的残骸 | 载具被摧毁后 HP 归零、零件几何仍在场，残骸仍要能被命中：照常扣零件耐久、按既有规则加速零件销毁倒计时，并在零件被摘完之前继续挡子弹（见 3.5） |
| 打在残骸上的命中 | 按受击反馈，不按击杀反馈（TaCZ 的击杀准星、击杀计数与击杀音效不因补枪而刷）；载具被摧毁的战果由本模组的 `VehicleDestroyReward` 结算 |
| 目标不是部件宿主（例如 TaCZ 打靶实体） | 原样放行 |
| 客户端 | 不参与。TaCZ 的客户端子弹是纯表现实体，兼容层不碰 |
| TaCZ 未安装 | 全部关闭，模组照常启动 |

第 1 行是硬要求：**只命中包围盒不算命中**，这一条排除了所有「事后把伤害改成 0」的形态，因为 TaCZ 的 `discard()` 不由伤害结果决定。

## 3. 设计

### 3.1 注入点：`EntityUtil#getHitResult` 的 RETURN

`protected static EntityResult getHitResult(Projectile bulletEntity, Entity entity, Vec3 startVec, Vec3 endVec)` 是**逐候选**的判定函数：入参里有候选实体与本 tick 的线段，返回值就是「这个实体是否被命中、打在哪、是否爆头」。

在它的 RETURN 处改写结论，等于**只替换对这一个候选的判定**，而不是替换整轮选择。四条理由：

| 理由 | 说明 |
| --- | --- |
| 其它候选不受影响 | 同一 tick 里排在后面的生物仍会被正常判定。若改成在 `findEntityOnPath` 的 RETURN 处把整轮结果置空，高速弹（约 15 格/tick）会直接穿过车后的目标 |
| TaCZ 的过滤已经跑过 | 忽略名单、队友判定、`getFixedBoundingBox` 的延迟补偿与速度外扩都在本方法内、在 RETURN 之前完成。在这里改写不必复制它们，也就不会随 TaCZ 配置漂移 |
| 两条消费路径共用 | `findEntityOnPath`（`pierce <= 1` 或爆炸）与 `findEntitiesOnPath`（`pierce > 1`）都调本方法，一处注入覆盖两种分支 |
| 返回 null 的语义正好是「未命中」 | TaCZ 对 null 的处理就是跳过该候选：不进 `hitEntities`，不 `discard`，不扣 `pierce` |

被否决的注入点：

| 方案 | 否决理由 |
| --- | --- |
| `EntityUtil#findEntityOnPath` 的 RETURN | 只能看到胜出的那一个结果；置空等于把这一 tick 的全部候选作废，车后目标会被跳过 |
| `EntityKineticBullet#onHitEntity` 的 HEAD | 改不了选择：包围盒假阳性已经产生结果，改不掉随后的 `discard()`，子弹仍在空中消失 |
| `EntityKineticBullet#onBulletTick` | 需要重做整段选择与排序，改动面最大，收益与 3.1 相同 |
| `EntityHurtByGunEvent.Pre` 事件 | 在选择之后触发，`setCanceled(true)` 或把伤害改成 0 都拦不住 `discard()`；且「没选中任何人」的情形它根本不会触发 |
| `ITargetEntity#onProjectileHit` 公开接口 | 不用 mixin，但它会让 TaCZ 走「打靶直接返回」分支，顶掉自己的伤害应用：AP 拆分（`armorIgnore` 是私有字段、无 getter）、爆头倍率、点燃、爆炸弹、`EntityKillByGunEvent` 全部失效 |

### 3.2 三态语义

改写只发生在「候选是部件宿主」这一种情形，其余一律原样返回：

```
result = 原返回值
if (result == null) return result;                       // TaCZ 自己的过滤已经判过，保持不动
vehicle = (entity instanceof MMVehicleEntity actor) ? actor.getVehicleCore() : null
if (vehicle == null || !actor.canBeHitByProjectile()) return result;   // 非部件宿主，放行

hit = 沿 [startVec, endVec] 在本载具上取最近有效 SubPartRayHit
if (hit == null) cir.setReturnValue(null);               // 只命中包围盒 → 未命中
else             cir.setReturnValue(new EntityResult(entity, hit.point(), false));
```

要点：

- **只收窄，不放宽。** 原返回值为 null 时不做任何补救。对载具来说这不丢能力：代理包围盒是整车外接盒、包含全部部件，只要射线能打到部件，TaCZ 的 AABB 就一定已经选中了它。对将来「部件伸出宿主包围盒」的装配体（见 3.8），这条形态不够用，属于另一次改动。
- **替换而不是追加。** `EntityResult` 没有任何去重机制，同一个实体出现两条结果会让 `tacAttackEntity` 被调两次、`pierce` 多扣一次。`setReturnValue` 天然是替换。
- **爆头标志传 `false`。** 载具的 `getEyeHeight()` 没有「头」的含义，TaCZ 那套「眼睛高度 ±0.25」的默认判定对载具无意义。
- **`hitVec` 用精确命中点。** 它同时决定距离衰减（`#getDamage(hitVec)`）、`TacHitResult#getLocation()` 与爆炸弹的起爆点，换成线段上的真实交点比包围盒交点更准。

### 3.3 几何写入：`EntityKineticBullet#onHitEntity` 的 HEAD

`protected void onHitEntity(TacHitResult result, Vec3 startVec, Vec3 endVec)` 的入参里已经有本 tick 的完整线段和已经胜出的目标，在这一步再求交一次并写四个字段：

```
vehicle = 按 result.getEntity() 解析出的 VehicleCore
hit = 沿 [startVec, endVec] 在本载具上取最近有效 SubPartRayHit
if (hit != null) 把 point / normal / hitBox / subPart 写进 IProjectileMixin
```

**为什么不写在 `getHitResult` 里。** 那个方法对每个候选各调一次，调用顺序是 `level.getEntities` 的遍历序（区块存储序），不是距离序。在那里写字段，远处的车可能先写、更近的车后写，最终写进去的 SubPart 属于另一辆车。`#hurtProjectile` 的 `belongsTo` 会挡住错伤（不会打错车），但结果是静默 0 伤害。

**为什么用整段 `[startVec, endVec]` 而不是缩到 `result.getLocation()`。** 两者在几何上都成立；用整段的好处是重新求交的输入与 3.2 的选择阶段完全一致，两处的结论不会因为取点方式的差异而分歧。代价是每次落弹多一条 `rayTestDp`，量级上可以忽略（落弹那一 tick 才有）。

**`pierce > 1` 时天然正确。** `onHitEntity` 是逐个目标调用的，每次调用都把字段重写成当前目标的几何，而该目标的两次 `hurt` 就在这次调用内部发生，所以槽里的值永远对应当前正在被伤害的那个代理。

### 3.4 求交与代理解析

- 射线：`RayQueryContext.begin(level, bullet, startVec, endVec, null)`，内部走 `SparkLevel.getPhysicsLevel(level).getWorld().getWorldSnapshot().rayTestDp`（只读物理快照，主线程安全）。物理世界不可用时返回空结果，与既有路径同一套容错。
- 取命中：`nearestSubPartHitForVehicle(vehicle, actor -> actor.canBeHitByProjectile())`。谓词与 `PartHitHandler#isCandidatePart` 等价（`getVehicleCore() != null && canBeHitByProjectile()`），保证「原版箭打不中的部件，TaCZ 也打不中」，两套判定不会分叉。
- 过滤继承：载具资格 `ObjectManager#canInteractWithVehicle`、零件资格 `ObjectManager#canInteractWithObject`、命中箱可拾取性 `SubPart#findPickableHitBox`（`RayHitResolver` 内部），兼容层不重复判定。
- 不调 `withTerrain()`：`endVec` 已经被 TaCZ 的 `BlockRayTrace` 截在方块命中点上，再 clip 一次是重复劳动。
- 线程：`onBulletTick` 与 `onHitEntity` 都在服务端主线程（实体 tick），`WorldSnapshot` 射线正是为主线程设计；客户端分支在 TaCZ 内部就被 `isClientSide` 挡掉。

### 3.5 残骸期：候选准入与击杀分流

载具被摧毁时 `VehicleCore#markDestroyed`（`common/mech/vehicle/VehicleCore.java#markDestroyed`）只做三件事：置摧毁标记、把**载具**HP 置 0、给每个 SubPart 打摧毁标记并启动各自的销毁倒计时。零件耐久一点没动，几何与刚体也留在场上，零件逐个被摘掉、载具注销之前，残骸仍有耐久可扣、仍能挡弹。卡住它的是 TaCZ 的两道门槛：

| 门槛 | TaCZ 位置 | 后果 |
| --- | --- | --- |
| `entity.isAlive()` | `EntityUtil#findEntityOnPath` / `#findEntitiesOnPath` | `LivingEntity#isAlive()` 是「未移除且血量 > 0」，残骸血量已为 0，整辆车掉出候选，子弹从残骸上飞过去 |
| `livingCore.isDeadOrDying()` | `EntityKineticBullet#onHitEntity` 末尾 | 用它分流 `EntityKillByGunEvent` 与 `EntityHurtByGunEvent.Post`；残骸恒为真，于是补枪的每一发都会派发击杀事件与 `ServerMessageGunKill` |

两处门槛都是 TaCZ 的判据，所以在 TaCZ 这一侧改，`MMVehicleEntity` 的存活语义保持原版不变。

**候选准入。** 两个收集方法各注入一处 `@Redirect`，把那次 `Entity#isAlive()` 换成本模组的判据：

```
entity.isAlive() || (entity instanceof MMVehicleEntity actor && actor.canBeHitByProjectile())
```

`canBeHitByProjectile()` 正是原版箭矢的候选入口（`Projectile#canHitEntity` → `Entity#canBeHitByProjectile`，本模组覆写为 `isPickable()`），残骸在原版投射物下本来就通过。这一改只是把 TaCZ 的判定对齐到原版已有的判定，不引入新的准入条件，也不改变「只收窄、不放宽」的总体立场：放宽只发生在 TaCZ 的候选收集这一层。

**击杀分流：TaCZ 的判据在载具上不成立。** 本模组的伤害是入队结算的（`SubPart#accumulatedHits` → `SubPart#settleAccumulatedDamage` → `IPartAssembly#onPartDamage`），`hurt` 返回时零件耐久与载具 HP 都还没变。TaCZ 却在 `onHitEntity` 末尾用 `livingCore.isDeadOrDying()` 判断「这一发是否打死目标」：致命那一发看见的仍是活着的载具，之后补枪打残骸时每一发都看见「已经死了」。结果是真正的击杀没有击杀反馈，而残骸上的每一发都在刷击杀准星、击杀计数与击杀音效。

因此 `onHitEntity` 里那次 `LivingEntity#isDeadOrDying()` 也换一处 `@Redirect`：目标是载具代理时一律返回 `false`，载具的命中全部走 `EntityHurtByGunEvent.Post`；真正的击杀事件改在结算侧由 `TaczGunKill#postVehicleKill` 代发一次：

| 项 | 取值与来路 |
| --- | --- |
| 触发点 | `VehicleCore#onPartDamage(AbstractPart, List)` 里识别出跨零的 `fatalHit` 之后（在此之前 `splitFragment` 已排除分裂残件） |
| 只对枪击发 | 致命那一笔的 `BFDamageContext#source()` 直接实体必须是 `EntityKineticBullet`。撞击、本模组自己的投射物、爆炸弹的爆炸伤害（直接实体不是子弹）都不会发，也就不会伪造枪击事件 |
| 事件 | `EntityKillByGunEvent`（`LogicalSide.SERVER`）：`bullet` 取伤害源的直接实体，`killedEntity` 取 `VehicleCore#getActorEntity()`，`attacker` 取伤害源的 causing entity |
| 枪 id / 伤害 | `bullet.getGunId()`、`bullet.getGunDisplayId()`、`ctx.baseDamage()`（即载具实际收到的那一笔，TaCZ 的 AP 拆分之后） |
| 两个伤害源 | `ModDamageTypes.Sources#bullet(registryAccess, bullet, shooter, false/true)` 重建，与 TaCZ 私有 `createDamageSources` 在普通生物分支上的取值一致 |
| 爆头 | 载具恒非爆头（命中改写时 `EntityResult` 的 headshot 固定为 `false`），倍率取 1 |
| 客户端 | 事件只在服务端总线；射手的击杀准星、计数与音效由 TaCZ 的 `ServerMessageGunKill` 驱动，因此同处一并发出。子弹通常在命中那一 tick 就被 `discard()`，结算时已经离场，此时发 `-1` 而不是它的 id，避免客户端把该 id 解析成之后复用同一 id 的其它实体 |
| 计分 | 独立于事件：同一处随后仍派发 `VehicleDestroyReward`（`RewardSounds.KILL` 提示音与战果横幅）；`EntityKillReward` 刻意跳过 `MMVehicleEntity`，两套战果不重复计分 |

代发是本兼容层与共通代码之间唯一的直接调用：`VehicleCore` 只调 `TaczCompat#isLoaded()` 与 `TaczGunKill#postVehicleKill`，前者不含任何 TaCZ 类型，后者所在的类只在判定为已安装时才被加载。判定与实现必须分成两个类——**类加载会把整个类的方法一起校验，方法体里出现 TaCZ 类型就足以让这个类在缺席环境下加载失败**（实测见 6 节 T07）。

被否决的方案：

| 方案 | 否决理由 |
| --- | --- |
| 改 `MMVehicleEntity#isAlive()` / `#isDeadOrDying()` 的语义，让残骸算存活 | 这两个方法是原版的存活判据，AI 敌对目标筛选（`EntityTarget#isValid`）、实体碰撞（`CollisionHandler`）、死亡动画与其它模组的存活判定都读它们。为一个子弹候选把它们改成「血量 0 也算活着」，等于让残骸在全局范围内冒充活物，AI 会一直把它当成有价值的目标继续追打 |
| 在命中瞬间判断「这一发是否致死」后照旧让 TaCZ 发事件 | 判据在那一刻不可能成立：伤害入队，HP 未变。想补救只能在 `onHitEntity` 的 HEAD 记一个「打之前是不是残骸」的标记，但致命那一发打之前是活的，于是真正的击杀仍然发不出事件 |
| 只在 `EntityUtil#getHitResult` 里改 | 那个方法在候选已经选中之后才被调用；残骸根本没进候选，改不到 |
| 只改 `findEntityOnPath` | `pierce > 1` 走的是 `findEntitiesOnPath`，高穿透弹会漏 |
| 不处理击杀分流，接受补枪刷击杀 | 客户端每次都会打击杀准星、翻击杀计数、播击杀音效，而残骸那几枪并没有打死任何东西 |

两处注入都靠 `defaultRequire: 0` 兜底：TaCZ 改了方法签名就退化为「残骸打不中」（回到安装本模组前的观感），正常命中不受影响。

### 3.6 混入与门控

| 项 | 取值 |
| --- | --- |
| 配置文件 | `src/main/resources/machine_max.tacz.mixins.json`，与既有两份 config 并列 |
| `required` | `false`。TaCZ 缺席时不因「没有任何混入应用成功」而报错 |
| `injectors.defaultRequire` | `0`。TaCZ 版本变化导致注入失败时退化为「兼容关闭」，而不是启动崩溃 |
| `remap` | `false`。TaCZ 是被加载的 mod 类，不参与 Minecraft 的映射重写；注入点用完整描述符定位，签名变了就是注入失败 |
| 注册 | `META-INF/neoforge.mods.toml` 增加一条 `[[mixins]] config="${mod_id}.tacz.mixins.json"` |
| 加载顺序 | `neoforge.mods.toml` 声明 `modId="tacz"`、`type="optional"`、`ordering="AFTER"`：装了 TaCZ 时本模组后加载，没装时忽略。版本范围取 `*`，不拿版本号卡人——卡版本只会把「能跑但少一条日志」放大成「整个模组不加载」 |
| TaCZ 缺席 | 目标类从不加载，混入自然不应用，不需要 `MixinConfigPlugin` 之类的运行期门控 |

加载顺序声明不改变混入的应用时机：混入在目标类首次加载时应用，与 mod 加载顺序无关。`defaultRequire: 0` 的代价是「签名变了静默失效」，对应的观测手段是实机验收（打一枪看是否掉耐久），不额外加启动自检代码。

### 3.7 文件清单

```
src/main/java/io/github/sweetzonzi/machine_max/compat/tacz/
├── TaczCompat.java                     安装判定（isLoaded 缓存），不含任何 TaCZ 类型
├── TaczGunKill.java                    结算侧代发枪击击杀（postVehicleKill），引用 TaCZ 类型，只在已安装时加载
└── mixin/
    ├── EntityUtilMixin.java            getHitResult 的 RETURN；findEntityOnPath / findEntitiesOnPath 的 isAlive 准入；自带代理解析与快照射线
    └── EntityKineticBulletMixin.java   onHitEntity 的 HEAD；自带射线与四字段写入；isDeadOrDying 的击杀分流
src/main/resources/machine_max.tacz.mixins.json
```

代发在共通侧的调用点只有一处：`common/mech/vehicle/VehicleCore.java#onPartDamage(AbstractPart, List)`，形式是 `if (TaczCompat.isLoaded()) TaczGunKill.postVehicleKill(this, fatalHit);`。

隔离约束：两个混入类与 `TaczGunKill` 导出 TaCZ 类型，三者都只在 TaCZ 已安装时才可能被加载（混入的目标类不存在就不应用，`TaczGunKill` 只在 `isLoaded()` 为真时被调用）；`TaczCompat` 只用 `ModList`、不含任何 TaCZ 引用，可以随时加载。求交与几何写入是这两个混入各自的 `@Unique` 成员：两处一共十来行，抽成公共类只会多一层跨包依赖，也会让「哪里写几何」有两处名字可选。

### 3.8 不在本期范围：ARMS-Core 的非载具装配体

ARMS-Core 的装配体（`ArmsCore implements IPartAssembly`）不打载具代理，它的代理实体是**玩家本身**：玩家实现了 `BFHitResolver`，TaCZ 的 `hurt` 由 `BFHurtInterceptor` 的情况 3 接管，沿 `BFHitResolver#searchRay` 的投射物分支（起点取子弹坐标、方向取 `getDeltaMovement`）自行求交并路由到零件。也就是说它的伤害链已经闭合，缺的是另一件事：**候选准入**。

玩家碰撞箱是 `0.6 × 1.8`，机体几何会伸出这个盒子，落在盒外的肢体 TaCZ 根本不会选中玩家，`hurt` 不会被调用，兼容层也没有可改写的返回值。要覆盖它必须**放宽**候选（在原判定为 `null` 时也返回非 `null`），而放宽会绕过 TaCZ 的忽略名单与队友判定，需要一并补齐。

本期不做，理由是没有实机测试条件；后续接入时改动落在两处：代理解析改经 `IPartAssembly` 上的宿主实体访问器（默认 `null`，`VehicleCore` 与 `ArmsCore` 各自覆写），以及 3.2 的「只收窄」扩展成「按装配体放宽」。两者都不触碰 TaCZ 侧的混入位置。

## 4. 语义边界

| 项 | 结论 |
| --- | --- |
| 穿透语义 | `#hurtProjectile` 用 `createContext(source, amount, amount, ...)`，即每次 `hurt` 的 `penetration` 等于该次金额。TaCZ 的 AP 拆分因此变成「两笔各自按全额穿深」，非穿甲那一笔比 TaCZ 本意更能穿。量级上影响很小：穿深单位是 mm，30 伤害的子弹就是 30 mm，百毫米级装甲照常挡住，差异只在几毫米薄板与无装甲目标上 |
| 命中距离 | TaCZ 的距离衰减表按 `hitVec` 到发射点的距离取值，`hitVec` 换成精确交点后，衰减档位按真实命中位置判定 |
| 爆炸弹 | TaCZ 自带实现：`ProjectileExplosion extends Explosion` 由 `ExplodeUtil#createExplosion` 驱动，不经 `Level#explode`，但伤害源仍是原版的 `DamageTypes.EXPLOSION` / `PLAYER_EXPLOSION`，所以落到载具代理时走 `MMVehicleEntity#hurt` 既有的爆炸分支（`hurtExplosion`：从起爆点向每个 HitBox 中心打带地形遮挡的射线，伤害均分给直接命中的框），与本模组的 TNT / 火箭弹一致，兼容层不为它加任何东西。起爆点有三处：命中实体时取 `result.getLocation()`（即本方案改写后的精确交点）、命中方块时取方块命中点、延时装药在弹体当前位置。爆炸弹固定走单目标路径（`pierce <= 1 \|\| explosion`），不会进 `findEntitiesOnPath` |
| 爆炸弹打空域 | 候选被判为未命中 → 不产生实体命中 → 不在包围盒上起爆；子弹继续飞，在后方方块处按 `onHitBlock` 起爆，或在延时引信耗尽时于弹体位置起爆 |
| 方块遮挡 | 由 TaCZ 的 `endVec` 提供，兼容层不加地形 |
| 同乘射击 | 不特殊处理，沿用 TaCZ 自身判据：单目标路径排除 `isPassengerOfSameVehicle(owner)` 的实体，多目标路径只排除 `owner.getVehicle()`。载具代理不是乘客，所以乘车朝自己车体开火仍会命中，这是 TaCZ 的既有行为 |
| 其它模组改目标 | 有模组在 `EntityHurtByGunEvent.Pre` 里 `setHurtEntity` 改到另一个代理时，字段里仍是原目标的几何，`belongsTo` 挡住后表现为 0 伤害而不是错伤 |
| `PartHitHandler` / `ProjectileHitCoverage` | 不修改。TaCZ 子弹仍会经过它们的 tick 簿记，但其兜底路径因 `discard()` 后的 `isRemoved()` 不触发，与现状一致 |
| 已摧毁载具的残骸 | 载具被摧毁只给零件打摧毁标记、不清空零件耐久，代理血量则归零；`LivingEntity#isAlive()` 是「未移除且血量 > 0」，TaCZ 在 `EntityUtil#findEntityOnPath` / `#findEntitiesOnPath` 里用 `entity.isAlive()` 收集命中，于是残骸整辆掉出候选。兼容层在 TaCZ 侧把这两处准入换成 `canBeHitByProjectile()`（3.5），`MMVehicleEntity#isAlive()` / `#isDeadOrDying()` 保持原版语义。残骸由此继续挡子弹（当掩体）、继续吃命中：耐久照常下降，并按 `subPartDestroyAdvanceTicksPerDamage` 加快零件销毁倒计时 |
| 载具被枪击摧毁 | 枪击击杀事件与客户端击杀通知由本模组在结算侧代发一次（3.5）：`EntityKillByGunEvent`（服务端）+ `ServerMessageGunKill`（射手侧准星、计数、音效）。同一处仍派发 `VehicleDestroyReward` 计分，两套战果不重复计分 |
| 爆炸弹打爆载具 | 不发枪击击杀事件：TaCZ 的爆炸伤害直接实体不是子弹，代发的前提是「致命那一笔的直接实体是 `EntityKineticBullet`」。计分照常 |
| 残骸上的命中 | 不产生击杀事件：载具被摧毁时 HP 已归零，结算侧不会识别出第二次跨零，TaCZ 侧的击杀分支也已改判为受击 |
| 客户端 | 不参与命中判定 |

## 5. 风险与对策

| 风险 | 对策 |
| --- | --- |
| TaCZ 版本升级改了 `getHitResult` / `onHitEntity` 的签名或语义 | `defaultRequire: 0` 让失败退化为兼容关闭；升级 TaCZ 时按 3.1 / 3.3 / 3.5 的注入点复查，并跑第 6 节的验收 |
| 同一个代理被算两次 | 3.2 用 `setReturnValue` 替换而非追加；不复用「在原结果之后补一条」的形态 |
| 几何槽串味 | 3.3 在每个目标各自的 `onHitEntity` 里重写；`#hurtProjectile` 的 `belongsTo` 与 `BFDamageApi` 的上下文校验作为兜底 |
| 每 tick 射线开销 | 只在候选是部件宿主时发一条，落弹那一 tick 再加一条。空域飞过时每 tick 一条；慢速弹在包围盒内停留多个 tick 时，总开销随停留 tick 数线性增长，单 tick 上界固定为一条 |
| 许可 | TaCZ 为 GPL-3.0。兼容层独立撰写，只引用公开类与事件、不复制 TaCZ 方法体；注入点只按方法名与描述符定位 |
| 混入静默失效 | 没有启动期日志可看，靠验收 T01（打一枪不掉耐久就是失效）与 T07（不装 TaCZ 时的启动）发现 |
| 载具击杀的枪击事件 | 事件与客户端通知都从结算侧代发（3.5），字段全部取自子弹与致命那一笔的伤害源；只有爆头倍率取固定 1（载具恒非爆头）。代发是共通代码对兼容层唯一的调用，签名不含 TaCZ 类型 |
| TaCZ 缺席时的类加载 | 类加载会把整个类的方法一起校验：方法体里出现 TaCZ 类型，这个类在缺席环境下就会抛 `NoClassDefFoundError`，与「那段代码有没有被执行」无关。因此判定（`TaczCompat`，只用 `ModList`）与实现（`TaczGunKill`）必须分两个类，共通代码只引用判定类。T07 用 `compileOnly` 实测过这条 |

## 6. 验收

| 编号 | 方式 | 判据 |
| --- | --- | --- |
| T01 | `runClient` | 召唤载具，用高射速枪打装甲板：零件耐久下降，命中火花出现在装甲面、方向正确，TaCZ 的命中反馈正常 |
| T02 | `runClient` | 打车轮：命中箱是轮子而不是「装甲最厚的那块」 |
| T03 | `runClient` | 瞄准炮塔上方空域（包围盒内、无几何）：子弹与曳光**穿过**，不消失、不消耗 `pierce`、载具不掉耐久 |
| T04 | `runClient` | 让车停在一只羊后面，从侧面打穿包围盒空域：羊中弹（检验同 tick 的其它候选未被一并作废） |
| T05 | `runClient` | 换高穿透弹打同一辆车：`pierce` 消耗与穿透表现与打普通生物一致 |
| T06 | `runClient` | 装爆炸弹：命中装甲时起爆点在装甲面上；打空域时子弹穿过后在后方方块处起火 |
| T09 | `runClient` | 把一辆车打爆后继续朝残骸打：仍有命中火花与 TaCZ 的受击反馈，零件耐久继续下降、零件销毁倒计时明显加快；残骸挡得住子弹（后方生物打不到）；TaCZ 的击杀准星、计数与音效只在打爆那一刻出现一次，之后补枪不再刷 |
| T10 | `runClient` | 装爆炸弹打一辆车直到摧毁：载具照常被摧毁并计分，但不出现枪击击杀的准星与音效（爆炸伤害的直接实体不是子弹）；正面枪击摧毁时准星、计数、音效各出现一次 |
| T07 | `runGameTestServer` | 把 TaCZ 从运行期类路径移走（`implementation` 临时改 `compileOnly`）后跑全套：无 `NoClassDefFoundError`、无混入应用失败，只有两条「`@Mixin target ... was not found`」的 WARN；打破这条判据的表现是 `trackandvehiclecreditthresholdhits` 报 `com.tacz.guns.entity.EntityKineticBullet` 的 `NoClassDefFoundError` |
| T08 | `runGameTestServer` | 既有用例的通过与失败集合与改动前一致（命中路由不挂任何原版投射物钩子）。**两种口径要分开记**：TaCZ 在场时 AI 目标族有 26 个用例红（与本次改动无关，改动前后一致，且同一套用例在 TaCZ 缺席时全绿）；TaCZ 缺席时 225 个用例全绿 |

T01–T06、T09 与 T10 需要枪械与实机手感，只能手测：T01 已实测通过（打装甲掉耐久、命中反馈正常），其余待做。T07 已实测通过（TaCZ 缺席时 225 个用例全绿，见 5 节类加载一条），T08 已按两种口径记录。`EntityKineticBullet#getDamage` 在 `damageAmount` 为空时恒为 0，所以不做「构造一支真枪打靶」的自动化断言——那需要枪械 JSON 与射击流程，属于内容而不是兼容层契约。

## 7. 已定与后续

1. **非穿甲那笔的穿深**：采用 `penetration = amount`（与既有投射物路径一致）。要把非穿甲那笔压到 0 就得按 TaCZ 的伤害类型 id 分支，要把两次 `hurt` 合成一笔就得靠金额比例反推私有的 `armorIgnore`；两者都比「几毫米薄板少穿一点」的误差更贵。
2. **TaCZ 依赖声明**：`neoforge.mods.toml` 已声明 `tacz` 为 `type="optional"`、`ordering="AFTER"`、版本范围 `*`。混入在目标类首次加载时应用、与加载顺序无关，声明只表达「装了就先加载 TaCZ」；版本范围不收紧，免得 TaCZ 小版本变化把整个模组挡在门外。
3. **ARMS-Core 的接入时间线**：见 3.8，等有实机测试条件后再开。
