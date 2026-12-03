package io.github.sweetzonzi.machine_max.client.compat.jade;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ray.SubPartRayHit;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import snownee.jade.api.EntityAccessor;
import snownee.jade.api.IEntityComponentProvider;
import snownee.jade.api.ITooltip;
import snownee.jade.api.config.IPluginConfig;

import java.util.Locale;

public enum MMVehicleEntityStatusProvider implements IEntityComponentProvider {
    INSTANCE;

    // 保留已有 UID，避免重置用户的 Jade 插件配置。
    private static final ResourceLocation UID = ResourceLocation.fromNamespaceAndPath(
            MachineMax.MOD_ID,
            "mm_part_entity_status"
    );

    @Override
    public ResourceLocation getUid() {
        return UID;
    }

    @Override
    public void appendTooltip(ITooltip tooltip, EntityAccessor accessor, IPluginConfig config) {
        if (!(accessor.getEntity() instanceof MMVehicleEntity vehicleEntity)) return;
        SubPartRayHit hit = resolveHit(accessor, vehicleEntity);
        if (hit == null) return;

        tooltip.add(Component.translatable(
                MMLanguageRegistry.TOOLTIP_JADE_SUBPART_DURABILITY.tag,
                formatDurabilityStatus(hit.subPart().getDurability(), hit.subPart().getMaxDurability())
        ));
    }

    /** 按 Jade 当前命中点验证其对应的精确载具 HitBox。 */
    @Nullable
    static SubPartRayHit resolveHit(EntityAccessor accessor, MMVehicleEntity vehicleEntity) {
        if (accessor.getEntity() != vehicleEntity || accessor.getLevel() != vehicleEntity.level()) return null;
        Vec3 start = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        Vec3 end = accessor.getHitResult().getLocation();
        return vehicleEntity.findDirectSubPartHit(accessor.getPlayer(), start, end);
    }

    private static String formatDurabilityStatus(float current, float max) {
        float safeCurrent = Math.max(0f, current);
        if (max <= 0f) {
            return String.format(Locale.ROOT, "%.0f/N/A (N/A)", safeCurrent);
        }
        float safeMax = Math.max(0f, max);
        float percent = safeCurrent * 100f / safeMax;
        return String.format(Locale.ROOT, "%.0f/%.0f (%.1f%%)", safeCurrent, safeMax, percent);
    }
}
