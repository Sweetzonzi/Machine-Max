package io.github.sweetzonzi.machine_max.common.control;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import jme3utilities.math.MyQuaternion;

/**
 * 汽车转向辅助力的纯力学计算工具。
 * <p>仅计算世界坐标系下的力向量，不访问刚体或物理世界；施力条件与执行时机由车控子系统负责。</p>
 */
public final class SteeringAssist {
    private SteeringAssist() {
    }

    /**
     * 根据车控所在刚体的质量、局部前向车速及带符号期望转向半径计算辅助侧向力。
     * <p>力的大小为倍率乘以刚体质量与前向车速平方之积，再除以半径绝对值；
     * 方向固定沿刚体局部侧向轴，倒车时不改变相对于车身的左右方向。</p>
     * <p>本方法不施加力、不限制辅助加速度；任意线程均可调用，但输入和输出向量由调用方独占。</p>
     *
     * @param multiplier 辅助倍率，无量纲；须为正有限数，1 表示刚体自身理论向心力的全部
     * @param bodyMass 车控所在刚体的实时质量（kg），须为正有限数，不含其他刚体的质量
     * @param forwardSpeed 车体局部前向速度（m/s），前进为正、倒车为负；大小参与向心力计算
     * @param signedRadius 期望转向半径（m），左转为正、右转为负；须为非零有限数
     * @param bodyRotation 刚体局部坐标系到世界坐标系的姿态
     * @param store 力向量的输出容器（N）
     * @return 施力方向及力的大小通过有效性检查并写入 {@code store} 时返回 {@code true}；
     * 禁用、输入退化或力溢出时返回 {@code false}，输出容器保持不变
     */
    public static boolean calculateForce(float multiplier, float bodyMass, float forwardSpeed,
                                         float signedRadius, Quaternion bodyRotation, Vector3f store) {
        if (!(multiplier > 0f) || !(bodyMass > 0f) || !Float.isFinite(forwardSpeed)
                || !Float.isFinite(signedRadius) || signedRadius == 0f) return false;
        double force = (double) multiplier * bodyMass * forwardSpeed * forwardSpeed / Math.abs(signedRadius);
        if (force == 0.0 || !Double.isFinite(force) || force > Float.MAX_VALUE) return false;
        // 正半径对应局部 -X，负半径对应局部 +X；方向不依赖侧滑速度或倒车状态。
        float signedForce = (float) (signedRadius > 0f ? -force : force);
        MyQuaternion.rotate(bodyRotation, Vector3f.UNIT_X, store).multLocal(signedForce);
        return true;
    }
}
