package io.github.sweetzonzi.machine_max.common.control.drive;

/**
 * 跟踪器的一拍驾驶输入：转向、油门、制动三轴。
 *
 * <p>油门带符号：正值为前进驱动，负值为倒车驱动。跟踪律每拍只算出一根带符号的纵向量，
 * 拆成油门与制动两轴不是为了同时踩，而是为了在编码时区分“这一拍是在要求减速”与
 * “这一拍是在要求后退”。车控的意图通道把这两件事写在同一个符号上，负值在车停住以后
 * 就是挂倒挡：指令收到 0 附近时的积分残差会让车先停稳、再慢慢倒溜，挡位跟着残差抖。
 * 分开表达以后，编码端不必按车速猜符号，“刹停并保持”也不会在低速时变成一次倒挡请求。</p>
 *
 * <p>两条不变量由构造器强制：各轴在量程内，且倒车驱动与制动不同时给出——那一组合没有编码，
 * 意图通道也表达不了。</p>
 *
 * @param steer    归一化转向，取值范围 [-1, 1]，正值为右打
 * @param throttle 油门，取值范围 [-1, 1]：正值为前进驱动，负值为倒车驱动
 * @param brake    制动踏板，取值范围 [0, 1]，0 为不制动
 */
public record DriveCommand(double steer, double throttle, double brake) {

    /**
     * 校验三轴都在量程内、为有限数，且没有同时给出倒车驱动与制动。
     *
     * @throws IllegalArgumentException 任一轴超出量程或非有限，或倒车驱动与制动同时非零
     */
    public DriveCommand {
        requireRange("steer", steer, -1.0, 1.0);
        requireRange("throttle", throttle, -1.0, 1.0);
        requireRange("brake", brake, 0.0, 1.0);
        if (throttle < 0.0 && brake > 0.0) {
            throw new IllegalArgumentException(
                    "倒车驱动与制动不能同时给出：throttle = " + throttle + ", brake = " + brake);
        }
    }

    private static void requireRange(String name, double value, double min, double max) {
        if (!Double.isFinite(value) || value < min || value > max) {
            throw new IllegalArgumentException(
                    name + " 必须在 [" + min + ", " + max + "] 内，实际为 " + value);
        }
    }
}
