package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.function.BiPredicate;

/** 火控的视线几何。所有位置均为世界坐标，距离单位为格。 */
final class WeaponAim {
    private WeaponAim() {}

    /**
     * 物理线程以炮口为起点投影解算方向，并按座椅局部俯仰、偏航叠加一次微调。
     * 指向与开火门消费同一个世界点，扳机和频道优先级沿用操作者的输入。
     *
     * @param aim 当前物理步的胜出输入，普通相对角不作为锁定微调
     * @param origin 参考管炮口位置，单位为格
     * @param target 锁定或测距点，单位为格
     * @param direction 反解给出的世界单位方向
     * @param mount 有锁定微调时的座椅挂点位姿，没有微调时为空
     * @return 可直接用于机构驱动、瞄准门和发射器请求的完整决策
     */
    static AimInputSignal corrected(AimInputSignal aim, Vec3 origin, Vec3 target, Vec3 direction,
                                    @Nullable Transform mount) {
        Vec3 point = origin.add(direction.scale(origin.distanceTo(target)));
        if (mount != null && aim.targetMode) {
            Vec3 anchor = SparkMathKt.toVec3(mount.getTranslation());
            var rotation = mount.getRotation();
            Vec2 angles = ViewMath.inherit(rotation, anchor, point).add(aim.relativeAim);
            point = ViewMath.follow(rotation, angles, anchor, anchor.distanceTo(point)).focusPoint();
        }
        return new AimInputSignal(point, Vec2.ZERO, AimTargetState.Mode.WORLD, aim.firing, aim.priority, aim.targetMode);
    }

    /**
     * 物理线程核对手动瞄准方向。客户端在游戏 tick 末投递下一次观察输入，允许一毫弧度的采样差。
     *
     * @param origin 解算时的炮口位置
     * @param sampled 解算时的手动瞄准点，缺少测距来源时为空
     * @param live 本步实际收到的瞄准点
     * @return 两次方向近似重合时为真，视线突变或缺少采样时为假
     */
    static boolean sameDirection(Vec3 origin, @Nullable Vec3 sampled, Vec3 live) {
        return sampled != null && (sampled.equals(live)
                || sampled.subtract(origin).normalize().distanceToSqr(live.subtract(origin).normalize()) <= 1e-6);
    }

    /**
     * 主线程在区块网格上按穿越顺序截断观察射线，防止远距离测距触发区块加载。
     *
     * @param from 视点位置
     * @param direction 观察射线的世界单位方向
     * @param range 最大查询长度，单位为格，须为有限值
     * @param loaded 以区块 X、Z 坐标判断是否已加载，不能触发加载
     * @return 可查询的射线长度，单位为格，起点未加载或区间为空时为零
     */
    static double loadedLength(Vec3 from, Vec3 direction, double range, BiPredicate<Integer, Integer> loaded) {
        if (!(range > 0) || !Double.isFinite(range)) return 0;
        // 与原版方块遍历一致，在两端沿射线外扩段长的 1e-7，覆盖恰好位于区块边界的端点。
        double padding = range * 1e-7;
        int x = (int) Math.floor((from.x - direction.x * padding) / 16);
        int z = (int) Math.floor((from.z - direction.z * padding) / 16);
        int sx = (int) Math.signum(direction.x), sz = (int) Math.signum(direction.z);
        double stepX = 16 / Math.abs(direction.x), stepZ = 16 / Math.abs(direction.z);
        double tx = sx == 0 ? Double.POSITIVE_INFINITY : (16.0 * (sx > 0 ? x + 1 : x) - from.x) / direction.x;
        double tz = sz == 0 ? Double.POSITIVE_INFINITY : (16.0 * (sz > 0 ? z + 1 : z) - from.z) / direction.z;
        double start = 0;
        while (start <= range + padding) {
            if (!loaded.test(x, z)) return Math.max(0, start - start * 1e-7 - .001);
            if (tx < tz) {
                start = tx;
                tx += stepX;
                x += sx;
            } else {
                start = tz;
                tz += stepZ;
                z += sz;
            }
        }
        return range;
    }
}
