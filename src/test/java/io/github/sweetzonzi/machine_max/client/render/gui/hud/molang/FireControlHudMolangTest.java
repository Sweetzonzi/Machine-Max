package io.github.sweetzonzi.machine_max.client.render.gui.hud.molang;

import cn.solarmoon.spark_core.molang.MolangContextRegistry;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.FireControlHudData.Frame;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.FireControlHudData.Point;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FireControlHudMolangTest {
    private static final HudViewSnapshot VIEW = new HudViewSnapshot(0, 0, 0, 0, 0, 0, 70, 1, 800, 400);
    private static final Frame FRAME = new Frame(new Point(0, 0), new Point(200, -100), new Point(400, 100),
            new Point(-200, -200), new Point(80, -20), new Point(0, 0), 980, 1.4, 1.2, 1.1);

    /**
     * 单测线程覆盖 tick 末绑定与绘制前重投影两个读点，验证页面与模型读取的视图和投影配对。
     */
    @Test void tickBindingsAndRenderQueriesUseMatchingViewAndProjection() {
        var element = new WeaponHudElement(null, HudMolangContextTest.element());
        element.publish(HudPartSnapshot.EMPTY, HudWeaponSnapshot.EMPTY, HudVehicleSnapshot.EMPTY, true, FRAME);
        assertEquals(1, query(element.getMolangContext(), "impact_valid"));
        assertEquals(0, query(element.getMolangContext(), "impact_on_screen"));
        assertEquals(0, query(element.getMolangContext(), "pipper_dx"));
        element.publishView(VIEW, FRAME);
        element.publish(HudPartSnapshot.EMPTY, HudWeaponSnapshot.EMPTY, HudVehicleSnapshot.EMPTY, true, FRAME);
        assertEquals(1, query(element.getMolangContext(), "pipper_on_screen"));
        assertEquals(-.25, query(element.getMolangContext(), "pipper_dx"));

        var next = new Frame(null, null, null, new Point(80, -60), null, new Point(0, 0), 980, 1.4, 1.2, 1.1);
        element.publishView(new HudViewSnapshot(0, 0, 0, 0, 0, 0, 20, 4, 400, 300), next);
        var context = element.getMolangContext();
        assertEquals(.2, query(context, "pipper_dx"));
        assertEquals(-.2, query(context, "pipper_dy"));
        assertEquals(1, query(context, "impact_valid"));
        assertEquals(0, query(context, "impact_on_screen"));
        assertEquals(980, query(context, "impact_distance"));
    }

    /**
     * 单测线程通过表达式编译器读取全部火控查询，覆盖屏幕中心和边界。
     */
    @Test void exposesNormalizedPositionsAndIndependentTiming() {
        var element = new WeaponHudElement(null, HudMolangContextTest.element());
        element.publishView(VIEW, FRAME);
        var context = element.getMolangContext();
        for (String name : new String[]{"impact_valid", "impact_on_screen", "lead_valid", "lead_target_on_screen",
                "lead_on_screen", "pipper_on_screen", "solution_valid", "solution_on_screen"}) {
            assertEquals(1, query(context, name), name);
        }
        assertEquals(980, query(context, "impact_distance"));
        assertEquals(1.4, query(context, "impact_time"));
        assertEquals(1.2, query(context, "lead_time"));
        assertEquals(1.1, query(context, "solution_time"));
        assertEquals(0, query(context, "impact_dx"));
        assertEquals(0, query(context, "impact_dy"));
        assertEquals(.25, query(context, "lead_projectile_dx"));
        assertEquals(-.25, query(context, "lead_projectile_dy"));
        assertEquals(.5, query(context, "lead_target_dx"));
        assertEquals(.25, query(context, "lead_target_dy"));
        assertEquals(-.25, query(context, "pipper_dx"));
        assertEquals(-.5, query(context, "pipper_dy"));
        assertEquals(.1, query(context, "solution_dx"));
        assertEquals(-.05, query(context, "solution_dy"));
    }

    /**
     * 单测线程模拟同组两个控制器与动画帧固定，确保无权页面和空快照拿不到预测值。
     */
    @Test void emptyViewAndOtherControllersCannotBorrowThePinnedFrame() {
        var first = new WeaponHudElement(null, HudMolangContextTest.element());
        var other = new WeaponHudElement(null, HudMolangContextTest.element());
        first.publish(HudPartSnapshot.EMPTY, HudWeaponSnapshot.EMPTY, true);
        other.publish(HudPartSnapshot.EMPTY, HudWeaponSnapshot.EMPTY, true);
        first.publishView(VIEW, FRAME);
        other.publishView(VIEW);
        try (var ignored = first.pinFrame()) {
            first.publishView(VIEW, Frame.EMPTY);
            assertEquals(1, query(first.getMolangContext(), "impact_valid"));
            assertEquals(0, query(other.getMolangContext(), "impact_valid"));
        }
        var context = first.getMolangContext();
        for (String name : new String[]{"impact_valid", "lead_valid", "solution_valid", "impact_on_screen",
                "lead_target_on_screen", "lead_on_screen", "pipper_on_screen", "solution_on_screen",
                "impact_dx", "lead_projectile_dy", "lead_target_dx", "pipper_dy", "solution_dx"}) {
            assertEquals(0, query(context, name), name);
        }
        for (String name : new String[]{"impact_distance", "impact_time", "lead_time", "solution_time"}) {
            assertEquals(-1, query(context, name), name);
        }
    }

    /**
     * 单测线程验证武器命名空间中的数值表达式。
     *
     * @param context 元素当前求值上下文
     * @param name 不含命名空间的火控查询名
     * @return 编译后的表达式在该帧读取的数值
     */
    private static double query(HudMolangContext context, String name) {
        return MolangContextRegistry.compile("weapon." + name, context).evaluate(context);
    }
}
