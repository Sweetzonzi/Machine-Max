# 屏幕空间后处理与光照实现参考

> 对应源码目录：`src/main/java/io/github/sweetzonzi/machine_max/client/render/post/`。硬约束、静默坑速查与 uniform 通路见同目录 [AGENTS.md](../../src/main/java/io/github/sweetzonzi/machine_max/client/render/post/AGENTS.md)。

## 一、完整文件清单

| 文件 | 作用 |
| --- | --- |
| `PostProcessingManager.java` | 唯一事件订阅点与次序所有者：`AFTER_LEVEL` 内取折射链世界深度快照 → 提交屏幕空间光照（内部取自身深度快照）；锥形光柱（`LightSourceRenderer#renderVolumeLights`）调用点注释保留；`RenderLevelLastEvent` 内依次执行折射 → 过载 → 失色；GUI 阶段执行 CRT。统一管理各效果懒加载/释放与光照来源列表。 |
| `BlastDistortionEffect.java` | 爆炸波前折射；持有链、数组 uniform 引用与世界深度快照（`captureWorldDepth`）。 |
| `ScreenSpaceLightEffect.java` | 通用光照效果：总开关/总倍率、按来源采集、持有链/数组 uniform/深度快照，加载期经 `verifyArrayCounts` 核验数组长度与程序 JSON `count` 一致。 |
| `ScreenSpaceLightTiming.java` | 诊断分档计时：按 60 帧窗口轮换容量上限与 S3 范围，`GL_TIME_ELAPSED` 异步读整条链 GPU 时间并打印 `[LightTiming]`。 |
| `ScreenSpaceLightCapture.java` | 开发用同帧截取（F6 默认关，AutoJS 可显式请求）：独立 RGBA8 目标重放多档预设，输出 PNG、原因图与原始输入；结束核对 GL 状态，不写主目标。 |
| `ScreenSpaceLightDiagnosticPreset.java` | 游戏截取与独立回放共用的参数预设及标量 uniform 映射（无 Minecraft 依赖）。 |
| `ScreenSpaceDepthPyramid.java` | 将世界深度按 2×2 归并为 RG32F min/max 倒数深度层级（最细层 2×2 屏幕像素），独立 scratch 与 mip 拷贝防采样反馈。 |
| `PostProcessingGpuState.java` | 层级构建与单帧诊断共用的原生 GL 状态保存/恢复（含三个采样单元与进入时活动单元）。 |
| `ScreenSpaceLightSource.java` | 来源接口：稳定来源 ID、显式优先级、`collect(frame, out)`。 |
| `ProjectileTracerLightSource.java` | 曳光来源：门禁、按口径折算照射半径、近场半径（兼 S2 容差）、剩余寿命淡出及三条曳光特有剔除。 |
| `ExplosionLightSource.java` / `ExplosionLightState.java` | 爆炸火光来源与按维度登记的客户端状态（年龄包络、`SOURCE_DEPTH` 容差 1.0 m，入口 `ExplosionDetonateHandler` → `onDetonate`）。 |
| `MuzzleFlashLightSource.java` / `MuzzleFlashLightState.java` | 枪口火光来源与状态（`(1-u)²` 包络、`SOURCE_DEPTH` 容差 0.75 m，单维度上限 128 丢最旧，入口 `MuzzleFlashLight#setSink` → `onMuzzleFlash`）。 |
| `VehicleLightSource.java` | 载具车灯来源：`point` 为球光、`beam` 为锥光（照射轴取定位器局部 `-Z`，内锥角 = `0.8 × beam_angle`，外锥角下限 1°，近场半径 `near_radius` 缺省 0.5 m，S2 容差 0.25 m）；位姿采样走 `client/render/VehicleLightSampling`。 |
| `ThrusterLightSource.java` | 推进器光源来源：分点火瞬闪（`machine_max:thruster_ignition`，优先级 16，`(1-u)²` 包络）与持续尾焰（`machine_max:thruster_working`，优先级 18，强度/光晕按平滑负载缩放、有效范围按 `range·sqrt(load)` 缩放）两实例，支持 `point`/`spot`（沿排气 `-Z`）与轴向 `offset`，覆盖主挂点与全部 `extra_locators`，状态归口 `client/render/ThrusterEffects`。 |
| `ImpactLightSource.java` | 命中光来源与状态：短时表面点光，换世界清理，每帧最多提交 4 盏。 |
| `ScreenSpaceLightBuffer.java` | 光源表：数值校验、影响球剔除、`(优先级升序, 投影半径降序)` 容量选择、扁平数组打包与逐来源诊断计数（不含 GL 调用）。 |
| `ScreenSpaceLight.java` / `ScreenSpaceLightPriority.java` / `LightFrameContext.java` | 复用提交载体（`setPoint` / `setSpot` / `setLine`）、优先级常量与每帧只读上下文。 |
| `OverloadVisionEffect.java` / `DesaturateEffect.java` / `CrtMonitorEffect.java` | 全屏颜色滤镜，不参与深度通路。 |
| `BlastProjectionUtil.java` | 共享数学：世界→视空间、像素焦距、深度两点标定。 |

深度副本的另一份既有写法在 `client/fbo/OffscreenFbo.java`（`copyMainDepth`）。

## 二、屏幕空间光照：来源 → 光源表 → 效果

- **来源复用载体**：采集不碰 GL、不保存借用上下文，逐盏复用同一个 `ScreenSpaceLight`。
- **统一几何输入**：点光、锥光、线光在 Java 载体中一律保存 `startView`/`endView`（点光重合、锥光起点为光心终点定轴向、线光为两端点）。`ScreenSpaceLightBuffer` 转换并打包为 GPU 中心与形状向量；线光存中点与半段向量，片元对有限线段取最近点，且线光只照表面、禁止非零光晕与星芒。
- **光源表容量与数组契约（`N = 32`）**：排序键 `(来源优先级升序, 投影半径降序)`（高优先级占满时整类排除低优先级）；`endFrame` 稳定排序入选条目并同步换位所有属性数组。6 个打包数组每槽共 25 个 float（名字表 `ScreenSpaceLightBuffer#ARRAY_UNIFORMS`，与程序 JSON `256/128/128/192/64/32` 单测对照）：
  - `LightView[8N]`：视空间中心 xyz、照明半径 `R`、形状向量 xyz、形状位（`0` 球光 / `1` 锥光 / `2` 线光）
  - `LightColor[4N]`：线性 RGB（sRGB `[0,255]` 在 `write` 解码）+ 1 m 处辐照度乘全局倍率
  - `LightScreen[4N]`：光心投影 xy、星芒臂长、臂根亮度
  - `LightAux[6N]`：包围半径²（点/锥取 `max(R, Rg)²`，线光取 `(半段长 + R)²`）、近场半径 `r`、光晕阈值半径 `Rg = GlowScale · sqrt(I_base) · k`、光晕倍率 `k`、外/内半角余弦
  - `LightOccl[2N]`：S2 绝对容差、遮挡策略（`0` 不判 / `1` S2）
  - `LightShadowSamples[N]`：逐灯 S3 采样数
  - 片元在 `perp2 > 包围半径²` 剔除之后才读 `LightColor` 等数组，未覆盖像素仅耗十几次 ALU。
- **片元算子与曲线**：表面项逐光源 `color · I · g · o · v · w(d) / max(d², r²)` 求和后经有界曲线映射回显示值（`g` 锥光角窗，`o` 朝向响应，`v` S3 可见性）；光晕与星芒各自求和并在曲线**之后**相加，共用 `GLOW_MAX` 加法预算。详见 `docs/plan/已实现/渲染-屏幕空间光照物理化设计.md` §3。
- **朝向响应（S4）**：片元取四邻域深度，每轴选与中心更近一侧作切向，法线朝相机；无有效邻居回落 `o = 1`。权重取客户端配置 `screen_space_light_normal_weight`（缺省 0.7，0 关闭朝向响应但不影响 S3 自交排除），系数 `max((1 − w) + w·cos, 0)`。
- **光晕（D2）**：沿视线解析积分 `glow = Scatter · k · color · I · I0 · w(b/Rg)`（不乘表面色），`b` 被近场半径 `r` 截断；深度截断须写 `t_hit = zfwd · sqrt(1 + |q|²)`；天空像素必须进入同一循环。半径由基础强度 `baseIntensity` 派生，亮度用当前包络强度；`k` 无内容上界，半径由 `MAX_GLOW_RADIUS_M`（32 m）封顶。
- **星芒（D3）**：单水平轴两级高斯（1080p 根宽 2.4 px + 2.6× 宽权重 0.25 裙边，向臂尖收窄至 0.45×，`(1−u)^1.5` 衰减）；臂长固定角度 `2°–12°` 乘 `FocalPx`（屏高 45% 封顶），由表观照度 `I/max(|C|², r²)` 驱动。要求光心在视口内，不按像素深度截断（仅受光源级 S2 否决）。缺省 `glare`：枪口火光 0、曳光与爆炸火光 1、命中光关闭光晕与星芒。
- **影响体剔除与遮挡策略**：光源表按 `max(R, Rg)` 球做距离/近裁面/视锥剔除；曳光特有三条剔除（相机背后、超渲染距离、投影半径过小）留在 `ProjectileTracerLightSource`。S2 只否决星芒不否决光晕，绝对容差：曳光 `visual.tracer_light_near_radius`（缺省 0.5 m）、枪口 0.75 m、爆炸 1.0 m。锥光角窗 `g = smoothstep(cosOuter, cosInner, dot((C−P)/d, −D̂))` 只作用于表面项。`OcclusionMode.SCREEN_RAY` 提交返回 `UNSUPPORTED`。
- **S3 屏幕空间遮挡**：范围取 `visual_effects.screen_space_light_shadow_range`（默认 16 m，范围 0～64 m，0 关闭，末端 25% 淡出）。`averagedLightVisibility` 在受光点 P→C 屏幕线段从 6% 至 `t1 = restA / (restA + restB)`（`restA = (1/zP)·max(d−r, 0)`，`restB = (1/zC)·r`；`t1 ≤ 0.06` 直接返回 1 且 0 采样）取 `n = clamp(round(max(8+(R-5)×24/11, 4√I)), 8, 32)` 个中点；NEAREST 采样，单边软响应偏置 `0.08 m + 0.002 z`、过渡宽 `0.25 m`。表面可见度取逐灯平均与渐进覆盖（单点权重 `smoothstep(1m, 2m, distToLight)·smoothstep(0.55, 0.95, softResp)`，累积量 `s` 换算 `1 + max(s−1, 0)×32/n` 乘在画比例后经 `smoothstep(2, 6, coverage)` 映射）的较小值。正常帧不构建深度层级；隐藏窗口 GPU 探针：`.\gradlew --offline probeTest --tests '*ScreenSpaceLightProbe'`。
- **诊断分档计时与单帧截取**：
  - `visual_effects.screen_space_light_timing`（默认 false）：60 帧一档轮换容量（32/16/8/4）与 S3 开关，异步 `GL_TIME_ELAPSED` 输出 `[LightTiming]`。
  - `visual_effects.screen_space_light_capture_key`（默认关，键 F6）与 AutoJS 共用 `PostProcessingManager.requestScreenSpaceLightCapture()`（请求合并，最多等 5 s，不可阻塞渲染线程），输出至 `screenshots/mm-light-*/`，格式契约见 `tools/shader-diagnostics/README.md`。仅独立重放程序定义 `MM_LIGHT_CAPTURE` 与 11 个 `Capture*` 标量，生产以常量裁剪诊断分支。
- **瞬态寿命与扩展**：爆炸/枪口/推进器点火/命中光年龄由关卡游戏时钟推导（暂停冻结，不受开关或容量影响）。新增光源只需实现 `ScreenSpaceLightSource` 并注册进 `PostProcessingManager`。

## 三、主目标深度的帧内失效原因

- `GameRenderer.renderLevel` 在手部渲染前调用 `RenderSystem.clear(GL_DEPTH_BUFFER_BIT)`：无光影会话此时深度写掩码为真（更早的 `AFTER_WEATHER` 为假），主目标深度被清为远平面；Iris 会话掩码恒假，清除为空操作。因此 `RenderLevelLastEvent` 读 `minecraft:main:depth` 会随光影开关表现不一致。
- 任何以 `minecraft:main` 为输出目标的 pass（每条链末尾的 `blit → main`）会清空输出目标深度为常量（~0.12 m），故必须先完成全部快照再执行第一个写 `main` 的 pass。
- `AFTER_LEVEL` 快照与世界深度逐位一致，不含手部与 HUD；屏幕空间光照在手部前执行 `blit → main`，光影下会使手部恒绘在最前（已知接受，见设计文档 §13 风险 13）。

## 四、四步深度诊断配方

改深度相关代码前先量化，不靠肉眼：

1. **四时刻回读**：在 `AFTER_WEATHER`、`AFTER_LEVEL`、`RenderLevelLastEvent` 高/低优先级各 `glReadPixels(GL_DEPTH_COMPONENT, GL_FLOAT)` 回读并统计远平面占比，区分「判据失效」与「深度被抹平」。
2. **CPU 判据复算**：按着色器同公式在 CPU 侧输出「被遮挡 / 正常 / 无几何」判定图与截图对照。
3. **零副作用探针**：结束时必须还原主目标绑定与深度写掩码，单次按键只采一帧（防止状态残留伪装修复或连拍写满磁盘）。
4. **量化验收**：深度改动必须给出数字对照（如遮挡像素占比变化），且无光影与 Iris 会话双测（读运行期状态而非滞后的 `run/config/iris.properties`）。
