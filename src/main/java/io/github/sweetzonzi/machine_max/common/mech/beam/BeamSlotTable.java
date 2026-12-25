package io.github.sweetzonzi.machine_max.common.mech.beam;

import cn.solarmoon.spark_core.physics.PenetrationKey;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 活跃光束的 SoA 槽位表（支持 O(1) {@code swapRemove}、按 id / ownerKey 索引与自动扩容）。
 *
 * <p>纯数据结构，不依赖 {@code ServerLevel}，便于 JUnit 直接验证扩容与删除一致性。</p>
 */
public final class BeamSlotTable {

    public static final int DEFAULT_CAPACITY = 16;
    public static final int STALE_LIMIT_TICKS = 3;

    /**
     * 一条光束在某刻的发射位姿。
     *
     * @param rayOrigin    逻辑射线起点（玩家眼位或物理炮口）
     * @param visualOrigin 视觉出光口（手部/模型枪口）
     * @param direction    参考发射方向（建议单位向量）
     * @param up           参考上方向（矩形截面滚转与漂移基底）
     */
    public record BeamPose(Vec3 rayOrigin, Vec3 visualOrigin, Vec3 direction, Vec3 up) {
    }

    private int nextBeamId = 1;
    private int count = 0;
    private int capacity;

    public int[] beamId;
    public int[] ownerKey;
    public BeamPreset[] preset;

    public double[] srcX, srcY, srcZ;
    public double[] visSrcX, visSrcY, visSrcZ;
    public double[] refDirX, refDirY, refDirZ;
    public double[] prevDirX, prevDirY, prevDirZ;
    public double[] upX, upY, upZ;

    public float[] driftAziMil;
    public float[] driftEleMil;
    public double[] currentLength;

    public int[] remainingTicks;
    public int[] staleTicks;
    public boolean[] updatedThisTick;

    public Object[] shooter;
    public Supplier<BeamPose>[] poseProvider;
    public Set<PenetrationKey>[] ignoredKeys;

    private final Map<Integer, Integer> idToIndex = new HashMap<>();
    private final Map<Integer, Integer> ownerKeyToId = new HashMap<>();

    public BeamSlotTable() {
        this(DEFAULT_CAPACITY);
    }

    @SuppressWarnings("unchecked")
    public BeamSlotTable(int initialCapacity) {
        this.capacity = Math.max(4, initialCapacity);
        this.beamId = new int[capacity];
        this.ownerKey = new int[capacity];
        this.preset = new BeamPreset[capacity];
        this.srcX = new double[capacity];
        this.srcY = new double[capacity];
        this.srcZ = new double[capacity];
        this.visSrcX = new double[capacity];
        this.visSrcY = new double[capacity];
        this.visSrcZ = new double[capacity];
        this.refDirX = new double[capacity];
        this.refDirY = new double[capacity];
        this.refDirZ = new double[capacity];
        this.prevDirX = new double[capacity];
        this.prevDirY = new double[capacity];
        this.prevDirZ = new double[capacity];
        this.upX = new double[capacity];
        this.upY = new double[capacity];
        this.upZ = new double[capacity];
        this.driftAziMil = new float[capacity];
        this.driftEleMil = new float[capacity];
        this.currentLength = new double[capacity];
        this.remainingTicks = new int[capacity];
        this.staleTicks = new int[capacity];
        this.updatedThisTick = new boolean[capacity];
        this.shooter = new Object[capacity];
        this.poseProvider = new Supplier[capacity];
        this.ignoredKeys = new Set[capacity];
    }

    public int count() {
        return count;
    }

    public int capacity() {
        return capacity;
    }

    public int findIndexById(int id) {
        Integer idx = idToIndex.get(id);
        return idx == null ? -1 : idx;
    }

    public int findIdByOwnerKey(int key) {
        if (key == 0) {
            return -1;
        }
        Integer id = ownerKeyToId.get(key);
        return id == null ? -1 : id;
    }

    public int add(
            int ownerKey,
            BeamPose initialPose,
            BeamPreset preset,
            float initDriftAziMil,
            float initDriftEleMil,
            @Nullable Object shooter,
            @Nullable Supplier<BeamPose> poseProvider,
            @Nullable Set<PenetrationKey> ignoredKeys
    ) {
        ensureCapacity(count + 1);
        int idx = count++;
        int id = nextBeamId++;
        if (nextBeamId <= 0) {
            nextBeamId = 1;
        }

        Vec3 normDir = normalizeOrDefault(initialPose.direction(), new Vec3(0.0, 0.0, 1.0));
        Vec3 normUp = normalizeOrDefault(initialPose.up(), new Vec3(0.0, 1.0, 0.0));

        this.beamId[idx] = id;
        this.ownerKey[idx] = ownerKey;
        this.preset[idx] = preset;

        this.srcX[idx] = initialPose.rayOrigin().x;
        this.srcY[idx] = initialPose.rayOrigin().y;
        this.srcZ[idx] = initialPose.rayOrigin().z;

        this.visSrcX[idx] = initialPose.visualOrigin().x;
        this.visSrcY[idx] = initialPose.visualOrigin().y;
        this.visSrcZ[idx] = initialPose.visualOrigin().z;

        this.refDirX[idx] = normDir.x;
        this.refDirY[idx] = normDir.y;
        this.refDirZ[idx] = normDir.z;

        this.prevDirX[idx] = normDir.x;
        this.prevDirY[idx] = normDir.y;
        this.prevDirZ[idx] = normDir.z;

        this.upX[idx] = normUp.x;
        this.upY[idx] = normUp.y;
        this.upZ[idx] = normUp.z;

        this.driftAziMil[idx] = initDriftAziMil;
        this.driftEleMil[idx] = initDriftEleMil;
        this.currentLength[idx] = preset.range();

        this.remainingTicks[idx] = preset.isBurst()
                ? preset.burstDurationTicks()
                : (preset.isContinuous() ? Integer.MAX_VALUE : 1);
        this.staleTicks[idx] = 0;
        this.updatedThisTick[idx] = true;

        this.shooter[idx] = shooter;
        this.poseProvider[idx] = poseProvider;
        this.ignoredKeys[idx] = ignoredKeys;

        idToIndex.put(id, idx);
        if (ownerKey != 0) {
            ownerKeyToId.put(ownerKey, id);
        }
        return id;
    }

    public void updateSource(int idx, BeamPose pose) {
        Vec3 normDir = normalizeOrDefault(pose.direction(), new Vec3(refDirX[idx], refDirY[idx], refDirZ[idx]));
        Vec3 normUp = normalizeOrDefault(pose.up(), new Vec3(upX[idx], upY[idx], upZ[idx]));

        srcX[idx] = pose.rayOrigin().x;
        srcY[idx] = pose.rayOrigin().y;
        srcZ[idx] = pose.rayOrigin().z;

        visSrcX[idx] = pose.visualOrigin().x;
        visSrcY[idx] = pose.visualOrigin().y;
        visSrcZ[idx] = pose.visualOrigin().z;

        refDirX[idx] = normDir.x;
        refDirY[idx] = normDir.y;
        refDirZ[idx] = normDir.z;

        upX[idx] = normUp.x;
        upY[idx] = normUp.y;
        upZ[idx] = normUp.z;

        staleTicks[idx] = 0;
        updatedThisTick[idx] = true;
    }

    public void swapRemove(int idx) {
        if (idx < 0 || idx >= count) {
            return;
        }
        int removedId = beamId[idx];
        int removedOwnerKey = ownerKey[idx];
        int last = count - 1;

        idToIndex.remove(removedId);
        if (removedOwnerKey != 0) {
            Integer mapped = ownerKeyToId.get(removedOwnerKey);
            if (mapped != null && mapped == removedId) {
                ownerKeyToId.remove(removedOwnerKey);
            }
        }

        if (idx != last) {
            beamId[idx] = beamId[last];
            ownerKey[idx] = ownerKey[last];
            preset[idx] = preset[last];

            srcX[idx] = srcX[last];
            srcY[idx] = srcY[last];
            srcZ[idx] = srcZ[last];

            visSrcX[idx] = visSrcX[last];
            visSrcY[idx] = visSrcY[last];
            visSrcZ[idx] = visSrcZ[last];

            refDirX[idx] = refDirX[last];
            refDirY[idx] = refDirY[last];
            refDirZ[idx] = refDirZ[last];

            prevDirX[idx] = prevDirX[last];
            prevDirY[idx] = prevDirY[last];
            prevDirZ[idx] = prevDirZ[last];

            upX[idx] = upX[last];
            upY[idx] = upY[last];
            upZ[idx] = upZ[last];

            driftAziMil[idx] = driftAziMil[last];
            driftEleMil[idx] = driftEleMil[last];
            currentLength[idx] = currentLength[last];

            remainingTicks[idx] = remainingTicks[last];
            staleTicks[idx] = staleTicks[last];
            updatedThisTick[idx] = updatedThisTick[last];

            shooter[idx] = shooter[last];
            poseProvider[idx] = poseProvider[last];
            ignoredKeys[idx] = ignoredKeys[last];

            idToIndex.put(beamId[idx], idx);
        }

        preset[last] = null;
        shooter[last] = null;
        poseProvider[last] = null;
        ignoredKeys[last] = null;
        count = last;
    }

    public void clear() {
        Arrays.fill(preset, 0, count, null);
        Arrays.fill(shooter, 0, count, null);
        Arrays.fill(poseProvider, 0, count, null);
        Arrays.fill(ignoredKeys, 0, count, null);
        idToIndex.clear();
        ownerKeyToId.clear();
        count = 0;
    }

    private void ensureCapacity(int required) {
        if (required <= capacity) {
            return;
        }
        int nextCap = Math.max(required, capacity * 2);
        beamId = Arrays.copyOf(beamId, nextCap);
        ownerKey = Arrays.copyOf(ownerKey, nextCap);
        preset = Arrays.copyOf(preset, nextCap);
        srcX = Arrays.copyOf(srcX, nextCap);
        srcY = Arrays.copyOf(srcY, nextCap);
        srcZ = Arrays.copyOf(srcZ, nextCap);
        visSrcX = Arrays.copyOf(visSrcX, nextCap);
        visSrcY = Arrays.copyOf(visSrcY, nextCap);
        visSrcZ = Arrays.copyOf(visSrcZ, nextCap);
        refDirX = Arrays.copyOf(refDirX, nextCap);
        refDirY = Arrays.copyOf(refDirY, nextCap);
        refDirZ = Arrays.copyOf(refDirZ, nextCap);
        prevDirX = Arrays.copyOf(prevDirX, nextCap);
        prevDirY = Arrays.copyOf(prevDirY, nextCap);
        prevDirZ = Arrays.copyOf(prevDirZ, nextCap);
        upX = Arrays.copyOf(upX, nextCap);
        upY = Arrays.copyOf(upY, nextCap);
        upZ = Arrays.copyOf(upZ, nextCap);
        driftAziMil = Arrays.copyOf(driftAziMil, nextCap);
        driftEleMil = Arrays.copyOf(driftEleMil, nextCap);
        currentLength = Arrays.copyOf(currentLength, nextCap);
        remainingTicks = Arrays.copyOf(remainingTicks, nextCap);
        staleTicks = Arrays.copyOf(staleTicks, nextCap);
        updatedThisTick = Arrays.copyOf(updatedThisTick, nextCap);
        shooter = Arrays.copyOf(shooter, nextCap);
        poseProvider = Arrays.copyOf(poseProvider, nextCap);
        ignoredKeys = Arrays.copyOf(ignoredKeys, nextCap);
        capacity = nextCap;
    }

    private static Vec3 normalizeOrDefault(Vec3 v, Vec3 fallback) {
        double lenSqr = v.lengthSqr();
        if (!Double.isFinite(lenSqr) || lenSqr < 1e-12) {
            return fallback;
        }
        return v.scale(1.0 / Math.sqrt(lenSqr));
    }
}
