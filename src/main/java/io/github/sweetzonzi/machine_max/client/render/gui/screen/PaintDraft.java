package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu.Edit;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/**
 * 客户端主线程按部件实例维护已确认配色和试涂差异。
 * 空选择表示整车。单纯切换范围保留各件的草稿，恢复默认按每件声明的首项分别处理。
 */
public final class PaintDraft {
    private final Map<UUID, List<String>> options = new LinkedHashMap<>();
    private final Set<UUID> parts = Collections.unmodifiableSet(options.keySet());
    private final Map<UUID, String> confirmed = new HashMap<>();
    private final Map<UUID, Edit> edits = new LinkedHashMap<>();
    private final Map<String, Integer> coverage = new LinkedHashMap<>();
    @Nullable private UUID selected;
    private boolean comparing;

    /**
     * 主线程按稳定的部件顺序建立可选项，排除固定贴图件。
     * @param id 部件实例标识
     * @param keys 变体贴图键，声明首项是初始色
     * @param paint 当前已确认键
     */
    void add(UUID id, Set<String> keys, String paint) {
        if (keys.size() < 2) return;
        options.put(id, List.copyOf(keys));
        confirmed.put(id, paint);
        for (String key : keys) coverage.merge(key, 1, Integer::sum);
    }

    /**
     * 主线程合并其他玩家的广播，保留本地改动的提交基准供服务端判定冲突。
     * @param id 部件实例标识
     * @param key 已确认涂装键
     * @return 当前状态发生变化时为真
     */
    boolean sync(UUID id, String key) {
        if (key.equals(confirmed.put(id, key))) return false;
        // 其他玩家已经应用相同目标色时无需重复提交。若目标色不同，留住草稿的基准键供服务端核对。
        var edit = edits.get(id);
        if (edit != null && edit.paint().equals(key)) edits.remove(id);
        return true;
    }

    /**
     * 主线程枚举可换件，视图保持添加次序。
     * @return 按列表顺序枚举的可换件标识
     */
    Set<UUID> parts() { return parts; }

    /**
     * 主线程读取编辑范围。
     * @return 单件范围，整车时为空
     */
    @Nullable public UUID selected() { return selected; }

    /**
     * 主线程读取按住对比按钮的状态。
     * @return 对比状态
     */
    public boolean comparing() { return comparing; }

    /**
     * 主线程获取要提交的部件修改。
     * @return 变化集快照
     */
    List<Edit> changes() { return List.copyOf(edits.values()); }

    /**
     * 主线程统计本次试色的变化量。
     * @return 实际修改件数
     */
    int count() { return edits.size(); }

    /**
     * 主线程检查一个部件是否已编辑。
     * @param id 部件实例标识
     * @return 与已确认状态不同时为真
     */
    boolean changed(UUID id) { return edits.containsKey(id); }

    /**
     * 主线程统计整车能使用该键的实例。
     * @param key 完整键
     * @return 适用部件数，未知键返回零
     */
    int coverage(String key) { return coverage.getOrDefault(key, 0); }

    /**
     * 主线程切换编辑范围，不修改任何底图。
     * @param id 可换件标识，空值表示整车
     */
    void select(@Nullable UUID id) {
        if (id == null || options.containsKey(id)) selected = id;
    }

    /**
     * 主线程取得当前范围的候选项，整车按覆盖数稳定降序排列。
     * @return 单件保持变体声明顺序，整车按完整键去重
     */
    List<String> choices() {
        if (selected != null) return options.get(selected);
        // 覆盖件数相同时，稳定排序保留完整键在部件列表中的首次出现顺序。
        return coverage.keySet().stream().sorted(Comparator.<String>comparingInt(coverage::get).reversed()).toList();
    }

    /**
     * 主线程读取预览键，对比时展示已确认值。
     * @param id 部件实例标识
     * @return 该件的预览键，固定件返回空值
     */
    @Nullable public String preview(UUID id) {
        var edit = edits.get(id);
        return comparing || edit == null ? confirmed.get(id) : edit.paint();
    }

    /**
     * 主线程读取选中范围的配色。
     * @return 当前完整键，混合涂装或无可选项时为空
     */
    @Nullable String current() {
        if (selected != null) return preview(selected);
        String first = null;
        for (UUID id : options.keySet()) {
            String key = preview(id);
            if (first != null && !first.equals(key)) return null;
            first = key;
        }
        return first;
    }

    /**
     * 主线程逐件应用试色。只有兼容件参与联动，回到实车色的项直接退出待提交集合。
     * @param paint 完整键，空值表示将范围内每件恢复至自己的声明首项
     */
    void choose(@Nullable String paint) {
        options.forEach((id, keys) -> {
            if (selected != null && !selected.equals(id)) return;
            if (paint != null && !keys.contains(paint)) return;
            String next = paint == null ? keys.getFirst() : paint;
            String actual = confirmed.get(id);
            if (actual.equals(next)) edits.remove(id);
            else edits.put(id, new Edit(id, actual, next));
        });
    }

    /**
     * 主线程切换对比显示，草稿内容不变。
     * @param held 对比按钮是否按下
     */
    void compare(boolean held) { comparing = held; }

    /**
     * 主线程放弃所有未确认修改。
     */
    void discard() { edits.clear(); comparing = false; }
}
