package io.github.sweetzonzi.machine_max.common.mech.vehicle;

import cn.solarmoon.spark_core.api.ParticleEffects;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.common.mech.control.view.ViewMath;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileHitSounds;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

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
 * <p><b>调用线程：</b>客户端主线程（由命中表现包的处理器调用）。</p>
 *
 * @see io.github.sweetzonzi.machine_max.network.payload.SubPartHitEffectPayload
 */
public final class SubPartHitEffects {

    /** 碰撞箱命中音效的播放音量，与原先服务端 {@code playSound} 的取值一致。 */
    private static final float HIT_BOX_VOLUME = 0.5f;
    /** 履带吸收音效的播放音量，与原先服务端 {@code playSound} 的取值一致。 */
    private static final float TRACK_VOLUME = 1.0f;
    /** 点光沿来袭侧抬离命中面，给表面法线响应留出一点距离。 */
    private static final double LIGHT_SURFACE_OFFSET_M = 0.12;

    @FunctionalInterface
    public interface LightSink {
        void emit(Level level, Vec3 position, Vec3i color, float intensity);
    }

    private static LightSink lightSink = (level, position, color, intensity) -> {};

    private SubPartHitEffects() {
    }

    /**
     * 客户端初始化时绑定世界点光的登记入口，专用服务端保持空实现。
     * @param sink 收到命中时调用的客户端回调
     */
    public static void setLightSink(LightSink sink) {
        lightSink = sink;
    }

    /**
     * 播放一次命中表现。
     *
     * <p>非客户端调用直接返回：服务端不播表现，表现一律由客户端按同一份内容包配置重建。</p>
     *
     * <p>音效是两层叠加：被击中方按材质取 {@code hit_pen}／{@code hit_un_pen} 并始终发声；击穿时再加
     * 一层弹种的 {@code sounds.fmod.hit_armour}——打穿了是弹的爆音叠装甲被撕开，没打穿只有装甲挨了一下。
     * 未击穿不加弹种事件是因为 {@code Shells_Hit} 只有一条 {@code hit_armour}，没有能表达"没打穿"的
     * 同档事件。弹种这一层没配事件、bank 未加载或客户端查不到这一发时静默，材质那一层不受影响。</p>
     *
     * @param level         维度（客户端）
     * @param subPart       被命中的子部件
     * @param hitBox        命中的碰撞箱
     * @param offset        命中点相对子部件呈现位置的偏移（世界轴）
     * @param sprayDir      喷射轴（击穿为弹体穿出方向，未击穿与跳弹为命中面法线）
     * @param penetrated    是否击穿
     * @param trackAbsorbed 是否被履带装甲层吸收
     * @param projectileId  打出这一击的投射物 id；{@code 0} 表示没有弹种侧音效可试
     * @param flashStrength 无量纲的单次命中光强度 [0, 1]，未乘材料倍率
     */
    public static void play(Level level, SubPart subPart, HitBox hitBox,
                            Vec3 offset, Vec3 sprayDir,
                            boolean penetrated, boolean trackAbsorbed,
                            int projectileId, float flashStrength) {
        if (!level.isClientSide()) return;

        Vec3 pos = subPart.getPresentationPosition().add(offset);

        // 两个发声体各响一层：弹头层只在击穿时存在（Shells_Hit 每组只有一条 hit_armour），
        // 被击中方那一层始终在响。
        if (penetrated) {
            ProjectileHitSounds.playArmourHit(level, projectileId, pos);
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
        if (flashStrength > 0f && visual.impactLight().isPresent()) {
            var light = visual.impactLight().get();
            float intensity = flashStrength * light.resolvedIntensityMultiplier();
            if (intensity > 0f) {
                // 击穿的喷射轴指向板内，未击穿的喷射轴是朝外的面法线。
                Vec3 lightPos = pos.add(sprayDir.normalize().scale(penetrated ? -LIGHT_SURFACE_OFFSET_M : LIGHT_SURFACE_OFFSET_M));
                lightSink.emit(level, lightPos, light.resolvedColor(), intensity);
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
