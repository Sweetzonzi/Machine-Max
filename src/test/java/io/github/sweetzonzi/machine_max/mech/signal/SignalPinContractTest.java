package io.github.sweetzonzi.machine_max.mech.signal;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.control.AbstractGuiAction;
import io.github.sweetzonzi.machine_max.common.mech.control.BindingAction;
import io.github.sweetzonzi.machine_max.common.mech.control.ControlBinding;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiPulseAction;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiSliderAction;
import io.github.sweetzonzi.machine_max.common.mech.control.GuiToggleAction;
import io.github.sweetzonzi.machine_max.common.mech.signal.EmptySignal;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalBus;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalReceiver;
import io.github.sweetzonzi.machine_max.common.mech.signal.ISignalSender;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalChannel;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPin;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalResult;
import io.github.sweetzonzi.machine_max.common.mech.signal.SignalSlotKey;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link SignalPin} 与 {@link SignalSlotKey} 单轨核心契约测试（T01–T03）：
 * <ul>
 *   <li>T01：同频道多值引脚互不覆写、逐引脚释放与 {@code clearChannelOutputs} 整频清理、裸值优先级隔离；</li>
 *   <li>T02：发送边界车道守卫与值类型守卫（错车道/错类型/非空 Void 负载一律静默拒绝且不污染槽位）；</li>
 *   <li>T03：{@link ControlBinding} 与 {@link AbstractGuiAction} 的 {@code pin} 编解码往返及内置引脚表完备性。</li>
 * </ul>
 */
class SignalPinContractTest {

    private static final class PinEndpoint implements ISignalReceiver {
        private final String address;
        private final List<String> accepted;
        private final List<SignalPin<?>> pins;
        final ConcurrentMap<SignalSlotKey, SignalChannel> channels = new ConcurrentHashMap<>();
        final List<SignalSlotKey> updatedSlots = new ArrayList<>();
        final List<SignalSlotKey> eventSlots = new ArrayList<>();
        final List<Integer> eventPriorities = new ArrayList<>();

        private PinEndpoint(String address, List<String> accepted, List<SignalPin<?>> pins) {
            this.address = address;
            this.accepted = accepted;
            this.pins = pins;
        }

        @Override
        public String getSignalAddress() {
            return address;
        }

        @Override
        public ConcurrentMap<SignalSlotKey, SignalChannel> getSignalInputChannels() {
            return channels;
        }

        @Override
        public List<String> getAcceptedChannels() {
            return accepted;
        }

        @Override
        public List<SignalPin<?>> getSignalPins() {
            return pins;
        }

        @Override
        public SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
            updatedSlots.add(pin.slotKey(channelName));
            return SignalResult.CONSUME;
        }

        @Override
        public void onSignalEvent(String channelName, SignalPin<?> pin, ISignalSender sender,
                                  @Nullable Object payload, int priority) {
            eventSlots.add(pin.slotKey(channelName));
            eventPriorities.add(priority);
        }
    }

    private static final class TestBus implements ISignalBus {
        private final String address;
        private final Set<ISignalReceiver> subscribers = new LinkedHashSet<>();
        private final ConcurrentMap<SignalSlotKey, SignalChannel> channels = new ConcurrentHashMap<>();

        private TestBus(String address) {
            this.address = address;
        }

        @Override
        public Set<ISignalReceiver> getAllSubscribers() {
            return subscribers;
        }

        @Override
        public void subscribe(ISignalReceiver subscriber) {
            subscribers.add(subscriber);
        }

        @Override
        public void unsubscribe(ISignalReceiver subscriber) {
            subscribers.remove(subscriber);
        }

        @Override
        public ConcurrentMap<SignalSlotKey, SignalChannel> getSignalInputChannels() {
            return channels;
        }

        @Override
        public String getSignalAddress() {
            return address;
        }

        @Override
        public SignalResult onSignalUpdated(String channelName, SignalPin<?> pin, ISignalSender sender) {
            SignalChannel slot = getSignalInputChannels().get(pin.slotKey(channelName));
            if (slot != null && slot.containsKey(sender)) {
                broadcast(channelName, pin, slot.get(sender), sender, slot.priorityOf(sender));
            }
            return SignalResult.PASS;
        }
    }

    private static final class TestSender implements ISignalSender {
        private final Map<String, List<String>> targetNames = new LinkedHashMap<>();
        private final Map<String, Map<String, ISignalReceiver>> targets = new LinkedHashMap<>();

        void target(String channel, ISignalReceiver... receivers) {
            Map<String, ISignalReceiver> hop = new LinkedHashMap<>();
            for (ISignalReceiver receiver : receivers) {
                hop.put(receiver.getSignalAddress(), receiver);
            }
            targets.put(channel, hop);
        }

        @Override
        public Map<String, List<String>> getTargetNames() {
            return targetNames;
        }

        @Override
        public Map<String, Map<String, ISignalReceiver>> getTargets() {
            return targets;
        }
    }

    @Test
    void sameChannelDifferentValuePinsDoNotOverwriteAndClearPrecisely() {
        TestSender sender = new TestSender();
        TestBus bus = new TestBus("global");
        PinEndpoint dual = new PinEndpoint("dual", List.of("shared", "other"),
                List.of(SignalPins.ARMED, SignalPins.POWER));
        bus.subscribe(dual);
        sender.target("shared", bus);
        sender.target("other", bus);

        sender.sendSignalToAllTargets("shared", SignalPins.ARMED, Boolean.TRUE, 2);
        sender.sendSignalToAllTargets("shared", SignalPins.POWER, Boolean.FALSE, 5);
        sender.sendSignalToAllTargets("other", SignalPins.POWER, Boolean.TRUE, 1);

        SignalChannel armedSlot = dual.getSignalInputChannels().get(SignalPins.ARMED.slotKey("shared"));
        SignalChannel powerSlot = dual.getSignalInputChannels().get(SignalPins.POWER.slotKey("shared"));
        SignalChannel otherSlot = dual.getSignalInputChannels().get(SignalPins.POWER.slotKey("other"));

        assertEquals(Boolean.TRUE, armedSlot.get(sender), "同频道 ARMED 引脚独立写入");
        assertEquals(2, armedSlot.priorityOf(sender), "裸值 ARMED 保留发送越级量");
        assertEquals(Boolean.FALSE, powerSlot.get(sender), "同频道 POWER 引脚不被 ARMED 覆写");
        assertEquals(5, powerSlot.priorityOf(sender), "裸值 POWER 独立保留发送越级量");
        assertEquals(Boolean.TRUE, otherSlot.get(sender));

        // 只释放 ARMED：POWER 及其优先级原样保留
        sender.sendSignalToAllTargets("shared", SignalPins.ARMED, EmptySignal.INSTANCE);
        assertSame(EmptySignal.INSTANCE, armedSlot.get(sender));
        assertEquals(0, armedSlot.priorityOf(sender));
        assertEquals(Boolean.FALSE, powerSlot.get(sender), "释放一个引脚不得影响同频道另一引脚");
        assertEquals(5, powerSlot.priorityOf(sender));

        // 重新写入 ARMED 后对 shared 调 clearChannelOutputs：该频道下双引脚同时归空，other 频道不受影响
        sender.sendSignalToAllTargets("shared", SignalPins.ARMED, Boolean.FALSE, 3);
        sender.clearChannelOutputs("shared");

        assertSame(EmptySignal.INSTANCE, armedSlot.get(sender), "clearChannelOutputs 释放同频道全部已写引脚");
        assertSame(EmptySignal.INSTANCE, powerSlot.get(sender), "clearChannelOutputs 释放同频道全部已写引脚");
        assertEquals(0, armedSlot.priorityOf(sender));
        assertEquals(0, powerSlot.priorityOf(sender));
        assertEquals(Boolean.TRUE, otherSlot.get(sender), "其他频道不得受 clearChannelOutputs 影响");
        assertEquals(1, otherSlot.priorityOf(sender));
    }

    @Test
    void sendBoundaryRejectsLaneMismatchAndWrongValueType() {
        TestSender sender = new TestSender();
        PinEndpoint target = new PinEndpoint("target", List.of("ch"),
                List.of(SignalPins.ARMED, SignalPins.DETONATE, SignalPins.AMMO_SELECT));

        // 对 EVENT 引脚调用值车道发送
        assertEquals(SignalResult.PASS,
                sender.sendSignalToTarget("ch", SignalPins.DETONATE, target, Boolean.TRUE));
        // 对 VALUE 引脚调用事件车道发送
        sender.emitSignal("ch", SignalPins.ARMED, target, Boolean.TRUE);
        // VALUE 引脚传入错误类型（Float 传入 Boolean 引脚）
        assertEquals(SignalResult.PASS,
                sender.sendSignalToTarget("ch", SignalPins.ARMED, target, 1.0f));
        // Void EVENT 引脚传入非空负载
        sender.emitSignal("ch", SignalPins.DETONATE, target, "unexpected_payload");
        // 带类型 EVENT 引脚传入错误负载类型
        sender.emitSignal("ch", SignalPins.AMMO_SELECT, target, "not_a_key_mapping");

        assertTrue(target.channels.isEmpty(), "被守卫拒绝的调用不得创建或污染任何输入槽");
        assertTrue(target.updatedSlots.isEmpty(), "被守卫拒绝的调用不得触发 onSignalUpdated");
        assertTrue(target.eventSlots.isEmpty(), "被守卫拒绝的调用不得触发 onSignalEvent");
    }

    @Test
    void controlBindingAndGuiActionPinCodecRoundTrip() {
        // ControlBinding: 带 pin 与缺省省略 pin
        ControlBinding withPin = new ControlBinding("key.b", BindingAction.TOGGLE, "warhead_ignite",
                "armed", List.of("global"));
        withPin.setToggleState(true);

        var bindingJson = ControlBinding.CODEC.encodeStart(JsonOps.INSTANCE, withPin).getOrThrow();
        ControlBinding decodedJson = ControlBinding.CODEC.parse(JsonOps.INSTANCE, bindingJson).getOrThrow();
        assertEquals("armed", decodedJson.pin);
        assertEquals("warhead_ignite", decodedJson.channel);
        assertEquals(BindingAction.TOGGLE, decodedJson.action);

        ControlBinding legacyJson = ControlBinding.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"trigger\":\"key.l\",\"action\":\"toggle\",\"channel\":\"lights\"}")).getOrThrow();
        assertEquals("", legacyJson.pin, "旧 JSON 省略 pin 时默认空串");

        ByteBuf buf = Unpooled.buffer();
        try {
            ControlBinding.STREAM_CODEC.encode(buf, withPin);
            ControlBinding decodedNet = ControlBinding.STREAM_CODEC.decode(buf);
            assertEquals("armed", decodedNet.pin);
            assertTrue(decodedNet.getToggleState());

            // AbstractGuiAction 三子类：Toggle / Pulse / Slider
            GuiToggleAction toggle = new GuiToggleAction("Safety", "warhead_ignite", "armed", List.of("global"));
            toggle.setActive(true);
            GuiPulseAction pulse = new GuiPulseAction("Detonate", "warhead_ignite", "detonate", List.of("global"));
            GuiSliderAction slider = new GuiSliderAction("Power", "aux", "throttle", List.of("global"), 0f, 1f, 0.1f, 0.6f);

            for (AbstractGuiAction original : List.of(toggle, pulse, slider)) {
                var encoded = AbstractGuiAction.CODEC.encodeStart(JsonOps.INSTANCE, original).getOrThrow();
                AbstractGuiAction fromJson = AbstractGuiAction.CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow();
                assertEquals(original.pin, fromJson.pin, "JSON 往返应保留 pin: " + original.type());
                assertEquals(original.channel, fromJson.channel);

                buf.clear();
                AbstractGuiAction.STREAM_CODEC.encode(buf, original);
                AbstractGuiAction fromNet = AbstractGuiAction.STREAM_CODEC.decode(buf);
                assertEquals(original.pin, fromNet.pin, "网络 STREAM_CODEC 往返应保留 pin: " + original.type());
                assertEquals(original.type(), fromNet.type());
            }

            AbstractGuiAction legacyPulse = AbstractGuiAction.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"type\":\"pulse\",\"label\":\"Old\",\"channel\":\"ch\"}")).getOrThrow();
            assertInstanceOf(GuiPulseAction.class, legacyPulse);
            assertEquals("", legacyPulse.pin, "旧 GUI 动作 JSON 省略 pin 时默认空串");
        } finally {
            buf.release();
        }
    }

    @Test
    void channelSuffixAndPinHaveOneMeaning() {
        var key = ControlBinding.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"trigger":"key.l","action":"toggle","channel":"car#diff_lock"}
                """)).getOrThrow();
        assertEquals("car", key.channel);
        assertEquals("diff_lock", key.pin);
        var gui = AbstractGuiAction.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"type":"slider","label":"Power","channel":"jet#throttle","min":0,"max":1}
                """)).getOrThrow().instantiate();
        assertEquals("jet", gui.channel);
        assertEquals("throttle", gui.pin);
        assertTrue(AbstractGuiAction.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"type":"toggle","label":"Lock","channel":"car#diff_lock","pin":""}
                """)).error().isPresent());
        for (String bad : List.of("x#", "#diff_lock", "x#x#power", "x#unknown", "x#ignite", "x#power\",\"pin\":\"", "x#power\",\"pin\":\"power")) {
            var data = JsonParser.parseString("{\"trigger\":\"k\",\"action\":\"hold\",\"channel\":\"" + bad + "\"}");
            assertTrue(ControlBinding.CODEC.parse(JsonOps.INSTANCE, data).error().isPresent(), bad);
        }
    }

    /** 资源加载线程校验内容包可引用的完整引脚标识和玩家绑定能力。 */
    @Test
    void builtInSignalPinRegistryIsCompleteAndConsistent() {
        assertSame(SignalPins.ARMED, SignalPins.byId("armed"));
        assertSame(SignalPins.DETONATE, SignalPins.byId("detonate"));
        assertSame(SignalPins.IGNITE, SignalPins.byId("ignite"));
        assertSame(SignalPins.HAND_BRAKE, SignalPins.byId("hand_brake"));
        assertSame(SignalPins.TOGGLE_HAND_BRAKE, SignalPins.byId("toggle_hand_brake"));
        assertSame(SignalPins.AMMO_SELECT, SignalPins.byId("ammo_select"));
        assertNull(SignalPins.byId(null));
        assertNull(SignalPins.byId(""));
        assertNull(SignalPins.byId("no_such_pin"));
        assertTrue(SignalPins.ARMED.playerControllable());
        assertTrue(SignalPins.DETONATE.playerControllable());
        assertFalse(SignalPins.STORAGE.playerControllable());
        assertFalse(SignalPins.ANIM_EVENT.playerControllable());
        assertTrue(SignalPins.IGNITE.playerControllable());
        assertSame(SignalPins.DRIVE_HOLD, SignalPins.byId("drive_hold"));
        assertSame(SignalPins.STEERING_HOLD, SignalPins.byId("steering_hold"));
        assertSame(SignalPins.BRIGHTNESS, SignalPins.byId("brightness"));
        assertTrue(SignalPins.BRIGHTNESS.playerControllable());
        assertTrue(SignalPins.BRIGHTNESS.acceptsValue(.5f));
        assertFalse(SignalPins.BRIGHTNESS.acceptsValue(true));
        assertEquals(Set.of("storage", "anim_event", "armed", "detonate", "move", "clutch", "hand_brake",
                "toggle_hand_brake", "shift_up", "shift_down", "toggle_engine", "throttle", "ignite",
                "wheel_control", "track_control", "diff_lock", "aim_fire", "ammo_select", "target_rotation",
                "fire_command", "tracking_target", "power", "brightness", "drive_hold", "steering_hold"),
                SignalPins.all().keySet());
    }
}
