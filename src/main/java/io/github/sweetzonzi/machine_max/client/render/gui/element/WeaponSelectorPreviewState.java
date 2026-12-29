package io.github.sweetzonzi.machine_max.client.render.gui.element;

import com.sighs.apricityui.init.Element;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.LauncherSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 武器快切界面的客户端共享预览状态，在 {@code WeaponSelectorOverlay}、
 * {@link VehicleModelElement} 与 {@link WeaponCalloutElement} 之间无锁单线程传递本帧渲染事实。
 *
 * <p><b>调用线程：</b>客户端主线程 / 渲染线程。</p>
 */
public final class WeaponSelectorPreviewState {

    /** 默认象牙白单色荧光主色（242, 244, 240），未配置 HUD 主题色时使用。 */
    public static final int DEFAULT_ACCENT_RGB = 0xF2F4F0;
    public static final int DEFAULT_DARK_INK = 0xFF111412;

    /**
     * 统一渐进耐久色带（与 {@code rendertype_xray_outline.fsh#durabilityColor} 逐段一致）：
     * 无损伤保持单色主题色（默认白），微损立即进入淡黄并经明黄、橙黄、鲜红、暗红递进至深红（损毁）。
     */
    public static final float INTACT_RATIO_THRESHOLD = 0.999f;
    public static final int SLIGHT_DAMAGE_RGB = 0xF4E88E;   // 淡黄 (100%-)
    public static final int LIGHT_DAMAGE_RGB = 0xE8C842;    // 明黄 (75%)
    public static final int MODERATE_DAMAGE_RGB = 0xE8862E; // 橙黄 (50%)
    public static final int HEAVY_DAMAGE_RGB = 0xDC3F3A;    // 鲜红 (25%)
    public static final int CRITICAL_DAMAGE_RGB = 0xBD2230; // 暗红 (0%+)
    public static final int DESTROYED_RED_RGB = 0x9E1928;   // 深红 (0% / 已损毁)

    public enum HealthSeverity {
        HEALTHY,
        LIGHT,
        DAMAGED,
        CRITICAL,
        DESTROYED
    }

    @Nullable private IPartAssembly assembly;
    private boolean humanoidFallback;
    private List<WeaponControllerSubsystem> candidates = List.of();
    private Map<WeaponControllerSubsystem, String> activeSlotBadges = Collections.emptyMap();
    private Map<WeaponControllerSubsystem, AmmoBelt> selectedBelts = Collections.emptyMap();
    @Nullable private WeaponControllerSubsystem hoveredWeapon;
    @Nullable private Element hoveredRowElement;
    @Nullable private Element rateMenu;
    @Nullable private AmmoBelt hoveredBelt;
    private int accentRgb = DEFAULT_ACCENT_RGB;

    /** 打开入场动效时长（160 ms）、悬停折线与锁定框时长（125 ms）、双击复位平滑时长（180 ms）。 */
    public static final long OPEN_ANIM_DURATION_NS = 160_000_000L;
    public static final long HOVER_ANIM_DURATION_NS = 125_000_000L;
    public static final long RESET_ANIM_DURATION_NS = 180_000_000L;
    private static final float HOVER_BLEND_TAU_SEC = 0.042f;

    // 相机视角：自动择优结果 + 玩家自由拖拽覆盖 + 平滑复位状态
    private WeaponSelectorGeometry.ViewPreset autoPreset = WeaponSelectorGeometry.ViewPreset.TOP;
    private float yaw = WeaponSelectorGeometry.ViewPreset.TOP.yawDeg;
    private float pitch = WeaponSelectorGeometry.ViewPreset.TOP.pitchDeg;
    private float zoom = 1f;
    private boolean customOrbited;
    private boolean autoPresetInitialized;

    // 帧率无关的战术动效状态（纯基本类型，零每帧分配）
    private long openStartNs;
    private long hoverStartNs;
    private long lastFrameNs;
    private float hoverBlend;
    private boolean resetting;
    private long resetStartNs;
    private float resetFromYaw;
    private float resetFromPitch;
    private float resetFromZoom = 1f;

    /** 本帧由 VehicleModelElement 投影写出的悬停武器发射点文档坐标，供同帧 WeaponCalloutElement 读取。 */
    private final List<WeaponSelectorGeometry.Point2f> hoveredProjectedMuzzles = new ArrayList<>();

    public void configure(@Nullable IPartAssembly assembly,
                          boolean humanoidFallback,
                          List<WeaponControllerSubsystem> candidates,
                          Map<WeaponControllerSubsystem, String> activeSlotBadges,
                          int accentRgb) {
        configure(assembly, humanoidFallback, candidates, activeSlotBadges, Collections.emptyMap(), accentRgb);
    }

    public void configure(@Nullable IPartAssembly assembly,
                          boolean humanoidFallback,
                          List<WeaponControllerSubsystem> candidates,
                          Map<WeaponControllerSubsystem, String> activeSlotBadges,
                          Map<WeaponControllerSubsystem, AmmoBelt> selectedBelts,
                          int accentRgb) {
        boolean assemblyChanged = this.assembly != assembly;
        this.assembly = assembly;
        this.humanoidFallback = humanoidFallback;
        this.candidates = candidates == null ? List.of() : List.copyOf(candidates);
        this.activeSlotBadges = activeSlotBadges == null ? Collections.emptyMap() : activeSlotBadges;
        this.selectedBelts = selectedBelts == null ? Collections.emptyMap() : selectedBelts;
        this.accentRgb = accentRgb & 0x00FFFFFF;
        if (assemblyChanged) {
            this.autoPresetInitialized = false;
            this.customOrbited = false;
            this.zoom = 1f;
            this.hoveredWeapon = null;
            this.hoveredRowElement = null;
            this.hoveredBelt = null;
            this.hoveredProjectedMuzzles.clear();
        }
    }

    public void markOpened() {
        markOpened(System.nanoTime());
    }

    public void markOpened(long nowNs) {
        this.openStartNs = nowNs;
        this.lastFrameNs = nowNs;
        this.hoverBlend = 0f;
        this.hoverStartNs = 0L;
        this.resetting = false;
    }

    public void setHovered(@Nullable WeaponControllerSubsystem weapon, @Nullable Element rowElement) {
        setHovered(weapon, rowElement, System.nanoTime());
    }

    public void setHovered(@Nullable WeaponControllerSubsystem weapon, @Nullable Element rowElement, long nowNs) {
        boolean weaponChanged = this.hoveredWeapon != weapon;
        this.hoveredWeapon = weapon;
        this.hoveredRowElement = rowElement;
        if (weapon == null || weaponChanged) {
            this.hoveredBelt = null;
            this.hoveredProjectedMuzzles.clear();
            this.hoverStartNs = weapon != null ? nowNs : 0L;
        }
    }

    public void setHoveredBelt(@Nullable AmmoBelt belt) {
        this.hoveredBelt = belt;
    }

    public void clear() {
        assembly = null;
        candidates = List.of();
        activeSlotBadges = Collections.emptyMap();
        selectedBelts = Collections.emptyMap();
        hoveredWeapon = null;
        hoveredRowElement = null;
        rateMenu = null;
        hoveredBelt = null;
        hoveredProjectedMuzzles.clear();
        autoPresetInitialized = false;
        customOrbited = false;
        zoom = 1f;
        openStartNs = 0L;
        hoverStartNs = 0L;
        lastFrameNs = 0L;
        hoverBlend = 0f;
        resetting = false;
    }

    public void applyAutoPreset(WeaponSelectorGeometry.ViewPreset preset) {
        this.autoPreset = preset;
        this.autoPresetInitialized = true;
        if (!customOrbited && !resetting) {
            this.yaw = preset.yawDeg;
            this.pitch = preset.pitchDeg;
        }
    }

    public void resetView() {
        resetView(System.nanoTime());
    }

    public void resetView(long nowNs) {
        this.customOrbited = false;
        this.resetFromYaw = this.yaw;
        this.resetFromPitch = this.pitch;
        this.resetFromZoom = this.zoom;
        this.resetStartNs = nowNs;
        this.resetting = true;
    }

    public void orbit(double dx, double dy) {
        this.resetting = false;
        this.customOrbited = true;
        this.yaw = (this.yaw + (float) dx * 0.75f) % 360f;
        this.pitch = Math.clamp(this.pitch + (float) dy * 0.65f, -85f, 89f);
    }

    public void zoom(double steps) {
        this.resetting = false;
        this.zoom = Math.clamp(this.zoom * (float) Math.exp(Math.clamp(steps * 0.12d, -0.5d, 0.5d)), 0.55f, 2.2f);
    }

    /** 每渲染帧推进平滑悬停聚光与双击平滑回正状态。 */
    public void stepFrame(long nowNs) {
        if (lastFrameNs == 0L) {
            lastFrameNs = nowNs;
        }
        float dt = Math.clamp((nowNs - lastFrameNs) * 1e-9f, 0f, 0.05f);
        lastFrameNs = nowNs;

        float targetBlend = hoveredWeapon != null ? 1f : 0f;
        if (dt > 0f) {
            float k = 1f - (float) Math.exp(-dt / HOVER_BLEND_TAU_SEC);
            hoverBlend += (targetBlend - hoverBlend) * k;
            if (Math.abs(targetBlend - hoverBlend) < 0.002f) {
                hoverBlend = targetBlend;
            }
        }

        if (resetting) {
            float raw = Math.clamp((float) (nowNs - resetStartNs) / (float) RESET_ANIM_DURATION_NS, 0f, 1f);
            float t = easeOutCubic(raw);
            this.yaw = resetFromYaw + shortestAngleDelta(resetFromYaw, autoPreset.yawDeg) * t;
            this.pitch = resetFromPitch + (autoPreset.pitchDeg - resetFromPitch) * t;
            this.zoom = resetFromZoom + (1f - resetFromZoom) * t;
            if (raw >= 1f) {
                this.yaw = autoPreset.yawDeg;
                this.pitch = autoPreset.pitchDeg;
                this.zoom = 1f;
                this.resetting = false;
            }
        }
    }

    /** 展开入场进度（0→1，160 ms easeOutCubic）。 */
    public float openProgress(long nowNs) {
        if (openStartNs == 0L) return 1f;
        float raw = Math.clamp((float) (nowNs - openStartNs) / (float) OPEN_ANIM_DURATION_NS, 0f, 1f);
        return easeOutCubic(raw);
    }

    /** 当前悬停武器的折线快画与瞄准框锁定进度（0→1，125 ms easeOutCubic）。 */
    public float hoverAnimProgress(long nowNs) {
        if (hoveredWeapon == null) return 0f;
        if (hoverStartNs == 0L) return 1f;
        float raw = Math.clamp((float) (nowNs - hoverStartNs) / (float) HOVER_ANIM_DURATION_NS, 0f, 1f);
        return easeOutCubic(raw);
    }

    /** 平滑后的全局悬停聚光/退暗因子（0=无悬停，1=完全聚焦悬停目标）。 */
    public float hoverBlend() {
        return hoverBlend;
    }

    /** 叠加 160 ms 入场轻推正后的实际绘制偏航角（手动拖拽期间自动消除偏移）。 */
    public float renderYaw(long nowNs) {
        if (customOrbited) return yaw;
        return yaw + 6.5f * (1f - openProgress(nowNs));
    }

    /** 叠加 160 ms 入场轻推正后的实际绘制俯仰角。 */
    public float renderPitch(long nowNs) {
        if (customOrbited) return pitch;
        return Math.clamp(pitch - 3.5f * (1f - openProgress(nowNs)), -85f, 89f);
    }

    /** 叠加 160 ms 入场缩放推近（0.92×→1.0×）后的实际绘制倍率。 */
    public float renderZoom(long nowNs) {
        float p = openProgress(nowNs);
        return zoom * (0.92f + 0.08f * p);
    }

    public static float easeOutCubic(float t) {
        float c = Math.clamp(t, 0f, 1f);
        float inv = 1f - c;
        return 1f - inv * inv * inv;
    }

    public static float shortestAngleDelta(float fromDeg, float toDeg) {
        float diff = ((toDeg - fromDeg) % 360f + 540f) % 360f - 180f;
        return diff;
    }

    public void setProjectedHoveredMuzzles(List<WeaponSelectorGeometry.Point2f> points) {
        hoveredProjectedMuzzles.clear();
        if (points != null) hoveredProjectedMuzzles.addAll(points);
    }

    @Nullable public IPartAssembly assembly() { return assembly; }
    public boolean humanoidFallback() { return humanoidFallback; }
    public List<WeaponControllerSubsystem> candidates() { return candidates; }
    public Map<WeaponControllerSubsystem, String> activeSlotBadges() { return activeSlotBadges; }
    @Nullable public AmmoBelt selectedBelt(WeaponControllerSubsystem wc) { return selectedBelts.get(wc); }
    @Nullable public AmmoBelt hoveredBelt() { return hoveredBelt; }
    /** 悬停弹种芯片时优先返回悬停弹链，否则返回该武器当前选中（含草稿）弹链。 */
    @Nullable
    public AmmoBelt effectiveBelt(WeaponControllerSubsystem wc) {
        if (wc == hoveredWeapon && hoveredBelt != null) return hoveredBelt;
        return selectedBelts.get(wc);
    }
    @Nullable public WeaponControllerSubsystem hoveredWeapon() { return hoveredWeapon; }
    @Nullable public Element hoveredRowElement() { return hoveredRowElement; }
    @Nullable public Element rateMenu() { return rateMenu; }
    public void setRateMenu(@Nullable Element menu) { rateMenu = menu; }
    public int accentRgb() { return accentRgb; }
    public boolean isAutoPresetInitialized() { return autoPresetInitialized; }
    public WeaponSelectorGeometry.ViewPreset autoPreset() { return autoPreset; }
    public boolean isCustomOrbited() { return customOrbited; }
    public float yaw() { return yaw; }
    public float pitch() { return pitch; }
    public float zoom() { return zoom; }
    public List<WeaponSelectorGeometry.Point2f> hoveredProjectedMuzzles() { return hoveredProjectedMuzzles; }

    public int accentArgb(float alpha) {
        return argb(accentRgb, alpha);
    }

    public static int argb(int rgb, float alpha) {
        int a = Math.clamp(Math.round(alpha * 255f), 0, 255);
        return (a << 24) | (rgb & 0x00FFFFFF);
    }

    /** 子零件（共享耐久部件自动读部件共享耐久）的归一化健康度：1=无损伤，0=已损毁。 */
    public static float subPartHealthRatio(@Nullable SubPart sub) {
        if (sub == null) return 1f;
        if (sub.isDestroyed()) return 0f;
        float max = sub.getMaxDurability();
        if (!(max > 0f) || !Float.isFinite(max)) return 1f;
        float cur = sub.getDurability();
        if (!Float.isFinite(cur)) return 0f;
        return Math.clamp(cur / max, 0f, 1f);
    }

    /** 将归一化耐久度编码进离屏 Part-ID 缓冲的 B 通道：255=完好，0=损毁，1..254=连续受损比例。 */
    public static int encodeHealthByte(float ratio) {
        if (!Float.isFinite(ratio) || ratio <= 0f) return 0;
        if (ratio >= INTACT_RATIO_THRESHOLD) return 255;
        return Math.clamp(Math.round(ratio * 253f) + 1, 1, 254);
    }

    /**
     * 单个子系统的归一化健康度：子系统自身损毁或其宿主 {@link SubPart} 损毁（导致子系统失效）均记为 0。
     */
    public static float subsystemHealthRatio(@Nullable AbstractSubsystem sub) {
        if (sub == null) return 1f;
        if (sub.isDestroyed()) return 0f;
        SubPart host = sub.getSubPart();
        if (host != null && host.isDestroyed()) return 0f;
        float max = sub.getMaxDurability();
        if (!(max > 0f) || !Float.isFinite(max)) return 1f;
        float cur = sub.getDurability();
        if (!Float.isFinite(cur)) return 0f;
        return Math.clamp(cur / max, 0f, 1f);
    }

    /** 整台武器控制器的聚合健康度（统筹火控本体、全部发射器、关联弹药架及各自宿主子零件损毁态）。 */
    public static float weaponHealthRatio(@Nullable WeaponControllerSubsystem wc) {
        if (wc == null) return 1f;
        float worst = subsystemHealthRatio(wc);
        if (worst <= 0f) return 0f;

        List<LauncherSubsystem> bound = wc.getAllBoundLaunchers();
        if (!bound.isEmpty()) {
            int destroyedCount = 0;
            for (LauncherSubsystem l : bound) {
                float r = subsystemHealthRatio(l);
                if (r <= 0f) {
                    destroyedCount++;
                } else {
                    worst = Math.min(worst, r);
                }
            }
            if (destroyedCount == bound.size()) return 0f;
            if (destroyedCount > 0) worst = Math.min(worst, 0.35f);
        }
        for (AbstractSubsystem rack : wc.getAllBoundAmmoSuppliers()) {
            float r = subsystemHealthRatio(rack);
            if (r <= 0f) {
                worst = Math.min(worst, 0.35f);
            } else {
                worst = Math.min(worst, r);
            }
        }
        return worst;
    }

    /** 将连续健康度划分为分级标签，供左侧卡片 CSS 类与损毁文案判定。 */
    public static HealthSeverity severityForRatio(float ratio) {
        if (!Float.isFinite(ratio) || ratio <= 0f) return HealthSeverity.DESTROYED;
        if (ratio >= INTACT_RATIO_THRESHOLD) return HealthSeverity.HEALTHY;
        if (ratio >= 0.50f) return HealthSeverity.LIGHT;
        if (ratio >= 0.25f) return HealthSeverity.DAMAGED;
        return HealthSeverity.CRITICAL;
    }

    public static HealthSeverity subsystemSeverity(@Nullable AbstractSubsystem sub) {
        return severityForRatio(subsystemHealthRatio(sub));
    }

    public static HealthSeverity weaponSeverity(@Nullable WeaponControllerSubsystem wc) {
        return severityForRatio(weaponHealthRatio(wc));
    }

    /**
     * 连续渐进耐久 RGB：无损伤保持 {@code healthyRgb}（默认象牙白），微损即进入淡黄，
     * 经明黄（75%）→ 橙黄（50%）→ 鲜红（25%）→ 暗红（0%+）递进至深红（0% / 已损毁）。
     */
    public static int durabilityRgb(float ratio, int healthyRgb) {
        if (!Float.isFinite(ratio) || ratio <= 0f) return DESTROYED_RED_RGB;
        if (ratio >= INTACT_RATIO_THRESHOLD) return healthyRgb & 0x00FFFFFF;
        if (ratio <= 0.25f) return lerpRgb(CRITICAL_DAMAGE_RGB, HEAVY_DAMAGE_RGB, ratio / 0.25f);
        if (ratio <= 0.50f) return lerpRgb(HEAVY_DAMAGE_RGB, MODERATE_DAMAGE_RGB, (ratio - 0.25f) / 0.25f);
        if (ratio <= 0.75f) return lerpRgb(MODERATE_DAMAGE_RGB, LIGHT_DAMAGE_RGB, (ratio - 0.50f) / 0.25f);
        return lerpRgb(LIGHT_DAMAGE_RGB, SLIGHT_DAMAGE_RGB, Math.min(1f, (ratio - 0.75f) / 0.25f));
    }

    public static int severityRgb(HealthSeverity severity, int healthyRgb) {
        return switch (severity) {
            case HEALTHY -> healthyRgb & 0x00FFFFFF;
            case LIGHT -> LIGHT_DAMAGE_RGB;
            case DAMAGED -> MODERATE_DAMAGE_RGB;
            case CRITICAL -> HEAVY_DAMAGE_RGB;
            case DESTROYED -> DESTROYED_RED_RGB;
        };
    }

    private static int lerpRgb(int from, int to, float t) {
        float c = Math.clamp(t, 0f, 1f);
        int r = Math.round(((from >>> 16) & 255) + (((to >>> 16) & 255) - ((from >>> 16) & 255)) * c);
        int g = Math.round(((from >>> 8) & 255) + (((to >>> 8) & 255) - ((from >>> 8) & 255)) * c);
        int b = Math.round((from & 255) + ((to & 255) - (from & 255)) * c);
        return (r << 16) | (g << 8) | b;
    }

    public static Map<WeaponControllerSubsystem, String> identityMap() {
        return new IdentityHashMap<>();
    }
}
