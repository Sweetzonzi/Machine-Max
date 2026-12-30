package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleAssemblySyncPayload;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.Map;

/** 验证服务端的部件归属、实车恢复、焊接顺序与跟踪快照，测试载具仅登记结构。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class HitDecalGameTest {
    private HitDecalGameTest() {}

    /** 主线程构造本子件上的零伤害挡停记录。
     * @param x 刚体局部横坐标，格
     * @return 30 毫米挡停痕迹
     */
    private static HitDecal.Pose blocked(int x) {
        return HitDecal.Contact.freeze(new Vec3(x, 0, 0), new Vec3(0, 0, 1), new Vec3(0, 0, -1))
                .resolve(30, PenetrationResult.BLOCKED);
    }

    /**
     * 移动多子件部件时，每个接收弹痕的子件都要保留自己的刚体位姿和插值起点。
     * @param helper 服务端测试上下文。
     */
    @GameTest(template = "part_foundation", batch = "mmHitDecal", timeoutTicks = 100)
    public static void independentDecalReceiversFollowPartTransform(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("mtlb:mtlb"));
        var part = PartFactory.createRegular(type, "default", helper.getLevel());
        try {
            var left = part.subParts.get("sub_part.mtlb.left_sprocket");
            var right = part.subParts.get("sub_part.mtlb.right_sprocket");
            var hit = blocked(0);
            left.addHitDecal(hit);
            var pose = part.rootSubPart.body.getTransform(null);
            var origin = pose.getTranslation().clone();
            float separation = left.body.getPhysicsLocation(null).distance(right.body.getPhysicsLocation(null));
            helper.assertTrue(separation > 1f, "测试载具的左右主动轮必须分开");
            for (int offset : new int[]{2, 0}) {
                pose.setTranslation(origin.add(0, 0, offset));
                part.setTransform(pose);
                var a = PhysicsBodyExtensionKt.stateOf(left.body).getTransform();
                var b = PhysicsBodyExtensionKt.stateOf(right.body).getTransform();
                helper.assertTrue(Math.abs(a.getTranslation().distance(b.getTranslation()) - separation) < .001f,
                        "移动部件时两个主动轮的贴花参考系必须保持间距");
                helper.assertTrue(left.getHitDecals().equals(List.of(hit)) && right.getHitDecals().isEmpty(), "往返平移不改写局部命中");
            }
        } finally {
            part.discardUnattached();
        }
        helper.succeed();
    }

    /**
     * 物理线程直接命中远离原点的旋转刚体，在主线程结算前移动宿主，验证记录以接触时刻为准。
     * @param helper 服务端测试上下文
     */
    @GameTest(template = "part_foundation", batch = "mmHitDecal", timeoutTicks = 100)
    public static void directContactFreezesBodyFrame(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = MMDynamicRes.SERVER_PROJECTILE_TYPES.values().stream()
                .filter(BallisticProjectileType.class::isInstance).map(BallisticProjectileType.class::cast)
                .min(java.util.Comparator.comparingDouble(BallisticProjectileType::getCaliber)).orElseThrow();
        var definition = PartDefinitions.regular(false).values().stream()
                .filter(d -> d.variants.values().stream().allMatch(v -> v.subParts.size() == 1
                        && !v.subParts.values().iterator().next().hitBoxes.isEmpty()))
                .min(java.util.Comparator.comparing(d -> d.getRegistryKey().toString())).orElseThrow();
        var part = PartFactory.createRegular(definition, definition.variants.keySet().iterator().next(), level);
        var vehicle = new VehicleCore(level, part);
        helper.assertTrue(ObjectManager.registerVehicle(vehicle), "直接命中用例应登记载具与子件");
        var host = part.rootSubPart;
        var box = host.hitBoxes.values().iterator().next();
        var posted = host.getPhysicsLevel().submitImmediateTaskFuture(PPhase.PRE, () -> {
            var center = new Vec3d(2000000.125, 135, -3000000.375);
            host.body.setPhysicsLocationDp(center);
            host.body.setPhysicsRotation(new Quaternion().fromAngleNormalAxis((float) (Math.PI / 2), Vector3f.UNIT_Y));
            var point = new Vec3(center.x - .5, center.y + .125, center.z - .25);
            var shot = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(10, 0, 0), null);
            shot.onPartHit(host, new Vec3(10, 0, 0), point, new Vec3(-1, 0, 0), box);
            host.body.setPhysicsLocationDp(new Vec3d(20, 30, 40));
            host.body.setPhysicsRotation(new Quaternion());
            return null;
        });
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(posted.isDone(), "等待物理步命中"))
                .thenExecute(() -> {
                    try {
                        posted.join();
                        host.postTick();
                        helper.assertTrue(host.getHitDecals().size() == 1, "一次获准的直接命中应产生一条记录");
                        var hit = (HitDecal.Pose) host.getHitDecals().getFirst();
                        helper.assertTrue(hit.pointLocal().equals(new Vec3(.25, .125, -.5))
                                        && hit.incomingLocal().distanceTo(new Vec3(0, 0, 1)) < .0001,
                                "接触时刻应以双精度扣除质心，再按刚体逆旋转转换位置与入射方向");
                    } finally {
                        ObjectManager.removeVehicle(vehicle, false);
                    }
                }).thenSucceed();
    }

    /**
     * 主线程模拟投射物晚于子件命中登记，同一弹丸的多个接触按各自位置回填。
     * @param helper 服务端测试上下文
     */
    @GameTest(template = "part_foundation", batch = "mmHitDecal", timeoutTicks = 100)
    public static void pendingHitsFollowQueueOrder(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = MMDynamicRes.SERVER_PROJECTILE_TYPES.values().stream()
                .filter(BallisticProjectileType.class::isInstance).map(BallisticProjectileType.class::cast)
                .findFirst().orElseThrow();
        var shot = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(0, 0, 1), null);
        var definition = PartDefinitions.regular(false).values().iterator().next();
        var part = PartFactory.createRegular(definition, definition.variants.keySet().iterator().next(), level);
        try {
            var host = part.rootSubPart;
            var contact = HitDecal.Contact.freeze(Vec3.ZERO, new Vec3(0, 0, 1), new Vec3(0, 0, -1));
            var pending = new HitDecal.Pending(shot.getId(), contact, PenetrationResult.PENETRATED);
            var ready = blocked(2);
            host.syncHitDecals(List.of(pending, pending, ready, pending));
            host.removeHitDecals(1);
            helper.assertTrue(host.resolvePendingHitDecals(), "弹种待定时应保留队列位置");
            ObjectManager.addDestroyableObject(shot);
            var expected = contact.resolve(shot.getCaliber(), PenetrationResult.PENETRATED);
            helper.assertTrue(!host.resolvePendingHitDecals() && host.getHitDecals().equals(List.of(expected, ready, expected)),
                    "只回填尚存接触，中间的记录保持位置，修掉的记录不能复现");
            host.addHitDecal(pending);
            host.syncHitDecals(List.of(ready));
            helper.assertTrue(!host.resolvePendingHitDecals() && host.getHitDecals().equals(List.of(ready)),
                    "快照覆盖后迟到弹种不能生成弹痕");
            host.addHitDecal(pending);
            for (int i = 0; i < HitDecal.LIMIT; i++) host.addHitDecal(ready);
            helper.assertTrue(!host.resolvePendingHitDecals() && host.getHitDecals().stream().allMatch(hit -> hit == ready),
                    "等待项也须参与队首淘汰");
        } finally {
            ObjectManager.removeDestroyableObject(shot);
            part.discardUnattached();
        }
        helper.succeed();
    }

    /**
     * 主线程按真实内容定义取一个多子件部件。满耐久外观清理与部分修复均只影响自己的耐久池。
     * @param helper 服务端测试上下文。
     */
    @GameTest(template = "part_foundation", batch = "mmHitDecal", timeoutTicks = 100)
    public static void partDecalsAcrossSaveAndRepair(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = PartDefinitions.regular(false).values().stream()
                .filter(t -> t.variants.values().stream().anyMatch(v -> v.subParts.size() > 1))
                .min(java.util.Comparator.comparing(t -> t.getRegistryKey().toString())).orElseThrow();
        var variant = type.variants.entrySet().stream().filter(v -> v.getValue().subParts.size() > 1)
                .map(java.util.Map.Entry::getKey).sorted().findFirst().orElseThrow();
        var part = PartFactory.createRegular(type, variant, level);
        var vehicle = new VehicleCore(level, part);
        helper.assertTrue(ObjectManager.registerVehicle(vehicle), "弹痕用例载具必须成功登记");
        try {
            var root = part.rootSubPart;
            var other = part.subParts.values().stream().filter(s -> s != root).findFirst().orElseThrow();
            var first = blocked(1);
            var second = blocked(2);
            var third = blocked(3);
            other.addHitDecal(first);
            root.addHitDecal(second);
            root.addHitDecal(third);
            root.addHitDecal(second);
            var saved = part.save();
            helper.assertTrue(saved.hitDecals.equals(Map.of(other.name, List.of(first), root.name, List.of(second, third, second))),
                    "相同位置的两次合法命中各占一项，子件独立保序");
            for (var mode : PartRestoreMode.values()) {
                var copy = PartFactory.restoreRegular(saved, level, mode);
                try {
                    helper.assertTrue(copy.getHitDecals().equals(mode == PartRestoreMode.FULL_STATE
                            ? saved.hitDecals : Map.of()), "完整恢复保留记录，骨架必须无痕");
                } finally {
                    copy.discardUnattached();
                }
            }
            int id = root.getId();
            VehicleAssemblySyncPayload.collectChanges(vehicle);
            part.polish(root);
            var joined = VehicleAssemblySyncPayload.snapshot(vehicle);
            var delta = VehicleAssemblySyncPayload.collectChanges(vehicle);
            helper.assertTrue(joined.decals().get(id).equals(List.of(third, second))
                            && joined.decals().get(other.getId()).equals(List.of(first)),
                    "挂入快照按受修子件独立维护，优先清理受修队首");
            helper.assertTrue(delta.cleared().equals(Map.of(id, 1)), "纯打磨必须同步，挂入不能消费维修增量");
            helper.assertTrue(VehicleAssemblySyncPayload.collectChanges(vehicle).cleared().isEmpty(), "清理增量只发一次");
            helper.assertTrue(saved.hitDecals.get(root.name).size() == 3, "维修不能改写已采集的快照");
            root.addHitDecal(blocked(4));
            root.setDurability(root.getMaxDurability() * .8f);
            part.polish(root);
            root.repair(0, 1, 1);
            helper.assertTrue(root.getHitDecals().size() == 3 && other.getHitDecals().size() == 1, "未实际恢复结构耐久不能清理弹痕");
            root.repair(root.getMaxDurability() * .05f, 0, 0);
            helper.assertTrue(root.getHitDecals().size() == 2 && other.getHitDecals().size() == 1, "一次结构修复只清最早一条");
            part.setMaterialProgress(Integer.MAX_VALUE);
            part.setAssemblingProgress(1);
            root.repair(root.getMaxDurability(), 0, 0);
            helper.assertTrue(!part.hasHitDecals(root) && part.hasHitDecals(other) != type.shareDurability,
                    "修满后按耐久池清空，保留独立子件痕迹");
            part.polish(other);
            helper.assertTrue(VehicleAssemblySyncPayload.snapshot(vehicle).decals().get(id).isEmpty(),
                    "空表挂入必须能清空残留");
            other.addHitDecal(first);
            for (int i = 0; i < 65; i++) root.addHitDecal(blocked(i));
            helper.assertTrue(root.getHitDecals().size() == 64 && root.getHitDecals().getFirst().equals(blocked(1))
                    && root.getHitDecals().getLast().equals(blocked(64)) && other.getHitDecals().equals(List.of(first)),
                    "第 65 条只淘汰本子件最早的接触");
            root.removeHitDecals(HitDecal.LIMIT);
            part.polish(root);
            helper.assertTrue(other.getHitDecals().isEmpty() == type.shareDurability, "空目标仅在共享池下清理其他子件");
            helper.succeed();
        } finally {
            ObjectManager.removeVehicle(vehicle, false);
        }
    }
}
