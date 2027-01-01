package io.github.sweetzonzi.machine_max.common.mech.target;

import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LightingSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * 目标视觉照明的公共求值器与双端世界采样薄适配。
 *
 * <p>纯函数部分只接受世界光采样点与激活灯具快照，不读取客户端渲染动画、光晕、星芒或着色器状态。
 * 世界采样部分只读当前时间与天气推导的天空暗度、原始层光照、已登记装配体、权威灯属性与绑定
 * 定位器位姿；服务端、客户端 HUD 与服务端复核使用同一套公式。灯贡献只影响获取距离，不写回
 * 世界方块光，不参与锁定保持。</p>
 */
public final class TargetLighting {

    private static final double MIN_NORMALIZATION = 1.0e-12;
    private static final double SRGB_LINEAR_THRESHOLD = 0.04045;

    private TargetLighting() {
    }

    /**
     * 一盏激活灯具的只读几何与光度快照。
     *
     * @param beam            {@code true} 为锥光，{@code false} 为球光
     * @param position        灯心世界位置，单位为格
     * @param axis            灯轴单位向量，指向出光方向；球光不读取
     * @param range           球光径向半径或锥光轴向长度，单位为格
     * @param intensity       1 米处辐照度参考强度，非负且有限
     * @param red             sRGB 红色分量，0 至 255
     * @param green           sRGB 绿色分量，0 至 255
     * @param blue            sRGB 蓝色分量，0 至 255
     * @param beamAngleDegrees 完整外锥角，单位为度
     * @param nearRadius      近场半径，单位为格
     */
    public record Lamp(boolean beam, Vec3 position, Vec3 axis, double range, double intensity,
                       int red, int green, int blue, double beamAngleDegrees, double nearRadius) {
    }

    /**
     * 目标表面或包围体的一个照明采样点。
     *
     * @param position 世界采样点，单位为格
     * @param lightLevel 原版综合后的天光／方块光等级，0 至 15
     */
    public record Sample(Vec3 position, int lightLevel) {
    }

    /**
     * 公共照明求值结果，各项均为有限且位于 {@code [0, 1]} 的无量纲量。
     *
     * @param worldLightAverage 七点平均世界光亮度
     * @param lampsAverage      世界光与虚拟车灯合成后的平均可见度
     * @param selfEmission      目标自身发光及燃烧实体的有界自发光贡献
     * @param lightFactor       最终获取距离照明因子
     */
    public record Result(double worldLightAverage, double lampsAverage, double selfEmission,
                         double lightFactor) {
    }

    /**
     * 把 sRGB 的单通道值线性化。
     *
     * @param component sRGB 通道值 0 至 255，越界钳制
     * @return 线性光通道值，位于 {@code [0, 1]}
     */
    public static double srgbToLinear(int component) {
        double value = Math.clamp(component, 0, 255) / 255.0;
        return value <= SRGB_LINEAR_THRESHOLD
                ? value / 12.92
                : Math.pow((value + 0.055) / 1.055, 2.4);
    }

    /**
     * 把 sRGB 三通道换算成相对视觉亮度系数。
     *
     * @param red   sRGB 红色分量，0 至 255
     * @param green sRGB 绿色分量，0 至 255
     * @param blue  sRGB 蓝色分量，0 至 255
     * @return 线性化后的相对视觉亮度，位于 {@code [0, 1]}
     */
    public static double luminance(int red, int green, int blue) {
        return 0.2126 * srgbToLinear(red)
                + 0.7152 * srgbToLinear(green)
                + 0.0722 * srgbToLinear(blue);
    }

    /**
     * 求一盏灯在采样点产生的辐照度。球光在 {@code range} 内按平方反比衰减；锥光另乘轴向长度窗
     * 与内外锥角窗。分母至少为近场半径平方，不产生无穷大；零分母的极端快照按饱和处理。
     *
     * @param lamp    灯具快照，允许为 {@code null}
     * @param point   世界采样点，允许为 {@code null}
     * @return 非负有限的辐照度；无效输入、距离或方向在灯作用域外时为 {@code 0}
     */
    public static double irradiance(@Nullable Lamp lamp, @Nullable Vec3 point) {
        if (lamp == null || point == null || !finite(point)) return 0.0;
        double strength = lamp.intensity() * luminance(lamp.red(), lamp.green(), lamp.blue());
        if (!(strength > 0.0) || !Double.isFinite(strength)) return strength == Double.POSITIVE_INFINITY ? Double.MAX_VALUE : 0.0;
        if (!(lamp.range() > 0.0) || !Double.isFinite(lamp.range()) || !finite(lamp.position())) return 0.0;
        double dx = point.x - lamp.position().x;
        double dy = point.y - lamp.position().y;
        double dz = point.z - lamp.position().z;
        double distanceSquared = dx * dx + dy * dy + dz * dz;
        if (!Double.isFinite(distanceSquared)) return 0.0;
        double nearRadius = Double.isFinite(lamp.nearRadius()) ? Math.max(0.0, lamp.nearRadius()) : 0.0;
        if (!lamp.beam()) {
            if (distanceSquared > lamp.range() * lamp.range()) return 0.0;
            return finiteIrradiance(strength, Math.max(distanceSquared, nearRadius * nearRadius));
        }
        Vec3 axis = normalized(lamp.axis());
        if (axis == null) return 0.0;
        double axial = dx * axis.x + dy * axis.y + dz * axis.z;
        if (!(axial > 0.0) || axial > lamp.range()) return 0.0;
        double distance = Math.sqrt(distanceSquared);
        if (!(distance > 0.0) || !Double.isFinite(distance)) return 0.0;
        double window = beamWindow(lamp.beamAngleDegrees(), axial / distance);
        if (!(window > 0.0)) return 0.0;
        return finiteIrradiance(strength * window, Math.max(distanceSquared, nearRadius * nearRadius));
    }

    /**
     * 求一盏灯从灯心方向看观察者时的自发光朝向系数。
     *
     * <p>球光恒为 {@code 1}；锥光使用与辐照度相同的内外锥窗，观察者在灯束外时为零。</p>
     *
     * @param lamp            灯具快照，允许为 {@code null}
     * @param viewerPosition  观察者位置，世界格；允许为 {@code null}
     * @return 位于 {@code [0, 1]} 的朝向系数
     */
    public static double emitterFacing(@Nullable Lamp lamp, @Nullable Vec3 viewerPosition) {
        if (lamp == null) return 0.0;
        if (!lamp.beam()) return 1.0;
        if (viewerPosition == null || !finite(viewerPosition) || !finite(lamp.position())) return 0.0;
        Vec3 toViewer = viewerPosition.subtract(lamp.position());
        if (!finite(toViewer)) return 0.0;
        double length = toViewer.length();
        if (!(length > MIN_NORMALIZATION)) return 1.0;
        Vec3 axis = normalized(lamp.axis());
        if (axis == null) return 0.0;
        double cosine = (toViewer.x * axis.x + toViewer.y * axis.y + toViewer.z * axis.z) / length;
        return beamWindow(lamp.beamAngleDegrees(), cosine);
    }

    /**
     * 求一盏目标侧灯具的自发光强度。
     *
     * @param lamp           目标所属装配体上的激活灯具快照
     * @param viewerPosition 观察位置，世界格
     * @return 非负强度；无效输入或灯束背向观察者时为零
     */
    public static double emitterStrength(@Nullable Lamp lamp, @Nullable Vec3 viewerPosition) {
        if (lamp == null) return 0.0;
        double base = lamp.intensity() * luminance(lamp.red(), lamp.green(), lamp.blue());
        if (!Double.isFinite(base) || base <= 0.0) return Double.isInfinite(base) ? Double.MAX_VALUE : 0.0;
        double facing = emitterFacing(lamp, viewerPosition);
        if (!(facing > 0.0)) return 0.0;
        double strength = base * facing;
        return Double.isFinite(strength) ? strength : Double.MAX_VALUE;
    }

    /**
     * 按七点世界光与车灯快照、目标侧自发光快照求有界照明因子。
     *
     * @param samples        照明采样点；空列表按无采样点处理
     * @param worldLights    世界全部激活灯具，包括观察者与目标自身车辆上的灯
     * @param selfLights     目标所属装配体上的激活灯具
     * @param viewerPosition 观察者位置，用于锥光自发光朝向；没有时可为 {@code null}
     * @param burning        目标原版实体是否正在燃烧
     * @param nightVision    观察者低光补偿比例，位于 {@code [0, 1]}
     * @return 有界求值结果
     */
    public static Result evaluate(List<Sample> samples, List<Lamp> worldLights, List<Lamp> selfLights,
                                  @Nullable Vec3 viewerPosition, boolean burning, double nightVision) {
        double worldSum = 0.0;
        double lampsSum = 0.0;
        int count = samples.size();
        for (Sample sample : samples) {
            double world = Math.clamp(sample.lightLevel(), 0, 15) / 15.0;
            worldSum += world;
            double irradiance = 0.0;
            for (Lamp lamp : worldLights) {
                double contribution = irradiance(lamp, sample.position());
                if (!Double.isNaN(contribution)) irradiance += contribution;
            }
            double qLamp = saturate(irradiance / TargetAcquisition.LAMP_IRRADIANCE_REF);
            double lit = 1.0 - (1.0 - world) * (1.0 - qLamp);
            lampsSum += lit;
        }
        double worldAverage = count == 0 ? 0.0 : worldSum / count;
        double lampsAverage = count == 0 ? 0.0 : lampsSum / count;

        double emission = burning ? TargetAcquisition.BURN_SELF_STRENGTH : 0.0;
        for (Lamp lamp : selfLights) {
            double contribution = emitterStrength(lamp, viewerPosition);
            if (!Double.isNaN(contribution)) emission += contribution;
        }
        double selfEmission = saturate(emission / TargetAcquisition.SELF_EMITTER_REF);

        double targetBrightness = 1.0 - (1.0 - lampsAverage) * (1.0 - selfEmission);
        double darkness = TargetAcquisition.DARK_FLOOR
                + (1.0 - TargetAcquisition.DARK_FLOOR) * targetBrightness;
        double compensation = Double.isFinite(nightVision) ? Math.clamp(nightVision, 0.0, 1.0) : 0.0;
        double factor = darkness + (1.0 - darkness) * compensation;
        return new Result(worldAverage, lampsAverage, selfEmission, Math.clamp(factor, 0.0, 1.0));
    }

    /**
     * 采样一个目标的照明状态并立即按给定夜视比例求值。
     *
     * <p>本方法可在双端主线程调用；它只读已登记装配体与激活灯的快照，不读客户端动画相位或世界渲染光。
     * 采样中心是目标 {@code point(1)}，探针半径为特征尺寸乘 {@code 0.35} 并钳制在标定范围。</p>
     *
     * @param level          当前关卡
     * @param target         待采样的已解析目标
     * @param viewerPosition 观察者位置，用于探针半径参考方向与锥光自发光朝向；可为 {@code null}
     * @param nightVision    观察者低光补偿比例，位于 {@code [0, 1]}
     * @return 公共纯求值器的结果
     */
    public static Result sample(Level level, Target target, @Nullable Vec3 viewerPosition, double nightVision) {
        Vec3 center = target.point(1);
        if (!finite(center)) return evaluate(List.of(), List.of(), List.of(), viewerPosition, false, nightVision);
        Vec3 toViewer = viewerPosition != null && finite(viewerPosition)
                ? viewerPosition.subtract(center) : Vec3.ZERO;
        return sample(level, target, viewerPosition, nightVision, center, target.visualExtent(toViewer));
    }

    /**
     * 主线程复用同一次观测的目标点和轮廓，采样可见光照。
     * @param level 当前关卡
     * @param target 已解析的观测目标
     * @param viewerPosition 观察者世界位置（格），无方向时为空
     * @param nightVision 低光补偿比例 [0, 1]
     * @param center 本次观测的有效目标点（格）
     * @param extent 沿目标到观察者方向求得的投影特征尺寸（格）
     * @return 与搜索判定共用探针尺度的光照结果
     */
    public static Result sample(Level level, Target target, @Nullable Vec3 viewerPosition,
                                double nightVision, Vec3 center, double extent) {
        double radius = TargetAcquisition.probeRadius(extent);
        int skyDarken = currentSkyDarken(level);
        List<Sample> samples = new ArrayList<>(7);
        samples.add(sample(level, center, skyDarken));
        samples.add(sample(level, center.add(radius, 0, 0), skyDarken));
        samples.add(sample(level, center.add(-radius, 0, 0), skyDarken));
        samples.add(sample(level, center.add(0, radius, 0), skyDarken));
        samples.add(sample(level, center.add(0, -radius, 0), skyDarken));
        samples.add(sample(level, center.add(0, 0, radius), skyDarken));
        samples.add(sample(level, center.add(0, 0, -radius), skyDarken));

        List<Lamp> worldLights = new ArrayList<>();
        for (VehicleCore vehicle : ObjectManager.registeredVehicles(level)) {
            if (!ObjectManager.isVehicleRegistered(vehicle) || level.isClientSide() && !ObjectManager.isVehicleActive(vehicle)) continue;
            collectVehicleLights(vehicle, worldLights);
        }
        VehicleCore owner = targetOwnerVehicle(target);
        List<Lamp> selfLights = new ArrayList<>();
        if (owner != null) collectVehicleLights(owner, selfLights);
        boolean burning = target instanceof EntityTarget entityTarget && entityTarget.entity().isOnFire();
        return evaluate(samples, worldLights, selfLights, viewerPosition, burning, nightVision);
    }

    /**
     * 按原生时间与天气口径求当前天空暗度，供双端使用同一份原始层世界光。
     *
     * <p>客户端的 {@code Level#skyDarken} 整数字段只在关卡构造时刷新，而渲染读的是
     * {@code ClientLevel} 按当前时间与天气现算的浮点重载。获取判定在两端都按
     * {@code Level#updateSkyBrightness} 的同一公式从时间、雨天与雷暴等级现算，不能读取客户端
     * 那个场字段，也不能混入伽马、状态效果、闪电闪烁等纯客户端画面效果。</p>
     *
     * @param level 当前关卡，须提供有限的时间、雨天和雷暴等级
     * @return 位于 {@code [0, 11]} 的天空光扣除等级
     */
    private static int currentSkyDarken(Level level) {
        return skyDarken(level.getTimeOfDay(1.0F), level.getRainLevel(1.0F), level.getThunderLevel(1.0F));
    }

    /**
     * 按 {@code Level#updateSkyBrightness} 的公式由时间与天气求天空暗度。
     *
     * @param timeOfDay    当前昼夜进度，0 为日出、0.5 为午夜；须有限
     * @param rainLevel    雨天等级，位于 {@code [0, 1]}
     * @param thunderLevel 雷暴等级，位于 {@code [0, 1]}
     * @return 位于 {@code [0, 11]} 的天空光扣除等级
     */
    static int skyDarken(float timeOfDay, float rainLevel, float thunderLevel) {
        double rain = 1.0 - (double) (rainLevel * 5.0F) / 16.0;
        double thunder = 1.0 - (double) (thunderLevel * 5.0F) / 16.0;
        double daylight = 0.5 + 2.0 * Mth.clamp(
                Mth.cos(timeOfDay * (float) (Math.PI * 2)), -0.25, 0.25);
        return (int) ((1.0 - daylight * rain * thunder) * 11.0);
    }

    /**
     * 按已求得的当前天空暗度采样世界光，保留方块光、时间与天气的共同作用。
     *
     * @param level      当前关卡
     * @param point      世界采样点，已校验有限
     * @param skyDarken  当前天空光应扣除的等级
     * @return 包含该点位置与 {@code [0, 15]} 世界光等级的采样记录
     */
    private static Sample sample(Level level, Vec3 point, int skyDarken) {
        if (!finite(point)) return new Sample(Vec3.ZERO, 0);
        int light = level.getMaxLocalRawBrightness(BlockPos.containing(point), skyDarken);
        return new Sample(point, Math.clamp(light, 0, 15));
    }

    private static void collectVehicleLights(VehicleCore vehicle, List<Lamp> output) {
        for (RegularPart part : vehicle.partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                if (subPart.isRemoved || subPart.isDestroyed()) continue;
                for (AbstractSubsystem subsystem : subPart.ownSubsystems()) {
                    if (!(subsystem instanceof LightingSubsystem light)) continue;
                    Lamp lamp = light.snapshotLamp();
                    if (lamp != null) output.add(lamp);
                }
            }
        }
    }

    @Nullable
    private static VehicleCore targetOwnerVehicle(Target target) {
        if (target instanceof VehicleCore vehicle) return vehicle;
        if (target instanceof HitBox hitBox) {
            SubPart subPart = hitBox.getSubPart();
            return subPart != null && subPart.getPart().assembly instanceof VehicleCore vehicle ? vehicle : null;
        }
        return null;
    }

    private static double beamWindow(double beamAngleDegrees, double cosine) {
        if (!Double.isFinite(cosine)) return 0.0;
        double angle = Double.isFinite(beamAngleDegrees)
                ? Math.clamp(beamAngleDegrees, 0.0, 179.0) : 0.0;
        double outerHalf = Math.toRadians(angle * 0.5);
        double innerHalf = outerHalf * 0.8;
        return smoothstep(Math.cos(outerHalf), Math.cos(innerHalf), cosine);
    }

    /**
     * 标准平滑阶跃；两端相等时退化为闭区间阶跃，避免除零产生非有限值。
     */
    private static double smoothstep(double edge0, double edge1, double value) {
        if (!(edge1 > edge0)) return value >= edge1 ? 1.0 : 0.0;
        double t = Math.clamp((value - edge0) / (edge1 - edge0), 0.0, 1.0);
        return t * t * (3.0 - 2.0 * t);
    }

    private static double saturate(double value) {
        if (Double.isNaN(value) || value <= 0.0) return 0.0;
        if (Double.isInfinite(value)) return 1.0;
        return 1.0 - Math.exp(-value);
    }

    private static double finiteIrradiance(double numerator, double denominator) {
        if (!(numerator > 0.0) || Double.isNaN(numerator)) return 0.0;
        if (!(denominator > 0.0)) return Double.MAX_VALUE;
        double value = numerator / denominator;
        if (Double.isNaN(value)) return 0.0;
        return Double.isInfinite(value) ? Double.MAX_VALUE : value;
    }

    @Nullable
    private static Vec3 normalized(@Nullable Vec3 direction) {
        if (direction == null || !finite(direction)) return null;
        double length = direction.length();
        if (!(length > MIN_NORMALIZATION) || !Double.isFinite(length)) return null;
        return direction.scale(1.0 / length);
    }

    private static boolean finite(Vec3 vector) {
        return Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
    }
}
