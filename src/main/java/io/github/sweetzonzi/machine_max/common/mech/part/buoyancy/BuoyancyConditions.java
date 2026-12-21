package io.github.sweetzonzi.machine_max.common.mech.part.buoyancy;

import cn.solarmoon.spark_core.molang.MolangContextRegistry;
import cn.solarmoon.spark_core.molang.runtime.MolangExpression;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.molang.MechMolangContext;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;

/** 每个刚体独立编译浮箱条件。服务端物理和客户端水面表现各自持有求值上下文。 */
public final class BuoyancyConditions {
    private final SubPart owner;
    public final BuoyancyGeometry geometry;
    private final MechMolangContext context;
    private final MolangExpression[] conditions;
    private final boolean[] logged;
    public final boolean[] enabled;

    /**
     * 在刚体构造或客户端首次取样时编译动态条件，常开浮箱无需创建表达式。
     * @param owner 持有该组浮箱的子零件
     */
    public BuoyancyConditions(SubPart owner) {
        this.owner = owner;
        geometry = owner.attr.getBuoyancyGeometry();
        int size = geometry.boxes.size();
        enabled = new boolean[size];
        logged = new boolean[size];
        conditions = new MolangExpression[size];
        MechMolangContext evaluator = null;
        for (int i = 0; i < size; i++) {
            var box = geometry.boxes.get(i);
            String source = box.attr().condition().trim();
            if (source.isEmpty() || source.equalsIgnoreCase("true")) {
                enabled[i] = true;
            } else {
                try {
                    if (evaluator == null) evaluator = new MechMolangContext(owner.part);
                    conditions[i] = MolangContextRegistry.compile(source, evaluator);
                } catch (Exception ex) {
                    logCondition(i, ex);
                }
            }
        }
        context = evaluator;
    }

    /**
     * 在持有者线程按浮箱记录首次求值错误。
     * @param i 几何列表中的浮箱索引
     * @param ex 编译或执行异常
     */
    private void logCondition(int i, Exception ex) {
        if (logged[i]) return;
        logged[i] = true;
        var box = geometry.boxes.get(i);
        MachineMax.LOGGER.error("浮力盒 {} / {} / {} 条件 {} 执行失败，关闭该盒。{}",
                owner.part.name, owner.name, box.name(), box.attr().condition(), ex.getMessage());
    }

    /**
     * 在持有者线程刷新开关。常开盒只读取构造时写入的标志。
     * @return 是否至少有一个浮箱启用
     */
    public boolean update() {
        boolean any = false;
        for (int i = 0; i < enabled.length; i++) {
            if (conditions[i] != null) {
                try {
                    context.reset(owner.part, 0);
                    double result = conditions[i].evaluate(context);
                    enabled[i] = Double.isFinite(result) && result > 0;
                } catch (Exception ex) {
                    enabled[i] = false;
                    logCondition(i, ex);
                }
            }
            any |= enabled[i];
        }
        return any;
    }
}
