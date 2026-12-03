package io.github.sweetzonzi.machine_max.client.render.renderer;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** 载具唯一实体的实体渲染器，并在实体管线内绘制近处的各个 SubPart。 */
public final class MMVehicleEntityRenderer extends EntityRenderer<MMVehicleEntity> {
    private final BlockPos.MutableBlockPos reusableBlockPos = new BlockPos.MutableBlockPos();

    public MMVehicleEntityRenderer(EntityRendererProvider.Context context) {
        super(context);
    }

    @Override
    public ResourceLocation getTextureLocation(MMVehicleEntity entity) {
        return ResourceLocation.withDefaultNamespace("textures/misc/underwater.png");
    }

    @Override
    public boolean shouldRender(MMVehicleEntity entity, Frustum camera, double camX, double camY, double camZ) {
        VehicleCore vehicle = entity.getVehicleCore();
        if (vehicle == null || entity.isRemoved()) return false;

        AABB fallbackBounds = vehicle.getActorBounds();
        for (RegularPart part : vehicle.partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                Vec3 position = subPart.getPresentationPosition();
                if (!VehicleRenderDistance.isEntityRenderOwner(
                        position.x - camX, position.y - camY, position.z - camZ)) continue;

                AABB bounds = subPart.getPhysicsBoundingBox();
                if (bounds == null) bounds = fallbackBounds;
                if (bounds == null) bounds = entity.getBoundingBoxForCulling();
                if (camera.isVisible(TrackRenderer.cullingAabb(subPart, bounds))) return true;
            }
        }
        return false;
    }

    @Override
    public void render(MMVehicleEntity entity, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight) {
        VehicleCore vehicle = entity.getVehicleCore();
        if (vehicle == null) return;
        Vec3 cameraPosition = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();

        for (RegularPart part : vehicle.partMap.values()) {
            for (SubPart subPart : part.subParts.values()) {
                Vec3 position = subPart.getPresentationPosition();
                if (!VehicleRenderDistance.isEntityRenderOwner(
                        position.x - cameraPosition.x, position.y - cameraPosition.y, position.z - cameraPosition.z)) {
                    continue;
                }

                var physicalPosition = subPart.transform.getTranslation();
                reusableBlockPos.set((int) physicalPosition.x,
                        (int) (physicalPosition.y + entity.getBbHeight()), (int) physicalPosition.z);
                int blockLight = getBlockLightLevel(entity, reusableBlockPos);
                int skyLight = getSkyLightLevel(entity, reusableBlockPos);
                SubPartRenderer.render(entity, subPart, blockLight, skyLight, partialTick,
                        poseStack, bufferSource);
            }
        }
        super.render(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight);
    }
}
