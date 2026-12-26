package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LauncherRecoilAttr;

import java.util.UUID;

/** 单管的主线程状态。连射强度随停火消退，水平噪声相位只随成功提交的整发推进。 */
final class LauncherRecoil {
    private static final int FADE_TICKS = 6;
    private static final int SETTLE_TICKS = 5;
    private static final long X = 0x3817c41f6b23ad95L;
    private static final long Y = 0xfbe53ead94ca8167L;

    /** 扣弹时冻结，物理线程按整发消费。向右、向上为正，单位为度/秒。 */
    record Kick(long shotIndex, double right, double up) {}

    private final LauncherRecoilAttr profile;
    private final long key;
    private long shotIndex;
    // 客户端的弹膛可能还保有服务端刚扣掉的那一发。给本地预测三个业务 tick 追上同一批提交。
    private final long[] confirmations = new long[3];
    private int cursor;
    private long authority = -1;
    private int idleTicks;
    private double burst;
    private long holdUntil;
    private long tick;

    LauncherRecoil(LauncherRecoilAttr profile, UUID part, String subPart, String launcher) {
        this.profile = profile;
        long seed = mix(part.getMostSignificantBits()) ^ part.getLeastSignificantBits();
        key = mix(mix(seed ^ subPart.hashCode()) ^ launcher.hashCode());
    }

    long shotIndex() {
        return shotIndex;
    }

    /** 每业务 tick 执行一次，包括松手、失活和缺弹。 */
    void tick() {
        tick++;
    }

    /** 在一个完整射速间隔内容忍相位量化，超时后按剩余比例衰减。 */
    Kick commit(long intervalU) {
        double fade = Math.clamp((tick - holdUntil) / (double) FADE_TICKS, 0, 1);
        double progress = burst * (1 - fade);
        burst = Math.min(1, progress + 1.0 / (profile.shotsToFull() - 1));
        holdUntil = tick + Math.ceilDiv(intervalU, FirePhase.TICK_UNITS);
        idleTicks = 0;
        return sample(++shotIndex, progress);
    }

    /**
     * 客户端每个业务收尾执行一次。全量基线立即生效。运行期按各批的到达时间推迟编号下限，
     * 让先收到权威扣弹、后模拟出膛的同一发共用编号。漏预测只跳号，绝不补造冲击。
     */
    void reconcile(long confirmed, boolean idle) {
        if (authority < 0) shotIndex = Math.max(shotIndex, confirmed);
        if (confirmed > authority) {
            authority = confirmed;
            idleTicks = 0;
        }
        shotIndex = Math.max(shotIndex, confirmations[cursor]);
        confirmations[cursor] = authority;
        cursor = (cursor + 1) % confirmations.length;
        if (!idle) idleTicks = 0;
        else if (shotIndex > authority && ++idleTicks >= SETTLE_TICKS) shotIndex = authority;
    }

    Kick sample(long n, double progress) {
        double p = profile.horizontalBias();
        var random = profile.randomAmount();
        double x = horizontal(n, profile.meanShotsPerDirection());
        double y = signed(n, Y);
        return new Kick(n, profile.horizontal().at(progress) * (p + (1 - Math.abs(p)) * random.horizontal() * x),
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
