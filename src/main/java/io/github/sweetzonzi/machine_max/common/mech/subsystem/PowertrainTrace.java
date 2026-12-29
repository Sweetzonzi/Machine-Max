package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.world.level.Level;

/**
 * 逐物理步记录车控输入和动力图解出的轴速、约束冲量、源矩与离合容量。
 * <p>
 * <b>默认关闭</b>，只在被显式打开时写日志，开关是进程内的一个静态量
 * （{@code /mm debug powertrainlog start|stop}）。同一个 JVM 里客户端与服务端共用这一份开关，
 * 因此单人游戏的一条命令同时打开两侧；两端的物理步各自独立推进，记录按端别区分。
 * <p>
 * <b>记录格式</b>固定为 {@code [PDBG][S|C][step=<物理步>][<节点>] 字段=值 ...}。物理步取调用方
 * 传进来的 {@code physicsTickCount}，它与同一端其它子系统上的步号同源，因此相邻节点的记录能按步号对齐；
 * 不用日志时间戳，因为一秒内有上百步，时间戳分辨不出相邻步。
 * <p>
 * <b>只描述事实，不参与判定</b>：插桩点写"这一步算出了什么"，不读也不改任何状态；关闭时整条调用只是
 * 一次 volatile 读。调用方先检查开关，再构造日志参数。动力图每步记录一次，车控按 {@code stride} 抽样。
 */
public final class PowertrainTrace {

    /** 进程内的开关。 */
    private static volatile boolean enabled = false;

    private PowertrainTrace() {
    }

    /** 当前是否记录。 */
    public static boolean isEnabled() {
        return enabled;
    }

    /**
     * 打开或关闭插桩。
     *
     * @param value 目标状态
     * @return 写入后的状态
     */
    public static boolean setEnabled(boolean value) {
        enabled = value;
        MachineMax.LOGGER.info("[PDBG] powertrain trace {}", value ? "ENABLED" : "DISABLED");
        return value;
    }

    /**
     * 写一条记录；未打开或本步不落在抽样点上时直接返回。
     *
     * @param level  事件所在的维度，用来区分端别
     * @param step   本步的物理步号（{@code physicsTickCount}）
     * @param stride 抽样步长，1 表示每步都记；必须为正
     * @param node   节点名，车控为 {@code controller}，动力图为 {@code shaft}
     * @param format 事件文本，SLF4J 占位符
     * @param args   事件字段
     */
    public static void log(Level level, int step, int stride, String node, String format, Object... args) {
        if (!enabled || stride <= 0 || step % stride != 0) return;
        Object[] filled = new Object[args.length + 3];
        filled[0] = level.isClientSide() ? "C" : "S";
        filled[1] = step;
        filled[2] = node;
        System.arraycopy(args, 0, filled, 3, args.length);
        MachineMax.LOGGER.info("[PDBG][{}][step={}][{}] " + format, filled);
    }
}
