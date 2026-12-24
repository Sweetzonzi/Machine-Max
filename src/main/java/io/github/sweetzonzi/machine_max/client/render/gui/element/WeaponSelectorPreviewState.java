package io.github.sweetzonzi.machine_max.client.render.gui.element;

import com.sighs.apricityui.init.Element;
import io.github.sweetzonzi.machine_max.common.mech.ammo.AmmoBelt;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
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
    /** 静暗座舱异常语义色：正常态严格保持单色主题色，仅受损（<50%）转琥珀、损毁转警示红。 */
    public static final int DAMAGED_AMBER_RGB = 0xF2A629;
    public static final int DESTROYED_RED_RGB = 0xE54848;

    public enum HealthSeverity {
        HEALTHY,
        DAMAGED,
        DESTROYED
    }

    @Nullable private IPartAssembly assembly;
    private boolean humanoidFallback;
    private List<WeaponControllerSubsystem> candidates = List.of();
    private Map<WeaponControllerSubsystem, String> activeSlotBadges = Collections.emptyMap();
    private Map<WeaponControllerSubsystem, AmmoBelt> selectedBelts = Collections.emptyMap();
    @Nullable private WeaponControllerSubsystem hoveredWeapon;
    @Nullable private Element hoveredRowElement;
    @Nullable private AmmoBelt hoveredBelt;
    private int accentRgb = DEFAULT_ACCENT_RGB;

    // 相机视角：自动择优结果 + 玩家自由拖拽覆盖
    private WeaponSelectorGeometry.ViewPreset autoPreset = WeaponSelectorGeometry.ViewPreset.TOP;
    private float yaw = WeaponSelectorGeometry.ViewPreset.TOP.yawDeg;
    private float pitch = WeaponSelectorGeometry.ViewPreset.TOP.pitchDeg;
    private float zoom = 1f;
    private boolean customOrbited;
    private boolean autoPresetInitialized;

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

    public void setHovered(@Nullable WeaponControllerSubsystem weapon, @Nullable Element rowElement) {
        boolean weaponChanged = this.hoveredWeapon != weapon;
        this.hoveredWeapon = weapon;
        this.hoveredRowElement = rowElement;
        if (weapon == null || weaponChanged) {
            this.hoveredBelt = null;
            this.hoveredProjectedMuzzles.clear();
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
        hoveredBelt = null;
        hoveredProjectedMuzzles.clear();
        autoPresetInitialized = false;
        customOrbited = false;
        zoom = 1f;
    }

    public void applyAutoPreset(WeaponSelectorGeometry.ViewPreset preset) {
        this.autoPreset = preset;
        this.autoPresetInitialized = true;
        if (!customOrbited) {
            this.yaw = preset.yawDeg;
            this.pitch = preset.pitchDeg;
        }
    }

    public void resetView() {
        this.customOrbited = false;
        this.yaw = autoPreset.yawDeg;
        this.pitch = autoPreset.pitchDeg;
        this.zoom = 1f;
    }

    public void orbit(double dx, double dy) {
        this.customOrbited = true;
        this.yaw = (this.yaw + (float) dx * 0.75f) % 360f;
        this.pitch = Math.clamp(this.pitch + (float) dy * 0.65f, -85f, 89f);
    }

    public void zoom(double steps) {
        this.zoom = Math.clamp(this.zoom * (float) Math.exp(Math.clamp(steps * 0.12d, -0.5d, 0.5d)), 0.55f, 2.2f);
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

    /** 单个子系统的静暗座舱健康等级：≥50% 为正常，0<耐久<50% 为受损，损毁/0 耐久为损毁。 */
    public static HealthSeverity subsystemSeverity(@Nullable AbstractSubsystem sub) {
        if (sub == null) return HealthSeverity.HEALTHY;
        if (sub.isDestroyed()) return HealthSeverity.DESTROYED;
        float max = sub.getMaxDurability();
        if (!(max > 0f)) return HealthSeverity.HEALTHY;
        float ratio = sub.getDurability() / max;
        if (ratio <= 0f) return HealthSeverity.DESTROYED;
        if (ratio < 0.5f) return HealthSeverity.DAMAGED;
        return HealthSeverity.HEALTHY;
    }

    /** 整台武器控制器的聚合健康等级（统筹控制器、发射器与关联弹药架）。 */
    public static HealthSeverity weaponSeverity(@Nullable WeaponControllerSubsystem wc) {
        if (wc == null) return HealthSeverity.HEALTHY;
        if (wc.isDestroyed()) return HealthSeverity.DESTROYED;
        HealthSeverity worst = subsystemSeverity(wc);
        List<LauncherSubsystem> bound = wc.getAllBoundLaunchers();
        if (!bound.isEmpty()) {
            int destroyedCount = 0;
            for (LauncherSubsystem l : bound) {
                HealthSeverity s = subsystemSeverity(l);
                if (s == HealthSeverity.DESTROYED) destroyedCount++;
                else if (s == HealthSeverity.DAMAGED && worst == HealthSeverity.HEALTHY) worst = HealthSeverity.DAMAGED;
            }
            if (destroyedCount == bound.size()) return HealthSeverity.DESTROYED;
            if (destroyedCount > 0) worst = HealthSeverity.DAMAGED;
        }
        for (AbstractSubsystem rack : wc.getAllBoundAmmoSuppliers()) {
            HealthSeverity s = subsystemSeverity(rack);
            if (s != HealthSeverity.HEALTHY && worst == HealthSeverity.HEALTHY) {
                worst = HealthSeverity.DAMAGED;
            }
        }
        return worst;
    }

    /** 按静暗异常规则选取 RGB：正常维持单色主题色，受损转琥珀，损毁转红。 */
    public static int severityRgb(HealthSeverity severity, int healthyRgb) {
        return switch (severity) {
            case HEALTHY -> healthyRgb & 0x00FFFFFF;
            case DAMAGED -> DAMAGED_AMBER_RGB;
            case DESTROYED -> DESTROYED_RED_RGB;
        };
    }

    public static Map<WeaponControllerSubsystem, String> identityMap() {
        return new IdentityHashMap<>();
    }
}
