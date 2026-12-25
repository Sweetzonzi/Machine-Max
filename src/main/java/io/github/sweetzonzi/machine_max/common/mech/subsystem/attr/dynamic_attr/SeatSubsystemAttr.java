package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.SeatSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@Getter
public class SeatSubsystemAttr extends BasicSubsystemDynamicAttr {
    public final SeatSubsystemStaticAttr staticAttribute;
    public final String locator;
    public final ResourceLocation controlGroupPreset;
    public final Map<String, List<String>> passengerNumSignalTargets;
    /** 摄像机发现握手配置 */
    public final Map<String, List<String>> cameraDiscoveryTargets;
    /**
     * 本座位被装填需求方发现的频道（安装级）。<br>
     * 型号的 {@code interact_inputs} 仍描述交互输入，本字段只为"谁站在这里能替这门武器装填"提供频道；
     * 两者在 {@code SeatSubsystem#getAcceptedChannels()} 里取并集。频道只用于发现握手，不承载装填指令。
     */
    public final List<String> loaderDiscoveryInputs;
    /**
     * 本座位额外接受的交互输入频道（安装级）。<br>
     * 型号的 {@code interact_inputs} 描述这类座位的默认交互输入（默认 {@code ["interact"]}），
     * 本字段用于同一个型号装在不同位置时接受各自的交互频道——例如车门交互区经连接点送进来的是
     * {@code interact_left_door}、后排车门送进来的是 {@code left_interact}。两者在
     * {@code SeatSubsystem#getAcceptedChannels()} 里取并集，因此安装级只需写"额外"的那几条，
     * 型号声明的 {@code interact} 不会被顶掉。
     */
    public final List<String> interactInputs;
    /** 下车 locator 名称列表，顺序即优先级；空列表表示该座位未声明下车点 */
    public final List<String> dismountLocators;
    /**
     * 第一人称 HUD 布局的安装级覆盖；空表示沿用子系统型号定义里的默认值。
     * <p>显式写 {@code machine_max:empty} 表示这个安装位在该视角不显示 HUD，
     * 与"没写"（沿用定义）区分开。</p>
     */
    public final Optional<ResourceLocation> firstHudLayoutOverride;
    /** 第三人称 HUD 布局的安装级覆盖；语义同 {@link #firstHudLayoutOverride} */
    public final Optional<ResourceLocation> thirdHudLayoutOverride;
    /** 是否允许乘员使用物品的安装级覆盖；空表示沿用型号定义里的默认值 */
    public final Optional<Boolean> allowUseItemsOverride;
    /** 座位虚拟观察者目标获取能力的安装级覆盖；空表示沿用型号定义。
     * 同一座位型号用于不同岗位时，由安装位声明该岗位的获取能力。
     */
    public final Optional<ViewpointTargeting> targetingOverride;
    /** 座椅模型中本座位乘员动画轨道的前缀（默认空串）。 */
    public final String passengerBonePrefix;
    /** 座椅模型中本座位乘员动画轨道的后缀（默认空串；单 Part 多座可用此区分）。 */
    public final String passengerBoneSuffix;
    /** 是否抽取并发布本座位的乘员动画轨道（默认 true）。 */
    public final boolean passengerAnimationEnabled;
    /**
     * 默认乘员兜底动画集（位于 {@code animations/seat/<name>/}）的安装级覆写；
     * 空表示沿用型号定义里的 {@code default_passenger_animation}；
     * 显式写 {@link VariantAttr#EMPTY_ANIM} 表示关闭本座位的兜底动画。
     * <p>优先级：宿主 Part 动画轨道 &gt; 本安装级覆写 &gt; 座椅型号默认。</p>
     */
    public final Optional<ResourceLocation> defaultPassengerAnimationOverride;

    public static final MapCodec<SeatSubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            Codec.STRING.optionalFieldOf("locator", "").forGetter(SeatSubsystemAttr::getLocator),
            ResourceLocation.CODEC.optionalFieldOf("control_group_preset", NO_CONTROL_GROUP_PRESET).forGetter(SeatSubsystemAttr::getControlGroupPreset),
            SIGNAL_TARGETS_CODEC.optionalFieldOf("passenger_num_outputs", Map.of()).forGetter(SeatSubsystemAttr::getPassengerNumSignalTargets),
            SIGNAL_TARGETS_CODEC.optionalFieldOf("camera_discovery_targets", Map.of()).forGetter(SeatSubsystemAttr::getCameraDiscoveryTargets),
            Codec.STRING.listOf().optionalFieldOf("loader_discovery_inputs", List.of())
                    .forGetter(SeatSubsystemAttr::getLoaderDiscoveryInputs),
            Codec.STRING.listOf().optionalFieldOf("interact_inputs", List.of())
                    .forGetter(SeatSubsystemAttr::getInteractInputs),
            Codec.STRING.listOf().optionalFieldOf("dismount_locators", List.of()).forGetter(SeatSubsystemAttr::getDismountLocators),
            ResourceLocation.CODEC.optionalFieldOf("first_hud_layout").forGetter(SeatSubsystemAttr::getFirstHudLayoutOverride),
            ResourceLocation.CODEC.optionalFieldOf("third_hud_layout").forGetter(SeatSubsystemAttr::getThirdHudLayoutOverride),
            Codec.BOOL.optionalFieldOf("allow_use_items").forGetter(SeatSubsystemAttr::getAllowUseItemsOverride),
            ViewpointTargeting.CODEC.optionalFieldOf("targeting").forGetter(SeatSubsystemAttr::getTargetingOverride),
            Codec.STRING.optionalFieldOf("passenger_bone_prefix", "").forGetter(SeatSubsystemAttr::getPassengerBonePrefix),
            Codec.STRING.optionalFieldOf("passenger_bone_suffix", "").forGetter(SeatSubsystemAttr::getPassengerBoneSuffix),
            Codec.BOOL.optionalFieldOf("passenger_animation_enabled", true).forGetter(SeatSubsystemAttr::isPassengerAnimationEnabled),
            ResourceLocation.CODEC.optionalFieldOf("default_passenger_animation").forGetter(SeatSubsystemAttr::getDefaultPassengerAnimationOverride)
    ).apply(instance, SeatSubsystemAttr::new));

    public SeatSubsystemAttr(
            ResourceLocation modelName,
            String locator,
            ResourceLocation controlGroupPreset,
            Map<String, List<String>> passengerNumSignalTargets,
            Map<String, List<String>> cameraDiscoveryTargets,
            List<String> loaderDiscoveryInputs,
            List<String> interactInputs,
            List<String> dismountLocators,
            Optional<ResourceLocation> firstHudLayoutOverride,
            Optional<ResourceLocation> thirdHudLayoutOverride,
            Optional<Boolean> allowUseItemsOverride,
            Optional<ViewpointTargeting> targetingOverride) {
        this(modelName, locator, controlGroupPreset, passengerNumSignalTargets, cameraDiscoveryTargets,
                loaderDiscoveryInputs, interactInputs, dismountLocators, firstHudLayoutOverride,
                thirdHudLayoutOverride, allowUseItemsOverride, targetingOverride, "", "", true, Optional.empty());
    }

    public SeatSubsystemAttr(
            ResourceLocation modelName,
            String locator,
            ResourceLocation controlGroupPreset,
            Map<String, List<String>> passengerNumSignalTargets,
            Map<String, List<String>> cameraDiscoveryTargets,
            List<String> loaderDiscoveryInputs,
            List<String> interactInputs,
            List<String> dismountLocators,
            Optional<ResourceLocation> firstHudLayoutOverride,
            Optional<ResourceLocation> thirdHudLayoutOverride,
            Optional<Boolean> allowUseItemsOverride,
            Optional<ViewpointTargeting> targetingOverride,
            String passengerBonePrefix,
            String passengerBoneSuffix,
            boolean passengerAnimationEnabled) {
        this(modelName, locator, controlGroupPreset, passengerNumSignalTargets, cameraDiscoveryTargets,
                loaderDiscoveryInputs, interactInputs, dismountLocators, firstHudLayoutOverride,
                thirdHudLayoutOverride, allowUseItemsOverride, targetingOverride,
                passengerBonePrefix, passengerBoneSuffix, passengerAnimationEnabled, Optional.empty());
    }

    public SeatSubsystemAttr(
            ResourceLocation modelName,
            String locator,
            ResourceLocation controlGroupPreset,
            Map<String, List<String>> passengerNumSignalTargets,
            Map<String, List<String>> cameraDiscoveryTargets,
            List<String> loaderDiscoveryInputs,
            List<String> interactInputs,
            List<String> dismountLocators,
            Optional<ResourceLocation> firstHudLayoutOverride,
            Optional<ResourceLocation> thirdHudLayoutOverride,
            Optional<Boolean> allowUseItemsOverride,
            Optional<ViewpointTargeting> targetingOverride,
            String passengerBonePrefix,
            String passengerBoneSuffix,
            boolean passengerAnimationEnabled,
            Optional<ResourceLocation> defaultPassengerAnimationOverride) {
        super(modelName);
        this.staticAttribute = (SeatSubsystemStaticAttr) getStaticAttr();
        if (locator == null || locator.isEmpty())
            throw new IllegalStateException(MMLanguageRegistry.ERROR_SEAT_SUBSYSTEM_NO_LOCATOR.tag);
        this.locator = locator;
        this.controlGroupPreset = controlGroupPreset;
        this.passengerNumSignalTargets = passengerNumSignalTargets;
        this.cameraDiscoveryTargets = cameraDiscoveryTargets;
        this.loaderDiscoveryInputs = List.copyOf(loaderDiscoveryInputs);
        this.interactInputs = List.copyOf(interactInputs);
        this.dismountLocators = checkDismountLocators(dismountLocators);
        this.firstHudLayoutOverride = firstHudLayoutOverride;
        this.thirdHudLayoutOverride = thirdHudLayoutOverride;
        this.allowUseItemsOverride = allowUseItemsOverride;
        this.targetingOverride = targetingOverride;
        this.passengerBonePrefix = passengerBonePrefix == null ? "" : passengerBonePrefix;
        this.passengerBoneSuffix = passengerBoneSuffix == null ? "" : passengerBoneSuffix;
        this.passengerAnimationEnabled = passengerAnimationEnabled;
        this.defaultPassengerAnimationOverride = defaultPassengerAnimationOverride == null
                ? Optional.empty() : defaultPassengerAnimationOverride;
    }

    /** 生效的默认乘员兜底动画集键：安装级覆写优先，缺省取型号定义。 */
    public ResourceLocation getDefaultPassengerAnimation() {
        return defaultPassengerAnimationOverride.orElse(staticAttribute.getDefaultPassengerAnimation());
    }

    /** 当前座位是否配置了有效的默认乘员兜底动画集（非 {@link VariantAttr#EMPTY_ANIM}）。 */
    public boolean hasDefaultPassengerAnimation() {
        ResourceLocation anim = getDefaultPassengerAnimation();
        return anim != null && !VariantAttr.EMPTY_ANIM.equals(anim);
    }

    /** 该视角实际使用的 HUD 布局键：安装级覆盖优先，缺省取型号定义。 */
    public ResourceLocation getFirstHudLayout() {
        return firstHudLayoutOverride.orElse(staticAttribute.getViews().firstHudLayout());
    }

    /** 该视角实际使用的 HUD 布局键：安装级覆盖优先，缺省取型号定义。 */
    public ResourceLocation getThirdHudLayout() {
        return thirdHudLayoutOverride.orElse(staticAttribute.getViews().thirdHudLayout());
    }

    /** 乘员能否使用物品：安装级覆盖优先，缺省取型号定义。 */
    public boolean isAllowUseItems() {
        return allowUseItemsOverride.orElse(staticAttribute.isAllowUseItems());
    }

    /** 座位虚拟观察者实际使用的目标获取能力：安装级覆盖优先，缺省取型号定义。 */
    @Nullable
    public ViewpointTargeting getTargeting() {
        return targetingOverride.orElseGet(staticAttribute::getTargeting);
    }

    /**
     * 校验并规整下车 locator 列表。空名在下车流程中无法解析成候选点，属非法声明。
     *
     * @param dismountLocators JSON 中声明的下车 locator 列表，可为 null
     * @return 不可变的下车 locator 列表
     */
    private static List<String> checkDismountLocators(List<String> dismountLocators) {
        if (dismountLocators == null || dismountLocators.isEmpty()) return List.of();
        for (String name : dismountLocators) {
            if (name == null || name.isEmpty())
                throw new IllegalStateException(MMLanguageRegistry.ERROR_SEAT_SUBSYSTEM_EMPTY_DISMOUNT_LOCATOR.tag);
        }
        return List.copyOf(dismountLocators);
    }

    /**
     * 座位安装点必须落在宿主子部件区间内；下车点缺失不阻断装载——下车流程本身会跳过该候选点并告警。
     *
     * <p>{@code locator} 在构造器里已拒绝空值，因此这里只需处理名字解析不到的情况。</p>
     */
    @Override
    public void validate(VariantAttr variant, String subPartName, String subsystemName) {
        if (!hasLocator(variant, subPartName, locator)) {
            throw locatorNotFound(variant, subPartName, subsystemName, locator);
        }
        for (String dismountLocator : dismountLocators) {
            if (hasLocator(variant, subPartName, dismountLocator)) continue;
            MachineMax.LOGGER.warn(
                    "座位子系统 {} 声明了下车定位器 {}，但它不在子部件 {}（模型 {}）的区间内；下车流程会跳过该候选点",
                    subsystemName, dismountLocator, subPartName, variant.getModel());
        }
    }

    @Override
    public MapCodec<? extends AbstractSubsystemAttr> codec() {
        return CODEC;
    }

    @Override
    public ResourceLocation getControlGroupPresetRl() {
        return controlGroupPreset;
    }

    @Override
    public AbstractSubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new SeatSubsystem(owner, name, this);
    }

}
