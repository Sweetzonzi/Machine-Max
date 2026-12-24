package io.github.sweetzonzi.machine_max.common.mech.control;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 运行期武器激活选择状态（第二层），独立于第一层慢配置 {@link ControlGroupSet}。
 *
 * <p>第一层决定每个武器槽允许展示和操控的候选控制器上界，本类维护各槽当前处于激活态的
 * {@link WeaponControllerSubsystem} 子集与显式空选标记：
 * <ul>
 *   <li>初始发现、切入新控制组或原激活控制器全部失效时，若未标记显式空选，自动默认单选该槽发现顺序中的首台可用控制器；</li>
 *   <li>玩家右键取消选中槽内全部控制器时记为显式空选，保持该槽静默（不回退默认首台）；</li>
 *   <li>每次结构变化、切组或读取前都会按第一层候选池执行严格交集裁剪，确保运行期选择无法越权。</li>
 * </ul>
 */
public final class ActiveWeaponSelection {

    /** 武器槽位标识。 */
    public enum Slot {
        MAIN,
        SECONDARY
    }

    /** 武器控制器在网络载荷中的会话内结构地址（宿主 SubPart ID + 声明序序号）。 */
    public record TargetRef(int subPartId, int subsystemIndex) {
        public static final StreamCodec<ByteBuf, TargetRef> STREAM_CODEC = StreamCodec.composite(
                ByteBufCodecs.VAR_INT, TargetRef::subPartId,
                ByteBufCodecs.VAR_INT, TargetRef::subsystemIndex,
                TargetRef::new
        );

        public static TargetRef of(AbstractSubsystem subsystem) {
            return new TargetRef(subsystem.getSubPart().getId(), subsystem.getSubPart().subsystemIndex(subsystem));
        }

        public boolean matches(AbstractSubsystem subsystem) {
            return subsystem != null
                    && subsystem.getSubPart() != null
                    && subsystem.getSubPart().getId() == subPartId
                    && subsystem.getSubPart().subsystemIndex(subsystem) == subsystemIndex;
        }
    }

    /** 单台武器控制器的目标弹链下标（对应 {@link WeaponControllerSubsystem#getAvailableBelts()} 稳定序）。 */
    public record BeltSelection(TargetRef controller, int beltIndex) {
        public static final StreamCodec<ByteBuf, BeltSelection> STREAM_CODEC = StreamCodec.composite(
                TargetRef.STREAM_CODEC, BeltSelection::controller,
                ByteBufCodecs.VAR_INT, BeltSelection::beltIndex,
                BeltSelection::new
        );
    }

    /** 轻量线格式快照，仅携带第二层激活子集、显式空选标志与可选弹种切选指令。 */
    public record WireSnapshot(
            List<TargetRef> main,
            boolean mainExplicitEmpty,
            List<TargetRef> secondary,
            boolean secondaryExplicitEmpty,
            List<BeltSelection> beltSelections
    ) {
        public static final WireSnapshot EMPTY = new WireSnapshot(List.of(), false, List.of(), false, List.of());

        public WireSnapshot {
            main = List.copyOf(main);
            secondary = List.copyOf(secondary);
            beltSelections = List.copyOf(beltSelections);
        }

        public static final int MAX_WIRE_ENTRIES = 64;

        public static final StreamCodec<ByteBuf, WireSnapshot> STREAM_CODEC = StreamCodec.composite(
                TargetRef.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_WIRE_ENTRIES)), WireSnapshot::main,
                ByteBufCodecs.BOOL, WireSnapshot::mainExplicitEmpty,
                TargetRef.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_WIRE_ENTRIES)), WireSnapshot::secondary,
                ByteBufCodecs.BOOL, WireSnapshot::secondaryExplicitEmpty,
                BeltSelection.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_WIRE_ENTRIES)), WireSnapshot::beltSelections,
                WireSnapshot::new
        );
    }

    private final Set<WeaponControllerSubsystem> mainSelected = new LinkedHashSet<>();
    private final Set<WeaponControllerSubsystem> secondarySelected = new LinkedHashSet<>();
    private boolean mainExplicitEmpty;
    private boolean secondaryExplicitEmpty;

    /** 重置为未定制的默认态（换人离座或恢复预设时调用）。 */
    public void reset() {
        mainSelected.clear();
        secondarySelected.clear();
        mainExplicitEmpty = false;
        secondaryExplicitEmpty = false;
    }

    public boolean isExplicitEmpty(Slot slot) {
        return slot == Slot.MAIN ? mainExplicitEmpty : secondaryExplicitEmpty;
    }

    /** 按两槽候选池执行交集裁剪与默认单选首台补齐。 */
    public void reconcile(List<WeaponControllerSubsystem> mainCandidates,
                          List<WeaponControllerSubsystem> secondaryCandidates) {
        reconcileSlot(Slot.MAIN, mainCandidates);
        reconcileSlot(Slot.SECONDARY, secondaryCandidates);
    }

    /** 读取指定槽当前有效激活控制器列表（按候选发现序），读取前先执行幂等裁剪。 */
    public List<WeaponControllerSubsystem> resolveActive(Slot slot, List<WeaponControllerSubsystem> candidates) {
        reconcileSlot(slot, candidates);
        Set<WeaponControllerSubsystem> active = setOf(slot);
        if (active.isEmpty() || candidates.isEmpty()) return List.of();
        List<WeaponControllerSubsystem> ordered = new ArrayList<>(active.size());
        for (WeaponControllerSubsystem candidate : candidates) {
            if (active.contains(candidate)) ordered.add(candidate);
        }
        return Collections.unmodifiableList(ordered);
    }

    /** 左键单选切换：将该槽激活集合置为仅此一台候选控制器。 */
    public boolean selectSingle(Slot slot, WeaponControllerSubsystem target,
                                List<WeaponControllerSubsystem> candidates) {
        if (target == null || !containsIdentity(candidates, target)) return false;
        Set<WeaponControllerSubsystem> set = setOf(slot);
        set.clear();
        set.add(target);
        setExplicitEmpty(slot, false);
        return true;
    }

    /** 右键多选/取消切换：未选中则加入，已选中则移除（移空后记为显式空选）。 */
    public boolean toggle(Slot slot, WeaponControllerSubsystem target,
                          List<WeaponControllerSubsystem> candidates) {
        if (target == null || !containsIdentity(candidates, target)) return false;
        reconcileSlot(slot, candidates);
        Set<WeaponControllerSubsystem> set = setOf(slot);
        if (set.contains(target)) {
            set.remove(target);
            setExplicitEmpty(slot, set.isEmpty());
        } else {
            set.add(target);
            setExplicitEmpty(slot, false);
        }
        return true;
    }

    /**
     * 按客户端/服务端下发的线格式快照覆写选态，仅接纳属于当前第一层候选池的控制器。
     * 若快照声称非显式空选但全部条目均无效，则自动回退默认单选首台候选。
     */
    public void applySnapshot(WireSnapshot snapshot,
                              List<WeaponControllerSubsystem> mainCandidates,
                              List<WeaponControllerSubsystem> secondaryCandidates) {
        applySlotSnapshot(Slot.MAIN, snapshot.main(), snapshot.mainExplicitEmpty(), mainCandidates);
        applySlotSnapshot(Slot.SECONDARY, snapshot.secondary(), snapshot.secondaryExplicitEmpty(), secondaryCandidates);
    }

    /** 导出当前两槽的权威线格式快照（不含一次性切弹请求）。 */
    public WireSnapshot captureSnapshot(List<WeaponControllerSubsystem> mainCandidates,
                                        List<WeaponControllerSubsystem> secondaryCandidates) {
        List<TargetRef> mainRefs = resolveActive(Slot.MAIN, mainCandidates).stream()
                .map(TargetRef::of).toList();
        List<TargetRef> secondaryRefs = resolveActive(Slot.SECONDARY, secondaryCandidates).stream()
                .map(TargetRef::of).toList();
        return new WireSnapshot(mainRefs, mainExplicitEmpty, secondaryRefs, secondaryExplicitEmpty, List.of());
    }

    /** 在候选池中按结构地址解析唯一匹配的武器控制器；越权或失效返回 null。 */
    @Nullable
    public static WeaponControllerSubsystem resolveRef(List<WeaponControllerSubsystem> candidates, TargetRef ref) {
        if (ref == null || candidates == null || candidates.isEmpty()) return null;
        for (WeaponControllerSubsystem candidate : candidates) {
            if (ref.matches(candidate)) return candidate;
        }
        return null;
    }

    private void applySlotSnapshot(Slot slot, List<TargetRef> refs, boolean explicitEmpty,
                                   List<WeaponControllerSubsystem> candidates) {
        Set<WeaponControllerSubsystem> set = setOf(slot);
        set.clear();
        for (TargetRef ref : refs) {
            WeaponControllerSubsystem resolved = resolveRef(candidates, ref);
            if (resolved != null) set.add(resolved);
        }
        setExplicitEmpty(slot, explicitEmpty && set.isEmpty());
        reconcileSlot(slot, candidates);
    }

    private void reconcileSlot(Slot slot, List<WeaponControllerSubsystem> candidates) {
        Set<WeaponControllerSubsystem> set = setOf(slot);
        if (candidates == null || candidates.isEmpty()) {
            set.clear();
            setExplicitEmpty(slot, false);
            return;
        }
        Set<WeaponControllerSubsystem> allowed = Collections.newSetFromMap(new IdentityHashMap<>(candidates.size()));
        allowed.addAll(candidates);
        set.retainAll(allowed);
        if (set.isEmpty() && !isExplicitEmpty(slot)) {
            set.add(candidates.getFirst());
        }
    }

    private Set<WeaponControllerSubsystem> setOf(Slot slot) {
        return slot == Slot.MAIN ? mainSelected : secondarySelected;
    }

    private void setExplicitEmpty(Slot slot, boolean value) {
        if (slot == Slot.MAIN) mainExplicitEmpty = value;
        else secondaryExplicitEmpty = value;
    }

    private static boolean containsIdentity(List<WeaponControllerSubsystem> list, WeaponControllerSubsystem target) {
        if (list == null) return false;
        for (WeaponControllerSubsystem item : list) {
            if (item == target) return true;
        }
        return false;
    }
}
