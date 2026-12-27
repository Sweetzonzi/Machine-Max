package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/** 仅供显示，轮次只在本管内有意义。 */
public record ReloadJobProgress(
        int round,
        int elapsed,
        int total,
        ReloadJob.Stage stage, boolean paused) {
    public ReloadJobProgress(int round, int elapsed, int total, ReloadJob.Stage stage) {
        this(round, elapsed, total, stage, false);
    }

    /** 随同步值传输的编解码器：阶段编成一个布尔。 */
    public static final StreamCodec<ByteBuf, ReloadJobProgress> STREAM_CODEC =
            StreamCodec.of(ReloadJobProgress::write, ReloadJobProgress::read);

    /**
     * 取当前作业的进度样本。
     *
     * @param job 当前作业
     */
    public static ReloadJobProgress of(ReloadJob job) {
        return new ReloadJobProgress(job.round(), job.elapsedTicks(), job.totalTicks(), job.stage(), job.pausedTicks() > 0);
    }

    /**
     * 换一条进度基线，其余字段照抄。<br>
     * 用在两个点：服务端 tick 收尾把本 tick 写过的基线定稿成末尾值，以及全量补推前把新加入的客户端要的
     * "现在"写进去。两处都是"样本停在写下它的那一刻，而客户端要的是另一个时刻的进度"。
     *
     * @param newElapsed 当前的进度坐标
     */
    public ReloadJobProgress withElapsed(int newElapsed) {
        return new ReloadJobProgress(round, newElapsed, total, stage, paused);
    }

    private static void write(ByteBuf buf, ReloadJobProgress value) {
        ByteBufCodecs.VAR_INT.encode(buf, value.round);
        ByteBufCodecs.VAR_INT.encode(buf, value.elapsed);
        ByteBufCodecs.VAR_INT.encode(buf, value.total);
        buf.writeByte((value.stage == ReloadJob.Stage.MACHINE ? 1 : 0) | (value.paused ? 2 : 0));
    }

    private static ReloadJobProgress read(ByteBuf buf) {
        int round = ByteBufCodecs.VAR_INT.decode(buf);
        int elapsed = ByteBufCodecs.VAR_INT.decode(buf);
        int total = ByteBufCodecs.VAR_INT.decode(buf);
        int flags = buf.readUnsignedByte();
        if (flags > 3 || elapsed < 0 || elapsed > total) throw new IllegalArgumentException("装填进度越界");
        return new ReloadJobProgress(round, elapsed, total,
                (flags & 1) == 0 ? ReloadJob.Stage.HUMAN : ReloadJob.Stage.MACHINE, (flags & 2) != 0);
    }
}
