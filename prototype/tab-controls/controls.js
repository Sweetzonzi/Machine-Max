const devices = document.createElement('div');
devices.id = 'ws-devices';
devices.className = 'ws-slot';
let compareKey = false;
const params = new URLSearchParams(location.search);
let layout = params.get('devices') === '0' ? 'off' : 'compact';
const lockControls = [
  { type: 'toggle', label: '中央差速锁', value: true },
  { type: 'toggle', label: '后桥差速锁', value: false },
  { type: 'toggle', label: '前桥差速锁', value: false }
];
const equipment = {
  jeep: lockControls,
  mixed: [...lockControls,
    { type: 'pulse', label: '鸣笛' },
    { type: 'pulse', label: '闪远光灯' },
    { type: 'slider', label: '车灯亮度', min: 0, max: 100, step: 5, value: 65 }
  ],
  gunner: [
    { type: 'toggle', label: '炮塔稳定器', value: true },
    { type: 'pulse', label: '释放烟幕' },
    { type: 'slider', label: '瞄具亮度', min: 0, max: 100, step: 5, value: 70 }
  ]
};

function appendDevice(action) {
  const item = element(devices, 'div', 'ws-item');
  item.dataset.kind = action.type;
  item.title = action.label;
  const top = element(item, 'div', 'ws-item-top');
  const left = element(top, 'div', 'ws-item-left');
  element(left, 'span', 'ws-pip');
  element(left, 'span', 'ws-name', action.label);
  if (action.type === 'slider') {
    const track = element(top, 'input');
    track.type = 'range';
    track.min = action.min;
    track.max = action.max;
    track.step = action.step;
    track.value = action.value;
    track.setAttribute('aria-label', action.label);
    const value = element(top, 'span', 'ws-ammo ws-slider-value');
    track.oninput = () => {
      action.value = track.valueAsNumber;
      track.style.setProperty('--pct', 100 * (action.value - action.min) / (action.max - action.min) + '%');
      value.textContent = action.value + '%';
    };
    track.oninput();
    return;
  }
  item.setAttribute('aria-label', action.label);
  if (action.type === 'toggle') {
    const value = element(top, 'span', 'ws-ammo');
    const sync = () => {
      item.classList.toggle('is-active', action.value);
      item.setAttribute('aria-checked', action.value);
      value.textContent = action.value ? '开' : '关';
    };
    item.setAttribute('role', 'switch');
    item.onclick = () => { action.value = !action.value; sync(); };
    sync();
  } else {
    const execute = element(top, 'span', 'ws-rate', '执行');
    item.setAttribute('role', 'button');
    let release;
    item.onclick = () => {
      clearTimeout(release);
      item.classList.add('is-active');
      execute.textContent = '已触发';
      release = setTimeout(() => {
        item.classList.remove('is-active');
        execute.textContent = '执行';
      }, 520);
    };
  }
}

function showDevices() {
  closeRates();
  outlineWeapon(null);
  const visible = layout !== 'off' && !compareKey;
  devices.classList.toggle('compact',layout === 'compact');
  const empty = slots.querySelector(':scope > .ws-empty');
  if (empty) empty.style.display = visible ? 'none' : '';
  if (visible) slots.append(devices);
  else devices.remove();
  for (const button of document.querySelectorAll('[data-layout]')) {
    button.setAttribute('aria-pressed', button.dataset.layout === (visible ? layout : 'off'));
  }
}

function bindDevices(scene) {
  devices.replaceChildren();
  const head = element(devices, 'div', 'ws-slot-head');
  element(head, 'span', 'ws-slot-label', '设备控制');
  element(head, 'span', 'ws-slot-line');
  equipment[scene].forEach(appendDevice);
  showDevices();
}
for (const button of document.querySelectorAll('[data-layout]')) {
  button.onclick = () => { layout = button.dataset.layout; showDevices(); };
}
window.addEventListener('keydown', e => {
  if (e.code !== 'Space') return;
  e.preventDefault();
  if (!e.repeat) { compareKey = true; showDevices(); }
});
window.addEventListener('keyup', e => {
  if (e.code === 'Space') { compareKey = false; showDevices(); }
});
window.addEventListener('blur', () => {
  if (compareKey) { compareKey = false; showDevices(); }
});
selectScene(params.get('scene') || 'mixed');
