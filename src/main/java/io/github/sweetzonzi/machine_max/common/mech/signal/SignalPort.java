package io.github.sweetzonzi.machine_max.common.mech.signal;

import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import lombok.Getter;
import org.jetbrains.annotations.Nullable;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 用于在部件之间转发子系统信号；仅按对侧端口规则转译频道名，引脚原样透传。
 */
@Getter
public class SignalPort implements ISignalReceiver, ISignalSender {
    public final String name;
    public final AbstractConnector owner;
    public final Map<String, List<String>> targetNames;
    public final Map<String, String> signalTranslation;
    public final Map<String, Map<String, ISignalReceiver>> targets = new LinkedHashMap<>();
    public ConcurrentMap<SignalSlotKey, SignalChannel> signalInputChannels = new ConcurrentHashMap<>();

    public SignalPort(AbstractConnector owner, Map<String, List<String>> signalTargets, Map<String, String> signalTranslation) {
        this.name = owner.name;
        this.owner = owner;
        this.targetNames = new LinkedHashMap<>(signalTargets);
        this.signalTranslation = new LinkedHashMap<>(signalTranslation);
    }

    @Override
    public String getSignalAddress() {
        return name;
    }

    @Override
    public boolean acceptsPin(SignalPin<?> pin) {
        return pin != null;
    }

    @Nullable
    public SignalPort getAttachedPort() {
        AbstractConnector attached = owner.attachedConnector;
        return attached == null ? null : attached.signalPort;
    }

    /**
     * 值车道到达端口：对侧转译频道名、原样透传 {@code pin}，只在实际发生值或越级量变更时通知对侧接收者。
     */
    @Override
    public SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
        SignalResult result = SignalResult.PASS;
        SignalPort attachedPort = getAttachedPort();
        if (attachedPort == null) return result;

        String targetChannelName = attachedPort.translateChannel(channelName);
        Map<String, ISignalReceiver> targetReceivers = attachedPort.getTargets().get(targetChannelName);
        if (targetReceivers == null || targetReceivers.isEmpty()) return result;

        SignalChannel currentChannels = signalInputChannels.get(pin.slotKey(channelName));
        if (currentChannels == null) return result;

        for (ISignalReceiver signalReceiver : targetReceivers.values()) {
            boolean accepts = (signalReceiver.acceptAllRoutingInput()
                    || signalReceiver.getAcceptedChannels().contains(targetChannelName))
                    && signalReceiver.acceptsPin(pin);
            if (!accepts) continue;

            SignalChannel receiverChannels = signalReceiver.getSignalChannel(targetChannelName, pin);
            List<ISignalSender> changedSenders = null;
            for (Map.Entry<ISignalSender, Object> entry : currentChannels.entrySet()) {
                ISignalSender originalSender = entry.getKey();
                Object signalValue = entry.getValue();
                int incomingPriority = currentChannels.priorityOf(originalSender);

                Object existingValue = receiverChannels.get(originalSender);
                int existingPriority = receiverChannels.priorityOf(originalSender);
                if (!Objects.equals(signalValue, existingValue) || incomingPriority != existingPriority) {
                    receiverChannels.put(originalSender, signalValue, incomingPriority);
                    if (changedSenders == null) changedSenders = new ArrayList<>(1);
                    changedSenders.add(originalSender);
                }
            }

            if (changedSenders != null) {
                for (ISignalSender changedSender : changedSenders) {
                    SignalResult tmp = signalReceiver.onSignalUpdated(targetChannelName, pin, changedSender);
                    if (result == SignalResult.PASS && (tmp == SignalResult.CONSUME || tmp == SignalResult.FAIL)) {
                        result = tmp;
                    }
                }
            }
        }
        return result;
    }

    /**
     * 事件到达端口：按对侧转译表求到达频道、原样透传 {@code pin} 与越级量，
     * 按频道与引脚接受条件过滤后交给 {@link EventDispatch#dispatch} 继续推进。
     */
    @Override
    public void onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender,
                              @Nullable Object payload, int priority) {
        SignalPort other = getAttachedPort();
        if (other == null) return;
        String targetChannelName = other.translateChannel(channelName);
        Map<String, ISignalReceiver> targetReceivers = other.getTargets().get(targetChannelName);
        if (targetReceivers == null) return;
        for (ISignalReceiver signalReceiver : targetReceivers.values()) {
            boolean accepts = (signalReceiver.acceptAllRoutingInput()
                    || signalReceiver.getAcceptedChannels().contains(targetChannelName))
                    && signalReceiver.acceptsPin(pin);
            if (!accepts) continue;
            EventDispatch.dispatch(signalReceiver, targetChannelName, pin, sender, payload, priority);
        }
    }

    @Override
    public SubPart getSubPart() {
        return owner.getSubPart();
    }

    public void addTranslation(String originalChannel, String translatedChannel) {
        signalTranslation.put(originalChannel, translatedChannel);
    }

    public void removeTranslation(String originalChannel) {
        signalTranslation.remove(originalChannel);
    }

    public String translateChannel(String originalChannel) {
        return signalTranslation.getOrDefault(originalChannel, originalChannel);
    }

    @Override
    public boolean acceptAllRoutingInput() {
        return true;
    }
}
