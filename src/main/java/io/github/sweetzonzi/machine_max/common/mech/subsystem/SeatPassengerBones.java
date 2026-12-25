package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import java.util.List;

/**
 * 座椅乘员姿态总线使用的规范 YSM 骨骼词表（19 根核心骨骼 + 2 根可选足底）。
 */
public final class SeatPassengerBones {
    public static final List<String> CANONICAL = List.of(
            "Root", "AllBody", "UpBody", "UpperBody", "AllHead", "Head", "DownBody",
            "LeftArm", "LeftForeArm", "LeftHand",
            "RightArm", "RightForeArm", "RightHand",
            "LeftLeg", "LeftLowerLeg", "LeftFoot",
            "RightLeg", "RightLowerLeg", "RightFoot",
            "LeftSole", "RightSole"
    );

    /**
     * 原版 {@code HumanoidModel} / {@code PlayerModel} 规范骨骼词表（全小写，与原版 {@code PartNames} 一致）。
     * 与帕斯卡命名的 YSM 词表 {@link #CANONICAL} 区分大小写，可安全共存于同一份动画文件。
     */
    public static final List<String> VANILLA_HUMANOID = List.of(
            "root", "body", "head",
            "left_arm", "right_arm",
            "left_leg", "right_leg"
    );

    private SeatPassengerBones() {
    }

    /**
     * 按座椅声明的可选前后缀拼出动画集中的实际轨道名。
     */
    public static String trackName(String canonicalName, String prefix, String suffix) {
        String p = prefix == null ? "" : prefix;
        String s = suffix == null ? "" : suffix;
        return p + canonicalName + s;
    }
}
