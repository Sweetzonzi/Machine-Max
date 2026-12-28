package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractViewpointSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem.FireControlFrame;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.trajectory.FireControl;
import io.github.sweetzonzi.machine_max.common.visual.IHudHost;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.util.ScreenProjectionUtil;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

/** 客户端主线程按游戏 tick 预测一根参考管，内建标记和该控制器的全部布局共享每帧投影。 */
public final class FireControlHudData {
    private FireControlHudData() {}

    /**
     * 客户端主线程投影出的 GUI 中心偏移。
     *
     * @param dx 水平 GUI 像素，向右为正
     * @param dy 垂直 GUI 像素，向下为正
     */
    public record Point(float dx, float dy) {}

    /**
     * 客户端主线程发布的只读火控快照。点为空表示本视图无法绘制，距离与时间不受画面裁剪影响。
     *
     * @param impact 首次接触点
     * @param leadProjectile 与未来目标同时在屏内的弹丸位置
     * @param leadTarget 未来目标位置，不要求弹丸在屏内
     * @param pipper 基于当前锁定点和弹目偏差的活动准星
     * @param solution 沿自动修正方向取目标距离处的点
     * @param lockedTarget 当前锁定点的插值位置
     * @param impactDistance 炮口到首次接触点的直线距离，单位为格，缺失取 -1
     * @param impactTime 首次接触的飞行时间，单位为秒，缺失取 -1
     * @param leadTime 弹目到达同一深度的飞行时间，单位为秒，缺失取 -1
     * @param solutionTime 自动修正解的飞行时间，单位为秒，缺失取 -1
     */
    public record Frame(@Nullable Point impact, @Nullable Point leadProjectile, @Nullable Point leadTarget,
                        @Nullable Point pipper, @Nullable Point solution, @Nullable Point lockedTarget,
                        double impactDistance, double impactTime, double leadTime, double solutionTime) {
        public static final Frame EMPTY = new Frame(null, null, null, null, null, null, -1, -1, -1, -1);

        /**
         * 主线程用当前相机的未裁剪投影推导活动准星，分别判断各标记的屏内条件。
         *
         * @param width GUI 宽度，单位为像素
         * @param height GUI 高度，单位为像素
         * @param hit 首次接触点投影，无法投影时为空
         * @param projectile 弹丸投影，无法投影时为空
         * @param future 未来目标投影，无法投影时为空
         * @param lock 真实锁定点投影，无法投影时为空
         * @param aim 自动修正投影，无法投影时为空
         * @return 保留解算读数的快照，只有能在本视图绘制的点才有坐标
         */
        Frame project(int width, int height, @Nullable Point hit, @Nullable Point projectile,
                      @Nullable Point future, @Nullable Point lock, @Nullable Point aim) {
            // 先用未裁剪坐标求出偏差。高倍率时 B、F 都可能在屏外，但 T + (B - F) 在屏内。
            Point current = visible(lock, width, height);
            Point cursor = null;
            if (current != null && projectile != null && future != null) {
                cursor = visible(new Point(current.dx + (projectile.dx - future.dx),
                        current.dy + (projectile.dy - future.dy)), width, height);
            }
            Point box = visible(future, width, height);
            return new Frame(visible(hit, width, height), box == null ? null : visible(projectile, width, height),
                    box, cursor, visible(aim, width, height), current,
                    impactDistance, impactTime, leadTime, solutionTime);
        }

        /**
         * 主线程检查以 GUI 中心为原点的可见矩形，包含边缘。
         *
         * @param p 未裁剪坐标或空
         * @param width GUI 宽度，单位为像素
         * @param height GUI 高度，单位为像素
         * @return 屏内有限坐标，尺寸无效或超界时为空
         */
        private static @Nullable Point visible(@Nullable Point p, int width, int height) {
            return p != null && width > 0 && height > 0 && Math.abs(p.dx) <= width * .5f
                    && Math.abs(p.dy) <= height * .5f ? p : null;
        }
    }

    private record Sample(SeatSubsystem seat, WeaponControllerSubsystem controller, long tick,
                          @Nullable AbstractViewpointSubsystem viewpoint,
                          FireControlFrame source, @Nullable Target lock, FireControl.Prediction prediction,
                          @Nullable Vec3 solution) {
        /** 只有相邻两刻、同一观瞄和同一发射条件下的世界点才属于同一段运动。 */
        boolean follows(@Nullable Sample last) {
            return last != null && tick == last.tick + 1 && seat == last.seat && controller == last.controller
                    && viewpoint == last.viewpoint && lock == last.lock && source.launcher() == last.source.launcher()
                    // 每个弹种独立缓存一份 BallisticConfig，即使初速相同也能识别切弹。
                    && source.shot().config() == last.source.shot().config()
                    && source.shot().speed() == last.source.shot().speed();
        }
    }

    private static @Nullable Sample previous;
    private static @Nullable Sample sample;
    private static @Nullable Projection lastView;
    private static Frame frame = Frame.EMPTY;

    /**
     * 客户端主线程读取内建标记与主控制器页面共用的投影。
     *
     * @return 最近一次发布的不可变快照，未取得结果时返回 {@link Frame#EMPTY}
     */
    public static Frame currentFrame() { return frame; }

    /**
     * 客户端主线程为内建菱形选择持锁基准。自动补偿型号只显示有效的执行解，
     * 纯预测型号用未来目标作手动参考。手动测距解只供执行与 MoLang 查询。
     *
     * @return 当前视口内的基准，未持锁、无解或基准出屏时为空
     */
    static @Nullable Point lockedAim() {
        if (sample == null || sample.lock == null) return null;
        return sample.controller.attr.staticAttribute.isTrackLockedTarget()
                && sample.controller.attr.staticAttribute.getFireControl().compensates()
                ? frame.solution() : frame.leadTarget();
    }

    /**
     * 客户端主线程读取菱形与跟踪大圈共用的世界点。微调后才入屏的指令也需要未裁剪的基准。
     *
     * @param partialTick 相机的刻内插值比例，范围 0 到 1
     * @return 当前火控解在目标距离处的世界点，单位为格，无解时为空
     */
    static @Nullable Vec3 solutionPoint(float partialTick) {
        return sample == null ? null : interpolate(previous == null ? null : previous.solution, sample.solution, partialTick);
    }

    /**
     * 主线程按宿主身份取得页面数据。同组选中的其他控制器不能读取主控制器预测。
     *
     * @param host 当前布局所属的座椅、观瞄或武器控制器
     * @return 主控制器的火控快照，其他宿主返回 {@link Frame#EMPTY}
     */
    static Frame frameFor(IHudHost host) {
        return sample != null && sample.controller == host ? frame : Frame.EMPTY;
    }

    /**
     * 客户端主线程在离座、失权、界面隐藏或世界卸载时释放场景引用和投影。
     */
    static void clear() {
        previous = null;
        sample = null;
        lastView = null;
        frame = Frame.EMPTY;
    }

    /**
     * 主线程验证本地玩家是否正在使用可见的载具 HUD。
     *
     * @param mc 本地客户端
     * @param seat 采样座椅，未入座时为空
     * @return 玩家处于该座椅、同一世界且界面可见时为真
     */
    private static boolean active(Minecraft mc, @Nullable SeatSubsystem seat) {
        return seat != null && mc.level != null && mc.player != null && !mc.options.hideGui && mc.screen == null
                && ((IEntityMixin) mc.player).machine_Max$getControllingSubsystem() == seat
                && seat.getLevel() == mc.level && seat.isActive() && !seat.isDestroyed() && !seat.getSubPart().isRemoved;
    }

    /**
     * 主线程在客户端 tick 末采样主控制器。每个发射快照只推演一条弹道。
     * 页面绑定和模型动画可在两次绘制之间读取本次结果，沿用最近一次相机视图。
     *
     * @param seat 本地玩家实际控制的座椅，未入座时为空
     */
    static void tick(@Nullable SeatSubsystem seat) {
        Minecraft mc = Minecraft.getInstance();
        if (seat == null || !active(mc, seat)) {
            clear();
            return;
        }
        var controller = seat.getActiveMainWeaponController();
        if (controller == null || !controller.attr.staticAttribute.getFireControl().enabled()) {
            clear();
            return;
        }
        // 世界时间会被服务端校正。用本地玩家的 tick 标识同一轮 HUD 采样与绘制。
        long tick = mc.player.tickCount;
        var source = controller.fireControlFrame(seat);
        if (source == null) {
            clear();
            return;
        }
        Target lock = seat.isWeaponTrackingEnabled() ? seat.getTargetLock() : null;
        if (sample != null && sample.tick == tick && sample.seat == seat && sample.controller == controller
                && sample.source == source && sample.lock == lock) return;

        var config = controller.attr.staticAttribute.getFireControl();
        boolean sameLock = lock == null ? source.targetIdentity() == null
                : TargetIdentity.of(lock).equals(source.targetIdentity());
        boolean lead = config.predictLead() && sameLock && lock != null && source.targetVelocity() != null;
        var prediction = FireControl.Prediction.EMPTY;
        if (config.predictImpact() || lead) {
            prediction = FireControl.predict(config, source.shot(), lead ? source.lockPoint() : null,
                    source.targetVelocity(), new FireControlScene(source.launcher().getSubPart(), mc.player, lead ? lock : null));
        }
        Vec3 origin = source.shot().origin();
        Vec3 solution = null;
        if (sameLock && source.solution() != null && source.target() != null) {
            // 在炮口前方的目标距离处投影，保留相机与参考管之间的视差。
            solution = origin.add(source.solution().direction().scale(origin.distanceTo(source.target())));
        }
        var next = new Sample(seat, controller, tick, CameraController.getActiveCamera(), source, lock, prediction, solution);
        previous = next.follows(sample) ? sample : null;
        sample = next;
        frame = Frame.EMPTY;
        if (prediction.impact() == null && prediction.futureTarget() == null && solution == null) return;
        frame = new Frame(null, null, null, null, null, null,
                prediction.impact() == null ? -1 : origin.distanceTo(prediction.impact()),
                prediction.impactTime(), prediction.leadTime(), solution == null ? -1 : source.solution().flightTime());
        if (lastView != null) project(sample, lastView);
    }

    /**
     * 客户端主线程在 RenderGuiEvent.Pre 使用本帧的插值、视场角和 GUI 尺寸重投影。
     * 换座、切换控制器或发射状态失效时丢弃整份结果，渲染期间不执行弹道计算。
     *
     * @param graphics 当前 GUI 绘制上下文，提供缩放后的视口尺寸
     */
    public static void prepareFrame(GuiGraphics graphics) {
        Sample s = sample;
        if (s == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (!active(mc, s.seat) || s.tick != mc.player.tickCount
                || (s.seat.isWeaponTrackingEnabled() ? s.seat.getTargetLock() : null) != s.lock || s.seat.getActiveMainWeaponController() != s.controller
                || s.controller.fireControlFrame(s.seat) != s.source) {
            clear();
            return;
        }
        lastView = new Projection(mc.gameRenderer.getMainCamera(), CameraController.getCurrentFov(),
                graphics.guiWidth(), graphics.guiHeight());
        if (frame != Frame.EMPTY) project(s, lastView);
    }

    /**
     * 主线程按相机实际使用的时刻插值世界点，再统一投影、求弹目偏差和裁剪。
     * 固定在 tick 末的弹道点会在转动镜头时每帧倒退，换刻时跳回，倍率越高越明显。
     *
     * @param s 当前游戏 tick 的火控样本
     * @param view 当前可用的相机与视口
     */
    private static void project(Sample s, Projection view) {
        float t = view.camera.getPartialTickTime();
        var last = previous == null ? FireControl.Prediction.EMPTY : previous.prediction;
        frame = frame.project(view.width, view.height,
                view.point(interpolate(last.impact(), s.prediction.impact(), t)),
                view.point(interpolate(last.projectile(), s.prediction.projectile(), t)),
                view.point(interpolate(last.futureTarget(), s.prediction.futureTarget(), t)),
                view.point(s.lock == null ? null : s.lock.point(t)),
                view.point(solutionPoint(t)));
    }

    /**
     * 主线程只在两刻都有该项时插值。新出现的点立即显示，当前已失效的点立即消失。
     *
     * @param from 上一刻同来源的世界点，缺失或来源切换时为空
     * @param to 当前刻世界点，预测无效时为空
     * @param partialTick 相机的刻内时间，范围 0 到 1
     * @return 本帧用于投影的世界点，不改变本刻的距离和飞行时间读数
     */
    static @Nullable Vec3 interpolate(@Nullable Vec3 from, @Nullable Vec3 to, float partialTick) {
        return from == null || to == null ? to : from.lerp(to, partialTick);
    }

    private record Projection(Camera camera, float fov, int width, int height) {
        /**
         * 主线程将世界点转换为未裁剪的 GUI 中心偏移。
         *
         * @param world 世界坐标，单位为格，无结果时为空
         * @return 前方点的有限像素偏移，世界点缺失、位于相机后方或无法投影时为空
         */
        private @Nullable Point point(@Nullable Vec3 world) {
            if (world == null) return null;
            float[] xy = ScreenProjectionUtil.worldToScreenOffset(world, camera, fov, width, height);
            return xy == null ? null : new Point(xy[0], xy[1]);
        }
    }
}
