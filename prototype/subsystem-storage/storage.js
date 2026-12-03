const $ = id => document.getElementById(id);
const resources = '../../src/main/resources';
const builtin = `${resources}/spark_modules/Machine-Max_Builtin/machine_max/textures/icon`;
const parts = `${resources}/spark_modules/Machine-Max_Civilian/machine_max/textures/icon/santana`;
const items = `${resources}/assets/machine_max/textures/item`;

const catalog = {
    track: ['履带节', `${builtin}/track_link.png`],
    structural: ['基础结构件', `${items}/structural_1.png`],
    power: ['动力元件', `${items}/power_1.png`],
    electronic: ['基础电子元件', `${items}/electronic_1.png`],
    mechanic: ['基础机械元件', `${items}/mechanic_1.png`],
    terminal: ['蓝图终端', `${items}/pda.png`],
    battery: ['电池', `${items}/battery.png`],
    sedan: ['桑塔纳', `${parts}/santana.png`],
    wheel: ['桑塔纳车轮', `${parts}/santana_wheel.png`],
};
const samples = {
    trunk: {
        dimensions: [6, 9], name: '后备箱', part: '桑塔纳车体', hp: '71.25 / 150', durability: '100 / 100',
        image: `${parts}/santana.png`, anchor: [52, 55],
        stacks: [[0, 'track', 64], [1, 'track', 32], [2, 'structural', 16], [9, 'wheel', 1], [10, 'mechanic', 8]],
    },
    container: {
        dimensions: [9, 12], name: '集装箱', part: '集装箱壳体', hp: '180 / 200', durability: '100 / 100',
        image: `${builtin}/container_16x32x32_icon.png`, anchor: [52, 61],
        stacks: [[0, 'track', 64], [1, 'track', 64], [2, 'structural', 40], [12, 'power', 16], [13, 'mechanic', 24], [14, 'electronic', 36], [61, 'wheel', 4], [107, 'track', 12]],
    },
};

function inventory(capacity, stacks) {
    const slots = Array(capacity).fill(null);
    for (const [index, id, count] of stacks) slots[index] = { id, count };
    return slots;
}

const cargoBySample = Object.fromEntries(Object.entries(samples).map(([id, sample]) => [
    id, inventory(sample.dimensions[0] * sample.dimensions[1], sample.stacks),
]));
const player = inventory(36, [[0, 'mechanic', 32], [1, 'structural', 17], [2, 'electronic', 8], [4, 'wheel', 2], [27, 'terminal', 1], [28, 'battery', 1], [29, 'sedan', 1]]);
let sampleId = 'trunk';
let carried = null;
let pointer = { x: 0, y: 0 };

function stackElements(stack) {
    const image = new Image();
    image.src = catalog[stack.id][1];
    image.alt = '';
    image.draggable = false;
    if (stack.count === 1) return [image];
    const number = document.createElement('span');
    number.className = 'stack';
    number.textContent = stack.count;
    return [image, number];
}

function getSlots(area) {
    return area === 'cargo' ? cargoBySample[sampleId] : player;
}

function updateSlot(button) {
    const { area, index } = button.dataset;
    const stack = getSlots(area)[index];
    const visibleIndex = area === 'hotbar' ? Number(index) - 26 : Number(index) + 1;
    const label = { cargo: '储物格', backpack: '背包', hotbar: '快捷栏' }[area];
    button.classList.toggle('occupied', !!stack);
    button.setAttribute('aria-label', `${label} ${visibleIndex}：${stack ? `${catalog[stack.id][0]} × ${stack.count}` : '空'}`);
    button.replaceChildren(...(stack ? stackElements(stack) : []));
    if (area === 'hotbar') {
        const key = document.createElement('span');
        key.className = 'key';
        key.textContent = visibleIndex;
        button.append(key);
    }
}

function buildSlots(area, start, end) {
    const buttons = [];
    for (let index = start; index < end; index++) {
        const button = document.createElement('button');
        button.type = 'button';
        button.className = 'slot';
        button.dataset.area = area;
        button.dataset.index = index;
        updateSlot(button);
        buttons.push(button);
    }
    $(area).replaceChildren(...buttons);
}

function refreshCapacity() {
    const cargo = getSlots('cargo');
    const total = document.createElement('span');
    total.textContent = ` / ${cargo.length}`;
    $('capacity').replaceChildren(String(cargo.filter(Boolean).length), total);
}

function sizeCargoView() {
    const view = $('cargo-view');
    const grid = $('cargo');
    if (!grid.firstElementChild) return;
    const cell = grid.firstElementChild.getBoundingClientRect().height;
    const gap = parseFloat(getComputedStyle(grid).rowGap);
    const overflowX = grid.getBoundingClientRect().width > view.clientWidth + 1;
    const rail = overflowX ? view.offsetHeight - view.clientHeight : 0;
    const reserve = document.querySelector('.player').getBoundingClientRect().height + 18 + 24;
    const room = innerHeight - view.getBoundingClientRect().top - reserve - rail;
    const rows = Math.max(1, Math.min(samples[sampleId].dimensions[0], Math.floor((room + gap) / (cell + gap))));
    view.style.maxHeight = `${Math.ceil(rows * (cell + gap) - gap + rail)}px`;
}

function showSample(id) {
    sampleId = id;
    const sample = samples[id];
    $('inventory').classList.toggle('is-wide', id === 'container');
    for (const button of document.querySelectorAll('[data-sample]')) {
        button.setAttribute('aria-pressed', String(button.dataset.sample === id));
    }
    $('name').textContent = sample.name;
    $('part-image').src = sample.image;
    $('part-image').alt = sample.part;
    $('part-label').textContent = `零件：${sample.part}`;
    $('part-hp').textContent = sample.hp;
    $('subsystem-label').textContent = `子系统：${sample.name}`;
    $('subsystem-hp').textContent = sample.durability;
    const [x, y] = sample.anchor;
    $('host-leader').setAttribute('d', `M4 82 H43 L${x} ${y}`);
    $('host-marker').setAttribute('cx', x);
    $('host-marker').setAttribute('cy', y);
    buildSlots('cargo', 0, getSlots('cargo').length);
    $('cargo-view').scrollTo(0, 0);
    refreshCapacity();
    sizeCargoView();
}

// 模拟取放；移动只修改内存中的示例库存。
function moveStack(source, target) {
    if (!source) return;
    for (const stack of target) {
        if (stack?.id !== source.id || stack.count >= 64) continue;
        const amount = Math.min(source.count, 64 - stack.count);
        stack.count += amount;
        source.count -= amount;
        if (!source.count) return;
    }
    const empty = target.indexOf(null);
    if (empty === -1) return;
    target[empty] = { ...source };
    source.count = 0;
}

function activateSlot(button, quick) {
    const { area, index } = button.dataset;
    const slots = getSlots(area);
    const stack = slots[index];
    if (quick && !carried) {
        moveStack(stack, area === 'cargo' ? player : getSlots('cargo'));
        if (stack?.count === 0) slots[index] = null;
        document.querySelectorAll('.slot').forEach(updateSlot);
    } else {
        if (carried && stack?.id === carried.id && stack.count < 64) {
            const amount = Math.min(64 - stack.count, carried.count);
            stack.count += amount;
            carried.count -= amount;
            if (!carried.count) carried = null;
        } else {
            slots[index] = carried;
            carried = stack;
        }
        updateSlot(button);
    }
    $('carried').hidden = !carried;
    $('carried').replaceChildren(...(carried ? stackElements(carried) : []));
    $('announcement').textContent = carried ? `手持 ${catalog[carried.id][0]} × ${carried.count}` : button.getAttribute('aria-label');
    refreshCapacity();
    showTooltip(button);
}

function moveOverlays() {
    const tooltip = $('tooltip');
    if (!tooltip.hidden) {
        tooltip.style.left = `${Math.max(3, Math.min(pointer.x + 14, innerWidth - tooltip.offsetWidth - 4))}px`;
        tooltip.style.top = `${Math.max(3, Math.min(pointer.y + 16, innerHeight - tooltip.offsetHeight - 4))}px`;
    }
    $('carried').style.left = `${pointer.x + 7}px`;
    $('carried').style.top = `${pointer.y + 7}px`;
}

function showTooltip(button) {
    const stack = button && getSlots(button.dataset.area)[button.dataset.index];
    const tooltip = $('tooltip');
    tooltip.hidden = !stack || !!carried;
    tooltip.textContent = stack ? catalog[stack.id][0] : '';
    moveOverlays();
}

document.querySelectorAll('[data-sample]').forEach(button => button.addEventListener('click', () => {
    if (button.dataset.sample !== sampleId) showSample(button.dataset.sample);
}));
$('inventory').addEventListener('click', event => {
    const button = event.target.closest('.slot');
    if (button) activateSlot(button, event.shiftKey);
});
$('inventory').addEventListener('pointerover', event => showTooltip(event.target.closest('.slot')));
$('inventory').addEventListener('pointerleave', () => showTooltip(null));
$('cargo-view').addEventListener('scroll', () => showTooltip(null), { passive: true });
window.addEventListener('pointermove', event => {
    pointer = { x: event.clientX, y: event.clientY };
    moveOverlays();
});
window.addEventListener('resize', sizeCargoView);

buildSlots('backpack', 0, 27);
buildSlots('hotbar', 27, 36);
showSample(sampleId);
