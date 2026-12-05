/* ============================================================
   动态打样页：把状态模型画成横幅，按钮触发预设事件。
   规则在 hud-model.js，演示数据在 scenes.js，这里只管 DOM、动效与计时。
   ============================================================ */
(function () {
  'use strict';
  var M = window.HudModel;
  var S = window.HudScenes;

  function $(id) { return document.getElementById(id); }
  var stage = $('stage'), inner = $('stage-inner');
  var vpBanner = $('vp-banner'), banner = $('banner');
  var iconsEl = $('bn-icons'), scoreEl = $('bn-score'), linesEl = $('bn-lines');
  var markEl = $('vp-mark');
  var lifeBar = $('life-bar'), lifeText = $('life-text'), readout = $('readout');
  var burstBtn = $('btn-burst'), randomBtn = $('btn-random');

  /* 键位与按钮顺序：按轻重排 */
  var ORDER = ['ricochet', 'nopen', 'track', 'pen', 'sub', 'part', 'gone', 'veh'];

  var state = M.create();
  var iconEls = {};   // 结果 key → 图标元素
  var hitEls = {};    // 层级 → 合并的命中行
  var rowRecs = [];   // 事件行：{ id, el, born, timer, done }
  var tier = 't0', accent = 'f-nopen';
  var phase = 'hidden';   // hidden 未出现 / live 存活 / exiting 正在消失
  var lifetime = 3200;    // 停火多久后横幅消失
  var rowLife = 5000;     // 事件行从出现起停留多久
  var speed = 1;          // 慢放倍率
  var lastHit = 0, exitTimer = 0, exitEnd = 0, scoreRaf = 0, tickRaf = 0;
  var timers = [];        // 预设事件与随机连射排的定时器
  var randomTimer = 0;

  /* ---------- 小工具 ---------- */
  function ms(x) { return Math.round(x / speed); }
  function restart(el, cls) { el.classList.remove(cls); void el.offsetWidth; el.classList.add(cls); }
  function later(fn, delay) {
    var id = setTimeout(function () {
      timers.splice(timers.indexOf(id), 1);
      fn();
    }, delay);
    timers.push(id);
  }
  function clearScene() {
    timers.forEach(clearTimeout);
    timers = [];
    sceneKey = null;
    sceneLeft = 0;
    setSceneLabel('main');
    setSceneLabel('full');
  }
  function uiScale() { return inner.getBoundingClientRect().width / 1060 * 0.8; }

  /* 先量位置，改完 DOM 再把位移补回去，让挪位有过渡 */
  function flip(els, mutate) {
    var scale = uiScale();
    var before = els.map(function (el) { return el.getBoundingClientRect(); });
    mutate();
    els.forEach(function (el, i) {
      var now = el.getBoundingClientRect();
      var dx = (before[i].left - now.left) / scale;
      var dy = (before[i].top - now.top) / scale;
      if (Math.abs(dx) < 0.5 && Math.abs(dy) < 0.5) return;
      el.style.transition = 'none';
      el.style.transform = 'translate(' + dx + 'px,' + dy + 'px)';
      void el.offsetWidth;
      el.style.transition = 'transform ' + ms(200) + 'ms cubic-bezier(.2,.7,.3,1)';
      el.style.transform = '';
    });
  }

  /* ---------- 一次结果 → 横幅 ---------- */
  function outcome(o) {
    var ch = M.apply(state, o);

    if (phase !== 'live') {
      banner.classList.remove('exit');
      vpBanner.classList.add('on');
      restart(banner, 'enter');
      phase = 'live';
    }
    renderIcons(ch.icon);
    renderScore(ch);
    if (ch.hit) renderHit(ch.hit);
    if (ch.event) renderEvent(ch.event);
    if (ch.tierTo !== tier) { banner.classList.remove(tier); banner.classList.add(ch.tierTo); tier = ch.tierTo; }
    if (ch.accentTo !== accent) { banner.classList.remove(accent); banner.classList.add(ch.accentTo); accent = ch.accentTo; }

    lastHit = performance.now();
    clearTimeout(exitTimer);
    exitTimer = setTimeout(beginExit, ms(lifetime));
    updateReadout();
    if (!tickRaf) tickRaf = requestAnimationFrame(tick);
  }

  /* 图标行：新档位插到最左，其余图标平滑挪位 */
  function renderIcons(icon) {
    var el = iconEls[icon.key];
    var isNew = !el;
    var others = Object.keys(iconEls).map(function (k) { return iconEls[k]; });
    flip(others, function () {
      if (isNew) {
        el = document.createElement('span');
        el.className = 'bn-ic new';
        el.innerHTML = '<img src="' + M.RESULTS[icon.key].icon + '" alt=""><b></b>';
        iconsEl.insertBefore(el, iconsEl.firstChild);
        iconEls[icon.key] = el;
      } else {
        restart(el, 'bump');
        restart(el.lastChild, 'bump');
      }
      el.lastChild.textContent = '×' + icon.count;
      iconsEl.classList.toggle('wrap', state.icons.length > 6);
    });
  }

  /* 累计得分：数字从旧值滚到新值；占位文本撑住最终宽度，位数变化时整行不抖 */
  function renderScore(ch) {
    var shown = scoreEl.querySelector('.v'), ghost = scoreEl.querySelector('.g');
    scoreEl.classList.toggle('zero', ch.scoreTo === 0);
    ghost.textContent = String(ch.scoreTo);
    restart(scoreEl, 'bump');
    var from = ch.scoreFrom, to = ch.scoreTo, t0 = performance.now(), dur = ms(240);
    cancelAnimationFrame(scoreRaf);
    (function step() {
      var k = Math.max(0, Math.min(1, (performance.now() - t0) / dur));
      shown.textContent = String(Math.round(from + (to - from) * (1 - Math.pow(1 - k, 3))));
      if (k < 1) scoreRaf = requestAnimationFrame(step);
    })();
  }

  /* 合并的命中行：只更新最近命中的部件、次数与合计 */
  function renderHit(hit) {
    var el = hitEls[hit.layer];
    if (!el) {
      el = document.createElement('p');
      el.className = 'bn-line sum l' + hit.layer + ' new';
      el.innerHTML = '<span class="t"><i></i>' + M.LAYERS[hit.layer] + '</span>' +
        '<span class="d">命中 <span class="p"></span> <b class="n"></b></span><span class="s"></span>';
      linesEl.insertBefore(el, linesEl.querySelector('.bn-line:not(.sum)'));
      hitEls[hit.layer] = el;
    } else {
      restart(el, 'bump');
      restart(el.querySelector('.n'), 'bump');
    }
    el.querySelector('.p').textContent = hit.last;
    el.querySelector('.n').textContent = '×' + hit.count;
    el.querySelector('.s').textContent = '+' + hit.score;
  }

  /* 事件行：按发生顺序追加，各自计时，到点退场 */
  function renderEvent(ev) {
    var el = document.createElement('p');
    el.className = 'bn-line l' + ev.layer + ' ' + ev.verbClass + ' new';
    el.innerHTML = '<span class="t"><i></i>' + M.LAYERS[ev.layer] + '</span>' +
      '<span class="d"><span class="v">' + ev.verb + '</span> ' + ev.object + '</span>' +
      '<span class="s">+' + ev.score + '</span>';
    linesEl.appendChild(el);
    var rec = { id: ev.id, el: el, born: performance.now(), timer: 0, done: false };
    rowRecs.push(rec);
    armRow(rec);
  }

  function armRow(rec) {
    clearTimeout(rec.timer);
    rec.timer = setTimeout(function () { expireRow(rec); }, ms(Math.max(0, rowLife - (performance.now() - rec.born))));
  }

  function expireRow(rec) {
    if (rec.done) return;
    rec.done = true;
    M.dropEvent(state, rec.id);
    rec.el.classList.add('out');
    updateReadout();
    rec.timer = setTimeout(function () {
      var rest = Array.prototype.filter.call(linesEl.children, function (p) { return p !== rec.el; });
      flip(rest, function () { rec.el.remove(); });
      rowRecs = rowRecs.filter(function (r) { return r !== rec; });
    }, ms(240));
  }

  /* ---------- 停留、消失、清零 ---------- */
  function tick() {
    tickRaf = 0;
    if (phase !== 'live') return;
    var remain = Math.max(0, lifetime - (performance.now() - lastHit));
    lifeBar.style.transform = 'scaleX(' + (remain / lifetime) + ')';
    lifeText.textContent = '横幅存活 · ' + (remain / 1000).toFixed(1) + ' s 后消失';
    tickRaf = requestAnimationFrame(tick);
  }

  function beginExit() {
    if (phase !== 'live') return;
    phase = 'exiting';
    restart(banner, 'exit');
    lifeBar.style.transform = 'scaleX(0)';
    lifeText.textContent = '横幅消失中';
    exitEnd = setTimeout(hardReset, ms(240));
  }

  function hardReset() {
    clearTimeout(exitTimer);
    clearTimeout(exitEnd);
    cancelAnimationFrame(scoreRaf);
    rowRecs.forEach(function (r) { clearTimeout(r.timer); });
    rowRecs = [];
    M.reset(state);
    iconsEl.innerHTML = '';
    linesEl.innerHTML = '';
    iconsEl.classList.remove('wrap');
    iconEls = {};
    hitEls = {};
    banner.classList.remove('exit', 'enter', tier, accent);
    tier = 't0';
    accent = 'f-nopen';
    banner.classList.add(tier, accent);
    scoreEl.querySelector('.v').textContent = '0';
    scoreEl.querySelector('.g').textContent = '0';
    scoreEl.classList.add('zero');
    vpBanner.classList.remove('on');
    phase = 'hidden';
    lifeBar.style.transform = 'scaleX(0)';
    lifeText.textContent = '横幅未出现 · 等待命中';
    updateReadout();
  }

  function updateReadout() {
    readout.textContent = '得分档 ' + tier + ' · 强调 ' + accent + ' · 图标 ' + state.icons.length +
      ' · 明细 ' + (state.hits.length + state.events.length) + ' 行 · 累计 ' + state.score;
  }

  /* ---------- 触发 ---------- */
  function shot(result, part) {
    restart(markEl, 'fire');
    outcome({ result: result, part: part });
  }

  /* 单发：高频命中直接出结果；事件档先出这一发的击穿，再出事件 */
  function fire(result) {
    var def = M.RESULTS[result];
    if (def.hit) { shot(result, S.nextPart(result)); return; }
    var object = S.nextObject(result);
    shot('pen', S.hostPart(result, object));
    later(function () { outcome({ result: result, object: object }); }, ms(70));
  }

  /* 预设交火：先把横幅清空，再按时间表一发一发打 */
  function isShot(o) { return !!o.part; }
  var sceneKey = null, sceneLeft = 0;
  var scenes = {
    main: { list: S.buildBurst(false), btn: $('btn-burst') },
    full: { list: S.buildBurst(true), btn: $('btn-full') }
  };
  Object.keys(scenes).forEach(function (key) {
    var sc = scenes[key];
    sc.total = sc.list.filter(isShot).length;
    sc.span = Math.max.apply(null, sc.list.map(function (o) { return o.t; })) / 1000;
  });

  function setSceneLabel(key) {
    var sc = scenes[key];
    sc.btn.querySelector('.n').textContent = sceneKey === key && sceneLeft
      ? '已打 ' + (sc.total - sceneLeft) + ' / ' + sc.total + ' 发'
      : sc.total + ' 发 · 约 ' + sc.span.toFixed(1) + ' s';
  }

  function runScene(key) {
    stopRandom();
    clearScene();
    hardReset();
    var sc = scenes[key];
    sceneKey = key;
    sceneLeft = sc.total;
    setSceneLabel(key);
    sc.list.forEach(function (o) {
      later(function () {
        if (o.part) {
          sceneLeft--;
          setSceneLabel(key);
          shot(o.result, o.part);
        } else {
          outcome({ result: o.result, object: o.object });
        }
      }, ms(o.t));
    });
  }

  function startRandom() {
    clearScene();
    randomBtn.setAttribute('aria-pressed', 'true');
    (function loop() {
      fire(S.pickRandom(Math.random));
      randomTimer = setTimeout(loop, ms(140));
    })();
  }
  function stopRandom() {
    clearTimeout(randomTimer);
    randomTimer = 0;
    randomBtn.setAttribute('aria-pressed', 'false');
  }
  function toggleRandom() { if (randomTimer) stopRandom(); else startRandom(); }

  function clearAll() {
    stopRandom();
    clearScene();
    hardReset();
  }

  /* ---------- 面板 ---------- */
  var fires = $('fires');
  ORDER.forEach(function (key, i) {
    var def = M.RESULTS[key];
    var b = document.createElement('button');
    b.className = 'fire';
    b.innerHTML = '<span class="key">' + (i + 1) + '</span><img src="' + def.icon + '" alt="">' +
      '<span class="nm">' + def.label + '</span><span class="sc">+' + def.score + '</span>';
    b.addEventListener('click', function () {
      fire(key);
      b.classList.add('hit');
      setTimeout(function () { b.classList.remove('hit'); }, 160);
    });
    fires.appendChild(b);
  });

  burstBtn.addEventListener('click', function () { runScene('main'); });
  scenes.full.btn.addEventListener('click', function () { runScene('full'); });
  randomBtn.addEventListener('click', toggleRandom);
  $('btn-clear').addEventListener('click', clearAll);

  $('opt-life').addEventListener('change', function (e) {
    lifetime = +e.target.value;
    if (phase !== 'live') return;
    lastHit = performance.now();
    clearTimeout(exitTimer);
    exitTimer = setTimeout(beginExit, ms(lifetime));
  });
  $('opt-row').addEventListener('change', function (e) {
    rowLife = +e.target.value;
    rowRecs.forEach(function (r) { if (!r.done) armRow(r); });
  });
  $('opt-slow').addEventListener('change', function (e) {
    speed = e.target.checked ? 0.35 : 1;
    stage.style.setProperty('--sp', speed);
  });
  var motionBox = $('opt-motion');
  function applyMotion() { stage.classList.toggle('still', !motionBox.checked); }
  motionBox.addEventListener('change', applyMotion);

  document.addEventListener('keydown', function (e) {
    if (e.metaKey || e.ctrlKey || e.altKey) return;
    if (e.target && /^(BUTTON|SELECT|INPUT|TEXTAREA)$/.test(e.target.tagName)) return;
    if (e.key >= '1' && e.key <= '8') fire(ORDER[+e.key - 1]);
    else if (e.key === ' ') { e.preventDefault(); runScene('main'); }
    else if (e.key === 'f' || e.key === 'F') runScene('full');
    else if (e.key === 'r' || e.key === 'R') clearAll();
  });

  /* ---------- 舞台等比缩放 ---------- */
  function fit() { inner.style.setProperty('--k', stage.clientWidth / 1060); }
  window.addEventListener('resize', fit);
  fit();

  updateReadout();
  setSceneLabel('main');
  setSceneLabel('full');
  if (/[?&]still\b/.test(location.search)) motionBox.checked = false;
  applyMotion();
  if (/[?&]play=main\b/.test(location.search)) runScene('main');
  else if (/[?&]play=full\b/.test(location.search)) runScene('full');
  else if (/[?&]play=random\b/.test(location.search)) startRandom();
})();
