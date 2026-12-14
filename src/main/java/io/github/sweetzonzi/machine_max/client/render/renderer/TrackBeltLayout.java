package io.github.sweetzonzi.machine_max.client.render.renderer;

import io.github.sweetzonzi.machine_max.util.geometry.BeltPath2D;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;

/**
 * 主动轮包裹段保持固定角节距，其余路径承载剩余连续节序。
 * {@link #sample(int)} 解析采样轮缘；路径距离只用于包裹段之外的采样。
 *
 * <p>{@code count} 是履带的持久化节数，{@code pitch} 是型号声明的每节长度：两者都来自
 * 型号 / 存档数据，不随某一帧的包络快照变化。包络周长变化只体现在包裹段之外的节间距上。</p>
 */
final class TrackBeltLayout {
    private final BeltPath2D path;
    private final BeltPath2D.ArcContact contact;
    private final int count;
    private final double pitch, entryLabel, engaged, start, end, rest;

    TrackBeltLayout(BeltPath2D path, BeltPath2D.ArcContact contact, int count,
                    double pitch, double entryLabel) {
        this.path = path;
        this.contact = contact;
        this.count = count;
        this.pitch = pitch;
        this.entryLabel = entryLabel;
        start = path.distanceAt(contact.contactPoints().getFirst());
        end = path.distanceAt(contact.contactPoints().getLast());
        double covered = positive(end - start, path.length());
        if (Math.abs(contact.sweep()) > Math.PI * 2 - 1e-8) covered = path.length();
        rest = path.length() - covered;
        engaged = contact.contactLength() / pitch;
    }

    /** 布局快照中的闭环节数，绘制遍历以此为准。 */
    int count() { return count; }

    boolean isValid() { return rest > 1e-8 && engaged < count && engaged > 0; }

    double spacing() { return Math.max(pitch, rest / (count - engaged)); }

    double spacing(BeltPath2D.Sample sample) {
        return sample.edgeIndex() == -1 ? pitch : rest / (count - engaged);
    }

    BeltPath2D.Sample sample(int index) {
        double u = positive(index - entryLabel, count);
        if (u < engaged) {
            var circle = path.inputCircles().get(contact.wheelIndex());
            double sign = Math.signum(contact.sweep());
            double angle = contact.startAngle() + sign * u * pitch / circle.radius();
            Vec2 normal = Vec2.fromAngle(angle, 1);
            return new BeltPath2D.Sample(circle.pointAt(angle), normal.leftNormal().mul(sign),
                    normal, -1, start + u * pitch);
        }
        return path.sampleAt(end + rest * (u - engaged) / (count - engaged));
    }

    /**
     * 每条履带常驻一个插值缓冲。前后两组采样在 tick 末轮换，绘制只选择端点或写入插值工作区。
     * 数组按节连续保存平面位置、单位切线和半长，不保留求解器的临时路径和采样对象。
     */
    static final class InterpolatedFrame {
        private static final int STRIDE = 5;
        private static final double[] EMPTY = {};
        private double[] previous = EMPTY, current = EMPTY, scratch = EMPTY, output = EMPTY;
        private int count;
        private float wheelAxis;
        private long tick;
        private double label, travel;
        private boolean continuous;
        private float lastAlpha;

        /** 按材料节号写入当前 tick。节跨过切点或折线边时，材料节号仍然连续。 */
        void update(TrackBeltLayout layout, long now, double wheel) {
            float axis = (float) -Math.signum(layout.path.signedArea());
            continuous = count == layout.count && wheelAxis == axis && now == tick + 1;
            count = layout.count;
            wheelAxis = axis;
            tick = now;
            travel = layout.entryLabel - label;
            label = layout.entryLabel;
            int size = count * STRIDE;
            if (current.length < size) {
                previous = new double[size];
                current = new double[size];
                scratch = new double[size];
            } else {
                double[] spare = previous;
                previous = current;
                current = spare;
            }

            // 轮系随主动轮自转。先转回安装座方向，避免直接在两个旋转坐标系之间插值使远端向轮心收缩。
            double cos = Math.cos(wheel), sin = Math.sin(wheel);
            for (int i = 0; i < count; i++) {
                var sample = layout.sample(i);
                Vec2 point = sample.point(), tangent = sample.tangent();
                int j = i * STRIDE;
                current[j] = cos * point.x() - sin * point.y();
                current[j + 1] = sin * point.x() + cos * point.y();
                current[j + 2] = cos * tangent.x() - sin * tangent.y();
                current[j + 3] = sin * tangent.x() + cos * tangent.y();
                current[j + 4] = layout.spacing(sample) * TrackRenderer.LINK_LENGTH_RATIO * 0.5;
            }
            output = current;
            lastAlpha = 1f;
        }

        /** 休眠后直接读取末端，不再逐节插值。 */
        void hold() {
            continuous = false;
            output = current;
        }

        /** 实例或几何失效时保留容量，下一次更新从新布局起步。 */
        void clear() {
            count = 0;
            hold();
        }

        /** 按输送相位在闭环上选取相邻链节，再混合前后 tick 的悬挂与垂度变化。 */
        void interpolate(float partialTick) {
            if (!continuous) return;
            float t = Math.clamp(partialTick, 0f, 1f);
            if (t == lastAlpha) return;
            lastAlpha = t;
            if (t == 0 || t == 1) {
                output = t == 0 ? previous : current;
                return;
            }
            // 高速时一 tick 可能经过多节。沿带面移动采样下标，避免直接连两端点的弦穿过轮盘。
            double from = positive(-t * travel, count);
            double to = positive((1.0 - t) * travel, count);
            int a = (int) from % count, b = (int) to % count;
            double u = from - (int) from, v = to - (int) to;
            output = scratch;
            for (int i = 0; i < count; i++) {
                int j = i * STRIDE, p = a * STRIDE, q = b * STRIDE;
                if (++a == count) a = 0;
                if (++b == count) b = 0;
                for (int k = 0; k < STRIDE; k++) {
                    double start = mix(previous[p + k], previous[a * STRIDE + k], u);
                    double end = mix(current[q + k], current[b * STRIDE + k], v);
                    output[j + k] = mix(start, end, t);
                }
                // 单位切线决定模型长度和法线，反向抵消时沿用当前采样方向。
                double x = output[j + 2], y = output[j + 3];
                double length = Math.sqrt(x * x + y * y);
                output[j + 2] = length > 1e-12 ? x / length : current[q + 2];
                output[j + 3] = length > 1e-12 ? y / length : current[q + 3];
            }
        }

        /** 对单个分量做线性插值。 */
        private static double mix(double from, double to, double t) {
            return from + (to - from) * t;
        }

        int count() { return count; }
        float wheelAxis() { return wheelAxis; }
        double pointX(int i) { return output[i * STRIDE]; }
        double pointY(int i) { return output[i * STRIDE + 1]; }
        double tangentX(int i) { return output[i * STRIDE + 2]; }
        double tangentY(int i) { return output[i * STRIDE + 3]; }
        // 按闭环绕向旋转单位切线，法线始终指向外侧。
        double normalX(int i) { return -tangentY(i) * wheelAxis; }
        double normalY(int i) { return tangentX(i) * wheelAxis; }
        float halfLength(int i) { return (float) output[i * STRIDE + 4]; }
    }

    static double positive(double value, double period) {
        double result = value % period;
        return result < 0 ? result + period : result;
    }
}
