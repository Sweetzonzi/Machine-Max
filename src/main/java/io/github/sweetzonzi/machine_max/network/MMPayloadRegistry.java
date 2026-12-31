package io.github.sweetzonzi.machine_max.network;

import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import io.github.sweetzonzi.machine_max.network.payload.SimulationScalePayload;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.network.handler.BeamVisualHandler;
import io.github.sweetzonzi.machine_max.network.handler.ExplosionDetonateHandler;
import io.github.sweetzonzi.machine_max.network.handler.ProjectileSurfaceHandler;
import io.github.sweetzonzi.machine_max.network.handler.SubPartHitEffectHandler;
import io.github.sweetzonzi.machine_max.network.handler.pda.PdaPayloadHandler;
import io.github.sweetzonzi.machine_max.network.handler.research.*;
import io.github.sweetzonzi.machine_max.network.payload.*;
import io.github.sweetzonzi.machine_max.network.payload.assembly.*;
import io.github.sweetzonzi.machine_max.network.payload.pda.*;
import io.github.sweetzonzi.machine_max.network.payload.explosion.ExplosionDetonatePayload;
import io.github.sweetzonzi.machine_max.network.payload.fabrication.FabricationCancelPayload;
import io.github.sweetzonzi.machine_max.network.payload.fabrication.FabricationCollectAllPayload;
import io.github.sweetzonzi.machine_max.network.payload.fabrication.FabricationCollectPayload;
import io.github.sweetzonzi.machine_max.network.payload.fabrication.FabricationStartPayload;
import io.github.sweetzonzi.machine_max.network.payload.grab.*;
import io.github.sweetzonzi.machine_max.network.payload.library.*;
import io.github.sweetzonzi.machine_max.network.payload.physics_test.PhysicsTestRePlayPayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.BeamVisualPayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileSurfacePayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesGuidedStatePayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesHitPayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectilesSpawnPayload;
import io.github.sweetzonzi.machine_max.network.payload.projectile.ProjectileTablePayload;
import io.github.sweetzonzi.machine_max.network.payload.research.*;
import io.github.sweetzonzi.machine_max.util.environment.EnvironmentSettings;
import io.github.sweetzonzi.machine_max.util.environment.EnvironmentWrapper;
import net.minecraft.network.codec.StreamCodec;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.DirectionalPayloadHandler;
import net.neoforged.neoforge.network.handling.MainThreadPayloadHandler;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

@EventBusSubscriber(modid = MachineMax.MOD_ID)
public class MMPayloadRegistry {
    /**
     * 模组加载线程为双端登记载荷类型、编解码器与收发方向。
     * 涂装提交和回执按会话配对，涉及载具和菜单的操作在接收端主线程执行。
     *
     * @param event NeoForge 提供的载荷处理器注册事件
     */
    @SubscribeEvent
    public static void register(final RegisterPayloadHandlersEvent event) {
        // 解码在网络线程；PayloadRegistrar 默认把业务 handler 调度到接收端主线程。
        // 已在主线程时 enqueueWork 会立即执行，不会再排队；现有包装和 enqueueWork 暂保留。
        // 以后可按包用 executesOn(HandlerThread.NETWORK) 做轻量、非阻塞且不依赖游戏状态的预处理；
        // 读取或修改游戏状态仍交回主线程，并注意创建、同步、命中等依赖的生效顺序。

        // 3.0.0 / 9.0.0 / 2.0.0 对应子系统、连接点与交互区的线上寻址改为声明序序号：
        // 载荷里的「子零件 ID + writeUtf(名字)」换成「varint 子零件 ID + varint 序号」，接收方按同一份内容定义
        // 重建的同一个子零件用 SubPart#subsystemAt / #connectorAt / #interactBoxAt 反查。序号越界即整包丢弃，
        // 不回退按名字再查；名字仍是存档键与翻译键。
        // 4.0.0 新增 TrackCloseRequestPayload：履带闭合是一次请求，携带载具 UUID、型号 id 与按铺设顺序
        // 排列的成员表（主动轮在首位）。
        // 7.0.0 将载具放置请求位置改为稳定的世界接地锚点。
        // 10.0.0 新增座位目标锁定上行载荷：锁定请求携带目标身份，清除请求无负载。
        // 11.0.0 锁定和清锁请求均以两个 VarInt 指定持锁宿主的子零件 ID 和子系统序号，只有锁定请求后接目标身份。
        // 12.0.0 新增 WeaponSelectionPayload：双向同步第二层运行期武器激活子集与切弹请求。
        // 13.0.0 将 ControlGroup 与 ActiveWeaponSelection.WireSnapshot 扩展为 4 路武器槽（weapon_1..4），
        // 并经 IWeaponControlHost 统一支持载具座椅与 ARMS-Core 机娘中枢。
        // 15.0.0 区分仅空锁可受理的自动获取，武器跟踪许可按当前宿主单独切换。
        // 16.0.0 武器快切按站提交目标射速。
        // 17.0.0 武器快切传递按站选择的模式键，扳机区分松开与中止。
        final PayloadRegistrar input = event.registrar("input:17.0.0");
        input.playToServer(MountEditRequest.TYPE, MountEditRequest.STREAM_CODEC,
                new MainThreadPayloadHandler<>(MountEditRequest::handle));
        // TrackLinkData#STREAM_CODEC 依次编码 clockwise 绕向、track_type 型号 id 与 link_count 节数，
        // VehicleData 的同步和蓝图载荷使用同一格式。
        // sync 与 misc 的版本共同约束两端线格式，防止参数错位。
        // sync 与 misc 的版本随 RegularPartData.STREAM_CODEC 的字段扩展一起升级（新增 destroyed 与 destroy_time）。
        // 2.8.0 对应再生装弹机改为 ModularSubsystem：继承链多注册一个模块访问器，子系统自身的访问器编号整体后移，
        // 两端必须同版本才可解码同一份 SubsystemSyncPayload。
        // 2.9.0 / 1.4.0 对应 TrackLinkData 增加 link_count：节数改由服务端持久化并随载具 / 蓝图数据下发。
        // 2.9.1 新增 SubPartHitEffectPayload：命中音效与命中火花改由客户端按碰撞箱身份重建。
        // 2.9.2 为发动机的 SubsystemSyncPayload 增加 FMOD 使用的油门开度。
        // 3.0.0 对应弹药交付改为一份 AmmoBelt：发射器增加已装 Belt 与膛内弹两个同步项，再生装弹机去掉弹链指针，
        // 武器控制器选中的弹链改为交付规格——子系统访问器编号与载荷类型都变了，两端必须同版本。
        // 4.0.0 对应装填计时搬到发射器：发射器再增加作业目标、已推进 tick 与本阶段时长三个同步项，
        // 同一子系统类的访问器编号整体后移，两端必须同版本才可解码同一份 SubsystemSyncPayload。
        // 5.0.0 对应作业身份与分配下行：发射器增加作业编号、实际来源、冻结规格与预留份额，独占机构增加
        // 槽位拥有者，再生架增加已预留总量；SupplierRef 的编码由「Part uuid + SubPart 名 + 子系统名」
        // 收成「宿主 SubPart ID + 子系统名」。
        // 6.0.0 对应结束结果：发射器再增加最近一次结束的作业编号与已交付结论两个同步项（访问器编号后移）。
        // 7.0.0 对应装填作业的人工段：发射器增加当前阶段一个同步项（访问器编号后移），阶段切换与换人
        // 重定时都会改写本阶段时长与进度基线，客户端按阶段分别推进。
        // 8.0.0 对应装填作业改为整包同步：发射器的八个作业访问器收成一个可选快照，
        // 结果两项仍在外面，访问器编号整体后移。
        // 10.0.0 / 3.0.0 对应 DTO 的 uuid 线上编码统一改为双 long（16 字节）：
        // VehicleData.uuid、RegularPartData.uuid、ConnectionData.partUuidA/S 由 writeUtf 改为 writeUUID；
        // ConnectorAttachPayload 的 connections/partData 由 JSON Codec 改为二进制 STREAM_CODEC，与 Detach 对齐。
        // 仅网络线格式变更，JSON 落盘/蓝图 CODEC 仍为字符串 UUID，存档兼容不受影响。
        // 11.0.0 对应弹药三角色拆分：发射器的供给者身份收成一对路由引用（ROUTE_TRANSPORTER / ROUTE_PROVIDER，
        // 类型 AmmoRef = 宿主 SubPart ID + 声明序序号），装填作业快照里的两个引用改为运输者与提供者；
        // SupplierRef 被 AmmoRef 取代，序列化器 id 由 supplier_ref 改为 ammo_ref，作业身份改按子系统序号编码。
        // 12.0.0 对应子系统同步改为一轮一批：SubsystemSyncPayload 由"单个子系统一个包"变成
        // "同一控制器一轮一份批次"，条目内是 (子零件 ID, 声明序序号, 变化值)。
        // 15.0.0 两处：发射器下发权威的下一个作业编号（NEXT_JOB_ID），客户端据它把本地计数推到下界之后；
        // 批次头收成装配体身份 + 条目列表——同步值是值表，客户端按 (子零件, 序号, 数据项) 合并，
        // 代次、批次序号、采样步与 full 标记连同随队列作废的机制一并去掉。
        // 16.0.0 对应装填作业的同步拆成两支：冻结分配（ReloadJobSpec，受理/收尾/全量补推时下发）与
        // 动态样本（ReloadJobProgress，换段与换人重定时下发），序列化器由 optional_reload_job_sync
        // 换成 optional_reload_job_spec 与 optional_reload_job_progress，访问器编号随之改变。
        // 17.0.0 对应结束结果由一对标量改成一串有序结果（ReloadJobResults）：同一轮可以结束不止一条作业，
        // 标量只留得下最后一次；序列化器 reload_job_results。
        // 18.0.0 对应删掉两个没有消费方的同步字段：装弹机的槽位拥有者与弹药架的已预留总量。两者都只由服务端
        // 写入、客户端从未读取，客户端的对应表由本端作业收发维护；序列化器 reload_job_key 随之移除，
        // 访问器编号整体前移。
        // 19.0.0 对应作业身份改为结构三元组、作业编号字段删除：发射器不再下发 NEXT_JOB_ID，两端各自按
        // (宿主 SubPart ID, 发射器序号, 运输者, 提供者) 算出同一个键；作业的两支样本与结束结果里的编号换成
        // 本管交付轮次（ReloadJobSpec.round / ReloadJobProgress.round / ReloadJobResults.Entry.round），
        // 线宽不变，类内访问器少一个。
        // 20.0.0 对应履带状态改成材料扇区：TrackLinkData 的绝对耐久与断带布尔位换成每扇区剩余材料比例
        // （section_fill，空数组 = 未建造）、断口标记（torn）与相位（sector_phase）。线格式与 JSON 同序，
        // 旧存档不做迁移（缺 section_fill 按满载载入），但两端必须同版本。
        // 21.0.0 对应命中表现包的条目增加投射物身份：SubPartHitEffectPayload 的标志位多一位「后随 varint 投射物 id」，
        // 击穿装甲的条目因此带上打出这一击的那一发（客户端按 id 查弹种，再取 sounds.fmod.hit_armour）。
        // 地面材质与弹种声由 ProjectileSurfacePayload 的入口事件触发。
        // 22.0.0 按 SubPart ID 下发所属 Part 的连续陈旧度。
        // 24.0.0：basic_ai 增加实例规则覆盖的同步字段。
        // 25.0.0：储物菜单的打开数据改为行列与子系统定位。
        // 25.0.0：座位以乘员实体 id 同步身份，占用由该 id 派生。
        // 26.0.0：命中表现条目携带归一化的命中光强度。
        // 27.0.0：载具数据增加分裂残件标记（VehicleData.splitFragment）。
        // 28.0.0：爆炸火光参数增加近场半径（ExplosionLightParams.near_radius，起爆包 +4 字节）：
        //         `1/d²` 的奇点截断随殉爆规模放大，近场过曝范围因此与火球同尺度。
        // 30.0.0 座位新增锁定目标身份同步字段（optional_target_identity），该访问器定义在乘员 id 之后，
        //        后面的装填候选访问器编号依次后移，两端必须同版本才能解码同一份子系统同步数据。
        // 31.0.0 车辆状态和所属子件按装配体合并下发。
        // 32.0.0 装配体条目数低位标记整组重复位姿。
        // 33.0.0 客户端按视野申请跟踪，服务端按观察者发送整车坐标和运行状态。
        // 34.0.0 装配体成员携带连接点状态，根子零件携带部件做旧与制造状态。
        // 35.0.0 子零件命中特效标识射手反馈及仅回放批次。
        // 36.0.0 WarheadSubsystem 新增布尔保险同步字段 DATA_ARMED_ID。
        // 37.0.0 方块和水面事件通过 ProjectileSurfacePayload 按附近玩家分发。
        // 38.0.0 登录时冻结交战尺度，世界速度用于弹丸同步和客户端外推。
        // 39.0.0 创建、命中和制导快照携带投射物稳定距离与穿透校正状态。
        // 40.0.0 弹种字典、逐管权威状态、按提交顺序的开火与装填声标。
        // 41.0.0 普通部件携带弹痕，实时命中附带接触，车况包携带挂入快照或维修清单。
        // 42.0.0 座椅同步操作者的武器跟踪许可。
        // 43.0.0 武器站同步射速档，开火段与全量声音状态携带实际 RPM。
        // 44.0.0 武器站同步射击模式键。
        // 45.0.0 子件命中承载局部投影，载具挂入时按子件传快照，维修按队首计数。
        // 48.0.0 子件命中按有效材料选图，挂入快照支持材料缩放后的短边，最大 1.25 格。
        // 49.0.0 普通攻击可携带无弹丸编号的局部留痕接触。
        final PayloadRegistrar sync = event.registrar("sync:49.0.0");
        sync.playToClient(ProjectileTablePayload.TYPE, ProjectileTablePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>((packet, context) -> packet.install()));
        sync.playToClient(SimulationScalePayload.TYPE, SimulationScalePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>((packet, context) -> SimulationScale.install(packet.scale())));
        sync.playToClient(MountEditPayload.TYPE, MountEditPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(MountEditPayload::handle));
        // 1.0.0 光束视觉同步使用独立通道。
        final PayloadRegistrar beam = event.registrar("beam:1.0.0");
        beam.playToClient(
                BeamVisualPayload.TYPE,
                BeamVisualPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(BeamVisualHandler::handle)
        );
        // 4.0.0：战果批次新增连接断开、子系统瘫痪、部件与整车摧毁、断带的注册项和解码器。
        // 5.0.0：增加独立的子系统及履带命中奖励类型。
        // 6.0.0：实体命中与击杀均可附带乘员回放包围盒。
        // 7.0.0：乘员回放按宿主和座椅声明序号定位，外观模式仅携带宿主。
        final PayloadRegistrar research = event.registrar("research:7.0.0");
        // 4.0.0 与 sync 同因：蓝图取出 / 收纳的载具数据里也带 TrackLinkData。
        // RegularPartData 新增持久化陈旧度，misc 与 sync 协议组必须同步升级。
        // 6.0.0 与 sync 同因：VehicleData 新增分裂残件标记。
        // 7.0.0 ControlBinding 与 AbstractGuiAction 的线格式新增目标引脚字段（pin）。
        // 8.0.0 蓝图库传输的 VehicleData 使用带弹痕计数的普通部件布局，蓝图写零条。
        // 9.0.0 普通部件结构流截止到陈旧度。战损历史由订阅快照提供。
        // 10.0.0 切组传活动索引，设备开关和滑条双向传递目标值。
        final PayloadRegistrar misc = event.registrar("misc:10.0.0");
        final PayloadRegistrar pda = event.registrar("pda:1.0.0");
        // 车辆涂装会话只传差异和回执。实车外观由 PartPaintPayload 发给同维度玩家。
        final PayloadRegistrar paint = event.registrar("vehicle_paint:1.0.0");
        paint.playToServer(VehiclePaintPayload.TYPE, VehiclePaintPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehiclePaintPayload::handle));
        paint.playToClient(VehiclePaintPayload.Ack.TYPE, VehiclePaintPayload.Ack.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehiclePaintPayload.Ack::handle));
        // AI 关系菜单快照和上行编辑使用 AiOrient 的 StreamCodec。
        final PayloadRegistrar ai = event.registrar("ai_relations:4.0.0");
        ai.playToServer(AiRelationsEditPayload.TYPE, AiRelationsEditPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(AiRelationsEditPayload::handle));
        ai.playToClient(AiRelationsEditPayload.Ack.TYPE, AiRelationsEditPayload.Ack.STREAM_CODEC,
                new MainThreadPayloadHandler<>(AiRelationsEditPayload.Ack::handle));
        //注册网络包及其处理
        input.playToServer(//玩家配置
                ControlPreferencePayload.TYPE,
                ControlPreferencePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ControlPreferencePayload::handle)
        );
        input.playBidirectional(//移动输入
                MovementInputPayload.TYPE,
                MovementInputPayload.STREAM_CODEC,
                new DirectionalPayloadHandler<>(
                        MovementInputPayload::clientHandler,
                        MovementInputPayload::serverHandler
                )
        );
        input.playBidirectional(//运行期武器激活选择同步
                WeaponSelectionPayload.TYPE,
                WeaponSelectionPayload.STREAM_CODEC,
                new DirectionalPayloadHandler<>(
                        WeaponSelectionPayload::clientHandler,
                        WeaponSelectionPayload::serverHandler
                )
        );
        input.playBidirectional(//常规输入
                RegularInputPayload.TYPE,
                RegularInputPayload.STREAM_CODEC,
                new DirectionalPayloadHandler<>(
                        RegularInputPayload::clientHandler,
                        RegularInputPayload::serverHandler
                )
        );
        input.playBidirectional(//子系统交互
                SubsystemInteractPayload.TYPE,
                SubsystemInteractPayload.STREAM_CODEC,
                new DirectionalPayloadHandler<>(
                        SubsystemInteractPayload::clientHandler,
                        SubsystemInteractPayload::serverHandler
                )
        );
        input.playBidirectional(//JS自定义网络包
                ScriptablePayload.TYPE,
                ScriptablePayload.STREAM_CODEC,
                new DirectionalPayloadHandler<>(
                        ScriptablePayload::clientHandler,
                        ScriptablePayload::serverHandler
                )
        );
        input.playBidirectional(//物理测试网络包
                PhysicsTestRePlayPayload.TYPE,
                PhysicsTestRePlayPayload.STREAM_CODEC,
                new DirectionalPayloadHandler<>(
                        PhysicsTestRePlayPayload::clientHandler,
                        PhysicsTestRePlayPayload::serverHandler
                )
        );
        input.playToServer(//视角输入（瞄准点世界坐标）
                ViewInputPayload.TYPE,
                ViewInputPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ViewInputPayload::serverHandler)
        );
        EnvironmentWrapper.run(EnvironmentSettings.PLAYER_LOOK_AT_PAYLOAD, () -> {
            input.playToServer(//同步玩家视角输入（瞄准点世界坐标）
                PlayerLookAtPayload.TYPE,
                PlayerLookAtPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(PlayerLookAtPayload::serverHandler)
            );
        });
        input.playToServer(//控制组按键绑定输入
                ControlBindingPayload.TYPE,
                ControlBindingPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ControlBindingPayload::serverHandler)
        );
        input.playToServer(//换座请求（携带目标座位，服务端只校验不排序）
                SeatSwitchPayload.TYPE,
                SeatSwitchPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(SeatSwitchPayload::serverHandler)
        );
        input.playToClient(//换座结果（纯状态包，成功时广播维度）
                SeatSwitchResultPayload.TYPE,
                SeatSwitchResultPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(SeatSwitchResultPayload::clientHandler)
        );
        input.playToServer(//开始抓取（只携带意图，服务端重算目标与参数）
                GrabStartPayload.TYPE,
                StreamCodec.unit(new GrabStartPayload()),
                new MainThreadPayloadHandler<>(GrabStartPayload::handler)
        );
        input.playToServer(//放下
                GrabReleasePayload.TYPE,
                StreamCodec.unit(new GrabReleasePayload()),
                new MainThreadPayloadHandler<>(GrabReleasePayload::handler)
        );
        input.playToServer(//丢出
                GrabThrowPayload.TYPE,
                StreamCodec.unit(new GrabThrowPayload()),
                new MainThreadPayloadHandler<>(GrabThrowPayload::handler)
        );
        input.playToServer(//手动零件组装放置请求
                PartAssemblyRequestPayload.TYPE,
                PartAssemblyRequestPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(PartAssemblyRequestPayload::serverHandler)
        );
        input.playToServer(//履带闭合请求（载具 + 型号 + 按铺设顺序的成员表，服务端重做全部判定）
                TrackCloseRequestPayload.TYPE,
                TrackCloseRequestPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(TrackCloseRequestPayload::serverHandler)
        );
        input.playToServer(
                VehiclePlacementRequestPayload.TYPE,
                VehiclePlacementRequestPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehiclePlacementRequestPayload::serverHandler)
        );
        input.playToServer(//请求指定宿主锁定目标，服务端按获取源复核候选
                TargetLockPayload.TYPE,
                TargetLockPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(TargetLockPayload::handle)
        );
        input.playToServer(
                WeaponTrackingPayload.TYPE,
                WeaponTrackingPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(WeaponTrackingPayload::handle)
        );
        input.playToServer(//清除指定宿主的锁，服务端复核操作权
                TargetLockClearPayload.TYPE,
                TargetLockClearPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(TargetLockClearPayload::handle)
        );
        sync.playToClient(//通知客户端创建载具
                VehicleCreatePayload.TYPE,
                VehicleCreatePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehicleCreatePayload::handle)
        );
        sync.playToClient(//通知客户端移除载具
                VehicleRemovePayload.TYPE,
                VehicleRemovePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehicleRemovePayload::handle)
        );
        sync.playToClient(
                VehicleActivityPayload.TYPE,
                VehicleActivityPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehicleActivityPayload::handle)
        );
        sync.playToClient(//通知客户端创建部件与连接
                ConnectorAttachPayload.TYPE,
                ConnectorAttachPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ConnectorAttachPayload::handle)
        );
        sync.playToClient(//通知客户端合并载具并建立连接
                VehicleMergePayload.TYPE,
                VehicleMergePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehicleMergePayload::handle)
        );
        sync.playToClient(//通知客户端移除连接
                ConnectorDetachPayload.TYPE,
                ConnectorDetachPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ConnectorDetachPayload::handle)
        );
        sync.playToClient(//通知客户端移除部件
                PartRemovePayload.TYPE,
                PartRemovePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(PartRemovePayload::handle)
        );
        sync.playToClient(//通知客户端涂装变化
                PartPaintPayload.TYPE,
                PartPaintPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(PartPaintPayload::handle)
        );
        sync.commonToServer(//客户端请求维度载具数据
                ClientRequestVehicleDataPayload.TYPE,
                ClientRequestVehicleDataPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ClientRequestVehicleDataPayload::handle)
        );
        sync.playToServer(VehicleInterestPayload.TYPE, VehicleInterestPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehicleInterestPayload::handle));
        sync.playToClient(VehiclePositionsPayload.TYPE, VehiclePositionsPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehiclePositionsPayload::handle));
        sync.playToClient(//载具状态与子件位姿
                VehicleAssemblySyncPayload.TYPE,
                VehicleAssemblySyncPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehicleAssemblySyncPayload::handle)
        );
        sync.playToClient(//同步履带列表 / 耐久 / 断带状态
                TrackLinkSyncPayload.TYPE,
                TrackLinkSyncPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(TrackLinkSyncPayload::handle)
        );
        sync.playToClient(//运动体子系统的同步数据
                SubsystemSyncPayload.TYPE,
                SubsystemSyncPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(SubsystemSyncPayload::handler)
        );
        sync.playToClient(//投射物批量命中校正
                ProjectilesHitPayload.TYPE,
                ProjectilesHitPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ProjectilesHitPayload::handle)
        );
        sync.playToClient(
                ProjectileSurfacePayload.TYPE,
                ProjectileSurfacePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ProjectileSurfaceHandler::handle)
        );
        sync.playToClient(//投射物批量创建（服务端→客户端），替代单发包
                ProjectilesSpawnPayload.TYPE,
                ProjectilesSpawnPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ProjectilesSpawnPayload::handle)
        );
        sync.playToClient(//制导弹位姿快照（服务端→客户端），客户端不施加制导
                ProjectilesGuidedStatePayload.TYPE,
                ProjectilesGuidedStatePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ProjectilesGuidedStatePayload::handle)
        );
        sync.playToClient(//向客户端发送载具数据，由客户端保存到本地文件
                VehicleDataSavedPayload.TYPE,
                VehicleDataSavedPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehicleDataSavedPayload::handler)
        );
        sync.playToClient(//起爆事件（起爆点 + 种子 + 参数集），客户端据此复现表现
                ExplosionDetonatePayload.TYPE,
                ExplosionDetonatePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ExplosionDetonateHandler::handle)
        );
        sync.playToClient(//零件命中表现：客户端查材质并播放音效、粒子和点光
                SubPartHitEffectPayload.TYPE,
                SubPartHitEffectPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(SubPartHitEffectHandler::handle)
        );

        research.playToClient(//本 tick 按受奖玩家合批的战果与可选绝对研发点余额
                PlayerRewardBatchPayload.TYPE,
                PlayerRewardBatchPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(PlayerRewardBatchHandler::handle)
        );
        research.playToServer(//玩家请求完成一个研发项目
                ResearchCompleteRequestPayload.TYPE,
                ResearchCompleteRequestPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ResearchCompleteRequestHandler::handler)
        );
        research.playToServer(//玩家消耗空白蓝图抄录已研发条目的制造蓝图
                ResearchTranscribePayload.TYPE,
                ResearchTranscribePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ResearchTranscribeHandler::handler)
        );
        research.playToClient(//通知客户端蓝图研发完成
                ResearchCompletePayload.TYPE,
                ResearchCompletePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ResearchClientboundHandler::handleComplete)
        );
        research.playToClient(//通知客户端打开研究台界面
                ResearchScreenOpenPayload.TYPE,
                ResearchScreenOpenPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ResearchClientboundHandler::handleScreenOpen)
        );
        research.playToClient(//同步玩家研发数据
                ResearchAttachmentSyncPayload.TYPE,
                ResearchAttachmentSyncPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ResearchAttachmentSyncHandler::handler)
        );
        misc.playToServer(//通过GUI配置载具属性
                VehicleConfigPayload.TYPE,
                VehicleConfigPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(VehicleConfigPayload::handler)
        );
        misc.playToServer(//控制组编辑结果保存
                ControlGroupSetEditPayload.TYPE,
                ControlGroupSetEditPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(ControlGroupSetEditPayload::serverHandler)
        );
        misc.playToServer(ControlGroupSelectPayload.TYPE, ControlGroupSelectPayload.STREAM_CODEC,
                ControlGroupSelectPayload::serverHandler);
        misc.playBidirectional(GuiActionPayload.TYPE, GuiActionPayload.STREAM_CODEC,
                new DirectionalPayloadHandler<>(GuiActionPayload::clientHandler, GuiActionPayload::serverHandler));
        misc.playToServer(//制造机开始制造
                FabricationStartPayload.TYPE,
                FabricationStartPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(FabricationStartPayload::handler)
        );
        misc.playToServer(//制造机取消制造
                FabricationCancelPayload.TYPE,
                FabricationCancelPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(FabricationCancelPayload::handler)
        );
        misc.playToServer(//制造机收取产物
                FabricationCollectPayload.TYPE,
                FabricationCollectPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(FabricationCollectPayload::handler)
        );
        misc.playToServer(//制造机收取产物
                FabricationCollectAllPayload.TYPE,
                StreamCodec.unit(new FabricationCollectAllPayload()),
                new MainThreadPayloadHandler<>(FabricationCollectAllPayload::handler)
        );
        misc.playToServer(//取出内容包蓝图（只发 blueprintId，服务端自行解析模板）
                BlueprintExtractPackPayload.TYPE,
                BlueprintExtractPackPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(BlueprintExtractPackPayload::serverHandler)
        );
        misc.playToServer(//取出玩家库蓝图（完整 VehicleData + 独立 meta）
                BlueprintExtractLocalPayload.TYPE,
                BlueprintExtractLocalPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(BlueprintExtractLocalPayload::serverHandler)
        );
        misc.playToServer(//将手中蓝图存入库（服务端读组件后回传 VehicleDataSavedPayload）
                BlueprintStoreRequestPayload.TYPE,
                BlueprintStoreRequestPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(BlueprintStoreRequestPayload::serverHandler)
        );
        misc.playToClient(//蓝图取出结果回执
                BlueprintExtractResultPayload.TYPE,
                BlueprintExtractResultPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(BlueprintExtractResultPayload::clientHandler)
        );

        pda.playToServer(//把背包中的蓝图存入 PDA
                PdaDepositPayload.TYPE,
                PdaDepositPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(PdaPayloadHandler::handleDeposit)
        );
        pda.playToServer(//绑定或解绑设计模式快捷栏格位
                PdaBindShortcutPayload.TYPE,
                PdaBindShortcutPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(PdaPayloadHandler::handleBindShortcut)
        );
        pda.playToServer(//写入当前格位序号
                PdaSelectShortcutPayload.TYPE,
                PdaSelectShortcutPayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(PdaPayloadHandler::handleSelectShortcut)
        );
        pda.playToServer(//写入设计模式开关
                PdaSetDesignModePayload.TYPE,
                PdaSetDesignModePayload.STREAM_CODEC,
                new MainThreadPayloadHandler<>(PdaPayloadHandler::handleSetDesignMode)
        );
    }
}
