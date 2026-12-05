/* ============================================================
   动态打样用的演示数据：部件名、事件对象、预设交火序列、随机权重。
   名字取自 M1A2 SEP 内容包；不碰 DOM，Node 里也能加载。
   ============================================================ */
(function (root) {
  'use strict';
  var M = root.HudModel || require('./hud-model.js');

  /* 高频命中打在哪个部件上：单发按钮与随机连射按顺序轮换 */
  var HIT_PARTS = {
    ricochet: ['车体首上', '炮盾与炮架', '车体左侧'],
    nopen: ['车体左侧', '炮盾与炮架', '车体首上'],
    track: ['左履带', '右履带'],
    pen: ['炮塔', '炮盾与炮架', '车体首上', '炮塔附加装甲·左']
  };

  /* 事件的对象：轮换，避免同一档连出几行一模一样的明细 */
  var EVENT_OBJECTS = {
    sub: ['方向机', 'M256 炮闩', '高低机', '发动机', '变速箱'],
    part: ['炮塔附加装甲·左', '炮塔附加装甲·右', 'M256 炮管', '左履带'],
    gone: ['遥控武器站安装座', '车体附加装甲·左', '炮塔附加装甲·右'],
    veh: ['整车']
  };

  /* 引发事件的这一发打在哪：摧毁件的那一发就打在被摧毁的件上 */
  var HOST_PART = { '发动机': '车体', '变速箱': '车体', '车体附加装甲·左': '车体', '左履带': '左履带' };
  function hostPart(result, object) {
    if (result === 'part') return object;
    return HOST_PART[object] || '炮塔';
  }

  var cursor = {};
  function cycle(list, key) {
    var i = cursor[key] || 0;
    cursor[key] = (i + 1) % list.length;
    return list[i];
  }
  function nextPart(result) { return cycle(HIT_PARTS[result], result); }
  function nextObject(result) { return cycle(EVENT_OBJECTS[result], result); }

  /* 预设交火：一轮 41 发，先五发未击穿，再 36 发击穿，途中触发五个事件，
     打完后的横幅与静态页第 41 发的状态一致（2000 分、六个图标、六行明细）。
     full 为真时在前面加两发跳弹、在未击穿之后加一发履带吸收，共 44 发，
     打完后的横幅与静态页「八档齐全」一致（2005 分、八个图标折成两行）。 */
  var BURST_GROUP = 6;        // 每组六发
  var BURST_GAP = 450;        // 两组之间的停顿
  var BURST_RATE = 110;       // 组内两发之间
  var BURST_EVENT_DELAY = 70;
  var BURST_EVENTS = {
    12: ['part', '炮塔附加装甲·左'],
    19: ['gone', '遥控武器站安装座'],
    27: ['sub', '方向机'],
    33: ['sub', 'M256 炮闩'],
    41: ['veh', '整车']
  };
  var BURST_NOPEN_PARTS = ['车体首上', '车体左侧', '炮塔', '炮盾与炮架', '车体首上'];
  var BURST_PEN_PARTS = ['炮塔', '炮盾与炮架', '车体首上', '炮塔', '炮盾与炮架', '炮塔'];

  function buildBurst(full) {
    var shots = [], i;
    if (full) shots.push({ result: 'ricochet', part: '车体首上' }, { result: 'ricochet', part: '炮盾与炮架' });
    for (i = 0; i < BURST_NOPEN_PARTS.length; i++) shots.push({ result: 'nopen', part: BURST_NOPEN_PARTS[i] });
    if (full) shots.push({ result: 'track', part: '左履带' });
    for (i = 0; i < BURST_PEN_PARTS.length * 6; i++) {
      var ev = BURST_EVENTS[BURST_NOPEN_PARTS.length + i + 1];
      shots.push({
        result: 'pen',
        part: ev ? hostPart(ev[0], ev[1]) : BURST_PEN_PARTS[i % BURST_PEN_PARTS.length],
        event: ev || null
      });
    }

    var out = [], t = 0;
    for (i = 0; i < shots.length; i++) {
      if (i && i % BURST_GROUP === 0) t += BURST_GAP;
      else if (i) t += BURST_RATE;
      out.push({ t: t, result: shots[i].result, part: shots[i].part });
      if (shots[i].event) out.push({ t: t + BURST_EVENT_DELAY, result: shots[i].event[0], object: shots[i].event[1] });
    }
    return out;
  }

  /* 随机连射的权重：击穿占一半，事件档偶尔出现 */
  var RANDOM_WEIGHTS = [['pen', 50], ['nopen', 22], ['ricochet', 12], ['track', 6], ['part', 5], ['sub', 3], ['gone', 1.5], ['veh', 0.5]];
  function pickRandom(rand) {
    var total = 0, i;
    for (i = 0; i < RANDOM_WEIGHTS.length; i++) total += RANDOM_WEIGHTS[i][1];
    var roll = rand() * total;
    for (i = 0; i < RANDOM_WEIGHTS.length; i++) {
      roll -= RANDOM_WEIGHTS[i][1];
      if (roll < 0) return RANDOM_WEIGHTS[i][0];
    }
    return 'pen';
  }

  root.HudScenes = {
    HIT_PARTS: HIT_PARTS, EVENT_OBJECTS: EVENT_OBJECTS,
    nextPart: nextPart, nextObject: nextObject, hostPart: hostPart,
    buildBurst: buildBurst, pickRandom: pickRandom
  };
})(typeof globalThis !== 'undefined' ? globalThis : this);
