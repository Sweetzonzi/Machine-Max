package io.github.sweetzonzi.machine_max.client.network;

import cn.solarmoon.spark_core.api.ParticleEffects;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.client.render.gui.replay.HitReplayHud;
import io.github.sweetzonzi.machine_max.client.render.post.ImpactLightSource;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.HitDecalStyle;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileHitSounds;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload;
import io.github.sweetzonzi.machine_max.util.NonFiniteDiagnostics;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** 客户端主线程按子件维护弹痕，按本地观察位置和每 tick 预算播放声光。 */
public final class ClientSubPartHits {
    private static final Set<SubPart> waiting = Collections.newSetFromMap(new WeakHashMap<>());
    private static long budgetTick = Long.MIN_VALUE;
    private static int soundsLeft, particlesLeft, lightsLeft;
    /** 碰撞箱命中音效的本地播放音量。 */
    private static final float HIT_BOX_VOLUME = 0.5f;
    /** 履带吸收音效的本地播放音量。 */
    private static final float TRACK_VOLUME = 1.0f;
    /** 点光沿来袭侧抬离命中面，给表面法线响应留出一点距离。 */
    private static final double LIGHT_SURFACE_OFFSET_M = 0.12;

    private ClientSubPartHits() {}

    /** 客户端主线程在一批弹丸全部登记后检查尚有等待项的子件。
     * @param level 本批弹丸所在世界
     */
    public static void spawned(Level level) {
        if (!waiting.isEmpty()) {
            waiting.removeIf(sub -> sub.isRemoved || sub.level != level || !sub.resolvePendingHitDecals());
        }
    }

    /** 客户端主线程先处理回放和队列，视觉裁剪不影响逻辑记录。
     * @param level 当前世界
     * @param payload 按子件分片的命中
     */
    public static void handle(Level level, SubPartHitEffectPayload payload) {
        if (budgetTick != level.getGameTime()) {
            budgetTick = level.getGameTime();
            soundsLeft = 64;
            particlesLeft = switch (Minecraft.getInstance().options.particles().get()) {
                case ALL -> 64;
                case DECREASED -> 16;
                case MINIMAL -> 0;
            };
            lightsLeft = 16;
        }
        var camera = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
        DestroyableObject obj = ObjectManager.getDestroyableObject(level, payload.subPartId());
        SubPart subPart = obj instanceof SubPart part ? part : null;

        for (SubPartHitEffectPayload.Entry entry : payload.entries()) {
            if (!entry.isFinite()) {
                NonFiniteDiagnostics.reportOnce("subpart-hit-effect/" + payload.subPartId(),
                        () -> NonFiniteDiagnostics.world(level) + " rejectedHitEffect=" + entry);
                continue;
            }
            if (entry.feedback() != SubPartHitEffectPayload.Feedback.NONE) {
                HitReplayHud.INSTANCE.accept(payload.subPartId(), entry);
            }
            if (subPart == null || subPart.isRemoved || payload.replayOnly()) continue;
            Vec3 offset = entry.offset();
            Vec3 spray = entry.spray();
            var contact = entry.contact();
            HitBox hitBox = subPart.hitBoxes.get(entry.hitBoxKey(subPart));
            if (contact != null) {
                // 留痕资格以服务端为准。缺失命中箱时也要保持维修与淘汰顺序。
                var style = hitBox == null ? HitDecalStyle.DEFAULT : hitBox.getAttr().hitDecal(entry.result());
                if (entry.projectileId() == 0) {
                    subPart.addHitDecal(contact.resolve(HitDecal.UNKNOWN_CALIBER, entry.result(), style));
                } else if (ObjectManager.getDestroyableObject(level, entry.projectileId()) instanceof BallisticProjectile projectile) {
                    subPart.addHitDecal(contact.resolve(projectile.getCaliber(), entry.result(), style));
                } else {
                    subPart.addHitDecal(new HitDecal.Pending(entry.projectileId(), contact, entry.result(), style));
                    waiting.add(subPart);
                }
                var rotation = subPart.getPresentationRotation();
                offset = new Vec3(rotation.transform(contact.pointLocal().toVector3f()));
                spray = new Vec3(rotation.transform((entry.penetrated() ? contact.direction() : contact.outward()).toVector3f()));
            }
            Vec3 pos = subPart.getPresentationPosition().add(offset);
            double distance = camera.distanceToSqr(pos);
            if (distance >= 96 * 96) continue;
            if (hitBox != null) play(level, subPart, hitBox, entry, pos, spray, distance);
        }
    }

    /** 客户端主线程按距离与预算分别播放音效、火花和闪光。
     * @param level 客户端世界
     * @param subPart 命中子件
     * @param hitBox 命中箱
     * @param entry 服务端结算结果
     * @param pos 世界命中点，格
     * @param sprayDir 世界喷射方向
     * @param distance 相机距离平方，格²
     */
    private static void play(Level level, SubPart subPart, HitBox hitBox, SubPartHitEffectPayload.Entry entry,
                             Vec3 pos, Vec3 sprayDir, double distance) {
        boolean penetrated = entry.penetrated();
        MaterialAttr material = resolveMaterial(subPart, hitBox, entry.trackAbsorbed());
        if (soundsLeft > 0) {
            soundsLeft--;
            if (penetrated) ProjectileHitSounds.playArmourHit(level, entry.projectileId(), pos);
            var sounds = material.sounds();
            SoundEvent sound = penetrated ? sounds.onHitPen() : sounds.onHitUnPen();
            level.playLocalSound(pos.x, pos.y, pos.z, sound, SoundSource.NEUTRAL,
                    entry.trackAbsorbed() ? TRACK_VOLUME : HIT_BOX_VOLUME, 1.0f, false);
        }
        var visual = material.visual();
        ResourceLocation particle = penetrated ? visual.hitPen() : visual.hitUnPen();
        if (particle != null && particlesLeft > 0 && sprayDir.lengthSqr() > 1e-12) {
            particlesLeft--;
            ParticleEffects.burst(level, particle, pos, SparkMathKt.toQuaternionf(ViewMath.axisAlong(sprayDir)));
        }
        if (distance < 64 * 64 && lightsLeft > 0 && entry.flashStrength() > 0f && visual.impactLight().isPresent()) {
            var light = visual.impactLight().get();
            float intensity = entry.flashStrength() * light.resolvedIntensityMultiplier();
            if (intensity > 0f) {
                lightsLeft--;
                // 击穿的喷射轴指向板内，未击穿的喷射轴是朝外的面法线。
                Vec3 lightPos = pos.add(sprayDir.normalize().scale(penetrated ? -LIGHT_SURFACE_OFFSET_M : LIGHT_SURFACE_OFFSET_M));
                ImpactLightSource.onImpact(level, lightPos, light.resolvedColor(), intensity);
            }
        }
    }

    /**
     * 客户端主线程按实际受击层解析本地材质。
     * @param subPart 命中子件
     * @param hitBox 命中箱
     * @param trackAbsorbed 履带是否吸收本次接触
     * @return 可用的履带材质，其他情况取命中箱有效材质
     */
    private static MaterialAttr resolveMaterial(SubPart subPart, HitBox hitBox, boolean trackAbsorbed) {
        if (trackAbsorbed) {
            TrackLink track = subPart.trackLink;
            if (track != null) return track.attr().material();
        }
        return hitBox.getAttr().getEffectiveMaterial();
    }
}
