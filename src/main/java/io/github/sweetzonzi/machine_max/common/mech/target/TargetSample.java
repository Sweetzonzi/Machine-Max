package io.github.sweetzonzi.machine_max.common.mech.target;

import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Quatd;
import com.simsilica.mathd.Vec3d;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/**
 * 单个调用方在本线程反复填充的瞄准点。世界位置用格，速度用格/秒。
 * 物理调用方在一批子步内共享同一个批次号。目标不得持有输出引用。
 */
public final class TargetSample {
    public double x, y, z;
    public float vx, vy, vz;
    public boolean velocityKnown;
    private long batch;
    private final Vec3d center = new Vec3d();
    private final Quatd rotation = new Quatd();
    private final Vector3f linear = new Vector3f(), angular = new Vector3f();
    private final org.joml.Quaternionf interpolated = new org.joml.Quaternionf(), right = new org.joml.Quaternionf();

    /**
     * 主线程在本世界快照就绪时标记随后物理步的期望批次。
     * @param batch 全服唯一的非零批次号
     */
    public void beginBatch(long batch) {
        this.batch = batch;
    }

    /**
     * 主线程装订目标或物理线程消费时读取世界批次。
     * @return 当前编号，首次刷新前为零
     */
    public long batch() {
        return batch;
    }

    /**
     * 物理线程确认目标在本批已通过主线程复核。
     * @param captured 目标最后有效批次
     * @return 本批已发布时为真
     */
    public boolean matches(long captured) {
        return batch != 0 && batch == captured;
    }

    /**
     * 在调用线程写入瞄准点与速度。非有限速度单独视为未知。
     * @param x 世界 X，格
     * @param y 世界 Y，格
     * @param z 世界 Z，格
     * @param vx X 速度，格/秒
     * @param vy Y 速度，格/秒
     * @param vz Z 速度，格/秒
     * @return 位置有限时为真
     */
    public boolean set(double x, double y, double z, double vx, double vy, double vz) {
        velocityKnown = Float.isFinite((float) vx) && Float.isFinite((float) vy) && Float.isFinite((float) vz);
        this.vx = velocityKnown ? (float) vx : 0;
        this.vy = velocityKnown ? (float) vy : 0;
        this.vz = velocityKnown ? (float) vz : 0;
        return position(x, y, z);
    }

    /** 写入世界坐标，保留同一次采样得到的速度，供主线程修正插值偏移。 */
    boolean position(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    /**
     * 在调用线程按原版包围盒中心和已知移动量取样。
     * @param bounds 同次读取的世界包围盒
     * @param movement 原版移动量，格/游戏刻，未知时为空
     * @return 中心有效时为真
     */
    public boolean entity(AABB bounds, @Nullable Vec3 movement) {
        return set((bounds.minX + bounds.maxX) * .5, (bounds.minY + bounds.maxY) * .5,
                (bounds.minZ + bounds.maxZ) * .5, movement == null ? Double.NaN : movement.x * 20,
                movement == null ? 0 : movement.y * 20, movement == null ? 0 : movement.z * 20);
    }

    /**
     * 主线程按呈现区间插值，使用主线程同步的线速度和角速度。
     * @param from 左端位姿
     * @param to 右端位姿
     * @param t 插值比例，逻辑取 1
     * @param local 质心坐标系中的命中框中心，格
     * @param v 世界线速度，格/秒
     * @param w 世界角速度，弧度/秒
     * @return 命中框中心有效时为真
     */
    public boolean presented(Transform from, Transform to, float t, Vector3f local,
                             org.joml.Vector3fc v, org.joml.Vector3fc w) {
        var a = from.getTranslation();
        var b = to.getTranslation();
        var end = to.getRotation();
        var q = right.set(end.getX(), end.getY(), end.getZ(), end.getW());
        if (t < 1) {
            var start = from.getRotation();
            q = interpolated.set(start.getX(), start.getY(), start.getZ(), start.getW()).slerp(right, t);
        }
        return rigid(t >= 1 ? b.x : a.x + t * (b.x - a.x), t >= 1 ? b.y : a.y + t * (b.y - a.y),
                t >= 1 ? b.z : a.z + t * (b.z - a.z), q.x, q.y, q.z, q.w,
                local, v.x(), v.y(), v.z(), w.x(), w.y(), w.z());
    }

    /**
     * 物理线程从已入世刚体取得本子步的点和速度。所有 native 输出均写入复用参数。
     * @param body 本世界的宿主刚体
     * @param local 刚体质心坐标系下的中心，格
     * @return 刚体在场且位置有效时为真
     */
    public boolean rigid(PhysicsRigidBody body, Vector3f local) {
        if (!body.hasAssignedNativeObject() || !body.isInWorld()) return false;
        body.getPhysicsLocationDp(center);
        body.getPhysicsRotationDp(rotation);
        body.getLinearVelocity(linear);
        body.getAngularVelocity(angular);
        return rigid(center.x, center.y, center.z, rotation.x, rotation.y, rotation.z, rotation.w,
                local, linear.x, linear.y, linear.z, angular.x, angular.y, angular.z);
    }

    /** 用单位四元数将局部偏移转为世界偏移 r，刚体上该点的速度为 V + ω × r。 */
    private boolean rigid(double px, double py, double pz, double qx, double qy, double qz, double qw,
                          Vector3f c, float vx, float vy, float vz, float wx, float wy, float wz) {
        double tx = 2 * (qy * c.z - qz * c.y);
        double ty = 2 * (qz * c.x - qx * c.z);
        double tz = 2 * (qx * c.y - qy * c.x);
        double rx = c.x + qw * tx + qy * tz - qz * ty;
        double ry = c.y + qw * ty + qz * tx - qx * tz;
        double rz = c.z + qw * tz + qx * ty - qy * tx;
        return set(px + rx, py + ry, pz + rz, vx + wy * rz - wz * ry,
                vy + wz * rx - wx * rz, vz + wx * ry - wy * rx);
    }
}
