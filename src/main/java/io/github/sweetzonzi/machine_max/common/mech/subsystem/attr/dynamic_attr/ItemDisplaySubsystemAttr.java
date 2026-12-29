package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ItemDisplaySubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ItemDisplaySubsystemStaticAttr;
import net.minecraft.resources.ResourceLocation;

/** 展示物的中心和朝向取自当前子零件的模型定位器。 */
public final class ItemDisplaySubsystemAttr extends BasicSubsystemDynamicAttr {
    public static final MapCodec<ItemDisplaySubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            Codec.STRING.fieldOf("locator").forGetter(attr -> attr.locator),
            Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE).optionalFieldOf("scale", 1f).forGetter(attr -> attr.scale),
            Codec.BOOL.optionalFieldOf("glowing", false).forGetter(attr -> attr.glowing)
    ).apply(instance, ItemDisplaySubsystemAttr::new));

    public final String locator;
    public final float scale;
    public final boolean glowing;

    /**
     * 内容包加载时绑定型号及模型中的挂点。
     *
     * @param modelName 物品展示型号
     * @param locator 宿主子零件的定位器名称
     * @param scale 物品展示倍率，必须为有限正数
     * @param glowing 展示物与放置预览是否以满亮度渲染，缺省为否
     */
    private ItemDisplaySubsystemAttr(ResourceLocation modelName, String locator, float scale, boolean glowing) {
        super(modelName);
        this.locator = locator;
        this.scale = scale;
        this.glowing = glowing;
    }

    /**
     * 内容包编解码时提供登记表使用的安装项类型标识。
     *
     * @return 物品展示安装项的共享编解码器
     */
    @Override
    public MapCodec<ItemDisplaySubsystemAttr> codec() {
        return CODEC;
    }

    /**
     * 读取解码时已核对类型的型号。
     *
     * @return 本安装项绑定的物品展示型号
     */
    @Override
    public ItemDisplaySubsystemStaticAttr getStaticAttribute() {
        return (ItemDisplaySubsystemStaticAttr) staticAttribute;
    }

    /**
     * 内容包加载时检查展示挂点，缺失或位于其他子零件的挂点会阻止发布。
     *
     * @param variant 包含安装项的零件变体
     * @param subPartName 持有展示位的子零件名
     * @param subsystemName 物品展示实例名
     */
    @Override
    public void validate(VariantAttr variant, String subPartName, String subsystemName) {
        if (!hasLocator(variant, subPartName, locator)) {
            throw locatorNotFound(variant, subPartName, subsystemName, locator);
        }
    }

    /**
     * 主线程根据安装项创建实例。
     *
     * @param owner 持有展示位的宿主
     * @param name 交互接线和存档使用的实例名
     * @return 独立的单槽物品展示
     */
    @Override
    public ItemDisplaySubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new ItemDisplaySubsystem(owner, name, this);
    }
}
