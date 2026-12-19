package io.github.sweetzonzi.machine_max.util.terrain;

import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.physics.terrain.SectionSnapshot;
import com.jme3.math.Vector3f;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

public class LocalHeightField {

    /** 表面类型：硬质（镐/斧可挖掘或基岩）、软质（锹可挖掘）、无（空气/树叶等） */
    enum SurfaceType { HARD, SOFT, NONE }

    /**
     * 高度场半径（单位：方块）
     */
    private final int radius;

    /**
     * 网格尺寸 = 2R+1
     */
    private final int size;

    /** 硬质表面原始高度（镐/斧可挖掘或基岩） */
    private final float[][] hardRawHeight;
    /** 软质表面原始高度（锹可挖掘） */
    private final float[][] softRawHeight;
    /** 硬质表面平滑高度 */
    private final float[][] hardSmoothHeight;
    /** 软质表面平滑高度 */
    private final float[][] softSmoothHeight;
    /** 每格表面类型，决定查询时使用哪张高度场 */
    private final SurfaceType[][] surfaceType;

    /**
     * 高度场左下角世界坐标
     */
    private int originX;
    private int originZ;

    public LocalHeightField(int radius) {
        this.radius = radius;
        this.size = radius * 2 + 1;
        this.hardRawHeight = new float[size][size];
        this.softRawHeight = new float[size][size];
        this.hardSmoothHeight = new float[size][size];
        this.softSmoothHeight = new float[size][size];
        this.surfaceType = new SurfaceType[size][size];
    }

    /**
     * 构建部件附近的局部高度场
     * <p>
     * 分别构建硬质场和软质场，各自独立平滑。
     * 硬质表面（石材、木材、基岩等）的平滑不受相邻软质地面（泥土、沙子等）影响，
     * 从而避免铺装路面被地面拉成拱形。
     *
     * @param level   物理世界
     * @param centerX 高度场中心方块X
     * @param centerZ 高度场中心方块Z
     * @param baseY   部件底部参考高度
     */
    public void rebuild(PhysicsLevel level, int centerX, int centerZ, float baseY) {

        originX = centerX - radius;
        originZ = centerZ - radius;

        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                int wx = originX + x;
                int wz = originZ + z;
                sampleColumn(level, wx, wz, baseY, x, z);
            }
        }

        smooth();
    }

    /**
     * 分别平滑硬质与软质高度场，并将结果写入对应缓存。
     * <p>每张高度场执行三轮邻域平滑，空气列保持为空。</p>
     */
    void smooth() {
        smoothField(hardRawHeight, hardSmoothHeight, 3);
        smoothField(softRawHeight, softSmoothHeight, 3);
    }

    /**
     * 该方块状态是不是高度场认的地表：硬质（镐/斧可挖掘或基岩）或软质（锹可挖掘）。
     *
     * <p>这是「地形表面」的唯一判据，高度场与攀爬辅助的可爬方块清单都按它分类。
     * 返回 false 的方块（树叶、植株、羊毛、干草捆等既非硬质也非软质的方块）不参与高度场，
     * 因此在高度场接管的地形接触里也没有可供替换的平滑面。</p>
     *
     * <p>调用线程：任意。</p>
     *
     * @param state 待判定的方块状态
     * @return 方块属于硬质或软质高度场表面时返回 {@code true}
     */
    public static boolean isHeightFieldSurface(BlockState state) {
        return surfaceOf(state) != null;
    }

    /**
     * 按方块可挖掘工具类型选择硬质或软质高度场。
     *
     * @param state 待分类的方块状态
     * @return 对应的高度场表面类型；方块不属于任一类型时返回 {@code null}
     */
    private static SurfaceType surfaceOf(BlockState state) {
        if (state.is(BlockTags.MINEABLE_WITH_PICKAXE)
                || state.is(BlockTags.MINEABLE_WITH_AXE)
                || state.is(Blocks.BEDROCK)) {
            return SurfaceType.HARD;
        }
        if (state.is(BlockTags.MINEABLE_WITH_SHOVEL)) return SurfaceType.SOFT;
        return null;
    }

    /**
     * 采样某一方块柱的最高碰撞高度，并按方块类型分入硬质/软质高度场
     * <p>
     * 分类规则：
     * <ul>
     *   <li>硬质：镐可挖掘、斧可挖掘或基岩 → 填入硬质场，软质场置 -∞</li>
     *   <li>软质：锹可挖掘 → 填入软质场，硬质场置 -∞</li>
     *   <li>其他（树叶、植株等非硬非软方块）：两场均置 -∞，不参与平滑</li>
     * </ul>
     * 两张高度场完全互补，确保平滑时各场只与同类型邻居交互。
     *
     * @param level 物理世界
     * @param wx    世界X坐标
     * @param wz    世界Z坐标
     * @param baseY 部件底部参考高度
     * @param gx    网格X索引
     * @param gz    网格Z索引
     */
    private void sampleColumn(PhysicsLevel level, int wx, int wz, float baseY, int gx, int gz) {

        int by = (int) Math.floor(baseY);

        float highestHeight = Float.NEGATIVE_INFINITY;
        SurfaceType highestType = SurfaceType.NONE;

        // 【修复】从上往下扫描碰撞体，找到的第一个有效碰撞体即为实际地表，
        // 避免地下空洞导致下方方块被误判为表面。
        for (int dy = 4; dy >= -2; dy--) {

            BlockPos pos = new BlockPos(wx, by + dy, wz);

            SectionSnapshot.BlockSnapshot snap =
                    level.terrainManager.getBlockSnapshotAt(pos);

            // 区块未加载，继续向下查找
            if (snap == null) continue;

            BlockState state = snap.getState();

            var shape = state.getCollisionShape(
                    EmptyBlockGetter.INSTANCE,
                    BlockPos.ZERO
            );

            // 空气等无碰撞方块，继续向下查找
            if (shape.isEmpty()) continue;

            float height = (float) shape.max(Direction.Axis.Y);
            float worldHeight = pos.getY() + height;

            // 判断方块表面类型
            SurfaceType type = surfaceOf(state);
            if (type == null) continue; // 树叶等非硬非软方块跳过，不参与高度场

            highestHeight = worldHeight;
            highestType = type;
            break; // 已找到实际地表，停止向下搜索
        }

        setColumn(gx, gz, highestType, highestHeight);
    }

    /**
     * 写入网格列的表面分类与原始高度，并同步设置硬质、软质两张高度场。
     * <p>未使用的表面类型以负无穷标记，避免平滑或查询时跨越不同表面。</p>
     *
     * @param gx 网格内的 X 索引，范围为 {@code [0, size)}
     * @param gz 网格内的 Z 索引，范围为 {@code [0, size)}
     * @param highestType 该列地表所属的高度场类型
     * @param highestHeight 该列地表顶面的世界高度，单位为方块坐标；无地表时应传负无穷
     */
    void setColumn(int gx, int gz, SurfaceType highestType, float highestHeight) {
        surfaceType[gx][gz] = highestType;
        if (highestType == SurfaceType.HARD) {
            hardRawHeight[gx][gz] = highestHeight;
            hardSmoothHeight[gx][gz] = highestHeight;
            softRawHeight[gx][gz] = Float.NEGATIVE_INFINITY;
            softSmoothHeight[gx][gz] = Float.NEGATIVE_INFINITY;
        } else if (highestType == SurfaceType.SOFT) {
            hardRawHeight[gx][gz] = Float.NEGATIVE_INFINITY;
            hardSmoothHeight[gx][gz] = Float.NEGATIVE_INFINITY;
            softRawHeight[gx][gz] = highestHeight;
            softSmoothHeight[gx][gz] = highestHeight;
        } else {
            hardRawHeight[gx][gz] = Float.NEGATIVE_INFINITY;
            hardSmoothHeight[gx][gz] = Float.NEGATIVE_INFINITY;
            softRawHeight[gx][gz] = Float.NEGATIVE_INFINITY;
            softSmoothHeight[gx][gz] = Float.NEGATIVE_INFINITY;
        }
    }

    /**
     * 物理线程对单张高度场进行邻域平滑。每轮只纳入等高或更低的有效邻居，空列保持负无穷。
     * <p>采样场与输出场交替读写，三轮结果直接落在输出场。每次重建都会完整采样两种地表。</p>
     *
     * @param rawField    采样高度，单位为米，偶数轮用作输出缓冲
     * @param smoothField 独立的平滑高度输出缓冲，单位为米
     * @param iterations  非负的平滑轮数
     */
    private void smoothField(float[][] rawField, float[][] smoothField, int iterations) {

        float[][] src = rawField;
        float[][] dst = smoothField;

        // 等高面和空场每轮卷积均原样输出。
        float first = rawField[0][0];
        boolean flat = Float.floatToRawIntBits(first) != Float.floatToRawIntBits(-0f);
        for (int x = 0; flat && x < size; x++) {
            for (int z = 0; z < size; z++) {
                if (Float.floatToIntBits(rawField[x][z]) != Float.floatToIntBits(first)) {
                    flat = false;
                    break;
                }
            }
        }
        if (flat) {
            for (int x = 0; x < size; x++) System.arraycopy(rawField[x], 0, smoothField[x], 0, size);
            return;
        }

        for (int iter = 0; iter < iterations; iter++) {

            for (int x = 0; x < size; x++) {
                for (int z = 0; z < size; z++) {

                    float center = src[x][z];

                    // 如果该列为空气（断崖）
                    if (center == Float.NEGATIVE_INFINITY) {
                        dst[x][z] = center;
                        continue;
                    }

                    float deltaSum = 0f;
                    float weight = 0f;

                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {

                            if (dx == 0 && dz == 0) continue;

                            // 将邻域索引钳制在网格边界内。
                            int sx = Math.max(0, Math.min(size - 1, x + dx));
                            int sz = Math.max(0, Math.min(size - 1, z + dz));

                            float h = src[sx][sz];

                            // 跳过空气
                            if (h == Float.NEGATIVE_INFINITY) continue;

                            float w = (dx == 0 || dz == 0) ? 1f : 0.5f;

                            float delta = h - center;
                            if (delta > 0) continue; // 比自身高的地形不纳入考虑，避免被额外抬高产生突变阶梯
                            deltaSum += delta * w;
                            weight += w;
                        }
                    }

                    if (weight == 0) {
                        dst[x][z] = center;
                        continue;
                    }

                    float delta = deltaSum / weight;

                    float h = center + delta;

                    // 不允许超过原始高度
                    if (h > rawField[x][z]) {
                        h = rawField[x][z];
                    }

                    dst[x][z] = h;
                }
            }

            // 交换本轮输入与输出缓冲区。
            float[][] tmp = src;
            src = dst;
            dst = tmp;
        }

        // 偶数轮的结果位于采样场。
        if (src == smoothField) return;
        for (int x = 0; x < size; x++) {
            System.arraycopy(src[x], 0, smoothField[x], 0, size);
        }
    }

    /**
     * 双线性插值获取高度
     * <p>
     * 根据查询位置所在网格的表面类型，自动路由到硬质或软质高度场。
     * 硬质路面与软质地面的平滑结果彼此隔离，互不干扰。
     *
     * @param worldX 世界X
     * @param worldZ 世界Z
     * @return 高度，若该位置无表面（空气）则返回负无穷
     */
    public float getHeight(float worldX, float worldZ) {
        // 将世界坐标映射到网格坐标（网格原点为左下角方块中心）
        float u = worldX - (originX + 0.5f);
        float v = worldZ - (originZ + 0.5f);

        int x0 = (int) Math.floor(u);
        int z0 = (int) Math.floor(v);

        // 边界裁剪（允许的网格索引范围 [0, size-1] 对应 u ∈ [-0.5, size-0.5)）
        if (x0 < 0) x0 = 0;
        if (z0 < 0) z0 = 0;
        if (x0 >= size - 1) x0 = size - 2;
        if (z0 >= size - 1) z0 = size - 2;

        float fx = u - x0;   // 插值权重（范围 [0,1]）
        float fz = v - z0;

        // 根据主格点表面类型选择对应高度场
        SurfaceType type = surfaceType[x0][z0];
        float[][] field;
        if (type == SurfaceType.HARD) {
            field = hardSmoothHeight;
        } else if (type == SurfaceType.SOFT) {
            field = softSmoothHeight;
        } else {
            return Float.NEGATIVE_INFINITY;
        }

        float h00 = field[x0][z0];
        float h10 = field[x0 + 1][z0];
        float h01 = field[x0][z0 + 1];
        float h11 = field[x0 + 1][z0 + 1];

        // 若任一角为断崖，则整点无效
        if (h00 == Float.NEGATIVE_INFINITY ||
                h10 == Float.NEGATIVE_INFINITY ||
                h01 == Float.NEGATIVE_INFINITY ||
                h11 == Float.NEGATIVE_INFINITY) {
            return Float.NEGATIVE_INFINITY;
        }

        float hx0 = h00 + (h10 - h00) * fx;
        float hx1 = h01 + (h11 - h01) * fx;
        return hx0 + (hx1 - hx0) * fz;
    }

    /**
     * 计算高度场法线
     * <p>
     * 使用中心差分估计梯度：
     * <p>
     * dh/dx = (h(x+ε) - h(x-ε)) / 2ε
     * dh/dz = (h(z+ε) - h(z-ε)) / 2ε
     * <p>
     * 最终法线：
     * <p>
     * (-dh/dx, 1, -dh/dz)
     */
    /**
     * 根据局部高度场的中心差分梯度估算表面单位法线。
     * <p>查询点附近缺少完整高度样本时返回竖直向上的单位向量。</p>
     *
     * @param x 查询点的世界 X 坐标
     * @param z 查询点的世界 Z 坐标
     * @return 高度场表面法线，指向上方
     */
    public Vector3f getNormal(float x, float z) {

        float eps = 0.5f;

        float hL = getHeight(x - eps, z);
        float hR = getHeight(x + eps, z);
        float hD = getHeight(x, z - eps);
        float hU = getHeight(x, z + eps);

        if (Float.isInfinite(hL) ||
                Float.isInfinite(hR) ||
                Float.isInfinite(hD) ||
                Float.isInfinite(hU)) {
            return new Vector3f(0, 1, 0);
        }

        float dx = (hR - hL) / (2 * eps);
        float dz = (hU - hD) / (2 * eps);

        Vector3f n = new Vector3f(-dx, 1f, -dz);
        return n.normalize();
    }

    /**
     * 求解轮胎球面与高度场的真实接触
     * <p>
     * 使用固定点迭代：
     * <p>
     * 1 初始点使用 Bullet 提供的接触点
     * 2 根据高度场法线反推球面接触点
     * 3 更新接触点并重复
     * <p>
     * 由于地形坡度有限，通常 2~3 次即可收敛。
     *
     * @param wheelCenter    轮胎球心
     * @param radius         轮胎半径
     * @param initialContact Bullet 提供的接触点
     * @return 迭代求得的高度场接触点、法线和侵入深度；高度场无效时深度为非有限值
     */
    public ContactResult solveContact(
            Vector3f wheelCenter,
            float radius,
            Vector3f initialContact) {

        float x = initialContact.x;
        float z = initialContact.z;

        Vector3f normal = new Vector3f();
        if (wheelCenter.subtract(initialContact).lengthSquared() > 1e-6f)
            for (int i = 0; i < 3; i++) {

                float h = getHeight(x, z);

                if (Float.isInfinite(h)) break;

                normal.set(getNormal(x, z));

                // 根据法线反推球面接触点
                x = wheelCenter.x - normal.x * radius;
                z = wheelCenter.z - normal.z * radius;
            }

        float h = getHeight(x, z);

        Vector3f contact = new Vector3f(x, h, z);

        normal.set(getNormal(x, z));

        float penetration =
                radius - (wheelCenter.y - h) / normal.y;

        return new ContactResult(contact, normal, penetration);
    }

    /**
     * 接触求解结果
     *
     * @param contact     接触点
     * @param normal      接触法线
     * @param penetration 侵入深度
     */
    public record ContactResult(Vector3f contact, Vector3f normal, float penetration) {
    }
}
