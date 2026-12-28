package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonParser;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroup;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlMode;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CameraSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.CameraSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CameraSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.SeatSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetAcquisition;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetLighting;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 座位虚拟观察者、当前获取源与锁定生命周期在真实服务端关卡中的行为。
 *
 * <p>夹具只登记载具结构与子系统，不把本体带入物理求解。目标用带真实包围盒的牛，
 * 方向、距离、尺寸与参考面积门均由同一套生产求值器计算。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TargetAcquisitionGameTest {
    private static final String BATCH = "mmTargetAcquisition";
    private static final String TEMPLATE = "part_foundation";
    private static final String FIRE_CHANNEL = "probe_main_weapon";
    private static final AtomicInteger NEXT_ID = new AtomicInteger();

    private TargetAcquisitionGameTest() {
    }

    private record Selection(RegularPartType type, String variant) {
    }

    private static Selection seatPart() {
        return PartDefinitions.regular(false).values().stream()
                .flatMap(type -> type.variants.entrySet().stream()
                        .filter(entry -> entry.getValue().subParts.values().stream()
                                .flatMap(sub -> sub.getSubsystems().values().stream())
                                .anyMatch(SeatSubsystemAttr.class::isInstance))
                        .map(entry -> new Selection(type, entry.getKey())))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("内容包里没有带座椅子系统的普通部件"));
    }

    private static final class ProbeSeat extends SeatSubsystem {
        private AbstractControllableSubsystem.ViewCandidate currentView;

        private ProbeSeat(SubPart owner, String name, SeatSubsystemAttr attr) {
            super(owner, name, attr);
        }

        @Override
        public List<ViewCandidate> getViewCandidates() {
            if (currentView == null) return List.of();
            var viewpoint = currentView.viewpoint();
            boolean valid = viewpoint.getSubPart().getPart().assembly == getSubPart().getPart().assembly
                    && viewpoint.isActive() && !viewpoint.isDestroyed() && !viewpoint.getSubPart().isRemoved;
            return valid ? List.of(currentView) : List.of();
        }

        private boolean recordedVirtualForTest() {
            return hasRecordedVirtualViewpoint();
        }
    }

    private static final class ProbeCamera extends CameraSubsystem {
        private AimPose pose;
        private int firingCommands;

        private ProbeCamera(SubPart owner, String name, CameraSubsystemAttr attr, AimPose pose) {
            super(owner, name, attr);
            this.pose = pose;
        }

        private void look(Vec3 origin, Vec3 direction) {
            this.pose = new AimPose(origin, ViewMath.lookRotation(ViewMath.directionAngles(direction)));
        }

        private Vec3 forwardForTest() {
            return pose.forward();
        }

        @Override
        public AimPose samplePose(float partialTick) {
            return pose;
        }

        /**
         * 主线程逐次记录带扳机的输入，检出离座期间先发火再清空的短暂误触发。
         *
         * @param channelName 到达探针的信号频道
         * @param sender 本次写入信号的发送者
         * @return 视点自身对信号的处理结果
         */
        @Override
        public SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
            if (pin == SignalPins.AIM_FIRE && FIRE_CHANNEL.equals(channelName)
                    && getSignalValueFrom(channelName, SignalPins.AIM_FIRE, sender)
                    instanceof AimInputSignal aim && aim.firing) firingCommands++;
            return super.onSignalUpdated(channelName, pin, sender);
        }
    }

    private static final class Fixture {
        private final RegularPart part;
        private final VehicleCore vehicle;
        private final SubPart host;
        private final ProbeSeat seat;
        private final ProbeCamera camera;
        private final List<Entity> spawned = new ArrayList<>();
        private LivingEntity operator;
        private boolean cleaned;

        private Fixture(RegularPart part, VehicleCore vehicle, SubPart host, ProbeSeat seat, ProbeCamera camera) {
            this.part = part;
            this.vehicle = vehicle;
            this.host = host;
            this.seat = seat;
            this.camera = camera;
        }

        private Vec3 anchor() {
            Vector3f point = seat.getSeatPointWorldTransform().getTranslation();
            return new Vec3(point.x, point.y, point.z);
        }

        private void attach(GameTestHelper helper) {
            operator = helper.makeMockPlayer(GameType.SURVIVAL);
            seat.attachForSwitch(operator);
        }

        /**
         * 主线程让测试座椅通过主武器输出给相机探针写入完整瞄准信号。
         * 座椅独立于内容包的装配流程，显式按安装名解析接收者。
         */
        private void routeFireToProbe() {
            var base = new ControlGroup("base", ControlMode.INHERIT, Map.of(), Map.of(), Map.of(),
                    Map.of(FIRE_CHANNEL, List.of(camera.getName())), Map.of(), List.of());
            seat.setControlGroupSet(new ControlGroupSet(base, List.of(), List.of(), -1));
            seat.setTargetFromNames();
        }

        private void useVirtualSource() {
            if (!seat.setAimInputSignal(new AimInputSignal(Vec3.ZERO, Vec2.ZERO, AimTargetState.Mode.WORLD),
                    -1, "seat")) {
                throw new AssertionError("虚拟来源瞄准输入应被激活座位接受");
            }
        }

        private void useEntitySource() {
            if (!seat.setAimInputSignal(new AimInputSignal(Vec3.ZERO, Vec2.ZERO, AimTargetState.Mode.WORLD),
                    host.getId(), camera.getName())) {
                throw new AssertionError("实体来源瞄准输入应被激活座位接受");
            }
        }

        private Target spawnTarget(GameTestHelper helper, Vec3 point) {
            Mob mob = EntityType.COW.create(helper.getLevel());
            if (mob == null) throw new AssertionError("夹具活物无法创建");
            mob.setNoAi(true);
            mob.setNoGravity(true);
            mob.setPersistenceRequired();
            mob.moveTo(point.x, point.y, point.z, 0.0f, 0.0f);
            if (!helper.getLevel().addFreshEntity(mob)) throw new AssertionError("夹具目标无法加入世界");
            spawned.add(mob);
            Target target = EntityTarget.of(mob);
            placeCenter(mob, target, point);
            return target;
        }

        private static void placeCenter(Entity entity, Target target, Vec3 desiredCenter) {
            Vec3 offset = target.point(1).subtract(entity.position());
            Vec3 position = desiredCenter.subtract(offset);
            entity.moveTo(position.x, position.y, position.z, entity.getYRot(), entity.getXRot());
        }

        private void collect(List<Target> search, List<Target> lock, List<Target> identifiable) {
            seat.collectTargetContacts(null, null, search, lock, identifiable);
        }

        private void cleanup() {
            if (cleaned) return;
            cleaned = true;
            try {
                if (seat.getTargetLock() != null) seat.clearTargetLock();
            } catch (RuntimeException ignored) {
            }
            for (Entity entity : spawned) {
                if (!entity.isRemoved()) entity.discard();
            }
            spawned.clear();
            if (ObjectManager.isVehicleRegistered(vehicle)) {
                ObjectManager.removeVehicle(vehicle, false);
            }
        }
    }

    private static Fixture fixture(GameTestHelper helper, String seatTargeting, String cameraTargeting) {
        Selection selection = seatPart();
        // 高悬在模板地面上方，避免部分型号的座位定位器接近地面时，遮挡射线擦到平台方块。
        BlockPos at = helper.absolutePos(new BlockPos(4, 20, 4));
        RegularPart part = PartFactory.createRegular(selection.type(), selection.variant(), helper.getLevel());
        part.setTransform(new Transform().setTranslation(new Vector3f(at.getX() + 0.5f, at.getY(), at.getZ() + 0.5f)));
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        SeatSubsystem existing = null;
        for (var subsystem : part.getAllSubsystems()) {
            if (subsystem instanceof SeatSubsystem found) {
                existing = found;
                break;
            }
        }
        if (existing == null) throw new AssertionError("夹具部件没有席位");
        SubPart host = existing.getSubPart();
        String locator = existing.attr.locator;
        int id = NEXT_ID.incrementAndGet();
        ResourceLocation seatDefinition = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID,
                "gametest_target_seat_" + id);
        ResourceLocation cameraDefinition = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID,
                "gametest_target_camera_" + id);
        String seatJson = seatTargeting == null ? "{}" : "{\"targeting\":" + seatTargeting + "}";
        SeatSubsystemStaticAttr seatStatic = SeatSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(seatJson)).getOrThrow();
        String cameraJson = "{\"base_zoom\":1.0,\"max_zoom\":8.0,\"min_pitch\":-10.0,\"max_pitch\":10.0,"
                + "\"yaw_limit\":10.0" + (cameraTargeting == null ? "" : ",\"targeting\":" + cameraTargeting) + "}";
        CameraSubsystemStaticAttr cameraStatic = CameraSubsystemStaticAttr.CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(cameraJson)).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(seatDefinition, seatStatic);
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(cameraDefinition, cameraStatic);
        SeatSubsystemAttr seatAttr;
        CameraSubsystemAttr cameraAttr;
        try {
            seatAttr = SeatSubsystemAttr.CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"definition\":\"" + seatDefinition + "\",\"locator\":\"" + locator + "\"}")).getOrThrow();
            cameraAttr = new CameraSubsystemAttr(cameraDefinition, "");
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(seatDefinition, seatStatic);
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(cameraDefinition, cameraStatic);
        }
        ProbeSeat seat = new ProbeSeat(host, "probe_target_seat_" + id, seatAttr);
        Vec3 anchor = seatAnchor(seat);
        ProbeCamera camera = new ProbeCamera(host, "probe_target_camera_" + id, cameraAttr,
                new AimPose(anchor, ViewMath.lookRotation(new Vec2(0f, (float) -Math.PI / 2f))));
        host.installSubsystem(camera.getName(), camera);
        seat.currentView = new AbstractControllableSubsystem.ViewCandidate(camera, null);
        if (!ObjectManager.registerVehicle(vehicle)) throw new AssertionError("夹具载具登记失败");
        return new Fixture(part, vehicle, host, seat, camera);
    }

    private static Vec3 seatAnchor(SeatSubsystem seat) {
        Vector3f point = seat.getSeatPointWorldTransform().getTranslation();
        return new Vec3(point.x, point.y, point.z);
    }

    private static String targeting(double referenceArea, double search, Double identify, Double lock,
                                    double nightVision) {
        return "{\"reference_silhouette_area\":" + referenceArea + ",\"search_range\":" + search
                + (identify == null ? "" : ",\"identify_range\":" + identify)
                + (lock == null ? "" : ",\"lock_range\":" + lock)
                + ",\"night_vision\":" + nightVision + "}";
    }

    /**
     * 主线程验证持锁时同时传递目标与手动点，松开扳机和主动解锁各自独立。
     *
     * @param helper 当前测试关卡及断言入口
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void lockedAimTracksWithoutInputAndClearRestoresManualAim(GameTestHelper helper) {
        Fixture fixture = fixture(helper, targeting(1.0, 40.0, 35.0, 25.0, 1.0), null);
        try {
            fixture.attach(helper);
            fixture.routeFireToProbe();
            Vec3 anchor = fixture.anchor();
            Vec3 manual = anchor.add(0, 0, 4);
            Target target = fixture.spawnTarget(helper, anchor.add(6, 0, 0));
            helper.assertTrue(fixture.seat.setAimInputSignal(
                    new AimInputSignal(manual, Vec2.ZERO, AimTargetState.Mode.WORLD), -1, "seat"),
                    "手动瞄准应先建立合法的虚拟来源");
            fixture.seat.setMainWeaponInputSignal(KeyInputMapping.MAIN_FIRE, 0);
            fixture.seat.lockTarget(target);
            helper.assertTrue(fixture.camera.getSignalValueFrom(FIRE_CHANNEL, SignalPins.AIM_FIRE, fixture.seat)
                            instanceof AimInputSignal aim && aim.target == target && aim.firing
                            && aim.aimPoint.equals(manual) && aim.value.equals(manual),
                    "取得锁定应立即投递目标，同时保留手动点和扳机状态");
            fixture.seat.setWeaponTrackingEnabled(false);
            helper.assertTrue(fixture.seat.getTargetLock() == target
                            && fixture.camera.getSignalValueFrom(FIRE_CHANNEL, SignalPins.AIM_FIRE, fixture.seat)
                            instanceof AimInputSignal aim && aim.target == null && aim.firing && aim.aimPoint.equals(manual),
                    "暂停武器跟踪时保留锁定身份，继续按手动点和已按住的扳机输出");
            fixture.seat.setWeaponTrackingEnabled(true);
            helper.assertTrue(fixture.camera.getSignalValueFrom(FIRE_CHANNEL, SignalPins.AIM_FIRE, fixture.seat)
                            instanceof AimInputSignal aim && aim.target == target && aim.firing,
                    "恢复跟踪后无需重新锁定或再次按下扳机");

            Fixture.placeCenter(spawned(fixture, 0), target, anchor.add(6, 0, 2));
            fixture.seat.onTick();
            helper.assertTrue(fixture.camera.getSignalValueFrom(FIRE_CHANNEL, SignalPins.AIM_FIRE, fixture.seat)
                            instanceof AimInputSignal aim && aim.target == target && aim.firing
                            && aim.aimPoint.equals(manual) && aim.target.point(1).distanceTo(anchor.add(6, 0, 2)) < 1e-5,
                    "没有新输入时同一目标仍能提供移动后的坐标，座椅不得替换手动点");
            fixture.seat.setMainWeaponInputSignal(KeyInputMapping.MAIN_FIRE, 1);
            Fixture.placeCenter(spawned(fixture, 0), target, anchor.add(6, 0, 3));
            fixture.seat.onTick();
            helper.assertTrue(fixture.camera.getSignalValueFrom(FIRE_CHANNEL, SignalPins.AIM_FIRE, fixture.seat)
                            instanceof AimInputSignal aim && aim.target == target && !aim.firing
                            && aim.aimPoint.equals(manual) && aim.target.point(1).distanceTo(anchor.add(6, 0, 3)) < 1e-5,
                    "松开扳机后仅跟踪目标，不得重发开火");
            fixture.seat.clearTargetLock();
            helper.assertTrue(fixture.camera.getSignalValueFrom(FIRE_CHANNEL, SignalPins.AIM_FIRE, fixture.seat)
                            instanceof AimInputSignal aim && aim.target == null && !aim.firing && aim.aimPoint.equals(manual),
                    "主动清锁应立即回到操作者给定的世界点");
        } finally {
            fixture.cleanup();
        }
        helper.succeed();
    }

    /**
     * 服务端主线程从另一观察源获取同一身份，验证冻结距离、同步增量和换座时的扳机清理。
     *
     * @param helper 当前测试关卡及断言入口
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void reacquireSameIdentityUpdatesOwnerAndDetachRevokesFire(GameTestHelper helper) {
        Fixture fixture = fixture(helper, targeting(1.0, 40.0, 35.0, 25.0, 1.0),
                targeting(1.0, 40.0, 35.0, 20.0, 1.0));
        try {
            fixture.attach(helper);
            fixture.routeFireToProbe();
            Vec3 anchor = fixture.anchor();
            fixture.camera.look(anchor, new Vec3(1, 0, 0));
            Target target = fixture.spawnTarget(helper, anchor.add(6, 0, 0));
            fixture.useEntitySource();
            fixture.seat.lockTarget(target);
            helper.assertTrue(fixture.seat.getTargetLockOwner() == fixture.camera,
                    "首次获取由实体设备持有");
            fixture.useVirtualSource();
            fixture.seat.packDirtyValues();
            helper.startSequence().thenIdle(2).thenExecute(() -> {
                try {
                    fixture.seat.lockTarget(target);
                    double sigma = TargetAcquisition.visualSigma(
                            target.visualExtent(anchor.subtract(target.point(1))), 1.0);
                    helper.assertTrue(fixture.seat.getTargetLock() == target
                                    && fixture.seat.getTargetLockOwner() == null
                                    && Math.abs(fixture.seat.getTargetLockHoldRange() - 25.0 * sigma) < 1.0e-9,
                            "同一目标由虚拟来源重新获取时，所有者和冻结半径必须同时更新");
                    helper.assertTrue(fixture.seat.packDirtyValues().isEmpty(),
                            "来源与冻结半径仅在服务端变化，目标身份相同不应产生同步增量");

                    fixture.seat.setMainWeaponInputSignal(KeyInputMapping.MAIN_FIRE, 0);
                    int firing = fixture.camera.firingCommands;
                    helper.assertTrue(firing > 0, "离座测试需要正在开火的来源");
                    fixture.seat.detachForSwitch(fixture.operator);
                    helper.assertTrue(fixture.seat.getTargetLock() == null
                                    && fixture.camera.getSignalChannel(FIRE_CHANNEL, SignalPins.AIM_FIRE).get(fixture.seat)
                                            == EmptySignal.INSTANCE
                                    && fixture.camera.firingCommands == firing,
                            "换座应直接撤销输出，不能因清锁短暂重发上一位乘员按住的扳机");
                } finally {
                    fixture.cleanup();
                }
            }).thenSucceed();
        } catch (RuntimeException | Error failure) {
            fixture.cleanup();
            throw failure;
        }
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void virtualObserverSearchesAllDirectionsAndKeepsOldLockAcrossSourceSwitch(GameTestHelper helper) {
        Fixture fixture = fixture(helper, targeting(1.0, 40.0, 35.0, 25.0, 1.0),
                targeting(1.0, 40.0, null, null, 1.0));
        try {
            fixture.attach(helper);
            fixture.useVirtualSource();
            Vec3 anchor = fixture.anchor();
            Target east = fixture.spawnTarget(helper, anchor.add(6.0, 0.0, 0.0));
            Target west = fixture.spawnTarget(helper, anchor.add(-6.0, 0.0, 0.0));
            Target north = fixture.spawnTarget(helper, anchor.add(0.0, 0.0, 6.0));
            Target south = fixture.spawnTarget(helper, anchor.add(0.0, 0.0, -6.0));
            fixture.camera.look(anchor, new Vec3(1, 0, 0));

            List<Target> search = new ArrayList<>();
            List<Target> lock = new ArrayList<>();
            List<Target> identified = new ArrayList<>();
            fixture.collect(search, lock, identified);
            List<Target> fourDirections = List.of(east, west, north, south);
            helper.assertTrue(search.containsAll(fourDirections),
                    "座位虚拟观察者的 360° 发现结果应包含前后左右四个接触，实际 " + search.size()
                            + " " + describe(fixture, east));
            helper.assertTrue(lock.containsAll(fourDirections),
                    "四个方向均在自身锁定距离内时应全部进入锁定候选");
            helper.assertTrue(identified.containsAll(fourDirections),
                    "四个方向均在识别距离内时应全部可识别");

            fixture.seat.lockTarget(east);
            helper.assertTrue(fixture.seat.getTargetLock() == east, "虚拟观察者应能锁定车后或任意方向目标");
            helper.assertTrue(fixture.seat.getTargetLockOwner() == null, "虚拟所有者不伪装成实体设备");
            double sigma = TargetAcquisition.visualSigma(east.visualExtent(anchor.subtract(east.point(1))), 1.0);
            double frozen = 25.0 * sigma;
            helper.assertTrue(Math.abs(fixture.seat.getTargetLockHoldRange() - frozen) < 1.0e-9,
                    "虚拟锁定的保持上限必须按自身 lock_range 与获取瞬间的尺寸系数冻结");

            fixture.useEntitySource();
            helper.assertTrue(fixture.seat.getTargetLock() == east,
                    "切到只有发现能力的实体观瞄不改变旧锁目标");
            helper.assertTrue(fixture.seat.getTargetLockOwner() == null
                            && Math.abs(fixture.seat.getTargetLockHoldRange() - frozen) < 1.0e-9,
                    "切换当前来源不替换所有者或冻结保持上限");
            fixture.collect(search, lock, identified);
            helper.assertTrue(lock.isEmpty(), "只搜不锁的实体观瞄不应产生锁定候选");
            helper.assertTrue(search.contains(east) && !search.contains(west)
                            && !search.contains(north) && !search.contains(south),
                    "实体观瞄只按自己的光轴与包络筛选，不等同于座位虚拟观察者的全向结果");
            fixture.seat.onTick();
            helper.assertTrue(fixture.seat.getTargetLock() == east,
                    "保持复核不以当前来源替换所有者，既有虚拟锁继续保留");
            fixture.camera.setDurability(0f);
            fixture.camera.onTick();
            fixture.seat.onTick();
            helper.assertTrue(fixture.seat.getTargetLock() == east
                            && fixture.seat.getTargetLockOwner() == null
                            && Math.abs(fixture.seat.getTargetLockHoldRange() - frozen) < 1.0e-9,
                    "虚拟所有者不依赖任何实体设备存亡，同座位实体相机被毁也不影响虚拟旧锁");
        } finally {
            fixture.cleanup();
        }
        helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void frozenHoldRangeDoesNotFollowSizeOrLightingAfterAcquire(GameTestHelper helper) {
        Fixture fixture = fixture(helper, targeting(0.03, 30.0, 20.0, 10.0, 1.0), null);
        try {
            fixture.attach(helper);
            fixture.useVirtualSource();
            Vec3 anchor = fixture.anchor();
            Target target = fixture.spawnTarget(helper, anchor.add(0.0, 15.0, 0.0));
            List<Target> search = new ArrayList<>();
            List<Target> lock = new ArrayList<>();
            List<Target> identified = new ArrayList<>();
            fixture.collect(search, lock, identified);
            helper.assertTrue(lock.contains(target), "大目标按自身 σ 放大后应在有效锁定距离内");
            fixture.seat.lockTarget(target);
            helper.assertTrue(fixture.seat.getTargetLock() == target, "有效候选应建立锁定");
            double hold = fixture.seat.getTargetLockHoldRange();
            helper.assertTrue(hold > 10.0 && hold <= 10.0 * TargetAcquisition.SIGMA_MAX,
                    "冻结保持上限应包含获取时尺寸放大，实际 " + hold);
            helper.assertTrue(hold < 10.0 * TargetAcquisition.SIGMA_MAX - 1.0e-6,
                    "夹具应落在尺寸上界以内，才能验证冻结值与通用最大值不同");

            Fixture.placeCenter(spawned(fixture, 0), target, anchor.add(0.0, hold * 0.8, 0.0));
            double movedDistance = target.point(1).distanceTo(anchor);
            helper.assertTrue(movedDistance > 10.0 && movedDistance <= hold,
                    "目标移出配置锁定基准值但仍处于冻结上限内，实际距离 " + movedDistance);
            fixture.seat.onTick();
            helper.assertTrue(fixture.seat.getTargetLock() == target,
                    "保持阶段不能用配置 lock_range 重算，移出基准距离但在冻结上限内仍保持");

            Fixture.placeCenter(spawned(fixture, 0), target, anchor.add(0.0, hold + 5.0, 0.0));
            fixture.seat.onTick();
            helper.assertTrue(fixture.seat.getTargetLock() == null
                            && fixture.seat.getTargetLockOwner() == null
                            && fixture.seat.getTargetLockHoldRange() == 0.0,
                    "目标超过获取时冻结的保持上限时统一清理目标、所有者和半径");
        } finally {
            fixture.cleanup();
        }
        helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void outOfLockRangeContactStaysDiscoveredButRejectsLock(GameTestHelper helper) {
        Fixture fixture = fixture(helper, targeting(1.0, 12.0, 10.0, 4.0, 1.0), null);
        try {
            fixture.attach(helper);
            fixture.useVirtualSource();
            Vec3 anchor = fixture.anchor();
            Target near = fixture.spawnTarget(helper, anchor.add(3.0, 0.0, 0.0));
            Target far = fixture.spawnTarget(helper, anchor.add(-7.0, 0.0, 0.0));
            List<Target> search = new ArrayList<>();
            List<Target> lock = new ArrayList<>();
            List<Target> identified = new ArrayList<>();
            fixture.collect(search, lock, identified);
            helper.assertTrue(fixture.seat.currentSourceCanLock(), "配置了 lock_range 的虚拟来源应具备锁定能力");
            helper.assertTrue(search.contains(near) && search.contains(far),
                    "锁定范围外的发现接触仍应保留，供 HUD 超距预览与接触标记使用");
            helper.assertTrue(lock.contains(near) && !lock.contains(far),
                    "锁定候选表只接受有效锁定距离内的目标，范围外目标不能作为可锁候选");

            fixture.seat.lockTarget(far);
            helper.assertTrue(fixture.seat.getTargetLock() == null,
                    "短按请求命中锁定范围外的候选时，服务端复核应拒绝并保持未锁定");
        } finally {
            fixture.cleanup();
        }
        helper.succeed();
    }

    private static Entity spawned(Fixture fixture, int index) {
        return fixture.spawned.get(index);
    }

    private static String describe(Fixture fixture, Target target) {
        Vec3 anchor = fixture.anchor();
        Vec3 targetPoint = target.point(1);
        BlockHitResult clip = fixture.vehicle.level.clip(new net.minecraft.world.level.ClipContext(
                anchor, targetPoint, net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE, fixture.operator));
        return "seatActive=" + fixture.seat.isActive()
                + ", occupied=" + fixture.seat.isOccupied()
                + ", cameraActive=" + fixture.camera.isActive()
                + ", recordedVirtual=" + fixture.seat.recordedVirtualForTest()
                + ", candidates=" + fixture.seat.getViewCandidates().size()
                + ", anchor=" + anchor
                + ", targetPoint=" + targetPoint
                + ", targetLockable=" + target.isLockable()
                + ", targetExtent=" + target.visualExtent(anchor.subtract(targetPoint))
                + ", cameraForward=" + fixture.camera.forwardForTest()
                + ", clip=" + clip.getType() + "@" + clip.getBlockPos()
                + ", time=" + fixture.vehicle.level.getDayTime()
                + ", light=" + TargetLighting.sample(fixture.vehicle.level, target, anchor, 1.0);
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void stateChangesDoNotOverrideLockAndNewAcquireReplacesAllThree(GameTestHelper helper) {
        Fixture fixture = fixture(helper, targeting(1.0, 40.0, 35.0, 25.0, 1.0),
                targeting(1.0, 40.0, 35.0, 20.0, 1.0));
        try {
            fixture.attach(helper);
            fixture.useEntitySource();
            Vec3 anchor = fixture.anchor();
            fixture.camera.look(anchor, new Vec3(1, 0, 0));
            Target front = fixture.spawnTarget(helper, anchor.add(6.0, 0.0, 0.0));
            Target rear = fixture.spawnTarget(helper, anchor.add(-6.0, 0.0, 0.0));
            fixture.seat.lockTarget(front);
            helper.assertTrue(fixture.seat.getTargetLock() == front
                            && fixture.seat.getTargetLockOwner() == fixture.camera,
                    "可转镜头应作为实体所有者建立锁定");
            double cameraHold = fixture.seat.getTargetLockHoldRange();
            fixture.seat.onTick();
            helper.assertTrue(fixture.seat.getTargetLock() == front, "首帧保持复核不应掉锁");

            fixture.useVirtualSource();
            fixture.seat.onTick();
            helper.assertTrue(fixture.seat.getTargetLock() == front
                            && fixture.seat.getTargetLockOwner() == fixture.camera
                            && fixture.seat.getTargetLockHoldRange() == cameraHold,
                    "切回座位虚拟来源不改变旧锁所有者与冻结上限");
            fixture.camera.setDurability(0f);
            fixture.camera.onTick();
            fixture.seat.onTick();
            helper.assertTrue(fixture.seat.getTargetLock() == null
                            && fixture.seat.getTargetLockOwner() == null
                            && fixture.seat.getTargetLockHoldRange() == 0.0,
                    "所有者实体被摧毁后应统一清锁，即使当前来源已是座位虚拟观察者");
            helper.assertTrue(!rear.isLockable() || fixture.seat.getTargetLock() == null, "清理后不得残留旧锁");
        } finally {
            fixture.cleanup();
        }
        helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void pureObservationSeatCannotBorrowDeviceOrReplaceExistingLock(GameTestHelper helper) {
        Fixture pureOnly = fixture(helper, null, targeting(1.0, 40.0, 35.0, 25.0, 1.0));
        Fixture withDevice = null;
        try {
            pureOnly.attach(helper);
            Vec3 anchor = pureOnly.anchor();
            pureOnly.camera.look(anchor, new Vec3(1, 0, 0));
            Target front = pureOnly.spawnTarget(helper, anchor.add(6.0, 0.0, 0.0));
            List<Target> search = new ArrayList<>();
            List<Target> lock = new ArrayList<>();
            List<Target> identified = new ArrayList<>();
            pureOnly.useVirtualSource();
            pureOnly.collect(search, lock, identified);
            helper.assertTrue(search.isEmpty() && lock.isEmpty() && identified.isEmpty(),
                    "没有自己 targeting 块的座位虚拟观察者不产生发现、识别或锁定候选");
            pureOnly.seat.lockTarget(front);
            helper.assertTrue(pureOnly.seat.getTargetLock() == null && !pureOnly.seat.targetLock().canUseLockKey(),
                    "纯观察座位不能建立新锁，空锁时不接管锁定键");
            pureOnly.cleanup();

            withDevice = fixture(helper, null, targeting(1.0, 40.0, 35.0, 25.0, 1.0));
            withDevice.attach(helper);
            Vec3 secondAnchor = withDevice.anchor();
            withDevice.camera.look(secondAnchor, new Vec3(1, 0, 0));
            Target frontByCamera = withDevice.spawnTarget(helper, secondAnchor.add(6.0, 0.0, 0.0));
            withDevice.useEntitySource();
            withDevice.seat.lockTarget(frontByCamera);
            helper.assertTrue(withDevice.seat.getTargetLock() == frontByCamera
                            && withDevice.seat.getTargetLockOwner() == withDevice.camera,
                    "实体镜头不依赖座位自身块，仍按自己的能力锁定 " + describe(withDevice, frontByCamera));
            withDevice.useVirtualSource();
            withDevice.seat.onTick();
            helper.assertTrue(withDevice.seat.getTargetLock() == frontByCamera && withDevice.seat.targetLock().canUseLockKey(),
                    "切进纯观察虚拟来源时保留实体锁和长按清锁能力");
            withDevice.collect(search, lock, identified);
            helper.assertTrue(search.isEmpty() && lock.isEmpty(), "纯观察当前来源不控制新接触标记");
        } finally {
            pureOnly.cleanup();
            if (withDevice != null) withDevice.cleanup();
        }
        helper.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = 100)
    public static void capableVirtualObserverReplacesEntityOwnedLockAndFailedRequestKeepsIt(GameTestHelper helper) {
        Fixture fixture = fixture(helper, targeting(1.0, 40.0, 35.0, 25.0, 1.0),
                targeting(1.0, 40.0, 35.0, 20.0, 1.0));
        try {
            fixture.attach(helper);
            Vec3 anchor = fixture.anchor();
            fixture.camera.look(anchor, new Vec3(1, 0, 0));
            Target front = fixture.spawnTarget(helper, anchor.add(6.0, 0.0, 0.0));
            Target rear = fixture.spawnTarget(helper, anchor.add(-6.0, 0.0, 0.0));
            helper.startSequence()
                    .thenExecute(() -> {
                        fixture.useEntitySource();
                        fixture.seat.lockTarget(front);
                        helper.assertTrue(fixture.seat.getTargetLock() == front
                                        && fixture.seat.getTargetLockOwner() == fixture.camera,
                                "首轮由实体镜头锁定前方目标");
                    })
                    .thenIdle(2)
                    .thenExecute(() -> {
                        fixture.useVirtualSource();
                        fixture.seat.lockTarget(rear);
                        double sigmaRear = TargetAcquisition.visualSigma(
                                rear.visualExtent(anchor.subtract(rear.point(1))), 1.0);
                        helper.assertTrue(fixture.seat.getTargetLock() == rear
                                        && fixture.seat.getTargetLockOwner() == null
                                        && Math.abs(fixture.seat.getTargetLockHoldRange() - 25.0 * sigmaRear) < 1.0e-9,
                                "通过有能力的虚拟观察者成功锁定新目标时，目标、所有者与保持上限一起替换");
                    })
                    .thenIdle(2)
                    .thenExecute(() -> {
                        fixture.useEntitySource();
                        fixture.seat.lockTarget(rear);
                        helper.assertTrue(fixture.seat.getTargetLock() == rear
                                        && fixture.seat.getTargetLockOwner() == null,
                                "实体镜头在最大包络内看不到车后目标，失败请求不改旧锁");
                        fixture.seat.onTick();
                        helper.assertTrue(fixture.seat.getTargetLock() == rear,
                                "旧虚拟锁不因当前切到其它来源而失效");
                    })
                    .thenExecute(fixture::cleanup)
                    .thenSucceed();
            return;
        } catch (RuntimeException failure) {
            fixture.cleanup();
            throw failure;
        }
    }
}
