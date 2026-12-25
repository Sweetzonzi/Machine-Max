package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.anim.AnimController;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.animation.anim.origin.Loop;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.anim.origin.OBoneAnimation;
import cn.solarmoon.spark_core.util.SparkMathKt;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 物理线程从座椅 {@code Part} 的 {@link AnimController} 或兜底 {@link OAnimation} 单点采样后发布的只读乘员骨骼快照。
 *
 * @param bones 不可变映射，键为无前后缀的规范 YSM 骨骼名（供未来 YSM 与下游 {@code ARMS-Core} 消费）
 * @param vanillaBones 不可变映射，键为无前后缀的原版 {@code HumanoidModel} 小写骨骼名（供原版玩家与人形生物消费）
 * @param hasAllBodyPosition 本步轨道是否命中 {@code AllBody}
 * @param allBodyPositionSeatMeters 已按 {@code seatPartScale * passengerScale} 换算到座椅局部米制的 {@code AllBody} 平移
 * @param seatPartScale 座椅所在子零件的变体缩放倍率
 * @param passengerScale 座椅静态属性配置的乘客缩放倍率
 */
public record SeatPassengerPose(
        Map<String, KeyAnimData> bones,
        Map<String, KeyAnimData> vanillaBones,
        boolean hasAllBodyPosition,
        Vec3 allBodyPositionSeatMeters,
        float seatPartScale,
        Vec3 passengerScale
) {
    public static final SeatPassengerPose EMPTY = new SeatPassengerPose(
            Map.of(), Map.of(), false, Vec3.ZERO, 1f, new Vec3(1, 1, 1));

    /** 兼容 5 参构造器（无显式原版骨骼轨道）。 */
    public SeatPassengerPose(
            Map<String, KeyAnimData> bones,
            boolean hasAllBodyPosition,
            Vec3 allBodyPositionSeatMeters,
            float seatPartScale,
            Vec3 passengerScale
    ) {
        this(bones, Map.of(), hasAllBodyPosition, allBodyPositionSeatMeters, seatPartScale, passengerScale);
    }

    public SeatPassengerPose {
        bones = bones.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(bones));
        vanillaBones = vanillaBones.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(vanillaBones));
        allBodyPositionSeatMeters = allBodyPositionSeatMeters == null ? Vec3.ZERO : allBodyPositionSeatMeters;
        passengerScale = passengerScale == null ? new Vec3(1, 1, 1) : passengerScale;
    }

    /** 本步是否存在至少一条有效 YSM 乘员轨道。 */
    public boolean hasTracks() {
        return !bones.isEmpty();
    }

    /** 本步是否存在至少一条显式原版 {@code HumanoidModel} 乘员轨道。 */
    public boolean hasVanillaTracks() {
        return !vanillaBones.isEmpty();
    }

    /** 本步是否存在任意（YSM 或原版）乘员轨道。 */
    public boolean hasAnyTracks() {
        return !bones.isEmpty() || !vanillaBones.isEmpty();
    }

    /** 按规范无后缀 YSM 骨骼名查询本步混合变换。 */
    @Nullable
    public KeyAnimData bone(String canonicalName) {
        return bones.get(canonicalName);
    }

    /** 按无后缀原版 {@code HumanoidModel} 小写骨骼名查询本步混合变换。 */
    @Nullable
    public KeyAnimData vanillaBone(String name) {
        return vanillaBones.get(name);
    }

    /**
     * 物理线程调用：按规范词表与前后缀从座椅 {@link AnimController} 采样乘员骨骼变换（同时采样 YSM 与原版词表）。
     * <p>严禁在主线程或渲染线程调用：底层 {@link AnimController#blendBone(String)} 复用实例临时缓冲。</p>
     */
    public static SeatPassengerPose sample(
            AnimController controller,
            String prefix,
            String suffix,
            float seatPartScale,
            Vec3 passengerScale
    ) {
        if (controller == null) return EMPTY;
        Map<String, KeyAnimData> sampled = null;
        for (String canonical : SeatPassengerBones.CANONICAL) {
            String track = SeatPassengerBones.trackName(canonical, prefix, suffix);
            if (!controller.hasTransformContribution(track)) continue;
            if (sampled == null) sampled = new LinkedHashMap<>();
            sampled.put(canonical, controller.blendBone(track));
        }
        Map<String, KeyAnimData> vanilla = null;
        for (String boneName : SeatPassengerBones.VANILLA_HUMANOID) {
            String track = SeatPassengerBones.trackName(boneName, prefix, suffix);
            if (!controller.hasTransformContribution(track)) continue;
            if (vanilla == null) vanilla = new LinkedHashMap<>();
            vanilla.put(boneName, controller.blendBone(track));
        }
        if ((sampled == null || sampled.isEmpty()) && (vanilla == null || vanilla.isEmpty())) {
            return EMPTY;
        }
        return build(
                sampled == null ? Map.of() : sampled,
                vanilla == null ? Map.of() : vanilla,
                seatPartScale,
                passengerScale
        );
    }

    /**
     * 物理线程调用：直接按双词表采样单个兜底 {@link OAnimation}（不经过宿主 {@link AnimController} 图层）。
     * <p>与 {@link cn.solarmoon.spark_core.animation.anim.AnimLayer#blendBone(String)} 保持同一坐标系、弧度与米制口径。</p>
     */
    public static SeatPassengerPose sampleFromAnimation(
            @Nullable OAnimation animation,
            @Nullable AnimInstance evalContext,
            float sampleTime,
            float seatPartScale,
            Vec3 passengerScale
    ) {
        if (animation == null || evalContext == null) return EMPTY;
        float len = animation.getAnimationLength();
        float t = (animation.getLoop() == Loop.TRUE && len > 0f && Float.isFinite(len))
                ? sampleTime % len
                : sampleTime;
        if (!Float.isFinite(t) || t < 0f) t = 0f;

        Map<String, KeyAnimData> sampled = null;
        for (String canonical : SeatPassengerBones.CANONICAL) {
            OBoneAnimation boneAnim = animation.getBoneAnimation(canonical);
            if (boneAnim == null || !boneAnim.getHasTransform()) continue;
            if (sampled == null) sampled = new LinkedHashMap<>();
            sampled.put(canonical, new KeyAnimData(
                    SparkMathKt.toVec3(boneAnim.getAnimPosAt(t, evalContext)),
                    SparkMathKt.toVec3(boneAnim.getAnimRotAt(t, evalContext)),
                    SparkMathKt.toVec3(boneAnim.getAnimScaleAt(t, evalContext))
            ));
        }
        Map<String, KeyAnimData> vanilla = null;
        for (String boneName : SeatPassengerBones.VANILLA_HUMANOID) {
            OBoneAnimation boneAnim = animation.getBoneAnimation(boneName);
            if (boneAnim == null || !boneAnim.getHasTransform()) continue;
            if (vanilla == null) vanilla = new LinkedHashMap<>();
            vanilla.put(boneName, new KeyAnimData(
                    SparkMathKt.toVec3(boneAnim.getAnimPosAt(t, evalContext)),
                    SparkMathKt.toVec3(boneAnim.getAnimRotAt(t, evalContext)),
                    SparkMathKt.toVec3(boneAnim.getAnimScaleAt(t, evalContext))
            ));
        }
        if ((sampled == null || sampled.isEmpty()) && (vanilla == null || vanilla.isEmpty())) {
            return EMPTY;
        }
        return build(
                sampled == null ? Map.of() : sampled,
                vanilla == null ? Map.of() : vanilla,
                seatPartScale,
                passengerScale
        );
    }

    private static SeatPassengerPose build(
            Map<String, KeyAnimData> sampled,
            Map<String, KeyAnimData> vanilla,
            float seatPartScale,
            Vec3 passengerScale
    ) {
        KeyAnimData allBody = sampled.get("AllBody");
        boolean hasAllBody = allBody != null;
        Vec3 pScale = passengerScale == null ? new Vec3(1, 1, 1) : passengerScale;
        Vec3 allBodyPosMeters = Vec3.ZERO;
        if (hasAllBody) {
            Vec3 raw = allBody.getPosition();
            allBodyPosMeters = new Vec3(
                    raw.x * seatPartScale * pScale.x,
                    raw.y * seatPartScale * pScale.y,
                    raw.z * seatPartScale * pScale.z
            );
        }
        return new SeatPassengerPose(sampled, vanilla, hasAllBody, allBodyPosMeters, seatPartScale, pScale);
    }
}
