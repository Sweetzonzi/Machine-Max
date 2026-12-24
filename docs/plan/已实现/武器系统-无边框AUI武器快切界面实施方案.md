# 武器系统：无边框 AUI 武器快切界面实施方案

> **状态**：已实现（P1–P5 代码、自动化测试及单人客户端实机渲染与交互验收已落地）。
> **设计来源**：[武器系统-多挂载轮盘与弹种筛选挂架设计备忘](../计划中/武器系统-多挂载轮盘与弹种筛选挂架设计备忘.md) · `../ARMS-Core/docs/机娘武器管理与操控布局设计备忘.md`
> **范围**：Machine-Max 两层武器控制分离（`ControlGroup` 候选权限层 + `ActiveWeaponSelection` 运行期激活层）、轻量双向同步载荷、跨装配体（`IPartAssembly`）3D 载体发射点与受击箱投影、全屏无阻挡 45° 绕中心折线元素、纯 Java（零 `<script>` / 零 Rhino）无边框单色 AUI 快切叠层、短/长按 `Tab` 状态机与输入门控、K17 / M1A2 预设适配及自动化测试。
> **范围外（留待后续阶段）**：飞行器 `fire_selected_belt_only` 与 `PAIR` 挂架配平（留待飞行器内容阶段）、ARMS-Core 肢体借手动画与 4 槽接入（本方案在 `SeatMapLayout#snapshot(IPartAssembly)` 与 `VehicleModelElement#setWeaponPreview` 预留跨装配体支持）。

本文源码短路径均相对 Machine-Max 仓库根 `src/main/java/io/github/sweetzonzi/machine_max/`；资源路径相对 `src/main/resources/`。

---

## 1. 架构总览与关键约束

### 1.1 两层控制模型

- **第一层（`common/mech/control/ControlGroup.java` / `ControlGroupSet.java`）**：慢配置权限域与候选池上界，声明操控模式 `ControlMode`、越级量 `priorities`、常驻随动 `view_targets` 与各槽武器候选频道（`main_weapon_targets` / `secondary_weapon_targets`）。两类目标表及合并结果均以有序 `LinkedHashMap` 保存（`ControlGroup#orderedCopy`、`ControlGroup#TARGET_MAP_STREAM_CODEC`、`ControlGroupSet#getMergedMainWeaponTargets`），确保 JSON 声明序在双端一致，首台默认选中确定稳定。操作入口为**短按 `Tab`** 循环切换子控制组。
- **第二层（`common/mech/control/ActiveWeaponSelection.java`）**：挂于 `AbstractControllableSubsystem` 的运行期激活状态，按槽维护当前激活的 `WeaponControllerSubsystem` 有序集合与显式空选标志；服务端按第一层候选池严格校验裁剪，拓扑变化或切换控制组时自动取交集，并在非显式空选且变空时回退为默认单选首台候选。操作入口为**长按 `Tab`**（≥ 180 ms）呼出快切叠层，松开后经 `WeaponSelectionPayload` 一次性提交。

### 1.2 纯 Java AUI 约束（零 `<script>` / 零 Rhino）

生产环境不保证存在 KubeJS 或 Rhino，前端界面严格以纯 Java DOM API 驱动：
- 模板 `assets/apricityui/apricity/machine_max/weapon_selector/weapon_selector.html` 与 `weapon_selector.css` 不包含 `<script>` 标签，视口声明 `<meta name="aui-viewport" content="mode=browser,width=1280,user-scalable=false">` 以与原版 GUI 缩放倍率解耦；全部 DOM 构造、类名切换、主题色变量注入与事件绑定均由 `client/render/gui/hud/WeaponSelectorOverlay.java` 通过 AUI `Document` / `Element` Java API 执行（先自顶向下 `appendChild` 取得已入树元素再绑定样式与 `mousedown` / `mouseenter` / `mouseleave` 监听），并在 `doc.body` 的 `load` 事件上挂热重载重绑钩子。
- 快切叠层以常驻复用的非模态 Overlay `Document` 承载，显隐仅在 `#ws-stage` 上切换 `mm-ws-hidden`（`display: none`），根文档声明 `<meta name="aui-mouse-events" content="intercept">`，开启期间由 `client/render/gui/hud/CustomHud.java#render` 暂隐载具 HUD 避免叠字重叠。长按 `Tab` 展开时调用 `mouseHandler.releaseMouse()` 释放指针而保持 `minecraft.screen == null`（不打断 `WASD` 机动）；关闭时检查 `!CursorReleaseController.isActive()` 再恢复指针锁定。
- 跨区 45° 绕行折线由自定义 AUI 元素 `WeaponCalloutElement`（`<machinemax-weapon-callout>`）在 `drawPhase` 中读取左栏悬停行 `Rect.of(hoveredRow)` 与右侧 3D 载体同帧投影出的发射点坐标，合批绘制 `Graph.drawFillRect` 与 `Graph.drawDiamond`。

---

## 2. 落地模块清单

### P1：两层运行期选择与网络同步

1. **有序控制组目标表**
   - `common/mech/control/ControlGroup.java#orderedCopy` 与 `TARGET_MAP_STREAM_CODEC` / `PRIORITY_MAP_STREAM_CODEC` 使用 `LinkedHashMap` 保序；
   - `common/mech/control/ControlGroupSet.java#getMergedMainWeaponTargets`、`#getMergedSecondaryWeaponTargets`、`#getAllMainWeaponTargets`、`#getAllSecondaryWeaponTargets` 统一按 `base → 活动子组` 声明顺序合并。
2. **第二层核心状态 `common/mech/control/ActiveWeaponSelection.java`**
   - 维护主/副两槽的激活集合（`LinkedHashSet`）与 `explicitEmpty` 标志，提供 `reconcile`、`resolveActive`、`selectSingle`、`toggle`、`applySnapshot`、`captureSnapshot` 与 `reset`；
   - 内嵌线格式结构 `TargetRef(subPartId, subsystemIndex)`、`BeltSelection(controller, beltIndex)` 与 `WireSnapshot`（解码上限 `MAX_WIRE_ENTRIES = 64`）。
3. **武器控制器按序切弹与发射器/弹药架查询**
   - `common/mech/subsystem/WeaponControllerSubsystem.java#selectBeltByIndex`：复用 `isSenderUsable` 与 `isAuthorizedForAmmoSelect` 归属门控，支持按 `getAvailableBelts()` 稳定下标直接切弹；
   - `common/mech/subsystem/WeaponControllerSubsystem.java#getActiveLaunchers` / `#getActiveAmmoSuppliers` 返回当前有效且未摧毁的发射器与供弹子系统列表；`#getAllBoundLaunchers` / `#getAllBoundAmmoSuppliers` 保留仍挂接在载具上的已摧毁发射器与弹药架，供 3D 预览呈现损毁告警（而非静默消失）。
4. **受控子系统候选/激活分离与精准退选清槽**
   - `common/mech/subsystem/AbstractControllableSubsystem.java` 提供第一层候选查询（`#getCandidateWeaponControllers`、`#getCandidateMainWeaponControllers`、`#getCandidateSecondaryWeaponControllers`）与第二层激活查询（`#getActiveWeaponControllers`、`#getActiveMainWeaponControllers`、`#getActiveSecondaryWeaponControllers`、`#isWeaponSlotExplicitEmpty`）。
   - `#getViewCandidates` 使用第一层候选池（切换激活武器不踢出当前观瞄）；`#findActiveWeaponViewpoint` 优先按第二层激活主/副武器检索，两槽皆空时回退第一层候选。
   - `#publishControlSignals` 按三段写入：`view_targets`（`firing=false`）→ 第二层激活主/副武器按 `(ISignalReceiver, arrivedChannel)` 合并扳机位与最高越级量后定向写入 `SignalPins.AIM_FIRE`；上一轮记录在 `lastWeaponSignalRoutes`、本轮未命中且不在 `view_targets` 覆盖集中的路线立即写入 `EmptySignal.INSTANCE` 释放操作权。`#clearInputSignals` 同步清空 `lastWeaponSignalRoutes` 对应槽位。
   - `#sendAmmoSelection` 仅投递至第二层 `#getActiveMainWeaponControllers`。
   - 提供 `#applyWeaponSelection`、`#captureWeaponSelection`、`#reconcileWeaponSelection` 与 `#resetWeaponSelection`（在 `#resetControlGroupToPreset` 与 `#restoreControlGroupPreset` 时复位）。
5. **双向轻量载荷**
   - `network/payload/WeaponSelectionPayload.java`：服务端在 `serverHandler` 校验 `AbstractControllableSubsystem.isControlledBy` 后调用 `applyWeaponSelection(snapshot, true)` 并向请求玩家回发权威快照；客户端在 `clientHandler` 调用 `applyWeaponSelection(snapshot, false)` 覆盖本地选态。
   - `network/MMPayloadRegistry.java`：`input` 协议组版本为 `input:12.0.0`，以 `playBidirectional` 注册 `WeaponSelectionPayload`。

### P2：K17 步战车与 M1A2 SEP 预设适配

1. `spark_modules/Machine-Max_K17/k17/control_groups/k17_gunner.json`：单一作战基础组（`groups: []`，`active_index: -1`）；`view_targets` 挂载 `crew_gunner_control` 维持炮塔随动，`main_weapon_targets` 按顺序声明 `crew_gunner_control`（30mm 机炮）与 `crew_gunner_control_atgm`（反坦克导弹），`secondary_weapon_targets` 声明 `crew_gunner_secondary_control`（7.62mm 同轴机枪）。
2. `spark_modules/Machine-Max_K17/k17/control_groups/k17_commander.json`：3 档纯权限角色组（`base` 观察 / `backup_fire_control` 备用火控 / `commander_override` 越级量 1 的车长超控）；两档火控组均在 `view_targets` 挂载 `crew_commander_control` 并在 `main_weapon_targets` 同池声明机炮与反坦克导弹，切权限档位时保留交集内的第二层激活武器。
3. `spark_modules/Machine-Max_M1A2_SEP/m1a2_sep/control_groups/m1a2_gunner.json`：单一作战基础组（组名 `controlGroup.machine_max.gunner`，`groups: []`，`active_index: -1`），`secondary_weapon_targets` 按顺序声明 `crew_gunner_secondary_control_coax762` 与 `crew_gunner_secondary_control_csamm`，默认单选 7.62mm 同轴机枪，支持右键多选双机枪齐射。
4. 同步清理 K17 与 M1A2 SEP 语言表（`lang/zh_cn.json`、`lang/en_us.json`）中无消费方的控制组译文键。

### P3：跨装配体 3D 载体投影与绕中心 45° 折线元素

1. **跨装配体快照与发射点采样 `client/render/gui/seat/SeatMapLayout.java`**
   - `#snapshot(IPartAssembly)`：载具走缓存路径，外部 `IPartAssembly`（如 ARMS-Core 机体）按部件 UUID 枚举子零件并计算参考件与包围盒；
   - `#launcherMuzzleWorldPosition` / `#launcherMuzzleWorldDirection`：优先通过 `SubPart#getAnimatedLocatorWorldTransform` 读取带动画姿态的发射器定位器世界坐标与朝向，缺省回退子零件刚体位姿矩阵与发射器实时枪口位姿。
2. **纯几何视角择优与绕行路由 `client/render/gui/element/WeaponSelectorGeometry.java`**
   - `#pickBestView`：比较 `ViewPreset.TOP(yaw=0°, pitch=84°)` 与 `ViewPreset.FRONT(yaw=180°, pitch=0°)` 的 `projectedArea * (0.35 + meanD + 0.5 * minD)`，无须按载具类型硬编码即可为平铺载具择优俯视图、为直立人形态机体择优完全正视图；
   - `#routeCallout`：围绕中央观测避让带 `KeepOutRect.forViewport(w, h)`（横向 `35%–65%`，纵向 `21%–67%`）择短走上方或下方走廊生成 45° 主干与多发射点分叉折线。
3. **3D 武器定位预览、Part 级轮廓勾边与静暗座舱异常色**
   - `client/render/gui/element/WeaponSelectorPreviewState.java`：在叠层控制器、3D 预览元素与折线元素之间单线程传递候选列表、槽位编号（`1 / 2 / 3 / 4`）、悬停武器、悬停弹链（`#effectiveBelt`）、轨道视角与当帧投影出的发射点文档坐标；定义静暗座舱健康分级 `HealthSeverity`（`#subsystemSeverity`、`#weaponSeverity`、`#severityRgb`）：≥50% 严格维持单色主题色（无绿色干扰），<50% 转琥珀（`DAMAGED_AMBER_RGB = 0xF2A629`），损毁转警示红（`DESTROYED_RED_RGB = 0xE54848`）。
   - **Part 级 1px 轮廓核心着色器**：`assets/machine_max/shaders/core/rendertype_xray_outline.{json,vsh,fsh}` 经 `client/MachineMaxClient.java#registerCoreShader` 独立容错注册至 `client/render/MMRenderTypes.java#xrayOutlineShader`。将每个 `AbstractPart` 以唯一平面整数 ID 绘入按 `renderScale × guiScale` 1:1 物理像素采样且带深度缓冲的离屏目标（`MMRenderTypes.MAINTENANCE_SOLID`），片段着色器对齐纹素中心执行精确整数 ID 比较：外缘 1px（8 邻域）输出单色外轮廓、外侧 1px（4 邻域）输出暗墨衬边以抵抗亮天空/白云、不同 Part 交界处（右/下单侧邻域）输出严格 1px 不加粗的柔和 Part 分界线，同一 Part 内部全部像素 `discard` 让底层 X-ray 透视原样透出且绝无立方体内部杂线。
   - `client/render/gui/element/VehicleModelElement.java#setWeaponPreview`：支持左键拖拽旋转、滚轮缩放与双击复位，采用四层分级渲染：第一层经 `#drawMonochromeXray` 复用 `MMRenderTypes.solidXray()` 轻透车体（默认 `0x1E` / 悬停 `0x13`）透出轮胎与内构；第一点五层经 `#drawPartSilhouetteOutlines` 叠加 Part 级 1px 轮廓（`#releaseWeaponSurface` 随文档销毁释放离屏 FBO）；第二层经 `#drawWeaponInternalBones` 遍历 `#getAllBoundAmmoSuppliers` 与 `#getAllBoundLaunchers`，按「待命 → 激活 → 悬停」、静暗异常健康色与 `#effectiveBelt`（含悬停弹种芯片的实时预览联动）分级绘制实心 HitBox 骨骼；第三层经 `#drawWeaponMarkers` 叠加 `MaintenanceModelAnnotations#drawHitboxOutline` 1px 轮廓描边、发射点靶标（损毁发射器改绘暗墨衬底警示红 `×` 并隐藏朝向线与激活槽徽章）、枪口朝向线、瞄准框，以及**仅悬停时**在关联弹药架中心绘制的防重叠暗墨微标 `#drawRackMicroLabel`（格式如 `HE 4/24`、`AP 3/24`、`损毁`）。
   - `client/render/gui/element/WeaponCalloutElement.java`（标签 `machinemax-weapon-callout`，在 `client/MachineMaxClient.java#registerAuiElements` 注册）：在 DOM 树中排在 `<machinemax-vehicle-model>` 之后，同帧读取悬停条目右缘与发射点坐标，通过 `MaintenanceModelAnnotations#line` 的半宽重载先铺 2.8px 暗墨衬底（`0xAA111412`）再叠绘 1px 静暗语义色 45° 绕行折线与分叉节点，确保跨越白云、天空与亮面建筑时清晰不丢线。

### P4：无边框单色 AUI 快切叠层、短/长按 `Tab` 与输入门控

1. **纯 HTML + CSS 模板**
   - `assets/apricityui/apricity/machine_max/weapon_selector/weapon_selector.html`
   - `assets/apricityui/apricity/machine_max/weapon_selector/weapon_selector.css`
   - 左栏约 26% 贴左缘无外框槽位列表（含槽位反白数字 `1 / 2`、触发键帽、多选 `[×N]` 与显式全取消 `[停用]` 槽位标签、激活态实心左侧竖条与实心圆点、静暗健康异常类 `.is-damaged` / `.is-destroyed` / `.is-dry`、多弹种内联展开条及悬停弹链实时联动预览），中央约 38% 完全留空，右栏约 36% 透明悬空 3D 载体投影。严格单色 `--mm-accent-rgb`（跟随 `MMClientConfig#getHudAccentColor`，缺省象牙白 `242, 244, 240`），仅对受损/损毁异常态破色；标题、槽位标签与底栏提示配极轻无边框暗墨微衬底以保证亮天空可读性，无外层窗口边框、弧线、标尺与模糊暗影。
2. **叠层控制器 `client/render/gui/hud/WeaponSelectorOverlay.java`**
   - 负责常驻 Overlay `Document` 生命周期、纯 Java DOM 列表渲染、左键单选 / 右键多选或取消 / 多弹种直选 / 悬停焦点跟踪，以及关闭时一次性提交 `WeaponSelectionPayload`；登出世界时由 `onLoggingOut` 释放文档。
3. **短/长按 `Tab` 状态机与输入门控 `client/input/WeaponSelectorClient.java`**
   - 在 `ClientTickEvent.Pre` 轮询 `KeyBinding.generalCycleControlGroupKey.isDown()`：短于 180 ms 松开触发控制组轮换，持续 ≥ 180 ms 打开 `WeaponSelectorOverlay` 并主动向服务端补发主/副扳机松手包，松开 `Tab` / 切屏 / 窗口失焦 / 换座时关闭并提交。
   - `client/input/RawInputHandler.java`、`client/input/CameraController.java#turnCamera`、`external/js/hook/KeyHooks.java#onMouseButton` 在 `WeaponSelectorOverlay.isOpen()` 期间屏蔽武器开火、切弹、视角转动、自由视角、镜头变焦与控制组自定义按键；`WeaponSelectorClient` 在 `EventPriority.LOW` 兜底取消叠层开启期间落到中央空白区的鼠标点击与滚轮事件。

---

## 3. 自动化测试与验收记录

### 3.1 单元测试（`.\gradlew --offline test`）

- `common/mech/control/ActiveWeaponSelectionTest`：固定 `ControlGroup` / `ControlGroupSet` 在 JSON 解码、合并及 `STREAM_CODEC` 往返中的频道声明保序，以及 `WeaponSelectionPayload` / `WireSnapshot` 编解码往返与 `MAX_WIRE_ENTRIES` 超限拒绝。
- `client/render/gui/element/WeaponSelectorGeometryTest`：固定平铺装甲载具自动择优 `TOP`、直立人形态机娘（含同侧 Z 深度差武装）自动择优 `FRONT`、单武器回退策略，以及 45° 绕行折线全起止高度组合零穿越中央 `KeepOutRect` 与上下走廊择短。
- `client/render/gui/hud/WeaponSelectorOverlayStyleTest`：无头解析真实 `weapon_selector.html` + `weapon_selector.css`，固定模板零 `<script>`、初始 `mm-ws-hidden` 为 `display: none`、移除隐藏类后正常显示、注入 `--mm-accent-rgb` 正确解析单色主色，以及自顶向下 `appendChild` 返回已入树节点。

### 3.2 服务端集成测试（`.\gradlew --offline runGameTestServer`）

- `common/gametest/WeaponSelectionGameTest`（批次 `mmWeaponSelection`，3 项全绿）：
  1. `k17GunnerTwoLayerSelectionAndViewKeepAlive`：验证 K17 炮手单一控制组、候选序 `[30mm, ATGM]`、默认单选 30mm、切至 ATGM 时 30mm 经 `view_targets` 维持 `firing=false` 炮塔随动、双主武器多选齐射、副武器显式空选立刻发 `EmptySignal.INSTANCE` 释放操作权，以及越权目标 ref 拒绝与回退。
  2. `k17CommanderRoleGroupsPreserveLayer2AndElevatePriority`：验证 K17 车长 3 档纯角色组、备用火控切至车长超控时交集内第二层选态（ATGM）保持不变且越级量升至 `1`、切回无武装基础组时旧信号立即释放。
  3. `m1a2GunnerSecondaryDefaultSingleAndMultiSelect`：验证 M1A2 炮手单一控制组、双副武器默认单选 7.62mm 同轴、右键多选双机枪齐射、单选切至 12.7mm 时同轴立即释放操作权，以及 `WireSnapshot.beltSelections` 服务端切选 M1A2 主炮 AP/HE 弹链。

### 3.3 回归与客户端实机验收

- 静态检查与单元测试：`.\gradlew --offline test checkSchemas checkDocs checkContent` 全量通过。
- GameTest：150 / 151 通过（`mmWeaponSelection` 3 项及 `mmSignal` / `mmViewpoints` / `mmSeatSwitch` 全部通过；仅 `CouplerSamePartGameTest#captureForcePullsOnlyInsideRange` 出现与本次改动无关的门锁合拢力物理步失败）。
- 客户端实机验收（`runClient` 1280×720，经 AutoJS 驱动真实输入路径与实机截帧确认，冷启动自动加载 `machine_max:rendertype_xray_outline` 无着色器报错）：
  1. K17 炮手座默认态：左栏无边框单色列表与暗墨微衬底文字在亮天空/草地下清晰可读，中央视口留空且载具 HUD 暂隐不重叠，右侧轻透 X-ray 车体显影 8 轮结构，叠加 1:1 物理像素 Part 级轮廓（车体、炮塔、车轮分界清晰且零立方体内部杂线）、实心高亮 30mm 机炮与炮塔弹药架、`1 / 2` 反白徽章以及低饱和度待命四联反坦克导弹箱；
  2. K17 炮手座悬停反坦克导弹：非悬停层退暗，炮塔两侧 4 管导弹箱实心高亮并叠加全亮 1px 受击箱描边、四角瞄准框与 2.8px 暗墨衬底 45° 下方走廊四分叉折线；
  3. K17 炮手座战损静暗异常态：健康 30mm 主炮严格维持单色象牙白；外侧两管受损（25% / 35% 耐久）反坦克导弹箱在 3D 与左卡精确标琥珀色（内侧两管完好导弹箱维持单色）；损毁的并列机枪左卡转红并显示 `损毁`，3D 发射点改绘暗墨衬底警示红 `×`；
  4. M1A2 SEP 炮手座多弹种微标与右键多选/空选：Part 级 1px 轮廓在亮蓝天空与白云下清晰分离车体、炮塔、侧裙甲与 CROWS 武器站；右键 `mousedown` 多选双机枪显示 `[×2]`，全右键取消后出现 `[停用]` 标签；左键切选 `2 HE` 并悬停主炮，2.8px 暗墨衬底 45° 折线跨越纯白云朵直指 120mm 炮口，炮塔尾舱双弹药架仅在悬停态亮出不重叠的 `HE 4/24`（主高亮）与 `AP 3/24`（次暗）暗墨微标，松开 `Tab` 后服务端权威状态与前端草稿一致。
