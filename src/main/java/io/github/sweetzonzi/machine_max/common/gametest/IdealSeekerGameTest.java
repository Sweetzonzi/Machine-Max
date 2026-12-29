package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.PositionTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetSample;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.VehicleStructureChangeEvent;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType.Seeker.*;

/** 服务端使用同一管和真实扣弹流程，验证理想导引头的目标装订、快照交接和独立飞行。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class IdealSeekerGameTest {
    private static final String BATCH = "mmIdealSeeker";
    // 票在测试提前中止时也会按超时自动释放。
    private static final TicketType<ChunkPos> RANGE = TicketType.create("mm_ideal_seeker_test",
            Comparator.comparingLong(ChunkPos::toLong), 120);

    @GameTest(template = "part_foundation", batch = BATCH)
    public static void seekerCodecAndLegacyCommand(GameTestHelper helper) {
        var legacy = (BallisticProjectileType) MMDynamicRes.SERVER_PROJECTILE_TYPES.get(
                ResourceLocation.parse("machine_max:152mm_9m133_atgm"));
        helper.assertTrue(legacy != null && legacy.getSeeker() == COMMAND, "9M133 应按发射器指令取点");
        var codec = BallisticProjectileType.CODEC.codec();
        var json = cartridge(legacy);
        helper.assertTrue(codec.parse(JsonOps.INSTANCE, json).getOrThrow().getSeeker() == COMMAND,
                "只配置制导律时应使用指令来源");
        for (String id : List.of("machine_max:command", "machine_max:ideal")) {
            var seeker = new JsonObject();
            seeker.addProperty("type", id);
            json.add("seeker", seeker);
            var type = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
            var encoded = codec.encodeStart(JsonOps.INSTANCE, type).getOrThrow().getAsJsonObject();
            helper.assertTrue(encoded.get("seeker").equals(seeker), "目标来源应往返 " + id);
        }
        var guidance = json.remove("guidance");
        helper.assertTrue(codec.parse(JsonOps.INSTANCE, json).isError(), "孤立的导引头应拒绝解码");
        json.remove("seeker");
        helper.assertTrue(codec.parse(JsonOps.INSTANCE, json).getOrThrow().getSeeker() == null, "无配置应为普通弹");
        json.add("guidance", guidance);
        for (String bad : List.of("{}", "false", "null", "{\"type\":null}", "{\"type\":17}", "{\"type\":\"machine_max:other\"}",
                "{\"type\":\"machine_max:command\",\"unknown\":\"extra\"}")) {
            json.add("seeker", JsonParser.parseString(bad));
            helper.assertTrue(codec.parse(JsonOps.INSTANCE, json).isError(), "导引头字段损坏应拒绝解码 " + bad);
        }
        json.remove("seeker");
        for (String bad : List.of("{}", "null", "{\"type\":\"machine_max:unknown\"}")) {
            json.add("guidance", JsonParser.parseString(bad));
            helper.assertTrue(codec.parse(JsonOps.INSTANCE, json).isError(), "损坏的制导律应拒绝解码 " + bad);
        }
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = BATCH)
    public static void movingEntityRetainsPairedBoundsAndMovement(GameTestHelper helper) {
        var cow = EntityType.COW.create(helper.getLevel());
        cow.setPos(2, 8, 3);
        cow.setDeltaMovement(.25, 0, 0);
        var target = EntityTarget.of(cow);
        var out = new TargetSample();
        helper.assertTrue(!target.samplePhysics(out), "未发布时无有效批次");
        target.captureTargetSample(0, 1);
        out.beginBatch(1);
        cow.setPos(-5, 4, 9);
        cow.setDeltaMovement(-.5, 0, 0);
        helper.assertTrue(target.samplePhysics(out) && out.x == 2 && out.vx == 5, "同批位置和速度都应保持");
        helper.assertTrue(target.sample(1, out) && out.x == -5 && out.vx == -10, "逻辑样本取实时位置与速度");
        out.beginBatch(2);
        helper.assertTrue(!target.samplePhysics(out), "本批缺席的实体不能复用旧坐标");
        target.captureTargetSample(1, 2);
        helper.assertTrue(target.samplePhysics(out) && out.x == -5 && out.vx == -10, "下批同时发布位置和速度");
        cow.discard();
        target.captureTargetSample(2, 3);
        out.beginBatch(3);
        helper.assertTrue(!target.samplePhysics(out), "无效实体不得发布有效采样");
        helper.succeed();
    }

    // 沿用实际膛内弹的兼容标签，测试弹无战斗部、无散布、低速，便于逐步检查飞行状态。
    private static JsonObject cartridge(BallisticProjectileType source) {
        var json = JsonParser.parseString("""
                {"max_lifetime":5,"external":{"mass":1,"base_velocity":35,"base_accuracy_mil":0,
                 "caliber":30,"gravity_factor":0},"terminal":{"base_penetration":1,"base_damage":1},
                 "guidance":{"type":"machine_max:pure_pursuit","turn_gain":6}}
                """).getAsJsonObject();
        var tags = new com.google.gson.JsonArray();
        json.add("tags", tags);
        for (var tag : source.getTags()) tags.add(tag.toString());
        return json;
    }

    /**
     * 服务端主线程安排测试，物理线程让无重力弹竖直穿过空中固定点，检查回转后的实际速度。
     * @param helper 当前测试世界及断言入口
     */
    @GameTest(template = "part_foundation", batch = BATCH)
    public static void turnsBackAfterPassingFixedPoint(GameTestHelper helper) {
        var source = (BallisticProjectileType) MMDynamicRes.SERVER_PROJECTILE_TYPES.get(
                ResourceLocation.parse("machine_max:152mm_9m133_atgm"));
        var json = cartridge(source);
        json.getAsJsonObject("external").addProperty("drag_factor", 0);
        json.add("seeker", JsonParser.parseString("{\"type\":\"machine_max:ideal\"}"));
        json.getAsJsonObject("guidance").add("limits", JsonParser.parseString("""
                {"reference_area":1,"induced_drag_coefficient":0,"max_turn_rate_dps":180}
                """));
        var type = BallisticProjectileType.CODEC.codec().parse(JsonOps.INSTANCE, json).getOrThrow();
        type.setRegistryKey(source.getRegistryKey());
        var level = helper.getLevel();
        var physics = SparkLevel.getPhysicsLevel(level);
        var point = Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 48, 3)));
        var result = new CompletableFuture<String>();
        physics.submitImmediateTask(PPhase.PRE, () -> {
            var start = new Vector3f((float) point.x, (float) point.y - 2, (float) point.z);
            var round = new BallisticProjectile(level, type, start, new Vector3f(0, 20, 0), null);
            round.bindIdealSeeker(null, point, 0);
            round.addToLevel();
            var pm = ObjectManager.getOrCreateProjectileManager(level);
            class Flight {
                boolean crossed;
                double lastDistanceSq;

                /**
                 * 物理线程逐步核对越过、掉头、距离缩短的顺序，允许不同世界坐标下的回转用时有差异。
                 * @return Spark 任务的空结果
                 */
                kotlin.Unit sample() {
                    int i = pm.findIndexByObjId(round.getId());
                    if (i < 0) {
                        result.complete("弹丸退场前未完成回转，是否越过目标 " + crossed);
                        return null;
                    }
                    if (pm.targetX[i] != (float) point.x || pm.targetY[i] != (float) point.y
                            || pm.targetZ[i] != (float) point.z) {
                        result.complete("飞行中丢失了固定点 " + point);
                    } else {
                        double dx = pm.targetX[i] - pm.posX[i], dy = pm.targetY[i] - pm.posY[i];
                        double dz = pm.targetZ[i] - pm.posZ[i];
                        double distanceSq = dx * dx + dy * dy + dz * dz;
                        if (dy < 0 && pm.velY[i] > 0) crossed = true;
                        if (crossed && pm.velY[i] < 0 && distanceSq < lastDistanceSq
                                && dx * pm.velX[i] + dy * pm.velY[i] + dz * pm.velZ[i] > 0) {
                            result.complete(null);
                        }
                        lastDistanceSq = distanceSq;
                    }
                    if (result.isDone()) round.destroy();
                    else physics.submitDelayedTask(PPhase.POST, 1, this::sample);
                    return null;
                }
            }
            physics.submitDelayedTask(PPhase.POST, 1, new Flight()::sample);
            return null;
        });
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(result.isDone(), "等待回转采样"))
                .thenExecute(() -> {
                    if (result.join() != null) helper.fail(result.join());
                })
                .thenSucceed();
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 120)
    public static void oneTubeTracksTwoTargetsAfterRemoval(GameTestHelper helper) {
        Rig rig = new Rig(helper);
        var sequence = helper.startSequence();
        rig.physics(sequence, PPhase.PRE, rig::step);
        sequence.thenExecute(rig::prepareRange).thenWaitUntil(rig::awaitRange).thenExecute(rig::fire);
        rig.physics(sequence, PPhase.PRE, rig::launch);
        rig.physics(sequence, PPhase.POST, rig::read);
        sequence.thenExecute(rig::switchAway);
        rig.physics(sequence, PPhase.PRE, rig::step);
        rig.physics(sequence, PPhase.POST, rig::read);
        sequence.thenExecute(rig::removeStation);
        rig.physics(sequence, PPhase.POST, rig::read);
        sequence.thenExecute(rig::loseTarget);
        rig.physics(sequence, PPhase.POST, rig::read);
        sequence.thenExecute(rig::verifyLoss);
        rig.physics(sequence, PPhase.PRE, () -> rig.pm.getProjectile(rig.ids[0]).destroy());
        rig.physics(sequence, PPhase.POST, rig::readSurvivors);
        sequence.thenExecute(() -> {
            rig.verify(1, rig.b.getBoundingBox().getCenter());
            rig.verify(5, rig.manual);
            rig.verify(6, rig.submission);
            rig.b.discard();
            for (var chunk : rig.range) helper.getLevel().getChunkSource().removeRegionTicket(RANGE, chunk, 2, chunk);
        });
        rig.physics(sequence, PPhase.PRE, rig::cleanup);
        sequence.thenSucceed();
    }

    private static final class Rig {
        final GameTestHelper helper;
        final VehicleCore vehicle;
        final SeatSubsystem sender;
        final WeaponControllerSubsystem station;
        final LauncherSubsystem tube;
        final SubsystemController simulation;
        final ProjectileManager pm;
        final int[] ids = new int[7];
        final Vec3[] points = new Vec3[ids.length];
        Mob a, b, c;
        Vec3 first, second, replacement, temporary;
        List<ChunkPos> range;
        Vec3 muzzle, forward, side, command, memory, lastA, manual, submission;
        double initialSpread, spread;

        Rig(GameTestHelper helper) {
            this.helper = helper;
            var level = helper.getLevel();
            vehicle = new VehicleCore(level, MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("k17:k17")).instantiate(level),
                    PartRestoreMode.FULL_STATE);
            vehicle.setPos(Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 36, 3))));
            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            station = vehicle.subSystemController.getAllSubsystems().stream()
                    .filter(WeaponControllerSubsystem.class::isInstance).map(WeaponControllerSubsystem.class::cast)
                    .filter(s -> "subsystem.machine_max.main_controller".equals(s.getName())).findFirst().orElseThrow();
            sender = vehicle.getAllSeats().stream().filter(s -> ResourceLocation.parse("k17:k17_gunner")
                    .equals(s.getAttr().getControlGroupPresetRl())).findFirst().orElseThrow();
            station.onTick();
            tube = station.getLaunchers().keySet().iterator().next();
            simulation = new SubsystemController(level);
            simulation.addSubsystems(List.of(tube, station));
            pm = ObjectManager.getOrCreateProjectileManager(level);
        }

        void physics(GameTestSequence sequence, PPhase phase, Runnable task) {
            var done = new CompletableFuture<Void>();
            sequence.thenExecute(() -> tube.getPhysicsLevel().submitImmediateTaskFuture(phase, () -> {
                task.run();
                return null;
            }).whenComplete((unused, error) -> {
                if (error == null) done.complete(null);
                else done.completeExceptionally(error);
            })).thenWaitUntil(() -> helper.assertTrue(done.isDone(), "等待物理线程完成 " + phase))
                    .thenExecute(done::join);
        }

        void step() {
            simulation.prePhysicsTick();
            simulation.postPhysicsTick();
        }

        Mob spawn(Vec3 point) {
            var cow = EntityType.COW.create(helper.getLevel());
            cow.setNoAi(true);
            cow.setNoGravity(true);
            cow.setPos(point);
            var level = helper.getLevel();
            helper.assertTrue(level.addFreshEntity(cow), "活动目标必须进入本世界");
            helper.assertTrue(level.getEntity(cow.getId()) == cow, "扣弹前必须能按实体 ID 解析目标 " + point);
            return cow;
        }

        void aim(Target target, Vec3 point, boolean firing) {
            var input = new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD, firing, 0, target,
                    new AimInputSignal.Origin(1, null, null, true, false), muzzle, 180f);
            station.getSignalChannel(station.attr.staticAttribute.getControlInputs().getFirst(), SignalPins.AIM_FIRE)
                    .put(sender, input);
            simulation.tick();
        }

        void shoot(BallisticProjectileType round, Target target, Vec3 point) {
            for (int i = 0; i < 8; i++) aim(target, point, false);
            tube.ejectRound();
            helper.assertTrue(tube.loadRound(round), "单管测试站应能装填对应弹种");
            aim(target, point, true);
            helper.assertTrue(station.getCommittedShotsThisTick() == 1, "应实际扣除一整发 " + round.getSeeker());
        }

        // 目标散布在模板的强加载区外。必须先让区块进入实体跟踪，再测提交后移除时的目标记忆。
        void prepareRange() {
            muzzle = tube.getMuzzleWorldPosition();
            forward = tube.getEffectiveFireDirection();
            side = forward.cross(new Vec3(0, 1, 0)).normalize();
            first = muzzle.add(forward.scale(26)).add(side.scale(4));
            second = muzzle.add(forward.scale(24)).add(side.scale(-5));
            replacement = muzzle.add(forward.scale(34)).add(0, 6, 0);
            temporary = muzzle.add(forward.scale(40)).add(side.scale(6));
            range = List.of(first, second, replacement, temporary).stream()
                    .map(point -> new ChunkPos(BlockPos.containing(point))).distinct().toList();
            for (var chunk : range) helper.getLevel().getChunkSource().addRegionTicket(RANGE, chunk, 2, chunk);
        }

        void awaitRange() {
            for (var chunk : range) {
                helper.assertTrue(helper.getLevel().isPositionEntityTicking(chunk.getWorldPosition()),
                        "等待导引测试目标区块进入实体跟踪 " + chunk);
            }
        }

        void fire() {
            a = spawn(first);
            b = spawn(second);
            var original = (BallisticProjectileType) tube.ejectRound();
            var json = cartridge(original);
            var codec = BallisticProjectileType.CODEC.codec();
            var guided = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
            json.add("seeker", JsonParser.parseString("{\"type\":\"machine_max:ideal\"}"));
            var ideal = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
            helper.assertTrue(ideal.getSeeker() == IDEAL, "理想导引头必须逐弹独立取点");
            guided.setRegistryKey(original.getRegistryKey());
            ideal.setRegistryKey(original.getRegistryKey());
            var ta = EntityTarget.of(a);
            var tb = EntityTarget.of(b);
            shoot(ideal, ta, ta.point(1));
            shoot(ideal, tb, tb.point(1));
            // 模拟向上离架后才转向地面。出膛速度与到固定点的方向夹角超过 90°。
            memory = muzzle.add(side.scale(60)).subtract(forward.scale(10));
            shoot(ideal, new PositionTarget(memory), memory);
            command = muzzle.add(forward.scale(80));
            shoot(ideal, null, command);
            shoot(guided, null, command);
            var block = BlockPos.containing(muzzle.add(forward.scale(20)).add(side.scale(7)).add(0, 4, 0));
            var level = helper.getLevel();
            var saved = level.getBlockState(block);
            try {
                level.setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
                var end = muzzle.add(Vec3.atCenterOf(block).subtract(muzzle).scale(2));
                manual = new AABB(block).clip(muzzle, end).orElseThrow();
                shoot(ideal, null, end);
            } finally {
                level.setBlockAndUpdate(block, saved);
            }
            // 已扣弹但尚未出膛。首批缺席时必须保留提交点，不能回退到武器站的指向。
            var gone = spawn(temporary);
            submission = gone.getBoundingBox().getCenter();
            shoot(ideal, EntityTarget.of(gone), submission);
            gone.discard();
            aim(null, command, false);
        }

        void launch() {
            int first = pm.count;
            step();
            if (pm.count != first + ids.length) throw new AssertionError("待发队列必须逐发出膛");
            System.arraycopy(pm.objId, first, ids, 0, ids.length);
            initialSpread = lateralSpeed(0) - lateralSpeed(1);
            if (pm.setGuidanceTarget(ids[0], 0, 0, 0)) throw new AssertionError("指令推送不能覆盖自主弹");
        }

        double lateralSpeed(int index) {
            int row = pm.findIndexByObjId(ids[index]);
            return side.x * pm.velX[row] + side.y * pm.velY[row] + side.z * pm.velZ[row];
        }

        void read() {
            spread = lateralSpeed(0) - lateralSpeed(1);
            readFrom(0);
        }

        void readSurvivors() {
            if (pm.findIndexByObjId(ids[0]) >= 0) throw new AssertionError("已销毁的首弹仍在占用槽位");
            readFrom(1);
        }

        void readFrom(int first) {
            for (int i = first; i < ids.length; i++) {
                int row = pm.findIndexByObjId(ids[i]);
                if (row < 0) throw new AssertionError("测试弹意外消失 " + i);
                points[i] = new Vec3(pm.targetX[row], pm.targetY[row], pm.targetZ[row]);
            }
        }

        void verify(int i, Vec3 expected) {
            // GameTest 的绝对坐标可达数百万格，按实际 SoA 精度逐分量精确比较。
            var stored = new Vec3((float) expected.x, (float) expected.y, (float) expected.z);
            helper.assertTrue(stored.equals(points[i]),
                    "弹 " + i + " 目标应为 " + expected + "，实际 " + points[i]);
        }

        void switchAway() {
            verify(0, a.getBoundingBox().getCenter());
            verify(1, b.getBoundingBox().getCenter());
            verify(2, memory);
            helper.assertTrue(Double.isNaN(points[3].x), "手瞄未命中时不能追踪虚构远端");
            verify(4, command);
            verify(5, manual);
            verify(6, submission);
            c = spawn(replacement);
            command = c.getBoundingBox().getCenter();
            aim(EntityTarget.of(c), command, false);
            a.setPos(a.position().add(side.scale(2)));
            b.setPos(b.position().subtract(side.scale(2)));
        }

        void removeStation() {
            verify(0, a.getBoundingBox().getCenter());
            verify(1, b.getBoundingBox().getCenter());
            helper.assertTrue(spread > initialSpread, "两个目标向两侧分开后，两弹的横向速度也应分开");
            verify(4, command);
            aim(null, muzzle.add(forward.scale(40)), false);
            c.discard();
            tube.onDestroyed();
            vehicle.onRemoveFromLevel();
            a.setPos(a.position().add(0, 2, 0));
            b.setPos(b.position().add(0, 3, 0));
        }

        void loseTarget() {
            lastA = a.getBoundingBox().getCenter();
            verify(0, lastA);
            verify(1, b.getBoundingBox().getCenter());
            verify(2, memory);
            verify(5, manual);
            a.discard();
            b.setPos(b.position().add(0, -1, 0));
        }

        void verifyLoss() {
            verify(0, lastA);
            verify(1, b.getBoundingBox().getCenter());
            b.setPos(b.position().add(0, 2, 0));
        }

        void cleanup() {
            for (int id : ids) {
                var obj = pm.getProjectile(id);
                if (obj != null) obj.destroy();
            }
        }
    }
}
