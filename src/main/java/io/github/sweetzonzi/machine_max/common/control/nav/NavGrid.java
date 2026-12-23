package io.github.sweetzonzi.machine_max.common.control.nav;

import java.util.Arrays;

/**
 * 不可变 2D 可行驶栅格快照：障碍掩码 + 精确欧氏净空场（EDT）。
 *
 * <p>构造时以线性时间 {@code O(W·H)} 计算每个格心到最近障碍格心的精确欧氏距离（Felzenszwalb-Huttenlocher
 * 二维抛物线下包络算法）。碰撞检测采用两级判定：先用格心净空做 O(1) 宽相早退，只在距离障碍约一格以内的
 * 窄带里计算圆与障碍方格的精确距离，因此不会因为栅格离散化产生虚胖墙体，也能精确通过仅比车宽大一点的门洞。</p>
 *
 * <p>栅格之外默认视为障碍（防止搜索或车体包络探出已采样边界）。</p>
 *
 * <p>线程：构造完成后所有数组只读，可安全跨线程共享（主线程采集快照、规划器读取）。</p>
 */
public final class NavGrid {

    /** 弧段离散碰撞检测的最大采样步长（m），保证不会跳过单格薄墙或擦角。 */
    private static final double DEFAULT_SEGMENT_SAMPLE_STEP = 0.20;

    /** 构造 EDT 时表示无穷远的距离平方上限。 */
    private static final double INF_DIST_SQ = 1.0e18;

    private final double originX;
    private final double originZ;
    private final double cellSize;
    private final int width;
    private final int height;
    private final boolean[] blocked;
    /** 格心到最近障碍格心的精确欧氏距离（m）；障碍格本身为 0。 */
    private final float[] centerDistance;
    /** 格心到最近障碍方格边界的保守净空（m），等于 {@code max(0, centerDistance - 0.5 · cellSize)}。 */
    private final float[] cellClearance;
    /** 额外的软通行代价倍率（非负），默认全 0；用于表达泥地/草地等低偏好区域。 */
    private final float[] softCost;

    private NavGrid(double originX, double originZ, double cellSize, int width, int height,
                    boolean[] blocked, float[] softCost) {
        this.originX = originX;
        this.originZ = originZ;
        this.cellSize = cellSize;
        this.width = width;
        this.height = height;
        this.blocked = blocked;
        this.softCost = softCost;
        this.centerDistance = computeExactEdt(width, height, cellSize, blocked);
        this.cellClearance = new float[width * height];
        double halfCell = 0.5 * cellSize;
        for (int i = 0; i < cellClearance.length; i++) {
            cellClearance[i] = blocked[i] ? 0.0f : (float) Math.max(0.0, centerDistance[i] - halfCell);
        }
    }

    /**
     * 创建栅格构建器。
     *
     * @param originX 格网 (0, 0) 格左下角的世界 X 坐标（格）
     * @param originZ 格网 (0, 0) 格左下角的世界 Z 坐标（格）
     * @param cellSize 单格边长（m），须为有限正数
     * @param width X 方向格数，须为正
     * @param height Z 方向格数，须为正
     * @return 构建器
     */
    public static Builder builder(double originX, double originZ, double cellSize, int width, int height) {
        return new Builder(originX, originZ, cellSize, width, height);
    }

    /**
     * 从 ASCII 字符画构造 1.0 m 分辨率栅格，原点在 (0, 0)：{@code '#'} 为障碍，其余字符为可通行。
     *
     * <p>第 {@code z} 行第 {@code x} 列对应格 {@code (x, z)}，便于在单测里直观构造街巷与死胡同场景。</p>
     *
     * @param rows 非空等长行数组
     * @return 栅格快照
     */
    public static NavGrid fromAscii(String... rows) {
        return fromAscii(0.0, 0.0, 1.0, rows);
    }

    /**
     * 从 ASCII 字符画构造指定原点与分辨率的栅格：{@code '#'} 为障碍，其余字符为可通行。
     *
     * @param originX 原点 X（格）
     * @param originZ 原点 Z（格）
     * @param cellSize 单格边长（m）
     * @param rows 非空等长行数组
     * @return 栅格快照
     */
    public static NavGrid fromAscii(double originX, double originZ, double cellSize, String... rows) {
        if (rows == null || rows.length == 0 || rows[0].isEmpty()) {
            throw new IllegalArgumentException("ASCII 地图不能为空");
        }
        int h = rows.length;
        int w = rows[0].length();
        Builder builder = builder(originX, originZ, cellSize, w, h);
        for (int z = 0; z < h; z++) {
            String row = rows[z];
            if (row.length() != w) {
                throw new IllegalArgumentException(
                        "ASCII 地图第 " + z + " 行宽度 " + row.length() + " 与首行宽度 " + w + " 不一致");
            }
            for (int x = 0; x < w; x++) {
                if (row.charAt(x) == '#') {
                    builder.setBlocked(x, z, true);
                }
            }
        }
        return builder.build();
    }

    public double originX() {
        return originX;
    }

    public double originZ() {
        return originZ;
    }

    public double cellSize() {
        return cellSize;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public double minX() {
        return originX;
    }

    public double maxX() {
        return originX + width * cellSize;
    }

    public double minZ() {
        return originZ;
    }

    public double maxZ() {
        return originZ + height * cellSize;
    }

    /** 世界 X 转栅格列号（向下取整）。 */
    public int toCellX(double worldX) {
        return (int) Math.floor((worldX - originX) / cellSize);
    }

    /** 世界 Z 转栅格行号（向下取整）。 */
    public int toCellZ(double worldZ) {
        return (int) Math.floor((worldZ - originZ) / cellSize);
    }

    /** 栅格列号对应的格心世界 X。 */
    public double cellCenterX(int gx) {
        return originX + (gx + 0.5) * cellSize;
    }

    /** 栅格行号对应的格心世界 Z。 */
    public double cellCenterZ(int gz) {
        return originZ + (gz + 0.5) * cellSize;
    }

    /** 格坐标是否落在栅格范围内。 */
    public boolean inBounds(int gx, int gz) {
        return gx >= 0 && gx < width && gz >= 0 && gz < height;
    }

    /**
     * 查询格是否被障碍占据；越界一律视为障碍。
     *
     * @param gx 栅格 X
     * @param gz 栅格 Z
     * @return 不可通行时为 {@code true}
     */
    public boolean isBlocked(int gx, int gz) {
        if (!inBounds(gx, gz)) {
            return true;
        }
        return blocked[gz * width + gx];
    }

    /**
     * 查询格心到最近障碍方格边界的保守净空（m）；障碍格或越界返回 0。
     *
     * @param gx 栅格 X
     * @param gz 栅格 Z
     * @return 净空距离（m）
     */
    public double cellClearance(int gx, int gz) {
        if (!inBounds(gx, gz)) {
            return 0.0;
        }
        return cellClearance[gz * width + gx];
    }

    /**
     * 查询格的额外软通行代价倍率；越界返回 0。
     *
     * @param gx 栅格 X
     * @param gz 栅格 Z
     * @return 非负软代价倍率
     */
    public double softCost(int gx, int gz) {
        if (!inBounds(gx, gz)) {
            return 0.0;
        }
        return softCost[gz * width + gx];
    }

    /**
     * 查询世界坐标处的保守净空（用于软离墙惩罚，不必精确到亚格）。
     *
     * @param wx 世界 X
     * @param wz 世界 Z
     * @return 净空距离（m）
     */
    public double approxClearanceAt(double wx, double wz) {
        return cellClearance(toCellX(wx), toCellZ(wz));
    }

    /**
     * 精确判定一个圆是否完全落在栅格内且不与任何障碍格相交。
     *
     * <p>先检查格网外边界，再用格心净空做 O(1) 宽相早退；仅当圆心处在障碍附近窄带时，
     * 遍历圆包围盒覆盖的整数格并计算圆心到方格的精确距离平方。</p>
     *
     * @param wx 圆心世界 X（格）
     * @param wz 圆心世界 Z（格）
     * @param radius 圆半径（m），非负
     * @return 无碰撞时为 {@code true}
     */
    public boolean isCircleFree(double wx, double wz, double radius) {
        if (wx - radius < originX || wx + radius > maxX()
                || wz - radius < originZ || wz + radius > maxZ()) {
            return false;
        }
        int gx = toCellX(wx);
        int gz = toCellZ(wz);
        if (!inBounds(gx, gz)) {
            return false;
        }
        int idx = gz * width + gx;
        if (blocked[idx]) {
            return false;
        }
        // 圆心偏离格心至多 halfDiag（0.707·s），障碍方格角点比 cellClearance 里的半格多出 0.207·s，
        // 合计最坏偏差 0.914·s，取 1.0·s 保证宽相早退绝不漏报斜角障碍。
        double broadMargin = radius + cellSize;
        if (cellClearance[idx] >= broadMargin) {
            return true;
        }
        int minGx = Math.max(0, toCellX(wx - radius));
        int maxGx = Math.min(width - 1, toCellX(wx + radius));
        int minGz = Math.max(0, toCellZ(wz - radius));
        int maxGz = Math.min(height - 1, toCellZ(wz + radius));
        double radiusSq = radius * radius;
        for (int cz = minGz; cz <= maxGz; cz++) {
            double cellMinZ = originZ + cz * cellSize;
            double cellMaxZ = cellMinZ + cellSize;
            double dz = 0.0;
            if (wz < cellMinZ) {
                dz = cellMinZ - wz;
            } else if (wz > cellMaxZ) {
                dz = wz - cellMaxZ;
            }
            double dzSq = dz * dz;
            if (dzSq >= radiusSq) {
                continue;
            }
            int rowOffset = cz * width;
            for (int cx = minGx; cx <= maxGx; cx++) {
                if (!blocked[rowOffset + cx]) {
                    continue;
                }
                double cellMinX = originX + cx * cellSize;
                double cellMaxX = cellMinX + cellSize;
                double dx = 0.0;
                if (wx < cellMinX) {
                    dx = cellMinX - wx;
                } else if (wx > cellMaxX) {
                    dx = wx - cellMaxX;
                }
                if (dx * dx + dzSq < radiusSq) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * 判定载具包络在指定位姿下是否无碰撞。
     *
     * <p>先用控制点处的外接圆做一次 O(1) 早退；仅在靠近障碍时展开全部覆盖圆。</p>
     *
     * @param pose 载具控制点位姿
     * @param footprint 载具平面包络
     * @return 无碰撞时为 {@code true}
     */
    public boolean isPoseFree(Pose2D pose, VehicleFootprint footprint) {
        double x = pose.x();
        double z = pose.z();
        double circ = footprint.circumscribedRadius();
        if (x - circ >= originX && x + circ <= maxX()
                && z - circ >= originZ && z + circ <= maxZ()) {
            int gx = toCellX(x);
            int gz = toCellZ(z);
            if (inBounds(gx, gz)) {
                int idx = gz * width + gx;
                if (!blocked[idx] && cellClearance[idx] >= circ + cellSize) {
                    return true;
                }
            }
        }
        double cos = Math.cos(pose.heading());
        double sin = Math.sin(pose.heading());
        for (VehicleFootprint.Circle circle : footprint.circles()) {
            double cx = x + circle.longitudinalOffset() * cos;
            double cz = z + circle.longitudinalOffset() * sin;
            if (!isCircleFree(cx, cz, circle.radius())) {
                return false;
            }
        }
        return true;
    }

    /**
     * 沿一段定曲率原语按不大于 {@value #DEFAULT_SEGMENT_SAMPLE_STEP} m 的间距采样，检查全程是否无碰撞。
     *
     * @param start 段起点位姿
     * @param curvature 转向曲率（1/m）
     * @param length 段长（m）
     * @param reverse 是否倒车
     * @param footprint 载具包络
     * @return 全部采样点均无碰撞时为 {@code true}
     */
    public boolean isSegmentFree(Pose2D start, double curvature, double length, boolean reverse,
                                 VehicleFootprint footprint) {
        return isSegmentFree(start, curvature, length, reverse, footprint, DEFAULT_SEGMENT_SAMPLE_STEP);
    }

    /**
     * 沿一段定曲率原语按指定步长检查全程是否无碰撞。
     *
     * @param start 段起点位姿
     * @param curvature 转向曲率（1/m）
     * @param length 段长（m）
     * @param reverse 是否倒车
     * @param footprint 载具包络
     * @param sampleStep 最大采样步长（m）
     * @return 全部采样点均无碰撞时为 {@code true}
     */
    public boolean isSegmentFree(Pose2D start, double curvature, double length, boolean reverse,
                                 VehicleFootprint footprint, double sampleStep) {
        if (length <= 0.0) {
            return isPoseFree(start, footprint);
        }
        int steps = Math.max(1, (int) Math.ceil(length / sampleStep));
        double step = length / steps;
        // 先查终点再查中点最后补其余采样点：撞墙分支大概率在首检即淘汰，省去前面多余采样
        if (!isPoseFree(start.advance(curvature, length, reverse), footprint)) {
            return false;
        }
        int mid = steps >>> 1;
        if (mid > 0 && mid < steps && !isPoseFree(start.advance(curvature, mid * step, reverse), footprint)) {
            return false;
        }
        for (int i = 1; i < steps; i++) {
            if (i == mid) {
                continue;
            }
            Pose2D sample = start.advance(curvature, i * step, reverse);
            if (!isPoseFree(sample, footprint)) {
                return false;
            }
        }
        return true;
    }

    /**
     * 计算精确 2D 欧氏距离变换（Felzenszwalb & Huttenlocher, 2012）。
     *
     * <p>两遍一维抛物线下包络：先沿 X、再沿 Z，时间复杂度严格 {@code O(W·H)}，无近似误差。
     * 若整张图没有任何障碍，则以到栅格四边外侧第一圈虚拟障碍的距离为准。</p>
     */
    private static float[] computeExactEdt(int w, int h, double cellSize, boolean[] blocked) {
        double[] rowDistSq = new double[w * h];
        double[] f = new double[Math.max(w, h)];
        int[] v = new int[Math.max(w, h)];
        double[] z = new double[Math.max(w, h) + 1];
        double[] d = new double[Math.max(w, h)];

        boolean anyBlocked = false;
        for (boolean b : blocked) {
            if (b) {
                anyBlocked = true;
                break;
            }
        }
        if (!anyBlocked) {
            float[] borderDist = new float[w * h];
            for (int gz = 0; gz < h; gz++) {
                int distZ = Math.min(gz + 1, h - gz);
                for (int gx = 0; gx < w; gx++) {
                    int distX = Math.min(gx + 1, w - gx);
                    borderDist[gz * w + gx] = (float) (Math.min(distX, distZ) * cellSize);
                }
            }
            return borderDist;
        }

        // 第一遍：按行做 1D 距离平方变换
        for (int gz = 0; gz < h; gz++) {
            int offset = gz * w;
            for (int gx = 0; gx < w; gx++) {
                f[gx] = blocked[offset + gx] ? 0.0 : INF_DIST_SQ;
            }
            edt1d(f, w, v, z, d);
            System.arraycopy(d, 0, rowDistSq, offset, w);
        }

        // 第二遍：按列做 1D 距离平方变换，并开方乘 cellSize
        float[] result = new float[w * h];
        for (int gx = 0; gx < w; gx++) {
            for (int gz = 0; gz < h; gz++) {
                f[gz] = rowDistSq[gz * w + gx];
            }
            edt1d(f, h, v, z, d);
            for (int gz = 0; gz < h; gz++) {
                // 同时考虑栅格边界外一格作为隐式障碍边界
                double borderCells = Math.min(Math.min(gx + 1, w - gx), Math.min(gz + 1, h - gz));
                double distCells = Math.min(Math.sqrt(d[gz]), borderCells);
                result[gz * w + gx] = (float) (distCells * cellSize);
            }
        }
        return result;
    }

    /** 1D 平方欧氏距离变换：求 {@code d[q] = min_p ((q - p)² + f[p])}。 */
    private static void edt1d(double[] f, int n, int[] v, double[] z, double[] d) {
        int k = -1;
        for (int q = 0; q < n; q++) {
            if (f[q] >= INF_DIST_SQ * 0.5) {
                continue;
            }
            if (k < 0) {
                k = 0;
                v[0] = q;
                z[0] = Double.NEGATIVE_INFINITY;
                z[1] = Double.POSITIVE_INFINITY;
                continue;
            }
            while (true) {
                int vk = v[k];
                double s = ((f[q] + (double) q * q) - (f[vk] + (double) vk * vk)) / (2.0 * (q - vk));
                if (s <= z[k]) {
                    k--;
                    if (k < 0) {
                        k = 0;
                        v[0] = q;
                        z[0] = Double.NEGATIVE_INFINITY;
                        z[1] = Double.POSITIVE_INFINITY;
                        break;
                    }
                } else {
                    k++;
                    v[k] = q;
                    z[k] = s;
                    z[k + 1] = Double.POSITIVE_INFINITY;
                    break;
                }
            }
        }
        // 全为 INF 的退化行/列
        if (k < 0) {
            Arrays.fill(d, 0, n, INF_DIST_SQ);
            return;
        }
        int cursor = 0;
        for (int q = 0; q < n; q++) {
            while (z[cursor + 1] < q) {
                cursor++;
            }
            int p = v[cursor];
            double diff = q - p;
            d[q] = diff * diff + f[p];
        }
    }

    /** 可行驶栅格构建器。 */
    public static final class Builder {

        private final double originX;
        private final double originZ;
        private final double cellSize;
        private final int width;
        private final int height;
        private final boolean[] blocked;
        private final float[] softCost;

        private Builder(double originX, double originZ, double cellSize, int width, int height) {
            if (!Double.isFinite(originX) || !Double.isFinite(originZ)) {
                throw new IllegalArgumentException("栅格原点必须是有限数");
            }
            if (!Double.isFinite(cellSize) || cellSize <= 0.0) {
                throw new IllegalArgumentException("单格边长必须是有限正数（m），实际为 " + cellSize);
            }
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("栅格尺寸必须为正：" + width + " x " + height);
            }
            this.originX = originX;
            this.originZ = originZ;
            this.cellSize = cellSize;
            this.width = width;
            this.height = height;
            this.blocked = new boolean[width * height];
            this.softCost = new float[width * height];
        }

        public Builder setBlocked(int gx, int gz, boolean value) {
            if (gx >= 0 && gx < width && gz >= 0 && gz < height) {
                blocked[gz * width + gx] = value;
            }
            return this;
        }

        public Builder fillBlocked(int minGx, int minGz, int maxGxInclusive, int maxGzInclusive) {
            for (int gz = Math.max(0, minGz); gz <= Math.min(height - 1, maxGzInclusive); gz++) {
                for (int gx = Math.max(0, minGx); gx <= Math.min(width - 1, maxGxInclusive); gx++) {
                    blocked[gz * width + gx] = true;
                }
            }
            return this;
        }

        public Builder setSoftCost(int gx, int gz, float extraCostMultiplier) {
            if (!Float.isFinite(extraCostMultiplier) || extraCostMultiplier < 0.0f) {
                throw new IllegalArgumentException("软代价倍率必须是非负有限数，实际为 " + extraCostMultiplier);
            }
            if (gx >= 0 && gx < width && gz >= 0 && gz < height) {
                softCost[gz * width + gx] = extraCostMultiplier;
            }
            return this;
        }

        public NavGrid build() {
            return new NavGrid(originX, originZ, cellSize, width, height,
                    blocked.clone(), softCost.clone());
        }
    }
}
