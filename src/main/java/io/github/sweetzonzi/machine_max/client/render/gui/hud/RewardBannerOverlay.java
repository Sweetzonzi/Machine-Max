package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import com.sighs.apricityui.ApricityUI;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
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
    private static final long HOLD_MS = 3000;
    private static final long FADE_MS = 350;

    private static ClientLevel level;
    private static Document document;
    private static Element boundRoot;
    private static final BannerEntries entries = new BannerEntries();
    private static final Map<Class<?>, Function<PlayerReward, Presentation>> presentations = new LinkedHashMap<>();
    private static List<Badge> renderedBadges = List.of();
    private static List<Long> renderedCounts = List.of();
    private static long fadeAt;
    private static boolean dirty;
    private static boolean pulse;
    private static boolean pulseVariant;
    private static boolean wasHidden = true;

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

    record Row(Presentation presentation, long count, long score) {}

    record Badge(String style, String icon) {}

    /** 图标按结果累计，部件、子系统及履带命中各占一行；两者都不改变服务端结算。 */
    static final class BannerEntries {
        private static final int MAX_ROWS = 6;
        final Map<Badge, Long> badges = new LinkedHashMap<>();
        final LinkedHashMap<Object, Row> rows = new LinkedHashMap<>();
        long score;
        private long sequence;

        void add(PlayerReward reward, Presentation presentation, int count, long totalScore) {
            badges.merge(badge(presentation), (long) count, RewardBannerOverlay::sum);
            score = sum(score, totalScore);
            Object key = switch (reward) {
                case HitReward hit -> hit.outcome == HitReward.Outcome.TRACK_ABSORBED ? TrackHitReward.class : HitReward.class;
                case SubsystemHitReward ignored -> SubsystemHitReward.class;
                case TrackHitReward ignored -> TrackHitReward.class;
                case RepairReward ignored -> RepairReward.class;
                case ExperienceReward ignored -> ExperienceReward.class;
                default -> sequence++;
            };
            Row previous = rows.remove(key);
            // 查不到最新目标时不拿旧目标冒充；顶部各结果的计数独立于明细是否挤出。
            rows.put(key, new Row(presentation, sum(previous == null ? 0 : previous.count, count),
                    sum(previous == null ? 0 : previous.score, totalScore)));
            if (rows.size() > MAX_ROWS) {
                var oldestRoutine = rows.keySet().stream().filter(k -> !(k instanceof Long)).findFirst();
                rows.remove(oldestRoutine.orElse(rows.firstEntry().getKey()));
            }
        }

        List<Badge> badgesByImpact() {
            return badges.keySet().stream().sorted(Comparator.comparingInt((Badge badge) -> impact(badge.style)).reversed()).toList();
        }

        List<Row> visibleRows() {
            var shown = new ArrayList<Row>(rows.size());
            rows.forEach((key, row) -> { if (!(key instanceof Long)) shown.add(row); });
            rows.forEach((key, row) -> { if (key instanceof Long) shown.add(row); });
            return shown;
        }

        void clear() {
            badges.clear();
            rows.clear();
            score = sequence = 0;
        }
    }

    /**
     * 接收一批播报；余额包不续窗，显示上限也不影响横幅累计分数。
     *
     * @param payload 已由网络处理器送到客户端主线程的服务端批次
     */
    public static void accept(PlayerRewardBatchPayload payload) {
        syncLevel();
        if (level == null) return;
        long now = Util.getMillis();
        if (payload.entries().isEmpty()) return;
        if (now >= fadeAt + FADE_MS) clearBanner();

        for (RewardBatchEntry entry : payload.entries()) {
            var reward = entry.reward();
            var resolver = presentations.get(reward.getClass());
            var presentation = resolver == null
                    ? new Presentation("generic", "", MMLanguageRegistry.HUD_HINT_RP_ADD_REASON_UNKNOWN.translated(), "")
                    : resolver.apply(reward);
            entries.add(reward, presentation, entry.count(), entry.totalScore());
            pulse |= entry.totalScore() > 0;
        }
        fadeAt = now + HOLD_MS;
        dirty = true;
    }

    @SubscribeEvent
    public static void onGui(RenderGuiEvent.Pre event) {
        syncLevel();
        long now = Util.getMillis();
        if (fadeAt != 0 && now >= fadeAt + FADE_MS) clearBanner();
        refreshDocument(now);
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        reset();
        level = null;
    }

    private static void refreshDocument(long now) {
        boolean hidden = level == null || fadeAt == 0 || Minecraft.getInstance().options.hideGui;
        if (document == null || document.isDisposed()) {
            if (hidden) return;
            document = ApricityUI.createDocument(PAGE);
            boundRoot = null;
            if (document == null) return;
        }
        Element root = document.getElementById("reward-banner");
        if (root == null) return;
        if (root != boundRoot) {
            boundRoot = root;
            renderedBadges = List.of();
            renderedCounts = List.of();
            dirty = true;
            wasHidden = true;
        }
        if (wasHidden != hidden) {
            toggle(root, "reward-hidden", hidden);
            wasHidden = hidden;
        }
        if (hidden) return;
        // 不动 display 就能反向过渡；淡出期间收到新包，只撤掉淡出类。
        toggle(root, "reward-fading", now >= fadeAt);
        if (!dirty) return;
        var total = document.getElementById("reward-total");
        var badges = entries.badgesByImpact();
        root.setAttribute("data-reward", badges.getFirst().style);
        String scoreText = Long.toString(entries.score);
        total.setTextContent(scoreText);
        toggle(total, "reward-zero", entries.score == 0);
        toggle(total, "reward-long-score", scoreText.length() > 7);
        if (pulse) {
            pulseVariant = !pulseVariant;
            toggle(total, "pulse-a", pulseVariant);
            toggle(total, "pulse-b", !pulseVariant);
            pulse = false;
        }
        renderBadges(badges);
        List<Row> shown = entries.visibleRows();
        for (int i = 0; i < BannerEntries.MAX_ROWS; i++) {
            Element node = document.getElementById("reward-row-" + i);
            boolean show = i < shown.size();
            toggle(node, "reward-hidden", !show);
            if (!show) continue;
            Row row = shown.get(i);
            String style = row.presentation.style;
            node.setAttribute("data-reward", style);
            String scopeType = switch (style) {
                case "hit", "ricochet", "blocked", "penetrated", "repair", "connector_detach", "part_destroy" -> "part";
                case "subsystem_hit", "subsystem_disable" -> "subsystem";
                case "track_hit", "track_break" -> "track";
                case "vehicle_destroy" -> "vehicle";
                default -> "other";
            };
            node.setAttribute("data-scope", scopeType);
            Component scope = switch (scopeType) {
                case "part" -> MMLanguageRegistry.GUI_PDA_TAG_PART.translated();
                case "subsystem" -> MMLanguageRegistry.GUI_REWARD_SCOPE_SUBSYSTEM.translated();
                case "track" -> MMLanguageRegistry.GUI_PANEL_TRACKS.translated();
                case "vehicle" -> MMLanguageRegistry.GUI_REWARD_SCOPE_VEHICLE.translated();
                default -> Component.translatable(style.equals("kill") ? "stat.mobsButton" : "stat.generalButton");
            };
            node.querySelector(".reward-scope-label").setTextContent(scope.getString());
            node.querySelector(".reward-label").setTextContent(row.presentation.label.getString().strip());
            Element target = node.querySelector(".reward-target");
            target.setTextContent(row.presentation.target);
            toggle(target, "reward-hidden", row.presentation.target.isEmpty());
            Element count = node.querySelector(".reward-detail-count");
            count.setTextContent(row.count > 1 ? "\u00d7" + row.count : "");
            toggle(count, "reward-hidden", row.count < 2);
            node.querySelector(".reward-line-score").setTextContent("+" + row.score);
        }
        dirty = false;
    }

    /**
     * 将已合并的次数写入徽标右下角。次数与图标都不变时保留当前节点。
     *
     * @param badges 按战果优先级排列的徽标
     */
    private static void renderBadges(List<Badge> badges) {
        var counts = badges.stream().map(entries.badges::get).toList();
        if (renderedBadges.equals(badges) && renderedCounts.equals(counts)) return;

        // 让 AUI 在解析徽标时就收到文字；动态挂接的计数节点更新不会保留到渲染树。
        StringBuilder html = new StringBuilder();
        for (long count : counts) {
            html.append("<div class=\"reward-badge\"><img class=\"reward-badge-icon\" alt=\"\">")
                    .append("<span class=\"reward-badge-count");
            if (count >= 1000) html.append(" reward-long-count");
            html.append("\">\u00d7").append(count).append("</span></div>");
        }
        Element container = document.getElementById("reward-badges");
        container.setInnerHTML(html.toString());
        var images = container.querySelectorAll(".reward-badge-icon");
        for (int i = 0; i < badges.size(); i++) {
            images.get(i).setAttribute("src", badges.get(i).icon);
        }
        renderedBadges = badges;
        renderedCounts = counts;
    }

    private static Badge badge(Presentation presentation) {
        String style = presentation.style;
        String file = switch (style) {
            case "ricochet", "repair", "kill" -> style;
            case "blocked" -> "no-penetration";
            case "track_hit" -> "track-absorbed";
            case "subsystem_hit" -> "subsystem-hit";
            case "connector_detach" -> "connector-detach";
            case "subsystem_disable" -> "subsystem-paralyzed";
            case "part_destroy" -> "part-destroyed";
            case "track_break" -> "track-broken";
            case "vehicle_destroy" -> "vehicle-destroyed";
            case "experience" -> "exp";
            case "penetrated" -> "penetration";
            default -> "hit";
        };
        String icon = presentation.icon.isEmpty() ? "/machine_max/reward/icons/" + file + ".svg" : presentation.icon;
        return new Badge(style, icon);
    }

    private static int impact(String style) {
        return switch (style) {
            case "vehicle_destroy" -> 9;
            case "part_destroy", "kill" -> 8;
            case "subsystem_disable" -> 7;
            case "track_break", "connector_detach" -> 6;
            case "penetrated" -> 4;
            case "repair", "experience" -> 3;
            case "subsystem_hit", "track_hit" -> 2;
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
        var connector = subPart.connectorAt(connectorIndex);
        return connector != null && Language.getInstance().has(connector.getName())
                ? Component.translatable(connector.getName()).getString() : partName(subPartId);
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

    private static void toggle(Element element, String name, boolean enabled) {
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
        fadeAt = 0;
        pulse = false;
        dirty = true;
    }

    private static void reset() {
        if (document != null && !document.isDisposed()) document.remove();
        document = null;
        boundRoot = null;
        renderedBadges = List.of();
        renderedCounts = List.of();
        clearBanner();
    }
}
