# 材料弹痕验收

测试环境为 Minecraft 1.21.1、NeoForge 21.1.219、Java 21、Machine-Max 1.0.4、Spark-Core 2.1.7、BallisticsFramework 1.0.0.alpha.17 和 VoxelCarve 1.4.0。配置示例见[材料定义](../../wiki/6-内容包制作教程/6.6-材料定义.md)。

## 材料对照板

在项目根目录运行 `./gradlew -PmmDecalFixture=materials runClient`，进入本地单人世界。夹具把灰板放在玩家首次水平朝向的前方四格。灰板从材料注册表读取规则，直接调用 Spark 的贴花投影器。夹具不进入发布包。

![同一灰板上八种材料在击穿、挡停和跳弹时的外观](materials.png)

从左到右为结构钢、玻璃、冰、硬木、软木、普通轮胎、PVC、纸。前两行分别为 30 mm 和 84 mm 击穿，第三行为 84 mm 挡停，末行为 45 mm 跳弹。玻璃的 30 mm 击穿恰好达到 0.21 格阈值，选用 16×16 图案。冰复用裂纹并乘上蓝色。纸张显式关闭跳弹留痕，右下角为空。

## 实车与两名观察者

在平坦世界分别放置 `machine_max:kluo_hull`、`machine_max:van_wheel` 和 `machine_max:van_seat`。通过本机开发脚本在服务端物理步创建游戏内的弹丸，经过碰撞、穿甲、主线程提交、网络及客户端表面投影。按部件比对服务端有序记录和客户端模型中同一 UUID 的贴花。开发客户端的对照板独立于这些部件。

![同一车身的风挡裂纹和进气格栅左边的金属孔](glass-and-steel.png)

图中使用 `machine_max:30mm_3ubr6_ap` 分别命中 `FrontGlass` 和 `HullHitBox`。前者绑定可见的 `Clearglass` 骨骼，使用 `glass_pierce_16.png`，后者绑定 `Hull`，使用 `penetration_8.png`。两者属于同一子件。独立的车门 GameTest 还验证了共用穿透分组的后视镜与门板。

| 普通轮胎表面 | PVC 座椅靠背 |
|---|---|
| ![胎面撕裂边缘](tire.png) | ![座椅靠背的塑料破口](seat.png) |
| `rubber_puncture_16.png` | `plastic_pierce_16.png` |

### 记录、重载与同步

下表的数量只统计车身、轮胎和座椅上的弹痕。服务端保存接触，客户端仅对有接收面的命中生成网格。后排两块玻璃在命中后没有可见接收面，这两条记录没有被投到其他部位。客户端每帧按预算处理可见模型，转入视野后再检查网格。

| 场景 | 实测结果 |
|---|---|
| 游戏内资源重载 | 6 条记录顺序一致。风挡、钢板、胎面和座椅共 4 个可见绑定，后窗 2 条无网格。 |
| 退出进程，重新启动并读档 | 用未达到整车摧毁条件的轮胎作为存档样本。车身 4 条、轮胎 1 条、座椅 1 条，逐项比对 UUID、命中箱、结果、口径与图案，保存和恢复一致。 |
| 第二个客户端中途加入 | 通过本机回环地址接入，收到全部 6 条有序记录。 |
| 同步实时命中 | 服务端触发一次挡停和一次跳弹，两端记录总数依次为 7 和 8，结果分别为 `BLOCKED` 和 `RICOCHET`。 |
| 观察者离开跟踪范围，期间维修 | 三个部件均已摘下。恢复车身 1 点结构耐久，主机清掉首条风挡记录。观察者离开时本地车身有 6 条，回来后全量快照校正到 5 条，两端逐项匹配。 |
| 双端在线，修满车身 | 用 `SubPart.repair` 恢复至 150 点，两端车身 5 条清至 0 条。轮胎、座椅各留 1 条。 |
| 修复玻璃子系统后再次命中 | 两个 30 mm 命中分别生成风挡裂纹和金属孔。主机和观察者的部件记录与可见贴图一致，见实车截图。 |

## 自动回归与边界

```powershell
.\gradlew --offline check build runGameTestServer compileDecalFixtureJava
.\gradlew --offline -PmmUseUpstreamSources=true check build runGameTestServer compileDecalFixtureJava
```

依赖来源、同级目录要求和缓存准备见[开发说明](../../../AGENTS.md)。源码联调使用 Spark-Core `1e334e6` 和 BallisticsFramework `48dc16b`，VoxelCarve 使用项目锁定的 1.4.0 二进制。在代码提交 `5a07c62b4` 上用 Gradle 8.12 验证锁定依赖，用 Gradle 8.9 验证源码联调。两条路径各通过 1,205 项单元测试、7 项着色器诊断和 233 项服务端 GameTest。发布包内含全部 21 张图案，未包含开发夹具。

- `HitDecalStyleTest` 覆盖尺寸钳制、分档边界、乘色编解码、无材料声明时的覆写、按结果继承以及错误配置。拼错字段或显式写 `null` 会报告错误。
- `HitDecalTextureTest` 读取第一方材料的 PNG，核对可见像素和透明背景。以 `731fe3dd7` 为基线，14 份材料文件只有 `visual.hit_decals` 发生变化，引用 21 张 PNG，其中 4 张为通用金属图案。
- `HitDecalTest` 覆盖无 `hit_box` 字段的存档、异常记录隔离、蓝图、挂入快照、容量和清理顺序。`ProjectileHitBatchTest` 通过 4,101 条短键或长中文键记录检查分包和淘汰标识。
- `HitDecalGameTest` 验证真实部件的直接命中、关闭图案后弹丸正常穿出、存档恢复、装配体快照和维修。
- 同时包含推进器点火与材料弹痕的版本使用 `sync:47.0.0` 与 `misc:9.0.0`，客户端与服务器需配套更新。没有命中箱键的存档沿用通用金属图案。
