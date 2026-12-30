package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.client.event.RenderLevelLastEvent;
import io.github.sweetzonzi.machine_max.client.input.CameraShakeController;
import io.github.sweetzonzi.machine_max.client.input.KeyBinding;
import io.github.sweetzonzi.machine_max.client.render.renderer.LightSourceRenderer;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionManager;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * 后处理特效管理器。
 * <p>自身为 {@code @EventBusSubscriber}，自动订阅
 * {@link RenderLevelStageEvent}（{@code AFTER_LEVEL}）、{@link RenderLevelLastEvent} 和
 * {@link ClientTickEvent.Pre}，无需外部手动委托。</p>
 *
 * <p>集中管理所有 PostChain 后处理效果的生命周期：
 * 进入世界时懒加载，窗口 resize 时自动适配，退出世界时释放 GPU 资源。</p>
 *
 * <p>同帧内的实际次序：{@code AFTER_LEVEL} 取折射链的世界深度快照 → <b>屏幕空间光照</b>
 * （内部先取自己的世界深度快照，再提交 pass）→ {@code RenderLevelLastEvent} 提交
 * <b>折射 → 过载黑视 → 失色</b>。锥形光柱（{@link LightSourceRenderer#renderVolumeLights}）
 * 原本排在光照之前、只写颜色，当前为锥光表面项的验收而关停。
 * 前三个都需要世界深度，因此都从各自的快照采样、都不读 {@code minecraft:main:depth}；
 * 次序见 {@link #onRenderLevelStage} 的说明。</p>
 */
@EventBusSubscriber(value = Dist.CLIENT)
public class PostProcessingManager {

    private static final PostProcessingManager INSTANCE = new PostProcessingManager();

    private final DesaturateEffect desaturate = new DesaturateEffect();
    private final OverloadVisionEffect overloadVision = new OverloadVisionEffect();
    private final CrtMonitorEffect crtMonitor = new CrtMonitorEffect();
    private final BlastDistortionEffect blastDistortion = new BlastDistortionEffect();
    private final FrameSequenceCapture sequence = new FrameSequenceCapture();
    private boolean lightCaptureHeld; // F6 开发诊断按键的按下沿状态。
    /**
     * 通用屏幕空间光照；来源列表在构造期固定，优先级与容量规则见各来源自己的声明。
     *
     * <p>来源的优先级各不相同；列表顺序不改变选择结果。</p>
     */
    private final ScreenSpaceLightEffect screenSpaceLight =
            new ScreenSpaceLightEffect(List.of(
                    new VehicleLightSource(),
                    new ProjectileTracerLightSource(),
                    new ExplosionLightSource(),
                    new BeamLightSource(),
                    new MuzzleFlashLightSource(),
                    ThrusterLightSource.ignition(),
                    ImpactLightSource.INSTANCE,
                    ThrusterLightSource.working()));

    private PostProcessingManager() {}

    // ========== 事件回调 ==========

    /** 在世界渲染最后一帧时按序执行：折射最先 → 过载 → 失色（屏幕空间光照更早，见 {@link #onRenderLevelStage}） */
    @SubscribeEvent
    private static void onRenderLevelLast(RenderLevelLastEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        // 爆炸波前折射要读未被染色的画面，因此必须排在过载与失色之前
        INSTANCE.blastDistortion.render(
                event.getModelViewMatrix(),
                event.getProjectionMatrix(),
                event.getCamera().getPosition(),
                ExplosionManager.get(mc.level).visuals(),
                partialTick);
        INSTANCE.overloadVision.render(partialTick);
        INSTANCE.desaturate.render(partialTick);
    }

    /**
     * 世界深度快照与屏幕空间光照：取在 {@code AFTER_LEVEL}，也就是世界画完、手部块之前。
     *
     * <p>手部块（{@code GameRenderer#renderLevel} 中 {@code popPush("hand")} 之后）会执行一次
     * {@code RenderSystem.clear(GL_DEPTH_BUFFER_BIT)}：原版会话里深度写掩码为真，它把主目标深度整体写成远平面；
     * 光影会话里掩码为假，清除是空操作。等到了 {@link RenderLevelLastEvent} 再取，原版下已经没有世界几何，
     * 遮挡判据不可能成立。所以快照点固定在这里，两种会话都能拿到完好的世界深度。</p>
     *
     * <p><b>本方法内的次序是硬约束：两份快照都必须在屏幕空间光照的 pass 之前取走。</b>
     * 锥形光柱只写颜色、不写深度，因此放在两张快照与光照 pass 之间不会污染深度；它的颜色会先一步
     * 进入主目标，再由光照链把表面光合成上去。
     * 任一以 {@code minecraft:main} 为输出目标的 pass 在绘制前会清空该目标（链尾的 {@code blit → main} 即在
     * 此列），把主目标深度写成常量。屏幕空间光照的 pass 正好是这样一个 pass，而它自己的快照取在同一方法内的
     * pass 之前，所以折射链的 {@code captureWorldDepth} 必须排在光照 {@code render()} 之前——两份快照拿到的
     * 是同一时刻、同一份未被破坏的世界深度。</p>
     */
    @SubscribeEvent
    private static void onRenderLevelStage(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        // 1) 折射链的世界深度快照
        INSTANCE.blastDistortion.captureWorldDepth(ExplosionManager.get(mc.level).visuals());
        // 2) 锥形光柱：只写颜色，必须在光照 pass 之前进入主目标；此时深度仍完整。
        // 当前关停：锥光表面项（P5）验收要单独看地面光斑与车体亮度，三角光柱会整片盖住它们。
        // 恢复时取消下面一行的注释即可；LightSourceRenderer 的 tick 清理与共享采样不受影响。
        // LightSourceRenderer.renderVolumeLights(event);
        // 3) 屏幕空间光照：内部先取自己的深度快照，再提交光照 pass
        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        INSTANCE.sequence.beforeLight(mc, partialTick);
        INSTANCE.screenSpaceLight.render(
                event.getModelViewMatrix(),
                event.getProjectionMatrix(),
                event.getCamera().getPosition(),
                mc.level,
                partialTick);
        INSTANCE.sequence.afterLight(mc);
    }

    /**
     * 渲染线程在 GUI 合成后读取普通序列帧。
     * @param event 本次渲染的帧尾事件
     */
    @SubscribeEvent
    private static void onFrameEnd(RenderFrameEvent.Post event) {
        INSTANCE.sequence.endFrame(Minecraft.getInstance());
    }

    @SubscribeEvent
    private static void onRenderGui(RenderGuiEvent.Post event) {
        // CRT 滤镜内部自检 enabled 开关，默认关闭时不加载、不处理
        INSTANCE.crtMonitor.render(event.getPartialTick().getGameTimeDeltaPartialTick(false));
    }

    /** 客户端 Tick：退出世界时自动释放所有 PostChain GPU 资源，同时衰减失色压制效果 */
    @SubscribeEvent
    private static void onClientTick(ClientTickEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        INSTANCE.sequence.tick(mc);
        onLightCaptureTick(mc);
        ImpactLightSource.INSTANCE.advance(mc.level);
        if (mc.level == null) {
            INSTANCE.disposeAll();
        } else {
            CameraShakeController.tickSuppression(); // 失色压制每帧衰减
        }
    }

    /**
     * 客户端主线程每刻只识别一次按下沿，过滤长按重复事件以及菜单内的输入。
     *
     * @param mc 当前客户端，只有已进入世界且没有打开界面时才接受按键请求
     */
    private static void onLightCaptureTick(Minecraft mc) {
        // 关闭时也排空点击并跟踪按住状态，避免重新开启配置时补截旧帧。
        boolean down = KeyBinding.lightCaptureKey.isDown();
        boolean clicked = false;
        while (KeyBinding.lightCaptureKey.consumeClick()) clicked = true;
        // 两刻之间按下又松开时只有点击记录，持续按住则以按下状态为准。
        boolean pressed = (clicked || down) && !INSTANCE.lightCaptureHeld;
        INSTANCE.lightCaptureHeld = down;
        if (pressed && mc.level != null && mc.screen == null && MMClientConfig.isScreenSpaceLightCaptureKeyEnabled()) {
            requestScreenSpaceLightCapture();
        }
    }

    /**
     * 客户端主线程上的单帧诊断入口，供按键和 AutoJS 客户端脚本共用。
     *
     * <p>这里只登记请求。世界渲染到光照 pass 前才有同帧的颜色、深度和光源表。
     * 等待期间的重复请求共享一次截取。脚本应在后续调用中轮询 {@code isDone()}，
     * 切勿在渲染线程同步等待下一帧。</p>
     *
     * @return 文件写完且 GL 状态核对通过后得到的绝对目录。无世界、超时、退出或截取失败时异常完成。
     */
    public static CompletableFuture<Path> requestScreenSpaceLightCapture() {
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread() || mc.level == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("请在进入世界后从客户端主线程请求光照截取"));
        }
        return INSTANCE.screenSpaceLight.requestCapture();
    }

    /**
     * 客户端主线程登记一次序列采样。第一张取下一次世界渲染，之后至少间隔指定数量的帧或游戏刻。
     * 等待时请轮询或使用回调，禁止在渲染线程阻塞等待。调用返回任务的 {@code cancel(false)} 即可停止采样。
     *
     * @param mode 采样时钟，frame 按渲染帧，tick 按未暂停的客户端游戏刻
     * @param count 样本数，1～600，光照对照模式每个样本写两张图
     * @param interval 采样间距，单位取决于 mode，至少为 1
     * @param lightPair 为真时截同一帧光照前后两张世界画面，为假时截含 GUI 的最终画面
     * @return 全部 PNG 和时间清单写完后的绝对目录，重复请求、跨世界或写入失败时异常完成
     */
    public static CompletableFuture<Path> requestFrameSequence(String mode, int count, int interval, boolean lightPair) {
        return INSTANCE.sequence.start(Minecraft.getInstance(), mode, count, interval, lightPair);
    }

    // ========== 对外开关 ==========

    /**
     * 外部启用/关闭 CRT 显像管滤镜（默认关闭）。
     * <p>关闭时 {@link CrtMonitorEffect} 不加载、不执行 PostChain；
     * 开启后下一帧 GUI 渲染阶段即生效。</p>
     *
     * @param enabled true 启用 CRT 后处理，false 关闭
     */
    public static void setCrtMonitorEnabled(boolean enabled) {
        INSTANCE.crtMonitor.enabled = enabled;
    }

    // ========== 生命周期 ==========

    /** 释放所有后处理资源 */
    private void disposeAll() {
        desaturate.dispose();
        overloadVision.dispose();
        crtMonitor.dispose();
        blastDistortion.dispose();
        screenSpaceLight.dispose();
    }
}
