package io.github.sweetzonzi.machine_max.common.control.nav;

import java.util.Arrays;

/**
 * 2D 障碍感知启发式势场：以目标格为源点跑一遍 8 连通 Dijkstra。
 *
 * <p>Hybrid A* 直接用欧氏距离作启发函数时，遇墙或 U 形死胡同会展开大量无效节点；
 * 本类先按车体内切半径过滤掉“任何朝向都塞不进去”的窄格，求出每格到目标的绕障最短距离，
 * 既作为 Hybrid A* 的障碍感知下界，又在三维搜索开始前秒判目标是否连通。</p>
 *
 * <p>线程：构造完成后只读，任意线程可读。</p>
 */
public final class ObstacleHeuristic {

    private static final double SQRT2 = Math.sqrt(2.0);
    private static final int[] DX = {1, -1, 0, 0, 1, 1, -1, -1};
    private static final int[] DZ = {0, 0, 1, -1, 1, -1, 1, -1};
    private static final double[] STEP_FACTOR = {1.0, 1.0, 1.0, 1.0, SQRT2, SQRT2, SQRT2, SQRT2};

    private final NavGrid grid;
    private final double[] distance;

    private ObstacleHeuristic(NavGrid grid, double[] distance) {
        this.grid = grid;
        this.distance = distance;
    }

    /**
     * 为指定目标点与内切半径构建 2D 障碍感知距离场。
     *
     * <p>为了防止目标点紧贴墙边（控制点处恰好过宽但格心净空略小于内切半径）导致源点被误筛，
     * 源格与起终点紧邻的安全判据放宽到“非障碍且格心净空满足要求，或为源格本身”。
     * 对角移动要求两条正交邻格均非障碍，避免贴角穿墙。</p>
     *
     * @param grid 可行驶栅格
     * @param goalX 目标世界 X（格）
     * @param goalZ 目标世界 Z（格）
     * @param inscribedRadius 车体内切半径（m）
     * @return 2D 障碍感知启发式势场
     */
    public static ObstacleHeuristic compute(NavGrid grid, double goalX, double goalZ, double inscribedRadius) {
        int w = grid.width();
        int h = grid.height();
        int total = w * h;
        double[] dist = new double[total];
        Arrays.fill(dist, Double.POSITIVE_INFINITY);

        int goalGx = grid.toCellX(goalX);
        int goalGz = grid.toCellZ(goalZ);
        if (!grid.inBounds(goalGx, goalGz) || grid.isBlocked(goalGx, goalGz)) {
            return new ObstacleHeuristic(grid, dist);
        }

        // 保守门槛：格心与车体中心在同一格内最多偏离半格对角线，所以对格心净空减去半格余量，
        // 避免窄门洞里格心偏离轴线时把实际能过的通道误判为不可达（精确碰撞仍由 Hybrid A* 多圆负责）。
        double passableClearance = Math.max(0.0, inscribedRadius - grid.cellSize() * 0.5);
        double cellSize = grid.cellSize();

        MinHeap heap = new MinHeap(Math.min(total, 256));
        int goalIdx = goalGz * w + goalGx;
        dist[goalIdx] = 0.0;
        heap.push(goalIdx, 0.0);

        while (!heap.isEmpty()) {
            double currentDist = heap.peekKey();
            int currentIdx = heap.pop();
            if (currentDist > dist[currentIdx] + 1.0e-9) {
                continue;
            }
            int cx = currentIdx % w;
            int cz = currentIdx / w;
            for (int dir = 0; dir < 8; dir++) {
                int nx = cx + DX[dir];
                int nz = cz + DZ[dir];
                if (!grid.inBounds(nx, nz) || grid.isBlocked(nx, nz)) {
                    continue;
                }
                // 对角移动禁止贴角穿墙
                if (dir >= 4 && (grid.isBlocked(cx + DX[dir], cz) || grid.isBlocked(cx, cz + DZ[dir]))) {
                    continue;
                }
                if (grid.cellClearance(nx, nz) < passableClearance) {
                    continue;
                }
                double nextDist = currentDist + STEP_FACTOR[dir] * cellSize;
                int nextIdx = nz * w + nx;
                if (nextDist < dist[nextIdx]) {
                    dist[nextIdx] = nextDist;
                    heap.push(nextIdx, nextDist);
                }
            }
        }
        return new ObstacleHeuristic(grid, dist);
    }

    /**
     * 查询某格是否可连通到目标。
     *
     * @param wx 世界 X（格）
     * @param wz 世界 Z（格）
     * @return 2D 连通时为 {@code true}
     */
    public boolean isReachable(double wx, double wz) {
        return Double.isFinite(rawDistanceAt(wx, wz));
    }

    /**
     * 查询世界坐标到目标的 2D 绕障距离下界（m）。
     *
     * <p>为了保持可采纳性（不因离散格心偏移高估真实连续距离），减去一个格边长并夹在 0 以上。</p>
     *
     * @param wx 世界 X（格）
     * @param wz 世界 Z（格）
     * @return 绕障距离下界（m）；不可达时返回 {@link Double#POSITIVE_INFINITY}
     */
    public double distanceAt(double wx, double wz) {
        double raw = rawDistanceAt(wx, wz);
        if (!Double.isFinite(raw)) {
            return Double.POSITIVE_INFINITY;
        }
        return Math.max(0.0, raw - grid.cellSize());
    }

    private double rawDistanceAt(double wx, double wz) {
        int gx = grid.toCellX(wx);
        int gz = grid.toCellZ(wz);
        if (!grid.inBounds(gx, gz)) {
            return Double.POSITIVE_INFINITY;
        }
        double direct = distance[gz * grid.width() + gx];
        if (Double.isFinite(direct)) {
            return direct;
        }
        // 起点恰落在窄门边缘格、格心净空略低于门槛时，退查 4 邻格避免误判不可达
        double best = Double.POSITIVE_INFINITY;
        for (int dir = 0; dir < 4; dir++) {
            int nx = gx + DX[dir];
            int nz = gz + DZ[dir];
            if (grid.inBounds(nx, nz)) {
                double candidate = distance[nz * grid.width() + nx];
                if (candidate < best) {
                    best = candidate + grid.cellSize();
                }
            }
        }
        return best;
    }

    /** 无装箱原始类型最小堆（索引 + 距离）。 */
    private static final class MinHeap {

        private int[] indices;
        private double[] keys;
        private int size;

        MinHeap(int initialCapacity) {
            int cap = Math.max(16, initialCapacity);
            this.indices = new int[cap];
            this.keys = new double[cap];
        }

        boolean isEmpty() {
            return size == 0;
        }

        double peekKey() {
            return keys[0];
        }

        void push(int index, double key) {
            if (size == indices.length) {
                int nextCap = indices.length << 1;
                indices = Arrays.copyOf(indices, nextCap);
                keys = Arrays.copyOf(keys, nextCap);
            }
            int pos = size++;
            while (pos > 0) {
                int parent = (pos - 1) >>> 1;
                if (keys[parent] <= key) {
                    break;
                }
                indices[pos] = indices[parent];
                keys[pos] = keys[parent];
                pos = parent;
            }
            indices[pos] = index;
            keys[pos] = key;
        }

        int pop() {
            int top = indices[0];
            size--;
            if (size > 0) {
                int lastIdx = indices[size];
                double lastKey = keys[size];
                int pos = 0;
                int half = size >>> 1;
                while (pos < half) {
                    int child = (pos << 1) + 1;
                    int right = child + 1;
                    if (right < size && keys[right] < keys[child]) {
                        child = right;
                    }
                    if (lastKey <= keys[child]) {
                        break;
                    }
                    indices[pos] = indices[child];
                    keys[pos] = keys[child];
                    pos = child;
                }
                indices[pos] = lastIdx;
                keys[pos] = lastKey;
            }
            return top;
        }
    }
}
