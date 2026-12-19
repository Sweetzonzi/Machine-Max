package io.github.sweetzonzi.machine_max.common.mech.vehicle.connector;

import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.connector.ConnectorAttr;

import java.util.Arrays;

public class AdvancedConnector extends AbstractConnector {
    private float[] animationTargets;

    public AdvancedConnector(String name, ConnectorAttr attr, SubPart subPart, Transform subPartTransform) {
        super(name, attr, subPart, subPartTransform);
    }

    /**
     * 物理线程记录关节坐标下的动画目标。正向运动学需要区分动画目标与被动弹簧的自然姿态。
     *
     * @param axis 自由度序号，范围 0～5
     * @param target 截入限位的目标（m 或 rad），释放该轴时传入 NaN
     */
    public void setAnimationTarget(int axis, float target) {
        if (animationTargets == null) {
            animationTargets = new float[6];
            Arrays.fill(animationTargets, Float.NaN);
        }
        animationTargets[axis] = target;
    }

    /**
     * 物理线程读取当前关节的动画目标，供支撑几何等姿态计算使用。
     *
     * @param axis 自由度序号，范围 0～5
     * @return 平动目标（m）或转角目标（rad），该轴未受动画控制时返回 NaN
     */
    public float animationTarget(int axis) {
        return animationTargets == null ? Float.NaN : animationTargets[axis];
    }
}
