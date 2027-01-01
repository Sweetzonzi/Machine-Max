package io.github.sweetzonzi.machine_max.client.render.beam;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.MMRenderTypes;
import io.github.sweetzonzi.machine_max.client.render.post.IrisShaderPack;
import io.github.sweetzonzi.machine_max.common.mech.beam.BeamPreset;
import io.github.sweetzonzi.machine_max.common.mech.beam.BeamVisualEvent;
import io.github.sweetzonzi.machine_max.common.mech.ray.PlatformRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ParticleStatus;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * 客户端活跃光束管理器：维护双端插值端点、寿命衰减，并在世界渲染阶段统一绘制与向线光源供给采样。
 *
 * <p>同时服务几何渲染与 {@code BeamLightSource}，保证画面光束与屏幕空间线照明完全同帧同位。</p>
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class ClientBeamManager {

    public static final ClientBeamManager INSTANCE = new ClientBeamManager();
    private static final int MAX_BEAMS = 128;

    private final ArrayDeque<ActiveBeam> beams = new ArrayDeque<>();
    @Nullable
    private ClientLevel currentLevel;

    private ClientBeamManager() {
    }

    @FunctionalInterface
    public interface ActiveBeamVisitor {
        void visit(BeamPreset preset, Vec3 startWorld, Vec3 endWorld, boolean impacted, float alpha);
    }

    /**
     * 一条活跃光束的客户端状态：仅在 {@code gameTime} 推进时滚动 {@code prev*}，同一 tick 内重复刷新只更新 {@code curr*}，渲染与线光源按 {@code partialTick} 在前后端点间独立线性插值。
     */
    public static final class ActiveBeam {
        final int beamKey;
        BeamPreset preset;
        Vec3 prevStart;
        Vec3 currStart;
        Vec3 prevEnd;
        Vec3 currEnd;
        Vec3 up;
        boolean impacted;
        boolean scattered;
        Vec3 impactNormal;
        final double bornTime;
        double refreshedTime;
        long lastUpdateTick;

        public ActiveBeam(int beamKey, BeamPreset preset, Vec3 start, Vec3 end, Vec3 up,
                          boolean impacted, double now, long gameTime) {
            this(beamKey, preset, start, end, up, impacted, false, Vec3.ZERO, now, gameTime);
        }

        public ActiveBeam(int beamKey, BeamPreset preset, Vec3 start, Vec3 end, Vec3 up,
                          boolean impacted, boolean scattered, Vec3 impactNormal, double now, long gameTime) {
            this.beamKey = beamKey;
            this.preset = preset;
            this.prevStart = start;
            this.currStart = start;
            this.prevEnd = end;
            this.currEnd = end;
            this.up = up;
            this.impacted = impacted;
            this.scattered = scattered;
            this.impactNormal = impactNormal;
            this.bornTime = now;
            this.refreshedTime = now;
            this.lastUpdateTick = gameTime;
        }

        public void refresh(Vec3 start, Vec3 end, Vec3 up, boolean impacted, double now, long gameTime) {
            refresh(start, end, up, impacted, false, Vec3.ZERO, now, gameTime);
        }

        public void refresh(Vec3 start, Vec3 end, Vec3 up, boolean impacted,
                            boolean scattered, Vec3 impactNormal, double now, long gameTime) {
            if (gameTime != this.lastUpdateTick) {
                this.prevStart = this.currStart;
                this.prevEnd = this.currEnd;
                this.lastUpdateTick = gameTime;
            }
            this.currStart = start;
            this.currEnd = end;
            this.up = up;
            this.impacted = impacted;
            this.scattered = scattered;
            this.impactNormal = impactNormal;
            this.refreshedTime = now;
        }

        public boolean isScattered() {
            return scattered;
        }

        public Vec3 impactNormal() {
            return impactNormal;
        }

        public void alignPrevious() {
            this.prevStart = this.currStart;
            this.prevEnd = this.currEnd;
        }

        public void triggerStop(double now) {
            double fadeDeadline = now - (preset.durationTicks() - preset.fadeOutTicks());
            this.refreshedTime = Math.min(this.refreshedTime, fadeDeadline);
        }

        public Vec3 sampleStart(float partialTick) {
            return prevStart.lerp(currStart, partialTick);
        }

        public Vec3 sampleEnd(float partialTick) {
            return prevEnd.lerp(currEnd, partialTick);
        }

        public float age(double now) {
            return (float) Math.max(0.0, now - bornTime);
        }

        public float remaining(double now) {
            return preset.durationTicks() - (float) (now - refreshedTime);
        }

        public float evaluateAlpha(double now) {
            float ageTicks = age(now);
            float rem = remaining(now);
            if (rem <= 0f || ageTicks < 0f) {
                return 0f;
            }
            float fadeIn = preset.fadeInTicks() > 0f ? ageTicks / preset.fadeInTicks() : 1f;
            float fadeOut = preset.fadeOutTicks() > 0f ? rem / preset.fadeOutTicks() : 1f;
            return Math.clamp(Math.min(1f, Math.min(fadeIn, fadeOut)), 0f, 1f);
        }
    }

    private void switchLevel(@Nullable ClientLevel level) {
        if (currentLevel != level) {
            beams.clear();
            currentLevel = level;
        }
    }

    public void record(BeamVisualEvent event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || level.dimension() != event.dimension()) {
            return;
        }
        switchLevel(level);
        if (!Double.isFinite(event.start().distanceToSqr(event.end()))) {
            return;
        }

        double partial = mc.getTimer().getGameTimeDeltaPartialTick(true);
        long gameTime = level.getGameTime();
        double now = gameTime + partial;
        BeamPreset preset = event.preset();

        if (preset.isSustainedVisual()) {
            ActiveBeam existing = findContinuous(event.beamKey(), preset, now);
            if (event.stop()) {
                if (existing != null) {
                    existing.triggerStop(now);
                }
                return;
            }
            if (existing != null) {
                existing.refresh(event.start(), event.end(), event.up(), event.impacted(),
                        event.scattered(), event.impactNormal(), now, gameTime);
                return;
            }
        }
        if (event.stop()) {
            return;
        }
        if (beams.size() >= MAX_BEAMS) {
            beams.removeFirst();
        }
        beams.addLast(new ActiveBeam(
                event.beamKey(), preset,
                event.start(), event.end(), event.up(),
                event.impacted(), event.scattered(), event.impactNormal(), now, gameTime
        ));
    }

    @Nullable
    private ActiveBeam findContinuous(int beamKey, BeamPreset preset, double now) {
        Iterator<ActiveBeam> iter = beams.descendingIterator();
        while (iter.hasNext()) {
            ActiveBeam beam = iter.next();
            if (beam.beamKey == beamKey && beam.preset == preset
                    && now >= beam.refreshedTime
                    && (now - beam.refreshedTime) < preset.durationTicks()) {
                return beam;
            }
        }
        return null;
    }

    public void forEachActiveBeam(Level level, float partialTick, ActiveBeamVisitor visitor) {
        if (currentLevel != level || beams.isEmpty()) {
            return;
        }
        double now = level.getGameTime() + partialTick;
        for (ActiveBeam beam : beams) {
            float alpha = beam.evaluateAlpha(now);
            if (alpha <= 0f || now < beam.refreshedTime - 1.0) {
                continue;
            }
            visitor.visit(
                    beam.preset,
                    beam.sampleStart(partialTick),
                    beam.sampleEnd(partialTick),
                    beam.impacted,
                    alpha
            );
        }
    }

    @SubscribeEvent
    private static void onClientTick(ClientTickEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        INSTANCE.switchLevel(level);
        if (level == null || INSTANCE.beams.isEmpty()) {
            return;
        }
        long gameTime = level.getGameTime();
        double now = gameTime;
        Iterator<ActiveBeam> iter = INSTANCE.beams.iterator();
        while (iter.hasNext()) {
            ActiveBeam beam = iter.next();
            if (beam.remaining(now) <= 0f || now < beam.refreshedTime - 1.0) {
                iter.remove();
            } else if (gameTime > beam.lastUpdateTick + 1L) {
                beam.alignPrevious();
            }
        }
    }

    @SubscribeEvent
    private static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        INSTANCE.switchLevel(null);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    private static void onRenderStage(RenderLevelStageEvent event) {
        RenderLevelStageEvent.Stage targetStage = IrisShaderPack.isInstalled()
                ? RenderLevelStageEvent.Stage.AFTER_ENTITIES
                : RenderLevelStageEvent.Stage.AFTER_PARTICLES;
        if (event.getStage() != targetStage) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        INSTANCE.switchLevel(level);
        if (level == null || INSTANCE.beams.isEmpty() || IrisShaderPack.isRenderingShadowPass()) {
            return;
        }

        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        double now = level.getGameTime() + partialTick;
        Vec3 camPos = event.getCamera().getPosition();
        Frustum frustum = event.getFrustum();
        Matrix4f poseMatrix = event.getPoseStack().last().pose();
        Matrix4f viewRotation = event.getModelViewMatrix();
        MultiBufferSource.BufferSource bufferSource = mc.renderBuffers().bufferSource();
        VertexConsumer buffer = bufferSource.getBuffer(MMRenderTypes.beamGlow());

        ParticleStatus status = mc.options.particles().get();
        int quality = switch (status) {
            case MINIMAL -> 0;
            case DECREASED -> 1;
            default -> 2;
        };

        BeamGeometry.RayClipper scatterClipper = quality >= 1
                ? (relOrigin, rayDir, maxLen) -> clipScatterRay(level, camPos, relOrigin, rayDir, maxLen)
                : null;

        boolean drawn = false;
        Iterator<ActiveBeam> iter = INSTANCE.beams.iterator();
        while (iter.hasNext()) {
            ActiveBeam beam = iter.next();
            float remaining = beam.remaining(now);
            if (remaining <= 0f || now < beam.refreshedTime - 1.0) {
                iter.remove();
                continue;
            }
            BeamPreset preset = beam.preset;
            Vec3 worldStart = beam.sampleStart(partialTick);
            Vec3 worldEnd = beam.sampleEnd(partialTick);
            double width = Math.max(preset.width(), preset.height()) * Math.max(preset.startScale(), preset.endScale());
            double margin = Math.max(
                    width * Math.max(1.0, Math.max(preset.glowScale(), Math.max(preset.ringSize(), preset.helixRadiusScale()))),
                    Math.max(preset.muzzleGlowSize(), preset.impactGlowSize())
            );
            if (beam.scattered) {
                margin = Math.max(margin, 5.5);
            }
            if (!frustum.isVisible(new AABB(worldStart, worldEnd).inflate(margin))) {
                continue;
            }

            BeamGeometry.draw(
                    buffer,
                    poseMatrix,
                    viewRotation,
                    worldStart.subtract(camPos),
                    worldEnd.subtract(camPos),
                    beam.up,
                    preset,
                    beam.age(now),
                    remaining,
                    beam.impacted,
                    true,
                    quality,
                    beam.beamKey,
                    beam.scattered,
                    beam.impactNormal,
                    scatterClipper
            );
            drawn = true;
        }

        if (drawn && targetStage == RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            bufferSource.endBatch(MMRenderTypes.beamGlow());
        }
    }

    private static double clipScatterRay(ClientLevel level, Vec3 camPos, Vec3 relOrigin, Vec3 rayDir, double maxLen) {
        Vec3 worldStart = camPos.add(relOrigin);
        Vec3 worldEnd = worldStart.add(rayDir.scale(maxLen));
        RayHit hit = PlatformRayHit.clipTerrain(level, null, worldStart, worldEnd,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, false);
        if (hit != null) {
            return Math.min(maxLen, worldStart.distanceTo(hit.point()));
        }
        return maxLen;
    }
}
