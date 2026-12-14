# MachineMax

A NeoForge-based Minecraft vehicle mod featuring component-based assembly, physics-driven locomotion, and subsystem control for vehicle construction and driving.

![Minecraft](https://img.shields.io/badge/Minecraft-1.21.1-green)
![NeoForge](https://img.shields.io/badge/NeoForge-21.1.219-blue)
![Java](https://img.shields.io/badge/Java-21-orange)
![License](https://img.shields.io/badge/License-GPLv3-blue)
![License](https://img.shields.io/badge/Resources-CC%20BY--NC%204.0-lightgrey)
[![Wiki](https://img.shields.io/badge/Wiki-GitHub%20Pages-blue?logo=github)](https://sweetzonzi.github.io/Machine-Max/)
[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/Sweetzonzi/Machine-Max)

[中文版](README.md)

***

> Full documentation is available on the [MachineMax Wiki](https://sweetzonzi.github.io/Machine-Max/), including a quick-start guide, system deep-dives, and content pack creation tutorials.

---

## Overview

MachineMax vehicles are assembled from individual parts — hulls, chassis, turrets, cockpits, wheels, and more — connected through attachment points to form a complete vehicle structure. Engines, gearboxes, weapons, and other functions come from subsystems mounted inside parts and assembled along with them; there is no standalone engine part to place. Parts not only form physical connections but also transmit signals and mechanical energy. The mod uses real-time physics simulation to drive vehicle movement and implements a local height-field smoothing algorithm for Minecraft's block terrain, providing a relatively smooth driving experience on uneven ground.

All part and subsystem definitions are data-driven via JSON configuration files, supporting extension through Content Packs for new parts, subsystems, materials, and recipes — no Java coding required.

---

## Features

- **Component-based assembly**: Parts connect through attachment points, supporting simple connections and advanced joint connections (rotational axes, sliding axes)
- **Real-time physics simulation**: Physics engine independent of Minecraft's main loop, supporting multi-threaded parallel computation
- **Terrain-adaptive smoothing**: LocalHeightField smooths block terrain into a continuous surface, distinguishing hard/soft materials
- **Modular subsystems**: Subsystems for power, drivetrain, locomotion, functional, and weapon categories, working together through signal and energy networks
- **Data-driven & Content Packs**: JSON configuration extension mechanism based on Spark-Core, supporting complete content definitions for parts, subsystems, materials, recipes, and models
- **Blueprint & Assembly system**: Save vehicle structures, batch manufacturing, survival mode technology research
- **Painting system**: Support for custom color schemes

---

## Quick Navigation

| Goal | Reference |
|------|-----------|
| Quickly build a vehicle | [Creative Mode Vehicle Building](docs/wiki/1-%E5%BF%AB%E9%80%9F%E4%B8%8A%E6%89%8B/1.3-%E5%88%9B%E9%80%A0%E6%A8%A1%E5%BC%8F%E9%80%A0%E8%BD%A6.md) |
| Start in survival mode | [Survival Mode Getting Started](docs/wiki/1-%E5%BF%AB%E9%80%9F%E4%B8%8A%E6%89%8B/1.4-%E7%94%9F%E5%AD%98%E6%A8%A1%E5%BC%8F%E8%B5%B7%E6%AD%A5.md) |
| All tools and items | [Core Items Overview](docs/wiki/2-%E7%8E%A9%E6%B3%95%E4%B8%8E%E7%89%A9%E5%93%81/2.1-%E6%A0%B8%E5%BF%83%E7%89%A9%E5%93%81%E4%B8%80%E8%A7%88.md) |
| Official vehicles | [Official Content Pack Vehicles](docs/wiki/1-%E5%BF%AB%E9%80%9F%E4%B8%8A%E6%89%8B/1.5-%E5%AE%98%E6%96%B9%E5%86%85%E5%AE%B9%E5%8C%85%E8%BD%BD%E5%85%B7%E4%B8%80%E8%A7%88.md) |
| Vehicle architecture | [Vehicle Concepts & Hierarchy](docs/wiki/3-%E8%BD%BD%E5%85%B7%E7%B3%BB%E7%BB%9F%E5%AE%8C%E5%85%A8%E6%8C%87%E5%8D%97/3.1-%E8%BD%BD%E5%85%B7%E6%A6%82%E5%BF%B5%E4%B8%8E%E5%B1%82%E7%BA%A7.md) |
| Subsystem reference | [Subsystem Overview](docs/wiki/4-%E5%AD%90%E7%B3%BB%E7%BB%9F%E8%AF%A6%E8%A7%A3/4.1-%E5%AD%90%E7%B3%BB%E7%BB%9F%E6%A6%82%E8%BF%B0.md) |
| Physics & combat | [Friction & Grip](docs/wiki/5-%E7%89%A9%E7%90%86%E4%B8%8E%E6%88%98%E6%96%97%E6%9C%BA%E5%88%B6/5.1-%E6%91%A9%E6%93%A6%E4%B8%8E%E6%8A%93%E5%9C%B0%E5%8A%9B.md) |
| Create your own content pack | [Content Pack Tutorial](docs/wiki/6-%E5%86%85%E5%AE%B9%E5%8C%85%E5%88%B6%E4%BD%9C%E6%95%99%E7%A8%8B/6.1-%E5%86%85%E5%AE%B9%E5%8C%85%E6%80%BB%E8%A7%88.md) |

---

## Wiki Chapter Structure

- **Chapter 1: Getting Started** — Gameplay basics, installation, creative-mode building, and the survival progression
- **Chapter 2: Items and Common Tasks** — Core items, utility blocks, and common operation entries
- **Chapter 3: Vehicle Systems** — Vehicle structure, assembly, repair, retrofitting, blueprints, and storage
- **Chapter 4: Subsystems** — Power, drivetrain, locomotion, control, signal, energy, and weapon systems
- **Chapter 5: Physics and Combat** — Physics, armor, projectiles, damage, and collisions
- **Chapter 6: Content Pack Guide** — Configuration and authoring reference for content pack authors
- **Appendix** — Mod configuration, Create mod compatibility, and FAQ

---

## LLM Reference

- [Agent Guide (AGENTS.md)](AGENTS.md) — Code structure, build and run commands, content pack conventions, documentation editing rules

---

## Code Structure

Java source code is located at `src/main/java/io/github/sweetzonzi/machine_max`; registries, resource modules, commands, and data generation are written in Kotlin under `src/main/kotlin/io/github/sweetzonzi/machine_max`. The Java side is organized into the following layers:

| Package | Responsibility |
|---------|---------------|
| `common/` | Server & shared logic: vehicle core (`common/mech/`), blocks, items, entities, menus, recipes |
| `client/` | Client rendering, input, GUI, HUD |
| `network/` | Payload & network synchronization handling |
| `mixin/`, `mixin_interface/`, `mixin_native/` | Injection hooks into vanilla behavior and this project's own classes |
| `compat/` | Create and TaCZ compatibility layers |
| `datagen/` | Data generation: language providers and generation entry points |
| `external/` | Bridges to external resources such as Spark-Core resource loading |
| `util/` | Math, controllers, terrain, and general utilities |

```mermaid
flowchart TB
    A[MachineMax.java] --> B[common]
    A --> C[client]
    A --> D[network]
    A --> E[mixin]
    A --> F[util]

    B --> B1[mech]
    B --> B2[item block entity recipe]
    C --> C1[render gui input]
    D --> D1[payload handlers]
```

### `common/mech` Core Domain

`common/mech` is the project's core domain, managing vehicle topology, physics objects, subsystems, signal systems, energy networks, and connector mechanisms.

Key entry points and core classes:

| Class | Description |
|-------|-------------|
| `VehicleCore` | Aggregate root for a single vehicle, managing the part network, lifecycle, mass/position state, structural changes (connect/disconnect) |
| `AbstractPart` / `RegularPart` | Smallest assembly unit, holding multiple SubParts, attachment points, and subsystems |
| `SubPart` | Entity unit participating in physics, collision, animation, and interaction |
| `SubsystemController` | Unified management of tick and lifecycle for all subsystems within a vehicle |
| `subsystem/*` | Power, control, seat, storage, drivetrain, weapon, and other functional subsystem implementations |
| `connector/*` | Part-to-part connections, joints, installation checks, and connection state synchronization |
| `signal/*` | Signal channel model between subsystems and attachment points |
| `attr/*` | Resource-driven attribute models (part, connector, subsystem static/dynamic properties) |
| `projectile/*` | Data-driven projectile system |

Architecture diagram:

```mermaid
flowchart LR
    VC[VehicleCore]
    SC[SubsystemController]
    P[AbstractPart / RegularPart]
    SP[SubPart]
    SUB[AbstractSubsystem and impls]
    CON[AbstractConnector and impls]
    SIG[SignalChannel and SignalPort]
    ATTR[attr/*]

    VC -->|partMap partNet| P
    VC --> SC
    P -->|contains| SP
    SP -->|contains| SUB
    SP -->|contains| CON
    SUB <--> SIG
    CON <--> SIG
    ATTR --> P
    ATTR --> SP
    ATTR --> SUB
    ATTR --> CON
```

#### Sub-package Guide (`common/mech/`)

- `vehicle/` — Vehicle aggregate root, sub-parts, collision effects, hitboxes, and interaction boxes; configurable attributes, connectors, persisted data, and events live in `vehicle/attr/`, `vehicle/connector/`, `vehicle/data/`, `vehicle/event/`, and `vehicle/interact/`
- `part/` — Part base classes and part type definitions
- `subsystem/` — Various functional subsystem implementations
- `signal/` — Signal send/receive and channels
- `energy/` — Power grid and mechanical energy ports
- `control/` — Control bindings, control groups, and GUI actions
- `projectile/` — Projectile system
- `molang/` — Animation/expression binding bridge

---

## Dependencies

- [Spark-Core](https://github.com/SolarMoonQAQ/Spark-Core) — Bullet physics wrapper, entity registration framework, and content pack loading
- [BallisticsFramework](https://github.com/Sweetzonzi/BallisticsFramework) — Terminal and external ballistics computation API
- [ApricityUI](https://github.com/Sweetzonzi/AUI) — Web UI framework for vehicle control panels, embedded in the mod jar
- [Libbulletjme](https://github.com/stephengold/Libbulletjme) — The Bullet physics engine that Spark-Core embeds

---

## License

- Mod code is licensed under **GNU General Public License v3 (GPLv3)** — see [LICENSE](LICENSE)
- Documentation and art assets are licensed under **CC BY-NC 4.0** (Attribution-NonCommercial)
