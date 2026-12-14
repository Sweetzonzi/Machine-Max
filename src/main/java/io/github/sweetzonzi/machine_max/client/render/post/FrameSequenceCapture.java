package io.github.sweetzonzi.machine_max.client.render.post;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import static org.lwjgl.opengl.GL32C.*;

/** 仅显式请求时读取颜色。游戏刻决定取样时机，所有 GL 操作都留在渲染线程。 */
final class FrameSequenceCapture {
    private static final long MAX_PENDING_BYTES = 192L << 20;
    private final AtomicLong pendingBytes = new AtomicLong();
    private Session active;

    /** 独立采样时钟。掉帧时只取实际画面，不补造错过的帧。 */
    static final class Clock {
        private final boolean byTick;
        private final int interval;
        private long next;

        /**
         * 主线程创建采样时钟。
         * @param mode frame 按渲染帧，tick 按游戏刻
         * @param interval 相邻采样最小距离，正整数
         */
        Clock(String mode, int interval) {
            byTick = "tick".equals(mode);
            if (!byTick && !"frame".equals(mode)) throw new IllegalArgumentException("mode: frame / tick");
            if (interval < 1) throw new IllegalArgumentException("interval >= 1");
            this.interval = interval;
        }

        /**
         * 渲染线程每帧调用一次，首次调用立即取样。
         * @param frame 本次请求以来的渲染帧序号
         * @param tick 本次请求以来的客户端游戏刻数
         * @return 本帧是否取样
         */
        boolean sample(long frame, long tick) {
            long now = byTick ? tick : frame;
            if (now < next) return false;
            next = now + interval;
            return true;
        }
    }

    /**
     * 客户端主线程发起任务，同一时刻只接受一个采样任务。
     * @param mc 客户端
     * @param mode frame 或 tick
     * @param count 样本数，1～600
     * @param interval 最小采样间隔，至少 1
     * @param pair 是否在光照前后成对取样
     * @return 完成时返回输出目录，参数或采集错误时异常完成
     */
    CompletableFuture<Path> start(Minecraft mc, String mode, int count, int interval, boolean pair) {
        try {
            if (!mc.isSameThread() || mc.level == null) throw new IllegalStateException("请进入世界后在客户端主线程调用");
            if (active != null && !active.result.isDone()) throw new IllegalStateException("正在截取序列帧");
            if (count < 1 || count > 600) throw new IllegalArgumentException("count: 1..600");
            Clock clock = new Clock(mode, interval);
            Path root = Files.createDirectories(mc.gameDirectory.toPath().resolve("screenshots").toAbsolutePath().normalize());
            active = new Session(mc.level, clock, count, pair, Files.createTempDirectory(root, "mm-" + mode + "-"));
            return active.result;
        } catch (IOException | RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /**
     * 客户端主线程累计未暂停游戏刻，换世界时终止未截完的请求。
     * @param mc 客户端
     */
    void tick(Minecraft mc) {
        if (active == null) return;
        if (active.result.isDone()) active = null;
        else if (active.level != mc.level) active.result.cancel(false);
        else if (!mc.isPaused() && mc.level.tickRateManager().runsNormally()) active.tick++;
    }

    /**
     * 渲染线程在世界光照前登记本帧时间，可选读取原色。
     * @param mc 客户端
     * @param partialTick 本帧游戏刻插值量
     */
    void beforeLight(Minecraft mc, float partialTick) {
        Session s = active;
        if (s == null || s.result.isDone() || s.level != mc.level || s.index >= s.count || s.selected) return;
        if (!s.clock.sample(s.frame, s.tick)) return;
        s.selected = true;
        long now = System.nanoTime();
        if (s.index == 0) s.start = now;
        s.times.append(s.index).append(',').append(s.frame).append(',').append(s.tick).append(',')
                .append(s.level.getGameTime()).append(',').append(partialTick).append(',').append(now - s.start).append('\n');
        if (s.pair) s.capture(mc.getMainRenderTarget(), "_before");
    }

    /**
     * 渲染线程在光照输出时完成对照取样。
     * @param mc 客户端
     */
    void afterLight(Minecraft mc) {
        if (active != null && active.pair && active.selected) active.finishSample(mc);
    }

    /**
     * 渲染线程在帧尾完成普通取样并推进帧时钟。
     * @param mc 客户端
     */
    void endFrame(Minecraft mc) {
        if (active == null) return;
        if (active.selected && !active.pair) active.finishSample(mc);
        active.frame++;
    }

    private final class Session {
        final ClientLevel level;
        final Clock clock;
        final int count;
        final boolean pair;
        final Path dir;
        final CompletableFuture<Path> result = new CompletableFuture<>();
        final List<CompletableFuture<Void>> writes = new ArrayList<>();
        final StringBuilder times = new StringBuilder("index,frame,tick,game_time,partial_tick,elapsed_ns\n");
        long frame, tick, start;
        int index;
        boolean selected;

        /**
         * 渲染线程绑定请求所属的世界，记录目标目录和取样方式。
         * @param level 请求所在的客户端世界
         * @param clock 独立采样时钟
         * @param count 目标样本数，1～600
         * @param pair 是否读取同帧光照对照
         * @param dir 本次任务独占的输出目录
         */
        Session(ClientLevel level, Clock clock, int count, boolean pair, Path dir) {
            this.level = level;
            this.clock = clock;
            this.count = count;
            this.pair = pair;
            this.dir = dir;
        }

        /**
         * 渲染线程移交最后一张图，全部图像落盘后由 IO 线程写时间清单作为完成标志。
         * @param mc 客户端，跨世界不写入
         */
        void finishSample(Minecraft mc) {
            selected = false;
            if (result.isDone() || level != mc.level) return;
            capture(mc.getMainRenderTarget(), pair ? "_after" : "");
            if (++index != count || result.isDone()) return;
            CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).thenRunAsync(() -> {
                if (result.isDone()) return;
                try {
                    Files.writeString(dir.resolve("frames.csv"), times);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }, Util.ioPool()).whenComplete((ignored, failure) -> {
                if (failure == null) result.complete(dir);
                else result.completeExceptionally(failure);
            });
        }

        /**
         * 渲染线程只下载纹理，IO 线程独占图像并负责翻转、编码和释放。积压超限时停止，避免耗尽本机内存。
         * @param target 当前世界主目标
         * @param suffix 输出阶段后缀，普通截图为空
         */
        void capture(RenderTarget target, String suffix) {
            long bytes = 4L * target.width * target.height;
            if (pendingBytes.addAndGet(bytes) > MAX_PENDING_BYTES) {
                pendingBytes.addAndGet(-bytes);
                result.completeExceptionally(new IllegalStateException("截图积压超过 192 MiB，请增大间隔或降低分辨率"));
                return;
            }
            NativeImage image = null;
            try {
                image = new NativeImage(target.width, target.height, false);
                PostProcessingGpuState state = new PostProcessingGpuState();
                try {
                    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
                    for (int p : PostProcessingGpuState.PACK_PARAMETERS) glPixelStorei(p, p == GL_PACK_ALIGNMENT ? 1 : 0);
                    glBindTexture(GL_TEXTURE_2D, target.getColorTextureId());
                    image.downloadTexture(0, true);
                } finally {
                    state.restore();
                }
                NativeImage owned = image;
                Path file = dir.resolve(String.format(Locale.ROOT, "%04d%s.png", index, suffix));
                writes.add(CompletableFuture.runAsync(() -> {
                    try (owned) {
                        if (!result.isDone()) {
                            owned.flipY();
                            owned.writeToFile(file);
                        }
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    } finally {
                        pendingBytes.addAndGet(-bytes);
                    }
                }, Util.ioPool()).whenComplete((ignored, failure) -> {
                    if (failure != null) result.completeExceptionally(failure);
                }));
            } catch (RuntimeException e) {
                if (image != null) image.close();
                pendingBytes.addAndGet(-bytes);
                result.completeExceptionally(e);
            }
        }
    }
}
