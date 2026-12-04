package io.github.sweetzonzi.machine_max.client.render.renderer;

import io.github.sweetzonzi.machine_max.client.render.renderer.block.FabricatorBlockEntityRenderer;
import io.github.sweetzonzi.machine_max.client.render.renderer.block.ResearchTableBlockEntityRenderer;
import io.github.sweetzonzi.machine_max.client.render.renderer.block.TotalStationBlockEntityRenderer;
import io.github.sweetzonzi.machine_max.common.registry.MMBlockEntities;
import io.github.sweetzonzi.machine_max.common.registry.MMEntities;
import net.minecraft.client.renderer.entity.NoopRenderer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/**
 * 在此注册所有Renderer和Layer
 */
@EventBusSubscriber(value = Dist.CLIENT)
public class MMRenderHandler {
    /** 注册原版渲染器；载具代理不提交模型，模型由世界渲染事件统一绘制。 */
    @SubscribeEvent
    public static void onEntityRendererRegistry(EntityRenderersEvent.RegisterRenderers event){
        event.registerEntityRenderer(MMEntities.MM_VEHICLE_ENTITY.get(), NoopRenderer::new);
        event.registerEntityRenderer(MMEntities.PROJECTILE_ENTITY.get(), ProjectileEntityRenderer::new);
        event.registerBlockEntityRenderer(MMBlockEntities.getFABRICATOR_BLOCK_ENTITY().get(), FabricatorBlockEntityRenderer::new);
        event.registerBlockEntityRenderer(MMBlockEntities.getRESEARCH_TABLE_BLOCK_ENTITY().get(), ResearchTableBlockEntityRenderer::new);
        event.registerBlockEntityRenderer(MMBlockEntities.getTOTAL_STATION_BLOCK_ENTITY().get(), TotalStationBlockEntityRenderer::new);
    }
}
