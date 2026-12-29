package io.github.sweetzonzi.machine_max.common.mech.part.attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.DamageModifier;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 材料属性，按功能分为物理、装甲、音效、视觉、安装五组。
 * <p>
 * 伤害管线：条件化 damageModifiers → 线性减伤(dmg_resist) → 百分比乘算(dmg_mult)
 * </p>
 */
public record MaterialAttr(
        PhysicsAttr physics,
        ArmorAttr armor,
        MaterialSoundAttr sounds,
        MaterialVisualAttr visual,
        MountAttr mount
) {
    /** 材料与命中框共用的字段级覆写。空值表示继承，显式 false 可以禁用材料上的孔位。 */
    public record MountAttr(Optional<Boolean> drillable, Optional<ResourceLocation> connector) {
        public static final MountAttr EMPTY = new MountAttr(Optional.empty(), Optional.empty());
        public static final Codec<MountAttr> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.BOOL.optionalFieldOf("drillable").forGetter(MountAttr::drillable),
                ResourceLocation.CODEC.optionalFieldOf("connector").forGetter(MountAttr::connector)
        ).apply(i, MountAttr::new));

        /** 逐字段合并；命中框只改型号时继承材料的准入设置。 */
        public MountAttr withOverride(MountAttr override) {
            return new MountAttr(override.drillable.or(() -> drillable), override.connector.or(() -> connector));
        }
    }

    public static final ResourceLocation DEFAULT_ID = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "default");

    public static final MaterialAttr DEFAULT = new MaterialAttr(
            PhysicsAttr.DEFAULT,
            ArmorAttr.DEFAULT,
            MaterialSoundAttr.DEFAULT,
            MaterialVisualAttr.EMPTY,
            MountAttr.EMPTY
    );

    public static final Codec<MaterialAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            PhysicsAttr.CODEC.optionalFieldOf("physics", PhysicsAttr.DEFAULT).forGetter(MaterialAttr::physics),
            ArmorAttr.CODEC.optionalFieldOf("armor", ArmorAttr.DEFAULT).forGetter(MaterialAttr::armor),
            MaterialSoundAttr.CODEC.optionalFieldOf("sounds", MaterialSoundAttr.DEFAULT).forGetter(MaterialAttr::sounds),
            MaterialVisualAttr.CODEC.optionalFieldOf("visual", MaterialVisualAttr.EMPTY).forGetter(MaterialAttr::visual),
            MountAttr.CODEC.optionalFieldOf("mount", MountAttr.EMPTY).forGetter(MaterialAttr::mount)
    ).apply(instance, MaterialAttr::new));

    // ==================== 物理属性 ====================

    /**
     * 材料物理属性：摩擦、滑移、弹性等有物理模拟意义的参数。
     */
    public record PhysicsAttr(
            Vec3 friction,
            float slipAdaptation,
            SlipCurveAttr slipCurve,
            float rollingFriction,
            float spinningFriction,
            float restitution,
            float blockDamageFactor,
            /** 撞击资格门：普通撞击把本材质接触登记为候选所需的最小接近速度（m/s） */
            float impactMinSpeed
    ) {
        public static final PhysicsAttr DEFAULT = new PhysicsAttr(
                new Vec3(0.5, 0.5, 0.5),
                0.5f,
                SlipCurveAttr.DEFAULT,
                0.02f,
                0f,
                0.1f,
                1.0f,
                2.0f            // impact_min_speed
        );

        public static final Codec<PhysicsAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Vec3.CODEC.optionalFieldOf("friction", DEFAULT.friction()).forGetter(PhysicsAttr::friction),
                Codec.FLOAT.optionalFieldOf("slip_adaptation", DEFAULT.slipAdaptation()).forGetter(PhysicsAttr::slipAdaptation),
                SlipCurveAttr.CODEC.optionalFieldOf("slip_curve", DEFAULT.slipCurve()).forGetter(PhysicsAttr::slipCurve),
                Codec.FLOAT.optionalFieldOf("rolling_friction", DEFAULT.rollingFriction()).forGetter(PhysicsAttr::rollingFriction),
                Codec.FLOAT.optionalFieldOf("spinning_friction", DEFAULT.spinningFriction()).forGetter(PhysicsAttr::spinningFriction),
                Codec.FLOAT.optionalFieldOf("restitution", DEFAULT.restitution()).forGetter(PhysicsAttr::restitution),
                Codec.FLOAT.optionalFieldOf("block_damage_factor", DEFAULT.blockDamageFactor()).forGetter(PhysicsAttr::blockDamageFactor),
                Codec.FLOAT.optionalFieldOf("impact_min_speed", DEFAULT.impactMinSpeed()).forGetter(PhysicsAttr::impactMinSpeed)
        ).apply(instance, PhysicsAttr::new));

        public record SlipCurveAttr(
                LongitudinalSlipCurveAttr longitudinal,
                LateralSlipCurveAttr lateral
        ) {
            public static final SlipCurveAttr DEFAULT = new SlipCurveAttr(
                    LongitudinalSlipCurveAttr.DEFAULT,
                    LateralSlipCurveAttr.DEFAULT
            );

            public static final Codec<SlipCurveAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    LongitudinalSlipCurveAttr.CODEC.optionalFieldOf("longitudinal", LongitudinalSlipCurveAttr.DEFAULT).forGetter(SlipCurveAttr::longitudinal),
                    LateralSlipCurveAttr.CODEC.optionalFieldOf("lateral", LateralSlipCurveAttr.DEFAULT).forGetter(SlipCurveAttr::lateral)
            ).apply(instance, SlipCurveAttr::new));
        }

        public record LongitudinalSlipCurveAttr(
                float peakSlipRatio,
                float baseScale,
                float peakScale,
                float kineticScale
        ) {
            public static final LongitudinalSlipCurveAttr DEFAULT = new LongitudinalSlipCurveAttr(0.20f, 1.0f, 1.4f, 0.9f);

            public static final Codec<LongitudinalSlipCurveAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.FLOAT.optionalFieldOf("peak_slip_ratio", DEFAULT.peakSlipRatio).forGetter(LongitudinalSlipCurveAttr::peakSlipRatio),
                    Codec.FLOAT.optionalFieldOf("base_scale", DEFAULT.baseScale).forGetter(LongitudinalSlipCurveAttr::baseScale),
                    Codec.FLOAT.optionalFieldOf("peak_scale", DEFAULT.peakScale).forGetter(LongitudinalSlipCurveAttr::peakScale),
                    Codec.FLOAT.optionalFieldOf("kinetic_scale", DEFAULT.kineticScale).forGetter(LongitudinalSlipCurveAttr::kineticScale)
            ).apply(instance, LongitudinalSlipCurveAttr::new));
        }

        public record LateralSlipCurveAttr(
                float peakAngleDeg,
                float kineticAngleDeg,
                float baseScale,
                float peakScale,
                float kineticScale
        ) {
            public static final LateralSlipCurveAttr DEFAULT = new LateralSlipCurveAttr(12.0f, 90.0f, 1.0f, 1.2f, 0.7f);

            public static final Codec<LateralSlipCurveAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.FLOAT.optionalFieldOf("peak_angle_deg", DEFAULT.peakAngleDeg).forGetter(LateralSlipCurveAttr::peakAngleDeg),
                    Codec.FLOAT.optionalFieldOf("kinetic_angle_deg", DEFAULT.kineticAngleDeg).forGetter(LateralSlipCurveAttr::kineticAngleDeg),
                    Codec.FLOAT.optionalFieldOf("base_scale", DEFAULT.baseScale).forGetter(LateralSlipCurveAttr::baseScale),
                    Codec.FLOAT.optionalFieldOf("peak_scale", DEFAULT.peakScale).forGetter(LateralSlipCurveAttr::peakScale),
                    Codec.FLOAT.optionalFieldOf("kinetic_scale", DEFAULT.kineticScale).forGetter(LateralSlipCurveAttr::kineticScale)
            ).apply(instance, LateralSlipCurveAttr::new));
        }
    }

    // ==================== 装甲属性 ====================

    /**
     * 材料装甲属性：抗穿、线性减伤、百分比减伤、耐久衰减参数、条件化修改器与板后产片配置。
     * <p>
     * 伤害管线：{@code damageModifiers}.apply() → (dmg - effectiveResist) * effectiveMult
     * </p>
     */
    public record ArmorAttr(
            /** 材质相对轧制均质装甲(RHA)抗穿系数，1.0=标准钢 */
            float rha,
            /** 等效护甲厚度是否受入射角影响（倾斜装甲效果） */
            boolean angleEffect,
            /** 全局线性减伤值，默认 1.0 表示减免 1 点伤害 */
            float dmg_resist,
            /** 全局伤害乘数，默认 0.95 表示承受 95% 伤害 */
            float dmg_mult,
            /** 耐久归零时 RHA 系数的残余值 */
            float decay_rha,
            /** 耐久归零时线性减伤的残余值，默认 0.0 表示完全归零 */
            float decay_dmg_resist,
            /** 耐久归零时伤害乘数的残余值，默认 1.0 表示完全失效 */
            float decay_dmg_mult,
            /** 装甲退化曲线指数（>1 则先硬后脆） */
            float decay_power,
            /** 未穿透伤害指数（幂次），0.0 表示未击穿无伤害 */
            float unpen_power,
            /** 条件驱动的冲击修正器 */
            DamageModifier impactModifiers,
            /** 条件驱动的穿深修正器 */
            DamageModifier piercingModifiers,
            /** 条件驱动的伤害修正器（类型/实体特定调节） */
            DamageModifier damageModifiers,
            /** 板后崩落（产片）配置；{@link SpallAttr#NONE} 表示该材质不产片 */
            SpallAttr spall
    ) {

        public static final ArmorAttr DEFAULT = new ArmorAttr(
                1.0f,       // rha
                true,       // angleEffect
                1.0f,       // dmg_resist
                0.95f,      // dmg_mult
                0.3f,
                0.0f,       // decay_dmg_resist
                1.0f,       // decay_dmg_mult
                1.5f,
                0.0f,       // unpen_power
                DamageModifier.DEFAULT_DAMAGE_MODIFIERS,
                DamageModifier.DEFAULT_PEN_DEPTH_MODIFIERS,
                DamageModifier.DEFAULT_DAMAGE_MODIFIERS,
                SpallAttr.NONE
        );

        public static final Codec<ArmorAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.FLOAT.optionalFieldOf("rha", DEFAULT.rha()).forGetter(ArmorAttr::rha),
                Codec.BOOL.optionalFieldOf("angle_effect", DEFAULT.angleEffect()).forGetter(ArmorAttr::angleEffect),
                Codec.FLOAT.optionalFieldOf("dmg_resist", DEFAULT.dmg_resist()).forGetter(ArmorAttr::dmg_resist),
                Codec.FLOAT.optionalFieldOf("dmg_mult", DEFAULT.dmg_mult()).forGetter(ArmorAttr::dmg_mult),
                Codec.FLOAT.optionalFieldOf("decay_rha", DEFAULT.decay_rha()).forGetter(ArmorAttr::decay_rha),
                Codec.FLOAT.optionalFieldOf("decay_dmg_resist", DEFAULT.decay_dmg_resist()).forGetter(ArmorAttr::decay_dmg_resist),
                Codec.FLOAT.optionalFieldOf("decay_dmg_mult", DEFAULT.decay_dmg_mult()).forGetter(ArmorAttr::decay_dmg_mult),
                Codec.FLOAT.optionalFieldOf("decay_power", DEFAULT.decay_power()).forGetter(ArmorAttr::decay_power),
                Codec.FLOAT.optionalFieldOf("unpen_power", DEFAULT.unpen_power()).forGetter(ArmorAttr::unpen_power),
                DamageModifier.CODEC.optionalFieldOf("impact_modifiers", DEFAULT.impactModifiers()).forGetter(ArmorAttr::impactModifiers),
                DamageModifier.CODEC.optionalFieldOf("penetration_modifiers", DEFAULT.piercingModifiers()).forGetter(ArmorAttr::piercingModifiers),
                DamageModifier.CODEC.optionalFieldOf("damage_modifiers", DEFAULT.damageModifiers()).forGetter(ArmorAttr::damageModifiers),
                SpallAttr.CODEC.optionalFieldOf("spall", SpallAttr.NONE).forGetter(ArmorAttr::spall)
        ).apply(instance, ArmorAttr::new));
    }

    /**
     * 板后崩落（产片）配置 — 材质 {@code armor.spall} 段。
     *
     * <p>它只说"这块板被打穿或挡下时，从背面甩出什么样、多少片"，不改穿甲判定、不改母弹续飞、
     * 不改直接伤害与爆炸传播。判定与生成见 {@code ArmorSpall}：数量按相对穿深
     * {@code r = k × P_eff / A_eff} 在这两个比值之间线性给，初速按 {@code P_eff} 封顶。</p>
     *
     * <p>整段可缺省；写了 {@code spall} 但省略 {@code projectile}（或写哨兵
     * {@code machine_max:empty}）同样表示不产片。判定用的片数计量单位是 10 mm 物理厚度，
     * 不是可调参考厚度：{@code full_fragments_per_10_mm} 与命中箱厚度相乘即满额片数。</p>
     *
     * <p>碰撞箱的装甲覆写可以逐字段改写这一段（{@code HitBoxAttr.ArmorOverwriteAttr}），
     * 因此同一材质的厚箱可以换用另一种破片，而薄箱沿用材质默认值。</p>
     *
     * @param projectile                破片所用的 {@code BallisticProjectileType} ID；缺省表示不产片
     * @param fullFragmentsPer10Mm      每 10 mm 物理厚度在满额时的期望片数，非负，允许小数
     * @param startRatio                起产比值（{@code r} 不超过它时零片），无量纲，非负
     * @param fullRatio                 满额比值（{@code r} 不低于它时给满额），必须大于 {@code startRatio}
     */
    public record SpallAttr(
            Optional<ResourceLocation> projectile,
            float fullFragmentsPer10Mm,
            float startRatio,
            float fullRatio
    ) {
        /** 缺省哨兵 ID：写成它等于没写 {@code projectile}，不查注册表、不创建实例。 */
        public static final ResourceLocation EMPTY_PROJECTILE =
                ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "empty");

        /** 缺省起产比值。 */
        public static final float DEFAULT_START_RATIO = 0.85f;

        /** 缺省满额比值。 */
        public static final float DEFAULT_FULL_RATIO = 2.0f;

        /** 不产片：未写 {@code spall} 段时的取值。 */
        public static final SpallAttr NONE =
                new SpallAttr(Optional.empty(), 0f, DEFAULT_START_RATIO, DEFAULT_FULL_RATIO);

        public static final Codec<SpallAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ResourceLocation.CODEC.optionalFieldOf("projectile").forGetter(SpallAttr::projectile),
                Codec.FLOAT.optionalFieldOf("full_fragments_per_10_mm", 0f)
                        .forGetter(SpallAttr::fullFragmentsPer10Mm),
                Codec.FLOAT.optionalFieldOf("start_ratio", DEFAULT_START_RATIO).forGetter(SpallAttr::startRatio),
                Codec.FLOAT.optionalFieldOf("full_ratio", DEFAULT_FULL_RATIO).forGetter(SpallAttr::fullRatio)
        ).apply(instance, SpallAttr::new));

        /**
         * 有效的破片弹种 ID：省略与哨兵都折算成 {@code null}。
         *
         * @return 需要产片时指向的弹种键；不产片时为 {@code null}
         */
        @Nullable
        public ResourceLocation projectileId() {
            return projectile.filter(id -> !EMPTY_PROJECTILE.equals(id)).orElse(null);
        }

        /**
         * 这份配置能否用于产片。
         *
         * <p>内容错误（ID 有效但缺片数、比值有限性不成立、两个比值不构成区间）在
         * {@code checkContent} 里报告；运行期遇到同样情况只跳过该材质的产片，不影响直接命中。</p>
         *
         * @return true 表示可以按本配置结算产片
         */
        public boolean usable() {
            if (projectileId() == null) return false;
            if (!Float.isFinite(fullFragmentsPer10Mm) || fullFragmentsPer10Mm < 0f) return false;
            if (!Float.isFinite(startRatio) || !Float.isFinite(fullRatio)) return false;
            return startRatio >= 0f && fullRatio > startRatio;
        }
    }

    // ==================== 音效属性 ====================

    /**
     * 材料对应的命中音效与 FMOD bank 配置。
     *
     * @param onHitUnPen 未击穿时的命中音效
     * @param onHitPen 击穿时的命中音效
     * @param fmod 为材料 FMOD 音效预留的 bank 配置
     */
    public record MaterialSoundAttr(
            SoundEvent onHitUnPen,
            SoundEvent onHitPen,
            Optional<MaterialFmodSoundAttr> fmod
    ) {
        public static final MaterialSoundAttr DEFAULT = new MaterialSoundAttr(
                SoundEvent.createFixedRangeEvent(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "hit_box.hit.up_pen.metal"), 64f),
                SoundEvent.createFixedRangeEvent(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "hit_box.hit.pen.metal"), 64f),
                Optional.empty()
        );

        public static final Codec<MaterialSoundAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                SoundEvent.DIRECT_CODEC.optionalFieldOf("hit_un_pen", DEFAULT.onHitUnPen).forGetter(MaterialSoundAttr::onHitUnPen),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("hit_pen", DEFAULT.onHitPen).forGetter(MaterialSoundAttr::onHitPen),
                MaterialFmodSoundAttr.CODEC.optionalFieldOf("fmod").forGetter(MaterialSoundAttr::fmod)
        ).apply(instance, MaterialSoundAttr::new));
    }

    /** 为材料音效预留的 FMOD bank，事件字段由对应功能的接线需求确定。 */
    public record MaterialFmodSoundAttr(ResourceLocation bank) {
        public static final Codec<MaterialFmodSoundAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ResourceLocation.CODEC.fieldOf("bank").forGetter(MaterialFmodSoundAttr::bank)
        ).apply(instance, MaterialFmodSoundAttr::new));
    }

    /** 材料音效的局部覆写，省略的字段继承基础材料。 */
    public record SoundOverwriteAttr(Optional<SoundEvent> onHitUnPen, Optional<SoundEvent> onHitPen,
                                     Optional<MaterialFmodSoundAttr> fmod) {
        public static final Codec<SoundOverwriteAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                SoundEvent.DIRECT_CODEC.optionalFieldOf("hit_un_pen").forGetter(SoundOverwriteAttr::onHitUnPen),
                SoundEvent.DIRECT_CODEC.optionalFieldOf("hit_pen").forGetter(SoundOverwriteAttr::onHitPen),
                MaterialFmodSoundAttr.CODEC.optionalFieldOf("fmod").forGetter(SoundOverwriteAttr::fmod)
        ).apply(instance, SoundOverwriteAttr::new));

        /** 装载期合并音效，命中音与 bank 各自按明确写出的字段覆盖。 */
        public MaterialSoundAttr applyTo(MaterialSoundAttr base) {
            return new MaterialSoundAttr(onHitUnPen.orElse(base.onHitUnPen()),
                    onHitPen.orElse(base.onHitPen()),
                    fmod.or(() -> base.fmod()));
        }
    }

    // ==================== 材料视觉属性 ====================

    /**
     * 材料的命中表现。粒子与贴花分别按用途和穿甲结果合并，点光按字段继承。
     * 瞬间的火花、点光与持久贴花独立配置。
     */
    public record MaterialVisualAttr(Map<String, ResourceLocation> particles, Optional<ImpactLightAttr> impactLight,
                                     Map<PenetrationResult, HitDecalStyle> hitDecals) {
        /** 击穿时的命中火花。 */
        public static final String HIT_PEN = "hit_pen";
        /** 未击穿（含跳弹）时的命中火花。 */
        public static final String HIT_UN_PEN = "hit_un_pen";

        public static final MaterialVisualAttr EMPTY = new MaterialVisualAttr(Map.of(), Optional.empty());

        public static final Codec<MaterialVisualAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.unboundedMap(Codec.STRING, ResourceLocation.CODEC)
                        .optionalFieldOf("particles", Map.of()).forGetter(MaterialVisualAttr::particles),
                ImpactLightAttr.CODEC.optionalFieldOf("impact_light").forGetter(MaterialVisualAttr::impactLight),
                HitDecalStyle.BY_RESULT.optionalFieldOf("hit_decals", Map.of()).forGetter(MaterialVisualAttr::hitDecals)
        ).apply(instance, MaterialVisualAttr::new));

        public MaterialVisualAttr {
            particles = Map.copyOf(particles);
            hitDecals = Map.copyOf(hitDecals);
        }

        /**
         * 内容加载时为仅声明火花和点光的材料构造公共表现。
         *
         * @param particles 按用途指定的粒子
         * @param impactLight 可选命中点光
         */
        public MaterialVisualAttr(Map<String, ResourceLocation> particles, Optional<ImpactLightAttr> impactLight) {
            this(particles, impactLight, Map.of());
        }

        /**
         * 物理线程和客户端按同一规则解析贴花。跳弹缺省时使用挡停样式，长轴计算仍取跳弹角度。
         *
         * @param result 本次穿甲判定
         * @return 有效配置或缺省金属样式，显式关闭的样式也原样返回
         */
        public HitDecalStyle hitDecal(PenetrationResult result) {
            HitDecalStyle rule = hitDecals.get(result);
            if (rule == null && result == PenetrationResult.RICOCHET) rule = hitDecals.get(PenetrationResult.BLOCKED);
            return rule == null ? HitDecalStyle.DEFAULT : rule;
        }

        /** 击穿时的命中火花效果 id；{@code null} 表示不出火花。 */
        @Nullable
        public ResourceLocation hitPen() {
            return particles.get(HIT_PEN);
        }

        /** 未击穿（含跳弹）时的命中火花效果 id；{@code null} 表示不出火花。 */
        @Nullable
        public ResourceLocation hitUnPen() {
            return particles.get(HIT_UN_PEN);
        }

        /**
         * 内容加载时合并命中箱覆写。粒子按用途、贴花按结果整项覆盖，点光按字段合并。
         *
         * @param override 命中箱的视觉配置
         * @return 包含材料与碰撞箱配置的不可变视觉属性
         */
        MaterialVisualAttr withOverride(MaterialVisualAttr override) {
            Map<String, ResourceLocation> merged = new HashMap<>(particles);
            merged.putAll(override.particles);
            Optional<ImpactLightAttr> light = override.impactLight
                    .map(value -> impactLight.map(value::inherit).orElse(value)).or(() -> impactLight);
            var decals = new HashMap<>(hitDecals);
            decals.putAll(override.hitDecals);
            return new MaterialVisualAttr(merged, light, decals);
        }
    }

    /** 命中光的颜色与亮度倍率；保留字段的缺省状态供命中箱逐项继承。 */
    public record ImpactLightAttr(Optional<Vec3i> color, Optional<Float> intensityMultiplier) {
        private static final Vec3i WHITE = new Vec3i(255, 255, 255);
        private static final Codec<Vec3i> RGB = Vec3i.CODEC.validate(value ->
                inChannelRange(value.getX()) && inChannelRange(value.getY()) && inChannelRange(value.getZ())
                        ? DataResult.success(value) : DataResult.error(() -> "Impact light RGB must be in [0, 255]"));
        private static final Codec<Float> MULTIPLIER = Codec.FLOAT.validate(value ->
                Float.isFinite(value) && value >= 0f ? DataResult.success(value)
                        : DataResult.error(() -> "Impact light intensity multiplier must be finite and nonnegative"));

        public static final Codec<ImpactLightAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                RGB.optionalFieldOf("color").forGetter(ImpactLightAttr::color),
                MULTIPLIER.optionalFieldOf("intensity_multiplier").forGetter(ImpactLightAttr::intensityMultiplier)
        ).apply(instance, ImpactLightAttr::new));

        private static boolean inChannelRange(int channel) {
            return channel >= 0 && channel <= 255;
        }

        public Vec3i resolvedColor() { return color.orElse(WHITE); }

        public float resolvedIntensityMultiplier() { return intensityMultiplier.orElse(1f); }

        private ImpactLightAttr inherit(ImpactLightAttr base) {
            return new ImpactLightAttr(color.or(base::color), intensityMultiplier.or(base::intensityMultiplier));
        }
    }
}
