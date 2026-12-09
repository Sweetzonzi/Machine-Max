package io.github.sweetzonzi.machine_max.control.drive;

import io.github.sweetzonzi.machine_max.common.control.drive.AutoDriver;
import io.github.sweetzonzi.machine_max.common.control.drive.DriveCommand;
import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;
import io.github.sweetzonzi.machine_max.common.control.drive.SpeedEnvelope;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingSnapshot;
import io.github.sweetzonzi.machine_max.common.control.drive.TrackingTuning;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 适配层的四条契约：跑完参考的判定口径、换参考时跟踪器历史必须归零、指令到车控字节的折算（含转向符号的翻转），
 * 以及车身前向到跟踪器航向的换算。
 *
 * <p>位姿是直接喂进去的，不经过车辆：本例只固定“在参考上走到哪里算走完”与“跑完的指令长什么样”，
 * 与轮胎、悬挂和信号总线无关。</p>
 */
class AutoDriverTest {

    /** 直道参考的长度（m）。 */
    private static final double PATH_LENGTH = 20.0;

    /** 喂进去的车速（m/s）。 */
    private static final double SPEED = 8.0;

    /** 控制周期（s），与服务端 20 tps 一致。 */
    private static final double DT = 0.05;

    private static final SpeedEnvelope ENVELOPE = SpeedEnvelope.constant(5.0, 8.0);

    private static AutoDriver straightDriver() {
        ReferencePath path = ReferencePath.builder(0.5)
                .startAt(0.0, 0.0, 0.0)
                .line(PATH_LENGTH)
                .build(SPEED, ENVELOPE, TrackingTuning.defaults(0.7, 0.7));
        return new AutoDriver(path, ENVELOPE, TrackingTuning.defaults(0.7, 0.7));
    }

    /**
     * 沿 +X 从第 {@code firstTick} 拍推进到第 {@code lastTick} 拍，每拍把位姿喂进去。
     *
     * @param driver 待推进的适配实例
     * @param firstTick 第一拍的序号（从 1 起）
     * @param lastTick 最后一拍的序号，含
     */
    private static void driveStraight(AutoDriver driver, int firstTick, int lastTick) {
        for (int tick = firstTick; tick <= lastTick; tick++) {
            double x = tick * DT * SPEED;
            TrackingSnapshot snapshot = driver.advance(new Vec3(x, 0.0, 0.0), 0.0, SPEED, DT);
            assertEquals(SPEED, snapshot.speed(), "车速原样透传");
        }
    }

    @Test
    @DisplayName("T13 未跑过第一拍不算终点，进入末段半米才判完")
    void finishesOnlyAtTheEndOfTheReference() {
        AutoDriver driver = straightDriver();
        assertFalse(driver.finished(), "还没有第一拍输出时不能判终点");

        driveStraight(driver, 1, 40);
        assertFalse(driver.finished(), "16 m 处离 20 m 的终点还有 4 m");

        driveStraight(driver, 41, 50);
        assertTrue(driver.finished(), "20 m 处已经进入末段半米");
    }

    @Test
    @DisplayName("T13 重置只清跟踪器历史，参考与终点判定仍从起点重新开始")
    void resetClearsProgressButKeepsTheReference() {
        AutoDriver driver = straightDriver();
        driveStraight(driver, 1, 50);
        assertTrue(driver.finished(), "重置前应已跑完");

        driver.reset();
        assertFalse(driver.finished(), "重置后回到未起步");
        assertEquals(PATH_LENGTH, driver.reference().length(), 1.0e-9, "参考本身不变");

        driveStraight(driver, 1, 4);
        assertFalse(driver.finished(), "重置后只跑了 1.6 m");
    }

    @Test
    @DisplayName("T13 三轴各占一格：纵向在 2、转向在 4、制动在冲突数组的 2")
    void packsThreeAxesIntoTheirOwnSlots() {
        MoveInputSignal signal = AutoDriver.signalOf(new DriveCommand(0.5, 1.0, 0.0));
        byte[] input = signal.getMoveInput();
        byte[] conflict = signal.getMoveInputConflict();

        assertEquals(6, input.length, "移动输入与玩家输入同形，六个轴");
        assertEquals(6, conflict.length, "冲突数组同长");
        assertEquals(100, input[2], "满油门是 100");
        assertEquals(-50, input[4], "右打半舵在车控口径里是 -50");
        assertEquals(0, conflict[2], "没有制动时冲突槽为 0");
        assertEquals(0, input[0], "横向平移不参与驾驶");
    }

    @Test
    @DisplayName("T13 倒车请求走负油门，制动只落在冲突槽")
    void reverseUsesNegativeThrottleAndBrakeUsesTheConflictSlot() {
        MoveInputSignal reverse = AutoDriver.signalOf(new DriveCommand(-0.25, -1.0, 0.0));
        assertEquals(-100, reverse.getMoveInput()[2], "倒车是负油门");
        assertEquals(25, reverse.getMoveInput()[4], "左打四分之一舵在车控口径里是 +25");
        assertEquals(0, reverse.getMoveInputConflict()[2], "倒车不踩刹车");

        MoveInputSignal brake = AutoDriver.signalOf(new DriveCommand(0.0, 0.0, 0.4));
        assertEquals(0, brake.getMoveInput()[2], "制动不占纵向格");
        assertEquals(40, brake.getMoveInputConflict()[2], "制动量按幅值写进冲突槽");
    }

    @Test
    @DisplayName("T13 转向符号在装填时与车控口径对齐：跟踪律右正，车控左正")
    void steeringIsFlippedBetweenTheTwoConventions() {
        for (double steer : new double[]{1.0, 0.5, 0.25, 0.0, -0.25, -0.5, -1.0}) {
            byte packed = AutoDriver.signalOf(new DriveCommand(steer, 0.0, 0.0)).getMoveInput()[4];
            assertEquals(Math.round(-steer * 100), packed, "转向必须整号翻转：跟踪律 " + steer);
        }
    }

    @Test
    @DisplayName("T13 航向按 0 指向 +X、向 +Z 转正，与参考的 startAt 同一个口径")
    void headingPointsAlongPositiveXAndTurnsTowardPositiveZ() {
        assertEquals(0.0, AutoDriver.headingOf(1.0, 0.0), 1.0e-12, "+X 是零航向");
        assertEquals(Math.PI / 2.0, AutoDriver.headingOf(0.0, 1.0), 1.0e-12, "+Z 是四分之一圈");
        assertEquals(Math.PI, Math.abs(AutoDriver.headingOf(-1.0, 0.0)), 1.0e-12, "-X 是半圈");
        assertEquals(-Math.PI / 2.0, AutoDriver.headingOf(0.0, -1.0), 1.0e-12, "-Z 是负四分之一圈");
        assertEquals(0.0, AutoDriver.headingOf(0.0, 0.0), 1.0e-12, "零向量（位姿未就绪）不得抛异常");
    }
}
