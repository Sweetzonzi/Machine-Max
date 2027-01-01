package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.sound.ISoundSpreader;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.projectile.MuzzleFlashLight;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.LauncherSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.LauncherSubsystemStaticAttr;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import org.apache.commons.lang3.function.TriConsumer;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 客户端只消费确认事件。声音按声段管理，枪口粒子按实际弹序播放。 */
public final class LauncherEffects {
    private static volatile TriConsumer<Level, Transform, Double> muzzleWash = (level, pose, strength) -> {};

    /**
     * 客户端初始化线程安装炮口冲刷入口。客户端主线程在确认开火时交付只读的呈现位姿。
     *
     * @param sink 接收当前世界、炮口世界位姿（格，局部负 Z 朝前）和冲刷强度 (0, 1]
     */
    public static void installMuzzleWash(TriConsumer<Level, Transform, Double> sink) {
        muzzleWash = sink;
    }

    private final LauncherSubsystem tube;
    private final LauncherSubsystemAttr attr;
    // ——— 音效状态（仅客户端有效，由确认事件驱动） ———

    /** 当前活跃的连射循环音效UUID */
    @Nullable
    private UUID currentAutoFireUuid;

    /** 当前活跃的弹壳循环音效UUID */
    @Nullable
    private UUID currentShellSoundUuid;

    /** 当前连射音效档位key（用于检测RPM档位变化） */
    @Nullable
    private String currentFireRateTierKey;

    /** 当前弹壳音效档位key */
    @Nullable
    private String currentShellRateTierKey;

    /** 客户端有待收尾的开火音。缺弹可单独收尾，连射发数由 FirePhase 维护。 */
    private boolean fireSoundPending;
    private float confirmedRpm;

    /**
     * 开火音的 FMOD 配置；为空、bank 未加载或实例启动失败时开火音只走本型号的传播音效。
     */
    @Nullable
    private final LauncherSubsystemStaticAttr.LauncherFmodSoundAttr fmodFire;

    /**
     * 本次连射持有的 FMOD 实例。<br>
     * 只有能写 {@code firing} 的持续事件（机枪循环）会保留它：一次连射只起一个实例，后续发射不再重复启动。
     * 单发事件（主炮）打完即交给播放器回收，本字段保持空。
     */
    @Nullable
    private UUID fmodFireVoice;

    /** 已把 {@code firing} 交回 0 的尾音实例，等工程自行结束或超过兜底寿命。 */
    @Nullable
    private UUID fmodTailVoice;

    /** {@link #fmodTailVoice} 交回尾音时的 tick，用于兜底停止。 */
    private int fmodTailTick;

    /** 尾音实例的兜底寿命：工程未自行结束时到点强制停止，避免实例滞留。 */
    private static final int FMOD_TAIL_TICKS = 100;

    /**
     * 事件能否写 {@code firing} 是 bank 的属性，每个客户端会话只探测一次。<br>
     * 键为 bank 与事件路径拼接，值为 {@code true} = 持续事件（循环），{@code false} = 单发事件。
     */
    private static final Map<String, Boolean> FMOD_FIRING_EVENTS = new ConcurrentHashMap<>();

    /**
     * 开火动画是否已被判定为不可用（零件动画集中不存在该名称）。
     * <p>首次解析失败时置 true 并告警一次，之后静默跳过——
     * 高射速武器若每发都告警会刷屏。</p>
     * <p><b>调用线程：</b>仅客户端主线程。</p>
     */
    private boolean fireAnimUnavailable = false;

    LauncherEffects(LauncherSubsystem tube) {
        this.tube = tube;
        this.attr = tube.attr;
        this.fmodFire = attr.getStaticAttribute().getLauncherSounds().fmod().orElse(null);
    }

    /**
     * 客户端主线程逐发播放弹种效果，每批首发触发炮口光与气流。
     *
     * @param type 已确认发射的弹种
     * @param firstInBatch 是否为当前批次首发
     * @param rpm 确认射速，发每分钟
     */
    void fire(ProjectileType type, boolean firstInBatch, float rpm) {
        if (firstInBatch) {
            confirmedRpm = rpm;
            handleFiringSounds(!fireSoundPending);
            playFireAnimation();
            playMuzzleEffects(type);
        }
        type.playFireEffect(tube.getLevel(), tube, attr.locator);
    }

    /** 全量只恢复持续声，不能重放历史单发或尾音。 */
    void restore(int phase, float rpm) {
        if (phase != 0 && fireSoundPending && confirmedRpm == rpm) return;
        stop();
        confirmedRpm = rpm;
        fireSoundPending = phase != 0;
        if (phase == 0) return;
        if (fmodFire != null && tube.isFmodBankLoaded(fmodFire.bank()))
            fmodFireVoice = tube.tryPlayFmodSound(fmodFire.bank(), fmodFire.fire(), SoundSource.NEUTRAL,
                    Map.of("firing", 1f));
        if (phase != 2) return;
        if (fmodFireVoice == null) tickFireSound(false, true);
        tickShellSound(false, true);
    }

    private void playFireAnimation() {
        if (fireAnimUnavailable) return;
        String animName = attr.fireAnimation;
        if (animName == null || animName.isEmpty()) return;
        var part = tube.getSubPart().part;
        if (part == null) return;
        if (!part.hasAnim(animName)) {
            fireAnimUnavailable = true;
            MachineMax.LOGGER.warn("发射器 {} 的开火动画 {} 不存在于零件 {} 的动画集中，已禁用开火动画",
                    tube.name, animName, part.name);
            return;
        }
        part.playAnim(animName);
    }

    /**
     * 客户端主线程从同一帧的动画挂点分别提交火光和冲刷，火光配置仅控制光照。
     *
     * @param type 当前批次的首发弹种，仅弹道弹种触发炮口效果
     */
    private void playMuzzleEffects(ProjectileType type) {
        if (!(type instanceof BallisticProjectileType ballistic)) return;
        Transform pose = tube.getVisualMuzzleWorldTransform();
        MuzzleFlashLight.emit(tube.getLevel(), SparkMathKt.toVec3(pose.getTranslation()), ballistic);
        double strength = washStrength(tube.muzzleEnergy(ballistic));
        if (strength > 0) muzzleWash.accept(tube.getLevel(), pose, strength);
    }

    /**
     * 客户端主线程按单发出膛动能对数映射视觉强度，防止大能量弹种占满粒子预算。
     *
     * @param energy 同一发全部弹丸的相对炮口动能，焦耳，非负
     * @return 归一化强度，10 kJ 以下为零，10 MJ 起饱和
     */
    static double washStrength(double energy) {
        return energy <= 10_000 ? 0 : Math.min(1, Math.log10(energy / 10_000) / 3);
    }

    // ——— 音效管理（仅在客户端 onTick 中调用） ———

    /**
     * 处理停火：淡出循环音效，播放停火尾音，重置计数。
     * <p>
     * <b>调用线程：</b>主线程。
     * </p>
     */
    void handleCeaseFire() {
        if (!fireSoundPending) return;
        if (!tube.getLevel().isClientSide()) return;

        boolean hadShellLoop = currentShellSoundUuid != null;
        stopFireLoop();
        stopShellLoop();

        // FMOD 开火音：持续事件交回 firing=0 由工程播尾音，单发事件没有活动实例需要收尾
        ceaseFmodFire();
        attr.staticAttribute.getCeaseFireSound()
                .ifPresent(sound -> tube.playSpreadingSound(sound, SoundSource.NEUTRAL));

        // 只有实际启动过的抛壳循环需要收尾。单发和低速逐发音已经包含最后一枚。
        SoundEvent shellSound = attr.staticAttribute.getShellSounds().get("0.0");
        if (hadShellLoop && shellSound != null) {
            tube.playSpreadingSound(shellSound, SoundSource.NEUTRAL);
        }
        fireSoundPending = false;
    }

    private void stopFireLoop() {
        if (currentAutoFireUuid != null) {
            tube.fadeSound(currentAutoFireUuid);
            currentAutoFireUuid = null;
            currentFireRateTierKey = null;
        }
    }

    private void stopShellLoop() {
        if (currentShellSoundUuid != null) {
            tube.fadeSound(currentShellSoundUuid);
            currentShellSoundUuid = null;
            currentShellRateTierKey = null;
        }
    }

    /**
     * 客户端主线程按发射器型号处理开火音效。同一业务刻的所有弹种与整发共用一次触发。
     *
     * @param burstJustStarted 本刻是否刚进入连射相位
     */
    private void handleFiringSounds(boolean burstJustStarted) {
        boolean isFirstRound = burstJustStarted && !fireSoundPending;
        fireSoundPending = true;

        // FMOD 按发射管绑定事件而非按弹种，一个 tick 里打出的所有弹共用这一次触发
        boolean fmodHandled = playFmodFireSound();
        if (!fmodHandled) tickFireSound(isFirstRound, false);
        tickShellSound(isFirstRound, false);
    }

    /**
     * 处理单发/连发开火音，是 FMOD 没有接手时的回退路径。
     * <p>
     * 首发射击（或未配置循环音效）→ 逐发播放 {@code "0.0"} 键的单发音效（不循环）。<br>
     * 后续连射 → 启动/维持循环音效，通过 {@link ISoundSpreader} 追踪枪口，RPM 跨档位时交叉淡入。
     * </p>
     *
     * @param isFirstRound 是否为首发
     */
    private void tickFireSound(boolean isFirstRound, boolean restoring) {
        Map<String, SoundEvent> fireSounds = attr.staticAttribute.getFireSounds();
        if (fireSounds.isEmpty()) return;

        String tierKey = isFirstRound ? "0.0" : findBestFireSoundKey(fireSounds);
        if ("0.0".equals(tierKey)) {
            stopFireLoop();
            if (restoring) return;
            // ★ 首发射击 或 无循环音效配置 → 逐发播放单发音效
            SoundEvent singleSound = fireSounds.get("0.0");
            if (singleSound != null) {
                tube.playSpreadingSound(singleSound, SoundSource.NEUTRAL);
            }
        } else {
            // ★ 连射 → 循环音效（通过 ISoundSpreader 追踪枪口位置/速度）
            SoundEvent autoSound = fireSounds.get(tierKey);
            if (autoSound == null) return;

            if (currentAutoFireUuid == null) {
                // 首次连射：创建循环实例
                currentAutoFireUuid = tube.playSpreadingSound(autoSound, SoundSource.NEUTRAL, 0, 0, true);
                currentFireRateTierKey = tierKey;
            } else if (!tierKey.equals(currentFireRateTierKey)) {
                // RPM 跨档位：交叉淡入新音效
                currentAutoFireUuid = tube.transitionSound(currentAutoFireUuid, autoSound,
                    SoundSource.NEUTRAL, 0, 0, true);
                currentFireRateTierKey = tierKey;
            }
        }
    }

    /**
     * 处理弹壳音效，逻辑与开火音效相同。
     */
    private void tickShellSound(boolean isFirstRound, boolean restoring) {
        Map<String, SoundEvent> shellSounds = attr.staticAttribute.getShellSounds();
        if (shellSounds.isEmpty()) return;

        String tierKey = isFirstRound ? "0.0" : findBestFireSoundKey(shellSounds);
        if ("0.0".equals(tierKey)) {
            stopShellLoop();
            if (restoring) return;
            SoundEvent singleSound = shellSounds.get("0.0");
            if (singleSound != null) {
                tube.playSpreadingSound(singleSound, SoundSource.NEUTRAL);
            }
        } else {
            SoundEvent autoSound = shellSounds.get(tierKey);
            if (autoSound == null) return;

            if (currentShellSoundUuid == null) {
                currentShellSoundUuid = tube.playSpreadingSound(autoSound, SoundSource.NEUTRAL, 0, 5, true);
                currentShellRateTierKey = tierKey;
            } else if (!tierKey.equals(currentShellRateTierKey)) {
                currentShellSoundUuid = tube.transitionSound(currentShellSoundUuid, autoSound,
                    SoundSource.NEUTRAL, 0, 5, true);
                currentShellRateTierKey = tierKey;
            }
        }
    }

    /**
     * 根据当前发射器射速，查找最匹配的音效档位key。
     * <p>
     * 排除 {@code "0.0"} 键，在剩余key中找数值 ≤ 当前RPM 的最大者。
     * 若无匹配则回退到 {@code "0.0"}。
     * </p>
     *
     * @param sounds 音效映射（key=RPM字符串）
     * @return 最佳匹配的档位key
     */
    private String findBestFireSoundKey(Map<String, SoundEvent> sounds) {
        String tier = "0.0";
        float best = 0;
        for (String key : sounds.keySet()) {
            if ("0.0".equals(key)) continue;
            float rpm = parseRpm(key);
            if (rpm > best && rpm <= confirmedRpm) {
                best = rpm;
                tier = key;
            }
        }
        return tier;
    }

    /** 安全解析RPM字符串 */
    private static float parseRpm(String key) {
        try {
            return Float.parseFloat(key);
        } catch (NumberFormatException e) {
            return Float.NaN;
        }
    }

    // ——— FMOD 开火音 ———

    /**
     * 播放本 tick 的 FMOD 开火音，返回是否由 FMOD 接手这一层音效；返回 {@code false} 时调用方走本型号的传播音效。
     * <p>
     * 事件形态由 bank 自己决定：能写 {@code firing} 的是持续事件（机枪循环），一次连射只起一个实例，
     * 停火时把 {@code firing} 交回 0 让工程播尾音；不能写的是单发事件（主炮），有发射就新起一个实例。
     * 弹壳音与停火音没有对应事件，仍读本型号的 {@code shell} 与 {@code cease_fire}。
     * <p>
     * <b>调用线程：</b>客户端主线程（{@link #handleFiringSounds}）。
     */
    private boolean playFmodFireSound() {
        if (fmodFire == null || !tube.getLevel().isClientSide()) return false;
        // bank 缺失时整局都不必再试，直接留在传播音效路径上
        if (!tube.isFmodBankLoaded(fmodFire.bank())) return false;

        String key = fmodFire.bank() + "|" + fmodFire.fire();
        Boolean looping = FMOD_FIRING_EVENTS.get(key);
        if (looping == null) {
            // 探测：持续事件的 firing 可写并立即进入连射，单发事件写不进去、创建在这里就失败
            UUID probe = tube.tryPlayFmodSound(fmodFire.bank(), fmodFire.fire(), SoundSource.NEUTRAL,
                    Map.of("firing", 1f));
            if (probe != null) {
                FMOD_FIRING_EVENTS.put(key, true);
                fmodFireVoice = probe;
                return true;
            }
            boolean played = tube.tryPlayFmodSound(fmodFire.bank(), fmodFire.fire(), SoundSource.NEUTRAL, Map.of()) != null;
            // 两条路径都失败（事件缺失、实例上限等）时不落缓存，下一发重试并回退传播音效
            if (!played) return false;
            FMOD_FIRING_EVENTS.put(key, false);
            return true;
        }

        if (looping) {
            // 还活着就维持 firing=1；实例被播放器回收（换维度、bank 重载）时重新起一个
            if (fmodFireVoice != null && tube.setFmodParameter(fmodFireVoice, "firing", 1f)) return true;
            fmodFireVoice = tube.tryPlayFmodSound(fmodFire.bank(), fmodFire.fire(), SoundSource.NEUTRAL,
                    Map.of("firing", 1f));
            return fmodFireVoice != null;
        }
        return tube.tryPlayFmodSound(fmodFire.bank(), fmodFire.fire(), SoundSource.NEUTRAL, Map.of()) != null;
    }

    /**
     * 停掉 FMOD 开火音：持续事件把 {@code firing} 交回 0，由工程完成自身尾音；单发事件没有活动实例。<br>
     * 实例交给播放器自然结束，{@link #tickFmodTail()} 负责清引用与兜底停止。
     * <p>
     * <b>调用线程：</b>客户端主线程（{@link #handleCeaseFire()}）。
     */
    private void ceaseFmodFire() {
        if (!tube.getLevel().isClientSide() || fmodFireVoice == null) return;
        // 上一段尾音还没播完就又停一次时，先收掉它，保证同一条管最多只留一个尾音实例
        if (fmodTailVoice != null) {
            tube.stopFmodSound(fmodTailVoice);
            fmodTailVoice = null;
        }
        if (tube.setFmodParameter(fmodFireVoice, "firing", 0f)) {
            fmodTailVoice = fmodFireVoice;
            fmodTailTick = tube.tickCount;
        } else {
            tube.stopFmodSound(fmodFireVoice);
        }
        fmodFireVoice = null;
    }

    /**
     * 尾音实例的收尾：已自行结束的实例由播放器释放，这里只清引用；超过兜底寿命仍未结束时强制停止。
     * <p>
     * <b>调用线程：</b>客户端主线程。
     */
    void tickFmodTail() {
        if (fmodTailVoice == null) return;
        boolean alive = tube.setFmodParameter(fmodTailVoice, "firing", 0f);
        if (!alive || tube.tickCount - fmodTailTick > FMOD_TAIL_TICKS) {
            tube.stopFmodSound(fmodTailVoice);
            fmodTailVoice = null;
        }
    }

    /**
     * 主线程移除部件、载具离开已加载区块时，停止仍在循环或收尾的开火音。
     * <p>
     * <b>调用线程：</b>主线程。
     */
    void stop() {
        fireSoundPending = false;
        stopFireLoop();
        stopShellLoop();
        if (!tube.getLevel().isClientSide()) return;
        if (fmodFireVoice != null) tube.stopFmodSound(fmodFireVoice);
        if (fmodTailVoice != null) tube.stopFmodSound(fmodTailVoice);
        fmodFireVoice = null;
        fmodTailVoice = null;
    }
    public float getPitch(UUID uuid) {
        // 根据当前RPM与档位设计RPM的比值调制音高
        String tierKey = null;
        if (uuid.equals(currentAutoFireUuid)) {
            tierKey = currentFireRateTierKey;
        } else if (uuid.equals(currentShellSoundUuid)) {
            tierKey = currentShellRateTierKey;
        }
        if (tierKey != null) {
            float designRPM = parseRpm(tierKey);
            if (!Float.isNaN(designRPM) && designRPM > 0) {
                return Math.clamp(confirmedRpm / designRPM, 0.5f, 2.0f);
            }
        }
        return 1.0f;
    }
}
