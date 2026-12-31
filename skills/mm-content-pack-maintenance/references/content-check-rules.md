# `checkContent` 内容包引用检查判据表

`.\gradlew --offline checkContent` 读取全部内容包 JSON 与 `data/machine_max/recipe/fittings/` 原版合成配方，在构建期拦截进游戏后静默失效的错误。所有索引按全部内容包合并构建，自动跳过各包 `docs/`（由 `syncSchemas` 管理）。

| # | 检查项 | 判据与静默失效表现 |
| --- | --- | --- |
| 1 | 模板 ↔ 装配体 ↔ 载具蓝图 | 每份装配体/蓝图的 `template` 指向存在模板且与自身文件名同名（不带 `.json`）。反方向不要求：无装配体/蓝图的模板不进创造栏，供结构车位与 `/mm vehicle summon` 使用。 |
| 2 | JSON 资源引用 | `<命名空间>:…png` 必须落在该命名空间同名相对路径；`<命名空间>:…geo` 须在该命名空间 `models/` 下递归存在。跨命名空间错挂判失败；外部 mod 命名空间跳过。 |
| 3 | 材质命中火花粒子 | 材质 `particles` 段（`hit_pen` / `hit_un_pen` 等）每项按 `<namespace>:<文件名>` 在 `particles/**/*.particle.json` 存在；缺失在客户端静默跳过。 |
| 4 | 粒子间事件引用 | `.particle.json` 的 `events` 中 `particle_effect.effect` 须指向存在的粒子定义。 |
| 5 | 粒子颜色字面量位数 | `.particle.json` 中 `#` 开头字符串须为 `#RGB`、`#RRGGBB` 或 `#AARRGGBB`（Alpha 在前）；位数非法时引擎只取前 6 位且 alpha=1。 |
| 6 | 音效事件引用 | 内容命名空间的事件须在内容包 `sounds/sounds.json` 或 `assets/<ns>/sounds.json` 注册。空间音效 `sound_id` 可仅注册 `<事件名>_interior`。座位型号的 `sounds.target_locked` 与 `sounds.target_lost` 直接写资源 ID 字符串，须精确匹配事件名。跳过 `minecraft:` 与外部 mod 的注册检查。 |
| 7 | 座位控制组预设 | `control_group_preset`（id 取 `control_groups/` 下文件名，不含子目录）须在合并索引中存在；保留值 `machine_max:empty`（不挂预设）豁免。 |
| 8 | 连接点信号表 | 本变体内子系统目标须接受对应到达频道；`signal_translations` 每个目标频道须在同一张 `signal_targets` 中；内部连接点（`"internal": true`）禁止配这两张表（同 Part 直连写子系统名）。 |
| 9 | 交互区目标 | `signal_targets` 须指向本变体子系统、连接点或 `local`/`global`（同频道不得同时写 `local` 与 `global`）；禁止指向交互区或不存在名；既无事件线又无可交互子系统判失败。 |
| 10 | 交互区跨零件事件线 | 模板配对的连接点对侧必须将到达频道写入 `signal_targets`；落总线的到达频道须匹配控制器 `event.<名>`；同变体多交互区向同一连接点发送的频道不得重名；进模板零件的事件线连接点须被配对。直连发 `interact` 由对侧转译，透传保留各自具名频道。 |
| 11 | 履带临时配方 | `recipe/fittings/*.json` 的 `result.components["machine_max:fitting_type"]` 须指向 `type == "track"` 的 `fittings/<名>.json`，且每个第一方履带型号恰好一条配方。 |
| 12 | 名字键构形与译文 | 子零件/子系统/连接点/交互区/控制组名字须符合 `<类别>.<命名空间>.<名字>` 三段（名字段不含点），且在该命名空间合并语言表中有 `zh_cn` 与 `en_us` 译文。`machine_max` 命名空间词条写在 builtin。 |
| 13 | 名字引用可达性 | 变体 `condition`、`subsystem`/`connector`/`signal_targets`/`control_outputs`、动画 `local.has_connector`/`connector_offset`/`subsystem_destroyed`、模板连接点名须在对应作用域内可达（变体→本变体、动画→引用变体并集、模板→全包并集；音效 id 不计入）。 |
| 14 | 转向轮布局 | 含 `car_controller` 的变体中，转向轮（`yr` 有行程）不得全挤在同一轴上（全轮转向允许但须纵向跨轴）；第一方内容判失败，运行期仅对第三方包退化为宿主质心转向并打 WARN。 |
| 15 | 视点发现表 | 双向核对 `camera_discovery_targets`：写出的 `subsystem.` 须指向本变体 camera/sight、`connector.` 须存在、广播频道须被某视点 `discovery_inputs` 声明、禁止写默认频道 `camera_sight`；每台视点在模板装配体内须至少有一个声明者。 |

## 补充口径

- **描述页面缺失不判失败**：蓝图/装配体 `tooltip` 指向 `documents/tooltips/` 下的 AUI 页面，缺失仅回退为原版 tooltip 并输出 `[AUI Tooltip]` 警告。
- **控制组预设保留值**：`machine_max:empty`（`AbstractSubsystemAttr.NO_CONTROL_GROUP_PRESET`）不落地文件，不算缺失。
