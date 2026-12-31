package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.Kind;
import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.State;

/** 单机刚性分流。按两箱的同步速比选择曲率，轴速、滑摩和反拖由实际传动机构决定。 */
final class CrossDriveControl {
    private final ShiftPreview group;
    private final EngineSubsystem engine;
    private final PowertrainFrame.Reading source, drive, steer;
    private final GearboxSubsystem main, aux;
    private final CrossDriveSubsystem cross;
    private final TrackDriverSubsystem left, right;
    private final double driveFactor, steerFactor, steeringSplit;
    private double steeringLoad;
    private final Vector3f velocity = new Vector3f();
    private double mainDelay, steerDelay, lowSpeedTime;
    private boolean pivot;
    private double reverseLever;
    private TrackControllerSubsystem owner;

    /**
     * 物理线程在接线变动时识别一台内燃机、刚性分动、两只独立变速箱及左右主动轮。
     * @param group 当前动力分量
     * @return 完整构型的控制器，其余构型保留外部信号控制
     */
    static CrossDriveControl bind(ShiftPreview group) {
        if (!group.dual || !group.split || group.sources.length != 1 || group.boxes.length != 2
                || group.axles.length != 2 || group.nodes.length != 8) return null;
        var source = group.nodes[group.sources[0]].mount;
        if (!(source.system instanceof EngineSubsystem engine)) return null;
        var split = source.outputs.getFirst().destination;
        if (split == null || split.kind != Kind.RIGID || split.outputs.size() != 2) return null;
        PowertrainWiring.Output main = null, aux = null;
        for (var edge : split.outputs) {
            if (edge.destination == null || edge.destination.kind != Kind.GEAR || !(edge.ratio > 0)) return null;
            var axis = edge.destination.outputs.getFirst().destination;
            if (axis == null) return null;
            if (axis.kind == Kind.DRIVE) main = edge;
            if (axis.kind == Kind.STEERING) aux = edge;
        }
        if (main == null || aux == null) return null;
        var axis = main.destination.outputs.getFirst().destination;
        if (axis.system != aux.destination.outputs.getFirst().destination.system) return null;
        var l = axis.outputs.getFirst().destination;
        var r = axis.outputs.getLast().destination;
        if (l == null || r == null || !(l.system instanceof TrackDriverSubsystem left)
                || !(r.system instanceof TrackDriverSubsystem right)) return null;
        return new CrossDriveControl(group, engine, main, aux, (CrossDriveSubsystem) axis.system, left, right);
    }

    private CrossDriveControl(ShiftPreview group, EngineSubsystem engine, PowertrainWiring.Output a,
                              PowertrainWiring.Output b, CrossDriveSubsystem cross,
                              TrackDriverSubsystem left, TrackDriverSubsystem right) {
        this.group = group;
        this.engine = engine;
        source = group.nodes[group.sources[0]];
        drive = group.frame.readings[a.destination.index];
        steer = group.frame.readings[b.destination.index];
        main = (GearboxSubsystem) drive.mount.system;
        aux = (GearboxSubsystem) steer.mount.system;
        this.cross = cross;
        this.left = left;
        this.right = right;
        driveFactor = a.ratio * cross.attr.staticAttribute.driveRatio;
        steeringSplit = b.ratio;
        steerFactor = steeringSplit * cross.attr.staticAttribute.steeringRatio;
    }

    /**
     * 物理线程按实际转向支路的符号、速比和差速目标选挡。相近挡位保留现挡以免来回切换。
     * @param ratios 转向箱带符号总减速比，不含分动与双流箱
     * @param current 当前挡位下标
     * @param target 目标输出轴速与输入轴速之比，已折入分动和双流箱
     * @return 同向最接近的下标，无可用挡位返回 −1
     */
    static int steeringGear(double[] ratios, int current, double target) {
        int best = -1;
        double error = Double.POSITIVE_INFINITY;
        for (int i = 0; i < ratios.length; i++) {
            if (!(ratios[i] * target > 0)) continue;
            double diff = Math.abs(1 / ratios[i] - target);
            if (i == current) {
                // 保留相近的速比，避免加速时刚随主箱升挡又因车速变化立即退回。
                if (diff <= .16 * Math.abs(target)) return current;
                diff *= .7;
            }
            if (diff < error) {
                best = i;
                error = diff;
            }
        }
        return best;
    }

    /**
     * 物理线程按平均带速反算接合转速。升挡须有实际转速支持，离合空转不能触发升挡。
     * @param ratios 主箱挡位总减速比
     * @param current 当前挡位下标
     * @param direction 目标方向，−1、0、1
     * @param output 主箱输出折算到红线的有符号转速比例，含分动比
     * @param rpm 曲轴实速占红线比例
     * @param rest 车体和平均带速均接近静止
     * @param allowShift 常规换挡冷却已结束
     * @return 可用主挡位下标，无法安全切换时保留现挡
     */
    static int mainGear(double[] ratios, int current, int direction, double output, double rpm,
                        boolean rest, boolean allowShift) {
        double ratio = ratios[current];
        int sign = rest && direction != 0 ? direction : (int) Math.signum(ratio);
        if (sign == 0) return current;
        double sync = output * ratio;
        boolean up = !rest && (sync > .96 || allowShift && sync > .86 && rpm > .84);
        if (!rest && !up && (!allowShift || sync > downshiftThreshold(direction, 1))) return current;
        int best = current;
        double gain = rest ? 0 : Math.abs(ratio);
        for (int i = 0; i < ratios.length; i++) {
            double candidate = ratios[i] * sign;
            if (!(candidate > 0) || candidate * Math.abs(output) > .88) continue;
            if (up ? candidate < Math.abs(ratio) && (best == current || candidate > gain)
                    : candidate > gain && (rest || candidate * Math.abs(output) <= .79)) {
                best = i;
                gain = candidate;
            }
        }
        return best;
    }

    /**
     * 物理线程计算降挡阈值。
     * @param direction 驱动方向，滑行时为零
     * @param throttle 踏板幅度，弯中轻油门按负载插值，直行按 1 计算
     * @return 同步轴速占红线的比例，滑行为 0.42，半油门及以上为 0.56
     */
    static double downshiftThreshold(int direction, double throttle) {
        return direction == 0 ? .42 : .42 + .14 * Math.min(1, 2 * Math.abs(throttle));
    }

    /**
     * 物理线程从转向箱输入角冲量折算曲轴承担的转向负载。反拖方向的能量无需供油。
     * @param impulse 上一步转向箱输入端交付的角冲量，N·m·s
     * @param seconds 上一步的物理步长，s
     * @param split 曲轴到转向箱输入的正减速比，转向箱挡位在测点下游
     * @return 需要发动机承担的扭矩，N·m，反拖或首步无读数时为零
     */
    static double steeringDemand(double impulse, double seconds, double split) {
        return seconds > 0 && impulse > 0 ? impulse / (seconds * split) : 0;
    }

    /** 物理线程检查换挡和保护分离之外的真实连通性。
     * @return 路径、设备和两侧轮端均可用时为真
     */
    private boolean ready() {
        for (var node : group.nodes) {
            var shaft = node.shaft;
            if (shaft == null || !shaft.current() || shaft.conflict) return false;
            if (shaft.kind == Kind.GEAR ? !shaft.gearReady : shaft.available != State.READY) return false;
            for (var edge : shaft.edges) if (edge != State.READY) return false;
        }
        return engine.isActive() && left.isDriveUsable() && right.isDriveUsable();
    }

    /** 物理线程确认驾驶权限，独立转向箱不接收主箱的手动换挡指令。 */
    void prepare() {
        TrackControllerSubsystem next = null;
        for (var driver : group.controllers) {
            if (!(driver instanceof TrackControllerSubsystem track) || track.getCrossDrive() != cross
                    || !track.controlsSource(engine) || !track.getGearboxes().containsKey(main)
                    || !track.getTracks().containsKey(left) || !track.getTracks().containsKey(right)) continue;
            if (next == null || !next.hasDriveInput()) next = track;
            else if (track.hasDriveInput()) {
                next = null;
                break;
            }
        }
        if (owner != next) {
            if (owner != null) owner.setCrossHolds(cross, false, false);
            pivot = false;
            reverseLever = 0;
            mainDelay = steerDelay = lowSpeedTime = steeringLoad = 0;
            owner = next;
        }
        if (owner != null && owner.hasDriveInput())
            owner.acceptManualDirection((int) Math.signum(main.gearRatios[main.getCurrentGear()]));
    }

    /**
     * 物理线程在变速箱提交前分配同一台发动机的两条功率路径。
     * @param dt 正的物理子步，秒
     */
    void control(double dt) {
        if (owner == null || drive.shaft == null || steer.shaft == null) return;
        mainDelay = Math.max(0, mainDelay - dt);
        steerDelay = Math.max(0, steerDelay - dt);
        if (!owner.hasDriveInput() || !ready()) {
            drive.shaft.inhibit = steer.shaft.inhibit = true;
            owner.setCrossHolds(cross, false, true);
            lowSpeedTime = steeringLoad = 0;
            pivot = false;
            reverseLever = 0;
            return;
        }
        double l = left.getRollingSpeed(), r = right.getRollingSpeed();
        double radius = (left.radius() + right.radius()) * .5;
        double width = owner.trackWidth();
        double mean = (l + r) * .5, diff = (r - l) * .5;
        double red = engine.RED_LINE_SPEED;
        var spec = owner.attr.staticAttribute;
        boolean brake = owner.actualBrake > .03 || owner.actualHandBrake > .01;
        boolean rest = Math.abs(owner.speed) < .5 && Math.abs(mean * radius) < .65;
        double lever = Math.abs(owner.getCrossSteering());
        boolean canTurn = !brake && main.isClutchRequested() && width > .1 && radius > 0 && lever > .05f;
        boolean wasPivot = pivot;
        pivot = canTurn && owner.isPivotRequested() && (rest || wasPivot);
        int direction = owner.requestedDirection();
        // 起步悬空和轮系打滑时不能按空转带速连续升挡。两箱交错换挡，保留接合支路。
        boolean spinning = Math.abs(mean * radius) > 1.25 * Math.abs(owner.speed) + .35;
        // 转向离合带载时平均带速短暂下降。只延迟弯中的普通降挡，严重拖挡、停车和高转升挡即时判定。
        double output = mean * driveFactor / red;
        double sync = output * main.gearRatios[main.getCurrentGear()];
        boolean low = canTurn && !rest && !pivot && !spinning && !main.isShifting()
                && sync > .35 && sync <= downshiftThreshold(direction, 1);
        // 轻油门能维持当前挡位时避免低速往复换挡，半油门起允许按完整动力需求降挡。
        double threshold = downshiftThreshold(direction, owner.actualThrottle);
        lowSpeedTime = low && sync <= threshold ? lowSpeedTime + dt : 0;
        if (!pivot && !spinning && !aux.isShifting() && !main.isShifting() && owner.permitsShift(main)) {
            int next = mainGear(main.gearRatios, main.getCurrentGear(), direction, output,
                    source.shaft.startSpeed / red, rest, mainDelay <= 0 && (!low || lowSpeedTime + 1e-7 >= .2));
            if (next != main.getCurrentGear()) {
                main.switchGear(next);
                mainDelay = main.attr.staticAttribute.switchTime + .28;
                steerDelay = 0;
            }
        }
        double ratio = main.gearRatios[main.getCurrentGear()] * driveFactor;
        boolean contrary = direction != 0 && (direction * ratio <= 0 || direction * owner.speed < -.5);
        double command = pivot ? lever : direction == 0 || contrary ? 0 : Math.abs(owner.actualThrottle);
        // 滑移时纵向速度会下降，按水平合速度限制曲率，避免侧滑反而触发收紧半径。
        owner.getSubPart().body.getLinearVelocity(velocity);
        double speedSquared = velocity.x * velocity.x + velocity.z * velocity.z;
        double radiusLimit = Math.max(spec.minTurningRadius, speedSquared / Math.max(.1, spec.maxLateralAcceleration));
        double target = pivot ? Math.toRadians(spec.pivotYawRate) * width / (2 * radius * red)
                : ratio == 0 ? 0 : lever * width / (2 * Math.max(.1, radiusLimit) * ratio);
        // 倒车滑入原地转向时沿用同一次拉杆的横摆方向。松舵或反打后按原地规则选向。
        double side = Math.signum(owner.getCrossSteering());
        if (!canTurn || side != reverseLever) reverseLever = 0;
        if (canTurn && !pivot) reverseLever = ratio < 0 ? side : 0;
        target *= (pivot && reverseLever != 0 ? -side : side) * steerFactor;
        int selected = canTurn && !contrary && (pivot || !rest || direction != 0)
                ? steeringGear(aux.gearRatios, aux.getCurrentGear(), target) : -1;
        if (selected >= 0 && !main.isShifting() && !aux.isShifting() && selected != aux.getCurrentGear()
                && (steerDelay <= 0 || aux.gearRatios[aux.getCurrentGear()] * target <= 0 || wasPivot != pivot)) {
            aux.switchGear(selected);
            steerDelay = aux.attr.staticAttribute.switchTime + .12;
        }
        double steeringRatio = aux.gearRatios[aux.getCurrentGear()] * steerFactor;
        boolean turn = selected >= 0 && steeringRatio * target > 0
                && (!main.isShifting() || !aux.isProtectionOpen() || selected == aux.getCurrentGear());
        boolean syncTurn = diff * steeringRatio / red > 1 && aux.needsEngagementCheck();
        steer.shaft.inhibit = !turn || syncTurn;
        drive.shaft.inhibit = pivot || main.needsEngagementCheck() && mean * ratio / red > 1;
        owner.setCrossHolds(cross, pivot, !turn || syncTurn);
        boolean driving = !drive.shaft.inhibit && !main.isShifting() && main.isClutchRequested() && ratio != 0;
        boolean turning = !steer.shaft.inhibit && !aux.isShifting() && aux.isClutchRequested();
        // 共用曲轴只补转向支路消耗的扭矩，保留内阻减速。离合分离、松舵和制动时当步撤销。
        if (turning && !pivot && !wasPivot && steer.valid) {
            double load = steeringDemand(steer.impulse, group.frame.stepSeconds(), steeringSplit);
            steeringLoad += (load - steeringLoad) * dt / (.04 + dt);
            double speed = source.shaft.startSpeed;
            double full = engine.torqueAt(speed, 1, dt, true) - engine.torqueAt(speed, 0, dt, false);
            if (full > 0) command = Math.max(command, Math.min(1, steeringLoad / full));
        } else {
            steeringLoad = 0;
        }
        source.shaft.cut = !driving && !turning;
        source.shaft.creep = !brake && driving && direction == 0;
        if (!source.shaft.cut && !brake)
            source.shaft.command = (float) ShiftScore.limitOpening(command, source.shaft.startSpeed, red);
    }
}
