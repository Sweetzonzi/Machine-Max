package io.github.sweetzonzi.machine_max.common.mech.control;

import io.github.sweetzonzi.machine_max.common.mech.signal.SignalPins;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

import java.util.*;

/**
 * 控制组，挂载在载具座椅或机娘中枢等实现 {@link IWeaponControlHost} 的控制宿主体上。<br>
 * 每个宿主持有两个级别：一个始终激活的 {@code baseGroup}，和一系列可切换的子控制组。<br>
 * 控制组负责将玩家输入（移动/视角/常规/4 路武器槽/离散按键）翻译为对特定信号频道的输出。
 */
public class ControlGroup {

    /** 控制组唯一标识名，baseGroup 固定为 "base" */
    public final String name;

    /** 控制模式，决定客户端按键语义分派方式 */
    public final ControlMode controlMode;

    /** 移动输入输出映射 {频道名: [目标名称列表]} */
    public final Map<String, List<String>> moveTargets;

    /** 视角输入输出映射 {频道名: [目标名称列表]} */
    public final Map<String, List<String>> viewTargets;

    /** 常规按键输入输出映射 {频道名: [目标名称列表]}，如离合/换挡/灯光等 KeyInputMapping 事件 */
    public final Map<String, List<String>> regularTargets;

    /**
     * 4 路武器控制输出映射，按 {@link ActiveWeaponSelection.Slot#index()}（0..3）索引。
     * JSON 规范键名为 {@code weapon_1_targets}～{@code weapon_4_targets}；
     * 1/2 号槽兼容读取 {@code main_weapon_targets} / {@code secondary_weapon_targets} 别名。
     */
    public final List<Map<String, List<String>>> weaponTargets;

    /** 主武器（1 号槽）控制输出映射的快捷视图，与 {@code weaponTargets.get(0)} 指向同一实例。 */
    public final Map<String, List<String>> mainWeaponTargets;

    /** 副武器（2 号槽）控制输出映射的快捷视图，与 {@code weaponTargets.get(1)} 指向同一实例。 */
    public final Map<String, List<String>> secondaryWeaponTargets;

    /**
     * 越级量：{频道名: 非负整数}。不在表里的频道按 0，整块可以不写。<br>
     * 按频道给而不是按类目给，因为同一个控制组会同时发出几条性质不同的频道；数值由出口
     * 逐频道取用（{@link ControlGroupSet#priorityOf(String)}），不进入频道名。
     */
    public final Map<String, Integer> priorities;

    /** 离散按键绑定列表 */
    public final List<ControlBinding> bindings;

    /** 完整 4 路武器槽构造器。 */
    public ControlGroup(String name, ControlMode controlMode,
                        Map<String, List<String>> moveTargets,
                        Map<String, List<String>> viewTargets,
                        Map<String, List<String>> regularTargets,
                        Map<String, List<String>> weapon1Targets,
                        Map<String, List<String>> weapon2Targets,
                        Map<String, List<String>> weapon3Targets,
                        Map<String, List<String>> weapon4Targets,
                        Map<String, Integer> priorities,
                        List<ControlBinding> bindings) {
        this.name = name;
        this.controlMode = controlMode != null ? controlMode : ControlMode.INHERIT;
        this.moveTargets = orderedTargets(moveTargets);
        this.viewTargets = orderedTargets(viewTargets);
        this.regularTargets = orderedTargets(regularTargets);
        Map<String, List<String>> w1 = orderedTargets(weapon1Targets);
        Map<String, List<String>> w2 = orderedTargets(weapon2Targets);
        Map<String, List<String>> w3 = orderedTargets(weapon3Targets);
        Map<String, List<String>> w4 = orderedTargets(weapon4Targets);
        this.weaponTargets = List.of(w1, w2, w3, w4);
        this.mainWeaponTargets = w1;
        this.secondaryWeaponTargets = w2;
        this.priorities = priorities == null || priorities.isEmpty() ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(priorities));
        this.bindings = bindings != null ? List.copyOf(bindings) : Collections.emptyList();
    }

    /** 兼容旧两槽 + 越级量构造器（3/4 号武器槽为空）。 */
    public ControlGroup(String name, ControlMode controlMode,
                        Map<String, List<String>> moveTargets,
                        Map<String, List<String>> viewTargets,
                        Map<String, List<String>> regularTargets,
                        Map<String, List<String>> mainWeaponTargets,
                        Map<String, List<String>> secondaryWeaponTargets,
                        Map<String, Integer> priorities,
                        List<ControlBinding> bindings) {
        this(name, controlMode, moveTargets, viewTargets, regularTargets,
                mainWeaponTargets, secondaryWeaponTargets, Collections.emptyMap(), Collections.emptyMap(),
                priorities, bindings);
    }

    /** 不带越级量的两槽控制组。 */
    public ControlGroup(String name, ControlMode controlMode,
                        Map<String, List<String>> moveTargets,
                        Map<String, List<String>> viewTargets,
                        Map<String, List<String>> regularTargets,
                        Map<String, List<String>> mainWeaponTargets,
                        Map<String, List<String>> secondaryWeaponTargets,
                        List<ControlBinding> bindings) {
        this(name, controlMode, moveTargets, viewTargets, regularTargets,
                mainWeaponTargets, secondaryWeaponTargets, Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), bindings);
    }

    /**
     * 便捷构造：适用于纯离散按键的控制组（无移动/视角/常规/武器输出）。
     */
    public ControlGroup(String name, ControlMode controlMode, List<ControlBinding> bindings) {
        this(name, controlMode, Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap(),
                Collections.emptyMap(), bindings);
    }

    ControlGroup instantiate() {
        if (bindings.isEmpty()) return this;
        return new ControlGroup(name, controlMode, moveTargets, viewTargets, regularTargets,
                weaponTargets.get(0), weaponTargets.get(1), weaponTargets.get(2), weaponTargets.get(3),
                priorities, bindings.stream().map(binding -> new ControlBinding(binding.trigger, binding.action,
                        binding.channel, binding.pin, binding.targets)).toList());
    }

    /** 按槽读取武器目标映射表（只读保序）。 */
    public Map<String, List<String>> weaponTargets(ActiveWeaponSelection.Slot slot) {
        return weaponTargets.get(slot.index());
    }

    private static Map<String, List<String>> orderedTargets(Map<String, List<String>> source) {
        if (source == null || source.isEmpty()) return Map.of();
        var targets = new LinkedHashMap<>(source);
        targets.replaceAll((channel, names) -> List.copyOf(names));
        return Collections.unmodifiableMap(targets);
    }

    private static final Codec<Map<String, List<String>>> TARGET_MAP_CODEC = Codec.unboundedMap(
            SignalPins.PLAIN,
            SignalPins.PLAIN.listOf()
    );

    /** 越级量表：值为非负整数，负值在解码期即判为错误。 */
    private static final Codec<Map<String, Integer>> PRIORITY_MAP_CODEC = Codec.unboundedMap(
            SignalPins.PLAIN,
            Codec.intRange(0, Integer.MAX_VALUE)
    );

    /**
     * 解码兼容层：规范键名为 {@code weapon_1_targets}～{@code weapon_4_targets}，
     * 同时接纳 {@code main_weapon_targets} / {@code secondary_weapon_targets} 别名并在同组混写时报错。
     * 编码侧统一写出规范键名 {@code weapon_1_targets}～{@code weapon_4_targets}。
     */
    private record RawControlGroup(
            String name,
            ControlMode controlMode,
            Map<String, List<String>> moveTargets,
            Map<String, List<String>> viewTargets,
            Map<String, List<String>> regularTargets,
            Optional<Map<String, List<String>>> weapon1Targets,
            Optional<Map<String, List<String>>> weapon2Targets,
            Optional<Map<String, List<String>>> weapon3Targets,
            Optional<Map<String, List<String>>> weapon4Targets,
            Optional<Map<String, List<String>>> mainWeaponAlias,
            Optional<Map<String, List<String>>> secondaryWeaponAlias,
            Map<String, Integer> priorities,
            List<ControlBinding> bindings
    ) {
        DataResult<ControlGroup> toControlGroup() {
            if (weapon1Targets.isPresent() && mainWeaponAlias.isPresent()) {
                return DataResult.error(() -> "控制组 '" + name
                        + "' 不能同时声明 weapon_1_targets 与别名 main_weapon_targets");
            }
            if (weapon2Targets.isPresent() && secondaryWeaponAlias.isPresent()) {
                return DataResult.error(() -> "控制组 '" + name
                        + "' 不能同时声明 weapon_2_targets 与别名 secondary_weapon_targets");
            }
            Map<String, List<String>> w1 = weapon1Targets.or(() -> mainWeaponAlias).orElse(Collections.emptyMap());
            Map<String, List<String>> w2 = weapon2Targets.or(() -> secondaryWeaponAlias).orElse(Collections.emptyMap());
            Map<String, List<String>> w3 = weapon3Targets.orElse(Collections.emptyMap());
            Map<String, List<String>> w4 = weapon4Targets.orElse(Collections.emptyMap());
            return DataResult.success(new ControlGroup(
                    name, controlMode, moveTargets, viewTargets, regularTargets,
                    w1, w2, w3, w4, priorities, bindings
            ));
        }

        static RawControlGroup fromControlGroup(ControlGroup g) {
            return new RawControlGroup(
                    g.name,
                    g.controlMode,
                    g.moveTargets,
                    g.viewTargets,
                    g.regularTargets,
                    optionalNonEmpty(g.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_1)),
                    optionalNonEmpty(g.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_2)),
                    optionalNonEmpty(g.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_3)),
                    optionalNonEmpty(g.weaponTargets(ActiveWeaponSelection.Slot.WEAPON_4)),
                    Optional.empty(),
                    Optional.empty(),
                    g.priorities,
                    g.bindings
            );
        }

        private static Optional<Map<String, List<String>>> optionalNonEmpty(Map<String, List<String>> map) {
            return map.isEmpty() ? Optional.empty() : Optional.of(map);
        }
    }

    private static final Codec<RawControlGroup> RAW_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("name").forGetter(RawControlGroup::name),
            ControlMode.CODEC.optionalFieldOf("control_mode", ControlMode.INHERIT).forGetter(RawControlGroup::controlMode),
            TARGET_MAP_CODEC.optionalFieldOf("move_targets", Collections.emptyMap()).forGetter(RawControlGroup::moveTargets),
            TARGET_MAP_CODEC.optionalFieldOf("view_targets", Collections.emptyMap()).forGetter(RawControlGroup::viewTargets),
            TARGET_MAP_CODEC.optionalFieldOf("regular_targets", Collections.emptyMap()).forGetter(RawControlGroup::regularTargets),
            TARGET_MAP_CODEC.optionalFieldOf("weapon_1_targets").forGetter(RawControlGroup::weapon1Targets),
            TARGET_MAP_CODEC.optionalFieldOf("weapon_2_targets").forGetter(RawControlGroup::weapon2Targets),
            TARGET_MAP_CODEC.optionalFieldOf("weapon_3_targets").forGetter(RawControlGroup::weapon3Targets),
            TARGET_MAP_CODEC.optionalFieldOf("weapon_4_targets").forGetter(RawControlGroup::weapon4Targets),
            TARGET_MAP_CODEC.optionalFieldOf("main_weapon_targets").forGetter(RawControlGroup::mainWeaponAlias),
            TARGET_MAP_CODEC.optionalFieldOf("secondary_weapon_targets").forGetter(RawControlGroup::secondaryWeaponAlias),
            PRIORITY_MAP_CODEC.optionalFieldOf("priorities", Collections.emptyMap()).forGetter(RawControlGroup::priorities),
            ControlBinding.CODEC.validate(a -> a.pin.isEmpty()
                    ? com.mojang.serialization.DataResult.error(() -> "Missing pin for " + a.channel)
                    : com.mojang.serialization.DataResult.success(a)).listOf().optionalFieldOf("bindings", Collections.emptyList()).forGetter(RawControlGroup::bindings)
    ).apply(instance, RawControlGroup::new));

    public static final Codec<ControlGroup> CODEC = RAW_CODEC.flatXmap(
            RawControlGroup::toControlGroup,
            group -> DataResult.success(RawControlGroup.fromControlGroup(group))
    );

    private static final StreamCodec<ByteBuf, Map<String, List<String>>> TARGET_MAP_STREAM_CODEC = new StreamCodec<>() {
        @Override
        public Map<String, List<String>> decode(ByteBuf buf) {
            int size = ByteBufCodecs.VAR_INT.decode(buf);
            Map<String, List<String>> map = new LinkedHashMap<>();
            for (int i = 0; i < size; i++) {
                String key = ByteBufCodecs.STRING_UTF8.decode(buf);
                int listSize = ByteBufCodecs.VAR_INT.decode(buf);
                List<String> list = new ArrayList<>();
                for (int j = 0; j < listSize; j++) {
                    list.add(ByteBufCodecs.STRING_UTF8.decode(buf));
                }
                map.put(key, list);
            }
            return map;
        }

        @Override
        public void encode(ByteBuf buf, Map<String, List<String>> map) {
            ByteBufCodecs.VAR_INT.encode(buf, map.size());
            for (Map.Entry<String, List<String>> entry : map.entrySet()) {
                ByteBufCodecs.STRING_UTF8.encode(buf, entry.getKey());
                ByteBufCodecs.VAR_INT.encode(buf, entry.getValue().size());
                for (String s : entry.getValue()) {
                    ByteBufCodecs.STRING_UTF8.encode(buf, s);
                }
            }
        }
    };

    private static final StreamCodec<ByteBuf, Map<String, Integer>> PRIORITY_MAP_STREAM_CODEC = new StreamCodec<>() {
        @Override
        public Map<String, Integer> decode(ByteBuf buf) {
            int size = ByteBufCodecs.VAR_INT.decode(buf);
            Map<String, Integer> map = new LinkedHashMap<>();
            for (int i = 0; i < size; i++) {
                String key = ByteBufCodecs.STRING_UTF8.decode(buf);
                map.put(key, ByteBufCodecs.VAR_INT.decode(buf));
            }
            return map;
        }

        @Override
        public void encode(ByteBuf buf, Map<String, Integer> map) {
            ByteBufCodecs.VAR_INT.encode(buf, map.size());
            for (Map.Entry<String, Integer> entry : map.entrySet()) {
                ByteBufCodecs.STRING_UTF8.encode(buf, entry.getKey());
                ByteBufCodecs.VAR_INT.encode(buf, entry.getValue());
            }
        }
    };

    /** 手动实现 StreamCodec，按序编解码 4 路武器目标映射。 */
    public static final StreamCodec<ByteBuf, ControlGroup> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public ControlGroup decode(ByteBuf buf) {
            String name = ByteBufCodecs.STRING_UTF8.decode(buf);
            ControlMode controlMode = ControlMode.STREAM_CODEC.decode(buf);
            Map<String, List<String>> moveTargets = TARGET_MAP_STREAM_CODEC.decode(buf);
            Map<String, List<String>> viewTargets = TARGET_MAP_STREAM_CODEC.decode(buf);
            Map<String, List<String>> regularTargets = TARGET_MAP_STREAM_CODEC.decode(buf);
            Map<String, List<String>> w1 = TARGET_MAP_STREAM_CODEC.decode(buf);
            Map<String, List<String>> w2 = TARGET_MAP_STREAM_CODEC.decode(buf);
            Map<String, List<String>> w3 = TARGET_MAP_STREAM_CODEC.decode(buf);
            Map<String, List<String>> w4 = TARGET_MAP_STREAM_CODEC.decode(buf);
            Map<String, Integer> priorities = PRIORITY_MAP_STREAM_CODEC.decode(buf);
            List<ControlBinding> bindings = ControlBinding.STREAM_CODEC.apply(ByteBufCodecs.list()).decode(buf);
            return new ControlGroup(name, controlMode, moveTargets, viewTargets, regularTargets,
                    w1, w2, w3, w4, priorities, bindings);
        }

        @Override
        public void encode(ByteBuf buf, ControlGroup g) {
            ByteBufCodecs.STRING_UTF8.encode(buf, g.name);
            ControlMode.STREAM_CODEC.encode(buf, g.controlMode);
            TARGET_MAP_STREAM_CODEC.encode(buf, g.moveTargets);
            TARGET_MAP_STREAM_CODEC.encode(buf, g.viewTargets);
            TARGET_MAP_STREAM_CODEC.encode(buf, g.regularTargets);
            for (ActiveWeaponSelection.Slot slot : ActiveWeaponSelection.Slot.values()) {
                TARGET_MAP_STREAM_CODEC.encode(buf, g.weaponTargets(slot));
            }
            PRIORITY_MAP_STREAM_CODEC.encode(buf, g.priorities);
            ControlBinding.STREAM_CODEC.apply(ByteBufCodecs.list()).encode(buf, g.bindings);
        }
    };
}
