# client/render/post/ — 屏幕空间后处理

**范围**：`PostChain` 后处理效果及共享世界深度通路（爆炸波前折射、通用屏幕空间光照、过载黑视、失色、CRT）。屏幕空间光照按「来源 → 光源表 → 效果」三层解耦。完整文件清单、光照数学/数组打包、S3/D2/D3 参数及诊断配方见 [docs/dev/post-processing-reference.md](../../../../../../../../../../docs/dev/post-processing-reference.md)。

## 核心入口

- `PostProcessingManager.java`：唯一事件订阅点与次序所有者（`AFTER_LEVEL` 取折射与光照两份深度快照并提交光照；`RenderLevelLastEvent` 跑折射 → 过载 → 失色；GUI 阶段跑 CRT）。
- `ScreenSpaceLightEffect.java` / `ScreenSpaceLightBuffer.java` / `ScreenSpaceLightSource.java`：通用光照三层核心（容量 `N = 32`，6 个打包数组每槽 25 float，加载期 `verifyArrayCounts` 校验 JSON `count`）。
- `BlastDistortionEffect.java` / `ScreenSpaceDepthPyramid.java` / `PostProcessingGpuState.java` / `ScreenSpaceLightCapture.java`：折射、深度层级、GL 状态保护与同帧诊断截取。

## 四条硬约束

1. **世界深度快照必须取在 `RenderLevelStageEvent` 的 `AFTER_LEVEL`**（手部清除之前，不含手部/HUD，且不受无光影/Iris 深度写掩码差异影响）。
2. **所有需深度的 pass 从快照采样**，不声明 `minecraft:main:depth`。
3. **快照深度格式须与主目标逐位相同**（本仓库基线为 `GL_DEPTH32F_STENCIL8` 带 stencil）；手工 `new TextureTarget` 须调用 `enableStencil()`，链 JSON 目标由 `PostChain.addTempTarget` 自动镜像。
4. **帧内全部快照必须在首个输出到 `minecraft:main` 的 pass 之前取完**（光照 pass 的 `blit → main` 会清空主目标深度为常量 ~0.12 m）。

## 会静默出错的高频坑

| 症状 | 原因 | 处置 |
| --- | --- | --- |
| 光斑/环上下镜像 | 全屏 quad 正交投影 `y=0` 在屏幕下沿，`px.y` 自下而上 | `q.y = (px.y - H/2) / f` 与 `c.y = H/2 + f·C.y/zc` 保持同号 |
| `copyDepthFrom` 报 `GL_INVALID_OPERATION` | 快照缺 stencil，与主目标格式不匹配 | 用链 JSON 声明目标或对 `TextureTarget` 调 `enableStencil()` |
| 后续渲染错位/清到窗口 | `copyDepthFrom`/`clear`/`resize`/`PostChain` 构造把 FBO 0 绑在 DRAW | 每处之后调用 `main.bindWrite(true)` |
| 清屏无效或深度被抹 | `glClear` 受 `GL_DEPTH_WRITEMASK` 与剪裁框影响 | 临时 `_depthMask(true)`，随后还原原值 |
| 光晕远处提前截断或天空消失 | 把前向深度 `zfwd` 当作射线距离，或天空早退跳过光晕 | 写 `t_hit = zfwd · sqrt(1 + |q|²)`；天空像素须走同一光晕循环 |
| 星芒越界伸入或被前景切缺口 | 漏判光心在视口内，或复用光晕 `t_hit` 截断星芒 | 光心离屏整条跳过；星芒仅受光源级 S2 否决，不按像素深度截断 |
| 光晕被墙半挡却整片消失 | 把 S2 `continue` 套到光晕上 | S2 仅否决星芒；光晕只认逐像素 `t_hit`，表面项由 S3 决定 |
| S3 遮挡几米外失效 | 在 `raw` 深度上做相对偏置（1% raw ≈ `0.2·z²` 米） | 厚度与偏置按米定义，在 5 m / 10 m / 30 m 三档验收 |

## uniform、目标与验证要点

- **标量 `PostChain.setUniform(String, float)`**：只写第 0 分量（勿打包向量/小数组）；**int uniform 会 NPE**，计数一律用 float。
- **数组 `Uniform.set(float[])`**：每帧全量写入；数组长度须 ≥ JSON `count`，不足时只打 WARN 并整段忽略。
- **链目标**：`PostChain.getTempTarget(name)` 仅屏幕尺寸目标随窗口 `resize`；`auxtargets` 在加载期解析，缺目标整链失败。
- **重载与双测**：改链 JSON/着色器须重新进世界（资源重载不重建链）；改程序 JSON 数组 `count` 须重启客户端；深度改动须同时测试无光影与 Iris 会话，隐藏窗口 GPU 探针走 `.\gradlew --offline probeTest --tests '*ScreenSpaceLightProbe'`。
- **协议联动**：`ExplosionParams` 线格式改动需双端同版本（`sync` 协议组）；枪口火光参数不进网络。

## 反模式

- 严禁在 `RenderLevelLastEvent` 直读 `minecraft:main:depth`。
- 严禁把任何 `capture*` 排在屏幕空间光照 `render()` 之后。
- 严禁用某一时刻的 `depthMask` 推断另一时刻的清除行为。
- 严禁在诊断代码里遗漏 GL 状态还原，或缺失单帧收尾标志导致连拍。
- 严禁在 CPU 侧回读深度做逐光源遮挡剔除（GPU→CPU 同步 stall）。

## 参考文档

- [docs/dev/post-processing-reference.md](../../../../../../../../../../docs/dev/post-processing-reference.md) — 完整文件表、光照三层契约、S3/D2/D3 公式、四步诊断配方
- `docs/plan/进行中/渲染-屏幕空间光照通用化设计.md`、`docs/plan/已实现/渲染-屏幕空间光照物理化设计.md`
- `docs/plan/已实现/渲染-屏幕空间遮挡S3设计.md`、`docs/plan/进行中/武器系统-投射物曳光光照设计.md`、`docs/plan/已实现/武器系统-爆炸波前视觉设计.md`
