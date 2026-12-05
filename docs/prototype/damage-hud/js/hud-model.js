/* ============================================================
   命中反馈横幅 · 状态模型
   只管规则：图标队列、按层合并的命中行、逐条追加的事件行、累计得分、
   得分档与强调色。不碰 DOM、不计时，浏览器与 Node 都能加载。
   ============================================================ */
(function (root) {
  'use strict';

  /* 三个层级：明细行首的色块与类型名 */
  var LAYERS = { 1: '载具', 2: '部件', 3: '子系统' };

  /* 八档结果。rank 是轻重次序，决定横幅的得分档与强调色；
     hit 为真的四档是高频命中，按层合并成一行；其余四档各自带层级与谓词。 */
  var RESULTS = {
    ricochet: { key: 'ricochet', label: '跳弹', icon: 'icons/ricochet.svg', score: 0, rank: 0, accent: 'f-nopen', hit: true },
    nopen: { key: 'nopen', label: '未击穿', icon: 'icons/no-penetration.svg', score: 0, rank: 0, accent: 'f-nopen', hit: true },
    track: { key: 'track', label: '履带吸收', icon: 'icons/track-absorbed.svg', score: 5, rank: 1, accent: 'f-track', hit: true },
    pen: { key: 'pen', label: '击穿', icon: 'icons/penetration.svg', score: 20, rank: 2, accent: 'f-pen', hit: true },
    sub: { key: 'sub', label: '子系统瘫痪', icon: 'icons/subsystem-paralyzed.svg', score: 225, rank: 3, accent: 'f-sub', hit: false, layer: 3, verb: '瘫痪', verbClass: 'v-sub' },
    part: { key: 'part', label: '零部件摧毁', icon: 'icons/part-destroyed.svg', score: 150, rank: 4, accent: 'f-part', hit: false, layer: 2, verb: '摧毁', verbClass: 'v-part' },
    gone: { key: 'gone', label: '击落', icon: 'icons/part-detached.svg', score: 180, rank: 5, accent: 'f-gone', hit: false, layer: 1, verb: '击落', verbClass: 'v-gone' },
    veh: { key: 'veh', label: '载具摧毁', icon: 'icons/vehicle-destroyed.svg', score: 500, rank: 6, accent: 'f-veh', hit: false, layer: 1, verb: '摧毁', verbClass: 'v-veh' }
  };

  /* 得分档（累计得分的字号）跟随本次横幅里最重的一档 */
  var TIER_BY_RANK = ['t0', 't1', 't2', 't3', 't3', 't3', 't4'];

  function reset(state) {
    state.score = 0;
    state.icons = [];   // { key, count }，新出现的档位排在最前
    state.hits = [];    // { layer, last, count, score }，每个层级一条
    state.events = [];  // { id, result, layer, verb, verbClass, object, score }，按发生顺序
    state.seq = 0;      // 事件行的编号
    state.rank = -1;
    state.tier = 't0';
    state.accent = 'f-nopen';
    return state;
  }

  function create() { return reset({}); }

  function find(list, key) {
    for (var i = 0; i < list.length; i++) if (list[i].key === key) return list[i];
    return null;
  }

  /**
   * 记一次结果。
   * @param state   create() 出来的状态
   * @param outcome { result, layer?, part?, object? }
   *                高频命中给 part（命中的部件名），事件给 object（对象名）；
   *                layer 缺省时高频命中归零部件层，事件归结果自带的层。
   * @returns 本次的变化，供渲染层决定动效：
   *          { result, scoreFrom, scoreTo, icon, hit, event, tierFrom, tierTo, accentFrom, accentTo }
   */
  function apply(state, outcome) {
    var def = RESULTS[outcome.result];
    if (!def) throw new Error('未知结果：' + outcome.result);

    var change = {
      result: def.key,
      scoreFrom: state.score, scoreTo: state.score + def.score,
      icon: null, hit: null, event: null,
      tierFrom: state.tier, tierTo: state.tier,
      accentFrom: state.accent, accentTo: state.accent
    };
    state.score = change.scoreTo;

    var icon = find(state.icons, def.key);
    if (icon) {
      icon.count += 1;
      change.icon = { key: def.key, isNew: false, count: icon.count };
    } else {
      state.icons.unshift({ key: def.key, count: 1 });
      change.icon = { key: def.key, isNew: true, count: 1 };
    }

    if (def.hit) {
      var layer = outcome.layer || 2;
      var row = null;
      for (var i = 0; i < state.hits.length; i++) if (state.hits[i].layer === layer) row = state.hits[i];
      if (!row) {
        row = { layer: layer, last: outcome.part, count: 0, score: 0 };
        state.hits.push(row);
      }
      row.last = outcome.part;
      row.count += 1;
      row.score += def.score;
      change.hit = { layer: layer, isNew: row.count === 1, last: row.last, count: row.count, score: row.score };
    } else {
      var event = {
        id: ++state.seq,
        result: def.key, layer: outcome.layer || def.layer,
        verb: def.verb, verbClass: def.verbClass,
        object: outcome.object, score: def.score
      };
      state.events.push(event);
      change.event = event;
    }

    if (def.rank > state.rank) {
      state.rank = def.rank;
      state.tier = TIER_BY_RANK[def.rank];
      state.accent = def.accent;
      change.tierTo = state.tier;
      change.accentTo = state.accent;
    }
    return change;
  }

  /**
   * 退掉一条事件行。图标次数与累计得分不跟着变：它们记的是本次横幅里发生过什么。
   * @returns 是否找到了这一条
   */
  function dropEvent(state, id) {
    for (var i = 0; i < state.events.length; i++) {
      if (state.events[i].id === id) {
        state.events.splice(i, 1);
        return true;
      }
    }
    return false;
  }

  var api = { LAYERS: LAYERS, RESULTS: RESULTS, create: create, reset: reset, apply: apply, dropEvent: dropEvent };
  root.HudModel = api;
  if (typeof module === 'object' && module.exports) module.exports = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
