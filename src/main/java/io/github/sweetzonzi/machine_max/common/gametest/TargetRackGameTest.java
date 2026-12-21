package io.github.sweetzonzi.machine_max.common.gametest;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.util.MMMath;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Set;

/**
 * 靶架与靶板的倾角契约：靶架插槽 locator 自带的姿态必须原样带到装上去的靶板上。
 *
 * <p>安装时的法线对齐只认连接点定义里的 {@code direction} 这个轴向（六个方向之一），
 * 玩家能给的附加旋转也只有 90° 整数倍，因此 45° 这类倾角只能由 locator 的姿态提供。
 * 这条链路（{@code calculateExtraTransform} 之后由 {@code adjustTransform} 把目标连接点的
 * locator 姿态并进零件刚体）是全套标准靶板的基础，一旦断掉，45° 靶架上的板会立正，
 * 测出来的装甲厚度会凭空少掉一半。</p>
 *
 * <p>两个变体共用一份 geo，各自只取自己那根骨骼：用例同时钉住「另一套支架不进本变体的
 * 骨骼集」，否则两个支架会叠在同一个零件里同时渲染。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TargetRackGameTest {

    private static final String BATCH = "mmTargetRack";
    private static final String RACK = "machine_max:target_rack";
    private static final String PLATE = "machine_max:target_plate";
    private static final String SOCKET = "connector.machine_max.plate_socket";
    private static final String PLUG = "connector.machine_max.rack_socket";
    private static final String PLATE_VARIANT = "plate_30";

    private TargetRackGameTest() {
    }

    /**
     * 45° 靶架：板面法线与支架法线成 45°。
     *
     * <p>板面法线就是靶板模型局部 +Z：靶板的命中箱是一个朝 ±Z 的平板，刚体姿态决定
     * 命中时的入射角，因此这里量的角度可以直接当作装甲等效厚度的角度来源。</p>
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void tiltedRackTiltsTheMountedPlate(GameTestHelper helper) {
        assertObliquity(helper, "rack_45", "TargetRack45", 45.0);
    }

    /** 90° 靶架：板面保持竖直。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void uprightRackKeepsThePlateVertical(GameTestHelper helper) {
        assertObliquity(helper, "rack_90", "TargetRack90", 0.0);
    }

    /**
     * 把靶板挂到指定变体的靶架上，量两块板面法线的夹角。
     *
     * @param helper       用例上下文
     * @param rackVariant  靶架变体名（含倾角）
     * @param rackBone     该变体应占据的起始骨骼
     * @param expectedDeg  期望的夹角，单位度；0 表示竖直，45 表示向后仰 45°
     */
    private static void assertObliquity(GameTestHelper helper, String rackVariant, String rackBone,
                                        double expectedDeg) {
        RegularPart rack = createPart(helper, RACK, rackVariant);
        RegularPart plate = createPart(helper, PLATE, PLATE_VARIANT);
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), rack);
        try {
            helper.assertTrue(rack.subParts.size() == 1 && plate.subParts.size() == 1,
                    "靶架与靶板各只有一个子零件，实际 " + rack.subParts.size() + " / " + plate.subParts.size());
            assertBoneSet(helper, rack, rackVariant, rackBone);
            assertBoneSet(helper, plate, PLATE_VARIANT, "TargetPlate100");

            SimpleConnector socket = (SimpleConnector) connector(helper, rack, SOCKET);
            SimpleConnector plug = (SimpleConnector) connector(helper, plate, PLUG);
            socket.adjustTransform(plug, 0f);
            helper.assertTrue(vehicle.attachConnector(socket, plug, plate), "靶板必须能挂到靶架插槽上");
            helper.assertTrue(socket.getJoint() != null && socket.getJoint() == plug.getJoint(),
                    "挂上后两端应共享同一个关节");

            // 靶板与靶架的 start_bone 都在模型原点且无旋转，刚体局部坐标轴即模型坐标轴，
            // 因此局部 +Z 经刚体姿态旋转后就是各自板面的法线。
            Vector3f plateNormal = normalOf(plate);
            Vector3f rackNormal = normalOf(rack);
            double dot = Math.max(-1.0, Math.min(1.0, plateNormal.dot(rackNormal)));
            double degrees = Math.toDegrees(Math.acos(dot));
            MachineMax.LOGGER.info("靶架 {} 上靶板法线与靶架法线夹角 {}°（板法线 {}）",
                    rackVariant, String.format("%.2f", degrees), plateNormal);
            helper.assertTrue(Math.abs(degrees - expectedDeg) <= 1.0,
                    rackVariant + " 上靶板法线与靶架法线的夹角应为 " + expectedDeg
                            + "°，实测 " + degrees + "°（板法线 " + plateNormal + "）");
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    /** 断言变体只取自己那根骨骼及其碰撞骨骼，另一套支架的骨骼不在集合里。 */
    private static void assertBoneSet(GameTestHelper helper, RegularPart part, String variant, String startBone) {
        Set<String> bones = part.rootSubPart.attr.getBones(part.variant).keySet();
        helper.assertTrue(bones.contains(startBone), variant + " 的骨骼集必须包含 " + startBone + "，实际 " + bones);
        for (String bone : bones) {
            helper.assertTrue(bone.startsWith(startBone),
                    variant + " 的骨骼集不得混入 " + bone + "，实际 " + bones);
        }
    }

    /** 子零件刚体姿态下的模型 +Z 方向。 */
    private static Vector3f normalOf(RegularPart part) {
        Quaternion rotation = part.rootSubPart.body.getPhysicsRotation(null);
        return MMMath.localVectorToWorldVector(new Vector3f(0f, 0f, 1f), rotation);
    }

    private static RegularPart createPart(GameTestHelper helper, String id, String variant) {
        RegularPartType type = PartDefinitions.regular(false).get(ResourceLocation.parse(id));
        helper.assertTrue(type != null, id + " 的部件定义必须已加载");
        helper.assertTrue(type.getVariants().containsKey(variant), id + " 必须有变体 " + variant);
        return PartFactory.createRegular(type, variant, helper.getLevel());
    }

    private static AbstractConnector connector(GameTestHelper helper, RegularPart part, String name) {
        AbstractConnector found = part.findConnector(name);
        helper.assertTrue(found != null, part.name + " 里必须有连接点 " + name);
        return found;
    }
}
