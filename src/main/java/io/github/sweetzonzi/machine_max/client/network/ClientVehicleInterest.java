package io.github.sweetzonzi.machine_max.client.network;

import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.molang.HudCameraEvents;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.roi.VehicleInterest;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleInterestPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.*;

/** 只提交视觉候选。收到服务端运行快照与活动通知后，由 ObjectManager 统一摘挂。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class ClientVehicleInterest {
    private static ClientLevel world;
    private static Set<UUID> last = Set.of();
    private static int renew;
    private record Candidate(UUID id, double priority) {}

    private ClientVehicleInterest() {}

    /**
     * 客户端主线程卸载世界时释放观察者状态。
     *
     * @param event 世界卸载事件
     */
    @SubscribeEvent
    public static void onUnload(LevelEvent.Unload event) {
        if (event.getLevel() == world) {
            world = null;
            last = Set.of();
        }
    }

    /**
     * 客户端主线程按最近一次世界渲染使用的相机和视场角选车，覆盖炮镜及第三人称视角。
     * 稳定集合只周期续期，完全离开时发送一次空集合。
     *
     * @param event 客户端 tick 尾事件
     */
    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        var level = mc.level;
        if (level == null || mc.player == null || mc.getConnection() == null || mc.isPaused()) return;
        if (world != level) {
            world = level;
            last = Set.of();
            renew = 0;
        }
        var camera = mc.gameRenderer.getMainCamera();
        if (!camera.isInitialized() || camera.getEntity() == null || camera.getEntity().level() != level) return;
        int height = mc.getWindow().getHeight();
        if (height <= 0) return;
        double aspect = (double) mc.getWindow().getWidth() / height;
        double tan = Math.tan(Math.toRadians(HudCameraEvents.worldFov()) * .5);
        var origin = camera.getPosition();
        var forward = SparkMathKt.toVec3(camera.getLookVector());
        var left = SparkMathKt.toVec3(camera.getLeftVector());
        var up = SparkMathKt.toVec3(camera.getUpVector());
        List<Candidate> candidates = new ArrayList<>();
        for (var vehicle : ObjectManager.clientAllVehicles.values()) {
            if (vehicle.level != level || vehicle.isRemoved) continue;
            var center = vehicle.getRoiCenter();
            double distanceSquared = center.distanceToSqr(mc.player.position());
            // 服务端保证近距跟踪。留出交叠区，避免刚越过近距边界时等待上行。
            if (distanceSquared < (VehicleInterest.NEAR - 16) * (VehicleInterest.NEAR - 16)
                    || distanceSquared > VehicleInterest.RANGE * VehicleInterest.RANGE) continue;
            var delta = center.subtract(origin);
            double score = VehicleInterest.priority(delta.dot(forward), delta.dot(left), delta.dot(up),
                    vehicle.getRoiRadius(), tan, aspect, height);
            if (score > 0) candidates.add(new Candidate(vehicle.uuid, score));
        }
        candidates.sort(Comparator.comparingDouble(Candidate::priority).reversed().thenComparing(Candidate::id));
        var selected = candidates.stream().limit(VehicleInterest.MAX_REQUESTS).map(Candidate::id).toList();
        if (last.size() == selected.size() && last.containsAll(selected)
                && (selected.isEmpty() || --renew > 0)) return;
        PacketDistributor.sendToServer(new VehicleInterestPayload(level.dimension(), selected));
        last = Set.copyOf(selected);
        renew = VehicleInterest.RENEW_TICKS;
    }
}
