package io.github.sweetzonzi.machine_max.common.mech.signal;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.InteractBox;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubsystemController;
import net.minecraft.world.entity.LivingEntity;
import org.jetbrains.annotations.Nullable;

import java.util.*;

public interface ISignalSender {
    /**
     * 在此填入各个信号名对应的接收者名列表，用于自动组织信号传输关系。
     *
     * @return 信号频道->接收者名称列表
     */
    Map<String, List<String>> getTargetNames();

    Map<String, Map<String, ISignalReceiver>> getTargets();

    /**
     * 返回本发送者当前指认的操作者实体（如座位乘客、机娘玩家宿主）；无操作者时返回 {@code null}。
     */
    @Nullable
    default LivingEntity getSignalOperator() {
        return null;
    }

    /**
     * 解析本发送者在某个输出频道上可达的全部终端，按终端实际到达的频道分组。
     */
    default Map<String, List<ISignalReceiver>> resolveTargets(String outputChannel) {
        return resolveTargets(outputChannel, false);
    }

    /**
     * 同上，并决定总线实例本身算不算结果。
     */
    default Map<String, List<ISignalReceiver>> resolveTargets(String outputChannel, boolean includeBuses) {
        if (outputChannel == null || outputChannel.isEmpty()) return Map.of();
        return resolveFirstHop(getTargets().get(outputChannel), outputChannel, includeBuses, null);
    }

    /**
     * 解析本发送者在某个输出频道上可达、且接受 {@code pin} 的全部终端，按终端实际到达的频道分组。
     */
    default Map<String, List<ISignalReceiver>> resolveTargets(String outputChannel, SignalPin<?> pin) {
        if (outputChannel == null || outputChannel.isEmpty() || pin == null) return Map.of();
        return resolveFirstHop(getTargets().get(outputChannel), outputChannel, false, pin);
    }

    /**
     * 只沿 {@code firstHopNames} 列出的首跳推进到终端。
     */
    default Map<String, List<ISignalReceiver>> resolveTargets(String outputChannel, List<String> firstHopNames) {
        return resolveTargets(outputChannel, firstHopNames, false);
    }

    /**
     * 白名单与投递点两档的组合：只沿 {@code firstHopNames} 列出的首跳推进，并决定是否计入途经的总线实例。
     */
    default Map<String, List<ISignalReceiver>> resolveTargets(String outputChannel, List<String> firstHopNames,
                                                              boolean includeBuses) {
        Objects.requireNonNull(firstHopNames, "firstHopNames");
        if (outputChannel == null || outputChannel.isEmpty()) return Map.of();
        Map<String, ISignalReceiver> union = getTargets().get(outputChannel);
        if (union == null || union.isEmpty()) return Map.of();
        Map<String, ISignalReceiver> firstHop = new LinkedHashMap<>(firstHopNames.size());
        for (String name : firstHopNames) {
            ISignalReceiver receiver = union.get(name);
            if (receiver != null) firstHop.put(name, receiver);
        }
        return resolveFirstHop(firstHop, outputChannel, includeBuses, null);
    }

    private static Map<String, List<ISignalReceiver>> resolveFirstHop(
            @Nullable Map<String, ISignalReceiver> firstHop, String outputChannel, boolean includeBuses,
            @Nullable SignalPin<?> pinFilter) {
        if (firstHop == null || firstHop.isEmpty()) return Map.of();

        Map<String, List<ISignalReceiver>> terminals = new LinkedHashMap<>();
        Map<ISignalReceiver, Set<String>> visited = new IdentityHashMap<>();
        for (ISignalReceiver receiver : firstHop.values()) {
            resolveSignalLine(receiver, outputChannel, terminals, visited, includeBuses, pinFilter);
        }
        if (terminals.isEmpty()) return Map.of();

        Map<String, List<ISignalReceiver>> frozen = new LinkedHashMap<>();
        terminals.forEach((channel, receivers) -> frozen.put(channel, List.copyOf(receivers)));
        return Collections.unmodifiableMap(frozen);
    }

    private static void resolveSignalLine(ISignalReceiver receiver, String channel,
                                          Map<String, List<ISignalReceiver>> terminals,
                                          Map<ISignalReceiver, Set<String>> visited, boolean includeBuses,
                                          @Nullable SignalPin<?> pinFilter) {
        if (!visited.computeIfAbsent(receiver, k -> new HashSet<>(2)).add(channel)) return;

        if (receiver instanceof SignalPort port) {
            SignalPort other = port.getAttachedPort();
            if (other == null) return;
            String translated = other.translateChannel(channel);
            Map<String, ISignalReceiver> nextHop = other.getTargets().get(translated);
            if (nextHop == null) return;
            for (ISignalReceiver next : nextHop.values()) {
                boolean acceptsChannel = next.acceptAllRoutingInput() || next.getAcceptedChannels().contains(translated);
                boolean acceptsPin = pinFilter == null || next.acceptsPin(pinFilter);
                if (acceptsChannel && acceptsPin) {
                    resolveSignalLine(next, translated, terminals, visited, includeBuses, pinFilter);
                }
            }
            return;
        }
        if (receiver instanceof ISignalBus bus) {
            if (includeBuses) terminals.computeIfAbsent(channel, k -> new ArrayList<>()).add(bus);
            List<ISignalReceiver> subscribers = new ArrayList<>(bus.getAllSubscribers());
            subscribers.sort(ISignalSender::compareBusSubscribers);
            for (ISignalReceiver subscriber : subscribers) {
                boolean acceptsChannel = subscriber.acceptAllBroadcastInput()
                        || subscriber.getAcceptedChannels().contains(channel);
                boolean acceptsPin = pinFilter == null || subscriber.acceptsPin(pinFilter);
                if (acceptsChannel && acceptsPin) {
                    resolveSignalLine(subscriber, channel, terminals, visited, includeBuses, pinFilter);
                }
            }
            return;
        }
        if (pinFilter == null || receiver.acceptsPin(pinFilter)) {
            terminals.computeIfAbsent(channel, k -> new ArrayList<>()).add(receiver);
        }
    }

    /** 总线订阅者与同级发送者均按安装序、子零件声明序、子系统声明序仲裁。 */
    public static int compareBusSubscribers(ISignalReceiver a, ISignalReceiver b) {
        return compareIdentity(a, b);
    }

    /** 同一把尺子，用于频道槽位排序（槽位键是 {@link ISignalSender}）。 */
    public static int compareSenders(ISignalSender a, ISignalSender b) {
        return compareIdentity(a, b);
    }

    private static int compareIdentity(Object a, Object b) {
        if (a == b) return 0;
        SubPart left = subPartOf(a);
        SubPart right = subPartOf(b);
        if (left != right) {
            if (left == null) return -1;
            if (right == null) return 1;
            if (left.part != right.part) {
                int order = Integer.compare(installationIndex(left), installationIndex(right));
                if (order != 0) return order;
            }
            int order = Integer.compare(left.declarationIndex, right.declarationIndex);
            if (order != 0) return order;
        }
        if (left != null && right != null) {
            int order = Integer.compare(subsystemOrder(left, a), subsystemOrder(right, b));
            if (order != 0) return order;
        }
        return addressOf(a).compareTo(addressOf(b));
    }

    private static int installationIndex(SubPart subPart) {
        var host = subPart.part.assembly;
        return host == null ? -1 : host.getTopology().installedParts().indexOf(subPart.part);
    }

    private static int subsystemOrder(SubPart part, Object receiver) {
        return receiver instanceof AbstractSubsystem subsystem ? part.subsystemIndex(subsystem) : Integer.MAX_VALUE;
    }

    private static SubPart subPartOf(Object receiver) {
        return receiver instanceof ISignalSender sender ? sender.getSubPart() : null;
    }

    private static String addressOf(Object receiver) {
        return receiver instanceof ISignalReceiver r ? r.getSignalAddress() : receiver.getClass().getName();
    }

    /**
     * 释放本发送者在 {@code signalChannel} 首跳目标上已写入的全部 {@link SignalLane#VALUE} 引脚槽位。
     * 仅对实际存在非空值的槽位写入 {@link EmptySignal#INSTANCE} 并触发回调（端口与总线会继续向下传播）。
     * <p><b>调用线程：</b>主线程。</p>
     */
    default void clearChannelOutputs(String signalChannel) {
        if (this instanceof SignalPort || signalChannel == null || signalChannel.isEmpty()) return;
        Map<String, ISignalReceiver> firstHop = getTargets().get(signalChannel);
        if (firstHop == null || firstHop.isEmpty()) return;
        for (ISignalReceiver target : firstHop.values()) {
            if (target == null) continue;
            List<SignalPin<?>> pinsToClear = null;
            for (Map.Entry<SignalSlotKey, SignalChannel> slot : target.getSignalInputChannels().entrySet()) {
                if (!signalChannel.equals(slot.getKey().channel())) continue;
                SignalChannel sc = slot.getValue();
                Object existing = sc.get(this);
                if (existing == null || existing == EmptySignal.INSTANCE) continue;
                SignalPin<?> pin = sc.getPin();
                if (pin == null) pin = SignalPins.byId(slot.getKey().pinId());
                if (pin != null && pin.lane() == SignalLane.VALUE) {
                    if (pinsToClear == null) pinsToClear = new ArrayList<>(2);
                    pinsToClear.add(pin);
                }
            }
            if (pinsToClear != null) {
                for (SignalPin<?> pin : pinsToClear) {
                    deliverSignal(signalChannel, pin, target, EmptySignal.INSTANCE, 0);
                }
            }
        }
    }

    /**
     * 将本发送者在首跳表全部频道上已写入的 {@link SignalLane#VALUE} 引脚槽位全部置为空信号。
     * <p><b>调用线程：</b>主线程。</p>
     */
    default void resetSignalOutputs() {
        if (this instanceof SignalPort) return;
        for (String signalChannel : getTargets().keySet()) {
            clearChannelOutputs(signalChannel);
        }
    }

    /** 将值车道信号发送到该频道的全部首跳目标。 */
    default void sendSignalToAllTargets(String signalChannel, SignalPin<?> pin, Object signalValue) {
        sendSignalToAllTargets(signalChannel, pin, signalValue, Signal.priorityOf(signalValue));
    }

    /** 将值车道信号携带越级量发送到该频道的全部首跳目标。 */
    default void sendSignalToAllTargets(String signalChannel, SignalPin<?> pin, Object signalValue, int priority) {
        Map<String, ISignalReceiver> targets = getTargets().get(signalChannel);
        if (targets == null) return;
        for (ISignalReceiver target : targets.values()) {
            deliverSignal(signalChannel, pin, target, signalValue, priority);
        }
    }

    /** 将值车道信号直接发送到已解析的接收者实例（不查首跳表）。 */
    default SignalResult sendSignalToTarget(String signalChannel, SignalPin<?> pin,
                                            ISignalReceiver target, Object signalValue) {
        return deliverSignal(signalChannel, pin, target, signalValue, Signal.priorityOf(signalValue));
    }

    /** 将值车道信号携带越级量直接发送到已解析的接收者实例。 */
    default SignalResult sendSignalToTarget(String signalChannel, SignalPin<?> pin,
                                            ISignalReceiver target, Object signalValue, int priority) {
        return deliverSignal(signalChannel, pin, target, signalValue, priority);
    }

    /** 将值车道信号发送到首跳表中的指定目标名。 */
    default SignalResult sendSignalToTarget(String signalChannel, SignalPin<?> pin,
                                            String targetName, Object signalValue) {
        return sendSignalToTarget(signalChannel, pin, targetName, signalValue, Signal.priorityOf(signalValue));
    }

    /** 将值车道信号携带越级量发送到首跳表中的指定目标名。 */
    default SignalResult sendSignalToTarget(String signalChannel, SignalPin<?> pin,
                                            String targetName, Object signalValue, int priority) {
        Map<String, ISignalReceiver> targets = getTargets().get(signalChannel);
        if (targets == null) return SignalResult.PASS;
        ISignalReceiver signalReceiver = targets.get(targetName);
        if (signalReceiver == null) return SignalResult.PASS;
        return deliverSignal(signalChannel, pin, signalReceiver, signalValue, priority);
    }

    /** 在频道与事件引脚上向全部首跳目标投递一次事件（越级量 0）。 */
    default void emitSignal(String signalChannel, SignalPin<?> pin, @Nullable Object payload) {
        emitSignal(signalChannel, pin, payload, 0);
    }

    /** 在频道与事件引脚上向全部首跳目标投递一次事件，携带越级量。 */
    default void emitSignal(String signalChannel, SignalPin<?> pin, @Nullable Object payload, int priority) {
        if (signalChannel == null || signalChannel.isEmpty()) return;
        if (!validateEventEmit(signalChannel, pin, payload)) return;
        Map<String, ISignalReceiver> firstHop = getTargets().get(signalChannel);
        if (firstHop == null || firstHop.isEmpty()) return;
        int effectivePriority = Math.max(0, priority);
        EventDispatch session = EventDispatch.current();
        session.begin();
        try {
            for (ISignalReceiver target : firstHop.values()) {
                EventDispatch.dispatch(target, signalChannel, pin, this, payload, effectivePriority);
            }
        } finally {
            session.end();
        }
    }

    /** 沿首跳表中的 {@code targetName} 投递一次事件（越级量 0）。 */
    default void emitSignal(String signalChannel, SignalPin<?> pin, String targetName, @Nullable Object payload) {
        emitSignal(signalChannel, pin, targetName, payload, 0);
    }

    /** 沿首跳表中的 {@code targetName} 投递一次事件，携带越级量。 */
    default void emitSignal(String signalChannel, SignalPin<?> pin, String targetName,
                            @Nullable Object payload, int priority) {
        if (signalChannel == null || signalChannel.isEmpty() || targetName == null) return;
        if (!validateEventEmit(signalChannel, pin, payload)) return;
        Map<String, ISignalReceiver> firstHop = getTargets().get(signalChannel);
        if (firstHop == null) return;
        ISignalReceiver target = firstHop.get(targetName);
        if (target == null) return;
        emitSignal(signalChannel, pin, target, payload, priority);
    }

    /** 向已解析的接收者实例投递一次事件（越级量 0）。 */
    default void emitSignal(String signalChannel, SignalPin<?> pin, ISignalReceiver target, @Nullable Object payload) {
        emitSignal(signalChannel, pin, target, payload, 0);
    }

    /** 向已解析的接收者实例投递一次事件，携带越级量。 */
    default void emitSignal(String signalChannel, SignalPin<?> pin, ISignalReceiver target,
                            @Nullable Object payload, int priority) {
        if (signalChannel == null || signalChannel.isEmpty() || target == null) return;
        if (!validateEventEmit(signalChannel, pin, payload)) return;
        int effectivePriority = Math.max(0, priority);
        EventDispatch session = EventDispatch.current();
        session.begin();
        try {
            EventDispatch.dispatch(target, signalChannel, pin, this, payload, effectivePriority);
        } finally {
            session.end();
        }
    }

    private boolean validateEventEmit(String signalChannel, @Nullable SignalPin<?> pin, @Nullable Object payload) {
        if (pin != null && pin.lane() == SignalLane.EVENT && pin.acceptsValue(payload)) return true;
        MachineMax.LOGGER.error("事件车道投递被拒：发送者 {}，频道 {}，引脚 {}，负载 {}",
                this instanceof ISignalReceiver r ? r.getSignalAddress() : getClass().getSimpleName(),
                signalChannel, pin, payload);
        return false;
    }

    /** 校验引脚与值类型后写接收者输入槽，并同步触发接收者回调。 */
    private SignalResult deliverSignal(String signalChannel, @Nullable SignalPin<?> pin,
                                       @Nullable ISignalReceiver signalReceiver,
                                       @Nullable Object signalValue, int priority) {
        if (signalChannel == null || signalChannel.isEmpty() || signalReceiver == null) return SignalResult.PASS;
        if (pin == null || pin.lane() != SignalLane.VALUE || !pin.acceptsValue(signalValue)) {
            MachineMax.LOGGER.error("值车道信号发送被拒：发送者 {}，频道 {}，引脚 {}，值 {}",
                    this instanceof ISignalReceiver r ? r.getSignalAddress() : getClass().getSimpleName(),
                    signalChannel, pin, signalValue);
            return SignalResult.PASS;
        }
        int effectivePriority = signalValue == EmptySignal.INSTANCE ? 0 : Math.max(0, priority);
        Object normalized = signalValue instanceof Signal<?> sig && sig.priority != effectivePriority
                ? sig.withPriority(effectivePriority) : signalValue;
        SignalChannel channel = signalReceiver.getSignalChannel(signalChannel, pin);
        channel.put(this, normalized, effectivePriority);
        return signalReceiver.onSignalUpdated(signalChannel, pin, this);
    }

    /**
     * 获取此发送者所属的 SubPart。
     * 没有所属 SubPart 的发送者（如 {@link SubsystemController}）返回 null。
     */
    @Nullable
    default SubPart getSubPart() {
        return null;
    }

    /**
     * 设置信号传输目标（整 Part 作用域按名解析，主线程整体替换首跳表）。
     */
    default void setTargetFromNames() {
        SubPart owner = getSubPart();
        if (owner == null) return;
        Map<String, AbstractSubsystem> subSystems = new HashMap<>();
        Map<String, InteractBox> interactBoxes = new HashMap<>();
        Map<String, SignalPort> ports = new HashMap<>();
        for (SubPart subPart : owner.part.subParts.values()) {
            for (AbstractSubsystem subsystem : subPart.ownSubsystems()) {
                subSystems.put(subsystem.getName(), subsystem);
            }
            if (subPart.interactBoxes != null) interactBoxes.putAll(subPart.interactBoxes);
            subPart.connectors.forEach((name, connector) -> ports.put(name, connector.signalPort));
        }
        Map<String, Map<String, ISignalReceiver>> rebuilt = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : getTargetNames().entrySet()) {
            Map<String, ISignalReceiver> signalReceivers = new LinkedHashMap<>(2);
            if (entry.getKey().isEmpty()) continue;
            getReceiversFromNames(entry.getValue(), owner, subSystems, interactBoxes, ports)
                    .forEach(receiver -> signalReceivers.put(receiver.getSignalAddress(), receiver));
            rebuilt.put(entry.getKey(), signalReceivers);
        }
        getTargets().clear();
        getTargets().putAll(rebuilt);
    }

    default List<ISignalReceiver> getReceiversFromNames(
            List<String> targetNames,
            SubPart ownerPart,
            Map<String, AbstractSubsystem> subSystems,
            Map<String, InteractBox> interactBoxes,
            Map<String, SignalPort> ports) {
        List<ISignalReceiver> targets = new ArrayList<>();
        for (String targetName : targetNames) {
            if (targetName.equals("global")) {
                if (ownerPart.part.assembly != null)
                    targets.add(ownerPart.part.assembly.getSubsystemController());
            } else if (targetName.equals("local")) {
                targets.add(ownerPart.part);
            } else if (subSystems.containsKey(targetName)) {
                AbstractSubsystem subSystem = subSystems.get(targetName);
                if (subSystem != null) {
                    targets.add(subSystem);
                }
            } else if (interactBoxes.containsKey(targetName)) {
                MachineMax.LOGGER.error("目标 {} 是交互区，交互区只发不收（发送者 {}，所在 SubPart {}）",
                        targetName,
                        this instanceof AbstractSubsystem subsystem ? subsystem.getName() : getClass().getSimpleName(),
                        ownerPart.name);
            } else if (ports.containsKey(targetName)) {
                SignalPort signalPort = ports.get(targetName);
                targets.add(signalPort);
            } else MachineMax.LOGGER.error("未在部件内找到目标端口、子系统或交互区: {}（发送者 {}，所在 SubPart {}）",
                    targetName,
                    this instanceof AbstractSubsystem subsystem ? subsystem.getName() : getClass().getSimpleName(),
                    ownerPart.name);
        }
        return targets;
    }
}
