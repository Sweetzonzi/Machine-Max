package io.github.sweetzonzi.machine_max.client.input;

import cn.solarmoon.spark_core.registry.common.SparkVisualEffects;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Quaternion;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.MMClientConfig;
import io.github.sweetzonzi.machine_max.common.control.aim.*;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.machine_max.util.RotationDamper;
import io.github.sweetzonzi.machine_max.client.event.ComputeCameraPosEvent;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponSelectorOverlay;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.molang.HudCameraEvents;
import io.github.sweetzonzi.machine_max.client.target.TargetDesignatorHandler;
import io.github.sweetzonzi.machine_max.common.attachment.ControlPreference;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlMode;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.common.mech.ray.PlatformRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractViewpointSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.network.payload.ViewInputPayload;
import lombok.Getter;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.*;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import java.util.List;
import java.util.Objects;

/**
 * 客户端主线程的视角路由、输入交付和显示效果。观察状态由第三人称或逐设备实例持有。
 * 固定炮镜显示真实光轴，鼠标更新独立的武器期望目标；渲染只读取逻辑状态，仅推进显示过渡。
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class CameraController {
    private static final Minecraft CLIENT = Minecraft.getInstance();
    /** 主相机本帧叠加武器后坐前的光轴。没有显示偏移时直接使用相机光轴。 */
    @Nullable private static Vec3 lookBeforeRecoil;

    /** 座椅正常观察与临时自由观察各自保存状态，临时观察不改写武器目标。 */
    private static final ThirdPersonViewpoint SEAT_VIEW = new ThirdPersonViewpoint();
    private static final ThirdPersonViewpoint FREE_LOOK = new ThirdPersonViewpoint();

    /** 以下逻辑状态均由客户端主线程持有；离座或换世界时由 clearWorld 释放。 */
    @Getter
    private static SeatSubsystem controllingSeat;
    /** 识别两刻之间离开又回到同一座椅的交接，避免沿用镜头跟踪与手动偏移。 */
    private static int controllingRevision;
    @Getter
    private static AbstractViewpointSubsystem activeCamera;
    /** 当前炮镜输入目标及其主 WC；切入时由机构实际角初始化，离座时释放。 */
    private static AimTargetState aimTarget;
    private static SightSubsystem fixedSight;
    private static WeaponControllerSubsystem fixedController;
    /** 客户端锁定目标对应的手动角偏移；身份变化时清零。 */
    private static TargetIdentity targetAimIdentity;
    private static Vec2 targetAimOffset = Vec2.ZERO;
    /** 虚拟座椅视点是否主动跟踪锁定目标；停止时保留目标角偏移。 */
    private static boolean targetFollowing;
    /** 可独立转动的镜头跟踪时，手瞄武器保留进入跟踪前的世界点。 */
    @Nullable private static Vec3 manualBeforeFollow;
    /** 进入目标跟踪前的座椅视角模式，停止跟随时恢复。 */
    private static boolean targetFollowPreviousSeatFollowing;
    /** 逻辑观察结果与本帧显示位姿分开保存，显示抖动只写入后者的应用结果。 */
    private static ViewMath.Snapshot logicalView;
    private static AimPose renderPose;
    /** 本帧从相机焦点解析出的武器目标，与回正中的显示朝向分别缓存。 */
    private static Vec3 renderedSeatAimPoint;
    /** 当前视点的原始手动目标。锁定点只在消费时采样，清锁后立即能按该点瞄准。 */
    private static Vec3 expectedPoint;
    private static boolean wasFreeLook;
    private static boolean seatFollowing;
    private static boolean seatFirstPerson;
    /** 切入设备前的原版视角，退出时恢复。 */
    private static CameraType seatCameraType;

    /** 第三人称实际相机朝向追赶逻辑焦点的时间常数（秒）。 */
    private static final double FOLLOW_SECONDS = .05;
    /** 只平滑显示相机朝向；逻辑焦点与武器目标保持即时更新。 */
    private static final RotationDamper displayFollowRotation = new RotationDamper(FOLLOW_SECONDS);

    /** 速度对第三人称距离的平滑修正，每逻辑 tick 更新一次。 */
    private static float speedDistanceFactor;
    private static final float SEAT_OBSERVATION_ZOOM = 2f;
    private static final double NEAR_SEAT_DISTANCE = .5;
    private static boolean nearSeatView;
    private static float nearSeatBlend;
    private static long lastNearSeatNanos;
    private static float targetZoom = 1;
    @Getter
    private static float currentZoom = 1;
    /** 显示变焦按真实经过时间平滑，单位为纳秒；零表示尚未采样。 */
    private static long lastZoomNanos;
    /** 当前逻辑观察方向，供交互与内容查询使用，不包含显示抖动。 */
    public static Vec3 aimDirection = new Vec3(0, 0, -1);

    public static boolean isCameraMode() {
        return activeCamera != null;
    }

    public static boolean isOnBoard() {
        return localSeat() != null;
    }

    @Nullable
    private static SeatSubsystem localSeat() {
        return CLIENT.player instanceof IEntityMixin player
                && player.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat ? seat : null;
    }

    /** 当前世界画面的垂直视场角，供目标环和 HUD 共用。 */
    public static float getCurrentFov() {
        return (float) HudCameraEvents.worldFov();
    }

    /**
     * 客户端主线程为 HUD 采样武器期望目标，独立于自由观察的准星。
     *
     * @return 叠加手动偏移的锁定点或原始瞄准点，单位为格，视点尚未就绪时为空
     */
    @Nullable
    public static Vec3 getExpectedAimPointWorld() {
        if (expectedPoint == null) return null;
        return getExpectedAimPointWorld(controllingSeat == null ? null : controllingSeat.getActiveMainWeaponController());
    }

    /**
     * 客户端主线程按各武器型号读取期望点，共用同一输入的各控制器可独立选择手瞄。
     *
     * @param controller 正在绘制的武器控制器，无控制器时只取手动点
     * @return 期望世界点，单位为格，尚未取得输入时为空
     */
    @Nullable
    public static Vec3 getExpectedAimPointWorld(@Nullable WeaponControllerSubsystem controller) {
        if (expectedPoint == null) return null;
        Target target = controllingSeat != null && controllingSeat.isWeaponTrackingEnabled()
                && controller != null && controller.attr.staticAttribute.isTrackLockedTarget() ? activeTargetLock() : null;
        return target != null ? sampledTargetAimPoint(target, 1) : manualPoint();
    }

    /** 客户端主线程保留独立于跟踪镜头的原始世界点。 */
    private static Vec3 manualPoint() {
        // 独立镜头跟踪时，关闭武器跟踪的玩家仍可沿当前观察点手瞄。
        return manualBeforeFollow != null && controllingSeat != null && controllingSeat.isWeaponTrackingEnabled()
                ? manualBeforeFollow : expectedPoint;
    }

    /**
     * HUD 读取本帧座椅观察焦点解析出的控制目标；跟随模式按刻内焦点合成，避免 tick 末角度造成跳动。
     * 自由观察保持世界焦点；临时自由观察保留武器目标，因此圆环可以偏离画面中心。
     * 回正期间缓存的是正常控制目标，独立于平滑后的画面朝向。
     */
    @Nullable
    public static Vec3 getRenderedSeatAimPointWorld() {
        if (controllingSeat == null || activeCamera != null || expectedPoint == null) {
            return null;
        }
        return renderedSeatAimPoint != null ? renderedSeatAimPoint : expectedPoint;
    }

    /**
     * 客户端主线程读取目标标注和接触排序使用的观察意图点。武器补偿不影响候选目标的选择。
     * <p>
     * 仅视角跟踪模式且存在有效锁定目标时，以目标位置叠加当前角偏移解算瞄准点，
     * 并按目标、挂点和座椅锚点的同一插值时刻合成。非跟踪模式保持玩家自己的观察意图，
     * 各控制器分别决定是否跟踪锁定目标。
     * 其余情况读取当前视点自己的观察目标或带偏置的座椅观察焦点。
     *
     * @return 本帧瞄准意图点的世界坐标，单位为米；未乘坐、尚无有效瞄准点或未进入控制来源时为 {@code null}
     */
    @Nullable
    public static Vec3 getRenderedAimIntentPointWorld() {
        return getRenderedSightPointWorld(null);
    }

    /**
     * 客户端主线程计算大圈中心。跟踪时以本帧火控解为微调基准，使用与武器执行一致的座椅挂点。
     * 无解时跟踪锁定点，停止视角跟踪后大圈跟随玩家观察，武器保留锁定微调。
     *
     * @param solution 当前主武器未微调的插值解算点，单位为格，无锁定解或仅查询观察意图时为空
     * @return 大圈的世界位置，未进入控制来源时为空
     */
    @Nullable
    public static Vec3 getRenderedSightPointWorld(@Nullable Vec3 solution) {
        if (controllingSeat == null || expectedPoint == null) return null;
        float partialTick = CLIENT.gameRenderer.getMainCamera().getPartialTickTime();
        if (targetFollowing) {
            Target target = activeTargetLock();
            if (target != null) {
                if (solution != null && tracksPrimaryTarget()) {
                    AimPose mount = seatMount(partialTick);
                    return ViewMath.offsetPoint(mount.rotation(), mount.position(), solution, targetAimOffset);
                }
                return sampledTargetAimPoint(target, partialTick);
            }
        }
        if (activeCamera instanceof CameraSubsystem camera) {
            return camera.sampleViewTarget(partialTick);
        }
        return activeCamera == null ? getRenderedSeatAimPointWorld() : expectedPoint;
    }

    /**
     * 客户端读取当前视点的角度语义，固定炮镜仅在配对机构使用目标微调时进入目标模式。
     *
     * @return 本视点使用目标微调时为真
     */
    public static boolean isTargetModeActive() {
        return activeTargetLock() != null && controllingSeat.isWeaponTrackingEnabled()
                && controllingSeat.usesTargetOffset(activeCamera);
    }

    /** 主线程按当前主武器能力选择切换视点和绘制补偿标记的参考。 */
    private static boolean tracksPrimaryTarget() {
        if (controllingSeat == null) return false;
        var controller = controllingSeat.getActiveMainWeaponController();
        return controllingSeat.isWeaponTrackingEnabled() && controller != null && controller.attr.staticAttribute.isTrackLockedTarget();
    }

    /** HUD 读取无稳轴累计偏差所对应的机构正解点；采样未就绪时不绘制目标圈。 */
    @Nullable
    public static Vec3 getRelativeAimPointWorld() {
        float partial = CLIENT.gameRenderer.getMainCamera().getPartialTickTime();
        AimGeometrySnapshot geometry = fixedSight == null || fixedController == null ? null
                : fixedController.sampleAimGeometry(fixedSight, partial);
        if (aimTarget == null || geometry == null) {
            return null;
        }
        // 累计目标在插值基座中正解，再投影到本帧真实炮镜。
        // 同一帧的实际角只填充稳定轴；无稳轴直接使用操作者累计角。
        return aimTarget.relativePoint(geometry);
    }

    /** 渲染线程读取实际光轴的前方点，供内容分划的空间投影使用。 */
    @Nullable
    public static Vec3 getCameraAimPointWorld(float partialTick) {
        if (activeCamera == null) {
            return null;
        }
        AimPose pose = activeCamera.samplePose(partialTick);
        return pose.position().add(pose.forward().scale(AimMath.AIM_DISTANCE_METERS));
    }

    /**
     * 客户端主线程每 tick 更新活动来源、逻辑观察和完整瞄准目标。<br>
     * 设备自己的转轴在子系统 tick 推进；此处负责读取结果并上报，渲染不进入该更新链。
     *
     * @param event 客户端逻辑刻结束事件
     */
    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        // 世界引用失效时先释放旧座椅输出，避免高优先级信号滞留。
        if (CLIENT.player == null || CLIENT.level == null) {
            clearWorld();
            return;
        }
        SeatSubsystem seat = localSeat();
        int revision = ((IEntityMixin) CLIENT.player).machine_Max$getLockHostRevision();
        // 同一装配体内换座只继承手动视点，锁定目标及偏移属于各自的宿主。
        if (seat != controllingSeat || seat != null && controllingRevision != revision) {
            Vec3 inherited = controllingSeat != null && seat != null && targetAimIdentity == null
                    && controllingSeat.getSubPart().getPart().assembly == seat.getSubPart().getPart().assembly
                    ? currentAimTargetPoint() : null;
            clearWorld();
            controllingSeat = seat;
            controllingRevision = revision;
            if (seat == null) {
                return;
            }
            CameraShakeController.onEnterVehicle();
            enterSeat(inherited);
        }
        if (seat == null) {
            aimDirection = CLIENT.player.getLookAngle();
            return;
        }
        boolean hasLockedTarget = refreshLockedTarget();
        if (targetFollowing && !hasLockedTarget) {
            stopTargetFollow();
        }
        // 候选之外的视点（所属控制器离开活动集合、宿主子零件被移除）退回座椅观察，让失效设备退出输入来源。
        if (activeCamera != null && !seat.hasViewCandidate(activeCamera)) {
            exitCameraMode();
        }
        if (seat.getSubPart().getPart().assembly instanceof VehicleCore vehicle) {
            speedDistanceFactor = .8f * speedDistanceFactor
                    + .2f * (float) (2 * MMMath.sigmoid(.1 * vehicle.getVelocity().length()) - 1);
        }
        // 逻辑更新分三路：座椅推进虚拟观察，可转镜头读取自身转轴，炮镜读取真实挂点。
        // 视角约束先执行，使座椅初始化使用最终的第一／第三人称设置。
        enforcePerspective(seat);
        if (activeCamera == null) {
            boolean following = CLIENT.options.getCameraType().isFirstPerson() || ControlPreference.shouldFollowPose(seat);
            if (!targetFollowing && (following != seatFollowing || seatFirstPerson != CLIENT.options.getCameraType().isFirstPerson())) {
                enterSeat(currentAimTargetPoint());
            }
            if (targetFollowing) updateTargetFollowSeatView();
            else updateSeat(Vec2.ZERO);
            advanceDisplayFollow();
        } else if (activeCamera instanceof CameraSubsystem) {
            if (targetFollowing) updateTargetFollowDeviceView((CameraSubsystem) activeCamera);
            publishDevice();
        } else {
            updateFixed();
        }
        send();
        publishNativeSeatFacing();
    }

    /**
     * 客户端主线程逐采样累计俯仰／偏航输入；每 tick 发送完整目标值。
     * <p>
     * 存在有效锁定目标且处于视角跟踪模式时，鼠标只修正相对目标的角偏移；
     * 非跟踪模式或没有锁定目标时按当前视点正常转向，手瞄机构继续接收鼠标输入。
     *
     * @param right 鼠标向右的原始输入量
     * @param down 鼠标向下的原始输入量
     */
    public static void turnCamera(double right, double down) {
        if (controllingSeat == null || WeaponSelectorOverlay.isOpen()) {
            return;
        }
        // 上游已处理原版灵敏度与反转设置；按当前显示倍率补偿鼠标角增量。
        Vec2 delta = AimMath.mouse(right, down, activeCamera != null || canZoomSeat() ? currentZoom : 1);
        if (refreshLockedTarget() && targetFollowing) {
            // 仅视角跟踪模式下，锁定期间的鼠标增量累计为相对目标的角偏移，随后每 tick 同步完整值。
            float limit = (float) AimMath.MAX_INPUT_LEAD_RAD;
            targetAimOffset = new Vec2(
                    Mth.clamp(targetAimOffset.x + delta.x, -limit, limit),
                    Mth.clamp(targetAimOffset.y + delta.y, -limit, limit));
            return;
        }
        // 鼠标驱动当前观察姿态与手瞄机构。跟踪机构继续使用已累计的目标微调。
        if (activeCamera instanceof SightSubsystem) {
            // 光学参考解释稳定轴输入；主 WC 的物理采样提供无稳轴实际角和正解几何。
            updateFixed();
            if (aimTarget != null) {
                // 光学领先量与圈的屏幕投影使用同一帧参考。tick 末光轴先于可视光轴，
                // 用它限幅会让触限目标跟随每 tick 的角度台阶，圈相对平滑画面反复跳动。
                // partial 的冻结规则与 GameRenderer.renderLevel 中 Camera.setup 的入参一致。
                float partial = CLIENT.getCameraEntity() != null && CLIENT.level.tickRateManager()
                        .isEntityFrozen(CLIENT.getCameraEntity()) ? 1
                        : CLIENT.getTimer().getGameTimeDeltaPartialTick(true);
                // 无稳轴的 60°偏差也相对于这帧实际机构角限幅，避免触限时混入物理采样台阶。
                AimGeometrySnapshot geometry = mode() == AimTargetState.Mode.WORLD || fixedController == null
                        ? null : fixedController.sampleAimGeometry(fixedSight, partial);
                if (mode() == AimTargetState.Mode.WORLD || geometry != null) {
                    aimTarget.applyMouse(fixedSight.samplePose(partial), geometry, delta);
                    expectedPoint = aimTarget.getWorldPoint();
                }
            }
        } else if (activeCamera instanceof CameraSubsystem camera) {
            camera.turnView(delta);
        } else {
            updateSeat(delta);
            publishNativeSeatFacing();
        }
    }

    /** 原版玩家物品只跟随普通座椅观察；设备瞄准与临时自由观察不改玩家本体朝向。 */
    private static void publishNativeSeatFacing() {
        if (controllingSeat == null || activeCamera != null || RawInputHandler.freeCam
                || logicalView == null || CLIENT.player == null) {
            return;
        }
        Vec2 angles = ViewMath.directionAngles(logicalView.pose().forward());
        CLIENT.player.setXRot((float) -Math.toDegrees(angles.x));
        CLIENT.player.setYRot((float) Math.toDegrees(angles.y) + 180);
    }

    /** 座位视角已自行消费鼠标增量，避免原版再叠加一次玩家朝向变化。 */
    public static boolean shouldSuppressVanillaTurn() {
        return controllingSeat != null;
    }

    /**
     * 主线程按键切换当前视点的目标跟踪；停止时保留已累计的目标角偏移。
     * 跟踪型武器使用目标微调，独立镜头下的手瞄武器保留原始手动点。
     */
    public static void toggleTargetFollow() {
        if (controllingSeat == null || CLIENT.screen != null || !refreshLockedTarget()
                || !controllingSeat.usesTargetOffset(activeCamera)) {
            return;
        }
        if (targetFollowing) {
            stopTargetFollow();
            return;
        }
        targetFollowPreviousSeatFollowing = seatFollowing;
        manualBeforeFollow = expectedPoint;
        targetFollowing = true;
        if (activeCamera == null) {
            AimPose mount = seatMount(1);
            Vec3 anchor = seatAimAnchor(mount, 1);
            SEAT_VIEW.setFollowing(true, mount.rotation(), anchor);
            seatFollowing = true;
            updateTargetFollowSeatView();
            displayFollowRotation.reset(desiredThirdPersonRotation(), System.nanoTime());
        }
    }

    /** 主线程结束相机跟踪并恢复进入跟踪前的座椅视角模式，角偏移继续用于武器目标。 */
    private static void stopTargetFollow() {
        if (!targetFollowing) return;
        targetFollowing = false;
        manualBeforeFollow = null;
        if (activeCamera instanceof CameraSubsystem camera) {
            camera.clearTargetTracking();
        } else if (controllingSeat != null && activeCamera == null) {
            AimPose mount = seatMount(1);
            Vec3 anchor = seatAimAnchor(mount, 1);
            SEAT_VIEW.setFollowing(targetFollowPreviousSeatFollowing, mount.rotation(), anchor);
            seatFollowing = targetFollowPreviousSeatFollowing;
            updateSeat(Vec2.ZERO);
            displayFollowRotation.reset(desiredThirdPersonRotation(), System.nanoTime());
        }
    }

    /**
     * 生成锁定目标与累计角偏移对应的世界瞄准点。
     *
     * @param target 当前有效锁定目标
     * @param mount 座椅挂点位姿，偏航／俯仰偏移沿其参考旋转解释
     * @param anchor 逻辑瞄准锚点的世界坐标，单位为米
     * @param partialTick 逻辑刻内的插值比例，渲染帧与目标模型共用同一位置时间轴
     * @return 叠加角偏移后的世界瞄准点，距锚点至少 1 米
     */
    private static Vec3 targetAimPointWithOffset(Target target, AimPose mount, Vec3 anchor, float partialTick) {
        Vec3 targetPoint = target.point(partialTick);
        double distance = Math.max(anchor.distanceTo(targetPoint), 1);
        Vec2 targetAngles = ViewMath.inherit(mount.rotation(), anchor, targetPoint).add(targetAimOffset);
        return ViewMath.follow(mount.rotation(), targetAngles, anchor, distance).focusPoint();
    }

    /**
     * 客户端主线程只跟踪当前玩家正在操作的座椅，不读取自身宿主或上一座椅的目标。
     *
     * @return 本地座椅的有效锁定目标，无锁或正在交接时为空
     */
    @Nullable
    private static Target activeTargetLock() {
        if (controllingSeat == null || controllingSeat != TargetDesignatorHandler.getActiveLockHost()
                || controllingRevision != ((IEntityMixin) CLIENT.player).machine_Max$getLockHostRevision()) return null;
        return controllingSeat.targetLock().target();
    }

    /** 按给定刻内插值比例合成锁定目标与座椅锚点对应的世界瞄准点。 */
    private static Vec3 sampledTargetAimPoint(Target target, float partialTick) {
        AimPose mount = seatMount(partialTick);
        Vec3 anchor = seatAimAnchor(mount, partialTick);
        return targetAimPointWithOffset(target, mount, anchor, partialTick);
    }

    /** 从逻辑观察快照解析第三人称武器目标，统一应用座椅俯仰偏置。 */
    private static Vec3 seatWeaponPoint(ViewMath.Snapshot view, Vec3 anchor) {
        return AimPointResolver.resolveFixedDistance(
                view.pose(), view.focusPoint(), anchor, seatPitchBias());
    }

    /** 按既有相机转速限制追踪锁定目标与累计角偏移对应的世界瞄准点。 */
    private static void updateTargetFollowDeviceView(CameraSubsystem camera) {
        Target target = activeTargetLock();
        if (target == null) return;
        AimPose mount = seatMount(1);
        Vec3 anchor = seatAimAnchor(mount, 1);
        camera.setViewTarget(targetAimPointWithOffset(target, mount, anchor, 1));
    }

    /** 让应用座椅俯仰偏置后的实际瞄准点落在目标上，并据此设置虚拟座椅相机焦点。 */
    private static void updateTargetFollowSeatView() {
        if (controllingSeat == null || activeCamera != null) return;
        Target target = activeTargetLock();
        if (target == null) return;
        AimPose mount = seatMount(1);
        Quaternion reference = mount.rotation();
        Vec3 anchor = seatAimAnchor(mount, 1);
        Vec3 aimPoint = targetAimPointWithOffset(target, mount, anchor, 1);
        Vec3 focus = AimPointResolver.resolveFocusFromAim(reference, aimPoint, anchor, seatPitchBias());
        SEAT_VIEW.setFollowTarget(reference, anchor, focus);
        logicalView = SEAT_VIEW.update(reference, anchor, Vec2.ZERO, seatYawLimit(), seatPitchLimit());
        expectedPoint = seatWeaponPoint(logicalView, anchor);
        aimDirection = logicalView.pose().forward();
    }

    /** 按渲染帧的插值目标计算跟踪视角，武器瞄准状态仍由逻辑 tick 推进。 */
    private static Quaternionf targetFollowDisplayRotation(Quaternion reference, Vec3 anchor, Vec3 pivot,
                                                            float partialTick) {
        Target target = activeTargetLock();
        if (target == null) {
            return SEAT_VIEW.displayRotation(reference, anchor, pivot);
        }
        AimPose mount = seatMount(partialTick);
        Vec3 aimPoint = targetAimPointWithOffset(target, mount, anchor, partialTick);
        Vec3 focus = AimPointResolver.resolveFocusFromAim(reference, aimPoint, anchor, seatPitchBias());
        Vec2 look = ViewMath.inherit(reference, anchor, focus);
        AimAxisLimit pitch = biasedSeatPitchLimit();
        AimAxisLimit yaw = seatYawLimit();
        look = new Vec2((float) pitch.apply(look.x), (float) yaw.apply(look.y));
        return SeatCameraMath.following(SparkMathKt.toQuaternionf(reference).normalize(), look,
                anchor, pivot, Math.max(focus.distanceTo(anchor), 1));
    }

    /** 固定炮镜的稳定配置描述武器目标；第三人称与可转镜头统一发布世界点。 */
    private static AimTargetState.Mode mode() {
        return activeCamera instanceof SightSubsystem sight
                ? AimTargetState.Mode.of(sight.sightAttr.staticAttribute.horizontalStabilized, sight.sightAttr.staticAttribute.verticalStabilized)
                : AimTargetState.Mode.WORLD;
    }

    /**
     * 客户端主线程每刻上报原始世界点与累计角。目标对象只由本端宿主提供。
     */
    private static void send() {
        boolean targetMode = refreshLockedTarget() && controllingSeat.isWeaponTrackingEnabled()
                && controllingSeat.usesTargetOffset(activeCamera);
        if (expectedPoint == null || (activeCamera == null && RawInputHandler.freeCam)
                || (activeCamera instanceof SightSubsystem && aimTarget == null && !targetMode)) {
            return;
        }
        // 座椅和可转镜头始终按世界点联动武器；只有固定炮镜使用累计相对角。
        // 无稳目标从当前主 WC 的实际角初始化，之后只发送累计后的完整值。
        Vec2 relativeAim = targetMode ? targetAimOffset
                : activeCamera instanceof SightSubsystem && aimTarget != null ? aimTarget.getRelativeAim() : Vec2.ZERO;
        int viewPart = activeCamera == null ? -1 : activeCamera.getSubPart().getId();
        int viewIndex = activeCamera == null ? -1 : activeCamera.getSubPart().subsystemIndex(activeCamera);
        String viewName = activeCamera == null ? "seat" : activeCamera.getName();
        Vec3 manual = manualPoint();
        controllingSeat.setAimInputSignal(new AimInputSignal(manual, relativeAim, mode()), viewPart, viewName);
        PacketDistributor.sendToServer(new ViewInputPayload(controllingSeat.getSubPart().getId(),
                controllingSeat.getSubPart().subsystemIndex(controllingSeat),
                viewPart, viewIndex, controllingSeat.getControlGroupSet().getActiveIndex(), manual, relativeAim));
    }

    /**
     * 同步锁定目标身份：身份变化时清除旧目标的手动角偏移。
     *
     * @return 当前是否存在有效锁定目标
     */
    private static boolean refreshLockedTarget() {
        Target target = activeTargetLock();
        TargetIdentity next = target == null ? null : TargetIdentity.of(target);
        if (!Objects.equals(targetAimIdentity, next)
                || !targetFollowing && controllingSeat != null && !controllingSeat.isWeaponTrackingEnabled()) {
            targetAimIdentity = next;
            targetAimOffset = Vec2.ZERO;
        }
        return next != null;
    }

    /**
     * 主线程维护固定炮镜的输入来源，并单独发布实际观察光轴。
     * <p>
     * 配对机构跟踪时使用锁定点和角偏移，手瞄时按固定炮镜的相对瞄准状态处理。
     * 画面始终跟随炮塔实际光轴。
     */
    private static void updateFixed() {
        SightSubsystem sight = (SightSubsystem) activeCamera;
        AimPose actual = sight.samplePose(1);
        // 机构取自该视点在候选里的配对控制器；没有配对时回落到现行主 WC 口径。
        WeaponControllerSubsystem controller = controllingSeat.getViewCandidateController(sight);
        if (controller == null) {
            controller = controllingSeat.getActiveMainWeaponController();
        }
        sight.setAimController(controller);
        if (fixedSight != sight || fixedController != controller) {
            if (fixedSight != null && fixedSight != sight) {
                fixedSight.setAimController(null);
            }
            // 换视点或主 WC 时释放旧视点输出，随后按继承目标反解新机构的相对目标。
            // 只清视点频道：扳机多半还按着，清掉会让本端丢掉按住的事实而服务端照旧开火
            controllingSeat.clearViewSignals();
            aimTarget = null;
            fixedSight = sight;
            fixedController = controller;
        }
        boolean track = controllingSeat.usesTargetOffset(sight);
        if (!track && targetFollowing) stopTargetFollow();
        if (refreshLockedTarget() && track) {
            // 目标模式绕过炮镜的相对轴状态，解锁时从实际光轴接续手动瞄准。
            aimTarget = null;
            expectedPoint = point(actual);
            logicalView = new ViewMath.Snapshot(actual, expectedPoint);
            aimDirection = actual.forward();
            return;
        }
        AimGeometrySnapshot geometry = sight.getAimGeometry();
        if (mode() != AimTargetState.Mode.WORLD && geometry == null) {
            // 物理线程尚未发布当前机构时，画面可用，但不发送错误零位目标。
            if (aimTarget != null) {
                controllingSeat.clearViewSignals();
            }
            aimTarget = null;
            logicalView = new ViewMath.Snapshot(actual, point(actual));
            aimDirection = actual.forward();
            return;
        }
        if (aimTarget == null) {
            Vec3 inherited = expectedPoint != null ? expectedPoint : point(actual);
            aimTarget = AimTargetState.fromWorldTarget(mode(), inherited, geometry);
        }
        if (geometry != null) {
            aimTarget.updateGeometry(geometry);
        }

        // 逻辑目标供输入与 HUD 使用；画面始终来自真实挂点，不能用目标角旋转画面。
        expectedPoint = aimTarget.getWorldPoint();
        logicalView = new ViewMath.Snapshot(actual, expectedPoint);
        aimDirection = actual.forward();
    }

    /** 主线程以可转镜头当前实际观察角生成瞄准点，不采用尚未追到的期望角。 */
    private static void publishDevice() {
        AimPose pose = activeCamera.samplePose(1);
        expectedPoint = point(pose);
        logicalView = new ViewMath.Snapshot(pose, expectedPoint);
        aimDirection = pose.forward();
    }

    private static Vec3 point(AimPose pose) {
        return pose.position().add(pose.forward().scale(AimMath.AIM_DISTANCE_METERS));
    }

    /** 客户端主线程切入座椅观察，按目标反算第三人称焦点并清理固定炮镜来源。 */
    private static void enterSeat(Vec3 inheritedAimPoint) {
        if (controllingSeat == null) {
            return;
        }
        // 第一人称固定跟随座椅；第三人称按玩家覆盖或座椅默认值选择跟随／自由。
        seatFirstPerson = CLIENT.options.getCameraType().isFirstPerson();
        seatFollowing = seatFirstPerson || ControlPreference.shouldFollowPose(controllingSeat);
        AimPose mount = seatMount(1);
        Quaternion reference = mount.rotation();
        Vec3 anchor = seatFirstPerson ? mount.position() : seatAimAnchor(mount, 1);
        Vec3 inheritedFocus = inheritedAimPoint;
        if (inheritedAimPoint != null && !seatFirstPerson) {
            inheritedFocus = AimPointResolver.resolveFocusFromAim(
                    reference, inheritedAimPoint, anchor, seatPitchBias());
        } else if (inheritedAimPoint == null && seatFirstPerson) {
            inheritedFocus = point(mount);
        }
        // 第三人称求出能让偏置后瞄准点仍落在继承目标上的相机焦点。
        SEAT_VIEW.enter(seatFollowing, reference,
                anchor, inheritedFocus,
                seatPitchBias(), !seatFirstPerson);
        if (fixedSight != null) {
            fixedSight.setAimController(null);
        }
        fixedSight = null;
        fixedController = null;
        wasFreeLook = false;
        updateSeat(Vec2.ZERO);
        displayFollowRotation.reset(desiredThirdPersonRotation(), System.nanoTime());
    }

    /**
     * 主线程按座椅挂点更新普通观察或临时自由观察。<br>
     * 临时观察只改变画面；进入时保存控制目标，退出时恢复该目标的指向。
     *
     * @param input 本次鼠标俯仰／偏航增量，弧度，零值也更新乘坐随动
     */
    private static void updateSeat(Vec2 input) {
        AimPose mount = seatMount(1);
        // 逻辑焦点始终使用当前挂点姿态，显示相机的追赶单独在渲染链处理。
        Quaternion reference = mount.rotation();
        Vec3 anchor = seatAimAnchor(mount, 1);
        // 自由观察保留独立状态，不能让临时查看方向变成新的武器指向。
        if (RawInputHandler.freeCam && !wasFreeLook) {
            // 以逻辑瞄准锚点保存当前显示光轴，让自由观察轨道始终绕载具锚点计算。
            Quaternionf displayed = renderPose != null ? SparkMathKt.toQuaternionf(renderPose.rotation())
                    : SEAT_VIEW.displayRotation(reference, anchor, seatPivot(anchor, reference));
            Vector3f forward = displayed.transformUnit(new Vector3f(0, 0, -1));
            Vec3 observed = anchor.add(new Vec3(forward.x, forward.y, forward.z).scale(AimMath.AIM_DISTANCE_METERS));
            FREE_LOOK.enter(false, reference, anchor, observed, 0);
            // 切入以世界地平线为基准的自由观察时，从当前显示姿态过渡，避免滚转突变。
            FREE_LOOK.beginReturn(displayed);
            SEAT_VIEW.cancelReturn();
        } else if (!RawInputHandler.freeCam && wasFreeLook) {
            Quaternionf displayed = renderPose != null
                    ? SparkMathKt.toQuaternionf(renderPose.rotation())
                    : FREE_LOOK.displayRotation(reference, anchor, anchor);
            SEAT_VIEW.beginReturn(displayed);
        }
        wasFreeLook = RawInputHandler.freeCam;
        // 两套观察状态独立，只有普通观察可以更新待发送的武器世界点。
        ThirdPersonViewpoint view = wasFreeLook ? FREE_LOOK : SEAT_VIEW;
        // 此处限位只属于座椅观察范围，与武器的机械行程无关。
        logicalView = view.update(reference, anchor, input, seatYawLimit(), seatPitchLimit());
        if (!wasFreeLook) {
            expectedPoint = seatWeaponPoint(logicalView, anchor);
        }
        aimDirection = logicalView.pose().forward();
    }

    /** 主线程取得切换用的目标点；可转摄像头取尚未追到的期望方向。 */
    @Nullable
    private static Vec3 currentAimTargetPoint() {
        Target lockedTarget = activeTargetLock();
        if (lockedTarget != null && (targetFollowing || tracksPrimaryTarget())) {
            return sampledTargetAimPoint(lockedTarget, 1);
        }
        if (activeCamera instanceof CameraSubsystem camera) {
            Vec3 target = camera.sampleViewTarget(1);
            if (target != null) {
                return target;
            }
        }
        if (expectedPoint != null) {
            return expectedPoint;
        }
        return activeCamera == null ? (wasFreeLook ? FREE_LOOK : SEAT_VIEW).focusPoint()
                : point(activeCamera.samplePose(1));
    }

    /** 主线程推进实际相机朝向追赶；不改写逻辑焦点或武器目标。 */
    private static void advanceDisplayFollow() {
        if (seatFirstPerson || wasFreeLook || targetFollowing || SEAT_VIEW.isReturning() || logicalView == null) {
            return;
        }
        displayFollowRotation.advance(desiredThirdPersonRotation(), System.nanoTime());
    }

    /** 第三人称阻尼只追赶已经限位的显示目标。 */
    private static Quaternionf desiredThirdPersonRotation() {
        AimPose mount = seatMount(1);
        Quaternion reference = mount.rotation();
        Vec3 anchor = seatAimAnchor(mount, 1);
        return SEAT_VIEW.displayRotation(reference, anchor, seatPivot(anchor, reference));
    }

    private static AimPose seatMount(float partialTick) {
        var subPart = controllingSeat.getSubPart();
        var animated = subPart.getAnimatedLocatorWorldTransform(controllingSeat.attr.locator, partialTick);
        if (animated == null) {
            var mount = subPart.getLerpedLocatorWorldTransform(controllingSeat.attr.locator, partialTick);
            return new AimPose(SparkMathKt.toVec3(mount.getTranslation()), mount.getRotation());
        }
        if (!controllingSeat.attr.staticAttribute.views.followSeatAnimationRotation()) {
            var rest = subPart.getLerpedLocatorWorldTransform(controllingSeat.attr.locator, partialTick);
            return new AimPose(SparkMathKt.toVec3(animated.getTranslation()), rest.getRotation());
        }
        return new AimPose(SparkMathKt.toVec3(animated.getTranslation()), animated.getRotation());
    }

    private static float seatPitchBias() {
        return seatFirstPerson ? 0 : (float) Math.toRadians(
                controllingSeat.attr.staticAttribute.views.thirdPersonPitchBias());
    }

    /** 座椅观察的俯仰行程，配置单位为度，返回弧度。 */
    private static AimAxisLimit seatPitchLimit() {
        var views = controllingSeat.attr.staticAttribute.views;
        return new AimAxisLimit(false, Math.toRadians(views.minPitch()), Math.toRadians(views.maxPitch()));
    }

    /** 座椅观察的偏航行程，{@code yaw_limit >= 360} 视为连续旋转。 */
    private static AimAxisLimit seatYawLimit() {
        float yaw = controllingSeat.attr.staticAttribute.views.yawLimit();
        return yaw >= 360 ? AimAxisLimit.CONTINUOUS
                : new AimAxisLimit(false, Math.toRadians(-yaw / 2), Math.toRadians(yaw / 2));
    }

    /** 第三人称相机观察俯仰行程：在武器有效俯仰限位上扣除座椅偏置。 */
    private static AimAxisLimit biasedSeatPitchLimit() {
        AimAxisLimit pitch = seatPitchLimit();
        float bias = seatPitchBias();
        return new AimAxisLimit(false, pitch.min() - bias, pitch.max() - bias);
    }

    private static Vec3 seatAimAnchor(AimPose mount, float partialTick) {
        var settings = controllingSeat.attr.staticAttribute.views;
        if (CLIENT.options.getCameraType().isFirstPerson()) {
            return seatEyePosition(mount, settings.firstPersonOffset());
        }
        if (settings.focusOnCenter()
                && controllingSeat.getSubPart().getPart().assembly instanceof VehicleCore vehicle) {
            return vehicle.getOldPosition().scale(1 - partialTick).add(vehicle.getPosition().scale(partialTick));
        }
        return seatEyePosition(mount, Vec3.ZERO);
    }

    private static Vec3 seatEyePosition(AimPose mount, Vec3 offset) {
        Vector3f eye = new Vector3f((float) offset.x, 1.1f + (float) offset.y, (float) offset.z);
        SparkMathKt.toQuaternionf(mount.rotation()).transform(eye);
        return mount.position().add(eye.x, eye.y, eye.z);
    }

    /** 相机轨道锚点：逻辑瞄准锚点加上按座椅参考旋转的第三人称偏移。 */
    private static Vec3 seatPivot(Vec3 anchor, Quaternion reference) {
        if (CLIENT.options.getCameraType().isFirstPerson()) {
            return anchor;
        }
        Vec3 offset = controllingSeat.attr.staticAttribute.views.thirdPersonOffset();
        Vector3f localOffset = new Vector3f((float) offset.x, (float) offset.y, (float) offset.z);
        SparkMathKt.toQuaternionf(reference).transform(localOffset);
        return anchor.add(localOffset.x, localOffset.y, localOffset.z);
    }

    /** 沿指定观察方向后退并处理碰撞；渲染传入平滑方向，使轨道和朝向一起回正。 */
    private static Vec3 seatOrigin(AimPose mount, Vec3 pivot, Vec3 forward) {
        var settings = controllingSeat.attr.staticAttribute.views;
        // 第三人称沿指定视线后退，前置视角反转距离，观察目标本身保持独立。
        double distance = (settings.distanceScale() + .4 * speedDistanceFactor)
                * (controllingSeat.getSubPart().getPart().assembly instanceof VehicleCore vehicle ? vehicle.cameraDistance : 4);
        if (CLIENT.options.getCameraType() == CameraType.THIRD_PERSON_FRONT) {
            distance = -distance;
        }
        Vec3 normal = clipCameraPath(pivot, ViewMath.orbitPosition(pivot, forward, distance));
        if (nearSeatBlend == 0) {
            return normal;
        }
        // 近位独立于 focus_on_center；从眼位检查抬升，再检查从常规镜头移过去的路径。
        Vec3 eye = seatEyePosition(mount, Vec3.ZERO);
        Vec3 nearPivot = seatPivot(eye, mount.rotation());
        Vec3 near = clipCameraPath(eye, ViewMath.orbitPosition(nearPivot, forward, NEAR_SEAT_DISTANCE));
        return clipCameraPath(normal, normal.lerp(near, nearSeatBlend));
    }

    private static Vec3 clipCameraPath(Vec3 start, Vec3 destination) {
        Vec3 displacement = destination.subtract(start);
        double distance = displacement.length();
        if (distance <= 1e-6) {
            return destination;
        }
        // 用相机小包围盒的八个角探测遮挡，距离缩短只影响显示位置。
        double fraction = 1;
        for (int i = 0; i < 8; i++) {
            Vec3 corner = new Vec3((i & 1) == 0 ? -.1 : .1, (i & 2) == 0 ? -.1 : .1, (i & 4) == 0 ? -.1 : .1);
            Vec3 from = start.add(corner);
            RayHit hit = PlatformRayHit.clipTerrain(CLIENT.level, CLIENT.player, from, destination.add(corner),
                    ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, false);
            if (hit != null) {
                // 留一点余量，避免下一段裁剪从方块表面起步时被截在原地。
                fraction = Math.min(fraction, Math.max(0, hit.point().distanceTo(from) - .001) / distance);
            }
        }
        return start.add(displacement.scale(fraction));
    }

    /** 主线程执行设备第一人称和座椅允许视角的限制。 */
    private static void enforcePerspective(SeatSubsystem seat) {
        if (activeCamera != null) {
            if (!CLIENT.options.getCameraType().isFirstPerson()) {
                setPerspective(CameraType.FIRST_PERSON);
            }
            return;
        }
        for (int i = 0; i < 3; i++) {
            CameraType type = CLIENT.options.getCameraType();
            if (type.isFirstPerson() ? seat.attr.staticAttribute.views.enableFirstPerson()
                    : seat.attr.staticAttribute.views.enableThirdPerson()) {
                break;
            }
            setPerspective(type.cycle());
        }
    }

    /** 主线程切换原版视角，并同步刷新后处理与场景可见性。 */
    private static void setPerspective(CameraType type) {
        if (CLIENT.options.getCameraType() == type) {
            return;
        }
        CLIENT.options.setCameraType(type);
        CLIENT.gameRenderer.checkEntityPostEffect(type.isFirstPerson() ? CLIENT.getCameraEntity() : null);
        CLIENT.levelRenderer.needsUpdate();
    }

    /** 主线程按发现顺序切换设备，继承当前期望目标。 */
    public static void switchCamera(int direction) {
        if (controllingSeat == null) {
            return;
        }
        // 切换时按候选顺序循环；仅允许启用循环切换的设备进入列表。
        List<AbstractViewpointSubsystem> devices = controllingSeat.getViewCandidates().stream()
                .map(candidate -> candidate.viewpoint())
                .filter(c -> c.attr.staticAttribute.allowCycle).toList();
        if (devices.isEmpty()) {
            return;
        }
        // 越过设备列表边界即回到座椅，切出炮镜前先保留其最新世界目标。
        int index = activeCamera == null || direction == 0 ? 0 : devices.indexOf(activeCamera) + Integer.signum(direction);
        if (index < 0 || index >= devices.size()) {
            exitCameraMode();
            return;
        }
        if (activeCamera == null) {
            seatCameraType = CLIENT.options.getCameraType();
        }
        enterViewpoint(devices.get(index));
    }

    /**
     * 主线程：按当前控制组切换武器炮镜。<br>
     * 已在目标炮镜中时退出，并按座位允许的视角优先恢复第三人称；在座椅或其它设备视点中时
     * 切到当前控制组主武器优先、副武器其次找到的第一台武器视点，没有可用视点时不产生操作。
     * 这条路径不依赖也不修改 F5 的循环列表。
     */
    public static void toggleWeaponSight() {
        if (controllingSeat == null
                || controllingSeat.getControlGroupSet().getEffectiveControlMode() != ControlMode.GROUND) {
            return;
        }
        AbstractControllableSubsystem.ViewCandidate candidate = controllingSeat.findActiveWeaponViewpoint();
        AbstractViewpointSubsystem target = candidate == null ? null : candidate.viewpoint();
        if (activeCamera != null && activeCamera == target) {
            seatCameraType = preferredSeatCameraType(controllingSeat);
            exitCameraMode();
            return;
        }
        if (target == null) {
            return;
        }
        seatCameraType = preferredSeatCameraType(controllingSeat);
        enterViewpoint(target);
    }

    /** 主线程：座位允许时优先恢复第三人称，否则恢复第一人称。 */
    private static CameraType preferredSeatCameraType(SeatSubsystem seat) {
        return seat.attr.staticAttribute.views.enableThirdPerson()
                ? CameraType.THIRD_PERSON_BACK : CameraType.FIRST_PERSON;
    }

    /** 主线程切入指定实体视点，继承当前期望目标并重置新设备的显示状态。 */
    private static void enterViewpoint(AbstractViewpointSubsystem viewpoint) {
        if (activeCamera instanceof SightSubsystem) {
            updateFixed();
        }
        // 所有视点都继承期望目标；可转摄像头保留尚未追到的观察目标。
        Vec3 inheritedAimPoint = currentAimTargetPoint();
        activeCamera = viewpoint;
        controllingSeat.setActiveCamera(activeCamera);
        if (activeCamera instanceof CameraSubsystem camera) {
            camera.enterView(inheritedAimPoint);
            if (fixedSight != null) {
                fixedSight.setAimController(null);
            }
            fixedSight = null;
            fixedController = null;
            publishDevice();
        } else {
            updateFixed();
        }
        // 倍率与平滑计时属于设备显示状态，切换时使用新设备的基础倍率。
        resetNearSeatView();
        resetZoom(activeCamera.attr.staticAttribute.baseZoom);
        send();
    }

    /** 客户端主线程退出实体视点，恢复原版视角并将设备目标映射为座椅观察状态。 */
    public static void exitCameraMode() {
        if (activeCamera == null) {
            return;
        }
        if (activeCamera instanceof SightSubsystem) {
            updateFixed();
        }
        Vec3 inheritedAimPoint = currentAimTargetPoint();
        // 先解除实体设备来源，再恢复切入前的原版视角和座椅观察状态。
        activeCamera = null;
        if (seatCameraType != null) {
            setPerspective(seatCameraType);
        }
        if (controllingSeat != null) {
            controllingSeat.setActiveCamera(null);
        }
        resetZoom(1);
        enterSeat(inheritedAimPoint);
    }

    /** 主线程离座或换世界时释放信号及客户端引用，防止目标留在高优先级频道。 */
    private static void clearWorld() {
        // 输出释放必须先于引用清空，否则失去旧座椅后无法撤销其频道占用。
        if (controllingSeat != null) {
            controllingSeat.clearInputSignals();
            controllingSeat.setActiveCamera(null);
        }
        if (fixedSight != null) {
            fixedSight.setAimController(null);
        }
        controllingSeat = null;
        activeCamera = null;
        lookBeforeRecoil = null;
        aimTarget = null;
        targetAimIdentity = null;
        manualBeforeFollow = null;
        targetAimOffset = Vec2.ZERO;
        targetFollowing = false;
        targetFollowPreviousSeatFollowing = false;
        fixedSight = null;
        fixedController = null;
        logicalView = null;
        renderPose = null;
        renderedSeatAimPoint = null;
        SEAT_VIEW.cancelReturn();
        FREE_LOOK.cancelReturn();
        expectedPoint = null;
        resetZoom(1);
        resetNearSeatView();
        speedDistanceFactor = 0;
        wasFreeLook = false;
        CameraShakeController.onLeaveVehicle();
    }

    /**
     * 客户端主线程读取手瞄与锁定排序所用的主相机方向，避免把显示偏角反馈给武器。
     *
     * @return 叠加武器后坐前的世界单位方向
     */
    public static Vec3 getLookBeforeRecoil() {
        return lookBeforeRecoil != null ? lookBeforeRecoil : new Vec3(CLIENT.gameRenderer.getMainCamera().getLookVector());
    }

    /**
     * 客户端主线程在机位确定后叠加本地宿主控制的各站后坐，按轴缩放并旋转一次。
     * 松开扳机后各站独立回正。仅记录本帧取瞄光轴，不修改轨道或玩家角度。
     *
     * @param event 本次相机定位事件，包含接管机位的武器宿主
     * @return 应用于主相机的绝对显示角（度），无偏转或非本地操作视角时为空
     */
    @Nullable
    public static SeatCameraMath.Angles recoilAngles(ComputeCameraPosEvent event) {
        var camera = event.getCamera();
        if (camera != CLIENT.gameRenderer.getMainCamera()) return null;
        lookBeforeRecoil = null;
        var host = event.getRecoilHost();
        var player = CLIENT.player;
        if (host == null || player == null || camera.getEntity() != player || player.isSpectator()
                || player.isSleeping() || CLIENT.options.getCameraType() == CameraType.THIRD_PERSON_FRONT
                || !host.isWeaponControlAuthorized(player)) return null;
        float horizontal = MMClientConfig.getRecoilCameraFollowHorizontal();
        float vertical = MMClientConfig.getRecoilCameraFollowVertical();
        if (horizontal == 0 && vertical == 0) return null;
        var source = host.asSubsystem();
        float partialTick = (float) event.getPartialTick();
        float right = 0, up = 0;
        for (var station : host.getActiveWeaponControllers()) {
            Vec2 recoil = station.getInterpolatedRecoil(source, partialTick);
            right += recoil.x;
            up += recoil.y;
        }
        if (right == 0 && up == 0) return null;
        Quaternionf base = camera.rotation();
        Quaternionf displayed = SeatCameraMath.withRecoil(base, new Vec2(right, up), horizontal, vertical);
        if (displayed == base) return null;
        lookBeforeRecoil = new Vec3(camera.getLookVector());
        return SeatCameraMath.eventAngles(displayed);
    }

    /**
     * 客户端主线程应用本帧已采样的显示位置，显示位置抖动不写回逻辑目标。
     *
     * @param event 原版定位后、第三人称后退前的相机状态
     */
    @SubscribeEvent
    public static void updateCameraPos(ComputeCameraPosEvent event) {
        Vec3 shake = isOnBoard() ? Vec3.ZERO : CameraShakeController.getPositionOffset()
                .scale(CameraShakeController.getPositionShakeFactor());
        if (controllingSeat == null || renderPose == null) {
            event.setCameraPos(event.getCameraPos().add(shake));
            return;
        }
        // Camera.setup 先触发旋转事件，再设置位置并触发本事件；两处共用旋转事件采样的位姿。
        // 此处重新采样会让位置与朝向分别读取物理线程发布的不同状态。
        // 实体炮镜保持挂点位置；座椅位置抖动仅叠加到本次显示结果。
        Vec3 position = renderPose.position();
        if (activeCamera == null) {
            position = position.add(shake);
            if (!wasFreeLook && !SEAT_VIEW.isReturning()) event.setRecoilHost(controllingSeat);
        }
        event.setCameraPos(position);
    }

    /** 自定义轨道已把配置距离写入 renderPose.position；阻止原版再叠加一次后退距离。 */
    @SubscribeEvent
    public static void updateCameraDistance(CalculateDetachedCameraDistanceEvent event) {
        if (controllingSeat != null) {
            event.setDistance(0);
        }
    }

    /** 渲染阶段按刻内比例采样本帧位姿并应用旋转；步行时使用原版基础旋转。 */
    @SubscribeEvent(priority = EventPriority.LOW)
    public static void updateCameraRot(ViewportEvent.ComputeCameraAngles event) {
        if (CLIENT.level == null) {
            return;
        }
        CameraShakeController.tick((int) CLIENT.level.getGameTime(), (float) event.getPartialTick());
        boolean firstPerson = CLIENT.options.getCameraType().isFirstPerson();
        Vec3 shake = isOnBoard() ? Vec3.ZERO : CameraShakeController.getRotationOffset();
        float scale = activeCamera != null ? CameraShakeController.CAMERA_MODE_ROTATION_SCALE
                : firstPerson ? CameraShakeController.FIRST_PERSON_ROTATION_SCALE
                : CameraShakeController.THIRD_PERSON_ROTATION_SCALE;
        // Camera.setup 中旋转事件早于位置事件，必须在这里生成本帧位姿。
        // 挂点的位置与四元数旋转由 samplePose／seatMount 按 partial 插值；
        // 可转摄像头按本帧挂点与世界目标求方向，并使用刻内时间限制可达转角。
        if (controllingSeat != null && logicalView != null) {
            float partial = (float) event.getPartialTick();
            if (activeCamera != null) {
                Target followed = targetFollowing ? activeTargetLock() : null;
                if (activeCamera instanceof CameraSubsystem camera && followed != null) {
                    renderPose = camera.samplePose(partial, sampledTargetAimPoint(followed, partial));
                } else {
                    renderPose = activeCamera.samplePose(partial);
                }
                renderedSeatAimPoint = null;
            } else {
                AimPose mount = seatMount(partial);
                ThirdPersonViewpoint view = wasFreeLook ? FREE_LOOK : SEAT_VIEW;
                Quaternion reference = mount.rotation();
                Vec3 aimAnchor = seatAimAnchor(mount, partial);
                Vec3 trackAnchor = seatPivot(aimAnchor, reference);
                Quaternionf displayed;
                if (targetFollowing && !wasFreeLook && !view.isReturning()) {
                    displayed = targetFollowDisplayRotation(reference, aimAnchor, trackAnchor, partial);
                } else if (!firstPerson && !wasFreeLook && !view.isReturning()) {
                    displayed = displayFollowRotation.sample(partial);
                } else {
                    Quaternionf desired = view.displayRotation(reference, aimAnchor, wasFreeLook ? aimAnchor : trackAnchor);
                    long now = System.nanoTime();
                    displayed = view.sampleDisplayRotation(desired, now);
                    if (!firstPerson && !wasFreeLook && !view.isReturning()) {
                        displayFollowRotation.reset(desiredThirdPersonRotation(), now);
                    }
                }
                Vec3 cameraPosition = aimAnchor;
                updateNearSeatBlend();
                if (!firstPerson) {
                    Vector3f forward = displayed.transform(new Vector3f(0, 0, -1));
                    cameraPosition = seatOrigin(mount, trackAnchor, new Vec3(forward.x, forward.y, forward.z));
                }
                if (wasFreeLook) {
                    renderedSeatAimPoint = expectedPoint;
                } else if (targetFollowing) {
                    Target target = activeTargetLock();
                    renderedSeatAimPoint = target != null
                            ? targetAimPointWithOffset(target, mount, aimAnchor, partial) : expectedPoint;
                } else {
                    ViewMath.Snapshot focus = view.sample(reference, aimAnchor);
                    renderedSeatAimPoint = seatWeaponPoint(focus, aimAnchor);
                }
                renderPose = new AimPose(cameraPosition, SparkMathKt.toBQuaternion(displayed));
                // 抖动只影响最终画面；轨道与瞄准不追赶抖动，也不在欧拉角换支时改变抖动轴。
                var angles = SeatCameraMath.eventAngles(SeatCameraMath.withShake(displayed, shake.scale(scale)));
                event.setPitch(angles.pitch());
                event.setYaw(angles.yaw());
                event.setRoll(angles.roll());
                return;
            }
            // 在渲染边界转换为原版角度符号，欧拉角仅用于事件输出。
            Quaternionf rotation = SparkMathKt.toQuaternionf(renderPose.rotation());
            Vector3f euler = rotation.getEulerAnglesYXZ(new Vector3f());
            event.setPitch((float) -Math.toDegrees(euler.x));
            event.setYaw(180 - (float) Math.toDegrees(euler.y));
            event.setRoll((float) -Math.toDegrees(euler.z));
        } else {
            renderPose = null;
            renderedSeatAimPoint = null;
        }
        // 原版与设备视点在当前俯仰、偏航、滚转上分别叠加缩放后的抖动。
        event.setPitch(event.getPitch() + (float) shake.x * scale);
        event.setYaw(event.getYaw() + (float) shake.y * scale);
        event.setRoll(event.getRoll() + (float) shake.z * scale);
    }

    /** 在 Spark-Core 的默认优先级震屏监听器前清掉通用震动，只影响载具乘员。 */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void suppressMountedCameraShake(ViewportEvent.ComputeCameraAngles event) {
        if (isOnBoard()) {
            SparkVisualEffects.getCAMERA_SHAKE().clear();
        }
    }

    /** 渲染阶段按经过秒数平滑显示变焦，输入只读取当前倍率。 */
    @SubscribeEvent
    public static void updateCameraScale(ViewportEvent.ComputeFov event) {
        if (activeCamera == null) {
            if (!canZoomSeat()) {
                resetZoom(1);
                return;
            }
            // 普通变焦只影响世界画面，保留玩家设置及原版动态 FOV 作为基准。
            if (event.usedConfiguredFov() && (targetZoom != 1 || currentZoom != 1)) {
                advanceZoom();
                if (Math.abs(targetZoom - currentZoom) < .001f) {
                    currentZoom = targetZoom;
                }
                event.setFOV(SeatCameraMath.observationFov(event.getFOV(), currentZoom));
            }
            return;
        }
        advanceZoom();
        event.setFOV(AbstractViewpointSubsystemStaticAttr.REFERENCE_FOV / currentZoom);
    }

    private static void advanceZoom() {
        // 使用实际经过秒数做指数平滑，避免不同渲染帧率改变变焦过渡速度。
        long now = System.nanoTime();
        if (lastZoomNanos != 0) {
            currentZoom += (targetZoom - currentZoom) * cameraTransitionWeight(now - lastZoomNanos);
        }
        lastZoomNanos = now;
    }

    private static void updateNearSeatBlend() {
        if (CLIENT.options.getCameraType() != CameraType.THIRD_PERSON_BACK || !canUseSeatObservation()) {
            resetNearSeatView();
            return;
        }
        float target = nearSeatView ? 1 : 0;
        if (nearSeatBlend == target) {
            return;
        }
        long now = System.nanoTime();
        nearSeatBlend += (target - nearSeatBlend) * cameraTransitionWeight(now - lastNearSeatNanos);
        if (Math.abs(nearSeatBlend - target) < .001f) {
            nearSeatBlend = target;
        }
        lastNearSeatNanos = now;
    }

    private static float cameraTransitionWeight(long elapsedNanos) {
        return (float) (1 - Math.exp(-10 * Math.min(elapsedNanos / 1e9, .5)));
    }

    private static void resetNearSeatView() {
        nearSeatView = false;
        nearSeatBlend = 0;
        lastNearSeatNanos = 0;
    }

    private static void resetZoom(float zoom) {
        targetZoom = currentZoom = zoom;
        lastZoomNanos = 0;
    }

    private static boolean canZoomSeat() {
        return CLIENT.options.getCameraType().isFirstPerson() && canUseSeatObservation();
    }

    private static boolean canUseSeatObservation() {
        return controllingSeat != null && controllingSeat == localSeat() && controllingSeat.disableVanillaActions;
    }

    /** 普通座位第一人称切换倍率、后置第三人称切换近位；实体设备仍切换自己的倍率。 */
    public static void toggleZoom() {
        if (activeCamera == null) {
            if (!canUseSeatObservation() || CLIENT.screen != null || !CLIENT.mouseHandler.isMouseGrabbed()) {
                return;
            }
            var type = CLIENT.options.getCameraType();
            if (type == CameraType.THIRD_PERSON_BACK) {
                nearSeatView = !nearSeatView;
                lastNearSeatNanos = System.nanoTime();
            } else if (type.isFirstPerson()) {
                targetZoom = targetZoom == 1 ? SEAT_OBSERVATION_ZOOM : 1;
                if (currentZoom == 1) {
                    lastZoomNanos = System.nanoTime();
                }
            }
            return;
        }
        var attr = activeCamera.attr.staticAttribute;
        targetZoom = targetZoom <= attr.baseZoom + .2f ? attr.maxZoom : attr.baseZoom;
    }

    /** 主线程按倍率增量调整变焦，并限制在设备允许范围内。 */
    public static void adjustZoom(float delta) {
        if (activeCamera != null) {
            targetZoom = Math.clamp(targetZoom + delta,
                    activeCamera.attr.staticAttribute.baseZoom, activeCamera.attr.staticAttribute.maxZoom);
        }
    }

    /** 临时自由观察沿用较低的鼠标灵敏度。 */
    @SubscribeEvent
    public static void modifySensitivity(CalculatePlayerTurnEvent event) {
        if (RawInputHandler.freeCam) {
            event.setMouseSensitivity(event.getMouseSensitivity() * .5);
        }
    }

    /** 渲染阶段按座椅权限隐藏手部；允许显示时应用与观察方向对应的摆动。 */
    @SubscribeEvent
    public static void onRenderArm(RenderHandEvent event) {
        if (controllingSeat == null || CLIENT.player == null) {
            return;
        }
        if (!controllingSeat.attr.isAllowUseItems() || isCameraMode()) {
            event.setCanceled(true);
        }
        PoseStack stack = event.getPoseStack();
        float bob = Mth.lerp(event.getPartialTick(), CLIENT.player.yBobO, CLIENT.player.yBob);
        stack.mulPose(Axis.YP.rotationDegrees((CLIENT.player.getViewYRot(event.getPartialTick()) - bob) * -.1f));
    }
}
