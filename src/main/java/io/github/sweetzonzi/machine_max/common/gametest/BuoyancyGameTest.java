package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OCube;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import cn.solarmoon.spark_core.animation.model.origin.OUVUnion;
import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** 真实 Spark 流体索引、MoLang、Bullet 施力与整车静浮契约。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BuoyancyGameTest {
    /** 整车按正常服务端生命周期进出，在静水中自由升沉。 */
    @GameTest(template = "part_foundation", batch = "mmBuoyancyFloat", timeoutTicks = 420)
    public static void cargoFindsWaterlineAndDropsAfterDrain(GameTestHelper helper) {
        var level = helper.getLevel();
        BlockPos p = helper.absolutePos(new BlockPos(2, 2, 2));
        for (int x = 0; x <= 4; x++) for (int z = 0; z <= 4; z++) {
            helper.setBlock(x, 1, z, Blocks.STONE);
            helper.setBlock(x, 2, z, x == 0 || x == 4 || z == 0 || z == 4 ? Blocks.STONE : Blocks.WATER);
        }
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:container_16x16x8"));
        var part = PartFactory.createRegular(type, "default", level);
        var sub = part.rootSubPart;
        part.setTransform(new Transform().setTranslation(new Vector3f(p.getX() + 0.5f, p.getY() + 1.2f, p.getZ() + 0.5f)));
        var vehicle = new VehicleCore(level, part);
        helper.assertTrue(ObjectManager.addVehicle(vehicle), "货箱应成功登记");
        var ready = new CompletableFuture<Boolean>();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(ObjectManager.isVehicleActive(vehicle)
                        && !vehicle.isWaitingForTerrain(), "等待货箱入世及地形就绪"))
                .thenExecute(() -> sub.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                    var body = sub.body;
                    body.setPhysicsLocationDp(new Vec3d(p.getX() + 0.5, p.getY() + 1.2, p.getZ() + 0.5));
                    body.setLinearFactor(Vector3f.UNIT_Y);
                    body.setAngularFactor(Vector3f.ZERO);
                    body.setLinearVelocity(Vector3f.ZERO);
                    body.setAngularVelocity(Vector3f.ZERO);
                    ready.complete(true);
                    return null;
                }))
                .thenWaitUntil(() -> helper.assertTrue(ready.isDone(), "等待货箱进入水池"))
                .thenIdle(120)
                .thenExecute(() -> {
                    double draft = p.getY() + 0.875 - (sub.getPosition().y - 0.25);
                    double expected = sub.attr.mass / 1000d;
                    if (Math.abs(draft - expected) > 0.01) {
                        ObjectManager.removeVehicle(vehicle, false);
                        helper.fail("货箱吃水与排水质量不符，实测 " + draft + " m，期望 " + expected + " m");
                    }
                    for (int x = 1; x <= 3; x++) for (int z = 1; z <= 3; z++) helper.setBlock(x, 2, z, Blocks.AIR);
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(sub.getPosition().y < p.getY() + 0.6, "排干水池后货箱应落至池底");
                    } finally {
                        ObjectManager.removeVehicle(vehicle, false);
                    }
                }).thenSucceed();
    }

    private static OBone chamber(String name, double left, double width) {
        var cube = new OCube(new Vec3(left, -0.25, -0.5), new Vec3(width, 0.5, 1),
                Vec3.ZERO, Vec3.ZERO, 0, new OUVUnion(new Vec2(0, 0), null), false, 16, 16);
        return new OBone(name, null, Vec3.ZERO, Vec3.ZERO, new LinkedHashMap<>(), List.of(cube), null);
    }

    /** 整箱与左右分舱两种排水方式互斥。整箱 81 点同时覆盖满批和不足一批的查询。 */
    private static RegularPart makeFloat(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = RegularPartType.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"variants":{"model":"machine_max:gametest_buoyancy.geo","sub_parts":{
                  "mass":25,
                  "hit_boxes":{"Shape":{"type":"box","material":"machine_max:structural_steel","condition":"false"}},
                  "buoyancy_boxes":{
                    "Shape":{"condition":"local.get('sealed')","min_samples":81,"linear_damping":0},
                    "Left":{"condition":"local.get('left')","min_samples":2},
                    "Right":{"condition":"local.get('right')","linear_damping":[3,2,0.5]}
                  },
                  "hydro_priority":7
                }}}
                """)).getOrThrow();
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        RegularPartType copy;
        try {
            RegularPartType.STREAM_CODEC.encode(buffer, type);
            copy = RegularPartType.STREAM_CODEC.decode(buffer);
        } finally {
            buffer.release();
        }
        copy.setRegistryKey(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "gametest_buoyancy"));
        var previous = PartDefinitions.all(false);
        var candidates = new LinkedHashMap<>(previous);
        candidates.put(copy.getRegistryKey(), copy);
        try {
            var invalid = PartDefinitions.validateAndPublish(false, candidates);
            helper.assertTrue(invalid.isEmpty(), "测试浮箱定义校验失败 " + invalid);
            return PartFactory.createRegular(copy, "default", level);
        } finally {
            PartDefinitions.validateAndPublish(false, previous);
        }
    }

    @GameTest(template = "part_foundation", batch = "mmBuoyancy", timeoutTicks = 240)
    public static void independentGateAndWetTorque(GameTestHelper helper) {
        var level = helper.getLevel();
        var key = new ModelIndex("part", ResourceLocation.parse("machine_max:gametest_buoyancy.geo"));
        var bones = new LinkedHashMap<String, OBone>();
        bones.put("Shape", chamber("Shape", -0.5, 1));
        bones.put("Left", chamber("Left", -0.5, 0.5));
        bones.put("Right", chamber("Right", 0, 0.5));
        var model = new OModel(16, 16, bones);
        helper.assertTrue(OModel.getORIGINS().putIfAbsent(key, model) == null, "测试模型名冲突");
        RegularPart part;
        try {
            part = makeFloat(helper);
        } finally {
            OModel.getORIGINS().remove(key, model);
        }
        var sub = part.rootSubPart;
        helper.assertTrue(sub.attr.hydroPriority == 7 && sub.attr.getBuoyancyGeometry().pointCount() == 81 + 2 + 4,
                "浮力采样下限和气动优先级应通过变体网络往返");
        helper.assertTrue(sub.attr.buoyancyBoxes.get("Right").linearDamping().equals(new Vec3(3, 2, 0.5)),
                "三轴阻尼应通过变体网络往返");
        var pos = helper.absolutePos(new BlockPos(2, 2, 2));
        helper.setBlock(2, 1, 2, Blocks.STONE);
        helper.setBlock(1, 2, 2, Blocks.STONE);
        helper.setBlock(3, 2, 2, Blocks.STONE);
        helper.setBlock(2, 2, 1, Blocks.STONE);
        helper.setBlock(2, 2, 3, Blocks.STONE);
        helper.setBlock(2, 2, 2, Blocks.WATER);
        SparkLevel.scheduleChunkLoad(level, new ChunkPos(pos), pos.getY(), pos.getY(), 0, 240);
        var physics = sub.getPhysicsLevel();
        record Result(float g, float partial, float open, float side, float roll, float detached,
                      float both, float bothTorque, float right, float rightTorque) {}
        var results = new CompletableFuture<Result>();
        helper.startSequence().thenWaitUntil(() -> {
            var section = physics.getTerrainManager().getSectionByCoords(pos.getX() >> 4, pos.getZ() >> 4, pos.getY() >> 4);
            helper.assertTrue(section != null && section.getFluidIndex() != null
                    && section.getFluidIndex().hasColumn((pos.getX() & 15) + ((pos.getZ() & 15) << 4)), "等待水柱进入物理快照");
        }).thenExecute(() -> physics.submitImmediateTask(PPhase.PRE, () -> {
            var body = sub.body;
            try {
                var fluid = physics.sampleFluid(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                if (fluid == null) throw new AssertionError("水柱中心应命中液体");
                float surface = fluid.getSurfaceY();
                float g = -physics.getWorld().getGravity(null).y;
                var center = new Vec3d(pos.getX() + 0.5, surface + 0.125, pos.getZ() + 0.5);
                body.setPhysicsLocationDp(center);
                sub.attachToWorld();
                body.clearForces();
                part.signalStorage.put("sealed", 1);
                sub.prePhysicsTick();
                float partial = body.totalAppliedForce(null).y;
                body.clearForces();
                part.signalStorage.put("sealed", 0);
                sub.prePhysicsTick();
                float open = body.totalAppliedForce(null).y;
                body.clearForces();
                part.signalStorage.put("sealed", 1);
                // 中心偏到水柱的右边，仅左侧三列浸没。
                body.setPhysicsLocationDp(new Vec3d(center.x + 0.625, surface, center.z));
                sub.prePhysicsTick();
                float side = body.totalAppliedForce(null).y;
                float roll = body.totalAppliedTorque(null).z;
                body.clearForces();
                body.setPhysicsLocationDp(center);
                part.signalStorage.put("sealed", 0);
                part.signalStorage.put("left", 1);
                part.signalStorage.put("right", 1);
                sub.prePhysicsTick();
                float both = body.totalAppliedForce(null).y;
                float bothTorque = body.totalAppliedTorque(null).z;
                body.clearForces();
                part.signalStorage.put("left", 0);
                sub.prePhysicsTick();
                float right = body.totalAppliedForce(null).y;
                float rightTorque = body.totalAppliedTorque(null).z;
                body.clearForces();
                sub.detachFromWorld();
                sub.getBuoyancyHandler().prePhysicsTick();
                results.complete(new Result(g, partial, open, side, roll, body.totalAppliedForce(null).y,
                        both, bothTorque, right, rightTorque));
            } catch (Throwable ex) {
                results.completeExceptionally(ex);
            } finally {
                if (body.isInWorld()) sub.detachFromWorld();
            }
            return null;
        })).thenWaitUntil(() -> helper.assertTrue(results.isDone(), "等待物理线程结算"))
                .thenExecute(() -> {
                    try {
                        var a = results.join();
                        helper.assertTrue(a.g > 0 && Math.abs(a.partial / a.g - 125) < 0.01,
                                "中心在水面上方时下沿应排开 125 kg 水，实测 " + a.partial / a.g);
                        helper.assertTrue(a.open == 0 && a.detached == 0, "开舱与摘除刚体时浮力应为零");
                        helper.assertTrue(Math.abs(a.side / a.g - 250d / 3) < 0.01
                                && Math.abs(a.roll + a.side / 3) < 0.01, "单侧入水的支撑与力矩应匹配");
                        helper.assertTrue(Math.abs(a.both - a.partial) < 0.01 && Math.abs(a.bothTorque) < 0.01,
                                "左右舱采样数不同也应等效于整箱，力矩相消");
                        helper.assertTrue(Math.abs(2 * a.right - a.both) < 0.01
                                && Math.abs(a.rightTorque - a.right * 0.25) < 0.01, "左舱进水只保留右舱的浮力和力矩");
                    } finally {
                        part.discardUnattached();
                    }
                }).thenSucceed();
    }
}
