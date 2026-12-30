# 投射物视觉、推进与光照字段参考

> 对应源码目录：`src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/`。SoA 硬约束、三趟弹道管线与反模式见同目录 [AGENTS.md](../../src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/AGENTS.md)。

## 一、推进段表（`external.thrust`）

- 必须为**数组**（单对象写法在解码期拒绝），元素字段：`force`（N）、`start`（s，自发射计）、`duration`（s，窗口 `[start, start + duration)`）、`propellant_mass`（kg，缺省 0）。缺省或空数组表示无推力。
- `BallisticProjectileType#getThrustProfile()` 整表折算为 `ThrustProfile.Segment`；有效性、排序与重叠拒绝由 `ThrustProfile` 构造器负责，MM 在 `setRegistryKey()` 捕获重叠并记 error 按无推力处理。
- `external.mass` 为弹体基础质量，出膛质量 = `mass + Σpropellant_mass`。装药在窗口内匀速消耗，`TrajectoryStep#step` 以 `massAt(burnTime, cfg.mass())` 作阻力与推力共同分母。负装药或 `Σpropellant_mass ≥ mass` 由 `ExternalProperties#CODEC` 的 `flatXmap` 在解码期拒绝。详见 `docs/plan/已实现/武器系统-推力分段与变质量计划.md` §零。

## 二、投射物 3D 模型与曳光线

- **姿态与渲染**：`ProjectileManager.postTickAndSync()` 每 tick 将 `transform` 旋转写成速度方向（局部前向 `-Z`，与 `getFrontVector()` 一致）；`ClientProjectileRenderer` 与 `ProjectileEntityRenderer` 经 `DestroyableObject.getWorldPositionMatrix(partialTick)` 做平移 lerp + 旋转 slerp。曳光线沿局部 `+Z` 延伸，长度受已呈现位移与飞行距离估值共同限制，上限 `visual.tracer_length`（默认 2 m，0 隐藏）。
- **模型与贴图**：`visual.model`（`models/projectile/` 下去 `.json`，缺省按弹种注册键同名查找）与 `visual.texture`（缺省按 `textures/projectile/<模型名>.png` 推导，模型名带 `.geo` 时推导名同步带 `.geo`）。取值在 `BallisticProjectile.getDefaultModelIndex()` / `getModelController()`；因 `AnimApplier` 仅处理 `IEntityAnimatable`，投射物模型当前以静态姿态渲染。

## 三、尾迹粒子（`visual.trail_particles`）

- 缺省空列表。`BallisticProjectile` 实现 `IParticleAnchor`：客户端首次 `preTick()` 调用 `ParticleEffects.burstPersistent(level, id, this, "trail")`，锚点位姿返回 `transform`（`-Z` 为弹头指向）、速度返回 `getLinearVelocity()`；`destroy()` 在摘触发体前统一 `ParticleEffects.stopEmitting` 软停（空中已生成烟雾自然消散）。
- 时长与形态全由粒子 JSON 控制：`active_time` 须长于 `max_lifetime + 最大粒子寿命`；按燃烧时间断烟在 `spawn_rate` 写 `variable.emitter_age` 表达式。`spawn_rate ≥ 40/s` 才会做同 tick 出生位姿插值，且满足 `弹速 / spawn_rate < 单块粒子尺寸`（例：70 mm 火箭 148 m/s 配 240/s → 0.62 m；导弹 110 m/s 配 170/s → 0.65 m）。详见 `docs/plan/已实现/武器系统-投射物烟迹与发射烟设计.md`。

## 四、枪口火光（`visual.muzzle_flash`）

由 `client/render/post/MuzzleFlashLightSource`（`MuzzleFlashLightState`，优先级 `MUZZLE_FLASH = 15`，遮挡 `SOURCE_DEPTH` 仅否决星芒）渲染。共通侧 `MuzzleFlashLight#emit` 读弹种配置并通过客户端注入的 `MuzzleFlashSink` 登记，**参数不进网络**；发射器客户端 `onTick` 每 tick 至多登记一条（不按发数累加）。

- 可选字段：`enabled`（默认 true）、`radius`（默认 `-1` = `min(2 m + 15 cm/mm × caliber, 48 m)`，显式 `(0, 64]`，次口径弹芯如 `120mm_m829_apfsds` 显式写 20 m）、`color`（默认 `[255,200,120]`）、`intensity`（`[0,4096]`，默认 90；第一方口径锚点：7.62/12.7→9.9、30→42.3、50→90.3、100→90、120→400）、`glow`（默认 1）、`glare`（**默认 0**，枪口焰为有张角扩展光源）、`duration_ticks`（`[1,40]`，默认 40，观感标定值 6）。详见 `docs/plan/进行中/渲染-屏幕空间光照通用化设计.md` §2.4 与 `docs/plan/已实现/渲染-屏幕空间光照物理化设计.md` §4.2。

## 五、曳光光照（`visual.tracer_light_*`）

由 `client/render/post/ProjectileTracerLightSource` 提交至 `ScreenSpaceLightBuffer`。七个可选字段：

- `tracer_light_enabled`（缺省 `tracer_alpha > 0`；显式声明时 `tracer_alpha` 不乘入光强）
- `tracer_light_radius`（缺省 `min(3 m + 2 cm/mm × caliber_mm, 8 m)`；显式 `(0, 64]` 不受 8 m 限制）
- `tracer_light_near_radius`（`[0, 64]`，缺省 0.5 m；兼作 `1/d²` 平台半径、S3 光心排除长度与 S2 绝对容差；下调时须按 `E_s·r²` 重标强度）
- `tracer_light_color`（缺省回退 `tracer_color`）
- `tracer_light_intensity`（1 m 处辐照度，缺省 3.0；第一方范围：7.62→3.0、30→4.5~6.6、50→5.5~7.0、100/120/125→3.85~8、152→15.9、`flare_illum`→1524）
- `tracer_glow`（缺省 1，曳光要可见光晕需 >10）、`tracer_glare`（缺省 1，`flare_illum` 为 2.5）
- 验收载体：`machine_max:flare_illum` 与调试物品 `machine_max:flare_test`（见 `docs/plan/进行中/武器系统-投射物曳光光照设计.md` §11.1/§15.6）。
