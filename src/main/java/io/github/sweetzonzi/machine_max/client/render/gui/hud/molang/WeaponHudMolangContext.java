package io.github.sweetzonzi.machine_max.client.render.gui.hud.molang;

import cn.solarmoon.spark_core.molang.runtime.binding.QueryBinding;
import cn.solarmoon.spark_core.molang.runtime.binding.StringQueryBinding;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.FireControlHudData;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.FireControlHudData.Point;
import org.jetbrains.annotations.Nullable;

public class WeaponHudMolangContext extends HudMolangContext {
    private HudWeaponSnapshot.Tube tube;
    private HudWeaponSnapshot.AmmoOption ammoOption;

    public WeaponHudMolangContext() {}

    @Override protected void clearRepeat() { super.clearRepeat(); tube = null; ammoOption = null; }
    private HudWeaponSnapshot weapon() { return frame.weapon(); }

    public RepeatScope enterRepeat(String collection, Object key, String indexAlias) {
        if (collection.equals("vehicle.seats")) return super.enterRepeat(collection, key, indexAlias);
        int index = -1;
        HudWeaponSnapshot.Tube nextTube = null;
        HudWeaponSnapshot.AmmoOption nextAmmoOption = null;
        if (collection.equals("weapon.tubes")) {
            var items = weapon().tubes();
            for (int i = 0; i < items.size(); i++) if (items.get(i).key().equals(key)) {
                index = i; nextTube = items.get(i); break;
            }
        } else if (collection.equals("weapon.ammo_options")) {
            var items = weapon().ammoOptions();
            for (int i = 0; i < items.size(); i++) if (items.get(i).key().equals(key)) {
                index = i; nextAmmoOption = items.get(i); break;
            }
        } else throw new IllegalArgumentException("未知 HUD 集合: " + collection);
        if (index < 0) throw new IllegalArgumentException("本轮快照不存在成员: " + key);
        var previousTube = tube;
        var previousAmmoOption = ammoOption;
        RepeatScope restore = new RepeatScope(() -> { tube = previousTube; ammoOption = previousAmmoOption; });
        tube = nextTube; ammoOption = nextAmmoOption; alias = indexAlias; repeatIndex = index;
        return restore;
    }

    private HudWeaponSnapshot.Tube requireTube() {
        if (tube == null) throw new IllegalStateException("tube.* 需要 weapon.tubes 当前项作用域");
        return tube;
    }
    private HudWeaponSnapshot.AmmoOption requireAmmoOption() {
        if (ammoOption == null) throw new IllegalStateException("ammo_option.* 需要 weapon.ammo_options 当前项作用域");
        return ammoOption;
    }
    private HudWeaponSnapshot.Tube tube(double i) {
        return !Double.isFinite(i) || i != Math.rint(i) || i < 0 || i >= weapon().tubes().size() ? null : weapon().tubes().get((int) i);
    }
    private HudWeaponSnapshot.AmmoOption ammoOption(double i) {
        return !Double.isFinite(i) || i != Math.rint(i) || i < 0 || i >= weapon().ammoOptions().size()
                ? null : weapon().ammoOptions().get((int) i);
    }

    @QueryBinding(value = "selected", namespace = "weapon")
    public double selected() { return frame.selected() ? 1 : 0; }

    /**
     * 主线程或动画求值线程只读布局所属宿主的固定帧。
     *
     * @return 本轮求值的火控快照，无数据时返回空快照
     */
    private FireControlHudData.Frame fireControl() { return frame.fireControl(); }

    /**
     * 主线程或动画求值线程检查标记与元素视图是否都已就绪。
     * 布局重建到首次绘制之间，元素可能有火控数据但缺少视口尺寸。
     *
     * @param point 经过屏幕裁剪的 GUI 偏移，不可绘制时为空
     * @return 存在可按本帧宽高归一化的点时为真
     */
    private boolean onScreen(@Nullable Point point) {
        return point != null && frame.view().width() > 0 && frame.view().height() > 0;
    }

    /**
     * 主线程或动画求值线程按当前视图的完整宽度归一化横坐标。
     *
     * @param point 相对屏幕中心的 GUI 像素偏移，不可绘制时为空
     * @return 向右为正的偏移比例，视图无效或点缺失时取 0
     */
    private double dx(@Nullable Point point) {
        return onScreen(point) ? (double) point.dx() / frame.view().width() : 0;
    }

    /**
     * 主线程或动画求值线程按当前视图的完整高度归一化纵坐标。
     *
     * @param point 相对屏幕中心的 GUI 像素偏移，不可绘制时为空
     * @return 向下为正的偏移比例，视图无效或点缺失时取 0
     */
    private double dy(@Nullable Point point) {
        return onScreen(point) ? (double) point.dy() / frame.view().height() : 0;
    }

    /**
     * 主线程或动画求值线程检测参考管实弹轨迹是否有首次接触。
     *
     * @return 有预计接触点时为 1，否则为 0，与是否在屏内无关
     */
    @QueryBinding(value = "impact_valid", namespace = "weapon")
    public double impactValid() { return fireControl().impactTime() >= 0 ? 1 : 0; }

    /**
     * 主线程或动画求值线程读取炮口与首次接触点之间的直线距离。
     *
     * @return 距离，单位为格，无接触时取 -1
     */
    @QueryBinding(value = "impact_distance", namespace = "weapon")
    public double impactDistance() { return fireControl().impactDistance(); }

    /**
     * 主线程或动画求值线程读取出膛至首次接触的飞行时间。
     *
     * @return 时间，单位为秒，无接触时取 -1
     */
    @QueryBinding(value = "impact_time", namespace = "weapon")
    public double impactTime() { return fireControl().impactTime(); }

    /**
     * 主线程或动画求值线程判断预计落点是否可绘制。
     *
     * @return 首次接触点在屏内时为 1，否则为 0
     */
    @QueryBinding(value = "impact_on_screen", namespace = "weapon")
    public double impactOnScreen() { return onScreen(fireControl().impact()) ? 1 : 0; }

    /**
     * 主线程或动画求值线程读取预计落点相对 GUI 中心的水平偏移。
     *
     * @return 占完整宽度的比例，向右为正，不可见时取 0
     */
    @QueryBinding(value = "impact_dx", namespace = "weapon")
    public double impactDx() { return dx(fireControl().impact()); }

    /**
     * 主线程或动画求值线程读取预计落点相对 GUI 中心的垂直偏移。
     *
     * @return 占完整高度的比例，向下为正，不可见时取 0
     */
    @QueryBinding(value = "impact_dy", namespace = "weapon")
    public double impactDy() { return dy(fireControl().impact()); }

    /**
     * 主线程或动画求值线程判断弹丸与锁定目标能否在无遮挡处达到同一深度。
     *
     * @return 共同参考时刻有效时为 1，否则为 0
     */
    @QueryBinding(value = "lead_valid", namespace = "weapon")
    public double leadValid() { return fireControl().leadTime() >= 0 ? 1 : 0; }

    /**
     * 主线程或动画求值线程读取弹丸与运动目标到达同一深度的时间。
     *
     * @return 自出膛起的秒数，无共同参考时刻时取 -1
     */
    @QueryBinding(value = "lead_time", namespace = "weapon")
    public double leadTime() { return fireControl().leadTime(); }

    /**
     * 主线程或动画求值线程单独判断未来目标标记是否可绘制。
     *
     * @return 目标预测点在屏内时为 1，否则为 0，独立于弹丸的可见性
     */
    @QueryBinding(value = "lead_target_on_screen", namespace = "weapon")
    public double leadTargetOnScreen() { return onScreen(fireControl().leadTarget()) ? 1 : 0; }

    /**
     * 主线程或动画求值线程读取未来目标相对 GUI 中心的水平偏移。
     *
     * @return 占完整宽度的比例，向右为正，不可见时取 0
     */
    @QueryBinding(value = "lead_target_dx", namespace = "weapon")
    public double leadTargetDx() { return dx(fireControl().leadTarget()); }

    /**
     * 主线程或动画求值线程读取未来目标相对 GUI 中心的垂直偏移。
     *
     * @return 占完整高度的比例，向下为正，不可见时取 0
     */
    @QueryBinding(value = "lead_target_dy", namespace = "weapon")
    public double leadTargetDy() { return dy(fireControl().leadTarget()); }

    /**
     * 主线程或动画求值线程判断弹丸与未来目标能否作为一对标记绘制。
     *
     * @return 两个预测点均在屏内时为 1，否则为 0
     */
    @QueryBinding(value = "lead_on_screen", namespace = "weapon")
    public double leadOnScreen() { return onScreen(fireControl().leadProjectile()) ? 1 : 0; }

    /**
     * 主线程或动画求值线程读取双标记中弹丸相对 GUI 中心的水平偏移。
     *
     * @return 占完整宽度的比例，向右为正，双标记不可见时取 0
     */
    @QueryBinding(value = "lead_projectile_dx", namespace = "weapon")
    public double leadProjectileDx() { return dx(fireControl().leadProjectile()); }

    /**
     * 主线程或动画求值线程读取双标记中弹丸相对 GUI 中心的垂直偏移。
     *
     * @return 占完整高度的比例，向下为正，双标记不可见时取 0
     */
    @QueryBinding(value = "lead_projectile_dy", namespace = "weapon")
    public double leadProjectileDy() { return dy(fireControl().leadProjectile()); }

    /**
     * 主线程或动画求值线程判断活动准星与当前锁定点是否同时可见。
     *
     * @return 两者均在屏内时为 1，否则为 0，与双标记是否出界无关
     */
    @QueryBinding(value = "pipper_on_screen", namespace = "weapon")
    public double pipperOnScreen() { return onScreen(fireControl().pipper()) ? 1 : 0; }

    /**
     * 主线程或动画求值线程读取活动准星相对 GUI 中心的水平偏移。
     *
     * @return 占完整宽度的比例，向右为正，准星不可见时取 0
     */
    @QueryBinding(value = "pipper_dx", namespace = "weapon")
    public double pipperDx() { return dx(fireControl().pipper()); }

    /**
     * 主线程或动画求值线程读取活动准星相对 GUI 中心的垂直偏移。
     *
     * @return 占完整高度的比例，向下为正，准星不可见时取 0
     */
    @QueryBinding(value = "pipper_dy", namespace = "weapon")
    public double pipperDy() { return dy(fireControl().pipper()); }

    /**
     * 主线程或动画求值线程判断本地控制器是否已取得自动修正解。
     *
     * @return 本地解有效时为 1，否则为 0，不表示服务端执行状态
     */
    @QueryBinding(value = "solution_valid", namespace = "weapon")
    public double solutionValid() { return fireControl().solutionTime() >= 0 ? 1 : 0; }

    /**
     * 主线程或动画求值线程读取自动修正解的预计飞行时间。
     *
     * @return 时间，单位为秒，无有效解时取 -1
     */
    @QueryBinding(value = "solution_time", namespace = "weapon")
    public double solutionTime() { return fireControl().solutionTime(); }

    /**
     * 主线程或动画求值线程判断补偿方向标记是否可绘制。
     *
     * @return 补偿点在屏内时为 1，否则为 0
     */
    @QueryBinding(value = "solution_on_screen", namespace = "weapon")
    public double solutionOnScreen() { return onScreen(fireControl().solution()) ? 1 : 0; }

    /**
     * 主线程或动画求值线程读取补偿点相对 GUI 中心的水平偏移。
     *
     * @return 占完整宽度的比例，向右为正，不可见时取 0
     */
    @QueryBinding(value = "solution_dx", namespace = "weapon")
    public double solutionDx() { return dx(fireControl().solution()); }

    /**
     * 主线程或动画求值线程读取补偿点相对 GUI 中心的垂直偏移。
     *
     * @return 占完整高度的比例，向下为正，不可见时取 0
     */
    @QueryBinding(value = "solution_dy", namespace = "weapon")
    public double solutionDy() { return dy(fireControl().solution()); }

    /** 全部有效发射管的炮管轴线都在瞄准容差内时取 1；没有发射管取 0，与装填就绪无关。 */
    @QueryBinding(value = "aimed", namespace = "weapon")
    public double weapon_aimed() {
        var tubes = weapon().tubes();
        return !tubes.isEmpty() && tubes.stream().allMatch(HudWeaponSnapshot.Tube::aimed) ? 1 : 0;
    }
    @QueryBinding(value = "tube_count", namespace = "weapon")
    public double tubeCount() { return weapon().tubes().size(); }
    @QueryBinding(value = "ammo_option_count", namespace = "weapon")
    public double ammoOptionCount() { return weapon().ammoOptions().size(); }
    @QueryBinding(value = "index", namespace = "tube")
    public double tubeIndex() { requireTube(); return repeatIndex; }
    @QueryBinding(value = "index", namespace = "ammo_option")
    public double ammoOptionIndex() { requireAmmoOption(); return repeatIndex; }

    @StringQueryBinding(value = "name", namespace = "weapon")
    public String weapon_name() { return weapon().name(); }
    @StringQueryBinding(value = "fire_mode", namespace = "weapon")
    public String weapon_fire_mode() { return weapon().fireMode(); }
    @StringQueryBinding(value = "state", namespace = "weapon")
    public String weapon_state() { return weapon().state(); }
    @StringQueryBinding(value = "state_text", namespace = "weapon")
    public String weapon_state_text() { return weapon().stateText(); }
    @QueryBinding(value = "loaded_rounds", namespace = "weapon")
    public double weapon_loaded_rounds() { return weapon().loadedRounds(); }
    @QueryBinding(value = "reserve_remaining", namespace = "weapon")
    public double weapon_reserve_remaining() { return weapon().reserveRemaining(); }
    @QueryBinding(value = "reserve_capacity", namespace = "weapon")
    public double weapon_reserve_capacity() { return weapon().reserveCapacity(); }
    @QueryBinding(value = "reserve_infinite", namespace = "weapon")
    public double weapon_reserve_infinite() { return weapon().reserveInfinite() ? 1 : 0; }
    @StringQueryBinding(value = "reserve_text", namespace = "weapon")
    public String weapon_reserve_text() { return weapon().reserveText(); }
    @QueryBinding(value = "loaded_belt_rounds", namespace = "weapon")
    public double weapon_loaded_belt_rounds() { return weapon().loadedBeltRounds(); }
    @QueryBinding(value = "chambered_count", namespace = "weapon")
    public double weapon_chambered_count() { return weapon().chamberedCount(); }
    @StringQueryBinding(value = "round_label", namespace = "weapon")
    public String weapon_round_label() { return weapon().roundLabel(); }
    @QueryBinding(value = "chambered_round_mismatch", namespace = "weapon")
    public double weapon_chambered_round_mismatch() { return weapon().chamberedRoundMismatch() ? 1 : 0; }
    @StringQueryBinding(value = "active_ammo_id", namespace = "weapon")
    public String weapon_active_ammo_id() { return weapon().activeAmmoId(); }

    @StringQueryBinding(value = "tube_state", namespace = "weapon")
    public String weapon_tube_state(double index) { var value = tube(index); return value == null ? "" : value.state(); }
    @StringQueryBinding(value = "state", namespace = "tube")
    public String tube_state() { return requireTube().state(); }

    @StringQueryBinding(value = "tube_loading_phase", namespace = "weapon")
    public String weapon_tube_loading_phase(double index) { var value = tube(index); return value == null ? "" : value.loadingPhase(); }
    @StringQueryBinding(value = "loading_phase", namespace = "tube")
    public String tube_loading_phase() { return requireTube().loadingPhase(); }
    @QueryBinding(value = "tube_loading_progress", namespace = "weapon")
    public double weapon_tube_loading_progress(double index) { var value = tube(index); return value == null ? 0 : value.loadingProgress(); }
    @QueryBinding(value = "loading_progress", namespace = "tube")
    public double tube_loading_progress() { return requireTube().loadingProgress(); }
    @QueryBinding(value = "tube_loading_time_remaining", namespace = "weapon")
    public double weapon_tube_loading_time_remaining(double index) { var value = tube(index); return value == null ? -1 : value.loadingTimeRemaining(); }
    @QueryBinding(value = "loading_time_remaining", namespace = "tube")
    public double tube_loading_time_remaining() { return requireTube().loadingTimeRemaining(); }
    @StringQueryBinding(value = "tube_loading_time_text", namespace = "weapon")
    public String weapon_tube_loading_time_text(double index) { var value = tube(index); return value == null ? "" : value.loadingTimeText(); }
    @StringQueryBinding(value = "loading_time_text", namespace = "tube")
    public String tube_loading_time_text() { return requireTube().loadingTimeText(); }

    @StringQueryBinding(value = "tube_supply_refill_phase", namespace = "weapon")
    public String weapon_tube_supply_refill_phase(double index) { var value = tube(index); return value == null ? "" : value.supplyRefillPhase(); }
    @StringQueryBinding(value = "supply_refill_phase", namespace = "tube")
    public String tube_supply_refill_phase() { return requireTube().supplyRefillPhase(); }
    @QueryBinding(value = "tube_supply_refill_progress", namespace = "weapon")
    public double weapon_tube_supply_refill_progress(double index) { var value = tube(index); return value == null ? 0 : value.supplyRefillProgress(); }
    @QueryBinding(value = "supply_refill_progress", namespace = "tube")
    public double tube_supply_refill_progress() { return requireTube().supplyRefillProgress(); }
    @QueryBinding(value = "tube_supply_refill_time_remaining", namespace = "weapon")
    public double weapon_tube_supply_refill_time_remaining(double index) { var value = tube(index); return value == null ? -1 : value.supplyRefillTimeRemaining(); }
    @QueryBinding(value = "supply_refill_time_remaining", namespace = "tube")
    public double tube_supply_refill_time_remaining() { return requireTube().supplyRefillTimeRemaining(); }
    @StringQueryBinding(value = "tube_supply_refill_time_text", namespace = "weapon")
    public String weapon_tube_supply_refill_time_text(double index) { var value = tube(index); return value == null ? "" : value.supplyRefillTimeText(); }
    @StringQueryBinding(value = "supply_refill_time_text", namespace = "tube")
    public String tube_supply_refill_time_text() { return requireTube().supplyRefillTimeText(); }

    @StringQueryBinding(value = "tube_round_label", namespace = "weapon")
    public String weapon_tube_round_label(double index) { var value = tube(index); return value == null ? "" : value.roundLabel(); }
    @StringQueryBinding(value = "round_label", namespace = "tube")
    public String tube_round_label() { return requireTube().roundLabel(); }
    @StringQueryBinding(value = "tube_chambered_ammo_label", namespace = "weapon")
    public String weapon_tube_chambered_ammo_label(double index) { var value = tube(index); return value == null ? "" : value.chamber().label(); }
    @StringQueryBinding(value = "chambered_ammo_label", namespace = "tube")
    public String tube_chambered_ammo_label() { return requireTube().chamber().label(); }
    @StringQueryBinding(value = "tube_loading_source_label", namespace = "weapon")
    public String weapon_tube_loading_source_label(double index) { var value = tube(index); return value == null ? "" : value.loadingSourceLabel(); }
    @StringQueryBinding(value = "loading_source_label", namespace = "tube")
    public String tube_loading_source_label() { return requireTube().loadingSourceLabel(); }

    @QueryBinding(value = "tube_has_supply_source", namespace = "weapon")
    public double weapon_tube_has_supply_source(double index) { var value = tube(index); return value == null ? 0 : (value.hasSupplySource() ? 1 : 0); }
    @QueryBinding(value = "has_supply_source", namespace = "tube")
    public double tube_has_supply_source() { return requireTube().hasSupplySource() ? 1 : 0; }
    @QueryBinding(value = "tube_loaded_rounds", namespace = "weapon")
    public double weapon_tube_loaded_rounds(double index) { var value = tube(index); return value == null ? 0 : value.loadedRounds(); }
    @QueryBinding(value = "loaded_rounds", namespace = "tube")
    public double tube_loaded_rounds() { return requireTube().loadedRounds(); }
    @QueryBinding(value = "tube_chambered", namespace = "weapon")
    public double weapon_tube_chambered(double index) { var value = tube(index); return value == null || !value.chamber().loaded() ? 0 : 1; }
    @QueryBinding(value = "chambered", namespace = "tube")
    public double tube_chambered() { return requireTube().chamber().loaded() ? 1 : 0; }

    @QueryBinding(value = "tube_has_belt", namespace = "weapon")
    public double weapon_tube_has_belt(double index) { var value = tube(index); return value == null || !value.belt().loaded() ? 0 : 1; }
    @QueryBinding(value = "has_belt", namespace = "tube")
    public double tube_has_belt() { return requireTube().belt().loaded() ? 1 : 0; }
    @QueryBinding(value = "tube_belt_remaining", namespace = "weapon")
    public double weapon_tube_belt_remaining(double index) { var value = tube(index); return value == null ? 0 : value.belt().remaining(); }
    @QueryBinding(value = "belt_remaining", namespace = "tube")
    public double tube_belt_remaining() { return requireTube().belt().remaining(); }
    @QueryBinding(value = "tube_belt_capacity", namespace = "weapon")
    public double weapon_tube_belt_capacity(double index) { var value = tube(index); return value == null ? 0 : value.belt().capacity(); }
    @QueryBinding(value = "belt_capacity", namespace = "tube")
    public double tube_belt_capacity() { return requireTube().belt().capacity(); }
    @StringQueryBinding(value = "tube_belt_label", namespace = "weapon")
    public String weapon_tube_belt_label(double index) { var value = tube(index); return value == null ? "" : value.belt().label(); }
    @StringQueryBinding(value = "belt_label", namespace = "tube")
    public String tube_belt_label() { return requireTube().belt().label(); }

    @QueryBinding(value = "tube_source_reserve_remaining", namespace = "weapon")
    public double weapon_tube_source_reserve_remaining(double index) { var value = tube(index); return value == null ? 0 : value.sourceReserve().remaining(); }
    @QueryBinding(value = "source_reserve_remaining", namespace = "tube")
    public double tube_source_reserve_remaining() { return requireTube().sourceReserve().remaining(); }
    @QueryBinding(value = "tube_source_reserve_capacity", namespace = "weapon")
    public double weapon_tube_source_reserve_capacity(double index) { var value = tube(index); return value == null ? 0 : value.sourceReserve().capacity(); }
    @QueryBinding(value = "source_reserve_capacity", namespace = "tube")
    public double tube_source_reserve_capacity() { return requireTube().sourceReserve().capacity(); }
    @QueryBinding(value = "tube_source_reserve_infinite", namespace = "weapon")
    public double weapon_tube_source_reserve_infinite(double index) { var value = tube(index); return value == null || !value.sourceReserve().infinite() ? 0 : 1; }
    @QueryBinding(value = "source_reserve_infinite", namespace = "tube")
    public double tube_source_reserve_infinite() { return requireTube().sourceReserve().infinite() ? 1 : 0; }
    @QueryBinding(value = "tube_swapping", namespace = "weapon")
    public double weapon_tube_swapping(double index) { var value = tube(index); return value == null || !value.swapping() ? 0 : 1; }
    @QueryBinding(value = "swapping", namespace = "tube")
    public double tube_swapping() { return requireTube().swapping() ? 1 : 0; }
    @QueryBinding(value = "tube_aimed", namespace = "weapon")
    public double weapon_tube_aimed(double index) { var value = tube(index); return value == null || !value.aimed() ? 0 : 1; }
    @QueryBinding(value = "aimed", namespace = "tube")
    public double tube_aimed() { return requireTube().aimed() ? 1 : 0; }

    @StringQueryBinding(value = "ammo_option_label", namespace = "weapon")
    public String weapon_ammo_option_label(double index) { var value = ammoOption(index); return value == null ? "" : value.label(); }
    @StringQueryBinding(value = "label", namespace = "ammo_option")
    public String ammo_option_label() { return requireAmmoOption().label(); }
    @QueryBinding(value = "ammo_option_reserve_remaining", namespace = "weapon")
    public double weapon_ammo_option_reserve_remaining(double index) { var value = ammoOption(index); return value == null ? 0 : value.reserveRemaining(); }
    @QueryBinding(value = "reserve_remaining", namespace = "ammo_option")
    public double ammo_option_reserve_remaining() { return requireAmmoOption().reserveRemaining(); }
    @QueryBinding(value = "ammo_option_reserve_capacity", namespace = "weapon")
    public double weapon_ammo_option_reserve_capacity(double index) { var value = ammoOption(index); return value == null ? 0 : value.reserveCapacity(); }
    @QueryBinding(value = "reserve_capacity", namespace = "ammo_option")
    public double ammo_option_reserve_capacity() { return requireAmmoOption().reserveCapacity(); }
    @QueryBinding(value = "ammo_option_reserve_infinite", namespace = "weapon")
    public double weapon_ammo_option_reserve_infinite(double index) { var value = ammoOption(index); return value == null || !value.reserveInfinite() ? 0 : 1; }
    @QueryBinding(value = "reserve_infinite", namespace = "ammo_option")
    public double ammo_option_reserve_infinite() { return requireAmmoOption().reserveInfinite() ? 1 : 0; }
    @QueryBinding(value = "ammo_option_selected", namespace = "weapon")
    public double weapon_ammo_option_selected(double index) { var value = ammoOption(index); return value != null && value.selected() ? 1 : 0; }
    @QueryBinding(value = "selected", namespace = "ammo_option")
    public double ammo_option_selected() { return requireAmmoOption().selected() ? 1 : 0; }

    @QueryBinding(value = "bdc_hold_rad", namespace = "weapon")
    public double hold(double distance) {
        return getEntity() instanceof WeaponHudElement weapon ? weapon.ballistics().hold(distance) : 0;
    }
}
