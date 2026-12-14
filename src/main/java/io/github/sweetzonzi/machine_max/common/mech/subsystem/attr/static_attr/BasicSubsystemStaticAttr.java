package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.MachineMax;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;

import java.util.List;
import java.util.function.Function;

/**
 * 无实际功能的基础子系统，可被实例化，作为无功能但可向载具传导伤害的子系统，例如载具的可破坏弱点。
 */
@Getter
public class BasicSubsystemStaticAttr extends AbstractSubsystemStaticAttr {

    protected final BasicAttr basicAttr;
    protected final BasicSoundAttr soundAttr;

    public static final MapCodec<BasicSubsystemStaticAttr> CODEC =
            RecordCodecBuilder.mapCodec(instance -> instance.group(
                    BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
                    BasicSoundAttr.CODEC.codec().optionalFieldOf("sounds", BasicSoundAttr.DEFAULT).forGetter(BasicSubsystemStaticAttr::getSoundAttr)
            ).apply(instance, BasicSubsystemStaticAttr::new));

    public BasicSubsystemStaticAttr(BasicAttr basicAttr, BasicSoundAttr soundAttr) {
        super(basicAttr.basicDurability());
        this.basicAttr = basicAttr;
        this.soundAttr = soundAttr;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

    /**
     * 基础属性类，所有子系统共有的属性
     * @param basicDurability 基础耐久度
     * @param passDamage 是否传递伤害至子系统持有者
     * @param limitDamage 是否限制伤害传递值至子系统剩余耐久度，例如40伤害，子系统剩余耐久度为20，则只会传递20伤害给持有者
     * @param hidden 是否隐藏子系统在HUD等处的显示，常用于纯粹提供模型部位损坏差分的无功能子系统
     * @param particles 所有类型通用的粒子表现配置，见 {@link BasicParticleAttr}
     */
    public record BasicAttr(
            float basicDurability,
            boolean passDamage,
            boolean limitDamage,
            boolean hidden,
            BasicParticleAttr particles
    ) {
        public static final MapCodec<BasicAttr> CODEC =
                RecordCodecBuilder.mapCodec(instance -> instance.group(
                        Codec.FLOAT.optionalFieldOf("basic_durability", 20f).forGetter(BasicAttr::basicDurability),
                        Codec.BOOL.optionalFieldOf("pass_damage", true).forGetter(BasicAttr::passDamage),
                        Codec.BOOL.optionalFieldOf("limit_damage", false).forGetter(BasicAttr::limitDamage),
                        Codec.BOOL.optionalFieldOf("hidden", false).forGetter(BasicAttr::hidden),
                        BasicParticleAttr.CODEC.codec()
                                .optionalFieldOf("particles", BasicParticleAttr.DEFAULT)
                                .forGetter(BasicAttr::particles)
                ).apply(instance, BasicAttr::new));
    }

    public record BasicSoundAttr(
            SoundEvent onDestroyed,
            SoundEvent onActivated,
            SoundEvent onDeactivated
    ) {
        /**
         * 空音效：事件存在、半径为 0，用来表达"这一档不发声"。
         *
         * <p>内容侧不写某个音效字段时取它，因此"没配"等于"安静"，不需要额外的开关字段；
         * 客户端即使收到这一声也听不到。</p>
         */
        public static final SoundEvent SILENT = SoundEvent.createFixedRangeEvent(
                ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "empty_sound"), 0f);

        public static final BasicSoundAttr DEFAULT = new BasicSoundAttr(
                SILENT,
                SILENT,
                SILENT
        );

        public static final MapCodec<BasicSoundAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
                SoundEvent.DIRECT_CODEC.optionalFieldOf("on_destroyed", DEFAULT.onDestroyed).forGetter(BasicSoundAttr::onDestroyed),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("on_activate", DEFAULT.onActivated).forGetter(BasicSoundAttr::onActivated),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("on_deactivate", DEFAULT.onDeactivated).forGetter(BasicSoundAttr::onDeactivated)
        ).apply(instance, BasicSoundAttr::new));

        public static <T> RecordCodecBuilder<T, BasicSoundAttr> basicSounds(Function<T, BasicSoundAttr> getter) {
            return RecordCodecBuilder.of(getter, CODEC);
        }
    }

    /**
     * 基础粒子属性，所有子系统共有的粒子表现。
     *
     * <p>解码结果挂在 {@link BasicAttr} 上，因此型号 JSON 里的 {@code particles} 是一个顶层对象，
     * 与 {@link BasicSoundAttr} 的 {@code sounds} 同级。触发时机由子系统基类统一判定，
     * 内容只声明"喷什么"，不声明"喷多久"——持续时间由粒子定义自己的
     * {@code emitter_lifetime_once.active_time} 决定。</p>
     *
     * @param onDestroyed 被摧毁时在宿主命中箱中心持续喷出的粒子效果 ID 列表，解析口径是
     *                    {@code particles/**}{@code /*.particle.json}；空列表表示不喷
     */
    public record BasicParticleAttr(
            List<ResourceLocation> onDestroyed
    ) {
        /** 单个触发时机允许配置的粒子效果上限，防止一条 JSON 起出一堆发射器。 */
        public static final int MAX_ON_DESTROYED = 4;

        public static final BasicParticleAttr DEFAULT = new BasicParticleAttr(List.of());

        public static final MapCodec<BasicParticleAttr> CODEC = RecordCodecBuilder.<BasicParticleAttr>mapCodec(instance -> instance.group(
                ResourceLocation.CODEC.listOf()
                        .optionalFieldOf("on_destroyed", DEFAULT.onDestroyed)
                        .forGetter(BasicParticleAttr::onDestroyed)
        ).apply(instance, BasicParticleAttr::new)).validate(BasicParticleAttr::validateOnDestroyed);

        public BasicParticleAttr {
            onDestroyed = List.copyOf(onDestroyed);
        }

        /**
         * 解码期边界校验：条目数不得超过 {@link #MAX_ON_DESTROYED}。内容 JSON 是信任边界，
         * 一份型号里塞十几条效果会让每次被毁都起十几个发射器，这里直接拒绝。
         */
        private static DataResult<BasicParticleAttr> validateOnDestroyed(BasicParticleAttr attr) {
            int size = attr.onDestroyed.size();
            return size > MAX_ON_DESTROYED
                    ? DataResult.error(() -> "particles.on_destroyed 最多 " + MAX_ON_DESTROYED
                            + " 条，实际为 " + size)
                    : DataResult.success(attr);
        }
    }

    @Override
    public float getBasicDurability() {
        return basicAttr.basicDurability();
    }
}
