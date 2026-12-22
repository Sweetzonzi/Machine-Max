package io.github.sweetzonzi.machine_max.common.mech.part;

import cn.solarmoon.spark_core.physics.terrain.climb.ClimbRange;
import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField;
import net.minecraft.core.BlockPos;
import org.jetbrains.annotations.Nullable;

import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;

/**
 * 非攀爬辅助地面零件（{@code block_collision = ground} 且 {@code climb_assist = false}）的
 * 物理线程惰性判定与按需高度场缓存。
 *
 * <p>核心职责：</p>
 * <ol>
 *   <li><b>单步列去重</b>：按 {@code (stepTick, bx, bz)} 缓存当前物理步内已判定的方块列可爬区间
 *       {@code [firstY, endY)} 与连续参考底高 {@code refBottomY}，避免同一接触方块在
 *       {@code preProcessBlockCollision}、{@code handleTerrainCollision} 以及同块多流形点间重复扫描。</li>
 *   <li><b>同块一致性</b>：参考底高始终在方块列水平中心 {@code (bx + 0.5, bz + 0.5)} 采样，
 *       不读取接触点 Y，确保同一步内同一块的多条接触得出完全一致的可爬判定。</li>
 *   <li><b>2 槽懒分配高度场</b>：平时不触地时不分配也不重建 {@link LocalHeightField}；
 *       仅在确认为可爬方块时，按接触格中心按需刷新局部高度场。2 个槽位可同时覆盖长底盘前后两端触地，
 *       避免单步内交替重建抖动。</li>
 * </ol>
 *
 * <p>调用线程：物理线程独占，非线程安全。</p>
 */
final class LazyGroundCache {
    /** 高度场重建回调，便于生产路径复用 {@code TerrainSamples}、单元测试注入合成地形。 */
    @FunctionalInterface
    interface FieldRebuilder {
        void rebuild(LocalHeightField field, int centerX, int centerZ, float baseY);
    }

    static final int COLUMN_CACHE_CAPACITY = 8;
    static final int FIELD_SLOTS = 2;
    static final int FIELD_RADIUS = 3;
    /** 命中高度场缓存时要求目标方块距网格边界至少留出 1 格，保证 {@code getNormal} 的 ±0.5 差分不越界。 */
    static final int FIELD_MARGIN = 1;
    /** 参考底高竖直偏移超过此阈值（米）时刷新对应高度场槽。 */
    static final float BASE_Y_REFRESH_THRESHOLD = 0.75f;
    /** 单个高度场槽的最大缓存步龄（物理步）。 */
    static final int MAX_FIELD_AGE_STEPS = 100;

    private static final class FieldSlot {
        @Nullable
        LocalHeightField field;
        float baseY = Float.NaN;
        int rebuiltStep;
        int lastUsedStep;
    }

    // 单步快照与列缓存（按 cachedStep 失效）
    private int cachedStep = Integer.MIN_VALUE;
    private boolean stepInitialized;
    private boolean planeComputed;
    @Nullable
    private TerrainGeometry.BottomPlane cachedPlane;

    private final int[] colX = new int[COLUMN_CACHE_CAPACITY];
    private final int[] colZ = new int[COLUMN_CACHE_CAPACITY];
    private final int[] colFirstY = new int[COLUMN_CACHE_CAPACITY];
    private final int[] colEndY = new int[COLUMN_CACHE_CAPACITY];
    private final float[] colRefY = new float[COLUMN_CACHE_CAPACITY];
    private int colCount;
    private int colCursor;

    // 跨步 2 槽懒分配高度场缓存
    private final FieldSlot[] slots = new FieldSlot[]{new FieldSlot(), new FieldSlot()};

    /**
     * 查询指定接触方块是否可爬；仅当确认为可爬方块时返回覆盖该方块的局部高度场，否则返回 {@code null}。
     *
     * @param stepTick        当前物理步号
     * @param blockPos        当前接触解析出的世界方块坐标
     * @param stepHeight      零件允许跨越的最大高度（米）；负值表示禁用
     * @param planeSupplier   本步首次接触时惰性计算倾斜底面的回调
     * @param topAtSupplier   需要扫描方块列时惰性提供列顶高查询器的回调
     * @param fieldRebuilder  需要刷新高度场时使用的重建回调
     * @return 覆盖 {@code blockPos} 的有效局部高度场；不可爬或参考面停用时返回 {@code null}
     */
    @Nullable
    LocalHeightField resolveForBlock(int stepTick,
                                     BlockPos blockPos,
                                     float stepHeight,
                                     Supplier<TerrainGeometry.BottomPlane> planeSupplier,
                                     Supplier<ToDoubleFunction<BlockPos>> topAtSupplier,
                                     FieldRebuilder fieldRebuilder) {
        if (stepHeight < 0f) return null;
        if (!stepInitialized || stepTick != cachedStep) {
            cachedStep = stepTick;
            stepInitialized = true;
            planeComputed = false;
            cachedPlane = null;
            colCount = 0;
            colCursor = 0;
        }

        int bx = blockPos.getX();
        int by = blockPos.getY();
        int bz = blockPos.getZ();

        int idx = findCachedColumn(bx, bz);
        int firstY;
        int endY;
        float refY;
        if (idx >= 0) {
            firstY = colFirstY[idx];
            endY = colEndY[idx];
            refY = colRefY[idx];
        } else {
            if (!planeComputed) {
                cachedPlane = planeSupplier.get();
                planeComputed = true;
            }
            if (cachedPlane == null || !cachedPlane.enabled()) {
                putColumn(bx, bz, 0, 0, Float.NaN);
                return null;
            }
            refY = cachedPlane.referenceY(bx + 0.5, bz + 0.5);
            if (!Float.isFinite(refY)) {
                putColumn(bx, bz, 0, 0, Float.NaN);
                return null;
            }
            firstY = ClimbRange.firstBlockY(refY);
            endY = new ClimbRange(refY, stepHeight).climbableEndY(bx, bz, topAtSupplier.get());
            putColumn(bx, bz, firstY, endY, refY);
        }

        if (by < firstY || by >= endY || !Float.isFinite(refY)) {
            return null;
        }
        return ensureHeightField(stepTick, bx, bz, refY, fieldRebuilder);
    }

    /** 供测试检查当前已懒分配的高度场槽位数。 */
    int allocatedFieldCount() {
        int count = 0;
        for (FieldSlot slot : slots) {
            if (slot.field != null) count++;
        }
        return count;
    }

    private int findCachedColumn(int bx, int bz) {
        for (int i = 0; i < colCount; i++) {
            if (colX[i] == bx && colZ[i] == bz) return i;
        }
        return -1;
    }

    private void putColumn(int bx, int bz, int firstY, int endY, float refY) {
        int slot;
        if (colCount < COLUMN_CACHE_CAPACITY) {
            slot = colCount++;
        } else {
            slot = colCursor;
            colCursor = (colCursor + 1) % COLUMN_CACHE_CAPACITY;
        }
        colX[slot] = bx;
        colZ[slot] = bz;
        colFirstY[slot] = firstY;
        colEndY[slot] = endY;
        colRefY[slot] = refY;
    }

    private LocalHeightField ensureHeightField(int stepTick, int bx, int bz, float refY, FieldRebuilder rebuilder) {
        FieldSlot reuse = null;
        for (FieldSlot slot : slots) {
            if (slot.field == null) continue;
            int age = stepTick - slot.rebuiltStep;
            boolean fresh = age >= 0 && age < MAX_FIELD_AGE_STEPS;
            if (fresh
                    && Math.abs(slot.baseY - refY) <= BASE_Y_REFRESH_THRESHOLD
                    && slot.field.coversBlock(bx, bz, FIELD_MARGIN)) {
                slot.lastUsedStep = stepTick;
                return slot.field;
            }
        }
        // 优先选择尚未分配的空槽；均已分配时淘汰最近最少使用的槽。
        for (FieldSlot slot : slots) {
            if (slot.field == null) {
                reuse = slot;
                break;
            }
            if (reuse == null || slot.lastUsedStep < reuse.lastUsedStep) {
                reuse = slot;
            }
        }
        if (reuse.field == null) {
            reuse.field = new LocalHeightField(FIELD_RADIUS);
        }
        rebuilder.rebuild(reuse.field, bx, bz, refY);
        reuse.baseY = refY;
        reuse.rebuiltStep = stepTick;
        reuse.lastUsedStep = stepTick;
        return reuse.field;
    }
}
