# Build a twin-thruster sled

[中文](../zh_cn/推进器与喷口.md) · [Model schema](schemas/subsystem/static/thruster_static_attr.schema.json) · [Installation schema](schemas/subsystem/dynamic/thruster_dynamic_attr.schema.json) · [Animation queries](molang/subpart.md)

## Test drive

Use the following command in a test world with commands enabled. Leave plenty of flat space ahead. Simultaneous ignition accelerates the 100 kg sled quickly.

```mcfunction
/give @s machine_max:part[machine_max:part_type="machine_max:thruster_sled"]
```

1. Hold the part and press `V` before placing it to choose a variant. `default` supports throttle and ignition. `thruster_pulse` delivers a single 15 N·s impulse per ignition.
2. Aim at the pilot seat and press `F`. Hold the left or right arrow to run the corresponding thruster. Hold both for straight thrust. A single jet causes yaw. The pulse variant ignores throttle.
3. Press `[` for left ignition or `]` for right ignition. Holding the key produces one request. Each hybrid jet delivers `600 + 1600 × 0.1 + 800 × 0.1 = 840 N·s` over 0.2 seconds before following the current throttle. Releasing throttle lets the ignition stages finish.
4. The left jet has two outlets and the right jet has one. Damaging either device leaves the other operational. Repair does not trigger ignition. Hold `J` to exit. These are the default keys.

## Watch the exhaust near the ground

Park on a sandy bank with the outlets facing the water and hold an arrow key. The client samples a cone opposite the thrust direction. Sand kicks up dust, water throws spray, and stone produces a light haze. Both sides of the shoreline can respond at once. Downward jets spread particles radially. A horizontal jet can skim the ground along the lower edge of its cone.

Actual thrust, load, distance and angle of incidence determine the strength. The primary and extra outlets take turns sampling. A rotor can produce downwash without a flame effect. Each successful ignition sends a short burst from every outlet, so even a pure impulse can kick up dust or spray.

Foam spreads across the water, droplets arc upward and mist lingers above the surface. A fast low pass throws spray to both sides over water and raises twin dust trails over dry sand. The client uses the assembly’s horizontal speed, the footprint of its collision bounds and the clearance beneath it. A small loose part disturbs less surface area than a large aircraft at the same speed and height. The effect also works while gliding. Spray and dust fade independently as the assembly crosses a shoreline.

Rain suppresses dust on exposed ground, and submerged outlets produce no surface spray. The Minimal particle setting disables surface wash and flyby trails.

## Share a model and wire each side separately

See the [part](../../parts/prop/thruster_sled.json), [seat bindings](../../control_groups/thruster_sled.json), [hybrid model](../../subsystems/thruster/main_jet.json) and [pulse model](../../subsystems/thruster/pulse_jet.json). Both example models run without an energy source.

Put the following entries under `subsystems` on one sub-part of your own part definition. The installation name identifies a device within the part. The `definition` points to a reusable model. All three locators must be distinct and belong to this sub-part.

```json
{
  "subsystem.machine_max.main_left": {
    "type": "machine_max:thruster",
    "definition": "machine_max:main_jet",
    "locator": "jet_left",
    "extra_locators": ["jet_left_aux"],
    "direction": [0, 0, 1],
    "apply_to": "assembly",
    "force_at": "locator"
  },
  "subsystem.machine_max.main_right": {
    "type": "machine_max:thruster",
    "definition": "machine_max:main_jet",
    "locator": "jet_right",
    "apply_to": "assembly",
    "force_at": "locator"
  }
}
```

`direction` specifies **the direction of force on the vehicle** in the primary locator's local frame. The loader normalizes it. The default is local +Z. The sample exhaust travels along local −Z. `extra_locators` duplicate particles and screen-space lights. Each device accounts for thrust, power and audio once.

**Moving nozzles.** Parent the primary locator to the nozzle pivot bone. Each physics step combines the latest completed server animation pose with the current body rotation. With `force_at: "locator"`, the point of application follows the animation too. With `"center"`, the force acts at the center of mass. Put the pivot below the sub-part's `start_bone` because the rigid body already carries that bone's motion. To animate only the flame, keep its bone outside the primary locator's parent chain.

| `apply_to` | `force_at` | Result |
|---|---|---|
| `assembly` | `center` | Default. Push the whole assembly through its center of mass with zero direct torque |
| `assembly` | `locator` | Push the assembly at the primary locator for differential steering |
| `sub_part` | `center` | Push the host body at its center. The force can create torque about the assembly center |
| `sub_part` | `locator` | Push the host body off-center at the primary locator to induce local rotation |

Assembly forces follow installed membership. Temporarily disabling a joint keeps its installed dynamic bodies in the distribution. Local forces check only the host body.

## Tune the model

- Create a `machine_max:thruster` model under `subsystems/`. Supply positive `max_thrust` (N), a valid `ignition`, or both. `response_time` is the duration in seconds of a linear ramp from closed to full throttle. Zero means immediate response.
- `ignition.impulse` is a one-time impulse in N·s. Each entry of `ignition.stages` supplies positive `thrust` (N) and `duration` (s). Supply a positive impulse or at least one stage. The target throttle can change while the curve runs. The opening resumes during the remaining fraction of the final step. Requests made while busy are discarded.
- `max_power` is the demand at full continuous thrust in W. Limited supply scales thrust proportionally. `ignition.energy` is paid in full up front in J. Insufficient storage rejects the entire ignition. A failed first delivery refunds the prepayment. Both default to zero. The host needs an appropriate power source or storage if you enable power costs. Ignition-only models use zero `max_power` and `response_time`.
- `control_inputs` defaults to `["thruster_control"]`. The sample uses `["jet"]`. Bind seat `targets` to full installation names. Use `hold` with the `throttle` value pin and `press` with the `ignite` event pin. Throttle is clamped to 0–1. Highest source priority wins, followed by channel order and the largest value in that slot. Releasing the last source resets the target to zero. Set `[]` for controller-only devices.

## Animate the outlets

The [sled animation](../../animations/part/thruster_sled/thruster_sled.animation.json) reads `local.subsystem_value('subsystem.machine_max.main_left', 'load')`. Use the right installation name for the other bone. `thrust` reports actual end-of-step thrust. `igniting` indicates an active fixed stage. `load` divides thrust by the continuous rating and clamps to 0–1. Ignition-only models use peak stage thrust or zero when no stage exists.

- `sounds.working` loops at the primary locator. `sounds.on_ignite` plays once per successful ignition. Use `sound_id` and optional `range`. If one key drives both devices, check the `targets` of each binding.
- `particles.working`, `particles.on_ignite` and `particles.on_destroyed` each accept up to four effect IDs. Destruction smoke uses the hit box center. See the [plume](../../particles/thruster_plume.particle.json) and [flash](../../particles/thruster_flash.particle.json).
- Continuous emitters receive `v.mm_thrust`, `v.mm_load`, `v.mm_igniting` and zero `v.mm_impulse`. Flash emitters receive first-stage thrust, ignition load, a fixed 1 and the starting impulse respectively. A positive starting impulse sets flash load to 1. Use `on_ignite` to show a pure impulse whose end-of-step thrust is zero. Flashes respect the configured one-shot duration. Looping emitters and emitters without a one-shot duration stop after the first particle tick. Existing particles expire naturally.
- `lights` configures optional screen-space lighting (omitted by default) with independent `working` and `on_ignite` blocks applied to the primary locator and every extra locator. Continuous lighting scales irradiance, glow base intensity and effective range (`range * sqrt(load)`) with smoothed thrust load; ignition flashes decay as `(1 - u)^2` over `duration` seconds and require `ignition`. Both blocks accept `light_type` (`point` or exhaust-aligned `spot`), `color`, `intensity`, `range`, `beam_angle`, `near_radius`, `offset`, `glow` and `glare`.
