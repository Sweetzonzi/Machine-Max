package io.github.sweetzonzi.machine_max.network.handler;

import io.github.sweetzonzi.machine_max.client.render.gui.replay.HitReplayHud;
import cn.solarmoon.spark_core.api.ParticleEffects;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.client.render.post.ImpactLightSource;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileHitSounds;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload;
import io.github.sweetzonzi.machine_max.util.NonFiniteDiagnostics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * 零件命中的一次性表现：受击音效、命中粒子与命中光，只在客户端执行。
 *
 * <p>音效与火花共用同一个判据（{@code SubPart#isArmorPenetrated}）与同一个命中点，
 * 因此不可能出现"音效说击穿、火花说没击穿"这类错配。火花取自<b>材质</b>的 {@code visual.particles}
 * （{@code hit_pen} / {@code hit_un_pen}），碰撞箱可以在 {@code overwrite} 里覆写；音效是
 * 两个发声体的叠加——被击中方按材质取，弹头方在击穿时取<b>弹种</b>的
 * {@code sounds.fmod.hit_armour}（规则见 {@link ProjectileType.FmodSounds}）。
 * 履带装甲层吸收的命中整套改取履带型号的材质，
 * 与"吸收这件事发生在履带上"一致。</p>
 *
 * <p>双端都会注册此处理器。签名和静态初始化只用共通类型，客户端表现调用必须留在侧别判断之后。</p>
 *
 * @see SubPartHitEffectPayload
 */
public final class SubPartHitEffectHandler {

    /** 碰撞箱命中音效的本地播放音量。 */
    private static final float HIT_BOX_VOLUME = 0.5f;
    /** 履带吸收音效的本地播放音量。 */
    private static final float TRACK_VOLUME = 1.0f;
    /** 点光沿来袭侧抬离命中面，给表面法线响应留出一点距离。 */
    private static final double LIGHT_SURFACE_OFFSET_M = 0.12;

    private SubPartHitEffectHandler() {}

    /**
     * 客户端主线程先转交射手反馈，世界特效只在本地已解析目标且本批允许时播放。
     * @param payload 服务端合批发来的命中记录
     * @param context 载荷接收上下文（主线程）
     */
    public static void handle(SubPartHitEffectPayload payload, IPayloadContext context) {
        if (!FMLEnvironment.dist.isClient()) return;
        Level level = context.player().level();
        if (!level.isClientSide()) return;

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
            if (subPart == null || payload.replayOnly()) continue;
            HitBox hitBox = subPart.hitBoxes.get(entry.hitBoxKey());
            if (hitBox != null) play(level, subPart, hitBox, entry);
        }
    }

    /**
     * 播放一次命中表现。
     *
     * <p>音效是两层叠加：被击中方按材质取 {@code hit_pen}／{@code hit_un_pen} 并始终发声；击穿时再加
     * 一层弹种的 {@code sounds.fmod.hit_armour}——打穿了是弹的爆音叠装甲被撕开，没打穿只有装甲挨了一下。
     * 未击穿不加弹种事件是因为 {@code Shells_Hit} 只有一条 {@code hit_armour}，没有能表达"没打穿"的
     * 同档事件。弹种这一层没配事件、bank 未加载或客户端查不到这一发时静默，材质那一层不受影响。</p>
     *
     * @param level         维度（客户端）
     * @param subPart       被命中的子部件
     * @param hitBox        命中的碰撞箱
     * @param entry         本次已校验的命中记录
     */
    private static void play(Level level, SubPart subPart, HitBox hitBox, SubPartHitEffectPayload.Entry entry) {
        Vec3 pos = subPart.getPresentationPosition().add(entry.offsetX(), entry.offsetY(), entry.offsetZ());
        Vec3 sprayDir = new Vec3(entry.dirX(), entry.dirY(), entry.dirZ());
        boolean penetrated = entry.penetrated();
        boolean trackAbsorbed = entry.trackAbsorbed();

        // 两个发声体各响一层：弹头层只在击穿时存在（Shells_Hit 每组只有一条 hit_armour），
        // 被击中方那一层始终在响。
        if (penetrated) {
            ProjectileHitSounds.playArmourHit(level, entry.projectileId(), pos);
        }
        MaterialAttr material = resolveMaterial(subPart, hitBox, trackAbsorbed);
        MaterialAttr.MaterialSoundAttr sounds = material.sounds();
        SoundEvent sound = penetrated ? sounds.onHitPen() : sounds.onHitUnPen();
        level.playLocalSound(pos.x, pos.y, pos.z, sound, SoundSource.NEUTRAL,
                trackAbsorbed ? TRACK_VOLUME : HIT_BOX_VOLUME, 1.0f, false);

        MaterialAttr.MaterialVisualAttr visual = material.visual();
        ResourceLocation particle = penetrated ? visual.hitPen() : visual.hitUnPen();
        if (particle != null) {
            ParticleEffects.burst(level, particle, pos, SparkMathKt.toQuaternionf(ViewMath.axisAlong(sprayDir)));
        }
        if (entry.flashStrength() > 0f && visual.impactLight().isPresent()) {
            var light = visual.impactLight().get();
            float intensity = entry.flashStrength() * light.resolvedIntensityMultiplier();
            if (intensity > 0f) {
                // 击穿的喷射轴指向板内，未击穿的喷射轴是朝外的面法线。
                Vec3 lightPos = pos.add(sprayDir.normalize().scale(penetrated ? -LIGHT_SURFACE_OFFSET_M : LIGHT_SURFACE_OFFSET_M));
                ImpactLightSource.onImpact(level, lightPos, light.resolvedColor(), intensity);
            }
        }
    }

    /**
     * 取本次命中的材质：履带吸收时用履带型号解析出来的，其余用碰撞箱的（材质 + 覆写）。
     *
     * <p>履带在本机解析不到（型号缺失导致履带没建起来）时回退到碰撞箱材质——两者都描述
     * "打中了什么"，且失配只影响本机表现。</p>
     */
    private static MaterialAttr resolveMaterial(SubPart subPart, HitBox hitBox, boolean trackAbsorbed) {
        if (trackAbsorbed) {
            TrackLink track = subPart.trackLink;
            if (track != null) return track.attr().material();
        }
        return hitBox.getAttr().getEffectiveMaterial();
    }
}
