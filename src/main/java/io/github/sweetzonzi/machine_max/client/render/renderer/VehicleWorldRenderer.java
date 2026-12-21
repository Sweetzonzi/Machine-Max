package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.compat.accelerated_rendering.ARCompat;
import cn.solarmoon.spark_core.event.RenderWorldShadowEvent;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.jetbrains.annotations.Nullable;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 仅绘制本地活跃车辆的 SubPart，独立于原版代理实体的跟踪与绑定。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class VehicleWorldRenderer {
    private static final double DETAILED_DISTANCE_SQUARED = 256.0 * 256.0;
    /** 只在实测会误判阶段白名单的版本中加载 VehicleArCompat，避免缺少可选模组时解析 AR 类。 */
    private static final boolean NEEDS_STAGE_WORKAROUND = ModList.get().getModContainerById(ARCompat.MOD_ID)
            .map(mod -> switch (mod.getModInfo().getVersion().toString()) {
                case "1.0.11-1.21.1-alpha", "1.0.18-1.21.1-alpha" -> true;
                default -> false;
            })
            .orElse(false);
    /** 履带实例和成员表按身份校验，避免结构同步后用旧包络剔除。 */
    private static final Map<TrackLink, TrackBounds> TRACK_BOUNDS = new IdentityHashMap<>();

    private record TrackBounds(List<SubPart> members, AABB box) {}

    private VehicleWorldRenderer() {
    }

    /** 零件的 LevelTick.Post 全部结束后合并履带盒；两个渲染阶段只读这一份。 */
    @SubscribeEvent
    public static void refreshTrackBounds(ClientTickEvent.Post event) {
        TRACK_BOUNDS.clear();
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        for (VehicleCore vehicle : ObjectManager.clientAllVehicles.values()) {
            if (vehicle.level != level || vehicle.isRemoved || !ObjectManager.isVehicleActive(vehicle)) continue;
            for (TrackLink link : vehicle.trackLinks) {
                if (link.isDisposed()) continue;
                List<SubPart> members = link.members();
                AABB bounds = TrackRenderer.buildCullingBounds(link, members);
                if (bounds != null) TRACK_BOUNDS.put(link, new TrackBounds(members, bounds));
            }
        }
    }

    /** 仅主动轮使用整带缓存；新建或换成员的履带在缓存可用前不剔除。 */
    @Nullable
    private static AABB cullingBounds(SubPart subPart) {
        AABB bounds = subPart.getRenderBoundingBox();
        TrackLink link = subPart.trackLink;
        if (bounds == null || link == null || link.isDisposed() || !link.isSprocket(subPart)) return bounds;
        TrackBounds cached = TRACK_BOUNDS.get(link);
        return cached != null && cached.members() == link.members() ? cached.box() : null;
    }

    /**
     * 在客户端渲染线程的实体阶段结束后提交近景和远景模型，沿用主画面的缓冲刷新顺序。
     * AR 的实体管线切换仅覆盖本次载具绘制，后续事件监听器继续使用进入时的管线。
     *
     * @param event 世界渲染阶段事件，仅处理 {@code AFTER_ENTITIES}
     */
    @SubscribeEvent
    public static void renderMain(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
        Minecraft client = Minecraft.getInstance();
        if (client.level == null) return;

        // AR 在分发事件前选定管线，必须在获取载具顶点缓冲前处理白名单误判。
        boolean pushed = NEEDS_STAGE_WORKAROUND && ARCompat.INSTANCE.getIS_LOADED() && VehicleArCompat.begin();
        try {
            renderVehicles(client.level, event.getCamera().getPosition(),
                    event.getPartialTick().getGameTimeDeltaPartialTick(false), event.getPoseStack(),
                    event.getFrustum(), client.renderBuffers().bufferSource(), false);
        } finally {
            if (pushed) VehicleArCompat.end();
        }
    }

    /** 用 Spark-Core 提供的阴影视图和缓冲提交投影；不裁掉仅在主画面之外的投影者。 */
    @SubscribeEvent
    public static void renderShadow(RenderWorldShadowEvent event) {
        renderVehicles(event.getLevel(), event.getCameraPosition(), event.getPartialTick(),
                event.getPoseStack(), event.getFrustum(), event.getBufferSource(), true);
    }

    /** 从登记表筛出本地活跃车辆。分裂后按部件的当前归属提交，无须等待代理实体。 */
    private static void renderVehicles(ClientLevel level, Vec3 cameraPosition, float partialTick,
                                       PoseStack poseStack, Frustum frustum, MultiBufferSource bufferSource,
                                       boolean shadow) {
        poseStack.pushPose();
        try {
            // 两个阶段已各自设置视图变换，只需去掉世界坐标中的相机平移。
            poseStack.translate(-cameraPosition.x, -cameraPosition.y, -cameraPosition.z);
            for (VehicleCore vehicle : ObjectManager.clientAllVehicles.values()) {
                if (vehicle.level != level || vehicle.isRemoved || !ObjectManager.isVehicleActive(vehicle)) continue;
                for (RegularPart part : vehicle.partMap.values()) {
                    if (part.assembly != vehicle) continue;
                    for (SubPart subPart : part.subParts.values()) {
                        if (subPart.isRemoved) continue;
                        AABB bounds = cullingBounds(subPart);
                        if (bounds != null && !frustum.isVisible(bounds)) {
                            continue;
                        }

                        Vec3 position = subPart.getPresentationPosition();
                        boolean detailed = position.distanceToSqr(cameraPosition) < DETAILED_DISTANCE_SQUARED;
                        int light = LightTexture.FULL_SKY;
                        if (!shadow && detailed) {
                            BlockPos lightPosition = BlockPos.containing(position);
                            if (level.hasChunkAt(lightPosition)) light = LevelRenderer.getLightColor(level, lightPosition);
                        }
                        SubPartRenderer.render(subPart, light, partialTick, poseStack, bufferSource, detailed, shadow);
                    }
                }
            }
        } finally {
            poseStack.popPose();
        }
    }
}
