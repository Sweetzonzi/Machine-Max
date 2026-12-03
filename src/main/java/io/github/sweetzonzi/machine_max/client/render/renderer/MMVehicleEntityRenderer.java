package io.github.sweetzonzi.machine_max.client.render.renderer;

import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.resources.ResourceLocation;

/** 代理只提供实体与地图身份；载具模型仍由现有零件渲染器绘制。 */
public final class MMVehicleEntityRenderer extends EntityRenderer<MMVehicleEntity> {
    public MMVehicleEntityRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    @Override
    public ResourceLocation getTextureLocation(MMVehicleEntity entity) {
        return ResourceLocation.withDefaultNamespace("textures/misc/underwater.png");
    }
}
