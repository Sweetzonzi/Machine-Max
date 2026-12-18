package io.github.sweetzonzi.machine_max.client.input;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.client.assembly.VehicleAssemblyClientHelper;
import io.github.sweetzonzi.machine_max.client.render.renderer.VehicleInspectorRenderer;
import io.github.sweetzonzi.machine_max.common.mech.control.BindingAction;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlBinding;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractControllableSubsystem;
import io.github.sweetzonzi.machine_max.common.item.prop.DrillItem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleAssemblyHelper;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.external.js.hook.KeyHooks;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.network.payload.ControlGroupSetEditPayload;
import io.github.sweetzonzi.machine_max.network.payload.ControlBindingPayload;
import io.github.sweetzonzi.machine_max.network.payload.MovementInputPayload;
import io.github.sweetzonzi.machine_max.network.payload.RegularInputPayload;
import io.github.sweetzonzi.machine_max.network.payload.physics_test.PhysicsTestRePlayPayload;
import io.github.sweetzonzi.machine_max.util.MMJoystickHandler;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;
import io.github.sweetzonzi.machine_max.util.environment.EnvironmentWrapper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import com.mojang.blaze3d.platform.InputConstants;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.VehicleControlScreen;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.BasicAiRelationsScreen;
import org.lwjgl.glfw.GLFW;

import java.util.List;

import static io.github.sweetzonzi.machine_max.external.js.hook.KeyHooks.Combination.LEFT_CTRL;
import static io.github.sweetzonzi.machine_max.external.js.hook.KeyHooks.Combination.LEFT_SHIFT;

/**
 * 按键逻辑与发包
 *
 * @author 甜粽子
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
@OnlyIn(Dist.CLIENT)
public class RawInputHandler {

    private static Minecraft client;
    static byte[] moveInputCache = new byte[6];//x,y,z方向的平移和绕x,y,z轴的旋转输入
    static byte[] moveInputs = new byte[6];//x,y,z方向的平移和绕x,y,z轴的旋转输入
    static byte[] moveInputConflicts = new byte[6];//相应轴向上的输入冲突
    public static boolean freeCam = false;//自由视角是否激活
    public static boolean vehicleLightsOn = false;//灯光是否开启
    private static long lastTabPressTime = 0;
    private static final long TAB_DEBOUNCE_MS = 200;

    static int trans_x_input = 0;
    static int trans_y_input = 0;
    static int trans_z_input = 0;
    static int rot_x_input = 0;
    static int rot_y_input = 0;
    static int rot_z_input = 0;
    static int trans_x_conflict = 0;
    static int trans_y_conflict = 0;
    static int trans_z_conflict = 0;
    static int rot_x_conflict = 0;
    static int rot_y_conflict = 0;
    static int rot_z_conflict = 0;

    // 鼠标拖动绑定示范
//    static AxisHook mouseBind = AxisHook.createWith(AxisHook.AxisType.XDelta, AxisHook.AxisType.YDelta)
//            .EVENT(bind -> {  //不可空数据，遇空自动覆盖为0
//                double x = bind[0];
//                double y = bind[1];
//                System.out.println("x: " + x + " y: " + y);
//    });
    // 鼠标y轴滚轮绑定示范
//    static AxisHook mouseScrollBind = AxisHook.createWith(AxisHook.AxisType.YScroll)
//            .EVENT(bind -> {  //不可空数据，遇空自动覆盖为0
//                double y = bind[0];
//                System.out.println(" y scroll: " + y);
//    });


    /**
     * 在每个客户端tick事件后调用，处理按键逻辑。
     *
     * @param event 客户端tick事件对象
     */
    @SubscribeEvent
    public static void handleMoveInputs(ClientTickEvent.Pre event) {
        if (client == null) client = Minecraft.getInstance();
        // 内构查看：按住 O 键时激活
        VehicleInspectorRenderer.inspecting = KeyBinding.generalViewVehicleInternalKey.isDown();
        if (client.player != null &&
                ((IEntityMixin) client.player).machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat &&
                seat.owner instanceof SubPart subPart) {
            var part = subPart.part;
            int subPartId = subPart.getId();
            int subSystemIndex = subPart.subsystemIndex(seat);
            MMJoystickHandler.refreshState();

            if (!(part.assembly instanceof VehicleCore vehicle)) return;
            switch (vehicle.mode) {
                case GROUND -> {
                    boolean forward = KeyHooks.EVENT(KeyBinding.groundForwardKey).isHover();
                    boolean backWard = KeyHooks.EVENT(KeyBinding.groundBackWardKey).isHover();
                    boolean leftward = KeyHooks.EVENT(KeyBinding.groundLeftwardKey).isHover();
                    boolean rightward = KeyHooks.EVENT(KeyBinding.groundRightwardKey).isHover();

                    if (MMClientConfig.isSeparateThrottleBrake()) {
                        // 分离模式：W=油门(trans_z_input), S=刹车(trans_z_conflict)，各自独立非负
                        if (forward) {
                            if (trans_z_input < 0) trans_z_input = 0;
                            trans_z_input += MMClientConfig.getGroundFullPowerStep();
                        }
                        if (backWard) {
                            if (trans_z_conflict < 0) trans_z_conflict = 0;
                            trans_z_conflict += MMClientConfig.getGroundFullBrakeStep();
                        }
                        // 松键回零（油门走 power_off，刹车走 brake_off）
                        if (!forward)
                            trans_z_input = Math.max(0, trans_z_input - MMClientConfig.getGroundPowerOffStep());
                        if (!backWard)
                            trans_z_conflict = Math.max(0, trans_z_conflict - MMClientConfig.getGroundBrakeOffStep());
                    } else {
                        // 意图模式：W=前进意图, S=后退意图
                        // 双通道双向设计：W → input+, conflict+ ; S → input-, conflict-
                        // 向±1移动用Full*Step，向0移动用*OffStep
                        if (forward && backWard) {
                            // W+S同时：两通道各自归零
                            if (trans_z_input > 0)
                                trans_z_input = Math.max(0, trans_z_input - MMClientConfig.getGroundPowerOffStep());
                            if (trans_z_input < 0)
                                trans_z_input = Math.min(0, trans_z_input + MMClientConfig.getGroundBrakeOffStep());
                            if (trans_z_conflict > 0)
                                trans_z_conflict = Math.max(0, trans_z_conflict - MMClientConfig.getGroundBrakeOffStep());
                            if (trans_z_conflict < 0)
                                trans_z_conflict = Math.min(0, trans_z_conflict + MMClientConfig.getGroundBrakeOffStep());
                        } else {
                            if (forward) {
                                // W: input+ , conflict+  (前进意图)
                                if (trans_z_input < 0) trans_z_input = 0;
                                trans_z_input += MMClientConfig.getGroundFullPowerStep();
                                if (trans_z_conflict < 0) trans_z_conflict = 0;
                                trans_z_conflict += MMClientConfig.getGroundFullBrakeStep();
                            } else if (backWard) {
                                // S: input- , conflict-  (后退意图)
                                if (trans_z_input > 0) trans_z_input = 0;
                                trans_z_input -= MMClientConfig.getGroundFullBrakeStep();
                                if (trans_z_conflict > 0) trans_z_conflict = 0;
                                trans_z_conflict -= MMClientConfig.getGroundFullBrakeStep();
                            } else {
                                // 无输入：两通道各自回零
                                if (trans_z_input > 0)
                                    trans_z_input = Math.max(0, trans_z_input - MMClientConfig.getGroundPowerOffStep());
                                if (trans_z_input < 0)
                                    trans_z_input = Math.min(0, trans_z_input + MMClientConfig.getGroundBrakeOffStep());
                                if (trans_z_conflict > 0)
                                    trans_z_conflict = Math.max(0, trans_z_conflict - MMClientConfig.getGroundBrakeOffStep());
                                if (trans_z_conflict < 0)
                                    trans_z_conflict = Math.min(0, trans_z_conflict + MMClientConfig.getGroundBrakeOffStep());
                            }
                        }
                    }
                    // 手柄直接取用输出值
                    if (MMClientConfig.isSeparateThrottleBrake()) {
                        // 分离模式：RT=油门轴, LT=刹车轴，各自独立
                        float rt = MMJoystickHandler.getAxisState(0, GLFW.GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER);
                        float lt = MMJoystickHandler.getAxisState(0, GLFW.GLFW_GAMEPAD_AXIS_LEFT_TRIGGER);
                        if (rt > 0) {
                            trans_z_input = Math.round((rt + 1) / 2 * 100);
                        }
                        if (lt > 0) {
                            trans_z_conflict = Math.round((lt + 1) / 2 * 100);
                        }
                    } else {
                        // 意图模式：RT→input+conflict+, LT→input-conflict-，两通道同值
                        if (MMJoystickHandler.getAxisState(0, GLFW.GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER) > 0
                                || MMJoystickHandler.getAxisState(0, GLFW.GLFW_GAMEPAD_AXIS_LEFT_TRIGGER) > 0) {
                            int rtVal = Math.round((MMJoystickHandler.getAxisState(0, GLFW.GLFW_GAMEPAD_AXIS_RIGHT_TRIGGER) + 1) / 2 * 100);
                            int ltVal = Math.round((MMJoystickHandler.getAxisState(0, GLFW.GLFW_GAMEPAD_AXIS_LEFT_TRIGGER) + 1) / 2 * 100);
                            trans_z_input = rtVal - ltVal;
                            trans_z_conflict = rtVal - ltVal;
                        }
                    }
                    // 转向
                    if (leftward || rightward) {
                        if (leftward) rot_y_input += MMClientConfig.getGroundFullSteeringStep();
                        if (rightward) rot_y_input -= MMClientConfig.getGroundFullSteeringStep();
                        if (leftward && rightward) rot_y_conflict = 1;
                        else rot_y_conflict = 0;
                    } else {
                        if (rot_y_input > 0)
                            rot_y_input = Math.max(0, rot_y_input - MMClientConfig.getGroundSteeringOffStep());
                        if (rot_y_input < 0)
                            rot_y_input = Math.min(0, rot_y_input + MMClientConfig.getGroundSteeringOffStep());
                    }
                    // 手柄直接取用输出值
                    rot_y_input -= Math.round(MMJoystickHandler.getAxisState(0, GLFW.GLFW_GAMEPAD_AXIS_LEFT_X) * 100);
                }
                case SHIP -> {
                }
                case PLANE -> {
                    //TODO:键盘输入的优先级应当高于视角朝向
                }
                case MECH -> {
                }
                default -> {
                }
            }
            moveInputCache = moveInputs;
            // 限制输入范围
            trans_x_input = Math.clamp(trans_x_input, -100, 100);
            trans_y_input = Math.clamp(trans_y_input, -100, 100);
            trans_z_input = Math.clamp(trans_z_input, -100, 100);
            rot_x_input = Math.clamp(rot_x_input, -100, 100);
            rot_y_input = Math.clamp(rot_y_input, -100, 100);
            rot_z_input = Math.clamp(rot_z_input, -100, 100);
            trans_x_conflict = Math.clamp(trans_x_conflict, -100, 100);
            trans_y_conflict = Math.clamp(trans_y_conflict, -100, 100);
            trans_z_conflict = Math.clamp(trans_z_conflict, -100, 100);
            rot_x_conflict = Math.clamp(rot_x_conflict, -100, 100);
            rot_y_conflict = Math.clamp(rot_y_conflict, -100, 100);
            rot_z_conflict = Math.clamp(rot_z_conflict, -100, 100);
            // 打包数据
            moveInputs = new byte[]{
                    (byte) trans_x_input,
                    (byte) trans_y_input,
                    (byte) trans_z_input,
                    (byte) rot_x_input,
                    (byte) rot_y_input,
                    (byte) rot_z_input};
            moveInputConflicts = new byte[]{
                    (byte) trans_x_conflict,
                    (byte) trans_y_conflict,
                    (byte) trans_z_conflict,
                    (byte) rot_x_conflict,
                    (byte) rot_y_conflict,
                    (byte) rot_z_conflict};
            // 仅在输入有变化时发送数据包
            if (moveInputs != moveInputCache)
                PacketDistributor.sendToServer(new MovementInputPayload(
                        subPartId, subSystemIndex, moveInputs, moveInputConflicts));
        }
    }

    @SubscribeEvent
    public static void handleMouseInputs(ClientTickEvent.Pre event) {
        if (client == null) client = Minecraft.getInstance();
        if (client.player == null) return;
        freeCam = KeyBinding.generalFreeCamKey.isDown() && !drillConsumes(KeyBinding.generalFreeCamKey);
    }

    @SubscribeEvent
    public static void handleMouseScrollInputs(InputEvent.MouseScrollingEvent event) {
        if (client == null) client = Minecraft.getInstance();
        if (client.player == null) return;
        // 炮镜模式下取消滚轮事件，防止原版快捷栏切换
        if (CameraController.isCameraMode()) {
            event.setCanceled(true);
            return;
        }
    }

    /** 只在徒步、无界面且主手持电钻时接管组装按键。 */
    private static DrillItem activeDrill() {
        var mc = Minecraft.getInstance();
        return mc.screen == null && mc.player != null && !mc.player.isPassenger()
                && mc.player.getMainHandItem().getItem() instanceof DrillItem drill
                && SeatSubsystem.canUseItems(mc.player) ? drill : null;
    }

    /** 仅屏蔽和钻孔实际键位重叠的镜头操作，保留玩家改绑后的独立按键。 */
    private static boolean drillConsumes(KeyMapping key) {
        return activeDrill() != null && (key.getKey().equals(KeyBinding.assemblyCycleConnectorKey.getKey())
                || key.getKey().equals(KeyBinding.assemblyCycleVariantKey.getKey()));
    }

    private static boolean canUseAssemblyInput() {
        if (client == null) client = Minecraft.getInstance();
        return client.player != null && VehicleAssemblyClientHelper.getInstance().canUseAssemblyInput(client.player);
    }

    private static boolean isHoldingVehiclePlacementItem() {
        return client.player != null && (client.player.getMainHandItem().getItem()
                instanceof io.github.sweetzonzi.machine_max.common.item.prop.BaseVehicleItem
                || client.player.getOffhandItem().getItem()
                instanceof io.github.sweetzonzi.machine_max.common.item.prop.BaseVehicleItem);
    }

    private static boolean canUsePlacementRotationInput() {
        if (client == null) client = Minecraft.getInstance();
        return client.player != null && client.screen == null && SeatSubsystem.canUseItems(client.player);
    }


    @SubscribeEvent
    public static void handleNormalInputs(ClientTickEvent.Pre event) {
        if (client == null) client = Minecraft.getInstance();
        // TODO: 策略组的事件体测试区
        KeyHooks.EVENT("e")
                .with(LEFT_CTRL)
                .OnKeyTriplePress(() -> System.out.println("弹射跳伞"))
                .flush() //与上方的绑定断开
                .with(LEFT_SHIFT)
                .OnKeyTriplePress(() -> System.out.println("抛离武器挂架"))
                .flush() //与上方的绑定断开
                .with(LEFT_CTRL)
                .with(LEFT_SHIFT)
                .OnKeyTriplePress(() -> System.out.println("同时按下组合键的E键三连击情况"))
        ;
        if (client.player != null) {

        /*
          通用功能
         */

            //载具交互
            KeyHooks.EVENT(KeyBinding.generalInteractKey)
                    .OnKeyDown(() -> client.player.getData(MMAttachments.getENTITY_EYESIGHT().get()).clientInteract());

            //离开载具
            KeyHooks.EVENT(KeyBinding.generalLeaveVehicleKey)
                    .OnKeyHover(tick -> {
                        if (tick <= 10.0) {
                            PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.LEAVE_VEHICLE.getValue(), (int) tick));
                            if (client.player.getVehicle() != null || ((IEntityMixin) client.player).machine_Max$getControllingSubsystem() != null) {
                                client.player.displayClientMessage(
                                        Component.translatable(MMLanguageRegistry.MESSAGE_LEAVING_VEHICLE.tag,
                                                KeyBinding.generalLeaveVehicleKey.getTranslatedKeyMessage(),
                                                String.format("%.2f", Math.clamp(0.05 * tick, 0.0, 0.5))
                                        ), true
                                );
                            }
                        }
                    })
                    .OnKeyUp(() -> {
                        if (Minecraft.getInstance().player instanceof Player player && player.getVehicle() != null)
                            player.displayClientMessage(Component.empty(), true);
                    });

            //灯光开关
            KeyHooks.EVENT(KeyBinding.generalToggleLightKey)
                    .OnKeyDown(() -> {
                        vehicleLightsOn = !vehicleLightsOn;
                        PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.TOGGLE_LIGHT.getValue(), vehicleLightsOn ? 1 : 0));
                    });

            //发动机启停
            KeyHooks.EVENT(KeyBinding.generalToggleEngineKey)
                    .OnKeyDown(() -> PacketDistributor.sendToServer(
                            new RegularInputPayload(KeyInputMapping.TOGGLE_ENGINE.getValue(), 0)));


            EnvironmentWrapper.run(EnvironmentWrapper.Env.DEVELOPMENT, () -> {
                /*
                    物理测试快捷操作 仅开发环境可用
                    f9 - 运行上一次的命令
                    f8 - 执行 暂停/继续 播放
                */
                KeyHooks.EVENT(GLFW.GLFW_KEY_F9)
                        .OnKeyDown(() -> PacketDistributor.sendToServer(new PhysicsTestRePlayPayload(PhysicsTestRePlayPayload.CallType.run)));
                KeyHooks.EVENT(GLFW.GLFW_KEY_F8)
                        .OnKeyDown(() -> PacketDistributor.sendToServer(new PhysicsTestRePlayPayload(PhysicsTestRePlayPayload.CallType.resume)));
            });


            // TODO: 车辆信息面板按键 — 暂时禁用，Tab 键被重新分配给控制组轮换
            //KeyHooks.EVENT(KeyBinding.generalVehicleInfoKey)
            //        .OnKeyDown(() -> {
            //            long now = System.currentTimeMillis();
            //            if (now - lastTabPressTime < TAB_DEBOUNCE_MS) return;
            //            lastTabPressTime = now;
            //
            //            if (client.screen instanceof VehicleControlScreen) {
            //                client.setScreen(null);
            //            } else if (((IEntityMixin) client.player).machine_Max$getControllingSubsystem() instanceof AbstractControllableSubsystem) {
            //                client.setScreen(new VehicleControlScreen());
            //            }
            //        });

            /*
              控制组轮换 — 按下后顺次激活下一个控制组，到末尾时回到 base（-1）。
              base 控制组始终激活，不会因轮换被关闭。
             */
            KeyHooks.EVENT(KeyBinding.generalCycleControlGroupKey)
                    .OnKeyDown(() -> {
                        if (!(((IEntityMixin) client.player).machine_Max$getControllingSubsystem() instanceof AbstractControllableSubsystem sub))
                            return;
                        ControlGroupSet current = sub.getControlGroupSet();
                        if (current == null || current == ControlGroupSet.EMPTY) return;

                        int totalGroups = current.groups.size();
                        if (totalGroups == 0) return; // 无子控制组可切换

                        int currentIdx = current.getActiveIndex();
                        int nextIdx;
                        // 当前在末尾或 base（-1）时，从第一个子组开始；否则顺次 +1
                        if (currentIdx >= totalGroups - 1) {
                            nextIdx = -1; // 轮回到 base
                        } else {
                            nextIdx = currentIdx + 1;
                        }

                        // 构建更新后的 ControlGroupSet（activeIndex 变更）
                        ControlGroupSet modified = new ControlGroupSet(
                                current.baseGroup,
                                current.groups,
                                current.getGuiActions(),
                                nextIdx
                        );
                        // 立即更新本地 + 发送网络包到服务端
                        sub.setControlGroupSet(modified);
                        PacketDistributor.sendToServer(new ControlGroupSetEditPayload(
                                sub.getSubPart().getId(),
                                sub.getSubPart().subsystemIndex(sub),
                                modified
                        ));

                        // 提示当前激活的控制组
                        String activeGroupName = nextIdx >= 0
                                ? current.groups.get(nextIdx).name
                                : current.baseGroup.name;
                        client.player.displayClientMessage(
                                Component.translatable(MMLanguageRegistry.MESSAGE_CONTROL_GROUP_SWITCHED.tag,
                                        Component.translatable(activeGroupName)),
                                true
                        );
                    });

        /*
          地面载具
         */
            //离合
            KeyHooks.EVENT(KeyBinding.groundClutchKey)
                    .OnKeyDown(() -> PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.CLUTCH.getValue(), 0)))
                    .OnKeyUp(() -> PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.CLUTCH.getValue(), 1)));

            //升档
            KeyHooks.EVENT(KeyBinding.groundUpShiftKey)
                    .OnKeyDown(() -> PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.UP_SHIFT.getValue(), 0)));

            //降档
            KeyHooks.EVENT(KeyBinding.groundDownShiftKey)
                    .OnKeyDown(() -> PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.DOWN_SHIFT.getValue(), 0)));

            //按住手刹
            KeyHooks.EVENT(KeyBinding.groundHandBrakeKey)
                    .addChild(KeyHooks.EVENT( // 模仿尘埃拉力：手柄B键也会触发
                            new KeyHooks.GamePadSetting(0, KeyHooks.GamePadSetting.GType.Button, GLFW.GLFW_GAMEPAD_BUTTON_B)))
                    .OnKeyDown(() -> PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.HAND_BRAKE.getValue(), 0)))
                    .OnKeyUp(() -> PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.HAND_BRAKE.getValue(), 1)));

            //切换手刹
            KeyHooks.EVENT(KeyBinding.groundToggleHandBrakeKey)
                    .OnKeyDown(() -> PacketDistributor.sendToServer(new RegularInputPayload(KeyInputMapping.TOGGLE_HAND_BRAKE.getValue(), 0)));

        /*
          载具组装（装配选择状态为客户端本地演化，配方切换仍走服务端）
         */
            //切换部件安装角
            KeyHooks.EVENT(KeyBinding.assemblyAddAttachAngleKey)
                    .OnKeyDown(() -> {
                        if (isHoldingVehiclePlacementItem()) {
                            if (canUsePlacementRotationInput()) VehicleAssemblyHelper.getInstance().cycleVehiclePlacementYaw(true);
                        } else if (canUseAssemblyInput()) VehicleAssemblyClientHelper.getInstance().cycleAttachAngle(true);
                    });

            KeyHooks.EVENT(KeyBinding.assemblySubAttachAngleKey)
                    .OnKeyDown(() -> {
                        if (isHoldingVehiclePlacementItem()) {
                            if (canUsePlacementRotationInput()) VehicleAssemblyHelper.getInstance().cycleVehiclePlacementYaw(false);
                        } else if (canUseAssemblyInput()) VehicleAssemblyClientHelper.getInstance().cycleAttachAngle(false);
                    });

            //切换部件连接点
            KeyHooks.EVENT(KeyBinding.assemblyCycleConnectorKey) //C
                    .OnKeyDown(() -> {
                        var drill = activeDrill();
                        if (drill != null) drill.setClientSnap(drill.clientSnap().nextStep());
                        else if (canUseAssemblyInput()) VehicleAssemblyClientHelper.getInstance().cycleConnectors();
                    });

            //切换部件变体类型
            KeyHooks.EVENT(KeyBinding.assemblyCycleVariantKey)
                    .OnKeyDown(() -> {
                        var drill = activeDrill();
                        if (drill != null) drill.setClientSnap(drill.clientSnap().nextMode());
                        else if (canUseAssemblyInput()) VehicleAssemblyClientHelper.getInstance().cycleVariants();
                    });

            /*
              摄像机控制
             */
            KeyHooks.EVENT(KeyBinding.generalCycleCameraKey)
                    .OnKeyDown(() -> {
                        if (!drillConsumes(KeyBinding.generalCycleCameraKey)) CameraController.switchCamera(1);
                    });

            KeyHooks.EVENT(KeyBinding.generalTargetFollowKey)
                    .OnKeyDown(() -> {
                        if (client.screen == null && !SeatSwitchClient.isChordArmed()) {
                            CameraController.toggleTargetFollow();
                        }
                    });

            // 按当前控制组切换武器炮镜；地面模式与武器归属由 CameraController 按控制组判断
            KeyHooks.EVENT(KeyBinding.groundToggleWeaponSightKey)
                    .OnKeyDown(() -> {
                        if (client.screen == null && !SeatSwitchClient.isChordArmed()) {
                            CameraController.toggleWeaponSight();
                        }
                    });

            //换座：只按换座键切到下一个可用座位；按住换座键时按 1–9 直选该编号的座位
            SeatSwitchClient.tickChord();
            for (int number = 1; number <= 9; number++) {
                int chosen = number;
                KeyHooks.EVENT(GLFW.GLFW_KEY_0 + chosen)
                        .OnKeyDown(() -> SeatSwitchClient.chordNumber(chosen));
            }

            KeyHooks.EVENT(KeyBinding.generalCameraZoomKey)
                    .OnKeyDown(CameraController::toggleZoom);

            //连续变焦：每帧按住时调整
            if (KeyBinding.generalCameraZoomInKey.isDown()) {
                CameraController.adjustZoom(+0.02f);
            }
            if (KeyBinding.generalCameraZoomOutKey.isDown()) {
                CameraController.adjustZoom(-0.02f);
            }

            /*
              武器控制 — 标准化 RegularInputPayload 通道（与 ControlBinding 并存，AI 也能使用）
             */
            if (((IEntityMixin) client.player).machine_Max$getControllingSubsystem() instanceof AbstractControllableSubsystem) {
                // 主武器开火（hold 类型）
                KeyHooks.EVENT(KeyBinding.generalMainWeaponFireKey)
                        .OnKeyDown(() -> PacketDistributor.sendToServer(
                                new RegularInputPayload(KeyInputMapping.MAIN_FIRE.getValue(), 0)))
                        .OnKeyUp(() -> PacketDistributor.sendToServer(
                                new RegularInputPayload(KeyInputMapping.MAIN_FIRE.getValue(), 1)));

                // 副武器开火（hold 类型）
                KeyHooks.EVENT(KeyBinding.generalSecondaryWeaponFireKey)
                        .OnKeyDown(() -> PacketDistributor.sendToServer(
                                new RegularInputPayload(KeyInputMapping.SECONDARY_FIRE.getValue(), 0)))
                        .OnKeyUp(() -> PacketDistributor.sendToServer(
                                new RegularInputPayload(KeyInputMapping.SECONDARY_FIRE.getValue(), 1)));

                // 下一个弹种（单次触发）
                KeyHooks.EVENT(KeyBinding.generalNextAmmoTypeKey)
                        .OnKeyDown(() -> PacketDistributor.sendToServer(
                                new RegularInputPayload(KeyInputMapping.NEXT_AMMO_TYPE.getValue(), 0)));

                // 上一个弹种（单次触发）
                KeyHooks.EVENT(KeyBinding.generalPrevAmmoTypeKey)
                        .OnKeyDown(() -> PacketDistributor.sendToServer(
                                new RegularInputPayload(KeyInputMapping.PREV_AMMO_TYPE.getValue(), 0)));

                // 按可用弹链顺序直选（单次触发）；换座数字组合键优先
                KeyHooks.EVENT(KeyBinding.generalSelectAmmoType1Key)
                        .OnKeyDown(() -> sendAmmoSelection(KeyInputMapping.SELECT_AMMO_TYPE_1));
                KeyHooks.EVENT(KeyBinding.generalSelectAmmoType2Key)
                        .OnKeyDown(() -> sendAmmoSelection(KeyInputMapping.SELECT_AMMO_TYPE_2));
                KeyHooks.EVENT(KeyBinding.generalSelectAmmoType3Key)
                        .OnKeyDown(() -> sendAmmoSelection(KeyInputMapping.SELECT_AMMO_TYPE_3));
                KeyHooks.EVENT(KeyBinding.generalSelectAmmoType4Key)
                        .OnKeyDown(() -> sendAmmoSelection(KeyInputMapping.SELECT_AMMO_TYPE_4));
            }

            /*
              控制组按键绑定 — 从当前座椅子系统的 ControlGroupSet 动态加载
             */
            if (((IEntityMixin) client.player).machine_Max$getControllingSubsystem() instanceof AbstractControllableSubsystem sub
                    && !(client.screen instanceof VehicleControlScreen)
                    && !(client.screen instanceof BasicAiRelationsScreen)) {
                int subPartId = sub.getSubPart().getId();
                int subSystemIndex = sub.getSubPart().subsystemIndex(sub);
                List<ControlBinding> bindings = sub.getControlGroupSet().getMergedBindings();
                for (int i = 0; i < bindings.size(); i++) {
                    ControlBinding binding = bindings.get(i);
                    int index = i;
                    InputConstants.Key inputKey = InputConstants.getKey(binding.trigger);
                    KeyHooks.EVENT(inputKey)
                            .OnKeyDown(() -> {
                                PacketDistributor.sendToServer(
                                        new ControlBindingPayload(subPartId, subSystemIndex, index, 0));
                                sub.sendBindingSignal(index, 0);
                            })
                            .OnKeyUp(() -> {
                                if (binding.action != BindingAction.TOGGLE) {
                                    PacketDistributor.sendToServer(
                                            new ControlBindingPayload(subPartId, subSystemIndex, index, 1));
                                    sub.sendBindingSignal(index, 1);
                                }
                            });
                }
            }
        }


    }

    private static void sendAmmoSelection(KeyInputMapping input) {
        if (client.screen != null || SeatSwitchClient.isChordArmed()) return;
        PacketDistributor.sendToServer(new RegularInputPayload(input.getValue(), 0));
    }

    @SubscribeEvent
    public static void handVanillaInputs(InputEvent.InteractionKeyMappingTriggered event) {
        // 乘坐载具时屏蔽部分原版按键功能 Disable some vanilla key function when on a vehicle
        LocalPlayer player = Minecraft.getInstance().player;
        if (player instanceof IEntityMixin passenger &&
                passenger.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat) {
            // 炮镜模式下始终屏蔽原版攻击/使用/选取按键，普通座椅模式遵循allowUseItems配置
            if (CameraController.isCameraMode() || seat.disableVanillaActions) {
                if (event.getKeyMapping() == Minecraft.getInstance().options.keyAttack ||
                        event.getKeyMapping() == Minecraft.getInstance().options.keyUse ||
                        event.getKeyMapping() == Minecraft.getInstance().options.keyPickItem) {
                    event.setSwingHand(false);
                    event.setCanceled(true);
                }
            }
        }
    }

    @SubscribeEvent
    public static void handleVanillaInputs(InputEvent.Key event) {
        Minecraft minecraft = Minecraft.getInstance();
        // 乘坐载具时屏蔽部分原版按键功能 Disable some vanilla key function when on a vehicle
        LocalPlayer player = minecraft.player;
        if (player instanceof IEntityMixin passenger &&
                passenger.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat) {
            // 炮镜模式下始终屏蔽物品栏/丢弃/副手等原版功能
            boolean blockAll = CameraController.isCameraMode() || seat.disableVanillaActions;

            //很奇怪，必须套一层if判断，屏蔽效果才能生效
            if (Minecraft.getInstance().options.keyUp.consumeClick()) {
                Minecraft.getInstance().options.keyUp.setDown(false);
            } else if (Minecraft.getInstance().options.keyDown.consumeClick()) {
                Minecraft.getInstance().options.keyDown.setDown(false);
            } else if (Minecraft.getInstance().options.keyLeft.consumeClick()) {
                Minecraft.getInstance().options.keyLeft.setDown(false);
            } else if (Minecraft.getInstance().options.keyRight.consumeClick()) {
                Minecraft.getInstance().options.keyRight.setDown(false);
            } else if (Minecraft.getInstance().options.keyShift.consumeClick()) {
                Minecraft.getInstance().options.keyShift.setDown(false);
            } else if (Minecraft.getInstance().options.keyInventory.isDown() && blockAll) {
                Minecraft.getInstance().options.keyInventory.consumeClick();
                Minecraft.getInstance().options.keyInventory.setDown(false);
            } else if (Minecraft.getInstance().options.keyDrop.isDown() && blockAll) {
                Minecraft.getInstance().options.keyDrop.consumeClick();
                Minecraft.getInstance().options.keyDrop.setDown(false);
            } else if (Minecraft.getInstance().options.keySwapOffhand.isDown() && blockAll) {
                Minecraft.getInstance().options.keySwapOffhand.consumeClick();
                Minecraft.getInstance().options.keySwapOffhand.setDown(false);
            }

            // 炮镜模式下屏蔽快捷栏切换键（数字键1-9）
            if (CameraController.isCameraMode()) {
                for (int i = 0; i < 9; i++) {
                    if (minecraft.options.keyHotbarSlots[i].consumeClick()) {
                        minecraft.options.keyHotbarSlots[i].setDown(false);
                    }
                }
            } else if (minecraft.screen == null && !SeatSwitchClient.isChordArmed()) {
                consumeAmmoSelectionHotbarClicks(minecraft);
            }
        }
    }

    private static void consumeAmmoSelectionHotbarClicks(Minecraft minecraft) {
        KeyMapping[] ammoKeys = {
                KeyBinding.generalSelectAmmoType1Key,
                KeyBinding.generalSelectAmmoType2Key,
                KeyBinding.generalSelectAmmoType3Key,
                KeyBinding.generalSelectAmmoType4Key
        };
        for (KeyMapping hotbarKey : minecraft.options.keyHotbarSlots) {
            for (KeyMapping ammoKey : ammoKeys) {
                if (!ammoKey.isUnbound() && ammoKey.getKey().equals(hotbarKey.getKey())
                        && hotbarKey.consumeClick()) {
                    hotbarKey.setDown(false);
                    break;
                }
            }
        }
    }
}

