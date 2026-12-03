package io.github.sweetzonzi.machine_max.common.menu;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ItemStorageSubsystemMenuTest {
    @Test
    void capacityUsesContentDimensionsWithoutRestrictingWidthToNine() {
        assertEquals(3, ItemStorageSubsystemMenu.checkedCapacity(1, 3));
        assertEquals(143, ItemStorageSubsystemMenu.checkedCapacity(11, 13));
    }

    @Test
    void allSlotsIncludingThePlayerMustFitTheVanillaSlotNumber() {
        int maxCargo = Short.MAX_VALUE - 35;
        assertEquals(maxCargo, ItemStorageSubsystemMenu.checkedCapacity(1, maxCargo));
        assertThrows(IllegalArgumentException.class, () -> ItemStorageSubsystemMenu.checkedCapacity(1, maxCargo + 1));
        assertThrows(IllegalArgumentException.class, () -> ItemStorageSubsystemMenu.checkedCapacity(0, 2));
        assertThrows(IllegalArgumentException.class, () -> ItemStorageSubsystemMenu.checkedCapacity(Integer.MAX_VALUE, Integer.MAX_VALUE));
    }
}
