package io.github.sweetzonzi.machine_max.common.item.prop;

import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.common.mech.ray.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

import java.util.List;

/** 电钻的网格设置。预览与服务端在同一子零件的 start_bone 米制空间内计算。 */
public record DrillSnap(Mode mode, Step step) {
    public static final DrillSnap DEFAULT = new DrillSnap(Mode.FREE, Step.DECIMETER);
    public enum Mode { FREE, SURFACE, SPACE }

    /** 四档间距按从小到大循环，像素档保留分数形式供 HUD 显示。 */
    public enum Step {
        PIXEL(1.0 / 16, "1/16"), DECIMETER(0.1, "0.1"), QUARTER(0.25, "0.25"), METER(1, "1");

        public final double meters;
        public final String label;

        Step(double meters, String label) {
            this.meters = meters;
            this.label = label;
        }
    }

    /** 切换模式时保留精度。 */
    public DrillSnap nextMode() {
        var modes = Mode.values();
        return new DrillSnap(modes[(mode.ordinal() + 1) % modes.length], step);
    }

    /** 自由模式也可预选下一次吸附的精度。 */
    public DrillSnap nextStep() {
        var steps = Step.values();
        return new DrillSnap(mode, steps[(step.ordinal() + 1) % steps.length]);
    }

    /** 曲面没有稳定的面内基准，只在本次命中临时使用空间网格。 */
    public Mode effectiveMode(String shape) {
        return mode == Mode.SURFACE && !"box".equals(shape) ? Mode.SPACE : mode;
    }

    /** 局部候选点、向外复查轴、原始面法线和两条网格单步向量。 */
    public record Projection(Vec3 point, Vec3 axis, Vec3 normal, Vec3 u, Vec3 v) {}

    /**
     * 表面网格直接取切向分量，无需从原点发射可能落空的射线；共面拼块共享网格。
     * 空间网格取整两个坐标，沿法线占比最大的轴解平面方程，第三个坐标留给真实表面。
     * @param n 子零件局部单位法线
     */
    public Projection project(Vec3 point, Vec3 n, String shape) {
        return switch (effectiveMode(shape)) {
            case FREE -> new Projection(point, n, n, Vec3.ZERO, Vec3.ZERO);
            case SURFACE -> {
                var ref = Math.abs(n.y) < 0.999 ? new Vec3(0, 1, 0) : new Vec3(0, 0, 1);
                var u = ref.cross(n).normalize();
                var v = n.cross(u);
                yield new Projection(u.scale(round(point.dot(u))).add(v.scale(round(point.dot(v))))
                        .add(n.scale(point.dot(n))), n, n, u.scale(step.meters), v.scale(step.meters));
            }
            case SPACE -> {
                double x = Math.abs(n.x), y = Math.abs(n.y), z = Math.abs(n.z);
                // 接近 45° 时给浮点误差留余量，同权按 X、Y、Z 顺序选轴。
                var axis = x + 1e-5 >= Math.max(y, z) ? new Vec3(Math.signum(n.x), 0, 0)
                        : y + 1e-5 >= z ? new Vec3(0, Math.signum(n.y), 0) : new Vec3(0, 0, Math.signum(n.z));
                var grid = new Vec3(round(point.x), round(point.y), round(point.z));
                // 把另外两条坐标轴的单步位移沿主轴投到切平面，保留斜面上的实际格距。
                var u = axis.x == 0 ? new Vec3(step.meters, 0, 0) : new Vec3(0, step.meters, 0);
                var v = axis.z == 0 ? new Vec3(0, 0, step.meters) : new Vec3(0, step.meters, 0);
                var correction = axis.scale(1 / axis.dot(n));
                yield new Projection(grid.add(correction.scale(point.subtract(grid).dot(n))), axis, n,
                        u.subtract(correction.scale(u.dot(n))), v.subtract(correction.scale(v.dot(n))));
            }
        };
    }

    /** 四舍五入至最近的网格线。 */
    private double round(double value) {
        return Math.round(value / step.meters) * step.meters;
    }

    /** 质心变换已应用变体缩放；先减去世界平移再旋转，避免大坐标处丢失小数。 */
    record Frame(Vec3 origin, Vec3 center, Quaternionf rotation) {
        static Frame of(SubPartRayHit hit) {
            var body = hit.subPart().transform;
            var mass = hit.subPart().attr.massCenterTransform;
            var t = body.getTranslation();
            var c = mass.getTranslation();
            return new Frame(new Vec3(t.x, t.y, t.z), new Vec3(c.x, c.y, c.z),
                    SparkMathKt.toQuaternionf(body.getRotation()).mul(SparkMathKt.toQuaternionf(mass.getRotation()).invert()).normalize());
        }

        /** 将世界方向换到子零件局部系，不引入平移。 */
        Vec3 localDirection(Vec3 vector) {
            return new Vec3(rotation.transformInverse(vector.toVector3f()));
        }

        /** 返回相对 start_bone 原点的坐标。 */
        Vec3 localPoint(Vec3 point) {
            return localDirection(point.subtract(origin)).add(center);
        }

        /** 将局部网格点还原为世界位置。 */
        Vec3 worldPoint(Vec3 point) {
            return new Vec3(rotation.transform(point.subtract(center).toVector3f())).add(origin);
        }
    }

    /** 从原始命中构建参考平面，候选点越界时仍保留网格。 */
    @Nullable
    Projection gridAt(SubPartRayHit source) {
        if (mode == Mode.FREE || !(source.normal().lengthSqr() > 1e-10)) return null;
        var frame = Frame.of(source);
        return project(frame.localPoint(source.point()), frame.localDirection(source.normal()).normalize(),
                source.hitBox().attr.shapeType);
    }

    /** 先沿投影轴确认有实体支撑，再从眼位检查距离和遮挡，不能跨过边缘钻到背面。 */
    @Nullable
    SubPartRayHit resolve(Player player, Vec3 eye, SubPartRayHit source, @Nullable Projection grid) {
        if (grid == null) return mode == Mode.FREE ? source : null;
        var frame = Frame.of(source);
        boolean planar = "box".equals(source.hitBox().attr.shapeType);
        var offset = grid.axis.scale(planar ? 0.03 : step.meters * 0.75 + 0.05);
        var hit = trace(player, frame.worldPoint(grid.point.add(offset)), frame.worldPoint(grid.point.subtract(offset)));
        if (hit == null || hit.subPart() != source.subPart()
                || hit.normal().normalize().dot(source.normal().normalize()) < (planar ? 0.995 : 0.5)) return null;
        if (planar && (Math.abs(hit.point().subtract(source.point()).dot(source.normal())) > 0.002
                || !"box".equals(hit.hitBox().attr.shapeType))) return null;
        var delta = hit.point().subtract(eye);
        if (delta.length() > player.entityInteractionRange()) return null;
        var visible = trace(player, eye, hit.point().add(delta.normalize().scale(0.01)));
        return visible != null && visible.subPart() == hit.subPart() && visible.hitBox() == hit.hitBox()
                && visible.point().distanceTo(hit.point()) < 0.005 ? hit : null;
    }

    /** 复查射线与准星射线使用相同的地形及遮挡规则。 */
    @Nullable
    private static SubPartRayHit trace(Player player, Vec3 start, Vec3 end) {
        return firstSurface(RayQueryContext.begin(player.level(), player, start, end, null).withTerrain().hits());
    }

    /** 只跳过交互区和连接点，前景地形或实体会挡住后方零件。 */
    @Nullable
    static SubPartRayHit firstSurface(List<RayHit> hits) {
        for (var hit : hits) {
            if (hit instanceof InteractBoxRayHit || hit instanceof OtherRayHit || hit instanceof ConnectorRayHit) continue;
            return hit instanceof SubPartRayHit surface ? surface : null;
        }
        return null;
    }
}
