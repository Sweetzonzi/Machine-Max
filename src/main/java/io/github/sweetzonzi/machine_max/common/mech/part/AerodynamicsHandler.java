package io.github.sweetzonzi.machine_max.common.mech.part;

import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import com.jme3.bullet.collision.PhysicsRayTestResult;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HydrodynamicAttr;
import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil;
import jme3utilities.math.MyQuaternion;

import java.util.ArrayList;
import java.util.List;

/**
 * 按子零件的气动点计算空气阻力和升力，并在各自的作用点施力。
 * 每个启用气动力的服务端子零件持有一个实例，临时向量和射线结果由物理线程独占。
 */
final class AerodynamicsHandler {
    private static final float AIR_DENSITY = 1.29f; // kg/m³
    private static final float AIR_VISCOSITY = 1.8e-5f; // Pa·s
    private static final float MIN_SPEED_SQUARED = 0.01f; // m²/s²

    private final SubPart owner;
    private final Vector3f bodyVelocity = new Vector3f();
    private final Vector3f pointVelocity = new Vector3f();
    private final Vector3f pointForce = new Vector3f();
    private final Vector3f bodyForce = new Vector3f();
    private final Vector3f rayEnd = new Vector3f();
    private final List<PhysicsRayTestResult> rayHits = new ArrayList<>();

    /**
     * 主线程在子零件构造时绑定气动力处理器。投影面积由部件组装时补齐，施力时读取。
     *
     * @param owner 声明了气动点的服务端子零件
     */
    AerodynamicsHandler(SubPart owner) {
        this.owner = owner;
    }

    /**
     * 服务端物理线程在连接器更新后调用。质心速度超过阈值时，逐个处理配置展开的定位器。
     *
     * @param speedSquared 本步刚体质心线速度的平方，单位为 m²/s²
     */
    void prePhysicsTick(float speedSquared) {
        if (!(speedSquared > MIN_SPEED_SQUARED)) return;
        for (var entry : owner.attr.hydrodynamics.entrySet()) {
            for (String locator : owner.attr.hydrodynamicLocators.get(entry.getKey())) {
                applyAtLocator(locator, entry.getValue());
            }
        }
    }

    /**
     * 物理线程按作用点速度计算局部气动力，转换到世界坐标后施力并计入整车行车记录仪。
     *
     * @param locator 气动点定位器名称，空名称或缺失时使用刚体原点和刚体坐标轴
     * @param attr 该点的阻力、升力及遮挡参数
     */
    private void applyAtLocator(String locator, HydrodynamicAttr attr) {
        Transform local = owner.findLocatorLocalTransform(locator);
        Vector3f offset = local == null ? Vector3f.ZERO : local.getTranslation();
        Quaternion rotation = local == null ? Quaternion.IDENTITY : local.getRotation();

        // 作用点速度包含刚体转动产生的分量。
        MMMath.relPointLocalVel(offset, owner.body, bodyVelocity);
        MyQuaternion.rotate(rotation, bodyVelocity, pointVelocity);
        if (pointVelocity.lengthSquared() < MIN_SPEED_SQUARED) return;

        float exposure = exposureAt(locator, rotation, attr.effectiveRange());
        if (exposure <= 0f) return;
        // 只有动压项读取密度。点速保持世界单位，供遮挡、马赫数和一阶黏性项使用。
        float pressureDensity = AIR_DENSITY * SimulationScale.current().dynamicPressureMultiplier();
        pointForce.set(DynamicUtil.aeroDynamicForce(
                pressureDensity, AIR_VISCOSITY, owner.projectedArea, attr, pointVelocity
        )).multLocal(exposure);
        MyQuaternion.rotateInverse(rotation, pointForce, bodyForce);

        Quaternion bodyRotation = owner.body.getPhysicsRotation(null);
        Vector3f worldForce = MMMath.localVectorToWorldVector(bodyForce, bodyRotation);
        owner.body.applyForce(worldForce, MMMath.localVectorToWorldVector(offset, bodyRotation));
        if (owner.part.assembly instanceof VehicleCore vehicle) {
            vehicle.accumulateAeroForce(worldForce.x, worldForce.y, worldForce.z);
        }
    }

    /**
     * 物理线程沿当前气动点的来流射线查找同一装配体内优先级不低于自身的遮挡件。
     *
     * @param locator 当前气动点名称，空名称或缺失时从刚体原点发射
     * @param rotation 气动点相对刚体的局部旋转
     * @param range 遮挡检测距离，单位为米，对应 {@code effective_range}，非正时跳过检测
     * @return 气动力保留比例，取首个有效命中的射线分数，无遮挡时为 1
     */
    private float exposureAt(String locator, Quaternion rotation, float range) {
        if (!(range > 0f)) return 1f;
        Vector3f start = owner.getLocatorWorldPos(locator);
        MyQuaternion.rotate(rotation, pointVelocity, rayEnd);
        // 作用点已通过速度门限。只对射线向量做单位化和定长缩放，升阻力计算使用实际点速。
        rayEnd.multLocal(-range / rayEnd.length()).addLocal(start);

        float exposure = 1f;
        for (var ray : owner.getPhysicsLevel().getWorld().rayTest(start, rayEnd, rayHits)) {
            var hit = ray.getCollisionObject();
            if (hit == owner.body) continue;
            if (PhysicsBodyExtensionKt.getOwner(hit) instanceof SubPart other
                    && other.part.assembly == owner.part.assembly
                    && other.attr.hydroPriority >= owner.attr.hydroPriority) {
                exposure = Math.min(1f, ray.getHitFraction());
                break;
            }
        }
        rayHits.clear();
        return exposure;
    }
}
