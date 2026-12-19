package io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy;

import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.physics.terrain.SectionFluidIndex;
import cn.solarmoon.spark_core.util.FluidCollisionUtil;
import com.simsilica.mathd.Vec3d;

/**
 * 物理线程独占的一批竖直探测区间。按方块层查询，按实际浸没比例累加密度。
 * 浮力点乘排水体积，履带轮缘乘迎水面积。液体 ID 仅在一次 Spark 查询内有效。
 */
public final class FluidLayerBatch {
    private final int minHeight, maxHeight;
    // Spark 按输入数组长度遍历。满批至多 64 项，尾批取能容纳它的最小二次幂。
    private final double[][] batches;
    private final int[] ids;
    private final float[] surfaces;
    private final double[] bottom, top;
    private final int[] slots;
    private final double[] densities;
    private int pending;
    private int cx, sy, cz;
    private SectionFluidIndex index;

    /**
     * 分配可跨物理步复用的缓冲。
     * @param minHeight 世界最低方块层
     * @param maxHeight 世界高度上界，不含
     * @param count 同批点数上界，至少 1
     */
    public FluidLayerBatch(int minHeight, int maxHeight, int count) {
        this.minHeight = minHeight;
        this.maxHeight = maxHeight;
        densities = new double[count];
        int capacity = count >= 32 ? 64 : Integer.highestOneBit(2 * count - 1) << 1;
        batches = new double[Integer.numberOfTrailingZeros(capacity) + 1][];
        for (int i = 0; i < batches.length; i++) batches[i] = new double[3 << i];
        ids = new int[capacity];
        surfaces = new float[capacity];
        bottom = new double[capacity];
        top = new double[capacity];
        slots = new int[capacity];
    }

    /**
     * 物理线程开始一批查询。每个需要读取的槽位本步都应调用 sample。
     */
    public void begin() {
        cx = Integer.MIN_VALUE;
        pending = 0;
    }

    /**
     * 保守包围盒完全干燥时省去逐点变换。
     * @param level 当前物理世界
     * @param position 刚体质心的世界坐标
     * @param r 覆盖所有采样区间的半径，米
     * @return 区段可能有液体或跨度超过快速检查预算时为真
     */
    public boolean mayContainFluid(PhysicsLevel level, Vec3d position, double r) {
        if (position.y + r < minHeight || position.y - r >= maxHeight) return false;
        int x0 = (int) Math.floor(position.x - r) >> 4, x1 = (int) Math.floor(position.x + r) >> 4;
        int y0 = (int) Math.floor(position.y - r) >> 4, y1 = (int) Math.floor(position.y + r) >> 4;
        int z0 = (int) Math.floor(position.z - r) >> 4, z1 = (int) Math.floor(position.z + r) >> 4;
        if ((x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 8) return true;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    var section = level.getTerrainManager().getSectionByCoords(x, z, y);
                    if (section != null && section.getFluidIndex() != null) return true;
                }
            }
        }
        return false;
    }

    /**
     * 提交一个区间。每个有效液层仅贡献与此区间相交的长度。
     * @param level 当前物理世界
     * @param slot 本批唯一的点下标
     * @param x 世界 X
     * @param z 世界 Z
     * @param low 区间底部世界 Y
     * @param high 区间顶部世界 Y
     */
    public void sample(PhysicsLevel level, int slot, double x, double z, double low, double high) {
        densities[slot] = 0;
        int bx = (int) Math.floor(x), bz = (int) Math.floor(z);
        int start = Math.max(minHeight, (int) Math.floor(low));
        int end = Math.min(maxHeight, (int) Math.ceil(high));
        for (int layer = start; layer < end; layer++) {
            if (cx != (bx >> 4) || sy != (layer >> 4) || cz != (bz >> 4)) {
                cx = bx >> 4;
                sy = layer >> 4;
                cz = bz >> 4;
                var section = level.getTerrainManager().getSectionByCoords(cx, cz, sy);
                // 缺失区段本步无贡献。纯水区段无需碰撞形状或激活状态。
                index = section == null ? null : section.getFluidIndex();
            }
            if (index == null || !index.hasColumn((bx & 15) + ((bz & 15) << 4))) continue;
            int n = pending++;
            double[] xyz = batches[batches.length - 1];
            xyz[3*n] = x;
            xyz[3*n + 1] = layer;
            xyz[3*n + 2] = z;
            bottom[n] = low;
            top[n] = high;
            slots[n] = slot;
            if (pending == ids.length) flush(level);
        }
    }

    /**
     * 物理线程提交尾批并释放区段引用。
     * @param level 与 sample 相同的物理世界
     */
    public void finish(PhysicsLevel level) {
        if (pending > 0) flush(level);
        index = null;
    }

    /**
     * 读取本批完成后的等效密度。
     * @param slot 本批已提交的点下标
     * @return 按区间湿长比例加权的密度，kg/m³，干燥时为 0
     */
    public double density(int slot) {
        return densities[slot];
    }

    /**
     * 只对部分填充的顶层施加液面偏置，满层之间没有缝隙。
     * @param bottom 探测下界，世界 Y
     * @param top 探测上界，世界 Y
     * @param layer 当前方块层
     * @param surface Spark 给出的液段顶面，世界 Y
     * @param bias 顶层偏置，米
     * @return 本层与探测区间重叠的湿长，米
     */
    static double wetLength(double bottom, double top, int layer, double surface, double bias) {
        double end = layer + 1d;
        double h = surface >= end ? end : Math.min(end, surface + bias);
        return Math.max(0, Math.min(top, h) - Math.max(bottom, layer));
    }

    /**
     * 物理线程按数组长度提交整批或填充尾批，仅累加有效槽。
     * @param level 当前物理世界
     */
    private void flush(PhysicsLevel level) {
        int count = pending;
        pending = 0;
        double[] xyz = batches[Integer.SIZE - Integer.numberOfLeadingZeros(count - 1)];
        if (xyz.length < ids.length * 3) {
            System.arraycopy(batches[batches.length - 1], 0, xyz, 0, 3 * count);
        }
        for (int slot = count * 3; slot < xyz.length; slot += 3) {
            System.arraycopy(xyz, slot - 3, xyz, slot, 3);
        }
        if (level.sampleFluidBatch(xyz, ids, surfaces) == 0) return;
        // 命中数与有效下标无关，负 ID 查属性会得到默认水，必须先过滤。
        for (int i = 0; i < count; i++) {
            if (ids[i] < 0 || !Float.isFinite(surfaces[i])) continue;
            var fluid = FluidCollisionUtil.INSTANCE.getFluidPhysicsData(ids[i]);
            if (!fluid.getBuoyancyEnabled() || !(fluid.getDensity() > 0)
                    || !Float.isFinite(fluid.getDensity()) || !Float.isFinite(fluid.getSurfaceBias())) continue;
            double length = wetLength(bottom[i], top[i], (int)xyz[3*i+1], surfaces[i], fluid.getSurfaceBias());
            if (length > 0) densities[slots[i]] += fluid.getDensity() * (length / (top[i] - bottom[i]));
        }
    }
}
