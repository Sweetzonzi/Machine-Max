package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.init.Node;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.network.chat.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.github.sweetzonzi.machine_max.client.render.gui.hud.RewardBannerMotion.*;
import static io.github.sweetzonzi.machine_max.client.render.gui.hud.RewardBannerOverlay.*;
import static io.github.sweetzonzi.machine_max.client.render.gui.research.ResearchHtml.escape;

/** AUI 横幅表现层。外层节点负责布局挪位，内层负责弹跳、闪光及退场，避免多个 transform 互相覆盖。 */
final class RewardBannerView {
    private static final long MOVE_MS = 200;
    private static final long BADGE_MS = 240;
    private static final long COUNT_MS = 160;
    private static final long ROW_MS = 220;
    private static final long TIER_MS = 160;

    private final Document document;
    private final Element root, head, icons, lines, total, scoreBlock;
    private final Map<Badge, BadgeView> badgeViews = new LinkedHashMap<>();
    private final Map<Object, RowView> rowViews = new LinkedHashMap<>();
    private List<Badge> badgeOrder = List.of();
    private List<Object> rowOrder = List.of();
    private int scoreDigits;
    private RewardBannerLayout layout;
    private double headerHeight;
    private long shownScore = -1;
    private long tierAt;
    private double tierFrom = 30, tierTo = 30;

    RewardBannerView(Document document, Element root) {
        this.document = document;
        this.root = root;
        head = document.getElementById("reward-head");
        icons = document.getElementById("reward-badges");
        lines = document.getElementById("reward-lines");
        total = document.getElementById("reward-total");
        scoreBlock = document.getElementById("reward-score-block");
    }

    boolean isBoundTo(Element root) {
        return this.root == root;
    }

    /**
     * 在结构或数据变化时增量更新 DOM；位置由固定尺寸的布局模型计算，不强制 AUI 提交几何。
     *
     * @param entries 当前横幅的累计数据与可见事件
     * @param now 单调毫秒时钟
     */
    void refresh(BannerEntries entries, long now) {
        var badges = entries.badgeOrder();
        var rows = entries.visibleRows();
        var keys = rows.stream().map(Row::key).toList();
        String strongest = entries.strongestBadge().style();
        int digits = Long.toString(entries.score).length();
        double size = scoreSize(strongest, digits);
        if (!strongest.equals(root.getAttribute("data-reward"))) root.setAttribute("data-reward", strongest);
        updateScoreLayout(entries.score, digits, size, now);

        Node cursor = icons.getFirstChild();
        for (Badge badge : badges) {
            long count = entries.badges.get(badge);
            BadgeView view = badgeViews.get(badge);
            if (view == null) {
                view = new BadgeView(badge, count, now);
                badgeViews.put(badge, view);
            } else view.update(count, now);
            cursor = place(icons, view.slot.node, cursor);
        }

        rowViews.entrySet().removeIf(entry -> {
            if (keys.contains(entry.getKey())) return false;
            lines.removeChild(entry.getValue().slot.node);
            return true;
        });
        cursor = lines.getFirstChild();
        for (Row row : rows) {
            RowView view = rowViews.get(row.key());
            if (view == null) {
                view = new RowView(row, now);
                rowViews.put(row.key(), view);
            } else view.update(row, now);
            cursor = place(lines, view.slot.node, cursor);
        }

        boolean structuralChange = !badgeOrder.equals(badges) || !rowOrder.equals(keys);
        badgeOrder = badges;
        rowOrder = keys;
        arrange(now, structuralChange);
    }

    private static Node place(Element parent, Element child, Node cursor) {
        if (child != cursor) parent.insertBefore(child, cursor);
        return child.getNextSibling();
    }

    private static double scoreSize(String style, int digits) {
        return digits > 7 ? 15 : switch (impact(style)) {
            case 0, 1 -> 24;
            case 2, 3, 4, 5 -> 30;
            case 6, 7 -> 32;
            case 8 -> 35;
            default -> 37;
        };
    }

    /** 以最终数字的位数占位，滚分及同位数更新时都不改变左侧图标的布局。 */
    private void updateScoreLayout(long score, int digits, double size, long now) {
        scoreDigits = digits;
        if (tierTo != size) {
            tierFrom = tierSize(now);
            tierTo = size;
            tierAt = now;
        }
        style(total, "font-size", px(size));
        toggle(total, "reward-zero", score == 0);
    }

    private double tierSize(long now) {
        return tierFrom + (tierTo - tierFrom) * easeOut(now, tierAt, TIER_MS);
    }

    /** 由逻辑视口、总分位数及固定槽尺寸直接求布局目标；退场时只推进实际可见行高。 */
    private void arrange(long now, boolean structuralChange) {
        var viewport = document.getViewportSize();
        RewardBannerLayout next = RewardBannerLayout.of(viewport.width(), viewport.height(), scoreDigits, tierTo);
        boolean resized = !next.equals(layout);
        double nextHeaderHeight = next.headerHeight(badgeOrder.size());
        if (structuralChange || resized) {
            style(root, "width", px(next.width()));
            style(scoreBlock, "width", px(next.scoreWidth()));
            style(head, "height", px(nextHeaderHeight));
            for (int i = 0; i < badgeOrder.size(); i++) {
                var p = next.badgePosition(i, badgeOrder.size());
                badgeViews.get(badgeOrder.get(i)).slot.position(p.x(), p.y(), now, true, 0);
            }
        }
        // 每行的位置由其上方的可见高度决定，不需要读 getOffsetHeight。
        double y = 0;
        for (Object key : rowOrder) {
            RowView view = rowViews.get(key);
            view.slot.position(0, y, now, structuralChange || resized, headerHeight - nextHeaderHeight);
            y += view.visibleHeight(now, next.rowHeight());
        }
        style(lines, "height", px(y));
        layout = next;
        headerHeight = nextHeaderHeight;
    }

    /** 每帧仅采样仍在变化的属性，已经结束的动画不再产生样式写入。 */
    void animate(RewardBannerMotion motion, long now) {
        arrange(now, false);
        double visibility = motion.visibility(now);
        style(root, "opacity", number(visibility));
        style(root, "transform", translate(12 * (1 - visibility), 0));
        long score = motion.displayedScore(now);
        if (shownScore != score) {
            total.setTextContent(Long.toString(score));
            shownScore = score;
        }
        double pulse = motion.scorePulse(now);
        style(total, "transform", scale(tierSize(now) / tierTo * (1 + .10 * pulse)));
        style(total, "filter", "brightness(" + number(1 + .35 * pulse) + ")");
        badgeViews.values().forEach(v -> v.animate(now));
        rowViews.values().forEach(v -> v.animate(now, layout.rowHeight()));
    }

    void clear() {
        if (badgeViews.isEmpty() && rowViews.isEmpty()) return;
        if (!badgeViews.isEmpty()) icons.setInnerHTML("");
        if (!rowViews.isEmpty()) lines.setInnerHTML("");
        badgeViews.clear();
        rowViews.clear();
        badgeOrder = List.of();
        rowOrder = List.of();
        scoreDigits = 0;
        total.setTextContent("0");
        layout = null;
        headerHeight = 0;
        shownScore = -1;
        tierAt = 0;
        tierFrom = tierTo = 30;
    }

    /** 布局槽只负责平滑位移；新目标到来时从时间轴上的当前位置续接。 */
    private static final class Slot {
        final Element node;
        private boolean positioned;
        private double x, y;
        private double dx, dy;
        private long movedAt;

        Slot(Element node) {
            this.node = node;
        }

        void position(double nextX, double nextY, long now, boolean smooth, double parentDeltaY) {
            if (positioned && smooth && (x != nextX || y != nextY || parentDeltaY != 0)) {
                double remain = 1 - easeOut(now, movedAt, MOVE_MS);
                dx = x + dx * remain - nextX;
                dy = y + dy * remain - nextY + parentDeltaY;
                movedAt = now;
            }
            x = nextX;
            y = nextY;
            positioned = true;
        }

        void animate(long now) {
            double remain = 1 - easeOut(now, movedAt, MOVE_MS);
            style(node, "transform", translate(x + dx * remain, y + dy * remain));
        }
    }

    private final class BadgeView {
        final Slot slot;
        final Element visual, countNode;
        final long born;
        long count, bumpedAt;

        BadgeView(Badge badge, long count, long now) {
            this.count = count;
            born = bumpedAt = now;
            // AUI 解析初始 markup 时即建立数字文本节点，后续只更新角标内容，不重建整个徽标。
            slot = new Slot(document.createHTML("<div class=\"reward-badge-slot\"><div class=\"reward-badge\">"
                    + "<img class=\"reward-badge-icon\" alt=\"\"><span class=\"reward-badge-count\">\u00d7"
                    + count + "</span></div></div>"));
            visual = slot.node.querySelector(".reward-badge");
            visual.querySelector(".reward-badge-icon").setAttribute("src", badge.icon());
            countNode = visual.querySelector(".reward-badge-count");
            toggle(countNode, "reward-long-count", count >= 1000);
        }

        void update(long next, long now) {
            if (count == next) return;
            count = next;
            bumpedAt = now;
            countNode.setInnerHTML("\u00d7" + count);
            toggle(countNode, "reward-long-count", count >= 1000);
        }

        void animate(long now) {
            slot.animate(now);
            double enter = 1 - easeOut(now, born, BADGE_MS);
            double flash = 1 - easeOut(now, bumpedAt, bumpedAt == born ? BADGE_MS : 180);
            style(visual, "transform", scale(1 + .45 * enter));
            style(visual, "background-color", "rgba(" + Math.round(6 + 99 * flash) + ", "
                    + Math.round(10 + 135 * flash) + ", " + Math.round(11 + 125 * flash) + ", .45)");
            style(countNode, "transform", scale(1 + .4 * (1 - easeOut(now, bumpedAt, COUNT_MS))));
        }
    }

    private final class RowView {
        final Slot slot;
        final Element visual;
        final long born;
        private Element countNode;
        private Row row;
        private long bumpedAt;

        RowView(Row row, long now) {
            born = now;
            slot = new Slot(document.createHTML("<div class=\"reward-row-slot\"><div class=\"reward-row\"></div></div>"));
            visual = slot.node.querySelector(".reward-row");
            update(row, now);
        }

        void update(Row next, long now) {
            if (next.equals(row)) return;
            row = next;
            bumpedAt = now;
            String rewardStyle = row.presentation().style();
            String scope = switch (rewardStyle) {
                case "hit", "ricochet", "blocked", "penetrated", "repair", "connector_detach", "part_destroy" -> "part";
                case "subsystem_hit", "subsystem_disable" -> "subsystem";
                case "track_hit", "track_break" -> "track";
                case "vehicle_destroy" -> "vehicle";
                case "entity_hit", "kill" -> "entity";
                default -> "other";
            };
            Component scopeLabel = switch (scope) {
                case "part" -> MMLanguageRegistry.GUI_PDA_TAG_PART.translated();
                case "subsystem" -> MMLanguageRegistry.GUI_REWARD_SCOPE_SUBSYSTEM.translated();
                case "track" -> MMLanguageRegistry.GUI_PANEL_TRACKS.translated();
                case "vehicle" -> MMLanguageRegistry.GUI_REWARD_SCOPE_VEHICLE.translated();
                case "entity" -> Component.translatable("stat.mobsButton");
                default -> Component.translatable("stat.generalButton");
            };
            visual.setAttribute("data-reward", rewardStyle);
            visual.setAttribute("data-scope", scope);
            // 文案已由收包时的 resolver 本地化；转义后交付给 AUI，保留外层行节点及其动画。
            String target = row.presentation().target();
            visual.setInnerHTML("<span class=\"reward-scope\"><span class=\"reward-scope-mark\"></span>"
                    + "<span class=\"reward-scope-label\">" + escape(scopeLabel.getString()) + "</span></span>"
                    + "<span class=\"reward-detail\"><span class=\"reward-label\">"
                    + escape(row.presentation().label().getString().strip()) + "</span>"
                    + (target.isEmpty() ? "" : "<span class=\"reward-target\">" + escape(target) + "</span>")
                    + (row.count() < 2 ? "" : "<span class=\"reward-detail-count\">\u00d7" + row.count() + "</span>")
                    + "</span><span class=\"reward-line-score\">+" + row.score() + "</span>");
            countNode = visual.querySelector(".reward-detail-count");
        }

        /**
         * 在客户端渲染帧采样本行的退场曲线。
         *
         * @param now 当前单调毫秒时间
         * @return 退场进度，停留时为 0，完全消失时为 1
         */
        private double exitProgress(long now) {
            return progress(now, row.fadeAt(), FADE_MS);
        }

        double visibleHeight(long now, int rowHeight) {
            return rowHeight * (1 - exitProgress(now));
        }

        /**
         * 在客户端渲染帧更新本行的动效与裁剪尺寸。
         *
         * @param now 当前单调毫秒时间
         * @param rowHeight 未裁剪的行高，单位为 CSS 逻辑像素
         */
        void animate(long now, int rowHeight) {
            slot.animate(now);
            double enter = easeOut(now, born, ROW_MS);
            double exit = exitProgress(now);
            style(visual, "transform", translate(-14 * (1 - enter), 0));
            style(visual, "opacity", number(enter * (1 - exit)));
            style(visual, "background-color", "rgba(180, 218, 209, " + number(.16 * (1 - easeOut(now, bumpedAt, ROW_MS))) + ")");
            if (countNode != null) style(countNode, "transform", scale(1 + .25 * (1 - easeOut(now, bumpedAt, COUNT_MS))));
            // 汇总行在淡出中被刷新时恢复完整高度，并和其它行的位移使用同一条曲线。
            style(slot.node, "overflow", exit > 0 ? "hidden" : "visible");
            style(slot.node, "height", px(visibleHeight(now, rowHeight)));
        }
    }

    private static void style(Element node, String property, String value) {
        // 避免暴露可变 Style 对象，否则 AUI 会在后续样式读取时反射扫描全部旧式字段。
        if (!value.equals(node.getInlineStylePropertyValue(property))) node.setInlineStyleProperty(property, value);
    }

    private static String number(double value) {
        return Double.toString(Math.round(value * 1000) / 1000.0);
    }

    private static String px(double value) { return number(value) + "px"; }
    private static String scale(double value) { return "scale(" + number(value) + ")"; }
    private static String translate(double x, double y) { return "translate(" + px(x) + ", " + px(y) + ")"; }
}
