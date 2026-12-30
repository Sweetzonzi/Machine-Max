package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import com.jme3.bullet.joints.New6Dof;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.damage.SubPartArmor;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;
import jme3utilities.math.MyQuaternion;

import java.util.*;

import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.PowertrainWiring.Mount;
import static io.github.sweetzonzi.machine_max.common.mech.energy.powertrain.ShaftCircuit.*;

/**
 * 一个机械分量的选挡试算，包含暂时被空挡隔开的轴。物理线程在 finish 后采样。
 * 只保留最近一轮比较结果。实际控制与候选分时复用投影工作区，试算不修改实车。
 */
public final class ShiftPreview {
    public enum Reason {
        WAITING, REPLAY_MISMATCH, UNAVAILABLE, CONFLICT, PEDAL_OR_SHIFT, BRAKING, NO_DRIVE,
        UNSTABLE_CONTACT, TURNING, DIRECTION_UNAVAILABLE, PROTECTION, HOLD, IMPROVEMENT, ENGINE_BRAKE
    }
    private static final int BUDGET = 128;
    final PowertrainFrame frame;
    final PowertrainFrame.Reading[] nodes;
    final AbstractGroundControllerSubsystem[] controllers;
    final int[] sources, axles, boxes;
    final GearProjection model;
    private final Quaternion orientation = new Quaternion();
    private final Vector3f right = new Vector3f(), axis = new Vector3f();
    private final Vector3f forward = new Vector3f(), velocity = new Vector3f();
    private final WheelBoundary[] boundaries;

    // 只在接线或真实关节发生变化时找胎面。半径取当前激活形状，不能固定在初次采样值。
    private static final class WheelBoundary {
        final New6Dof joint;
        final SubPart[] tires;
        final SubPart sprocket;
        final double trackRadius;
        SubPart contact;

        WheelBoundary(Shaft shaft) {
            joint = shaft.joint;
            if (shaft.system() instanceof TrackDriverSubsystem track) {
                sprocket = track.drivenSubPart();
                trackRadius = track.getRollingRadius();
                tires = new SubPart[0];
            } else {
                sprocket = null;
                trackRadius = 0;
                var parts = new ArrayList<SubPart>();
                ((WheelDriverSubsystem) shaft.system()).forEachWheelCandidate(parts::add);
                tires = parts.toArray(SubPart[]::new);
            }
        }

        double sampleRadius() {
            if (sprocket != null) return trackRadius;
            double radius = 0;
            float nearest = Float.POSITIVE_INFINITY;
            contact = null;
            for (var tire : tires) {
                float r = tire.getMaxActiveWheelRadius();
                if (!(r > 0)) continue;
                radius = Math.max(radius, r);
                float distance = tire.wheelSupportContactDistance();
                if (distance < nearest) {
                    nearest = distance;
                    contact = tire;
                }
            }
            return radius;
        }

        boolean trackSupported() {
            var link = sprocket.trackLink;
            if (!SubPartArmor.hasLiveTrack(link)) return false;
            var members = link.members();
            for (int i = 0; i < members.size(); i++) if (members.get(i).isWheelSupported()) return true;
            return false;
        }
    }

    final double[] wheels, perMeter;
    private final double[] net, steady, rotor, capacity, sustained, opening, recommendedOpening;
    private final double[][] rows;
    private final double[] actualLocks;
    private final int[] current, trial, best;
    private final int[][] options;
    private final int[] count, cursor;
    private final double[] shiftDuration, starts, ends, freeTime;
    private final ShiftScore hold = new ShiftScore(), score = new ShiftScore(), winner = new ShiftScore();
    private AbstractGroundControllerSubsystem driver;
    private Reason reason = Reason.WAITING;
    private int direction, stages, candidates, firstBox;
    private long step;
    private boolean bounded;
    private double dt, horizon, floor, stableSeconds;
    private double gainError, torqueError, capacityError;
    private final double[] bestStarts;

    ShiftPreview(PowertrainFrame frame, List<Mount> group, AbstractGroundControllerSubsystem[] controllers) {
        this.frame = frame;
        this.controllers = controllers;
        int n = group.size();
        nodes = new PowertrainFrame.Reading[n];
        int locks = 0;
        Map<Mount, Integer> local = new IdentityHashMap<>();
        for (int i = 0; i < n; i++) {
            Mount m = group.get(i);
            local.put(m, i);
            nodes[i] = frame.readings[m.index];
            if (m.kind == Kind.DIFFERENTIAL) locks += Math.max(0, m.outputs.size() - 1);
        }
        int[][] targets = new int[n][];
        double[][] ratios = new double[n][];
        for (int i = 0; i < n; i++) {
            var outputs = group.get(i).outputs;
            targets[i] = new int[outputs.size()];
            ratios[i] = new double[outputs.size()];
            for (int j = 0; j < outputs.size(); j++) {
                var edge = outputs.get(j);
                targets[i][j] = local.getOrDefault(edge.destination, -1);
                ratios[i][j] = edge.ratio;
            }
        }
        sources = indices(Kind.SOURCE);
        axles = indices(Kind.AXLE);
        boxes = indices(Kind.GEAR);
        model = new GearProjection(targets, ratios, axles);
        int a = axles.length, s = sources.length, b = boxes.length;
        wheels = new double[a];
        boundaries = new WheelBoundary[a];
        perMeter = new double[a];
        net = new double[s];
        steady = new double[s];
        rotor = new double[s];
        opening = new double[s];
        recommendedOpening = new double[s];
        freeTime = new double[s];
        rows = new double[s + locks][a];
        actualLocks = new double[locks];
        capacity = new double[rows.length];
        sustained = new double[rows.length];
        current = new int[b];
        trial = new int[b];
        best = new int[b];
        options = new int[b][];
        for (int i = 0; i < b; i++) options[i] = new int[box(i).gearRatios.length + 1];
        count = new int[b];
        cursor = new int[b];
        shiftDuration = new double[b];
        starts = new double[b];
        ends = new double[b];
        bestStarts = new double[b];
    }

    private int[] indices(Kind kind) {
        int size = 0;
        for (var r : nodes) if (r.mount.kind == kind) size++;
        int[] result = new int[size];
        for (int i = 0, j = 0; i < nodes.length; i++) if (nodes[i].mount.kind == kind) result[j++] = i;
        return result;
    }

    boolean contains(Object system) {
        for (var node : nodes) if (node.mount.system == system) return true;
        return false;
    }

    GearboxSubsystem box(int i) { return (GearboxSubsystem) nodes[boxes[i]].mount.system; }
    void restart() { stableSeconds = 0; }
    public Reason reason() { return frame.observing() ? reason : Reason.WAITING; }
    public long worldStep() { return step; }
    public int evaluated() { return candidates; }
    public int stages() { return stages; }
    public boolean bounded() { return bounded; }
    public double maxGainError() { return gainError; }
    public double maxTorqueError() { return torqueError; }
    public double maxCapacityError() { return capacityError; }
    public double holdImpulse() { return hold.impulse; }
    public double predictedImpulse() { return winner.impulse; }
    public double slipHeat() { return winner.heat; }
    public boolean divergingSlip() { return winner.diverging; }
    public double impulseUncertainty() { return winner.uncertainty; }
    public double predictedOutage() { return winner.outage; }

    /** 挡位表下标。非本组或读数失效返回 -1。 */
    public int suggestedGear(GearboxSubsystem gearbox) {
        if (frame.observing()) for (int i = 0; i < boxes.length; i++) if (box(i) == gearbox) return best[i];
        return -1;
    }

    public double shiftStart(GearboxSubsystem gearbox) {
        if (frame.observing()) for (int i = 0; i < boxes.length; i++)
            if (box(i) == gearbox && best[i] != current[i]) return bestStarts[i];
        return Double.NaN;
    }

    /** 建议的电机轴向开度，未能验证方向时不可用。 */
    public double suggestedOpening(MotorSubsystem motor) {
        if (frame.observing()) for (int i = 0; i < sources.length; i++)
            if (nodes[sources[i]].mount.system == motor) return recommendedOpening[i];
        return Double.NaN;
    }

    private void remember() {
        winner.copy(score);
        System.arraycopy(trial, 0, best, 0, boxes.length);
        System.arraycopy(starts, 0, bestStarts, 0, boxes.length);
        System.arraycopy(opening, 0, recommendedOpening, 0, opening.length);
    }

    void loadPaths() {
        for (int i = 0; i < nodes.length; i++) {
            var node = nodes[i];
            var shaft = node.shaft;
            boolean gear = node.mount.kind == Kind.GEAR;
            boolean usable = shaft != null && !shaft.conflict && shaft.connection == State.READY
                    && (gear ? shaft.gearReady && shaft.edges.length == 1 && shaft.edges[0] == State.READY
                    : shaft.available == State.READY);
            model.gear[i] = usable ? 1 : 0;
            if (usable) for (int j = 0; j < model.released[i].length; j++)
                model.released[i][j] = shaft.released(j);
        }
    }

    private boolean project(boolean replay, double time) {
        loadPaths();
        for (int i = 0; i < boxes.length; i++) {
            int node = boxes[i];
            if (model.gear[node] == 0) continue;
            if (replay || trial[i] == current[i]) model.gear[node] = nodes[node].shaft.ratio;
            else if (time < starts[i]) model.gear[node] = nodes[node].shaft.ratio;
            else model.gear[node] = time < ends[i] ? 0 : box(i).gearRatios[trial[i]];
        }
        for (int i = 0; i < axles.length; i++) {
            var a = nodes[axles[i]];
            wheels[i] = replay ? a.shaft.priorSpeed : a.speed;
        }
        return model.solve(wheels);
    }

    // 限滑的首出口随转向离合释放而变化。实际提交按上次轴速采样，候选按新机构折算。
    private boolean locks(boolean replay) {
        int row = sources.length;
        Arrays.fill(capacity, row, capacity.length, 0);
        if (replay) Arrays.fill(actualLocks, 0);
        for (int i = 0; i < nodes.length; i++) {
            if (!(nodes[i].mount.system instanceof TransmissionSubsystem diff) || !model.connected[i]) continue;
            double mean = replay ? nodes[i].shaft.priorSpeed : model.speed[i];
            int first = -1;
            double spread = 0;
            for (int j = 0; j < model.targets[i].length; j++) {
                if (model.released[i][j]) continue;
                if (first < 0) first = j;
                int target = model.targets[i][j];
                double speed = replay ? nodes[target].shaft.priorSpeed : model.speed[target];
                spread = Math.max(spread, Math.abs(speed * model.ratios[i][j] - mean));
            }
            if (first < 0) continue;
            double fraction = diff.previewLockFraction(mean, spread);
            for (int j = first + 1; j < model.targets[i].length; j++) {
                if (model.released[i][j]) continue;
                int left = model.targets[i][first], right = model.targets[i][j];
                double limit = diff.attr.staticAttribute.lockTorque;
                for (int w = 0; w < wheels.length; w++) {
                    double gain = model.ratios[i][first] * model.gains[left][w]
                            - model.ratios[i][j] * model.gains[right][w];
                    rows[row][w] = gain;
                }
                if (!Double.isFinite(limit)) return false;
                if (replay) {
                    var r = nodes[i];
                    if (!r.valid) return false;
                    int lock = r.graph.lockRow(r.shaft, r.mount.outputs.get(j).slot);
                    if (lock < 0) return false;
                    actualLocks[row - sources.length] = r.graph.lockCapacity(lock);
                }
                capacity[row++] = limit * fraction;
            }
        }
        return true;
    }

    private double torque(int i, double speed, double command) {
        var s = nodes[sources[i]].shaft;
        if (s.system() instanceof EngineSubsystem engine)
            return engine.torqueAt(speed, command, dt, engine.isActive());
        return ((MotorSubsystem) s.system()).torqueAt(speed, command, dt, s.energy);
    }

    /** 物理线程用同一份源矩和变速箱接合指令核对现挡。
     * @return 增益、扭矩和摩擦容量均与实交相符时为真
     */
    private boolean replay() {
        gainError = torqueError = capacityError = 0;
        if (!project(true, 0) || !locks(true)) return false;
        for (int i = 0; i < sources.length; i++) {
            int node = sources[i];
            var r = nodes[node];
            var source = (ITorqueProvider) r.mount.system;
            double torque = torque(i, r.start, r.shaft.opening);
            double request = model.connected[node] ? r.shaft.clutchRequest(r.start, torque, dt, r.shaft.spinUpTorque) : 0;
            torqueError = Math.max(torqueError, Math.abs(torque - r.torque));
            capacityError = Math.max(capacityError, Math.abs(request - r.request));
            rows[i] = model.gains[node];
            capacity[i] = model.connected[node] ? request : 0;
            if (model.connected[node] != (r.row >= 0)) return false;
            for (int w = 0; w < wheels.length; w++) {
                double gain = frame.gain(source, (IDriveAxle) nodes[axles[w]].mount.system);
                gainError = Math.max(gainError, Math.abs(gain - rows[i][w]));
            }
        }
        for (int i = 0; i < sources.length; i++) {
            var s = nodes[sources[i]].shaft;
            double sum = 0;
            if (model.connected[sources[i]] && s.inputClutch != null) {
                for (int j = 0; j < sources.length; j++) {
                    var other = nodes[sources[j]].shaft;
                    if (other.inputClutch == s.inputClutch)
                        sum += Math.abs(other.inputRatio / s.inputRatio) * capacity[j];
                }
            }
            capacityError = Math.max(capacityError, Math.abs(sum - nodes[sources[i]].capacity));
        }
        for (int i = 0; i < actualLocks.length; i++)
            capacityError = Math.max(capacityError, Math.abs(capacity[sources.length + i] - actualLocks[i]));
        return gainError <= 1e-8 && torqueError <= 1e-6 && capacityError <= 1e-6;
    }

    private double projection(double[] row) {
        double sum = 0;
        for (int w = 0; w < wheels.length; w++) sum += row[w] * perMeter[w];
        return direction * sum;
    }

    /**
     * 物理线程评估一个接通状态，轮速保持固定。
     * @param time 距试算起点的秒数
     * @param duration 本阶段持续秒数
     * @param last 是否为最后一段
     * @return 候选通路可用且冲量、热量均有限时为真
     */
    private boolean stage(double time, double duration, boolean last) {
        if (stages >= BUDGET) {
            bounded = true;
            return false;
        }
        stages++;
        if (!project(false, time) || !locks(false)) return false;
        boolean downshift = boxes.length == 1 && last && current[0] != trial[0]
                && Math.abs(box(0).gearRatios[trial[0]]) > Math.abs(box(0).gearRatios[current[0]]);
        System.arraycopy(capacity, sources.length, sustained, sources.length, capacity.length - sources.length);
        for (int i = 0; i < sources.length; i++) {
            int node = sources[i];
            var r = nodes[node];
            var system = r.mount.system;
            var engine = system instanceof EngineSubsystem e ? e : null;
            double inertia = sourceInertia(i);
            double sync = model.speed[node];
            rows[i] = model.gains[node];
            double cmd = r.shaft.opening;
            boolean controlled = driver != null && driver.controlsSource((ITorqueProvider) system);
            if (controlled) cmd = driver.actualThrottle;
            double red = engine != null ? engine.RED_LINE_SPEED : ((MotorSubsystem) system).RED_LINE_SPEED;
            if (!model.connected[node]) {
                freeTime[i] += duration;
                opening[i] = capacity[i] = sustained[i] = 0;
                // 不能把断轴、奇异支路或共箱断流当成永久摘除一个负载的手段。
                if (last && r.row >= 0) return false;
                continue;
            }
            if (system.isActive()) {
                if (Math.abs(sync) > (downshift ? DriveGroup.RECOVER * red : red) || engine != null && sync < -2) return false;
                if (controlled && cmd != 0) {
                    cmd = ShiftScore.driveOpening(rows[i], perMeter, direction, engine == null, cmd);
                    if (!Double.isFinite(cmd)) return false;
                }
            }
            opening[i] = cmd;
            double speed = r.speed;
            if (freeTime[i] > 0) {
                double coast = torque(i, speed, 0) * freeTime[i] / inertia;
                speed += Math.copySign(Math.min(Math.abs(coast), Math.abs(speed)), coast);
            }
            rotor[i] = speed;
            // 候选挡位与实速分别限转。回放使用本步已执行的开度，避免重复限转。
            net[i] = torque(i, speed, controlled ? ShiftScore.limitOpening(cmd, speed, red) : cmd);
            steady[i] = torque(i, sync, controlled ? ShiftScore.limitOpening(cmd, sync, red) : cmd);
            double spinUp = downshift && controlled && engine != null
                    ? ShiftScore.spinUp(speed, sync, engine.IDLE_SPEED, inertia, ShiftScore.SYNC_SECONDS) : 0;
            capacity[i] = r.shaft.clutchRequest(speed, net[i], dt, spinUp);
            sustained[i] = r.shaft.clutchRequest(sync, steady[i], dt, 0);
            if (!Double.isFinite(capacity[i]) || !Double.isFinite(sustained[i])) return false;
        }
        boolean drives = false;
        for (int i = 0; i < sources.length; i++)
            drives |= projection(rows[i]) * opening[i] > 0
                    && (nodes[sources[i]].shaft.inputClutch == null || capacity[i] > 0
                    || downshift && net[i] > 0 && sustained[i] > 0);
        if (!drives) score.outage += duration;
        if (last && !drives) return false;
        for (int i = 0; i < sources.length; i++) {
            if (!model.connected[sources[i]]) continue;
            var owner = nodes[sources[i]].shaft;
            double inertia = sourceInertia(i);
            double gain = projection(rows[i]);
            double sync = model.speed[sources[i]];
            if (owner.inputClutch == null) {
                score.addRigid(gain, rotor[i], sync, inertia, steady[i], duration);
                continue;
            }
            // 统一折到首个接通的输入轴。共轴转子只产生一次离合滑磨。
            double momentum = inertia * rotor[i];
            double torque = net[i], limit = capacity[i], held = steady[i], holdLimit = sustained[i];
            boolean lead = true;
            for (int j = 0; j < sources.length; j++) {
                if (j == i || !model.connected[sources[j]]) continue;
                var other = nodes[sources[j]].shaft;
                if (other.inputClutch != owner.inputClutch) continue;
                if (j < i) {
                    lead = false;
                    break;
                }
                double ratio = other.inputRatio / owner.inputRatio;
                double reflected = sourceInertia(j) * ratio;
                momentum += reflected * rotor[j];
                inertia += reflected * ratio;
                torque += ratio * net[j];
                held += ratio * steady[j];
                limit += Math.abs(ratio) * capacity[j];
                holdLimit += Math.abs(ratio) * sustained[j];
            }
            if (lead) score.addSource(gain, momentum / inertia, sync, inertia, torque, limit, held, holdLimit, duration);
        }
        for (int i = sources.length; i < rows.length; i++)
            score.uncertainty += Math.abs(projection(rows[i])) * Math.max(capacity[i], sustained[i]) * duration;
        return Double.isFinite(score.impulse) && Double.isFinite(score.heat);
    }

    /**
     * 物理线程读取候选挡使用的转子惯量。
     * @param index 动力源序号，范围为本组动力源数组下标
     * @return 当前动力源的转动惯量，kg·m²
     */
    private double sourceInertia(int index) {
        var system = nodes[sources[index]].mount.system;
        return system instanceof EngineSubsystem e ? e.attr.staticAttribute.inertia
                : ((MotorSubsystem) system).attr.staticAttribute.inertia;
    }

    private boolean evaluate(int delayed, double delay) {
        score.reset();
        Arrays.fill(freeTime, 0);
        for (int i = 0; i < boxes.length; i++) {
            starts[i] = i == delayed ? delay : 0;
            ends[i] = starts[i] + (trial[i] == current[i] ? 0 : shiftDuration[i]);
        }
        double t = 0;
        while (t < horizon) {
            double end = horizon;
            for (double e : ends) if (e > t) end = Math.min(end, e);
            boolean last = end == horizon;
            if (last) for (double e : ends) if (e >= horizon) return false;
            if (!stage(t, end - t, last)) return false;
            t = end;
        }
        return true;
    }

    private void compare(int delayed, double delay, boolean holdFeasible) {
        if (!evaluate(delayed, delay)) return;
        if (holdFeasible && !score.beats(hold, floor)) return;
        double difference = score.impulse - score.uncertainty - (winner.impulse - winner.uncertainty);
        if (difference > 1e-8 || Math.abs(difference) <= 1e-8
                && (score.heat < winner.heat || score.heat == winner.heat && score.outage < winner.outage)) {
            remember();
            reason = holdFeasible ? Reason.IMPROVEMENT : Reason.PROTECTION;
        }
    }

    private void testCandidate(boolean holdFeasible) {
        candidates++;
        compare(-1, 0, holdFeasible);
        int first = -1, second = -1;
        for (int i = 0; i < trial.length; i++) if (trial[i] != current[i]) {
            if (first < 0) first = i;
            else if (second < 0) second = i;
            else return;
        }
        if (second >= 0) {
            compare(second, shiftDuration[first], holdFeasible);
            compare(first, shiftDuration[second], holdFeasible);
        }
    }

    private void search(boolean holdFeasible) {
        // 保挡已评。先覆盖单箱，再枚举成对及多箱联动。大组按组内顺序轮换起点。
        for (int delta = 1; delta <= 2; delta++) {
            for (int k = 0; k < boxes.length; k++) {
                int i = (firstBox + k) % boxes.length;
                for (int a = 1; a < count[i]; a++) {
                    trial[i] = options[i][a];
                    if (delta == 1) testCandidate(holdFeasible);
                    else for (int l = k + 1; l < boxes.length; l++) {
                        int j = (firstBox + l) % boxes.length;
                        for (int b = 1; b < count[j]; b++) {
                            trial[j] = options[j][b];
                            testCandidate(holdFeasible);
                            if (bounded) return;
                        }
                        trial[j] = current[j];
                    }
                    if (bounded) return;
                }
                trial[i] = current[i];
            }
        }
        if (boxes.length < 3) return;
        Arrays.fill(cursor, 0);
        while (!bounded) {
            int at = 0;
            while (at < boxes.length && ++cursor[at] == count[at]) cursor[at++] = 0;
            if (at == boxes.length) break;
            int changed = 0;
            for (int i = 0; i < boxes.length; i++) {
                trial[i] = options[i][cursor[i]];
                if (cursor[i] != 0) changed++;
            }
            if (changed >= 3) testCandidate(holdFeasible);
        }
    }

    /**
     * 物理线程枚举可执行的挡位。单箱大油门允许同向跨挡降挡，仍需比较换挡断流和离合滑磨。
     * @param i 组内变速箱下标
     * @param allowAll 起步时允许选取任意方向
     */
    private void choices(int i, boolean allowAll) {
        var box = box(i);
        count[i] = 1;
        options[i][0] = current[i];
        if (driver == null || !driver.permitsShift(box) || !box.isActive()) return;
        double[] ratios = box.gearRatios;
        double now = ratios[current[i]];
        boolean kickdown = boxes.length == 1 && Math.abs(driver.actualThrottle) >= .7;
        int higher = -1, lower = -1;
        for (int g = 0; g < ratios.length; g++) {
            double ratio = ratios[g];
            if (g == current[i] || ratio == 0 || !Double.isFinite(ratio)) continue;
            if (allowAll || now == 0) options[i][count[i]++] = g;
            else if (ratio * now > 0) {
                if (Math.abs(ratio) < Math.abs(now)
                        && (higher < 0 || Math.abs(ratio) > Math.abs(ratios[higher]))) higher = g;
                if (Math.abs(ratio) > Math.abs(now)) {
                    if (kickdown) options[i][count[i]++] = g;
                    else if (lower < 0 || Math.abs(ratio) < Math.abs(ratios[lower])) lower = g;
                }
            }
        }
        if (higher >= 0) options[i][count[i]++] = higher;
        if (lower >= 0) options[i][count[i]++] = lower;
    }

    /**
     * 物理线程读取同一驾驶者、方向和起始挡位的建议。
     * @param control 当前驾驶控制器
     * @param gear 当前单箱挡位表下标
     * @return 牵引或反拖目标下标，条件失效时为 -1
     */
    int proposal(AbstractGroundControllerSubsystem control, int gear) {
        if (!frame.observing() || driver != control || current[0] != gear
                || direction != control.requestedDirection()) return -1;
        return reason == Reason.IMPROVEMENT || reason == Reason.ENGINE_BRAKE ? best[0] : -1;
    }

    void orient(AbstractGroundControllerSubsystem control) {
        control.getSubPart().body.getPhysicsRotation(orientation);
        MyQuaternion.rotate(orientation, Vector3f.UNIT_X, right);
    }

    double radius(int i) {
        var shaft = nodes[axles[i]].shaft;
        var boundary = boundaries[i];
        if (boundary == null || boundary.joint != shaft.joint) {
            boundary = boundaries[i] = new WheelBoundary(shaft);
            stableSeconds = 0;
        }
        double radius = boundary.sampleRadius();
        if (!(radius > 0) || !Double.isFinite(radius)) return Double.NaN;
        boundary.joint.getAxis(0, axis);
        double alignment = -right.dot(axis);
        if (!Double.isFinite(alignment) || Math.abs(alignment) < .1) return Double.NaN;
        perMeter[i] = alignment / radius;
        return radius;
    }

    /**
     * 物理线程在停车预选前核实车体实速与轮端支承，避免侧滑或悬空锁轮触发换挡。
     * @param control 负责当前动力组的车控
     * @return 车体速度低于 0.5 m/s 且各驱动轮有支承时为真
     */
    boolean atRest(AbstractGroundControllerSubsystem control) {
        if (!(control.getSubPart().body.getLinearVelocity(velocity).lengthSquared() < .25)) return false;
        for (var b : boundaries)
            if (b == null || (b.sprocket == null ? b.contact == null : !b.trackSupported())) return false;
        return true;
    }

    /**
     * 物理线程求所有受控内燃机中最高的同步转速占比，怠速为零、红线为一。
     * @return 可用转速占比，低于怠速取零。无发动机反拖路径、反转或电机超速时返回正无穷
     */
    private double overrunSpeed() {
        double highest = -1;
        for (int s : sources) {
            var system = nodes[s].mount.system;
            if (!system.isActive() || !model.connected[s]) continue;
            double speed = model.speed[s];
            if (system instanceof EngineSubsystem engine) {
                if (speed < 0 || !driver.controlsSource(engine)) return Double.POSITIVE_INFINITY;
                highest = Math.max(highest, Math.max(0, (speed - engine.IDLE_SPEED)
                        / (engine.RED_LINE_SPEED - engine.IDLE_SPEED)));
            } else if (Math.abs(speed) > DriveGroup.RECOVER * ((MotorSubsystem) system).RED_LINE_SPEED) {
                return Double.POSITIVE_INFINITY;
            }
        }
        return highest < 0 ? Double.POSITIVE_INFINITY : highest;
    }

    /**
     * 物理线程核对当前踏板与最近的支承观察窗，供反拖降挡与松刹后的离合恢复使用。
     * @param control 本步有控制权的车控
     * @return 同一驾驶者松油、未急刹且稳定直行时为真
     */
    boolean permitsOverrun(AbstractGroundControllerSubsystem control) {
        return driver == control && control.requestedDirection() == 0 && control.actualHandBrake <= .01
                && control.actualBrake < .65 && Math.abs(control.actualSteering) <= .15 && stableSeconds >= .15;
    }

    /**
     * 物理线程在单箱滑行或缓刹时选同向低挡。按实测轮速投影全部动力源，预留重新接合余量。
     * @return 有可执行的低挡时给出发动机制动建议，否则保持当前踏板状态
     */
    private Reason overrun() {
        Reason holdReason = driver.actualBrake > .01 ? Reason.BRAKING : Reason.NO_DRIVE;
        if (boxes.length != 1 || !permitsOverrun(driver)) return holdReason;
        var box = box(0);
        double now = box.gearRatios[current[0]];
        if (now == 0 || !driver.permitsShift(box) || !box.isClutched() || box.isShifting()
                || !model.connected[boxes[0]]) return holdReason;
        // 松油时保留滑行距离，轻踩脚刹时提高目标转速。短时滑磨的实转速不参与选挡。
        double threshold = .20 + .16 * Math.min(1, driver.actualBrake / .2);
        for (int i = 0; i < axles.length; i++) wheels[i] = nodes[axles[i]].speed;
        if (!model.solve(wheels)) return Reason.UNAVAILABLE;
        double speed = overrunSpeed();
        if (speed >= threshold) return holdReason;
        double strongest = Math.abs(now);
        for (int i = 0; i < box.gearRatios.length; i++) {
            double ratio = box.gearRatios[i];
            if (now * ratio <= 0 || Math.abs(ratio) <= strongest) continue;
            if (candidates >= BUDGET) {
                bounded = true;
                break;
            }
            candidates++;
            model.gear[boxes[0]] = ratio;
            if (!model.solve(wheels)) continue;
            double target = overrunSpeed();
            if (!(target > speed && target <= threshold + .20)) continue;
            strongest = Math.abs(ratio);
            best[0] = i;
            bestStarts[0] = 0;
        }
        return best[0] != current[0] ? Reason.ENGINE_BRAKE : holdReason;
    }

    /**
     * 物理线程校验已解步并按踏板意图选择反拖或牵引候选。
     * @param elapsed 距上次采样的秒数，正值
     * @return 选挡建议或无法给出建议的原因
     */
    private Reason assess(double elapsed) {
        if (!frame.current()) return Reason.WAITING;
        for (var r : nodes) {
            if (r.shaft == null || r.shaft.conflict || r.state == State.INVALID || r.state == State.CYCLE)
                return Reason.UNAVAILABLE;
            if (!r.valid && (r.mount.kind == Kind.AXLE || r.mount.kind == Kind.SOURCE)) return Reason.WAITING;
        }
        if (!replay()) return Reason.REPLAY_MISMATCH;
        for (int i = 0; i < boxes.length; i++)
            if (current[i] < 0 || current[i] >= box(i).gearRatios.length) return Reason.UNAVAILABLE;
        driver = null;
        for (var ctrl : controllers) {
            if (!ctrl.hasDriveInput()) continue;
            for (int source : sources) if (ctrl.controlsSource((ITorqueProvider) nodes[source].mount.system)) {
                if (driver != null && driver != ctrl) return Reason.CONFLICT;
                driver = ctrl;
            }
        }
        if (driver == null) {
            stableSeconds = 0;
            return Reason.NO_DRIVE;
        }
        direction = driver.requestedDirection();
        double speed = driver.speed;
        orient(driver);
        boolean stable = true, launch = Math.abs(speed) < .5;
        floor = 0;
        for (int i = 0; i < wheels.length; i++) {
            var node = nodes[axles[i]];
            double radius = radius(i);
            if (!Double.isFinite(radius)) return Reason.UNAVAILABLE;
            var boundary = boundaries[i];
            double alignment = perMeter[i] * radius;
            double rolling = node.speed * radius;
            launch &= Math.abs(rolling) < 1;
            if (boundary.sprocket == null) {
                stable &= boundary.contact != null && boundary.contact.wheelSlip(axis, forward, velocity) < .25;
            } else {
                stable &= boundary.trackSupported()
                        && Math.abs(rolling * alignment - speed) < Math.max(.5, .25 * Math.abs(speed));
            }
        }
        stableSeconds = stable ? stableSeconds + elapsed : 0;
        if (direction == 0) return launch ? Reason.NO_DRIVE : overrun();
        if (driver.actualBrake > .01 || driver.actualHandBrake > .01
                || !launch && speed * direction < 0) return Reason.BRAKING;
        if (Math.abs(driver.actualSteering) > .15) return Reason.TURNING;
        horizon = 1;
        for (int i = 0; i < boxes.length; i++) {
            var box = box(i);
            if (box.isShifting() || !box.isClutched()) return Reason.PEDAL_OR_SHIFT;
            shiftDuration[i] = box.shiftSteps(dt) * dt;
            horizon = Math.max(horizon, shiftDuration[i] + .5);
            choices(i, launch);
        }
        for (int i = 0; i < sources.length; i++) {
            var system = nodes[sources[i]].mount.system;
            double peak = system instanceof EngineSubsystem engine ? engine.MAX_TORQUE
                    : ((MotorSubsystem) system).attr.staticAttribute.curve.maxTorque;
            floor += peak * Math.abs(projection(model.gains[sources[i]]));
        }
        floor *= horizon * .01;
        candidates++;
        boolean feasible = evaluate(-1, 0);
        if (feasible) {
            hold.copy(score);
            remember();
        } else winner.impulse = Double.NEGATIVE_INFINITY;
        // 不可信支承只展示现挡，不根据空转轮速建议升挡。
        if (!stable || stableSeconds < .15) return Reason.UNSTABLE_CONTACT;
        reason = feasible ? Reason.HOLD : Reason.DIRECTION_UNAVAILABLE;
        search(feasible);
        if (bounded && boxes.length > 0) firstBox = (firstBox + 1) % boxes.length;
        if (!Double.isFinite(winner.impulse)) winner.impulse = Double.NaN;
        return reason;
    }

    void sample(double elapsed) {
        step = frame.worldStep();
        dt = frame.stepSeconds();
        stages = candidates = 0;
        bounded = false;
        hold.reset();
        winner.reset();
        hold.impulse = winner.impulse = gainError = torqueError = capacityError = Double.NaN;
        Arrays.fill(recommendedOpening, Double.NaN);
        Arrays.fill(bestStarts, Double.NaN);
        for (int i = 0; i < boxes.length; i++) current[i] = best[i] = trial[i] = box(i).getCurrentGear();
        reason = assess(elapsed);
        if (reason != Reason.HOLD && reason != Reason.IMPROVEMENT && reason != Reason.PROTECTION
                && !Double.isFinite(winner.impulse)) winner.impulse = Double.NaN;
        if (reason == Reason.UNAVAILABLE || reason == Reason.WAITING || reason == Reason.REPLAY_MISMATCH)
            stableSeconds = 0;
        if (PowertrainTrace.isEnabled()) log();
    }

    private void log() {
        var system = nodes[sources[0]].mount.system;
        for (int i = 0; i < boxes.length; i++)
            PowertrainTrace.log(system.getLevel(), system.physicsTickCount, 1, "shift-box",
                    "{} worldStep={} box={} actual={} suggested={} startS={} state={} in={} out={}",
                    nodes[boxes[i]].mount.key, step, i, current[i], best[i], shiftStart(box(i)),
                    frame.state(box(i)), frame.boxInputOmega(box(i)), frame.boxOutputOmega(box(i)));
        for (int a : axles) {
            var axle = (IDriveAxle) nodes[a].mount.system;
            PowertrainTrace.log(system.getLevel(), system.physicsTickCount, 1, "shift-axle",
                    "{} worldStep={} state={} drive={} lock={} brake={} net={}",
                    nodes[a].mount.key, step, frame.state(axle), frame.driveImpulse(axle), frame.lockTransfer(axle),
                    frame.brakeImpulse(axle), frame.netImpulse(axle));
            for (int i = 0; i < sources.length; i++) {
                var source = (ITorqueProvider) nodes[sources[i]].mount.system;
                PowertrainTrace.log(system.getLevel(), system.physicsTickCount, 1, "shift-path",
                        "{} to={} worldStep={} source={} gain={} direct={} slip={} limit={} clutch={}",
                        nodes[sources[i]].mount.key, nodes[a].mount.key, step, i, frame.gain(source, axle),
                        frame.driveImpulseFrom(source, axle), frame.sourceSlip(source), frame.clutchLimit(source),
                        frame.clutchImpulse(source));
            }
        }
        PowertrainTrace.log(system.getLevel(), system.physicsTickCount, 1, "shift-preview",
                "{} worldStep={} reason={} actual={} suggested={} starts={} motorOrEngine={} holdNs={} predictedNs={} heatJ={} diverging={} uncertaintyNs={} outageS={} tried={} stages={} bounded={} errorK={} errorTorque={} errorLimit={}",
                nodes[sources[0]].mount.key, step, reason, Arrays.toString(current), Arrays.toString(best),
                Arrays.toString(bestStarts), Arrays.toString(recommendedOpening), hold.impulse, winner.impulse,
                winner.heat, winner.diverging, winner.uncertainty, winner.outage, candidates, stages, bounded, gainError, torqueError, capacityError);
    }
}
