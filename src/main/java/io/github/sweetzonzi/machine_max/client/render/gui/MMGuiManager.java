package io.github.sweetzonzi.machine_max.client.render.gui;

import io.github.sweetzonzi.machine_max.client.render.gui.replay.HitReplayHud;
import cn.solarmoon.spark_core.event.PhysicsLevelTickEvent;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.input.CameraController;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.CustomHud;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.InteractHud;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.SightHud;
import io.github.sweetzonzi.machine_max.client.render.gui.hud3d.AssemblyHud3D;
import io.github.sweetzonzi.machine_max.client.render.gui.seat.SeatMapLayout;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.FabricatingScreen;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.BasicAiRelationsScreen;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.VehiclePaintScreen;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.ItemStorageSubsystemScreen;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.VehicleNamingScreen;
import io.github.sweetzonzi.machine_max.client.render.renderable.ITickableRenderable;
import io.github.sweetzonzi.machine_max.client.render.renderer.Hud3DRenderer;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.item.prop.PdaHelper;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.seat.SeatSwitchFeedback;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.event.VehicleStructureChangeEvent;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.api.distmarker.OnlyIn;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

import static io.github.sweetzonzi.machine_max.common.registry.MMMenus.*;
import static io.github.sweetzonzi.machine_max.common.registry.MMMenus.ITEM_STORAGE_SUBSYSTEM_MENU;

@OnlyIn(Dist.CLIENT)
@EventBusSubscriber(value = Dist.CLIENT)
public class MMGuiManager {
    public static Set<WeakReference<ITickableRenderable>> animatableWidgets = new CopyOnWriteArraySet<>();
    public static ReferenceQueue<ITickableRenderable> referenceQueue = new ReferenceQueue<>();
    public static CustomHud customHud = null;


    @SubscribeEvent
    public static void registerHud(RegisterGuiLayersEvent event){
        event.registerAboveAll(id("custom_hud"), new CustomHud());
        event.registerAboveAll(id("interact_hud"), new InteractHud());
        event.registerAboveAll(id("sight_hud"), new SightHud());
        event.registerAboveAll(id("hit_replay"), HitReplayHud.INSTANCE);
//        event.registerAboveAll(id("assembly_hud"), new AssemblyHud());
        Hud3DRenderer.register(new AssemblyHud3D());
    }

    /**
     * 结构变化只置脏，下一个 tick 再重算：一次结构变化只重算一次，避免在子系统握手与物理激活
     * 中途递归进来。事件双端都发，这里只关心客户端实例。
     */
    @SubscribeEvent
    private static void onVehicleStructureChanged(VehicleStructureChangeEvent event) {
        if (event.getVehicle() == null || !event.getVehicle().getLevel().isClientSide()) return;
        SeatMapLayout.invalidate(event.getVehicle());
    }

    private static ResourceLocation id(String path){
        return ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, path);
    }

    /**
     * 客户端初始化线程将菜单类型与界面构造器关联。
     * 涂装界面从服务端打开的菜单中读取载具标识，车外玩家也能使用。
     *
     * @param event NeoForge 提供的客户端菜单界面注册事件
     */
    @SubscribeEvent
    private static void registerScreens(RegisterMenuScreensEvent event) {
        event.register(FABRICATING_MENU.get(), FabricatingScreen::new);
        event.register(VEHICLE_NAMING_MENU.get(), VehicleNamingScreen::new);
        event.register(ITEM_STORAGE_SUBSYSTEM_MENU.get(), ItemStorageSubsystemScreen::new);
        event.register(BASIC_AI_RELATIONS_MENU.get(), BasicAiRelationsScreen::new);
        event.register(VEHICLE_PAINT_MENU.get(), VehiclePaintScreen::new);
    }

    /** 炮镜模式下需要隐藏的 HUD 图层（被这些遮挡瞄具视野） */
    private static final Set<ResourceLocation> CAMERA_MODE_HIDDEN_LAYERS = Set.of(
            VanillaGuiLayers.CAMERA_OVERLAYS,   // 原版摄像机覆盖（南瓜模糊等）
            VanillaGuiLayers.CROSSHAIR,         // 准心（炮镜有自己的分划板）
            VanillaGuiLayers.HOTBAR,            // 快捷栏
            VanillaGuiLayers.JUMP_METER,        // 跳跃蓄力条
            VanillaGuiLayers.EXPERIENCE_BAR,    // 经验条
            VanillaGuiLayers.PLAYER_HEALTH,     // 生命值
            VanillaGuiLayers.ARMOR_LEVEL,       // 护甲值
            VanillaGuiLayers.FOOD_LEVEL,        // 饱食度
            VanillaGuiLayers.VEHICLE_HEALTH,    // 载具血量（载具有自己的 HUD）
            VanillaGuiLayers.AIR_LEVEL,         // 氧气条
            VanillaGuiLayers.SELECTED_ITEM_NAME,// 选中物品名称
            VanillaGuiLayers.SPECTATOR_TOOLTIP, // 旁观者提示
            VanillaGuiLayers.EXPERIENCE_LEVEL,  // 经验等级
            VanillaGuiLayers.EFFECTS,           // 药水效果图标
            VanillaGuiLayers.SLEEP_OVERLAY      // 睡眠覆盖
    );

    @SubscribeEvent
    private static void onAnimTick(LevelTickEvent.Post event) {
        if (!event.getLevel().isClientSide()) return;
        try {
            tickSeatFeedback();
            WeakReference<ITickableRenderable> ref;
            while ((ref = (WeakReference<ITickableRenderable>) referenceQueue.poll()) != null) {
                // 从集合中移除已经失效的弱引用
                animatableWidgets.remove(ref);
            }

            for (WeakReference<ITickableRenderable> widget : animatableWidgets) {
                ITickableRenderable animatable = widget.get();
                if (animatable != null) {
                    animatable.animTick();
                }
            }
        } catch (Exception e) {
            MachineMax.LOGGER.warn("Error while ticking widget at main thread: ", e);
        }
    }

    // 等 CameraController.tick 发布本刻视线。转镜时手动补偿可失效并降为仅预测落点，
    // 提前采样会让渲染阶段把同一发的两个视图误判为换弹，连同有效落点一起丢弃。
    @SubscribeEvent(priority = EventPriority.LOW)
    private static void onHudTick(ClientTickEvent.Post event) {
        HitReplayHud.INSTANCE.tick();
        if (customHud == null) return;
        try {
            // 暂停菜单打开时客户端 tick 仍会推进，座位图的界面显隐可以随之刷新。
            customHud.tick();
        } catch (Exception e) {
            MachineMax.LOGGER.warn("Error while ticking custom HUD: ", e);
        }
    }

    private static void tickSeatFeedback() {
        LocalPlayer player = Minecraft.getInstance().player;
        SeatSubsystem seat = player != null
                && ((IEntityMixin) player).machine_Max$getControllingSubsystem() instanceof SeatSubsystem current
                ? current : null;
        SeatSwitchFeedback.tick(seat);
    }

    @SubscribeEvent
    private static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        clearVehicleHud();
    }

    @SubscribeEvent
    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) clearVehicleHud();
    }

    private static void clearVehicleHud() {
        HitReplayHud.INSTANCE.clear();
        SeatSwitchFeedback.clear();
        if (customHud != null) customHud.clearView();
        else SeatMapLayout.retain(Set.of());
    }

    @SubscribeEvent
    private static void onPhysicsTick(PhysicsLevelTickEvent.Post event) {
        if (!event.getLevel().getMcLevel().isClientSide()) return;
        try {
            if (customHud != null) customHud.physicsTick();
            WeakReference<ITickableRenderable> ref;
            while ((ref = (WeakReference<ITickableRenderable>) referenceQueue.poll()) != null) {
                // 从集合中移除已经失效的弱引用
                animatableWidgets.remove(ref);
            }

            for (WeakReference<ITickableRenderable> widget : animatableWidgets) {
                ITickableRenderable animatable = widget.get();
                if (animatable != null) {
                    if (animatable instanceof io.github.sweetzonzi.machine_max.client.render.renderable.GuiAnimatable hud
                            && hud.runtime().getAnimLevel() != event.getLevel().getMcLevel()) continue;
                    animatable.physicsTick();
                }
            }
        } catch (Exception e) {
            MachineMax.LOGGER.warn("Error while ticking widget at physics thread: ", e);
        }
    }

    @SubscribeEvent
    private static void renderHudEvent(RenderGuiLayerEvent.Pre event) {
        LocalPlayer player = Minecraft.getInstance().player;

        // 载具代理自身的血量由 Machine-Max HUD 展示，不显示原版坐骑血条。
        if (player != null && player.getVehicle() instanceof MMVehicleEntity
                && event.getName() == VanillaGuiLayers.VEHICLE_HEALTH) {
            event.setCanceled(true);
        }

        // 炮镜模式：仅隐藏遮挡瞄具视野的图层（使用黑名单，不影响其他模组添加的 HUD）
        if (CameraController.isCameraMode()) {
            if (CAMERA_MODE_HIDDEN_LAYERS.contains(event.getName())) {
                event.setCanceled(true);
            }
            return;
        }

        // 普通座椅模式：allowUseItems = false 时隐藏热栏
        if (player instanceof IEntityMixin passenger
                && passenger.machine_Max$getControllingSubsystem() instanceof SeatSubsystem seat
                && !seat.attr.isAllowUseItems()) {
            if (event.getName() == VanillaGuiLayers.HOTBAR) event.setCanceled(true);
        }

        // 设计模式：原版快捷栏的格位语义已与热栏脱钩，用蓝图选择条整体替代它
        if (event.getName() == VanillaGuiLayers.HOTBAR) {
            InteractionHand hand = PdaHelper.heldPdaHand(player);
            if (hand != null && PdaHelper.getData(player.getItemInHand(hand)).designMode()) {
                event.setCanceled(true);
            }
        }
    }
}
