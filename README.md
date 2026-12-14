# MachineMax

一个基于 NeoForge 的 Minecraft 载具模组，提供部件化组装、物理驱动与子系统控制的车辆构建与驾驶体验。

![Minecraft](https://img.shields.io/badge/Minecraft-1.21.1-green)
![NeoForge](https://img.shields.io/badge/NeoForge-21.1.219-blue)
![Java](https://img.shields.io/badge/Java-21-orange)
![License](https://img.shields.io/badge/License-GPLv3-blue)
![License](https://img.shields.io/badge/Resources-CC%20BY--NC%204.0-lightgrey)
[![Wiki](https://img.shields.io/badge/Wiki-GitHub%20Pages-blue?logo=github)](https://sweetzonzi.github.io/Machine-Max/)
[![Ask DeepWiki](https://deepwiki.com/badge.svg)](https://deepwiki.com/Sweetzonzi/Machine-Max)

[English](README.en.md)

***

> 完整文档请参阅 [MachineMax Wiki](https://sweetzonzi.github.io/Machine-Max/)，内含新手指南、系统详解与内容包制作教程。

---

## 概述

MachineMax 的载具由独立的零件拼接而成——车体、底盘、炮塔、座舱、车轮等零件通过连接点组合，形成完整的车辆结构。发动机、变速箱、武器等功能由装在零件内部的子系统承担，随零件一起装配，不存在需要单独放置的动力零部件。零件之间不仅形成物理连接，还能传递信号和机械能。模组基于实时物理模拟驱动载具行驶，并针对 Minecraft 方块地形实现了局部高度场平滑算法，使载具在不平整的地形上获得相对平稳的行驶体验。

所有零件和子系统的定义均以数据驱动方式通过 JSON 配置文件实现，支持通过内容包（Content Pack）扩展新的零件、子系统、材料和配方，无需编写 Java 代码。

---

## 功能特性

- **部件化组装**：零件通过连接点拼接，支持简单连接与高级关节连接（旋转轴、滑动轴）
- **实时物理模拟**：独立于 Minecraft 主循环的物理引擎，支持多线程并行计算
- **地形自适应平滑**：局部高度场（LocalHeightField）将方块地形平滑为连续表面，区分硬质/软质材质
- **模块化子系统**：动力、传动、行驶、功能与武器等类别的子系统通过信号与能量网络协同工作
- **数据驱动与内容包**：基于 Spark-Core 的 JSON 配置扩展机制，支持零件、子系统、材料、配方、模型等完整内容定义
- **蓝图与装配体系统**：保存载具结构、批量制造、生存模式科技研发
- **涂装系统**：支持自定义颜色方案

---

## 快速导航

| 目的 | 参考章节 |
|------|----------|
| 快速搭建一辆载具 | [创造模式造车](docs/wiki/1-快速上手/1.3-创造模式造车.md) |
| 从生存模式开始 | [生存模式起步](docs/wiki/1-快速上手/1.4-生存模式起步.md) |
| 了解所有工具物品 | [核心物品一览](docs/wiki/2-玩法与物品/2.1-核心物品一览.md) |
| 查看官方提供的载具 | [官方内容包载具一览](docs/wiki/1-快速上手/1.5-官方内容包载具一览.md) |
| 理解载具的构成层级 | [载具概念与层级](docs/wiki/3-载具系统完全指南/3.1-载具概念与层级.md) |
| 了解各类子系统 | [子系统详解](docs/wiki/4-子系统详解/4.1-子系统概述.md) |
| 物理与战斗机制 | [摩擦与抓地力](docs/wiki/5-物理与战斗机制/5.1-摩擦与抓地力.md) |
| 制作自己的内容包 | [内容包制作教程](docs/wiki/6-内容包制作教程/6.1-内容包总览.md) |

---

## Wiki 章节结构

- **第一章：快速上手** — 了解玩法、安装模组、创造模式造车与生存流程
- **第二章：物品与常用功能** — 核心物品、功能方块与常见操作入口
- **第三章：载具系统指南** — 载具结构、拼装、维修、改装、蓝图与收纳
- **第四章：子系统详解** — 动力、传动、行驶、控制、信号、能量与武器系统
- **第五章：机制详解** — 物理、装甲、投射物、伤害与碰撞机制
- **第六章：内容包教程** — 面向内容包作者的配置与制作参考
- **附录** — 模组配置、Create 模组兼容性与常见问题

---

## LLM 参考

- [智能体指南（AGENTS.md）](AGENTS.md) — 代码结构、构建与运行命令、内容包约定、文档编辑规范

---

## 代码结构

Java 主代码位于 `src/main/java/io/github/sweetzonzi/machine_max`，注册表、资源模块、命令与数据生成用 Kotlin 写在 `src/main/kotlin/io/github/sweetzonzi/machine_max`。Java 侧按职责分为以下层级：

| 包 | 职责 |
|----|------|
| `common/` | 服务端与通用逻辑：载具核心（`common/mech/`）、方块、物品、实体、菜单、配方 |
| `client/` | 客户端渲染、输入、GUI、HUD |
| `network/` | Payload 与网络同步处理 |
| `mixin/`、`mixin_interface/`、`mixin_native/` | 对原版行为与本项目类的注入扩展 |
| `compat/` | Create 与 TaCZ 兼容层 |
| `datagen/` | 数据生成：语言表生成器与生成入口 |
| `external/` | Spark-Core 资源加载等外部桥接 |
| `util/` | 数学、控制器、地形与通用工具 |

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

### `common/mech` 核心域

`common/mech` 是项目的核心域，负责载具拓扑管理、物理对象、子系统、信号系统、能量网络与连接器机制。

关键入口与核心类：

| 类 | 说明 |
|----|------|
| `VehicleCore` | 单个载具的聚合根，维护部件网络、生命周期、质量/位置状态、结构变化（连接/拆分） |
| `AbstractPart` / `RegularPart` | 组装的最小单元，持有多个 SubPart、连接点与子系统 |
| `SubPart` | 参与物理、碰撞、动画、交互的实体单元 |
| `SubsystemController` | 统一管理载具内全部子系统的 tick 与生命周期 |
| `subsystem/*` | 动力、控制、座位、存储、传动、武器等功能子系统实现 |
| `connector/*` | 部件之间连接、关节、安装判定与连接状态同步 |
| `signal/*` | 子系统与连接点间的信号通道模型 |
| `attr/*` | 由资源定义驱动的属性模型（部件、连接器、子系统静态/动态属性） |
| `projectile/*` | 数据驱动的投射物系统 |

架构关系：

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

#### 子包导览（`common/mech/`）

- `vehicle/` — 载具聚合根、子零件、碰撞效果、命中框与交互框；配置化属性、连接器、持久化数据与事件在 `vehicle/attr/`、`vehicle/connector/`、`vehicle/data/`、`vehicle/event/`、`vehicle/interact/`
- `part/` — 零件基类与零件类型定义
- `subsystem/` — 各种功能子系统实现
- `signal/` — 信号发送/接收与信道
- `energy/` — 电力总线与机械能端口
- `control/` — 控制绑定、控制组与 GUI 动作
- `projectile/` — 投射物系统
- `molang/` — 与动画/表达式绑定相关桥接

---

## 依赖项目

- [Spark-Core](https://github.com/SolarMoonQAQ/Spark-Core) — Bullet 物理引擎封装、实体注册框架与内容包加载
- [BallisticsFramework](https://github.com/Sweetzonzi/BallisticsFramework) — 终端与外部弹道计算 API
- [ApricityUI](https://github.com/Sweetzonzi/AUI) — 载具控制面板 Web UI 框架，内嵌在模组 jar 中
- [Libbulletjme](https://github.com/stephengold/Libbulletjme) — Spark-Core 内嵌的 Bullet 物理引擎本体

---

## License

- 模组代码采用 **GNU General Public License v3 (GPLv3)** — 详见 [LICENSE](LICENSE)
- 文档与美术资源采用 **CC BY-NC 4.0**（署名-非商业）
