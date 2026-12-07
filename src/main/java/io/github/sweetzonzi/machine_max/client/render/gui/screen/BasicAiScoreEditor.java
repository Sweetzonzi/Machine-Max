package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.ui.Tooltip;
import io.github.sweetzonzi.machine_max.client.render.gui.screen.BasicAiRelationsScreen.Choice;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicAiSubsystem.Settings;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetRelationRule.Selector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreRule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.TargetScoreTable;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

import static io.github.sweetzonzi.machine_max.client.render.gui.screen.BasicAiRelationsScreen.number;
import static io.github.sweetzonzi.machine_max.client.render.gui.screen.BasicAiRelationsScreen.text;
import static io.github.sweetzonzi.machine_max.client.render.gui.screen.BasicAiRelationsScreen.type;

/** The score draft survives document rebuilds; controls edit the same field shape accepted by the content Codec. */
final class BasicAiScoreEditor {
    private static final String ANY = Selector.Type.ANY.id();
    private final Runnable changed;
    private final Function<Selector.Type, List<Choice>> candidates;
    private final Function<Selector, Choice> describe;
    private final List<JsonObject> rules = new ArrayList<>();
    private final AiRuleList scoreRows = new AiRuleList(this::refresh, this::moveRule);
    private Document document;
    private Element root;
    private Element customPanel;
    private Element rulePanel;
    private Element heading;
    private Element nearestButton;
    private Element customButton;
    private Element resetButton;
    private Element addButton;
    private Element clearButton;
    private Element notice;
    private TargetScoreTable defaults;
    private TargetScoreTable validated;
    private String error = "";
    private boolean inherited = true;
    private boolean custom;
    private boolean waiting;
    private int selected = -1;
    private JsonObject picking;
    private List<Choice> choices = List.of();
    private String query = "";

    BasicAiScoreEditor(Runnable changed, Function<Selector.Type, List<Choice>> candidates,
                       Function<Selector, Choice> describe) {
        this.changed = changed;
        this.candidates = candidates;
        this.describe = describe;
    }

    void bind(Document document) {
        this.document = document;
        root = document.getElementById("score_section");
        customPanel = document.getElementById("score_custom_panel");
        rulePanel = document.getElementById("score_rules");
        heading = document.getElementById("score_heading");
        nearestButton = document.getElementById("score_nearest");
        customButton = document.getElementById("score_custom");
        resetButton = document.getElementById("score_reset");
        addButton = document.getElementById("score_add");
        clearButton = document.getElementById("score_clear");
        document.getElementById("score_actions_col").setTextContent(text("actions"));
        document.getElementById("score_order_col").setTextContent(text("order"));
        document.getElementById("score_type_col").setTextContent(text("score_type"));
        document.getElementById("score_condition_col").setTextContent(text("condition"));
        document.getElementById("score_effect_col").setTextContent(text("score_effect"));
        bindButton(nearestButton, text("score_nearest"), () -> {
            custom = false;
            inherited = false;
            selectRule(-1);
            refresh();
        });
        bindButton(customButton, text("custom"), () -> {
            if (custom) return;
            custom = true;
            refresh();
        });
        bindButton(resetButton, text("restore"), this::restore);
        bindButton(clearButton, text("clear"), () -> {
            loadRows(TargetScoreTable.EMPTY);
            edited();
        });
        addButton.setAttribute("aria-label", text("add"));
        Tooltip.bind(addButton, () -> text("add"), BasicAiRelationsScreen.TOOL_HINT);
        onAction(addButton, () -> {
            var rule = new JsonObject();
            resetTerm(rule, TargetScoreRule.Type.DISTANCE);
            rules.add(rule);
            custom = true;
            selectRule(rules.size() - 1);
            edited();
            scoreRows.reveal(selected);
        });
        render();
    }

    void load(TargetScoreTable defaults, Optional<TargetScoreTable> override) {
        this.defaults = defaults;
        inherited = override.isEmpty();
        loadRows(override.orElse(defaults));
        refresh();
    }

    void restore() {
        inherited = true;
        loadRows(defaults);
        refresh();
    }

    private void loadRows(TargetScoreTable table) {
        rules.clear();
        TargetScoreTable.CODEC.encodeStart(JsonOps.INSTANCE, table).getOrThrow().getAsJsonArray()
                .forEach(rule -> rules.add(rule.getAsJsonObject()));
        custom = !rules.isEmpty();
        selectRule(-1);
    }

    void setWaiting(boolean waiting) {
        if (this.waiting == waiting) return;
        this.waiting = waiting;
        render();
    }

    boolean inherited() { return inherited; }

    boolean isDragging() { return scoreRows.isDragging(); }

    boolean cancelDrag() { return scoreRows.cancelDrag(); }

    void resetDrag() { scoreRows.resetDrag(); }

    void updateDrag(long window) { scoreRows.update(window); }

    boolean valid() { return error.isEmpty(); }

    Optional<TargetScoreTable> override() {
        return inherited ? Optional.empty() : Optional.ofNullable(validated);
    }

    boolean closePicker() {
        if (picking == null) return false;
        picking = null;
        render();
        return true;
    }

    private void refresh() {
        validate();
        render();
        changed.run();
    }

    private void edited() {
        inherited = false;
        refresh();
    }

    private void validate() {
        error = "";
        validated = null;
        if (!inherited && !custom) {
            validated = TargetScoreTable.EMPTY;
        } else if (!inherited) {
            JsonArray table = new JsonArray();
            for (int index = 0; index < rules.size(); index++) {
                var rule = rules.get(index).deepCopy();
                for (String field : fields(scoreType(rule))) {
                    try {
                        double number = Double.parseDouble(rule.get(field).getAsString().strip());
                        if (!Double.isFinite(number)) throw new NumberFormatException();
                        rule.addProperty(field, number);
                    } catch (NumberFormatException failure) {
                        error = text("score_number_error", index + 1, fieldLabel(scoreType(rule), field));
                        updateNotice();
                        return;
                    }
                }
                table.add(rule);
            }
            var parsed = TargetScoreTable.CODEC.parse(JsonOps.INSTANCE, table);
            validated = parsed.result().orElse(null);
            if (validated == null) {
                error = parsed.error().orElseThrow().message();
            } else if (!Settings.validScoreOverride(validated)) {
                error = text("invalid_targeting");
            }
        }
        updateNotice();
    }

    private void updateNotice() {
        if (notice != null) notice.setTextContent(error);
    }

    private void render() {
        if (root == null) return;
        root.setAttribute("style", defaults == null ? "display:none" : "");
        customPanel.setAttribute("style", custom ? "" : "display:none");
        scoreRows.begin(document, rulePanel);
        notice = null;
        if (defaults == null) return;
        String label = text("score_heading", custom ? rules.size() : 0);
        heading.setTextContent(label);
        resetButton.setAttribute("aria-label", label + " · " + text("restore"));
        nearestButton.setAttribute("aria-pressed", Boolean.toString(!custom));
        customButton.setAttribute("aria-pressed", Boolean.toString(custom));
        nearestButton.setDisabled(waiting);
        customButton.setDisabled(waiting);
        updateResetButton();
        addButton.setDisabled(waiting || rules.size() >= TargetScoreTable.MAX_RULES);
        clearButton.setDisabled(waiting || (!inherited && !custom && rules.isEmpty()));
        if (!custom) return;
        if (rules.isEmpty()) {
            node(rulePanel, "div", "notice", text("empty"));
            return;
        }
        for (int index = 0; index < rules.size(); index++) {
            int row = index;
            var rule = rules.get(row);
            boolean expanded = selected == row;
            var entry = scoreRows.add(row, rules.size(), expanded, waiting, "score-rule", () -> {
                selectRule(selected == row ? -1 : row);
                render();
            }, this::removeRule);
            var item = entry.summary();
            node(item, "span", "order", number(row));
            node(item, "span", "score-kind", text("score_" + scoreType(rule).id()));
            node(item, "span", "condition", conditionSummary(rule.getAsJsonObject("condition")));
            var effect = node(item, "span", "score-effect rule-relation", effectSummary(rule));
            if (expanded) renderRule(entry.card(), rule, effect);
        }
        notice = node(rulePanel, "div", "notice", error);
    }

    private void updateResetButton() {
        boolean defaultCustom = !defaults.rules().isEmpty();
        resetButton.setDisabled(waiting || (inherited && custom == defaultCustom));
    }

    private void selectRule(int row) {
        selected = row;
        picking = null;
    }

    private void moveRule(int from, int to) {
        rules.add(to, rules.remove(from));
        selected = AiRuleList.selectionAfterMove(selected, from, to);
        inherited = false;
        validate();
        changed.run();
    }

    private void removeRule(int index) {
        rules.remove(index);
        if (selected == index) selectRule(-1);
        else if (selected > index) selected--;
        if (rules.isEmpty()) custom = false;
        edited();
    }

    private void renderRule(Element parent, JsonObject rule, Element effect) {
        var editor = node(parent, "div", "score-editor", "");
        var termTypes = new LinkedHashMap<String, String>();
        for (var kind : TargetScoreRule.Type.values()) termTypes.put(kind.id(), text("score_" + kind.id()));
        select(editor, text("score_type"), termTypes, scoreType(rule).id(), key -> {
            resetTerm(rule, TargetScoreRule.Type.byId(key));
            edited();
        });
        var operations = new LinkedHashMap<String, String>();
        for (var kind : TargetScoreRule.Operation.values()) operations.put(kind.id(), text("score_" + kind.id()));
        select(editor, text("score_operation"), operations, operation(rule), key -> {
            rule.addProperty("operation", key);
            edited();
        });
        var scoreType = scoreType(rule);
        for (String field : fields(scoreType)) {
            String label = fieldLabel(scoreType, field);
            node(editor, "div", "field-label", label);
            var input = node(editor, "input", "", "");
            input.setAttribute("type", "text");
            input.setAttribute("aria-label", label);
            input.setValue(rule.get(field).getAsString());
            input.setDisabled(waiting);
            input.addEventListener("input", event -> {
                if (waiting) return;
                if (rule.get(field).getAsString().equals(input.getValue())) return;
                rule.addProperty(field, input.getValue());
                inherited = false;
                validate();
                effect.setTextContent(effectSummary(rule));
                updateResetButton();
                changed.run();
            });
        }
        var actions = node(editor, "div", "score-actions", "");
        var condition = rule.getAsJsonObject("condition");
        if (condition == null) {
            button(actions, text("score_add_condition"), () -> { rule.add("condition", condition(ANY)); edited(); })
                    .setDisabled(waiting || allNodes() >= TargetScoreTable.MAX_CONDITION_NODES);
        } else {
            button(actions, text("score_remove_condition"), () -> { rule.remove("condition"); picking = null; edited(); });
        }
        if (condition != null) renderCondition(editor, condition, 1, null);
        if (picking != null) renderPicker(editor);
    }

    private void renderCondition(Element parent, JsonObject condition, int depth, Runnable remove) {
        var group = node(parent, "div", "score-condition", "");
        String current = condition.get("type").getAsString();
        var types = new LinkedHashMap<String, String>();
        for (var kind : Selector.Type.values()) types.put(kind.id(), type(kind));
        int availableNodes = TargetScoreTable.MAX_CONDITION_NODES - allNodes() + countNodes(condition) - 1;
        for (String kind : List.of("and", "or", "not")) {
            if (current.equals(kind) || depth < TargetScoreRule.MAX_CONDITION_DEPTH
                    && availableNodes >= (kind.equals("not") ? 1 : TargetScoreRule.MIN_BRANCHES)) {
                types.put(kind, text("score_" + kind));
            }
        }
        select(group, text("type"), types, current, key -> {
            if (key.equals(current)) return;
            if (!((current.equals("and") || current.equals("or")) && (key.equals("and") || key.equals("or")))) {
                condition.keySet().clear();
                var replacement = condition(key);
                replacement.entrySet().forEach(entry -> condition.add(entry.getKey(), entry.getValue()));
            } else {
                condition.addProperty("type", key);
            }
            picking = null;
            edited();
        });
        if (remove != null) button(group, text("score_remove_condition"), remove);
        switch (current) {
            case "and", "or" -> {
                var children = condition.getAsJsonArray("conditions");
                for (int index = 0; index < children.size(); index++) {
                    int child = index;
                    renderCondition(group, children.get(child).getAsJsonObject(), depth + 1,
                            children.size() <= TargetScoreRule.MIN_BRANCHES ? null : () -> {
                                children.remove(child);
                                picking = null;
                                edited();
                            });
                }
                button(group, text("score_add_condition"), () -> { children.add(condition(ANY)); edited(); })
                        .setDisabled(waiting || depth >= TargetScoreRule.MAX_CONDITION_DEPTH
                                || children.size() >= TargetScoreRule.MAX_BRANCHES || allNodes() >= TargetScoreTable.MAX_CONDITION_NODES);
            }
            case "not" -> renderCondition(group, condition.getAsJsonObject("condition"), depth + 1, null);
            case "any" -> { }
            default -> {
                var selectorType = Selector.TYPE_CODEC.parse(JsonOps.INSTANCE, condition.get("type")).getOrThrow();
                button(group, selectorSummary(condition, selectorType), () -> {
                    picking = condition;
                    choices = candidates.apply(selectorType);
                    query = "";
                    render();
                });
            }
        }
    }

    private void renderPicker(Element editor) {
        var group = node(editor, "div", "score-condition", "");
        button(group, text("back"), this::closePicker);
        var input = node(group, "input", "", "");
        input.setAttribute("type", "text");
        input.setPlaceholder(text("search"));
        input.setValue(query);
        input.setDisabled(waiting);
        var results = node(group, "div", "choices score-choices", "");
        input.addEventListener("input", event -> { query = input.getValue(); pickerResults(results); });
        pickerResults(results);
    }

    private void pickerResults(Element results) {
        results.setInnerHTML("");
        String filter = query.strip().toLowerCase(Locale.ROOT);
        var matching = choices.stream().filter(choice -> choice.matches(filter)).toList();
        for (var choice : matching) {
            var value = choice.selector();
            var candidate = button(results, (choice.label() + " " + choice.tagId()).strip(), () -> {
                if (picking == null) return;
                var fields = Selector.codecFor(value.type()).codec().encodeStart(JsonOps.INSTANCE, value)
                        .getOrThrow().getAsJsonObject();
                fields.entrySet().forEach(entry -> picking.add(entry.getKey(), entry.getValue()));
                picking = null;
                edited();
            });
            candidate.setAttribute("class", "candidate");
        }
        if (matching.isEmpty()) node(results, "div", "notice", text("no_choices"));
        results.setScrollTop(0);
    }

    private int allNodes() {
        return rules.stream().filter(rule -> rule.has("condition"))
                .mapToInt(rule -> countNodes(rule.getAsJsonObject("condition"))).sum();
    }

    private static int countNodes(JsonObject condition) {
        int count = 1;
        if (condition.has("conditions")) {
            for (var child : condition.getAsJsonArray("conditions")) count += countNodes(child.getAsJsonObject());
        }
        if (condition.has("condition")) count += countNodes(condition.getAsJsonObject("condition"));
        return count;
    }

    private static JsonObject condition(String kind) {
        var result = new JsonObject();
        result.addProperty("type", kind);
        if (kind.equals("not")) result.add("condition", condition(ANY));
        if (kind.equals("and") || kind.equals("or")) {
            var children = new JsonArray();
            for (int i = 0; i < TargetScoreRule.MIN_BRANCHES; i++) children.add(condition(ANY));
            result.add("conditions", children);
        }
        return result;
    }

    private static void resetTerm(JsonObject rule, TargetScoreRule.Type type) {
        rule.keySet().removeIf(key -> !key.equals("operation") && !key.equals("condition"));
        rule.addProperty("type", type.id());
        for (String key : fields(type)) {
            double initial = switch (key) {
                case "start_at" -> 32;
                case "full_at" -> 8;
                default -> 0;
            };
            rule.addProperty(key, initial);
        }
    }

    private static TargetScoreRule.Type scoreType(JsonObject rule) {
        return TargetScoreRule.Type.byId(rule.get("type").getAsString());
    }

    private static String operation(JsonObject rule) {
        return rule.has("operation") ? rule.get("operation").getAsString() : "add";
    }

    private String conditionSummary(JsonObject condition) {
        if (condition == null) return type(Selector.Type.ANY);
        String key = condition.get("type").getAsString();
        return switch (key) {
            case "and", "or" -> text("score_" + key) + " (" + condition.getAsJsonArray("conditions").size() + ")";
            case "not" -> text("score_not") + " · " + conditionSummary(condition.getAsJsonObject("condition"));
            default -> selectorSummary(condition, Selector.TYPE_CODEC.parse(JsonOps.INSTANCE, condition.get("type")).getOrThrow());
        };
    }

    private String selectorSummary(JsonObject condition, Selector.Type type) {
        return Selector.codecFor(type).codec().parse(JsonOps.INSTANCE, condition).result().map(selector -> {
            var choice = describe.apply(selector);
            if (!choice.tagId().isEmpty()) return choice.tagId();
            return choice.label().equals(text("unavailable"))
                    ? choice.label() + " · " + TargetScoreRule.selectorValue(selector) : choice.label();
        }).orElseGet(() -> text("choose_object"));
    }

    static String effectSummary(JsonObject rule) {
        var amplitudes = switch (scoreType(rule)) {
            case DIRECTION -> List.of("approaching", "lateral", "receding");
            case CLOSING_SPEED -> List.of("approaching", "receding");
            default -> List.of("value");
        };
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (String field : amplitudes) {
            double value;
            try { value = Double.parseDouble(rule.get(field).getAsString().strip()); }
            catch (NumberFormatException ignored) { return "–"; }
            if (!Double.isFinite(value)) return "–";
            min = Math.min(min, value);
            max = Math.max(max, value);
        }
        boolean percent = operation(rule).equals("multiply");
        if (min == max) return signedAmount(min, percent);
        if (min == -max) return "±" + magnitude(max, percent);
        return signedAmount(min, percent) + " ~ " + signedAmount(max, percent);
    }

    private static String signedAmount(double value, boolean percent) {
        return (value > 0.0 ? "+" : value < 0.0 ? "-" : "") + magnitude(Math.abs(value), percent);
    }

    private static String magnitude(double value, boolean percent) {
        var number = BigDecimal.valueOf(value).scaleByPowerOfTen(percent ? 2 : 0)
                .round(new MathContext(4)).stripTrailingZeros();
        String digits = number.precision() - number.scale() > 6 || number.scale() > 6
                ? number.toString() : number.toPlainString();
        return digits + (percent ? "%" : "");
    }

    private static String fieldLabel(TargetScoreRule.Type type, String field) {
        return text(type == TargetScoreRule.Type.CLOSING_SPEED && field.equals("full_at") ? "score_speed_at" : "score_" + field);
    }

    private static List<String> fields(TargetScoreRule.Type type) {
        return switch (type) {
            case CONSTANT -> List.of("value");
            case DISTANCE -> List.of("start_at", "full_at", "value");
            case DIRECTION -> List.of("approaching", "lateral", "receding");
            case CLOSING_SPEED -> List.of("full_at", "approaching", "receding");
            case MAX_HEALTH -> List.of("min", "value");
        };
    }

    private Element button(Element parent, String label, Runnable action) {
        var button = node(parent, "button", "", "");
        button.setDisabled(waiting);
        bindButton(button, label, action);
        return button;
    }

    private void bindButton(Element button, String label, Runnable action) {
        button.setTextContent(label);
        onAction(button, action);
    }

    private void onAction(Element button, Runnable action) {
        button.addEventListener("click", event -> { if (!waiting && !button.isDisabled() && !isDragging()) action.run(); });
    }

    private void select(Element parent, String label, Map<String, String> options, String current, Consumer<String> change) {
        node(parent, "div", "field-label", label);
        var select = node(parent, "select", "", "");
        select.setAttribute("aria-label", label);
        options.forEach((key, name) -> node(select, "option", "", name).setAttribute("value", key));
        select.setValue(current);
        select.setDisabled(waiting);
        select.addEventListener("change", event -> {
            if (!waiting && !current.equals(select.getValue())) change.accept(select.getValue());
        });
    }

    private Element node(Element parent, String tag, String classes, String content) {
        var element = document.createElement(tag);
        if (!classes.isEmpty()) element.setAttribute("class", classes);
        if (!content.isEmpty()) element.setTextContent(content);
        // AUI can replace a generic element with its tag-specific instance on insertion.
        return parent.appendChild(element);
    }
}
