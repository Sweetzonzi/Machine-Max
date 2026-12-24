package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.common.mech.energy.IMechPowerConsumer;
import io.github.sweetzonzi.machine_max.common.mech.energy.IMechPowerProducer;
import io.github.sweetzonzi.machine_max.common.mech.energy.MechPower;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.GearboxSubsystemAttr;
import lombok.Getter;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.sounds.SoundSource;
import org.jetbrains.annotations.NotNull;

import java.util.*;

@Getter
public class GearboxSubsystem extends BasicSubsystem implements IMechPowerConsumer, IMechPowerProducer {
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
    private float remainingSwitchTime = 0.0f;//剩余换挡无动力时间 Remaining no-power time caused by switching gears

    private MechPower receivedPower = MechPower.ZERO;
    private float feedbackSpeed = 0;
    private final Map<String, IMechPowerConsumer> energyTargets = new HashMap<>();

    public GearboxSubsystem(ISubsystemHost owner, String name, GearboxSubsystemAttr attr) {
        super(owner, name, attr);
        this.attr = attr;
        this.gearRatios = attr.staticAttribute.ratios.stream().mapToDouble(Float::floatValue).map(r -> r * attr.staticAttribute.finalRatio).toArray();
        gearNames = generateGears(this.gearRatios);
        this.gearPositions = gearNames.stream().mapToInt(GearboxSubsystem::gearPosition).toArray();
        switchGear(0);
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
        // 反馈与 local.subsystem_value 的 clutch 同口径：1 表示离合器接合（动力连通），0 表示分离。
        // 分离包含换挡窗口与自动换挡——那时动力源与下游之间是断开的，踏板在不在无关。
        float clutchEngagement = isClutched() ? 1f : 0f;
        for (var entry : attr.clutchOutputTargets.entrySet()) {
            for (String targetName : entry.getValue()) sendSignalToTarget(entry.getKey(), SignalPins.STORAGE, targetName, clutchEngagement);
        }
    }

    @Override
    public void onPrePhysicsTick() {
        distributePower();
        if (remainingSwitchTime > 0.0f) {
            remainingSwitchTime -= (float) 1 / getPhysicsLevel().getTps();
            if (remainingSwitchTime <= 0.0f) {
                if (!isClutched()) setClutched(true);
            }
        }
    }

    @Override
    public void onPostPhysicsTick() {
        super.onPostPhysicsTick();
        feedbackSpeed = calculateFeedbackSpeed();//更新反馈信号
    }

    private float calculateFeedbackSpeed() {
        if (!isDrivelineEngaged()) return 0;
        var feedbacks = collectFeedbackSpeeds();
        if (feedbacks.isEmpty()) return 0;
        float avg = 0;
        for (float s : feedbacks.values()) avg += s;
        avg /= feedbacks.size();
        return (float) (avg * gearRatios[getCurrentGear()]); // 减速比
    }

    @Override
    public void onMechPowerReceived(String producerName, MechPower power) {
        this.receivedPower = power;
    }

    @Override
    public float getFeedbackSpeed() {
        return feedbackSpeed;
    }

    @Override
    public void setFeedbackSpeed(float speed) {
        this.feedbackSpeed = speed;
    }

    @Override
    public boolean isPowerPathConnected(String producerName) {
        return isDrivelineEngaged();
    }

    /**
     * 动力通路此刻是否真的把输入轴与输出轴连在一起。
     * <p>
     * 三个条件缺一不可：离合器接合、不在换挡的无动力窗口里、当前挡位的传动比率不为 0。比率为 0 的
     * 挡位就是空挡——位置选得到、读数读得出，但两端没有机械联系：动力源据此拿不到反馈、按自由升速
     * 处理，车轮的转速也传不回输入轴。
     * <p>
     * <b>调用线程：</b>物理线程。
     *
     * @return 动力通路是否连通；空挡与踩下离合器、换挡窗口一样返回 {@code false}
     */
    private boolean isDrivelineEngaged() {
        return isClutched() && remainingSwitchTime <= 0.0f && gearRatios[getCurrentGear()] != 0.0;
    }

    @Override
    public Map<String, IMechPowerConsumer> getMechPowerTargets() {
        return energyTargets;
    }

    @Override
    public void rebuildMechPowerTargets() {
        energyTargets.clear();
        String target = attr.getPowerOutputTarget();
        if (target == null || target.isEmpty()) return;
        IMechPowerConsumer consumer = resolveEnergyTarget(target);
        if (consumer != null) energyTargets.put(target, consumer);
    }

    private IMechPowerConsumer resolveEnergyTarget(String targetName) {
        var sub = getSubPart().findOwnSubsystem(targetName);
        if (sub instanceof IMechPowerConsumer consumer) return consumer;
        if (getSubPart().connectors.containsKey(targetName)) {
            return getSubPart().connectors.get(targetName).mechanicalEnergyPort;
        }
        return null;
    }

    public void switchGear(int gear) {
        if (getCurrentGear() == gear) return;//当前挡位与目标挡位相同，无需切换
        if (gear >= 0 && gear < gearRatios.length) {//目标挡位有效
            if (!getLevel().isClientSide()) { // 换挡逻辑
                if (isClutched()) {
                    this.remainingSwitchTime = attr.staticAttribute.switchTime;//若未踩离合，开始换挡时间倒计时
                    setClutched(false);
                }
                setCurrentGear(gear);//更新当前挡位
            }
        }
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
        this.getSynchedData().set(CLUTCHED_ID, clutched);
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

    private void distributePower() {
        if (!isDrivelineEngaged()) {
            pushMechPower(MechPower.EMPTY);
            return;
        }
        float totalPower = receivedPower.power();
        float avgSpeed = receivedPower.speed();
        if (Float.isNaN(totalPower) || Float.isNaN(avgSpeed)) {
            pushMechPower(MechPower.EMPTY);
            return;
        }
        MechPower output = new MechPower(totalPower, avgSpeed / (float) gearRatios[getCurrentGear()]);
        if (isActive()) pushMechPower(output);
        else pushMechPower(MechPower.EMPTY);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(CURRENT_GEAR_ID, 1);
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
     * {@link #isDrivelineEngaged()}），因此读数停在 0 时动力源空转、车轮不驱动。
     * <p>
     * 字段 {@code clutch} 是离合器的接合量：{@code 1} 表示接合（动力连通），{@code 0} 表示分离。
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
