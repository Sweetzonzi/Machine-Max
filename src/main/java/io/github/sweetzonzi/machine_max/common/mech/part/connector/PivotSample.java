package io.github.sweetzonzi.machine_max.common.mech.part.connector;

import com.jme3.bullet.joints.New6Dof;
import com.jme3.math.Vector3f;

/** 单个连接点的线程局部读数。仅保存关节标识，避免线程长期持有关节及其宿主。 */
final class PivotSample {
    private final Vector3f offset = new Vector3f();
    private final Vector3f angles = new Vector3f();
    private long jointId;
    private long stamp;
    private boolean hasOffset;
    private boolean hasAngles;

    /**
     * 主线程或物理线程首次请求某个物理量时读取整个向量。换关节时同一刻内也要重新读取。
     *
     * @param joint 本次查询捕获的关节
     * @param axis 轴号，XYZ 分别为 0～2
     * @param rotation 是否读取旋转角
     * @param tick 当前时钟的采样标记
     * @return 角度（度）或位移（米）
     */
    float read(New6Dof joint, int axis, boolean rotation, long tick) {
        long id = joint.nativeId();
        if (jointId != id || stamp != tick) {
            jointId = id;
            stamp = tick;
            hasOffset = hasAngles = false;
        }
        if (rotation) {
            if (!hasAngles) {
                joint.getAngles(angles).multLocal((float) (180f / Math.PI));
                hasAngles = true;
            }
            return angles.get(axis);
        }
        if (!hasOffset) {
            joint.getPivotOffset(offset);
            hasOffset = true;
        }
        return offset.get(axis);
    }
}
