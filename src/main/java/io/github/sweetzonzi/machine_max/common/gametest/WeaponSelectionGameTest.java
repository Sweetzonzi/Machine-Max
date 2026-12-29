package io.github.sweetzonzi.machine_max.common.gametest;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroup;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.VehicleStructureChangeEvent;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * 两层武器控制架构（第一层控制组候选池 / 第二层运行期激活选择）真实服务端验收。
 *
 * <p>覆盖 K-17 炮手单组多主武器切换与炮塔随动保持、车长纯角色组跨组保态与越级、
 * 以及 M1A2 SEP 炮手双副武器默认单选与多选齐射。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WeaponSelectionGameTest {

    private static final String BATCH = "mmWeaponSelection";
    private static final AimInputSignal AIM_SAMPLE = new AimInputSignal(
            new Vec3(10, 5, -40), Vec2.ZERO, AimTargetState.Mode.WORLD);

    private WeaponSelectionGameTest() {
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 120)
    public static void k17GunnerTwoLayerSelectionAndViewKeepAlive(GameTestHelper helper) {
        VehicleData template = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("k17:k17"));
        helper.assertTrue(template != null, "K17 载具模板必须已加载");
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), template.instantiate(helper.getLevel()), PartRestoreMode.FULL_STATE);
        try {
            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            SeatSubsystem gunner = findSeatByPreset(vehicle, "k17:k17_gunner");
            WeaponControllerSubsystem autocannon = findWeapon(vehicle, "subsystem.machine_max.main_controller");
            WeaponControllerSubsystem atgm = findWeapon(vehicle, "subsystem.k17.atgm_controller");
            WeaponControllerSubsystem coax = findWeapon(vehicle, "subsystem.machine_max.coax_controller");
            helper.assertTrue(gunner != null && autocannon != null && atgm != null && coax != null,
                    "K17 必须具备炮手座、30mm 机炮、ATGM 与同轴机枪控制器");
            autocannon.onTick();
            atgm.onTick();
            coax.onTick();

            // 1. 第一层：单一战斗组，候选池按 JSON 声明序依次为 [30mm, ATGM] 和 [7.62 同轴]
            helper.assertTrue(gunner.getControlGroupSet().groups.isEmpty(),
                    "K17 炮手预设应合并为单一控制组");
            helper.assertTrue(gunner.getCandidateMainWeaponControllers().equals(List.of(autocannon, atgm)),
                    "K17 炮手主武器候选池顺序必须为 [30mm 机炮, ATGM]");
            helper.assertTrue(gunner.getCandidateSecondaryWeaponControllers().equals(List.of(coax)),
                    "K17 炮手副武器候选池应包含同轴机枪");

            // 2. 第二层默认单选首台候选：按主开火只击发 30mm，ATGM 静默
            helper.assertTrue(gunner.getActiveMainWeaponControllers().equals(List.of(autocannon)),
                    "默认必须仅单选首台主武器（30mm 机炮）");
            helper.assertTrue(gunner.getActiveSecondaryWeaponControllers().equals(List.of(coax)),
                    "默认必须单选首台副武器（同轴机枪）");

            helper.assertTrue(gunner.setAimInputSignal(AIM_SAMPLE, -1, "seat"), "炮手座应接受瞄准输入");
            var cannonRef = ActiveWeaponSelection.TargetRef.of(autocannon);
            var rates = autocannon.attr.staticAttribute.getFireRates();
            helper.assertTrue(rates.size() >= 2 && autocannon.getSelectedFireRate() == rates.getFirst(),
                    "机炮初始射速应取站内首档");
            var active = gunner.captureWeaponSelection();
            var slower = new ActiveWeaponSelection.WireSnapshot(active.slots(), List.of(),
                    java.util.Map.of(cannonRef, rates.getLast()));
            gunner.applyWeaponSelection(slower, false);
            helper.assertTrue(autocannon.getSelectedFireRate() == rates.getFirst(), "选态回放不能代替调档请求");
            gunner.applyWeaponSelection(slower, true);
            helper.assertTrue(autocannon.getSelectedFireRate() == rates.getLast(), "炮手无需扣扳机即可调低机炮射速");
            var auto = autocannon.getSelectedFireModeId();
            var single = autocannon.attr.staticAttribute.getFireModes().sequencedEntrySet().stream()
                    .filter(e -> e.getValue().fixedRate()).findFirst().orElseThrow().getKey();
            var coaxRef = ActiveWeaponSelection.TargetRef.of(coax);
            var shortBurst = coax.attr.staticAttribute.getFireModes().lastEntry().getKey();
            var change = new ActiveWeaponSelection.WireSnapshot(active.slots(), List.of(), java.util.Map.of(),
                    java.util.Map.of(cannonRef, single, coaxRef, shortBurst));
            gunner.applyWeaponSelection(change, false);
            helper.assertTrue(autocannon.getSelectedFireModeId().equals(auto), "选态回放不能切换模式");
            gunner.applyWeaponSelection(change, true);
            helper.assertTrue(autocannon.getSelectedFireModeId().equals(single)
                    && coax.getSelectedFireModeId().equals(shortBurst), "同一快照可设置两个不同武器站的模式");
            gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(active.slots(), List.of(),
                    java.util.Map.of(cannonRef, rates.getFirst())), true);
            helper.assertTrue(autocannon.getSelectedFireRate() == rates.getLast(), "固定射速模式应保留独立档");
            gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(active.slots(), List.of(),
                    java.util.Map.of(), java.util.Map.of(cannonRef, "fire_mode.test.missing")), true);
            helper.assertTrue(autocannon.getSelectedFireModeId().equals(single), "表外模式不得生效");
            gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(active.slots(), List.of(),
                    java.util.Map.of(), java.util.Map.of(cannonRef, auto)), true);
            helper.assertTrue(autocannon.getSelectedFireModeId().equals(auto)
                    && autocannon.getSelectedFireRate() == rates.getLast(), "返回全自动应恢复独立射速档");
            for (float invalid : new float[]{-1, Float.NaN, Float.POSITIVE_INFINITY, 123.456f}) {
                gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(active.slots(), List.of(),
                        java.util.Map.of(cannonRef, invalid)), true);
                helper.assertTrue(autocannon.getSelectedFireRate() == rates.getLast(), "表外射速不能覆盖选态");
            }
            gunner.setMainWeaponInputSignal(KeyInputMapping.MAIN_FIRE, 0);
            Object cannonSig = delivered(autocannon, "crew_gunner_control", SignalPins.AIM_FIRE, gunner);
            Object atgmSig = delivered(atgm, "crew_gunner_control_atgm", SignalPins.AIM_FIRE, gunner);
            helper.assertTrue(cannonSig instanceof AimInputSignal aim && aim.firing,
                    "默认态按主开火时 30mm 机炮必须收到 firing=true");
            helper.assertTrue(atgmSig == null || atgmSig == EmptySignal.INSTANCE,
                    "默认未选中的 ATGM 不得收到开火或瞄准信号");

            // 3. 左键单选切至 ATGM：ATGM 收到 firing=true，30mm 通过 view_targets 保持只瞄（firing=false）维持炮塔随动
            var selectAtgm = new ActiveWeaponSelection.WireSnapshot(
                    List.of(ActiveWeaponSelection.TargetRef.of(atgm)), false,
                    List.of(ActiveWeaponSelection.TargetRef.of(coax)), false,
                    List.of());
            gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(selectAtgm.slots(), List.of(),
                    java.util.Map.of(cannonRef, rates.getFirst())), true);
            helper.assertTrue(autocannon.getSelectedFireRate() == rates.getLast(), "只瞄机炮不能同时改档");
            gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(selectAtgm.slots(), List.of(),
                    java.util.Map.of(), java.util.Map.of(cannonRef, single)), true);
            helper.assertTrue(autocannon.getSelectedFireModeId().equals(auto), "只瞄机炮不能切换模式");
            helper.assertTrue(gunner.getActiveMainWeaponControllers().equals(List.of(atgm)),
                    "单选切换后主槽激活控制器应为 ATGM");
            Object cannonAfterSwitch = delivered(autocannon, "crew_gunner_control", SignalPins.AIM_FIRE, gunner);
            Object atgmAfterSwitch = delivered(atgm, "crew_gunner_control_atgm", SignalPins.AIM_FIRE, gunner);
            helper.assertTrue(atgmAfterSwitch instanceof AimInputSignal aim && aim.firing,
                    "切换至 ATGM 后 ATGM 必须立即收到 firing=true");
            helper.assertTrue(cannonAfterSwitch instanceof AimInputSignal aim && !aim.firing,
                    "K17 单选 ATGM 时 30mm 必须经 view_targets 维持 firing=false 的炮塔随动");

            // 4. 右键多选同时激活 30mm + ATGM，两者同时开火
            var selectBoth = new ActiveWeaponSelection.WireSnapshot(
                    List.of(ActiveWeaponSelection.TargetRef.of(autocannon), ActiveWeaponSelection.TargetRef.of(atgm)), false,
                    List.of(ActiveWeaponSelection.TargetRef.of(coax)), false,
                    List.of());
            gunner.applyWeaponSelection(selectBoth, true);
            helper.assertTrue(gunner.getActiveMainWeaponControllers().equals(List.of(autocannon, atgm)),
                    "多选后主槽应按声明序同时激活 [30mm, ATGM]");
            helper.assertTrue(gunner.getActiveWeaponControllers().equals(List.of(autocannon, atgm, coax)),
                    "全槽汇总应包含主槽多选和副槽的全部激活站");
            helper.assertTrue(delivered(autocannon, "crew_gunner_control", SignalPins.AIM_FIRE, gunner)
                            instanceof AimInputSignal cBoth && cBoth.firing
                            && delivered(atgm, "crew_gunner_control_atgm", SignalPins.AIM_FIRE, gunner)
                            instanceof AimInputSignal aBoth && aBoth.firing,
                    "多选齐射时 30mm 与 ATGM 必须同时收到 firing=true");

            // 5. 副武器右键清空进入显式空选态：立即向同轴机枪发 EmptySignal 释放操作权，且不自动回退首台
            gunner.setSecondaryWeaponInputSignal(KeyInputMapping.SECONDARY_FIRE, 0);
            helper.assertTrue(delivered(coax, "crew_gunner_secondary_control", SignalPins.AIM_FIRE, gunner)
                    instanceof AimInputSignal secOn && secOn.firing, "清空前同轴机枪应正在开火");
            var emptySecondary = new ActiveWeaponSelection.WireSnapshot(
                    List.of(ActiveWeaponSelection.TargetRef.of(autocannon)), false,
                    List.of(), true,
                    List.of());
            gunner.applyWeaponSelection(emptySecondary, true);
            helper.assertTrue(gunner.getActiveSecondaryWeaponControllers().isEmpty()
                            && gunner.isWeaponSlotExplicitEmpty(ActiveWeaponSelection.Slot.SECONDARY),
                    "显式空选副武器后不得自动回退选中同轴机枪");
            helper.assertTrue(delivered(coax, "crew_gunner_secondary_control", SignalPins.AIM_FIRE, gunner)
                    == EmptySignal.INSTANCE, "退选非 view_targets 武器必须立刻发送 EmptySignal 释放操作权");

            // 6. 越权校验：主槽传入副武器控制器与非法地址均被拒绝并回退默认首台
            var forged = new ActiveWeaponSelection.WireSnapshot(
                    List.of(ActiveWeaponSelection.TargetRef.of(coax), new ActiveWeaponSelection.TargetRef(999999, 0)), false,
                    List.of(ActiveWeaponSelection.TargetRef.of(coax)), false,
                    List.of());
            gunner.applyWeaponSelection(forged, true);
            helper.assertTrue(gunner.getActiveMainWeaponControllers().equals(List.of(autocannon)),
                    "越权目标全部被剔除且未标记显式空选时，应回退默认首台主武器");

            // 7. 主槽空选，副槽和第四槽共用同轴机枪，第三槽单独控制机炮。
            var base = gunner.getControlGroupSet().baseGroup;
            var shared = new ControlGroup(base.name, base.controlMode, base.moveTargets, base.viewTargets,
                    base.regularTargets, base.mainWeaponTargets, base.secondaryWeaponTargets,
                    base.mainWeaponTargets, base.secondaryWeaponTargets, base.priorities, base.bindings);
            gunner.setControlGroupSet(new ControlGroupSet(shared, List.of(), List.of(), -1));
            gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(
                    List.of(), true, List.of(ActiveWeaponSelection.TargetRef.of(coax)), false, List.of()), false);
            helper.assertTrue(gunner.getActiveMainWeaponControllers().isEmpty()
                            && gunner.getActiveWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_4).equals(List.of(coax))
                            && gunner.getActiveWeaponControllers().equals(List.of(coax, autocannon)),
                    "主槽空选时也要汇总其他槽，同一台站跨槽只能计一次");

            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 120)
    public static void k17CommanderRoleGroupsPreserveLayer2AndElevatePriority(GameTestHelper helper) {
        VehicleData template = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("k17:k17"));
        helper.assertTrue(template != null, "K17 载具模板必须已加载");
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), template.instantiate(helper.getLevel()), PartRestoreMode.FULL_STATE);
        try {
            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            SeatSubsystem commander = findSeatByPreset(vehicle, "k17:k17_commander");
            WeaponControllerSubsystem autocannon = findWeapon(vehicle, "subsystem.machine_max.main_controller");
            WeaponControllerSubsystem atgm = findWeapon(vehicle, "subsystem.k17.atgm_controller");
            helper.assertTrue(commander != null && autocannon != null && atgm != null,
                    "K17 车长座与火控必须存在");

            ControlGroupSet baseSet = commander.getControlGroupSet();
            helper.assertTrue(baseSet.groups.size() == 2 && baseSet.getActiveIndex() == -1,
                    "K17 车长应保留 base / 备用火控 / 车长超控 三个纯角色组");
            helper.assertTrue(commander.getCandidateMainWeaponControllers().isEmpty(),
                    "车长基础组不应授权主武器");

            // 切入备用火控（index 0）并选中 ATGM
            commander.setControlGroupSet(new ControlGroupSet(baseSet.baseGroup, baseSet.groups, baseSet.getGuiActions(), 0));
            SeatSubsystem gunner = findSeatByPreset(vehicle, "k17:k17_gunner");
            autocannon.onTick();
            var rates = autocannon.attr.staticAttribute.getFireRates();
            var cannonRef = ActiveWeaponSelection.TargetRef.of(autocannon);
            var backup = new ActiveWeaponSelection.WireSnapshot(commander.captureWeaponSelection().slots(), List.of(),
                    java.util.Map.of(cannonRef, rates.getLast()));
            commander.setAimInputSignal(AIM_SAMPLE, -1, "seat");
            commander.applyWeaponSelection(backup, true);
            helper.assertTrue(autocannon.getSelectedFireRate() == rates.getLast(), "炮手缺位时备用火控可调档");
            gunner.setAimInputSignal(AIM_SAMPLE, -1, "seat");
            gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(gunner.captureWeaponSelection().slots(),
                    List.of(), java.util.Map.of(cannonRef, rates.getFirst())), true);
            commander.applyWeaponSelection(backup, true);
            helper.assertTrue(autocannon.getSelectedFireRate() == rates.getFirst(), "备用火控不得覆盖在位炮手选档");
            commander.setControlGroupSet(new ControlGroupSet(baseSet.baseGroup, baseSet.groups, baseSet.getGuiActions(), 1));
            commander.setAimInputSignal(AIM_SAMPLE, -1, "seat");
            helper.assertTrue(autocannon.getSelectedFireRate() == rates.getFirst(), "超控接手时应继承机炮档位");
            commander.applyWeaponSelection(backup, true);
            helper.assertTrue(autocannon.getSelectedFireRate() == rates.getLast(), "车长超控获权后可以调档");
            commander.setControlGroupSet(new ControlGroupSet(baseSet.baseGroup, baseSet.groups, baseSet.getGuiActions(), 0));
            helper.assertTrue(autocannon.getSelectedFireRate() == rates.getLast(), "交还炮手后射速随站保留");
            helper.assertTrue(commander.getCandidateMainWeaponControllers().equals(List.of(autocannon, atgm)),
                    "车长备用火控应同时授权机炮与 ATGM 候选");
            commander.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(
                    List.of(ActiveWeaponSelection.TargetRef.of(atgm)), false, List.of(), false, List.of()), true);
            helper.assertTrue(commander.getActiveMainWeaponControllers().equals(List.of(atgm)),
                    "备用火控下应已选中 ATGM");

            // 切入车长超控（index 1）：第二层激活的 ATGM 应保持不变，且越级量提升至 1
            commander.setControlGroupSet(new ControlGroupSet(baseSet.baseGroup, baseSet.groups, baseSet.getGuiActions(), 1));
            helper.assertTrue(commander.getActiveMainWeaponControllers().equals(List.of(atgm)),
                    "备用火控切换至车长超控时，交集内的第二层选态（ATGM）必须保留");
            helper.assertTrue(commander.getControlGroupSet().priorityOf("crew_commander_control_atgm") == 1,
                    "车长超控下 ATGM 频道越级量必须为 1");
            commander.setAimInputSignal(AIM_SAMPLE, -1, "seat");
            commander.setMainWeaponInputSignal(KeyInputMapping.MAIN_FIRE, 0);
            SignalChannel atgmChannel = atgm.getSignalInputChannels()
                    .get(SignalPins.AIM_FIRE.slotKey("crew_commander_control_atgm"));
            helper.assertTrue(atgmChannel != null
                            && atgmChannel.get(commander) instanceof AimInputSignal aim && aim.firing
                            && atgmChannel.priorityOf(commander) == 1,
                    "车长超控发出的 ATGM 开火信号必须携带越级量 1");

            // 切回基础组（index -1）：退回无武装角色并清空信号
            commander.setControlGroupSet(new ControlGroupSet(baseSet.baseGroup, baseSet.groups, baseSet.getGuiActions(), -1));
            helper.assertTrue(commander.getActiveMainWeaponControllers().isEmpty(),
                    "切回基础组后不应保留任何激活武器");
            helper.assertTrue(delivered(atgm, "crew_commander_control_atgm", SignalPins.AIM_FIRE, commander)
                    == EmptySignal.INSTANCE, "切出武装组时旧信号必须立即释放");

            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 120)
    public static void m1a2GunnerSecondaryDefaultSingleAndMultiSelect(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("m1a2_sep:m1a2_turret"));
        helper.assertTrue(type != null, "M1A2 SEP 炮塔部件定义必须已加载");
        RegularPart turret = PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), turret);
        try {
            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            SeatSubsystem gunner = findSeatByPreset(vehicle, "m1a2_sep:m1a2_gunner");
            WeaponControllerSubsystem mainGun = findWeapon(vehicle, "subsystem.machine_max.main_controller");
            WeaponControllerSubsystem coax762 = findWeapon(vehicle, "subsystem.machine_max.coax_controller");
            WeaponControllerSubsystem csamm127 = findWeapon(vehicle, "subsystem.m1a2_sep.antimateriel_controller");
            helper.assertTrue(gunner != null && mainGun != null && coax762 != null && csamm127 != null,
                    "M1A2 炮塔必须具备炮手座、主炮、7.62 同轴机枪与 12.7 反狙击机枪控制器");
            mainGun.onTick();

            helper.assertTrue(gunner.getControlGroupSet().groups.isEmpty(),
                    "M1A2 炮手预设应合并为单一控制组");
            helper.assertTrue(gunner.getCandidateSecondaryWeaponControllers().equals(List.of(coax762, csamm127)),
                    "M1A2 炮手副武器候选池应按顺序包含 [7.62 同轴机枪, 12.7 反狙击机枪]");
            helper.assertTrue(gunner.getActiveSecondaryWeaponControllers().equals(List.of(coax762)),
                    "默认副武器应仅单选首台（7.62 同轴机枪）");

            gunner.setAimInputSignal(AIM_SAMPLE, -1, "seat");
            gunner.setSecondaryWeaponInputSignal(KeyInputMapping.SECONDARY_FIRE, 0);
            helper.assertTrue(delivered(coax762, "crew_gunner_secondary_control_coax762", SignalPins.AIM_FIRE, gunner)
                    instanceof AimInputSignal s1 && s1.firing, "默认按副开火时 7.62 同轴必须开火");
            Object csammInitial = delivered(csamm127, "crew_gunner_secondary_control_csamm", SignalPins.AIM_FIRE, gunner);
            helper.assertTrue(csammInitial == null || csammInitial == EmptySignal.INSTANCE,
                    "默认未选中的 12.7 反狙击机枪不得开火");

            // 右键多选同时启用两挺副武器齐射
            gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(
                    List.of(ActiveWeaponSelection.TargetRef.of(mainGun)), false,
                    List.of(ActiveWeaponSelection.TargetRef.of(coax762), ActiveWeaponSelection.TargetRef.of(csamm127)), false,
                    List.of()), true);
            helper.assertTrue(delivered(coax762, "crew_gunner_secondary_control_coax762", SignalPins.AIM_FIRE, gunner)
                            instanceof AimInputSignal b1 && b1.firing
                            && delivered(csamm127, "crew_gunner_secondary_control_csamm", SignalPins.AIM_FIRE, gunner)
                            instanceof AimInputSignal b2 && b2.firing,
                    "副武器多选后两挺机枪必须同时收到 firing=true");

            // 单选切至 12.7 反狙击机枪并同步切选主炮弹链：7.62 同轴立即释放，主炮弹链切至下标 1
            helper.assertTrue(mainGun.getAvailableBelts().size() >= 2, "M1A2 主炮应具备至少两种弹链（AP / HE）");
            var targetBelt = mainGun.getAvailableBelts().get(1);
            gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(
                    List.of(ActiveWeaponSelection.TargetRef.of(mainGun)), false,
                    List.of(ActiveWeaponSelection.TargetRef.of(csamm127)), false,
                    List.of(new ActiveWeaponSelection.BeltSelection(ActiveWeaponSelection.TargetRef.of(mainGun), mainGun.representative(1)))), true);
            helper.assertTrue(delivered(coax762, "crew_gunner_secondary_control_coax762", SignalPins.AIM_FIRE, gunner)
                    == EmptySignal.INSTANCE, "单选切换后退选的 7.62 同轴机枪必须立即释放");
            helper.assertTrue(delivered(csamm127, "crew_gunner_secondary_control_csamm", SignalPins.AIM_FIRE, gunner)
                    instanceof AimInputSignal s2 && s2.firing, "保留选中的 12.7 反狙击机枪应继续开火");
            vehicle.getSubsystemController().tick();
            helper.assertTrue(targetBelt.equals(mainGun.getSelectedBelt()),
                    "快照内的代表架应在本刻选弹裁决时决定主炮目标");
            gunner.applyWeaponSelection(new ActiveWeaponSelection.WireSnapshot(
                    List.of(ActiveWeaponSelection.TargetRef.of(mainGun)), false,
                    List.of(ActiveWeaponSelection.TargetRef.of(csamm127)), false,
                    List.of(new ActiveWeaponSelection.BeltSelection(ActiveWeaponSelection.TargetRef.of(mainGun),
                            coax762.representative(0)))), true);
            vehicle.getSubsystemController().tick();
            helper.assertTrue(targetBelt.equals(mainGun.getSelectedBelt()), "主炮不能选用同车同轴机枪的代表架");

            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    /** 按下与松开同刻抵达，装填在下一刻完成。单发只允许在这一刻补发一次。 */
    @GameTest(template = "part_foundation", batch = BATCH)
    public static void k17BufferedClickWaitsForChamberAndHonorsAbort(GameTestHelper helper) {
        var template = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("k17:k17"));
        var vehicle = new VehicleCore(helper.getLevel(), template.instantiate(helper.getLevel()), PartRestoreMode.FULL_STATE);
        try {
            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            var station = findWeapon(vehicle, "subsystem.machine_max.main_controller");
            var gunner = findSeatByPreset(vehicle, "k17:k17_gunner");
            station.onTick();
            var tube = station.getLaunchers().keySet().iterator().next();
            var simulation = new SubsystemController(helper.getLevel());
            simulation.addSubsystems(List.of(tube, station));
            simulation.prePhysicsTick();
            simulation.postPhysicsTick();
            var point = tube.getMuzzleWorldPosition().add(tube.getEffectiveFireDirection().scale(100));
            gunner.setAimInputSignal(new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD), -1, "seat");
            var ref = ActiveWeaponSelection.TargetRef.of(station);
            var selection = new ActiveWeaponSelection.WireSnapshot(gunner.captureWeaponSelection().slots(),
                    List.of(), java.util.Map.of(), java.util.Map.of(ref, "fire_mode.machine_max.single"));
            gunner.applyWeaponSelection(selection, true);
            helper.assertTrue(station.getSelectedFireMode().inputBuffer() == 1, "单发应允许预输入一刻");
            var round = tube.ejectRound();
            helper.assertTrue(round != null && !tube.hasRoundToFire(), "先退出模板预装的膛内弹");
            Runnable tap = () -> {
                gunner.setMainWeaponInputSignal(KeyInputMapping.MAIN_FIRE, 0);
                gunner.setMainWeaponInputSignal(KeyInputMapping.MAIN_FIRE, 1);
            };
            tap.run();
            simulation.tick();
            helper.assertTrue(station.getCommittedShotsThisTick() == 0 && tube.loadRound(round), "空膛不计发，下一刻装填");
            gunner.abortWeaponInput();
            simulation.tick();
            helper.assertTrue(station.getCommittedShotsThisTick() == 0 && tube.ejectRound() == round, "中止后装填不得击发");
            tap.run();
            simulation.tick();
            helper.assertTrue(station.getCommittedShotsThisTick() == 0 && tube.loadRound(round), "短按应保留到装填完成");
            simulation.tick();
            helper.assertTrue(station.getCommittedShotsThisTick() == 1 && !tube.hasRoundToFire(), "装填完成当刻应扣弹并击发");
            helper.assertTrue(tube.loadRound(round), "可给空膛再次装填");
            for (int i = 0; i < 5; i++) {
                simulation.tick();
                helper.assertTrue(station.getCommittedShotsThisTick() == 0, "已消费的按下不能再次击发");
            }
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    /** 同一根管按发令方的总偏角决定是否开火，主线程收回松开的宽松许可。 */
    @GameTest(template = "part_foundation", batch = BATCH)
    public static void onlyMatchingPressedChannelsMayRelaxTolerance(GameTestHelper helper) {
        VehicleData template = MMDynamicRes.TEMPLATES.get(ResourceLocation.parse("k17:k17"));
        var vehicle = new VehicleCore(helper.getLevel(), template.instantiate(helper.getLevel()), PartRestoreMode.FULL_STATE);
        try {
            vehicle.onStructureChanged(VehicleStructureChangeEvent.Reason.ATTACH);
            var wc = findWeapon(vehicle, "subsystem.machine_max.main_controller");
            var sender = findSeatByPreset(vehicle, "k17:k17_gunner");
            wc.onTick();
            var barrel = wc.getLaunchers().entrySet().iterator().next();
            var launcher = barrel.getKey();
            var simulation = new SubsystemController(helper.getLevel());
            simulation.addSubsystems(List.of(launcher, wc));
            simulation.prePhysicsTick();
            simulation.postPhysicsTick();
            Vec3 f = launcher.getEffectiveFireDirection();
            Vec3 side = f.cross(new Vec3(0, 1, 0)).normalize();
            Vec3 muzzle = launcher.getMuzzleWorldPosition();
            Vec3 p = muzzle.add(f.scale(100)).add(side.scale(100 * Math.tan(Math.toRadians(4))));
            var source = new AimInputSignal.Origin(1, null, null, true, false);
            var precise = new AimInputSignal(p, Vec2.ZERO, AimTargetState.Mode.WORLD, true, 0, null, source, muzzle, 1f);
            var suppress = new AimInputSignal(p, Vec2.ZERO, AimTargetState.Mode.WORLD, true, 0, null, source, muzzle, 6f);
            var channels = wc.attr.staticAttribute.getControlInputs();
            var first = wc.getSignalChannel(channels.getFirst(), SignalPins.AIM_FIRE);
            var second = wc.getSignalChannel(channels.getLast(), SignalPins.AIM_FIRE);
            first.put(sender, precise);
            second.put(sender, suppress);
            simulation.tick();
            helper.assertTrue(launcher.getSignalValueFrom(barrel.getValue(), SignalPins.FIRE_COMMAND, wc).firing(),
                    "4 度偏角在压制许可内");
            // 刻间把宿主的输入槽暂时置为只瞄，物理步只能使用主线程已经发布的指向。
            var committed = launcher.getSignalValueFrom(barrel.getValue(), SignalPins.FIRE_COMMAND, wc);
            first.put(sender, precise.viewOnly());
            for (int i = 0; i < 5; i++) {
                simulation.prePhysicsTick();
                simulation.postPhysicsTick();
                helper.assertTrue(p.equals(wc.getExecutionTarget())
                                && launcher.getSignalValueFrom(barrel.getValue(), SignalPins.FIRE_COMMAND, wc) == committed,
                        "物理步不得因宿主中间值撤销跟瞄或覆盖主线程的发射请求");
            }
            first.put(sender, precise);
            second.put(sender, suppress.withFiring(false));
            simulation.tick();
            helper.assertTrue(!launcher.getSignalValueFrom(barrel.getValue(), SignalPins.FIRE_COMMAND, wc).firing(),
                    "压制扳机释放后只剩精确请求");
            second.put(sender, new AimInputSignal(p.add(1, 0, 0), Vec2.ZERO, AimTargetState.Mode.WORLD, true, 0,
                    null, source, muzzle, 180f));
            simulation.tick();
            helper.assertTrue(!launcher.getSignalValueFrom(barrel.getValue(), SignalPins.FIRE_COMMAND, wc).firing()
                    && p.equals(launcher.getSignalValueFrom(barrel.getValue(), SignalPins.FIRE_COMMAND, wc).aimPoint()),
                    "异目标许可不能拼接，无限速时应继续指向期望点");
            first.put(sender, precise.viewOnly());
            simulation.tick();
            helper.assertTrue(!launcher.getSignalValueFrom(barrel.getValue(), SignalPins.FIRE_COMMAND, wc).firing(),
                    "只瞄路线不能提供扳机");
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    @Nullable
    private static SeatSubsystem findSeatByPreset(VehicleCore vehicle, String presetId) {
        ResourceLocation target = ResourceLocation.parse(presetId);
        for (SeatSubsystem seat : vehicle.getAllSeats()) {
            if (target.equals(seat.getAttr().getControlGroupPresetRl())) return seat;
        }
        return null;
    }

    @Nullable
    private static WeaponControllerSubsystem findWeapon(VehicleCore vehicle, String name) {
        for (AbstractSubsystem sub : vehicle.subSystemController.getAllSubsystems()) {
            if (sub instanceof WeaponControllerSubsystem wc && name.equals(sub.getName())) return wc;
        }
        return null;
    }

    @Nullable
    private static Object delivered(ISignalReceiver receiver, String channel, SignalPin<?> pin, ISignalSender sender) {
        SignalChannel slot = receiver.getSignalInputChannels().get(pin.slotKey(channel));
        return slot == null ? null : slot.get(sender);
    }
}
