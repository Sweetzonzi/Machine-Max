package io.github.sweetzonzi.machine_max.common.mech.control;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.AmmoRef;

import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WeaponControllerSubsystem;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 运行期武器激活选择状态（第二层），独立于第一层慢配置 {@link ControlGroupSet}。
 *
 * <p>支持 4 路武器槽（{@link Slot#WEAPON_1}～{@link Slot#WEAPON_4}，其中 1/2 号槽兼容载具主/副武器口径
 * {@link Slot#MAIN} / {@link Slot#SECONDARY}）：
 * <ul>
 *   <li>初始发现、切入新控制组或原激活控制器全部失效时，若未标记显式空选，自动默认单选该槽发现顺序中的首台可用控制器；</li>
 *   <li>玩家右键取消选中槽内全部控制器时记为显式空选，保持该槽静默（不回退默认首台）；</li>
 *   <li>每次结构变化、切组或读取前都会按第一层候选池执行严格交集裁剪，确保运行期选择无法越权。</li>
 * </ul>
 */
public final class ActiveWeaponSelection {

    /** 4 路武器槽位标识；{@link #MAIN} 与 {@link #SECONDARY} 为 1/2 号槽的兼容别名。 */
    public enum Slot {
        WEAPON_1(0, "1"),
        WEAPON_2(1, "2"),
        WEAPON_3(2, "3"),
        WEAPON_4(3, "4");

        public static final Slot MAIN = WEAPON_1;
        public static final Slot SECONDARY = WEAPON_2;
        public static final int COUNT = 4;

        private final int index;
        private final String badge;

        Slot(int index, String badge) {
            this.index = index;
            this.badge = badge;
        }

        public int index() {
            return index;
        }

        public String badge() {
            return badge;
        }

        public static Slot byIndex(int index) {
            return values()[index];
        }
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

    /** 代表架只标识规格，不承诺最终由该架交付。 */
    public record BeltSelection(TargetRef controller, AmmoRef provider) {
        public static final StreamCodec<ByteBuf, BeltSelection> STREAM_CODEC = StreamCodec.composite(
                TargetRef.STREAM_CODEC, BeltSelection::controller,
                AmmoRef.STREAM_CODEC, BeltSelection::provider,
                BeltSelection::new
        );
    }

    /** 单槽的线格式激活子集与显式空选标志。 */
    public record SlotSnapshot(List<TargetRef> active, boolean explicitEmpty) {
        public static final SlotSnapshot EMPTY = new SlotSnapshot(List.of(), false);

        public SlotSnapshot {
            active = active == null ? List.of() : List.copyOf(active);
        }

        public static final StreamCodec<ByteBuf, SlotSnapshot> STREAM_CODEC = StreamCodec.composite(
                TargetRef.STREAM_CODEC.apply(ByteBufCodecs.list(WireSnapshot.MAX_WIRE_ENTRIES)), SlotSnapshot::active,
                ByteBufCodecs.BOOL, SlotSnapshot::explicitEmpty,
                SlotSnapshot::new
        );
    }

    /** 四槽激活子集与显式空选标志。弹链、射击模式和目标 RPM 是按站提交的一次性请求。 */
    public record WireSnapshot(
            List<SlotSnapshot> slots,
            List<BeltSelection> beltSelections,
            Map<TargetRef, Float> fireRates,
            Map<TargetRef, String> fireModes
    ) {
        public static final int MAX_WIRE_ENTRIES = 64;
        private static final StreamCodec<ByteBuf, Map<TargetRef, Float>> RATES = ByteBufCodecs.map(
                HashMap::new, TargetRef.STREAM_CODEC, ByteBufCodecs.FLOAT, MAX_WIRE_ENTRIES);
        private static final StreamCodec<ByteBuf, Map<TargetRef, String>> MODES = ByteBufCodecs.map(
                HashMap::new, TargetRef.STREAM_CODEC, ByteBufCodecs.STRING_UTF8, MAX_WIRE_ENTRIES);
        public static final WireSnapshot EMPTY = new WireSnapshot(
                List.of(SlotSnapshot.EMPTY, SlotSnapshot.EMPTY, SlotSnapshot.EMPTY, SlotSnapshot.EMPTY),
                List.of()
        );

        public WireSnapshot {
            List<SlotSnapshot> padded = new ArrayList<>(Slot.COUNT);
            for (int i = 0; i < Slot.COUNT; i++) {
                SlotSnapshot s = (slots != null && i < slots.size() && slots.get(i) != null)
                        ? slots.get(i) : SlotSnapshot.EMPTY;
                padded.add(s);
            }
            slots = List.copyOf(padded);
            beltSelections = beltSelections == null ? List.of() : List.copyOf(beltSelections);
            fireRates = Map.copyOf(fireRates);
            fireModes = Map.copyOf(fireModes);
        }

        public WireSnapshot(List<SlotSnapshot> slots, List<BeltSelection> belts, Map<TargetRef, Float> rates) {
            this(slots, belts, rates, Map.of());
        }

        public WireSnapshot(List<SlotSnapshot> slots, List<BeltSelection> beltSelections) {
            this(slots, beltSelections, Map.of());
        }

        /** 兼容两槽调用方的便捷构造（3/4 号槽自动置空）。 */
        public WireSnapshot(List<TargetRef> main, boolean mainExplicitEmpty,
                            List<TargetRef> secondary, boolean secondaryExplicitEmpty,
                            List<BeltSelection> beltSelections) {
            this(List.of(
                    new SlotSnapshot(main, mainExplicitEmpty),
                    new SlotSnapshot(secondary, secondaryExplicitEmpty),
                    SlotSnapshot.EMPTY,
                    SlotSnapshot.EMPTY
            ), beltSelections);
        }

        public SlotSnapshot slot(Slot slot) {
            return slots.get(slot.index());
        }

        public List<TargetRef> main() {
            return slot(Slot.MAIN).active();
        }

        public boolean mainExplicitEmpty() {
            return slot(Slot.MAIN).explicitEmpty();
        }

        public List<TargetRef> secondary() {
            return slot(Slot.SECONDARY).active();
        }

        public boolean secondaryExplicitEmpty() {
            return slot(Slot.SECONDARY).explicitEmpty();
        }

        public static final StreamCodec<ByteBuf, WireSnapshot> STREAM_CODEC = new StreamCodec<>() {
            @Override
            public WireSnapshot decode(ByteBuf buf) {
                List<SlotSnapshot> decodedSlots = new ArrayList<>(Slot.COUNT);
                for (int i = 0; i < Slot.COUNT; i++) {
                    decodedSlots.add(SlotSnapshot.STREAM_CODEC.decode(buf));
                }
                List<BeltSelection> belts = BeltSelection.STREAM_CODEC
                        .apply(ByteBufCodecs.list(MAX_WIRE_ENTRIES)).decode(buf);
                return new WireSnapshot(decodedSlots, belts, RATES.decode(buf), MODES.decode(buf));
            }

            @Override
            public void encode(ByteBuf buf, WireSnapshot value) {
                for (int i = 0; i < Slot.COUNT; i++) {
                    SlotSnapshot.STREAM_CODEC.encode(buf, value.slots.get(i));
                }
                BeltSelection.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_WIRE_ENTRIES))
                        .encode(buf, value.beltSelections);
                RATES.encode(buf, value.fireRates);
                MODES.encode(buf, value.fireModes);
            }
        };
    }

    private final EnumMap<Slot, Set<WeaponControllerSubsystem>> selectedBySlot = new EnumMap<>(Slot.class);
    private final EnumMap<Slot, Boolean> explicitEmptyBySlot = new EnumMap<>(Slot.class);

    public ActiveWeaponSelection() {
        for (Slot slot : Slot.values()) {
            selectedBySlot.put(slot, new LinkedHashSet<>());
            explicitEmptyBySlot.put(slot, false);
        }
    }

    /** 重置全部 4 槽为未定制的默认态（换人离座、解除绑定或恢复预设时调用）。 */
    public void reset() {
        for (Slot slot : Slot.values()) {
            selectedBySlot.get(slot).clear();
            explicitEmptyBySlot.put(slot, false);
        }
    }

    /**
     * 读取本轮已确定的选态。供输入发布之后的宿主查询，避免重新筛选候选或修改槽位。
     * @param slot 查询的武器槽
     * @param controller 本轮已发现的武器站
     * @return 该站是否在此槽的激活集合内
     */
    public boolean isSelected(Slot slot, WeaponControllerSubsystem controller) {
        return selectedBySlot.get(slot).contains(controller);
    }

    public boolean isExplicitEmpty(Slot slot) {
        return Boolean.TRUE.equals(explicitEmptyBySlot.get(slot));
    }

    /** 按全槽候选池映射执行交集裁剪与默认单选首台补齐。 */
    public void reconcile(Map<Slot, List<WeaponControllerSubsystem>> candidatesBySlot) {
        for (Slot slot : Slot.values()) {
            reconcileSlot(slot, candidatesBySlot.getOrDefault(slot, List.of()));
        }
    }

    /** 兼容两槽快捷重载。 */
    public void reconcile(List<WeaponControllerSubsystem> mainCandidates,
                          List<WeaponControllerSubsystem> secondaryCandidates) {
        reconcileSlot(Slot.MAIN, mainCandidates);
        reconcileSlot(Slot.SECONDARY, secondaryCandidates);
    }

    /** 读取指定槽当前有效激活控制器列表（按候选发现序），读取前先执行幂等裁剪。 */
    public List<WeaponControllerSubsystem> resolveActive(Slot slot, List<WeaponControllerSubsystem> candidates) {
        reconcileSlot(slot, candidates);
        Set<WeaponControllerSubsystem> active = selectedBySlot.get(slot);
        if (active.isEmpty() || candidates == null || candidates.isEmpty()) return List.of();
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
        Set<WeaponControllerSubsystem> set = selectedBySlot.get(slot);
        set.clear();
        set.add(target);
        explicitEmptyBySlot.put(slot, false);
        return true;
    }

    /** 右键多选/取消切换：未选中则加入，已选中则移除（移空后记为显式空选）。 */
    public boolean toggle(Slot slot, WeaponControllerSubsystem target,
                          List<WeaponControllerSubsystem> candidates) {
        if (target == null || !containsIdentity(candidates, target)) return false;
        reconcileSlot(slot, candidates);
        Set<WeaponControllerSubsystem> set = selectedBySlot.get(slot);
        if (set.contains(target)) {
            set.remove(target);
            explicitEmptyBySlot.put(slot, set.isEmpty());
        } else {
            set.add(target);
            explicitEmptyBySlot.put(slot, false);
        }
        return true;
    }

    /**
     * 按客户端/服务端下发的线格式快照覆写全部 4 槽选态，仅接纳属于当前第一层候选池的控制器。
     * 若快照声称非显式空选但全部条目均无效，则自动回退默认单选首台候选。
     */
    public void applySnapshot(WireSnapshot snapshot, Map<Slot, List<WeaponControllerSubsystem>> candidatesBySlot) {
        for (Slot slot : Slot.values()) {
            SlotSnapshot slotSnap = snapshot.slot(slot);
            applySlotSnapshot(slot, slotSnap.active(), slotSnap.explicitEmpty(),
                    candidatesBySlot.getOrDefault(slot, List.of()));
        }
    }

    /** 兼容两槽快捷重载。 */
    public void applySnapshot(WireSnapshot snapshot,
                              List<WeaponControllerSubsystem> mainCandidates,
                              List<WeaponControllerSubsystem> secondaryCandidates) {
        Map<Slot, List<WeaponControllerSubsystem>> map = new EnumMap<>(Slot.class);
        map.put(Slot.MAIN, mainCandidates);
        map.put(Slot.SECONDARY, secondaryCandidates);
        applySnapshot(snapshot, map);
    }

    /** 导出全部 4 槽的权威线格式快照（不含一次性切弹请求）。 */
    public WireSnapshot captureSnapshot(Map<Slot, List<WeaponControllerSubsystem>> candidatesBySlot) {
        List<SlotSnapshot> snaps = new ArrayList<>(Slot.COUNT);
        for (Slot slot : Slot.values()) {
            List<TargetRef> refs = resolveActive(slot, candidatesBySlot.getOrDefault(slot, List.of()))
                    .stream().map(TargetRef::of).toList();
            snaps.add(new SlotSnapshot(refs, isExplicitEmpty(slot)));
        }
        return new WireSnapshot(snaps, List.of());
    }

    /** 兼容两槽快捷重载。 */
    public WireSnapshot captureSnapshot(List<WeaponControllerSubsystem> mainCandidates,
                                        List<WeaponControllerSubsystem> secondaryCandidates) {
        Map<Slot, List<WeaponControllerSubsystem>> map = new EnumMap<>(Slot.class);
        map.put(Slot.MAIN, mainCandidates);
        map.put(Slot.SECONDARY, secondaryCandidates);
        return captureSnapshot(map);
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
        Set<WeaponControllerSubsystem> set = selectedBySlot.get(slot);
        set.clear();
        for (TargetRef ref : refs) {
            WeaponControllerSubsystem resolved = resolveRef(candidates, ref);
            if (resolved != null) set.add(resolved);
        }
        explicitEmptyBySlot.put(slot, explicitEmpty && set.isEmpty());
        reconcileSlot(slot, candidates);
    }

    private void reconcileSlot(Slot slot, List<WeaponControllerSubsystem> candidates) {
        Set<WeaponControllerSubsystem> set = selectedBySlot.get(slot);
        if (candidates == null || candidates.isEmpty()) {
            set.clear();
            explicitEmptyBySlot.put(slot, false);
            return;
        }
        Set<WeaponControllerSubsystem> allowed = Collections.newSetFromMap(new IdentityHashMap<>(candidates.size()));
        allowed.addAll(candidates);
        set.retainAll(allowed);
        if (set.isEmpty() && !isExplicitEmpty(slot)) {
            set.add(candidates.getFirst());
        }
    }

    private static boolean containsIdentity(List<WeaponControllerSubsystem> list, WeaponControllerSubsystem target) {
        if (list == null) return false;
        for (WeaponControllerSubsystem item : list) {
            if (item == target) return true;
        }
        return false;
    }
}
