package io.github.sweetzonzi.machine_max.client.render.gui.replay;

import net.minecraft.locale.Language;

import java.util.ArrayDeque;

/** 客户端主线程冻结的在座乘员，几何随座位宿主的回放轨道运动。 */
final class ReplayCrew implements ReplayLabels.Subject {
    final ReplayTrack pose;
    final ReplayCrewModel model;
    private final int entityId;
    private final int seatIndex;
    private final int since;
    int until = Integer.MAX_VALUE;
    private final String seatName;
    private final String entityName;
    private final ArrayDeque<Strike> pending = new ArrayDeque<>();
    private int tick = Integer.MAX_VALUE;
    private boolean killed;

    private record Strike(int tick, boolean kill) {}

    /**
     * @param pose 宿主刚体轨道
     * @param seatIndex 座椅子系统声明序号
     * @param entityId 在座实体编号
     * @param since 该次在座的回放起点
     * @param model 已烘焙到宿主局部空间的模型
     * @param seatName 座椅子系统的名称键
     * @param entityName 缺少座位翻译时使用的实体显示名
     */
    ReplayCrew(ReplayTrack pose, int seatIndex, int entityId, int since,
               ReplayCrewModel model, String seatName, String entityName) {
        this.pose = pose;
        this.seatIndex = seatIndex;
        this.entityId = entityId;
        this.since = since;
        this.model = model;
        this.seatName = seatName;
        this.entityName = entityName;
    }

    /**
     * 客户端主线程按战果核对在座关系。换座或同座换人时，已录制的模型保留至交接帧。
     *
     * @param host 本次宿主轨道
     * @param index 本次座位序号
     * @param id 本次受击实体编号
     * @param time 受击时刻
     * @return 此战果能否复用当前模型
     */
    boolean match(ReplayTrack host, int index, int id, int time) {
        if (time >= until) return false;
        boolean sameSeat = pose == host && seatIndex == index;
        if (sameSeat && entityId == id) return true;
        if (sameSeat || entityId == id) until = time;
        return false;
    }

    /** @return 播放游标是否落在本次在座期间 */
    boolean visible(float time) {
        return time >= since && time < until;
    }

    /**
     * 客户端主线程按接收顺序记录战果。同一 tick 的击杀覆盖命中。
     *
     * @param time 回放时间线上的受击时刻
     * @param kill 该次结算是否致命
     */
    void strike(int time, boolean kill) {
        if (killed || !pending.isEmpty() && pending.getLast().kill) return;
        if (!pending.isEmpty() && pending.getLast().tick == time) pending.removeLast();
        pending.addLast(new Strike(time, kill));
    }

    /**
     * 录制与绘制均推进到播放游标，背景场景和隐藏 HUD 时也能回收已播事件。
     *
     * @param time 当前播放时刻
     */
    void sample(float time) {
        while (!pending.isEmpty() && pending.getFirst().tick <= time) {
            var event = pending.removeFirst();
            tick = event.tick;
            killed = event.kill;
        }
    }

    /** @return 是否收到该乘员的实际受击战果，包括尚未播放的事件 */
    boolean hasResult() {
        return tick != Integer.MAX_VALUE || !pending.isEmpty();
    }

    @Override public int tick() { return tick; }
    @Override public ReplayLabels.Kind kind() { return killed ? ReplayLabels.Kind.KILL : ReplayLabels.Kind.HIT; }

    @Override
    public String name() {
        return Language.getInstance().getOrDefault(seatName, entityName);
    }
}
