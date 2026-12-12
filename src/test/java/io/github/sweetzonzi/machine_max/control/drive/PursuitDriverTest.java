package io.github.sweetzonzi.machine_max.control.drive;

import io.github.sweetzonzi.machine_max.common.control.drive.AutoDriver;
import io.github.sweetzonzi.machine_max.common.control.drive.DriveCommand;
import io.github.sweetzonzi.machine_max.common.control.drive.PursuitDriver;
import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 追击制导的台架判据：几何与闭环两层。
 *
 * <p>闭环仍用 {@link BicyclePlant}——控制器 20 Hz、被控对象 100 Hz 积分，与实机的
 * “主线程 20 tps、物理 100 Hz”对齐，因此重画周期与执行器限速的耦合能在台架上先暴露。
 * 用例只构造控制器与运动学模型，不启动 Minecraft。</p>
 */
class PursuitDriverTest {

    /** 满载舵半径（m），与内容包默认值一致。 */
    private static final double MIN_RADIUS = 5.0;

    /** 标定侧向加速度（m/s²），与内容包默认值一致。 */
    private static final double LATERAL_ACCELERATION = 8.0;

    private static final SpeedEnvelope ENVELOPE = SpeedEnvelope.constant(MIN_RADIUS, LATERAL_ACCELERATION);

    /** 内容包默认的两个余量。 */
    private static final TrackingTuning TUNING = TrackingTuning.defaults(0.7, 0.7);

    /** 控制周期（s）。 */
    private static final double DT = 0.05;

    /** 追击巡航车速（m/s）。 */
    private static final double CHASE_SPEED = 8.0;

    @Test
    @DisplayName("停车点：容差落在交战门里侧，且不超过交战门的一半")
    void standoffStaysInsideTheEngageRange() {
        assertEquals(28.8, PursuitDriver.standoffDistance(32.0), 1.0e-9,
                "交战门 32 格时应停在其里侧 3.2 格（10% 容差）");
        assertEquals(8.0, PursuitDriver.standoffDistance(10.0), 1.0e-9,
                "容差有 2 格下限，10 格的交战门停在 8 格");
        assertEquals(490.0, PursuitDriver.standoffDistance(500.0), 1.0e-9,
                "容差有 10 格上限，500 格的交战门不会多停几十格");
        assertEquals(0.5, PursuitDriver.standoffDistance(1.0), 1.0e-9,
                "交战门很小时容差最多吃掉一半，停车点仍在目标这一侧");
        for (double engageRange : new double[]{0.6, 1.0, 5.0, 32.0, 120.0, 500.0, 4096.0}) {
            double standoff = PursuitDriver.standoffDistance(engageRange);
            assertTrue(standoff > 0.0 && standoff < engageRange,
                    "停车点必须严格落在交战门以内：engage = " + engageRange + ", standoff = " + standoff);
        }
    }

    @Test
    @DisplayName("目标点：落在车与目标的连线上，距目标等于停车距离")
    void goalPointSitsOnTheLineBetweenVehicleAndTarget() {
        Vec3 target = new Vec3(0.0, 30.0, 0.0);
        assertEquals(new Vec3(3.0, 0.0, 0.0), PursuitDriver.goalPoint(new Vec3(10.0, 4.0, 0.0), target, 3.0),
                "车在目标 +X 方向时，停车点在目标 +X 方向 3 格处，y 不参与");
        Vec3 above = PursuitDriver.goalPoint(new Vec3(0.0, 12.0, 10.0), target, 3.0);
        assertEquals(0.0, above.x, 1.0e-9, "停车点在连线上：x 分量应为 0");
        assertEquals(3.0, above.z, 1.0e-9, "停车点距目标 3 格");
        assertEquals(target.x, PursuitDriver.goalPoint(target, target, 3.0).x, 1.0e-9,
                "车与目标重合时退化为目标本身");
    }

    @Test
    @DisplayName("直线目标：从静止起步开到目标点 1.5 格内，且不超巡航车速")
    void reachesAStraightAheadGoal() {
        Vec3 goal = new Vec3(40.0, 0.0, 0.0);
        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 0.0, 0.0, 0.0);
        Run run = drive(new PursuitDriver(ENVELOPE, TUNING, CHASE_SPEED), plant, goal, 40.0);

        assertTrue(run.finalDistance < 1.5,
                "应开到目标点 1.5 格内，实测停在 " + run.finalDistance + " 格处");
        assertTrue(run.maxSpeed <= CHASE_SPEED + 0.5,
                "车速不应超过巡航值，实测峰值 " + run.maxSpeed + " m/s");
        assertTrue(run.maxSpeed > CHASE_SPEED - 1.5,
                "长直道上应跑到接近巡航车速，实测峰值 " + run.maxSpeed + " m/s");
    }

    @Test
    @DisplayName("侧方目标：车头偏 90° 时转过来并开到目标点附近")
    void turnsNinetyDegreesTowardsTheGoal() {
        Vec3 goal = new Vec3(0.0, 0.0, 30.0);
        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 0.0, 0.0, 0.0);
        Run run = drive(new PursuitDriver(ENVELOPE, TUNING, CHASE_SPEED), plant, goal, 40.0);

        assertTrue(run.finalDistance < 2.0,
                "应转到目标方向并停在 2 格内，实测停在 " + run.finalDistance + " 格处");
        assertTrue(run.maxSpeed <= CHASE_SPEED + 0.5,
                "转向不应让车速超过巡航值，实测峰值 " + run.maxSpeed + " m/s");
    }

    @Test
    @DisplayName("背后目标：掉头过程中不倒退，最终仍能接近到目标点附近")
    void turnsAroundForAGoalBehind() {
        Vec3 goal = new Vec3(-25.0, 0.0, 0.0);
        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 0.0, 0.0, 0.0);
        Run run = drive(new PursuitDriver(ENVELOPE, TUNING, CHASE_SPEED), plant, goal, 60.0);

        assertTrue(run.finalDistance < 3.0,
                "掉头后应接近到 3 格内，实测 " + run.finalDistance + " 格");
        assertTrue(run.maxSpeed <= CHASE_SPEED + 0.5,
                "掉头不应让车速超过巡航值，实测峰值 " + run.maxSpeed + " m/s");
    }

    @Test
    @DisplayName("移动目标：目标以 2 m/s 后退时追得上去，且不越追越快")
    void closesOnAFleeingGoal() {
        PursuitDriver driver = new PursuitDriver(ENVELOPE, TUNING, CHASE_SPEED);
        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 0.0, 0.0, 0.0);
        Vec3 goal = new Vec3(30.0, 0.0, 0.0);
        double distance = 30.0;
        double maxSpeed = 0.0;
        for (int i = 0; i < 400 && distance > 1.0; i++) {
            goal = goal.add(2.0 * DT, 0.0, 0.0);
            DriveCommand command = driver.advance(plant.position(), plant.heading(), plant.speed(), goal, DT);
            plant.advance(command, DT);
            maxSpeed = Math.max(maxSpeed, plant.speed());
            distance = Math.hypot(goal.x - plant.position().x, goal.z - plant.position().z);
        }
        assertTrue(distance < 1.5,
                "目标以 2 m/s 后退时应追到 1.5 格内，实测还差 " + distance + " 格");
        assertTrue(maxSpeed <= CHASE_SPEED + 0.5,
                "追击车速不应超过巡航值，实测峰值 " + maxSpeed + " m/s");
    }

    @Test
    @DisplayName("重画不重启跟踪器：转向偏置跨重画保留，reset() 才清零")
    void retargetKeepsLearnedTrim() {
        ReferencePath first = ReferencePath.builder(1.0).line(200.0).build(10.0, 10.0, ENVELOPE, TUNING);
        AutoDriver driver = new AutoDriver(first, ENVELOPE, TUNING);
        // 车在参考右侧 1 格：横向误差一直存在，转向偏置因此会累积
        BicyclePlant plant = new BicyclePlant(ENVELOPE, 0.0, 1.0, 0.0, 10.0);
        for (int i = 0; i < 100; i++) {
            var snapshot = driver.advance(plant.position(), plant.heading(), plant.speed(), DT);
            plant.advance(snapshot.command(), DT);
        }
        double learned = driver.snapshot().trim();
        assertTrue(Math.abs(learned) > 1.0e-4,
                "横向偏移工况下转向偏置应累积起来，实测 " + learned);

        ReferencePath next = ReferencePath.builder(1.0)
                .startAt(plant.position().x, plant.position().z, plant.heading())
                .line(100.0)
                .build(10.0, 10.0, ENVELOPE, TUNING);
        driver.retarget(next);
        assertNull(driver.snapshot(), "换参考后最近一拍作废：它挂在旧参考的弧长上");
        assertEquals(100.0, driver.reference().length(), 1.0e-9, "读取的应是新参考");
        driver.advance(plant.position(), plant.heading(), plant.speed(), DT);
        assertEquals(learned, driver.snapshot().trim(), 1.0e-3,
                "换参考不应清掉已经学到的转向偏置");

        driver.reset();
        assertNull(driver.snapshot(), "重置后没有最近一拍");
        driver.advance(plant.position(), plant.heading(), plant.speed(), DT);
        assertEquals(0.0, driver.snapshot().trim(), 1.0e-9, "重置应清掉转向偏置");
    }

    @Test
    @DisplayName("第一拍：装上参考，并把投影解在参考入口")
    void firstTickStartsFromTheReferenceEntry() {
        ReferencePath path = ReferencePath.builder(1.0).line(50.0).build(8.0, 8.0, ENVELOPE, TUNING);
        PursuitDriver driver = new PursuitDriver(ENVELOPE, TUNING, CHASE_SPEED);
        DriveCommand command = driver.advance(new Vec3(0.0, 0.0, 0.0), 0.0, 0.0, new Vec3(50.0, 0.0, 0.0), DT);
        assertNotNull(command, "第一拍应输出一条驾驶指令");
        assertNotNull(driver.reference(), "第一拍就应装好参考");
        assertEquals(0.0, driver.snapshot().progress(), 1.0e-6,
                "第一拍的投影应落在参考入口");
    }

    /**
     * 跑一段闭环追击，直到与目标点的距离小于半米或时间用尽。
     *
     * @param driver 被测的追击制导器
     * @param plant 简化动力学模型
     * @param goal 固定的目标点
     * @param seconds 最长仿真时长（s）
     * @return 末态读数
     */
    private static Run drive(PursuitDriver driver, BicyclePlant plant, Vec3 goal, double seconds) {
        double distance = Math.hypot(goal.x - plant.position().x, goal.z - plant.position().z);
        double maxSpeed = 0.0;
        int steps = (int) Math.round(seconds / DT);
        for (int i = 0; i < steps && distance > 0.5; i++) {
            DriveCommand command = driver.advance(plant.position(), plant.heading(), plant.speed(), goal, DT);
            plant.advance(command, DT);
            maxSpeed = Math.max(maxSpeed, plant.speed());
            distance = Math.hypot(goal.x - plant.position().x, goal.z - plant.position().z);
        }
        return new Run(distance, maxSpeed);
    }

    /** 一段闭环的末态读数。 */
    private record Run(double finalDistance, double maxSpeed) {
    }
}
