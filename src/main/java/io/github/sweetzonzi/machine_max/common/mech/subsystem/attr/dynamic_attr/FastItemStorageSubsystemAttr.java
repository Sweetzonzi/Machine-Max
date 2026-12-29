package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.FastItemStorageSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.FastItemStorageSubsystemStaticAttr;
import net.minecraft.resources.ResourceLocation;

/** 展示物的中心和朝向取自当前子零件的模型定位器。 */
public final class FastItemStorageSubsystemAttr extends BasicSubsystemDynamicAttr {
    public static final MapCodec<FastItemStorageSubsystemAttr> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
            ResourceLocation.CODEC.fieldOf("definition").forGetter(AbstractSubsystemAttr::getModelName),
            Codec.STRING.fieldOf("locator").forGetter(attr -> attr.locator),
            Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE).optionalFieldOf("scale", 1f).forGetter(attr -> attr.scale)
    ).apply(instance, FastItemStorageSubsystemAttr::new));

    public final String locator;
    public final float scale;

    /**
     * 内容包加载时绑定型号及模型中的挂点。
     *
     * @param modelName 快捷储物架型号
     * @param locator 宿主子零件的定位器名称
     * @param scale 物品展示倍率，必须为有限正数
     */
    private FastItemStorageSubsystemAttr(ResourceLocation modelName, String locator, float scale) {
        super(modelName);
        this.locator = locator;
        this.scale = scale;
    }

    /**
     * 内容包编解码时提供登记表使用的安装项类型标识。
     *
     * @return 快捷储物安装项的共享编解码器
     */
    @Override
    public MapCodec<FastItemStorageSubsystemAttr> codec() {
        return CODEC;
    }

    /**
     * 读取解码时已核对类型的型号。
     *
     * @return 本安装项绑定的快捷储物型号
     */
    @Override
    public FastItemStorageSubsystemStaticAttr getStaticAttribute() {
        return (FastItemStorageSubsystemStaticAttr) staticAttribute;
    }

    /**
     * 内容包加载时检查展示挂点，缺失或位于其他子零件的挂点会阻止发布。
     *
     * @param variant 包含安装项的零件变体
     * @param subPartName 持有挂架的子零件名
     * @param subsystemName 挂架实例名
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
     * @param owner 持有挂架的宿主
     * @param name 交互接线和存档使用的实例名
     * @return 独立的单槽挂架
     */
    @Override
    public FastItemStorageSubsystem createSubsystem(ISubsystemHost owner, String name) {
        return new FastItemStorageSubsystem(owner, name, this);
    }
}
