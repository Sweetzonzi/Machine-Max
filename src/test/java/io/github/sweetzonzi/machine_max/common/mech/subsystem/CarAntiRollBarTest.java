package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.google.gson.JsonObject;
import com.jme3.bullet.CollisionConfiguration;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.RotationOrder;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.SphereCollisionShape;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.joints.motors.MotorParam;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.control.AntiRollBar;
import io.github.sweetzonzi.machine_max.common.control.AntiRollBar.AxlePair;
import io.github.sweetzonzi.machine_max.common.control.AntiRollBar.WheelStation;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CarControllerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.MotorbikeControllerSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.probe.NativeLibraryLoader;
import jme3utilities.math.MyQuaternion;
import net.neoforged.bus.api.BusBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CarAntiRollBarTest {
    private static final String STIFFNESS_RATIO = "anti_roll_stiffness_ratio";
    private static final String DAMPING_RATIO = "anti_roll_damping_ratio";

    @BeforeAll
    static void registerBus() {
        MachineMax.REGISTER.register(BusBuilder.builder().build());
    }

    @Test
    void carControllerDefaultsProvideGentleAntiRollAndZeroExtraDamping() {
        var codec = CarControllerSubsystemStaticAttr.CODEC.codec();
        var attr = codec.parse(JsonOps.INSTANCE, new JsonObject()).getOrThrow();
        assertEquals(CarControllerSubsystemStaticAttr.DEFAULT_ANTI_ROLL_STIFFNESS_RATIO, attr.antiRollStiffnessRatio);
        assertEquals(CarControllerSubsystemStaticAttr.DEFAULT_ANTI_ROLL_DAMPING_RATIO, attr.antiRollDampingRatio);
    }

    @Test
    void carControllerAcceptsCustomNonNegativeRatiosAndRejectsInvalidOnes() {
        var codec = CarControllerSubsystemStaticAttr.CODEC.codec();
        var input = new JsonObject();
        input.addProperty(STIFFNESS_RATIO, 0.45f);
        input.addProperty(DAMPING_RATIO, 0.15f);
        var attr = codec.parse(JsonOps.INSTANCE, input).getOrThrow();
        assertEquals(0.45f, attr.antiRollStiffnessRatio);
        assertEquals(0.15f, attr.antiRollDampingRatio);

        for (String key : new String[]{STIFFNESS_RATIO, DAMPING_RATIO}) {
            for (float bad : new float[]{-0.1f, Float.NaN, Float.POSITIVE_INFINITY}) {
                var invalid = new JsonObject();
                invalid.addProperty(key, bad);
                assertTrue(codec.parse(JsonOps.INSTANCE, invalid).error().isPresent(), "accepted " + key + "=" + bad);
            }
        }
    }

    @Test
    void motorbikeDoesNotExposeOrEnableCarAntiRoll() {
        var codec = MotorbikeControllerSubsystemStaticAttr.CODEC.codec();
        var input = new JsonObject();
        input.addProperty(STIFFNESS_RATIO, 0.5f);
        input.addProperty(DAMPING_RATIO, 0.2f);
        var attr = codec.parse(JsonOps.INSTANCE, input).getOrThrow();
        assertEquals(0f, attr.antiRollStiffnessRatio);
        assertEquals(0f, attr.antiRollDampingRatio);
        var encoded = codec.encodeStart(JsonOps.INSTANCE, attr).getOrThrow().getAsJsonObject();
        assertFalse(encoded.has(STIFFNESS_RATIO));
        assertFalse(encoded.has(DAMPING_RATIO));
    }

    @Test
    void pairAxlesGroupsFourWheelEightWheelAndDuallyLayoutsAndSkipsSingleTrack() {
        // 标准四轮车（+X 右，-Z 前）
        var fourWheel = AntiRollBar.pairAxles(List.of(
                new WheelStation(0, -0.9f, -1.5f),
                new WheelStation(1, 0.9f, -1.48f),
                new WheelStation(2, -0.9f, 1.5f),
                new WheelStation(3, 0.9f, 1.52f)
        ), AntiRollBar.DEFAULT_AXLE_Z_TOLERANCE, AntiRollBar.DEFAULT_MIN_HALF_TRACK);
        assertEquals(List.of(new AxlePair(0, 1), new AxlePair(2, 3)), fourWheel);

        // 后桥双胎（外对外、内对内）
        var dually = AntiRollBar.pairAxles(List.of(
                new WheelStation(0, -1.2f, 2.0f),
                new WheelStation(1, -0.8f, 2.0f),
                new WheelStation(2, 0.8f, 2.0f),
                new WheelStation(3, 1.2f, 2.0f)
        ), AntiRollBar.DEFAULT_AXLE_Z_TOLERANCE, AntiRollBar.DEFAULT_MIN_HALF_TRACK);
        assertEquals(List.of(new AxlePair(0, 3), new AxlePair(1, 2)), dually);

        // 小尺寸遥控车（轴距仅 0.20 m、半轮距 0.10 m）前后轴必须分开配对
        var rcCar = AntiRollBar.pairAxles(List.of(
                new WheelStation(0, -0.10f, -0.10f),
                new WheelStation(1, 0.10f, -0.10f),
                new WheelStation(2, -0.10f, 0.10f),
                new WheelStation(3, 0.10f, 0.10f)
        ), AntiRollBar.DEFAULT_AXLE_Z_TOLERANCE, AntiRollBar.DEFAULT_MIN_HALF_TRACK);
        assertEquals(List.of(new AxlePair(0, 1), new AxlePair(2, 3)), rcCar);

        // 单轨摩托车 & 断了一侧轮子的车轴不配对
        var motorbike = AntiRollBar.pairAxles(List.of(
                new WheelStation(0, 0.0f, -0.9f),
                new WheelStation(1, 0.0f, 0.9f)
        ), AntiRollBar.DEFAULT_AXLE_Z_TOLERANCE, AntiRollBar.DEFAULT_MIN_HALF_TRACK);
        assertTrue(motorbike.isEmpty());

        var missingRightFront = AntiRollBar.pairAxles(List.of(
                new WheelStation(0, -0.9f, -1.5f),
                new WheelStation(1, -0.9f, 1.5f),
                new WheelStation(2, 0.9f, 1.5f)
        ), AntiRollBar.DEFAULT_AXLE_Z_TOLERANCE, AntiRollBar.DEFAULT_MIN_HALF_TRACK);
        assertEquals(List.of(new AxlePair(1, 2)), missingRightFront);
    }

    @Test
    void computeForceProducesZeroOnSymmetricCompressionAndOpposesRoll() {
        float dt = 0.01f;
        float pairInvMass = 0.08f; // 约 25 kg 车轮一对

        // 双轮同时压缩（过减速带）不应产生防倾力
        float symmetric = AntiRollBar.computeForce(
                0.15f, 0.15f, 0.4f, 0.4f,
                30_000f, 30_000f, 1_500f, 1_500f,
                0.25f, 0.1f, pairInvMass, dt
        );
        assertEquals(0f, symmetric);

        // 左倾：左轮向上压缩更多（dispL > dispR）-> 正力 F > 0（左侧顶起车体、压下左轮；右侧相反）
        float leftRoll = AntiRollBar.computeForce(
                0.12f, 0.02f, 0f, 0f,
                30_000f, 20_000f, 1_500f, 1_000f,
                0.25f, 0f, pairInvMass, dt
        );
        float expected = 20_000f * 0.25f * (0.10f - AntiRollBar.DISPLACEMENT_DEADBAND);
        assertEquals(expected, leftRoll, 1e-2f);

        // 右倾对称取反
        float rightRoll = AntiRollBar.computeForce(
                0.02f, 0.12f, 0f, 0f,
                30_000f, 20_000f, 1_500f, 1_000f,
                0.25f, 0f, pairInvMass, dt
        );
        assertEquals(-leftRoll, rightRoll, 1e-4f);
    }

    @Test
    void computeForceRespectsDeadbandAndExplicitStabilityClamps() {
        float dt = 0.01f;
        float pairInvMass = 0.2f; // 很轻的 10 kg 车轮

        // 死区内静置严格零输出
        assertEquals(0f, AntiRollBar.computeForce(
                0.001f, 0.0f, 0.005f, 0.0f,
                50_000f, 50_000f, 2_000f, 2_000f,
                0.5f, 0.5f, pairInvMass, dt
        ));

        // 极端刚度与阻尼倍率须被显式稳定上限安全钳位，不炸飞也不反向过冲
        float clampedSpring = AntiRollBar.computeForce(
                0.102f, 0f, 0f, 0f,
                1_000_000f, 1_000_000f, 0f, 0f,
                100f, 0f, pairInvMass, dt
        );
        float maxStableK = AntiRollBar.MAX_SPRING_STABILITY_FACTOR / (pairInvMass * dt * dt);
        assertEquals(maxStableK * 0.1f, clampedSpring, 1f);

        float clampedDamping = AntiRollBar.computeForce(
                0f, 0f, 2.0f, 0f,
                0f, 0f, 100_000f, 100_000f,
                0f, 100f, pairInvMass, dt
        );
        float maxStableD = AntiRollBar.MAX_DAMPING_STABILITY_FACTOR / (pairInvMass * dt);
        assertEquals(maxStableD * 2.0f, clampedDamping, 1e-2f);
        // 确认单步阻尼冲量绝对不会把相对速度反向
        assertTrue(clampedDamping * pairInvMass * dt < 2.0f);
    }

    @Test
    void pairInverseMassMatchesSharedChassisAndSplitChassisMechanics() {
        Matrix3f zeroInvI = new Matrix3f();
        zeroInvI.zero();
        Vector3f up = Vector3f.UNIT_Y;
        Vector3f relL = new Vector3f(-1f, 0f, 0f);
        Vector3f relR = new Vector3f(1f, 0f, 0f);

        // 同车体且无转动惯量项时，车体垂向平移项互相抵消，只剩两轮平移逆质量之和
        float sharedLinearOnly = AntiRollBar.pairInverseMass(
                true,
                0.001f, 0.04f, 0.001f, 0.04f,
                zeroInvI, zeroInvI, zeroInvI, zeroInvI,
                relL, Vector3f.ZERO, relR, Vector3f.ZERO,
                up, up
        );
        assertEquals(0.08f, sharedLinearOnly, 1e-6f);

        // 加入车体绕 Z 轴滚转逆惯量 1/400：两侧力臂各 1 m，合力矩方向为 -2Z，贡献 4 * (1/400) = 0.01
        Matrix3f chassisInvI = new Matrix3f();
        chassisInvI.zero();
        chassisInvI.set(2, 2, 1f / 400f);
        float sharedWithRoll = AntiRollBar.pairInverseMass(
                true,
                0.001f, 0.04f, 0.001f, 0.04f,
                chassisInvI, zeroInvI, chassisInvI, zeroInvI,
                relL, Vector3f.ZERO, relR, Vector3f.ZERO,
                up, up
        );
        assertEquals(0.09f, sharedWithRoll, 1e-6f);
    }

    @Test
    void bulletPhysicsAntiRollReducesChassisRollWithoutTwistingOffCenterWheelPivot() {
        NativeLibraryLoader.load();
        float[] noArb = simulateRollRig(0f, true);
        float[] withArbCentral = simulateRollRig(0.6f, true);
        float[] withArbOffCenterPivot = simulateRollRig(0.6f, false);

        // 施加防倾杆后，车体滚转角必须严格小于无防倾杆基线（验证 getPivotOffset 与施力方向完全正确）
        assertTrue(withArbCentral[0] < noArb[0] * 0.75f,
                "Anti-roll bar must reduce chassis roll: withArb=" + withArbCentral[0] + ", noArb=" + noArb[0]);
        // 轮子侧改施在质心后，偏心连接点不再对放开 zr 的车轮注入额外歪轮滚转角（比施在 pivotB 时严格更小）
        assertTrue(withArbCentral[1] < withArbOffCenterPivot[1] * 0.75f,
                "Applying reaction at wheel COM must suppress parasitic wheel roll: central="
                        + withArbCentral[1] + ", pivot=" + withArbOffCenterPivot[1] + ", noArb=" + noArb[1]);
    }

    /** 返回 {车体最大滚转角(rad), 侧倾期间左轮相对静平衡态的最大 zr 增量(rad)}。 */
    private static float[] simulateRollRig(float stiffnessRatio, boolean wheelForceAtCom) {
        var space = new PhysicsSpace(new Vector3f(-20f, -20f, -20f), new Vector3f(20f, 20f, 20f),
                PhysicsSpace.BroadphaseType.DBVT, 1, new CollisionConfiguration());
        space.setGravity(new Vector3f(0f, -9.81f, 0f));
        space.getSolverInfo().setNumIterations(50);

        // 静态光滑地面，让轮子保持完整 linearFactor=(1,1,1)，使 applyForce 的偏心力矩在 Bullet 中完整生效
        var ground = new PhysicsRigidBody(new BoxCollisionShape(20f, 0.5f, 20f), 0f);
        ground.setPhysicsLocation(new Vector3f(0f, -0.5f, 0f));
        ground.setFriction(0f);
        space.addCollisionObject(ground);

        // 车架底部与两侧留出充足间隙（中心 y=1.0、半宽 0.6、半高 0.2），两球轮触地（半径 0.4、中心 x=±1.15, y=0.4），
        // 避免与车架或地面碰撞；左侧连接点相对轮心内偏 0.15 m，并放开软 zr（模拟民用车）
        var chassis = new PhysicsRigidBody(new BoxCollisionShape(0.6f, 0.2f, 2.0f), 800f);
        chassis.setPhysicsLocation(new Vector3f(0f, 1.0f, 0f));
        chassis.setAngularFactor(new Vector3f(0f, 0f, 1f));
        chassis.setEnableSleep(false);
        var wheelL = new PhysicsRigidBody(new SphereCollisionShape(0.4f), 45f);
        wheelL.setPhysicsLocation(new Vector3f(-1.15f, 0.4f, 0f));
        wheelL.setFriction(0f);
        wheelL.setAngularFactor(new Vector3f(0f, 0f, 1f));
        wheelL.setEnableSleep(false);
        var wheelR = new PhysicsRigidBody(new SphereCollisionShape(0.4f), 45f);
        wheelR.setPhysicsLocation(new Vector3f(1.15f, 0.4f, 0f));
        wheelR.setFriction(0f);
        wheelR.setAngularFactor(new Vector3f(0f, 0f, 1f));
        wheelR.setEnableSleep(false);
        space.addCollisionObject(chassis);
        space.addCollisionObject(wheelL);
        space.addCollisionObject(wheelR);

        Matrix3f frame = new Quaternion().fromAngles(0f, (float) Math.PI, 0f).toRotationMatrix();
        var jointL = new New6Dof(chassis, wheelL, new Vector3f(-1.0f, -0.6f, 0f), new Vector3f(0.15f, 0f, 0f),
                frame, frame, RotationOrder.XZY);
        var jointR = new New6Dof(chassis, wheelR, new Vector3f(1.0f, -0.6f, 0f), new Vector3f(-0.15f, 0f, 0f),
                frame, frame, RotationOrder.XZY);
        for (var j : new New6Dof[]{jointL, jointR}) {
            j.set(MotorParam.LowerLimit, 0, 0f);
            j.set(MotorParam.UpperLimit, 0, 0f);
            j.set(MotorParam.LowerLimit, 2, 0f);
            j.set(MotorParam.UpperLimit, 2, 0f);
            j.set(MotorParam.LowerLimit, 1, -0.5f);
            j.set(MotorParam.UpperLimit, 1, 0.5f);
            j.set(MotorParam.Equilibrium, 1, 0f);
            j.set(MotorParam.Stiffness, 1, 30_000f);
            j.set(MotorParam.Damping, 1, 2_500f);
            j.enableSpring(1, true);
            j.set(MotorParam.LowerLimit, 3, 0f);
            j.set(MotorParam.UpperLimit, 3, 0f);
            j.set(MotorParam.LowerLimit, 4, 0f);
            j.set(MotorParam.UpperLimit, 4, 0f);
            j.set(MotorParam.LowerLimit, 5, -0.5f);
            j.set(MotorParam.UpperLimit, 5, 0.5f);
            j.set(MotorParam.Equilibrium, 5, 0f);
            j.set(MotorParam.Stiffness, 5, 2_000f);
            j.set(MotorParam.Damping, 5, 120f);
            j.enableSpring(5, true);
            space.addJoint(j);
        }

        float dt = 0.01f;
        Vector3f angles = new Vector3f();
        // 先在重力下静置平衡
        for (int settle = 0; settle < 60; settle++) {
            space.update(dt, 0);
        }
        jointL.getAngles(angles);
        float baselineWheelZr = angles.z;

        float maxChassisRoll = 0f;
        float maxWheelZrDelta = 0f;
        for (int step = 0; step < 80; step++) {
            // 施加向左倾覆的滚转力矩（绕 +Z：左侧下沉、右侧抬起）
            chassis.applyTorque(new Vector3f(0f, 0f, 6_000f));
            if (stiffnessRatio > 0f) {
                Quaternion rotC = chassis.getPhysicsRotation(null);
                Vector3f chassisUp = MyQuaternion.rotate(rotC, Vector3f.UNIT_Y, null);
                Vector3f axisL = jointL.getAxis(1, null);
                Vector3f axisR = jointR.getAxis(1, null);
                float signL = axisL.dot(chassisUp) >= 0f ? 1f : -1f;
                float signR = axisR.dot(chassisUp) >= 0f ? 1f : -1f;
                if (signL < 0f) axisL.negateLocal();
                if (signR < 0f) axisR.negateLocal();
                float dispL = signL * (jointL.getPivotOffset(null).y - jointL.get(MotorParam.Equilibrium, 1));
                float dispR = signR * (jointR.getPivotOffset(null).y - jointR.get(MotorParam.Equilibrium, 1));
                Vector3f relAL = MyQuaternion.rotate(rotC, jointL.getPivotA(null), null);
                Vector3f relAR = MyQuaternion.rotate(rotC, jointR.getPivotA(null), null);
                Vector3f relBL = wheelForceAtCom ? Vector3f.ZERO
                        : MyQuaternion.rotate(wheelL.getPhysicsRotation(null), jointL.getPivotB(null), null);
                Vector3f relBR = wheelForceAtCom ? Vector3f.ZERO
                        : MyQuaternion.rotate(wheelR.getPhysicsRotation(null), jointR.getPivotB(null), null);
                float invW = AntiRollBar.pairInverseMass(
                        true,
                        1f / chassis.getMass(), 1f / wheelL.getMass(),
                        1f / chassis.getMass(), 1f / wheelR.getMass(),
                        chassis.getInverseInertiaWorld(null), wheelL.getInverseInertiaWorld(null),
                        chassis.getInverseInertiaWorld(null), wheelR.getInverseInertiaWorld(null),
                        relAL, relBL, relAR, relBR,
                        axisL, axisR
                );
                float f = AntiRollBar.computeForce(dispL, dispR, 0f, 0f,
                        30_000f, 30_000f, 2_500f, 2_500f, stiffnessRatio, 0f, invW, dt);
                if (f != 0f) {
                    chassis.applyForce(axisL.mult(f), relAL);
                    chassis.applyForce(axisR.mult(-f), relAR);
                    if (wheelForceAtCom) {
                        wheelL.applyCentralForce(axisL.mult(-f));
                        wheelR.applyCentralForce(axisR.mult(f));
                    } else {
                        wheelL.applyForce(axisL.mult(-f), relBL);
                        wheelR.applyForce(axisR.mult(f), relBR);
                    }
                }
            }
            space.update(dt, 0);
            Vector3f right = MyQuaternion.rotate(chassis.getPhysicsRotation(null), Vector3f.UNIT_X, null);
            float roll = (float) Math.abs(Math.asin(Math.clamp(right.y, -1f, 1f)));
            maxChassisRoll = Math.max(maxChassisRoll, roll);
            jointL.getAngles(angles);
            maxWheelZrDelta = Math.max(maxWheelZrDelta, Math.abs(angles.z - baselineWheelZr));
        }
        return new float[]{maxChassisRoll, maxWheelZrDelta};
    }
}
