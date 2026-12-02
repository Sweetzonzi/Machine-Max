"use strict";

const $ = (id) => document.getElementById(id);
const list = $("rows");
const query = $("query");
const candidates = $("candidates");
const number = (index) => String(index + 1).padStart(2, "0");

const types = {
    entity_type: { label: "实体类型", field: "id", choices: [
        ["minecraft:player", "玩家"], ["minecraft:villager", "村民"],
        ["minecraft:wandering_trader", "流浪商人"], ["minecraft:iron_golem", "铁傀儡"],
        ["minecraft:allay", "悦灵"], ["minecraft:piglin", "猪灵"],
        ["minecraft:skeleton", "骷髅"], ["minecraft:wolf", "狼"], ["minecraft:zombie", "僵尸"],
    ] },
    entity_type_tag: { label: "实体类型标签", field: "id", choices: [
        ["minecraft:raiders", "袭击者"], ["minecraft:undead", "亡灵"],
        ["minecraft:arthropod", "节肢动物"], ["minecraft:aquatic", "水生生物"],
    ] },
    team: { label: "计分板队伍", field: "name", choices: [
        ["red", "红队"], ["blue", "蓝队"], ["workshop", "维护组"],
    ] },
    hostility: { label: "原版生物倾向", field: "value", choices: [
        ["enemy", "敌对生物"], ["neutral", "中立生物"], ["passive", "被动生物"],
    ] },
    any: { label: "任意目标" },
};
const relations = { hostile: "敌对", friendly: "友方", neutral: "中立", unknown: "未知" };

// 车体内容包的默认表；候选是浏览器本地样例，不读取游戏注册表。
const defaults = [
    { type: "entity_type", relation: "hostile", id: "minecraft:player" },
    { type: "entity_type", relation: "hostile", id: "minecraft:villager" },
    { type: "entity_type", relation: "hostile", id: "minecraft:wandering_trader" },
    { type: "entity_type", relation: "hostile", id: "minecraft:iron_golem" },
    { type: "hostility", relation: "hostile", value: "enemy" },
];

// null 继承内容包，[] 是显式空表。应用只提交到本页的模拟实例。
let saved = null;
let draft = null;
let selected = 0;
let picking = false;
let notice = "";

const rules = () => draft ?? defaults;
const editable = () => (draft ??= structuredClone(defaults));
const dirty = () => JSON.stringify(draft) !== JSON.stringify(saved);
const activeRule = () => rules()[selected];
const complete = (rule) => !types[rule.type].field || Boolean(rule[types[rule.type].field]);

function describe(rule) {
    const { label, field, choices } = types[rule.type];
    if (!field) return [label];
    const value = rule[field];
    if (!value) return [`待选 · ${label}`];
    const hit = choices.find(([id]) => id === value);
    return [hit?.[1] ?? "当前不可用", rule.type === "entity_type_tag" ? `#${value}` : ""];
}

function detail(primary, secondary) {
    const name = document.createElement("strong");
    name.textContent = primary;
    if (!secondary) return [name];
    const id = document.createElement("small");
    id.className = "mono";
    id.textContent = secondary;
    id.title = secondary;
    return [name, id];
}

function renderRows() {
    const scroll = list.scrollTop;
    list.replaceChildren(...rules().map((rule, index) => {
        const item = document.createElement("li");
        const row = document.createElement("button");
        row.type = "button";
        row.className = "rule-row";
        row.dataset.index = index;
        row.setAttribute("aria-pressed", String(index === selected));
        const ordinal = document.createElement("span");
        ordinal.className = "mono ordinal";
        ordinal.textContent = number(index);
        const condition = document.createElement("span");
        condition.className = "condition";
        condition.append(...detail(...describe(rule)));
        const relation = document.createElement("span");
        relation.className = "rule-relation";
        relation.dataset.relation = rule.relation;
        const swatch = document.createElement("span");
        swatch.className = "swatch";
        swatch.setAttribute("aria-hidden", "true");
        relation.append(swatch, relations[rule.relation]);
        row.append(ordinal, condition, relation);
        item.append(row);
        return item;
    }));
    list.scrollTop = scroll;
    $("empty").hidden = rules().length > 0;
}

function renderInspector() {
    const rule = activeRule();
    $("inspector-title").textContent = picking ? `选择${types[rule.type].label}` : rule ? `规则 ${number(selected)}` : "规则详情";
    $("inspector").hidden = !rule;
    $("row-actions").hidden = !rule || picking;
    $("editor").hidden = !rule || picking;
    $("picker").hidden = !picking;
    $("back").hidden = !picking;
    if (!rule) return;

    $("up").disabled = selected === 0;
    $("down").disabled = selected === rules().length - 1;
    $("type").value = rule.type;
    $("parameter").hidden = !types[rule.type].field;
    $("value").replaceChildren(...detail(...describe(rule)));
    $("relation").value = rule.relation;
    $("relation-swatch").dataset.relation = rule.relation;
}

function renderFooter() {
    const changed = dirty();
    const valid = rules().every(complete);
    $("source").textContent = draft === null ? "内容包默认" : "实例覆盖";
    $("restore").disabled = draft === null;
    $("clear").disabled = draft?.length === 0;
    $("cancel").disabled = !changed;
    $("apply").disabled = !changed || !valid;
    const status = $("status");
    status.dataset.tone = changed ? "pending" : "idle";
    const message = !valid ? "匹配对象未选定" : changed ?
        (draft === null ? "待恢复默认" : draft.length === 0 ? "待应用空表" : "有未应用修改") : notice;
    if (status.textContent !== message) status.textContent = message;
}

function render() {
    renderRows();
    renderInspector();
    renderFooter();
}

function renderCandidates() {
    const rule = activeRule();
    const { field, choices } = types[rule.type];
    const isTag = rule.type === "entity_type_tag";
    const term = query.value.trim().toLowerCase();
    const results = choices.filter(([id, name]) => name.toLowerCase().includes(term) ||
        (isTag && `#${id}`.toLowerCase().includes(term)));
    candidates.replaceChildren(...results.map(([id, name]) => {
        const button = document.createElement("button");
        button.type = "button";
        button.className = "candidate";
        button.dataset.value = id;
        button.setAttribute("aria-pressed", String(id === rule[field]));
        const text = document.createElement("span");
        text.className = "candidate-text";
        text.append(...detail(name, isTag ? `#${id}` : ""));
        button.append(text);
        return button;
    }));
    candidates.scrollTop = 0;
    $("candidate-count").textContent = results.length ? `${results.length} 项候选` : "无符合的候选";
}

function setOptions(select, items) {
    select.replaceChildren(...Object.entries(items).map(([value, label]) => new Option(label, value)));
}

function closePicker() {
    picking = false;
    renderInspector();
    $("choose").focus();
}

function move(offset) {
    const next = selected + offset;
    if (next < 0 || next >= rules().length) return;
    const working = editable();
    [working[selected], working[next]] = [working[next], working[selected]];
    selected = next;
    render();
    list.querySelector('[aria-pressed="true"]').scrollIntoView({ block: "nearest" });
    if (offset < 0 && $("up").disabled) $("down").focus();
    if (offset > 0 && $("down").disabled) $("up").focus();
}

list.addEventListener("click", (event) => {
    const row = event.target.closest(".rule-row");
    if (!row) return;
    selected = Number(row.dataset.index);
    picking = false;
    render();
    list.querySelector('[aria-pressed="true"]').focus({ preventScroll: true });
});

$("add").onclick = () => {
    const working = editable();
    selected = selected < 0 ? working.length : selected;
    working.splice(selected, 0, { type: "entity_type", relation: "neutral" });
    picking = false;
    render();
    list.querySelector('[aria-pressed="true"]').scrollIntoView({ block: "nearest" });
    $("type").focus();
};
$("up").onclick = () => move(-1);
$("down").onclick = () => move(1);
$("remove").onclick = () => {
    editable().splice(selected, 1);
    selected = Math.min(selected, rules().length - 1);
    render();
    if (selected < 0) $("add").focus();
};
$("type").onchange = (event) => {
    const { relation } = activeRule();
    editable()[selected] = { type: event.target.value, relation };
    render();
};
$("relation").onchange = (event) => {
    editable()[selected].relation = event.target.value;
    render();
};

$("choose").onclick = () => {
    picking = true;
    query.value = "";
    query.placeholder = activeRule().type === "entity_type_tag" ? "搜索名称或 #标签" : "搜索名称";
    renderInspector();
    renderCandidates();
    query.focus();
};
$("back").onclick = closePicker;
query.oninput = renderCandidates;
candidates.onclick = (event) => {
    const button = event.target.closest(".candidate");
    if (!button) return;
    const rule = activeRule();
    const field = types[rule.type].field;
    if (rule[field] !== button.dataset.value) editable()[selected][field] = button.dataset.value;
    closePicker();
    renderRows();
    renderFooter();
};
document.addEventListener("keydown", (event) => {
    if (event.key === "Escape" && !event.isComposing && picking) {
        event.preventDefault();
        closePicker();
    }
});

$("restore").onclick = () => {
    draft = null;
    selected = 0;
    picking = false;
    notice = "";
    render();
    if (dirty()) $("apply").focus();
};
$("clear").onclick = () => {
    draft = [];
    selected = -1;
    picking = false;
    notice = "";
    render();
    if (dirty()) $("apply").focus();
};
$("cancel").onclick = () => {
    draft = structuredClone(saved);
    selected = Math.min(Math.max(0, selected), rules().length - 1);
    picking = false;
    notice = "修改已取消";
    render();
    $("add").focus();
};
$("apply").onclick = () => {
    if (!dirty() || !rules().every(complete)) return;
    saved = structuredClone(draft);
    picking = false;
    notice = saved === null ? "已恢复默认" : saved.length === 0 ? "已应用空表" : "已应用";
    render();
    $("add").focus();
};

setOptions($("type"), Object.fromEntries(Object.entries(types).map(([key, value]) => [key, value.label])));
setOptions($("relation"), relations);
$("preview-scene").hidden = new URLSearchParams(location.search).has("overlay");
render();
