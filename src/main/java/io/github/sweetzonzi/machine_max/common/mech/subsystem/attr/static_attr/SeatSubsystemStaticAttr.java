package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.visual.HudLayout;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Getter
public class SeatSubsystemStaticAttr extends BasicSubsystemStaticAttr {
    public final boolean blockDamage; //是否无视命中情况转嫁乘客伤害到部件
    public final boolean renderPassenger;
    public final Vec3 passengerScale;
    /** 型号默认值：乘员能否使用物品；零件实例可用动态属性 {@code allow_use_items} 覆盖 */
    public final boolean allowUseItems;
    public final List<String> interactInputs;
    /**
     * 型号默认视图。其中 {@code first_hud_layout} / {@code third_hud_layout} 可按安装位用
     * 动态属性同名键覆盖；相机几何（视角开关、偏移、限位、跟随）只由型号定义决定。
     */
    public final ViewAttr views;
    public final Set<String> viewInputs;
    /**
     * 座位虚拟观察者的目标获取能力；{@code null} 表示纯观察。它不借用本座位或同车实体设备的能力。
     */
    @Nullable
    public final ViewpointTargeting targeting;
    /** 座位生命周期音效及仅供本座乘员收听的目标提示音。 */
    public final SeatSoundAttr sounds;
    /**
     * 型号默认乘员兜底动画集（位于 {@code animations/seat/<name>/}）；
     * {@link VariantAttr#EMPTY_ANIM} 表示不提供兜底。仅当宿主 Part 未提供该座位的乘员轨道时采样。
     */
    public final ResourceLocation defaultPassengerAnimation;

    public static final MapCodec<SeatSubsystemStaticAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            BasicAttr.CODEC.forGetter(BasicSubsystemStaticAttr::getBasicAttr),
            BasicParticleAttr.FIELD.forGetter(BasicSubsystemStaticAttr::getParticleAttr),
            Codec.BOOL.optionalFieldOf("block_damage", false).forGetter(SeatSubsystemStaticAttr::isBlockDamage),
            Codec.BOOL.optionalFieldOf("render_passenger", true).forGetter(SeatSubsystemStaticAttr::isRenderPassenger),
            Vec3.CODEC.optionalFieldOf("passenger_scale", new Vec3(1, 1, 1)).forGetter(SeatSubsystemStaticAttr::getPassengerScale),
            ViewAttr.CODEC.optionalFieldOf("views", new ViewAttr(
                    true,
                    HudLayout.EMPTY,
                    Vec3.ZERO,
                    true,
                    HudLayout.EMPTY,
                    new Vec3(0, 0.75, 0),
                    true,
                    true,
                    1.1f,
                    -70.0f,
                    45.0f,
                    15.0f,
                    90.0f,
                    true
            )).forGetter(SeatSubsystemStaticAttr::getViews),
            Codec.STRING.listOf().optionalFieldOf("view_inputs", List.of()).forGetter(SeatSubsystemStaticAttr::getViewInputs),
            Codec.BOOL.optionalFieldOf("allow_use_items", false).forGetter(SeatSubsystemStaticAttr::isAllowUseItems),
            Codec.STRING.listOf().optionalFieldOf("interact_inputs", List.of("interact")).forGetter(SeatSubsystemStaticAttr::getInteractInputs),
            ViewpointTargeting.CODEC.optionalFieldOf("targeting")
                    .forGetter(attr -> Optional.ofNullable(attr.getTargeting())),
            SeatSoundAttr.CODEC.optionalFieldOf("sounds", SeatSoundAttr.DEFAULT).forGetter(SeatSubsystemStaticAttr::getSounds),
            ResourceLocation.CODEC.optionalFieldOf("default_passenger_animation", VariantAttr.EMPTY_ANIM)
                    .forGetter(SeatSubsystemStaticAttr::getDefaultPassengerAnimation)
    ).apply(instance, SeatSubsystemStaticAttr::new));

    /**
     * 主线程加载座位型号，校验视角开关与距离倍率。
     *
     * @param basicAttr 耐久与传伤配置
     * @param particleAttr 生命周期粒子
     * @param blockDamage 是否由部件承受乘员伤害
     * @param renderPassenger 是否渲染乘员
     * @param passengerScale 乘员模型的三轴缩放倍率
     * @param views 第一、第三人称视角，至少启用一项，距离倍率非负
     * @param viewInputs 视点输入频道
     * @param allowUseItems 乘员能否使用物品
     * @param interactInputs 交互输入频道
     * @param targeting 虚拟观察者获取能力，空值表示仅观察
     * @param sounds 生命周期与目标提示音配置
     * @param defaultPassengerAnimation 乘员兜底动画集，空值表示未配置
     */
    public SeatSubsystemStaticAttr(
            BasicSubsystemStaticAttr.BasicAttr basicAttr,
            BasicParticleAttr particleAttr,
            boolean blockDamage,
            boolean renderPassenger,
            Vec3 passengerScale,
            ViewAttr views,
            List<String> viewInputs,
            boolean allowUseItems,
            List<String> interactInputs,
            Optional<ViewpointTargeting> targeting,
            SeatSoundAttr sounds,
            ResourceLocation defaultPassengerAnimation
    ) {
        super(basicAttr, sounds.basicSounds(), particleAttr);
        this.sounds = sounds;
        this.blockDamage = blockDamage;
        //合法性检查
        if (!views.enableFirstPerson() && !views.enableThirdPerson())
            throw new IllegalArgumentException("error.machine_max.seat_subsystem.no_view");
        if (views.distanceScale() < 0)
            throw new IllegalArgumentException("error.machine_max.seat_subsystem.invalid_camera_distance");
        this.renderPassenger = renderPassenger;
        this.passengerScale = passengerScale;
        this.views = views;
        this.viewInputs = new HashSet<>();
        this.viewInputs.addAll(viewInputs);
        this.allowUseItems = allowUseItems;
        this.interactInputs = interactInputs;
        this.targeting = targeting.orElse(null);
        this.defaultPassengerAnimation = defaultPassengerAnimation == null
                ? VariantAttr.EMPTY_ANIM : defaultPassengerAnimation;
    }

    @Override
    public MapCodec<? extends AbstractSubsystemStaticAttr> codec() {
        return CODEC;
    }

    private List<String> getViewInputs() {
        return viewInputs.stream().toList();
    }

    /**
     * 获取该子系统接受的交互输入通道列表
     */
    public List<String> getAcceptedChannels() {
        return interactInputs;
    }

    /**
     * 座位音效。目标提示音按事件资源 ID 播放，各字段独立回落到内置提示音。
     *
     * @param basicSounds 激活、停用与损毁时的空间音效
     * @param targetLocked 锁定或换目标时的乘员提示音
     * @param targetLost 主动解锁或被动脱锁时的乘员提示音
     */
    public record SeatSoundAttr(BasicSoundAttr basicSounds, ResourceLocation targetLocked,
                                ResourceLocation targetLost) {
        private static final SeatSoundAttr DEFAULT = new SeatSoundAttr(
                BasicSoundAttr.DEFAULT,
                ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "subsystem.ai.target_locked"),
                ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "subsystem.ai.target_lost"));
        private static final Codec<SeatSoundAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BasicSoundAttr.basicSounds(SeatSoundAttr::basicSounds),
                ResourceLocation.CODEC.optionalFieldOf("target_locked", DEFAULT.targetLocked).forGetter(SeatSoundAttr::targetLocked),
                ResourceLocation.CODEC.optionalFieldOf("target_lost", DEFAULT.targetLost).forGetter(SeatSoundAttr::targetLost)
        ).apply(instance, SeatSoundAttr::new));

        /**
         * 客户端主线程按服务端确认的身份选择一次提示音，目标在本地是否可解析不影响结果。
         *
         * @param before 本批写入前的锁定身份，空值表示未锁定
         * @param after 本批写入后的锁定身份，空值表示未锁定
         * @return 身份相同时为空，其他情况返回对应提示音的事件 ID
         */
        public Optional<ResourceLocation> targetCue(Optional<TargetIdentity> before, Optional<TargetIdentity> after) {
            if (before.equals(after)) return Optional.empty();
            return Optional.of(after.isPresent() ? targetLocked : targetLost);
        }
    }

    public record ViewAttr(
            boolean enableFirstPerson,
            /** 第一人称视角使用的 HUD 布局默认值；实例可用动态属性 {@code first_hud_layout} 覆盖 */
            ResourceLocation firstHudLayout,
            Vec3 firstPersonOffset,
            boolean enableThirdPerson,
            /** 第三人称视角使用的 HUD 布局默认值；实例可用动态属性 {@code third_hud_layout} 覆盖 */
            ResourceLocation thirdHudLayout,
            Vec3 thirdPersonOffset,
            boolean followVehicle,
            boolean focusOnCenter,
            float distanceScale,
            /**
             * 最小俯仰角限制（单位：度）
             * 零位（水平方向）对应0度
             * 例如：minPitch=-30表示最多向下看30度
             */
            float minPitch,
            /**
             * 最大俯仰角限制（单位：度）
             * 零位（水平方向）对应0度
             * 例如：maxPitch=60表示最多向上看60度
             */
            float maxPitch,
            float thirdPersonPitchBias,
            /**
             * 偏航角张角限制（单位：度）
             * 零位为座椅挂点的局部前方，实际范围为 [-yawLimit/2, yawLimit/2]
             * 例如：yawLimit=90表示水平方向±45度的移动范围
             */
            float yawLimit,
            /**
             * 视点是否跟随座椅动画带来的旋转变化。
             * 高频颠簸机构（如步行外骨骼）可设为 false，仅跟随动画位置抬升以减少眩晕。
             */
            boolean followSeatAnimationRotation
    ) {
        private static final Codec<Float> THIRD_PERSON_PITCH_BIAS_CODEC = Codec.FLOAT.validate(value -> {
            if (!Float.isFinite(value) || value < 0 || value > 20) {
                return DataResult.error(() -> "third_person_pitch_bias must be a finite value in [0, 20], got " + value);
            }
            return DataResult.success(value);
        });

        public static final Codec<ViewAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.BOOL.optionalFieldOf("enable_first_person", true).forGetter(ViewAttr::enableFirstPerson),
                ResourceLocation.CODEC.optionalFieldOf("first_hud_layout", HudLayout.EMPTY)
                        .forGetter(ViewAttr::firstHudLayout),
                Vec3.CODEC.optionalFieldOf("first_person_offset", Vec3.ZERO).forGetter(ViewAttr::firstPersonOffset),
                Codec.BOOL.optionalFieldOf("enable_third_person", true).forGetter(ViewAttr::enableThirdPerson),
                ResourceLocation.CODEC.optionalFieldOf("third_hud_layout", HudLayout.EMPTY)
                        .forGetter(ViewAttr::thirdHudLayout),
                Vec3.CODEC.optionalFieldOf("third_person_offset", new Vec3(0, 0.75, 0)).forGetter(ViewAttr::thirdPersonOffset),
                Codec.BOOL.optionalFieldOf("follow_vehicle", true).forGetter(ViewAttr::followVehicle),
                Codec.BOOL.optionalFieldOf("focus_on_center", true).forGetter(ViewAttr::focusOnCenter),
                Codec.FLOAT.optionalFieldOf("distance_scale", 1.1f).forGetter(ViewAttr::distanceScale),
                Codec.FLOAT.optionalFieldOf("min_pitch", -70.0f).forGetter(ViewAttr::minPitch),
                Codec.FLOAT.optionalFieldOf("max_pitch", 45.0f).forGetter(ViewAttr::maxPitch),
                THIRD_PERSON_PITCH_BIAS_CODEC.optionalFieldOf("third_person_pitch_bias", 15.0f)
                        .forGetter(ViewAttr::thirdPersonPitchBias),
                Codec.FLOAT.optionalFieldOf("yaw_limit", 90.0f).forGetter(ViewAttr::yawLimit),
                Codec.BOOL.optionalFieldOf("follow_seat_animation_rotation", true)
                        .forGetter(ViewAttr::followSeatAnimationRotation)
                ).apply(instance, ViewAttr::new));

        public ViewAttr {
            if (!Float.isFinite(thirdPersonPitchBias) || thirdPersonPitchBias < 0 || thirdPersonPitchBias > 20) {
                throw new IllegalArgumentException("error.machine_max.seat_subsystem.invalid_third_person_pitch_bias");
            }
        }
    }
}
