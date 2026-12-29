package io.github.sweetzonzi.machine_max.common.mech.control;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ControlGroupSetTest {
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
