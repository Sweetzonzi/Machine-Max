# A.3 Frequently Asked Questions

This chapter collects the questions and answers that MachineMax players and content pack authors run into most often. If you still have questions after reading the other chapters of the Wiki, look here first. If the problem remains unsolved, you are welcome to report it through GitHub Issues or another community channel.

***

## General Questions

### What Versions Can MachineMax Be Played On?

MachineMax currently supports Minecraft **1.21.1**, requires **NeoForge** 21.1.219 or later, and **Java 21** or higher. The mod does not provide support for Fabric, Quilt, or older Forge versions. For detailed installation steps, see [1.2 Installation and Configuration](../1-快速上手/1.2-安装与配置.md).

### What Prerequisite Mods Does MachineMax Need?

Just put MachineMax and **Kotlin for Forge 5.10.0 or later** into the `mods` folder. MachineMax 1.3.0-beta.1 bundles Spark-Core, BallisticsFramework, and ApricityUI.

### Is MachineMax Compatible with Create?

MachineMax vehicles can collide physically with Create's **contraptions**. In addition, MachineMax is compatible with the **Accelerated Rendering** rendering acceleration mod—when many vehicles are on screen at the same time, installing this mod is recommended to improve frame rate. For a more detailed compatibility description, see [A.2 Create Compatibility](A.2-Create兼容性.md).

### Will Aeronautics Be Supported in the Future?

**There is no clear plan in the short term, but there is room to "possibly try" in the future once there is capacity.**

For players, you can first understand the current conclusion as: **do not treat Aeronautics compatibility as a planned near-term feature for now**. The reason is not just that "it has not been done yet", but that the physics solutions the two sides rely on at the bottom are themselves very different.

Currently, Aeronautics-related gameplay is built on the physics capabilities provided by **Sable**; and Sable is essentially a physics foundation library wrapped for the Java mod environment, using **Rapier** underneath, which is a physics engine based on Rust. The JNI bridge that Sable has already implemented at this stage mainly covers the part of the functionality that Aeronautics itself needs.

The problem this brings is: these features are already enough for Aeronautics, but not enough for MachineMax. Some of the advanced capabilities that MachineMax currently relies on, for example:

- finer-grained **contact-point-level collision handling**
- more flexible **6-DOF custom joints**
- more low-level physics constraint capabilities for complex vehicle structures

These are exactly the parts that MachineMax relies on relatively heavily and that Sable is not yet able to provide completely. In other words, even if compatibility were to be built in the future, it would not be completed by simply writing an adaptation layer, but would be closer to the level of work of "whether to reorganize the underlying physics framework".

Judging from the current situation, if effort is indeed put into this area in the future, the more realistic direction may be not to patch a temporary compatibility layer onto the existing architecture, but to **try adjusting SparkCore and evaluate bottom-up whether to migrate to a Sable-based physics solution**. However, this is still only a **possible long-term exploration direction**, and does not mean it has entered the development schedule.

Therefore, the more prudent conclusion at this stage is:

- **no commitment to supporting Aeronautics in the near term**
- **technically not entirely impossible**
- **the real difficulty is whether the underlying physics capabilities are sufficient, not simply a lack of integration code**

If Sable later provides more complete support for advanced features, or if MachineMax makes a larger-scale adjustment to its physics-layer architecture, then the relevant compatibility will have more realistic room to move forward.

### Can MachineMax Be Installed on a Server?

Yes. MachineMax supports running on a dedicated server, and the physics engine runs independently in its own physics thread for each world. Server administrators should pay particular attention to the block destruction switch in the server configuration—on building-focused servers, it is recommended to disable `should_destroy_blocks` to avoid vehicles accidentally damaging buildings. For more configuration details, see [A.1 Mod Configuration](A.1-模组配置.md).

***

## Driving and Controls

### Why Does My Car Drive So Bumpily?

MachineMax's driving is based on real-time physics simulation, not on binding a fixed speed. The bumpiness may have the following causes:

- **Uneven terrain**: Minecraft's block terrain naturally has jagged edges. The mod's built-in terrain smoothing system (LocalHeightField) dynamically generates a smooth height field from the surrounding terrain while driving, but extremely rugged terrain (such as natural mountains and deep valleys) may still produce bumpiness—this is the normal behavior of the physics simulation.
- **Suspension configuration**: if your content pack customizes a vehicle, check the suspension's spring stiffness and damping parameters. A suspension that is too stiff causes high-frequency bumpiness, while one that is too soft may become unstable on some terrain.
- **Vehicle speed too high**: high-speed driving amplifies the tiny undulations of the terrain. You can try lowering the speed or using larger tires.

For detailed mechanics, see [5.6 Terrain Smoothing and Climbing Assistance](../5-物理与战斗机制/5.6-地形平滑与攀爬辅助.md).

### The Car Always Feels Too Sensitive/Too Sluggish, What Should I Do?

The client configuration provides several control adjustment items:

| Symptom | Suggested Adjustment |
| --- | --- |
| Throttle response too fast/slow | `ground_vehicle.full_power_time` (raise for smoother, lower for more responsive) |
| Steering too sensitive | `ground_vehicle.full_steering_time` (raise the value) |
| Steering too sluggish | `ground_vehicle.full_steering_time` (lower the value) |
| Loss of control in high-speed turns | enable `ground_vehicle.speed_turning_limit` |
| Unused to manual gear shifting | enable `ground_vehicle.auto_switch_gear` |
| Rolling backward when starting | enable `ground_vehicle.auto_handbrake` |

If you use a controller or want a casual driving experience, you can also enable `drift_assist` (drift assist) and `pose_preference` (camera follows the vehicle body). For all configuration items, see [A.1 Mod Configuration](A.1-模组配置.md).

### How Do I Detach a Part I Assembled Wrong?

Hold a **Crowbar**, aim at the part you need to detach, and right-click to remove it safely. If you only want to break the connection between two parts without detaching the whole part, aim at the connector and right-click while sneaking. The Crowbar has 1000 durability points; when detaching and attaching in bulk, remember to replace it in time.

### What Should I Do If the Windows on My Vehicle Display Abnormally?

If glass or translucent parts show rendering order errors, abnormal model occlusion, and so on, you can try enabling `render_force_translucent_parts` (force translucent rendering) in the client configuration. This option is off by default, because enabling it may cause performance fluctuation in some environments. For more information, see [A.1 Mod Configuration](A.1-模组配置.md).

***

## Survival Mode and Crafting

### How Do I Get Vehicles in Survival Mode?

In survival mode, you need to complete the corresponding research project in the **Research Table** to unlock the vehicle's crafting recipe, then transcribe a Part Fabricating Blueprint, place it in the world, and then use the **Welding Torch** to gradually finish the assembly by consuming materials from your inventory. Once fully assembled, you can drive it normally. For the detailed flow, see [1.4 Getting Started in Survival](../1-快速上手/1.4-生存模式起步.md).

### What Is the Difference Between a Part Fabricating Blueprint and an Assembly?

| Aspect | Part Fabricating Blueprint | Assembly |
| --- | --- | --- |
| How to obtain | Transcribe it after completing the research at the Research Table | Take it directly from the creative inventory; in survival mode, encapsulate an existing vehicle with Ender GK Resin |
| State after placement | Assembly progress is 0, and you need the Welding Torch to feed in materials and assemble step by step | Fully assembled state, usable as soon as it is placed |
| Main use | Building vehicles step by step in survival mode | Storing, carrying, and quickly deploying complete vehicles |

### How Do I Use the Welding Torch? Why Isn't the Assembly Progress Moving?

Hold the Welding Torch, aim at the part you need to assemble, and **hold right-click**; the Welding Torch automatically consumes the corresponding materials from your inventory to advance the assembly progress. The assembly speed depends on the Welding Torch's efficiency and whether materials are sufficient. Note the following:

- The Welding Torch only consumes materials that match the part's recipe—if there are no corresponding materials in the inventory, the assembly does not advance.
- When the recipe's `manual` is `false`, the assembly material is the part's own finished item: without that finished part in the inventory, the assembly does not advance.
- Assembly of some parts requires several materials, none of which can be missing.
- The Welding Torch also repairs damaged subparts, subsystems, and connectors on that part.
- Using the Welding Torch while sneaking dismantles in reverse and returns the materials.

The Welding Torch has 6000 durability points; when working for a long time, keeping a spare Welding Torch on hand is the prudent approach.

### How Do I Take a Finished Vehicle With Me?

Hold **Ender GK Resin**, aim at any part on the vehicle, and right-click to encapsulate the whole vehicle into an assembly, and the vehicle is removed from the world. Afterward, you can hold the assembly and right-click the ground to place it out again when needed. In addition, you can use an Empty Vehicle Blueprint to make a blueprint backup of the vehicle.

***

## Physics and Performance

### Will Having Many Vehicles on the Field at Once Cause Lag?

MachineMax's physics engine runs independently of Minecraft's main game loop in a dedicated thread, and each world has its own physics thread, so multiple CPU cores can be used for parallel computation. On a device with a multi-core processor, having several vehicles on the field at the same time will usually not cause a severe frame rate drop. If you do run into performance problems, you can try:

- installing the **Accelerated Rendering** mod to get better rendering pipeline acceleration.
- reducing the number of vehicles on screen appropriately.
- checking whether other mods conflict with the physics thread.

### My Vehicle Damaged Blocks, How Do I Turn This Feature Off?

Set `should_destroy_blocks` to `false` in the server configuration to turn off the behavior of vehicles destroying blocks on collision. This setting is controlled on the server side and also takes effect in singleplayer saves. Building-focused servers usually recommend turning it off to protect buildings.

### After My Car Is Wrecked, the Parts Disappear Very Fast—Can That Be Extended?

Yes. Adjust the following four items in the server configuration:

- `subpart_destroy_ticks_per_durability`: the countdown ticks corresponding to each point of maximum durability; raising it extends the wreck's retention time.
- `subpart_destroy_min_ticks`: the shortest retention time; raising it ensures that even very fragile parts stay a while longer.
- `subpart_destroy_advance_ticks_per_damage`: the countdown advance speed while taking continuous hits; lowering it keeps the wreck from disappearing so fast while it keeps being hit.
- `subpart_destroy_advance_floor_ticks`: the lower bound that added damage can advance the countdown to; raising it lets the wreck stay at least this long even under continuous hits.

For a detailed description, see [A.1 Mod Configuration](A.1-模组配置.md).

***

## Future Plans

### What Stage Is the Mod Currently At?

MachineMax is currently in an **early development stage** (you can understand it as the Alpha stage), and currently covers mainly the assembly, driving, and physics simulation of **wheeled civilian vehicles**. The mod's core architecture—including the data-driven content pack system, the real-time physics engine based on Bullet Physics, the modular subsystem mechanism, and the armor and damage system—has already been established and completed, but the vehicle types and functional dimensions are still being continuously expanded.

### When Is the Weapon System Coming?

The weapon system is **partially implemented**. As of the current version (v1.0.3-beta.6), the following weapon-related subsystems are available:

- **Weapon controller (`weapon_controller`)**: responsible for receiving target coordinates and fire commands, and coordinating command passing between the turret drives and the launchers.
- **Launcher (`launcher`)**: represents many kinds of projectile launching devices such as breeches, missile pylons, and rocket tubes, spawning projectiles from ammunition in a data-driven way.
- **Automatic loader (`ammo_loader`)**: a mechanical loading mechanism that answers "how long this delivery takes (`reload_time`), and whether several tubes can be fed at the same time (`can_supply_multiple`)".
- **Regenerating ammo rack (`regen_ammo_rack`)**: produces ammunition as a numeric inventory according to `regen_per_minute`, delivers it to the launcher by the portion, and can optionally pay the energy for each round from the power grid.
- **Item ammo rack (`ammo_rack`)**: a stock in the form of an item container; the round-trip mapping between items and ammunition contents is not yet complete, so it currently does not take part in ammunition routing, and first-party content has no instance of it.

The projectile system has become fully data-driven—trajectory parameters, penetration models, tracer rendering, and hit handling can all be defined through JSON configuration files, and the ballistic API provided by BallisticsFramework completes the whole settlement flow of shooting, hitting, damage, and penetration. At present, the weapons used in the official content packs are still mainly light armaments (such as vehicle-mounted machine guns and autocannons); complex weapon types such as heavy artillery and guided weapons will be gradually expanded on the existing framework in later versions.

### Are There Plans for Tracked Vehicles? When Can Tanks Be Played?

**Tracked vehicles (tanks, armored vehicles, and so on)** are one of the directions explicitly included in the plan. This involves a major expansion of the propulsion system—current vehicle movement is based on wheeled physics (Bullet's raycast vehicle), while tracks need a completely different driving and ground interaction model. The development team needs to solve a series of engineering problems such as the rigid body motion of track segments, ground adhesion distribution, and friction modeling between track rubber/metal materials and various terrains, so the development cycle of the track system will be longer than that of wheeled vehicles.

When the track system is implemented, the existing part assembly framework, subsystem system, and damage system can all be reused directly on tracked vehicles. In other words, all the vehicle building knowledge you learn now can be seamlessly migrated to the assembly of tracked vehicles in the future.

### Are There Plans for Aircraft? What About Helicopters and Fixed-Wing Planes?

**Yes**. Aircraft are an important direction in MachineMax's long-term plan, including **fixed-wing planes** and **rotorcraft (helicopters)**. The client configuration already reserves `plane`-related options (`full_pitch_time`, `full_yaw_time`, `full_roll_time`, and so on), which indicates that the flight control system has entered the structural design stage.

Fixed-wing aircraft need to handle physical models such as the aerodynamics of lifting surfaces (wings), moment control of flaps/ailerons/rudders, and stall boundaries, while rotorcraft need mechanisms such as rotor speed-lift mapping, torque balance (tail rotor/coaxial counter-rotation), and autorotation landing. Both rely on the fluid dynamics and aerodynamics framework described in Section 5.2 for expansion. Like weapons and tracked vehicles, the aerodynamics system is already being gradually built at the bottom layer, and the specific implementation time of flying vehicles has to wait for later version updates.

### Will There Be Surface Ships?

Surface ships are also within the scope of the plan. The client configuration already reserves the `ship` group (the ship's `full_steering_time`, and so on), which shows that the operating framework for ship vehicles has already been preliminarily planned. The core technical challenge of surface ships lies in buoyancy and fluid dynamics—the vehicle needs to compute buoyancy from the displaced volume, the relative position of the water surface and the hull needs to be solved in real time, and wave-making resistance and water current effects also have to be handled. Similar physics challenges apply equally to underwater vehicles such as submarines.

### Will There Be Humanoid Mechs or Multi-Legged Walking Vehicles?

The mod's initial vision mentioned **humanoid or multi-legged mechs** as one of the possible directions. However, this kind of vehicle is the most difficult technically—gait planning for multi-legged walking, independent physical interaction between the feet and the ground, and real-time adjustment of the center of gravity are all hard engineering challenges. Therefore, mechs/walking vehicles belong to the **long-term vision**, and substantive work will only start after wheeled, tracked, aircraft, and surface vehicles.

### Will More Minecraft Versions Be Supported in the Future?

The current development focus is completing the core features under the 1.21.1 version. Whether to adapt to future Minecraft versions (such as 1.22 and above) depends on the pace at which the NeoForge platform itself follows versions and on the development team's resource allocation. Once the core systems are stable, adapting to later versions can be considered. But **there is a very high probability that it will not return to Forge 1.20.x or earlier versions**, because the mod depends deeply on API features provided by NeoForge 1.21+.

<br />

***

## Content Pack Authoring

### I Don't Know How to Program—Can I Make Content Packs?

**Yes**. MachineMax is fully **data-driven**—all parts, subsystems, materials, recipes, and vehicle structures are defined through JSON configuration files, and you do not need to write any Java or Kotlin code. If you can edit text files and understand the JSON format, you can make content packs. It is recommended to start by reading [6.1 Content Pack Overview](../6-内容包制作教程/6.1-内容包总览.md), then learn the concrete syntax by referring to the file structure of the official content packs.

### I Put the Content Pack into spark\_modules, Why Is Nothing Different in the Game?

Please troubleshoot in the following order:

1. **Whether the directory structure is correct**: confirm that the content pack root directory contains `meta.json`, and that module files are located under the `namespace/module_name/` path.
2. **Whether meta.json's id is unique**: if the same id is used by multiple packs, a conflict occurs.
3. **Whether hard dependencies are declared**: if your pack depends on `machine_max:base` but is not correctly declared as a `hard` dependency, registration may fail because of load order issues.
4. **Whether a reload was performed**: after modifying content pack files, you can run the `/spark package reload` command in game to reload content packs, with no need to restart the game.
5. **Whether there are JSON syntax errors**: use a JSON validation tool to check whether your configuration files have syntax problems such as mismatched brackets and missing commas.

### What Format Do Part Models Use? Can I Make Them in Blockbench?

MachineMax uses the Bedrock Edition geometry model format (`minecraft:geometry`), a JSON-based model description that can be fully authored and exported in **Blockbench**. Just choose the "Bedrock Model" project type. Skeletal animation also uses the Bedrock Edition format, while animation controllers use the Bedrock Edition animation state machine format. For details, see [6.2 Models and Animation](../6-内容包制作教程/6.2-模型与动画.md).

### Can I Share My Content Pack With Others?

Yes. Pack your content pack folder into a `.zip` file (keeping the internal directory structure unchanged) and put it under `spark_modules/`, and the mod will load it. To share it, just send the .zip file to others; they put it in the same location and start the game. You can also record author information and a version number in `meta.json`, so that others can easily understand the pack's origin and compatibility.

***

## Troubleshooting

### The Game Crashes on Startup and the Error Is Related to SparkCore or the Physics Thread

Common causes:

- **Java version mismatch**: MachineMax needs Java 21 or higher. If your launcher uses Java 17 or an older version, switch to Java 21+.
- **Prerequisite mod version mismatch**: confirm that the Kotlin for Forge version is ≥ 5.10.0. If the modpack installs Spark-Core separately, check whether the version actually loaded in the startup log is ≥ 1.0.1050.
- **Mod conflict**: some mods that modify physics or the rendering pipeline may conflict with this mod's physics thread. Try starting with only the necessary mods loaded to locate the source of the conflict.

### The Vehicle Does Not Move or Moves Abnormally After Placement

- Check whether the vehicle is in an **assembly incomplete** state. Aim the Welding Torch at a part to view the assembly progress—if the progress is not 100%, vehicle functions will be limited or may not work at all.
- Check whether subsystems such as the engine, gearbox, and wheels are fully mounted. If a link in the drivetrain is missing (for example, connecting the engine and the wheels without a gearbox), the vehicle cannot obtain driving force.
- Check whether the vehicle's engine has fuel/energy. Fuel engines need a fuel tank, and electric motors need battery power.

### Connected Parts Suddenly Break Off

The connections between parts are maintained by connectors. When a connector takes impacts (collisions, explosions, and so on), it gradually loses structural integrity, and when the impulse exceeds the remaining integrity it breaks off directly. If you find that parts frequently fall off unexpectedly, check:

- whether damage events such as collisions or attacks occurred.
- in the content pack, whether the connector's `impact_reduction` and `impact_multiplier` are set too fragile.
- whether the load-bearing part of the basic structure has insufficient durability—if the load-bearing part's own durability has been emptied, the connectors on it will also fail faster.

### Rendering Problems: Parts Not Showing, Flickering, or Wrong Colors

- Make sure the model JSON format is correct and the texture paths match.
- Try adjusting the `render_force_translucent_parts` switch in the client configuration.
- If you use shader mods (such as Iris/Oculus), some shaders may be incompatible with MachineMax's custom rendering pipeline; try turning shaders off to troubleshoot.
- Confirm that the graphics card driver is up to date.

***

> If your question is not answered in this chapter, you are welcome to submit it through MachineMax's GitHub Issues or another community channel. Before submitting, it is recommended to search whether a similar question has already been discussed—this helps the development team locate and solve your problem faster.
