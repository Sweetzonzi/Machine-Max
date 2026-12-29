package io.github.sweetzonzi.machine_max.common.mech.projectile.component.guidance;

import com.jme3.math.Vector3f;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * 纯追踪制导律（注册名 {@code machine_max:pure_pursuit}）。
 * <p>
 * 指令为"把速度矢量朝视线方向转"：
 * <pre>
 * θ      = acos(clamp(v̂·r̂, −1, 1))            // 航向误差
 * n̂      = normalize(v̂ × r̂)                   // 转弯轴
 * ω_cmd  = turn_gain · θ                       // 一阶航向控制（rad/s）
 * a_cmd  = (n̂ · ω_cmd) × v                     // 幅值 ω_cmd·|v|，方向垂直于 v
 * </pre>
 * 增益越大越贴视线。本律只给无约束指令，过载/转率限幅与诱导阻力由
 * {@link AuthorityLimits} 施加（见 {@link GuidanceLaw#computeAcceleration}）。
 *
 * @param turnGain 航向增益（1/s），默认 3.0
 * @param limits   可用过载包线等限幅参数，缺省 {@link AuthorityLimits#DEFAULT}
 */
public record PurePursuitGuidance(float turnGain, AuthorityLimits limits) implements GuidanceLaw {

    /** 视线长度或转弯轴幅值（sinθ）低于此值时按几何退化处理。 */
    private static final float GEOMETRY_EPS = 1e-5f;

    public static final MapCodec<PurePursuitGuidance> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
        Codec.FLOAT.optionalFieldOf("turn_gain", 3.0f)
            .forGetter(PurePursuitGuidance::turnGain),
        AuthorityLimits.CODEC.optionalFieldOf("limits", AuthorityLimits.DEFAULT)
            .forGetter(PurePursuitGuidance::limits)
    ).apply(instance, PurePursuitGuidance::new));

    @Override
    public MapCodec<? extends GuidanceLaw> codec() {
        return CODEC;
    }

    /**
     * 物理线程计算无约束指令加速度。目标恰在正后方时转弯平面不唯一，
     * 允许回转的弹种选定一个平面起转，视线偏离速度轴后按实际视线转弯。
     * @param ctx 本步弹体、目标与回转许可
     * @param out 指令加速度（米/秒²），重合、低速、已对准或无可用转弯轴时清零
     * @return 本步是否产生有效转向指令
     */
    @Override
    public boolean computeCommandAcceleration(GuidanceContext ctx, Vector3f out) {
        out.set(0f, 0f, 0f);

        float rx = ctx.targetX() - ctx.posX();
        float ry = ctx.targetY() - ctx.posY();
        float rz = ctx.targetZ() - ctx.posZ();
        float distance = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (distance < GEOMETRY_EPS) return false;

        float vx = ctx.velX(), vy = ctx.velY(), vz = ctx.velZ();
        float speed = (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (speed < MIN_SPEED) return false;

        float invDistance = 1f / distance;
        float invSpeed = 1f / speed;
        float rhatX = rx * invDistance, rhatY = ry * invDistance, rhatZ = rz * invDistance;
        float vhatX = vx * invSpeed, vhatY = vy * invSpeed, vhatZ = vz * invSpeed;

        // 转弯轴 = v̂ × r̂，其幅值即 sinθ
        float axisX = vhatY * rhatZ - vhatZ * rhatY;
        float axisY = vhatZ * rhatX - vhatX * rhatZ;
        float axisZ = vhatX * rhatY - vhatY * rhatX;
        float cosTheta = Math.clamp(vhatX * rhatX + vhatY * rhatY + vhatZ * rhatZ, -1.0f, 1.0f);
        float axisSq = axisX * axisX + axisY * axisY + axisZ * axisZ;
        if (axisSq < GEOMETRY_EPS * GEOMETRY_EPS) {
            if (cosTheta >= 0f || !ctx.turnAtOpposition()) return false;
            // 从世界 Y、X 轴中选与速度更垂直的一根做叉积，水平飞行优先向上，竖直飞行向 +X。
            if (Math.abs(vhatY) <= Math.abs(vhatX)) {
                axisX = -vhatZ;
                axisY = 0f;
                axisZ = vhatX;
            } else {
                axisX = 0f;
                axisY = vhatZ;
                axisZ = -vhatY;
            }
            axisSq = axisX * axisX + axisY * axisY + axisZ * axisZ;
        }
        float theta = (float) Math.acos(cosTheta);
        float omega = turnGain * theta;

        float invAxisLength = 1f / (float) Math.sqrt(axisSq);
        float normX = axisX * invAxisLength, normY = axisY * invAxisLength, normZ = axisZ * invAxisLength;

        // (n̂ · ω) × v
        out.set(
            (normY * vz - normZ * vy) * omega,
            (normZ * vx - normX * vz) * omega,
            (normX * vy - normY * vx) * omega
        );
        return out.lengthSquared() > 1e-12f;
    }
}
