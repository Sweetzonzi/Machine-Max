package io.github.sweetzonzi.machine_max.common.control.drive;

/**
 * 跟踪器一拍输出的只读快照：驾驶指令加全部中间量。
 *
 * <p>中间量不是调试附属品：客户端叠层要画横向误差与转向分量，台架要按 {@link #steerSaturated()} 判断
 * “速度对曲率过高”，规划器要用 {@link #speedLimit()} 与实际车速的差判断参考是否过陡。</p>
 *
 * @param command 本拍驾驶输入
 * @param progress 车辆在参考上的投影弧长（m）
 * @param lateralError 横向误差（m），正值为车在参考右侧
 * @param headingError 航向误差（rad），正值为车头相对参考向右偏
 * @param curvatureReference 垂足处的参考曲率（1/m）
 * @param curvatureFeedForward 前馈曲率（1/m），取预览点上的参考曲率
 * @param curvatureFeedback 反馈曲率（1/m），横向与航向误差的合成项
 * @param curvatureDamping 阻尼曲率（1/m），横摆角速度相对参考的偏差项
 * @param steer 归一化转向，已按物理满舵限幅到 [-1, 1]
 * @param trim 转向偏置，归一化转向量纲，限幅见 {@link TrackingDefaults#TRIM_LIMIT}
 * @param speedLimit 本拍的车速指令（m/s）
 * @param speed 本拍实际车速（m/s）
 * @param planDeceleration 本拍规划用减速度（m/s²），由在线估计乘制动余量得到
 * @param steerSaturated 转向是否贴到物理满舵：为 true 说明速度对曲率过高，应降速或重规划
 */
public record TrackingSnapshot(
        DriveCommand command,
        double progress,
        double lateralError,
        double headingError,
        double curvatureReference,
        double curvatureFeedForward,
        double curvatureFeedback,
        double curvatureDamping,
        double steer,
        double trim,
        double speedLimit,
        double speed,
        double planDeceleration,
        boolean steerSaturated) {
}
