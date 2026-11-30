package io.github.sweetzonzi.machine_max.common.mech.subsystem;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.molang.MolangContextRegistry;
import cn.solarmoon.spark_core.molang.SparkMolangContext;
import io.github.sweetzonzi.machine_max.common.mech.molang.MechMolangContext;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 子系统读数绑定 {@code local.subsystem_value} / {@code local.has_subsystem_value} 的表达式契约。
 *
 * <p>覆盖：两个绑定能在 {@link MechMolangContext} 上编译，参数是「实例名 + 字段名」两个字符串；
 * 没有宿主时一律给 {@code 0.0}；返回值参与算术与三元条件。字段的有效性、合法零、非有限值与
 * 缺样本语义由 {@code AbstractSubsystem#getPresentationValue} 承担，那部分契约在真实零件上
 * 运行，由 {@code CarControlFeedbackGameTest} 覆盖——{@code AbstractSubsystem} 的静态初始化
 * 依赖原版注册表，纯 JUnit 环境无法构造它。</p>
 */
class PresentationValueTest {

    @Test
    void bothBindingsCompileAndDefaultToZeroWithoutAHost() {
        MechMolangContext context = new MechMolangContext((IAnimatable<AbstractPart<?>>) null);
        assertEquals(0.0, number("local.subsystem_value('subsystem.machine_max.car_controller', 'steering')", context));
        assertEquals(0.0, number("local.has_subsystem_value('subsystem.machine_max.car_controller', 'steering')", context));
        assertEquals(0.0, number("local.subsystem_value('subsystem.machine_max.engine', 'angular_speed_rad_s')", context));
    }

    @Test
    void readingsParticipateInArithmeticAndTernaryConditions() {
        MechMolangContext context = new MechMolangContext((IAnimatable<AbstractPart<?>>) null);
        // 实参用单引号：双引号实参会让整条表达式静默求值为 0（Spark-Core 编译器的既有行为）。
        assertEquals(7.0, number("local.subsystem_value('subsystem.machine_max.engine', 'angular_speed_rad_s') + 7.0", context));
        assertEquals(0.0, number("local.has_subsystem_value('subsystem.machine_max.car_controller', 'steering') ? 1.0 : 0.0", context));
        assertEquals(225.0, number("local.subsystem_value('subsystem.machine_max.car_controller', 'steering') * 225 + 225", context));
    }

    private static double number(String expression, SparkMolangContext<?> context) {
        return MolangContextRegistry.compile(expression, context).evaluate(context);
    }
}
