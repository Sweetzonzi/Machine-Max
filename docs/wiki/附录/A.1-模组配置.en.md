# A.1 Mod Configuration

The MachineMax configuration is mainly used to adjust driving feel, visual presentation, server rules, and how the official content pack is loaded. For most players, it is usually enough to know which options affect your own play experience and which options need to be decided uniformly by the server owner or the modpack author.

## Configuration File Locations

The MachineMax configuration files are located in the `config` folder under the game root directory, and are saved separately in three categories: **client**, **server**, and **common**.

- **Client configuration**: affects the local player's control feel, camera behavior, and display effects.
- **Server configuration**: affects world rules, vehicle assembly restrictions, and part destruction behavior.
- **Common configuration**: affects some global behavior of the mod during startup or reload.

In singleplayer, all three configuration categories take effect for the current save; in multiplayer, the client configuration is controlled by each player, while the server and common configurations are usually set uniformly by the server administrator.

## Client Configuration

Client configuration mainly decides "what it feels like to drive" and "how the visuals are presented". If you feel that a certain kind of vehicle responds too quickly or too slowly, or that certain hit effects do not suit your current device, adjust this section first.

### Ground Vehicles

The `ground_vehicle` group adjusts the control experience of ground vehicles such as cars and armored vehicles.

- `full_power_time`: the time from zero power to full power after holding the forward key. The smaller the value, the more direct the throttle response; the larger the value, the smoother the start and acceleration.
- `full_steering_time`: the time from zero steering to full steering after holding the steering key. The smaller the value, the more responsive the steering input; the larger the value, the better it suits players who want the vehicle to steer more steadily.
- `auto_switch_gear`: whether to shift gears automatically. When enabled, the system handles gears automatically according to the current state; when disabled, it suits play styles that prefer manual gear control.
- `auto_handbrake`: whether to use the handbrake automatically. When enabled, the vehicle holds steady more easily when stopping and starting.
- `drift_assist`: whether to enable drift assist. When enabled, the system helps correct the heading while drifting, which suits controller players or more casual driving habits.
- `pose_preference`: whether to let the camera follow the vehicle's heading automatically. When enabled, the third-person or driving view tracks changes in the vehicle's attitude more easily.
- `speed_turning_limit`: whether to limit lateral load during high-speed turns. When enabled, it reduces loss of control or rollover caused by sharp steering at high speed.

If you care more about being easy to pick up, you can usually keep automatic shifting, the automatic handbrake, and the high-speed turning limit enabled; if you want a stronger sense of control, you can gradually turn these assists off according to your own habits.

### Ships

The `ship` group currently mainly provides:

- `full_steering_time`: the time a ship needs to go from zero steering to full steering. Smaller values suit small boats or high-speed ships; larger values suit large vessels.

### Aircraft

The `plane` group adjusts the input response speed of aircraft such as planes.

- `full_power_time`: the time from zero throttle to full throttle.
- `full_pitch_time`: the time from zero pitch to full pitch.
- `full_yaw_time`: the time from zero yaw to full yaw.
- `full_roll_time`: the time from zero roll to full roll.

The smaller these values are, the faster the aircraft's input feedback; the larger they are, the closer the driving feel comes to "slowly pushing the stick". If you find the plane too sensitive or hard to correct attitude precisely, you can raise these time parameters appropriately.

### Rendering and Hit Effects

Besides the control items, the client configuration also contains some visual presentation options:

- `render_hit_whitening`: whether to enable the whitening effect when parts are hit. When enabled, it is easier to see where a vehicle was hit when it is shot or damaged.
- `render_destroy_blackening`: whether to enable the blackening effect when parts are destroyed. When enabled, the state of destroyed parts is more intuitive.
- `render_force_translucent_parts`: whether to force some parts to render as translucent. When enabled, translucent effects such as glass are easier to achieve, but in some environments it may cause rendering sorting problems or performance fluctuation.

If you care more about clear combat feedback, it is recommended to keep the first two enabled; if you encounter display anomalies when using glass-type parts, you can try adjusting the third option for comparison.

## Server Configuration

Server configuration mainly decides world rules and vehicle damage behavior. Singleplayer players can also understand it as "which behaviors this save allows, and how part destruction is handled".

### World Interaction

- `should_destroy_blocks`: whether to allow vehicles or parts to destroy blocks on a strong collision. When enabled, heavy vehicles hitting terrain, buildings, or obstacles may destroy blocks directly; when disabled, collisions tend to affect only the vehicle itself.

This option noticeably affects server building safety and the degree of combat destruction. Building-focused servers usually enable it more cautiously, while combat- or physics-focused servers are better off keeping it enabled.

### Assembly Rules

- `ignore_assembly_tag_requirements`: whether to ignore tag requirements during assembly. When disabled, parts and connectors still have to satisfy the original assembly rules; when enabled, some legality checks can be skipped, which suits testing, demonstration, or content pack debugging.

For normal play and public servers, it is usually recommended to keep this disabled to ensure that vehicle structures match the content pack's design expectations.

### Retention Time After Destruction

The following options decide how long a part remains in the world after it is destroyed, and how quickly it disappears while it keeps taking hits:

- `subpart_destroy_ticks_per_durability`: the conversion ratio between the countdown of a destroyed part and its maximum durability. The more durable a part is, the longer it usually remains after being destroyed.
- `subpart_destroy_min_ticks`: the minimum retention time of a destroyed part in the world.
- `subpart_destroy_advance_ticks_per_damage`: how fast the countdown advances when a destroyed part keeps taking additional damage.
- `subpart_destroy_advance_floor_ticks`: the minimum tick count to which the remaining time is floored when added damage advances the countdown of a destroyed part. Default 100, i.e. 5 seconds; 0 means no lower bound.

The first three items decide the length and the advance speed of the countdown, and the last item sets a floor for the advance: no matter how large the added damage is, the wreck keeps at least this much remaining time. If you want battlefield wrecks to stay longer and the visual feedback to be more complete, you can raise the first two items or `subpart_destroy_advance_floor_ticks`; if you want the field cleared faster after combat, you can lower the first two items or raise `subpart_destroy_advance_ticks_per_damage`.

## Common Configuration

Common configuration currently mainly includes:

- `auto_override_official_pack`: whether to automatically repack and override the official content pack on startup or reload.

For ordinary players, keeping it enabled is usually the most trouble-free choice, as it ensures the official content pack always matches the current mod version. Only when you need to manually modify, test, or temporarily replace official content pack contents is it better to turn it off.

## Recommended Adjustment Approach

If you do not know where to start, you can first think in terms of your own use case:

- **Ordinary players**: adjust the client configuration first, focusing on control response, automatic assists, and rendering presentation.
- **Server administrators**: check the server configuration first, especially block destruction and assembly rules.
- **Modpack authors or content pack authors**: besides the server configuration, also pay attention to the official content pack override behavior in the common configuration, so that test content is not reverted automatically.

Overall, client configuration is responsible for "whether you are comfortable playing", server configuration for "whether this world allows playing this way", and common configuration for "how the mod handles its own resource content at startup". Once you understand this, most configuration items are fairly easy to judge whether to adjust.
