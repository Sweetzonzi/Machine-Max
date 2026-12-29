package io.github.sweetzonzi.machine_max.common.mech.part.attr;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import cn.solarmoon.spark_core.pack.diagnostic.SparkPackIssues;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.common.mech.part.DamageModifier;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;


@Getter
public class HitBoxAttr {
    /** 当前支持的碰撞形状类型，与 {@link SubPartAttr#getCollisionShape(VariantAttr)} 的形状分支一一对应 */
    public static final Set<String> SHAPE_TYPES = Set.of("box", "sphere", "cylinder", "capsule", "wheel");
    /** 碰撞箱id，同id的碰撞箱不会被同一次攻击重复命中 */
    public final String id;
    /** 形状类型，取值见 {@link #SHAPE_TYPES}（box/sphere/cylinder/capsule/wheel） */
    public final String shapeType;
    /** 子系统名称，受到伤害时会将伤害等量地传递给子系统 */
    public final String subsystem;
    /** 子系统内部模块名，如 "barrel"、"breech"、"radiator"。空字符串 = 作用于子系统整体 */
    public final String module;
    /** 材质注册id，用于获取摩擦，减伤等属性 */
    public final ResourceLocation material;
    /** 等效护甲厚度，用于穿甲判定 */
    public final float thickness;
    /** 碰撞箱启用条件，Molang语句 */
    public final String condition;
    /**
     * 是否可被选作锁定目标。
     *
     * <p>缺省 {@code false}：可锁的是作者认为值得标的部位，不是每个碰撞箱。还要同时满足
     * 「绑定了子系统、条件激活、耐久单元存活」，见 {@code HitBox#isLockable()}。</p>
     */
    public final boolean lockable;
    /** 材质属性覆写 */
    @Nullable
    public final OverwriteAttr overwrite;
    /**
     * 最终材质属性：构造期解析一次并缓存。
     *
     * <p>摩擦、装甲与命中音效都在每次接触里查询它（物理线程，每个接触点一次），因此必须读缓存：
     * 这条路径上重复解析既会为每个接触点分配一次合并结果，也会把「材质缺失」的告警打成刷屏。</p>
     */
    private final MaterialAttr effectiveMaterial;

    public HitBoxAttr(String id, String shapeType, String subsystem, String module, ResourceLocation material, float thickness, String condition, boolean lockable, @Nullable OverwriteAttr overwrite) {
        this.id = id;
        String normalizedShape = shapeType == null ? "" : shapeType.toLowerCase(Locale.ROOT);
        if (!SHAPE_TYPES.contains(normalizedShape)) throw new PackContentException(
                MMLanguageRegistry.ERROR_PART_HITBOX_UNSUPPORTED_SHAPE.component(shapeType));
        this.shapeType = normalizedShape;
        this.subsystem = subsystem;
        this.module = module;
        this.material = material;
        this.thickness = thickness;
        this.condition = condition;
        this.lockable = lockable;
        this.overwrite = overwrite;
        this.effectiveMaterial = resolveEffectiveMaterial();
    }

    /**
     * 装载期检查：命中框引用的子系统必须安装在本变体的某个子部件上。
     *
     * <p>{@link HitBox} 按名称在本
     * 零件全域解析子系统；子系统名在编码期已保证 Part 内唯一，因此命中框可以引用同一变体中任意
     * 子部件安装的子系统。跨变体、跨零件或不存在的名字解析不到，这里提前拒绝，避免伤害静默地不传递
     * 给任何子系统。</p>
     *
     * @param variant     命中框所属变体
     * @param subPartName 宿主子部件名称
     * @param hitBoxName  命中框名称，仅用于错误信息
     */
    public void validate(VariantAttr variant, String subPartName, String hitBoxName) {
        var mount = effectiveMaterial.mount();
        if (mount.drillable().orElse(false)) {
            var definition = mount.connector().map(MMDynamicRes.CONNECTORS::get).orElse(null);
            if (definition == null || !"simple".equalsIgnoreCase(definition.type()) || !definition.direction().isDirectional()) {
                throw new PackContentException(net.minecraft.network.chat.Component.literal("无效的钻孔连接点，必须指定有朝向的 Simple 型号："
                        + variant.getModel() + "/" + subPartName + "/" + hitBoxName + " (" + material + "): " + mount.connector()));
            }
        }
        if (subsystem == null || subsystem.isEmpty()) return;
        for (SubPartAttr candidate : variant.getSubParts().values()) {
            if (candidate.getSubsystems().containsKey(subsystem)) return;
        }
        throw new PackContentException(
                MMLanguageRegistry.ERROR_PART_HITBOX_SUBSYSTEM_NOT_FOUND.component(
                        variant.getModel().toString(), subPartName, hitBoxName, subsystem));
    }

    public static final Codec<HitBoxAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("id", "").forGetter(HitBoxAttr::getId),
            Codec.STRING.fieldOf("type").forGetter(HitBoxAttr::getShapeType),
            Codec.STRING.optionalFieldOf("subsystem", "").forGetter(HitBoxAttr::getSubsystem),
            Codec.STRING.optionalFieldOf("module", "").forGetter(HitBoxAttr::getModule),
            ResourceLocation.CODEC.optionalFieldOf("material", MaterialAttr.DEFAULT_ID).forGetter(HitBoxAttr::getMaterial),
            Codec.FLOAT.optionalFieldOf("thickness", 1.0f).forGetter(HitBoxAttr::getThickness),
            Codec.STRING.optionalFieldOf("condition", "true").forGetter(HitBoxAttr::getCondition),
            Codec.BOOL.optionalFieldOf("lockable", false).forGetter(HitBoxAttr::isLockable),
            OverwriteAttr.CODEC.optionalFieldOf("overwrite").forGetter(attr -> Optional.ofNullable(attr.getOverwrite()))
    ).apply(instance, (
            id,
            shapeType,
            subsystem,
            module,
            material,
            thickness,
            condition,
            lockable,
            overwrite
    ) -> new HitBoxAttr(id, shapeType, subsystem, module, material, thickness, condition, lockable, overwrite.orElse(null))));

    public static final Codec<Map<String, HitBoxAttr>> MAP_CODEC = Codec.unboundedMap(
            Codec.STRING,   // 形状骨骼名称
            CODEC            // 形状属性，包含形状类型、材质名称、及厚度
    );

    // ==================== 覆写属性 ====================

    /**
     * HitBox 材质属性覆写，按 physics / armor / sounds / visual / mount 五组分别可选覆写。
     * <p>
     * physics 和 armor 均为字段级 Optional 覆写（未提供则沿用基础材质值），
     * visual 中粒子按用途、弹痕按穿甲结果合并，点光按字段合并。
     * </p>
     */
    public record OverwriteAttr(
            Optional<PhysicsOverwriteAttr> physics,
            Optional<ArmorOverwriteAttr> armor,
            Optional<MaterialAttr.SoundOverwriteAttr> sounds,
            Optional<MaterialAttr.MaterialVisualAttr> visual,
            Optional<MaterialAttr.MountAttr> mount
    ) {
        public static final Codec<OverwriteAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                PhysicsOverwriteAttr.CODEC.optionalFieldOf("physics").forGetter(OverwriteAttr::physics),
                ArmorOverwriteAttr.CODEC.optionalFieldOf("armor").forGetter(OverwriteAttr::armor),
                MaterialAttr.SoundOverwriteAttr.CODEC.optionalFieldOf("sounds").forGetter(OverwriteAttr::sounds),
                MaterialAttr.MaterialVisualAttr.CODEC.optionalFieldOf("visual").forGetter(OverwriteAttr::visual),
                MaterialAttr.MountAttr.CODEC.optionalFieldOf("mount").forGetter(OverwriteAttr::mount)
        ).apply(instance, OverwriteAttr::new));
    }

    /**
     * 物理属性覆写，字段级 Optional。
     */
    public record PhysicsOverwriteAttr(
            Optional<Vec3> friction,
            Optional<Float> slipAdaptation,
            Optional<SlipCurveOverwriteAttr> slipCurve,
            Optional<Float> rollingFriction,
            Optional<Float> spinningFriction,
            Optional<Float> restitution,
            Optional<Float> blockDamageFactor
    ) {
        public static final Codec<PhysicsOverwriteAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Vec3.CODEC.optionalFieldOf("friction").forGetter(PhysicsOverwriteAttr::friction),
                Codec.FLOAT.optionalFieldOf("slip_adaptation").forGetter(PhysicsOverwriteAttr::slipAdaptation),
                SlipCurveOverwriteAttr.CODEC.optionalFieldOf("slip_curve").forGetter(PhysicsOverwriteAttr::slipCurve),
                Codec.FLOAT.optionalFieldOf("rolling_friction").forGetter(PhysicsOverwriteAttr::rollingFriction),
                Codec.FLOAT.optionalFieldOf("spinning_friction").forGetter(PhysicsOverwriteAttr::spinningFriction),
                Codec.FLOAT.optionalFieldOf("restitution").forGetter(PhysicsOverwriteAttr::restitution),
                Codec.FLOAT.optionalFieldOf("block_damage_factor").forGetter(PhysicsOverwriteAttr::blockDamageFactor)
        ).apply(instance, PhysicsOverwriteAttr::new));
    }

    /**
     * 装甲属性覆写，字段级 Optional。
     */
    public record ArmorOverwriteAttr(
            Optional<Float> rha,
            Optional<Boolean> angleEffect,
            Optional<Float> dmg_resist,
            Optional<Float> dmg_mult,
            Optional<Float> decay_rha,
            Optional<Float> decay_dmg_resist,
            Optional<Float> decay_dmg_mult,
            Optional<Float> decay_power,
            Optional<Float> unpen_power,
            Optional<DamageModifier> impactModifiers,
            Optional<DamageModifier> piercingModifiers,
            Optional<DamageModifier> damageModifiers,
            Optional<SpallOverwriteAttr> spall
    ) {
        public static final Codec<ArmorOverwriteAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.FLOAT.optionalFieldOf("rha").forGetter(ArmorOverwriteAttr::rha),
                Codec.BOOL.optionalFieldOf("angle_effect").forGetter(ArmorOverwriteAttr::angleEffect),
                Codec.FLOAT.optionalFieldOf("dmg_resist").forGetter(ArmorOverwriteAttr::dmg_resist),
                Codec.FLOAT.optionalFieldOf("dmg_mult").forGetter(ArmorOverwriteAttr::dmg_mult),
                Codec.FLOAT.optionalFieldOf("decay_rha").forGetter(ArmorOverwriteAttr::decay_rha),
                Codec.FLOAT.optionalFieldOf("decay_dmg_resist").forGetter(ArmorOverwriteAttr::decay_dmg_resist),
                Codec.FLOAT.optionalFieldOf("decay_dmg_mult").forGetter(ArmorOverwriteAttr::decay_dmg_mult),
                Codec.FLOAT.optionalFieldOf("decay_power").forGetter(ArmorOverwriteAttr::decay_power),
                Codec.FLOAT.optionalFieldOf("unpen_power").forGetter(ArmorOverwriteAttr::unpen_power),
                DamageModifier.CODEC.optionalFieldOf("impact_modifiers").forGetter(ArmorOverwriteAttr::impactModifiers),
                DamageModifier.CODEC.optionalFieldOf("penetration_modifiers").forGetter(ArmorOverwriteAttr::piercingModifiers),
                DamageModifier.CODEC.optionalFieldOf("damage_modifiers").forGetter(ArmorOverwriteAttr::damageModifiers),
                SpallOverwriteAttr.CODEC.optionalFieldOf("spall").forGetter(ArmorOverwriteAttr::spall)
        ).apply(instance, ArmorOverwriteAttr::new));
    }

    /**
     * 产片配置覆写，字段级 Optional。
     *
     * <p>逐字段合并到材质的 {@code armor.spall} 上，因此只改破片弹种时可以只写
     * {@code projectile}，片数与比值沿用材质；想让某个箱子彻底不产片则写哨兵
     * {@code machine_max:empty}。写错弹种 id（解析不到）时该箱没有破片，内容检查会报告。</p>
     */
    public record SpallOverwriteAttr(
            Optional<ResourceLocation> projectile,
            Optional<Float> fullFragmentsPer10Mm,
            Optional<Float> startRatio,
            Optional<Float> fullRatio
    ) {
        public static final Codec<SpallOverwriteAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                ResourceLocation.CODEC.optionalFieldOf("projectile").forGetter(SpallOverwriteAttr::projectile),
                Codec.FLOAT.optionalFieldOf("full_fragments_per_10_mm")
                        .forGetter(SpallOverwriteAttr::fullFragmentsPer10Mm),
                Codec.FLOAT.optionalFieldOf("start_ratio").forGetter(SpallOverwriteAttr::startRatio),
                Codec.FLOAT.optionalFieldOf("full_ratio").forGetter(SpallOverwriteAttr::fullRatio)
        ).apply(instance, SpallOverwriteAttr::new));
    }

    public record SlipCurveOverwriteAttr(
            Optional<LongitudinalSlipCurveOverwriteAttr> longitudinal,
            Optional<LateralSlipCurveOverwriteAttr> lateral
    ) {
        public static final Codec<SlipCurveOverwriteAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                LongitudinalSlipCurveOverwriteAttr.CODEC.optionalFieldOf("longitudinal").forGetter(SlipCurveOverwriteAttr::longitudinal),
                LateralSlipCurveOverwriteAttr.CODEC.optionalFieldOf("lateral").forGetter(SlipCurveOverwriteAttr::lateral)
        ).apply(instance, SlipCurveOverwriteAttr::new));
    }

    public record LongitudinalSlipCurveOverwriteAttr(
            Optional<Float> peakSlipRatio,
            Optional<Float> baseScale,
            Optional<Float> peakScale,
            Optional<Float> kineticScale
    ) {
        public static final Codec<LongitudinalSlipCurveOverwriteAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.FLOAT.optionalFieldOf("peak_slip_ratio").forGetter(LongitudinalSlipCurveOverwriteAttr::peakSlipRatio),
                Codec.FLOAT.optionalFieldOf("base_scale").forGetter(LongitudinalSlipCurveOverwriteAttr::baseScale),
                Codec.FLOAT.optionalFieldOf("peak_scale").forGetter(LongitudinalSlipCurveOverwriteAttr::peakScale),
                Codec.FLOAT.optionalFieldOf("kinetic_scale").forGetter(LongitudinalSlipCurveOverwriteAttr::kineticScale)
        ).apply(instance, LongitudinalSlipCurveOverwriteAttr::new));
    }

    public record LateralSlipCurveOverwriteAttr(
            Optional<Float> peakAngleDeg,
            Optional<Float> kineticAngleDeg,
            Optional<Float> baseScale,
            Optional<Float> peakScale,
            Optional<Float> kineticScale
    ) {
        public static final Codec<LateralSlipCurveOverwriteAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.FLOAT.optionalFieldOf("peak_angle_deg").forGetter(LateralSlipCurveOverwriteAttr::peakAngleDeg),
                Codec.FLOAT.optionalFieldOf("kinetic_angle_deg").forGetter(LateralSlipCurveOverwriteAttr::kineticAngleDeg),
                Codec.FLOAT.optionalFieldOf("base_scale").forGetter(LateralSlipCurveOverwriteAttr::baseScale),
                Codec.FLOAT.optionalFieldOf("peak_scale").forGetter(LateralSlipCurveOverwriteAttr::peakScale),
                Codec.FLOAT.optionalFieldOf("kinetic_scale").forGetter(LateralSlipCurveOverwriteAttr::kineticScale)
        ).apply(instance, LateralSlipCurveOverwriteAttr::new));
    }

    // ==================== 有效材质合并 ====================

    /**
     * 构造期解析材质并给出唯一一次告警。
     *
     * <p>缺省 id（{@link MaterialAttr#DEFAULT_ID}）表示作者没有指定材质，按设计取内置默认材质，
     * 不告警；只有写了不存在的 id 才告警，且每个实例至多一条。需要区分「材料不存在」的调用方
     * （如履带型号）用 {@link #resolve}。</p>
     *
     * @return 合并后的材质属性；材料缺失时为 {@link MaterialAttr#DEFAULT}
     */
    private MaterialAttr resolveEffectiveMaterial() {
        MaterialAttr resolved = resolve(material, overwrite);
        if (resolved != null) return resolved;
        if (!MaterialAttr.DEFAULT_ID.equals(material)) {
            SparkPackIssues.warn(MMLanguageRegistry.WARN_PART_HITBOX_MATERIAL_MISSING.component(material));
        }
        return MaterialAttr.DEFAULT;
    }

    /**
     * 解析材料并按覆写合并；材料 id 不在材料表时返回 {@code null}。
     *
     * <p>履带型号与碰撞箱共用这一套合并规则：physics / armor 字段级覆写，sounds 整体覆写。
     * 材料缺失由调用方决定是回退默认材质还是拒绝注册。</p>
     *
     * @param material  材料 id
     * @param overwrite 覆写，可为 {@code null}
     * @return 合并后的材质；材料不存在时返回 {@code null}
     */
    @Nullable
    public static MaterialAttr resolve(ResourceLocation material, @Nullable OverwriteAttr overwrite) {
        MaterialAttr baseMaterial = MMDynamicRes.MATERIALS.get(material);
        if (baseMaterial == null) return null;
        return mergeWithOverwrite(baseMaterial, overwrite);
    }

    /**
     * 把碰撞箱覆写合并到已有材质上，不查材质表。
     *
     * @param baseMaterial 基础材质
     * @param overwrite    覆写，可为 {@code null}
     * @return 合并后的材质
     */
    static MaterialAttr mergeWithOverwrite(MaterialAttr baseMaterial, @Nullable OverwriteAttr overwrite) {
        if (overwrite == null) return baseMaterial;
        return new MaterialAttr(
                mergePhysics(baseMaterial.physics(), overwrite.physics().orElse(null)),
                mergeArmor(baseMaterial.armor(), overwrite.armor().orElse(null)),
                overwrite.sounds().map(sounds -> sounds.applyTo(baseMaterial.sounds())).orElse(baseMaterial.sounds()),
                overwrite.visual().map(baseMaterial.visual()::withOverride).orElse(baseMaterial.visual()),
                overwrite.mount().map(baseMaterial.mount()::withOverride).orElse(baseMaterial.mount())
        );
    }

    private static MaterialAttr.PhysicsAttr mergePhysics(
            MaterialAttr.PhysicsAttr base,
            @Nullable PhysicsOverwriteAttr ow
    ) {
        if (ow == null) return base;
        MaterialAttr.PhysicsAttr.SlipCurveAttr effectiveSlipCurve = mergeSlipCurve(base.slipCurve(), ow.slipCurve().orElse(null));
        return new MaterialAttr.PhysicsAttr(
                ow.friction().orElse(base.friction()),
                ow.slipAdaptation().orElse(base.slipAdaptation()),
                effectiveSlipCurve,
                ow.rollingFriction().orElse(base.rollingFriction()),
                ow.spinningFriction().orElse(base.spinningFriction()),
                ow.restitution().orElse(base.restitution()),
                ow.blockDamageFactor().orElse(base.blockDamageFactor()),
                // 撞击资格门只由材质定义，碰撞箱覆写不提供该字段
                base.impactMinSpeed()
        );
    }

    private static MaterialAttr.ArmorAttr mergeArmor(
            MaterialAttr.ArmorAttr base,
            @Nullable ArmorOverwriteAttr ow
    ) {
        if (ow == null) return base;
        return new MaterialAttr.ArmorAttr(
                ow.rha().orElse(base.rha()),
                ow.angleEffect().orElse(base.angleEffect()),
                ow.dmg_resist().orElse(base.dmg_resist()),
                ow.dmg_mult().orElse(base.dmg_mult()),
                ow.decay_rha().orElse(base.decay_rha()),
                ow.decay_dmg_resist().orElse(base.decay_dmg_resist()),
                ow.decay_dmg_mult().orElse(base.decay_dmg_mult()),
                ow.decay_power().orElse(base.decay_power()),
                ow.unpen_power().orElse(base.unpen_power()),
                ow.impactModifiers().orElse(base.impactModifiers()),
                ow.piercingModifiers().orElse(base.piercingModifiers()),
                ow.damageModifiers().orElse(base.damageModifiers()),
                mergeSpall(base.spall(), ow.spall().orElse(null))
        );
    }

    /**
     * 把产片覆写逐字段合并到材质的产片配置上。
     *
     * <p>没写覆写时原样返回材质配置；写了则每个字段各自回落到材质值，因此内容包只改弹种、
     * 只改片数或只改比值都成立，不必把整段抄一遍。覆写里的哨兵 {@code machine_max:empty}
     * 表示该箱不产片（与材质层的语义相同）。</p>
     *
     * @param base 材质上的产片配置
     * @param ow   碰撞箱的产片覆写，可为 {@code null}
     * @return 合并后的产片配置
     */
    private static MaterialAttr.SpallAttr mergeSpall(
            MaterialAttr.SpallAttr base,
            @Nullable SpallOverwriteAttr ow
    ) {
        if (ow == null) return base;
        return new MaterialAttr.SpallAttr(
                ow.projectile().isPresent() ? ow.projectile() : base.projectile(),
                ow.fullFragmentsPer10Mm().orElse(base.fullFragmentsPer10Mm()),
                ow.startRatio().orElse(base.startRatio()),
                ow.fullRatio().orElse(base.fullRatio())
        );
    }

    private static MaterialAttr.PhysicsAttr.SlipCurveAttr mergeSlipCurve(
            MaterialAttr.PhysicsAttr.SlipCurveAttr base,
            @Nullable SlipCurveOverwriteAttr ow
    ) {
        if (ow == null) return base;
        MaterialAttr.PhysicsAttr.LongitudinalSlipCurveAttr baseLongitudinal = base.longitudinal();
        MaterialAttr.PhysicsAttr.LateralSlipCurveAttr baseLateral = base.lateral();

        MaterialAttr.PhysicsAttr.LongitudinalSlipCurveAttr longitudinal = ow.longitudinal()
                .map(o -> new MaterialAttr.PhysicsAttr.LongitudinalSlipCurveAttr(
                        o.peakSlipRatio().orElse(baseLongitudinal.peakSlipRatio()),
                        o.baseScale().orElse(baseLongitudinal.baseScale()),
                        o.peakScale().orElse(baseLongitudinal.peakScale()),
                        o.kineticScale().orElse(baseLongitudinal.kineticScale())
                ))
                .orElse(baseLongitudinal);

        MaterialAttr.PhysicsAttr.LateralSlipCurveAttr lateral = ow.lateral()
                .map(o -> new MaterialAttr.PhysicsAttr.LateralSlipCurveAttr(
                        o.peakAngleDeg().orElse(baseLateral.peakAngleDeg()),
                        o.kineticAngleDeg().orElse(baseLateral.kineticAngleDeg()),
                        o.baseScale().orElse(baseLateral.baseScale()),
                        o.peakScale().orElse(baseLateral.peakScale()),
                        o.kineticScale().orElse(baseLateral.kineticScale())
                ))
                .orElse(baseLateral);

        return new MaterialAttr.PhysicsAttr.SlipCurveAttr(longitudinal, lateral);
    }

    // ==================== 委托方法 ====================

    public static MaterialAttr getMaterial(ResourceLocation materialId) {
        return MMDynamicRes.MATERIALS.getOrDefault(materialId, MaterialAttr.DEFAULT);
    }

    // -- PhysicsAttr 委托 --

    public Vec3 friction() { return effectiveMaterial.physics().friction(); }
    public float slipAdaptation() { return effectiveMaterial.physics().slipAdaptation(); }
    public float rollingFriction() { return effectiveMaterial.physics().rollingFriction(); }
    public float spinningFriction() { return effectiveMaterial.physics().spinningFriction(); }
    public float restitution() { return effectiveMaterial.physics().restitution(); }
    public float blockDamageFactor() { return effectiveMaterial.physics().blockDamageFactor(); }
    public float impactMinSpeed() { return effectiveMaterial.physics().impactMinSpeed(); }

    // -- ArmorAttr 委托 --

    public float rha() { return effectiveMaterial.armor().rha(); }
    public boolean angleEffect() { return effectiveMaterial.armor().angleEffect(); }
    public float dmg_resist() { return effectiveMaterial.armor().dmg_resist(); }
    public float dmg_mult() { return effectiveMaterial.armor().dmg_mult(); }
    public float decay_rha() { return effectiveMaterial.armor().decay_rha(); }
    public float decay_dmg_resist() { return effectiveMaterial.armor().decay_dmg_resist(); }
    public float decay_dmg_mult() { return effectiveMaterial.armor().decay_dmg_mult(); }
    public float decay_power() { return effectiveMaterial.armor().decay_power(); }
    public float unpen_power() { return effectiveMaterial.armor().unpen_power(); }
    public DamageModifier impactModifiers() { return effectiveMaterial.armor().impactModifiers(); }
    public DamageModifier piercingModifiers() { return effectiveMaterial.armor().piercingModifiers(); }
    public DamageModifier damageModifiers() { return effectiveMaterial.armor().damageModifiers(); }

    // -- MaterialSoundAttr 委托 --

    public MaterialAttr.MaterialSoundAttr sounds() { return effectiveMaterial.sounds(); }

    /**
     * 物理线程判定留痕资格和客户端投影共用此入口。缺省材料没有注册表条目时，仍可指定局部贴花。
     *
     * @param result 本次接触的穿甲判定
     * @return 当前碰撞箱的弹痕样式
     */
    public HitDecalStyle hitDecal(PenetrationResult result) {
        var visual = effectiveMaterial.visual();
        if (effectiveMaterial == MaterialAttr.DEFAULT && overwrite != null) {
            visual = overwrite.visual().orElse(visual);
        }
        return visual.hitDecal(result);
    }

}
