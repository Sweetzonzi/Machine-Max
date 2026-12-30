package io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.common.visual.HudLayout;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;
import java.util.List;
import java.util.Optional;

/** 实体视点的公共光学与发现配置；固定式与可转式各自定义运动能力。 */
@Getter
public abstract class AbstractViewpointSubsystemStaticAttr extends BasicSubsystemStaticAttr {
    /** 变焦倍率的参考垂直视场角，单位为度。 */
    public static final float REFERENCE_FOV = 70f;
    /** 设备切入时的基础倍率。 */
    public final float baseZoom;
    /** 设备允许的最大倍率。 */
    public final float maxZoom;
    /** 炮镜视角 HUD 的资源地址，HudLayout.EMPTY 表示无布局。 */
    public final ResourceLocation scopeHudLayout;
    /** 设备接受的发现频道；操作者通过握手把设备加入候选列表。 */
    public final List<String> discoveryInputs;
    /** 是否允许通过切换键选择此设备。 */
    public final boolean allowCycle;
    /** 目标发现、识别与锁定能力；{@code null} 表示纯观察视点，不控制目标获取。 */
    @Nullable
    public final ViewpointTargeting targeting;

    /** 相机和固定瞄具共用的平铺字段组。只在编解码阶段构造，运行时直接读取设备属性。 */
    public record Viewpoint(float baseZoom, float maxZoom, ResourceLocation scopeHudLayout,
                            List<String> discoveryInputs, boolean allowCycle, Optional<ViewpointTargeting> targeting) {
        static final MapCodec<Viewpoint> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
                Codec.FLOAT.optionalFieldOf("base_zoom", 1f).forGetter(Viewpoint::baseZoom),
                Codec.FLOAT.optionalFieldOf("max_zoom", 1f).forGetter(Viewpoint::maxZoom),
                ResourceLocation.CODEC.optionalFieldOf("scope_hud_layout", HudLayout.EMPTY).forGetter(Viewpoint::scopeHudLayout),
                Codec.STRING.listOf().optionalFieldOf("discovery_inputs", List.of("camera_sight")).forGetter(Viewpoint::discoveryInputs),
                Codec.BOOL.optionalFieldOf("allow_cycle", true).forGetter(Viewpoint::allowCycle),
                ViewpointTargeting.CODEC.optionalFieldOf("targeting").forGetter(Viewpoint::targeting)
        ).apply(instance, Viewpoint::new));
    }

    protected AbstractViewpointSubsystemStaticAttr(BasicAttr basic, BasicSoundAttr sounds,
                                                    BasicParticleAttr particles, Viewpoint view) {
        super(basic, sounds, particles);
        this.baseZoom = view.baseZoom;
        this.maxZoom = view.maxZoom;
        this.scopeHudLayout = view.scopeHudLayout;
        this.discoveryInputs = List.copyOf(view.discoveryInputs);
        this.allowCycle = view.allowCycle;
        this.targeting = view.targeting.orElse(null);
    }

    /** @return 型号编码时使用的公共字段，含纯观察设备的空锁定能力。 */
    final Viewpoint viewpoint() {
        return new Viewpoint(baseZoom, maxZoom, scopeHudLayout, discoveryInputs, allowCycle, Optional.ofNullable(targeting));
    }
}
