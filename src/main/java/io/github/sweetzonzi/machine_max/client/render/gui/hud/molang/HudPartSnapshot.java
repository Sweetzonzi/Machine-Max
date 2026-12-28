package io.github.sweetzonzi.machine_max.client.render.gui.hud.molang;

import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;

import java.util.HashMap;
import java.util.Map;

/** 客户端主线程发布的部件读数及游戏刻。HUD 动画在物理线程求值时沿用该游戏刻。 */
public record HudPartSnapshot(Map<String, Double> numbers, Map<String, String> strings, long gameTime) {
    public static final HudPartSnapshot EMPTY = new HudPartSnapshot(Map.of(), Map.of());

    /**
     * 主线程为没有关联世界的 HUD 创建静态读数。
     *
     * @param numbers 数值字段
     * @param strings 字符串字段
     */
    public HudPartSnapshot(Map<String, Double> numbers, Map<String, String> strings) {
        this(numbers, strings, 0L);
    }

    public HudPartSnapshot {
        numbers = Map.copyOf(numbers);
        strings = Map.copyOf(strings);
    }

    public double number(String key) { return numbers.getOrDefault(key, 0.0); }
    public String string(String key) { return strings.get(key); }

    /**
     * 客户端主线程采集根耐久、两侧信号、装配体 HP 与能源。
     * 连接点与子系统由 {@link HudMolangContext} 按需查询。
     *
     * @param part 采样对象；为 {@code null} 时返回 {@link #EMPTY}
     * @return 带游戏刻的发布值，无宿主时返回空快照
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
        return new HudPartSnapshot(n, s, part.level.getGameTime());
    }

    private static void signals(String prefix, Map<String, Object> signals, Map<String, Double> n, Map<String, String> s) {
        signals.forEach((key, value) -> {
            if (value instanceof Number number) n.put(prefix + key, number.doubleValue());
            if (value != null) s.put(prefix + key, value.toString());
        });
    }
}
