package io.github.sweetzonzi.machine_max.common.mech.vehicle.track;

import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.buoyancy.FluidLayerBatch;
import jme3utilities.math.MyQuaternion;

import java.util.List;

/**
 * 服务端物理线程独占。履带轮序从主动轮沿下行程走到另一端，再沿上行程闭合。
 * 每跨的有效面积各半分给两端。端轮可同时拨水和回水，两个轮缘独立判断浸没。
 */
final class TrackWaterHandler {
    final List<SubPart> members;
    private final Wheel[] wheels;
    private int turn;
    private final boolean clockwise;
    private final double thickness;
    private final FluidLayerBatch fluid;
    private final Quaternion rotation = new Quaternion();
    private final Vector3f chord = new Vector3f(), down = new Vector3f(), normal = new Vector3f(), tmp = new Vector3f();
    private final Matrix3f inverseInertia = new Matrix3f();

    /** 单轮的固定面积和逐步复用的世界系物理量。 */
    private static final class Wheel {
        final Vec3d center = new Vec3d();
        final Vector3f axis = new Vector3f(), tangent = new Vector3f();
        final float radius;
        double lowerArea, upperArea;
        double force, torque;
        boolean sampled;

        Wheel(SubPart member) {
            radius = member.getMaxWheelRadius();
            member.body.getPhysicsLocationDp(center);
        }
    }

    /**
     * 齿轮约束就绪时构造。以离主动轮最远的对端轮为折返点，在轮平面内沿两端连线分摊投影长度。
     * @param members 从主动轮开始的闭合铺设序列，至少两轮
     * @param clockwise 铺设时确定的绕向，定义下行程外法线
     * @param attr 含显式拨水配置的履带型号属性
     */
    TrackWaterHandler(List<SubPart> members, boolean clockwise, TrackAttr attr) {
        this.members = members;
        this.clockwise = clockwise;
        thickness = attr.thicknessMeters();
        var level = members.getFirst().level;
        wheels = new Wheel[members.size()];
        for (int i = 0; i < wheels.length; i++) wheels[i] = new Wheel(members.get(i));
        fluid = new FluidLayerBatch(level.getMinBuildHeight(), level.getMaxBuildHeight(), 2 * wheels.length);
        prepareLayout(attr.waterPropulsion().orElseThrow());
    }

    /**
     * 物理线程按轮心投影分配面积。构造期轮位尚未展开时保留空布局，在首个有效物理步重试。
     * @param config 型号的水动力系数
     */
    private void prepareLayout(TrackAttr.WaterPropulsion config) {
        members.getFirst().body.getPhysicsRotation(rotation);
        MyQuaternion.rotate(rotation, Vector3f.UNIT_X, wheels[0].axis);
        float longest = 0;
        int end = 0;
        for (int i = 1; i < wheels.length; i++) {
            projectCenter(i, tmp);
            float distance = tmp.lengthSquared();
            if (distance > longest) {
                end = i;
                longest = distance;
                chord.set(tmp);
            }
        }
        if (!(longest > 1e-10f) || !Float.isFinite(longest)) return;
        turn = end;
        chord.multLocal(1f / chord.length());
        double previous = 0;
        for (int i = 0; i < wheels.length; i++) {
            int next = (i + 1) % wheels.length;
            projectCenter(next, tmp);
            double along = tmp.dot(chord);
            double half = 0.5 * Math.abs(along - previous) * config.effectiveAreaPerMeter();
            if (i < turn) {
                wheels[i].lowerArea += half;
                wheels[next].lowerArea += half;
            } else if (config.returnRatio() > 0) {
                wheels[i].upperArea += half * config.returnRatio();
                wheels[next].upperArea += half * config.returnRatio();
            }
            previous = along;
        }
    }

    /**
     * 物理线程将轮心差投影到主动轮的轮平面，先在双精度世界坐标中作差。
     * @param index 成员序号
     * @param out 输出的相对位置，米
     */
    private void projectCenter(int index, Vector3f out) {
        Vec3d a = wheels[0].center, b = wheels[index].center;
        Vector3f axis = wheels[0].axis;
        out.set((float) (b.x - a.x), (float) (b.y - a.y), (float) (b.z - a.z));
        float lateral = out.dot(axis);
        out.addLocal(-lateral * axis.x, -lateral * axis.y, -lateral * axis.z);
    }

    /**
     * 物理线程每步读取真实轮速。下行程外法线由轮轴、两端轮心连线和铺设绕向确定，
     * 因此轮子自转不改变取样方向，车辆翻转时上下行程也随车转动。
     * @param link 当前有效的履带
     */
    void apply(TrackLink link) {
        boolean active = false;
        for (int i = 0; i < wheels.length; i++) {
            var member = members.get(i);
            var body = member.body;
            if (member.trackLink != link || member.part.assembly != link.vehicle() || member.isDestroyed()
                    || !body.isInWorld() || !body.isDynamic() || member.part.usesReducedGravity()) return;
            if (!active) active = body.isActive();
        }
        if (!active) return;
        var level = members.getFirst().getPhysicsLevel();
        boolean wetSection = false;
        for (int i = 0; i < wheels.length; i++) {
            var w = wheels[i];
            members.get(i).body.getPhysicsLocationDp(w.center);
            if (!Double.isFinite(w.center.x) || !Double.isFinite(w.center.y) || !Double.isFinite(w.center.z)) return;
            if (!wetSection) wetSection = fluid.mayContainFluid(level, w.center, w.radius + thickness);
        }
        if (turn == 0) {
            prepareLayout(link.attr().waterPropulsion().orElseThrow());
            if (turn == 0) return;
        }
        if (!wetSection) return;
        members.getFirst().body.getPhysicsRotation(rotation);
        MyQuaternion.rotate(rotation, Vector3f.UNIT_X, wheels[0].axis);
        projectCenter(turn, chord);
        wheels[0].axis.cross(chord, down);
        if (!(down.lengthSquared() > 1e-10f)) return;
        down.multLocal(1f / down.length());
        if (!clockwise) down.negateLocal();

        fluid.begin();
        for (int i = 0; i < wheels.length; i++) {
            var w = wheels[i];
            w.sampled = false;
            var member = members.get(i);
            if ((w.lowerArea == 0 && w.upperArea == 0) || member.getMaxActiveWheelRadius() <= 0) continue;
            if (i != 0) {
                member.body.getPhysicsRotation(rotation);
                MyQuaternion.rotate(rotation, Vector3f.UNIT_X, w.axis);
            }
            w.axis.cross(down, w.tangent);
            if (!(w.tangent.lengthSquared() > 1e-10f)) continue;
            w.tangent.multLocal(1f / w.tangent.length());
            w.tangent.cross(w.axis, normal);
            if (w.lowerArea > 0) sample(level, w, 2*i, 1);
            if (w.upperArea > 0) sample(level, w, 2*i+1, -1);
            w.sampled = true;
        }
        fluid.finish(level);
        resolve(level);
    }

    /**
     * 物理线程在轮缘外表面向内半个板厚处探测等厚竖直区间。
     * @param level 当前物理世界
     * @param w 轮体缓存
     * @param slot 液体批次中的轮缘下标
     * @param sign 下轮缘为 1，上轮缘为 -1
     */
    private void sample(PhysicsLevel level, Wheel w, int slot, int sign) {
        double r = sign * (w.radius - thickness * 0.5);
        double y = w.center.y + r * normal.y;
        fluid.sample(level, slot, w.center.x + r * normal.x, w.center.z + r * normal.z,
                y - thickness * 0.5, y + thickness * 0.5);
    }

    /**
     * 物理线程把上下轮缘的切向水阻合成为轮心力与轴向力矩，等价于分别在两个轮缘施力。
     * 沿整条履带统一限制冲量，防止轻轮高速入水后一步反向加速。
     * @param level 提供当前物理步频
     */
    private void resolve(PhysicsLevel level) {
        double power = 0, curvature = 0;
        for (int i = 0; i < wheels.length; i++) {
            var w = wheels[i];
            w.force = w.torque = 0;
            if (!w.sampled) continue;
            double lower = w.lowerArea > 0 ? fluid.density(2*i) * w.lowerArea : 0;
            double upper = w.upperArea > 0 ? fluid.density(2*i+1) * w.upperArea : 0;
            if (lower == 0 && upper == 0) continue;
            var body = members.get(i).body;
            double v = body.getLinearVelocity(tmp).dot(w.tangent);
            double omega = body.getAngularVelocity(tmp).dot(w.axis);
            double rim = omega * w.radius;
            double a = drag(lower, v + rim);
            double b = drag(upper, v - rim);
            w.force = a + b;
            w.torque = (a - b) * w.radius;
            power += w.force * v + w.torque * omega;
            body.getInverseInertiaWorld(inverseInertia);
            inverseInertia.mult(w.axis, tmp);
            curvature += w.force * w.force / body.getMass() + w.torque * w.torque * w.axis.dot(tmp);
        }
        if (!(power < 0 && curvature > 0 && Double.isFinite(power) && Double.isFinite(curvature))) return;
        double scale = Math.min(1, -power * level.getTps() / curvature);
        for (int i = 0; i < wheels.length; i++) {
            var w = wheels[i];
            var body = members.get(i).body;
            if (w.force != 0) body.applyCentralForce(tmp.set(w.tangent).multLocal((float) (scale * w.force)));
            if (w.torque != 0) body.applyTorque(tmp.set(w.axis).multLocal((float) (scale * w.torque)));
        }
    }

    /**
     * 轮缘相对静水的二次阻力，方向与滑移相反。
     * @param densityArea 浸没加权密度乘有效迎水面积，kg/m
     * @param slip 有符号切向点速度，m/s
     * @return 切向力，N
     */
    private static double drag(double densityArea, double slip) {
        return -0.5 * densityArea * slip * Math.abs(slip);
    }
}
