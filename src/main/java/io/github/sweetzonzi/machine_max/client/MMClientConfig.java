package io.github.sweetzonzi.machine_max.client;

import com.sighs.apricityui.parser.Color;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreference;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreferenceAttachment;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.network.payload.ControlPreferencePayload;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.network.PacketDistributor;
@EventBusSubscriber(value = Dist.CLIENT)
public class MMClientConfig {

    public static final ModConfigSpec CLIENT_SPEC;
    public static final ModConfigSpec.BooleanValue HIT_REPLAY;

    private static final ModConfigSpec.DoubleValue GROUND_FULL_POWER_TIME;
    private static final ModConfigSpec.DoubleValue GROUND_POWER_OFF_TIME;
    private static final ModConfigSpec.DoubleValue GROUND_FULL_BRAKE_TIME;
    private static final ModConfigSpec.DoubleValue GROUND_BRAKE_OFF_TIME;
    private static final ModConfigSpec.DoubleValue GROUND_FULL_STEERING_TIME;
    private static final ModConfigSpec.DoubleValue GROUND_STEERING_OFF_TIME;
    private static final ModConfigSpec.EnumValue<ControlPreference> GROUND_AUTO_SWITCH_GEAR;
    private static final ModConfigSpec.EnumValue<ControlPreference> GROUND_AUTO_HANDBRAKE;
    private static final ModConfigSpec.EnumValue<ControlPreference> GROUND_DRIFT_ASSIST;
    private static final ModConfigSpec.EnumValue<ControlPreference> GROUND_POSE_PREFERENCE;
    private static final ModConfigSpec.BooleanValue GROUND_SPEED_TURNING_LIMIT;
    private static final ModConfigSpec.BooleanValue GROUND_SEPARATE_THROTTLE_BRAKE;
    /** 是否在启动后首次进入标题画面时显示欢迎页面 */
    private static final ModConfigSpec.BooleanValue SHOW_WELCOME_SCREEN;
    /** HUD 主题色覆盖；空或不是合法 CSS 颜色时使用内容包样式自己的颜色 */
    private static final ModConfigSpec.ConfigValue<String> HUD_ACCENT_COLOR;

    // ---- 视觉特效 ----
    private static final ModConfigSpec.IntValue RECOIL_CAMERA_FOLLOW_HORIZONTAL;
    private static final ModConfigSpec.IntValue RECOIL_CAMERA_FOLLOW_VERTICAL;
    private static final ModConfigSpec.BooleanValue OVERLOAD_ENABLED;
    private static final ModConfigSpec.BooleanValue SUPPRESSION_ENABLED;
    private static final ModConfigSpec.DoubleValue OVERLOAD_INTENSITY;
    private static final ModConfigSpec.DoubleValue SUPPRESSION_INTENSITY;
    /** 爆炸波前折射后处理总开关 */
    private static final ModConfigSpec.BooleanValue BLAST_DISTORTION_ENABLED;
    /** 爆炸波前折射强度倍率 */
    private static final ModConfigSpec.DoubleValue BLAST_DISTORTION_INTENSITY;
    /** 投射物曳光光照后处理总开关 */
    private static final ModConfigSpec.BooleanValue TRACER_LIGHT_ENABLED;
    /** 投射物曳光光照强度倍率 */
    private static final ModConfigSpec.DoubleValue TRACER_LIGHT_INTENSITY;
    /** 屏幕空间表面光照总开关（曳光、爆炸火光、车灯、枪口焰、光束、推进器共用一个开关） */
    private static final ModConfigSpec.BooleanValue SCREEN_SPACE_LIGHT_ENABLED;
    /** 屏幕空间表面光照全局强度倍率，在各类别倍率之外再乘一次 */
    private static final ModConfigSpec.DoubleValue SCREEN_SPACE_LIGHT_INTENSITY;
    /** 爆炸火光类别开关 */
    private static final ModConfigSpec.BooleanValue EXPLOSION_LIGHT_ENABLED;
    /** 爆炸火光类别强度倍率 */
    private static final ModConfigSpec.DoubleValue EXPLOSION_LIGHT_INTENSITY;
    /** 枪口火光类别开关 */
    private static final ModConfigSpec.BooleanValue MUZZLE_FLASH_LIGHT_ENABLED;
    /** 枪口火光类别强度倍率 */
    private static final ModConfigSpec.DoubleValue MUZZLE_FLASH_LIGHT_INTENSITY;
    /** 载具车灯类别开关 */
    private static final ModConfigSpec.BooleanValue VEHICLE_LIGHT_ENABLED;
    /** 载具车灯类别强度倍率 */
    private static final ModConfigSpec.DoubleValue VEHICLE_LIGHT_INTENSITY;
    /** 推进器光效类别开关 */
    private static final ModConfigSpec.BooleanValue THRUSTER_LIGHT_ENABLED;
    /** 推进器光效类别强度倍率 */
    private static final ModConfigSpec.DoubleValue THRUSTER_LIGHT_INTENSITY;
    /** 屏幕空间光照的朝向响应权重（S4）：0 不乘法线项，1 为完整 Lambert 项 */
    private static final ModConfigSpec.DoubleValue SCREEN_SPACE_LIGHT_NORMAL_WEIGHT;
    /** 受光点到光源的遮挡计算范围（米）；0关闭S3，最后25%平滑淡出阴影。 */
    private static final ModConfigSpec.DoubleValue SCREEN_SPACE_LIGHT_SHADOW_RANGE;
    /** 屏幕空间光照的分档计时（诊断）：开启后按窗口轮换容量上限与 S3 范围并把耗时报进日志 */
    private static final ModConfigSpec.BooleanValue SCREEN_SPACE_LIGHT_TIMING;
    /** 是否响应光照诊断截取按键。仅控制手动入口，脚本仍可显式请求单帧截取。 */
    private static final ModConfigSpec.BooleanValue SCREEN_SPACE_LIGHT_CAPTURE_KEY;
    private static final ModConfigSpec.BooleanValue RENDER_HIT_WHITENING;
    private static final ModConfigSpec.BooleanValue RENDER_DESTROY_BLACKENING;
    private static final ModConfigSpec.BooleanValue RENDER_FORCE_TRANSLUCENT_PARTS;

    // ---- 座位图 ----
    private static final ModConfigSpec.BooleanValue SEAT_MAP_DAMAGE_LAYER;

    public static final ModConfigSpec.DoubleValue SHIP_FULL_STEERING_TIME;
    public static final ModConfigSpec.DoubleValue PLANE_FULL_POWER_TIME;
    public static final ModConfigSpec.DoubleValue PLANE_FULL_PITCH_TIME;
    public static final ModConfigSpec.DoubleValue PLANE_FULL_YAW_TIME;
    public static final ModConfigSpec.DoubleValue PLANE_FULL_ROLL_TIME;

    private static ControlPreferenceAttachment buildControlPreferences() {
        return new ControlPreferenceAttachment(
                getGroundAutoSwitchGear(),
                getGroundAutoHandbrake(),
                getGroundDriftAssist(),
                getGroundSpeedTurningLimit(),
                isSeparateThrottleBrake()
        );
    }

    @SubscribeEvent
    public static void onPlayerLogin(ClientPlayerNetworkEvent.LoggingIn event) {
        var preferences = buildControlPreferences();
        event.getPlayer().setData(MMAttachments.getCONTROL_PREFERENCE(), preferences);
        PacketDistributor.sendToServer(new ControlPreferencePayload(preferences));
    }

    @SubscribeEvent
    public static void onPlayerClone(ClientPlayerNetworkEvent.Clone event) {
        event.getNewPlayer().setData(MMAttachments.getCONTROL_PREFERENCE(), buildControlPreferences());
    }

    public static void onChangeConfig(ModConfigEvent.Reloading event) {
        //不使用@SubscribeEvent注解，而是在MachineMaxClient中注册监听器，因为与onPlayerLogin的bus不同
        if (event.getConfig().getSpec() == CLIENT_SPEC) {
            var player = Minecraft.getInstance().player;
            if (player != null) {
                var preferences = buildControlPreferences();
                player.setData(MMAttachments.getCONTROL_PREFERENCE(), preferences);
                PacketDistributor.sendToServer(new ControlPreferencePayload(preferences));
            }
        }
    }


    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
        HIT_REPLAY = builder.comment("Show the hit replay window.").define("hit_replay", true);

        SHOW_WELCOME_SCREEN = builder
                .comment("Show the welcome screen when entering the title screen for the first time after launch.\nSet to false to skip it. Can be re-enabled in the config menu later.\nDefault: true")
                .define("show_welcome_screen", true);

        builder.push("hud");

        HUD_ACCENT_COLOR = builder
                .comment("Overrides the --mm-accent and --mm-accent-rgb CSS variables used by AUI HUD pages.\n"
                        + "Accepts opaque CSS colors, such as #rrggbb, rgb(...), hsl(...) or a named color.\n"
                        + "Blank, translucent or invalid values keep the content pack color.\n"
                        + "Default: \"\" (content pack color)")
                .define("accent_color", "");

        builder.pop();

        builder.push("visual_effects");

        RECOIL_CAMERA_FOLLOW_HORIZONTAL = builder
                .comment("Percentage of horizontal weapon recoil followed by the camera. View only. Default: 25")
                .defineInRange("recoil_camera_follow_horizontal", 25, 0, 100);
        RECOIL_CAMERA_FOLLOW_VERTICAL = builder
                .comment("Percentage of vertical weapon recoil followed by the camera. View only. Default: 50")
                .defineInRange("recoil_camera_follow_vertical", 50, 0, 100);

        OVERLOAD_ENABLED = builder
                .comment("Enable overload blackout/redout post-processing effect.\nDefault: true")
                .define("overload_enabled", true);

        SUPPRESSION_ENABLED = builder
                .comment("Enable suppression (desaturation/grayscale) post-processing effect.\nDefault: true")
                .define("suppression_enabled", true);

        OVERLOAD_INTENSITY = builder
                .comment("Overload effect intensity multiplier.\nRange: 0.0 ~ 1.0. Default: 1.0")
                .defineInRange("overload_intensity", 1.0, 0.0, 1.0);

        SUPPRESSION_INTENSITY = builder
                .comment("Suppression effect intensity multiplier.\nRange: 0.0 ~ 1.0. Default: 1.0")
                .defineInRange("suppression_intensity", 1.0, 0.0, 1.0);

        BLAST_DISTORTION_ENABLED = builder
                .comment("Enable the blast front distortion effect (screen-space refraction ring around an explosion wavefront).\nDefault: true")
                .define("blast_distortion_enabled", true);

        BLAST_DISTORTION_INTENSITY = builder
                .comment("Blast front distortion intensity multiplier.\nRange: 0.0 ~ 2.0. Default: 1.0")
                .defineInRange("blast_distortion_intensity", 1.0, 0.0, 2.0);

        TRACER_LIGHT_ENABLED = builder
                .comment("Enable the projectile tracer light effect (screen-space lighting cast by tracers onto nearby surfaces).\nDefault: true")
                .define("tracer_light_enabled", true);

        TRACER_LIGHT_INTENSITY = builder
                .comment("Projectile tracer light intensity multiplier.\nRange: 0.0 ~ 2.0. Default: 1.0")
                .defineInRange("tracer_light_intensity", 1.0, 0.0, 2.0);

        SCREEN_SPACE_LIGHT_ENABLED = builder
                .comment("Master switch for every screen-space surface light (tracer, explosion, vehicle, muzzle flash, beam, thruster).\nTurning it off skips all light collection and the lighting pass; transient light lifetimes still advance.\nDefault: true")
                .define("screen_space_light_enabled", true);

        SCREEN_SPACE_LIGHT_INTENSITY = builder
                .comment("Global screen-space lighting intensity multiplier, applied once per light on top of its category multiplier.\nRange: 0.0 ~ 2.0. Default: 1.0")
                .defineInRange("screen_space_light_intensity", 1.0, 0.0, 2.0);

        EXPLOSION_LIGHT_ENABLED = builder
                .comment("Enable explosion light (screen-space lighting cast by explosion flashes onto nearby surfaces).\nDefault: true")
                .define("explosion_light_enabled", true);

        EXPLOSION_LIGHT_INTENSITY = builder
                .comment("Explosion light intensity multiplier.\nRange: 0.0 ~ 2.0. Default: 1.0")
                .defineInRange("explosion_light_intensity", 1.0, 0.0, 2.0);

        MUZZLE_FLASH_LIGHT_ENABLED = builder
                .comment("Enable muzzle flash light (screen-space lighting cast by a launcher's muzzle flash when it fires).\nPer-ammo radius, color, intensity and duration come from the content pack's visual.muzzle_flash block.\nDefault: true")
                .define("muzzle_flash_light_enabled", true);

        MUZZLE_FLASH_LIGHT_INTENSITY = builder
                .comment("Muzzle flash light intensity multiplier.\nRange: 0.0 ~ 2.0. Default: 1.0")
                .defineInRange("muzzle_flash_light_intensity", 1.0, 0.0, 2.0);

        VEHICLE_LIGHT_ENABLED = builder
                .comment("Enable vehicle lights in the screen-space lighting pass (surface pool, air-scatter halo and lens glare).\nDoes not disable the beam cone geometry drawn by the volume-light renderer.\nDefault: true")
                .define("vehicle_light_enabled", true);

        VEHICLE_LIGHT_INTENSITY = builder
                .comment("Vehicle light intensity multiplier.\nRange: 0.0 ~ 2.0. Default: 1.0")
                .defineInRange("vehicle_light_intensity", 1.0, 0.0, 2.0);

        THRUSTER_LIGHT_ENABLED = builder
                .comment("Enable thruster light effects in the screen-space lighting pass (continuous exhaust and ignition flash).\nDefault: true")
                .define("thruster_light_enabled", true);

        THRUSTER_LIGHT_INTENSITY = builder
                .comment("Thruster light intensity multiplier.\nRange: 0.0 ~ 2.0. Default: 1.0")
                .defineInRange("thruster_light_intensity", 1.0, 0.0, 2.0);

        SCREEN_SPACE_LIGHT_NORMAL_WEIGHT = builder
                .comment("Surface orientation response (Lambert cos) weight for every screen-space light.\n"
                        + "The coefficient is (1 - w) + w*cos, clamped to 0: surfaces facing away from the light\n"
                        + "are dark at w=1; lower weights also allow some back-facing response.\n"
                        + "0 = no normal term: a floor and a wall at the same distance receive the same light.\n"
                        + "1 = full Lambert term: only surfaces facing the light receive it.\n"
                        + "0.5 is standard wrap lighting; 0.7 keeps more of the shading contrast and still lifts\n"
                        + "grazing surfaces such as grass quads, which full Lambert leaves black under a high light.\n"
                        + "Range: 0.0 ~ 1.0. Default: 0.7")
                .defineInRange("screen_space_light_normal_weight", 0.7, 0.0, 1.0);

        SCREEN_SPACE_LIGHT_SHADOW_RANGE = builder
                .comment("Maximum surface-to-light distance in meters for screen-space shadow queries.\n"
                        + "Eligible surfaces trace the complete path toward the light. Shadows fade out smoothly\n"
                        + "over the last 25% of this range; surfaces at or beyond the limit skip shadow queries.\n"
                        + "0 disables surface shadows without disabling lighting, glow or glare.\n"
                        + "Range: 0.0 ~ 64.0. Default: 16.0.")
                .defineInRange("screen_space_light_shadow_range", 16.0, 0.0, 64.0);

        SCREEN_SPACE_LIGHT_TIMING = builder
                .comment("Diagnostic timing sweep for the screen-space lighting pass. While enabled it cycles the\n"
                        + "light capacity limit (32/16/8/4) and the shadow query range (configured/off) once per second,\n"
                        + "and logs one [LightTiming] line per step with GPU pass time, CPU collection time and frame time.\n"
                        + "The pass is measurable this way because the per-light cost is proportional to the light count.\n"
                        + "Default: false")
                .define("screen_space_light_timing", false);

        SCREEN_SPACE_LIGHT_CAPTURE_KEY = builder
                .comment("Enable the screen-space lighting capture key (F6 by default). Each capture writes\n"
                        + "diagnostic images and depth data to screenshots and may briefly pause rendering.\n"
                        + "Explicit script requests remain available. Default: false")
                .define("screen_space_light_capture_key", false);

        RENDER_HIT_WHITENING = builder
                .comment("Show a white flash on parts when they are hit.\nDefault: true")
                .define("render_hit_whitening", true);

        RENDER_DESTROY_BLACKENING = builder
                .comment("Show a dark overlay on parts that have been destroyed.\nDefault: true")
                .define("render_destroy_blackening", true);

        RENDER_FORCE_TRANSLUCENT_PARTS = builder
                .comment("Whether to replace cutout part rendering with translucent entity rendering.\nOff by default because translucent rendering often causes incorrect z-sorting and object culling.")
                .define("render_force_translucent_parts", false);

        builder.pop();

        builder.push("seat_map");

        SEAT_MAP_DAMAGE_LAYER = builder
                .comment("Tint damaged sub-parts in the seat map (only below 50% durability or destroyed).\nDefault: true")
                .define("damage_layer", true);

        builder.pop();

        builder.push("ground_vehicle");

        GROUND_FULL_POWER_TIME = builder
                .comment("Time to reach full throttle after pressing the key (seconds).\nLower values give a faster response.")
                .defineInRange("full_power_time", 0.05, 0.05, 99999.0);

        GROUND_POWER_OFF_TIME = builder
                .comment("Time to release throttle to 0 after letting go of the key (seconds).\nLower values cut throttle faster.")
                .defineInRange("power_off_time", 2.0, 0.05, 99999.0);

        GROUND_FULL_BRAKE_TIME = builder
                .comment("Time to reach full brake after pressing the key (seconds).\nLower = faster braking response. Default: 0.3. Range: 0.05 ~ 99999.0")
                .defineInRange("full_brake_time", 0.3, 0.05, 99999.0);

        GROUND_BRAKE_OFF_TIME = builder
                .comment("Time to release brake to 0 after letting go of the key (seconds).\nLower = wheels resume rolling faster. Default: 0.2. Range: 0.05 ~ 99999.0")
                .defineInRange("brake_off_time", 0.1, 0.05, 99999.0);

        GROUND_FULL_STEERING_TIME = builder
                .comment("Time to reach full steering angle after pressing the key (seconds).\nLower = faster steering response. Default: 0.4. Range: 0.05 ~ 99999.0")
                .defineInRange("full_steering_time", 0.4, 0.05, 99999.0);

        GROUND_STEERING_OFF_TIME = builder
                .comment("Time to return steering to center after letting go of the key (seconds).\nLower = wheels straighten faster. Default: 0.4. Range: 0.05 ~ 99999.0")
                .defineInRange("steering_off_time", 0.2, 0.05, 99999.0);

        GROUND_AUTO_SWITCH_GEAR = builder
                .comment("Whether to automatically shift gears based on speed and engine RPM.\nFOLLOW_VEHICLE = use vehicle definition. ALWAYS_ENABLED = always auto. ALWAYS_DISABLED = manual only.")
                .defineEnum("auto_switch_gear", ControlPreference.FOLLOW_VEHICLE);

        GROUND_AUTO_HANDBRAKE = builder
                .comment("Whether to automatically apply handbrake when stopped and release when accelerating.\nFOLLOW_VEHICLE = use vehicle definition. ALWAYS_ENABLED = always auto. ALWAYS_DISABLED = manual only.")
                .defineEnum("auto_handbrake", ControlPreference.FOLLOW_VEHICLE);

        GROUND_DRIFT_ASSIST = builder
                .comment("Whether to automatically counter-steer during drifting to maintain control.\nFOLLOW_VEHICLE = use vehicle definition. ALWAYS_ENABLED = always on. ALWAYS_DISABLED = always off.")
                .defineEnum("drift_assist", ControlPreference.FOLLOW_VEHICLE);

        GROUND_POSE_PREFERENCE = builder
                .comment("Whether to automatically rotate camera to follow vehicle orientation.\nFOLLOW_VEHICLE = use vehicle definition. ALWAYS_ENABLED = always follow. ALWAYS_DISABLED = free camera.")
                .defineEnum("pose_preference", ControlPreference.FOLLOW_VEHICLE);

        GROUND_SPEED_TURNING_LIMIT = builder
                .comment("Limit steering angle at high speed to prevent loss of control or rollover.\nDefault: true")
                .define("speed_turning_limit", true);

        GROUND_SEPARATE_THROTTLE_BRAKE = builder
                .comment("Separate throttle and brake into independent channels.\nfalse = intent mode (W = move forward, S = move backward, vehicle auto-decides gas/brake).\ntrue = raw mode (W = gas pedal, S = brake pedal).")
                .define("separate_throttle_brake", false);

        builder.pop();

        builder.push("ship");

        SHIP_FULL_STEERING_TIME = builder
                .comment("Time to reach full steering after pressing the key (seconds).\nLower = faster steering. Default: 0.25. Range: 0.05 ~ 99999.0")
                .defineInRange("full_steering_time", 0.25, 0.05, 99999.0);

        builder.pop();

        builder.push("plane");

        PLANE_FULL_POWER_TIME = builder
                .comment("Time to reach full throttle after pressing the key (seconds).\nLower = faster response. Default: 2.5. Range: 0.05 ~ 99999.0")
                .defineInRange("full_power_time", 2.5, 0.05, 99999.0);

        PLANE_FULL_PITCH_TIME = builder
                .comment("Time to reach full pitch after pressing the key (seconds).\nLower = faster pitch response. Default: 0.25. Range: 0.05 ~ 99999.0")
                .defineInRange("full_pitch_time", 0.25, 0.05, 99999.0);

        PLANE_FULL_YAW_TIME = builder
                .comment("Time to reach full yaw after pressing the key (seconds).\nLower = faster yaw response. Default: 0.25. Range: 0.05 ~ 99999.0")
                .defineInRange("full_yaw_time", 0.25, 0.05, 99999.0);

        PLANE_FULL_ROLL_TIME = builder
                .comment("Time to reach full roll after pressing the key (seconds).\nLower = faster roll response. Default: 0.25. Range: 0.05 ~ 99999.0")
                .defineInRange("full_roll_time", 0.25, 0.05, 99999.0);

        builder.pop();

        CLIENT_SPEC = builder.build();
    }

    /**
     * 获取地面载具每tick动力变化的百分比步长（油门/前进建立）
     */
    public static int getGroundFullPowerStep() {
        return (int) (100 / (GROUND_FULL_POWER_TIME.get() * 20));
    }

    /**
     * 获取地面载具每tick动力归零的百分比步长（收油）
     */
    public static int getGroundPowerOffStep() {
        return (int) (100 / (GROUND_POWER_OFF_TIME.get() * 20));
    }

    /**
     * 获取地面载具每tick刹车建立的百分比步长
     */
    public static int getGroundFullBrakeStep() {
        return (int) (100 / (GROUND_FULL_BRAKE_TIME.get() * 20));
    }

    /**
     * 获取地面载具每tick刹车释放的百分比步长
     */
    public static int getGroundBrakeOffStep() {
        return (int) (100 / (GROUND_BRAKE_OFF_TIME.get() * 20));
    }

    /**
     * 获取地面载具每tick转向变化的百分比步长
     */
    public static int getGroundFullSteeringStep() {
        return (int) (100 / (GROUND_FULL_STEERING_TIME.get() * 20));
    }

    /**
     * 获取地面载具每tick转向回正的百分比步长
     */
    public static int getGroundSteeringOffStep() {
        return (int) (100 / (GROUND_STEERING_OFF_TIME.get() * 20));
    }

    /**
     * 获取船载具每tick转向变化的百分比步长
     *
     * @return 步长百分比，如25表示每tick增加25%
     */
    public static int getShipFullSteeringStep() {
        return (int) (100 / (SHIP_FULL_STEERING_TIME.get() * 20));
    }

    /**
     * 获取飞机载具每tick动力变化的百分比步长
     *
     * @return 步长百分比，如25表示每tick增加25%
     */
    public static int getPlaneFullPowerStep() {
        return (int) (100 / (PLANE_FULL_POWER_TIME.get() * 20));
    }

    /**
     * 获取飞机载具每tick俯仰变化的百分比步长
     *
     * @return 步长百分比，如25表示每tick增加25%
     */
    public static int getPlaneFullPitchStep() {
        return (int) (100 / (PLANE_FULL_PITCH_TIME.get() * 20));
    }

    /**
     * 获取飞机载具每tick偏航变化的百分比步长
     *
     * @return 步长百分比，如25表示每tick增加25%
     */
    public static int getPlaneFullYawStep() {
        return (int) (100 / (PLANE_FULL_YAW_TIME.get() * 20));
    }

    /**
     * 获取飞机载具每tick滚转变化的百分比步长
     *
     * @return 步长百分比，如25表示每tick增加25%
     */
    public static int getPlaneFullRollStep() {
        return (int) (100 / (PLANE_FULL_ROLL_TIME.get() * 20));
    }

    /**
     * 获取地面载具自动换挡偏好设置
     *
     * @return 控制偏好枚举值
     */
    public static ControlPreference getGroundAutoSwitchGear() {
        return GROUND_AUTO_SWITCH_GEAR.get();
    }

    /**
     * 获取地面载具自动手刹偏好设置
     *
     * @return 控制偏好枚举值
     */
    public static ControlPreference getGroundAutoHandbrake() {
        return GROUND_AUTO_HANDBRAKE.get();
    }

    /**
     * 获取地面载具漂移辅助偏好设置
     *
     * @return 控制偏好枚举值
     */
    public static ControlPreference getGroundDriftAssist() {
        return GROUND_DRIFT_ASSIST.get();
    }

    /**
     * 获取地面载具姿势偏好设置
     *
     * @return 控制偏好枚举值
     */
    public static ControlPreference getGroundPosePreference() {
        return GROUND_POSE_PREFERENCE.get();
    }

    /**
     * 获取是否在高速行驶时限制转向时的侧向加速度
     *
     * @return true表示限制侧向加速度以避免失控或侧翻
     */
    public static boolean getGroundSpeedTurningLimit() {
        return GROUND_SPEED_TURNING_LIMIT.get();
    }

    /**
     * 获取油门刹车通道是否分离（供客户端 RawInputHandler 使用）
     *
     * @return true=分离模式(W油门/S刹车), false=意图模式(W前进/S后退)
     */
    public static boolean isSeparateThrottleBrake() {
        return GROUND_SEPARATE_THROTTLE_BRAKE.get();
    }

    /**
     * 获取是否启用部件受击视觉效果
     *
     * @return true 表示启用部件受击视觉效果
     */
    public static boolean getRenderHitWhitening() {
        return RENDER_HIT_WHITENING.get();
    }

    /**
     * 获取是否启用部件损毁视觉效果
     *
     * @return true 表示启用部件损毁视觉效果
     */
    public static boolean getRenderDestroyBlackening() {
        return RENDER_DESTROY_BLACKENING.get();
    }

    /**
     * 获取是否启用部件半透明渲染
     *
     * @return true 表示将Cutout部件渲染替换为半透明实体渲染
     */
    public static boolean getRenderForceTranslucentParts() {
        return RENDER_FORCE_TRANSLUCENT_PARTS.get();
    }

    /**
     * 座位图是否给受损零件着色。
     *
     * @return true 表示低于 50% 耐久或已毁坏的零件会按色带染色
     */
    public static boolean isSeatMapDamageLayerEnabled() {
        return SEAT_MAP_DAMAGE_LAYER.get();
    }

    /**
     * 获取是否在启动后显示欢迎页面
     *
     * @return true 表示启动后进入标题画面时弹出欢迎页面
     */
    public static boolean isShowWelcomeScreen() {
        return SHOW_WELCOME_SCREEN.get();
    }

    /**
     * 获取玩家配置的 HUD 主题色覆盖值。
     *
     * <p>返回值会覆盖 AUI HUD 页面的 {@code --mm-accent} CSS 变量。空串表示不覆盖，页面使用
     * 内容包样式 {@code defaults} 或页面样式表给出的颜色；无法解析或含半透明度的颜色同样按空串处理，
     * 这样填错配置不会让 HUD 变成黑色。配置未加载时（例如离线单元测试）也返回空串。</p>
     *
     * @return 可供 CSS 使用的颜色字符串，或空串表示使用内容包默认色
     */
    public static String getHudAccentColor() {
        String raw;
        try {
            raw = HUD_ACCENT_COLOR.get();
        } catch (IllegalStateException notLoaded) {
            return "";
        }
        return parseHudAccentColor(raw);
    }

    /** 校验配置值：玩家只覆盖 RGB，透明度由 HUD 页面自行控制。 */
    static String parseHudAccentColor(String raw) {
        if (raw == null) return "";
        String value = raw.trim();
        if (value.isEmpty() || "unset".equalsIgnoreCase(value)) return "";
        try {
            return Color.parse(value) >>> 24 == 255 ? value : "";
        } catch (RuntimeException invalid) {
            return "";
        }
    }

    /**
     * 设置是否在启动后显示欢迎页面（用于 "不再显示" 复选框）
     *
     * @param show 是否显示
     */
    public static void setShowWelcomeScreen(boolean show) {
        SHOW_WELCOME_SCREEN.set(show);
        CLIENT_SPEC.save();
    }

    // ---- 视觉特效配置 ----

    /**
     * 获取过载效果开关状态。
     *
     * @return true 表示启用过载效果
     */
    public static boolean isOverloadEnabled() {
        return OVERLOAD_ENABLED.get();
    }

    /**
     * 获取压制（灰度化）效果开关状态。
     *
     * @return true 表示启用压制效果
     */
    public static boolean isSuppressionEnabled() {
        return SUPPRESSION_ENABLED.get();
    }

    /**
     * 客户端主线程读取镜头承担的水平后坐比例。
     *
     * @return [0, 1] 范围内的系数，0 固定该轴，1 跟随全部水平后坐
     */
    public static float getRecoilCameraFollowHorizontal() {
        return RECOIL_CAMERA_FOLLOW_HORIZONTAL.getAsInt() / 100f;
    }

    /**
     * 客户端主线程读取镜头承担的垂直后坐比例。
     *
     * @return [0, 1] 范围内的系数，0 固定该轴，1 跟随全部垂直后坐
     */
    public static float getRecoilCameraFollowVertical() {
        return RECOIL_CAMERA_FOLLOW_VERTICAL.getAsInt() / 100f;
    }

    /**
     * 获取过载效果强度倍率。
     *
     * @return [0, 1] 范围内的倍率，1.0 为原始强度
     */
    public static float getOverloadIntensity() {
        return OVERLOAD_INTENSITY.get().floatValue();
    }

    /**
     * 获取压制效果强度倍率。
     *
     * @return [0, 1] 范围内的倍率，1.0 为原始强度
     */
    public static float getSuppressionIntensity() {
        return SUPPRESSION_INTENSITY.get().floatValue();
    }

    /**
     * 获取爆炸波前折射效果开关状态。
     *
     * @return true 表示启用爆炸波前折射
     */
    public static boolean isBlastDistortionEnabled() {
        return BLAST_DISTORTION_ENABLED.get();
    }

    /**
     * 获取爆炸波前折射强度倍率。
     *
     * @return [0, 2] 范围内的倍率，1.0 为原始强度
     */
    public static float getBlastDistortionIntensity() {
        return BLAST_DISTORTION_INTENSITY.get().floatValue();
    }

    /**
     * 获取投射物曳光光照效果开关状态。
     *
     * @return true 表示启用曳光光照
     */
    public static boolean isTracerLightEnabled() {
        return TRACER_LIGHT_ENABLED.get();
    }

    /**
     * 获取投射物曳光光照强度倍率。
     *
     * @return [0, 2] 范围内的倍率，1.0 为原始强度
     */
    public static float getTracerLightIntensity() {
        return TRACER_LIGHT_INTENSITY.get().floatValue();
    }

    /**
     * 获取屏幕空间表面光照的总开关状态。
     *
     * @return true 表示启用屏幕空间表面光照
     */
    public static boolean isScreenSpaceLightEnabled() {
        return SCREEN_SPACE_LIGHT_ENABLED.get();
    }

    /**
     * 获取屏幕空间表面光照的全局强度倍率。
     *
     * @return [0, 2] 范围内的倍率，1.0 为原始强度
     */
    public static float getScreenSpaceLightIntensity() {
        return SCREEN_SPACE_LIGHT_INTENSITY.get().floatValue();
    }

    /**
     * 获取爆炸火光类别开关状态。
     *
     * @return true 表示启用爆炸火光
     */
    public static boolean isExplosionLightEnabled() {
        return EXPLOSION_LIGHT_ENABLED.get();
    }

    /**
     * 获取爆炸火光类别强度倍率。
     *
     * @return [0, 2] 范围内的倍率，1.0 为原始强度
     */
    public static float getExplosionLightIntensity() {
        return EXPLOSION_LIGHT_INTENSITY.get().floatValue();
    }

    /**
     * 获取枪口火光类别开关状态。
     *
     * @return true 表示启用枪口火光
     */
    public static boolean isMuzzleFlashLightEnabled() {
        return MUZZLE_FLASH_LIGHT_ENABLED.get();
    }

    /**
     * 获取枪口火光类别强度倍率。
     *
     * @return [0, 2] 范围内的倍率，1.0 为原始强度
     */
    public static float getMuzzleFlashLightIntensity() {
        return MUZZLE_FLASH_LIGHT_INTENSITY.get().floatValue();
    }

    /**
     * 获取载具车灯类别开关状态。
     *
     * <p>只控制屏幕空间光照链里的车灯（表面光、空气散射光晕与镜头星芒），不控制锥形光柱几何。</p>
     *
     * @return true 表示启用载具车灯的屏幕空间光照
     */
    public static boolean isVehicleLightEnabled() {
        return VEHICLE_LIGHT_ENABLED.get();
    }

    /**
     * 获取载具车灯类别强度倍率。
     *
     * @return [0, 2] 范围内的倍率，1.0 为原始强度
     */
    public static float getVehicleLightIntensity() {
        return VEHICLE_LIGHT_INTENSITY.get().floatValue();
    }

    /**
     * 获取推进器屏幕空间光效类别开关状态。
     *
     * @return true 表示启用推进器持续尾焰光与点火瞬闪光
     */
    public static boolean isThrusterLightEnabled() {
        return THRUSTER_LIGHT_ENABLED.get();
    }

    /**
     * 获取推进器屏幕空间光效类别强度倍率。
     *
     * @return [0, 2] 范围内的倍率，1.0 为原始强度
     */
    public static float getThrusterLightIntensity() {
        return THRUSTER_LIGHT_INTENSITY.get().floatValue();
    }

    /**
     * 获取屏幕空间光照的朝向响应权重（S4）。
     *
     * <p>0 表示完全不乘法线项（地面与竖直墙面等量受光），1 表示完整 Lambert 项。中间的权重按
     * {@code (1 − w) + w·cos} 插值后钳到0：掠射面响应为 {@code 1 − w}。
     * 权重为1时背光面归零，低于1时允许部分背光响应。缺省0.7；常见 wrap lighting 权重0.5时掠射面响应为一半。
     * 调这一项不要动各弹种的辐照度。</p>
     *
     * @return [0, 1] 范围内的权重，缺省 0.7
     */
    public static float getScreenSpaceLightNormalWeight() {
        return SCREEN_SPACE_LIGHT_NORMAL_WEIGHT.get().floatValue();
    }

    /** @return S3受光点到光源的最大距离（米），0关闭S3，范围[0,64]。 */
    public static float getScreenSpaceLightShadowRange() {
        return SCREEN_SPACE_LIGHT_SHADOW_RANGE.get().floatValue();
    }

    /**
     * 客户端主线程读取手动截取开关。脚本请求独立于按键配置。
     *
     * @return 是否允许按键请求单帧光照诊断，默认关闭以免误触时同步回读并写盘
     */
    public static boolean isScreenSpaceLightCaptureKeyEnabled() {
        return SCREEN_SPACE_LIGHT_CAPTURE_KEY.get();
    }

    /**
     * 屏幕空间光照的分档计时开关（诊断）。
     *
     * <p>开启后光照 pass 会把本帧的时间窗口切成若干个档，每档轮换"光源容量上限"与"S3 范围是否关闭"，
     * 每档结束打一条 {@code [LightTiming]} 日志：档位、容量、S3 范围、平均光源数、GPU pass 时间、
     * CPU 采集时间与整帧时间。它不改变任何光照参数，只影响这一帧最多收录几盏灯。</p>
     *
     * @return 是否处于分档计时状态，缺省 false
     */
    public static boolean isScreenSpaceLightTiming() {
        return SCREEN_SPACE_LIGHT_TIMING.get();
    }
}

