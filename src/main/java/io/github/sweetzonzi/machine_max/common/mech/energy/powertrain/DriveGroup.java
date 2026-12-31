package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;

/**
 * 同一组源与轮端的物理步控制。接线变化时随帧更换，持有的候选只在本组内有效。
 * 试算给出普通换挡建议，执行前用本步的关节、轮速、权限和踏板重新检查。
 */
final class DriveGroup {
    // 轮速随接地、反拖快速变化。留出一个物理子步的裕量，恢复阈值更低，避免反复接合。
    private static final double PROTECT = .95;
    static final double RECOVER = .92;

    final ShiftPreview preview;
    private final CrossDriveControl cross;
    private final GearProjection model;
    private final PowertrainFrame.Reading[] nodes;
    private final int[] boxes, sources;
    private AbstractGroundControllerSubsystem driver;
    private boolean ready, stopped;
    private double minRolling, maxRolling, cooldown, syncRemaining;
    private int pending = -1;
    private int lastDirection;

    DriveGroup(ShiftPreview preview) {
        this.preview = preview;
        cross = CrossDriveControl.bind(preview);
        model = preview.model;
        nodes = preview.nodes;
        boxes = preview.boxes;
        sources = preview.sources;
    }

    /** 物理线程采样控制归属、已安装的速比、实时轮速和行驶方向。 */
    void prepareControl() {
        if (preview.dual) {
            if (cross != null) cross.prepare();
            return;
        }
        var previous = driver;
        driver = null;
        boolean conflict = false;
        for (var ctrl : preview.controllers) {
            if (!ctrl.hasDriveInput()) continue;
            for (int s : sources) if (ctrl.controlsSource((ITorqueProvider) nodes[s].mount.system)) {
                if (driver != null && driver != ctrl) conflict = true;
                driver = ctrl;
            }
        }
        if (conflict) driver = null;
        if (previous != driver || driver == null) {
            pending = -1;
            syncRemaining = 0;
        }
        ready = false;
        if (driver == null) {
            boolean needsCheck = false;
            for (int i = 0; i < boxes.length; i++) {
                var box = preview.box(i);
                needsCheck |= box.needsEngagementCheck() || box.isProtectionOpen();
            }
            if (!needsCheck) return;
        }
        for (var node : nodes) if (node.shaft == null || !node.shaft.current()) return;
        preview.loadPaths();
        for (int i = 0; i < boxes.length; i++) {
            var gear = preview.box(i);
            if (model.gear[boxes[i]] != 0) model.gear[boxes[i]] = gear.gearRatios[gear.getCurrentGear()];
        }
        if (driver != null) preview.orient(driver);
        minRolling = maxRolling = 0;
        for (int i = 0; i < preview.axles.length; i++) {
            int axle = preview.axles[i];
            if (model.gear[axle] == 0) {
                preview.wheels[i] = preview.perMeter[i] = 0;
                continue;
            }
            double omega = ((IDriveAxle) nodes[axle].mount.system).getRollingSpeed();
            if (!Double.isFinite(omega)) return;
            preview.wheels[i] = omega;
            if (driver == null) continue;
            double radius = preview.radius(i);
            if (!Double.isFinite(radius)) return;
            double rolling = omega * radius * Math.signum(preview.perMeter[i]);
            minRolling = Math.min(minRolling, rolling);
            maxRolling = Math.max(maxRolling, rolling);
        }
        ready = model.solve(preview.wheels);
        if (!ready || driver == null) return;
        stopped = Math.abs(driver.speed) < .5 && minRolling > -1 && maxRolling < 1;
        if (boxes.length != 0) for (int s : sources) {
            if (!model.connected[s] || !driver.controlsSource((ITorqueProvider) nodes[s].mount.system)) continue;
            double sign = opening(s, 1, true);
            if (Double.isFinite(sign)) driver.acceptManualDirection((int) sign);
        }
    }

    private double opening(int source, int direction, boolean reversible) {
        return ShiftScore.driveOpening(model.gains[source], preview.perMeter, direction, reversible, 1);
    }

    private static double redLine(AbstractSubsystem system) {
        return system instanceof EngineSubsystem engine ? engine.RED_LINE_SPEED : ((MotorSubsystem) system).RED_LINE_SPEED;
    }

    /** 以轮速反算同步转速。空载转子和离合滑磨时的实速由源自身另行限矩。 */
    private double peak() {
        double peak = 0;
        for (int s : sources) {
            var system = nodes[s].mount.system;
            if (model.connected[s] && system.isActive())
                peak = Math.max(peak, Math.abs(model.speed[s]) / redLine(system));
        }
        return peak;
    }

    private boolean canDrive(int direction) {
        boolean driven = false;
        for (int s : sources) {
            var system = nodes[s].mount.system;
            if (!system.isActive() || !driver.controlsSource((ITorqueProvider) system)) continue;
            if (!model.connected[s] || !Double.isFinite(opening(s, direction, system instanceof MotorSubsystem)))
                return false;
            driven = true;
        }
        return driven;
    }

    private boolean project(int gear) {
        model.gear[boxes[0]] = preview.box(0).gearRatios[gear];
        return model.solve(preview.wheels);
    }

    /**
     * 物理线程选择可用低挡。停车预选只在同方向挡位内搜索，保护时只减小速比。
     * @param box 唯一受控变速箱
     * @param direction 车体方向，正负一指前后，零指保持机械方向
     * @param protection 是否因超速触发
     * @return 安全目标下标，无解时返回现挡
     */
    private int lowGear(GearboxSubsystem box, int direction, boolean protection) {
        int current = box.getCurrentGear(), best = current;
        double ratio = box.gearRatios[current], strongest = 0;
        boolean keepSign = protection || direction == 0 || ratio != 0 && canDrive(direction);
        if (direction == 0 && !protection) strongest = Math.abs(ratio);
        for (int i = 0; i < box.gearRatios.length; i++) {
            double candidate = box.gearRatios[i];
            if (Math.abs(candidate) <= strongest || !Double.isFinite(candidate)) continue;
            if (keepSign && ratio * candidate <= 0) continue;
            if (protection && Math.abs(candidate) >= Math.abs(ratio)) continue;
            if (!project(i) || !model.connected[boxes[0]] || peak() > RECOVER) continue;
            if (!protection && direction != 0 && !canDrive(direction)) continue;
            strongest = Math.abs(candidate);
            best = i;
        }
        return best;
    }

    /**
     * 物理线程按保护、停车预选及行驶建议选挡。
     * @param box 唯一受控变速箱
     * @param direction 经反向运动保护的车体方向，取 -1、0 或 1
     * @return 目标挡位表下标，不允许换挡时返回现挡
     */
    private int choose(GearboxSubsystem box, int direction) {
        int gear = box.getCurrentGear();
        int previous = pending;
        pending = -1;
        if (driver == null || box.isShifting() || !driver.permitsShift(box)) return gear;
        boolean pivot = driver instanceof TrackControllerSubsystem track && track.holdLowGear();
        if (peak() >= PROTECT && !pivot) return lowGear(box, direction, true);
        boolean braked = driver.actualBrake > .01 || driver.actualHandBrake > .01;
        if (stopped) {
            if (direction != 0 && !braked) return lowGear(box, direction, false);
            return box.isClutched() && box.gearRatios[gear] != 0 && preview.atRest(driver)
                    ? lowGear(box, 0, false) : gear;
        }
        if (direction == 0 ? !preview.permitsOverrun(driver) : braked) return gear;
        if (pivot && direction != 0 && driver.speed * direction >= 0 && canDrive(direction))
            return lowGear(box, direction, false);
        if (cooldown > 0 || Math.abs(driver.actualSteering) > .15 || !box.isClutched()) return gear;
        if (preview.worldStep() != preview.frame.worldStep()) {
            pending = previous;
            return gear;
        }
        int next = preview.proposal(driver, gear);
        if (next < 0) return gear;
        if (next != previous) {
            pending = next;
            return gear;
        }
        int travel = direction != 0 ? direction : (int) Math.signum(driver.speed);
        return project(next) && peak() <= RECOVER && canDrive(travel) ? next : gear;
    }

    /**
     * 物理线程按实时转速差分配接合矩。降挡和松刹后轮速恢复都能带起处于怠速的发动机。
     * @param dt 物理步长，正数，单位 s
     */
    private void synchronizeEngines(double dt) {
        double window = syncRemaining > 0 ? syncRemaining : ShiftScore.SYNC_SECONDS;
        boolean slipping = false;
        for (int s : sources) {
            var node = nodes[s];
            if (!model.connected[s] || !(node.mount.system instanceof EngineSubsystem engine)
                    || !engine.isActive() || !driver.controlsSource(engine)) continue;
            node.shaft.spinUpTorque = ShiftScore.spinUp(node.shaft.startSpeed, model.speed[s],
                    engine.IDLE_SPEED, engine.attr.staticAttribute.inertia, window);
            slipping |= node.shaft.spinUpTorque > 0;
        }
        syncRemaining = slipping ? Math.max(0, window - dt) : 0;
    }

    /**
     * 物理线程按本步关节和踏板复核建议，更新离合与源轴控制。
     * @param dt 物理步长，正数，单位 s
     */
    void control(double dt) {
        if (preview.dual) {
            if (cross != null) cross.control(dt);
            return;
        }
        cooldown = Math.max(0, cooldown - dt);
        if (!ready) {
            pending = -1;
            syncRemaining = 0;
            if (boxes.length == 1 && nodes[boxes[0]].shaft != null && preview.box(0).needsEngagementCheck())
                nodes[boxes[0]].shaft.inhibit = true;
            return;
        }
        int direction = driver == null ? 0 : driver.requestedDirection();
        if (direction != 0 && (driver.speed * direction <= -.5
                || (direction > 0 ? minRolling <= -1 : maxRolling >= 1))) direction = 0;
        if (direction != lastDirection) pending = -1;
        lastDirection = direction;

        if (boxes.length == 1) {
            var shaft = nodes[boxes[0]].shaft;
            var gear = preview.box(0);
            if (shaft.gearReady && !shaft.conflict && shaft.connection == ShaftCircuit.State.READY
                    && shaft.edges.length == 1 && shaft.edges[0] == ShaftCircuit.State.READY) {
                int next = choose(gear, direction);
                if (!project(next) || !shaft.current()) return;
                if (next != gear.getCurrentGear()) {
                    syncRemaining = !stopped
                            && Math.abs(gear.gearRatios[next]) > Math.abs(gear.gearRatios[gear.getCurrentGear()])
                            ? ShiftScore.SYNC_SECONDS : 0;
                    gear.switchGear(next);
                    cooldown = Math.max(.2, gear.attr.staticAttribute.switchTime + .5);
                }
                // 换挡期间外力可能拖快车轮。允许保留发动机制动，危险时禁止重新接合。
                shaft.inhibit = gear.needsEngagementCheck() && gear.gearRatios[next] != 0
                        && (!model.connected[boxes[0]] || peak() > (gear.isProtectionOpen() ? RECOVER : 1));
                if (driver == null || !driver.permitsShift(gear) || shaft.inhibit) syncRemaining = 0;
                else if (!gear.isShifting() && (syncRemaining > 0
                        || !stopped && gear.isClutched() && preview.permitsOverrun(driver))) synchronizeEngines(dt);
            } else {
                pending = -1;
                syncRemaining = 0;
                shaft.inhibit = gear.needsEngagementCheck();
            }
        }
        deliver(direction);
    }

    private void deliver(int direction) {
        boolean shifting = false;
        boolean free = false;
        for (int i = 0; i < boxes.length; i++) {
            var box = preview.box(i);
            if (!box.isClutchRequested() || box.gearRatios[box.getCurrentGear()] == 0) free = true;
            if (!box.isClutchRequested()) model.gear[boxes[i]] = 0;
            if (boxes.length > 1 && box.isProtectionOpen() && !box.isClutchRequested())
                nodes[boxes[i]].shaft.inhibit = false;
            shifting |= box.isShifting() || nodes[boxes[i]].shaft.inhibit;
        }
        if (free && !model.solve(preview.wheels)) return;
        if (shifting) {
            for (int s : sources) nodes[s].shaft.cut = model.connected[s];
            for (int i = 0; i < boxes.length; i++) {
                if (preview.box(i).isShifting() || nodes[boxes[i]].shaft.inhibit) model.gear[boxes[i]] = 0;
            }
            if (!model.solve(preview.wheels)) return;
            for (int s : sources) nodes[s].shaft.cut &= !model.connected[s];
        }
        boolean release = driver != null && driver.actualBrake <= .01f && driver.actualHandBrake <= .01f;
        for (int s : sources) {
            var shaft = nodes[s].shaft;
            var system = nodes[s].mount.system;
            if (driver == null || shaft.cut || !driver.controlsSource((ITorqueProvider) system)) continue;
            shaft.creep = release && direction == 0 && model.connected[s];
            if (direction == 0) continue;
            boolean motor = system instanceof MotorSubsystem;
            double sign = 0;
            if (model.connected[s]) sign = opening(s, direction, motor);
            else if (free) sign = motor ? direction : 1;
            shaft.command = (float) ShiftScore.limitOpening(sign * Math.abs(driver.actualThrottle),
                    shaft.startSpeed, redLine(system));
        }
    }
}
