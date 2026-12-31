const $ = id => document.getElementById(id);
const stage = $('ws-stage');
const slots = $('ws-slots');
const groups = $('ws-groups');
const viewport = $('viewport');
const rates = $('ws-rates');
let scene, group = 0, timeDown, scale, closeTimer;
function element(parent, tag, classes, text) {
  const node = document.createElement(tag);
  if (classes) node.className = classes;
  if (text !== undefined) node.textContent = text;
  parent.append(node);
  return node;
}

const weapons = [
  { slot: 1, name: '主炮', ammo: 191, modes: ['单发','三连发','全自动'], mode: 2, rpm: 550, active: true, muzzle: [4.6,46,-39] },
  { slot: 1, name: '反坦克导弹', ammo: 5, active: false, muzzle: [27,46,3] },
  { slot: 2, name: '并列机枪', ammo: 327, modes: ['全自动','连续点射'], mode: 1, active: true, muzzle: [-4,45,0] }
];
function closeRates() {
  clearTimeout(closeTimer);
  rates.classList.remove('is-open');
  rates.replaceChildren();
}
function leaveWeapon() {
  clearTimeout(closeTimer);
  closeTimer = setTimeout(() => {
    closeRates();
    outlineWeapon(null);
  }, 150);
}
function rateLabel(w) {
  return w.modes[w.mode] + (w.rpm && w.mode ? ' ' + w.rpm + ' RPM' : '') + ' ›';
}
function openRates(w,button) {
  closeRates();
  const box = button.getBoundingClientRect(), frame = viewport.getBoundingClientRect();
  rates.style.left = (slots.getBoundingClientRect().right - frame.left)/scale + 24 + 'px';
  rates.style.top = (box.top - frame.top)/scale - 8 + 'px';
  rates.style.width = '132px';
  rates.classList.add('is-open');
  rates.onmouseenter = () => clearTimeout(closeTimer);
  rates.onmouseleave = leaveWeapon;
  const option = (label,selected,fn) => {
    const row = element(rates,'div','ws-rate-option'+(selected ? ' is-selected' : ''),label);
    row.onclick = () => { fn(); button.textContent = rateLabel(w); closeRates(); outlineWeapon(null); };
    return row;
  };
  w.modes.forEach((mode,i) => {
    const row = option(mode, w.mode === i, () => { w.mode = i; });
    row.classList.add('ws-mode-option');
    row.style.width = '120px';
  });
  if (w.rpm && w.mode) for (const rpm of [550,200]) {
    option(rpm,w.rpm === rpm,() => { w.rpm = rpm; });
  }
}
function weaponRow(parent, w) {
  const row = element(parent,'div','ws-item'+(w.active ? ' is-active' : ''));
  const top = element(row,'div','ws-item-top');
  const left = element(top,'div','ws-item-left');
  element(left,'span','ws-pip');
  element(left,'span','ws-name',w.name);
  element(top,'span','ws-ammo',w.ammo);
  if (w.active && w.modes) {
    const rate = element(top,'span','ws-rate',rateLabel(w));
    rate.onmouseenter = () => openRates(w,rate);
    rate.onclick = e => { e.stopPropagation(); openRates(w,rate); };
    rate.onwheel = e => {
      e.preventDefault();
      if (w.rpm && w.mode) w.rpm = w.rpm === 550 ? 200 : 550;
      else w.mode = (w.mode + 1) % w.modes.length;
      rate.textContent = rateLabel(w);
      openRates(w,rate);
    };
  }
  row.onmouseenter = () => { closeRates(); outlineWeapon(row,w); };
  row.onmouseleave = leaveWeapon;
  row.onclick = () => {
    for (const other of weapons) if (w.slot === other.slot) other.active = w === other;
    renderWeapons();
  };
  row.oncontextmenu = e => { e.preventDefault(); w.active = !w.active; renderWeapons(); };
}
function renderWeapons() {
  outlineWeapon(null);
  closeRates();
  slots.replaceChildren();
  for (const slot of [1,2]) {
    const block = element(slots,'div','ws-slot');
    const head = element(block,'div','ws-slot-head');
    element(head,'span','ws-slot-num',slot);
    element(head,'span','ws-slot-key',slot===1 ? 'LMB' : 'RMB');
    element(head,'span','ws-slot-label',slot===1 ? '主武器' : '副武器');
    element(head,'span','ws-slot-line');
    const candidates = weapons.filter(w=>w.slot===slot);
    const selected = candidates.filter(w=>w.active).length;
    if (selected>1) element(head,'span','ws-slot-tag','[×'+selected+']');
    if (!selected) element(head,'span','ws-slot-tag is-empty','[停用]');
    for (const w of candidates) weaponRow(block,w);
  }
  drawModel();
  showDevices();
}

function switchGroup(index) {
  group = index;
  for (const [i,tab] of [...groups.children].entries()) tab.classList.toggle('active',i===group);
}
function selectScene(next) {
  scene = ['gunner','mixed','jeep'].includes(next) ? next : 'jeep';
  for (const button of document.querySelectorAll('[data-scene]')) button.setAttribute('aria-pressed',button.dataset.scene===scene);
  const armed = scene === 'gunner';
  viewport.classList.toggle('gunner',armed);
  outlineWeapon(null);
  $('ws-title').textContent = armed ? '炮手座' : '驾驶座';
  groups.replaceChildren();
  closeRates();
  if (armed) {
    $('ws-hint').textContent = 'LMB 单选 · RMB 多选/取消';
    renderWeapons();
  } else {
    ['基础','武器控制'].forEach((name,i) => {
      const tab = element(groups,'span','ws-group-tab',name);
      tab.onclick = () => switchGroup(i);
    });
    switchGroup(group);
    $('ws-hint').textContent = 'TAB 短按切组 · 右侧可拖拽检视载具状态';
    slots.replaceChildren();
    element(slots,'div','ws-empty','— 当前席位无授权武器 —');
  }
  bindDevices(scene);
  stage.classList.remove('mm-ws-hidden');
  resetView();
}
for (const button of document.querySelectorAll('[data-scene]')) button.onclick = () => selectScene(button.dataset.scene);
const screenArea = document.querySelector('main');
$('full').onclick = () => screenArea.requestFullscreen();
new ResizeObserver(() => {
  const w = screenArea.clientWidth, h = screenArea.clientHeight;
  scale = Math.min(w / 1280,h / 650);
  const displayHeight = Math.min(1024,h / scale);
  viewport.style.height = displayHeight + 'px';
  viewport.style.top = (h - displayHeight*scale)/2+'px';
  viewport.style.left = (w - 1280*scale)/2+'px';
  viewport.style.transform = 'scale('+scale+')';
  closeRates();
  drawModel();
}).observe(screenArea);
viewport.addEventListener('pointerdown', e => {
  if (!e.target.closest('#ws-rates,.ws-rate')) closeRates();
  if (stage.classList.contains('mm-ws-hidden')) {
    stage.classList.remove('mm-ws-hidden');
    drawModel();
  }
});
window.addEventListener('keydown', e => {
  if (e.key === 'Escape') stage.classList.add('mm-ws-hidden');
  if (e.key !== 'Tab' || e.ctrlKey || e.altKey || e.metaKey) return;
  e.preventDefault();
  if (!e.repeat) timeDown = setTimeout(() => {
    timeDown = null;
    stage.classList.remove('mm-ws-hidden');
    drawModel();
  },180);
});
window.addEventListener('keyup', e => {
  if (e.key !== 'Tab' || timeDown === undefined) return;
  if (timeDown === null) stage.classList.add('mm-ws-hidden');
  else if (groups.children.length) switchGroup(1-group);
  clearTimeout(timeDown);
  timeDown = undefined;
});
window.addEventListener('blur', () => { clearTimeout(timeDown); timeDown = undefined; });
