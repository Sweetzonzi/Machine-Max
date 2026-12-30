package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OLocator;
import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 单个安装位的物理线程采样器。只缓存模型骨骼链，每次读取最近一次混合完成的局部动画。 */
final class PhysicsLocatorSampler {
    @Nullable private OLocator locator;
    private List<OBone> chain = List.of();

    /**
     * 物理线程采样定位器相对宿主刚体的位姿。起始骨的运动由刚体提供，模型换代时按定位器身份重建父链。
     *
     * @param host 该安装位所属的子零件
     * @param name 主定位器名
     * @return 含动画的刚体局部位姿，平移单位为米。模型或挂点不可用、没有动画增量时返回 null，调用方使用绑定姿态
     */
    @Nullable
    Transform sample(@Nullable SubPart host, @Nullable String name) {
        if (host == null || host.isRemoved || name == null || name.isEmpty()) return null;
        var model = host.part.modelController.getModel();
        if (model == null) return null;
        var current = model.getOrigin().getLocators().get(name);
        if (current == null) return null;
        if (current != locator) {
            chain = JointTargetSampler.locatorBoneChain(current, host.attr.startBone);
            locator = current;
        }
        return JointTargetSampler.animatedSubPartLocator(current, chain, host.attr.startBone,
                model.getPose()::getPhysicsLocalTransform, host.attr.getScale(), host.getLocalMassCenterTransform());
    }
}
