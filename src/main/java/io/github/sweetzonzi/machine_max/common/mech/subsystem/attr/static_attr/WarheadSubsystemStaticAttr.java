package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.ChargeModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.FuzeModuleAttr;
import lombok.Getter;
import net.minecraft.sounds.SoundEvent;

import java.util.List;

/**
 * 零件弹头型号的静态属性：基础字段 + 音效 + 引信模块 + 装药模块 + 手动起爆频道。
 *
 * <p>两个模块在 JSON 里是并列的两个对象，声明方式与 {@code LauncherSubsystemStaticAttr}
 * 的 {@code barrel} / {@code breech} 一致——模块不走 Codec dispatch，由本类逐个
 * {@code optionalFieldOf} / {@code fieldOf} 取出，再在 {@code defineModules()} 里按名交给模块框架。</p>
 *
 * <p>{@code fuze} 可省略（取 {@link FuzeModuleAttr#DEFAULT}），{@code charge} 必填：
 * 没有装药的弹头没有任何可执行的效果，让它在解码期就失败比进游戏后"炸了但什么都不发生"好。</p>
 *
 * <p>{@code sounds} 是型号音效块（{@link WarheadSoundAttr}）：基础三音之外多一条倒计时提示音
 * {@code countdown_beep}。提示音只由客户端消费——它跟着引信的 {@code delay} 排程，不参与触发判据，
 * 也不改变起爆时刻。</p>
 *
 * <p>{@code control_inputs} 是手动起爆频道表，缺省为空表示不接受任何信号起爆。这一条的缺省
 * 与发射器的 {@code control_inputs} 相反：发射器空表表示"接受任意频道"，弹头空表表示"没有信号
 * 能点爆它"。想让它接受信号就必须把频道名写出来——弹头一旦起爆是单向消耗，误接一条
 * {@code car_control} 就会让车一踩油门自爆，所以这里不给宽接收的退路。</p>
 */
@Getter
public class WarheadSubsystemStaticAttr extends BasicSubsystemStaticAttr {

    public static final MapCodec<WarheadSubsystemStaticAttr> CODEC =
            RecordCodecBuilder.mapCodec(instance -> instance.group(
                    BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
                    WarheadSoundAttr.CODEC.optionalFieldOf("sounds", WarheadSoundAttr.DEFAULT)
                            .forGetter(WarheadSubsystemStaticAttr::getSounds),
                    FuzeModuleAttr.CODEC.codec()
                            .optionalFieldOf("fuze", FuzeModuleAttr.DEFAULT)
                            .forGetter(WarheadSubsystemStaticAttr::getFuze),
                    ChargeModuleAttr.CODEC.codec()
                            .fieldOf("charge")
                            .forGetter(WarheadSubsystemStaticAttr::getCharge),
                    Codec.STRING.listOf()
                            .optionalFieldOf("control_inputs", List.of())
                            .forGetter(WarheadSubsystemStaticAttr::getControlInputs),
                    Codec.BOOL
                            .optionalFieldOf("default_armed", true)
                            .forGetter(WarheadSubsystemStaticAttr::isDefaultArmed)
            ).apply(instance, WarheadSubsystemStaticAttr::new));

    /**
     * 型号音效块；与其它子系统同一形态，见 {@link WarheadSoundAttr}。
     */
    private final WarheadSoundAttr sounds;

    /**
     * 引信模块：触发门槛与触发后的倒计时。
     */
    private final FuzeModuleAttr fuze;

    /**
     * 装药模块：引爆时执行的世界效果。
     */
    private final ChargeModuleAttr charge;

    /**
     * 控制输入频道表；空表表示本型号不接受信号控制（保险与手动起爆）。
     */
    private final List<String> controlInputs;

    /**
     * 出厂默认保险状态：{@code true} 表示默认解保险，{@code false} 表示默认上保险。
     */
    private final boolean defaultArmed;

    public WarheadSubsystemStaticAttr(BasicAttr basicAttr, WarheadSoundAttr sounds,
                                      FuzeModuleAttr fuze, ChargeModuleAttr charge,
                                      List<String> controlInputs) {
        this(basicAttr, sounds, fuze, charge, controlInputs, true);
    }

    public WarheadSubsystemStaticAttr(BasicAttr basicAttr, WarheadSoundAttr sounds,
                                      FuzeModuleAttr fuze, ChargeModuleAttr charge,
                                      List<String> controlInputs, boolean defaultArmed) {
        super(basicAttr, sounds.basicSounds());
        this.sounds = sounds;
        this.fuze = fuze;
        this.charge = charge;
        this.controlInputs = controlInputs;
        this.defaultArmed = defaultArmed;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

    /**
     * 弹头音效属性——基础三音加一条倒计时提示音。
     *
     * <p>结构与 {@code CouplerSubsystemStaticAttr.CouplerSoundAttr}、{@code GearboxSubsystemStaticAttr.GearBoxSoundAttr}
     * 同一形态：{@code sounds} 是一个扁平对象，基础三音由 {@link BasicSoundAttr#basicSounds} 复用，
     * 本类型自己的音效另加字段。</p>
     *
     * @param basicSounds   基础音效（被摧毁 / 激活 / 失活）
     * @param countdownBeep 倒计时的提示音；缺省为空音效，即倒计时静默
     */
    public record WarheadSoundAttr(BasicSoundAttr basicSounds, SoundEvent countdownBeep) {

        /** 刚锁存时的节拍：一秒一声（20 tick）。 */
        private static final int BEEP_START_INTERVAL_TICKS = 20;

        /** 临近起爆时的节拍：一个 tick 一声，即每秒 20 声。 */
        private static final int BEEP_END_INTERVAL_TICKS = 1;

        /** 刚锁存时的音调：音效事件的原速。 */
        private static final float BEEP_START_PITCH = 1.0f;

        /** 临近起爆时的音调：升到原速的 1.6 倍，与节拍同时收到最快。 */
        private static final float BEEP_END_PITCH = 1.6f;

        /**
         * 缺省音效：基础三音取 {@link BasicSoundAttr#DEFAULT}，提示音取 {@link BasicSoundAttr#SILENT}。
         *
         * <p>型号不写 {@code sounds.countdown_beep} 时倒计时没有任何声音，不需要额外的开关字段。</p>
         */
        public static final WarheadSoundAttr DEFAULT =
                new WarheadSoundAttr(BasicSoundAttr.DEFAULT, BasicSoundAttr.SILENT);

        public static final Codec<WarheadSoundAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BasicSoundAttr.basicSounds(WarheadSoundAttr::basicSounds),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("countdown_beep", BasicSoundAttr.SILENT)
                        .forGetter(WarheadSoundAttr::countdownBeep)
        ).apply(instance, WarheadSoundAttr::new));

        /**
         * 距下一声的间隔（整 tick）：刚锁存时 20 tick（一秒），临近起爆时 1 tick（一秒 20 声）。
         *
         * <p>两端固定，不由内容配置：按已用比例线性插值，节拍随倒计时推进单调变快，听感就是
         * C4 的"滴……滴…滴滴"。四舍五入到整 tick，因此实际节拍在两端的误差不超过半 tick；
         * 返回值不小于 1，即一个 tick 最多响一声。</p>
         *
         * @param remainingTicks 距起爆还剩多少 tick（非负；负数按"已经起爆"处理，取最小间隔）
         * @param totalTicks     本次倒计时一共多少 tick；非正数时按"只剩最后一声"处理
         * @return 间隔的整 tick 数，至少 1
         */
        public static int beepIntervalTicks(int remainingTicks, int totalTicks) {
            float progress = progress(remainingTicks, totalTicks);
            return Math.max(BEEP_END_INTERVAL_TICKS, Math.round(
                    BEEP_START_INTERVAL_TICKS
                            + (BEEP_END_INTERVAL_TICKS - BEEP_START_INTERVAL_TICKS) * progress));
        }

        /**
         * 这一声的音调（倍速）：刚锁存时 1.0，临近起爆时 1.6。
         *
         * <p>与节拍共用同一条已用比例曲线，所以越到后面又快又高，两件事一起收紧。音调越高同一段
         * 音频放得越短，末段每 tick 一声时相邻两声的重叠也因此变少。</p>
         *
         * @param remainingTicks 距起爆还剩多少 tick（非负；负数按"已经起爆"处理，取最高音调）
         * @param totalTicks     本次倒计时一共多少 tick；非正数时按"只剩最后一声"处理
         * @return 音调倍速，落在 {@code [1.0, 1.6]}
         */
        public static float beepPitch(int remainingTicks, int totalTicks) {
            float progress = progress(remainingTicks, totalTicks);
            return BEEP_START_PITCH + (BEEP_END_PITCH - BEEP_START_PITCH) * progress;
        }

        /**
         * 已用比例：0 表示刚锁存，1 表示该炸了。节拍与音调都按这一条曲线插值。
         *
         * @param remainingTicks 距起爆还剩多少 tick
         * @param totalTicks     本次倒计时一共多少 tick；非正数时按"只剩最后一声"处理
         * @return 落在 {@code [0, 1]} 的比例
         */
        private static float progress(int remainingTicks, int totalTicks) {
            return totalTicks <= 0
                    ? 1f
                    : Math.clamp(1f - (float) remainingTicks / totalTicks, 0f, 1f);
        }
    }

}
