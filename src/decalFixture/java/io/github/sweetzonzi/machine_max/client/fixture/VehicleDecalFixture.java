package io.github.sweetzonzi.machine_max.client.fixture;

import cn.solarmoon.spark_core.animation.model.ModelInstance;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.renderer.VehicleHitDecals;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.joml.Vector3f;

import java.util.*;

/** 开发客户端的实车夹具。仅在本地单人世界选取一个多子件部件，图案只存在于客户端实例。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class VehicleDecalFixture {
    private static RegularPart target;
    private static final List<UUID> IDS = new ArrayList<>();

    private VehicleDecalFixture() {}

    /**
     * 客户端主线程等待模型及挂入基线就绪，按相机到目标的入射方向演示多个独立根。
     * @param event 客户端 tick 结束事件。
     */
    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (FMLLoader.isProduction() || !"vehicle".equals(System.getProperty("mmDecalFixture"))) return;
        var mc = Minecraft.getInstance();
        if (target != null && (target.level != mc.level || target.rootSubPart.isRemoved || mc.getSingleplayerServer() == null)) {
            var model = target.getModelController().getModel();
            if (model != null) IDS.forEach(model::removeDecal);
            IDS.clear();
            target = null;
        }
        if (target != null || mc.getSingleplayerServer() == null || mc.player == null || mc.level == null
                || mc.isPaused() || mc.player.tickCount % 20 != 0) return;
        for (var vehicle : ObjectManager.registeredVehicles(mc.level)) {
            if (!ObjectManager.isVehicleActive(vehicle)) continue;
            for (var part : vehicle.partMap.values()) {
                if (part.subParts.size() < 2 || part.rootSubPart.tickCount < 20) continue;
                var model = part.getModelController().getModel();
                if (model == null || model.getOrigin().getBones().isEmpty()) continue;
                if (place(part, model, mc.player.getEyePosition())) {
                    target = part;
                    MachineMax.LOGGER.info("[DecalFixture] vehicle 部件 {}，独立子件数 {}", part.name, IDS.size());
                    return;
                }
            }
        }
    }

    /**
     * 按子件依次选取命中箱中心，只接受确实覆盖该子件可见骨骼的投影。
     * @param part 候选部件。
     * @param model 该部件的模型实例。
     * @param eye 本地玩家眼位。
     * @return 至少两组不同的运动骨骼接受图案时为真。
     */
    private static boolean place(RegularPart part, ModelInstance model, Vec3 eye) {
        var kinds = PenetrationResult.values();
        for (var sub : part.subParts.values()) {
            if (sub.isRemoved || sub.getBones().isEmpty()) continue;
            Vector3f localEye = sub.getWorldPositionMatrix(1f).invertAffine().transformPosition(eye.toVector3f());
            for (var key : sub.attr.hitBoxes.keySet()) {
                var pos = sub.attr.getHitBoxLocalCenter(key);
                if (pos == null) continue;
                var point = new Vec3(pos.x, pos.y, pos.z);
                var direction = point.subtract(new Vec3(localEye)).normalize();
                var contact = HitDecal.Contact.freeze(point, direction, direction.reverse());
                if (contact == null) continue;
                var result = kinds[IDS.size() % kinds.length];
                var style = sub.attr.hitBoxes.get(key).hitDecal(result);
                if (!style.enabled()) continue;
                var mark = contact.resolve(IDS.size() % 2 == 0 ? 88 : 48, result, style);
                var decal = VehicleHitDecals.project(sub, model, mark, 1f);
                if (decal == null || decal.getBones().stream().noneMatch(b -> sub.getBones().containsKey(b.getBoneName()))) continue;
                UUID id = UUID.randomUUID();
                model.addDecal(id, decal);
                IDS.add(id);
                break;
            }
            if (IDS.size() == 6) break;
        }
        if (IDS.size() >= 2) return true;
        IDS.forEach(model::removeDecal);
        IDS.clear();
        return false;
    }
}
