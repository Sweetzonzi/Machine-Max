package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.ChargeModuleAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.module.FuzeModuleAttr;

/**
 * 零件弹头型号的静态属性：基础字段 + 引信模块 + 装药模块。
 *
 * <p>两个模块在 JSON 里是并列的两个对象，声明方式与 {@code LauncherSubsystemStaticAttr}
 * 的 {@code barrel} / {@code breech} 一致——模块不走 Codec dispatch，由本类逐个
 * {@code optionalFieldOf} / {@code fieldOf} 取出，再在 {@code defineModules()} 里按名交给模块框架。</p>
 *
 * <p>{@code fuze} 可省略（取 {@link FuzeModuleAttr#DEFAULT}），{@code charge} 必填：
 * 没有装药的弹头没有任何可执行的效果，让它在解码期就失败比进游戏后"炸了但什么都不发生"好。</p>
 */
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
                            .forGetter(WarheadSubsystemStaticAttr::getCharge)
            ).apply(instance, WarheadSubsystemStaticAttr::new));

    /** 引信模块：触发门槛。 */
    private final FuzeModuleAttr fuze;

    /** 装药模块：引爆时执行的世界效果。 */
    private final ChargeModuleAttr charge;

    public WarheadSubsystemStaticAttr(BasicAttr basicAttr, BasicSoundAttr soundAttr,
                                      FuzeModuleAttr fuze, ChargeModuleAttr charge) {
        super(basicAttr, soundAttr);
        this.fuze = fuze;
        this.charge = charge;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

    /** 引信模块属性。 */
    public FuzeModuleAttr getFuze() {
        return fuze;
    }

    /** 装药模块属性。 */
    public ChargeModuleAttr getCharge() {
        return charge;
    }
}
