package io.github.sweetzonzi.machine_max.util;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 有界 CSV 通道。生产线程调用 offer，唯一消费线程调用 flush 和 close。
 * offer 不访问磁盘；close 停止接收，等待正在入队的生产者退出，再排空并关闭文件。
 */
public final class QueuedCsvWriter implements AutoCloseable {
    private final Path path;
    private final BufferedWriter writer;
    private final int capacity;
    private final ConcurrentLinkedQueue<String> pending = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final AtomicInteger producers = new AtomicInteger();
    private final AtomicLong samples = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private volatile boolean stopped;
    private volatile boolean failed;
    private boolean closed;

    private QueuedCsvWriter(Path path, BufferedWriter writer, int capacity) {
        this.path = path;
        this.writer = writer;
        this.capacity = capacity;
    }

    /**
     * 消费线程（游戏中为主线程）：创建带唯一标识的 CSV，写入表头，不覆盖既有录制。
     *
     * @param directory 输出目录，不存在时创建
     * @param subject 文件名中的录制对象标识；空白或 {@code null} 时采用默认名称
     * @param header 完整 CSV 表头，不含行尾换行
     * @param capacity 待写数据行数上限，须大于 0
     * @return 文件已打开、表头已写入的独立 CSV 通道
     * @throws IllegalArgumentException 队列容量不大于 0
     * @throws IOException 无法创建目录、文件或写入表头
     */
    public static QueuedCsvWriter open(Path directory, String subject, String header, int capacity) throws IOException {
        if (capacity <= 0) throw new IllegalArgumentException("capacity must be positive");
        String name = subject == null ? "recording" : subject.strip();
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (name.isBlank()) name = "recording";
        if (name.length() > 80) name = name.substring(0, 80);
        Files.createDirectories(directory);
        Path path = directory.resolve(name + "-" + UUID.randomUUID() + ".csv");
        return openFile(path, header, capacity);
    }

    /**
     * 消费线程（游戏中为主线程）：在同目录创建伴随表，沿用主表的唯一标识和队列容量。
     * 伴随表有独立的队列和文件句柄，需由调用方独立刷盘和关闭。
     *
     * @param suffix 文件名附加后缀，须为一个或多个 ASCII 小写字母，如 {@code wheels}
     * @param header 伴随表的完整 CSV 表头，不含行尾换行
     * @return 文件已打开、表头已写入的独立 CSV 通道
     * @throws IllegalArgumentException 后缀不是非空的 ASCII 小写字母串
     * @throws IOException 目标已存在、无法创建文件或无法写入表头；不覆盖既有文件
     */
    public QueuedCsvWriter openCompanion(String suffix, String header) throws IOException {
        if (!suffix.matches("[a-z]+")) throw new IllegalArgumentException("invalid CSV suffix");
        String filename = path.getFileName().toString();
        return openFile(path.resolveSibling(filename.substring(0, filename.length() - 4) + "-" + suffix + ".csv"),
                header, capacity);
    }

    /**
     * 消费线程：以 UTF-8 独占创建目标文件，刷出表头后将文件交给队列通道。
     *
     * @param path 目标 CSV 路径，父目录须已存在
     * @param header 完整 CSV 表头，不含行尾换行
     * @param capacity 待写数据行数上限，须大于 0
     * @return 接管已打开文件的 CSV 通道
     * @throws IOException 目标已存在、文件无法创建或表头无法写入；写入失败时尝试关闭文件
     */
    private static QueuedCsvWriter openFile(Path path, String header, int capacity) throws IOException {
        BufferedWriter writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            writer.write(header);
            writer.newLine();
            writer.flush();
            return new QueuedCsvWriter(path, writer, capacity);
        } catch (IOException failure) {
            try { writer.close(); } catch (IOException closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    /** 提交完整 CSV 行。队列已满或停止接收时返回 false；溢出计入 dropped。 */
    public boolean offer(String line) {
        producers.incrementAndGet();
        try {
            if (stopped) return false;
            int count;
            do {
                count = queued.get();
                if (count >= capacity) {
                    dropped.incrementAndGet();
                    return false;
                }
            } while (!queued.compareAndSet(count, count + 1));
            pending.add(line);
            samples.incrementAndGet();
            return true;
        } finally { producers.decrementAndGet(); }
    }

    /** 消费线程处理本次调用开始时的积压量；持续生产不会延长本次处理上限。 */
    public void flush() throws IOException {
        if (closed) return;
        try {
            int budget = queued.get();
            if (budget == 0) return;
            for (int i = 0; i < budget; i++) {
                String line = pending.poll();
                if (line == null) break;
                queued.decrementAndGet();
                writer.write(line);
                writer.newLine();
            }
            writer.flush();
        } catch (IOException failure) {
            failed = true;
            stopped = true;
            throw failure;
        }
    }

    @Override public void close() throws IOException {
        if (closed) return;
        stopped = true;
        while (producers.get() != 0) Thread.onSpinWait();
        try { flush(); }
        finally {
            closed = true;
            try { writer.close(); } catch (IOException failure) { failed = true; throw failure; }
        }
    }

    /** 编码 CSV 字段，包括逗号、引号和换行。 */
    public static String row(Object... fields) {
        StringBuilder line = new StringBuilder();
        boolean first = true;
        for (Object field : fields) {
            if (!first) line.append(',');
            first = false;
            String value = field == null ? "" : field.toString();
            if (value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0)
                line.append('"').append(value.replace("\"", "\"\"")).append('"');
            else line.append(value);
        }
        return line.toString();
    }

    public Path path() { return path; }
    public long samples() { return samples.get(); }
    public long dropped() { return dropped.get(); }
    public boolean failed() { return failed; }
}
