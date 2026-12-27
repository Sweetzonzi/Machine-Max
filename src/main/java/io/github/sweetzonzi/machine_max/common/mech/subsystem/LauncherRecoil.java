package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LauncherRecoilAttr;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;

import java.util.UUID;

/** 单管主线程按本轮发数取冲击强度，按跨轮累计序号取噪声样本。 */
final class LauncherRecoil {
    private static final long X = 0x3817c41f6b23ad95L;
    private static final long Y = 0xfbe53ead94ca8167L;

    private final LauncherRecoilAttr profile;
    private final long key;
    private long shotIndex;

    LauncherRecoil(LauncherRecoilAttr profile, UUID part, String subPart, String launcher) {
        this.profile = profile;
        long seed = mix(part.getMostSignificantBits()) ^ part.getLeastSignificantBits();
        key = mix(mix(seed ^ subPart.hashCode()) ^ launcher.hashCode());
    }

    long shotIndex() {
        return shotIndex;
    }

    /**
     * 服务端主线程在扣弹成功后推进发射序号。
     *
     * @param roundsInBurst 本轮已成功发射的整发数
     * @return 本发向右、向上的角速度增量（度/秒）
     */
    Vec2 commit(long roundsInBurst) {
        return sample(shotIndex + 1, roundsInBurst);
    }

    void baseline(long index) {
        shotIndex = index;
    }

    /**
     * 双端主线程按相同的发射序号取样。
     *
     * @param n 服务端确认的累计整发序号
     * @param roundsInBurst 本轮已成功发射的整发数
     * @return 本发向右、向上的角速度增量（度/秒）
     */
    Vec2 sample(long n, long roundsInBurst) {
        shotIndex = n;
        double progress = Math.min(1.0, (double) roundsInBurst / (profile.shotsToFull() - 1));
        double p = profile.horizontalBias();
        var random = profile.randomAmount();
        double x = horizontal(n, profile.meanShotsPerDirection());
        double y = signed(n, Y);
        return new Vec2(
                profile.horizontal().at(progress) * (p + (1 - Math.abs(p)) * random.horizontal() * x),
                profile.vertical().at(progress) * (1 + random.vertical() * y));
    }

    // 每 N 发两个区间。奇数 N 交替使用短段与长段，大序号只在求区间内相位时转浮点数。
    private double horizontal(long n, int mean) {
        int r = (int) (n % mean);
        int half = mean / 2;
        long left = n - r + (r < half ? 0 : half);
        int length = r < half ? half : mean - half;
        double x0 = signed(left, X);
        if (n == left) return x0;
        double t = (double) (n - left) / length;
        double w = t * t * (3 - 2 * t);
        double x = (1 - w) * x0 + w * signed(left + length, X);
        // 分段积分两个加权均匀变量之和的密度，防止插值位置改变水平幅度及偏向概率。
        double a = Math.min(w, 1 - w), b = 1 - a;
        double tail = 1 - Math.abs(x);
        if (a == 0) return x;
        if (Math.abs(x) <= b - a) return x / b;
        return Math.copySign(1 - tail * tail / (4 * a * b), x);
    }

    private double signed(long index, long axis) {
        return (mix((key ^ axis) + index * 0x9e3779b97f4a7c15L) >>> 11) * 0x1.0p-52 - 1;
    }

    /** SplitMix64 的混合步骤，按本管、轴和序号直接取样，不持有随机源。 */
    private static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
}
