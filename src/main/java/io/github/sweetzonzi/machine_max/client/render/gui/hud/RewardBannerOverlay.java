package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.loader.Loader;
import com.sighs.apricityui.resource.async.image.ImageAsyncHandler;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.score_reward.*;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.network.payload.research.PlayerRewardBatchPayload;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Java 持有横幅的客户端状态；AUI 文档只负责布局和短过渡，不执行页面脚本。 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class RewardBannerOverlay {
    private static final String PAGE = "machine_max/reward/banner.html";
    private static final Pattern TRANSLATION_KEY = Pattern.compile("[a-z0-9_-]+(?:\\.[a-z0-9_-]+)+");
    private static final Map<String, String> ICON_FILES = Map.ofEntries(
            Map.entry("hit", "hit"), Map.entry("ricochet", "ricochet"), Map.entry("blocked", "no-penetration"),
            Map.entry("penetrated", "penetration"), Map.entry("track_hit", "track-absorbed"),
            Map.entry("subsystem_hit", "subsystem-hit"), Map.entry("connector_detach", "connector-detach"),
            Map.entry("subsystem_disable", "subsystem-paralyzed"), Map.entry("part_destroy", "part-destroyed"),
            Map.entry("track_break", "track-broken"), Map.entry("vehicle_destroy", "vehicle-destroyed"),
            Map.entry("repair", "repair"), Map.entry("experience", "exp"), Map.entry("kill", "kill"),
            Map.entry("entity_hit", "entity-hit"));
    private static ClientLevel level;
    private static Document document;
    private static RewardBannerView view;
    private static final BannerEntries entries = new BannerEntries();
    private static final RewardBannerMotion motion = new RewardBannerMotion();
    private static final Map<Class<?>, Function<PlayerReward, Presentation>> presentations = new LinkedHashMap<>();
    private static boolean dirty;

    static {
        registerPresentation(HitReward.class, hit -> new Presentation(switch (hit.outcome) {
            case HIT -> "hit";
            case RICOCHET -> "ricochet";
            case BLOCKED -> "blocked";
            case PENETRATED -> "penetrated";
            case TRACK_ABSORBED -> "track_hit";
        }, hit.outcome == HitReward.Outcome.TRACK_ABSORBED ? trackName() : partName(hit.subPartId),
                MMLanguageRegistry.HUD_HINT_RP_ADD_REASON_HIT.translated(), ""));
        registerPresentation(SubsystemHitReward.class, reward -> new Presentation("subsystem_hit",
                subsystemName(reward.subPartId, reward.subsystemIndex), MMLanguageRegistry.HUD_HINT_RP_ADD_REASON_HIT.translated(), ""));
        registerPresentation(TrackHitReward.class, reward -> new Presentation("track_hit", trackName(),
                MMLanguageRegistry.HUD_HINT_RP_ADD_REASON_HIT.translated(), ""));
        registerPresentation(EntityHitReward.class, reward -> {
            var entity = level == null || reward.entityId < 0 ? null : level.getEntity(reward.entityId);
            return new Presentation("entity_hit", entity == null ? "" : entity.getDisplayName().getString(),
                    MMLanguageRegistry.HUD_HINT_RP_ADD_REASON_HIT.translated(), "");
        });
        registerPresentation(RepairReward.class, reward -> new Presentation("repair", partName(reward.subPartId),
                MMLanguageRegistry.HUD_HINT_RP_ADD_REASON_REPAIR.translated(), ""));
        registerPresentation(ExperienceReward.class, reward -> new Presentation("experience", "",
                MMLanguageRegistry.HUD_HINT_RP_ADD_REASON_EXP.translated(), ""));
        registerPresentation(ConnectorDetachReward.class, reward -> new Presentation("connector_detach",
                connectorName(reward.subPartId, reward.connectorIndex), MMLanguageRegistry.GUI_PANEL_TRACK_BROKEN.translated(), ""));
        registerPresentation(SubsystemDisableReward.class, reward -> new Presentation("subsystem_disable",
                subsystemName(reward.subPartId, reward.subsystemIndex), MMLanguageRegistry.GUI_REWARD_DISABLE.translated(), ""));
        registerPresentation(PartDestroyReward.class, reward -> new Presentation("part_destroy", partName(reward.subPartId),
                MMLanguageRegistry.GUI_REWARD_DESTROY.translated(), ""));
        registerPresentation(VehicleDestroyReward.class, reward -> new Presentation("vehicle_destroy", vehicleName(reward.subPartId),
                MMLanguageRegistry.GUI_REWARD_DESTROY.translated(), ""));
        registerPresentation(TrackBreakReward.class, reward -> new Presentation("track_break", trackName(),
                MMLanguageRegistry.GUI_PANEL_TRACK_BROKEN.translated(), ""));
        registerPresentation(EntityKillReward.class, reward -> {
            var entity = level == null || reward.entityId < 0 ? null : level.getEntity(reward.entityId);
            Component label = entity == null ? Component.translatable("stat.minecraft.mob_kills")
                    : Component.translatable("commands.kill.success.single", entity.getDisplayName());
            return new Presentation("kill", "", label, "");
        });
    }

    private RewardBannerOverlay() {}

    /**
     * 在客户端初始化期间注册一种战果的显示，不改变服务端计分或合并规则。
     *
     * @param type 与共通奖励注册表对应的具体类
     * @param resolver 收包时调用；应返回本地化标签、最近目标快照及可选图标，不能依赖目标持续存活
     * @param <T> 奖励的具体类型
     */
    public static <T extends PlayerReward> void registerPresentation(Class<T> type, Function<T, Presentation> resolver) {
        Objects.requireNonNull(resolver);
        if (presentations.putIfAbsent(type, reward -> resolver.apply(type.cast(reward))) != null) {
            throw new IllegalArgumentException("Duplicate reward presentation: " + type);
        }
    }

    /**
     * 一条奖励的本地显示描述。
     *
     * @param style 内置视觉样式名；未知样式使用通用图标
     * @param target 已解析的目标名称，查不到时为空串
     * @param label 战果名称的本地化组件，不能来自网络明文
     * @param icon 可选的客户端资源路径；为空时使用样式的内置图标
     */
    public record Presentation(String style, String target, Component label, String icon) {}

    /** 明细行独立计时；汇总行的淡出起点取该行最后一次更新的时间加停留时长。 */
    record Row(Object key, Presentation presentation, long count, long score, long updatedAt, long fadeAt) {
        /**
         * 在客户端主线程计算该行退场的结束时间。
         *
         * @return 行完全消失时的单调毫秒时间
         */
        long goneAt() {
            return fadeAt + RewardBannerMotion.FADE_MS;
        }
    }

    record Badge(String style, String icon) {}

    /** 图标按结果累计，部件、子系统、履带与生物命中各占一行。 */
    static final class BannerEntries {
        private static final int MAX_ROWS = 6;
        final LinkedHashMap<Badge, Long> badges = new LinkedHashMap<>();
        final LinkedHashMap<Object, Row> rows = new LinkedHashMap<>();
        long score;
        private long sequence;

        /**
         * 在客户端主线程记录一项战果，只启动或刷新对应明细行的计时。
         *
         * @param reward 战果类型及明细合并信息
         * @param presentation 已解析的显示文案和样式
         * @param count 此项累计次数
         * @param totalScore 此项累计分数
         * @param now 收包时的单调毫秒时间
         */
        void add(PlayerReward reward, Presentation presentation, int count, long totalScore, long now) {
            badges.merge(badge(presentation), (long) count, RewardBannerOverlay::sum);
            score = sum(score, totalScore);
            Object key = switch (reward) {
                case HitReward hit -> hit.outcome == HitReward.Outcome.TRACK_ABSORBED ? TrackHitReward.class : HitReward.class;
                case SubsystemHitReward ignored -> SubsystemHitReward.class;
                case EntityHitReward ignored -> EntityHitReward.class;
                case TrackHitReward ignored -> TrackHitReward.class;
                case RepairReward ignored -> RepairReward.class;
                case ExperienceReward ignored -> ExperienceReward.class;
                default -> sequence++;
            };
            Row previous = rows.get(key);
            // 混合目标只显示动作和次数，避免把整行分数归给最近一名生物。
            if (reward instanceof EntityHitReward && previous != null
                    && !previous.presentation.target.equals(presentation.target)) {
                presentation = new Presentation(presentation.style, "", presentation.label, presentation.icon);
            }
            long hold = key instanceof Long ? RewardBannerMotion.EVENT_ROW_HOLD_MS : RewardBannerMotion.ROUTINE_ROW_HOLD_MS;
            // 查不到最新目标时不拿旧目标冒充；顶部各结果的计数独立于明细是否挤出。
            rows.put(key, new Row(key, presentation, sum(previous == null ? 0 : previous.count, count),
                    sum(previous == null ? 0 : previous.score, totalScore), now, now + hold));
            // 仅限制独立事件的数量，暂未显示的普通行也按自己的时间退场。
            var events = rows.keySet().stream().filter(Long.class::isInstance).toList();
            if (events.size() > MAX_ROWS) rows.remove(events.getFirst());
        }

        /** 新种类从左侧入队，已有种类的相对顺序不变。 */
        List<Badge> badgeOrder() {
            return List.copyOf(badges.reversed().keySet());
        }

        Badge strongestBadge() {
            return badges.keySet().stream().max(Comparator.comparingInt(badge -> impact(badge.style))).orElseThrow();
        }

        /**
         * 在客户端主线程移除所有已经淡出完毕的明细行，保留顶部计数和总分。
         *
         * @param now 当前单调毫秒时间
         * @return 是否有明细行被移除
         */
        boolean expireRows(long now) {
            return rows.values().removeIf(row -> now >= row.goneAt());
        }

        /**
         * 在客户端主线程计算横幅开始淡出的时间。
         *
         * @return 最后一行完成退场的单调毫秒时间；没有明细行时为 0
         */
        long lastRowGoneAt() {
            return rows.values().stream().mapToLong(Row::goneAt).max().orElse(0);
        }

        List<Row> visibleRows() {
            var events = rows.values().stream().filter(row -> row.key instanceof Long).toList();
            // 事件优先；其余位置留给最近更新的普通行，但保持它们首次出现的相对顺序。
            var routine = rows.values().stream().filter(row -> !(row.key instanceof Long)).toList();
            var selected = routine.stream().sorted(Comparator.comparingLong(Row::updatedAt).reversed())
                    .limit(MAX_ROWS - events.size()).toList();
            var shown = new ArrayList<Row>(MAX_ROWS);
            routine.stream().filter(selected::contains).forEach(shown::add);
            shown.addAll(events);
            return shown;
        }

        void clear() {
            badges.clear();
            rows.clear();
            score = sequence = 0;
        }
    }

    /**
     * 在客户端主线程接收一批播报；余额包不影响计时，显示上限不影响横幅累计分数。
     *
     * @param payload 已由网络处理器送到客户端主线程的服务端批次
     */
    public static void accept(PlayerRewardBatchPayload payload) {
        syncLevel();
        if (level == null) return;
        long now = Util.getMillis();
        if (payload.entries().isEmpty()) return;
        if (!motion.active(now)) clearBanner();
        entries.expireRows(now);

        for (RewardBatchEntry entry : payload.entries()) {
            var reward = entry.reward();
            var resolver = presentations.get(reward.getClass());
            var presentation = resolver == null
                    ? new Presentation("generic", "", MMLanguageRegistry.HUD_HINT_RP_ADD_REASON_UNKNOWN.translated(), "")
                    : resolver.apply(reward);
            entries.add(reward, presentation, entry.count(), entry.totalScore(), now);
        }
        motion.receive(now, entries.score, entries.lastRowGoneAt());
        dirty = true;
    }

    @SubscribeEvent
    public static void onGui(RenderGuiEvent.Pre event) {
        syncLevel();
        long now = Util.getMillis();
        if (!motion.active(now) && !entries.badges.isEmpty()) clearBanner();
        dirty |= entries.expireRows(now);
        refreshDocument(now);
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        reset();
        level = null;
    }

    private static void refreshDocument(long now) {
        boolean hidden = level == null || !motion.active(now) || Minecraft.getInstance().options.hideGui;
        if (document == null || document.isDisposed()) {
            if (level == null) return;
            document = ApricityUI.createDocument(PAGE);
            view = null;
            if (document == null) return;
        }
        Element root = document.getElementById("reward-banner");
        if (root == null) return;
        if (view == null || !view.isBoundTo(root)) {
            view = new RewardBannerView(document, root);
            // 内置徽标提前异步解码，避免第一次出现某类战果时只有弹跳底板而图标还未就绪。
            ImageAsyncHandler.INSTANCE.prefetch(ICON_FILES.values().stream()
                    .map(file -> Loader.resolve(document.getPath(), iconPath(file))).toList());
            dirty = true;
        }
        toggle(root, "reward-hidden", hidden);
        if (hidden) {
            if (entries.badges.isEmpty()) view.clear();
            return;
        }
        if (dirty) view.refresh(entries, now);
        view.animate(motion, now);
        dirty = false;
    }

    private static Badge badge(Presentation presentation) {
        String style = presentation.style;
        String icon = presentation.icon.isEmpty() ? iconPath(ICON_FILES.getOrDefault(style, "hit")) : presentation.icon;
        return new Badge(style, icon);
    }

    private static String iconPath(String file) {
        return "/machine_max/reward/icons/" + file + ".svg";
    }

    static int impact(String style) {
        return switch (style) {
            case "vehicle_destroy" -> 9;
            case "part_destroy", "kill" -> 8;
            case "subsystem_disable" -> 7;
            case "track_break", "connector_detach" -> 6;
            case "penetrated" -> 4;
            case "repair", "experience" -> 3;
            case "subsystem_hit", "track_hit", "entity_hit" -> 2;
            case "blocked", "ricochet" -> 1;
            default -> 0;
        };
    }

    private static String partName(int id) {
        if (id < 0 || level == null || !(ObjectManager.getDestroyableObject(level, id) instanceof SubPart subPart)) return "";
        var part = subPart.getPart();
        return partDisplayName(subPart == part.rootSubPart ? "" : subPart.name, part.getName(),
                part.getType().getRegistryKey().toLanguageKey(), Language.getInstance()::has).getString();
    }

    /** 履带由多个成员共同组成，命中与断带的显示目标都不是某一只轮子。 */
    private static String trackName() {
        return MMLanguageRegistry.GUI_PANEL_TRACKS.translated().getString();
    }

    /**
     * 按声明序查连接点名称；没有译名或客户端副本时回退到零件名，绝不显示内部键。
     *
     * @param subPartId 连接点所属子零件的运行时 ID
     * @param connectorIndex 连接点的声明序号
     * @return 本地化的目标名，连零件也无法解析时为空
     */
    private static String connectorName(int subPartId, int connectorIndex) {
        if (subPartId < 0 || level == null || !(ObjectManager.getDestroyableObject(level, subPartId) instanceof SubPart subPart)) {
            return "";
        }
        var connector = subPart.getConnector(connectorIndex);
        return connector != null && (connector.name.startsWith("custom.") || Language.getInstance().has(connector.getName()))
                ? connector.getDisplayName().getString() : partName(subPartId);
    }

    /**
     * 按声明序解析子系统的本地化名字，缺译时只显示通用战果文案或宿主名。
     *
     * @param subPartId 宿主子零件运行时 ID
     * @param subsystemIndex 子系统声明序号
     * @return 已翻译的名称；无法解析宿主时为空
     */
    private static String subsystemName(int subPartId, int subsystemIndex) {
        if (subPartId < 0 || level == null || !(ObjectManager.getDestroyableObject(level, subPartId) instanceof SubPart host)) {
            return "";
        }
        var subsystem = host.subsystemAt(subsystemIndex);
        return subsystem != null && Language.getInstance().has(subsystem.getName())
                ? Component.translatable(subsystem.getName()).getString() : partName(subPartId);
    }

    /**
     * 查找载具当前显示名；快照已移除时不暴露编号，保留通用「载具／摧毁」。
     *
     * @param subPartId 代表该载具的子零件运行时 ID
     * @return 载具显示名，无法解析时为空
     */
    private static String vehicleName(int subPartId) {
        if (subPartId < 0 || level == null || !(ObjectManager.getDestroyableObject(level, subPartId) instanceof SubPart host)
                || !(host.part.assembly instanceof VehicleCore vehicle)) return "";
        String name = vehicle.getAssemblyName();
        if (name == null || name.isBlank() || name.equals("Vehicle")) return "";
        if (Language.getInstance().has(name)) return Component.translatable(name).getString();
        return TRANSLATION_KEY.matcher(name).matches() ? "" : name;
    }

    /** 旧模板的实例名可能仍用旧命名空间；翻译缺失时回退到定义的键，而不是把键写进横幅。 */
    static Component partDisplayName(String subPartKey, String instanceName, String definitionKey, Predicate<String> hasTranslation) {
        if (!subPartKey.isBlank() && hasTranslation.test(subPartKey)) return Component.translatable(subPartKey);
        if (instanceName != null && !instanceName.isBlank()) {
            if (hasTranslation.test(instanceName)) return Component.translatable(instanceName);
            if (!TRANSLATION_KEY.matcher(instanceName).matches()) return Component.literal(instanceName);
        }
        return hasTranslation.test(definitionKey) ? Component.translatable(definitionKey) : Component.empty();
    }

    static void toggle(Element element, String name, boolean enabled) {
        var classes = element.getClassList();
        if (classes.contains(name) == enabled) return;
        if (enabled) classes.add(name);
        else classes.remove(name);
    }

    private static long sum(long left, long right) {
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    private static void syncLevel() {
        ClientLevel current = Minecraft.getInstance().level;
        if (level == current) return;
        reset();
        level = current;
    }

    private static void clearBanner() {
        entries.clear();
        motion.clear();
        if (view != null && document != null && !document.isDisposed()) view.clear();
        dirty = true;
    }

    private static void reset() {
        if (document != null && !document.isDisposed()) document.remove();
        document = null;
        view = null;
        clearBanner();
    }
}
