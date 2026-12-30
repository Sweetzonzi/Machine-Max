package io.github.sweetzonzi.machine_max.common.mech.energy.powertrain;

/** 固定轮速边界下单段的纵向冲量与离合滑磨。只做比较，不给物理端写入任何速度或扭矩。 */
final class ShiftScore {
    double impulse, uncertainty, heat, outage;
    boolean diverging;

    void reset() {
        impulse = uncertainty = heat = outage = 0;
        diverging = false;
    }

    void copy(ShiftScore other) {
        impulse = other.impulse;
        uncertainty = other.uncertainty;
        heat = other.heat;
        outage = other.outage;
        diverging = other.diverging;
    }

    /** gain 已含期望方向与轮径。正向释放的转子储能只计入滑磨，反拖计入全部负担。 */
    void addSource(double gain, double rotor, double sync, double inertia,
                   double net, double capacity, double steady, double steadyLimit, double duration) {
        double delta = rotor - sync;
        double tolerance = Math.max(2, .02 * Math.max(Math.abs(rotor), Math.abs(sync)));
        if (Math.abs(delta) > tolerance) {
            double sign = Math.signum(delta);
            double closing = (capacity - sign * net) / inertia;
            double time = closing > 0 ? Math.min(duration, Math.abs(delta) / closing) : duration;
            double force = gain * sign * capacity;
            if (force > 0) force = Math.min(force, Math.max(0, gain * net));
            impulse += force * time;
            heat += capacity * time * (Math.abs(delta) - .5 * closing * time);
            diverging |= closing <= 0;
            duration -= time;
        }
        if (duration > 0) {
            diverging |= Math.abs(steady) > steadyLimit + 1e-8;
            impulse += gain * Math.clamp(steady, -steadyLimit, steadyLimit) * duration;
        }
    }

    /** 沿源轴当前旋转方向加速时，在红线前 3% 平滑收油。反向制动保持可用。 */
    static double limitOpening(double command, double speed, double redLine) {
        if (!Double.isFinite(speed) || !Double.isFinite(command) || !(redLine > 0)) return 0;
        double load = Math.signum(command) * speed / redLine;
        return command * Math.clamp((1 - load) / .03, 0, 1);
    }

    /** 车体方向只换算一次。各轮对车体纵向的作用必须同向，内燃机只能正向驱动。 */
    static double driveOpening(double[] gains, double[] perMeter, int direction, boolean reversible, double pedal) {
        double sign = 0;
        for (int i = 0; i < gains.length; i++) {
            double path = Math.signum(direction * gains[i] * perMeter[i]);
            if (path == 0) continue;
            if (sign != 0 && path != sign) return Double.NaN;
            sign = path;
        }
        if (sign == 0 || sign < 0 && !reversible) return Double.NaN;
        return Math.copySign(Math.abs(pedal), sign);
    }

    boolean beats(ShiftScore held, double floor) {
        return impulse - uncertainty - held.impulse - held.uncertainty
                > .05 * Math.max(Math.abs(held.impulse), floor);
    }
}
