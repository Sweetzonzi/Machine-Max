package io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy;

import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OCube;
import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.BuoyancyBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.SubPartAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.VariantAttr;
import jme3utilities.math.MyMath;
import jme3utilities.math.MyQuaternion;
import net.minecraft.network.chat.Component;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 加载线程从绑定姿态生成质心局部坐标。物理实例共享不可变点集。 */
public final class BuoyancyGeometry {
    public static final BuoyancyGeometry EMPTY = new BuoyancyGeometry(List.of(), 0, 0, 0);
    record Point(float x, float y, float z, double diameter, double volume) {}
    record Box(String name, BuoyancyBoxAttr attr, List<Point> points) {}
    final List<Box> boxes;
    final int maxQueries;
    private final int pointCount;
    private final double reach;

    private BuoyancyGeometry(List<Box> boxes, int pointCount, int maxQueries, double reach) {
        this.boxes = List.copyOf(boxes);
        this.pointCount = pointCount;
        this.maxQueries = maxQueries;
        this.reach = reach;
    }

    public int pointCount() { return pointCount; }

    /** 任意姿态下所有探测区间距刚体原点的上界，供地形保活使用。 */
    public double reach() { return reach; }

    public static BuoyancyGeometry bake(SubPartAttr owner, VariantAttr variant, Map<String, OBone> bones,
                                         Transform inverseCenter) {
        List<Box> boxes = new ArrayList<>();
        int total = 0, queries = 0;
        double reach = 0;
        String subPart = variant.getSubParts().entrySet().stream().filter(e -> e.getValue() == owner)
                .map(Map.Entry::getKey).findFirst().orElse(owner.startBone);
        String prefix = variant.getModel() + " " + subPart + " buoyancy_boxes.";
        for (var entry : owner.buoyancyBoxes.entrySet()) {
            String name = entry.getKey();
            var attr = entry.getValue();
            OBone bone = bones.get(name);
            if (name.isBlank() || bone == null || bone.getCubes().isEmpty()) {
                throw new PackContentException(Component.literal(prefix + name + " requires a bone with direct cubes in this sub-part"));
            }
            if (attr.volumeRatio() == 0) continue;
            Matrix4f local = bone.applyTransformToLocal(new Matrix4f(), bones.get(owner.startBone));
            Matrix4f model = bone.applyTransformToLocal(new Matrix4f(), null);
            List<Point> points = new ArrayList<>();
            int index = 0;
            for (OCube cube : bone.getCubes()) {
                var size = cube.getSize();
                double scale = variant.getScale();
                Vector3f center = PhysicsHelperKt.toBVector3f(cube.getTransformedCenter(local)).multLocal((float) scale);
                Quaternion rotation = SparkMathKt.toBQuaternion(cube.getTransformedRotation(local));
                Quaternion modelRotation = SparkMathKt.toBQuaternion(cube.getTransformedRotation(model));
                int begin = points.size();
                try {
                    queries += appendCube(points, attr, Math.abs(size.x * scale), Math.abs(size.y * scale),
                            Math.abs(size.z * scale), modelRotation, center, rotation, inverseCenter, total, queries);
                } catch (IllegalArgumentException ex) {
                    throw new PackContentException(Component.literal(prefix + name + " cube[" + index + "] " + size
                            + " density=" + attr.sampleDensity() + " min_samples=" + attr.minSamples() + " " + ex.getMessage()));
                }
                total += points.size() - begin;
                for (int i = begin; i < points.size(); i++) {
                    Point p = points.get(i);
                    reach = Math.max(reach, Math.sqrt((double)p.x * p.x + (double)p.y * p.y + (double)p.z * p.z)
                            + p.diameter * 0.5);
                    // 保活范围直接取决于力臂，点数预算本身挡不住离质心极远的小盒。
                    if (reach > 128) {
                        throw new PackContentException(Component.literal(prefix + name + " cube[" + index
                                + "] exceeds the 128 m terrain hold radius from the center of mass"));
                    }
                }
                index++;
            }
            boxes.add(new Box(name, attr, List.copyOf(points)));
        }
        if (total > 128) MachineMax.LOGGER.warn("{} {} 浮力采样 {} 点，最多查询 {} 层",
                variant.getModel(), subPart, total, queries);
        return total == 0 ? EMPTY : new BuoyancyGeometry(boxes, total, queries, reach);
    }

    /** 先限制每轴计数和乘积，再分配格心。返回本 Cube 的最大方块层查询数。 */
    static int appendCube(List<Point> points, BuoyancyBoxAttr attr, double x, double y, double z,
                          Quaternion modelRotation, Vector3f center, Quaternion rotation, Transform inverseCenter,
                          int usedPoints, int usedQueries) {
        // 模型空间向上方向在 Cube 基底上的分量。只在烘焙时选轴，运行中半径固定。
        Vector3f up = MyQuaternion.rotateInverse(modelRotation, Vector3f.UNIT_Y, null);
        if (!Vector3f.isValidVector(up)) throw new IllegalArgumentException("invalid orientation");
        int vertical = 1;
        if (Math.abs(up.x) > Math.abs(up.y)) vertical = 0;
        if (Math.abs(up.z) > Math.abs(up.get(vertical))) vertical = 2;
        double[] length = {x, y, z};
        int[] n = new int[3];
        for (int i = 0; i < 3; i++) {
            double count = Math.ceil(length[i] * attr.sampleDensity());
            if (!(length[i] > 0 && count >= 1 && count <= BuoyancyBoxAttr.MAX_POINTS)) {
                throw new IllegalArgumentException("invalid size or excessive axis sample count");
            }
            n[i] = (int) count;
        }
        int a = vertical == 0 ? 1 : 0;
        int b = vertical == 2 ? 1 : 2;
        int longer = length[a] >= length[b] ? a : b;
        int shorter = longer == a ? b : a;
        int cols = (int) Math.ceil(Math.sqrt(attr.minSamples()));
        n[longer] = Math.max(n[longer], cols);
        n[shorter] = Math.max(n[shorter], Math.ceilDiv(attr.minSamples(), cols));
        long count = (long) n[0] * n[1] * n[2];
        double diameter = length[vertical] / n[vertical];
        double queries = count * (Math.ceil(diameter) + 1);
        if (count + usedPoints > BuoyancyBoxAttr.MAX_POINTS || queries + usedQueries > 4096) {
            throw new IllegalArgumentException("sub-part limit is 1024 samples and 4096 layer probes");
        }
        double weight = x * y * z * attr.volumeRatio() / count;
        if (!(weight > 0 && Double.isFinite(weight) && diameter > 0 && Double.isFinite(weight / diameter))) {
            throw new IllegalArgumentException("invalid displaced volume");
        }
        Vector3f p = new Vector3f();
        for (int i = 0; i < n[0]; i++) {
            for (int k = 0; k < n[2]; k++) {
                for (int j = 0; j < n[1]; j++) {
                    p.set((float) (((i + 0.5) / n[0] - 0.5) * x),
                            (float) (((j + 0.5) / n[1] - 0.5) * y),
                            (float) (((k + 0.5) / n[2] - 0.5) * z));
                    MyQuaternion.rotate(rotation, p, p).addLocal(center);
                    MyMath.transform(inverseCenter, p, p);
                    if (!Vector3f.isValidVector(p)) throw new IllegalArgumentException("non-finite sample position");
                    points.add(new Point(p.x, p.y, p.z, diameter, weight));
                }
            }
        }
        return (int) queries;
    }
}
