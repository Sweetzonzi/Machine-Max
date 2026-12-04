package io.github.sweetzonzi.machine_max.common.attachment;

import com.mojang.serialization.Codec;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractGroundControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.StringRepresentable;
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

    /** 无人驾驶的载具代理只表示操控来源，不使用个人驾驶偏好。 */
    @Nullable
    private static ControlPreferenceAttachment driverPreferences(AbstractGroundControllerSubsystem groundController) {
        var controller = groundController.getController();
        return controller == null || controller instanceof MMVehicleEntity
                ? null : controller.getData(MMAttachments.getCONTROL_PREFERENCE());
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

    public static boolean shouldAutoSwitchGear(AbstractGroundControllerSubsystem groundController) {
        var data = driverPreferences(groundController);
        if (data == null) return !groundController.isManualGearShift();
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
     * 判断是否启用分离模式（W=油门, S=刹车，油门刹车解耦）。
     * 服务端入口，从玩家 Attachment 读取。
     *
     * @param ctrl 车辆控制器子系统
     * @return true=分离模式, false=意图模式
     */
    public static boolean shouldRawThrottleBrake(AbstractGroundControllerSubsystem ctrl) {
        var data = driverPreferences(ctrl);
        return data == null ? ctrl.isSeparateThrottleBrake() : data.groundSeparateThrottleBrake;
    }

    @Override
    public @NotNull String getSerializedName() {
        return name().toLowerCase();
    }
}
