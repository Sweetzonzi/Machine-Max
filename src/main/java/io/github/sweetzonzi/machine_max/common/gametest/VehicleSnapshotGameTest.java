package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.event.PhysicsInputEvent;
import cn.solarmoon.spark_core.event.PhysicsSnapshotReadyEvent;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import com.simsilica.mathd.Vec3d;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyGeometry;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ItemStorageSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.util.NeoForgeExtraCodecs;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 登录 / 换维度下发的载具数据取自服务端内存现状，不取 {@code LEVEL_VEHICLES} 里那份存档快照。
 *
 * <p>两条路径的口径必须一致：紧跟在载具数据包之后的
 * {@link ObjectManager#pushVehicleRuntimeState(VehicleCore, net.minecraft.server.level.ServerPlayer)}
 * 读的是内存里的当前值，并按其成员序按 {@code (子零件 ID, 声明序序号)} 寻址。若结构那半取自
 * 存档快照，而快照落后于内存，同步值就会落到客户端不存在（或已消失）的结构上，被处理器丢弃
 * 且不重发。</p>
 *
 * <p>快照落后是常态而非异常：{@code saveVehicles} 只在载具增删与世界存档时执行，
 * 往已有载具上焊接零件、拆零件都不经过这两处。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VehicleSnapshotGameTest {
    private static final String BATCH = "mmVehicleSnapshot";
    private static final String WHEEL = "k17:k17_wheel";

    private VehicleSnapshotGameTest() {
    }

    @GameTest(template = "part_foundation", batch = "mmVehicleActor", timeoutTicks = 150)
    public static void actorIsRestoredAfterUnexpectedRemoval(GameTestHelper helper) {
        var level = helper.getLevel();
        var vehicle = new VehicleCore(level, wheel(helper, helper.absolutePos(new BlockPos(2, 2, 2))));
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "Vehicle should register and request activation");
        var original = new AtomicReference<MMVehicleEntity>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && vehicle.getActorEntity() != null, "Wait for the registered actor"))
                .thenExecute(() -> {
                    MMVehicleEntity actor = vehicle.getActorEntity();
                    helper.assertTrue(actor != null && !actor.isRemoved()
                                    && actor.getVehicleCore() == vehicle
                                    && vehicle.uuid.equals(actor.getVehicleUuid()),
                            "Actor must bind to exactly its VehicleCore");
                    helper.assertTrue(Math.abs(actor.getMaxHealth() - vehicle.getMaxHp()) < 0.001F,
                            "Actor max health must equal VehicleCore max HP");
                    helper.assertTrue(Math.abs(actor.getHealth() - vehicle.getHp()) < 0.001F,
                            "Actor health must equal VehicleCore HP");
                    original.set(actor);
                    vehicle.setHp(vehicle.getHp() * 0.5F);
                })
                .thenWaitUntil(() -> {
                    MMVehicleEntity actor = vehicle.getActorEntity();
                    helper.assertTrue(actor != null
                                    && Math.abs(actor.getHealth() - vehicle.getHp()) < 0.001F,
                            "Actor health must follow VehicleCore HP changes");
                })
                .thenExecute(() -> {
                    MMVehicleEntity actor = vehicle.getActorEntity();
                    actor.discard();
                    helper.assertTrue(vehicle.getActorEntity() == null, "Unexpected removal clears the stale core reference");
                })
                .thenWaitUntil(() -> helper.assertTrue(vehicle.getActorEntity() != null
                        && vehicle.getActorEntity() != original.get(), "VehicleCore tick should restore the removed actor"))
                .thenExecute(() -> {
                    MMVehicleEntity replacement = vehicle.getActorEntity();
                    long actorCount = 0;
                    for (var entity : level.getAllEntities()) {
                        if (entity instanceof MMVehicleEntity actor
                                && vehicle.uuid.equals(actor.getVehicleUuid()) && !actor.isRemoved()) actorCount++;
                    }
                    helper.assertTrue(replacement.getVehicleCore() == vehicle && actorCount == 1,
                            "Restoration must leave exactly one actor bound to the registered vehicle: "
                                    + "bound=" + (replacement.getVehicleCore() == vehicle)
                                    + ", count=" + actorCount
                                    + ", replacementRemoved=" + replacement.isRemoved());
                    helper.assertTrue(ObjectManager.removeVehicle(vehicle, false), "Formal removal should unregister the vehicle");
                    helper.assertTrue(replacement.isRemoved() && vehicle.getActorEntity() == null,
                            "Formal removal must immediately remove the actor");
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    boolean actorRespawned = false;
                    for (var entity : level.getAllEntities()) {
                        if (entity instanceof MMVehicleEntity actor
                                && vehicle.uuid.equals(actor.getVehicleUuid()) && !actor.isRemoved()) {
                            actorRespawned = true;
                            break;
                        }
                    }
                    helper.assertTrue(vehicle.getActorEntity() == null && !actorRespawned,
                            "An unregistered vehicle must not respawn its actor");
                })
                .thenSucceed();
    }

    @GameTest(template = "part_foundation", batch = BATCH)
    public static void activityCommandSuggestsInactiveVehicleInItsDimension(GameTestHelper helper) {
        var level = helper.getLevel();
        var server = level.getServer();
        var dispatcher = server.getCommands().getDispatcher();
        var source = server.createCommandSourceStack().withLevel(level);
        var vehicle = new VehicleCore(level, wheel(helper, helper.absolutePos(new BlockPos(2, 2, 2))));
        helper.assertTrue(ObjectManager.registerVehicle(vehicle), "Vehicle should register without activating");
        try {
            var uuid = vehicle.getUuid().toString();
            var command = "mm vehicle activity ";
            var suggestions = dispatcher.getCompletionSuggestions(dispatcher.parse(command, source)).join();
            var suggestion = suggestions.getList().stream().filter(entry -> uuid.equals(entry.getText())).findFirst().orElse(null);
            helper.assertTrue(suggestion != null && suggestion.getTooltip() != null
                            && suggestion.getTooltip().getString().contains("[inactive]"),
                    "Tab after 'activity ' should suggest the inactive vehicle and its status");
            var prefix = dispatcher.getCompletionSuggestions(dispatcher.parse(command + uuid.substring(0, 8), source)).join();
            helper.assertTrue(prefix.getList().stream().anyMatch(entry -> uuid.equals(entry.getText())),
                    "A matching UUID prefix should still suggest the vehicle");
            var otherLevel = server.getLevel(Level.NETHER);
            var otherSuggestions = dispatcher.getCompletionSuggestions(dispatcher.parse(command, source.withLevel(otherLevel))).join();
            helper.assertTrue(otherSuggestions.getList().stream().noneMatch(entry -> uuid.equals(entry.getText())),
                    "A vehicle from another dimension must not be suggested");
        } finally {
            ObjectManager.removeVehicle(vehicle, false);
        }
        helper.succeed();
    }

    // The command affects the entire dimension, so this test runs in its own batch.
    @GameTest(template = "part_foundation", batch = "mmVehicleClear", timeoutTicks = 100)
    public static void clearVehiclesDoesNotSpawnInventoryDrops(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:container_16x16x8"));
        var part = PartFactory.createRegular(type, "default", level);
        BlockPos pos = helper.absolutePos(new BlockPos(2, 2, 2));
        part.setTransform(new Transform().setTranslation(
                new Vector3f(pos.getX() + .5f, pos.getY(), pos.getZ() + .5f)));
        var vehicle = new VehicleCore(level, part);
        var storage = part.getAllSubsystems().stream().filter(ItemStorageSubsystem.class::isInstance)
                .map(ItemStorageSubsystem.class::cast).findFirst().orElseThrow();
        storage.container.setItem(0, new ItemStack(Items.STICK, 37));
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "Storage vehicle should register");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.canInteractWithVehicle(vehicle), "Wait for activation"))
                .thenExecute(() -> {
                    var server = level.getServer();
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withLevel(level), "mm vehicle clear");
                    helper.assertTrue(!ObjectManager.isVehicleRegistered(vehicle), "Clear should unregister the vehicle");
                    helper.assertTrue(storage.container.isEmpty(), "Clear should discard the inventory");
                    helper.assertTrue(level.getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(4),
                            drop -> drop.getItem().is(Items.STICK)).isEmpty(), "Clear should not drop the stored items");
                })
                .thenSucceed();
    }

    /**
     * 主线程：验证载具代理只发布核心状态，不把原版位移与插值写进自己的坐标。
     * <p>
     * 位置权威是 {@link VehicleCore} 的物理模拟。夹具把核心的位置与速度固定成非零值：代理每 tick 都应该
     * 发布同一份位置和「核心速度 ÷ 20」的原版单位速度镜像。向代理写入 {@code deltaMovement}、分别调用
     * 两种 {@code MoverType} 的 {@code move} 以及一次 {@code lerpTo}，都不得改变代理坐标、不得写回核心，
     * 下一次核心同步还要把速度镜像覆盖回核心值。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = "part_foundation", batch = "mmVehicleActor", timeoutTicks = 150)
    public static void actorPublishesCoreStateAndIgnoresMovement(GameTestHelper helper) {
        BlockPos pos = helper.absolutePos(new BlockPos(2, 2, 2));
        Vec3 publishedPosition = new Vec3(pos.getX() + .5, pos.getY(), pos.getZ() + .5);
        Vec3 coreVelocity = new Vec3(3.0, 0.5, -2.0);
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), wheel(helper, pos)) {
            @Override
            public Vec3 getPosition() {
                return publishedPosition;
            }

            @Override
            public Vec3 getVelocity() {
                return coreVelocity;
            }
        };
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "载具应登记并请求激活");
        AtomicReference<MMVehicleEntity> actorHolder = new AtomicReference<>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && vehicle.getActorEntity() != null, "等待登记后的代理"))
                .thenExecute(() -> {
                    MMVehicleEntity actor = Objects.requireNonNull(vehicle.getActorEntity());
                    actorHolder.set(actor);
                    Vec3 expectedVelocity = coreVelocity.scale(1.0 / 20.0);
                    helper.assertTrue(expectedVelocity.length() > 0.1, "夹具的核心速度必须非零");
                    helper.assertTrue(actor.position().distanceTo(publishedPosition) < 1.0e-6,
                            "代理位置应等于核心发布位置；实际 " + actor.position() + "，期望 " + publishedPosition);
                    helper.assertTrue(actor.getDeltaMovement().distanceTo(expectedVelocity) < 1.0e-6,
                            "代理速度应等于核心速度除以 20；实际 " + actor.getDeltaMovement()
                                    + "，期望 " + expectedVelocity);
                    Vec3 before = actor.position();
                    actor.setDeltaMovement(new Vec3(0.7, -0.3, 1.1));
                    actor.move(MoverType.SELF, new Vec3(2.0, 1.0, -1.0));
                    actor.move(MoverType.PISTON, new Vec3(-3.0, 0.5, 4.0));
                    actor.lerpTo(before.x + 10, before.y + 10, before.z + 10, 90f, 45f, 5);
                    helper.assertTrue(actor.position().distanceTo(before) < 1.0e-6,
                            "move 与 lerpTo 都不得改变代理坐标");
                    helper.assertTrue(vehicle.getVelocity() == coreVelocity,
                            "代理的 move 不得把位移写回核心速度");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    MMVehicleEntity actor = actorHolder.get();
                    Vec3 expectedVelocity = coreVelocity.scale(1.0 / 20.0);
                    helper.assertTrue(actor.position().distanceTo(publishedPosition) < 1.0e-6,
                            "核心同步应把代理摆回核心位置，任何原版插值都不得把它摆走");
                    helper.assertTrue(actor.getDeltaMovement().distanceTo(expectedVelocity) < 1.0e-6,
                            "核心同步应覆盖第三方写入的速度镜像");
                    helper.assertTrue(ObjectManager.removeVehicle(vehicle, false), "用例结束应注销载具");
                })
                .thenSucceed();
    }

    /**
     * 主线程在物理缓存失效后的首个业务优先级比对刚体、世界查询与装配体几何，验证连续发布和同刻换件。
     * @param helper 测试世界与阶段调度
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 150)
    public static void geometryFollowsPublicationAndMembership(GameTestHelper helper) {
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(2, 3, 2));
        var part = wheel(helper, pos);
        var root = part.rootSubPart;
        var vehicle = new VehicleCore(level, part);
        var physics = SparkLevel.getPhysicsLevel(level);
        var placement = vehicle.getPhysicsGeometry();
        helper.assertTrue(placement != null && placement.worldBounds() == vehicle.getAABB(),
                "布放时应能读取并复用整车范围");
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "测试载具应成功登记");
        var samples = new ArrayList<AssemblyGeometry.Sample>();
        var errors = new ArrayList<String>();
        Consumer<PhysicsInputEvent> input = event -> {
            if (event.getLevel() == level && !samples.isEmpty() && vehicle.getPhysicsGeometry() != samples.getLast()) {
                errors.add("下一次就绪通知前，输入阶段应复用最近发布的整车几何");
            }
        };
        Consumer<PhysicsSnapshotReadyEvent> listener = event -> {
            if (event.getPhysicsLevel() != physics || !ObjectManager.isVehicleActive(vehicle)) return;
            var state = root.body.getBodyStateOrNull();
            var sample = vehicle.getPhysicsGeometry();
            if (state == null || sample == null || sample == placement) {
                errors.add("就绪通知到达业务监听器时应已采样活跃载具的完整几何");
                return;
            }
            if (sample != vehicle.getPhysicsGeometry() || vehicle.getActorBounds() != sample.worldBounds()
                    || vehicle.getAABB() != sample.worldBounds() || !sample.worldBounds().equals(root.getPhysicsBoundingBox())
                    || !sample.referencePosition().equals(state.getAbsoluteLocation()) || !(sample.shapeVolume() > 0)) {
                errors.add("同批代理与存档应复用完整刚体盒，根位姿与形状体积应可用");
            }
            var p = sample.referencePosition();
            var hits = physics.getWorld().getWorldSnapshot().rayTestDp(
                    new Vec3d(p.x, p.y - 2, p.z), new Vec3d(p.x, p.y + 2, p.z), new ArrayList<>());
            if (hits.stream().noneMatch(hit -> PhysicsBodyExtensionKt.getOwner(hit.getCollisionObject()) == root)) {
                errors.add("就绪事件内的射线应在同一位置命中本轮参考根");
            }
            if (!samples.isEmpty() && samples.getLast() == sample) errors.add("不同发布应产生独立结果");
            samples.add(sample);
        };
        NeoForge.EVENT_BUS.addListener(input);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, listener);
        helper.runAfterDelay(30, () -> {
            NeoForge.EVENT_BUS.unregister(input);
            NeoForge.EVENT_BUS.unregister(listener);
            try {
                helper.assertTrue(errors.isEmpty(), errors.toString());
                helper.assertTrue(samples.size() >= 2, "应观测到连续的完整发布");
                var extra = wheel(helper, pos.offset(2, 0, 0));
                vehicle.addPart(extra);
                var combined = vehicle.getPhysicsGeometry();
                var expected = root.getPhysicsBoundingBox().minmax(extra.rootSubPart.getPhysicsBoundingBox());
                helper.assertTrue(combined != null && combined != samples.getLast()
                                && combined.worldBounds().equals(expected) && combined.worldBounds() == vehicle.getAABB()
                                && combined.shapeVolume() > samples.getLast().shapeVolume(),
                        "装件后应立即合并已有刚体盒和新件布放盒，并重算体积");
            } finally {
                ObjectManager.removeVehicle(vehicle, false);
            }
            helper.succeed();
        });
    }

    /**
     * 主线程在挂入前移动已建立单件缓存的载具，检查保活与存档所用的初始范围。
     * @param helper 测试世界和相对坐标
     */
    @GameTest(template = "part_foundation", batch = BATCH)
    public static void detachedPlacementRefreshesTheWholeBodyState(GameTestHelper helper) {
        var part = wheel(helper, helper.absolutePos(new BlockPos(1, 2, 1)));
        var vehicle = new VehicleCore(helper.getLevel(), part);
        try {
            var sub = part.rootSubPart;
            var before = vehicle.getPhysicsGeometry();
            helper.assertTrue(before != null && vehicle.getAABB() == before.worldBounds(),
                    "离线时整车范围应直接复用装配体几何");
            var target = new Transform().setTranslation(sub.getPosition().add(4, 2, -4));
            vehicle.setTransform(target);
            var state = sub.body.getBodyStateOrNull();
            var moved = vehicle.getPhysicsGeometry();
            helper.assertTrue(state != null && moved != null && moved != before && moved == vehicle.getPhysicsGeometry()
                            && moved.worldBounds().equals(sub.getPhysicsBoundingBox())
                            && moved.referencePosition().equals(state.getAbsoluteLocation()),
                    "移动后应按当前布放位姿重算并复用整车几何");
            helper.assertTrue(state.getAbsoluteLocation().equals(new Vec3(target.getTranslation().x,
                    target.getTranslation().y, target.getTranslation().z)), "初始双精度位置应跟随布放点");
            helper.assertTrue(vehicle.getAABB().getCenter().distanceTo(before.worldBounds().getCenter().add(4, 2, -4)) < 1e-4,
                    "初始范围应与位姿一起平移");
            vehicle.setPos(vehicle.getPosition().add(2, 0, 0));
            var adjusted = vehicle.getPhysicsGeometry();
            helper.assertTrue(adjusted != null && adjusted != moved && adjusted.worldBounds() == vehicle.getActorBounds()
                            && adjusted.worldBounds().equals(sub.getPhysicsBoundingBox())
                            && adjusted.shapeVolume() == moved.shapeVolume(),
                    "离线平移应刷新整车范围，形状体积保持一致");
            vehicle.preparePhysicsAttachment();
            var bounds = adjusted.terrainBounds();
            var min = new ChunkPos(BlockPos.containing(bounds.getMinPosition()));
            var max = new ChunkPos(BlockPos.containing(bounds.getMaxPosition()));
            helper.assertTrue(vehicle.getPhysicsGeometry() == adjusted
                            && vehicle.getHeldChunkPositions().equals(Set.copyOf(ChunkPos.rangeClosed(min, max).toList())),
                    "挂入准备应复用布放几何，按地形盒保活全部覆盖区块");
        } finally {
            vehicle.releaseVehicleHeldChunks();
            part.destroy();
        }
        helper.succeed();
    }

    /**
     * 主线程用同向、横向错开的两个部件验证整车局部盒在不同观察方向下的投影。
     * @param helper 离线布放测试场地
     */
    @GameTest(template = "part_foundation", batch = BATCH)
    public static void visualExtentProjectsSharedGeometry(GameTestHelper helper) {
        var first = wheel(helper, BlockPos.ZERO);
        var second = wheel(helper, new BlockPos(4, 0, 0));
        var yaw = new Quaternion().fromAngleNormalAxis((float) Math.PI / 2, Vector3f.UNIT_Y);
        first.setTransform(new Transform(Vector3f.ZERO, yaw));
        second.setTransform(new Transform(new Vector3f(4, 0, 0), yaw));
        var vehicle = new VehicleCore(helper.getLevel(), first);
        try {
            vehicle.addPart(second);
            var sample = vehicle.getPhysicsGeometry();
            helper.assertTrue(sample != null, "离线装配体应有完整的几何快照");
            var box = sample.localBounds();
            double fromX = vehicle.visualExtent(new Vec3(1, 0, 0));
            double fromZ = vehicle.visualExtent(new Vec3(0, 0, 1));
            helper.assertTrue(Math.abs(fromX - Math.sqrt(box.getXsize() * box.getYsize())) < 1e-5
                            && Math.abs(fromZ - Math.sqrt(box.getZsize() * box.getYsize())) < 1e-5,
                    "参考根偏航九十度时，沿世界 X 与 Z 观察应分别投影局部 XY 与 ZY 面");
            helper.assertTrue(vehicle.visualExtent(Vec3.ZERO) == 0 && vehicle.getPhysicsGeometry() == sample,
                    "方向无效时轮廓为零，切换观察方向应复用同一份几何");
        } finally {
            second.destroy();
            first.destroy();
        }
        helper.succeed();
    }

    private static RegularPart wheel(GameTestHelper helper, BlockPos pos) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse(WHEEL));
        RegularPart part = PartFactory.createRegular(type, "left", helper.getLevel());
        part.setTransform(new Transform().setTranslation(
                new Vector3f(pos.getX() + .5f, pos.getY(), pos.getZ() + .5f)));
        return part;
    }

    /** 本次快照里该载具的部件数；载具不在快照中时返回 -1。 */
    private static int partCount(Set<VehicleData> snapshot, VehicleCore vehicle) {
        for (VehicleData data : snapshot) {
            if (data.uuid.equals(vehicle.getUuid())) return data.parts.size();
        }
        return -1;
    }

    /**
     * 焊接新部件后，{@link ObjectManager#snapshotVehicles} 立刻反映新拓扑，而存档快照仍停留在
     * 上一次 {@code saveVehicles} 的时刻。
     *
     * <p>后半句是这条契约成立的原因，不是对实现的偶然断言：正是因为它会落后，发送路径才不能读它。</p>
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void snapshotFollowsInMemoryTopologyWhileSavedCopyLags(GameTestHelper helper) {
        BlockPos start = helper.absolutePos(new BlockPos(2, 2, 2));
        BlockPos welded = helper.absolutePos(new BlockPos(4, 2, 2));
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), wheel(helper, start));
        ObjectManager.addVehicle(vehicle);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle), "载具应已激活"))
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(partCount(ObjectManager.snapshotVehicles(helper.getLevel()), vehicle) == 1,
                                "刚注册的载具应只有一个部件");
                        // 焊接只改内存拓扑，不触发 saveVehicles。
                        vehicle.addPart(wheel(helper, welded));
                        helper.assertTrue(vehicle.partMap.size() == 2, "内存拓扑应有两个部件");
                        helper.assertTrue(partCount(ObjectManager.snapshotVehicles(helper.getLevel()), vehicle) == 2,
                                "载具数据必须按内存现状序列化，焊接的部件必须出现在其中");
                        helper.assertTrue(partCount(helper.getLevel().getData(MMAttachments.getLEVEL_VEHICLES()), vehicle) == 1,
                                "显式更新的附件仍是焊接前的缓存");
                        // 走真正的维度附件编码流程，断言写盘不滞后一轮，并且仍兼容旧存档的集合格式。
                        var level = helper.getLevel();
                        var tag = level.serializeAttachments(level.registryAccess());
                        var ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
                        var disk = NeoForgeExtraCodecs.setOf(VehicleData.CODEC)
                                .parse(ops, tag.get("machine_max:level_vehicles")).getOrThrow();
                        helper.assertTrue(partCount(disk, vehicle) == 2, "落盘必须记录本次保存时的部件树");
                    } finally {
                        ObjectManager.removeVehicle(vehicle);
                    }
                }).thenSucceed();
    }

    /** 主线程：验证完整登记、摘挂往返、冻结 tick 与注销，物理结算由 GameTest 推进。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 150)
    public static void activeMembershipFollowsPhysicalAttachment(GameTestHelper helper) {
        var level = helper.getLevel();
        var part = wheel(helper, helper.absolutePos(new BlockPos(2, 2, 2)));
        var addedPart = wheel(helper, helper.absolutePos(new BlockPos(4, 2, 2)));
        var addedBody = addedPart.subParts.values().iterator().next().body;
        var subPart = part.subParts.values().iterator().next();
        var body = subPart.body;
        var vehicle = new VehicleCore(level, part);
        var id = subPart.getId();
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "登记应立即成功");
        helper.assertTrue(ObjectManager.isVehicleRegistered(vehicle) && !ObjectManager.isVehicleActive(vehicle), "等待物理挂入时只在总表");
        helper.assertTrue(partCount(level.getData(MMAttachments.getLEVEL_VEHICLES()), vehicle) == 1, "等待挂入的车也应保存");
        var busy = ObjectManager.deactivateVehicle(vehicle).toCompletableFuture();
        helper.assertTrue(busy.isDone() && !busy.getNow(true), "忙时拒绝，不能排队");
        var operation = new AtomicReference<CompletableFuture<Boolean>>();
        int[] pausedTicks = new int[2];
        float[] pausedDurability = new float[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle), "首次挂入应完成"))
                .thenWaitUntil(() -> helper.assertTrue(snapshotHits(subPart), "等待快照命中载具"))
                .thenExecute(() -> {
                    helper.assertTrue(body.isInWorld(), "活跃载具应有物理刚体");
                    vehicle.addPart(addedPart);
                    addedPart.addToLevel();
                    operation.set(ObjectManager.deactivateVehicle(vehicle).toCompletableFuture());
                    helper.assertTrue(!ObjectManager.canInteractWithVehicle(vehicle), "停用请求应立即拒绝交互");
                    helper.assertTrue(!ObjectManager.isVehicleActive(vehicle), "停用收尾应立即撤掉活跃资格");
                })
                .thenWaitUntil(() -> helper.assertTrue(operation.get().isDone(), "摘除应完成"))
                .thenExecute(() -> {
                    helper.assertTrue(operation.get().getNow(false) && !body.isInWorld(), "物理摘除应成功");
                    helper.assertTrue(!addedBody.isInWorld(), "在途的新零件任务不能把刚体留在世界中");
                    helper.assertTrue(PhysicsBodyExtensionKt.getOwner(body) == subPart
                            && subPart.getAllPhysicsBodies().containsValue(body), "可逆摘除保留刚体归属");
                    helper.assertTrue(ObjectManager.getVehicle(level, vehicle.uuid) == vehicle, "摘除保留总表实例");
                    helper.assertTrue(ObjectManager.getDestroyableObject(level, id) == subPart, "摘除保留 ID 索引");
                    helper.assertTrue(partCount(ObjectManager.snapshotVehicles(level), vehicle) == 2, "停用载具仍应保存完整结构");
                    pausedTicks[0] = subPart.tickCount;
                    pausedTicks[1] = subPart.physicsTickCount;
                    pausedDurability[0] = subPart.getDurability();
                    helper.assertTrue(subPart.hurt(level.damageSources().generic(), 1f), "旧快照产生的命中仍可入队");
                })
                .thenWaitUntil(() -> helper.assertTrue(!snapshotHits(subPart), "等待摘除后的快照移除该车"))
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(subPart.tickCount == pausedTicks[0] && subPart.physicsTickCount == pausedTicks[1], "停用期间不应推进任何零件 tick");
                    helper.assertTrue(subPart.getDurability() == pausedDurability[0], "停用期间不结算命中");
                    operation.set(ObjectManager.activateVehicle(vehicle).toCompletableFuture());
                })
                .thenWaitUntil(() -> helper.assertTrue(operation.get().isDone(), "重挂应完成"))
                .thenExecute(() -> {
                    helper.assertTrue(operation.get().getNow(false) && ObjectManager.canInteractWithVehicle(vehicle), "重挂应恢复活跃和交互");
                    helper.assertTrue(subPart.body == body && body.isInWorld() && subPart.getId() == id, "重挂沿用原刚体与 ID");
                    helper.assertTrue(addedBody.isInWorld(), "重挂补齐已登记的新零件");
                })
                .thenWaitUntil(() -> helper.assertTrue(snapshotHits(subPart), "重挂后快照应重新命中该车"))
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(subPart.getDurability() == pausedDurability[0] - 1f, "重挂后待处理的命中只结算一次");
                    helper.assertTrue(ObjectManager.removeVehicle(vehicle, false), "收纳应立即注销");
                    helper.assertTrue(!ObjectManager.isVehicleRegistered(vehicle) && !ObjectManager.isVehicleActive(vehicle)
                            && ObjectManager.getDestroyableObject(level, id) == null, "注销应立即从三处索引消失");
                    helper.assertTrue(partCount(level.getData(MMAttachments.getLEVEL_VEHICLES()), vehicle) == -1, "等待物理清理的车不能保存");
                    helper.assertTrue(!ObjectManager.removeVehicle(vehicle, false), "重复收纳不能再次成功");
                })
                .thenWaitUntil(() -> helper.assertTrue(!body.isInWorld() && PhysicsBodyExtensionKt.getOwner(body) == null,
                        "注销后物理刚体应被清理并解绑"))
                .thenSucceed();
    }

    /** 主线程：用同一条穿过零件的射线轮询物理快照，不假定下一 tick 就更新。 */
    private static boolean snapshotHits(SubPart part) {
        var world = SparkLevel.getPhysicsLevel(part.level).getWorld().getWorldSnapshot();
        Vec3d center = part.body.getPhysicsLocationDp(null);
        return world.rayTestDp(new Vec3d(center.x, center.y - 2, center.z),
                        new Vec3d(center.x, center.y + 2, center.z), new ArrayList<>()).stream()
                .anyMatch(hit -> PhysicsBodyExtensionKt.getOwner(hit.getCollisionObject()) == part);
    }

    /**
     * 主线程发起摘挂，在物理线程注入异常，验证回滚时刚体、活跃表与地形保活的归属。
     * @param helper 测试世界与阶段调度
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 150)
    public static void failedTransitionsRollBack(GameTestHelper helper) {
        var part = wheel(helper, helper.absolutePos(new BlockPos(2, 2, 2)));
        var body = part.subParts.values().iterator().next().body;
        var vehicle = new VehicleCore(helper.getLevel(), part) {
            private boolean failAttach = true;
            private boolean failDetach;

            @Override
            public void attachToWorld() {
                super.attachToWorld();
                if (failAttach) {
                    failAttach = false;
                    throw new IllegalStateException("GameTest: 挂入失败");
                }
                failDetach = true;
            }

            @Override
            public void detachFromWorld() {
                super.detachFromWorld();
                if (failDetach) {
                    failDetach = false;
                    throw new IllegalStateException("GameTest: 摘除失败");
                }
            }
        };
        helper.assertTrue(ObjectManager.registerVehicle(vehicle), "仅登记应成功");
        var first = ObjectManager.activateVehicle(vehicle).toCompletableFuture();
        var operation = new AtomicReference<CompletableFuture<Boolean>>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(first.isDone(), "等待挂入回滚"))
                .thenExecute(() -> {
                    helper.assertTrue(first.isCompletedExceptionally() && ObjectManager.isVehicleRegistered(vehicle)
                            && !ObjectManager.isVehicleActive(vehicle) && !body.isInWorld(), "挂入失败仅回滚物理，保留登记");
                    helper.assertTrue(vehicle.getHeldChunkPositions() == null, "挂入失败应释放地形保活");
                    operation.set(ObjectManager.activateVehicle(vehicle).toCompletableFuture());
                })
                .thenWaitUntil(() -> helper.assertTrue(operation.get().isDone(), "等待重试挂入"))
                .thenExecute(() -> {
                    helper.assertTrue(operation.get().getNow(false) && body.isInWorld(), "失败完成后可以重新发起挂入");
                    operation.set(ObjectManager.deactivateVehicle(vehicle).toCompletableFuture());
                })
                .thenWaitUntil(() -> helper.assertTrue(operation.get().isDone(), "等待摘除回滚"))
                .thenExecute(() -> {
                    helper.assertTrue(operation.get().isCompletedExceptionally() && ObjectManager.canInteractWithVehicle(vehicle)
                            && body.isInWorld(), "摘除失败重新挂入，恢复运行和交互");
                    helper.assertTrue(vehicle.getHeldChunkPositions() != null, "摘除失败重新挂入时应保留地形保活");
                    helper.assertTrue(ObjectManager.removeVehicle(vehicle, false), "回滚后可正常注销");
                })
                .thenSucceed();
    }
}
