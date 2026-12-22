package io.github.sweetzonzi.machine_max.common.attachment;

import com.mojang.serialization.Codec;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractGroundControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.entity.player.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public enum ControlPreference implements StringRepresentable {
    FOLLOW_VEHICLE,
    ALWAYS_ENABLED,
    ALWAYS_DISABLED;

    public static final Codec<ControlPreference> CODEC = StringRepresentable.fromEnum(ControlPreference::values);
    public static final StreamCodec<FriendlyByteBuf, ControlPreference> STREAM_CODEC =
            StreamCodec.of(
                    (buf, value) -> buf.writeUtf(value.name()),   // 编码：写入名称
                    buf -> ControlPreference.valueOf(buf.readUtf()) // 解码：读取名称并转换
            );

    /** 只有玩家有个人驾驶偏好；AI 代理与被骑乘的其它生物都没有，一律按无人驾驶处理。 */
    @Nullable
    private static ControlPreferenceAttachment driverPreferences(AbstractGroundControllerSubsystem groundController) {
        return groundController.getController() instanceof Player player
                ? player.getData(MMAttachments.getCONTROL_PREFERENCE()) : null;
    }

    public static boolean shouldAutoHandBrake(AbstractGroundControllerSubsystem groundController) {
        var data = driverPreferences(groundController);
        if (data == null) return groundController.isAutoHandBrakeEnabled();
        return switch (data.groundHandBrakePreference) {
            case ALWAYS_ENABLED -> true;
            case ALWAYS_DISABLED -> false;
            default -> groundController.isAutoHandBrakeEnabled();
        };
    }

    public static boolean shouldDriftAssist(CarControllerSubsystem groundController) {
        var data = driverPreferences(groundController);
        if (data == null) return groundController.getAttr().getStaticAttribute().isDriftAssist();
        return switch (data.groundDriftPreference) {
            case ALWAYS_ENABLED -> true;
            case ALWAYS_DISABLED -> false;
            default -> groundController.getAttr().getStaticAttribute().isDriftAssist();
        };
    }

    public static boolean shouldFollowPose(SeatSubsystem groundController) {
        return switch (MMClientConfig.getGroundPosePreference()) {
            case ALWAYS_ENABLED -> true;
            case ALWAYS_DISABLED -> false;
            default -> groundController.getAttr().getStaticAttribute().getViews().followVehicle();
        };
    }

    /**
     * 判断该车控此刻有没有人类驾驶者：席位上的操作者是玩家为真，其余一律为假。
     * <p>
     * 这是驾驶输入契约的总开关：字节形状、方向推断、反向裁剪与换挡权都由它派生一次，
     * 车型不参与决定。判的是实体类型而不是“有没有偏好数据”——坐到驾驶位的生物不一定是玩家，
     * 它没有偏好可读，也没有按键去拨挡，与 AI 代理一样要按“能被驾驶”的形态工作。
     *
     * @param groundController 车控子系统
     * @return 操作者是玩家时返回 true
     */
    public static boolean hasHumanDriver(AbstractGroundControllerSubsystem groundController) {
        return groundController.getController() instanceof Player;
    }

    /**
     * 自动换挡权：无人驾驶一律自动，有人驾驶按玩家偏好、其次按车型的 {@code manual_gear_shift}。
     * <p>
     * 手动挡型号对 AI 视作自动挡——无人驾驶时没有驾驶者去拨挡，不接管就只有最低前进挡可用。
     *
     * @param groundController 车控子系统
     * @return true 表示这一拍允许车控自己换挡
     */
    public static boolean shouldAutoSwitchGear(AbstractGroundControllerSubsystem groundController) {
        var data = driverPreferences(groundController);
        if (data == null) return true;
        return switch (data.groundGearPreference) {
            case ALWAYS_ENABLED -> true;
            case ALWAYS_DISABLED -> false;
            default -> !groundController.isManualGearShift();
        };
    }

    public static boolean shouldLimitSpeedTurning(CarControllerSubsystem groundController) {
        var data = driverPreferences(groundController);
        return data == null || data.groundSpeedTurningLimitPreference;
    }

    /**
     * 判断纵向两格是否按分离踏板解释（{@code [2]} 油门、{@code 冲突[2]} 制动）。
     * 双端共用入口，从驾驶者玩家的 Attachment 读取。
     * <p>
     * 有人驾驶读玩家的分离模式偏好；无人驾驶没有偏好可读，固定按分离踏板工作——
     * 那是控制器唯一能表达“这一拍踩多少油门、踩多少刹车”的字节形状，不需要驾驶者去配置。
     *
     * @param ctrl 车辆控制器子系统
     * @return true=分离踏板, false=意图模式（有符号纵向输入）
     */
    public static boolean shouldRawThrottleBrake(AbstractGroundControllerSubsystem ctrl) {
        var data = driverPreferences(ctrl);
        return data == null || data.groundSeparateThrottleBrake;
    }

    @Override
    public @NotNull String getSerializedName() {
        return name().toLowerCase();
    }
}
