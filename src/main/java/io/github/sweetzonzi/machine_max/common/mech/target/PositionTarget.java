package io.github.sweetzonzi.machine_max.common.mech.target;

import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;

/**
 * 在所属世界内装订的一次性坐标。不可变值本身就能作为身份，既不参与搜索也不接受主锁。
 * @param position 有限的世界坐标，格
 */
public record PositionTarget(Vec3 position) implements Target, TargetIdentity {
    public PositionTarget {
        if (!Double.isFinite(position.x) || !Double.isFinite(position.y) || !Double.isFinite(position.z)) {
            throw new IllegalArgumentException("位置目标坐标无效");
        }
    }

    @Override
    public TargetType<PositionTarget, PositionTarget> type() {
        return TargetTypes.POSITION;
    }

    @Override
    public Component label() {
        return Component.literal(position.toString());
    }

    @Override
    public Vec3 point(Number partialTick) {
        return position;
    }

    @Override
    public boolean isLockable() {
        return false;
    }

    /** {@inheritDoc} */
    @Override
    public boolean sample(float partialTick, TargetSample out) {
        return out.set(position.x, position.y, position.z, 0, 0, 0);
    }

    /** {@inheritDoc} */
    @Override
    public boolean samplePhysics(TargetSample out) {
        return out.set(position.x, position.y, position.z, 0, 0, 0);
    }
}
