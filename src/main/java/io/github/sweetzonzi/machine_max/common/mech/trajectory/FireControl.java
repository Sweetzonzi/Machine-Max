package io.github.sweetzonzi.machine_max.common.mech.trajectory;

import io.github.sweetzonzi.ballistics_framework.api.trajectory.BallisticConfig;
import io.github.sweetzonzi.ballistics_framework.api.trajectory.FiringSolution;
import io.github.sweetzonzi.ballistics_framework.api.trajectory.RealisticTrajectory;
import io.github.sweetzonzi.ballistics_framework.api.trajectory.ThrustProfile;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 主线程使用的无状态火控计算。所有位置和速度都在世界坐标系，时间单位为秒。
 * 正解只读取发射状态和外部场景，反解仅返回候选方向。执行机构由武器控制器驱动。
 */
public final class FireControl {
    /**
     * 仅提供静态计算入口，禁止创建实例。
     */
    private FireControl() {}

    // 对齐实弹的 100 Hz 物理步。距离上限之外还要限制慢弹的积分步数和场景查询次数。
    private static final int STEPS_PER_SECOND = 100;
    private static final float DT = 1f / STEPS_PER_SECOND;
    private static final int MAX_STEPS = 2000;
    private static final int MAX_SCENE_QUERIES = 256;
    private static final double MAX_REPLAY_ERROR = .1;

    /**
     * 主线程读取的一根参考管的待发弹及炮口采样。
     *
     * @param origin 炮口世界坐标，单位为格
     * @param direction 散布前的出膛单位方向
     * @param speed 相对炮管的有效出膛速率，单位为格/秒，必须为正数
     * @param platformVelocity 发射器子零件的线速度，单位为格/秒，未知时为 null
     * @param config 待发弹的只读弹道参数，积分步长和预算由火控指定
     * @param thrust 待发弹的推力剖面，无推力时取 {@link ThrustProfile#NONE}
     * @param lifetimeSeconds 弹丸寿命，单位为秒，必须为正数
     */
    public record Shot(Vec3 origin, Vec3 direction, float speed, @Nullable Vec3 platformVelocity,
                       BallisticConfig config, ThrustProfile thrust, float lifetimeSeconds) {
        /**
         * 主线程在积分前检查炮口采样和弹道参数。调用者按所需能力单独检查平台速度。
         *
         * @return 输入有限且方向、质量、速率和寿命可供推进时为 true
         */
        private boolean valid() {
            return finite(origin) && finite(direction) && direction.lengthSqr() >= 1e-8
                    && speed > 0 && Float.isFinite(speed) && lifetimeSeconds > 0 && Float.isFinite(lifetimeSeconds)
                    && config.mass() > 0 && Float.isFinite(config.mass()) && Float.isFinite(config.gravity())
                    && Float.isFinite(config.dragCoefficient()) && Float.isFinite(config.crossSectionArea());
        }
    }

    /**
     * 客户端主线程沿同一线段查询两类首交。缺项用正无穷，场景数据缺失返回 {@link #UNKNOWN}。
     *
     * @param obstacleFraction 除锁定目标外的障碍物首交比例，范围 [0,1]
     * @param targetFraction 锁定目标当前几何的首交比例，范围 [0,1]
     */
    public record Hit(double obstacleFraction, double targetFraction) {
        public static final Hit UNKNOWN = new Hit(Double.NaN, Double.NaN);
    }

    /**
     * 客户端主线程提供的场景查询，仅访问已加载区域。
     */
    @FunctionalInterface
    public interface Scene {
        /**
         * 客户端主线程查询闭线段首次接触，两个端点都参与检测。
         *
         * @param from 线段起点世界坐标，单位为格
         * @param to 线段终点世界坐标，单位为格
         * @return 两类首交比例，整段无接触时为 null，无法查询时为 {@link Hit#UNKNOWN}
         */
        @Nullable Hit trace(Vec3 from, Vec3 to);
    }

    /**
     * 客户端主线程从一条实际弹道上取得的两组读数。无效位置为 null，缺失时间为 -1。
     *
     * @param impact 首次接触的世界坐标，单位为格
     * @param impactTime 出膛至首次接触的时间，单位为秒
     * @param projectile 同深度时刻弹丸的世界坐标，单位为格
     * @param futureTarget 同深度时刻目标的世界坐标，单位为格
     * @param leadTime 出膛至同深度时刻的时间，单位为秒
     */
    public record Prediction(@Nullable Vec3 impact, double impactTime, @Nullable Vec3 projectile,
                             @Nullable Vec3 futureTarget, double leadTime) {
        public static final Prediction EMPTY = new Prediction(null, -1, null, null, -1);
    }

    /**
     * 客户端主线程预测本步开火的实际结果。选中目标的当前外壳可贡献落点，但不能挡住对它自身的运动预测。
     * 其他场景障碍按命中比例与同深度时刻比较，不能因二者位于同一步就漏判。
     *
     * @param control 武器控制器的火控配置
     * @param shot 参考管及待发弹的采样
     * @param target 当前锁定点的世界坐标，单位为格，无锁时为 null
     * @param targetVelocity 锁定点的世界速度，单位为格/秒，未知时为 null
     * @param scene 已加载场景的只读查询
     * @return 两组独立的预测读数。到达寿命、射程、未知场景或预算边界时只保留已经取得的读数
     */
    public static Prediction predict(FireControlConfig control, Shot shot, @Nullable Vec3 target,
                                     @Nullable Vec3 targetVelocity, Scene scene) {
        if (!control.predicts() || !shot.valid() || !finite(shot.platformVelocity)) return Prediction.EMPTY;
        Vec3 origin = shot.origin;
        double limitSqr = control.maxRange() * control.maxRange();
        boolean needImpact = control.predictImpact();
        boolean needLead = control.predictLead() && finite(target) && finite(targetVelocity)
                && target.distanceToSqr(origin) >= 1e-8 && target.distanceToSqr(origin) <= limitSqr
                && target.subtract(origin).dot(shot.direction) > 0;
        if (!needImpact && !needLead) return Prediction.EMPTY;

        Vec3 axis = needLead ? target.subtract(origin).normalize() : Vec3.ZERO;
        double relativeDepth = needLead ? -target.distanceTo(origin) : 0;
        double axialSpeed = needLead ? targetVelocity.dot(axis) : 0;
        Vec3 impact = null, projectile = null, futureTarget = null;
        double impactTime = -1, leadTime = -1;
        float[] state = initialState(shot, shot.direction, shot.platformVelocity);
        Vec3 from = origin;
        float burn = 0;
        for (int i = 0; i < MAX_SCENE_QUERIES; i++) {
            double start = (double) i / STEPS_PER_SECOND;
            double fraction = Math.min(1, shot.lifetimeSeconds * STEPS_PER_SECOND - i);
            if (fraction <= 0) break;
            advance(state, burn, shot.config, shot.thrust);
            burn += DT;
            Vec3 to = new Vec3(state[0], state[1], state[2]);
            if (!finite(to)) break;
            // 先截断，再查场景。截断点只是查询边界，不能当作落点。
            if (to.distanceToSqr(origin) > limitSqr) {
                fraction = Math.min(fraction, exitFraction(origin, from, to, limitSqr));
            }
            if (!(fraction > 0)) break;
            if (fraction < 1) to = from.lerp(to, fraction);
            double duration = fraction / STEPS_PER_SECOND;
            Hit hit = scene.trace(from, to);
            if (hit == Hit.UNKNOWN) break;
            double wall = hit == null ? Double.POSITIVE_INFINITY : hit.obstacleFraction;
            double first = hit == null ? Double.POSITIVE_INFINITY : Math.min(wall, hit.targetFraction);
            if (needImpact && first <= 1) {
                impact = from.lerp(to, first);
                impactTime = start + duration * first;
                needImpact = false;
            }
            if (needLead) {
                double nextDepth = relativeDepth + to.subtract(from).dot(axis) - axialSpeed * duration;
                if (nextDepth >= 0) {
                    double alpha = -relativeDepth / (nextDepth - relativeDepth);
                    double time = start + duration * alpha;
                    Vec3 future = target.add(targetVelocity.scale(time));
                    if (alpha <= wall && future.distanceToSqr(origin) <= limitSqr) {
                        projectile = from.lerp(to, alpha);
                        futureTarget = future;
                        leadTime = time;
                    }
                    needLead = false;
                }
                relativeDepth = nextDepth;
            }
            if (wall <= 1 || fraction < 1 || (!needImpact && !needLead)) break;
            from = to;
        }
        return new Prediction(impact, impactTime, projectile, futureTarget, leadTime);
    }

    /**
     * 客户端主线程截断从射程球内走到球外的线段。
     *
     * @param origin 射程球心，即炮口世界坐标，单位为格
     * @param from 球内或球面上的线段起点，单位为格
     * @param to 球外的线段终点，单位为格
     * @param limitSqr 射程平方，单位为格²
     * @return 沿前进方向离开射程球时的线段比例，范围 [0,1]
     */
    private static double exitFraction(Vec3 origin, Vec3 from, Vec3 to, double limitSqr) {
        Vec3 start = from.subtract(origin), delta = to.subtract(from);
        double a = delta.lengthSqr(), b = start.dot(delta);
        return (Math.sqrt(b * b + a * (limitSqr - start.lengthSqr())) - b) / a;
    }

    /**
     * 双端主线程按有效补偿项合并求一条低弧。缺少运动样本时只跳过对应项。
     * 在独立配置上求解并回放，确保关闭下坠补偿不改变实弹重力。
     *
     * @param control 武器控制器的火控配置
     * @param shot 参考管及待发弹的采样
     * @param target 锁定点或独立测距点的世界坐标，单位为格
     * @param targetVelocity 锁定点的世界速度，单位为格/秒，未知或手动测距时为 null
     * @return 通过回放验证的低弧解，缺少可用项、无解、越界或验证失败时为 null
     */
    public static @Nullable FiringSolution solve(FireControlConfig control, Shot shot, Vec3 target,
                                                @Nullable Vec3 targetVelocity) {
        if (!control.compensates() || !shot.valid() || !finite(target)
                || target.distanceTo(shot.origin) > control.maxRange()) return null;
        boolean moving = control.compensateTargetMotion() && finite(targetVelocity);
        boolean platform = control.compensatePlatformMotion() && finite(shot.platformVelocity);
        if (!control.compensateDrop() && !moving && !platform) return null;
        Vec3 motion = moving ? targetVelocity : Vec3.ZERO;
        Vec3 inherited = platform ? shot.platformVelocity : Vec3.ZERO;
        BallisticConfig ammo = shot.config;
        int steps = Math.min(MAX_STEPS, (int) Math.ceil(shot.lifetimeSeconds * STEPS_PER_SECOND));
        BallisticConfig model = new BallisticConfig(ammo.dragCoefficient(), ammo.mass(), ammo.crossSectionArea(),
                control.compensateDrop() ? ammo.gravity() : 0, DT, steps);
        FiringSolution result = RealisticTrajectory.solveWithLead(shot.origin, target, motion, Vec3.ZERO,
                shot.speed, inherited, model, TrajectoryStep.NORMALIZED_DENSITY, 10, .01f, shot.thrust);
        if (result == null || !finite(result.direction()) || !(result.flightTime() > 0)
                || result.flightTime() > shot.lifetimeSeconds || result.flightTime() * STEPS_PER_SECOND > steps) return null;
        Vec3 future = target.add(motion.scale(result.flightTime()));
        if (future.distanceTo(shot.origin) > control.maxRange()) return null;
        // BF 的方向不含发射平台速度。只在构造世界初速时叠加一次。
        float[] state = initialState(shot, result.direction(), inherited);
        float burn = 0;
        for (int i = 0; i < steps; i++) {
            float x = state[0], y = state[1], z = state[2];
            advance(state, burn, model, shot.thrust);
            burn += DT;
            double remaining = result.flightTime() * STEPS_PER_SECOND - i;
            if (remaining <= 1) {
                Vec3 point = new Vec3(x, y, z).lerp(new Vec3(state[0], state[1], state[2]), remaining);
                return point.distanceToSqr(future) <= MAX_REPLAY_ERROR * MAX_REPLAY_ERROR ? result : null;
            }
            if (shot.origin.distanceToSqr(state[0], state[1], state[2]) > control.maxRange() * control.maxRange()) return null;
        }
        return null;
    }

    /**
     * 主线程检查位置或速度能否参与空间计算。
     *
     * @param point 待检查的世界向量，允许为 null
     * @return 向量存在且长度平方有限时为 true
     */
    private static boolean finite(@Nullable Vec3 point) {
        return point != null && Double.isFinite(point.lengthSqr());
    }

    /**
     * 主线程按出膛方向和平台速度初始化一次推进所需的缓冲区。
     *
     * @param shot 参考管及待发弹的采样
     * @param direction 实际或候选的出膛方向，长度必须非零
     * @param platformVelocity 本次计算采用的平台速度，单位为格/秒
     * @return 按 {@link TrajectoryStep#step} 输出顺序排列的位置（格）和速度（格/秒）
     */
    private static float[] initialState(Shot shot, Vec3 direction, Vec3 platformVelocity) {
        Vec3 velocity = direction.normalize().scale(shot.speed).add(platformVelocity);
        return new float[]{(float) shot.origin.x, (float) shot.origin.y, (float) shot.origin.z,
                (float) velocity.x, (float) velocity.y, (float) velocity.z};
    }

    /**
     * 主线程原地推进一个实弹物理步，制导加速度取零。
     *
     * @param state 可写的位置和速度缓冲区，布局由 {@link #initialState} 定义
     * @param burn 步初的累计飞行时间，单位为秒
     * @param config 本次正解或反解验证采用的弹道参数
     * @param thrust 待发弹的推力剖面
     */
    private static void advance(float[] state, float burn, BallisticConfig config, ThrustProfile thrust) {
        TrajectoryStep.step(state[0], state[1], state[2], state[3], state[4], state[5],
                burn, config, thrust, TrajectoryStep.NORMALIZED_DENSITY, 0, 0, 0, DT, state);
    }
}
