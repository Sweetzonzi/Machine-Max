package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.jme3.math.Vector3f;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ThrusterSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ThrusterSubsystemStaticAttr;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;

import java.util.HashSet;
import java.util.List;

/** 推进器安装几何。方向属于主定位器局部空间，附加挂点供客户端复制粒子与屏幕空间光效。 */
@Getter
public final class ThrusterSubsystemAttr extends BasicSubsystemDynamicAttr {
    public enum ApplyTo { ASSEMBLY, SUB_PART }
    public enum ForceAt { CENTER, LOCATOR }

    /** 资源加载时对局部推力方向归一化。用不可变的三个分量避免共享可写向量。 */
    public record Axis(float x, float y, float z) {
        static final Axis FORWARD = new Axis(0, 0, 1);
        static final Codec<Axis> CODEC = Codec.DOUBLE.listOf().comapFlatMap(values -> {
            if (values.size() != 3) return DataResult.error(() -> "direction 须包含三个数");
            double x = values.get(0), y = values.get(1), z = values.get(2);
            double scale = Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
            if (!(scale > 0) || !Double.isFinite(scale)) {
                return DataResult.error(() -> "direction 必须是可归一化的有限非零向量");
            }
            // 先缩放到最大分量为 1，避免极大向量溢出或次正规数的模长失真。
            x /= scale;
            y /= scale;
            z /= scale;
            double length = Math.sqrt(x * x + y * y + z * z);
            return DataResult.success(new Axis((float) (x / length), (float) (y / length), (float) (z / length)));
        }, axis -> List.of((double) axis.x, (double) axis.y, (double) axis.z));

        /** @return 把单位轴写入调用方的工作向量，供物理与表现各自变换。 */
        public Vector3f copyTo(Vector3f out) {
            return out.set(x, y, z);
        }
    }

    private static final Codec<ApplyTo> APPLY_TO = Codec.STRING.comapFlatMap(value -> switch (value) {
        case "assembly" -> DataResult.success(ApplyTo.ASSEMBLY);
        case "sub_part" -> DataResult.success(ApplyTo.SUB_PART);
        default -> DataResult.error(() -> "apply_to 必须是 assembly 或 sub_part，实际为 " + value);
    }, value -> value == ApplyTo.ASSEMBLY ? "assembly" : "sub_part");
    private static final Codec<ForceAt> FORCE_AT = Codec.STRING.comapFlatMap(value -> switch (value) {
        case "center" -> DataResult.success(ForceAt.CENTER);
        case "locator" -> DataResult.success(ForceAt.LOCATOR);
        default -> DataResult.error(() -> "force_at 必须是 center 或 locator，实际为 " + value);
    }, value -> value == ForceAt.CENTER ? "center" : "locator");

    public static final MapCodec<ThrusterSubsystemAttr> CODEC =
            RecordCodecBuilder.<ThrusterSubsystemAttr>mapCodec(instance -> instance.group(
                    ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
                    Codec.STRING.fieldOf("locator").forGetter(ThrusterSubsystemAttr::getLocator),
                    Axis.CODEC.optionalFieldOf("direction", Axis.FORWARD).forGetter(ThrusterSubsystemAttr::getDirection),
                    APPLY_TO.optionalFieldOf("apply_to", ApplyTo.ASSEMBLY).forGetter(ThrusterSubsystemAttr::getApplyTo),
                    FORCE_AT.optionalFieldOf("force_at", ForceAt.CENTER).forGetter(ThrusterSubsystemAttr::getForceAt),
                    Codec.STRING.listOf().optionalFieldOf("extra_locators", List.of()).forGetter(ThrusterSubsystemAttr::getExtraLocators)
            ).apply(instance, ThrusterSubsystemAttr::new)).validate(ThrusterSubsystemAttr::validateNames);

    private final String locator;
    private final Axis direction;
    private final ApplyTo applyTo;
    private final ForceAt forceAt;
    private final List<String> extraLocators;

    private ThrusterSubsystemAttr(ResourceLocation definition, String locator, Axis direction, ApplyTo applyTo,
                                  ForceAt forceAt, List<String> extraLocators) {
        super(definition);
        this.locator = locator;
        this.direction = direction;
        this.applyTo = applyTo;
        this.forceAt = forceAt;
        this.extraLocators = List.copyOf(extraLocators);
    }

    @Override
    public ThrusterSubsystemStaticAttr getStaticAttribute() {
        return (ThrusterSubsystemStaticAttr) staticAttribute;
    }

    private static DataResult<ThrusterSubsystemAttr> validateNames(ThrusterSubsystemAttr attr) {
        if (attr.locator.isBlank()) return DataResult.error(() -> "locator 不能为空");
        var names = new HashSet<String>();
        names.add(attr.locator);
        for (int i = 0; i < attr.extraLocators.size(); i++) {
            String name = attr.extraLocators.get(i);
            if (name.isBlank() || !names.add(name)) {
                String path = "extra_locators[" + i + "]";
                return DataResult.error(() -> path + " 不能为空或与其他挂点重复");
            }
        }
        return DataResult.success(attr);
    }

    @Override
    public void validate(VariantAttr variant, String subPartName, String subsystemName) {
        if (!hasLocator(variant, subPartName, locator)) {
            throw locatorNotFound(variant, subPartName, subsystemName + ".locator", locator);
        }
        for (int i = 0; i < extraLocators.size(); i++) {
            String name = extraLocators.get(i);
            if (!hasLocator(variant, subPartName, name)) {
                throw locatorNotFound(variant, subPartName, subsystemName + ".extra_locators[" + i + "]", name);
            }
        }
    }

    @Override
    public MapCodec<ThrusterSubsystemAttr> codec() {
        return CODEC;
    }

    @Override
    public ThrusterSubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new ThrusterSubsystem(owner, name, this);
    }
}
