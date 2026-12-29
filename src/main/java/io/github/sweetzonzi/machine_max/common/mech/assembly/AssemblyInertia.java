package io.github.sweetzonzi.machine_max.common.mech.assembly;

import com.simsilica.mathd.Quatd;
import com.simsilica.mathd.Vec3d;

/** 物理步内复用的世界系对称张量。六个独立分量均为双精度，包含非主轴载荷的耦合项。 */
final class AssemblyInertia {
    private double xx, yy, zz, xy, xz, yz;

    /** 物理线程在汇总新分量前将六个分量清零。 */
    void clear() {
        xx = yy = zz = xy = xz = yz = 0;
    }

    /**
     * 物理线程由本体主惯量与姿态计算 R diag(I) Rᵀ。直接展开三列外积，不分配矩阵。
     *
     * @param q 本体到世界的旋转，不修改调用者的四元数
     * @param ix X 轴主惯量，kg·m²
     * @param iy Y 轴主惯量，kg·m²
     * @param iz Z 轴主惯量，kg·m²
     * @return 旋转与主惯量有效时为真
     */
    boolean setPrincipal(Quatd q, double ix, double iy, double iz) {
        double norm = q.lengthSq();
        if (!(norm > 0 && ix > 0 && iy > 0 && iz > 0) || !Double.isFinite(norm)
                || !Double.isFinite(ix) || !Double.isFinite(iy) || !Double.isFinite(iz)) return false;
        double s = 2 / norm;
        clear();
        addAxis(ix, 1 - s * (q.y * q.y + q.z * q.z), s * (q.x * q.y + q.w * q.z), s * (q.x * q.z - q.w * q.y));
        addAxis(iy, s * (q.x * q.y - q.w * q.z), 1 - s * (q.x * q.x + q.z * q.z), s * (q.y * q.z + q.w * q.x));
        addAxis(iz, s * (q.x * q.z + q.w * q.y), s * (q.y * q.z - q.w * q.x), 1 - s * (q.x * q.x + q.y * q.y));
        return finite();
    }

    /**
     * 物理线程把一根主轴的惯量加入当前张量。
     *
     * @param inertia 主惯量，kg·m²
     * @param x 单位轴世界 X 分量
     * @param y 单位轴世界 Y 分量
     * @param z 单位轴世界 Z 分量
     */
    private void addAxis(double inertia, double x, double y, double z) {
        xx += inertia * x * x;
        yy += inertia * y * y;
        zz += inertia * z * z;
        xy += inertia * x * y;
        xz += inertia * x * z;
        yz += inertia * y * z;
    }

    /**
     * 物理线程按平行轴定理把成员的自转惯量和平移项加到组质心。
     *
     * @param body 绕成员质心的世界系惯量
     * @param mass 成员质量，kg
     * @param r 组质心指向成员质心的世界系向量，m
     */
    void addShifted(AssemblyInertia body, double mass, Vec3d r) {
        xx += body.xx + mass * (r.y * r.y + r.z * r.z);
        yy += body.yy + mass * (r.x * r.x + r.z * r.z);
        zz += body.zz + mass * (r.x * r.x + r.y * r.y);
        xy += body.xy - mass * r.x * r.y;
        xz += body.xz - mass * r.x * r.z;
        yz += body.yz - mass * r.y * r.z;
    }

    /**
     * 物理线程将正定的合成惯量原地求逆。先按最大对角项归一化，避免绝对尺度影响奇异性判断。
     *
     * @return 成功后为世界系逆惯量。退化或非有限时返回假，本步只能平移
     */
    boolean invert() {
        double scale = Math.max(xx, Math.max(yy, zz));
        if (!(scale > 0) || !finite()) return false;
        double a = xx / scale, b = yy / scale, c = zz / scale;
        double d = xy / scale, e = xz / scale, f = yz / scale;
        double coXX = b * c - f * f, coXY = e * f - d * c, coXZ = d * f - b * e;
        double coYY = a * c - e * e, coYZ = d * e - a * f, coZZ = a * b - d * d;
        double det = a * coXX + d * coXY + e * coXZ;
        if (!(a > 0 && coZZ > 0 && det > 0)) return false;
        double factor = (1 / det) / scale;
        xx = coXX * factor;
        yy = coYY * factor;
        zz = coZZ * factor;
        xy = coXY * factor;
        xz = coXZ * factor;
        yz = coYZ * factor;
        return finite();
    }

    /**
     * 物理线程计算张量乘列向量，可将结果写回输入向量。
     *
     * @param x 输入 X 分量
     * @param y 输入 Y 分量
     * @param z 输入 Z 分量
     * @param out 调用方提供的结果向量
     */
    void multiply(double x, double y, double z, Vec3d out) {
        out.set(xx * x + xy * y + xz * z, xy * x + yy * y + yz * z, xz * x + yz * y + zz * z);
    }

    /** @return 物理线程检查全部分量均为有限数时为真。 */
    private boolean finite() {
        return Double.isFinite(xx) && Double.isFinite(yy) && Double.isFinite(zz)
                && Double.isFinite(xy) && Double.isFinite(xz) && Double.isFinite(yz);
    }
}
