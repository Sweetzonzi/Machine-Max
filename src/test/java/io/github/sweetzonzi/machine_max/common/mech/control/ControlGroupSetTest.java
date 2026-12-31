package io.github.sweetzonzi.machine_max.common.mech.control;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.network.payload.ControlGroupSelectPayload;
import io.github.sweetzonzi.machine_max.network.payload.GuiActionPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ControlGroupSetTest {
    /** 资源加载线程用浮点引脚绑定亮度滑条，布尔电源引脚不能接收连续亮度。 */
    @Test
    void brightnessRequiresFloatPin() {
        var json = JsonParser.parseString("""
                {"type":"slider","label":"level","channel":"aux#brightness","targets":["local"],
                 "min":0,"max":1,"step":0.1,"value":0.37}
                """).getAsJsonObject();
        var slider = assertInstanceOf(GuiSliderAction.class,
                AbstractGuiAction.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow());
        assertEquals("aux", slider.channel);
        assertEquals("brightness", slider.pin);
        assertEquals(0.4f, slider.getValue());
        json.addProperty("channel", "aux#power");
        assertTrue(AbstractGuiAction.CODEC.parse(JsonOps.INSTANCE, json).isError());
    }

    /** 主线程契约：控制组索引包只切换当前子组，同一席位的设备目标值保持不变。 */
    @Test
    void selectionLeavesSeatActionsIntact() {
        var group = new ControlGroup("driver", ControlMode.INHERIT, List.of());
        var toggle = new GuiToggleAction("diff", "lock#diff_lock", List.of("front"));
        var slider = new GuiSliderAction("power", "aux#throttle", List.of("engine"), -2f, 4f, .5f, 0f);
        var seat = new ControlGroupSet(group, List.of(group), List.of(toggle, slider), -1);
        var buffer = Unpooled.buffer();
        try {
            for (int index : new int[]{0, -1}) {
                var selection = new ControlGroupSelectPayload(7, 3, index);
                ControlGroupSelectPayload.STREAM_CODEC.encode(buffer, selection);
                toggle.setActive(true);
                slider.setValue(1.4f);
                var decoded = ControlGroupSelectPayload.STREAM_CODEC.decode(buffer);
                assertEquals(selection, decoded);
                var selected = seat.withActiveIndex(decoded.activeIndex());
                assertNotEquals(seat.getActiveIndex(), selected.getActiveIndex());
                assertEquals(index, selected.getActiveIndex());
                assertSame(selected, selected.withActiveIndex(index));
                assertSame(selected, selected.withActiveIndex(1));
                seat = selected;
                assertTrue(((GuiToggleAction) seat.getGuiActions().getFirst()).isActive());
                assertEquals(1.5f, ((GuiSliderAction) seat.getGuiActions().getLast()).getValue());
            }
        } finally {
            buffer.release();
        }
    }

    /** 客户端主线程契约：各设备独立关联回执，接管快照可覆盖尚未确认的本地目标。 */
    @Test
    void delayedRepliesDoNotRevertLatestDeviceTarget() {
        var front = new GuiToggleAction("front", "lock#diff_lock", List.of("front"));
        var rear = new GuiToggleAction("rear", "lock#diff_lock", List.of("rear"));
        front.setActive(true);
        int first = front.beginRequest();
        front.setActive(false);
        int second = front.beginRequest();
        int other = rear.beginRequest();
        front.acceptTarget(first, 1f);
        assertFalse(front.isActive());
        rear.acceptTarget(other, 1f);
        assertTrue(rear.isActive());
        front.acceptTarget(second, 1f);
        assertTrue(front.isActive());
        int pending = front.beginRequest();
        front.acceptTarget(0, 0f);
        front.acceptTarget(pending, 1f);
        assertFalse(front.isActive());
        assertEquals(0, new GuiPulseAction("pulse", "one#detonate", List.of("global")).beginRequest());
    }

    /** 主线程接管时读取座位自己的开关与滑条目标，脉冲没有可恢复的输出。 */
    @Test
    void seatTargetsReflectHeldValues() {
        var toggle = new GuiToggleAction("front", "lock#diff_lock", List.of("front"));
        var slider = new GuiSliderAction("offset", "aux#throttle", List.of("engine"), -1f, 1f, .25f, -.5f);
        var pulse = new GuiPulseAction("pulse", "one#detonate", List.of("global"));
        assertEquals(0f, toggle.targetValue());
        assertEquals(-.5f, slider.targetValue());
        toggle.setActive(true);
        slider.setValue(.75f);
        assertEquals(1f, toggle.targetValue());
        assertEquals(.75f, slider.targetValue());
        assertEquals(0f, pulse.targetValue());
    }

    /** 主线程契约：量程下限锚定步进，滑条实际读数及开关目标值能通过网络往返。 */
    @Test
    void guiActionsTransportTargetsInDeviceUnits() {
        var slider = new GuiSliderAction("offset", "aux#throttle", List.of("engine"), -1.25f, 1f, .5f, 0f);
        assertEquals(-1.25f, slider.clampValue(-2f));
        assertEquals(1f, slider.clampValue(1f));
        assertEquals(.25f, slider.clampValue(.3f));
        slider.setValue(slider.clampValue(.3f));
        assertEquals(.25f, slider.getValue());
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var requested : List.of(
                    new GuiActionPayload(7, 3, 0, GuiActionType.TOGGLE, 1f, 128),
                    new GuiActionPayload(7, 3, 0, GuiActionType.TOGGLE, 0f, 129),
                    new GuiActionPayload(7, 3, 1, GuiActionType.SLIDER, slider.getValue(), 1),
                    new GuiActionPayload(7, 3, 2, GuiActionType.PULSE, 0f, 0))) {
                GuiActionPayload.STREAM_CODEC.encode(buffer, requested);
                assertEquals(requested, GuiActionPayload.STREAM_CODEC.decode(buffer));
            }
        } finally {
            buffer.release();
        }
    }

    @Test
    void instancesKeepPresetDefaultsWithoutSharingSeatState() {
        var binding = new ControlBinding("button", BindingAction.TOGGLE, "lights", "pin", List.of("local"));
        var group = new ControlGroup("driver", ControlMode.INHERIT, List.of(binding));
        var toggle = new GuiToggleAction("on", "lights", List.of("local"));
        toggle.setActive(true);
        var slider = new GuiSliderAction("power", "power", List.of("global"), 0, 1, 0, .5f);
        var preset = new ControlGroupSet(group, List.of(group), List.of(toggle, slider), 0);

        var first = preset.instantiate();
        var second = preset.instantiate();
        first.baseGroup.bindings.getFirst().flipToggleState();
        first.getActiveGroup().bindings.getFirst().flipToggleState();
        ((GuiToggleAction) first.getGuiActions().getFirst()).flip();
        ((GuiSliderAction) first.getGuiActions().getLast()).setValue(1);
        first.activate(-1);

        assertTrue(first.baseGroup.bindings.getFirst().getToggleState());
        for (var other : List.of(second, preset)) {
            assertEquals(0, other.getActiveIndex());
            assertFalse(other.baseGroup.bindings.getFirst().getToggleState());
            assertFalse(other.getActiveGroup().bindings.getFirst().getToggleState());
            assertTrue(((GuiToggleAction) other.getGuiActions().getFirst()).isActive());
            assertEquals(.5f, ((GuiSliderAction) other.getGuiActions().getLast()).getValue());
        }
    }
}
