# Signal pins, transfers and cross drives

A binding or GUI action can use `"channel": "car_control#diff_lock"` or separate `channel` and `pin` fields. Pick one form per action. Use plain channels in `control_inputs`, translations and priorities. Use plain addresses in `targets`.

A `machine_max:transmission` accepts multiple sources on one input shaft in every mode. They turn together and can backdrive each other. Use a single `power_outputs` entry with ratio 1 to combine sources upstream of a gearbox. Each gearbox and wheel drive accepts one direct source.

- `open` uses the mean of output speeds multiplied by their signed gear ratios.
- `limited_slip` requires a positive `limited_slip_torque` per friction pair in N·m.
- Both modes support `lockable`. A true `diff_lock` selects the total `lock_torque` per pair, default 10000 N·m. This must cover the base capacity. An overloaded lock can slip.
- `rigid` enforces every output ratio and has no friction or lock settings.

A `machine_max:cross_drive` accepts one source per input. Use `cross` or `cross#drive` for propulsion and `cross#steering` for steering. For a connection between parts put the suffix on the receiving connector's `power_target`. Set `left_output` and `right_output` to distinct destinations on the installation. Positive steering makes the right side faster.

```json
{
  "type": "machine_max:cross_drive",
  "drive_ratio": 4,
  "steering_ratio": 2,
  "drive_hold_torque": 1200,
  "steering_hold_torque": 300,
  "control_inputs": ["cross_control"]
}
```

Both positive ratios default to 1. Each hold capacity defaults to zero. The `drive_hold` and `steering_hold` boolean pins request braking on their respective inputs. A free input can be backdriven. With sufficient holding torque, holding steering forces equal output speeds and holding propulsion forces opposite output speeds. Losing a physical output disconnects the cross drive.

For one engine use a rigid transfer feeding separate propulsion and steering gearboxes. Alternatively, drive steering from an electric motor or a second engine with its own gearbox. Select gears and command each input independently. Automatic tank steering is outside the scope of the mechanism.
