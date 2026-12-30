# Local Methods

The `local` object provides methods to access part status, connectors, and subsystems.

## Signal-Related Methods

### local.get(channel)

Retrieves the value from the part's signal storage.

**Syntax**: `local.get(channel_name)`

**Parameters**:
- `channel_name` (string): Signal channel name

**Return Value**: Signal value, returns `null` if the channel doesn't exist

**Example**:
```molang
// Retrieve specific part signal
local.get('custom_signal')
```

## Connector-Related Methods

### local.has_connector(connectorName)

Checks if the part has the specified connector and whether the connector is connected to a part.

**Syntax**: `local.has_connector(connector_name)`

**Parameters**:
- `connector_name` (string): Connector name

**Return Value**: Returns 1.0 if the connector exists and is connected to a part, otherwise 0.0

**Example**:
```molang
// Check if front wheel connector is connected
local.has_connector('connector.machine_max.front_wheel')
```

### local.connector_offset(connectorName, axis)

Gets the connector's offset (position).

**Syntax**: `local.connector_offset(connector_name, axis)`

**Parameters**:
- `connector_name` (string): Connector name
- `axis` (integer): Coordinate axis (0=X, 1=Y, 2=Z)

**Return Value**: Offset value for the specified axis (in meters), returns 0.0 if the connector doesn't exist

**Example**:
```molang
// Get Y-axis offset of front wheel connector (suspension height)
local.connector_offset('connector.machine_max.front_wheel', 1)
```

### local.connector_rotation(connectorName, axis)

Gets the connector's rotation angle.

**Syntax**: `local.connector_rotation(connector_name, axis)`

**Parameters**:
- `connector_name` (string): Connector name
- `axis` (integer): Rotation axis (0=X, 1=Y, 2=Z)

**Return Value**: Rotation angle for the specified axis (in degrees), returns 0.0 if the connector doesn't exist

## Subsystem-Related Methods

### local.has_subsystem(subsystemName)

Checks if the part has a subsystem with the specified name.

**Syntax**: `local.has_subsystem(subsystem_name)`

**Parameters**:
- `subsystem_name` (string): subsystem instance key, written as the full name key `subsystem.<namespace>.<name>` (for example `subsystem.machine_max.engine`); the bare `engine` resolves to no instance

**Return Value**: Returns 1.0 if the subsystem exists, otherwise 0.0

**Example**:
```molang
// Check if engine subsystem exists
local.has_subsystem('subsystem.machine_max.engine')
```

### local.subsystem_durability(subsystemName)

Gets the current durability of the specified subsystem.

**Syntax**: `local.subsystem_durability(subsystem_name)`

**Parameters**:
- `subsystem_name` (string): subsystem instance key, written as the full name key `subsystem.<namespace>.<name>` (for example `subsystem.machine_max.engine`); the bare `engine` resolves to no instance

**Return Value**: Subsystem durability, returns 0.0 if the subsystem doesn't exist

### local.subsystem_max_durability(subsystemName)

Gets the maximum durability of the specified subsystem.

**Syntax**: `local.subsystem_max_durability(subsystem_name)`

**Parameters**:
- `subsystem_name` (string): subsystem instance key, written as the full name key `subsystem.<namespace>.<name>` (for example `subsystem.machine_max.engine`); the bare `engine` resolves to no instance

**Return Value**: Subsystem maximum durability, returns 0.0 if the subsystem doesn't exist

### local.subsystem_active(subsystemName)

Checks if the specified subsystem is active.

**Syntax**: `local.subsystem_active(subsystem_name)`

**Parameters**:
- `subsystem_name` (string): subsystem instance key, written as the full name key `subsystem.<namespace>.<name>` (for example `subsystem.machine_max.engine`); the bare `engine` resolves to no instance

**Return Value**: Returns 1.0 if the subsystem is active, otherwise 0.0

### local.subsystem_destroyed(subsystemName)

Checks if the specified subsystem is destroyed.

**Syntax**: `local.subsystem_destroyed(subsystem_name)`

**Parameters**:
- `subsystem_name` (string): subsystem instance key, written as the full name key `subsystem.<namespace>.<name>` (for example `subsystem.machine_max.engine`); the bare `engine` resolves to no instance

**Return Value**: Returns 1.0 if the subsystem is destroyed, otherwise 0.0

## Part Properties

### local.durability

Current durability of the part.

**Type**: Read-only double value

### local.max_durability

Maximum durability of the part.

**Type**: Read-only double value

### local.is_destroyed

Whether the part has been destroyed.

**Type**: Read-only double value (1.0=destroyed, 0.0=normal)

### local.subsystem_value(subsystemName, field)

Reads a presentation value published by a subsystem instance.

**Syntax**: `local.subsystem_value(subsystem_name, field)`

**Parameters**:
- `subsystem_name` (string): subsystem instance key, written as the full name key `subsystem.<namespace>.<name>` (for example `subsystem.machine_max.engine`); the bare `engine` resolves to no instance
- `field` (string): field name, see the table below

A missing instance, an unknown field, or a value this side cannot read yet all evaluate to `0.0` without an error or a log line. Use `local.has_subsystem_value` to tell "the value is 0" apart from "there is no reading". The lookup covers this part and all of its sub-parts, never other parts.

| Subsystem type | Field | Value and conditions |
| --- | --- | --- |
| `car_controller`, `motorbike_controller` | `steering` | Smoothed driving steering in `[-1, 1]`, positive is right; centres itself with no driving input or when the controller is disabled |
| `car_controller`, `motorbike_controller` | `throttle` | Pedal opening `[0, 1]`; zero with no driving input or when the controller is disabled. Does not carry the reversing direction |
| `car_controller`, `motorbike_controller` | `brake` | Smoothed service brake `[0, 1]`; decays per the existing controller behaviour after leaving the seat, zero when disabled. Separate from the handbrake |
| `car_controller`, `motorbike_controller` | `speed` | Body forward speed in blocks per second, positive forward and negative in reverse; same source and sign as the `vehicle_speed` channel, keeps decaying to a stop after leaving the seat |
| `engine`, `motor` | `rpm` | This side's speed converted to revolutions per minute, absolute (overrun and reverse are both positive); keeps coasting after the machine stops |
| `engine`, `motor` | `load` | Throttle opening actually applied to this power source this step, `[0, 1]`; `0` while fuel is cut, in a shift window, or when disabled |
| `thruster` | `thrust` | Actual thrust in N at the end of the step. The starting impulse applies once. Successful ignition counts trigger flashes. |
| `thruster` | `load` | Thrust divided by continuous rated thrust, clamped to `[0, 1]`. An ignition-only model uses the peak stage thrust. Impulse-only models return `0`. |
| `thruster` | `igniting` | `1` during a fixed thrust stage and `0` otherwise. A short pulse can finish within one step. |
| `gearbox` | `gear` | Gear position: negative for reverse (`-1` is the reverse nearest neutral), `0` for neutral, positive for forward gears. Not the index of `ratios`; a model whose `ratios` contain no `0` has no neutral position |
| `gearbox` | `clutch` | Clutch engagement: `1` engaged, `0` disengaged. Shift windows and automatic shifts also read `0`; same source and direction as the value sent by `clutch_outputs` |
| `coupler` | `coupled` | Latch state: `1` latched, `0` not latched |
| `seat` | `occupied` | Seat occupancy: `1` taken, `0` empty. Reads the occupancy both sides share, not the server-only passenger reference |
| `launcher` | `ready` | `1` when the next round can be fired right now (enabled, not destroyed, not swapping a whole belt, and either chambered or a recharging belt has rounds), otherwise `0` |
| `warhead` | `armed` | Safety state: `1` armed, `0` safe (same source as the synced safety state and `armed` signal pin) |
| `warhead` | `latched` | Fuze latch: `1` triggered (counting down or already due), `0` not triggered yet |
| `warhead` | `fuse` | Ticks left until detonation (non-negative); with no countdown it has **no reading** and `local.has_subsystem_value` is `0` |
| `regen_ammo_rack` | `ammo` | Rounds left on the rack. Reads the authoritative synced stock, excluding local prediction |
| `regen_ammo_rack` | `regen_progress` | Completion of the current regeneration, `[0, 1]`: the batch while refilling, the single round while regenerating, `0` when nothing is regenerating. Stock level is `ammo` |
| `light` | `brightness` | Client-side current lamp brightness factor in `[0, 1]`, including the `light_animation` periodic waveform, `blink` multi-pulse bursts, activation fade-in and deactivation fade-out tail; it is the same factor multiplied into surface light, glow, glare and cone beam intensity. Steady output without switch fades is always `1`. Sampled once per client tick from the game clock, so it freezes while paused; a dedicated server has no reading. Output off reads `0`, and the client can still use `local.has_subsystem_value` to tell a legitimate zero from no reading |

The launcher's swapping state is not in the vocabulary: it reads the belt content that changes every tick and is therefore only readable on the business thread.

```molang
// Tachometer needle: the reading already is rev/min
local.subsystem_value('subsystem.machine_max.engine', 'rpm') / 8000 * 225

// Speedometer needle: blocks per second to km/h, then onto the dial range
math.abs(local.subsystem_value('subsystem.machine_max.car_controller', 'speed')) * 3.6 / 240 * 210

// Fuze countdown: enlarge the marker in the last second
local.has_subsystem_value('subsystem.machine_max.warhead', 'fuse')
  && local.subsystem_value('subsystem.machine_max.warhead', 'fuse') < 20 ? 1.5 : 1.0

// Let a tail-lamp lens glow layer follow the animated lamp envelope
local.subsystem_value('subsystem.machine_max.left_tail_light', 'brightness')
```

### local.has_subsystem_value(subsystemName, field)

Whether this side has a usable reading for the field right now, independent of whether the value is zero.

**Syntax**: `local.has_subsystem_value(subsystem_name, field)`

**Parameters**: same as `local.subsystem_value`

A centred steering wheel, a released throttle, an unlatched coupler and an empty seat are all legitimate zero readings, and it still returns `1.0`. A misspelled field, a missing instance, or an ability that genuinely has no reading at this moment (a warhead that has not started counting down, for example) returns `0.0`.

```molang
// Use the reading (even when it happens to be 0) when there is one, otherwise fall back
local.has_subsystem_value('subsystem.machine_max.gearbox', 'clutch')
  ? 1.0 - local.subsystem_value('subsystem.machine_max.gearbox', 'clutch')
  : 0.0
```

## Practical Usage Examples

### 1. Suspension System Animation
Control suspension system using connector offsets in AE86 animation:

```json
{
  "axisRightFront": {
    "rotation": [0, 0, "math.atan2(local.connector_offset('connector.machine_max.right_front_wheel', 1)*16,20)"]
  },
  "rodLeftFront": {
    "rotation": ["-65.7725+math.atan2(20-local.connector_offset('connector.machine_max.left_front_wheel', 1)*16,9)", 0, 0]
  },
  "rodLeftFrontInner": {
    "scale": [1, "math.sqrt(math.pow(20-local.connector_offset('connector.machine_max.left_front_wheel', 1)*16,2)+81)/22", 1]
  }
}
```

**Explanation**:
- Use `local.connector_offset` to get Y-axis offset of wheel connectors (suspension height)
- Calculate suspension link angles and lengths using trigonometric functions
- Achieve realistic suspension kinematics

### 2. Subsystem Status Display
Control warning lights in HUD using subsystem status:

```molang
// Engine subsystem status check
local.has_subsystem('subsystem.machine_max.engine') && local.subsystem_active('subsystem.machine_max.engine') ? 1.0 : 0.0

// Low fuel warning for fuel subsystem (fuel_tank is an illustrative type name; write an instance key that exists in this variant)
local.has_subsystem('subsystem.machine_max.fuel_tank') && local.subsystem_durability('subsystem.machine_max.fuel_tank') < 10.0 ? 1.0 : 0.0

// Engine overheating warning
local.has_subsystem('subsystem.machine_max.engine') && local.subsystem_destroyed('subsystem.machine_max.engine') ? 1.0 : 0.0
```

### 3. Conditional Animation Control
Control part animations based on subsystem status:

```json
{
  "engine_cover": {
    "rotation": [
      "local.has_subsystem('subsystem.machine_max.engine') ? 45.0 : 0.0", 
      0, 
      0
    ]
  },
  "warning_light": {
    "scale": [
      "local.subsystem_destroyed('subsystem.machine_max.engine') ? 1.5 : 1.0", 
      "local.subsystem_destroyed('subsystem.machine_max.engine') ? 1.5 : 1.0", 
      "local.subsystem_destroyed('subsystem.machine_max.engine') ? 1.5 : 1.0"
    ]
  }
}
```

## Notes

1. **Connector Naming**: Connector names typically follow the `connector.machine_max.xxx` naming convention
2. **Subsystem Naming**: Subsystem names typically follow the `subsystem.machine_max.xxx` naming convention
3. **Coordinate System**: Connector offsets and rotations use local coordinate system
4. **Performance Optimization**: Consider performance impact for frequently called methods
