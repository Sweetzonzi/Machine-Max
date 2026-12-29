package io.github.sweetzonzi.machine_max.common.control;

import io.github.sweetzonzi.machine_max.common.mech.energy.MechPower;

import java.util.HashMap;
import java.util.Map;

/**
 * 功率传递对照台架的开放差速算法，供转弯、反拖和能量预算实验使用。
 * <p>
 * 理想开放差速器不约束各输出端转速相等，而是保证各端折算到输入侧的扭矩相等，
 * 且输出端总功率与输入功率守恒：
 * <ul>
 *     <li><b>驱动或零功率（{@code totalPower >= 0}）</b>：将各有效输出端的实测转速折算到输入侧
 *     {@code mapped_i = feedback_i * ratio_i}，以均值偏移 {@code delta_i = mapped_i - meanSpeed}
 *     调节各端输入侧目标转速 {@code effInputSpeed_i = inputSpeed + delta_i}，使转弯时外侧快轮的
 *     目标轴速随之抬升、内侧慢轮随之下降，避免末端速度电机把自然差速快转的外侧车轮向平均轴速反拖制动。
 *     有效输入侧转速保持与 {@code inputSpeed} 同号并钳位到
 *     {@code [MIN_EFF_SPEED_SCALE, MAX_EFF_SPEED_SCALE] * |inputSpeed|}，防止内侧车轮反转、
 *     趋零或单轮剧烈空转时出现换号、除零或速度发散；功率按 {@code |effInputSpeed_i|} 占总和的比例分配，
 *     保证末端按 {@code power_i / |speed_i|} 还原的输入侧等效扭矩严格相等且总功率守恒。</li>
 *     <li><b>下坡超转</b>：当全部车轮均快于 {@code inputSpeed} 时，均值偏移保持各端目标低于各自实测轮速，
 *     所有驱动轮仍正常受到发动机制动约束。</li>
 *     <li><b>负功率（{@code totalPower < 0}）</b>：末端执行器将目标速度归零并以 {@code |power_i / speed_i|}
 *     施加制动扭矩；此时按有效端数均分功率并沿 {@code inputSpeed / ratio_i} 下发轴速，确保各端制动力矩均匀。</li>
 *     <li><b>非有限反馈兜底</b>：任一有效输出端反馈或其折算轴速非有限时，退回等分直通分配，
 *     避免异常读数污染其余正常车轮。</li>
 * </ul>
 */
public final class OpenDifferential {
    /** 输入轴转速的数值下限(rad/s)：低于该值时功率链视为没有确定的扭矩，返回空分配。 */
    public static final float MIN_INPUT_SPEED = 1e-6f;
    /** 有效输入侧目标转速相对 {@code |inputSpeed|} 的下限倍率，防止内侧车轮换号或趋零导致扭矩还原失真。 */
    public static final float MIN_EFF_SPEED_SCALE = 0.25f;
    /** 有效输入侧目标转速相对 {@code |inputSpeed|} 的上限倍率，约束单轮剧烈空转时的速度上界。 */
    public static final float MAX_EFF_SPEED_SCALE = 2.0f;

    private OpenDifferential() {
    }

    /**
     * 计算开放差速器各有效输出端的机械功率与目标轴速。
     *
     * @param totalPower 输入功率(W)
     * @param inputSpeed 输入轴目标转速(rad/s，有符号)
     * @param ratios     各输出端名称到减速比的映射；缺失、零或非有限减速比的端不参与分配
     * @param feedbacks  各输出端当前原始反馈转速(rad/s，不乘减速比)
     * @return 有效输出端名称到 {@link MechPower} 的映射；输入无效或无有效输出端时返回空映射
     */
    public static Map<String, MechPower> distribute(
            float totalPower,
            float inputSpeed,
            Map<String, Float> ratios,
            Map<String, Float> feedbacks
    ) {
        if (!Float.isFinite(totalPower)
                || !Float.isFinite(inputSpeed)
                || Math.abs(inputSpeed) < MIN_INPUT_SPEED
                || ratios == null || ratios.isEmpty()
                || feedbacks == null || feedbacks.isEmpty()) {
            return Map.of();
        }

        int activeCount = 0;
        boolean allFeedbackFinite = true;
        double mappedSum = 0.0;
        for (var entry : feedbacks.entrySet()) {
            Float ratioObj = ratios.get(entry.getKey());
            if (ratioObj == null) continue;
            float ratio = ratioObj;
            if (!Float.isFinite(ratio) || ratio == 0f) continue;

            activeCount++;
            Float fbObj = entry.getValue();
            if (fbObj == null || !Float.isFinite(fbObj)) {
                allFeedbackFinite = false;
            } else {
                double mapped = (double) fbObj * ratio;
                if (!Double.isFinite(mapped)) {
                    allFeedbackFinite = false;
                } else {
                    mappedSum += mapped;
                }
            }
        }

        if (activeCount == 0) {
            return Map.of();
        }

        // 负功率反拖或反馈存在非有限值时按有效端数均分，保持制动扭矩均匀且数值安全
        if (totalPower < 0f || !allFeedbackFinite) {
            return distributeEqual(totalPower, inputSpeed, ratios, feedbacks, activeCount);
        }

        double meanSpeed = mappedSum / activeCount;
        double sign = Math.signum(inputSpeed);
        double absInput = Math.abs((double) inputSpeed);
        double minMag = absInput * MIN_EFF_SPEED_SCALE;
        double maxMag = absInput * MAX_EFF_SPEED_SCALE;

        Map<String, Double> effSpeedMags = new HashMap<>(activeCount * 2);
        double totalEffMag = 0.0;
        for (var entry : feedbacks.entrySet()) {
            String name = entry.getKey();
            Float ratioObj = ratios.get(name);
            if (ratioObj == null) continue;
            float ratio = ratioObj;
            if (!Float.isFinite(ratio) || ratio == 0f) continue;

            double mapped = (double) entry.getValue() * ratio;
            double delta = mapped - meanSpeed;
            // effInputSpeed = inputSpeed + delta = sign * (absInput + sign * delta)
            double signedEffMag = absInput + sign * delta;
            double clampedMag = Math.clamp(signedEffMag, minMag, maxMag);
            effSpeedMags.put(name, clampedMag);
            totalEffMag += clampedMag;
        }

        Map<String, MechPower> outputs = new HashMap<>(activeCount * 2);
        for (var entry : effSpeedMags.entrySet()) {
            String name = entry.getKey();
            float ratio = ratios.get(name);
            double clampedMag = entry.getValue();
            float power = totalPower == 0f ? 0f : (float) ((double) totalPower * (clampedMag / totalEffMag));
            float speed = (float) ((sign * clampedMag) / ratio);
            outputs.put(name, new MechPower(power, speed));
        }
        return outputs;
    }

    private static Map<String, MechPower> distributeEqual(
            float totalPower,
            float inputSpeed,
            Map<String, Float> ratios,
            Map<String, Float> feedbacks,
            int activeCount
    ) {
        Map<String, MechPower> outputs = new HashMap<>(activeCount * 2);
        float powerEach = totalPower == 0f ? 0f : totalPower / activeCount;
        for (String name : feedbacks.keySet()) {
            Float ratioObj = ratios.get(name);
            if (ratioObj == null) continue;
            float ratio = ratioObj;
            if (!Float.isFinite(ratio) || ratio == 0f) continue;
            outputs.put(name, new MechPower(powerEach, inputSpeed / ratio));
        }
        return outputs;
    }
}
