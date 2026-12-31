package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.control.AbstractGuiAction;
import io.github.sweetzonzi.machine_max.common.mech.control.ActiveWeaponSelection;
import io.github.sweetzonzi.machine_max.common.mech.control.BindingAction;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlBinding;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroup;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlGroupSet;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiActionType;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiPulseAction;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiSliderAction;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiToggleAction;
import io.github.sweetzonzi.machine_max.common.mech.control.IWeaponControlHost;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.MoveInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.AimInputSignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalLane;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicSubsystemDynamicAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.mixin_interface.IEntityMixin;
import io.github.sweetzonzi.machine_max.util.data.KeyInputMapping;
import lombok.Getter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec2;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

abstract public class AbstractControllableSubsystem extends BasicSubsystem implements IWeaponControlHost {
    /** 内容包预设的构造期绑定；注册表重载不得改变现存子系统的恢复目标。 */
    @Nullable
    protected final ControlGroupSet boundControlGroupPreset;
    @Getter
    protected ControlGroupSet controlGroupSet = ControlGroupSet.EMPTY;
    /** 主线程记录当前实体视点，-1 表示座椅虚拟视点；失效后释放操作者的直接输入。 */
    private int viewSourcePart = -1;
    private String viewSourceName = "";
    /** 主线程在换人、换视点、换锁和清空控制时递增，物理步据此作废来源不符的火控结果。 */
    protected volatile long aimSourceRevision;

    /**
     * 最近一次瞄准：控制组三张表的出口都以它为模板，只换扳机位与越级量。<br>
     * {@code null} = 本次上座还没有瞄准信号，此时扳机只记状态、不投递——第一帧瞄准到达时随那一次
     * 投递一起带出。清空分两档：{@link #clearViewSignals()} 只丢它（换视点，扳机与油门按着），
     * {@link #clearInputSignals()} 连扳机状态一起丢。
     */
    @Nullable
    private AimInputSignal lastAimInput;

    /** 主武器扳机此刻是否按住。频道值按它逐 tick 重写，扳机因此是当前归属者的一项属性而不是独立频道。 */
    private boolean mainTriggerHeld;
    /** 副武器扳机此刻是否按住。 */
    private boolean secondaryTriggerHeld;
    /** 第二层运行期武器激活选择状态（独立于第一层控制组候选池）。 */
    protected final ActiveWeaponSelection weaponSelection = new ActiveWeaponSelection();
    /** 上一轮由武器槽直达写入 AIM_FIRE 的 (接收者, 到达频道) 集合，用于退选与清空输入时精准清槽。 */
    private final Set<WeaponDeliveryRoute> lastWeaponSignalRoutes = new LinkedHashSet<>();
    /** 主线程记录实际收到只瞄指令的终端及端口映射后的频道。 */
    private Set<WeaponDeliveryRoute> lastViewSignalRoutes = Set.of();
    /** 主线程按首跳地址保留开关和滑条的最后一次设定，接线刷新时重新解析接收者。 */
    private final List<DeviceOutput> deviceOutputs = new ArrayList<>();

    private record DeviceOutput(String channel, SignalPin<?> pin, String target, Object value, int priority) {
        /**
         * 主线程匹配同一发送者的一个设备出口。
         * @param channel 裸频道
         * @param pin 注册的值引脚
         * @param target 首跳目标名
         * @return 三项均匹配时为真
         */
        boolean matches(String channel, SignalPin<?> pin, String target) {
            return this.pin == pin && this.channel.equals(channel) && this.target.equals(target);
        }
    }

    private record WeaponDeliveryRoute(ISignalReceiver receiver, String arrivedChannel) {
    }

    private record PendingWeaponDelivery(boolean firing, int priority) {
    }

    protected AbstractControllableSubsystem(ISubsystemHost owner, String name, BasicSubsystemDynamicAttr attr) {
        this(owner, name, attr, null);
    }

    protected AbstractControllableSubsystem(ISubsystemHost owner, String name, BasicSubsystemDynamicAttr attr,
                                            @Nullable ControlGroupSet boundControlGroupPreset) {
        super(owner, name, attr);
        this.boundControlGroupPreset = boundControlGroupPreset;
    }

    /** 主线程检查正在输出的实体视点是否有效，防止失效设备保留高频道信号。 */
    @Override
    public void onTick() {
        super.onTick();
        if (viewSourcePart >= 0 && !hasViewCandidate(viewSourcePart, viewSourceName)) {
            clearInputSignals();
        }
    }
    /** 主线程启用宿主时恢复设备设定，驾驶和扳机等待操作者输入。 */
    @Override
    public void onActive() {
        super.onActive();
        clearInputSignals();
        publishDeviceOutputs();
    }

    /** 服务端主线程在修复完成且宿主可工作时恢复设备设定。 */
    @Override
    protected void onRecovered() {
        super.onRecovered();
        publishDeviceOutputs();
    }

    /** 主线程停用宿主时释放直接输入与设备输出。 */
    @Override
    public void onDisabled() {
        super.onDisabled();
        clearInputSignals();
        releaseDeviceOutputs();
    }

    /** 主线程销毁宿主时释放直接输入与设备输出。 */
    @Override
    public void onDestroyed() {
        super.onDestroyed();
        clearInputSignals();
        releaseDeviceOutputs();
    }

    /** 主线程拆卸时向相连的设备释放本宿主的输出。 */
    @Override
    public void onDetach() {
        super.onDetach();
        clearInputSignals();
        releaseDeviceOutputs();
    }

    /** 主线程：停用宿主时清空输入，不更改控制绑定方案或工作开关。 */
    @Override
    public void onAssemblyDeactivating() {
        clearInputSignals();
    }

    @Override
    public void onVehicleStructurePreChanged() {
        super.onVehicleStructurePreChanged();
        clearInputSignals();
    }

    // ===== 摄像机发现 =====

    /**
     * 当前接线上可达的观察设备，只表达内容里的静态发现，按发现顺序去重。<br>
     * 每次结构变化整体替换为不可变快照：主线程写，主线程与渲染线程读。
     * <p>
     * 玩家实际能切到的镜头由 {@link #getViewCandidates()} 给出：它还并入了当前活动武器控制器
     * 发现的视点。本列表保留原义，供内容声明与既有读点区分“座位写了什么”与“此刻能看什么”。
     */
    @Getter
    protected volatile List<AbstractViewpointSubsystem> discoveredCameras = List.of();

    /** 当前激活的摄像机（炮镜模式时设置），null 表示座椅直发模式 */
    @Nullable
    protected AbstractViewpointSubsystem activeCamera = null;

    /**
     * 摄像机发现握手配置 {频道名 → [目标接收者名列表]}。
     * 子类（SeatSubsystem 等）在构造函数中从动态属性赋值。
     */
    protected Map<String, List<String>> cameraDiscoveryTargets = Map.of();

    /**
     * 从 {@link #cameraDiscoveryTargets} 声明的输出频道解析观察设备。<br>
     * 解析规则见 {@link AbstractSubsystem#resolveViewpoints(Map)}：只读接线、同装配体、按实例去重。
     */
    protected void resolveCameras() {
        this.discoveredCameras = resolveViewpoints(cameraDiscoveryTargets);
    }

    // ===== 视点候选 =====

    /**
     * 一个可切换视点，以及发现它的那台活动武器控制器。
     *
     * <p>两个字段都有读点：{@code viewpoint} 用于循环、有效性与服务端校验；
     * {@code controller} 用于固定炮镜的机构采样配对。它不是把已有对象的字段搬一遍，
     * 而是把“哪台视点属于哪台武器”这一发现结果固定成一次读取的值。</p>
     *
     * @param viewpoint  视点实例
     * @param controller 首次发现它的活动武器控制器；座位静态声明且没有控制器发现它时为 {@code null}
     */
    public record ViewCandidate(AbstractViewpointSubsystem viewpoint,
                                @Nullable WeaponControllerSubsystem controller) {
    }

    /**
     * 此刻可切换的视点：静态发现 ∪ 当前活动武器控制器发现的视点。
     *
     * <p>构成与顺序：静态 {@link #discoveredCameras} 按声明顺序在前；随后按活动集合
     * （base → 当前子组）顺序展开每台控制器的发现结果。活动集合取
     * {@link #getActiveWeaponControllers()}，因此副武器线上的设备（遥控武器站一类）同样算数。
     * 同一实例只出现一次，保留首次出现的位置。</p>
     *
     * <p>过滤四条——与座椅同装配体、{@code isActive()}、未摧毁、宿主子零件未移除——对视点与
     * 武器控制器都成立。这是各读点判定的并集（最严的一份），因此被拆下的子零件上的视点不会
     * 留在切换列表里。</p>
     *
     * <p>配对取首次发现该视点的活动控制器；静态列表里的视点若同时被某台活动控制器发现，
     * 同样填该控制器，否则为 {@code null}。</p>
     *
     * <p>每次调用按当前控制组现算，不缓存到结构变化点：活动组索引两端已同步，所以客户端与服务端
     * 由同一段代码得出同一结论。</p>
     *
     * @return 不可变候选列表，没有可切换视点时为空列表
     */
    public List<ViewCandidate> getViewCandidates() {
        List<WeaponControllerSubsystem> controllers = getCandidateWeaponControllers();
        Map<AbstractViewpointSubsystem, WeaponControllerSubsystem> discoveredBy = new IdentityHashMap<>();
        for (WeaponControllerSubsystem controller : controllers) {
            if (!isViewCandidateController(controller)) continue;
            for (AbstractViewpointSubsystem viewpoint : controller.getDiscoveredViewpoints()) {
                discoveredBy.putIfAbsent(viewpoint, controller);
            }
        }

        List<ViewCandidate> candidates = new ArrayList<>(discoveredCameras.size() + discoveredBy.size());
        Set<AbstractViewpointSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractViewpointSubsystem viewpoint : discoveredCameras) {
            if (isViewCandidate(viewpoint) && seen.add(viewpoint)) {
                candidates.add(new ViewCandidate(viewpoint, discoveredBy.get(viewpoint)));
            }
        }
        for (WeaponControllerSubsystem controller : controllers) {
            if (!isViewCandidateController(controller)) continue;
            for (AbstractViewpointSubsystem viewpoint : controller.getDiscoveredViewpoints()) {
                if (isViewCandidate(viewpoint) && seen.add(viewpoint)) {
                    candidates.add(new ViewCandidate(viewpoint, controller));
                }
            }
        }
        return List.copyOf(candidates);
    }

    /**
     * 按实例判定：该视点此刻是否在候选里。服务端校验与切换路径用它。
     *
     * @param viewpoint 视点实例
     * @return 在候选里为 true
     */
    public boolean hasViewCandidate(AbstractViewpointSubsystem viewpoint) {
        for (ViewCandidate candidate : getViewCandidates()) {
            if (candidate.viewpoint() == viewpoint) return true;
        }
        return false;
    }

    /**
     * 按结构地址判定：只记录 {@code (子零件 ID, 名字)} 的读点用它。
     *
     * @param subPartId 视点所属子零件 ID
     * @param name      视点子系统名
     * @return 在候选里为 true
     */
    public boolean hasViewCandidate(int subPartId, String name) {
        for (ViewCandidate candidate : getViewCandidates()) {
            AbstractViewpointSubsystem viewpoint = candidate.viewpoint();
            if (viewpoint.getSubPart().getId() == subPartId && viewpoint.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 该视点在候选里的配对控制器；不在候选、或没有被活动武器控制器发现时为 {@code null}。
     *
     * @param viewpoint 视点实例
     * @return 配对的武器控制器或 {@code null}
     */
    @Nullable
    public WeaponControllerSubsystem getViewCandidateController(AbstractViewpointSubsystem viewpoint) {
        for (ViewCandidate candidate : getViewCandidates()) {
            if (candidate.viewpoint() == viewpoint) return candidate.controller();
        }
        return null;
    }

    /** 候选里的视点四条：同装配体、启用、未摧毁、宿主子零件未移除。 */
    private boolean isViewCandidate(AbstractViewpointSubsystem viewpoint) {
        return viewpoint.getSubPart().getPart().assembly == getSubPart().getPart().assembly
                && viewpoint.isActive() && !viewpoint.isDestroyed() && !viewpoint.getSubPart().isRemoved;
    }

    /** 候选里的武器控制器三条：启用、未摧毁、宿主子零件未移除。 */
    private static boolean isViewCandidateController(WeaponControllerSubsystem controller) {
        return controller.isActive() && !controller.isDestroyed() && !controller.getSubPart().isRemoved;
    }

    // ===== 武器控制器发现 =====

    /**
     * 按控制组索引的武器控制器发现结果。<br>
     * key = 控制组名（baseGroup 固定 "base"，子组用 group.name），
     * value = 该控制组通过握手发现的 WeaponController 列表。
     * <p>
     * 握手通过遍历控制组全部输出频道，以控制组名作为回调信号值来实现精确归类。
     * 一个 WeaponController 可能被多个控制组共用，此时出现在多个组列表中。
     */
    @Getter
    protected final Map<String, List<WeaponControllerSubsystem>> weaponControllersByGroup =
            new ConcurrentHashMap<>();

    /**
     * 按控制组解析武器控制器：遍历该组启用的输出频道，用 {@link ISignalSender#resolveTargets(String)}
     * 取终端并筛出同类控制器，控制组由当前遍历项决定。
     */
    protected void resolveWeaponControllers() {
        weaponControllersByGroup.clear();
        // baseGroup 固定 key = "base"
        resolveWeaponControllersForGroup("base", controlGroupSet.baseGroup);
        // 子控制组 key = 组名
        for (ControlGroup group : controlGroupSet.groups) {
            resolveWeaponControllersForGroup(group.name, group);
        }
        reconcileWeaponSelection();
    }

    /**
     * 对单个控制组执行发现。<br>
     * 只沿该组自己声明的目标推进：同一频道被两个组指向不同接收者时，各组只看到自己的那些。
     *
     * @param groupKey 控制组标识（"base" 或子组名）
     * @param group    控制组对象
     */
    private void resolveWeaponControllersForGroup(String groupKey, ControlGroup group) {
        List<WeaponControllerSubsystem> found = new ArrayList<>();
        Set<WeaponControllerSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Map.Entry<String, List<String>> entry : discoveryTargetNames(group).entrySet()) {
            String channel = entry.getKey();
            if (channel.isEmpty()) continue;
            for (List<ISignalReceiver> terminals : resolveTargets(channel, entry.getValue()).values()) {
                for (ISignalReceiver terminal : terminals) {
                    if (terminal instanceof WeaponControllerSubsystem wc
                            && wc.getOwner().getSubPart().getPart().assembly
                            == this.getOwner().getSubPart().getPart().assembly
                            && seen.add(wc)) {
                        found.add(wc);
                    }
                }
            }
        }
        weaponControllersByGroup.put(groupKey, List.copyOf(found));
    }

    /**
     * 一个控制组的输出声明：频道名 → 该组声明的目标名。<br>
     * 五类目标表与按键绑定按类别顺序取有序并集，同一频道在多个类别里出现时目标名合并而不是覆盖。
     */
    private static Map<String, List<String>> discoveryTargetNames(ControlGroup group) {
        Map<String, List<String>> names = new LinkedHashMap<>();
        for (Map<String, List<String>> map : List.of(group.moveTargets, group.viewTargets, group.regularTargets)) {
            map.forEach((channel, targets) ->
                    names.merge(channel, targets, AbstractControllableSubsystem::unionTargets));
        }
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            group.weaponTargets(slot).forEach((channel, targets) ->
                    names.merge(channel, targets, AbstractControllableSubsystem::unionTargets));
        }
        for (ControlBinding binding : group.bindings) {
            names.merge(binding.channel, binding.targets, AbstractControllableSubsystem::unionTargets);
        }
        return names;
    }

    /**
     * 按 base、子组配置顺序收集当前座椅全部组发现的 HUD 候选，按控制器实例去重。
     */
    public List<WeaponControllerSubsystem> getHudWeaponCandidates() {
        Set<WeaponControllerSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<WeaponControllerSubsystem> result = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        keys.add("base");
        for (ControlGroup group : controlGroupSet.groups) keys.add(group.name);
        for (String key : keys) {
            for (WeaponControllerSubsystem controller : weaponControllersByGroup.getOrDefault(key, List.of())) {
                if (seen.add(controller)) result.add(controller);
            }
        }
        return List.copyOf(result);
    }

    /** 第一层候选：当前生效控制组（base 与当前子组）发现的全部武器控制器并集。 */
    public List<WeaponControllerSubsystem> getCandidateWeaponControllers() {
        List<WeaponControllerSubsystem> base =
                weaponControllersByGroup.getOrDefault("base", List.of());
        List<WeaponControllerSubsystem> result = new ArrayList<>(base);

        ControlGroup active = controlGroupSet.getActiveGroup();
        if (active != null) {
            List<WeaponControllerSubsystem> sub =
                    weaponControllersByGroup.getOrDefault(active.name, List.of());
            for (WeaponControllerSubsystem wc : sub) {
                if (!result.contains(wc)) result.add(wc);
            }
        }
        return result;
    }

    @Override
    public AbstractSubsystem asSubsystem() {
        return this;
    }

    @Override
    public boolean isWeaponControlAuthorized(Player player) {
        return isControlledBy(this, player);
    }

    /** 第一层候选：当前控制组指定槽位允许选用的全部有效武器控制器（按频道声明序）。 */
    @Override
    public List<WeaponControllerSubsystem> getCandidateWeaponControllers(ActiveWeaponSelection.Slot slot) {
        return candidateWeaponControllersOn(controlGroupSet.getMergedWeaponTargets(slot));
    }

    /** 第一层候选：当前控制组主武器槽（1 号槽）允许选用的全部有效武器控制器（按频道声明序）。 */
    public List<WeaponControllerSubsystem> getCandidateMainWeaponControllers() {
        return getCandidateWeaponControllers(ActiveWeaponSelection.Slot.MAIN);
    }

    /** 第一层候选：当前控制组副武器槽（2 号槽）允许选用的全部有效武器控制器（按频道声明序）。 */
    public List<WeaponControllerSubsystem> getCandidateSecondaryWeaponControllers() {
        return getCandidateWeaponControllers(ActiveWeaponSelection.Slot.SECONDARY);
    }

    /** 第二层激活：指定槽当前处于激活态的有效武器控制器（默认单选首台候选）。 */
    @Override
    public List<WeaponControllerSubsystem> getActiveWeaponControllers(ActiveWeaponSelection.Slot slot) {
        return weaponSelection.resolveActive(slot, getCandidateWeaponControllers(slot));
    }

    /**
     * 第二层激活：主武器槽当前处于激活态的有效武器控制器（默认单选首台候选）。
     */
    public List<WeaponControllerSubsystem> getActiveMainWeaponControllers() {
        return getActiveWeaponControllers(ActiveWeaponSelection.Slot.MAIN);
    }

    /**
     * 第二层激活：副武器槽当前处于激活态的有效武器控制器（默认单选首台候选）。
     */
    public List<WeaponControllerSubsystem> getActiveSecondaryWeaponControllers() {
        return getActiveWeaponControllers(ActiveWeaponSelection.Slot.SECONDARY);
    }

    /** 读取指定槽当前是否处于显式空选态。 */
    @Override
    public boolean isWeaponSlotExplicitEmpty(ActiveWeaponSelection.Slot slot) {
        return weaponSelection.isExplicitEmpty(slot);
    }

    private Map<ActiveWeaponSelection.Slot, List<WeaponControllerSubsystem>> allSlotCandidates() {
        Map<ActiveWeaponSelection.Slot, List<WeaponControllerSubsystem>> map =
                new EnumMap<>(ActiveWeaponSelection.Slot.class);
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            map.put(slot, getCandidateWeaponControllers(slot));
        }
        return map;
    }

    /** 在第一层候选武器控制器中按频道声明序筛出命中的有效控制器。 */
    private List<WeaponControllerSubsystem> candidateWeaponControllersOn(Map<String, List<String>> slotTargets) {
        if (slotTargets.isEmpty()) return List.of();
        List<WeaponControllerSubsystem> candidates = getCandidateWeaponControllers();
        if (candidates.isEmpty()) return List.of();
        List<WeaponControllerSubsystem> result = new ArrayList<>();
        Set<WeaponControllerSubsystem> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String channel : slotTargets.keySet()) {
            for (WeaponControllerSubsystem controller : candidates) {
                if (controller.isActive() && !controller.isDestroyed() && !controller.getSubPart().isRemoved
                        && controller.attr.staticAttribute.getControlInputs().contains(channel)
                        && seen.add(controller)) {
                    result.add(controller);
                }
            }
        }
        return result;
    }

    /** 用当前第一层候选池裁剪第二层运行期激活状态。 */
    public void reconcileWeaponSelection() {
        weaponSelection.reconcile(allSlotCandidates());
    }

    /** 重置第二层激活状态回默认单选首台（换人/复位预设时调用）。 */
    public void resetWeaponSelection() {
        weaponSelection.reset();
        reconcileWeaponSelection();
    }

    /** 导出当前第二层激活选态快照。 */
    @Override
    public ActiveWeaponSelection.WireSnapshot captureWeaponSelection() {
        return weaponSelection.captureSnapshot(allSlotCandidates());
    }

    /**
     * 应用客户端上行或服务端下行的第二层武器选择快照：
     * 按候选池裁剪并刷新信号投递后，服务端才允许获权站响应选弹与射速请求。
     */
    @Override
    public void applyWeaponSelection(ActiveWeaponSelection.WireSnapshot snapshot, boolean dispatchOptions) {
        if (snapshot == null) return;
        weaponSelection.applySnapshot(snapshot, allSlotCandidates());
        if (lastAimInput != null) {
            republishControlSignals(false);
        } else {
            clearInactiveWeaponSignalRoutes();
        }
        if (dispatchOptions && getLevel() != null && !getLevel().isClientSide() && isActive() && !isDestroyed()) {
            applyBeltSelections(snapshot.beltSelections());
            if (!snapshot.fireRates().isEmpty() || !snapshot.fireModes().isEmpty()) {
                for (var station : getActiveWeaponControllers()) {
                    var ref = ActiveWeaponSelection.TargetRef.of(station);
                    String mode = snapshot.fireModes().get(ref);
                    Float rpm = snapshot.fireRates().get(ref);
                    if (mode != null || rpm != null) station.selectFireOptions(this, mode, rpm);
                }
            }
        }
        if (getOwner() != null && getOwner().getSubPart() != null && getOwner().getSubPart().part.assembly != null) {
            getOwner().getSubPart().part.assembly.activatePhysics();
        }
    }

    boolean hasActiveWeaponRoute(WeaponControllerSubsystem station, String channel) {
        return lastWeaponSignalRoutes.contains(new WeaponDeliveryRoute(station, channel));
    }

    private void applyBeltSelections(List<ActiveWeaponSelection.BeltSelection> selections) {
        if (selections == null || selections.isEmpty()) return;
        Map<WeaponControllerSubsystem, Integer> allowedPriority = new IdentityHashMap<>();
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            collectChannelMaxPriority(controlGroupSet.getMergedWeaponTargets(slot), allowedPriority);
        }
        List<WeaponControllerSubsystem> allCandidates = new ArrayList<>(allowedPriority.keySet());
        for (ActiveWeaponSelection.BeltSelection entry : selections) {
            WeaponControllerSubsystem target = ActiveWeaponSelection.resolveRef(allCandidates, entry.controller());
            if (target == null) continue;
            int priority = allowedPriority.getOrDefault(target, 0);
            target.selectBelt(entry.provider(), this, priority);
        }
    }

    private void collectChannelMaxPriority(Map<String, List<String>> slotTargets,
                                           Map<WeaponControllerSubsystem, Integer> into) {
        for (Map.Entry<String, List<String>> entry : slotTargets.entrySet()) {
            String outChannel = entry.getKey();
            if (outChannel.isEmpty()) continue;
            int priority = controlGroupSet.priorityOf(outChannel);
            for (List<ISignalReceiver> receivers : resolveTargets(outChannel, entry.getValue()).values()) {
                for (ISignalReceiver receiver : receivers) {
                    if (receiver instanceof WeaponControllerSubsystem wc
                            && wc.isActive() && !wc.isDestroyed() && !wc.getSubPart().isRemoved
                            && wc.getOwner().getSubPart().getPart().assembly == this.getOwner().getSubPart().getPart().assembly) {
                        into.merge(wc, priority, Math::max);
                    }
                }
            }
        }
    }

    private void clearInactiveWeaponSignalRoutes() {
        if (lastWeaponSignalRoutes.isEmpty()) return;
        Set<WeaponControllerSubsystem> active = Collections.newSetFromMap(new IdentityHashMap<>());
        active.addAll(getActiveWeaponControllers());
        var it = lastWeaponSignalRoutes.iterator();
        while (it.hasNext()) {
            WeaponDeliveryRoute route = it.next();
            if (route.receiver() instanceof WeaponControllerSubsystem wc && !active.contains(wc)) {
                sendSignalToTarget(route.arrivedChannel(), SignalPins.AIM_FIRE, wc, EmptySignal.INSTANCE, 0);
                it.remove();
            }
        }
    }

    /** 主线程取当前激活顺序中的第一台有效主 WC，供炮镜选择机构参考；无匹配时返回 null。 */
    @Nullable
    public WeaponControllerSubsystem getActiveMainWeaponController() {
        List<WeaponControllerSubsystem> controllers = getActiveMainWeaponControllers();
        return controllers.isEmpty() ? null : controllers.getFirst();
    }

    /**
     * 主线程：按当前激活武器归属查找炮镜。激活主武器优先，其次激活副武器；
     * 两槽均显式空选时回退至第一层当前组候选武器控制器。
     */
    @Nullable
    public ViewCandidate findActiveWeaponViewpoint() {
        for (WeaponControllerSubsystem controller : getActiveMainWeaponControllers()) {
            ViewCandidate candidate = firstActiveViewpoint(controller);
            if (candidate != null) return candidate;
        }
        for (WeaponControllerSubsystem controller : getActiveSecondaryWeaponControllers()) {
            ViewCandidate candidate = firstActiveViewpoint(controller);
            if (candidate != null) return candidate;
        }
        for (WeaponControllerSubsystem controller : getCandidateWeaponControllers()) {
            if (!isViewCandidateController(controller)) continue;
            ViewCandidate candidate = firstActiveViewpoint(controller);
            if (candidate != null) return candidate;
        }
        return null;
    }

    /**
     * 取一台活动武器控制器发现的第一台有效视点。
     *
     * @param controller 已通过活动资格筛选的武器控制器
     * @return 可用视点与发现控制器；没有有效视点时返回 {@code null}
     */
    @Nullable
    private ViewCandidate firstActiveViewpoint(WeaponControllerSubsystem controller) {
        for (AbstractViewpointSubsystem viewpoint : controller.getDiscoveredViewpoints()) {
            if (isViewCandidate(viewpoint)) {
                return new ViewCandidate(viewpoint, controller);
            }
        }
        return null;
    }

    @Override
    public void onAttach() {
        super.onAttach();
        restoreControlGroupPreset();
        resolveCameras();
        resolveWeaponControllers();
    }

    /** 主线程记录活动实体视点；null 表示座椅虚拟视点。输入模式按载荷所指设备解析。 */
    public void setActiveCamera(@Nullable AbstractViewpointSubsystem camera) {
        this.activeCamera = camera;
    }

    /**
     * 服务端主线程按最近一次有效瞄准输入解析记录的实体视点来源。
     *
     * <p>只有本端收到过完整瞄准输入且来源不是座位虚拟视点时成立；解析结果还须仍是当前座位的
     * 有效视点候选。来源失效时返回 {@code null}，不借用其它设备补位。</p>
     *
     * @return 仍有效且被记录的实体视点；虚拟视点、尚无有效输入或来源已失效时为 {@code null}
     */
    @Nullable
    protected AbstractViewpointSubsystem resolveRecordedEntityViewpoint() {
        if (getLevel() == null || getLevel().isClientSide() || lastAimInput == null || viewSourcePart < 0) {
            return null;
        }
        if (!(ObjectManager.getDestroyableObject(getLevel(), viewSourcePart) instanceof SubPart part)) {
            return null;
        }
        for (AbstractSubsystem subsystem : part.ownSubsystems()) {
            if (subsystem instanceof AbstractViewpointSubsystem viewpoint
                    && viewpoint.getName().equals(viewSourceName)) {
                return hasViewCandidate(viewpoint) ? viewpoint : null;
            }
        }
        return null;
    }

    /**
     * 服务端主线程判断最近一次有效瞄准输入是否声明了座位虚拟视点来源。
     *
     * @return 有完整输入且来源地址为 {@code -1} 的虚拟视点时返回 {@code true}
     */
    protected boolean hasRecordedVirtualViewpoint() {
        return getLevel() != null && !getLevel().isClientSide()
                && lastAimInput != null && viewSourcePart < 0;
    }

    /**
     * 主线程切组只释放操作者输入。整套方案被替换时，先向原接收者释放设备输出，再装入新设定。
     *
     * @param cgs 控制组集合，空值表示无控制项
     */
    public void setControlGroupSet(ControlGroupSet cgs) {
        ControlGroupSet next = cgs != null ? cgs : ControlGroupSet.EMPTY;
        boolean replace = controlGroupSet.baseGroup != next.baseGroup
                || !controlGroupSet.groups.equals(next.groups)
                || !controlGroupSet.getGuiActions().equals(next.getGuiActions());
        if (controlGroupSet != ControlGroupSet.EMPTY) clearInputSignals();
        if (replace) {
            releaseDeviceOutputs();
            deviceOutputs.clear();
        }
        this.controlGroupSet = next;
        // 座位在构造器里就装载预设，此时同一 SubPart 中排在它后面的子系统还没建出来，
        // 按名解析只会落空。目标表以 attach 为界构建：构造期只记录配置，attach 之后
        // （含运行期换组与面板编辑）才重建首跳表与按组发现，onAttach 会再走一遍这里。
        if (!isAttached()) return;
        setTargetFromNames();
        resolveWeaponControllers();
        if (replace) {
            for (var action : next.getGuiActions()) {
                if (action.type() == GuiActionType.PULSE) continue;
                SignalPin<?> pin = SignalPins.byId(action.pin);
                if (pin == null || pin.lane() != SignalLane.VALUE) continue;
                Object value = action.targetValue();
                if (action instanceof GuiToggleAction toggle && pin.valueType() == Boolean.class) {
                    value = toggle.isActive();
                }
                if (pin.acceptsValue(value)) {
                    rememberDeviceOutput(action.channel, pin, action.targets, value, next.priorityOf(action.channel));
                }
            }
            publishDeviceOutputs();
        }
    }

    /**
     * 把同一频道的多类目标按固定类别顺序取有序并集。<br>
     * 同一频道可能同时出现在移动、视角、武器或按键绑定里；后来者不能覆盖先前的目标名。
     */
    public Map<String, List<String>> setUpTargets(Map<String, List<String>> map) {
        mergeTargets(map, controlGroupSet.getAllMoveTargets());
        mergeTargets(map, controlGroupSet.getAllRegularTargets());
        mergeTargets(map, controlGroupSet.getAllViewTargets());
        mergeTargets(map, controlGroupSet.getAllWeaponTargetsUnion());
        mergeTargets(map, controlGroupSet.getAllBindingTargets());
        mergeTargets(map, controlGroupSet.getAllGuiActionTargets());
        mergeTargets(map, cameraDiscoveryTargets);
        return map;
    }

    private static void mergeTargets(Map<String, List<String>> into, Map<String, List<String>> from) {
        from.forEach((channel, targets) -> into.merge(channel, targets, AbstractControllableSubsystem::unionTargets));
    }

    /**
     * 同一频道的两组目标名取有序并集，重复项只保留首次出现。<br>
     * 座位合并控制组各类目时用它，武器控制器合并命令输出与视点发现时也用它。
     */
    static List<String> unionTargets(List<String> first, List<String> second) {
        Set<String> union = new LinkedHashSet<>(first.size() + second.size());
        union.addAll(first);
        union.addAll(second);
        return List.copyOf(union);
    }

    /**
     * 按合并表声明的目标逐个投递值车道信号：只有 base 与活动子组共同声明的接收者会拿到值。
     */
    private void sendPerTarget(Map<String, List<String>> targets, SignalPin<?> pin, Function<String, Object> valueOf) {
        for (Map.Entry<String, List<String>> entry : targets.entrySet()) {
            Object value = valueOf.apply(entry.getKey());
            int priority = controlGroupSet.priorityOf(entry.getKey());
            for (String targetName : entry.getValue()) {
                this.sendSignalToTarget(entry.getKey(), pin, targetName, value, priority);
            }
        }
    }

    /**
     * 按合并表声明的目标逐个投递事件车道信号，并携带对应频道的越级量。
     */
    private void emitPerTarget(Map<String, List<String>> targets, SignalPin<?> pin, @Nullable Object payload) {
        for (Map.Entry<String, List<String>> entry : targets.entrySet()) {
            int priority = controlGroupSet.priorityOf(entry.getKey());
            for (String targetName : entry.getValue()) {
                this.emitSignal(entry.getKey(), pin, targetName, payload, priority);
            }
        }
    }

    /** 主线程在总线订阅及首跳表就绪后，向已接入的设备发布本宿主持有的值。 */
    @Override
    public void onVehicleStructureChanged() {
        super.onVehicleStructureChanged();
        resolveCameras();
        resolveWeaponControllers();
        publishDeviceOutputs();
    }

    /**
     * 主线程释放本次操作的瞄准、扳机、行驶和按住类输入。开关与滑条属于设备设定。
     * 离座、切组和宿主状态变化时，须在清除目标锁之前调用。
     */
    public void clearInputSignals() {
        clearViewSignals();
        cancelStationRequests();
        mainTriggerHeld = false;
        secondaryTriggerHeld = false;
        for (WeaponDeliveryRoute route : lastWeaponSignalRoutes) {
            sendSignalToTarget(route.arrivedChannel(), SignalPins.AIM_FIRE,
                    route.receiver(), EmptySignal.INSTANCE, 0);
        }
        lastWeaponSignalRoutes.clear();
        releaseInputs(controlGroupSet.getMergedMoveTargets(), SignalPins.MOVE);
        var regular = controlGroupSet.getMergedRegularTargets();
        releaseInputs(regular, SignalPins.CLUTCH);
        releaseInputs(regular, SignalPins.HAND_BRAKE);
        for (ControlBinding binding : controlGroupSet.getMergedBindings()) {
            if (binding.action != BindingAction.HOLD) continue;
            SignalPin<?> pin = SignalPins.byId(binding.pin);
            if (pin == null || pin.lane() != SignalLane.VALUE) continue;
            for (String target : binding.targets) releaseInput(binding.channel, pin, target);
        }
    }

    /** 主线程向实际收到视点指令的终端释放瞄准，保留扳机按下状态和驾驶输入。 */
    public void clearViewSignals() {
        aimSourceRevision++;
        viewSourcePart = -1;
        viewSourceName = "";
        lastAimInput = null;
        for (WeaponDeliveryRoute route : lastViewSignalRoutes) {
            sendSignalToTarget(route.arrivedChannel(), SignalPins.AIM_FIRE, route.receiver(), EmptySignal.INSTANCE, 0);
        }
        lastViewSignalRoutes = Set.of();
    }

    /**
     * 主线程按控制组声明的首跳表释放直接操作。
     * @param targets 合并后的频道及目标名
     * @param pin 直接输入引脚
     */
    private void releaseInputs(Map<String, List<String>> targets, SignalPin<?> pin) {
        for (var entry : targets.entrySet()) {
            for (String target : entry.getValue()) releaseInput(entry.getKey(), pin, target);
        }
    }

    /**
     * 主线程释放本宿主实际写入的输入。按住类输入临时占用设备出口时，松开即恢复设备设定。
     * @param channel 裸频道
     * @param pin 值引脚
     * @param target 首跳目标名
     */
    private void releaseInput(String channel, SignalPin<?> pin, String target) {
        var receivers = getTargets().get(channel);
        var receiver = receivers == null ? null : receivers.get(target);
        if (receiver == null) return;
        Object current = receiver.getSignalValueFrom(channel, pin, this);
        if (current == null) return;
        for (DeviceOutput output : deviceOutputs) {
            if (output.matches(channel, pin, target) && isAttached() && isActive()) {
                if (!output.value.equals(current) || receiver.getSignalChannel(channel, pin).priorityOf(this) != output.priority) {
                    sendSignalToTarget(channel, pin, target, output.value, output.priority);
                }
                return;
            }
        }
        sendSignalToTarget(channel, pin, target, EmptySignal.INSTANCE, 0);
    }

    private void cancelStationRequests() {
        for (var route : lastWeaponSignalRoutes) {
            if (route.receiver() instanceof WeaponControllerSubsystem station) station.abortTrigger(this);
        }
    }

    /**
     * 主线程按设备出口保存最后一次生效的目标和越级量。同一出口由最后一次操作决定。
     * @param channel 裸频道
     * @param pin 布尔或浮点值引脚
     * @param targets 首跳目标名列表
     * @param value 布尔开关或量程内的浮点值
     * @param priority 本次设定的越级量
     */
    private void rememberDeviceOutput(String channel, SignalPin<?> pin, List<String> targets, Object value, int priority) {
        for (String target : targets) {
            deviceOutputs.removeIf(output -> output.matches(channel, pin, target));
            deviceOutputs.add(new DeviceOutput(channel, pin, target, value, priority));
        }
    }

    /** 服务端主线程按当前接线恢复设备输出。按键开关仅在操作过后持有值，脉冲没有可恢复的值。 */
    private void publishDeviceOutputs() {
        if (deviceOutputs.isEmpty() || !isAttached() || getLevel().isClientSide() || !isActive()) return;
        for (DeviceOutput output : deviceOutputs) {
            sendSignalToTarget(output.channel, output.pin, output.target, output.value, output.priority);
        }
    }

    /** 主线程在宿主失效或控制方案替换时释放已投递的设备输出，保留其他发送者的操作权。 */
    private void releaseDeviceOutputs() {
        for (DeviceOutput output : deviceOutputs) {
            var receivers = getTargets().get(output.channel);
            var receiver = receivers == null ? null : receivers.get(output.target);
            if (receiver != null && receiver.getSignalValueFrom(output.channel, output.pin, this) != null) {
                sendSignalToTarget(output.channel, output.pin, output.target, EmptySignal.INSTANCE, 0);
            }
        }
    }

    /**
     * 主线程向设备投递并保留开关或滑条的设定。
     * @param channel 裸频道
     * @param pin 布尔或浮点值引脚
     * @param targets 首跳目标名列表
     * @param value 开关或滑条实际值
     * @param priority 当前控制组的越级量
     */
    private void setDeviceOutput(String channel, SignalPin<?> pin, List<String> targets, Object value, int priority) {
        rememberDeviceOutput(channel, pin, targets, value, priority);
        for (String target : targets) sendSignalToTarget(channel, pin, target, value, priority);
    }

    /** 屏幕接管或失焦时只中止武器，保留驾驶和瞄准输入。 */
    public void abortWeaponInput() {
        mainTriggerHeld = secondaryTriggerHeld = false;
        cancelStationRequests();
        publishControlSignals();
    }

    /**
     * 主线程投递移动输入，宿主失活时释放对应移动引脚。
     * @param inputs 各轴有符号输入百分比
     * @param conflicts 各轴冲突输入
     */
    public void setMoveInputSignal(byte[] inputs, byte[] conflicts) {
        Map<String, List<String>> targets = controlGroupSet.getMergedMoveTargets();
        if (!targets.isEmpty() && this.isActive()) {
            sendPerTarget(targets, SignalPins.MOVE, channel -> new MoveInputSignal(inputs, conflicts,
                    controlGroupSet.priorityOf(channel)));
            this.getOwner().getSubPart().part.assembly.activatePhysics();
        } else {
            releaseInputs(targets, SignalPins.MOVE);
        }
    }

    /**
     * 主线程处理离合、手刹与换挡等行驶操作。
     * @param inputType 常规操作类型
     * @param tickCount 0 表示按下，非零表示松开
     */
    public void setRegularInputSignal(KeyInputMapping inputType, int tickCount) {
        Map<String, List<String>> targets = controlGroupSet.getMergedRegularTargets();
        if (targets.isEmpty() || !isActive()) return;
        switch (inputType) {
            case CLUTCH -> {
                Boolean pressed = tickCount == 0;
                sendPerTarget(targets, SignalPins.CLUTCH, channel -> pressed);
                this.getOwner().getSubPart().part.assembly.activatePhysics();
            }
            case HAND_BRAKE -> {
                Boolean held = tickCount == 0;
                sendPerTarget(targets, SignalPins.HAND_BRAKE, channel -> held);
                this.getOwner().getSubPart().part.assembly.activatePhysics();
            }
            case TOGGLE_HAND_BRAKE -> {
                if (tickCount == 0) {
                    emitPerTarget(targets, SignalPins.TOGGLE_HAND_BRAKE, null);
                    this.getOwner().getSubPart().part.assembly.activatePhysics();
                }
            }
            case UP_SHIFT -> {
                if (tickCount == 0) {
                    emitPerTarget(targets, SignalPins.SHIFT_UP, null);
                    this.getOwner().getSubPart().part.assembly.activatePhysics();
                }
            }
            case DOWN_SHIFT -> {
                if (tickCount == 0) {
                    emitPerTarget(targets, SignalPins.SHIFT_DOWN, null);
                    this.getOwner().getSubPart().part.assembly.activatePhysics();
                }
            }
            case TOGGLE_ENGINE -> {
                if (tickCount == 0) {
                    emitPerTarget(targets, SignalPins.TOGGLE_ENGINE, null);
                    this.getOwner().getSubPart().part.assembly.activatePhysics();
                }
            }
            default -> {
            }
        }
    }

    /**
     * 主线程记录当前视点，并把这次决策经控制组的三张表投递出去。<br>
     * 投递时机是每 tick 一次，另在扳机状态变化时补发——瞄准点每 tick 都要刷新，扳机只在边沿变化，
     * 两者因此合在同一条信号里而不是各走一条频道。
     *
     * @param input      本次瞄准：原始世界点、相对角、稳定模式、可选目标与扳机位（相机侧填 {@code false}）
     * @param sourcePart 视点所属子零件 ID，-1 表示座椅虚拟视点
     * @param sourceName 视点名，用于"这台设备还成立吗"的校验
     * @return 本座位此刻可工作并已投递为 true；失活或已摧毁时为 false，此时什么都不发
     */
    public boolean setAimInputSignal(AimInputSignal input, int sourcePart, String sourceName) {
        if (!isActive() || isDestroyed()) {
            return false;
        }
        if (sourcePart != viewSourcePart || !viewSourceName.equals(sourceName)) aimSourceRevision++;
        viewSourcePart = sourcePart;
        viewSourceName = sourceName;
        lastAimInput = input;
        publishControlSignals();
        getSubPart().getPart().assembly.activatePhysics();
        return true;
    }

    /**
     * 主线程按接收者和到达频道合并只瞄与各武器槽。激活武器优先于只瞄，
     * 同一路只写一次最终值，退选后按只瞄声明保留跟随或释放。
     * <p>
     * 还没有瞄准信号时什么都不发：扳机状态只记在本地，等第一帧瞄准随那次投递带出。
     */
    private void publishControlSignals() {
        AimInputSignal aim = lastAimInput;
        if (aim == null) return;
        AimInputSignal resolvedAim = resolveAimInput(aim);

        Map<WeaponDeliveryRoute, Integer> views = new LinkedHashMap<>();
        for (var entry : controlGroupSet.getMergedViewTargets().entrySet()) {
            String out = entry.getKey();
            if (out.isEmpty()) continue;
            int priority = controlGroupSet.priorityOf(out);
            resolveTargets(out, entry.getValue()).forEach((channel, receivers) -> {
                for (var receiver : receivers) {
                    views.merge(new WeaponDeliveryRoute(receiver, channel), priority, Math::max);
                }
            });
        }

        // 收集第二层激活的 4 路武器控制器定向投递（同控制器同频道跨槽命中时合并扳机位与最高越级量）
        Map<WeaponDeliveryRoute, PendingWeaponDelivery> activeDeliveries = new LinkedHashMap<>();
        for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
            boolean triggerHeld = switch (slot) {
                case WEAPON_1 -> mainTriggerHeld;
                case WEAPON_2 -> secondaryTriggerHeld;
                case WEAPON_3, WEAPON_4 -> false;
            };
            collectWeaponSlotDeliveries(controlGroupSet.getMergedWeaponTargets(slot),
                    getActiveWeaponControllers(slot), triggerHeld, activeDeliveries);
        }

        // 对退选且不在 view_targets 命中的武器控制器显式写空信号，立即释放其操作权
        for (WeaponDeliveryRoute previous : lastWeaponSignalRoutes) {
            if (!activeDeliveries.containsKey(previous) && !views.containsKey(previous)) {
                sendSignalToTarget(previous.arrivedChannel(), SignalPins.AIM_FIRE,
                        previous.receiver(), EmptySignal.INSTANCE, 0);
            }
        }

        views.keySet().removeAll(activeDeliveries.keySet());
        lastViewSignalRoutes = views.keySet();
        views.forEach((route, priority) -> sendSignalToTarget(route.arrivedChannel(), SignalPins.AIM_FIRE,
                route.receiver(), resolvedAim.viewOnly().withPriority(priority), priority));
        // 激活集合每路只投递一次完整指令。
        lastWeaponSignalRoutes.clear();
        for (Map.Entry<WeaponDeliveryRoute, PendingWeaponDelivery> entry : activeDeliveries.entrySet()) {
            WeaponDeliveryRoute route = entry.getKey();
            PendingWeaponDelivery delivery = entry.getValue();
            sendSignalToTarget(route.arrivedChannel(), SignalPins.AIM_FIRE, route.receiver(),
                    resolvedAim.withFiring(delivery.firing()).withPriority(delivery.priority()),
                    delivery.priority());
            lastWeaponSignalRoutes.add(route);
        }
    }

    private void collectWeaponSlotDeliveries(Map<String, List<String>> slotTargets,
                                             List<WeaponControllerSubsystem> activeControllers,
                                             boolean triggerHeld,
                                             Map<WeaponDeliveryRoute, PendingWeaponDelivery> out) {
        if (slotTargets.isEmpty()) return;
        Set<WeaponControllerSubsystem> activeSet = Collections.newSetFromMap(new IdentityHashMap<>(activeControllers.size()));
        activeSet.addAll(activeControllers);
        for (Map.Entry<String, List<String>> entry : slotTargets.entrySet()) {
            String outChannel = entry.getKey();
            if (outChannel.isEmpty()) continue;
            int priority = controlGroupSet.priorityOf(outChannel);
            for (Map.Entry<String, List<ISignalReceiver>> arrival : resolveTargets(outChannel, entry.getValue()).entrySet()) {
                String arrivedChannel = arrival.getKey();
                for (ISignalReceiver receiver : arrival.getValue()) {
                    if (receiver instanceof WeaponControllerSubsystem wc && !activeSet.contains(wc)) {
                        continue;
                    }
                    WeaponDeliveryRoute route = new WeaponDeliveryRoute(receiver, arrivedChannel);
                    out.merge(route, new PendingWeaponDelivery(triggerHeld, priority),
                            (a, b) -> new PendingWeaponDelivery(a.firing() || b.firing(),
                                    Math.max(a.priority(), b.priority())));
                }
            }
        }
    }

    /** 子类在主线程补充本端确认的目标和操作者信息，保留手动世界点。 */
    protected AimInputSignal resolveAimInput(AimInputSignal input) {
        return input;
    }

    /**
     * 主线程用最近的瞄准输入和扳机状态刷新输出。没有有效输入时不创建控制信号。
     * 锁定模式的手动角偏移只属于本次锁定，目标身份切换后从零起算。
     *
     * @param resetOffset 锁定身份变化时为真，保留手动机构角或刷新来源时为假
     */
    protected final void republishControlSignals(boolean resetOffset) {
        if (resetOffset && lastAimInput != null) {
            AimInputSignal aim = lastAimInput;
            lastAimInput = new AimInputSignal(aim.aimPoint, Vec2.ZERO, aim.mode,
                    aim.firing, aim.priority, aim.designation(), aim.origin, aim.aimOrigin, aim.aimToleranceDeg);
        }
        publishControlSignals();
    }

    /**
     * 主武器扳机的按下与松开：只改本地扳机状态，随后按三张表补发一轮。<br>
     * 弹种循环与直选走控制器的专用线（见 {@link #sendAmmoSelection(KeyInputMapping)}），不经过这里。
     * 可被 AI 实体直接调用而不需经过控制组绑定。
     *
     * @param inputType 按键类型；只有 {@code MAIN_FIRE} 改变扳机位，其余类型不投递
     * @param tickCount 0=按下/按下中, 非0=松开
     */
    public void setMainWeaponInputSignal(KeyInputMapping inputType, int tickCount) {
        if (inputType == KeyInputMapping.NEXT_AMMO_TYPE || inputType == KeyInputMapping.PREV_AMMO_TYPE
                || inputType == KeyInputMapping.SELECT_AMMO_TYPE_1 || inputType == KeyInputMapping.SELECT_AMMO_TYPE_2
                || inputType == KeyInputMapping.SELECT_AMMO_TYPE_3 || inputType == KeyInputMapping.SELECT_AMMO_TYPE_4) {
            sendAmmoSelection(inputType);
            return;
        }
        if (inputType != KeyInputMapping.MAIN_FIRE) return;
        if (!isActive() || isDestroyed()) return;
        mainTriggerHeld = tickCount == 0;
        publishControlSignals();
        getSubPart().getPart().assembly.activatePhysics();
    }

    /**
     * 把一次弹种循环或直选作为 {@link SignalPins#AMMO_SELECT} 事件发送给本座位当前的主武器控制器。
     * 沿主武器输出表解析到达频道并按控制器实例去重，避免多条控制频道指向同一控制器时重复切弹。
     */
    private void sendAmmoSelection(KeyInputMapping inputType) {
        if (!isActive() || isDestroyed()) return;
        Map<String, List<String>> mainTargets = controlGroupSet.getMergedMainWeaponTargets();
        if (mainTargets.isEmpty()) return;
        List<WeaponControllerSubsystem> activeMain = getActiveMainWeaponControllers();
        if (activeMain.isEmpty()) return;
        Set<WeaponControllerSubsystem> activeSet = Collections.newSetFromMap(new IdentityHashMap<>(activeMain.size()));
        activeSet.addAll(activeMain);
        record Route(String arrivedChannel, int priority) {
        }
        Map<WeaponControllerSubsystem, Route> routes = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : mainTargets.entrySet()) {
            String outChannel = entry.getKey();
            if (outChannel.isEmpty()) continue;
            int priority = controlGroupSet.priorityOf(outChannel);
            for (Map.Entry<String, List<ISignalReceiver>> arrival : resolveTargets(outChannel, entry.getValue()).entrySet()) {
                String arrivedChannel = arrival.getKey();
                for (ISignalReceiver receiver : arrival.getValue()) {
                    if (receiver instanceof WeaponControllerSubsystem wc
                            && activeSet.contains(wc)
                            && wc.isActive() && !wc.isDestroyed() && !wc.getSubPart().isRemoved
                            && wc.getOwner().getSubPart().getPart().assembly == this.getOwner().getSubPart().getPart().assembly) {
                        routes.merge(wc, new Route(arrivedChannel, priority),
                                (existing, incoming) -> incoming.priority() > existing.priority() ? incoming : existing);
                    }
                }
            }
        }
        for (Map.Entry<WeaponControllerSubsystem, Route> entry : routes.entrySet()) {
            emitSignal(entry.getValue().arrivedChannel(), SignalPins.AMMO_SELECT, entry.getKey(),
                    inputType, entry.getValue().priority());
        }
    }

    /**
     * 副武器扳机的按下与松开：只改本地扳机状态，随后按三张表补发一轮。<br>
     * 可被 AI 实体直接调用而不需经过控制组绑定。
     *
     * @param inputType 按键类型；只有 {@code SECONDARY_FIRE} 改变扳机位，其余类型不投递
     * @param tickCount 0=按下/按下中, 非0=松开
     */
    public void setSecondaryWeaponInputSignal(KeyInputMapping inputType, int tickCount) {
        if (inputType != KeyInputMapping.SECONDARY_FIRE) return;
        if (!isActive() || isDestroyed()) return;
        secondaryTriggerHeld = tickCount == 0;
        publishControlSignals();
        getSubPart().getPart().assembly.activatePhysics();
    }

    /**
     * 主线程处理按键事件。按住类输入在松开时释放，开关值由设备出口持有。
     * 按 {@link ControlBinding#pin} 解析目标引脚并严格按引脚车道与值类型投递。
     *
     * @param bindingIndex 合并绑定列表中的索引
     * @param eventType    0=按下, 1=松开
     */
    public void sendBindingSignal(int bindingIndex, int eventType) {
        ControlBinding binding = controlGroupSet.findBindingByIndex(bindingIndex);
        if (binding == null || !this.isActive()) return;

        SignalPin<?> pin = SignalPins.byId(binding.pin);
        if (pin == null) {
            MachineMax.LOGGER.warn("按键绑定 '{}'（频道 '{}'）未配置有效引脚 '{}'",
                    binding.trigger, binding.channel, binding.pin);
            return;
        }
        int priority = controlGroupSet.priorityOf(binding.channel);
        switch (binding.action) {
            case PRESS -> {
                if (eventType != 0) return;
                if (pin.lane() != SignalLane.EVENT || !pin.acceptsValue(null)) {
                    MachineMax.LOGGER.warn("按键绑定 '{}'（PRESS）需要无负载事件引脚，实际引脚 '{}'",
                            binding.trigger, pin.id());
                    return;
                }
                for (String targetName : binding.targets) {
                    this.emitSignal(binding.channel, pin, targetName, null, priority);
                }
                this.getOwner().getSubPart().part.assembly.activatePhysics();
            }
            case HOLD -> {
                if (pin.lane() != SignalLane.VALUE
                        || (pin.valueType() != Boolean.class && pin.valueType() != Float.class)) {
                    MachineMax.LOGGER.warn("按键绑定 '{}'（HOLD）需要布尔或浮点值引脚，实际引脚 '{}'",
                            binding.trigger, pin.id());
                    return;
                }
                for (String targetName : binding.targets) {
                    if (eventType == 0) {
                        Object value = pin.valueType() == Boolean.class ? Boolean.TRUE : 1.0f;
                        sendSignalToTarget(binding.channel, pin, targetName, value, priority);
                    } else releaseInput(binding.channel, pin, targetName);
                }
                this.getOwner().getSubPart().part.assembly.activatePhysics();
            }
            case TOGGLE -> {
                if (eventType != 0) return;
                if (pin.lane() != SignalLane.VALUE
                        || (pin.valueType() != Boolean.class && pin.valueType() != Float.class)) {
                    MachineMax.LOGGER.warn("按键绑定 '{}'（TOGGLE）需要布尔或浮点值引脚，实际引脚 '{}'",
                            binding.trigger, pin.id());
                    return;
                }
                boolean state = !binding.getToggleState();
                for (var action : controlGroupSet.getGuiActions()) {
                    if (action instanceof GuiToggleAction toggle && toggle.channel.equals(binding.channel)
                            && toggle.pin.equals(binding.pin) && toggle.targets.equals(binding.targets)) {
                        state = toggle.flip();
                        break;
                    }
                }
                binding.setToggleState(state);
                Object value = pin.valueType() == Boolean.class ? state : (state ? 1.0f : 0.0f);
                setDeviceOutput(binding.channel, pin, binding.targets, value, priority);
                this.getOwner().getSubPart().part.assembly.activatePhysics();
            }
        }
    }

    /**
     * 服务端主线程按控制组集合的动作声明投递事件或目标值。同一开关请求重复抵达时保持目标值。
     *
     * @param actionIndex GUI 动作索引
     * @param actionType  客户端申报的动作类型（必须与目标动作类型一致）
     * @param value       开关目标值（0 关、1 开）或滑条量程内的目标值，脉冲忽略
     * @return 动作已受理时为真，不代表设备已执行到位
     */
    public boolean executeGuiAction(int actionIndex, GuiActionType actionType, float value) {
        if (!this.isActive()) return false;
        List<AbstractGuiAction> guiActions = controlGroupSet.getGuiActions();
        if (actionIndex < 0 || actionIndex >= guiActions.size()) {
            MachineMax.LOGGER.warn("收到 GUI 动作但 actionIndex {} 越界 (大小={})", actionIndex, guiActions.size());
            return false;
        }
        AbstractGuiAction action = guiActions.get(actionIndex);
        if (action.type() != actionType) {
            MachineMax.LOGGER.warn("收到 GUI 动作但动作类型不匹配：期望 {}，实际 {}", action.type(), actionType);
            return false;
        }
        SignalPin<?> pin = SignalPins.byId(action.pin);
        if (pin == null) {
            MachineMax.LOGGER.warn("GUI 动作 '{}'（频道 '{}'）未配置有效引脚 '{}'",
                    action.label, action.channel, action.pin);
            return false;
        }
        int priority = controlGroupSet.priorityOf(action.channel);
        switch (actionType) {
            case PULSE -> {
                if (pin.lane() != SignalLane.EVENT || !pin.acceptsValue(null)) {
                    MachineMax.LOGGER.warn("GUI 脉冲动作 '{}' 需要无负载事件引脚，实际引脚 '{}'",
                            action.label, pin.id());
                    return false;
                }
                GuiPulseAction pulse = (GuiPulseAction) action;
                for (String targetName : pulse.targets) {
                    this.emitSignal(pulse.channel, pin, targetName, null, priority);
                }
            }
            case TOGGLE -> {
                if (pin.lane() != SignalLane.VALUE
                        || (pin.valueType() != Boolean.class && pin.valueType() != Float.class)) {
                    MachineMax.LOGGER.warn("GUI 开关动作 '{}' 需要布尔或浮点值引脚，实际引脚 '{}'",
                            action.label, pin.id());
                    return false;
                }
                GuiToggleAction toggle = (GuiToggleAction) action;
                if (value != 0f && value != 1f) return false;
                toggle.setActive(value == 1f);
                Object signalValue = pin.valueType() == Boolean.class
                        ? toggle.isActive()
                        : (toggle.isActive() ? 1.0f : 0.0f);
                setDeviceOutput(toggle.channel, pin, toggle.targets, signalValue, priority);
            }
            case SLIDER -> {
                if (pin.lane() != SignalLane.VALUE || pin.valueType() != Float.class) {
                    MachineMax.LOGGER.warn("GUI 滑条动作 '{}' 需要浮点值引脚，实际引脚 '{}'",
                            action.label, pin.id());
                    return false;
                }
                GuiSliderAction slider = (GuiSliderAction) action;
                if (!Float.isFinite(value)) return false;
                slider.setValue(value);
                setDeviceOutput(slider.channel, pin, slider.targets, slider.getValue(), priority);
            }
        }
        if (this.getOwner() != null && this.getOwner().getSubPart() != null
                && this.getOwner().getSubPart().part.assembly != null) {
            this.getOwner().getSubPart().part.assembly.activatePhysics();
        }
        return true;
    }

    /**
     * 恢复至 JSON 预设的控制组配置。
     * 玩家编辑后被覆盖时调用此方法重置。
     */
    public void restoreControlGroupPreset() {
        ResourceLocation rl = this.attr.getControlGroupPresetRl();
        if (!rl.equals(AbstractSubsystemAttr.NO_CONTROL_GROUP_PRESET)) {
            ControlGroupSet preset = boundControlGroupPreset;
            if (preset != null) {
                weaponSelection.reset();
                setControlGroupSet(preset.instantiate());
            }
        }
    }

    /**
     * 主线程在乘员接管时恢复预设活动组和武器选择，保留各组绑定及设备实例。
     * 已位于目标组时只复位武器选择。用户编辑后的组列表可能无法解析预设索引，此时使用基础组。
     *
     * @return 预设活动组索引，无预设时为 -1
     */
    public int resetControlGroupToPreset() {
        ControlGroupSet current = getControlGroupSet();
        if (current == null || current == ControlGroupSet.EMPTY) return -1;

        int target = -1;
        ResourceLocation rl = this.attr.getControlGroupPresetRl();
        if (!rl.equals(AbstractSubsystemAttr.NO_CONTROL_GROUP_PRESET)) {
            ControlGroupSet preset = boundControlGroupPreset;
            if (preset != null) target = preset.getActiveIndex();
            else MachineMax.LOGGER.debug("控制组预设 {} 未找到，活动组复位为 -1", rl);
        }
        if (current.getActiveIndex() == target) {
            resetWeaponSelection();
            return target;
        }

        weaponSelection.reset();
        setControlGroupSet(new ControlGroupSet(current.baseGroup, current.groups, current.getGuiActions(), target));
        return target;
    }

    /**
     * 两端主线程校验输入和本地武器反馈的控制关系。客户端按同步乘员 id 解析玩家，
     * 服务端读取权威乘员。换座期间控制关系与实际骑乘必须同时指向同一座位及载具。
     *
     * @param subsystem 接收操作的子系统
     * @param player 发出指令或查看本地武器反馈的玩家
     * @return 控制关系有效且座位乘员与骑乘实体匹配时为真，缺少任一对象时为假
     */
    public static boolean isControlledBy(AbstractControllableSubsystem subsystem, Player player) {
        if (subsystem == null || player == null) return false;
        if (!subsystem.isActive() || subsystem.isDestroyed()) return false;
        if (((IEntityMixin) player).machine_Max$getControllingSubsystem() != subsystem) return false;
        if (subsystem instanceof SeatSubsystem seat) {
            if (seat.getPassenger() != player) return false;
            if (!seat.isActive() || seat.isDestroyed() || seat.getSubPart() == null
                    || seat.getSubPart().isDestroyed()) return false;
            VehicleCore vehicle = seat.getVehicleCore();
            if (vehicle == null || vehicle.getActorEntity() == null) return false;
            if (player.getVehicle() != vehicle.getActorEntity()) return false;
        }
        return true;
    }

    @Override
    public void loadData(CompoundTag data) {
        super.loadData(data);
        // TODO: 控制组仅从注册表读取预设，自定义控制组的 NBT 加载处于禁用状态
//        if (data.contains("control_group_set", CompoundTag.TAG_COMPOUND)) {
//            ControlGroupSet.CODEC.parse(NbtOps.INSTANCE, data.get("control_group_set"))
//                    .resultOrPartial(e -> MachineMax.LOGGER.warn("无法加载控制组数据: {}", e))
//                    .ifPresent(cgs -> this.controlGroupSet = cgs);
//        }
    }

    @Override
    public CompoundTag saveData(CompoundTag data) {
        super.saveData(data);
        ControlGroupSet.CODEC.encodeStart(NbtOps.INSTANCE, controlGroupSet)
                .resultOrPartial(e -> MachineMax.LOGGER.warn("无法保存控制组数据: {}", e))
                .ifPresent(tag -> data.put("control_group_set", tag));
        return data;
    }
}
