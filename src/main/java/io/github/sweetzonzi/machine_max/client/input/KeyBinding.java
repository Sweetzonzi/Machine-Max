package io.github.sweetzonzi.machine_max.client.input;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.client.KeyMapping;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import org.lwjgl.glfw.GLFW;

@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
@OnlyIn(Dist.CLIENT)
public class KeyBinding {

    //本地化用的按键资源路径
    public static final String FREE_CAM_KEY = MMLanguageRegistry.KEY_GENERAL_FREE_CAM.tag;
    public static final String INTERACT_KEY = MMLanguageRegistry.KEY_GENERAL_INTERACT.tag;
    public static final String LEAVE_VEHICLE_KEY = MMLanguageRegistry.KEY_GENERAL_LEAVE_VEHICLE.tag;
    public static final String GENERAL_TOGGLE_LIGHT_KEY = MMLanguageRegistry.KEY_GENERAL_TOGGLE_LIGHT.tag;
    public static final String GENERAL_TOGGLE_ENGINE_KEY = MMLanguageRegistry.KEY_GENERAL_TOGGLE_ENGINE.tag;
    public static final String GENERAL_VEHICLE_INFO_KEY = MMLanguageRegistry.KEY_GENERAL_VEHICLE_INFO.tag;
    public static final String GENERAL_TARGET_LOCK_KEY = MMLanguageRegistry.KEY_GENERAL_TARGET_LOCK.tag;
    public static final String GENERAL_WEAPON_TRACKING_KEY = MMLanguageRegistry.KEY_GENERAL_WEAPON_TRACKING.tag;
    public static final String GENERAL_TARGET_FOLLOW_KEY = MMLanguageRegistry.KEY_GENERAL_TARGET_FOLLOW.tag;
    public static final String VIEW_VEHICLE_INTERNAL_KEY = MMLanguageRegistry.KEY_GENERAL_VIEW_VEHICLE_INTERNAL.tag;


    public static final String GROUND_FORWARD_KEY = MMLanguageRegistry.KEY_GROUND_FORWARD.tag;
    public static final String GROUND_BACKWARD_KEY = MMLanguageRegistry.KEY_GROUND_BACKWARD.tag;
    public static final String GROUND_LEFTWARD_KEY = MMLanguageRegistry.KEY_GROUND_LEFTWARD.tag;
    public static final String GROUND_RIGHTWARD_KEY = MMLanguageRegistry.KEY_GROUND_RIGHTWARD.tag;
    public static final String GROUND_CLUTCH_KEY = MMLanguageRegistry.KEY_GROUND_CLUTCH.tag;
    public static final String GROUND_UP_SHIFT_KEY = MMLanguageRegistry.KEY_GROUND_UP_SHIFT.tag;
    public static final String GROUND_DOWN_SHIFT_KEY = MMLanguageRegistry.KEY_GROUND_DOWN_SHIFT.tag;
    public static final String GROUND_HAND_BRAKE_KEY = MMLanguageRegistry.KEY_GROUND_HAND_BRAKE.tag;
    public static final String GROUND_TOGGLE_HAND_BRAKE_KEY = MMLanguageRegistry.KEY_GROUND_TOGGLE_HAND_BRAKE.tag;
    public static final String GROUND_TOGGLE_WEAPON_SIGHT_KEY = MMLanguageRegistry.KEY_GROUND_TOGGLE_WEAPON_SIGHT.tag;

    public static final String ASSEMBLY_ADD_ATTACH_ANGLE_KEY = MMLanguageRegistry.KEY_ASSEMBLY_ADD_ATTACH_ANGLE.tag;
    public static final String ASSEMBLY_SUB_ATTACH_ANGLE_KEY = MMLanguageRegistry.KEY_ASSEMBLY_SUB_ATTACH_ANGLE.tag;
    public static final String ASSEMBLY_CYCLE_CONNECTOR_KEY = MMLanguageRegistry.KEY_ASSEMBLY_CYCLE_CONNECTOR.tag;
    public static final String ASSEMBLY_CYCLE_VARIANT_KEY = MMLanguageRegistry.KEY_ASSEMBLY_CYCLE_VARIANT.tag;
    public static final String SCRIPT_HOT_RELOAD_KEY = "key.machine_max.assembly.hot_reload";

    public static final String CYCLE_CAMERA_KEY = MMLanguageRegistry.KEY_GENERAL_CYCLE_CAMERA.tag;
    public static final String CAMERA_ZOOM_KEY = MMLanguageRegistry.KEY_GENERAL_CAMERA_ZOOM.tag;
    public static final String CAMERA_ZOOM_IN_KEY = MMLanguageRegistry.KEY_GENERAL_CAMERA_ZOOM_IN.tag;
    public static final String CAMERA_ZOOM_OUT_KEY = MMLanguageRegistry.KEY_GENERAL_CAMERA_ZOOM_OUT.tag;

    public static final String MAIN_WEAPON_FIRE_KEY = MMLanguageRegistry.KEY_GENERAL_MAIN_WEAPON_FIRE.tag;
    public static final String SECONDARY_WEAPON_FIRE_KEY = MMLanguageRegistry.KEY_GENERAL_SECONDARY_WEAPON_FIRE.tag;
    public static final String NEXT_AMMO_TYPE_KEY = MMLanguageRegistry.KEY_GENERAL_NEXT_AMMO_TYPE.tag;
    public static final String PREV_AMMO_TYPE_KEY = MMLanguageRegistry.KEY_GENERAL_PREV_AMMO_TYPE.tag;
    public static final String SELECT_AMMO_TYPE_1_KEY = MMLanguageRegistry.KEY_GENERAL_SELECT_AMMO_TYPE_1.tag;
    public static final String SELECT_AMMO_TYPE_2_KEY = MMLanguageRegistry.KEY_GENERAL_SELECT_AMMO_TYPE_2.tag;
    public static final String SELECT_AMMO_TYPE_3_KEY = MMLanguageRegistry.KEY_GENERAL_SELECT_AMMO_TYPE_3.tag;
    public static final String SELECT_AMMO_TYPE_4_KEY = MMLanguageRegistry.KEY_GENERAL_SELECT_AMMO_TYPE_4.tag;
    public static final String CYCLE_CONTROL_GROUP_KEY = MMLanguageRegistry.KEY_GENERAL_CYCLE_CONTROL_GROUP.tag;
    public static final String CYCLE_SEAT_KEY = MMLanguageRegistry.KEY_GENERAL_CYCLE_SEAT.tag;
    /**
     * 在此注册所有按键
     */
    @SubscribeEvent
    public static void onKeyRegister(RegisterKeyMappingsEvent event) {
        event.register(lightCaptureKey);
        //通用按键
        event.register(KeyBinding.generalFreeCamKey);//自由视角
        event.register(KeyBinding.generalInteractKey);//互动
        event.register(KeyBinding.generalLeaveVehicleKey);//离开载具
        event.register(KeyBinding.generalToggleLightKey);//灯光开关
        event.register(KeyBinding.generalToggleEngineKey);//发动机启停
        event.register(KeyBinding.generalVehicleInfoKey);//车辆信息面板
        event.register(KeyBinding.generalTargetLockKey);//目标锁定
        event.register(KeyBinding.generalWeaponTrackingKey);
        event.register(KeyBinding.generalTargetFollowKey);//跟踪锁定目标
        event.register(KeyBinding.generalViewVehicleInternalKey);//内构查看
        //地面载具
        event.register(KeyBinding.groundForwardKey);//地面载具前进
        event.register(KeyBinding.groundBackWardKey);//地面载具后退
        event.register(KeyBinding.groundLeftwardKey);//地面载具左转
        event.register(KeyBinding.groundRightwardKey);//地面载具右转
        event.register(KeyBinding.groundClutchKey);//地面载具离合
        event.register(KeyBinding.groundUpShiftKey);//地面载具升档
        event.register(KeyBinding.groundDownShiftKey);//地面载具降档
        event.register(KeyBinding.groundHandBrakeKey);//地面载具手刹
        event.register(KeyBinding.groundToggleHandBrakeKey);//地面载具手刹切换
        event.register(KeyBinding.groundToggleWeaponSightKey);//地面载具切换炮镜
        //船只

        //飞行器

        //机甲

        //部件组装
        event.register(KeyBinding.assemblyAddAttachAngleKey);//部件增加安装角
        event.register(KeyBinding.assemblySubAttachAngleKey);//部件降低安装角
        event.register(KeyBinding.assemblyCycleConnectorKey);//部件循环选取连接点
        event.register(KeyBinding.assemblyCycleVariantKey);//部件循环选取变体类型
        event.register(KeyBinding.JavascriptHotReloadKey);//脚本热更新

        event.register(KeyBinding.generalCycleCameraKey);//循环切换摄像机
        event.register(KeyBinding.generalCameraZoomKey);//一键变焦
        event.register(KeyBinding.generalCameraZoomInKey);//连续放大
        event.register(KeyBinding.generalCameraZoomOutKey);//连续缩小

        //武器控制
        event.register(KeyBinding.generalMainWeaponFireKey);//主武器开火
        event.register(KeyBinding.generalSecondaryWeaponFireKey);//副武器开火
        event.register(KeyBinding.generalNextAmmoTypeKey);//下一个弹种
        event.register(KeyBinding.generalPrevAmmoTypeKey);//上一个弹种
        event.register(KeyBinding.generalSelectAmmoType1Key);//选择第1个弹种
        event.register(KeyBinding.generalSelectAmmoType2Key);//选择第2个弹种
        event.register(KeyBinding.generalSelectAmmoType3Key);//选择第3个弹种
        event.register(KeyBinding.generalSelectAmmoType4Key);//选择第4个弹种
        event.register(KeyBinding.generalCycleControlGroupKey);//轮换控制组
        event.register(KeyBinding.generalCycleSeatKey);//循环换座

    }

    /** 光照诊断截取键（默认 F6）。始终注册以支持改键，是否响应由客户端配置控制。 */
    public static final KeyMapping lightCaptureKey = new KeyMapping(MMLanguageRegistry.KEY_LIGHT_CAPTURE.tag,
            KeyCategory.GENERAL, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F6, KeyCategory.GENERAL.getCategory());

    public static KeyMapping generalFreeCamKey = new KeyMapping(FREE_CAM_KEY,//键位名称
            KeyCategory.GENERAL,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_C,//默认按键
            KeyCategory.GENERAL.getCategory()//键位类型
    );
    public static KeyMapping generalInteractKey = new KeyMapping(INTERACT_KEY,//键位名称
            KeyCategory.GENERAL,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_F,//默认按键
            KeyCategory.GENERAL.getCategory()//键位类型
    );
    public static KeyMapping generalLeaveVehicleKey = new KeyMapping(LEAVE_VEHICLE_KEY,//键位名称
            KeyCategory.GENERAL,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_J,//默认按键
            KeyCategory.GENERAL.getCategory()//键位类型
    );

    public static KeyMapping generalToggleLightKey = new KeyMapping(GENERAL_TOGGLE_LIGHT_KEY,//键位名称
            KeyCategory.GENERAL,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_L,//默认按键
            KeyCategory.GENERAL.getCategory()//键位类型
    );
    public static KeyMapping generalToggleEngineKey = new KeyMapping(GENERAL_TOGGLE_ENGINE_KEY,//键位名称
            KeyCategory.GENERAL,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_I,//默认按键
            KeyCategory.GENERAL.getCategory()//键位类型
    );

    public static KeyMapping generalVehicleInfoKey = new KeyMapping(GENERAL_VEHICLE_INFO_KEY,//键位名称
            KeyCategory.GENERAL,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_TAB,//默认按键
            KeyCategory.GENERAL.getCategory()//键位类型
    );

    public static KeyMapping groundForwardKey = new KeyMapping(GROUND_FORWARD_KEY,//键位名称
            KeyCategory.GROUND,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_W,//默认按键
            KeyCategory.GROUND.getCategory()//键位类型
    );
    public static KeyMapping groundBackWardKey = new KeyMapping(GROUND_BACKWARD_KEY,//键位名称
            KeyCategory.GROUND,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_S,//默认按键
            KeyCategory.GROUND.getCategory()//键位类型
    );
    public static KeyMapping groundLeftwardKey = new KeyMapping(GROUND_LEFTWARD_KEY,//键位名称
            KeyCategory.GROUND,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_A,//默认按键
            KeyCategory.GROUND.getCategory()//键位类型
    );
    public static KeyMapping groundRightwardKey = new KeyMapping(GROUND_RIGHTWARD_KEY,//键位名称
            KeyCategory.GROUND,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_D,//默认按键
            KeyCategory.GROUND.getCategory()//键位类型
    );
    public static KeyMapping groundClutchKey = new KeyMapping(GROUND_CLUTCH_KEY,//键位名称
            KeyCategory.GROUND,//键位冲突类型
            InputConstants.UNKNOWN,//默认按键无
            KeyCategory.GROUND.getCategory()//键位类型
    );
    public static KeyMapping groundUpShiftKey = new KeyMapping(GROUND_UP_SHIFT_KEY,//键位名称
            KeyCategory.GROUND,//键位冲突类型
            InputConstants.UNKNOWN,//默认按键无
            KeyCategory.GROUND.getCategory()//键位类型
    );
    public static KeyMapping groundDownShiftKey = new KeyMapping(GROUND_DOWN_SHIFT_KEY,//键位名称
            KeyCategory.GROUND,//键位冲突类型
            InputConstants.UNKNOWN,//默认按键无
            KeyCategory.GROUND.getCategory()//键位类型
    );
    public static KeyMapping groundHandBrakeKey = new KeyMapping(GROUND_HAND_BRAKE_KEY,//键位名称
            KeyCategory.GROUND,//键位冲突类型
            InputConstants.UNKNOWN,//默认按键无
            KeyCategory.GROUND.getCategory()//键位类型
    );
    public static KeyMapping groundToggleHandBrakeKey = new KeyMapping(GROUND_TOGGLE_HAND_BRAKE_KEY,//键位名称
            KeyCategory.GROUND,//键位冲突类型
            InputConstants.UNKNOWN,//默认按键无
            KeyCategory.GROUND.getCategory()//键位类型
    );
    /** 按当前控制组切换武器炮镜，默认左 Shift 键 */
    public static KeyMapping groundToggleWeaponSightKey = new KeyMapping(GROUND_TOGGLE_WEAPON_SIGHT_KEY,
            KeyCategory.GROUND,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_LEFT_SHIFT,
            KeyCategory.GROUND.getCategory()
    );

    public static KeyMapping assemblyAddAttachAngleKey = new KeyMapping(ASSEMBLY_ADD_ATTACH_ANGLE_KEY,//键位名称
            KeyCategory.ASSEMBLY,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_B,//默认按键
            KeyCategory.ASSEMBLY.getCategory()//键位类型
    );

    public static KeyMapping assemblySubAttachAngleKey = new KeyMapping(ASSEMBLY_SUB_ATTACH_ANGLE_KEY,//键位名称
            KeyCategory.ASSEMBLY,//键位冲突类型
            InputConstants.UNKNOWN,//默认按键无
            KeyCategory.ASSEMBLY.getCategory()//键位类型
    );

    public static KeyMapping assemblyCycleConnectorKey = new KeyMapping(ASSEMBLY_CYCLE_CONNECTOR_KEY,//键位名称
            KeyCategory.ASSEMBLY,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_C,//默认按键
            KeyCategory.ASSEMBLY.getCategory()//键位类型
    );

    public static KeyMapping assemblyCycleVariantKey = new KeyMapping(ASSEMBLY_CYCLE_VARIANT_KEY,//键位名称
            KeyCategory.ASSEMBLY,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_V,//默认按键
            KeyCategory.ASSEMBLY.getCategory()//键位类型
    );

    public static KeyMapping JavascriptHotReloadKey = new KeyMapping(SCRIPT_HOT_RELOAD_KEY,//键位名称
            KeyCategory.ASSEMBLY,//键位冲突类型
            InputConstants.Type.KEYSYM,//默认为键盘
            GLFW.GLFW_KEY_BACKSLASH,//默认按键是反斜杠
            KeyCategory.ASSEMBLY.getCategory()//键位类型
    );

    public static KeyMapping generalCycleCameraKey = new KeyMapping(CYCLE_CAMERA_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_V,
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalCameraZoomKey = new KeyMapping(CAMERA_ZOOM_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.MOUSE,
            GLFW.GLFW_MOUSE_BUTTON_2,
            KeyCategory.GENERAL.getCategory()
    );

    /** 锁定目标，短按切换候选，长按清除。 */
    public static KeyMapping generalTargetLockKey = new KeyMapping(GENERAL_TARGET_LOCK_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.MOUSE,
            GLFW.GLFW_MOUSE_BUTTON_3, // 鼠标中键
            KeyCategory.GENERAL.getCategory()
    );

    /** 切换武器跟踪许可，锁定身份及独立镜头的跟踪状态保持不变。 */
    public static KeyMapping generalWeaponTrackingKey = new KeyMapping(GENERAL_WEAPON_TRACKING_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.MOUSE,
            GLFW.GLFW_MOUSE_BUTTON_4,
            KeyCategory.GENERAL.getCategory()
    );

    /** 切换目标跟踪视角，默认绑定鼠标侧键 5。 */
    public static KeyMapping generalTargetFollowKey = new KeyMapping(GENERAL_TARGET_FOLLOW_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.MOUSE,
            GLFW.GLFW_MOUSE_BUTTON_5,
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalCameraZoomInKey = new KeyMapping(CAMERA_ZOOM_IN_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            InputConstants.UNKNOWN.getValue(),
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalCameraZoomOutKey = new KeyMapping(CAMERA_ZOOM_OUT_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            InputConstants.UNKNOWN.getValue(),
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalMainWeaponFireKey = new KeyMapping(MAIN_WEAPON_FIRE_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.MOUSE,
            GLFW.GLFW_MOUSE_BUTTON_1,
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalSecondaryWeaponFireKey = new KeyMapping(SECONDARY_WEAPON_FIRE_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_SPACE,
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalNextAmmoTypeKey = new KeyMapping(NEXT_AMMO_TYPE_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            InputConstants.UNKNOWN.getValue(),
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalPrevAmmoTypeKey = new KeyMapping(PREV_AMMO_TYPE_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            InputConstants.UNKNOWN.getValue(),
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalSelectAmmoType1Key = new KeyMapping(SELECT_AMMO_TYPE_1_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_1,
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalSelectAmmoType2Key = new KeyMapping(SELECT_AMMO_TYPE_2_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_2,
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalSelectAmmoType3Key = new KeyMapping(SELECT_AMMO_TYPE_3_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_3,
            KeyCategory.GENERAL.getCategory()
    );

    public static KeyMapping generalSelectAmmoType4Key = new KeyMapping(SELECT_AMMO_TYPE_4_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_4,
            KeyCategory.GENERAL.getCategory()
    );

    /** 轮换激活控制组，默认为 TAB 键 */
    public static KeyMapping generalCycleControlGroupKey = new KeyMapping(CYCLE_CONTROL_GROUP_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_TAB,
            KeyCategory.GENERAL.getCategory()
    );

    /** 循环换座：按结构顺序切到下一个可用座位，默认 X 键 */
    public static KeyMapping generalCycleSeatKey = new KeyMapping(CYCLE_SEAT_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_X,
            KeyCategory.GENERAL.getCategory()
    );

    /** 内构查看：按住查看载具零件耐久与连接点状态，默认 O 键 */
    public static KeyMapping generalViewVehicleInternalKey = new KeyMapping(VIEW_VEHICLE_INTERNAL_KEY,
            KeyCategory.GENERAL,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_O,
            KeyCategory.GENERAL.getCategory()
    );
}
