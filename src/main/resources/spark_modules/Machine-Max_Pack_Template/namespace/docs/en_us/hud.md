# HUD Development Guide

Machine-Max provides a powerful custom HUD system that allows creating dedicated interface displays for different vehicles and subsystems. The HUD system is based on models, animations, and Molang scripts, enabling dynamic dashboards, status indicators, and information displays. HUDs have three layers: a **style** describes what it looks like, a **layout** is an ordered list of elements, and an **element** places one style at one specific position.

## HUD System Overview

### Core Component File Paths

Here are the core component file paths for the example HUD, where you can find complete implementation examples:

- **HUD Style**: [huds/example_hud.json](../../huds/example_hud.json)
- **HUD Layout**: [hud_layouts/seat_dashboard.json](../../hud_layouts/seat_dashboard.json)
- **3D Model File**: [models/hud/example_hud.geo.json](../../models/hud/example_hud.geo.json)
- **Animation File**: [animations/hud/example_hud/example_hud.animation.json](../../animations/hud/example_hud/example_hud.animation.json)
- **Texture File**: [textures/hud/example_hud.png](../../textures/hud/example_hud.png)
- **Language File**: [lang/en_us.json](../../lang/en_us.json)
- **Subsystem Configuration**: [subsystems/default_seat.json](../../subsystems/default_seat.json)
- **Advanced Subsystem Configuration**: [subsystems/senna_gtr/senna_gtr_seat.json](../../subsystems/senna_gtr/senna_gtr_seat.json)

## Table of Contents
- [HUD System Overview](#hud-system-overview)
- [HUD Styles (huds/)](#hud-styles-huds)
- [HUD Layouts (hud_layouts/)](#hud-layouts-hud_layouts)
- [Model and Animation Requirements](#model-and-animation-requirements)
- [Text Display Configuration](#text-display-configuration)
- [Molang in HUD Applications](#molang-in-hud-applications)
- [Subsystem HUD Association](#subsystem-hud-association)
- [Practical Case Analysis](#practical-case-analysis)
- [Best Practices](#best-practices)

## HUD System Overview

Machine-Max's HUD system consists of the following core components:

1. **HUD Style** (`huds/*.json`) - Defines model, animation, texture, tint, and text slots
2. **HUD Layout** (`hud_layouts/*.json`) - An ordered element array deciding which styles are drawn and where
3. **3D Model** (`.geo.json` file) - Provides HUD geometry and bone structure
4. **Animation File** (`.animation.json` file) - Controls dynamic behavior of HUD elements
5. **Texture File** (`.png` file) - Provides visual appearance of the HUD
6. **Subsystem Configuration** - Mounts a layout on a seat or sight through a `*_hud_layout` field

## HUD Styles (huds/)

A HUD style defines the internal appearance of one HUD and contains no position, rotation, scale, or projection.

### Basic Structure
```json
{
  "type": "machine_max:model_hud",
  "model": "machine_max:example_hud.geo",
  "animation": "machine_max:example_hud",
  "texture": "machine_max:textures/hud/example_hud.png",
  "color": [255, 255, 255],
  "alpha": 255,
  "texts": {
    // Text configuration
  },
  "scissor": {
    "enable": false,
    "x": 0,
    "y": 0,
    "width": 0,
    "height": 0
  }
}
```

### Configuration Parameter Description

#### Basic Properties
- **type** (Required): Carrier type: `machine_max:model_hud` (Bedrock model) or `machine_max:aui_hud` (AUI page)
- **model** (Required): HUD 3D model resource address, e.g., `machine_max:example_hud.geo`
- **animation** (Required): HUD animation resource address, e.g., `machine_max:example_hud`
- **texture** (Required): HUD texture resource address, e.g., `machine_max:textures/hud/example_hud.png`
- **color** (Optional): RGB color, default white
- **alpha** (Optional): Transparency, default 255

#### Text Display
```json
"texts": {
  "locator_name": {
    "key": "translation.key",
    "centered": true,
    "shadow": false,
    "scale": [0.7, 0.7, 0.7],
    "color": [255, 0, 0],
    "molang_args": ["expression1", "expression2"],
    "significand": 0
  }
}
```

- **locator_name**: Locator name, used to control text display position and rotation
- **key**: Translation key for text localization
- **centered**: Whether to center the text, default true
- **shadow**: Whether to render text shadow, default false
- **scale**: Scaling factor, default [1, 1, 1]
- **color**: RGB color
- **molang_args**: Molang parameters for filling placeholder positions in translation text
- **significand**: Number of decimal places to keep when Molang parameter results are numbers, default 0

#### Clipping Region
- **scissor**: Clipping rectangle configuration (optional, disabled by default)
  - **enable**: Whether to enable clipping rectangle
  - **x**: Clipping rectangle center x coordinate (pixels)
  - **y**: Clipping rectangle center y coordinate (pixels)
  - **width**: Clipping rectangle width (pixels)
  - **height**: Clipping rectangle height (pixels)

### AUI Page Styles

`machine_max:aui_hud` describes a HUD with an HTML page supplied by the pack's `documents/` directory. The page can render in the GUI/HUD orthographic overlay or on a perspective plane in camera space.

```json
{
  "type": "machine_max:aui_hud",
  "page": "machine_max/weapon_hud_element/weapon_ammo.html",
  "defaults": { "--mm-accent": "#7dd3fc" }
}
```

- **page** (Required): AUI page key in the form `<pack namespace>/<relative path>`; the pack file `documents/weapon_hud_element/weapon_ammo.html` maps to `machine_max/weapon_hud_element/weapon_ammo.html`
- **defaults** (Optional): CSS variables written onto the page `body`, readable through `var(...)`. The client setting `hud.accent_color` overrides `--mm-accent` only when it contains an opaque color. MM also exposes the RGB channels of a valid override or `defaults.--mm-accent` as `--mm-accent-rgb`. To paint a translucent element without group `opacity`, use a color such as `rgba(var(--mm-accent-rgb, 125, 211, 252), .5)` and choose the alpha in the page.

`<link rel="stylesheet">` tags and `@import` rules inside the page resolve the AUI way: relative paths are based on the page file's directory, while a leading `/` means an absolute logical path. To share one stylesheet across namespaces, use the absolute form, e.g. `<link rel="stylesheet" href="/machine_max/weapon_hud_components/hud.css">`, instead of copying the file into every pack. When a reference cannot be resolved the page still opens but loses all styling; `checkContent` rejects such references.

The page shrinks to its content: the runtime adds the `mm-hud` class to `body` and sets inline rules for `inline-block`, zero margin and a transparent background. The page describes the component content; its layout controls placement and projection. Put a dark background on the component container when needed. The layout field `perspective: false` selects the orthographic overlay and `perspective: true` selects a perspective plane. The field defaults to `true`, so screen-anchored AUI elements must explicitly set it to `false`.

AUI HUD pages receive no mouse input. Perspective rendering supports page geometry, text and clipping; complex screen-sampling effects such as `backdrop-filter` are not guaranteed.

### Vehicle Model and Seat Map

Reference the built-in `machine_max:vehicle_seat_map` layout on its own, or add this entry to an existing layout array. A seat can use `views.first_hud_layout` or `views.third_hud_layout`. Optics, cameras, and weapon controllers use their own view layout fields. Each layout draws the entries it declares.

```json
{
  "style": "machine_max:vehicle_seat_map",
  "perspective": false,
  "anchor": "bottom_left",
  "offset": [8, -22, 0],
  "scale": [2, 2, 1]
}
```

The standalone layout and the style share a resource key and live under `hud_layouts/` and `huds/` respectively. Set `scale` on the entry in the layout the host uses. The entry’s `style` selects the page. For example, the Type 59 third-person seat map takes its scale from the entry in `type59:type59_ground_orientation`.

The built-in resources include the [page](../../documents/vehicle_seat_map/index.html), [style](../../huds/vehicle_seat_map.json), and [sample layout](../../hud_layouts/vehicle_seat_map.json). Custom orthographic AUI pages can use the following element. Set its dimensions in CSS, for example `width: 150px; height: 80px`.

```html
<machinemax-vehicle-model yaw="35" pitch="25" roll="0" markers="true" damage="true"></machinemax-vehicle-model>
```

The element draws the HUD host's live vehicle assembly. Angles are in degrees and apply right-handed rotations about the vehicle's Y, X, and Z axes, in that order. The defaults `0, 90, 0` give a nose-up top view. `markers` and `damage` default to `false`. Set them to `true` for numbered seats and damage coloring respectively. Damage coloring also follows the player's damage layer setting.

| MoLang query | Result |
| --- | --- |
| `vehicle.seat_count` | Number of seats in the host's vehicle. |
| `vehicle.seat_right(i)`, `vehicle.seat_up(i)`, `vehicle.seat_forward(i)` | Signed distances in blocks from the vehicle bounds center, along the right, up, and forward axes. |
| `vehicle.seat_has_position(i)` | 1 when the locator yields a valid position, otherwise 0. |
| `vehicle.seat_name(i)` | Localized seat name. |
| `vehicle.seat_occupied(i)`, `vehicle.seat_available(i)` | Whether the seat is occupied or available for switching, respectively. |
| `vehicle.current_seat_number`, `vehicle.next_seat_number`, `vehicle.pending_seat_number` | The observer's current seat, next forward candidate, and pending request. They are 0 when the observer is outside the host vehicle. |
| `vehicle.seat_switch_key` | Localized label of the switch-seat key. |
| `vehicle.seat_chord_armed` | 1 while the switch-seat key is held, i.e. while digits address seat numbers. The built-in page uses it to light up the number-pick hint. |
| `vehicle.seat_map_visible` | 1 when the observer occupies the same vehicle, it has at least two seats, and the GUI is visible with no open screen or active camera. The built-in page uses this query. Custom pages can use their own visibility rules. |

Seat number `i` starts at 1. Missing vehicles, seats, or values give 0 for numeric queries and an empty string for text. Use `seat_has_position(i)` to distinguish a valid position at the origin. Coordinates are independent of the page size and viewing angles. `data-mm-repeat` supports `weapon.tubes`, `weapon.ammo_options`, and `vehicle.seats`.

### Weapon HUD MoLang Queries

Weapon queries read the weapon controller (WC) attached to the HUD element. `data-mm-repeat="weapon.tubes"` establishes a per-tube scope; `tube.*` is available only inside that template and its descendants. `data-mm-repeat="weapon.ammo_options"` establishes an ammunition-option scope; `ammo_option.*` is available only inside that template and its descendants. Indices start at 0. Outside a repeated region, use `weapon.tube_<query>(i)` or `weapon.ammo_option_<query>(i)` for the corresponding item; the argument is required. Queries accept only `namespace.property`; multi-part paths such as `tube.belt.remaining` and legacy aliases are not supported.

| Query | Type and meaning |
| --- | --- |
| `weapon.name` | String, weapon-controller name. |
| `weapon.fire_mode` | Localized name of the selected fire mode. Empty for a single-mode station. |
| `weapon.selected`, `weapon.aimed` | Numeric booleans: whether the current observer selected the weapon; whether every active tube meets its aim threshold. |
| `weapon.state`, `weapon.state_text` | String: machine state `ready` / `reloading` / `empty` and its localized display text. |
| `weapon.loaded_rounds` | Numeric, total immediately available rounds = chambered rounds + remaining rounds in loaded belts across tubes. |
| `weapon.loaded_belt_rounds`, `weapon.chambered_count` | Numeric, remaining rounds in all loaded belts (excluding chambered rounds) and number of chambered rounds. |
| `weapon.reserve_remaining`, `weapon.reserve_capacity`, `weapon.reserve_infinite`, `weapon.reserve_text` | Selected option's reserve count, capacity, infinite-capacity flag, and formatted text; without a selected option, totals the bound supply sources. Infinite capacity is -1, and the formatted text is `∞`. |
| `weapon.tube_count`, `weapon.ammo_option_count` | Numeric, number of active tubes and available ammunition options. |
| `weapon.round_label`, `weapon.chambered_round_mismatch` | Display ammunition label; numeric boolean indicating whether any chambered round differs from the selected belt. |
| `weapon.active_ammo_id` | String, ammunition registry ID used by the ballistic table. |
| `weapon.bdc_hold_rad(distance)` | Standard ballistic elevation (radians) for a distance in meters; not a complete fire-control solution for the current target. |
| `tube.index`, `tube.state`, `tube.round_label` | Current tube's zero-based index, `ready` / `reloading` / `empty` state, and display ammunition label. |
| `tube.loading_phase`, `tube.loading_progress`, `tube.loading_time_remaining`, `tube.loading_time_text` | Stage, progress, remaining seconds, and formatted time for loading a belt into the tube. Progress is 0–1; with no active job, progress is 0, numeric time is -1, and text is empty. Stages are `human`, `machine`, or `idle`. |
| `tube.supply_refill_phase`, `tube.supply_refill_progress`, `tube.supply_refill_time_remaining`, `tube.supply_refill_time_text` | Stage, progress, remaining seconds, and formatted time for per-round regeneration or full-batch refill by the supply source. Progress is 0–1; stages are `regenerating`, `refilling`, or `idle`. This is independent from tube loading. |
| `tube.has_supply_source` | Numeric boolean: whether the route assigns a supply source to this tube. No source differs from an assigned but depleted source. |
| `tube.loaded_rounds`, `tube.chambered`, `tube.chambered_ammo_label` | Total rounds ready in this tube, whether a round is chambered, and the chambered round's display label. |
| `tube.has_belt`, `tube.belt_remaining`, `tube.belt_capacity`, `tube.belt_label` | Whether a belt is actually loaded in this tube, its remaining rounds, full belt length, and label. Capacity is not remaining reserve capacity. |
| `tube.loading_source_label` | Display label for the source used by the active loading job; empty when there is no job. |
| `tube.source_reserve_remaining`, `tube.source_reserve_capacity`, `tube.source_reserve_infinite` | Current supply source's reserve count, capacity, and infinite-capacity flag; capacity is -1 when infinite. A shared source may show the same reserve on multiple tubes. |
| `tube.swapping`, `tube.aimed` | Numeric booleans: whether the loaded belt is being replaced (firing is locked) and whether the barrel meets the observer's aim threshold. |
| `ammo_option.index`, `ammo_option.label`, `ammo_option.selected` | Current option's zero-based index, display label, and selected flag. |
| `ammo_option.reserve_remaining`, `ammo_option.reserve_capacity`, `ammo_option.reserve_infinite` | Reserve count, capacity, and infinite-capacity flag for this option's supply source. Capacity is the reserve limit and excludes chambered rounds and belts already loaded in tubes; it is -1 when infinite. |

Every field in the tube scope has an indexed form outside the region using the same suffix; for example, `tube.loading_progress` maps to `weapon.tube_loading_progress(i)` and `tube.belt_remaining` maps to `weapon.tube_belt_remaining(i)`. The same rule applies to ammunition options, e.g. `ammo_option.reserve_capacity` maps to `weapon.ammo_option_reserve_capacity(i)`. Missing strings are empty; invalid numeric indices return 0 (remaining-time queries return -1), and invalid string indices return an empty string. To express progress as a CSS percentage, use `tube.loading_progress * 100` or `tube.supply_refill_progress * 100`; do not conflate the two progress values.

#### Main weapon fire control

Set `track_locked_target` alongside `fire_control` on each weapon controller. It defaults to `false`. Aim stays manual while a lock is active, with lock markers and any enabled lead prediction. Manual ranging starts at the reference launcher's firing point and follows the line to the manual aim point until the first valid hit. Drop and platform motion compensation can use that hit. Set `track_locked_target` to `true` to follow a valid lock automatically. A tracking controller can also apply automatic lead when `compensate_target_motion` is enabled.

Choose capabilities under `fire_control` in the static weapon controller definition. All five switches default to false. The shared `max_range` defaults to 1000 blocks from the muzzle. Omit the object for basic aiming. Optics apply their own lock range.

- `predict_impact` marks the first predicted contact along the current shot with a solid dot. An obstacle can be the first contact.
- `predict_lead` requires a confirmed lock and consecutive position samples. It predicts the positions of the projectile and target when they reach the same depth. Controllers with prediction alone mark the future target position with a hollow diamond for manual reference.
- `compensate_drop`, `compensate_target_motion` and `compensate_platform_motion` automatically correct for drop, target motion and platform motion respectively. A single tube with control authority can use a valid solution. Target velocity comes from the lock. While the weapon tracks a lock, the diamond on these controllers shows only a valid solution before manual trim. Firing is manual.

Seat views and optics share the same fire control markers. A dashed line connects the red lock to the diamond when there is room. While tracking, the large ring starts centered on the correction diamond. Mouse input adds trim relative to that point. Turning off camera tracking frees the large ring to follow the view while a tracking weapon retains its trim. Fixed sights paired with a manual weapon retain manual axis control. Without a lock, the diamond is hidden. Manual range solutions are available through `weapon.solution_*`.

Each small ring projects the effective firing direction from its muzzle, using target range while tracking. It brightens within `aim_tolerance_deg` of the direction from the muzzle to the desired point. The sender can choose a separate firing tolerance, so a dim ring can still fire. Loading state is independent. The predicted impact may differ from the ring center.

Built-in markers work without a layout. The following read-only queries are available to HUD elements on the local operator's active primary weapon controller. All pages share one reference tube. A world-space result can have `*_valid` equal to 1 even off screen. Times are in seconds. Invalid times and distances return -1. Check the corresponding `*_on_screen` flag before drawing. Offsets `*_dx` and `*_dy` are relative to the screen center, divided by the full GUI width and height respectively. Right and down are positive. Both centered and unavailable points return zero offsets.

| Query | Meaning |
| --- | --- |
| `weapon.impact_valid`, `weapon.impact_distance`, `weapon.impact_time` | First contact available, straight-line distance from muzzle in blocks, flight time |
| `weapon.impact_on_screen`, `weapon.impact_dx`, `weapon.impact_dy` | Contact visibility and offsets |
| `weapon.lead_valid`, `weapon.lead_time` | Comparison available, time for the projectile to reach the extrapolated target's depth |
| `weapon.lead_target_on_screen`, `weapon.lead_target_dx`, `weapon.lead_target_dy` | Future target visibility and offsets |
| `weapon.lead_on_screen`, `weapon.lead_projectile_dx`, `weapon.lead_projectile_dy` | Both markers visible, projectile offsets at the comparison time |
| `weapon.pipper_on_screen`, `weapon.pipper_dx`, `weapon.pipper_dy` | Moving sight visibility and offsets, calculated as the current target projection plus the screen error between projectile and future target |
| `weapon.solution_valid`, `weapon.solution_time` | Correction available, flight time estimated with the enabled compensation factors |
| `weapon.solution_on_screen`, `weapon.solution_dx`, `weapon.solution_dy` | Corrected direction projected at the target distance, visibility and offsets |

## HUD Layouts (hud_layouts/)

A layout file is an array. Each entry is an element: one style reference plus a complete set of placement values. Elements are inline in the layout and are not registered separately; the same style may appear multiple times in one layout.

```json
[
  {
    "style": "machine_max:example_hud",
    "perspective": true,
    "offset": [95, 55, -135],
    "rotation": [-25, -30, 0],
    "scale": [15, 15, 15]
  }
]
```

| Field | Required | Description |
| --- | --- | --- |
| `style` | Yes | Style resource key pointing at a file under `huds/` |
| `perspective` | No | Default `true`; `true` uses perspective projection, `false` uses orthographic projection |
| `offset` | No | Perspective: camera-space translation `(x, -y, z)`; a visible plane must be in front of the camera (normally `z < 0`). Orthographic model: pixel offset from screen center. Orthographic AUI: GUI pixel offset from the aligned `anchor` position, with `z` controlling paint depth |
| `rotation` | No | `[x, y, z]` rotation angles in degrees; perspective AUI composes Z/Y/X rotations, while orthographic AUI ignores this field |
| `scale` | No | Default `[1, 1, 1]`; orthographic AUI scales its two page axes independently with X/Y, while perspective AUI converts CSS pixels into camera-space units |
| `scope_behavior` | No | Default `follow_position`; only effective in a sight layout: `screen_fixed` / `follow_position` / `follow_transform` |
| `ignore_zoom` | No | Default `false`; when `true`, element size does not scale with sight zoom |
| `anchor` | No | Orthographic AUI only: default `top_left`, one of `top_center`, `top_right`, `center_left`, `center`, `center_right`, `bottom_left`, `bottom_center`, `bottom_right`; the element's matching corner (or center) aligns with the screen's matching corner (or center). Models and perspective AUI ignore this field |

Orthographic AUI computes `anchor` alignment from the content size, then adds `offset.x/y`. The AUI viewport's CSS-to-GUI conversion factor applies equally to both axes, followed by the independent `scale.x/y` factors; for example, displayed width is `CSS width × viewport.renderScale × scale.x`. Painting and clipping share the same position and scale. The layout fields `rotation`, `scope_behavior` and `ignore_zoom` do not affect orthographic AUI; CSS can rotate content inside the page.

Perspective AUI uses the page content center as its local origin and flips the downward CSS Y axis into the upward camera Y axis. Its placement matrix is `T(x, -y, z) × Rz × Ry × Rx × S(scale.x, -scale.y, scale.z)`, with rotation angles in degrees. This mode converts CSS pixels directly into camera-space units through `scale`, without the orthographic viewport's CSS-to-GUI conversion, and does not use a screen `anchor`. In a sight view, `scope_behavior` and `ignore_zoom` participate in placement; `screen_fixed` uses the camera-space origin corresponding to screen center.

Save the style example in “AUI Page Styles” as `huds/aui_weapon_status.json` in the `machine_max` namespace to use this layout for a centered orthographic panel and a perspective panel in the upper right. The perspective values assume content of about `280 × 120` CSS pixels, a 70° field of view and a 16:9 frame; adjust placement for the actual content size and field of view.

```json
[
  {
    "style": "machine_max:aui_weapon_status",
    "perspective": false,
    "anchor": "center",
    "offset": [0, 0, 0],
    "scale": [1, 1, 1]
  },
  {
    "style": "machine_max:aui_weapon_status",
    "perspective": true,
    "scope_behavior": "screen_fixed",
    "offset": [95, -60, -135],
    "rotation": [15, -25, -5],
    "scale": [0.2, 0.2, 0.2]
  }
]
```

Key rule: the file path relative to the module directory without `.json`, prefixed by the pack namespace, is the resource key. `hud_layouts/seat_dashboard.json` is `machine_max:seat_dashboard`; `hud_layouts/foo/bar.json` is `machine_max:foo/bar`. Styles follow the same rule: `huds/example_hud.json` is `machine_max:example_hud`. Layouts and styles live in separate modules, so identical keys do not collide.

Layout array order is the submission order within one projection mode; the order between perspective and orthographic batches is decided by the render batches, not by the layout.

## Model and Animation Requirements

### 3D Model Specifications
HUD models use standard Minecraft Bedrock format and need to include the following elements:

1. **Bone Structure**: Each position requiring text display needs a corresponding bone
2. **Locators**: Used to determine text display position and orientation
3. **Geometry**: Defines the visual appearance of the HUD

### Animation File
Animation files control the dynamic behavior of HUD elements and can use Molang expressions to achieve dynamic effects:

```json
{
  "Pointer": {
    "rotation": {
      "0.0": [0, 0, "240*(math.abs(global.get('engine_speed')??0)*30/math.pi)/9000"]
    }
  }
}
```

## Text Display Configuration

### Basic Text Display
```json
"speed": {
  "key": "hud.machine_max.default_1.speed",
  "centered": true,
  "shadow": true,
  "scale": [2, 2, 2]
}
```

### Dynamic Text Display
Using Molang parameters for dynamic content:
```json
"speed": {
  "key": "hud.machine_max.default_1.speed",
  "molang_args": [
    "math.floor((math.abs(global.get('vehicle_speed')??0.0)) * 3.6 / 100)",
    "math.floor(math.mod((math.abs(global.get('vehicle_speed')??0.0)) * 3.6, 100) / 10)",
    "math.floor(math.mod((math.abs(global.get('vehicle_speed')??0.0)) * 3.6, 10))"
  ],
  "significand": 0
}
```

### Gear Display
```json
"gear": {
  "key": "hud.machine_max.default_1.gear",
  "molang_args": ["global.get_str('gear')??'NO GBX'"],
  "centered": true,
  "shadow": true
}
```

Gear is a string signal (R1 / N / 1–8) read with `global.get_str`; `global.get` only returns a number, so a string fallback after it never shows up.

## Molang in HUD Applications

The HUD system fully utilizes Molang's powerful functionality to achieve complex dynamic display effects.

### Common Molang Patterns

#### Signal Acquisition and Unit Conversion
```molang
// Get vehicle speed and convert to km/h
math.abs(global.get('vehicle_speed')??0.0) * 3.6

// Get engine speed and convert to RPM
math.abs(global.get('engine_speed')??0) * 30 / math.pi
```

#### Number Decomposition Display
```molang
// Hundreds digit
math.floor((math.abs(global.get('vehicle_speed')??0.0)) * 3.6 / 100)

// Tens digit
math.floor(math.mod((math.abs(global.get('vehicle_speed')??0.0)) * 3.6, 100) / 10)

// Units digit
math.floor(math.mod((math.abs(global.get('vehicle_speed')??0.0)) * 3.6, 10))
```

#### Conditional Display
```molang
// Display warnings based on subsystem status
local.has_subsystem('subsystem.machine_max.engine') && local.subsystem_destroyed('subsystem.machine_max.engine') ? 1.0 : 0.0
```

## Subsystem HUD Association

HUDs are associated with a specific seat or sight through the host's view fields: seats use `first_hud_layout` / `third_hud_layout`, cameras and sights use `scope_hud_layout`. Each field is a layout resource key; an omitted field means that view has no HUD.

### Seat Subsystem Configuration
```json
{
  "type": "machine_max:seat",
  "views": {
    "enable_first_person": true,
    "first_hud_layout": "machine_max:seat_dashboard",
    "first_person_offset": [0, 0.15, -0.1],
    "enable_third_person": true,
    "third_hud_layout": "machine_max:seat_dashboard",
    "follow_vehicle": true,
    "focus_on_center": true,
    "distance_scale": 1.1
  }
}
```

### Sight/Camera Subsystem Configuration
```json
{
  "type": "machine_max:sight",
  "scope_hud_layout": "machine_max:scope_gunner"
}
```

### View Property Description
- **enable_first_person**: Whether to enable first-person perspective
- **first_hud_layout**: Layout used by the first-person view; omitted means no HUD in that view
- **first_person_offset**: First-person perspective offset (x+right, y+up, z+back, in meters)
- **enable_third_person**: Whether to enable third-person perspective
- **third_hud_layout**: Layout used by the third-person view; omitted means no HUD in that view
- **follow_vehicle**: Whether camera follows vehicle rotation
- **focus_on_center**: Whether camera focuses on vehicle center
- **distance_scale**: Third-person perspective distance multiplier
- **scope_hud_layout** (camera/sight): Layout used by the sight view; omitted means the sight adds no HUD from a layout

## Practical Case Analysis

### Example HUD Analysis
Using `machine_max:example_hud` as an example, analyze its complete implementation. You can view the complete implementation files through the following paths:

#### 1. HUD Style ([example_hud.json](../../huds/example_hud.json))

This is a fully functional vehicle dashboard style that can simultaneously display key information such as engine speed, transmission gear, and vehicle speed. Placement lives in [seat_dashboard.json](../../hud_layouts/seat_dashboard.json).

```json
{
  "type": "machine_max:model_hud",
  "model": "machine_max:example_hud.geo",
  "animation": "machine_max:example_hud",
  "texture": "machine_max:textures/hud/example_hud.png",
  "texts": {
    "speed": {
      "key": "hud.machine_max.default_1.speed",
      "centered": true,
      "shadow": true,
      "scale": [2, 2, 2],
      "molang_args": [
        "math.floor((math.abs(global.get('vehicle_speed')??0.0)) * 3.6 / 100)",
        "math.floor(math.mod((math.abs(global.get('vehicle_speed')??0.0)) * 3.6, 100) / 10)",
        "math.floor(math.mod((math.abs(global.get('vehicle_speed')??0.0)) * 3.6, 10))"
      ]
    },
    "gear": {
      "key": "hud.machine_max.default_1.gear",
      "centered": true,
      "shadow": true,
      "molang_args": ["global.get_str('gear')??'NO GBX'"]
    }
  }
}
```

**HUD Function Overview:**

This HUD style and the layout it references implement the following core functions:

- **Speed Display**: Real-time display of vehicle speed in kilometers per hour, using three-digit display format
- **Gear Indicator**: Displays current transmission gear status, including forward gears, reverse gear, and neutral
- **Tachometer Pointer**: Controls dynamic rotation of tachometer pointer through animation system, reflecting engine operating status

##### Translation Key-Value Pair Analysis ([lang/en_us.json](../../lang/en_us.json))

The language file defines the translation format for HUD text. These translation keys work closely with the text slots in the style to achieve formatted display of dynamic content:

```json
"hud.machine_max.default_1.speed": "§o%1$s%2$s%3$s",
"hud.machine_max.default_1.gear": "§o%1$s",
"hud.machine_max.default_1.kmh": "§oKM/H"
```

**How Translation Keys Work:**

- **Speed Display** (`hud.machine_max.default_1.speed`): This translation key receives three parameters, corresponding to the hundreds, tens, and units digits of the speed. The `§o` code indicates using italic font for display, making speed readings more prominent.

- **Gear Display** (`hud.machine_max.default_1.gear`): Only needs one parameter to display current gear information, also using italic format to enhance readability.

**Complete Number Conversion Process:**

When the vehicle is moving, the HUD system processes speed signals in real time and displays them on the interface. This process can be divided into the following steps:

1. **Acquire Real-time Data**: First obtain current speed signal from the vehicle system, in meters per second
2. **Unit Conversion**: Convert meters per second to more commonly used kilometers per hour
3. **Number Decomposition**: Decompose the three-digit speed value into three independent digits: hundreds, tens, and units
4. **Format Display**: Fill the decomposed numbers into the placeholder positions of the translation key and apply italic format
5. **Final Presentation**: For example, when the vehicle is traveling at 123 km/h, the HUD will display as "§o123" in italic numbers

This design allows the HUD to reflect vehicle status in real time while maintaining interface aesthetics and consistency.

#### 2. Animation Control ([example_hud.animation.json](../../animations/hud/example_hud/example_hud.animation.json))

Animation files define the dynamic behavior of HUD elements, such as the rotation effect of the tachometer pointer:

```json
{
  "Pointer": {
    "rotation": {
      "0.0": [0, 0, "240*(math.abs(global.get('engine_speed')??0)*30/math.pi)/9000"]
    }
  }
}
```

This animation configuration implements the dynamic rotation effect of the tachometer pointer. When engine speed changes, the pointer rotates in real time, providing intuitive speed feedback to the driver.

#### 3. Subsystem Association ([senna_gtr_seat.json](../../subsystems/senna_gtr/senna_gtr_seat.json))

Seat subsystem configuration associates HUDs with specific seats and defines the layout used by each view:

```json
{
  "views": {
    "enable_first_person": true,
    "first_hud_layout": "machine_max:seat_dashboard",
    "first_person_offset": [0, 0.15, -0.1],
    "enable_third_person": true,
    "third_hud_layout": "machine_max:seat_dashboard",
    "follow_vehicle": true,
    "focus_on_center": true,
    "distance_scale": 1.1
  }
}
```

**One layout can hold multiple elements**: to show a speedometer, tachometer, and fuel gauge together, write multiple elements in the layout array, each referencing its style and giving its own placement; a view reads a single `*_hud_layout` field. When a different position is needed, copy the layout and change its placement rather than duplicating the style.

## Best Practices

1. **Performance Optimization**: Keep HUD models simple and avoid complex geometry to ensure smooth performance
2. **Consistent Design**: Maintain consistent visual style across different HUD elements
3. **Clear Information Hierarchy**: Prioritize important information and use appropriate sizing and positioning
4. **Responsive Design**: Ensure HUD elements work well in both first-person and third-person perspectives
5. **Testing**: Thoroughly test HUD functionality across different vehicles and scenarios
6. **Localization**: Use translation keys for all text to support multiple languages
7. **Error Handling**: Implement proper fallbacks for missing data or subsystem failures
