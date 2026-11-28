package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.util.QueuedCsvWriter;
import net.neoforged.fml.loading.FMLPaths;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 一次调试录制，持有主 CSV 和可选的逐轮伴随表。
 * 主线程开启、刷盘和关闭；采样线程仅入队。两张表分别计数，共用文件名中的会话标识。
 */
public final class DriveTelemetry implements AutoCloseable {
    private final QueuedCsvWriter channel;
    private final QueuedCsvWriter wheels;
    private final long startedAtNanos = System.nanoTime();
    private boolean overflowReported;

    /**
     * 主线程：将已打开的通道交给同一录制会话管理。
     *
     * @param channel 已写好表头的主表通道
     * @param wheels 已写好表头的逐轮通道；只录主表时为 {@code null}
     */
    private DriveTelemetry(QueuedCsvWriter channel, QueuedCsvWriter wheels) {
        this.channel = channel;
        this.wheels = wheels;
    }

    /**
     * 主线程：在游戏日志目录开启只有主表的录制，供无需逐轮数据的诊断使用。
     *
     * @param subject 文件名中的录制对象标识
     * @param header 主表的 CSV 列头，不含行尾换行
     * @return 已写好表头、可以接收采样行的录制句柄
     * @throws IOException 目录或文件无法创建，或表头无法写入
     */
    public static DriveTelemetry open(String subject, String header) throws IOException {
        return open(subject, header, null);
    }

    /**
     * 主线程：创建主表和可选的逐轮伴随表，两份文件各有独立的有界队列。
     *
     * @param subject 文件名中的录制对象标识
     * @param header 主表的 CSV 列头，不含行尾换行
     * @param wheelHeader 逐轮表的 CSV 列头，不含行尾换行；为 {@code null} 时不创建伴随表
     * @return 所有所需通道均已打开、可接收采样行的录制句柄
     * @throws IOException 文件创建或写入表头失败；若主表已打开，将尝试关闭它
     */
    static DriveTelemetry open(String subject, String header, String wheelHeader) throws IOException {
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        QueuedCsvWriter channel = QueuedCsvWriter.open(
                FMLPaths.GAMEDIR.get().resolve("logs/machine_max"), subject + "-" + stamp, header, 65536);
        try {
            return new DriveTelemetry(channel, wheelHeader == null ? null : channel.openCompanion("wheels", wheelHeader));
        } catch (IOException failure) {
            try { channel.close(); } catch (IOException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    public void offer(String line) { channel.offer(line); }

    /**
     * 物理线程：将完整逐轮样本交给伴随表的队列，不写盘；仅有主表时忽略样本。
     *
     * @param line 已完成 CSV 转义的单条逐轮样本，不含行尾换行
     */
    void offerWheel(String line) { if (wheels != null) wheels.offer(line); }

    /**
     * 主线程：刷写主表和可选逐轮表本次调用时的积压；任一通道写入失败时记录错误并关闭会话。
     * 会话首次发现队列溢出时记录一次提示，详见停录摘要。
     */
    public void flush() {
        try {
            channel.flush();
            if (wheels != null) wheels.flush();
        }
        catch (IOException failure) {
            MachineMax.LOGGER.error("记录写盘失败 {}", path(), failure);
            close();
        }
        if (!overflowReported && dropped() > 0) {
            overflowReported = true;
            MachineMax.LOGGER.warn("记录队列溢出，文件不完整 {}", path());
        }
    }

    /**
     * 主线程：分别排空并关闭所有通道。主表关闭失败时仍尝试关闭逐轮表，错误写入游戏日志。
     */
    @Override public void close() {
        try { channel.close(); }
        catch (IOException failure) { MachineMax.LOGGER.error("记录关闭失败 {}", path(), failure); }
        if (wheels != null) {
            try { wheels.close(); }
            catch (IOException failure) { MachineMax.LOGGER.error("记录关闭失败 {}", wheels.path(), failure); }
        }
    }

    public Path path() { return channel.path(); }
    public long samples() { return channel.samples(); }
    public long elapsedMillis() { return (System.nanoTime() - startedAtNanos) / 1_000_000L; }
    /**
     * 主线程：生成停录摘要。行数是成功入队数，不含表头；若写入失败，入队数不保证等于落盘数。
     *
     * @return 各表路径和行数，以及非零合计丢行数和写入失败标记（如有）
     */
    String description() {
        return path() + " (" + samples() + " rows)"
                + (wheels == null ? "" : "; " + wheels.path() + " (" + wheels.samples() + " rows)")
                + (dropped() > 0 ? "; dropped=" + dropped() : "") + (failed() ? "; write failed" : "");
    }
    /**
     * 主线程：合计各通道因队列满而拒绝的样本。
     *
     * @return 主表与可选伴随表的总溢出行数，不含停录后被拒绝的样本
     */
    long dropped() { return channel.dropped() + (wheels == null ? 0 : wheels.dropped()); }

    /**
     * 主线程：检查录制通道在刷盘或关闭时是否遇到 I/O 错误。
     *
     * @return 任一通道记录了 I/O 失败时返回 true；仅队列溢出时为 false
     */
    boolean failed() { return channel.failed() || (wheels != null && wheels.failed()); }
}
