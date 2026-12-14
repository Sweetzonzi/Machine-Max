# client/render/post/ — 屏幕空间后处理

**范围**: `PostChain` 后处理效果及其共享的世界深度通路（爆炸波前折射、通用屏幕空间光照、过载黑视、失色、CRT 显像管）。屏幕空间光照按"来源 → 光源表 → 效果"三层拆开，内置来源是载具车灯、投射物曳光、爆炸火光、枪口火光与命中光。

**文件数**: 23 个 | 本包的坑集中在"深度什么时候还有效"与"GL 状态谁负责还原"两件事上，两者出错都不报错、只表现为画面不对。

## 结构

| 文件 | 作用 |
|------|------|
| `PostProcessingManager.java` | 唯一的事件订阅点与次序所有者：`AFTER_LEVEL` 内取折射链的世界深度快照 → 提交 **屏幕空间光照**（内部再取自己的深度快照）；锥形光柱（`LightSourceRenderer#renderVolumeLights`）原本排在光照之前、只写颜色，当前为锥光验收而关停（调用点注释保留）；`RenderLevelLastEvent` 内 **折射 → 过载 → 失色**；GUI 阶段 CRT。各效果的懒加载与释放也在这里统一转发，光照的来源列表也在这里构造 |
| `BlastDistortionEffect.java` | 爆炸波前折射；持有链、数组 uniform 引用与世界深度快照（`captureWorldDepth`） |
| `ScreenSpaceLightEffect.java` | 通用光照效果：总开关与总倍率、按来源列表采集、持有链、数组 uniform 引用与世界深度快照（`captureWorldDepth`，在 `render` 内、pass 之前），并在加载期核验数组长度与 JSON `count` 一致（`verifyArrayCounts`） |
| `ScreenSpaceLightTiming.java` | 诊断用分档计时：按 60 帧窗口轮换容量上限与 S3 范围，`GL_TIME_ELAPSED` 异步读整条链的 GPU 时间，逐档打印 `[LightTiming]` |
| `ScreenSpaceLightCapture.java` | 开发用同帧截取（F6 默认关闭，AutoJS 可显式请求）：独立 RGBA8 目标重放当前/512预算/64与128全路径点采样/完整DDA/厚度1m/旧7点判据，输出PNG、原因图和原始输入；结束核对GL状态，不写主目标 |
| `ScreenSpaceLightDiagnosticPreset.java` | 游戏截取与独立回放共用的参数预设及标量uniform映射；无Minecraft依赖 |
| `ScreenSpaceDepthPyramid.java` | 将世界深度按2×2归并为RG32F min/max倒数深度层级，最细层覆盖2×2屏幕像素；独立scratch绘制与mip拷贝避免采样反馈；各灯共享一次构建 |
| `PostProcessingGpuState.java` | 层级构建和单帧诊断共用的原生GL状态保存/恢复；含三个采样单元和进入时活动单元，保持引擎缓存对应的原生绑定 |
| `ScreenSpaceLightSource.java` | 来源接口：稳定的来源 ID、显式优先级、`collect(frame, out)` |
| `ProjectileTracerLightSource.java` | 曳光来源：门禁、按弹种口径折算的照射半径、由内容给的近场半径（同时当 S2 容差）、剩余寿命淡出；三条曳光特有剔除留在本类 |
| `ExplosionLightSource.java` | 火光来源：按游戏时钟求年龄包络、火光类别倍率、`SOURCE_DEPTH` 遮挡策略（容差 1.0 m）；几何剔除交给光源表 |
| `ExplosionLightState.java` | 客户端火光状态：按维度登记，每条按自己的 `duration_ticks` 独立结束，退出世界/换维度时清理；`onDetonate` 由 `ExplosionDetonateHandler` 在客户端调用 |
| `MuzzleFlashLightSource.java` | 枪口火光来源：`(1-u)²` 年龄包络、枪口火光类别倍率、`SOURCE_DEPTH` 遮挡策略（容差 0.75 m）；无来源特有剔除，几何剔除交给光源表 |
| `MuzzleFlashLightState.java` | 客户端枪口火光状态：按维度登记，每条按本机推导的 `duration_ticks` 独立结束，单维度上限 128 条（超出丢最旧），退出世界/换维度时清理；`onMuzzleFlash` 是绑定给 `MuzzleFlashLight#setSink` 的入口 |
| `VehicleLightSource.java` | 载具车灯来源：`point` 按 `range` 作径向半径提交为球光；`beam` 提交为锥光——影响半径同样取 `range`（轴向长度），照射方向取定位器局部 `-Z`，内锥角固定为外锥角（`beam_angle`）的 0.8 倍，外锥角下限 1°。近场半径逐盏取内容字段 `near_radius`（缺省 0.5 m，车灯定义取灯罩外接半径 0.1–0.2 m），S2 容差仍是独立的 0.25 m。门禁、位姿与轴线采样走 `client/render/VehicleLightSampling`，锥形几何仍由 `LightSourceRenderer` 承担，两者共用同一条轴 |
| `ImpactLightSource.java` | 命中光来源与客户端状态：命中表现包驱动的短时点光，只照表面；换世界清理，每帧最多提交 4 盏 |
| `ScreenSpaceLightBuffer.java` | 光源表：数值校验、影响体剔除（距离/近裁面/视锥）、`(优先级升序, 投影半径降序)` 容量选择、扁平数组与逐来源诊断计数；不含 GL 调用 |
| `ScreenSpaceLight.java` / `ScreenSpaceLightPriority.java` / `LightFrameContext.java` | 光源提交载体（`setPoint` / `setSpot` / `setLine` 一次写齐）、优先级常量、每帧只读的帧上下文 |
| `OverloadVisionEffect.java` / `DesaturateEffect.java` / `CrtMonitorEffect.java` | 全屏颜色滤镜，不参与深度通路 |
| `BlastProjectionUtil.java` | 共享数学：世界坐标→视空间、像素焦距、深度两点标定 |

深度副本的另一份既有写法在 `client/fbo/OffscreenFbo.java`（`copyMainDepth`），与本包同源。

## 屏幕空间光照：来源 → 光源表 → 效果

- **来源**只提供身份、优先级与采集函数：采集不碰 GL，不保存借用的上下文，逐盏复用同一个 `ScreenSpaceLight` 载体（每盏灯新建记录会让采集分配随光源数增长）。
- **统一几何输入**：`ScreenSpaceLight` 的 Java 载体对点光、锥光、线光一律保存 `startView/endView`。点光两端重合，锥光起点为光心、终点定义轴向，线光两端就是线段端点。`ScreenSpaceLightBuffer` 提交时按形状转换为 GPU 中心及向量，来源无需保存或自行编码中心/方向。
- **光源表**是唯一做校验与选择的地方：排序键 `(来源优先级升序, 投影半径降序)`，同键先到先留；`endFrame` 按同一键稳定排序入选条目，诊断硬命中的共享预算按这个顺序消耗，所有属性数组随条目一同换位。优先级不是保留名额，高优先级来源占满容量时低优先级来源会被整类排除。当前容量 32，数组契约是 6 个打包数组、每槽 25 个 float：`LightView[8N]`（视空间中心 xyz、照明半径 `R`、按形状打包的向量 xyz、形状位 `0` 球光 / `1` 锥光 / `2` 线光。点与锥光中心取起点，线光中心取端点中点；锥光向量为单位轴向，线光向量为半段向量）、`LightColor[4N]`（线性颜色、强度）、`LightScreen[4N]`（光心投影、星芒臂长、臂根亮度）、`LightAux[6N]`（包围半径²（点光和锥光取 `max(R,Rg)²`，线光取半段长加 `R` 后平方）、近场半径 `r`、光晕阈值半径 `Rg`、光晕倍率 `k`、外半角余弦、内半角余弦）、`LightOccl[2N]`（S2 绝对容差、遮挡策略）、`LightShadowSamples[N]`（逐灯采样数），`N = 32` 对应程序 JSON 的 256/128/128/192/64/32；名字表是 `ScreenSpaceLightBuffer#ARRAY_UNIFORMS`，单测拿程序 JSON 逐条对照。容量按实测需求定：三辆有灯载具的 6+6+4 盏灯就把 16 槽占满，而战斗中的曳光、枪口火光、爆炸火光还要再挤。代价是最坏每像素 `32 × 32` 次深度采样，但逐灯剔除（`perp2 > 包围半径²`）排在采样之前，未覆盖该像素的灯只花十几次 ALU；片元只在剔除之后才读 `LightColor` 与其余逐灯常量，被剔除的灯不碰这些数组。
- **数值口径与派生量在光源表写入槽位时统一一次**：`colorIntensity` 的前三个分量是**线性**颜色（内容包的 sRGB `[0,255]` 在 `write` 里解码），第四个分量是"1 m 处辐照度"乘全局倍率；`LightAux` 逐槽写包围半径²、近场半径 `r`（光源自身的球半径，`1/d²` 在它以内按平台取平；曳光与枪口 0.5 m，爆炸取 `light.near_radius`，缺省 0.75 m，殉爆按 `max(0.75, R/4)` 随规模放大；载具车灯取内容字段 `near_radius`，缺省 0.5 m）、光晕阈值半径与倍率（半径按 `Rg = GlowScale · sqrt(I_base) · k` 在这里算好，着色器不做 `sqrt`，见下一条）；`LightScreen` 逐槽写光心投影、星芒臂长与臂根亮度——它们只依赖光心、强度、近场半径与本帧的焦距/视口，留给片元等于每盏灯每次多付一次除法、一次开方和十几次 ALU。锥光的照射方向、形状位与内外角余弦同样在这里打包——它们是来源已知、片元不必推导的量。片元算子有三条：表面项逐光源 `color · I · g · o · v · w(d) / max(d², r²)` 求和后经有界曲线映射回显示值（`g` 是锥光的角窗，球光恒为 1；`o` 是朝向响应，`v` 是 S3 可见性，见下一条），光晕与星芒各自求和、**都在曲线之后**相加。改算子要同时看 `docs/plan/已实现/渲染-屏幕空间光照物理化设计.md` §3 与本文档所属设计文档 §9.2。
- **朝向响应（S4）在片元里一次算完**：`viewNormal` 取四邻域深度、每条轴只用与中心深度更近的一侧作切向，法线统一朝相机；取不到可信邻居（天空、近裁面、退化）时该像素回落为 `o = 1`。权重来自客户端配置 `screen_space_light_normal_weight`（缺省 0.7；S3 开启时四邻域还用于排除接收平面的自交，取 0 只关闭朝向响应），由 `ScreenSpaceLightEffect#render` 每帧写 `NormalWeight`。系数是 `max((1 − w) + w·cos, 0)`——插值在钳零之前，所以掠射面保留 `1 − w` 的底、权重为1时背光面归零，较小权重允许部分背光响应。竖直的草叶面片在完整 Lambert 下 `cos ≈ 0`，会在受光地面上变成黑点，这也是缺省不给 1 的原因。它只表达朝向、不表达遮挡：车体背后的地面由 S3 的屏幕空间步进压暗。调观感动这个权重、不要先动各弹种的辐照度。
- **光晕（D2）是沿视线的解析积分，不乘表面颜色**：`glow = Scatter · k · color · I · I0 · w(b/Rg)`，`I0` 是视线穿过阈值半径球的 `∫1/r² dt` 解析解，`b` 是相机视线到光心的垂距（被该光源的 `r` 截断）。**深度截断给出逐像素遮挡**：`t_hit` 是快照里第一个表面的距离，墙前的空气没有光晕、光心在墙后则区间为空。换算必须写 `t_hit = zfwd · L`（`L = sqrt(1 + |q|²)`）——视空间射线是 `t·(q,−1)`，只有 z 分量等于前向深度，漏乘 `L` 会让远处的光晕被提前截断。**天空像素必须走同一段循环**：没有表面只是表面项为 0，天空是光晕的主要背景，按表面项的天空分支提前返回会把光晕整片抹掉。半径用**基础强度**（`ScreenSpaceLight#setGlow` 的 `baseIntensity`，不含时间包络）派生，亮度用当前包络强度，所以闪烁时是变暗而不是缩小；`k` 同时缩放两者，`0` 关闭该光源的光晕，**没有内容侧上界**——`k` 超过 `32 m / (GlowScale·√I)` 后半径被 `MAX_GLOW_RADIUS_M` 封顶、只剩亮度增长，亮度再由 `GLOW_MAX` 兜住。逐光源与总和都钳到 `GLOW_MAX`。曳光的 `I` 比信号弹低两三个数量级，缺省倍率下没有可见光晕（`k` 写到 10 以上才可见），这是 `glow ∝ I` 的结果而不是缺陷。
- **星芒（D3）是屏幕空间的单轴两级剖面，与光晕不共用参数**：光心投影与 `dp = px − lightPx` 都在像素空间；臂长是**固定角度**（`2°–12°`，由相机处的表观照度 `I/max(|C|², r²)` 的饱和曲线 `s` 决定）乘 `FocalPx`，与臂根亮度一起由光源表算好后逐槽上传（`LightScreen`），片元只画剖面，**只有一条水平轴**——圆孔只给艾里斑，成对的 90° 十字来自副镜支架、6/8 条来自光圈叶片，一轴拉丝才是柱面镜与传感器溢出的形状，也不会被读成准星。横向是**两级高斯**：亮芯（根部宽度按屏高取，1080p 上 2.4 px）加一层 2.6 倍宽、权重 0.25 的裙边（权重和为 1，峰值仍等于臂根亮度），两层都**向臂尖收窄**（臂尖为根部的 0.45 倍），`(1−u)^1.5` 让臂尖缓慢归零。它**要求光源在画面里**：`lightPx` 落在视口外时整条跳过——光源出画之后只剩散射，没有"越界按可见处理"的兜底，否则会有亮臂从屏幕边缘伸进来，且中心出画时那次遮挡采样也被一并跳过。它**不按像素深度截断**——星芒是镜头内的成像，墙挡住光源时整条消失，光源可见时压在墙与车体上是预期行为；因此它也不进影响球、不复用 `Rg`，可见性靠"光心在画面内 + `|dp| ≤ thPx` 的方框"剔除。`g` 同时缩放亮度（线性）与臂长（开方），臂长另有屏高 45% 的像素封顶兜住炮镜倍率；命中光只照表面，关闭光晕与星芒。其余来源的 `glare` **缺省按张角定**：枪口火光 0——它恒在玩家自己枪口的一两米内，张角几度到十几度，是唯一一个“永远是扩展光源”的来源；曳光与爆炸火光 1——弹丸是厘米级的燃烧体，火球自身的光晕在拉丝出现的每个距离上都把背景抬成亮区，拉丝压不出一根准星。它与光晕共用 `GLOW_MAX` 的加法预算。
- **影响体剔除按光源的影响球判定**：`distanceToCenter > renderDistance + radius`、整个球位于近裁面之后、球与视锥不相交，三条之一成立才剔除，半径取 `max(R, Rg)`。光心在相机背后或投影离屏都不是剔除理由——爆炸火光经常正好落在这些位置。视锥侧平面取自投影矩阵的 `m00` / `m11`，跟随 FOV 与视口比例。
- **遮挡策略逐盏上传，只否决星芒**：`LightOccl` 的第二位编 0（不做判定）或 1（S2），片元据此在光心投影处采一次深度（此时光心已保证在画面内，采样不会越界）；判为不可见时只跳过星芒，**光晕照算**——光晕按逐像素 `t_hit` 截断，比这一次采样精确，套上去会把"光源被挡住、光晕球露出一半"整片抹掉。表面项由 S3 的逐像素屏幕空间步进决定，不受这条编码否决。可出星芒的来源用 S2，绝对容差按来源给：曳光取内容字段 `visual.tracer_light_near_radius`（缺省 0.5 m，与它的近场半径是同一个值）、枪口 0.75 m、爆炸 1.0 m——容差为"光心旁边就是自己的炮管、地面或火球"留出余量，否则自己开火时整盏光会消失。同一帧里两种策略可以共存。
- **锥光只收表面项**：`g = smoothstep(cosOuter, cosInner, dot((C − P)/d, −D̂))`，锥外严格 0，因此灯背后的掠射面不会留下朝向响应的底（`1 − NormalWeight` 那一份也要被角窗乘掉）。光晕与星芒**不受角窗影响**：它们是光源自身的散射与成像，与照向哪里无关。锥光的影响球仍是 `max(R, Rg)` 的球，与锥面相交后是球冠——轴向末端与径向边界都由这一个半径给出，没有额外的长度窗。
- **阶段能力在提交处显式报告**：逐盏 S3 模式（`OcclusionMode.SCREEN_RAY`）当前返回 `UNSUPPORTED`，不会按 S2 悄悄渲染；表面项的 S3 由着色器统一执行，不经过这个模式。球光、锥光和线光按形状位分支。点光、锥光、线光的来源都通过端点几何输入，锥光由两个端点求单位轴向。线光来源分别插值两端后调用 `setLine`，每条占一槽。GPU 线光中心存中点，形状向量存从中点到终点的半段向量。片元对有限线段取最近点，距离、朝向与 S3 都使用该点。线光只照亮表面，禁止非零光晕和星芒参数。
- **来源特有剔除留在来源里**：光心在相机背后、超出渲染距离、屏幕投影半径小于下限三条留在 `ProjectileTracerLightSource`。光源表的影响体剔除只会移除整球都不可能贡献的条目，因此它腾出的槽位可能让同一帧里排序更后的低优先级光源入选。
- **诊断**按来源计提交/非法/几何剔除/候选/入选/容量拒绝/被置换；容量触顶日志限频 5 秒（短暂不触顶不重置限频），非法数据日志与容量日志分开。
- **分档计时（诊断）**：`visual_effects.screen_space_light_timing`（缺省 false）打开后，光照 pass 每 60 帧一个窗口、逐窗口轮换容量上限（32/16/8/4）与 S3 范围（配置值/关闭），每档打印一行 `[LightTiming] slot=… cap=… s3=… lights=… gpu=… collect=… frame=…`。GPU 侧是 `GL_TIME_ELAPSED` 包住整条链的 `process`（光照 pass 与链尾回写都在里面），结果异步读、不阻塞；CPU 侧是采集到 `endFrame` 的耗时。压容量走的是同一套选择规则，因此档位之间 GPU 时间的斜率就是**每多收录一盏灯的代价**，S3 关闭档再把这笔账拆成扫描与采样两半。它是设计文档 §5.4「分块光源列表的触发条件」的判据来源。
- **瞬态光源的寿命不依赖是否入选**：爆炸火光、枪口火光与命中光的年龄都由关卡游戏时钟推导（暂停即冻结），关效果、容量拒绝、换维度都不影响它推进；总开关关闭时 `ScreenSpaceLightEffect` 连采集都不做，年龄仍照常。
- **新增一类光源** = 新增一个 `ScreenSpaceLightSource` 实现并加进 `PostProcessingManager` 的来源列表；优先级、容量与数组契约都不必改（只有改容量才要同步程序 JSON、Java 常量与 GLSL 数组长度）。新来源若需要不同的 `r`，在 `setPoint` 之后调 `ScreenSpaceLight#setNearRadius`，不需要改契约。

- **S3 遮挡范围**：客户端 `visual_effects.screen_space_light_shadow_range` 默认16m、范围0～64m。按受光点到光源的距离筛选，范围内在P→C的屏幕线段上从6%取8至32点，光心一端再按该光源的近场半径 `r` 收窄（`t1`）；末端25%平滑淡出，范围外零S3查询。0只关闭S3；层级只供F6硬命中参考使用。F6的15/16/17组分别对照8/16/64m，元数据保存当前及各组有效范围。
- **S3的检测与诊断**：生产`averagedLightVisibility`在P→C屏幕线段的受光点一端6%之外取8至32个中点，`LightShadowBudget` 使用标称半径和强度计算 `n = clamp(round(max(8+(R-5)×24/11, 4√I)), 8, 32)`；上端`t1 = restA/(restA+restB)`，其中`restA=(1/zP)·max(d−r,0)`、`restB=(1/zC)·r`。屏幕参数`t`是`1/z`线性混，不是3D距离比例；按米制近场半径换算可避免斜视时低估排除长度。`t1≤0.06`时整段在球内，返回1且读0次深度。NEAREST读取深度；单边软响应使用0.08m+0.002z偏置和0.25m过渡宽度。表面可见度同时取逐灯平均与统一渐进覆盖的较小值：每点覆盖权重为`smoothstep(1m,2m,采样点到光源距离)·smoothstep(0.55,0.95,软深度响应)`，累积量 `s` 换算到32点尺度 `1+max(s−1,0)×32/n`，再乘画面内样本比例后，经`smoothstep(2,6,coverage)`映射为额外遮挡。单点不触发额外硬阴影，6个等效远场命中达到完全遮挡；普通光与锥光、炮口火光等共用此算法。越界样本在平均项贡献0并降低覆盖置信度；没有额外深度纹理读取、共享查询预算或首次命中早退，正常帧不构建深度层级。`NormalWeight=0`时不读取S4邻域法线。`traceLightRay`与`traceHierarchy`保留为有限厚度硬命中诊断参考；隐藏窗口GPU探针为`gradlew --offline probeTest --tests '*ScreenSpaceLightProbe'`，覆盖软响应、渐进曲线、标准/反向深度、参考遍历、范围、奇数尺寸与状态恢复；世界快照和Iris接线需实机验收。

- **开发截取与独立回放**：客户端 `visual_effects.screen_space_light_capture_key` 仅控制手动入口（默认关闭，默认键 F6）。按键与 AutoJS 客户端脚本共用 `PostProcessingManager.requestScreenSpaceLightCapture()`，返回的异步结果在写盘和状态核对完成后给出目录；捕获格式契约见`tools/shader-diagnostics/README.md`。等待期间的请求合并，最多等待 5 秒。脚本须在后续调用中查询结果，不可阻塞渲染线程。仅独立重放程序定义`MM_LIGHT_CAPTURE`并设置11个`Capture*`标量；`CaptureTraversal=-1`为逐灯平均，0/1/2为分层/DDA/完整像素格硬命中参考。生产以常量−1及其余控制常量0裁剪诊断分支，程序JSON只绑定颜色和世界深度。捕获请求才创建/构建层级；诊断失败不关闭生产光照。格式5增加 `LightShadowSamples`，格式4及更早的布局按`capture_format_version`兼容回放。输出在`screenshots/mm-light-*/`，默认/逐灯组的_reasons图为最大加权遮挡量（黑=0，白=1），硬命中参考组使用三态/原因颜色。工具支持保存源码与旧格式回放，规则和图例见S3设计§4.1。

## 四条硬约束

1. **每帧的世界深度快照取在 `RenderLevelStageEvent` 的 `AFTER_LEVEL`。** 更晚就没有世界几何了（见下）。
2. **所有需要深度的 pass 都从快照采样**，都不声明 `minecraft:main:depth`。
3. **快照目标的深度格式必须与主目标逐位相同**（本仓库基线为 `GL_DEPTH32F_STENCIL8`，带 stencil）。深度位 blit 在两侧格式不一致时按规范非法。
4. **一帧内所有快照必须在第一个以 `minecraft:main` 为输出目标的 pass 之前取完。** 屏幕空间光照的 pass 就挂在 `AFTER_LEVEL`、正是一个这样的 pass，所以 `PostProcessingManager` 里两个 `capture*` 都排在它的 `render()` 之前——顺序反了，后取的那份快照拿到的是被 pass 清空过的深度（常量，~0.12 m），判据会全像素命中。当前副本所有权是"每条链各声明并拷贝一份"（两份取的是同一时刻的同一份深度），因此别把两条链的取快照时机拆到不同的事件里。

## 为什么：主目标的深度什么时候还有效

- `GameRenderer.renderLevel` 在手部渲染之前执行一次 `RenderSystem.clear(GL_DEPTH_BUFFER_BIT)`，它是否真的抹平深度取决于**执行那一刻**的深度写掩码：
  - 无光影会话：清除那一刻掩码为真（实测 `AFTER_LEVEL` 与之后为真，同一帧更早的 `AFTER_WEATHER` 时刻读到的却是假——掩码在帧内会变）→ 主目标深度整体变成远平面；
  - Iris 会话：掩码为假（实测四个时刻均为假）→ 清除是空操作，深度原样留下。

  于是 `RenderLevelLastEvent` 时刻的 `minecraft:main:depth` 在无光影下不含世界几何、在光影下却完好——**同一份代码的表现随光影开关变化**，不可依赖。
- 任何以 `minecraft:main` 为输出目标的 pass（本项目每条链末尾的 `blit → main`）在绘制前会清空自己的输出目标，把主目标深度写成常量（本项目标定下约 0.12 m）。因此**排在它后面的深度读取会全像素判为"被完全遮挡"**：屏幕空间光照链的 pass 就挂在 `AFTER_LEVEL`，若把折射链的快照取在它之后，爆炸环会整屏消失。
- `AFTER_LEVEL` 取的快照与那一刻的世界深度**逐位相同**（实测 0 / 409920 像素不同），既不受手部清除影响，也不含手部与 HUD。
- **屏幕空间光照的 pass 排在手部渲染之前**，因此它那次 `blit → main` 会先一步清空主目标深度：无光影会话本来就在此处有一次生效的清除（行为不变），光影会话里手部则从"与遮挡它的世界几何做深度测试"变成"总画在最前"——只在手被更近的几何挡住时可辨，已知且接受。设计文档把它记为 §13 风险 13。

设计依据、两次采集的对照数据与验收判据见 `docs/plan/进行中/武器系统-投射物曳光光照设计.md` 的 §5.1、§5.2、§6.7 与 §七。

## 会静默出错的十一个点

| 症状 | 原因 | 处置 |
|------|------|------|
| 光斑/环整体**上下镜像**到视线轴另一侧（近轴时几乎看不出，接地时光斑跑到天上） | 把屏幕 y 当成了自上而下。后处理全屏 quad 的顶点是 `(0,0),(W,0),(W,H),(0,H)`，正交矩阵是 `setOrtho(0, W, 0, H, ...)`，所以 `Position.y = 0` 在屏幕**下沿**，`px.y = texCoord.y · OutSize.y` 自下而上 | 视线方向写成 `q.y = (px.y - H/2) / f`，世界点投影写成 `c.y = H/2 + f·C.y/zc`；两者必须同号，否则先是画错、再是"天空早退"把该亮的像素全跳过 |
| `copyDepthFrom` 抛 `GL_INVALID_OPERATION`，副本里只剩清屏值 | 副本深度是 `GL_DEPTH_COMPONENT`，主目标是深度-模板格式，深度位 blit 非法 | 用链 JSON 声明的目标：`PostChain.addTempTarget` 会镜像主目标的 stencil；手工 `new TextureTarget(...)` 必须自己 `enableStencil()` |
| 该调用之后的渲染错位、清除打到窗口上 | `RenderTarget.copyDepthFrom`、`RenderTarget.clear` / `resize`、`PostChain` 构造结束时都会把 FBO 0 绑在 DRAW 上 | 每处之后 `main.bindWrite(true)` |
| 该清的没清，或深度被意外抹平 | `glClear` 受 `GL_DEPTH_WRITEMASK` 与剪裁框约束，与"上一次是谁清的"无关 | 需要清就临时 `_depthMask(true)`，随后还原原值 |
| 深度采样在轮廓处出现一圈毛边 | 误以为 `use_linear_filter` 也作用于深度 | 它只改颜色纹理的过滤方式；深度恒为 NEAREST，无需处理 |
| 光晕在远处被提前截断，或墙后的光源仍有一圈光 | 光晕积分把 `zfwd` 当作 `t_hit`：视空间射线是 `t·(q,−1)`，`t` 是前向深度而不是真实距离 | 写 `t_hit = zfwd · sqrt(1 + |q|²)`；天空没有表面时取无穷远，天空像素不能按表面项的天空分支提前返回 |
| 星芒在远处不缩小，或亮度按 `1/D` 掉得不够快 | 把星芒接到 D2 的 `Rg` 上，或用 `I` 而没有除 `|C|²` | 臂长是固定角度（`θ · FocalPx`），亮度用 `I / max(|C|², r²)`；它不进影响球、不复用 `Rg` |
| 星芒被前景切出缺口，像一块投影光 | 把光晕的 `t_hit` 截断复用给了星芒 | 星芒是镜头成像、不查深度；只有光源级遮挡是它的门禁。压在墙与车体上是预期行为 |
| 光源已出画，画面边缘却有一条亮臂伸进来 | `glareIn` 只看 `|dp| ≤ thPx`（`thPx` 可达 0.45 屏高），而光心越界时那次遮挡采样还被跳过 | 把"光心投影在视口内"作为门禁的一部分，越界整条不画 |
| 光晕连半露的那一半一起消失 | 把 S2 的 `continue` 套在光晕上，让整盏灯一起被否决 | S2 只跳过星芒；表面项由 S3 决定，光晕只认逐像素 `t_hit`，两种粒度不要互换 |
| 受光区域**没有暗区**，只有一圈以光心为中心的径向渐变；贴近镜头（2 m 内）时角落偶尔有一块暗斑，几米之外彻底消失 | S3 的偏置写成 `raw` 的相对量。`raw = DepthB/z − DepthA` 里 `DepthA ≈ −1`，承载深度的部分只占 raw 的零点几个百分点，1% 的 raw 折成米是 `0.2·z²`（6 m 处 7 m、20 m 处 80 m），遮挡整体失效 | 厚度和偏置按**米**给；`averagedLightVisibility`按米制偏置和软过渡换算raw响应并平均8至32点；验收要在 5 m / 10 m / 30 m 各看一次。见 `docs/plan/已实现/渲染-屏幕空间遮挡S3设计.md` §4 与 §9「距离不敏感性」 |

## uniform 与目标的三条通路

| 量 | 路径 | 关键点 |
|----|------|--------|
| 标量 | `PostChain.setUniform(String, float)` | 只写第 0 个分量：**不要打包 `vec2` / `vec3` / 小数组**，其余分量会取到 JSON 默认值里的垃圾；**int uniform 走这条路会因 `floatValues` 为 null 而 NPE**，计数量必须是 float |
| 数组 | `PostChainAccessor` 取 `PostPass` → `Uniform.set(float[])` | JSON 默认值只有前若干个分量有效、其余是未初始化内存 → 每帧全量写；`Uniform` 引用在链加载时取一次。**数组长度必须 ≥ JSON 声明的 `count`**：不足时 `Uniform.set` 只打一条 WARN 并整段忽略（静默失效，不崩）。通用光照链在加载期用 `Uniform#getCount()` 与 Java 数组长度对比（`ScreenSpaceLightEffect#verifyArrayCounts`），不一致时直接拒绝本链生效 |
| 链内目标 | `PostChain.getTempTarget(name)` | 名字与链 JSON 的 `targets` 一致；只有声明尺寸等于屏幕尺寸的目标会跟随窗口 `resize`，显式声明其它尺寸的目标不会 |

链 JSON 的三个加载期约束：`targets` 是**数组**（字符串项按屏幕尺寸建，对象项可给 `width` / `height`）；`auxtargets` 的 `id` 在**加载时**解析，引用未声明的目标会让整条链加载失败；每条链的目标表彼此独立——跨链共用一份副本要么注入目标表，要么把两个效果并入同一条链。

## 诊断配方

改深度相关代码前先量，别靠肉眼：

1. **四时刻回读**：在 `AFTER_WEATHER`、`AFTER_LEVEL`、`RenderLevelLastEvent` 的高/低优先级各回读一次主目标深度（绑目标 FBO 后 `glReadPixels(GL_DEPTH_COMPONENT, GL_FLOAT)`），逐像素比较数组并统计远平面占比。"判据失效"与"深度被抹平"在这一张表里立刻分开。
2. **判据复算**：把着色器的遮挡判据在 CPU 侧按同一公式复算，输出"被遮挡 / 正常 / 无几何"的判定图，与截图对照。shader 输入与复算不一致、或复算与画面不一致，都能定位。
3. **诊断代码必须零副作用**：结束时还原主目标绑定与深度写掩码；一次按键只采一帧（缺收尾标志会每帧截图跑飞，几十秒能写掉几百 MB）。探针留下的状态偏差会改变被观察的现象本身——本项目出现过一次：探针把 FBO 0 留在 DRAW 上，那次清除因此打到窗口而不是主目标，缺陷看起来"自己好了"。
4. **观感不是验证**：折射的画面色偏与深度无关——它直读主目标深度的那段时间里，遮挡判据一次都没成立过，画面却一直"看起来能用"。任何深度相关改动都要给出数字对照（例如遮挡像素占比 0.0% → 68.0%）。

## 构建与验证

- 有 JVM 占用 neoforge 的 artifact jar（开发客户端、另一个 Gradle 构建）时，`createMinecraftArtifacts` 删不掉它、报 `Unable to delete file`。`-x createMinecraftArtifacts` 只排除根项目的同名任务，复合构建里 `:Spark-Core` 与 `:BallisticsFramework` 的仍会执行，因此要逐个限定：`gradlew compileJava -x createMinecraftArtifacts -x :Spark-Core:createMinecraftArtifacts -x :BallisticsFramework:createMinecraftArtifacts`。
- 改链 JSON 或着色器后要让链**重新加载**：链在进入世界时懒加载一次、退出世界才释放，资源重载不会重建它。
- 改**程序** JSON（`shaders/program/*.json`）里的数组声明后必须重启客户端：数组 `count` 在链加载期与 Java 数组长度比对，不一致会直接拒绝本链生效（日志里有一条 `count 与 Java 数组长度不一致`）；只改数值不重启不算生效。
- 火光参数走内容包与网络：`common/mech/explosion/ExplosionParams` 的线格式变化要求对端同版本（registrar `sync:28.0.0`，`light` 的八个 float/整数逐个占位，其中 `near_radius`、`glow`、`glare` 各占一个 float），因此改这些字段时客户端与服务端必须同时更新。枪口火光参数不走网络：两端各自加载同一份弹种数据、客户端按本机数据推导，改 `visual.muzzle_flash` 不需要对端同版本。
- **光影会话与无光影会话的渲染状态不同**（深度写掩码），深度相关改动两个都要测；`run/config/iris.properties` 会滞后于游戏内开关，判断当前状态要读运行期值。

## 反模式

- 在 `RenderLevelLastEvent` 直读 `minecraft:main:depth`。
- 把任一 `capture*`（取深度快照）排在屏幕空间光照 `render()` 之后——那一帧的快照已经是 pass 清过的深度。
- 拿某一时刻读到的 `depthMask` 推断另一时刻的清除是否生效。
- 用与主目标格式不一致的目标接深度 blit。
- 在诊断代码里不做状态还原，或让它每帧重复执行。
- 把 int 或打包向量写进 `chain.setUniform`。
- 在本包文档与注释里写死行号（会随改动失准）——引用符号名。
- 在 CPU 侧回读深度来做逐光源遮挡剔除——那是一次 GPU→CPU 同步；S2 的片元形态把成本摊进已有的一次全屏 pass。

## 参考文件

- `docs/plan/进行中/渲染-屏幕空间光照通用化设计.md` — 通用光照通路的设计：提交契约、容量与优先级、诊断、爆炸火光与枪口火光、车灯的分期（P1、P2、枪口火光、P4 与 P5 的锥光打包已落地，P3 未实现；P5 的实机验收待做）
- `docs/plan/已实现/渲染-屏幕空间遮挡S3设计.md` — §2定义32点柔和平均与范围权重，§3定义有限厚度硬命中诊断参考，§8记录明确基线的实验和回放，§9列出实机验收。
- `docs/plan/进行中/武器系统-投射物曳光光照设计.md` — 曳光光照的完整设计（S1/S2 落地形态与实测待办见 §十五）、折射的深度快照、链次序不变量与 F1 的落地/实测记录（§5.1、§5.2、§6.7、§七）
- `docs/plan/已实现/武器系统-爆炸波前视觉设计.md` — 屏幕空间折射的完整设计（几何、剖面、色散、深度的获取与比对）
- `client/fbo/OffscreenFbo.java` — 深度副本与离屏目标的既有写法
