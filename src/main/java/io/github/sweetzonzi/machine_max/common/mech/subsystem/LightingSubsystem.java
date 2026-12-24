package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.LightingSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LightAnimation;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LightingSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetLighting;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.visual.VisualEffectHelper;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.awt.Color;
import java.util.List;

public class LightingSubsystem extends BasicSubsystem {
    public final LightingSubsystemAttr attr;
    /** 客户端灯光动画时间线；服务端不启动也不读取，始终为熄灭快照。 */
    private final LightAnimationState animationState = new LightAnimationState();
    /**
     * 最近一次客户端 tick 采样的亮度系数，供 MoLang 表现读数从任意求值线程无锁读取。
     * 渲染链每帧按 partialTick 直接采样时间线，不读取这份 tick 快照。
     */
    private volatile float presentationBrightness;

    public LightingSubsystem(ISubsystemHost owner, String name, LightingSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
    }

    @Override
    public List<String> getAcceptedChannels() {
        return List.of("toggle_light");
    }

    @Override
    public List<SignalPin<?>> getSignalPins() {
        return List.of(SignalPins.POWER);
    }

    @Override
    public SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
        SignalResult result = super.onSignalUpdated(channelName, pin, sender);
        if ("toggle_light".equals(channelName) && pin == SignalPins.POWER) {
            Boolean power = getSignalValueFrom(channelName, SignalPins.POWER, sender);
            if (power != null) {
                setActive(power);
            }
            return SignalResult.CONSUME;
        }
        return result;
    }

    /**
     * 主线程业务 tick：客户端把动画时间线与同步到的开关、摧毁及宿主工作资格对齐。
     *
     * @see #syncClientAnimation(long)
     */
    @Override
    public void onTick() {
        super.onTick();
        if (getLevel().isClientSide()) {
            syncClientAnimation(getLevel().getGameTime());
        }
    }

    /**
     * 客户端收到点亮同步：从当前游戏时刻开始新一段发光年龄，周期波形因此从相位零点起步。
     */
    @Override
    public void onActive() {
        super.onActive();
        if (getLevel().isClientSide()) {
            long gameTime = getLevel().getGameTime();
            animationState.start(gameTime);
            publishPresentationBrightness(gameTime);
        }
    }

    /**
     * 客户端收到关闭同步：按型号配置冻结当前亮度并开启淡出尾段；无淡出配置时立即熄灭。
     */
    @Override
    public void onDisabled() {
        super.onDisabled();
        if (getLevel().isClientSide()) {
            long gameTime = getLevel().getGameTime();
            animationState.stop(gameTime, getAnimation());
            publishPresentationBrightness(gameTime);
        }
    }

    /**
     * 摧毁边沿硬切灯光：清空点亮与淡出状态，不保留尾光。
     */
    @Override
    public void onDestroyed() {
        super.onDestroyed();
        if (getLevel().isClientSide()) {
            resetClientAnimation();
        }
    }

    @Override
    public void onAttach() {
        super.onAttach();
        if (getLevel().isClientSide()) {
            VisualEffectHelper.lightingSubsystems.add(this);
            // 附着时同步值可能已经落地：已点亮则从此刻起算，未点亮则保持熄灭。
            resetClientAnimation();
            syncClientAnimation(getLevel().getGameTime());
        }
    }

    @Override
    public void onDetach() {
        if (getLevel().isClientSide()) {
            resetClientAnimation();
        }
        super.onDetach();
        VisualEffectHelper.lightingSubsystems.remove(this);
    }

    /**
     * 取本灯当前对目标获取照明模型可见的只读快照。
     *
     * <p>只使用双端可读的权威状态：宿主装配体已登记、灯光子系统激活且未摧毁、宿主子零件未移除、
     * 零件允许子系统工作、定位器存在、范围与强度为正。位姿取绑定定位器在当前刚体状态上的世界变换，
     * 不读取客户端点亮时间线、闪烁相位、淡出进度、光晕、星芒或骨骼动画摆幅。普通光照渲染不经过本方法。</p>
     *
     * @return 激活灯具快照；任一权威条件不成立、定位器缺失或位姿非有限时返回 {@code null}
     */
    @Nullable
    public TargetLighting.Lamp snapshotLamp() {
        if (!isActive() || isDestroyed()) return null;
        SubPart subPart = getSubPart();
        if (subPart == null || subPart.isRemoved() || subPart.isDestroyed()) return null;
        if (!(subPart.getPart().assembly instanceof VehicleCore vehicle)
                || !ObjectManager.isVehicleRegistered(vehicle)) {
            return null;
        }
        LightingSubsystemStaticAttr lighting = attr.staticAttribute;
        if (!(lighting.getRange() > 0.0f) || !(lighting.getIntensity() > 0.0f)) return null;
        String locator = attr.getLightLocator();
        if (locator == null || locator.isEmpty() || !subPart.hasLocator(locator)) return null;
        Transform pose = subPart.getLerpedLocatorWorldTransform(locator, 1.0f);
        if (pose == null) return null;
        Vector3f origin = pose.getTranslation();
        if (!finite(origin)) return null;
        Vector3f axis = pose.getRotation().toRotationMatrix()
                .mult(new Vector3f(0.0f, 0.0f, -1.0f), new Vector3f());
        if (!finite(axis)) return null;
        double lengthSquared = axis.lengthSquared();
        if (!(lengthSquared > 1.0e-12) || !Double.isFinite(lengthSquared)) return null;
        axis = axis.normalize();
        Color color = lighting.getColor();
        return new TargetLighting.Lamp(
                lighting.getLightType() == LightingSubsystemStaticAttr.LightType.BEAM,
                new Vec3(origin.x, origin.y, origin.z),
                new Vec3(axis.x, axis.y, axis.z),
                lighting.getRange(),
                lighting.getIntensity(),
                color.getRed(),
                color.getGreen(),
                color.getBlue(),
                lighting.getBeamAngle(),
                lighting.getNearRadius()
        );
    }

    private static boolean finite(Vector3f vector) {
        return Float.isFinite(vector.x) && Float.isFinite(vector.y) && Float.isFinite(vector.z);
    }

    /**
     * 公开当前灯光亮度系数，供 MoLang {@code local.subsystem_value} 驱动灯罩发光层。
     *
     * <p>数值是客户端按游戏时钟采样的包络倍率，落在 {@code [0, 1]}，与乘进光照强度的系数同口径；
     * 关灯与摧毁后是合法的零读数，服务端没有视觉样本。未知字段交回父类。</p>
     *
     * @param field 表现字段名，本类型认识 {@code brightness}
     * @return 客户端亮度系数；服务端、未知字段或缺样本时返回 {@link Double#NaN}
     */
    @Override
    protected double readPresentationValue(String field) {
        if (!"brightness".equals(field)) return super.readPresentationValue(field);
        Level level = getLevel();
        if (level == null || !level.isClientSide()) return Double.NaN;
        return presentationBrightness;
    }

    /**
     * 判断本客户端帧是否仍需为此灯提交光照：正常点亮（含波形的瞬时暗点）或淡出尚未清理时。
     *
     * <p>宿主是否在工作、定位器是否存在以及本帧的具体亮度由采样方另行判定；这里只反映同步开关
     * 对应的动画阶段。</p>
     *
     * @return 时间线处于点亮或淡出阶段时返回 true
     */
    public boolean hasLightOutput() {
        return animationState.isActive() || animationState.isFading();
    }

    /**
     * 渲染线程：按本帧游戏时钟与插值系数采样当前亮度倍率。
     *
     * @param level       当前客户端关卡，仅用于读取游戏时间与校验端别
     * @param partialTick 与渲染同节拍的帧插值系数
     * @return {@code [0, 1]} 内的亮度倍率；非客户端、熄灭或尾光已归零时返回 {@code 0}
     */
    public float sampleAnimatedBrightness(Level level, float partialTick) {
        if (level == null || !level.isClientSide()) return 0.0f;
        return animationState.sample(level.getGameTime(), partialTick, getAnimation());
    }

    /**
     * 取本型号的发光包络配置。
     *
     * @return 静态属性里的动画配置，整块缺省时为常亮缺省值
     */
    private LightAnimation getAnimation() {
        return attr.getStaticAttribute().getAnimation();
    }

    /**
     * 把客户端时间线与当前权威同步状态对齐。
     *
     * <p>已请求点亮但时间线尚未启动时以此刻为点亮起点，覆盖接入/恢复与漏过点亮回调的情形；
     * 已关闭请求而时间线仍点亮时走正常冻结；摧毁、宿主摧毁或宿主不允许工作直接硬切；其余情况
     * 清掉已经到期的淡出尾段。每次同步后刷新 MoLang 的 tick 快照。</p>
     *
     * @param gameTime 当前客户端关卡游戏时间
     */
    private void syncClientAnimation(long gameTime) {
        LightAnimation animation = getAnimation();
        if (isDestroyed() || !isAnimationHostAvailable()) {
            animationState.reset();
        } else if (isActivationRequested()) {
            if (!animationState.isActive()) {
                animationState.start(gameTime);
            }
        } else if (animationState.isActive()) {
            animationState.stop(gameTime, animation);
        } else {
            animationState.pruneExpired(gameTime, animation);
        }
        publishPresentationBrightness(gameTime);
    }

    /**
     * 判断宿主当前是否允许灯光继续工作。
     *
     * @return 子零件自身未摧毁且零件已过工作资格门槛时返回 true
     */
    private boolean isAnimationHostAvailable() {
        return !getSubPart().isDestroyed() && getSubPart().part.permitsSubsystemWork();
    }

    /**
     * 硬切客户端时间线与表现读数。
     */
    private void resetClientAnimation() {
        animationState.reset();
        presentationBrightness = 0.0f;
    }

    /**
     * 按整数游戏 tick 采样并发布 MoLang 亮度读数；渲染仍使用自己的连续采样。
     *
     * @param gameTime 当前客户端关卡游戏时间
     */
    private void publishPresentationBrightness(long gameTime) {
        presentationBrightness = animationState.sample(gameTime, 0.0f, getAnimation());
    }
}
