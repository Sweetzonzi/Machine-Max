package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.ChargeModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.FuzeModuleAttr;
import lombok.Getter;

import java.util.List;

/**
 * 零件弹头型号的静态属性：基础字段 + 引信模块 + 装药模块 + 手动起爆频道。
 *
 * <p>两个模块在 JSON 里是并列的两个对象，声明方式与 {@code LauncherSubsystemStaticAttr}
 * 的 {@code barrel} / {@code breech} 一致——模块不走 Codec dispatch，由本类逐个
 * {@code optionalFieldOf} / {@code fieldOf} 取出，再在 {@code defineModules()} 里按名交给模块框架。</p>
 *
 * <p>{@code fuze} 可省略（取 {@link FuzeModuleAttr#DEFAULT}），{@code charge} 必填：
 * 没有装药的弹头没有任何可执行的效果，让它在解码期就失败比进游戏后"炸了但什么都不发生"好。</p>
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
                    BasicSoundAttr.CODEC.codec()
                            .optionalFieldOf("sounds", BasicSoundAttr.DEFAULT)
                            .forGetter(BasicSubsystemStaticAttr::getSoundAttr),
                    FuzeModuleAttr.CODEC.codec()
                            .optionalFieldOf("fuze", FuzeModuleAttr.DEFAULT)
                            .forGetter(WarheadSubsystemStaticAttr::getFuze),
                    ChargeModuleAttr.CODEC.codec()
                            .fieldOf("charge")
                            .forGetter(WarheadSubsystemStaticAttr::getCharge),
                    Codec.STRING.listOf()
                            .optionalFieldOf("control_inputs", List.of())
                            .forGetter(WarheadSubsystemStaticAttr::getControlInputs)
            ).apply(instance, WarheadSubsystemStaticAttr::new));

    /**
     * 引信模块：触发门槛与触发后的倒计时。
     */
    private final FuzeModuleAttr fuze;

    /**
     * 装药模块：引爆时执行的世界效果。
     */
    private final ChargeModuleAttr charge;

    /**
     * 手动起爆频道表；空表表示本型号不接受信号起爆。
     */
    private final List<String> controlInputs;

    public WarheadSubsystemStaticAttr(BasicAttr basicAttr, BasicSoundAttr soundAttr,
                                      FuzeModuleAttr fuze, ChargeModuleAttr charge,
                                      List<String> controlInputs) {
        super(basicAttr, soundAttr);
        this.fuze = fuze;
        this.charge = charge;
        this.controlInputs = controlInputs;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

}
