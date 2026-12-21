package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonParser;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicAiSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * 追击制导接入驾驶环后的 GameTest：目标在交战门外时自己给油门，进到停车带内收手，目标再跑出去重新起步。
 *
 * <p>判据只看 {@code autopilot_move} 这一格信号，不看车有没有真的开出去。从这一格到发动机、变速箱、
 * 轮端的链条由 {@code AutopilotDriveInputGameTest} 与实机验收固定，这里要钉的是“AI 什么时候写这一格”。
 * 夹具因此不需要整车：一台车控加一台 AI 就够，车控只提供控制点、车头方向与转向包络。</p>
 *
 * <p>目标放在斜上方而不是正前方：正前方几十格在测试场地里没有保证通畅的视线，往高处走只要离开台面
 * 就没有遮挡。水平距离才是追击判据，高度差不参与驾驶。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class BasicAiPursuitGameTest {

    private static final String BATCH = "mmAiPursuit";
    private static final String TEMPLATE = "part_foundation";
    /** 夹具型号：扫描 48、交战 32，并写了驾驶块——这三项一起决定本用例有没有可断言的作战半径。 */
    private static final ResourceLocation MODEL = ResourceLocation.parse("machine_max_test:basic_ai_pursuit_probe");
    private static final String AI_NAME = "subsystem.machine_max.pursuit_probe";
    /** 门外目标：水平 36 格、抬高 20 格；3D 距离 41.2，在扫描半径内、交战门外。 */
    private static final Vec3 OUTSIDE = new Vec3(36.0, 20.0, 0.0);
    /** 带内目标：水平 20 格，落在交战门 32 的里侧，已经在停车点以内。 */
    private static final Vec3 INSIDE = new Vec3(20.0, 20.0, 0.0);
    private static final int TIMEOUT = 100;

    private BasicAiPursuitGameTest() {
    }

    /**
     * 在服务端主线程验证追击的两档迟滞：门外给油门、带内收手、再出门重新起步。
     *
     * @param helper 测试场地和断言助手
     */
    @GameTest(template = TEMPLATE, batch = BATCH, timeoutTicks = TIMEOUT)
    public static void pursuesTargetOutsideEngageRangeAndStopsInside(GameTestHelper helper) {
        registerModel();
        RegularPart chassis = createChassis(helper);
        if (chassis == null) {
            clearModel();
            return;
        }
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), chassis);
        CarControllerSubsystem controller = findCarController(chassis);
        helper.assertTrue(controller != null, "夹具车架应装有车控");
        if (controller == null) {
            vehicle.onRemoveFromLevel();
            clearModel();
            return;
        }
        BasicAiSubsystem ai = new BasicAiSubsystem(chassis.rootSubPart, AI_NAME,
                new BasicAiSubsystemAttr(MODEL, Map.of()));
        chassis.rootSubPart.installSubsystem(AI_NAME, ai);
        // 夹具只用来取位姿与包络：落地过程会攒下纵向速度，让收尾判据变成“车还在动”。
        chassis.rootSubPart.setLinearVelocity(Vector3f.ZERO);
        chassis.rootSubPart.setAngularVelocity(Vector3f.ZERO);
        Vec3 origin = new Vec3(chassis.rootSubPart.getPosition().x, chassis.rootSubPart.getPosition().y,
                chassis.rootSubPart.getPosition().z);
        Mob target = null;
        try {
            target = addTarget(helper, origin.add(OUTSIDE));
            ai.onTick();
            MoveInputSignal command = driveCommand(controller, ai);
            helper.assertTrue(command != null, "目标在交战门外时应接管行驶并投递驾驶输入");
            if (command == null) return;
            helper.assertTrue(command.getMoveInput()[2] > 0,
                    "门外应给正油门接近目标；实际纵向格 " + command.getMoveInput()[2]);

            target.moveTo(origin.x + INSIDE.x, origin.y + INSIDE.y, origin.z + INSIDE.z, 0, 0);
            ai.onTick();
            ai.onTick();
            helper.assertTrue(driveCommand(controller, ai) == null,
                    "目标进到停车带内应收手，把输入交还车控");
            helper.assertTrue(ai.autopilotRoute() == null, "收尾以后不应再留着追击参考");

            target.moveTo(origin.x + OUTSIDE.x, origin.y + OUTSIDE.y, origin.z + OUTSIDE.z, 0, 0);
            ai.onTick();
            command = driveCommand(controller, ai);
            helper.assertTrue(command != null && command.getMoveInput()[2] > 0,
                    "目标再跑出交战门时应重新起步");
            helper.succeed();
        } finally {
            discard(target);
            vehicle.onRemoveFromLevel();
            clearModel();
        }
    }

    /**
     * 按内容 id 造一台夹具车架。
     *
     * @param helper 测试助手
     * @return 车架零件；内容缺失时为 {@code null}，调用方负责清理
     */
    @Nullable
    private static RegularPart createChassis(GameTestHelper helper) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "ae86_chassis");
        var type = PartDefinitions.regular(false).get(id);
        if (type == null) {
            helper.fail("缺少夹具零件 " + id);
            return null;
        }
        return PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
    }

    /**
     * 注册本用例的探针型号：扫描 48、交战 32，并写出驾驶块。
     *
     * <p>写驾驶块是这一批的准入：型号没有它时 {@code BasicAiSubsystem} 连车控都不解析，
     * 用例就什么也断言不到。</p>
     */
    private static void registerModel() {
        AbstractSubsystemStaticAttr staticAttr = AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\":\"machine_max:basic_ai\","
                        + "\"observe\":{\"scan_range\":48,\"scan_interval_ticks\":5},"
                        + "\"decide\":{\"engage_range\":32},"
                        + "\"drive\":{\"chase_speed\":8}}")).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(MODEL, staticAttr);
    }

    /** 移除探针型号，避免影响其它批次。 */
    private static void clearModel() {
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(MODEL);
    }

    /**
     * 在全部子零件里按类型找车控。
     *
     * @param part 夹具零件
     * @return 车控；没有时为 {@code null}
     */
    @Nullable
    private static CarControllerSubsystem findCarController(RegularPart part) {
        for (var subPart : part.subParts.values()) {
            for (var candidate : subPart.ownSubsystems()) {
                if (candidate instanceof CarControllerSubsystem car) return car;
            }
        }
        return null;
    }

    /**
     * 在世界里放一个不会动、不会掉的目标。
     *
     * @param helper 测试助手
     * @param position 目标位置
     * @return 已加入世界的目标
     */
    private static Mob addTarget(GameTestHelper helper, Vec3 position) {
        Mob mob = EntityType.HUSK.create(helper.getLevel());
        helper.assertTrue(mob != null, "测试目标应能创建");
        if (mob == null) throw new IllegalStateException("缺少测试目标");
        mob.moveTo(position.x, position.y, position.z, 0, 0);
        mob.setNoAi(true);
        mob.setNoGravity(true);
        helper.assertTrue(helper.getLevel().addFreshEntity(mob), "测试目标应成功加入测试世界");
        return mob;
    }

    /**
     * 按发送者读取车控自动驾驶频道上的驾驶输入。
     *
     * @param controller 车控
     * @param ai 发送者
     * @return 驾驶输入；槽位为空或写的是空信号时为 {@code null}
     */
    @Nullable
    private static MoveInputSignal driveCommand(ISignalReceiver controller, ISignalSender ai) {
        SignalChannel slot = controller.getSignalInputChannels().get(CarControllerSubsystem.AUTOPILOT_MOVE);
        Object signal = slot == null ? null : slot.get(ai);
        return signal instanceof MoveInputSignal command ? command : null;
    }

    /**
     * 丢弃一个可能没造出来的实体。
     *
     * @param entity 目标；{@code null} 表示这一条没造出来
     */
    private static void discard(@Nullable Entity entity) {
        if (entity != null) entity.discard();
    }
}
