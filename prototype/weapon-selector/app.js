/* ================================================================
   Machine-Max — 武器快切（W1–W3 调档基线）+ ControlGroup 握手按 AI 展开引擎
   ================================================================
   1:1 对齐 2026-12-29 最新运行时：
   - ModePicker（.ws-rate 行尾入口 + #ws-rates 24px 窄缝贴行侧滑菜单 + 滚轮切档 +
     150ms 斜移防误触 + 固定射速模式自动隐藏手动射速组）；
   - KeepOutRect#withMenu：45° 折线在列表与贴行菜单的 24px 窄缝内完成折转，绝不穿菜单；
   - ControlGroup.ai_targets 信号握手发现：仅展开握手命中的 BasicAiSubsystem；
     未命中的 AI 对本控制组不可见也不可控；
   - 按 AI 展开：手控槽 1–4 保持清爽，每台握手发现的 AI 各自展开其可达武器列表，
     支持多 AI 以不同优先级同时托管同一武器，并支持同名武器跨块联动高亮与 3D 多总线展示。
   ================================================================ */

(function () {
  'use strict';

  const STAGE_W = 1280;
  const STAGE_H = 720;

  const SLOT_KEYS = { 1: 'LMB', 2: 'RMB', 3: 'Q', 4: 'E' };
  const SLOT_TITLES_VEHICLE = { 1: '主武器', 2: '副武器', 3: '武器 3', 4: '武器 4' };
  const SLOT_TITLES_MECH = { 1: '主手', 2: '副手', 3: '左肩', 4: '右肩' };

  const VIEW_PRESETS = {
    TOP: { yaw: 0, pitch: 84, label: '俯视图' },
    FRONT: { yaw: 180, pitch: 0, label: '正视图' }
  };

  const COLOR_SLIGHT = [0xF4, 0xE8, 0x8E];
  const COLOR_LIGHT = [0xE8, 0xC8, 0x42];
  const COLOR_MODERATE = [0xE8, 0x86, 0x2E];
  const COLOR_HEAVY = [0xDC, 0x3F, 0x3A];
  const COLOR_CRITICAL = [0xBD, 0x22, 0x30];
  const COLOR_DESTROYED = [0x9E, 0x19, 0x28];

  const state = {
    presetIndex: 0,
    accentRgb: [242, 244, 240],
    bgMode: 'day',

    scene: null,
    activeGroupIndex: 0,
    manualSlots: { 1: new Set(), 2: new Set(), 3: new Set(), 4: new Set() },
    explicitEmpty: { 1: false, 2: false, 3: false, 4: false },
    selectedBelts: new Map(),       // weaponId -> beltIdx
    selectedModes: new Map(),       // weaponId -> modeId
    selectedRates: new Map(),       // weaponId -> rpm
    collapsedAis: new Set(),        // aiId -> folded state
    ais: [],

    // 贴行侧滑菜单（对应 WeaponSelectorOverlay.expandedPicker）
    expandedPicker: null,           // { weaponId, rowEl, btnEl, aiId }
    pendingPicker: null,
    pendingTimer: 0,
    lastMouseX: 0,
    lastMouseY: 0,
    lastWheelMs: 0,

    // 悬停焦点
    hoveredWeaponId: null,
    hoveredRowEl: null,
    hoveredBeltIdx: null,
    hoveredAiId: null,
    hoverStartMs: 0,
    hoverBlend: 0,

    // 3D 轨道相机
    autoPreset: 'TOP',
    yaw: 0,
    pitch: 84,
    zoom: 1.0,
    customOrbited: false,
    dragging: false,
    dragLastX: 0,
    dragLastY: 0,
    resetting: false,
    resetStartMs: 0,
    resetFrom: { yaw: 0, pitch: 84, zoom: 1.0 },
    openStartMs: performance.now(),
    lastFrameMs: performance.now(),

    projectedMuzzles: [],
    projectedAiCenters: new Map()
  };

  const els = {
    shell: document.getElementById('viewport-shell'),
    frame: document.getElementById('viewport-frame'),
    stage: document.getElementById('ws-stage'),
    left: document.getElementById('ws-left'),
    title: document.getElementById('ws-title'),
    groups: document.getElementById('ws-groups'),
    slots: document.getElementById('ws-slots'),
    hint: document.getElementById('ws-hint'),
    ratesMenu: document.getElementById('ws-rates'),
    modelCanvas: document.getElementById('ws-model-canvas'),
    calloutCanvas: document.getElementById('ws-callout-canvas'),
    viewHint: document.getElementById('ws-view-hint'),
    keepoutGuide: document.getElementById('keepout-guide'),
    presetTabs: document.getElementById('preset-tabs'),
    accentTabs: document.getElementById('accent-tabs'),
    bgTabs: document.getElementById('bg-tabs'),
    sceneDesc: document.getElementById('scene-desc'),
    arbTable: document.getElementById('arbitration-table'),
    handshakeBar: document.getElementById('handshake-bar'),
    aiWireList: document.getElementById('ai-wire-list'),
    toggleKeepout: document.getElementById('toggle-keepout'),
    btnResetScene: document.getElementById('btn-reset-scene')
  };

  /* ── 工具函数 ── */
  function clamp(v, lo, hi) { return Math.max(lo, Math.min(hi, v)); }
  function lerp(a, b, t) { return a + (b - a) * clamp(t, 0, 1); }
  function easeOutCubic(t) { const x = 1 - clamp(t, 0, 1); return 1 - x * x * x; }
  function shortestAngleDelta(from, to) { return ((to - from) % 360 + 540) % 360 - 180; }

  function rgbStr(rgb, alpha) {
    return alpha === undefined
      ? `rgb(${rgb[0]}, ${rgb[1]}, ${rgb[2]})`
      : `rgba(${rgb[0]}, ${rgb[1]}, ${rgb[2]}, ${alpha.toFixed(3)})`;
  }

  function mixRgb(a, b, t) {
    const k = clamp(t, 0, 1);
    return [
      Math.round(a[0] + (b[0] - a[0]) * k),
      Math.round(a[1] + (b[1] - a[1]) * k),
      Math.round(a[2] + (b[2] - a[2]) * k)
    ];
  }

  function durabilityRgb(ratio, accent) {
    if (ratio >= 0.999) return accent;
    if (ratio <= 0) return COLOR_DESTROYED;
    if (ratio >= 0.75) return mixRgb(COLOR_LIGHT, COLOR_SLIGHT, (ratio - 0.75) / 0.25);
    if (ratio >= 0.50) return mixRgb(COLOR_MODERATE, COLOR_LIGHT, (ratio - 0.50) / 0.25);
    if (ratio >= 0.25) return mixRgb(COLOR_HEAVY, COLOR_MODERATE, (ratio - 0.25) / 0.25);
    return mixRgb(COLOR_CRITICAL, COLOR_HEAVY, ratio / 0.25);
  }

  function healthSeverity(ratio) {
    if (ratio <= 0) return 'DESTROYED';
    if (ratio < 0.25) return 'CRITICAL';
    if (ratio < 0.50) return 'DAMAGED';
    if (ratio < 0.999) return 'LIGHT';
    return 'HEALTHY';
  }

  /* ── 场景加载与 ControlGroup.ai_targets 信号握手解析 ── */
  function loadPreset(index) {
    state.presetIndex = index;
    const preset = window.WS_PROTOTYPE_PRESETS[index];
    state.scene = preset;
    state.activeGroupIndex = preset.initialGroupIndex || 0;

    for (let s = 1; s <= 4; s++) {
      state.manualSlots[s] = new Set(preset.initialManual[s] || []);
      state.explicitEmpty[s] = state.manualSlots[s].size === 0;
    }

    state.selectedBelts.clear();
    state.selectedModes.clear();
    state.selectedRates.clear();
    state.collapsedAis.clear();
    for (const w of preset.weapons) {
      state.selectedBelts.set(w.id, w.selectedBelt || 0);
      if (w.fireModes && w.fireModes.length > 0) {
        state.selectedModes.set(w.id, w.defaultFireMode || w.fireModes[0].id);
      }
      if (w.fireRates && w.fireRates.length > 0) {
        state.selectedRates.set(w.id, w.defaultFireRate ?? w.fireRates[0]);
      }
    }

    state.ais = preset.ais.map((ai, i) => ({
      ...ai,
      priorityRank: ai.priorityRank ?? (preset.ais.length - i),
      enabledWeapons: new Set(ai.enabledWeapons || [])
    }));

    collapseRateMenu();
    state.hoveredWeaponId = null;
    state.hoveredRowEl = null;
    state.hoveredBeltIdx = null;
    state.hoveredAiId = null;
    state.autoPreset = preset.defaultPreset || 'TOP';
    const vp = VIEW_PRESETS[state.autoPreset];
    state.yaw = vp.yaw;
    state.pitch = vp.pitch;
    state.zoom = 1.0;
    state.customOrbited = false;
    state.resetting = false;
    state.openStartMs = performance.now();

    reconcileManualToGroup();
    syncWorkbenchButtons();
    renderAll(true);
  }

  function activeGroup() { return state.scene.controlGroups[state.activeGroupIndex]; }
  function weaponById(id) { return state.scene.weapons.find(w => w.id === id) || null; }
  function aiById(id) { return state.ais.find(a => a.id === id) || null; }

  /**
   * 信号握手发现：计算 ControlGroup.ai_targets 频道与各 AI.aiControlInputs 的交集。
   * 没匹配到频道的 AI 不会进入 discoveredAis，界面不显示且服务端拒绝控制。
   */
  function matchedHandshakeChannels(ai) {
    const sent = new Set(activeGroup().aiTargets || []);
    return (ai.aiControlInputs || []).filter(ch => sent.has(ch));
  }

  function discoveredAis() {
    return state.ais
      .filter(ai => matchedHandshakeChannels(ai).length > 0)
      .sort((a, b) => b.priorityRank - a.priorityRank);
  }

  /** 整车所有实际生效控制 weaponId 的 AI（含未握手发现的 AI，用于真实服务端仲裁演示） */
  function allActiveAisOnWeapon(weaponId) {
    return state.ais
      .filter(ai => ai.health > 0 && ai.mode !== 'off' && ai.reachableWeapons.includes(weaponId) && ai.enabledWeapons.has(weaponId))
      .sort((a, b) => b.priorityRank - a.priorityRank);
  }

  /** 仅本控制组已握手发现且生效的 AI 链（用于 UI 展示与交互） */
  function discoveredActiveAisOnWeapon(weaponId) {
    return discoveredAis().filter(ai =>
      ai.health > 0 && ai.mode !== 'off' && ai.reachableWeapons.includes(weaponId) && ai.enabledWeapons.has(weaponId));
  }

  function manualSlotsHolding(weaponId) {
    const held = [];
    for (const s of state.scene.visibleSlots) {
      if (state.manualSlots[s].has(weaponId)) held.push(s);
    }
    return held;
  }

  /* ── 武器模式/射速查询（对齐 WeaponSelectorOverlay#ModePicker） ── */
  function currentModeObj(weapon) {
    if (!weapon.fireModes || weapon.fireModes.length === 0) return null;
    const id = state.selectedModes.get(weapon.id) || weapon.fireModes[0].id;
    return weapon.fireModes.find(m => m.id === id) || weapon.fireModes[0];
  }

  function isRateAdjustable(weapon) {
    if (!weapon.fireRates || weapon.fireRates.length <= 1) return false;
    const m = currentModeObj(weapon);
    return !(m && m.fixedRate);
  }

  function hasModePicker(weapon) {
    return (weapon.fireModes && weapon.fireModes.length > 1) || isRateAdjustable(weapon);
  }

  function formatModePickerButtonText(weapon) {
    const modes = weapon.fireModes || [];
    const m = currentModeObj(weapon);
    let text = modes.length > 1 && m ? m.label : '';
    if (isRateAdjustable(weapon)) {
      const rpm = state.selectedRates.get(weapon.id) ?? weapon.fireRates[0];
      text = (text ? text + '  ' : '') + rpm + ' RPM';
    }
    return text + ' ›';
  }

  /* ── 服务端真实仲裁视图 ── */
  function evaluateWeaponState(weapon) {
    if (weapon.health <= 0) {
      return { kind: 'destroyed', label: '已损毁', owner: '—', activeAis: [], detail: '发射器损毁' };
    }
    const held = manualSlotsHolding(weapon.id);
    const activeAis = allActiveAisOnWeapon(weapon.id);
    const chainNames = activeAis.map(a => a.shortTag || a.name).join(' › ');

    if (held.length > 0) {
      if (activeAis.length > 0) {
        return {
          kind: 'override',
          label: `手控压制 · ${chainNames} 待命`,
          owner: `玩家 (槽 ${held.join('/')})`,
          activeAis,
          detail: `人控优先级 > AI；释放后按 ${chainNames} 顺位接管`
        };
      }
      return { kind: 'manual', label: '玩家手控', owner: `玩家 (槽 ${held.join('/')})`, activeAis: [], detail: '纯手动瞄准与开火' };
    }

    if (activeAis.length > 0) {
      const top = activeAis[0];
      const rest = activeAis.slice(1);
      const lockedNote = matchedHandshakeChannels(top).length === 0 ? '（本席未握手）' : '';
      return {
        kind: top.mode === 'hold' ? 'hold' : 'ai',
        label: rest.length > 0 ? `${top.shortTag} › ${rest.map(a => a.shortTag).join(' › ')}` : `${top.shortTag}${lockedNote}`,
        owner: top.name,
        activeAis,
        detail: (top.mode === 'hold' ? '高优 AI 停火跟瞄' : '高优 AI 自主交战')
          + (rest.length > 0 ? `；无目标回落 ${rest.map(a => a.shortTag).join(' › ')}` : '')
      };
    }

    return { kind: 'off', label: '静默停用', owner: '无输入', activeAis: [], detail: '发射 EmptySignal 释放槽位' };
  }

  function evaluateAiRoleForWeapon(ai, weapon) {
    if (weapon.health <= 0) return { code: 'destroyed', text: '损毁' };
    if (ai.health <= 0) return { code: 'destroyed', text: 'AI 损毁' };
    if (!ai.enabledWeapons.has(weapon.id)) return { code: 'off', text: '关' };
    if (ai.mode === 'off') return { code: 'off', text: '停机' };

    const held = manualSlotsHolding(weapon.id);
    const chain = discoveredActiveAisOnWeapon(weapon.id);
    const idx = chain.findIndex(a => a.id === ai.id);

    if (held.length > 0) {
      return { code: 'standby', text: chain.length > 1 ? `槽${held.join('/')}压制·P${idx + 1}` : `槽${held.join('/')}压制` };
    }
    if (ai.mode === 'hold') return { code: 'hold', text: idx === 0 ? '停火跟瞄' : `P${idx + 1}·停火` };
    if (idx === 0) return { code: 'primary', text: chain.length > 1 ? '优1·生效' : '托管中' };
    return { code: 'fallback', text: `优${idx + 1}·回落` };
  }

  function reconcileManualToGroup() {
    const grp = activeGroup();
    for (const s of state.scene.visibleSlots) {
      const cands = grp.slots[s] || [];
      const candSet = new Set(cands);
      for (const wid of Array.from(state.manualSlots[s])) {
        if (!candSet.has(wid)) state.manualSlots[s].delete(wid);
      }
      if (state.manualSlots[s].size === 0 && !state.explicitEmpty[s] && cands.length > 0) {
        if (!(state.scene.humanoid && s === 2)) state.manualSlots[s].add(cands[0]);
      }
    }
  }

  /* ── 交互动作 ── */
  function onManualWeaponClick(slot, weaponId, isRightClick) {
    collapseRateMenu();
    const set = state.manualSlots[slot];
    if (!isRightClick) {
      set.clear();
      set.add(weaponId);
      state.explicitEmpty[slot] = false;
    } else {
      if (set.has(weaponId)) {
        set.delete(weaponId);
        state.explicitEmpty[slot] = set.size === 0;
      } else {
        set.add(weaponId);
        state.explicitEmpty[slot] = false;
      }
    }
    renderAll(false);
  }

  function onBeltChipClick(slot, weaponId, beltIdx, isRightClick) {
    state.selectedBelts.set(weaponId, beltIdx);
    if (slot != null) {
      const set = state.manualSlots[slot];
      if (!set.has(weaponId)) {
        if (!isRightClick) set.clear();
        set.add(weaponId);
        state.explicitEmpty[slot] = false;
      }
    }
    renderAll(false);
  }

  function onToggleAiWeapon(aiId, weaponId) {
    const ai = aiById(aiId);
    const w = weaponById(weaponId);
    if (!ai || !w || ai.health <= 0 || w.health <= 0) return;
    if (state.expandedPicker && state.expandedPicker.weaponId === weaponId && state.expandedPicker.aiId === aiId) {
      collapseRateMenu();
    }
    if (ai.enabledWeapons.has(weaponId)) {
      ai.enabledWeapons.delete(weaponId);
    } else {
      ai.enabledWeapons.add(weaponId);
      if (ai.mode === 'off') ai.mode = 'auto';
    }
    renderAll(false);
  }

  function onToggleAllWeaponsOfAi(aiId) {
    const ai = aiById(aiId);
    if (!ai || ai.health <= 0) return;
    const alive = ai.reachableWeapons.filter(wid => { const w = weaponById(wid); return w && w.health > 0; });
    const anyOn = alive.some(wid => ai.enabledWeapons.has(wid));
    for (const wid of alive) {
      if (anyOn) ai.enabledWeapons.delete(wid);
      else ai.enabledWeapons.add(wid);
    }
    if (!anyOn && ai.mode === 'off') ai.mode = 'auto';
    renderAll(false);
  }

  function onAiModeClick(aiId, isRightClick) {
    const ai = aiById(aiId);
    if (!ai || ai.health <= 0) return;
    if (isRightClick) ai.mode = ai.mode === 'off' ? 'auto' : 'off';
    else {
      const seq = ['auto', 'hold', 'off'];
      ai.mode = seq[(seq.indexOf(ai.mode) + 1) % seq.length];
    }
    renderAll(false);
  }

  /* ── 贴行侧滑调档菜单（1:1 复现 WeaponSelectorOverlay#ModePicker） ── */
  function expandRateMenu(weaponId, rowEl, btnEl) {
    clearTimeout(state.pendingTimer);
    state.pendingPicker = null;

    if (state.expandedPicker && state.expandedPicker.btnEl === btnEl) {
      positionRateMenu();
      return;
    }
    collapseRateMenu();
    const w = weaponById(weaponId);
    if (!w || !hasModePicker(w)) return;

    state.expandedPicker = { weaponId, rowEl, btnEl, aiId: rowEl.dataset.aiId || null };
    btnEl.classList.add('is-open');
    setHoveredWeapon(weaponId, rowEl, null);
    renderRateMenuOptions();
    els.ratesMenu.classList.add('is-open');
    positionRateMenu();
  }

  function collapseRateMenu() {
    clearTimeout(state.pendingTimer);
    state.pendingPicker = null;
    if (!state.expandedPicker) return;
    state.expandedPicker.btnEl.classList.remove('is-open');
    els.ratesMenu.classList.remove('is-open');
    els.ratesMenu.innerHTML = '';
    state.expandedPicker = null;
  }

  function renderRateMenuOptions() {
    const p = state.expandedPicker;
    if (!p) return;
    const w = weaponById(p.weaponId);
    if (!w) return;

    const menu = els.ratesMenu;
    menu.innerHTML = '';
    const modes = w.fireModes || [];
    const rates = w.fireRates || [];
    const adj = isRateAdjustable(w);
    const cols = Math.min(4, Math.max(1, rates.length));
    const innerW = Math.max(modes.length > 1 ? 124 : 0, adj ? cols * 62 - 4 : 124);
    menu.style.width = (innerW + 12) + 'px';

    if (modes.length > 1) {
      const curMode = (currentModeObj(w) || modes[0]).id;
      for (const m of modes) {
        const opt = document.createElement('span');
        opt.className = 'ws-rate-option ws-mode-option' + (m.id === curMode ? ' is-selected' : '');
        opt.style.width = innerW + 'px';
        opt.dataset.kind = 'mode';
        opt.textContent = m.label;
        opt.addEventListener('mouseenter', () => setHoveredWeapon(w.id, p.rowEl, null));
        opt.addEventListener('mousedown', ev => {
          if (ev.button !== 0) return;
          ev.preventDefault(); ev.stopPropagation();
          state.selectedModes.set(w.id, m.id);
          refreshAllModeButtons(w.id);
          renderRateMenuOptions();
          positionRateMenu();
          renderInspector();
        });
        menu.appendChild(opt);
      }
    }

    if (adj) {
      const curRpm = state.selectedRates.get(w.id) ?? rates[0];
      for (const rpm of rates) {
        const opt = document.createElement('span');
        opt.className = 'ws-rate-option' + (rpm === curRpm ? ' is-selected' : '');
        opt.dataset.kind = 'rate';
        opt.textContent = String(rpm);
        opt.addEventListener('mouseenter', () => setHoveredWeapon(w.id, p.rowEl, null));
        opt.addEventListener('mousedown', ev => {
          if (ev.button !== 0) return;
          ev.preventDefault(); ev.stopPropagation();
          state.selectedRates.set(w.id, rpm);
          refreshAllModeButtons(w.id);
          renderRateMenuOptions();
          renderInspector();
        });
        menu.appendChild(opt);
      }
    }
  }

  function refreshAllModeButtons(weaponId) {
    const w = weaponById(weaponId);
    if (!w) return;
    const text = formatModePickerButtonText(w);
    for (const btn of els.slots.querySelectorAll(`.ws-rate[data-weapon-id="${weaponId}"]`)) {
      btn.textContent = text;
    }
  }

  function positionRateMenu() {
    const p = state.expandedPicker;
    if (!p || !p.rowEl.isConnected) { collapseRateMenu(); return; }
    const frameRect = els.frame.getBoundingClientRect();
    const rowRect = p.rowEl.getBoundingClientRect();
    const scale = frameRect.width / STAGE_W;
    if (!(scale > 0.01)) return;

    // 与 WeaponSelectorOverlay#ModePicker#position 一致：列表右缘 + 24px 窄缝
    const x = Math.round((rowRect.right - frameRect.left) / scale) + 24;
    const menuH = els.ratesMenu.offsetHeight || 96;
    const rawY = Math.round((rowRect.top - frameRect.top) / scale);
    const y = clamp(rawY, 24, STAGE_H - menuH - 24);
    els.ratesMenu.style.left = x + 'px';
    els.ratesMenu.style.top = y + 'px';
  }

  function cyclePickerByWheel(weaponId, step, targetKind) {
    const now = performance.now();
    if (now - state.lastWheelMs < 95) return;
    state.lastWheelMs = now;

    const w = weaponById(weaponId);
    if (!w) return;
    const modes = w.fireModes || [];
    const rates = w.fireRates || [];
    if ((targetKind === 'mode' || (targetKind !== 'rate' && modes.length > 1)) && modes.length > 1) {
      const curIdx = modes.findIndex(m => m.id === (currentModeObj(w) || modes[0]).id);
      const next = modes[(curIdx + modes.length + step) % modes.length];
      state.selectedModes.set(w.id, next.id);
    } else if (isRateAdjustable(w)) {
      const curIdx = rates.indexOf(state.selectedRates.get(w.id) ?? rates[0]);
      const next = rates[(Math.max(0, curIdx) + rates.length + step) % rates.length];
      state.selectedRates.set(w.id, next);
    }
    refreshAllModeButtons(w.id);
    if (state.expandedPicker && state.expandedPicker.weaponId === w.id) {
      renderRateMenuOptions();
      positionRateMenu();
    }
    renderInspector();
  }

  /* ── 左侧 HUD DOM 渲染（纯净手控槽 1–4 + 握手发现的 AI 各自展开） ── */
  function renderAll(animateEntrance) {
    const openPickerSnap = state.expandedPicker
      ? { weaponId: state.expandedPicker.weaponId, aiId: state.expandedPicker.aiId }
      : null;
    collapseRateMenu();

    renderHeader();
    renderSlots(animateEntrance);
    renderHint();
    renderInspector();
    updateViewHint();

    // 若重绘前有打开的贴行菜单且按钮仍在树上，无感恢复
    if (openPickerSnap) {
      const sel = openPickerSnap.aiId
        ? `.ws-item.is-ai-member[data-ai-id="${openPickerSnap.aiId}"] .ws-rate[data-weapon-id="${openPickerSnap.weaponId}"]`
        : `.ws-item:not(.is-ai-member) .ws-rate[data-weapon-id="${openPickerSnap.weaponId}"]`;
      const btn = els.slots.querySelector(sel);
      if (btn) expandRateMenu(openPickerSnap.weaponId, btn.closest('.ws-item'), btn);
    }
  }

  function renderHeader() {
    els.title.textContent = state.scene.seatTitle;
    els.groups.innerHTML = '';
    const groups = state.scene.controlGroups;
    if (groups.length <= 1) return;

    groups.forEach((g, idx) => {
      const tab = document.createElement('span');
      tab.className = 'ws-group-tab' + (idx === state.activeGroupIndex ? ' active' : '');
      tab.textContent = g.name;
      tab.addEventListener('mousedown', ev => {
        if (ev.button !== 0) return;
        ev.preventDefault(); ev.stopPropagation();
        if (state.activeGroupIndex !== idx) {
          state.activeGroupIndex = idx;
          collapseRateMenu();
          state.hoveredWeaponId = null;
          state.hoveredRowEl = null;
          state.hoveredAiId = null;
          reconcileManualToGroup();
          renderAll(true);
        }
      });
      els.groups.appendChild(tab);
    });
  }

  function renderSlots(animateEntrance) {
    els.slots.innerHTML = '';
    const grp = activeGroup();
    const ais = discoveredAis();
    els.left.classList.toggle('has-ai-panel', ais.length > 0);

    const titles = state.scene.humanoid ? SLOT_TITLES_MECH : SLOT_TITLES_VEHICLE;
    let enterIdx = 0;

    // 1. 手控武器槽 1–4（与现行正式版完全对齐）
    for (const slot of state.scene.visibleSlots) {
      const cands = (grp.slots[slot] || []).map(weaponById).filter(Boolean);
      const activeSet = state.manualSlots[slot];

      const block = document.createElement('div');
      block.className = 'ws-slot' + (animateEntrance ? ` ws-slot-enter-${Math.min(enterIdx, 3)}` : '');
      enterIdx++;

      const head = document.createElement('div');
      head.className = 'ws-slot-head';
      head.innerHTML = `<span class="ws-slot-num">${slot}</span><span class="ws-slot-key">${SLOT_KEYS[slot]}</span><span class="ws-slot-label">${titles[slot]}</span><span class="ws-slot-line"></span>`;

      if (activeSet.size > 1) {
        const tag = document.createElement('span');
        tag.className = 'ws-slot-tag';
        tag.textContent = `[×${activeSet.size}]`;
        head.appendChild(tag);
      } else if (activeSet.size === 0 && (cands.length > 0 || (state.scene.humanoid && slot === 2))) {
        const anyAiLive = cands.some(w => discoveredActiveAisOnWeapon(w.id).length > 0 && w.health > 0);
        const tag = document.createElement('span');
        tag.className = 'ws-slot-tag is-empty';
        tag.textContent = (state.scene.humanoid && slot === 2) ? '[精瞄]' : (anyAiLive ? '[AI托管]' : '[停用]');
        head.appendChild(tag);
      }

      block.appendChild(head);

      if (cands.length === 0) {
        const empty = document.createElement('div');
        empty.className = 'ws-empty';
        empty.textContent = '— 无授权武器 —';
        block.appendChild(empty);
      } else {
        for (const w of cands) {
          block.appendChild(buildManualWeaponCard(w, slot, activeSet.has(w.id)));
        }
      }
      els.slots.appendChild(block);
    }

    // 2. 仅展开「当前控制组通过 ai_targets 握手发现到的 AI」
    for (const ai of ais) {
      const folded = state.collapsedAis.has(ai.id);
      const block = document.createElement('div');
      block.className = 'ws-slot is-ai-group'
        + (ai.health <= 0 ? ' is-ai-destroyed' : (ai.mode === 'off' ? ' is-ai-off' : (ai.mode === 'hold' ? ' is-ai-hold' : '')))
        + (animateEntrance ? ` ws-slot-enter-${Math.min(enterIdx, 3)}` : '');
      enterIdx++;

      const head = document.createElement('div');
      head.className = 'ws-slot-head';

      const badge = document.createElement('span');
      badge.className = 'ws-slot-num';
      badge.textContent = ais.length > 1 ? `AI·P${ais.indexOf(ai) + 1}` : 'AI';
      head.appendChild(badge);

      const label = document.createElement('span');
      label.className = 'ws-slot-label ws-ai-head-title';
      label.textContent = (folded ? '▸ ' : '▾ ') + ai.name + (folded ? ` (${ai.enabledWeapons.size}/${ai.reachableWeapons.length})` : '');
      label.title = '点击折叠或展开此 AI 控制的武器清单';
      label.addEventListener('mousedown', ev => {
        if (ev.button !== 0) return;
        ev.preventDefault(); ev.stopPropagation();
        if (state.collapsedAis.has(ai.id)) state.collapsedAis.delete(ai.id);
        else state.collapsedAis.add(ai.id);
        renderAll(false);
      });
      head.appendChild(label);

      const line = document.createElement('span');
      line.className = 'ws-slot-line';
      head.appendChild(line);

      // AI 姿态切换（交战 / 停火 / 停机）
      const modeBtn = document.createElement('span');
      modeBtn.className = 'ws-ai-ctrl'
        + (ai.health <= 0 ? ' is-destroyed' : (ai.mode === 'hold' ? ' is-hold' : (ai.mode === 'off' ? ' is-off' : '')));
      modeBtn.textContent = ai.health <= 0 ? '损毁'
        : (ai.mode === 'auto' ? '交战' : (ai.mode === 'hold' ? '停火' : '停机'));
      modeBtn.title = '左键切换交战 / 停火跟瞄 / 停机，右键一键停机或恢复';
      if (ai.health > 0) {
        modeBtn.addEventListener('mousedown', ev => {
          if (ev.button !== 0 && ev.button !== 2) return;
          ev.preventDefault(); ev.stopPropagation();
          onAiModeClick(ai.id, ev.button === 2);
        });
      }
      head.appendChild(modeBtn);

      if (ai.canDrive && ai.health > 0) {
        const drv = document.createElement('span');
        drv.className = 'ws-ai-ctrl' + (ai.driveAuto && ai.mode !== 'off' ? ' is-on' : ' is-off');
        drv.textContent = ai.driveAuto && ai.mode !== 'off' ? '驾驶:开' : '驾驶:关';
        drv.title = '独立切换该 AI 的自动驾驶能力（不影响火控托管）';
        drv.addEventListener('mousedown', ev => {
          if (ev.button !== 0) return;
          ev.preventDefault(); ev.stopPropagation();
          ai.driveAuto = !ai.driveAuto;
          renderAll(false);
        });
        head.appendChild(drv);
      }

      if (ai.health > 0) {
        const anyOn = ai.enabledWeapons.size > 0;
        const allBtn = document.createElement('span');
        allBtn.className = 'ws-ai-ctrl' + (anyOn ? '' : ' is-off');
        allBtn.textContent = anyOn ? '全关' : '全开';
        allBtn.title = '一键关闭或恢复本 AI 管辖的全部武器';
        allBtn.addEventListener('mousedown', ev => {
          if (ev.button !== 0) return;
          ev.preventDefault(); ev.stopPropagation();
          onToggleAllWeaponsOfAi(ai.id);
        });
        head.appendChild(allBtn);
      }

      head.addEventListener('mouseenter', () => { state.hoveredAiId = ai.id; });
      head.addEventListener('mouseleave', () => { if (state.hoveredAiId === ai.id) state.hoveredAiId = null; });
      block.appendChild(head);

      if (!folded) {
        for (const wid of ai.reachableWeapons) {
          const w = weaponById(wid);
          if (!w) continue;
          block.appendChild(buildAiMemberRow(ai, w));
        }
      }

      els.slots.appendChild(block);
    }
  }

  function buildManualWeaponCard(weapon, slot, isManualActive) {
    const sev = healthSeverity(weapon.health);
    const discAis = discoveredActiveAisOnWeapon(weapon.id);
    const aiRunning = !isManualActive && discAis.length > 0 && sev !== 'DESTROYED';

    const item = document.createElement('div');
    item.className = 'ws-item';
    item.dataset.weaponId = weapon.id;
    if (isManualActive) item.classList.add('is-active');
    else if (aiRunning) item.classList.add('is-ai-live');
    applyDamageClasses(item, sev);

    const top = document.createElement('div');
    top.className = 'ws-item-top';

    const left = document.createElement('div');
    left.className = 'ws-item-left';
    left.innerHTML = '<span class="ws-pip"></span>';
    const name = document.createElement('span');
    name.className = 'ws-name';
    name.textContent = weapon.name;
    left.appendChild(name);
    top.appendChild(left);

    // 未手选且 AI 托管中时（此时无 .ws-rate 占宽）挂极轻只读托管提示，不与 ModePicker 抢宽
    if (aiRunning) {
      const topAi = discAis[0];
      const badge = document.createElement('span');
      badge.className = 'ws-ai-micro-badge' + (topAi.mode === 'hold' ? ' is-hold' : '');
      badge.textContent = discAis.length > 1 ? `${topAi.shortTag}+${discAis.length - 1}` : topAi.shortTag;
      top.appendChild(badge);
    }

    const ammo = document.createElement('span');
    ammo.className = 'ws-ammo';
    ammo.textContent = formatAmmoText(weapon, sev);
    top.appendChild(ammo);

    // 1:1 复现现行运行时：激活站行尾挂 ModePicker 入口 (.ws-rate)
    if (isManualActive && sev !== 'DESTROYED' && hasModePicker(weapon)) {
      top.appendChild(buildModePickerButton(weapon, item));
    }

    item.appendChild(top);

    if (weapon.belts.length > 1 && sev !== 'DESTROYED') {
      item.appendChild(buildBeltStrip(weapon, slot, item));
    }

    item.addEventListener('mousedown', ev => {
      if (ev.button !== 0 && ev.button !== 2) return;
      ev.preventDefault();
      onManualWeaponClick(slot, weapon.id, ev.button === 2);
    });
    item.addEventListener('mouseenter', () => setHoveredWeapon(weapon.id, item, null));
    item.addEventListener('mouseleave', () => clearHoveredWeapon(weapon.id, item));

    return item;
  }

  function buildAiMemberRow(ai, weapon) {
    const sev = healthSeverity(weapon.health);
    const role = evaluateAiRoleForWeapon(ai, weapon);
    const isEnabled = ai.enabledWeapons.has(weapon.id) && ai.health > 0 && sev !== 'DESTROYED';

    const item = document.createElement('div');
    item.className = 'ws-item is-ai-member';
    item.dataset.weaponId = weapon.id;
    item.dataset.aiId = ai.id;
    if (role.code === 'primary' || role.code === 'hold') item.classList.add('is-member-primary');
    else if (role.code === 'fallback') item.classList.add('is-member-fallback');
    else if (role.code === 'standby') item.classList.add('is-member-standby');
    applyDamageClasses(item, sev);

    const top = document.createElement('div');
    top.className = 'ws-item-top';

    const left = document.createElement('div');
    left.className = 'ws-item-left';
    left.innerHTML = '<span class="ws-pip"></span>';
    const name = document.createElement('span');
    name.className = 'ws-name';
    name.textContent = weapon.name;
    left.appendChild(name);
    top.appendChild(left);

    const stEl = document.createElement('span');
    stEl.className = 'ws-member-status';
    if (role.code === 'primary') stEl.classList.add('st-primary');
    else if (role.code === 'fallback') stEl.classList.add('st-fallback');
    else if (role.code === 'standby') stEl.classList.add('st-standby');
    else if (role.code === 'hold') stEl.classList.add('st-hold');
    else if (role.code === 'destroyed') stEl.classList.add('st-destroyed');
    stEl.textContent = role.text;
    top.appendChild(stEl);

    // AI 托管中且支持调档的武器同样提供行尾 ModePicker（与手控槽共享模式/射速状态）
    if (isEnabled && hasModePicker(weapon)) {
      top.appendChild(buildModePickerButton(weapon, item));
    }

    item.appendChild(top);

    // 若是纯 AI 武器（不在本组手控槽里）且有多弹种、且当前已启用，展开弹种条方便给 AI 切弹
    const inManualSlot = state.scene.visibleSlots.some(s => (activeGroup().slots[s] || []).includes(weapon.id));
    if (!inManualSlot && weapon.belts.length > 1 && isEnabled) {
      item.appendChild(buildBeltStrip(weapon, null, item));
    }

    item.addEventListener('mousedown', ev => {
      if (ev.button !== 0 && ev.button !== 2) return;
      ev.preventDefault();
      onToggleAiWeapon(ai.id, weapon.id);
    });
    item.addEventListener('mouseenter', () => {
      state.hoveredAiId = ai.id;
      setHoveredWeapon(weapon.id, item, null);
    });
    item.addEventListener('mouseleave', () => {
      if (state.hoveredAiId === ai.id) state.hoveredAiId = null;
      clearHoveredWeapon(weapon.id, item);
    });

    return item;
  }

  function buildModePickerButton(weapon, rowEl) {
    const btn = document.createElement('span');
    btn.className = 'ws-rate';
    btn.dataset.weaponId = weapon.id;
    btn.textContent = formatModePickerButtonText(weapon);
    btn.title = '悬停或点击展开贴行调档菜单，滚轮直接切档';

    btn.addEventListener('mouseenter', ev => {
      // 1:1 对齐 WeaponSelectorOverlay#ModePicker：斜向右移进已展开菜单时延后 150ms 防误触
      const dx = ev.clientX - state.lastMouseX;
      const dy = ev.clientY - state.lastMouseY;
      if (state.expandedPicker && state.expandedPicker.btnEl !== btn && dx > 0 && dy !== 0) {
        clearTimeout(state.pendingTimer);
        state.pendingPicker = btn;
        state.pendingTimer = setTimeout(() => {
          if (state.pendingPicker === btn) expandRateMenu(weapon.id, rowEl, btn);
        }, 150);
      } else {
        expandRateMenu(weapon.id, rowEl, btn);
      }
    });
    btn.addEventListener('mouseleave', () => {
      if (state.pendingPicker === btn) {
        clearTimeout(state.pendingTimer);
        state.pendingPicker = null;
      }
    });
    btn.addEventListener('mousedown', ev => {
      ev.preventDefault(); ev.stopPropagation();
      expandRateMenu(weapon.id, rowEl, btn);
    });
    btn.addEventListener('wheel', ev => {
      ev.preventDefault(); ev.stopPropagation();
      if (ev.deltaY === 0) return;
      expandRateMenu(weapon.id, rowEl, btn);
      cyclePickerByWheel(weapon.id, ev.deltaY > 0 ? 1 : -1, null);
    }, { passive: false });

    return btn;
  }

  function buildBeltStrip(weapon, slot, rowEl) {
    const selBelt = state.selectedBelts.get(weapon.id) || 0;
    const strip = document.createElement('div');
    strip.className = 'ws-belts';
    weapon.belts.forEach((b, idx) => {
      const bEl = document.createElement('span');
      bEl.className = 'ws-belt' + (idx === selBelt ? ' is-selected' : '');
      const prefix = slot === 1 && idx < 4 ? `${idx + 1} ` : '';
      bEl.textContent = `${prefix}${b.label} ${b.count}`;
      bEl.addEventListener('mousedown', ev => {
        if (ev.button !== 0 && ev.button !== 2) return;
        ev.preventDefault(); ev.stopPropagation();
        onBeltChipClick(slot, weapon.id, idx, ev.button === 2);
      });
      bEl.addEventListener('mouseenter', () => setHoveredWeapon(weapon.id, rowEl, idx));
      bEl.addEventListener('mouseleave', () => { if (state.hoveredBeltIdx === idx) state.hoveredBeltIdx = null; });
      strip.appendChild(bEl);
    });
    return strip;
  }

  function applyDamageClasses(el, sev) {
    if (sev === 'DESTROYED') el.classList.add('is-destroyed');
    else if (sev === 'CRITICAL') el.classList.add('is-critical');
    else if (sev === 'DAMAGED') el.classList.add('is-damaged');
    else if (sev === 'LIGHT') el.classList.add('is-light-damage');
  }

  function formatAmmoText(weapon, sev) {
    if (sev === 'DESTROYED') return '损毁';
    const sel = state.selectedBelts.get(weapon.id) || 0;
    if (weapon.belts.length > 1 && weapon.belts[sel]) {
      return `${weapon.belts[sel].label} ${weapon.belts[sel].count}`;
    }
    return weapon.ammoText;
  }

  function renderHint() {
    const hasSubGroups = state.scene.controlGroups.length > 1;
    const hasAi = discoveredAis().length > 0;
    const parts = ['LMB 单选', 'RMB 多选/取消', '滚轮调档'];
    if (hasAi) parts.push('AI 区内点击开关托管');
    if (hasSubGroups) parts.push('TAB 短按切组');
    else if (state.scene.humanoid) parts.push('TAB 短按切模式');
    els.hint.textContent = parts.join(' · ');
  }

  function renderInspector() {
    els.sceneDesc.textContent = state.scene.description;

    // 1. 武器站仲裁表
    els.arbTable.innerHTML = '';
    const head = document.createElement('div');
    head.className = 'arb-row arb-head';
    head.innerHTML = '<span>武器站（当前模式/射速）</span><span>最高生效方</span><span>托管链</span><span>仲裁说明</span>';
    els.arbTable.appendChild(head);

    for (const w of state.scene.weapons) {
      const st = evaluateWeaponState(w);
      const m = currentModeObj(w);
      const modeInfo = hasModePicker(w)
        ? ` · ${m ? m.label : ''}${isRateAdjustable(w) ? ' ' + (state.selectedRates.get(w.id) ?? w.fireRates[0]) + 'RPM' : ''}`
        : '';
      const row = document.createElement('div');
      row.className = 'arb-row';
      row.innerHTML = `
        <strong>${w.name}<span style="color:#7c9792;font-weight:400;font-size:11px;">${modeInfo}</span></strong>
        <span>${st.owner}</span>
        <span><i class="arb-badge st-${st.kind}">${st.label}</i></span>
        <span style="color:#859b95;font-size:11px;">${st.detail}</span>
      `;
      els.arbTable.appendChild(row);
    }

    // 2. 控制组信号握手结果 + AI 控制集
    const sent = activeGroup().aiTargets || [];
    els.handshakeBar.innerHTML =
      `当前组 <b>${activeGroup().name}</b> 发出握手频道 ai_targets: `
      + (sent.length > 0 ? sent.map(c => `<b>${c}</b>`).join(' , ') : '<span>（空）</span>');

    els.aiWireList.innerHTML = '';
    if (state.ais.length === 0) {
      els.aiWireList.innerHTML = '<div class="wire-empty">本载具未安装 BasicAiSubsystem。</div>';
      return;
    }

    for (const ai of state.ais) {
      const matched = matchedHandshakeChannels(ai);
      const discovered = matched.length > 0;
      const card = document.createElement('div');
      card.className = 'wire-card'
        + (!discovered ? ' is-undiscovered' : (ai.health <= 0 ? ' is-destroyed' : (ai.mode === 'off' ? ' is-off' : '')));

      const weaponsStr = ai.reachableWeapons.map(wid => {
        const w = weaponById(wid);
        return ai.enabledWeapons.has(wid) ? `[✓ ${w.name}]` : `[× ${w.name}]`;
      }).join('  ');

      const chMeta = discovered
        ? `握手命中: ${matched.join(', ')}`
        : `未命中（接受: ${ai.aiControlInputs.length ? ai.aiControlInputs.join(', ') : '[] 无'}）`;
      const driveStr = ai.canDrive ? ` · drive=${ai.driveAuto && ai.mode !== 'off' ? 'ON' : 'OFF'}` : '';

      card.innerHTML = `
        <div class="wire-card-top">
          <span class="wire-card-title">${ai.name} (${ai.id})</span>
          ${discovered
            ? `<span class="wire-card-meta">mode=${ai.mode.toUpperCase()}${driveStr}</span>`
            : '<span class="wire-tag-locked">未发现 · 不可管</span>'}
        </div>
        <div class="wire-card-weapons">${chMeta}<br>${weaponsStr}</div>
      `;
      els.aiWireList.appendChild(card);
    }
  }

  function setHoveredWeapon(weaponId, rowEl, beltIdx) {
    const changed = state.hoveredWeaponId !== weaponId || state.hoveredRowEl !== rowEl;
    state.hoveredWeaponId = weaponId;
    state.hoveredRowEl = rowEl;
    state.hoveredBeltIdx = beltIdx;
    if (changed) state.hoverStartMs = performance.now();

    for (const el of els.slots.querySelectorAll('.ws-item')) {
      el.classList.toggle('is-hovered', el === rowEl);
      el.classList.toggle('is-linked-hover', el !== rowEl && el.dataset.weaponId === weaponId);
    }
  }

  function clearHoveredWeapon(weaponId, rowEl) {
    if (state.expandedPicker && state.expandedPicker.rowEl === rowEl) {
      // 侧滑菜单展开时，移开主行仍保持该站高亮和折线（与 WeaponSelectorOverlay 一致）
      return;
    }
    rowEl.classList.remove('is-hovered');
    if (state.hoveredWeaponId === weaponId && state.hoveredRowEl === rowEl) {
      if (state.expandedPicker) {
        setHoveredWeapon(state.expandedPicker.weaponId, state.expandedPicker.rowEl, null);
      } else {
        state.hoveredWeaponId = null;
        state.hoveredRowEl = null;
        state.hoveredBeltIdx = null;
        state.projectedMuzzles = [];
        for (const el of els.slots.querySelectorAll('.ws-item.is-linked-hover')) {
          el.classList.remove('is-linked-hover');
        }
      }
    }
  }

  function updateViewHint() {
    const presetLabel = VIEW_PRESETS[state.autoPreset].label;
    els.viewHint.textContent = `${state.customOrbited ? '自由视角' : presetLabel} · 拖拽旋转 / 双击复位`;
  }

  /* ── 3D 投影与 KeepOutRect#withMenu 45° 绕线 ── */
  function rotatePoint(x, y, z, yawDeg, pitchDeg) {
    const ry = yawDeg * Math.PI / 180, rx = pitchDeg * Math.PI / 180;
    const cy = Math.cos(ry), sy = Math.sin(ry);
    const x1 = x * cy + z * sy, z1 = -x * sy + z * cy;
    const cx = Math.cos(rx), sx = Math.sin(rx);
    return { x: x1, y: y * cx - z1 * sx, z: y * sx + z1 * cx };
  }

  function boxCorners(b) {
    const out = [];
    for (const sx of [-1, 1]) for (const sy of [-1, 1]) for (const sz of [-1, 1]) {
      out.push([b.cx + sx * b.hx, b.cy + sy * b.hy, b.cz + sz * b.hz]);
    }
    return out;
  }

  const BOX_FACES = [
    [0, 1, 3, 2], [4, 6, 7, 5], [0, 4, 5, 1],
    [2, 3, 7, 6], [0, 2, 6, 4], [1, 5, 7, 3]
  ];
  const BOX_EDGES = [
    [0, 1], [1, 3], [3, 2], [2, 0], [4, 5], [5, 7],
    [7, 6], [6, 4], [0, 4], [1, 5], [2, 6], [3, 7]
  ];

  function computeProjection(width, height, yaw, pitch, zoom) {
    const pts = [];
    for (const b of state.scene.chassis) pts.push(...boxCorners(b));
    for (const w of state.scene.weapons) {
      for (const b of w.hitboxes) pts.push(...boxCorners(b));
      for (const m of w.muzzles) pts.push([m.x, m.y, m.z]);
    }
    let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
    for (const p of pts) {
      const r = rotatePoint(p[0], p[1], p[2], yaw, pitch);
      if (r.x < minX) minX = r.x; if (r.x > maxX) maxX = r.x;
      if (r.y < minY) minY = r.y; if (r.y > maxY) maxY = r.y;
    }
    const scale = Math.min((width - 56) / Math.max(0.5, maxX - minX), (height - 56) / Math.max(0.5, maxY - minY)) * 0.88 * zoom;
    const midX = (minX + maxX) * 0.5, midY = (minY + maxY) * 0.5;
    return (x, y, z) => {
      const r = rotatePoint(x, y, z, yaw, pitch);
      return { x: width * 0.5 + (r.x - midX) * scale, y: height * 0.5 - (r.y - midY) * scale, z: r.z };
    };
  }

  function drawBox3D(ctx, proj, box, fillStyle, strokeStyle, lineWidth, halo) {
    const c = boxCorners(box).map(p => proj(p[0], p[1], p[2]));
    if (fillStyle) {
      ctx.fillStyle = fillStyle;
      const faces = BOX_FACES.map(idx => ({
        idx, z: (c[idx[0]].z + c[idx[1]].z + c[idx[2]].z + c[idx[3]].z) * 0.25
      })).sort((a, b) => a.z - b.z);
      for (const f of faces) {
        ctx.beginPath(); ctx.moveTo(c[f.idx[0]].x, c[f.idx[0]].y);
        for (let i = 1; i < 4; i++) ctx.lineTo(c[f.idx[i]].x, c[f.idx[i]].y);
        ctx.closePath(); ctx.fill();
      }
    }
    if (strokeStyle) {
      if (halo) {
        ctx.strokeStyle = 'rgba(17, 20, 18, 0.72)'; ctx.lineWidth = lineWidth + 2.2;
        ctx.beginPath(); for (const [a, b] of BOX_EDGES) { ctx.moveTo(c[a].x, c[a].y); ctx.lineTo(c[b].x, c[b].y); } ctx.stroke();
      }
      ctx.strokeStyle = strokeStyle; ctx.lineWidth = lineWidth;
      ctx.beginPath(); for (const [a, b] of BOX_EDGES) { ctx.moveTo(c[a].x, c[a].y); ctx.lineTo(c[b].x, c[b].y); } ctx.stroke();
    }
  }

  function drawDiamond(ctx, x, y, r, fill, stroke) {
    ctx.beginPath();
    ctx.moveTo(x, y - r); ctx.lineTo(x + r, y); ctx.lineTo(x, y + r); ctx.lineTo(x - r, y);
    ctx.closePath();
    if (fill) { ctx.fillStyle = fill; ctx.fill(); }
    if (stroke) { ctx.strokeStyle = stroke; ctx.lineWidth = 1.2; ctx.stroke(); }
  }

  /** 1:1 复现 2026-12-29 WeaponSelectorGeometry#routeCallout + KeepOutRect#withMenu */
  function routeCallout(sx, sy, targets, viewW, viewH, menuRect) {
    if (!targets || targets.length === 0) return null;
    let keepOut = { x1: viewW * 0.35, y1: viewH * 0.21, x2: viewW * 0.65, y2: viewH * 0.67 };
    if (menuRect) {
      keepOut = {
        x1: Math.min(keepOut.x1, menuRect.x - 5),
        y1: Math.min(keepOut.y1, menuRect.y - 5),
        x2: Math.max(keepOut.x2, menuRect.x + menuRect.w + 5),
        y2: Math.max(keepOut.y2, menuRect.y + menuRect.h + 5)
      };
    }

    let sumTy = 0, minTy = Infinity, maxTy = -Infinity, minTx = Infinity;
    for (const t of targets) {
      sumTy += t.y; if (t.y < minTy) minTy = t.y; if (t.y > maxTy) maxTy = t.y; if (t.x < minTx) minTx = t.x;
    }
    const avgTy = sumTy / targets.length;
    const topCorridor = Math.max(12, keepOut.y1 - 18);
    const botCorridor = Math.min(viewH - 12, keepOut.y2 + 18);
    let corridorY;
    if (sy >= keepOut.y2 + 4 && minTy >= keepOut.y2 + 4) corridorY = sy;
    else if (sy <= keepOut.y1 - 4 && maxTy <= keepOut.y1 - 4) corridorY = sy;
    else corridorY = (Math.abs(sy - topCorridor) + Math.abs(avgTy - topCorridor))
      < (Math.abs(sy - botCorridor) + Math.abs(avgTy - botCorridor)) ? topCorridor : botCorridor;

    const leadX = sx + 10;
    const dy1 = Math.abs(corridorY - sy);
    const maxStep1 = Math.max(0, keepOut.x1 - leadX);
    const step1 = Math.min(dy1, maxStep1);
    const enterX = leadX + step1;
    let hubX = Math.max(enterX + 16, Math.min(keepOut.x2 + 10, minTx - 20));
    if (hubX < keepOut.x2 && sy > keepOut.y1 && sy < keepOut.y2) hubX = Math.max(hubX, keepOut.x2 + 4);

    const trunk = [{ x: sx, y: sy }];
    if (dy1 < 1.5) {
      trunk.push({ x: hubX, y: corridorY });
    } else {
      trunk.push({ x: leadX, y: sy });
      if (dy1 > step1) trunk.push({ x: enterX, y: sy + Math.sign(corridorY - sy) * step1 });
      trunk.push({ x: enterX, y: corridorY }, { x: hubX, y: corridorY });
    }

    const branches = targets.map(t => {
      const dy2 = Math.abs(t.y - corridorY), dx2 = t.x - hubX;
      const b = [{ x: hubX, y: corridorY }];
      if (dx2 > dy2 + 10) b.push({ x: hubX + dy2, y: t.y }, t);
      else if (dx2 > 12 && dy2 > 12) b.push({ x: Math.max(hubX + 8, t.x - Math.min(dx2 * 0.45, dy2)), y: corridorY }, t);
      else b.push(t);
      return b;
    });
    return { trunk, branches, hubX, hubY: corridorY };
  }

  function polylineLen(pts) {
    let s = 0;
    for (let i = 0; i < pts.length - 1; i++) s += Math.hypot(pts[i + 1].x - pts[i].x, pts[i + 1].y - pts[i].y);
    return s;
  }

  function strokePartialPolyline(ctx, pts, maxDist, width, color) {
    if (pts.length < 2 || maxDist <= 0.1) return;
    ctx.beginPath(); ctx.moveTo(pts[0].x, pts[0].y);
    let rem = maxDist;
    for (let i = 0; i < pts.length - 1 && rem > 0.05; i++) {
      const a = pts[i], b = pts[i + 1], seg = Math.hypot(b.x - a.x, b.y - a.y);
      if (seg <= 0.01) continue;
      if (rem >= seg) { ctx.lineTo(b.x, b.y); rem -= seg; }
      else { const f = rem / seg; ctx.lineTo(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f); break; }
    }
    ctx.strokeStyle = color; ctx.lineWidth = width; ctx.lineJoin = 'miter'; ctx.stroke();
  }

  function renderFrame(nowMs) {
    const dt = clamp((nowMs - state.lastFrameMs) / 1000, 0, 0.05);
    state.lastFrameMs = nowMs;

    const targetBlend = (state.hoveredWeaponId || state.hoveredAiId) ? 1 : 0;
    state.hoverBlend += (targetBlend - state.hoverBlend) * (1 - Math.exp(-dt / 0.042));
    if (Math.abs(targetBlend - state.hoverBlend) < 0.002) state.hoverBlend = targetBlend;

    if (state.resetting) {
      const vp = VIEW_PRESETS[state.autoPreset];
      const t = easeOutCubic((nowMs - state.resetStartMs) / 180);
      state.yaw = state.resetFrom.yaw + shortestAngleDelta(state.resetFrom.yaw, vp.yaw) * t;
      state.pitch = state.resetFrom.pitch + (vp.pitch - state.resetFrom.pitch) * t;
      state.zoom = state.resetFrom.zoom + (1.0 - state.resetFrom.zoom) * t;
      if (t >= 1) { state.yaw = vp.yaw; state.pitch = vp.pitch; state.zoom = 1.0; state.resetting = false; }
    }

    const openT = easeOutCubic((nowMs - state.openStartMs) / 160);
    const hoverT = state.hoveredWeaponId ? easeOutCubic((nowMs - state.hoverStartMs) / 125) : 0;
    if (state.expandedPicker) positionRateMenu();

    draw3DCanvas(openT, hoverT);
    drawCalloutCanvas(hoverT);
    requestAnimationFrame(renderFrame);
  }

  function draw3DCanvas(openT, hoverT) {
    const canvas = els.modelCanvas;
    const rectW = canvas.clientWidth || 460, rectH = canvas.clientHeight || 619;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    if (canvas.width !== Math.round(rectW * dpr) || canvas.height !== Math.round(rectH * dpr)) {
      canvas.width = Math.round(rectW * dpr); canvas.height = Math.round(rectH * dpr);
    }

    const ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, rectW, rectH);

    const accent = state.accentRgb, hoverDim = state.hoverBlend;
    const proj = computeProjection(rectW, rectH, state.yaw + (1 - openT) * 6.5, state.pitch, state.zoom * (0.92 + 0.08 * openT));

    for (const part of state.scene.chassis) {
      drawBox3D(ctx, proj, part, rgbStr(accent, lerp(0.11, 0.06, hoverDim) * openT),
        rgbStr(durabilityRgb(part.health, accent), lerp(0.78, 0.36, hoverDim) * openT), 1.6, true);
    }

    for (const gs of state.scene.ghostSubsystems) {
      const fault = gs.health < 0.999, gRgb = durabilityRgb(gs.health, accent);
      drawBox3D(ctx, proj, gs,
        rgbStr(gRgb, (fault ? 0.42 : 0.09) * openT * lerp(1, 0.5, hoverDim)),
        rgbStr(gRgb, (fault ? 0.85 : 0.22) * openT * lerp(1, 0.4, hoverDim)), fault ? 1.2 : 0.8, false);
    }

    // 仅渲染已握手发现的 AI 核心（统一使用 HUD 主色，未发现的 AI 退化为普通非武器幽灵骨）
    state.projectedAiCenters.clear();
    const discSet = new Set(discoveredAis().map(a => a.id));
    const hoveredActiveAis = state.hoveredWeaponId ? discoveredActiveAisOnWeapon(state.hoveredWeaponId) : [];
    const hoveredAiIds = new Set(hoveredActiveAis.map(a => a.id));
    if (state.hoveredAiId) hoveredAiIds.add(state.hoveredAiId);

    for (const ai of state.ais) {
      if (!discSet.has(ai.id)) {
        drawBox3D(ctx, proj, ai.box, rgbStr(accent, 0.07 * openT), rgbStr(accent, 0.18 * openT), 0.8, false);
        continue;
      }
      const center = proj(ai.box.cx, ai.box.cy, ai.box.cz);
      state.projectedAiCenters.set(ai.id, center);
      const isFocused = hoveredAiIds.has(ai.id);
      const isPrimaryFocus = state.hoveredAiId === ai.id || (hoveredActiveAis[0] && hoveredActiveAis[0].id === ai.id);
      const boxRgb = durabilityRgb(ai.health, accent);
      drawBox3D(ctx, proj, ai.box,
        rgbStr(boxRgb, (isPrimaryFocus ? 0.38 : (isFocused ? 0.24 : (ai.mode !== 'off' ? 0.14 : 0.06))) * openT),
        rgbStr(boxRgb, (isPrimaryFocus ? 0.95 : (isFocused ? 0.72 : (ai.mode !== 'off' ? 0.50 : 0.22))) * openT),
        isPrimaryFocus ? 1.6 : 1.0, isFocused);

      if (isFocused || ai.mode !== 'off') {
        drawDiamond(ctx, center.x, center.y, isPrimaryFocus ? 6.0 : 4.2, rgbStr(boxRgb, isFocused ? 0.95 : 0.55), '#111412');
        if (isFocused) {
          ctx.font = 'bold 10px "Microsoft YaHei", sans-serif';
          const lbl = ai.shortTag && hoveredAiIds.size > 1 ? ai.shortTag : ai.name;
          const tw = ctx.measureText(lbl).width + 10;
          ctx.fillStyle = 'rgba(14, 18, 16, 0.88)';
          ctx.fillRect(center.x - tw * 0.5, center.y + 9, tw, 16);
          ctx.strokeStyle = rgbStr(boxRgb, isPrimaryFocus ? 0.92 : 0.58); ctx.lineWidth = 1;
          ctx.strokeRect(center.x - tw * 0.5, center.y + 9, tw, 16);
          ctx.fillStyle = rgbStr(boxRgb, 1); ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
          ctx.fillText(lbl, center.x, center.y + 17);
        }
      }
    }

    const rightEl = els.modelCanvas.parentElement;
    const rightLeft = rightEl.offsetLeft, rightTop = rightEl.offsetTop;
    const hoveredProjected = [];

    for (const w of state.scene.weapons) {
      const isHover = state.hoveredWeaponId === w.id;
      const heldSlots = manualSlotsHolding(w.id);
      const isManual = heldSlots.length > 0;
      const discAis = discoveredActiveAisOnWeapon(w.id);
      const isAiFocus = state.hoveredAiId && discAis.some(a => a.id === state.hoveredAiId);
      const isAiLive = !isManual && discAis.length > 0 && w.health > 0;
      const destroyed = w.health <= 0, fault = w.health < 0.999;
      const baseRgb = durabilityRgb(w.health, accent);

      // 弹药架（多弹药架投影邻近时自动竖向避让标签，防止侧并排弹箱文字重叠）
      const selBeltIdx = state.hoveredBeltIdx !== null && isHover ? state.hoveredBeltIdx : (state.selectedBelts.get(w.id) || 0);
      const selBelt = w.belts[selBeltIdx];
      const rackLabels = [];
      for (const rack of (w.racks || [])) {
        const primary = !selBelt || !selBelt.rackId || selBelt.rackId === rack.id;
        const rRgb = durabilityRgb(rack.health, accent);
        drawBox3D(ctx, proj, rack,
          rgbStr(rRgb, (isHover ? (primary ? 0.45 : 0.18) : (isManual && primary ? 0.28 : 0.08)) * openT),
          (isHover || (isManual && primary)) ? rgbStr(rRgb, (isHover ? (primary ? 0.85 : 0.35) : 0.40) * openT) : null, 1, false);
        if (isHover && hoverT > 0.1) {
          const rc = proj(rack.cx, rack.cy, rack.cz);
          ctx.font = 'bold 10px Consolas, "Microsoft YaHei", sans-serif';
          const tw = ctx.measureText(rack.label).width + 8;
          rackLabels.push({ x: rc.x, y: rc.y, tw, label: rack.label, rRgb, primary });
        }
      }
      if (rackLabels.length > 0) {
        const placed = [];
        for (const rl of rackLabels) {
          let ly = rl.y;
          for (const prev of placed) {
            const xOverlap = Math.abs(rl.x - prev.x) < (rl.tw + prev.tw) * 0.5 + 4;
            const yOverlap = Math.abs(ly - prev.y) < 17;
            if (xOverlap && yOverlap) ly = prev.y + 18;
          }
          placed.push({ x: rl.x, y: ly, tw: rl.tw });
          ctx.font = 'bold 10px Consolas, "Microsoft YaHei", sans-serif';
          ctx.fillStyle = `rgba(14, 18, 16, ${(0.86 * hoverT).toFixed(2)})`;
          ctx.fillRect(rl.x - rl.tw * 0.5, ly - 8, rl.tw, 15);
          ctx.strokeStyle = rgbStr(rl.rRgb, (rl.primary ? 0.9 : 0.4) * hoverT); ctx.lineWidth = 1;
          ctx.strokeRect(rl.x - rl.tw * 0.5, ly - 8, rl.tw, 15);
          ctx.fillStyle = rgbStr(rl.rRgb, (rl.primary ? 1.0 : 0.58) * hoverT); ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
          ctx.fillText(rl.label, rl.x, ly);
        }
      }

      // 受击箱
      for (const hb of (w.hitboxes || [])) {
        const hFill = (isHover || isAiFocus ? 0.56 : (isManual || isAiLive ? 0.36 : 0.12)) * openT * (isHover || isAiFocus ? 1 : lerp(1, 0.32, hoverDim));
        const hLine = (isHover || isAiFocus ? 0.98 : (isManual || isAiLive || fault ? 0.78 : 0.22)) * openT * (isHover || isAiFocus ? 1 : lerp(1, 0.35, hoverDim));
        drawBox3D(ctx, proj, hb, rgbStr(baseRgb, hFill), rgbStr(baseRgb, hLine), isHover || isAiFocus ? 1.5 : 1.0, false);
      }

      // 内部总线：悬停武器或 AI 块时绘制高优粗虚线 + 低优细点线（单主题色）
      if ((isHover || isAiFocus) && w.muzzles.length > 0) {
        const aisToDraw = state.hoveredAiId ? discAis.filter(a => a.id === state.hoveredAiId) : discAis;
        aisToDraw.forEach((ai, i) => {
          const aiPt = state.projectedAiCenters.get(ai.id);
          if (!aiPt) return;
          const isTop = i === 0 && (!state.hoveredAiId || discAis[0]?.id === ai.id);
          ctx.save();
          ctx.setLineDash(isTop ? [5, 3] : [2, 4]);
          ctx.strokeStyle = rgbStr(accent, (isTop ? 0.88 : 0.50) * openT);
          ctx.lineWidth = isTop ? 1.5 : 1.0;
          ctx.beginPath();
          for (const mz of w.muzzles) {
            const mp = proj(mz.x, mz.y, mz.z);
            ctx.moveTo(aiPt.x, aiPt.y); ctx.lineTo(mp.x, mp.y);
          }
          ctx.stroke(); ctx.restore();
        });
      }

      let badgeDrawn = false;
      for (const m of w.muzzles) {
        const mp = proj(m.x, m.y, m.z);
        if (isHover) hoveredProjected.push({ x: rightLeft + mp.x, y: rightTop + mp.y });
        const alpha = (isHover || isAiFocus ? 1.0 : lerp(isManual || isAiLive || fault ? 0.95 : 0.44, fault ? 0.55 : 0.28, hoverDim)) * openT;

        if (!destroyed && (isHover || isManual || isAiLive || isAiFocus)) {
          const tip = proj(m.x + m.dx * 0.65, m.y + m.dy * 0.65, m.z + m.dz * 0.65);
          ctx.strokeStyle = rgbStr(baseRgb, alpha * 0.82); ctx.lineWidth = 1.2;
          ctx.beginPath(); ctx.moveTo(mp.x, mp.y); ctx.lineTo(tip.x, tip.y); ctx.stroke();
        }

        if (destroyed) {
          const r = isHover ? 6.5 : 5.2;
          ctx.strokeStyle = `rgba(17, 20, 18, ${0.85 * openT})`; ctx.lineWidth = 3.2;
          ctx.beginPath(); ctx.moveTo(mp.x - r, mp.y - r); ctx.lineTo(mp.x + r, mp.y + r);
          ctx.moveTo(mp.x - r, mp.y + r); ctx.lineTo(mp.x + r, mp.y - r); ctx.stroke();
          ctx.strokeStyle = rgbStr(baseRgb, alpha); ctx.lineWidth = 1.6; ctx.stroke();
        } else {
          const r = isHover || isAiFocus ? 6.8 : (isManual || isAiLive ? 5.2 : 4.0);
          drawDiamond(ctx, mp.x, mp.y, r + 1.6, `rgba(17, 20, 18, ${alpha})`);
          drawDiamond(ctx, mp.x, mp.y, r, rgbStr(baseRgb, alpha));
          if (!isManual && !isHover && !isAiFocus) {
            drawDiamond(ctx, mp.x, mp.y, Math.max(1.8, r - 2.0), isAiLive ? 'rgba(17, 20, 18, 0.72)' : 'rgba(17, 20, 18, 0.95)');
          }
        }

        if (isHover && hoverT > 0.03) {
          const b = 12.5 + 7.5 * (1 - hoverT), arm = 4.5;
          ctx.strokeStyle = rgbStr(baseRgb, hoverT); ctx.lineWidth = 1.3;
          ctx.beginPath();
          ctx.moveTo(mp.x - b, mp.y - b + arm); ctx.lineTo(mp.x - b, mp.y - b); ctx.lineTo(mp.x - b + arm, mp.y - b);
          ctx.moveTo(mp.x + b - arm, mp.y - b); ctx.lineTo(mp.x + b, mp.y - b); ctx.lineTo(mp.x + b, mp.y - b + arm);
          ctx.moveTo(mp.x - b, mp.y + b - arm); ctx.lineTo(mp.x - b, mp.y + b); ctx.lineTo(mp.x - b + arm, mp.y + b);
          ctx.moveTo(mp.x + b - arm, mp.y + b); ctx.lineTo(mp.x + b, mp.y + b); ctx.lineTo(mp.x + b, mp.y + b - arm);
          ctx.stroke();
        }

        if (!badgeDrawn && !destroyed && (isManual || isAiLive)) {
          badgeDrawn = true;
          const badgeTxt = isManual
            ? heldSlots.join('/')
            : (discAis.length > 1 ? `${discAis[0].shortTag}+${discAis.length - 1}` : discAis[0].shortTag);
          ctx.font = 'bold 10px Consolas, "Microsoft YaHei", sans-serif';
          const bw = Math.max(15, ctx.measureText(badgeTxt).width + 7);
          const bx = mp.x + 9, by = mp.y - 14;
          if (isManual) {
            // 手控炮口标：实心反色块
            ctx.fillStyle = rgbStr(accent, alpha);
            ctx.fillRect(bx, by, bw, 14);
            ctx.fillStyle = '#111412';
          } else {
            // AI 托管炮口标：暗底 + 虚线主题色框 + 主题色文字
            ctx.fillStyle = `rgba(14, 18, 16, ${(0.86 * alpha).toFixed(3)})`;
            ctx.fillRect(bx, by, bw, 14);
            ctx.save();
            ctx.setLineDash([3, 2]);
            ctx.strokeStyle = rgbStr(accent, 0.88 * alpha);
            ctx.lineWidth = 1;
            ctx.strokeRect(bx + 0.5, by + 0.5, bw - 1, 13);
            ctx.restore();
            ctx.fillStyle = rgbStr(accent, alpha);
          }
          ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
          ctx.fillText(badgeTxt, bx + bw * 0.5, by + 7.5);
        }
      }
    }

    state.projectedMuzzles = hoveredProjected;
  }

  function drawCalloutCanvas(hoverT) {
    const canvas = els.calloutCanvas;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    if (canvas.width !== Math.round(STAGE_W * dpr) || canvas.height !== Math.round(STAGE_H * dpr)) {
      canvas.width = Math.round(STAGE_W * dpr); canvas.height = Math.round(STAGE_H * dpr);
    }

    const ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, STAGE_W, STAGE_H);

    if (!state.hoveredWeaponId || !state.hoveredRowEl || state.projectedMuzzles.length === 0 || hoverT <= 0.002) return;

    const frameRect = els.frame.getBoundingClientRect();
    const rowRect = state.hoveredRowEl.getBoundingClientRect();
    const scale = frameRect.width / STAGE_W;
    if (!(scale > 0.01)) return;

    const sx = (rowRect.right - frameRect.left) / scale;
    const sy = (rowRect.top - frameRect.top) / scale + Math.min(18, (rowRect.height / scale) * 0.5);

    // 读取展开中的 #ws-rates 边界，供 KeepOutRect#withMenu 在 24px 窄缝内绕行
    let menuRect = null;
    if (state.expandedPicker && els.ratesMenu.classList.contains('is-open')) {
      const mr = els.ratesMenu.getBoundingClientRect();
      if (mr.width > 0 && mr.height > 0) {
        menuRect = {
          x: (mr.left - frameRect.left) / scale,
          y: (mr.top - frameRect.top) / scale,
          w: mr.width / scale,
          h: mr.height / scale
        };
      }
    }

    const route = routeCallout(sx, sy, state.projectedMuzzles, STAGE_W, STAGE_H, menuRect);
    if (!route) return;

    const weapon = weaponById(state.hoveredWeaponId);
    const lineRgb = durabilityRgb(weapon.health, state.accentRgb);

    const trunkLen = polylineLen(route.trunk);
    let maxBranch = 0;
    for (const b of route.branches) maxBranch = Math.max(maxBranch, polylineLen(b));
    const budget = (trunkLen + maxBranch) * hoverT;
    const trunkBudget = Math.min(budget, trunkLen);
    const branchBudget = Math.max(0, budget - trunkLen);

    const alpha = Math.min(1, hoverT * 2.4);
    const casing = `rgba(17, 20, 18, ${(0.67 * alpha).toFixed(3)})`;
    const core = rgbStr(lineRgb, 0.96 * alpha);

    strokePartialPolyline(ctx, route.trunk, trunkBudget, 2.8, casing);
    if (branchBudget > 0.1) for (const b of route.branches) strokePartialPolyline(ctx, b, branchBudget, 2.8, casing);
    strokePartialPolyline(ctx, route.trunk, trunkBudget, 1.1, core);
    if (branchBudget > 0.1) for (const b of route.branches) strokePartialPolyline(ctx, b, branchBudget, 1.1, core);

    const sScale = 0.55 + 0.45 * Math.min(1, hoverT * 3);
    drawDiamond(ctx, sx, sy, 4.2 * sScale, `rgba(17, 20, 18, ${alpha})`);
    drawDiamond(ctx, sx, sy, 3.2 * sScale, core);

    if (state.projectedMuzzles.length > 1 && budget >= trunkLen - 0.5) {
      ctx.fillStyle = `rgba(17, 20, 18, ${alpha})`;
      ctx.fillRect(route.hubX - 4, route.hubY - 4, 8, 8);
      ctx.strokeStyle = core; ctx.lineWidth = 1;
      ctx.strokeRect(route.hubX - 3.5, route.hubY - 3.5, 7, 7);
    }
  }

  function updateStageScale() {
    els.frame.style.setProperty('--stage-scale', String(els.shell.clientWidth / STAGE_W));
    if (state.expandedPicker) positionRateMenu();
  }

  function bindInteractiveEvents() {
    window.addEventListener('mousemove', ev => {
      state.lastMouseX = ev.clientX;
      state.lastMouseY = ev.clientY;
      if (!state.dragging) return;
      const dx = ev.clientX - state.dragLastX, dy = ev.clientY - state.dragLastY;
      state.dragLastX = ev.clientX; state.dragLastY = ev.clientY;
      state.customOrbited = true;
      state.yaw = (state.yaw + dx * 0.65) % 360;
      state.pitch = clamp(state.pitch + dy * 0.55, -85, 89);
      updateViewHint();
    });
    window.addEventListener('mouseup', () => { state.dragging = false; });

    // 点空白处收起贴行菜单（与 WeaponSelectorClient#onMouseButtonFallback 一致）
    els.frame.addEventListener('mousedown', ev => {
      if (state.expandedPicker && !els.ratesMenu.contains(ev.target) && !ev.target.closest('.ws-rate')) {
        collapseRateMenu();
      }
    });

    // 滚轮在 #ws-rates 贴行菜单内切档（与 WeaponSelectorOverlay.ensureDocument 一致）
    els.ratesMenu.addEventListener('wheel', ev => {
      if (!state.expandedPicker || ev.deltaY === 0) return;
      ev.preventDefault(); ev.stopPropagation();
      const opt = ev.target.closest('.ws-rate-option');
      cyclePickerByWheel(state.expandedPicker.weaponId, ev.deltaY > 0 ? 1 : -1, opt ? opt.dataset.kind : null);
    }, { passive: false });

    els.slots.addEventListener('scroll', () => { if (state.expandedPicker) positionRateMenu(); });

    const c = els.modelCanvas;
    c.addEventListener('mousedown', ev => {
      if (ev.button !== 0) return;
      state.dragging = true; state.resetting = false;
      state.dragLastX = ev.clientX; state.dragLastY = ev.clientY;
    });
    c.addEventListener('wheel', ev => {
      ev.preventDefault(); state.resetting = false;
      state.zoom = clamp(state.zoom * Math.exp(-Math.sign(ev.deltaY) * 0.12), 0.55, 2.2);
    }, { passive: false });
    c.addEventListener('dblclick', () => {
      state.customOrbited = false;
      state.resetFrom = { yaw: state.yaw, pitch: state.pitch, zoom: state.zoom };
      state.resetStartMs = performance.now(); state.resetting = true;
      updateViewHint();
    });
  }

  function initWorkbench() {
    window.WS_PROTOTYPE_PRESETS.forEach((p, idx) => {
      const btn = document.createElement('button');
      btn.type = 'button'; btn.textContent = p.tabLabel; btn.dataset.index = String(idx);
      btn.addEventListener('click', () => loadPreset(idx));
      els.presetTabs.appendChild(btn);
    });

    els.accentTabs.addEventListener('click', ev => {
      const btn = ev.target.closest('button[data-accent]');
      if (!btn) return;
      state.accentRgb = btn.dataset.accent.split(',').map(s => Number(s.trim()));
      els.frame.style.setProperty('--mm-accent-rgb', btn.dataset.accent);
      document.documentElement.style.setProperty('--bench-accent-rgb', btn.dataset.accent);
      syncWorkbenchButtons();
    });

    els.bgTabs.addEventListener('click', ev => {
      const btn = ev.target.closest('button[data-bg]');
      if (!btn) return;
      state.bgMode = btn.dataset.bg;
      els.frame.classList.remove('bg-night', 'bg-day', 'bg-dark');
      els.frame.classList.add('bg-' + state.bgMode);
      syncWorkbenchButtons();
    });

    els.toggleKeepout.addEventListener('change', () => {
      els.keepoutGuide.classList.toggle('is-visible', els.toggleKeepout.checked);
    });

    els.btnResetScene.addEventListener('click', () => loadPreset(state.presetIndex));
    els.frame.addEventListener('contextmenu', ev => ev.preventDefault());
  }

  function syncWorkbenchButtons() {
    for (const b of els.presetTabs.querySelectorAll('button')) {
      b.setAttribute('aria-pressed', String(Number(b.dataset.index) === state.presetIndex));
    }
    for (const b of els.accentTabs.querySelectorAll('button')) {
      b.setAttribute('aria-pressed', String(b.dataset.accent === state.accentRgb.join(', ')));
    }
    for (const b of els.bgTabs.querySelectorAll('button')) {
      b.setAttribute('aria-pressed', String(b.dataset.bg === state.bgMode));
    }
  }

  /* ── 启动 ── */
  initWorkbench();
  bindInteractiveEvents();
  updateStageScale();
  window.addEventListener('resize', updateStageScale);

  const params = new URLSearchParams(window.location.search);
  const pAccent = params.get('accent');
  if (pAccent === 'green' || pAccent === 'amber') {
    const val = pAccent === 'green' ? '164, 255, 128' : '245, 200, 108';
    state.accentRgb = val.split(',').map(s => Number(s.trim()));
    els.frame.style.setProperty('--mm-accent-rgb', val);
    document.documentElement.style.setProperty('--bench-accent-rgb', val);
  }
  const pBg = params.get('bg');
  if (pBg === 'day' || pBg === 'night' || pBg === 'dark') {
    state.bgMode = pBg;
    els.frame.classList.remove('bg-night', 'bg-day', 'bg-dark');
    els.frame.classList.add('bg-' + pBg);
  }
  const pPreset = params.get('preset');
  let startIdx = 0;
  if (pPreset) {
    const found = window.WS_PROTOTYPE_PRESETS.findIndex(p => p.id === pPreset);
    if (found >= 0) startIdx = found;
  }
  loadPreset(startIdx);

  const pGroup = params.get('group');
  if (pGroup !== null) {
    const gIdx = Number(pGroup);
    if (Number.isInteger(gIdx) && gIdx >= 0 && gIdx < state.scene.controlGroups.length) {
      state.activeGroupIndex = gIdx;
      reconcileManualToGroup();
      renderAll(false);
    }
  }

  const pOpenMenu = params.get('menu');
  if (pOpenMenu) {
    const aiPref = params.get('menuCtx') === 'ai';
    const sel = aiPref
      ? `.ws-item.is-ai-member .ws-rate[data-weapon-id="${pOpenMenu}"]`
      : `.ws-item .ws-rate[data-weapon-id="${pOpenMenu}"]`;
    const btn = els.slots.querySelector(sel);
    if (btn) expandRateMenu(pOpenMenu, btn.closest('.ws-item'), btn);
  } else {
    const pHover = params.get('hover');
    if (pHover) {
      const row = els.slots.querySelector(`.ws-item[data-weapon-id="${pHover}"]`);
      if (row) setHoveredWeapon(pHover, row, null);
    }
  }
  if (params.get('noanim') === '1') {
    state.openStartMs = performance.now() - 1000;
    state.hoverStartMs = performance.now() - 1000;
    document.querySelectorAll('.ws-left, .ws-slot, .ws-view-hint').forEach(el => {
      el.style.animation = 'none';
      el.style.opacity = '1';
      el.style.transform = 'none';
    });
  }

  requestAnimationFrame(renderFrame);
})();
