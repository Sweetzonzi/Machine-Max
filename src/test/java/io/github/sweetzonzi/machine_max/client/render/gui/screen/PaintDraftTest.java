package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu.Edit;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** 在不启动客户端的条件下验证按实例试涂、整车联动和并发冲突。 */
class PaintDraftTest {
    private static final String SAND = "paint.test.sand", RED = "paint.test.red", OTHER = "paint.other.red";
    private final UUID hull = UUID.randomUUID(), left = UUID.randomUUID(), right = UUID.randomUUID();
    private final PaintDraft draft = new PaintDraft();

    /**
     * 测试线程为每个用例准备一件车体、两个同型件和一个固定贴图件。
     * 两个命名空间中的红色使用不同的完整键，用于核对联动范围。
     */
    PaintDraftTest() {
        draft.add(hull, new LinkedHashSet<>(List.of(RED, SAND)), RED);
        draft.add(left, new LinkedHashSet<>(List.of(SAND, OTHER)), SAND);
        draft.add(right, new LinkedHashSet<>(List.of(SAND, OTHER)), OTHER);
        draft.add(UUID.randomUUID(), Set.of("default"), "default");
    }

    /**
     * 测试线程模拟打开混色载具，核对初始范围、按覆盖数排列的选项和空草稿。
     */
    @Test void startsOnWholeVehicleWithoutFlatteningMixedPaint() {
        assertNull(draft.selected());
        assertNull(draft.current());
        assertEquals(0, draft.count());
        assertEquals(List.of(SAND, OTHER, RED), draft.choices());
        assertEquals(3, draft.coverage(SAND));
        assertEquals(2, draft.coverage(OTHER));
        assertEquals(1, draft.coverage(RED));
    }

    /**
     * 测试线程在整车和单件范围间切换，核对试色只影响支持该键的部件。
     */
    @Test void partialCoveragePreservesOtherInstancesAndSelectionDoesNotPaint() {
        draft.choose(SAND);
        assertEquals(2, draft.count());
        draft.select(left);
        draft.choose(OTHER);
        draft.select(null);
        draft.choose(RED);
        assertEquals(OTHER, draft.preview(left));
        assertEquals(SAND, draft.preview(right));
        assertEquals(RED, draft.preview(hull));
        assertEquals(Set.of(new Edit(right, OTHER, SAND), new Edit(left, SAND, OTHER)), Set.copyOf(draft.changes()));
        draft.compare(true);
        assertEquals(SAND, draft.preview(left));
        assertEquals(OTHER, draft.preview(right));
        draft.compare(false);
        assertEquals(OTHER, draft.preview(left));
        draft.discard();
        assertEquals(0, draft.count());
        assertEquals(OTHER, draft.preview(right));
    }

    /**
     * 测试线程重置整车，核对每件按自己的声明首项恢复默认。
     */
    @Test void resetUsesEachVariantsOwnFirstKey() {
        draft.choose(OTHER);
        draft.select(hull);
        assertEquals(List.of(RED, SAND), draft.choices());
        draft.choose(SAND);
        draft.choose(null);
        assertEquals(RED, draft.preview(hull));
        assertEquals(OTHER, draft.preview(left));
        draft.select(null);
        draft.choose(null);
        assertEquals(List.of(new Edit(right, OTHER, SAND)), draft.changes());
    }

    /**
     * 测试线程模拟另一位玩家修改实车，核对未达目标的部件保留提交基准，已达目标的部件退出变化集。
     */
    @Test void simultaneousPaintKeepsOriginalBaseAndRemovesConvergedChanges() {
        String third = "paint.test.third";
        UUID door = UUID.randomUUID();
        draft.add(door, new LinkedHashSet<>(List.of(RED, SAND, third)), RED);
        draft.select(door);
        draft.choose(SAND);
        assertTrue(draft.sync(door, third));
        assertEquals(List.of(new Edit(door, RED, SAND)), draft.changes());
        assertTrue(draft.sync(door, SAND));
        assertEquals(0, draft.count());
    }
}
