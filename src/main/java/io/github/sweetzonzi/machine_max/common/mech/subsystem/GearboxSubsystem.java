package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.GearboxSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import lombok.Getter;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundSource;
import org.jetbrains.annotations.NotNull;

import java.util.*;

@Getter
public class GearboxSubsystem extends BasicSubsystem {
    public final GearboxSubsystemAttr attr;
    public final double[] gearRatios;//各级实际传动比率 Actual transmission ratio of each gear
    public final int minPositiveGear;
    public final int minNegativeGear;
    public final List<String> gearNames;//各级挡位的名称 Names of each gear position
    /**
     * 各档位的序号：负数倒挡（-1 是最靠近空挡的那一个）、0 空挡、正数前进挡。<br>
     * 与 {@link #gearNames} 同源生成，因此 {@code *_outputs} 发出去的档位名与
     * {@link #readPresentationValue(String)} 的 {@code gear} 读数永远指同一个位置，不是
     * {@code ratios} 的下标。
     */
    private final int[] gearPositions;
    protected static final EntityDataAccessor<Integer> CURRENT_GEAR_ID = SynchedEntityData.defineId(GearboxSubsystem.class, EntityDataSerializers.INT);
    protected static final EntityDataAccessor<Boolean> CLUTCHED_ID = SynchedEntityData.defineId(GearboxSubsystem.class, EntityDataSerializers.BOOLEAN);
    /** 客户端声音基线由首份含挡位的同步快照建立，加载状态不作为换挡操作播放。 */
    private boolean clientSoundReady;
    private int lastGear;
    private boolean lastClutched;
    private long lastClientSoundTick = Long.MIN_VALUE;
    private double remainingSwitchTime;
    private double manualSeconds;
    private double submittedSeconds;
    private boolean clutchRequested = true;
    private boolean protectionOpen;
    private boolean checkEngagement;

    public GearboxSubsystem(ISubsystemHost owner, String name, GearboxSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        this.gearRatios = attr.staticAttribute.ratios.stream().mapToDouble(Float::floatValue).map(r -> r * attr.staticAttribute.finalRatio).toArray();
        gearNames = generateGears(this.gearRatios);
        this.gearPositions = gearNames.stream().mapToInt(GearboxSubsystem::gearPosition).toArray();
        int tempMinPositiveGear = this.gearRatios.length - 1;
        int tempMinNegativeGear = 0;
        for (int i = 0; i < this.gearRatios.length; i++) {
            if (this.gearRatios[i] > 0 && i < tempMinPositiveGear) {
                tempMinPositiveGear = i;
                break;
            }
            if (this.gearRatios[i] < 0 && i > tempMinNegativeGear) {
                tempMinNegativeGear = i;
            }
        }
        minPositiveGear = tempMinPositiveGear;
        minNegativeGear = tempMinNegativeGear;
        setCurrentGear(minPositiveGear);
    }

    @Override
    public void onTick() {
        super.onTick();
        if (getLevel().isClientSide()) tickClientSounds();
        String gear = this.gearNames.get(this.getCurrentGear());
        for (Map.Entry<String, List<String>> entry : attr.gearOutputTargets.entrySet()) {
            String signalChannel = entry.getKey();
            List<String> targets = entry.getValue();
            for (String targetName : targets) sendSignalToTarget(signalChannel, SignalPins.STORAGE, targetName, gear);
        }
        // 离合读数与 local.subsystem_value 的 clutch 一致。空挡下离合接合也无法传力。
        // 分离包含换挡窗口与自动换挡——那时动力源与下游之间是断开的，踏板在不在无关。
        float clutchEngagement = isClutched() ? 1f : 0f;
        for (var entry : attr.clutchOutputTargets.entrySet()) {
            for (String targetName : entry.getValue()) sendSignalToTarget(entry.getKey(), SignalPins.STORAGE, targetName, clutchEngagement);
        }
    }

    /** 散件独立计时。载具在世界提交阶段统一推进，避免受成员遍历顺序影响。 */
    @Override
    public void onPrePhysicsTick() {
        super.onPrePhysicsTick();
        if (!getLevel().isClientSide() && !(getSubPart().part.assembly instanceof VehicleCore)) {
            advance(1.0 / getPhysicsLevel().getTps());
            publishClutch();
        }
    }

    /** 物理线程。只扣除上一个已经提交的步长，手动操作可能刚在本步开始。 */
    public void beginDriveStep() {
        advance(submittedSeconds);
        submittedSeconds = 0;
    }

    private void advance(double seconds) {
        remainingSwitchTime = countdown(remainingSwitchTime, seconds);
        manualSeconds = countdown(manualSeconds, seconds);
    }

    /** 配置秒数和子步均可能来自单精度数据，整步边界与实际倒计时使用相同容差。 */
    public int shiftSteps(double dt) {
        return Math.max(0, (int) Math.ceil((attr.staticAttribute.switchTime - 1e-7) / dt));
    }

    private static double countdown(double left, double elapsed) {
        double next = left - elapsed;
        return next <= 1e-7 ? 0 : next;
    }

    /** 物理线程。完成安全复核后统一发布本次接合状态。 */
    public void commitDriveStep(double seconds, boolean inhibit) {
        protectionOpen = inhibit;
        checkEngagement = false;
        submittedSeconds = seconds;
        publishClutch();
    }

    private void publishClutch() {
        boolean engaged = clutchRequested && !isShifting() && !protectionOpen;
        if (isClutched() != engaged) getSynchedData().set(CLUTCHED_ID, engaged);
    }

    public boolean needsEngagementCheck() {
        return clutchRequested && (checkEngagement || !isClutched() || isShifting());
    }

    public boolean permitsAutomaticShift() {
        return clutchRequested && manualSeconds <= 0;
    }

    /** 物理线程。空挡、离合分离和换挡窗口均不传力。 */
    public double engagedRatio() {
        return isClutched() && !isShifting() ? gearRatios[getCurrentGear()] : 0;
    }

    /**
     * 物理线程计算输入离合在曲轴端可承受的扭矩。允许蠕行时给调速器留出转速下垂量，
     * 使怠速且零油门的发动机也能建立负载。反拖同步阶段只允许传递所需的加速矩。
     * @param engine 接到本箱输入侧的发动机
     * @param speed 曲轴角速度，rad/s
     * @param net 曲轴净扭矩，N·m
     * @param dt 正的子步时长，s
     * @param spinUp 同步所需的净加速矩，N·m，零表示正常接合
     * @param creep 驾驶员有控制权且松开制动时允许怠速起步
     * @return 折到曲轴上的非负容量，N·m，停机时分离
     */
    public double clutchCapacity(EngineSubsystem engine, double speed, double net, double dt,
                                 double spinUp, boolean creep) {
        if (!engine.isActive()) return 0;
        double reserve = engine.attr.staticAttribute.inertia * (speed - engine.IDLE_SPEED) / Math.max(.15, dt);
        if (creep) {
            double takeUp = engine.attr.staticAttribute.inertia * engine.IDLE_SPEED * .10 / Math.max(.15, dt);
            reserve += Math.min(.15 * engine.MAX_TORQUE, takeUp);
        }
        double capacity = spinUp > 0 ? spinUp - net : net + reserve;
        return Math.clamp(capacity, 0, 1.5 * engine.MAX_TORQUE);
    }

    public void switchGear(int gear) {
        if (gear < 0 || gear >= gearRatios.length || getCurrentGear() == gear || getLevel().isClientSide()) return;
        checkEngagement = true;
        remainingSwitchTime = clutchRequested ? Math.max(0, attr.staticAttribute.switchTime) : 0;
        submittedSeconds = 0;
        setCurrentGear(gear);
        publishClutch();
    }

    /** 驾驶员按一次移动一格。已踩离合时允许直接选挡，松开踏板才传力。 */
    public void manualShift(boolean up) {
        manualSeconds = 3;
        submittedSeconds = 0;
        if (up) upShift();
        else downShift();
    }

    public void upShift() {
        if (getCurrentGear() < gearRatios.length - 1) {
            switchGear(getCurrentGear() + 1);
        }
    }

    public void downShift() {
        if (getCurrentGear() > 0) {
            switchGear(getCurrentGear() - 1);
        }
    }

    public void setClutched(boolean clutched) {
        if (clutched && !clutchRequested) checkEngagement = true;
        clutchRequested = clutched;
        publishClutch();
    }

    /**
     * 是否处在换挡的无动力窗口内。
     *
     * <p>与"离合是否接合"是两个概念：司机自己踩下离合器时这里为 {@code false}，动力源仍应按
     * 油门自由升速；只有换挡倒计时期间才是主动断油的无动力段。</p>
     */
    public boolean isShifting() {
        return remainingSwitchTime > 0.0f;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(CURRENT_GEAR_ID, 0);
        builder.define(CLUTCHED_ID, true);
    }

    /** 客户端主线程：首份含挡位的服务端快照只建立声音基线，后续变化由 tick 消费。 */
    @Override
    public void onSyncedDataUpdated(@NotNull List<SynchedEntityData.DataValue<?>> newData) {
        super.onSyncedDataUpdated(newData);
        if (!getLevel().isClientSide() || clientSoundReady) return;
        for (var value : newData) {
            if (value.id() == CURRENT_GEAR_ID.id()) {
                lastGear = getCurrentGear();
                lastClutched = isClutched();
                clientSoundReady = true;
                break;
            }
        }
    }

    /**
     * 客户端主线程：挡位变化播放单次换挡音，离合变化使用配置的 OGG。
     * 每 tick 至多消费一次当前状态；首次取样和区块恢复只记录基线。
     */
    private void tickClientSounds() {
        if (!clientSoundReady) return;
        long now = getLevel().getGameTime();
        int gear = getCurrentGear();
        boolean clutched = isClutched();
        boolean consecutive = now == lastClientSoundTick + 1;
        var sounds = attr.staticAttribute.getSounds();
        if (consecutive && gear != lastGear) {
            if (sounds.fmod().isPresent()) {
                var fmod = sounds.fmod().orElseThrow();
                // 空业务参数表；空间位置和车内混音由公共声源契约提供。
                tryPlayFmodSound(fmod.bank(), fmod.shift(), SoundSource.NEUTRAL, Map.of());
            } else {
                var position = getSubPart().getPosition();
                getLevel().playLocalSound(position.x, position.y, position.z,
                        gear > lastGear ? sounds.gearUp() : sounds.gearDown(), SoundSource.NEUTRAL, 0.5f, 1.2f, false);
            }
        }
        if (consecutive && clutched != lastClutched) {
            var position = getSubPart().getPosition();
            getLevel().playLocalSound(position.x, position.y, position.z,
                    clutched ? sounds.clutchIn() : sounds.clutchOut(), SoundSource.NEUTRAL, 0.5f, 1.2f, false);
        }
        lastGear = gear;
        lastClutched = clutched;
        lastClientSoundTick = now;
    }

    public int getCurrentGear() {
        return getSynchedData().get(CURRENT_GEAR_ID);
    }

    public void setCurrentGear(int currentGear) {
        getSynchedData().set(CURRENT_GEAR_ID, currentGear);
    }

    public boolean isClutched() {
        return getSynchedData().get(CLUTCHED_ID);
    }

    /**
     * 公开档位与离合器读数，供 MoLang {@code local.subsystem_value} 按本件实例读取。
     * <p>
     * 字段 {@code gear} 是档位序号而不是 {@code ratios} 的下标：负数倒挡（-1 是最靠近空挡的那
     * 一个倒挡）、0 空挡、正数前进挡。序号与 {@link #gearNames} 同源，因此它和 {@code *_outputs}
     * 发出去的档位名指的是同一个位置；要看名字本身（例如 HUD 上的 {@code R1}）仍读频道。
     * <p>
     * 型号的 {@code ratios} 里没有 0 时就没有空挡位置，读数不会出现 0——这一类变速箱只能在前进挡
     * 与倒挡之间切换。倒挡与空挡的数量都由 {@code ratios} 决定，多倒挡的车型最负的那一档是
     * {@code -2}、次之是 {@code -1}；比率 0 的位置是空挡，它同时断开动力通路（见
     * {@link #engagedRatio()}），此时该动力源只驱动自身转子。
     * <p>
     * 字段 {@code clutch} 是离合器的接合量，{@code 1} 表示接合，{@code 0} 表示分离。
     * 分离不只在踩下踏板时成立——换挡窗口与自动换挡让 {@link #isClutched()} 为假时同样读到 0。
     * 它与 {@code clutch_outputs} 发出去的值同源同向，因此读频道与直读读数的内容表意一致。
     * 分离是合法的零读数：{@code has_subsystem_value} 仍为真，要区分「分离」与「读不到」看它。
     * <p>
     * <b>调用线程：</b>主线程或物理线程，只读同步值。
     *
     * @param field 精确小写字段键：{@code gear}、{@code clutch}
     * @return 档位序号或离合器接合量；不是这些字段时交给父类按无读数处理
     */
    @Override
    protected double readPresentationValue(String field) {
        if ("gear".equals(field)) return gearPositions[getCurrentGear()];
        if ("clutch".equals(field)) return isClutched() ? 1.0 : 0.0;
        return super.readPresentationValue(field);
    }

    /**
     * 把档位名换算成档位序号：{@code R1} → -1、{@code R2} → -2、{@code N} → 0、{@code 3} → 3。
     * <p>
     * 名字唯一由 {@link #generateGears(double[])} 生成，序号因此与频道标签不可能不一致。
     *
     * @param name {@link #gearNames} 里的一项
     * @return 档位序号
     */
    private static int gearPosition(String name) {
        if (name.equals("N")) return 0;
        if (name.startsWith("R")) return -Integer.parseInt(name.substring(1));
        return Integer.parseInt(name);
    }

    /**
     * 在此填入各个信号名对应的接收者名列表，用于自动组织信号传输关系。<p>
     * Return a map of signal names to a list of receiver names here, to automatically organize signal transfer.
     *
     * @return 信号名称->接收者名称列表 Map of signal names to a list of receiver names.
     */
    @Override
    public List<String> getAcceptedChannels() {
        return attr.staticAttribute.getRatioControlSignalKeys();
    }

    @Override
    public Map<String, List<String>> getTargetNames() {
        Map<String, List<String>> result = new LinkedHashMap<>();
        mergeSignalTargets(result, attr.gearOutputTargets);
        mergeSignalTargets(result, attr.clutchOutputTargets);
        return result;
    }

    private static void mergeSignalTargets(Map<String, List<String>> into, Map<String, List<String>> from) {
        from.forEach((channel, targets) -> into.merge(channel, targets, (first, second) -> {
            Set<String> union = new LinkedHashSet<>(first.size() + second.size());
            union.addAll(first);
            union.addAll(second);
            return List.copyOf(union);
        }));
    }

    private static List<String> generateGears(double[] ratios) {
        // 初始化一个空的字符串列表来存储生成的挡位 Initialize an empty string list to store the generated gears
        List<String> gears = new ArrayList<>();
        // 初始化计数器，用于统计负数、零和正数的个数 Initialize counters to count the number of negative, zero, and positive numbers
        int negativeCount = 0;
        int zeroCount = 0;
        int positiveCount = 0;
        // 遍历比率数组，统计每个比率的符号类型 Traverse the ratios array to count the sign type of each ratio
        for (double r : ratios) {
            if (r < 0) negativeCount++; // 如果比率是负数，负数计数器加一 If the ratio is negative, increment the negative counter
            else if (r == 0) zeroCount++; // 如果比率是零，零计数器加一 If the ratio is zero, increment the zero counter
            else positiveCount++; // 如果比率是正数，正数计数器加一 If the ratio is positive, increment the positive counter
        }
        // 根据统计的负数个数生成相应的挡位标识符 Generate the corresponding gear identifiers based on the counted negative numbers
        for (int i = negativeCount; i > 0; i--) gears.add("R" + i);
        // 根据统计的零个数生成相应的挡位标识符 Generate the corresponding gear identifiers based on the counted zero numbers
        for (int i = 0; i < zeroCount; i++) gears.add("N");
        // 根据统计的正数个数生成相应的挡位标识符 Generate the corresponding gear identifiers based on the counted positive numbers
        for (int i = 1; i <= positiveCount; i++) gears.add(String.valueOf(i));
        return gears;
    }

}
