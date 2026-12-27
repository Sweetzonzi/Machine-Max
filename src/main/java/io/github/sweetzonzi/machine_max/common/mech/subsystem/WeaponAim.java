package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.control.aim.AimPose;
import io.github.sweetzonzi.machine_max.common.control.aim.AimTargetState;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.common.mech.ray.InteractBoxRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayQueryContext;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.function.BiPredicate;

/**
 * 主线程解析后的机构指令。物理步只消费世界点、相对角和控制位，不能读取运行中的目标对象。
 */
record WeaponAim(Vec3 aimPoint, Vec2 relativeAim, AimTargetState.Mode mode, boolean tracking,
                 boolean firing, int priority) {
    /** 主线程按本刻起点和距离重建执行点，不花费任何转向预算。 */
    @Nullable
    static Vec3 project(@Nullable Vec3 origin, Vec3 target, @Nullable Vec3 direction) {
        if (origin == null) return null;
        double distance = target.distanceTo(origin);
        if (!(distance > 1e-6) || !Double.isFinite(distance)) return null;
        return direction == null ? target : origin.add(direction.scale(distance));
    }

    /** 武器站在物理线程持有的世界方向。只保存方向，稳定起点和距离随输入更新。 */
    static final class Tracker {
        @Nullable private Vec3 direction;

        /** 物理步结束时取出跟随的世界单位向量，未建立方向时为空。 */
        @Nullable
        Vec3 direction() {
            return direction;
        }

        /** 装配重建或传送时重置，短暂无输入时保留进度。 */
        void reset() {
            direction = null;
        }

        /**
         * 物理步按最短大圆弧转向，直达时返回原点以消除近距离重建误差。
         *
         * @param origin 稳定世界起点（格）
         * @param target 含补偿的期望世界点（格）
         * @param degreesPerSecond 最大转速（度/秒）
         * @param dt 物理步长（秒）
         * @return 本步执行点，缺少有效方向时为空
         */
        @Nullable
        Vec3 step(@Nullable Vec3 origin, Vec3 target, float degreesPerSecond, double dt) {
            if (origin == null) return null;
            Vec3 offset = target.subtract(origin);
            double distance = offset.length();
            if (!(distance > 1e-6) || !Double.isFinite(distance)) return null;
            Vec3 desired = offset.scale(1 / distance);
            double step = Math.toRadians(degreesPerSecond) * dt;
            if (direction == null) {
                direction = desired;
                return target;
            }
            double dot = Math.clamp(direction.dot(desired), -1, 1);
            Vec3 tangent = desired.subtract(direction.scale(dot));
            double length = tangent.length();
            if (Math.atan2(length, dot) <= step) {
                direction = desired;
                return target;
            }
            // 恰好掉头时，选一条确定且与当前方向垂直的切线。
            if (length < 1e-12) {
                Vec3 axis = Math.abs(direction.y) < .9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0);
                tangent = axis.cross(direction);
                length = tangent.length();
            }
            direction = direction.scale(Math.cos(step)).add(tangent.scale(Math.sin(step) / length)).normalize();
            return origin.add(direction.scale(distance));
        }
    }

    /**
     * 主线程按本机策略选择基础指向。手瞄的机构角不能用于另一台机构的跟踪微调。
     *
     * @param input 胜出来源的原始输入
     * @param trackedPoint 本机采用的有效目标点，单位为格，手瞄时为空
     * @return 与原始输入共用扳机及越级量的执行指令
     */
    static WeaponAim resolve(AimInputSignal input, @Nullable Vec3 trackedPoint) {
        boolean tracking = trackedPoint != null;
        Vec2 angles = tracking && input.origin.manualAxes() ? Vec2.ZERO : input.relativeAim;
        return new WeaponAim(tracking ? trackedPoint : input.aimPoint, angles, input.mode, tracking,
                input.firing, input.priority);
    }

    /**
     * 主线程以炮口为起点投影解算方向，并按输入的局部参考系叠加一次微调。
     *
     * @param origin 参考管炮口位置，单位为格
     * @param target 锁定或测距点，单位为格
     * @param direction 反解给出的世界单位方向
     * @param mount 微调参考位姿，无挂点时由炮塔驱动器叠加微调
     * @return 可直接用于机构驱动、瞄准门和发射器请求的指令
     */
    WeaponAim corrected(Vec3 origin, Vec3 target, Vec3 direction, @Nullable AimPose mount) {
        Vec3 point = origin.add(direction.scale(origin.distanceTo(target)));
        if (mount != null && tracking && (relativeAim.x != 0 || relativeAim.y != 0)) {
            point = ViewMath.offsetPoint(mount.rotation(), mount.position(), point, relativeAim);
        }
        return new WeaponAim(point, tracking && mount == null ? relativeAim : Vec2.ZERO, AimTargetState.Mode.WORLD,
                tracking, firing, priority);
    }

    /**
     * 主线程在应用火控结果时核对手动瞄准方向。客户端在游戏 tick 末投递下一次观察输入，允许一毫弧度的采样差。
     *
     * @param origin 解算时的炮口位置
     * @param sampled 解算时的手动瞄准点，缺少测距来源时为空
     * @param live 本刻实际收到的瞄准点
     * @return 两次方向近似重合时为真，视线突变或缺少采样时为假
     */
    static boolean sameDirection(Vec3 origin, @Nullable Vec3 sampled, Vec3 live) {
        return sampled != null && (sampled.equals(live)
                || sampled.subtract(origin).normalize().distanceToSqr(live.subtract(origin).normalize()) <= 1e-6);
    }

    /**
     * 主线程从参考发射器的实际发射点向手动瞄准点测距，只访问已加载区块和只读物理快照。
     * 排除本车、乘员与交互区域，不能以输入点的构造距离代替实际测距。
     *
     * @param launcher 本发对应的参考发射器
     * @param input 手动瞄准点与射手
     * @param from 本发的发射点世界坐标，单位为格
     * @param maxRange 从炮口量起的火控距离上限，单位为格，须为有限正数
     * @return 首次有效命中点的世界坐标，无有效来源、无命中或超距时为空
     */
    @Nullable
    static Vec3 measureAim(LauncherSubsystem launcher, AimInputSignal input, Vec3 from, double maxRange) {
        Vec3 aim = input.aimPoint;
        if (!TargetLockSensor.finite(from) || !TargetLockSensor.finite(aim)) return null;
        Vec3 direction = aim.subtract(from).normalize();
        if (!(direction.lengthSqr() > 0)) return null;
        var level = launcher.getLevel();
        // 末端多查 2 mm，避免射线恰好在命中面上结束。
        double range = Math.min(maxRange + .002, 60_000_000);
        if (direction.y > 0) range = Math.min(range, (level.getMaxBuildHeight() + 1 - from.y) / direction.y);
        if (direction.y < 0) range = Math.min(range, (level.getMinBuildHeight() - 1 - from.y) / direction.y);
        var chunks = level.getChunkSource();
        double distance = WeaponAim.loadedLength(from, direction, range, (x, z) -> chunks.getChunkNow(x, z) != null);
        if (!(distance > 0)) return null;
        Vec3 to = from.add(direction.scale(distance));
        var vehicle = launcher.getSubPart().part.assembly;
        var observer = input.origin.observer();
        var ray = RayQueryContext.begin(level, observer, from, to, entity ->
                entity.canBeHitByProjectile() && !entity.isSpectator() && entity != observer
                        && !(vehicle instanceof VehicleCore core && aboard(entity, core)));
        for (RayHit hit : ray.withTerrain().hits()) {
            if (hit instanceof InteractBoxRayHit || LauncherSubsystem.belongsTo(hit, vehicle)) continue;
            return hit.point().distanceTo(from) <= maxRange ? hit.point() : null;
        }
        return null;
    }

    /**
     * 主线程排除本车代理、实际乘员和上下车交接中的操作员。
     *
     * @param entity 测距射线的候选实体
     * @param vehicle 本机所属载具
     * @return 候选属于本车时为真
     */
    private static boolean aboard(Entity entity, VehicleCore vehicle) {
        var actor = vehicle.getActorEntity();
        if (actor != null && (entity == actor || entity.getVehicle() == actor)) return true;
        var operator = ((IEntityMixin) entity).machine_Max$getControllingSubsystem();
        return operator != null && operator.getSubPart().part.assembly == vehicle;
    }

    /**
     * 主线程在区块网格上按穿越顺序截断测距射线，防止远距离测距触发区块加载。
     *
     * @param from 参考发射器的发射点，单位为格
     * @param direction 测距射线的世界单位方向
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
