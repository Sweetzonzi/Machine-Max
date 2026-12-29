package io.github.sweetzonzi.machine_max.common.mech.control;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import net.minecraft.world.entity.player.Player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * 跨模组共用的武器控制宿主接口（Machine-Max 载具座椅与 ARMS-Core 机娘中枢共同实现）。
 *
 * <p>解耦武器快切叠层、双向选态载荷与控制组切组载荷对 {@code AbstractControllableSubsystem} /
 * {@code VehicleCore} / {@code SeatSubsystem} 的硬依赖：任何装配体中枢只需实现本接口，
 * 即可零重复复用无边框单色 AUI 快切界面、Part 级 3D 预览、45° 折线与网络同步。</p>
 */
public interface IWeaponControlHost {

    /** 返回宿主对应的底层子系统，用于获取装配体、启用/损毁态、名称与网络地址。 */
    AbstractSubsystem asSubsystem();

    /** 校验该玩家此刻是否合法控制本宿主（服务端与客户端均应遵循严格归属判定）。 */
    boolean isWeaponControlAuthorized(Player player);

    /**
     * 主线程读取操作者对武器跟踪的许可。每台武器还须具备跟踪能力。
     *
     * @return 允许武器使用锁定目标时为真，未提供开关的宿主沿用型号行为
     */
    default boolean isWeaponTrackingEnabled() {
        return true;
    }

    /**
     * 服务端主线程更新本次操作关系的跟踪许可。无持锁能力的宿主忽略此操作。
     *
     * @param enabled 是否允许武器使用锁定目标，不影响目标身份、镜头和扳机
     */
    default void setWeaponTrackingEnabled(boolean enabled) {
    }

    /** 第一层慢配置控制组集合（无控制组时返回 {@link ControlGroupSet#EMPTY}）。 */
    ControlGroupSet getControlGroupSet();

    /** 更新第一层控制组集合（含候选重查与第二层交集收敛）。 */
    void setControlGroupSet(ControlGroupSet controlGroupSet);

    /** 读取指定槽的第一层候选武器控制器列表（按声明序去重）。 */
    List<WeaponControllerSubsystem> getCandidateWeaponControllers(ActiveWeaponSelection.Slot slot);

    /** 读取指定槽的第二层当前激活武器控制器列表（按候选发现序）。 */
    List<WeaponControllerSubsystem> getActiveWeaponControllers(ActiveWeaponSelection.Slot slot);

    /**
     * 主线程汇总各槽当前激活的武器站。一个站可以响应多个扳机，镜头和 HUD 按站实例计一次。
     *
     * @return 按槽位及槽内发现顺序去重的列表，所有槽均未选中时为空
     */
    default List<WeaponControllerSubsystem> getActiveWeaponControllers() {
        List<WeaponControllerSubsystem> result = new ArrayList<>();
        Set<WeaponControllerSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>(ActiveWeaponSelection.Slot.COUNT));
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            for (WeaponControllerSubsystem wc : getActiveWeaponControllers(slot)) {
                if (seen.add(wc)) result.add(wc);
            }
        }
        return result;
    }

    /** 指定槽是否处于显式全取消空选态。 */
    boolean isWeaponSlotExplicitEmpty(ActiveWeaponSelection.Slot slot);

    /** 应用四槽激活集合。仅服务端传入 {@code dispatchOptions=true}，按权限处理切弹、切模式与调速请求。 */
    void applyWeaponSelection(ActiveWeaponSelection.WireSnapshot snapshot, boolean dispatchOptions);

    /** 导出当前各槽第二层权威快照。 */
    ActiveWeaponSelection.WireSnapshot captureWeaponSelection();

    /** 宿主所在子零件的全局注册 ID（供 {@code ObjectManager#getDestroyableObject} 寻址）。 */
    default int getWeaponHostSubPartId() {
        return asSubsystem().getSubPart().getId();
    }

    /** 宿主在子零件内的声明序序号（供 {@code SubPart#subsystemAt} 寻址）。 */
    default int getWeaponHostSubsystemIndex() {
        return asSubsystem().getSubPart().subsystemIndex(asSubsystem());
    }

    /** 3D 载体预览是否按人形直立完全正视择优。 */
    default boolean isHumanoidWeaponPreview() {
        ControlGroupSet cgs = getControlGroupSet();
        return cgs != null && cgs.getEffectiveControlMode() == ControlMode.MECH;
    }

    /**
     * 本宿主在武器快切界面左侧展示的槽位清单：
     * <ul>
     *   <li>{@link ControlMode#MECH} 人形布局：固定展示 4 槽（主手 / 副手 / 左肩 / 右肩），便于空槽指示与直选；</li>
     *   <li>其他载具布局：默认展示 1–2 槽，若 3–4 槽配置了候选武器则自动展开。</li>
     * </ul>
     */
    default List<ActiveWeaponSelection.Slot> getVisibleWeaponSlots() {
        if (isHumanoidWeaponPreview()) {
            return List.of(
                    ActiveWeaponSelection.Slot.WEAPON_1,
                    ActiveWeaponSelection.Slot.WEAPON_2,
                    ActiveWeaponSelection.Slot.WEAPON_3,
                    ActiveWeaponSelection.Slot.WEAPON_4
            );
        }
        List<ActiveWeaponSelection.Slot> slots = new ArrayList<>(4);
        slots.add(ActiveWeaponSelection.Slot.WEAPON_1);
        slots.add(ActiveWeaponSelection.Slot.WEAPON_2);
        if (!getCandidateWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_3).isEmpty()) {
            slots.add(ActiveWeaponSelection.Slot.WEAPON_3);
        }
        if (!getCandidateWeaponControllers(ActiveWeaponSelection.Slot.WEAPON_4).isEmpty()) {
            slots.add(ActiveWeaponSelection.Slot.WEAPON_4);
        }
        return List.copyOf(slots);
    }

    /** 单槽在快切界面左侧显示的触发键帽文本。 */
    default String getWeaponSlotKeyLabel(ActiveWeaponSelection.Slot slot) {
        return switch (slot) {
            case WEAPON_1 -> "LMB";
            case WEAPON_2 -> "RMB";
            case WEAPON_3 -> "Q";
            case WEAPON_4 -> "E";
        };
    }

    /** 单槽在快切界面左侧显示的语境名称（随 {@link ControlMode} 自适配）。 */
    default String getWeaponSlotTitle(ActiveWeaponSelection.Slot slot) {
        if (isHumanoidWeaponPreview()) {
            return switch (slot) {
                case WEAPON_1 -> "主手";
                case WEAPON_2 -> "副手";
                case WEAPON_3 -> "左肩";
                case WEAPON_4 -> "右肩";
            };
        }
        return switch (slot) {
            case WEAPON_1 -> "主武器";
            case WEAPON_2 -> "副武器";
            case WEAPON_3 -> "武器 3";
            case WEAPON_4 -> "武器 4";
        };
    }

    /** 单槽处于空选态（无激活武器）时的右侧标签；人形副手空槽自动让位给 Smart RMB 精瞄。 */
    default String getWeaponSlotEmptyTag(ActiveWeaponSelection.Slot slot) {
        if (isHumanoidWeaponPreview() && slot == ActiveWeaponSelection.Slot.WEAPON_2) {
            return "[精瞄]";
        }
        return "[停用]";
    }

    /** 当前宿主在任意武器槽位是否存在可用候选武器。 */
    default boolean hasAnyCandidateWeapon() {
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            if (!getCandidateWeaponControllers(slot).isEmpty()) return true;
        }
        return false;
    }

    /** 左下角底栏操作提示文案（按多控制组 / 人形切模式 / 无武装驾驶席 / 单组武装席自适应）。 */
    default String getWeaponSelectorHint() {
        ControlGroupSet cgs = getControlGroupSet();
        boolean hasSubGroups = cgs != null && cgs != ControlGroupSet.EMPTY && !cgs.groups.isEmpty();
        if (!isHumanoidWeaponPreview() && !hasAnyCandidateWeapon()) {
            return hasSubGroups
                    ? "TAB 短按切组 · 右侧可拖拽检视载具状态"
                    : "右侧可拖拽旋转 / 滚轮缩放检视载具状态";
        }
        if (hasSubGroups) {
            return "LMB 单选 · RMB 多选/取消 · TAB 短按切组";
        }
        if (isHumanoidWeaponPreview()) {
            return "LMB 单选 · RMB 多选/取消 · TAB 短按切模式";
        }
        return "LMB 单选 · RMB 多选/取消";
    }
}
