package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleAssemblySyncPayload;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.List;
import java.util.UUID;

/** 验证服务端的部件归属、实车恢复、焊接顺序与跟踪快照，测试载具仅登记结构。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class HitDecalGameTest {
    private HitDecalGameTest() {}

    /** 构造本子件上的零伤害挡停记录。 */
    private static HitDecal blocked(SubPart sub) {
        return new HitDecal(UUID.randomUUID(), sub.name, Vec3.ZERO, new Vec3(0, 0, 1), 30, PenetrationResult.BLOCKED);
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
            var hit = blocked(left);
            part.addHitDecal(hit);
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
                helper.assertTrue(part.getHitDecals().equals(List.of(hit)), "往返平移不改写局部命中");
            }
        } finally {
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
            var first = blocked(other);
            var second = blocked(root);
            var third = blocked(root);
            part.addHitDecal(first);
            part.addHitDecal(second);
            part.addHitDecal(third);
            part.addHitDecal(second);
            var saved = part.save();
            helper.assertTrue(saved.hitDecals.equals(List.of(first, second, third)), "重复命中 ID 不改变顺序");
            for (var mode : PartRestoreMode.values()) {
                var copy = PartFactory.restoreRegular(saved, level, mode);
                try {
                    helper.assertTrue(copy.getHitDecals().equals(mode == PartRestoreMode.FULL_STATE
                            ? saved.hitDecals : List.of()), "完整恢复保留记录，骨架必须无痕");
                } finally {
                    copy.discardUnattached();
                }
            }
            int id = root.getId();
            VehicleAssemblySyncPayload.collectChanges(vehicle);
            part.polish(root);
            var joined = VehicleAssemblySyncPayload.snapshot(vehicle);
            var delta = VehicleAssemblySyncPayload.collectChanges(vehicle);
            helper.assertTrue(joined.decals().get(id).equals(List.of(type.shareDurability ? second : first, third)),
                    "新观察者取得打磨后的有序快照");
            helper.assertTrue(delta.cleared().get(id).equals(List.of(type.shareDurability ? first.id() : second.id())),
                    "打磨不依赖耐久变化，挂入不能消费维修增量");
            helper.assertTrue(VehicleAssemblySyncPayload.collectChanges(vehicle).cleared().isEmpty(), "清理增量只发一次");
            helper.assertTrue(saved.hitDecals.size() == 3, "维修不能改写已采集的快照");
            part.addHitDecal(blocked(root));
            root.setDurability(root.getMaxDurability() * .8f);
            part.polish(root);
            root.repair(0, 1, 1);
            helper.assertTrue(part.getHitDecals().size() == 3, "未实际恢复结构耐久不能清理弹痕");
            root.repair(root.getMaxDurability() * .05f, 0, 0);
            helper.assertTrue(part.getHitDecals().size() == 2, "一次结构修复只清最早一条");
            part.setMaterialProgress(Integer.MAX_VALUE);
            part.setAssemblingProgress(1);
            root.repair(root.getMaxDurability(), 0, 0);
            helper.assertTrue(!part.hasHitDecals(root) && part.hasHitDecals(other) != type.shareDurability,
                    "修满后按耐久池清空，保留独立子件痕迹");
            part.polish(other);
            helper.assertTrue(VehicleAssemblySyncPayload.snapshot(vehicle).decals().get(id).isEmpty(),
                    "空表挂入必须能清空残留");
            for (int i = 0; i < HitDecal.LIMIT; i++) part.addHitDecal(blocked(root));
            var oldest = part.getHitDecals().getFirst();
            var fresh = blocked(root);
            helper.assertTrue(oldest.id().equals(part.addHitDecal(fresh))
                    && part.getHitDecals().size() == HitDecal.LIMIT && part.getHitDecals().getLast().equals(fresh),
                    "满额后淘汰最早项并保留最新接触");
            helper.succeed();
        } finally {
            ObjectManager.removeVehicle(vehicle, false);
        }
    }
}
