# FMOD bank 事件与参数参考

## 数据来源与读取口径

资源来自音效工程师提供的 `Desktop-11-11-14-51.zip`，整理日期为 2026-11-11。完整事件路径、2D／3D 属性、单次／持续属性、参数名、上下界、默认值和读写标记，均由 FMOD Engine 2.03.15 实际加载 bank 后读取。

行为定义以工程师随资源提供的说明为依据。只从事件名或参数名判断的用途在本文标为“命名推断”，具体数值映射待工程师确认。`persistent` 在本文写作“持续”，表示 Studio 未将事件标为 oneshot，具体循环与收尾由事件工程控制。

## 资源目录与 bank ID

下表路径相对于 `src/main/resources/spark_modules/`。配套的 Master 与字符串表统一放在 Builtin，`abrams.bank` 放在美系型谱包，M1A2 包通过 `meta.json` 的硬依赖使用两者。

| 文件 | 内容包内路径 | bank ID | 事件数 |
| --- | --- | --- | --- |
| Master.bank | `Machine-Max_Builtin/machine_max/fmod/Master.bank` | `machine_max:master` | 0 |
| Master.strings.bank | `Machine-Max_Builtin/machine_max/fmod/Master.strings.bank` | `machine_max:master.strings` | 0 |
| basic_vehicle_sounds.bank | `Machine-Max_Builtin/machine_max/fmod/basic_vehicle_sounds.bank` | `machine_max:basic_vehicle_sounds` | 39 |
| mfx.bank | `Machine-Max_Builtin/machine_max/fmod/mfx.bank` | `machine_max:mfx` | 25 |
| abrams.bank | `Machine-Max_US_Basic_Kit/machine_max/fmod/abrams.bank` | `machine_max:abrams` | 8 |

`mfx.bank` 的 Studio bank 路径为 `bank:/Mfx`。配置使用文件路径生成的 `machine_max:mfx`，事件使用下列大小写精确的 `event:/...` 路径。路径转 bank ID 的规则见 `../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/pack/modules/FModModule.kt#read`。

## 参数定义域与控制方式

范围均为闭区间。同名参数在本批所有包含它的事件中具有相同的范围、默认值和读写标记。每个事件实际拥有的参数以事件表为准。除 `Distance` 和 `load_trigger` 外，表中参数均为事件实例的局部可写参数。

| 参数 | 定义域 | 默认值 | 类型与来源 | 功能 |
| --- | --- | --- | --- | --- |
| `firing` | `{0, 1}` | 1 | 离散，工程师确认 | 1 表示连续开火，运行中由 1 设为 0 触发尾音。初始设为 0 再启动事件可触发单发 |
| `overheat` | `[0, 1]` | 0 | 连续，工程师确认端点行为 | 设为 1 停止枪声，触发散热与故障声。中间值的混音及故障后的恢复方式待确认 |
| `deaf` | `[0, 1]` | 0 | 连续，工程师确认端点行为 | 设为 1 触发循环耳鸣，设为 0 自动进入尾音。中间值行为待确认 |
| `interior` | `[0, 1]` | 0 | 连续，舱内外混音 | 0 表示舱外，1 表示舱内。SparkCore 绑定声源的播放路径按实时听者判定维护此值 |
| `rpm` | `[0, 100]` | 0 | 连续 | 发动机将怠速映射为 0、红线映射为 100；轮胎将实际 0～1200 r/min 映射为 0～100 并钳位；普通零件接触固定为 0。履带换算待定。轮胎材质纹理独立于 rpm |
| `load` | `[0, 1]` | 0 | 连续 | 发动机现有接线传入有效油门开度 |
| `load_trigger` | `[0, 1]` | 0 | 只读，bank 实测 | 事件内部的负载触发参数，由 Studio 工程维护 |
| `broken` | `[0, 1]` | 0 | 连续，命名推断 | 故障混音控制，端点含义、恢复方式与触发规则待确认 |
| `turn_speed` | `[0, 1]` | 0 | 连续，命名推断 | 炮塔转动速度混音控制，归一化基准及角速度换算待确认 |
| `amount` | `[0, 1]` | 0 | 连续，命名推断 | 履带／轮胎尖叫声的强度；轮胎接线将实际滑动速度 3～8 m/s 映射为 0～1 并钳位。该换算是代码侧标定，履带映射待定 |
| `surface` | `[0, 1]` | 0 | 连续，工程师确认 | 接触表面的材质纹理。0 水泥、0.2 泥土、0.4 雪、0.6 泥浆、0.8 木制、1 冰，中间值混合纹理 |
| `contact` | `[0, 1]` | 0 | 连续，工程师确认 | surface 所控制的材质声音纹理强度，该纹理独立于 rpm |
| `Distance` | `[0, 300]` | 0 | 自动、只读，bank 实测 | Studio 自动距离参数，由声源与听者空间状态驱动 |

发动机映射见 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/EngineSubsystem.java#tickFmodSound`。听者参数维护和可写参数筛选见 `../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/client/sound/FModSoundPlayer.kt#updateInterior` 与 `../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/client/sound/FModSoundPlayer.kt#isWritableParameter`。

## 已确认的事件行为

### 轮胎材质纹理与滑动摩擦

`event:/Default_Vehicles/Transmission/Tracks_and_Tires/tire_noise` 使用 surface 选择接触材质，使用 contact 连续控制该材质声音纹理的强度。工程师确认这层纹理独立于转速，rpm 为 0 时也能正常播放。

| surface | 接触表面 |
| --- | --- |
| 0 | 水泥 |
| 0.2 | 泥土 |
| 0.4 | 雪 |
| 0.6 | 泥浆 |
| 0.8 | 木制 |
| 1 | 冰 |

相邻档位之间的数值会混合材质纹理，例如 surface=0.3 混合泥土与雪。具体混合曲线由音效工程控制。

此事件可用于滑动摩擦音。将 rpm 固定为 0，用 surface 选择摩擦表面，用 contact 控制材质纹理强度。业务接线需根据接触与摩擦状态驱动 contact，并为静止或失去接触的状态处理音效强度或实例生命周期。

### 接触音效运行时接线

轮胎与普通零件的地形接触由 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/collision/CollisionEffectManager.java#tick` 在客户端播放。事件来自 `machine_max:basic_vehicle_sounds`，路径为 `event:/Default_Vehicles/Transmission/Tracks_and_Tires/tire_noise`；轮胎尖叫使用同目录的 `tire_screech`。接触音不读取材料的 sounds.fmod.bank，该字段供材料事件扩展预留。资源缺失、原生库不可用或实例创建失败时静音，持续活动期间每 20 tick 至多重试一次。

轮胎面由 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/SubPart.java#isWheelSurface` 判定，半径通过 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/SubPart.java#getWheelRadius` 查询，并同时要求该形状属于轮胎碰撞箱。轮胎面取零件局部 X 轴上的角速度绝对值，普通接触面的角速度与半径取 0。实际每分钟转数为 `|ω| × 30 / π`，事件 rpm 为 `clamp(实际转速 / 1200, 0, 1) × 100`。1200 r/min 是代码侧统一钳位基准，可按听感标定。

滑动速度 v_slip 是接触点相对对方的速度在接触平面内的长度，包含轮面自转贡献；滚动速度 v_roll 为 `|ω| × 半径`。当前强度换算如下，速度单位均为 m/s：

```text
roll    = clamp((v_roll - 0.5) / (20 - 0.5), 0, 1)
slip    = clamp((v_slip - 0.5) / (8 - 0.5), 0, 1)
contact = min(max(roll, slip), 轮胎面 ? 0.35 : 1)
amount  = clamp((v_slip - 3) / (8 - 3), 0, 1)
```

因此正常滚动由滚动项驱动纹理；锁死拖滑与普通零件刮擦可在 rpm=0 时由滑动项发声。轮胎面的材质纹理 contact 上限为 0.35，普通零件刮擦的范围为 0～1；钳位常量位于 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/collision/CollisionEffectManager.java#MAX_TIRE_CONTACT`。轮胎尖叫由实际滑动速度驱动，高滑移率本身不足以触发。强度计算位于 `CollisionEffectManager.java#CollisionSnapshot`，音高由事件参数控制，播放器使用默认音高倍率 1。

surface 使用接触方块状态：雪与覆雪方块为 0.4，冰为 1，泥与沾泥的红树根为 0.6，木质及斧采掘标签为 0.8，土、草、沙、羊毛及铲／锄采掘标签为 0.2，石、金属和未知方块为 0。雪覆盖优先于基底材质，分类实现见 `CollisionEffectManager.java#getSurface`。切换材质只更新同一实例的 surface，直接设置目标档位。

物理线程在物理步完成后发布不可变接触快照。每个 SubPart 持有轮胎、普通接触和轮胎尖叫三个独立声源，空间位置使用各自最近的接触点，多普勒速度使用零件平动速度；轮胎自转仅参与业务参数。静止或断触时将强度及 rpm 置 0，保留实例两 tick 后请求 Studio 停止过渡。部件销毁、载具区块卸载时立即停止实例；听者的 interior 按第一人称且正在控制任一子系统的规则实时维护。生命周期实现见 `CollisionEffectManager.java#ContactSound` 与 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/VehicleCore.java#setInLoadedChunk`。

健康履带的轮面由 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/track/TrackAudio.java#tick` 管理，接线见本文“履带运行时接线”。断带或解散的成员轮面进入本节的轮胎路径。普通接触面的持续刮擦接线涵盖原版地形和 Create 装置方块，撞击单次音效与 Master FX 接线独立。

### 履带运行时接线

一条履带的两层音由 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/track/TrackAudio.java#tick` 在客户端合成，一条履带一组声源，与它有多少个负重轮无关。型号在履带型号 JSON 的 `fmod` 里配置 bank 与事件，两层各自独立：

| 层 | 型号字段 | 事件 | 参数 | 起声条件 |
| --- | --- | --- | --- | --- |
| 滚动 | `fmod.roll` | `tracks_light`／`tracks_medium`／`tracks_heavy`／`tracks_muted` | `rpm` | 有成员接地且带速高于 `TrackAudio.ROLL_FLOOR`（0.2 m/s） |
| 滑移 | `fmod.screech` | `track_screech` | `amount` | 带速与接地成员对地速度之差大于 `TrackAudio.SLIP_FLOOR`（0.5 m/s） |

- `rpm` 与接触音同一个含义：`clamp(主动轮实际转速 / 1200, 0, 1) × 100`。同一辆车在同一带速下，`tracks_*` 与 `tire_noise` 落在同一刻度上。满刻度 1200 r/min 是代码侧的统一基准。
- `amount` 与 `tire_screech` 同一组常量：`clamp((滑移差 − 0.5) / (8 − 0.5), 0, 1)`，滑移差单位为 m/s。
- 两层各自回落：写了事件的那一层由 FMOD 发声，实例起不来（bank 未加载、事件缺失、参数写不进去）时该层在同一 tick 回落 OGG 采样并每 20 tick 重试一次；写空的那一层直接走 OGG 采样。同层两路不同时响；型号不写 `fmod` 时，整条履带的音只由 OGG 采样发声。
- 停住的履带没有滚动音：履带常年压在地面上，`contact` 在停车时同样成立，因此滚动层的 FMOD 另设 0.2 m/s 的起声带速，避免一条常驻的 rpm=0 循环音。
- 断带、解散、摧毁与部件移除都经 `TrackLink#dispose` → `TrackAudio#stop`，两层的 OGG 实例与 FMOD 实例一起停。断带之后的成员轮面由本文“接触音效运行时接线”的轮胎路径播放。
- 车内听者由播放器写入 `interior`。两层回落用的 `tire_metal`、`tire_extra_slip` 没有 `_interior` 变体，车内车外是同一份录音。

### 机枪

四个机枪事件均有 `firing`、`overheat`、`interior` 和自动 `Distance`。

| 场景 | 调用时序 |
| --- | --- |
| 单发 | 创建实例，将初始 firing 设为 0，然后启动 |
| 连射 | 初始 firing 设为 1，然后启动并维持同一实例 |
| 停火尾音 | 对正在连射的实例将 firing 设为 0，让事件完成自身尾音 |
| 过热或故障 | 对实例将 overheat 设为 1，触发工程定义的散热与故障声 |

`firing` 的 bank 默认值是 1，单发需要显式传入初始值 0。工程师说明中的尾音由参数变化触发。SparkCore 的 `fadeFmodSound` 对应 Studio 停止命令，入口见 `../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/client/sound/FModSoundPlayer.kt#fadeOut`。

### 发射器开火音运行时接线

发射器型号的 `sounds.fmod` 配置 `bank` 与 `fire`，由 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/LauncherSubsystem.java#playFmodFireSound` 在客户端主线程播放。事件的形态决定调用方式，型号侧不需要额外字段：

| 事件形态 | 判据 | 调用方式 |
| --- | --- | --- |
| 持续（机枪循环） | 事件能写 `firing` 参数 | 一次连射只起一个实例，首发起 `firing=1`；停火、打空或断发时设为 0，由工程完成尾音 |
| 单发（主炮） | 事件写不进 `firing` | 每个有发射的 tick 新起一个实例，实例自行结束 |

- 形态探测按 bank 与事件路径缓存在客户端会话内，每个事件至多多付一次失败创建；两条路径都失败时（事件缺失、实例创建失败）不缓存，下一发重试并回落传播音效。
- 弹壳音 `shell`、停火音 `cease_fire`、空膛音 `dry_fire` 没有对应的 Studio 事件，仍读发射器型号的 `sounds`。它们与开火音分层：FMOD 接手的只是开火这一层。这几个事件名写基础名，车内听者由播放器换成 `<事件名>_interior`；抛壳只有车内录音，因此车外不响。
- FMOD 没有接手时（未配置 `fmod`、bank 未加载、实例启动失败）开火音回到本型号的 `fire`：单发逐发播放 `"0.0"`，连射按 RPM 档位在 `"0.0"` 与循环音效之间切换并交叉淡入。
- `overheat` 与 `broken` 没有运行时来源：武器没有过热机制，故障混音属于待接线功能；炮塔被摧毁时直接收声，也不写 `broken`。`turn_speed` 的来源在炮塔驱动上，见本文“炮塔双机运行时接线”。
- 循环事件的射速由工程固定，不随型号的 `breech.fire_rate` 变化；`fire` 按实际 RPM 调音高与换档的做法在 FMOD 路径上没有对应参数，因此高射速武器应选射速接近的那一个事件。
- 一个发射管只有一个 `fmod.fire` 事件，同一门炮换弹种不换开火音。这一层与弹种无关：`fire`、`cease_fire`、`shell` 都配置在发射器型号上。弹种的 `sounds` 只承载"随打中的东西变化"的声音——命中已接入（见本文“弹种命中音运行时接线”），飞掠仍未接。
- 实例在部件移除（`onDetach`）与载具离开已加载区块（`VehicleCore#setInLoadedChunk`）时停止；交回 `firing=0` 的尾音实例超过 100 tick 仍未结束时强制停止。

### 弹种命中音运行时接线

命中音由弹种的 `sounds.fmod` 配置，事件取自 `machine_max:mfx` 里的 `Shells_Hit` 三组，按打中的东西选。它叠在"被击中方"那一层之上：一次命中在同一个点上响两个发声体的声音。

| 层 | 配置 | 触发条件 | 声音 |
| --- | --- | --- | --- |
| 弹头 | 弹种的 `sounds.fmod.hit_armour` | 击穿装甲 | 弹的爆音 |
| 被击中方 | 材质的 `sounds.hit_pen` | 击穿装甲 | 装甲被撕开 |
| 弹头 | 弹种的 `sounds.fmod.hit_ground` | 命中非空气方块 | 弹着地 |
| 被击中方 | 方块的 `SoundType.getHitSound()` | 命中非空气方块 | 方块碎屑 |

- **每个档位只有一条 `hit_armour`**：事件参数只有自动的 `Distance` 与播放器维护的 `interior`，没有能翻转"击穿／未击穿"的量。因此弹头层只在击穿时出现，未击穿只有材质的 `hit_un_pen`（钢、复合、反应装甲各不相同）——打穿了是弹的爆音叠装甲被撕开，没打穿是装甲挨了一下。工程将来补出未击穿事件时，加一个同形状的字段即可。
- **档位由作者按弹种写死**：`Small`、`Medium`、`Big` 之间没有推导规则，口径也不是判据——`machine_max:120mm_m829_apfsds` 的 `external.caliber` 是 26 mm 弹芯，档位仍是 `Big`。第一方内容按弹体大小取档：7.62／7.92／12.7／30 mm 取 `Small`，50／57／100 mm 取 `Medium`，120／125／152 mm 取 `Big`。信号弹 `machine_max:flare_illum` 不配这一层：它不撞装甲，落地的闷响也不属于 `Shells_Hit` 三档中的任何一类。
- **换弹种换命中音，换炮管不换**：这一层在弹种上，开火音在发射器型号上，两者正交。同一门炮打穿甲弹与榴弹的命中音因此可以不同。
- **两层互不替代**：弹种这一层没配事件、bank 未加载或实例起不来时只有它静默，被击中方照常发声；反过来也一样。命中不会因为音效配置残缺而变成静音。
- 播放位置是命中点，速度取零（命中点在世界里静止，多普勒没有意义）；定点 3D 单次事件播完由播放器释放实例。音量类别与被叠的那一层同档——装甲命中 `NEUTRAL`、地形命中 `BLOCKS`，玩家拉音量滑块时行为不变。
- **不带车内混音**：定点入口没有声源侧的听者判定，命中音按车外混音播放，与同一命中点上的材质音、方块音一致。要车内混音需两层一起改。
- 命中音效按投射物 id 查找弹种。地形命中使用命中包的 `objId`。装甲命中时，服务端把弹道投射物的 id 写入表现条目，其他伤害来源填 `0`。客户端仅在击穿时尝试播放弹头层的 `hit_armour`，查不到弹种或未配置事件时跳过这一层。网络包无需携带弹种注册键、bank 或事件路径。
- 同组的 `hit_water` 暂不接入：投射物管线里没有命中水体的判据，也没有对应的客户端表现通道。等水体命中做出来再接，配置形状与 `hit_ground` 相同。
- 播放走 SparkCore 的定点一次性入口 `SpreadingSoundHelper.tryPlayFmodSound(Level, bank, event, category, params, position, velocity)`，位置与速度在启动时取一次，不需要声源对象。一次性命中不要实现 `ISoundSpreader`——那是持续发声体的契约，播放器会一直持有它并按帧取样。

实现见 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/ProjectileHitSounds.java`。装甲命中的调用点是 `src/main/java/io/github/sweetzonzi/machine_max/network/handler/SubPartHitEffectHandler.java#play`，地形命中在 `src/main/java/io/github/sweetzonzi/machine_max/network/payload/projectile/ProjectilesHitPayload.java#handle`，下发投射物 id 的判定在 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/damage/SubPartDamageHandler.java#collectHitEffect`。

### Master FX

| 分类 | 事件行为与选择依据 |
| --- | --- |
| Flyby | 各种弹丸、火箭和车辆经过听者的音效，全部为 3D 单次事件，具有空间定位，没有事件参数 |
| Explode | small、medium、big、huge 四档爆炸，具有 interior 与自动 Distance |
| Destruction | building、ground、water 三类环境破坏，具有 interior 与自动 Distance |
| Shells_Hit | Small、Medium、Big 三组命中，每组提供 armour、ground、water。Explode 子组提供 he_small、he_big 装药破片弹药爆炸。均具有 interior 与自动 Distance |
| Effects/deaf | 2D 持续耳鸣，deaf=1 进入循环，deaf=0 进入尾音 |

工程师确认了分类用途。具体口径阈值、爆炸档位的威力阈值、远近层切换距离和各档混音曲线待确认。`flyby_large_slow` 表达慢速大口径的命名，事件名本身未给出速度阈值。

### 传动、操作与炮塔

| 事件或分组 | 用途与元数据 |
| --- | --- |
| Default_Vehicles/Transmission/Gears/gears_rattle | 传动齿轮声，3D 单次，带 interior 与自动 Distance。rattle 的具体工况为命名推断 |
| Default_Vehicles/Transmission/Gears/gears_grind | 传动齿轮声，3D 单次，带 interior 与自动 Distance。grind 的具体工况为命名推断 |
| Default_Vehicles/Cabin_Movements/lever_pull | 工程师指定用于手刹／换挡的操作音，3D 单次，带 interior 与自动 Distance |
| Default_Vehicles/Armament/Turret/*_manual | 手摇炮塔双机，horizontal 对应水平，vertical 对应俯仰。均为 3D 持续 |
| Default_Vehicles/Armament/Turret/*_hydraulic | 自动炮塔双机，按工程命名为液压型，horizontal 对应水平，vertical 对应俯仰。均为 3D 持续 |

四个炮塔事件各自使用 `turn_speed`、`broken`、`interior` 与自动 `Distance`。手摇／自动通过选择不同事件表达，选哪一个由炮塔型号的 `sounds.fmod` 写死。

### 换挡与手刹运行时接线

配置了 `sounds.fmod.bank` 与 `sounds.fmod.shift` 的变速箱持续监测同步后的挡位变化，第一方内容里只有军用载具包的专用型号属于这一类（`2s38:2s38_gearbox`、`k17:k17_gearbox`、`m1a2_sep:m1a2_gearbox`、`t90a:t90a_gearbox`、`type59:type59_gearbox`、`mtlb:mtlb_gearbox`、`sdkfz234:sdkfz234_gearbox`）。客户端每 tick 最多播放一次 `event:/Default_Vehicles/Transmission/Gears/gears_rattle`，升挡和降挡共用该事件。首次收到含挡位的同步快照只建立声音基线；首次 tick 和区块恢复后的首次 tick 也只记录状态。自动换挡和手动换挡共用实际挡位变化入口，按键请求但挡位未改变时没有换挡声。实现见 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/GearboxSubsystem.java#tickClientSounds` 与同类的 `onSyncedDataUpdated`。

不配 `sounds.fmod` 的变速箱由 `sounds.gear_up`／`sounds.gear_down` 指向 OGG 事件，升挡取 `gear_up`、降挡取 `gear_down`，音量 0.5、音高 1.2 由代码固定，单次播放，不参与车内外混音。Builtin 的六个通用型号与 Civilian 包的十款民用变速箱按尺寸分三档，供车包复用与作者参考：

| 型号 | 档位 | `gear_up`／`gear_down` |
| --- | --- | --- |
| `machine_max:motorcycle_gearbox` | 轻 | `machine_max:subsystem.gearbox.{up,down}.light` |
| `machine_max:simple_gearbox` | 轻 | 同上 |
| `machine_max:light_gearbox` | 轻 | 同上 |
| `machine_max:sport_gearbox` | 中 | `machine_max:subsystem.gearbox.{up,down}.medium` |
| `machine_max:medium_gearbox` | 中 | 同上 |
| `machine_max:truck_gearbox` | 重 | `machine_max:subsystem.gearbox.{up,down}.heavy` |

Civilian 包按同一套档位取采样：

| 型号 | 档位 | `gear_up`／`gear_down` |
| --- | --- | --- |
| `machine_max:ae86_gearbox`、`machine_max:ae86at_gearbox`、`machine_max:kluo_gearbox`、`machine_max:r700_gearbox`、`machine_max:santana_gearbox`、`machine_max:van_gearbox`、`machine_max:wine_fox_gearbox` | 轻 | `machine_max:subsystem.gearbox.{up,down}.light` |
| `machine_max:jeep_gearbox`、`machine_max:senna_gtr_gearbox` | 中 | `machine_max:subsystem.gearbox.{up,down}.medium` |
| `machine_max:dayun_gearbox` | 重 | `machine_max:subsystem.gearbox.{up,down}.heavy` |

Mute_Steel 包的 `mute_steel:mute_7_gearbox` 取轻档采样（`machine_max:subsystem.gearbox.{up,down}.light`）。

三档采样各含三段随机变体，事件注册在 `sounds/sounds.json`。FMOD bank 的换挡事件只有 `gears_rattle` 与 `gears_grind` 两个，没有按尺寸划分的事件与参数，因此尺寸分级只能由 OGG 这一路表达。

汽车、摩托车和履带车控配置 `sounds.fmod.bank` 与 `sounds.fmod.handbrake`。各客户端通过既有操作同步独立计算车控，不添加音效同步字段。有效手刹制动量 actualHandBrake 在 0.1 阈值两侧变化时，各播放一次 `event:/Default_Vehicles/Cabin_Movements/lever_pull`；长按或保持驻车状态不重复播放。首次取样和区块恢复后的首次取样只建立基线。实现见 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/AbstractGroundControllerSubsystem.java#tickHandBrakeSound`。

两种事件均绑定到所属子系统，在客户端主线程通过 `ISoundSpreader.tryPlayFmodSound` 传入空业务参数表。公共声源的位置、平动速度和实时车内判定由 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/AbstractSubsystem.java#getPosition`、`getSpeed` 和 `shouldApplyInteriorEffect` 提供；播放器维护 interior 和自动空间效果。实例播放结束后由 SparkCore 释放。配置了 FMOD 的操作声在资源缺失或播放失败时静音；未配置 FMOD 的定义使用 sounds 中的 OGG 操作音。

变速箱的离合接合／分离音使用 clutch_in／clutch_out 配置的 OGG，与换挡音分别按状态变化触发。脚刹与气刹使用轮驱的 brake_on／brake_off 配置。当前 bank 没有独立的离合、踏板或气刹事件，gears_grind 没有运行时触发判据。

### 引擎启停音运行时接线

引擎的启停音挂在运行边沿上，判据是 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/AbstractSubsystem.java#isActive`：组装进度跨过零件定义的工作阈值、子系统失活与摧毁都会翻转它。客户端每 tick 比对一次这个状态（`src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/EngineSubsystem.java#updateEngineRunEdge`），翻转时播放一次：配置了 `sounds.fmod.start`／`stop`、bank 已加载且实例启动成功时用 FMOD 单次事件，否则播放 `sounds.on_activate`／`on_deactivate` 的样本（`EngineSubsystem#playEngineRunSound`）。

- 运行状态按未运行起算，因此引擎第一次以运行状态出现在客户端（载具入世、以及载具进入视野后客户端首次 tick 到它）同样算一次启动，播一次启动音。
- 玩家侧能观察到的启动边沿是组装进度跨过零件定义的工作阈值；引擎没有独立的点火开关，已装好的车在客户端出现时就是运行状态。
- 启停样本沿用子系统的声音绑定：位置与平动速度取引擎所在的子零件，播放器维护 interior 与自动空间效果；单次事件播放结束后由 SparkCore 释放实例。
- 引擎不采用 `BasicSubsystem#onActive`／`onDisabled` 上的那一份启停样本：引擎默认就是 active，两条边沿与运行状态不同时成立，同一档启停会叠成双声。
- `drive` 与启停音各自独立：bank 没有提供事件时长，工况音在引擎运行期间按自身规则持续播放。
- 没有配置 `start`／`stop` 也没有配置 `on_activate`／`on_deactivate` 的引擎启停无声，Builtin 的 motorcycle_engine 与 sport_car_engine 属于这一类。

### 炮塔双机运行时接线

炮塔驱动子系统按两条轴各自的角速度发声，与瞄准输入无关：角速度由关节角的一步差分得到，按该轴 `max_speed`（°/s）归一化到 0～1 再做一阶平滑，因此同一套映射对所有炮塔通用，不随型号的转速上限改变。慢速回转也有声、停转即淡出，伺服保持力矩时的微小抖动按静止处理（死区 0.05）。

| 层次 | 配置 | 写入内容 |
| --- | --- | --- |
| FMOD | 型号的 `sounds.fmod` 里 `bank` 与两条轴的事件路径 `horizontal`／`vertical` | `turn_speed` 写归一化角速度（0 静止、1 为该轴最大角速度），`interior` 由播放器维护 |
| OGG 兜底 | 型号的 `sounds.turn`，两条轴共用 | 通道权重按归一化角速度（取平方根，低速也听得到），音高 0.8～1.25 随角速度线性升高 |

- 事件型式由内容包选事件表达：手摇炮塔取 `*_manual`，动力炮塔取 `*_hydraulic`。Builtin 的两个基础型号各分动力与手摇两种，差别在事件与 `max_speed`（手摇 20／8 °/s，动力 90／30 °/s），力矩相同。第一方主炮的方位／俯仰型号取液压那一对；T-90A 与 59 式的高射机枪、Sd.Kfz.234 与 MT-LB 的手摇炮塔取手摇那一对。
- 某一轴没有配置事件、bank 未加载或实例启动失败时，该轴单独回落到 `sounds.turn`，两条轴互不牵连。FMOD 已在发声的轴把 OGG 通道权重压到 0，不会两路同时响。
- `sounds.turn` 默认取电机运转音 `machine_max:subsystem.motor.elec_3000`，因此没有配置 `sounds` 的炮塔也有双机声；想换音色只改型号，不改代码。
- 摧毁即收声：子系统不是工作状态（被摧毁、失活、组装进度未达工作阈值）时停掉两条轴的全部实例。这时伺服不再施加力矩，关节变成自由关节、会被车体带着转，按角速度继续发声等于给一台打坏的机器配运转音。部件移除与载具离开已加载区块走同一个停止入口。
- 实现见 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/TurretDriverSubsystem.java#tickClientSound` 与同类的 `#updateTurnSpeed`、`#getPitch`、`#stopClientSound`。

## 完整事件目录

每个路径均已通过 Studio 按路径解析，并核对属于对应 bank。参数名对应本文“参数定义域与控制方式”中的范围与默认值。

所有 72 个事件的 GetMinMaxDistance 元数据均为 1～20，自动 Distance 参数的定义域为 0～300。两者分别记录事件距离元数据和参数范围，实际衰减、远近层与可听范围还取决于工程的空间化与混音设置。

### 通用载具

bank ID 为 `machine_max:basic_vehicle_sounds`。

#### `event:/Default_Vehicles/Armament/Guns/Loop`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Default_Vehicles/Armament/Guns/Loop/762fast` | 3D | 持续 | `Distance`、`firing`、`interior`、`overheat` |
| `event:/Default_Vehicles/Armament/Guns/Loop/m2hb` | 3D | 持续 | `Distance`、`firing`、`interior`、`overheat` |

#### `event:/Default_Vehicles/Armament/Guns/Single`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Default_Vehicles/Armament/Guns/Single/main_gun_big` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Armament/Guns/Single/main_gun_huge` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Armament/Guns/Single/main_gun_large` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Armament/Guns/Single/main_gun_medium` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Armament/Guns/Single/main_gun_small` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Default_Vehicles/Armament/Reload`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Default_Vehicles/Armament/Reload/cannon_reload_manual_3s` | 2D | 单次 | 无 |
| `event:/Default_Vehicles/Armament/Reload/cannon_reload_manual_5s` | 2D | 单次 | 无 |
| `event:/Default_Vehicles/Armament/Reload/cannon_reload_manual_7s` | 2D | 单次 | 无 |

#### `event:/Default_Vehicles/Armament/Turret`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Default_Vehicles/Armament/Turret/horizontal_hydraulic` | 3D | 持续 | `broken`、`Distance`、`interior`、`turn_speed` |
| `event:/Default_Vehicles/Armament/Turret/horizontal_manual` | 3D | 持续 | `broken`、`Distance`、`interior`、`turn_speed` |
| `event:/Default_Vehicles/Armament/Turret/vertical_hydraulic` | 3D | 持续 | `broken`、`Distance`、`interior`、`turn_speed` |
| `event:/Default_Vehicles/Armament/Turret/vertical_manual` | 3D | 持续 | `broken`、`Distance`、`interior`、`turn_speed` |

#### `event:/Default_Vehicles/Cabin_Movements`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Default_Vehicles/Cabin_Movements/lever_pull` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Default_Vehicles/Engine/Cars`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Default_Vehicles/Engine/Cars/car_drive_2c` | 3D | 持续 | `broken`、`Distance`、`interior`、`load`、`load_trigger`、`rpm` |
| `event:/Default_Vehicles/Engine/Cars/car_drive_4c` | 3D | 持续 | `broken`、`Distance`、`interior`、`load`、`load_trigger`、`rpm` |
| `event:/Default_Vehicles/Engine/Cars/car_drive_6c` | 3D | 持续 | `broken`、`Distance`、`interior`、`load`、`load_trigger`、`rpm` |
| `event:/Default_Vehicles/Engine/Cars/car_drive_dsl` | 3D | 持续 | `broken`、`Distance`、`interior`、`load`、`load_trigger`、`rpm` |
| `event:/Default_Vehicles/Engine/Cars/car_start_2c` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Engine/Cars/car_start_4c` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Engine/Cars/car_start_6c` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Engine/Cars/car_start_dsl` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Engine/Cars/car_stop_2c` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Engine/Cars/car_stop_4c` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Engine/Cars/car_stop_6c` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Engine/Cars/car_stop_dsl` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Default_Vehicles/Engine/Tanks`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Default_Vehicles/Engine/Tanks/tank_drive_uni` | 3D | 持续 | `broken`、`Distance`、`interior`、`load`、`load_trigger`、`rpm` |
| `event:/Default_Vehicles/Engine/Tanks/tank_start_uni` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Engine/Tanks/tank_stop_uni` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Default_Vehicles/Transmission/Gears`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Default_Vehicles/Transmission/Gears/gears_grind` | 3D | 单次 | `Distance`、`interior` |
| `event:/Default_Vehicles/Transmission/Gears/gears_rattle` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Default_Vehicles/Transmission/Tracks_and_Tires`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Default_Vehicles/Transmission/Tracks_and_Tires/tire_noise` | 3D | 持续 | `contact`、`Distance`、`interior`、`rpm`、`surface` |
| `event:/Default_Vehicles/Transmission/Tracks_and_Tires/tire_screech` | 3D | 持续 | `amount`、`Distance`、`interior` |
| `event:/Default_Vehicles/Transmission/Tracks_and_Tires/track_screech` | 3D | 持续 | `amount`、`Distance`、`interior` |
| `event:/Default_Vehicles/Transmission/Tracks_and_Tires/tracks_heavy` | 3D | 持续 | `Distance`、`interior`、`rpm` |
| `event:/Default_Vehicles/Transmission/Tracks_and_Tires/tracks_light` | 3D | 持续 | `Distance`、`interior`、`rpm` |
| `event:/Default_Vehicles/Transmission/Tracks_and_Tires/tracks_medium` | 3D | 持续 | `Distance`、`interior`、`rpm` |
| `event:/Default_Vehicles/Transmission/Tracks_and_Tires/tracks_muted` | 3D | 持续 | `Distance`、`interior`、`rpm` |

### Master FX

bank ID 为 `machine_max:mfx`。

#### `event:/Master_FX/Destruction`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Master_FX/Destruction/destruction_building` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Destruction/destruction_ground` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Destruction/destruction_water` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Master_FX/Effects`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Master_FX/Effects/deaf` | 2D | 持续 | `deaf` |

#### `event:/Master_FX/Explode`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Master_FX/Explode/explode_big` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Explode/explode_huge` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Explode/explode_medium` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Explode/explode_small` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Master_FX/Flyby`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Master_FX/Flyby/flyby_cars` | 3D | 单次 | 无 |
| `event:/Master_FX/Flyby/flyby_large` | 3D | 单次 | 无 |
| `event:/Master_FX/Flyby/flyby_large_slow` | 3D | 单次 | 无 |
| `event:/Master_FX/Flyby/flyby_medium` | 3D | 单次 | 无 |
| `event:/Master_FX/Flyby/flyby_rocket` | 3D | 单次 | 无 |
| `event:/Master_FX/Flyby/flyby_small` | 3D | 单次 | 无 |

#### `event:/Master_FX/Shells_Hit/Big`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Master_FX/Shells_Hit/Big/hit_armour` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Shells_Hit/Big/hit_ground` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Shells_Hit/Big/hit_water` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Master_FX/Shells_Hit/Explode`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Master_FX/Shells_Hit/Explode/he_big` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Shells_Hit/Explode/he_small` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Master_FX/Shells_Hit/Medium`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Master_FX/Shells_Hit/Medium/hit_armour` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Shells_Hit/Medium/hit_ground` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Shells_Hit/Medium/hit_water` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Master_FX/Shells_Hit/Small`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Master_FX/Shells_Hit/Small/hit_armour` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Shells_Hit/Small/hit_ground` | 3D | 单次 | `Distance`、`interior` |
| `event:/Master_FX/Shells_Hit/Small/hit_water` | 3D | 单次 | `Distance`、`interior` |

### M1A2 SEP

bank ID 为 `machine_max:abrams`。

#### `event:/Abrams`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Abrams/tank_drive_abrams` | 3D | 持续 | `broken`、`Distance`、`interior`、`load`、`load_trigger`、`rpm` |
| `event:/Abrams/tank_start_abrams` | 3D | 单次 | `Distance`、`interior` |
| `event:/Abrams/tank_stop_abrams` | 3D | 单次 | `Distance`、`interior` |

#### `event:/Abrams/Armament`

| 完整事件路径 | 空间 | 生命周期 | 参数 |
| --- | --- | --- | --- |
| `event:/Abrams/Armament/main_gun_abrams` | 3D | 单次 | `Distance`、`interior` |
| `event:/Abrams/Armament/mg_127_abrams` | 3D | 持续 | `Distance`、`firing`、`interior`、`overheat` |
| `event:/Abrams/Armament/mg_762_abrams` | 3D | 持续 | `Distance`、`firing`、`interior`、`overheat` |
| `event:/Abrams/Armament/reload_main_abrams` | 2D | 单次 | 无 |
| `event:/Abrams/Armament/reload_mg_abrams` | 2D | 单次 | 无 |

## 配置结构与继承

`sounds.fmod` 按用途指定事件，同一组共用一个 `bank`。事件路径须以 `event:/` 开头，字段大小写以事件目录为准。

| 配置归属 | FMOD 字段 | 配置要求 |
| --- | --- | --- |
| 引擎 | bank、drive、start、stop | bank 必填，drive／start／stop 至少一项 |
| 变速箱 | bank、shift | 两项必填，升挡与降挡共用单次事件 |
| 汽车／摩托车／履带车控 | bank、handbrake | 两项必填，手刹拉起与释放共用单次事件 |
| 电机 | bank、drive | 两项必填 |
| 发射器 | bank、fire | 两项必填，机枪实例用 firing 参数控制开火形态 |
| 装弹机 | bank、reload | 两项必填 |
| 材料 | bank | 为材料音效预留，填写 fmod 时 bank 必填 |

变速箱的 sounds 配置示例：

```json
{
  "sounds": {
    "fmod": {
      "bank": "machine_max:basic_vehicle_sounds",
      "shift": "event:/Default_Vehicles/Transmission/Gears/gears_rattle"
    }
  }
}
```

地面车控的 sounds 配置示例，汽车、摩托车和履带车共用此结构：

```json
{
  "sounds": {
    "fmod": {
      "bank": "machine_max:basic_vehicle_sounds",
      "handbrake": "event:/Default_Vehicles/Cabin_Movements/lever_pull"
    }
  }
}
```

引擎配置示例，放在子系统静态属性中。drive 用于持续工况，start 与 stop 用于启动和停机单次音效。

```json
{
  "sounds": {
    "fmod": {
      "bank": "machine_max:basic_vehicle_sounds",
      "drive": "event:/Default_Vehicles/Engine/Tanks/tank_drive_uni",
      "start": "event:/Default_Vehicles/Engine/Tanks/tank_start_uni",
      "stop": "event:/Default_Vehicles/Engine/Tanks/tank_stop_uni"
    }
  }
}
```

材料配置示例，放在 materials 下的材料定义中，预留 bank 供材料音效扩展使用。履带型号通过 material 引用该材料，轮胎通过 wheel 碰撞箱的 material 引用。

```json
{
  "sounds": {
    "fmod": {
      "bank": "machine_max:mfx"
    }
  }
}
```

履带型号的定制示例，放在 fittings 下的履带型号中。只修改材料音效的 bank，命中音继承所引用的材料。

```json
{
  "material": "machine_max:track_steel",
  "overwrite": {
    "sounds": {
      "fmod": {
        "bank": "machine_max:mfx"
      }
    }
  }
}
```

命中音 hit_pen、hit_un_pen 与 FMOD bank 按字段合并。未写字段继承材料，空 sounds 对象继承整组音效。基础材料未配置 FMOD 时，覆写可单独添加 bank。

读取规则见 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/attr/MaterialAttr.java#SoundOverwriteAttr` 与 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/attr/MaterialAttr.java#MaterialFmodSoundAttr`。履带使用有效材料的入口为 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/track/TrackAttr.java#sounds`。

## 当前接入边界

发动机持续工况由 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/EngineSubsystem.java#tickFmodSound` 播放，启停单次事件由同类的 `#playEngineRunSound` 播放。以下定义同时配置同系列的 drive、start 和 stop，运行时分别取持续工况与启停。除 M1A2 使用 `machine_max:abrams` 外，其余使用 `machine_max:basic_vehicle_sounds`。

| 发动机定义对应对象 | 持续工况事件 |
| --- | --- |
| AE86、AE86 全地形版、Wine Fox、Van、Builtin light_car_engine | `event:/Default_Vehicles/Engine/Cars/car_drive_4c` |
| Jeep、Builtin medium_car_engine | `event:/Default_Vehicles/Engine/Cars/car_drive_6c` |
| 大运、Builtin truck_diesel_engine | `event:/Default_Vehicles/Engine/Cars/car_drive_dsl` |
| 2S38、MT-LB、T-90A、59 式、K17、Sd.Kfz.234 | `event:/Default_Vehicles/Engine/Tanks/tank_drive_uni` |
| M1A2 | `event:/Abrams/tank_drive_abrams` |

各发动机将自身怠速到红线的区间归一化为 rpm=0～100，load 使用同步的油门开度。K17 与 Sd.Kfz.234 使用通用军用引擎音色。Builtin 的通用定义与各车专用定义分别配置，专用定义由相应车包的零件引用。单缸的 R700、Builtin motorcycle_engine 和 V8 的 Senna GTR、Builtin sport_car_engine 使用其采样或合成工况音；当前 bank 的汽车系列为 2c、4c、6c、dsl。

美系型谱包的发射器属性 sounds.fmod.fire 携带 `event:/Abrams/Armament/main_gun_abrams`、`event:/Abrams/Armament/mg_127_abrams` 或 `event:/Abrams/Armament/mg_762_abrams` 引用，bank 为 `machine_max:abrams`。开火音已按本文“发射器开火音运行时接线”接入。属性入口见 `src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/attr/static_attr/LauncherSubsystemStaticAttr.java#LauncherSoundAttr`。

苏系与中系型谱包的机枪取 `machine_max:basic_vehicle_sounds` 里的通用机枪事件，不依赖美系包的 bank：12.7mm 的 NSVT 与 54 式高射机枪取 `event:/Default_Vehicles/Armament/Guns/Loop/m2hb`，7.62mm 的 PKTM 与 59 式坦克机枪取 `event:/Default_Vehicles/Armament/Guns/Loop/762fast`。这四个事件都是 3D 持续事件，带 `firing`、`overheat`、`interior` 与自动 `Distance`，与 abrams 里的机枪事件同形，运行时只写 `firing`。

其余发射器没有配置 `sounds.fmod`，开火音走本型号的 `fire`。将来给这些炮接 FMOD 时，单发炮按口径选通用事件 `event:/Default_Vehicles/Armament/Guns/Single/main_gun_{small,medium,large,big,huge}`。

轮胎与普通零件的地形接触已接入 tire_noise，轮胎尖叫已接入 tire_screech，参数与生命周期见本文“接触音效运行时接线”。

履带滚动与滑移已接入：第一方履带型号在 `fmod` 里按型谱选滚动层事件——M1A2、T-90A 与 59 式取 `tracks_heavy`，2S38 取 `tracks_medium`，MT-LB 取 `tracks_light`，Builtin 的 `default` 示例履带取 `tracks_muted`（挂胶／橡胶履带）；六份型号都配了 `track_screech` 作为滑移层。规则见本文“履带运行时接线”。

第一方地面车控已配置 FMOD 手刹单次事件；第一方军用载具包的专用变速箱型号配置 FMOD 换挡事件，Builtin 的六个通用型号与 Civilian 包的十款民用变速箱走 OGG 尺寸分档，两者触发规则见本文“换挡与手刹运行时接线”。

炮塔双机已接入：第一方主炮的方位／俯仰驱动型号配置了液压那一对事件，T-90A 与 59 式的高射机枪配置了手摇那一对，规则见本文“炮塔双机运行时接线”。Builtin 的基础驱动型号按机构分两对——`basic_azimuth_driver`／`basic_elevation_driver` 是动力型，取液压那一对事件，转速 90／30 °/s；`basic_manual_azimuth_driver`／`basic_manual_elevation_driver` 是手摇型，取手摇那一对事件，转速 20／8 °/s。2S38 与 K17 的高低机引用动力型，Sd.Kfz.234 与 MT-LB 的手摇炮塔引用手摇型。美系车包的 RWS、CITV 与航向机枪塔驱动没有配置 `sounds.fmod`，走 `sounds.turn` 的 OGG 兜底。

Master FX 的 `Shells_Hit` 已接入命中音：第一方 20 个弹种（7.62 mm 起）配置了 `hit_armour` 与 `hit_ground`，档位按弹体大小取，规则见本文“弹种命中音运行时接线”。同组的 `Explode`（`he_small`／`he_big`）与 `Flyby`、`Destruction`、`Effects/deaf` 仍未接运行时触发，爆炸音目前由战斗部的 OGG 表现承担。

电机的 sounds.fmod.drive、装填的 sounds.fmod.reload 已提供配置入口，运行时触发接线待实现。材料的 sounds.fmod 预留 bank。传动打齿待实现。

## 可复核记录

资源从压缩包逐项提取，仓库内五个 bank 与压缩包对应条目的 SHA-256 一致。FMOD 在无声输出模式下加载五个 bank，枚举并核对 72 个事件路径及其 bank 归属。此检查验证了装载和事件元数据，工程师说明中的循环、尾音与混音行为尚待游戏内听感验收。

读取使用 `FMOD_Studio_Bank_GetEventList`、`FMOD_Studio_EventDescription_GetPath`、`FMOD_Studio_EventDescription_Is3D`、`FMOD_Studio_EventDescription_IsOneshot`、`FMOD_Studio_EventDescription_GetMinMaxDistance`、`FMOD_Studio_EventDescription_GetParameterDescriptionByIndex`，并用 `FMOD_Studio_System_GetEvent` 核对路径。只读、自动和离散类型来自参数 flags。

| 文件 | SHA-256 |
| --- | --- |
| `Desktop-11-11-14-51.zip` | `664f10bb63a75a5c5f6107345a62b3475f82d56f4addf4db355636af6cf6de96` |
| `Master.bank` | `3e8b27b3a6c7e83636b27bbc103a07972942869d816fec4f50d40951fbba400f` |
| `Master.strings.bank` | `dc8dc0cbda9b7839f6a1e7246d5919024739b5693b056e3b2e54325c98b55fd9` |
| `basic_vehicle_sounds.bank` | `cd0a07165d302bfc2670d7b2fb6fa655001d59c687fd86724995fd941852dcd6` |
| `mfx.bank` | `c0bbc98b31166a5ae5b12f696f3f9d061b363246333b580a7caa741d4198e0ce` |
| `abrams.bank` | `50b5470222117913fea7b6ae089f3c9b0349720f05869c7c7184d42a64e0d062` |
