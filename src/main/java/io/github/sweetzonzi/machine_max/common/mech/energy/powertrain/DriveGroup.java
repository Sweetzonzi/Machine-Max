package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.*;

/**
 * 同一组源与轮端的物理步控制。接线变化时随帧更换，持有的候选只在本组内有效。
 * 试算给出普通换挡建议，执行前用本步的关节、轮速、权限和踏板重新检查。
 */
final class DriveGroup {
    // 轮速随接地、反拖快速变化。留出一个物理子步的裕量，恢复阈值更低，避免反复接合。
    private static final double PROTECT = .95;
    private static final double RECOVER = .92;

    final ShiftPreview preview;
    private final GearProjection model;
    private final PowertrainFrame.Reading[] nodes;
    private final int[] boxes, sources;
    private AbstractGroundControllerSubsystem driver;
    private boolean ready, stopped;
    private double minRolling, maxRolling, cooldown;
    private int pending = -1;
    private int lastDirection;

    DriveGroup(ShiftPreview preview) {
        this.preview = preview;
        model = preview.model;
        nodes = preview.nodes;
        boxes = preview.boxes;
        sources = preview.sources;
    }

    void prepareControl() {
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
        if (previous != driver || driver == null) pending = -1;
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

    /** 起步选可用的低挡。保护时只沿现有机械方向降低传动比。 */
    private int lowGear(GearboxSubsystem box, int direction, boolean protection) {
        int current = box.getCurrentGear(), best = current;
        double ratio = box.gearRatios[current], strongest = 0;
        boolean keepSign = protection || ratio != 0 && canDrive(direction);
        for (int i = 0; i < box.gearRatios.length; i++) {
            double candidate = box.gearRatios[i];
            if (Math.abs(candidate) <= strongest || !Double.isFinite(candidate)) continue;
            if (keepSign && ratio * candidate <= 0) continue;
            if (protection && Math.abs(candidate) >= Math.abs(ratio)) continue;
            if (!project(i) || !model.connected[boxes[0]] || peak() > RECOVER) continue;
            if (!protection && !canDrive(direction)) continue;
            strongest = Math.abs(candidate);
            best = i;
        }
        return best;
    }

    private int choose(GearboxSubsystem box, int direction) {
        int gear = box.getCurrentGear();
        int previous = pending;
        pending = -1;
        if (driver == null || box.isShifting() || !driver.permitsShift(box)) return gear;
        boolean pivot = driver instanceof TrackControllerSubsystem track && track.holdLowGear();
        if (peak() >= PROTECT && !pivot) return lowGear(box, direction, true);
        if (direction == 0 || driver.actualBrake > .01 || driver.actualHandBrake > .01) return gear;
        if (stopped || (pivot && driver.speed * direction >= 0 && canDrive(direction)))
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
        return project(next) && peak() <= RECOVER && canDrive(direction) ? next : gear;
    }

    void control(double dt) {
        cooldown = Math.max(0, cooldown - dt);
        if (!ready) {
            pending = -1;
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
                    gear.switchGear(next);
                    cooldown = Math.max(.2, gear.attr.staticAttribute.switchTime + .5);
                }
                // 换挡期间外力可能拖快车轮。允许保留发动机制动，危险时禁止重新接合。
                shaft.inhibit = gear.needsEngagementCheck() && gear.gearRatios[next] != 0
                        && (!model.connected[boxes[0]] || peak() > (gear.isProtectionOpen() ? RECOVER : 1));
            } else {
                pending = -1;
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
        if (direction == 0) return;
        for (int s : sources) {
            var shaft = nodes[s].shaft;
            var system = nodes[s].mount.system;
            if (shaft.cut || !driver.controlsSource((ITorqueProvider) system)) continue;
            boolean motor = system instanceof MotorSubsystem;
            double sign = 0;
            if (model.connected[s]) sign = opening(s, direction, motor);
            else if (free) sign = motor ? direction : 1;
            shaft.command = (float) ShiftScore.limitOpening(sign * Math.abs(driver.actualThrottle),
                    shaft.startSpeed, redLine(system));
        }
    }
}
