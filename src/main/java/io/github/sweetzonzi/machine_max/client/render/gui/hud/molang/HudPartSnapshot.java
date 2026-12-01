package io.github.sweetzonzi.machine_max.client.render.gui.hud.molang;

import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AbstractConnector;

import java.util.HashMap;
import java.util.Map;

/** local/global 查询的不可变发布值，数组坐标以字段名加轴号存储。 */
public record HudPartSnapshot(Map<String, Double> numbers, Map<String, String> strings) {
    public static final HudPartSnapshot EMPTY = new HudPartSnapshot(Map.of(), Map.of());

    public HudPartSnapshot {
        numbers = Map.copyOf(numbers);
        strings = Map.copyOf(strings);
    }

    public double number(String key) { return numbers.getOrDefault(key, 0.0); }
    public String string(String key) { return strings.get(key); }

    /**
     * 在客户端 tick 采样一份发布值。
     * <p>
     * 只收跨 tick 才有意义、且按 tick 采样已经足够的值：宿主部件的根耐久、全部连接点的在位与枢轴、
     * 两侧信号存储、装配体 HP 与能源。子系统读数（在位、耐久、开关、损毁、表现读数）**不进这里**，
     * 由 {@link HudMolangContext} 在求值时刻按名字向宿主部件现查——存在性与读数因此不会晚一个 tick，
     * 也不会因为沿用 {@code frame} 里那份旧快照而与同一帧的其它读数错位。
     *
     * @param part 采样对象；为 {@code null} 时返回 {@link #EMPTY}
     * @return 不可变发布值，键为下划线字段名
     */
    public static HudPartSnapshot capture(AbstractPart<?> part) {
        if (part == null) return EMPTY;
        Map<String, Double> n = new HashMap<>();
        Map<String, String> s = new HashMap<>();
        var root = part.getRootSubPart();
        if (root != null) {
            n.put("local.durability", (double) root.getDurability());
            n.put("local.max_durability", (double) root.getMaxDurability());
            n.put("local.is_destroyed", root.isDestroyed() ? 1.0 : 0.0);
        }
        // 名称在 Part 内唯一，逐子零件遍历即可覆盖全部连接点，无需另一张按名索引
        for (SubPart subPart : part.getSubParts().values()) {
            for (AbstractConnector connector : subPart.connectors.values()) {
                String key = connector.getName();
                n.put("local.has_connector:" + key, connector.hasPart() ? 1.0 : 0.0);
                for (int axis = 0; axis < 3; axis++) {
                    n.put("local.connector_offset:" + key + ":" + axis, (double) connector.getPivotOffset().get(axis));
                    n.put("local.connector_rotation:" + key + ":" + axis, (double) connector.getPivotRotation().get(axis));
                }
            }
        }
        signals("local.get:", part.getSignalStorage(), n, s);
        var assembly = part.getAssembly();
        if (assembly != null) {
            n.put("global.hp", (double) assembly.getHp());
            n.put("global.max_hp", (double) assembly.getMaxHp());
            var controller = assembly.getSubsystemController();
            var grid = controller.getEnergyGrid();
            if (grid != null) {
                n.put("global.energy", (double) grid.getTotalStoredEnergy());
                n.put("global.max_energy", (double) grid.getMaxStoredEnergy());
            }
            signals("global.get:", controller.signalStorage, n, s);
        }
        return new HudPartSnapshot(n, s);
    }

    private static void signals(String prefix, Map<String, Object> signals, Map<String, Double> n, Map<String, String> s) {
        signals.forEach((key, value) -> {
            if (value instanceof Number number) n.put(prefix + key, number.doubleValue());
            if (value != null) s.put(prefix + key, value.toString());
        });
    }
}
