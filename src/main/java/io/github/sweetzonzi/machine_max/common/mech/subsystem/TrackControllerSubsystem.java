package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.TrackControlSignal;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.TrackControllerSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.CarControllerSubsystemStaticAttr.HandBrakeSoundAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackMath;
import io.github.sweetzonzi.machine_max.util.MMMath;
import lombok.Getter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 履带车辆控制器（单流开环拉杆制动）。
 *
 * <p>通过 {@code control_outputs} 发现发动机/电机/变速箱与 {@link TrackDriverSubsystem}。
 * A/D 是转向拉杆：A 始终制动左侧、D 始终制动右侧，按横向位置把基础制动偏置到该侧、释放另一侧；
 * 拉杆超过分离阈值时摘开该侧转向离合，动力图仅接入另一侧。制动侧不随行进方向改变，
 * 所以倒挡时车头偏航方向随带速一起反转：前进按 A 车头向左摆，倒车按 A 车头向右摆、车尾向左移动。
 * W/S 是纵向意图，负责加速或制动。意图模式的纯转向请求当前行进方向的动力，使车体绕制动侧附近转动。</p>
 *
 * <p>绑定表在主线程握手/结构变化时重建，物理线程只读取 volatile 快照。</p>
 */
@Getter
public class TrackControllerSubsystem extends AbstractGroundControllerSubsystem {
    public final TrackControllerSubsystemAttr attr;

    /** 发现阶段的临时绑定表；主线程写，完成后整体发布。 */
    private final Map<TrackDriverSubsystem, String> pendingTracks = new LinkedHashMap<>();
    /** 履带驱动绑定快照：物理线程只读。 */
    private volatile Map<TrackDriverSubsystem, String> tracks = Map.of();
    private volatile List<TrackBinding> trackBindings = List.of();
    /** 上一物理步下发给各条履带的制动量（0~1），下标与 {@link #trackBindings} 对齐。 */
    private volatile float[] trackBrakes = new float[0];
    /** 上一物理步下发给各条履带的离合，下标与 {@link #trackBindings} 对齐。 */
    private volatile boolean[] trackClutches = new boolean[0];

    private float yawRateCmd = 0f;
    private float baseSpeed = 0f;
    /** 拉杆侧别使用；低速/静止时沿用上一次行进方向。 */
    private volatile float lastTravelDirection = 1f;

    public record TrackBinding(TrackDriverSubsystem drive, String channel, float localX, float x, float radius) {
    }

    public TrackControllerSubsystem(ISubsystemHost owner, String name, TrackControllerSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
    }

    @Override
    public boolean isActive() {
        if (!super.isActive()) return false;
        List<TrackBinding> bindings = trackBindings;
        for (int i = 0; i < bindings.size(); i++) {
            if (bindings.get(i).drive().isDriveUsable()) return true;
        }
        return false;
    }

    @Override
    protected void onActuatorDiscovered(ISignalSender sender, String channel) {
        if (sender instanceof TrackDriverSubsystem track) {
            pendingTracks.put(track, channel);
        }
    }

    @Override
    protected void clearActuatorBindings() {
        super.clearActuatorBindings();
        pendingTracks.clear();
        tracks = Map.of();
        trackBindings = List.of();
        trackBrakes = new float[0];
        trackClutches = new boolean[0];
        lastTravelDirection = 1f;
    }

    @Override
    protected void onHandShakeComplete() {
        tracks = Collections.unmodifiableMap(new LinkedHashMap<>(pendingTracks));
        rebuildTrackBindings();
    }

    /**
     * 从按身份去重的驱动表重建带中心化 {@code x_i} 的不可变快照。
     */
    protected void rebuildTrackBindings() {
        List<TrackBinding> raw = new ArrayList<>();
        for (Map.Entry<TrackDriverSubsystem, String> entry : tracks.entrySet()) {
            TrackDriverSubsystem drive = entry.getKey();
            if (!drive.isDriveUsable()) continue;
            AbstractConnector connector = drive.connector;
            if (connector == null) continue;

            Vector3f offset = connector.offsetFromMassCenter.getTranslation();
            Vector3f world = MMMath.relPointWorldPos(offset, connector.subPart.body);
            Vector3f local = MMMath.worldPointLocalPos(world, getSubPart().body);
            raw.add(new TrackBinding(drive, entry.getValue(), local.x, local.x, drive.radius()));
        }

        if (raw.isEmpty()) {
            trackBindings = List.of();
            trackBrakes = new float[0];
            trackClutches = new boolean[0];
            return;
        }

        float mean = 0f;
        for (TrackBinding binding : raw) mean += binding.localX();
        mean /= raw.size();

        List<TrackBinding> centered = new ArrayList<>(raw.size());
        for (TrackBinding binding : raw) {
            centered.add(new TrackBinding(binding.drive(), binding.channel(), binding.localX(),
                    binding.localX() - mean, binding.radius()));
        }
        centered.sort(Comparator.comparingDouble(TrackBinding::x));
        trackBindings = List.copyOf(centered);
        trackBrakes = new float[centered.size()];
        trackClutches = new boolean[centered.size()];
    }

    @Override
    protected float resolveDriveIntent(float longitudinalInput) {
        List<TrackBinding> bindings = validBindings();
        if (bindings.size() < 2 || bindingWidth(bindings) < 0.1f) {
            return longitudinalInput;
        }
        return TrackMath.accelerationIntent(longitudinalInput, actualSteering, speed);
    }

    @Override
    protected float resolveBrakeIntent(float longitudinalInput) {
        return TrackMath.brakeIntent(longitudinalInput, speed);
    }

    @Override
    protected void distributeControlSignals() {
        if (moveInput == null || moveInputConflict == null) {
            actualThrottle = 0f;
            actualSteering = 0f;
        }
        super.distributeControlSignals();
    }

    @Override
    protected void distributeDriveControl() {
        List<TrackBinding> bindings = validBindings();
        if (bindings.isEmpty()) {
            baseSpeed = 0f;
            yawRateCmd = 0f;
            trackBrakes = new float[trackBindings.size()];
            trackClutches = new boolean[trackBindings.size()];
            Arrays.fill(trackBrakes, Float.NaN);
            return;
        }

        float width = bindingWidth(bindings);
        float steering = moveInput == null ? 0f : Math.clamp(actualSteering, -1f, 1f);
        float lever = TrackMath.leverBrake(steering);
        float travel = TrackMath.travelDirection(requestedDirection() * Math.abs(actualThrottle), speed, lastTravelDirection);
        lastTravelDirection = travel;
        boolean innerLeft = TrackMath.leverBrakesLeft(steering);

        float vBase = computeBaseSpeed(bindings, travel);
        baseSpeed = vBase;
        yawRateCmd = width < 0.1f ? 0f : steering * lever * vBase / width;

        List<TrackBinding> all = trackBindings;
        float[] brakes = new float[all.size()];
        boolean[] clutches = new boolean[all.size()];
        for (int i = 0; i < all.size(); i++) {
            TrackBinding binding = all.get(i);
            if (!binding.drive().isDriveUsable()) {
                brakes[i] = Float.NaN;
                continue;
            }
            float brake = actualBrake;
            boolean clutch = true;
            if (width >= 0.1f && lever > 0f) {
                boolean inner = innerLeft ? binding.x() < 0f : binding.x() > 0f;
                if (inner) {
                    brake = TrackMath.innerBrake(actualBrake, lever);
                    clutch = TrackMath.steeringClutchEngaged(lever);
                } else {
                    brake = TrackMath.outerBrake(actualBrake, lever);
                }
            }
            brakes[i] = brake;
            clutches[i] = clutch;
            sendSignalToTarget(binding.channel(), SignalPins.TRACK_CONTROL, binding.drive(),
                    new TrackControlSignal(brake, actualHandBrake, clutch));
        }
        trackBrakes = brakes;
        trackClutches = clutches;
    }

    @Override
    protected String telemetryExtraColumns() {
        StringBuilder columns = new StringBuilder(",base_mps,yaw_cmd,yaw_act");
        for (int i = 0; i < trackBindings.size(); i++) {
            columns.append(",t").append(i).append("_brk")
                    .append(",t").append(i).append("_in")
                    .append(",t").append(i).append("_spd")
                    .append(",t").append(i).append("_trq")
                    .append(",t").append(i).append("_r")
                    .append(",t").append(i).append("_clu");
        }
        return columns.toString();
    }

    /**
     * 物理线程记录单流基准、横摆估计与各履带的制动、速度、驱动扭矩、半径及离合状态。
     * {@code _spd} 是主动轮圆周速度，{@code _in} 在离合接合时等于它，分离时为零。
     * {@code _trq} 是最近一次求解的驱动冲量除以步长，扣除独立制动行，单位 N·m。
     * 不可用的履带输出六个 NaN。
     * @param row 接收本条遥测样本的缓冲区
     */
    @Override
    protected void appendTelemetrySample(StringBuilder row) {
        float yawRate = getSubPart().body.getAngularVelocityLocal(null).y;
        row.append(String.format(Locale.ROOT, ",%.3f,%.3f,%.3f", baseSpeed, yawRateCmd, yawRate));
        List<TrackBinding> all = trackBindings;
        float[] brakes = trackBrakes;
        boolean[] clutches = trackClutches;
        for (int i = 0; i < all.size(); i++) {
            TrackDriverSubsystem drive = all.get(i).drive();
            if (!drive.isDriveUsable()) {
                row.append(",NaN,NaN,NaN,NaN,NaN,NaN");
                continue;
            }
            float brake = i < brakes.length ? brakes[i] : Float.NaN;
            float clutch = i < clutches.length ? (clutches[i] ? 1f : 0f) : Float.NaN;
            row.append(String.format(Locale.ROOT, ",%.3f,%.3f,%.3f,%.1f,%.3f,%.3f",
                    brake, drive.inputSpeed() * drive.radius(), drive.linearSpeed(),
                    drive.getDriveTorque(), drive.radius(), clutch));
        }
    }

    private List<TrackBinding> validBindings() {
        List<TrackBinding> result = new ArrayList<>(trackBindings.size());
        for (TrackBinding binding : trackBindings) {
            if (binding.drive().isDriveUsable()) result.add(binding);
        }
        return result;
    }

    /** 原地转向需要持续驱动外侧履带。 */
    public boolean holdLowGear() {
        return TrackMath.holdLowGearForSteering(TrackMath.leverBrake(actualSteering), speed);
    }

    /** 有效绑定的横向宽度；不足两条时为 0。 */
    private float bindingWidth(List<TrackBinding> bindings) {
        return bindings.size() < 2 ? 0f : bindings.getLast().x() - bindings.getFirst().x();
    }

    /**
     * 单流外侧基准：沿本次驱动方向取最大带速，反向残余速度不作为转向基准。
     */
    private float computeBaseSpeed(List<TrackBinding> bindings, float direction) {
        float value = 0f;
        for (TrackBinding binding : bindings) {
            float trackSpeed = binding.drive().linearSpeed();
            if (!Float.isFinite(trackSpeed)) continue;
            value = Math.max(value, direction * trackSpeed);
        }
        return direction * value;
    }

    @Override
    protected List<String> getControlInputKeys() {
        return attr.staticAttribute.getControlInputKeys();
    }

    @Override
    protected Map<String, List<String>> getControlOutputTargets() {
        return attr.getControlOutputTargets();
    }

    @Override
    protected Map<String, List<String>> getSpeedOutputTargets() {
        return attr.getSpeedOutputTargets();
    }

    @Override
    protected Map<String, List<String>> getThrottleOutputTargets() {
        return Map.of();
    }

    @Override
    protected Map<String, List<String>> getBrakeOutputTargets() {
        return Map.of();
    }

    @Override
    protected Map<String, List<String>> getHandbrakeOutputTargets() {
        return Map.of();
    }

    @Override
    protected HandBrakeSoundAttr getHandBrakeSounds() {
        return attr.staticAttribute.getSounds();
    }

    @Override
    public boolean isAutoHandBrakeEnabled() {
        return attr.staticAttribute.isAutoHandBrake();
    }

    @Override
    public boolean isManualGearShift() {
        return attr.staticAttribute.isManualGearShift();
    }

    @Override
    protected float getSteeringSmoothing() {
        return attr.staticAttribute.steeringSmoothing;
    }

    @Override
    protected float getBrakeSmoothing() {
        return attr.staticAttribute.brakeSmoothing;
    }
}
