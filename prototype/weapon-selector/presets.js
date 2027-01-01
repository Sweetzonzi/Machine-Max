/* ================================================================
   Machine-Max — 武器快切 + ControlGroup.ai_targets 握手发现场景数据
   ================================================================
   对齐 2026-12-29 最新基线：
   - 武器站支持 fire_modes（含 fixedRate）与 fire_rates（独立 RPM 列表），
     K-17 的 2A42 与 PKTM 直接采用现行实装参数（见 W1–W3 实施计划 §1.2）。
   - 每个 ControlGroup 声明 aiTargets（频道集合），每台 BasicAiSubsystem 声明
     aiControlInputs（接受的发现频道）；两者取交集决定该控制组能否握手发现并管理该 AI。
   ================================================================ */

window.WS_PROTOTYPE_PRESETS = [
  /* ──────────────────────────────────────────────────────────────
     场景 1：054 炮艇 · 舰桥席（多 AI 优先级 + 控制组握手权限切换 + 未发现 AI 对照）
     ────────────────────────────────────────────────────────────── */
  {
    id: 'warship_dual_ai',
    tabLabel: '054 炮艇 · 双AI握手',
    seatTitle: '舰桥火控席 · 054 炮艇',
    humanoid: false,
    defaultPreset: 'TOP',
    description:
      '演示 ControlGroup.ai_targets 信号握手发现与多 AI 优先级回落：切换顶部控制组「全舰火控（发现防空+对海 AI）」与「防空值班（仅握手防空 AI，对海 AI 隐藏不可管）」；船上第 3 台「机舱损管锁定 AI」因 ai_control_inputs 为空，任何席位均无法发现。悬停激活炮或 AI 托管炮行尾可体验最新 #ws-rates 贴行调档菜单与窄缝 45° 绕线。',
    controlGroups: [
      {
        id: 'all_fire',
        name: '全舰火控',
        slots: { 1: ['ship_130mm'], 2: ['ship_57mm_dp'] },
        // baseGroup + activeGroup 合并后的 ai_targets 频道
        aiTargets: ['crew_commander_ai', 'crew_any_ai']
      },
      {
        id: 'aa_watch',
        name: '防空值班',
        slots: { 1: ['ship_57mm_dp'], 2: [] },
        aiTargets: ['crew_commander_ai_aa']
      }
    ],
    initialGroupIndex: 0,
    visibleSlots: [1, 2],
    initialManual: { 1: ['ship_130mm'], 2: [] },
    ais: [
      {
        id: 'ai_aa',
        name: '防空火控 AI',
        shortTag: '防空AI',
        aiControlInputs: ['crew_commander_ai', 'crew_commander_ai_aa', 'crew_any_ai'],
        priorityRank: 2,
        health: 1.0,
        mode: 'auto',
        canDrive: false,
        driveAuto: false,
        reachableWeapons: ['ship_57mm_dp', 'ship_ciws_fwd', 'ship_ciws_aft'],
        enabledWeapons: ['ship_57mm_dp', 'ship_ciws_fwd', 'ship_ciws_aft'],
        box: { cx: -0.36, cy: 0.96, cz: 0.22, hx: 0.26, hy: 0.24, hz: 0.28 }
      },
      {
        id: 'ai_surface',
        name: '对海火控 AI',
        shortTag: '对海AI',
        aiControlInputs: ['crew_commander_ai'],
        priorityRank: 1,
        health: 1.0,
        mode: 'auto',
        canDrive: false,
        driveAuto: false,
        reachableWeapons: ['ship_57mm_dp', 'ship_ciws_fwd', 'ship_asm'],
        enabledWeapons: ['ship_57mm_dp'],
        box: { cx: 0.36, cy: 0.96, cz: 0.22, hx: 0.26, hy: 0.24, hz: 0.28 }
      },
      {
        id: 'ai_locked_core',
        name: '独立自律核心（仅维护口）',
        shortTag: '独立AI',
        aiControlInputs: [], // 空列表：拒绝任何座椅握手发现
        priorityRank: 0,
        health: 1.0,
        mode: 'auto',
        canDrive: false,
        driveAuto: false,
        reachableWeapons: ['ship_ciws_aft'],
        enabledWeapons: ['ship_ciws_aft'],
        box: { cx: 0.0, cy: 0.55, cz: 1.45, hx: 0.22, hy: 0.18, hz: 0.22 }
      }
    ],
    weapons: [
      {
        id: 'ship_130mm',
        name: '130mm 双联舰炮',
        health: 1.0,
        ammoText: 'HE-VT 96',
        selectedBelt: 0,
        belts: [
          { label: 'HE-VT', count: 96, rackId: 'rack_130_he' },
          { label: 'SAP', count: 64, rackId: 'rack_130_ap' }
        ],
        fireModes: [
          { id: 'single', label: '单发', fixedRate: true },
          { id: 'auto', label: '全自动', fixedRate: false }
        ],
        defaultFireMode: 'auto',
        fireRates: [45, 20],
        defaultFireRate: 45,
        muzzles: [
          { x: -0.14, y: 0.66, z: -3.40, dx: 0, dy: 0, dz: -1 },
          { x: 0.14, y: 0.66, z: -3.40, dx: 0, dy: 0, dz: -1 }
        ],
        hitboxes: [{ cx: 0, cy: 0.62, cz: -2.25, hx: 0.52, hy: 0.34, hz: 0.68 }],
        racks: [
          { id: 'rack_130_he', label: 'HE-VT 96/120', health: 1.0, cx: -0.32, cy: 0.15, cz: -2.20, hx: 0.26, hy: 0.24, hz: 0.45 },
          { id: 'rack_130_ap', label: 'SAP 64/80', health: 1.0, cx: 0.32, cy: 0.15, cz: -2.20, hx: 0.26, hy: 0.24, hz: 0.45 }
        ]
      },
      {
        id: 'ship_57mm_dp',
        name: '57mm 高平副炮 ×2',
        health: 1.0,
        ammoText: '240',
        selectedBelt: 0,
        belts: [
          { label: 'VT-AA', count: 240, rackId: 'rack_57' },
          { label: 'APHE', count: 120, rackId: 'rack_57' }
        ],
        fireModes: [
          { id: 'burst_3', label: '三连发', fixedRate: false },
          { id: 'auto', label: '全自动', fixedRate: false }
        ],
        defaultFireMode: 'auto',
        fireRates: [300, 120],
        defaultFireRate: 300,
        muzzles: [
          { x: -0.96, y: 0.78, z: -1.10, dx: -0.3, dy: 0, dz: -0.95 },
          { x: 0.96, y: 0.78, z: -1.10, dx: 0.3, dy: 0, dz: -0.95 }
        ],
        hitboxes: [
          { cx: -0.96, cy: 0.72, cz: -0.60, hx: 0.24, hy: 0.22, hz: 0.36 },
          { cx: 0.96, cy: 0.72, cz: -0.60, hx: 0.24, hy: 0.22, hz: 0.36 }
        ],
        racks: [
          { id: 'rack_57', label: '57mm 360', health: 1.0, cx: 0, cy: 0.20, cz: -0.60, hx: 0.42, hy: 0.20, hz: 0.36 }
        ]
      },
      {
        id: 'ship_ciws_fwd',
        name: '30mm 舰艏近防炮',
        health: 1.0,
        ammoText: '1200',
        selectedBelt: 0,
        belts: [{ label: '30mm', count: 1200 }],
        fireModes: [
          { id: 'auto', label: '全自动', fixedRate: false },
          { id: 'auto_burst', label: '连续点射', fixedRate: true }
        ],
        defaultFireMode: 'auto',
        fireRates: [3000, 1000],
        defaultFireRate: 3000,
        muzzles: [{ x: 0.0, y: 1.18, z: -1.55, dx: 0, dy: 0.15, dz: -1 }],
        hitboxes: [{ cx: 0.0, cy: 1.08, cz: -1.25, hx: 0.24, hy: 0.24, hz: 0.28 }],
        racks: []
      },
      {
        id: 'ship_ciws_aft',
        name: '30mm 舰艉近防炮',
        health: 1.0,
        ammoText: '1200',
        selectedBelt: 0,
        belts: [{ label: '30mm', count: 1200 }],
        fireModes: [],
        fireRates: [],
        muzzles: [{ x: 0.0, y: 1.06, z: 2.55, dx: 0, dy: 0.15, dz: 1 }],
        hitboxes: [{ cx: 0.0, cy: 0.98, cz: 2.25, hx: 0.24, hy: 0.24, hz: 0.28 }],
        racks: []
      },
      {
        id: 'ship_asm',
        name: '反舰导弹发射箱 ×4',
        health: 1.0,
        ammoText: '4',
        selectedBelt: 0,
        belts: [{ label: 'ASM', count: 4 }],
        fireModes: [
          { id: 'single', label: '单发', fixedRate: true },
          { id: 'salvo', label: '全管齐射', fixedRate: true }
        ],
        defaultFireMode: 'single',
        fireRates: [],
        muzzles: [
          { x: -0.68, y: 0.78, z: 0.85, dx: -0.8, dy: 0.4, dz: -0.2 },
          { x: 0.68, y: 0.78, z: 0.85, dx: 0.8, dy: 0.4, dz: -0.2 }
        ],
        hitboxes: [
          { cx: -0.58, cy: 0.66, cz: 0.85, hx: 0.22, hy: 0.24, hz: 0.56 },
          { cx: 0.58, cy: 0.66, cz: 0.85, hx: 0.22, hy: 0.24, hz: 0.56 }
        ],
        racks: []
      }
    ],
    chassis: [
      { cx: 0, cy: 0.06, cz: 0.0, hx: 1.22, hy: 0.42, hz: 2.55, health: 1.0 },
      { cx: 0, cy: 0.12, cz: -3.05, hx: 0.76, hy: 0.36, hz: 0.95, health: 1.0 },
      { cx: 0, cy: 0.06, cz: 2.85, hx: 0.98, hy: 0.38, hz: 0.62, health: 1.0 },
      { cx: 0, cy: 0.82, cz: -0.35, hx: 0.72, hy: 0.46, hz: 1.08, health: 1.0 },
      { cx: 0, cy: 0.62, cz: 1.35, hx: 0.68, hy: 0.32, hz: 0.96, health: 1.0 }
    ],
    ghostSubsystems: [
      { cx: 0, cy: -0.05, cz: 1.25, hx: 0.62, hy: 0.24, hz: 0.85, health: 1.0 }
    ]
  },

  /* ──────────────────────────────────────────────────────────────
     场景 2：K-17 步战车 · 车长席（真实 W1–W3 实装 2A42 / PKTM 参数 + 火控 AI）
     ────────────────────────────────────────────────────────────── */
  {
    id: 'k17_ai',
    tabLabel: 'K-17 · 实装调档+AI',
    seatTitle: '车长席 · K-17',
    humanoid: false,
    defaultPreset: 'TOP',
    description:
      '1:1 采用昨天刚实装的 K-17 参数：2A42 机炮含「单发(固定550) / 三连发 / 全自动」与「550 / 200 RPM」，PKTM 同轴机枪含「全自动 / 连续点射」；三档控制组均经 baseGroup.ai_targets 继承握手到车载火控 AI，哪怕切入「观察模式」仍能管理 AI 托管与车顶 CIWS。',
    controlGroups: [
      {
        id: 'override',
        name: '车长超控',
        slots: { 1: ['k17_30mm', 'k17_atgm'], 2: ['k17_coax'] },
        aiTargets: ['crew_commander_ai', 'crew_any_ai']
      },
      {
        id: 'backup',
        name: '备用火控',
        slots: { 1: ['k17_30mm', 'k17_atgm'], 2: ['k17_coax'] },
        aiTargets: ['crew_commander_ai', 'crew_any_ai']
      },
      {
        id: 'observe',
        name: '观察模式',
        slots: { 1: [], 2: [] },
        aiTargets: ['crew_commander_ai', 'crew_any_ai']
      }
    ],
    initialGroupIndex: 0,
    visibleSlots: [1, 2],
    initialManual: { 1: ['k17_30mm'], 2: [] },
    ais: [
      {
        id: 'ai_fire_core',
        name: '火控 AI 核心',
        shortTag: '火控AI',
        aiControlInputs: ['crew_commander_ai', 'crew_gunner_ai', 'crew_any_ai'],
        priorityRank: 1,
        health: 1.0,
        mode: 'auto',
        canDrive: false,
        driveAuto: false,
        reachableWeapons: ['k17_30mm', 'k17_atgm', 'k17_coax', 'k17_rws'],
        enabledWeapons: ['k17_30mm', 'k17_coax', 'k17_rws'],
        box: { cx: 0.42, cy: 0.36, cz: 0.48, hx: 0.24, hy: 0.22, hz: 0.28 }
      }
    ],
    weapons: [
      {
        id: 'k17_30mm',
        name: '30mm 2A42 机炮',
        health: 1.0,
        ammoText: 'APDS 160',
        selectedBelt: 0,
        belts: [
          { label: 'APDS', count: 160, rackId: 'rack_30_ap' },
          { label: 'HE-I', count: 340, rackId: 'rack_30_he' }
        ],
        // 与 k17_main_weapon_controller.json 1:1 一致
        fireModes: [
          { id: 'single', label: '单发', fixedRate: true },
          { id: 'burst_3', label: '三连发', fixedRate: false },
          { id: 'auto', label: '全自动', fixedRate: false }
        ],
        defaultFireMode: 'auto',
        fireRates: [550, 200],
        defaultFireRate: 550,
        muzzles: [{ x: 0.0, y: 0.92, z: -2.55, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [{ cx: 0.0, cy: 0.92, cz: -1.35, hx: 0.14, hy: 0.14, hz: 1.15 }],
        racks: [
          { id: 'rack_30_ap', label: 'APDS 160/160', health: 1.0, cx: -0.34, cy: 0.78, cz: 0.32, hx: 0.22, hy: 0.20, hz: 0.34 },
          { id: 'rack_30_he', label: 'HE-I 340/340', health: 1.0, cx: 0.34, cy: 0.78, cz: 0.32, hx: 0.22, hy: 0.20, hz: 0.34 }
        ]
      },
      {
        id: 'k17_atgm',
        name: '短号反坦克导弹 ×4',
        health: 0.62,
        ammoText: '4',
        selectedBelt: 0,
        belts: [{ label: 'ATGM', count: 4 }],
        fireModes: [],
        fireRates: [],
        muzzles: [
          { x: -1.04, y: 1.02, z: -0.78, dx: 0, dy: 0, dz: -1 },
          { x: -1.04, y: 0.78, z: -0.78, dx: 0, dy: 0, dz: -1 },
          { x: 1.04, y: 1.02, z: -0.78, dx: 0, dy: 0, dz: -1 },
          { x: 1.04, y: 0.78, z: -0.78, dx: 0, dy: 0, dz: -1 }
        ],
        hitboxes: [
          { cx: -1.04, cy: 0.90, cz: -0.18, hx: 0.18, hy: 0.26, hz: 0.56 },
          { cx: 1.04, cy: 0.90, cz: -0.18, hx: 0.18, hy: 0.26, hz: 0.56 }
        ],
        racks: []
      },
      {
        id: 'k17_coax',
        name: '7.62mm PKTM 同轴机枪',
        health: 1.0,
        ammoText: '1850',
        selectedBelt: 0,
        belts: [{ label: '7.62', count: 1850 }],
        // 与 k17_coax_weapon_controller.json 1:1 一致
        fireModes: [
          { id: 'auto', label: '全自动', fixedRate: false },
          { id: 'auto_burst', label: '连续点射', fixedRate: true }
        ],
        defaultFireMode: 'auto',
        fireRates: [],
        muzzles: [{ x: 0.24, y: 0.90, z: -1.45, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [],
        racks: []
      },
      {
        id: 'k17_rws',
        name: '12.7mm 车顶近防武器站',
        health: 1.0,
        ammoText: '400',
        selectedBelt: 0,
        belts: [{ label: '12.7', count: 400 }],
        fireModes: [
          { id: 'auto', label: '全自动', fixedRate: false },
          { id: 'auto_burst', label: '连续点射', fixedRate: true }
        ],
        defaultFireMode: 'auto_burst',
        fireRates: [],
        muzzles: [{ x: -0.44, y: 1.38, z: 0.58, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [{ cx: -0.44, cy: 1.32, cz: 0.84, hx: 0.24, hy: 0.20, hz: 0.34 }],
        racks: []
      }
    ],
    chassis: [
      { cx: 0, cy: 0.20, cz: 0.10, hx: 1.18, hy: 0.42, hz: 2.65, health: 1.0 },
      { cx: 0, cy: 0.88, cz: -0.05, hx: 0.76, hy: 0.28, hz: 1.05, health: 1.0 },
      { cx: -1.24, cy: -0.22, cz: -1.85, hx: 0.20, hy: 0.36, hz: 0.36, health: 1.0 },
      { cx: 1.24, cy: -0.22, cz: -1.85, hx: 0.20, hy: 0.36, hz: 0.36, health: 1.0 },
      { cx: -1.24, cy: -0.22, cz: -0.62, hx: 0.20, hy: 0.36, hz: 0.36, health: 1.0 },
      { cx: 1.24, cy: -0.22, cz: -0.62, hx: 0.20, hy: 0.36, hz: 0.36, health: 1.0 },
      { cx: -1.24, cy: -0.22, cz: 0.62, hx: 0.20, hy: 0.36, hz: 0.36, health: 0.78 },
      { cx: 1.24, cy: -0.22, cz: 0.62, hx: 0.20, hy: 0.36, hz: 0.36, health: 1.0 },
      { cx: -1.24, cy: -0.22, cz: 1.85, hx: 0.20, hy: 0.36, hz: 0.36, health: 1.0 },
      { cx: 1.24, cy: -0.22, cz: 1.85, hx: 0.20, hy: 0.36, hz: 0.36, health: 1.0 }
    ],
    ghostSubsystems: [
      { cx: 0.0, cy: 0.24, cz: -1.62, hx: 0.62, hy: 0.28, hz: 0.68, health: 1.0 }
    ]
  },

  /* ──────────────────────────────────────────────────────────────
     场景 3：ARMS-Core 机娘 · 四槽战斗态（对齐 fire-modes.html + 辅助自律 AI）
     ────────────────────────────────────────────────────────────── */
  {
    id: 'arms_mecha',
    tabLabel: 'ARMS 机娘 · 四槽+AI',
    seatTitle: '战斗中枢 · ARMS 机娘',
    humanoid: true,
    defaultPreset: 'FRONT',
    description:
      '对齐 fire-modes.html 的四槽机娘试装并接入「辅助自律 AI」：主手 30mm 机炮（四模式+三档射速）与右肩导弹巢（单发/多锁轮射/全管齐射）支持贴行调档；左肩近防火箭/机炮默认交给辅助自律 AI 托管，副手空槽保留 [精瞄]。',
    controlGroups: [
      {
        id: 'combat',
        name: '战斗组',
        slots: {
          1: ['arms_gun', 'arms_coax'],
          2: [],
          3: ['arms_l_shoulder'],
          4: ['arms_r_pod']
        },
        aiTargets: ['crew_any_ai']
      }
    ],
    initialGroupIndex: 0,
    visibleSlots: [1, 2, 3, 4],
    initialManual: { 1: ['arms_gun'], 2: [], 3: [], 4: ['arms_r_pod'] },
    ais: [
      {
        id: 'arms_pd_ai',
        name: '辅助自律 AI',
        shortTag: '自律AI',
        aiControlInputs: ['crew_any_ai'],
        priorityRank: 1,
        health: 1.0,
        mode: 'auto',
        canDrive: false,
        driveAuto: false,
        reachableWeapons: ['arms_l_shoulder', 'arms_r_pod'],
        enabledWeapons: ['arms_l_shoulder'],
        box: { cx: 0.0, cy: 0.92, cz: 0.34, hx: 0.24, hy: 0.26, hz: 0.18 }
      }
    ],
    weapons: [
      {
        id: 'arms_gun',
        name: '30 mm 机炮',
        health: 1.0,
        ammoText: '穿甲弹 120',
        selectedBelt: 0,
        belts: [
          { label: '穿甲弹', count: 120 },
          { label: '榴弹', count: 180 }
        ],
        fireModes: [
          { id: 'single', label: '单发', fixedRate: true },
          { id: 'burst_3', label: '三连发', fixedRate: false },
          { id: 'auto_burst', label: '连续点射', fixedRate: true },
          { id: 'auto', label: '全自动', fixedRate: false }
        ],
        defaultFireMode: 'burst_3',
        fireRates: [200, 400, 550],
        defaultFireRate: 550,
        muzzles: [{ x: 0.68, y: 0.64, z: -0.95, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [{ cx: 0.68, cy: 0.64, cz: -0.45, hx: 0.10, hy: 0.14, hz: 0.48 }],
        racks: []
      },
      {
        id: 'arms_coax',
        name: '并列机枪',
        health: 1.0,
        ammoText: '480',
        selectedBelt: 0,
        belts: [{ label: '7.62', count: 480 }],
        fireModes: [],
        fireRates: [],
        muzzles: [{ x: 0.48, y: 0.54, z: -0.68, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [],
        racks: []
      },
      {
        id: 'arms_l_shoulder',
        name: '左肩近防炮 / 火箭巢',
        health: 1.0,
        ammoText: '24',
        selectedBelt: 0,
        belts: [{ label: '近防弹', count: 24 }],
        fireModes: [
          { id: 'single', label: '单发', fixedRate: true },
          { id: 'ripple_3', label: '三发轮射', fixedRate: true }
        ],
        defaultFireMode: 'ripple_3',
        fireRates: [],
        muzzles: [
          { x: -0.78, y: 1.48, z: -0.52, dx: 0, dy: 0, dz: -1 },
          { x: -0.64, y: 1.48, z: -0.52, dx: 0, dy: 0, dz: -1 }
        ],
        hitboxes: [{ cx: -0.72, cy: 1.42, cz: -0.05, hx: 0.18, hy: 0.18, hz: 0.42 }],
        racks: []
      },
      {
        id: 'arms_r_pod',
        name: '右肩导弹巢 ×32',
        health: 1.0,
        ammoText: '32',
        selectedBelt: 0,
        belts: [{ label: '微导', count: 32 }],
        fireModes: [
          { id: 'single', label: '单发', fixedRate: true },
          { id: 'multi_lock', label: '多锁轮射', fixedRate: true },
          { id: 'salvo', label: '全管齐射', fixedRate: true }
        ],
        defaultFireMode: 'multi_lock',
        fireRates: [],
        muzzles: [
          { x: 0.78, y: 1.54, z: -0.35, dx: 0, dy: 0.2, dz: -1 },
          { x: 0.62, y: 1.54, z: -0.35, dx: 0, dy: 0.2, dz: -1 },
          { x: 0.78, y: 1.38, z: -0.35, dx: 0, dy: 0.2, dz: -1 },
          { x: 0.62, y: 1.38, z: -0.35, dx: 0, dy: 0.2, dz: -1 }
        ],
        hitboxes: [{ cx: 0.72, cy: 1.46, cz: 0.05, hx: 0.22, hy: 0.24, hz: 0.34 }],
        racks: []
      }
    ],
    chassis: [
      { cx: 0.0, cy: 1.58, cz: 0.0, hx: 0.22, hy: 0.22, hz: 0.22, health: 1.0 },
      { cx: 0.0, cy: 0.96, cz: 0.0, hx: 0.34, hy: 0.38, hz: 0.22, health: 1.0 },
      { cx: 0.0, cy: 0.44, cz: 0.0, hx: 0.30, hy: 0.16, hz: 0.20, health: 1.0 },
      { cx: -0.56, cy: 0.88, cz: 0.0, hx: 0.14, hy: 0.44, hz: 0.14, health: 1.0 },
      { cx: 0.56, cy: 0.88, cz: 0.0, hx: 0.14, hy: 0.44, hz: 0.14, health: 1.0 },
      { cx: -0.22, cy: -0.36, cz: 0.0, hx: 0.16, hy: 0.62, hz: 0.18, health: 1.0 },
      { cx: 0.22, cy: -0.36, cz: 0.0, hx: 0.16, hy: 0.62, hz: 0.18, health: 1.0 }
    ],
    ghostSubsystems: []
  },

  /* ──────────────────────────────────────────────────────────────
     场景 4：MUTE-7 无人伴随车（带驾驶能力 + 战损渐进色）
     ────────────────────────────────────────────────────────────── */
  {
    id: 'mute7_damage',
    tabLabel: 'MUTE-7 · 驾驶+战损',
    seatTitle: '伴随遥控席 · MUTE-7',
    humanoid: false,
    defaultPreset: 'TOP',
    description:
      '演示带 drive 驾驶能力的 AI 块（块头带独立「驾驶:开/关」开关，不影响火控托管）及战损渐进色带：中度受损 20mm 机炮（橙黄）仍可调速，已损毁 40mm 榴弹（深红 ×）在 AI 块内标红不可启用。',
    controlGroups: [
      {
        id: 'remote',
        name: '远程接管',
        slots: { 1: ['m7_autocannon', 'm7_gl'], 2: ['m7_mg'] },
        aiTargets: ['crew_commander_ai', 'crew_any_ai']
      }
    ],
    initialGroupIndex: 0,
    visibleSlots: [1, 2],
    initialManual: { 1: ['m7_autocannon'], 2: [] },
    ais: [
      {
        id: 'm7_ai',
        name: 'MUTE-7 核心 AI',
        shortTag: '核心AI',
        aiControlInputs: ['crew_commander_ai', 'crew_any_ai'],
        priorityRank: 1,
        health: 0.68,
        mode: 'auto',
        canDrive: true,
        driveAuto: true,
        reachableWeapons: ['m7_autocannon', 'm7_mg', 'm7_gl'],
        enabledWeapons: ['m7_autocannon', 'm7_mg'],
        box: { cx: 0.0, cy: 0.28, cz: 0.76, hx: 0.34, hy: 0.24, hz: 0.32 }
      }
    ],
    weapons: [
      {
        id: 'm7_autocannon',
        name: '20mm 自动机关炮',
        health: 0.44,
        ammoText: '112',
        selectedBelt: 0,
        belts: [{ label: '20mm', count: 112 }],
        fireModes: [
          { id: 'burst_3', label: '三连发', fixedRate: false },
          { id: 'auto', label: '全自动', fixedRate: false }
        ],
        defaultFireMode: 'auto',
        fireRates: [600, 240],
        defaultFireRate: 600,
        muzzles: [{ x: 0.0, y: 0.94, z: -1.75, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [{ cx: 0.0, cy: 0.90, cz: -0.90, hx: 0.16, hy: 0.16, hz: 0.78 }],
        racks: [
          { id: 'm7_rack', label: '20mm 112/200', health: 0.72, cx: 0.0, cy: 0.80, cz: 0.26, hx: 0.30, hy: 0.20, hz: 0.32 }
        ]
      },
      {
        id: 'm7_gl',
        name: '40mm 榴弹发射器',
        health: 0.0,
        ammoText: '损毁',
        selectedBelt: 0,
        belts: [{ label: 'HE', count: 0 }],
        fireModes: [],
        fireRates: [],
        muzzles: [{ x: -0.56, y: 0.92, z: -0.76, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [{ cx: -0.56, cy: 0.90, cz: -0.25, hx: 0.16, hy: 0.18, hz: 0.44 }],
        racks: []
      },
      {
        id: 'm7_mg',
        name: '7.62mm 自卫机枪',
        health: 1.0,
        ammoText: '640',
        selectedBelt: 0,
        belts: [{ label: '7.62', count: 640 }],
        fireModes: [],
        fireRates: [],
        muzzles: [{ x: 0.46, y: 0.90, z: -1.10, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [{ cx: 0.46, cy: 0.88, cz: -0.55, hx: 0.12, hy: 0.12, hz: 0.46 }],
        racks: []
      }
    ],
    chassis: [
      { cx: 0, cy: 0.22, cz: 0.0, hx: 0.94, hy: 0.36, hz: 1.56, health: 0.74 },
      { cx: 0, cy: 0.84, cz: -0.05, hx: 0.62, hy: 0.24, hz: 0.74, health: 0.52 },
      { cx: -1.02, cy: -0.18, cz: -1.05, hx: 0.22, hy: 0.36, hz: 0.36, health: 1.0 },
      { cx: 1.02, cy: -0.18, cz: -1.05, hx: 0.22, hy: 0.36, hz: 0.36, health: 0.35 },
      { cx: -1.02, cy: -0.18, cz: 1.05, hx: 0.22, hy: 0.36, hz: 0.36, health: 1.0 },
      { cx: 1.02, cy: -0.18, cz: 1.05, hx: 0.22, hy: 0.36, hz: 0.36, health: 1.0 }
    ],
    ghostSubsystems: [
      { cx: 0.0, cy: 0.20, cz: -0.95, hx: 0.48, hy: 0.24, hz: 0.44, health: 0.22 }
    ]
  },

  /* ──────────────────────────────────────────────────────────────
     场景 5：M1A2 SEP 炮手席（未握手任何 AI 的零负担对照基线）
     ────────────────────────────────────────────────────────────── */
  {
    id: 'm1a2_baseline',
    tabLabel: 'M1A2 · 无AI基线',
    seatTitle: '炮手席 · M1A2 SEP',
    humanoid: false,
    defaultPreset: 'TOP',
    description:
      '零负担对照：炮手控制组未握手发现任何 AI（即使车顶装有仅归车长管的 RWS AI，因频道不匹配也完全不可见），界面 100% 保持当前正式版外观。',
    controlGroups: [
      {
        id: 'gunner',
        name: '炮手',
        slots: { 1: ['m1a2_120mm'], 2: ['m1a2_coax762', 'm1a2_csamm'] },
        aiTargets: ['crew_gunner_ai']
      }
    ],
    initialGroupIndex: 0,
    visibleSlots: [1, 2],
    initialManual: { 1: ['m1a2_120mm'], 2: ['m1a2_coax762'] },
    ais: [
      {
        id: 'm1a2_rws_ai',
        name: '车长 RWS 自卫 AI（未向炮手握手）',
        shortTag: '车长AI',
        aiControlInputs: ['crew_commander_ai'], // 仅车长席可握手，炮手席发 crew_gunner_ai 匹配失败
        priorityRank: 1,
        health: 1.0,
        mode: 'auto',
        canDrive: false,
        driveAuto: false,
        reachableWeapons: ['m1a2_csamm'],
        enabledWeapons: ['m1a2_csamm'],
        box: { cx: 0.50, cy: 0.90, cz: 0.45, hx: 0.20, hy: 0.18, hz: 0.22 }
      }
    ],
    weapons: [
      {
        id: 'm1a2_120mm',
        name: '120mm M256 滑膛炮',
        health: 1.0,
        ammoText: 'AP 18',
        selectedBelt: 0,
        belts: [
          { label: 'AP', count: 18, rackId: 'rack_ap' },
          { label: 'HE', count: 14, rackId: 'rack_he' }
        ],
        fireModes: [],
        fireRates: [],
        muzzles: [{ x: 0.0, y: 0.88, z: -3.25, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [{ cx: 0.0, cy: 0.88, cz: -1.70, hx: 0.16, hy: 0.16, hz: 1.50 }],
        racks: [
          { id: 'rack_ap', label: 'AP 18/24', health: 1.0, cx: -0.45, cy: 0.88, cz: 1.32, hx: 0.36, hy: 0.24, hz: 0.44 },
          { id: 'rack_he', label: 'HE 14/24', health: 1.0, cx: 0.45, cy: 0.88, cz: 1.32, hx: 0.36, hy: 0.24, hz: 0.44 }
        ]
      },
      {
        id: 'm1a2_coax762',
        name: '7.62mm M240 同轴机枪',
        health: 1.0,
        ammoText: '2400',
        selectedBelt: 0,
        belts: [{ label: '7.62', count: 2400 }],
        fireModes: [],
        fireRates: [],
        muzzles: [{ x: 0.32, y: 0.86, z: -1.22, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [],
        racks: []
      },
      {
        id: 'm1a2_csamm',
        name: '12.7mm M2 炮盾机枪',
        health: 1.0,
        ammoText: '300',
        selectedBelt: 0,
        belts: [{ label: '12.7', count: 300 }],
        fireModes: [],
        fireRates: [],
        muzzles: [{ x: -0.18, y: 1.24, z: -1.45, dx: 0, dy: 0, dz: -1 }],
        hitboxes: [{ cx: -0.18, cy: 1.22, cz: -0.82, hx: 0.14, hy: 0.14, hz: 0.56 }],
        racks: []
      }
    ],
    chassis: [
      { cx: 0, cy: 0.18, cz: 0.15, hx: 1.48, hy: 0.38, hz: 2.85, health: 1.0 },
      { cx: 0, cy: 0.88, cz: 0.18, hx: 1.12, hy: 0.32, hz: 1.72, health: 1.0 },
      { cx: -1.42, cy: -0.22, cz: 0.15, hx: 0.32, hy: 0.32, hz: 2.75, health: 1.0 },
      { cx: 1.42, cy: -0.22, cz: 0.15, hx: 0.32, hy: 0.32, hz: 2.75, health: 1.0 }
    ],
    ghostSubsystems: [
      { cx: 0, cy: 0.22, cz: 1.98, hx: 0.82, hy: 0.30, hz: 0.72, health: 1.0 }
    ]
  }
];
