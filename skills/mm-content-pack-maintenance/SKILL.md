---
name: mm-content-pack-maintenance
description: Machine-Max 第一方内容包分层、JSON Schema 同步（syncSchemas/checkSchemas）、共享文档同步（syncDocs/checkDocs）、内容包引用校验（checkContent）及随包 Blockbench 插件更新规程。适用于编辑 spark_modules/、修改 schema 或 MoLang/HUD 文档、排查内容包静默失效与更新随包插件。
---

# Machine-Max 内容包维护与校验规程

## 一、常用校验与同步命令

```powershell
.\gradlew --offline syncSchemas          # 生成 schema 副本、技能快照与清单
.\gradlew --offline syncSchemas -PdryRun # 预览 schema 变更
.\gradlew --offline checkSchemas         # 只读校验 schema 副本与技能快照（check 依赖）
.\gradlew --offline syncDocs             # 镜像同步 molang/ 与 hud.md 副本
.\gradlew --offline syncDocs -PdryRun    # 预览共享文档变更
.\gradlew --offline checkDocs            # 只读校验共享文档副本（check 依赖）
.\gradlew --offline checkContent         # 只读校验全部内容包引用、名字键与配方（check 依赖）
```

`processResources` 自动依赖 `syncSchemas` 与 `syncDocs`，`check`（及 CI `build`）自动运行 `checkSchemas`、`checkDocs`、`checkContent`。

## 二、内容包分层（`src/main/resources/spark_modules/`）

目录名统一 `Machine-Max_` 前缀、**不带版本号**（`SparkPackResourceLoader` 按目录名生成 `spark_modules/<目录名>.zip`，改名遗留的旧 zip 由 `MMRetiredPackCleanup` 启动时清理）。包 id 统一 `machine_max:<小写名>`；内容 id 由 `<命名空间>/<文件名>` 决定，与所在包无关，搬动文件不改变内容 id。

| 层 | 目录 | id | 职责 |
| --- | --- | --- | --- |
| L0 | `Machine-Max_Builtin` | `machine_max:builtin` | 引擎基元、子系统/连接器/材质/音效/粒子/HUD、新人货架、题材无关独立件 |
| L1 | `Machine-Max_Soviet_Basic_Kit` | `machine_max:soviet_basic_kit` | 苏系共用型谱：2A42/2A90/2A46M/9M133/PKTM/NSVT、Kontakt-5 与弹种 |
| L1 | `Machine-Max_German_Basic_Kit` | `machine_max:german_basic_kit` | 德系共用型谱：KwK39 50mm、MG34 与弹种 |
| L1 | `Machine-Max_US_Basic_Kit` | `machine_max:us_basic_kit` | 美系共用型谱：M256/M2HB/M240、ARAT II、`abrams` FMOD bank 与弹种 |
| L1 | `Machine-Max_China_Basic_Kit` | `machine_max:china_basic_kit` | 中系共用型谱：59 式 100mm/54 式/59 式机枪与弹种；硬依赖苏系 kit |
| L1 | `Machine-Max_Civilian` | `machine_max:civilian` | 13 款民用载具集合包 |
| L2 | `Machine-Max_2S38`、`_K17`、`_MTLB`、`_Sdkfz234`、`_M1A2_SEP`、`_T90A`、`_Type59` | `machine_max:2s38` 等 | 单车/车族几何、挂点、接线、装配体、蓝图、模板、配方、HUD |
| — | `Machine-Max_Pack_Template` | `machine_max:template` | 作者空骨架 |

依赖链为 `车包 → kit → builtin`；所有包先读完再统一注册，`dependencies` 只决定加载顺序与同 id 覆盖。

## 三、JSON Schema 同步（`syncSchemas`）

**唯一手写源**：`src/main/resources/spark_modules/Machine-Max_Builtin/machine_max/docs/{en_us,zh_cn}/schemas/`。

| 角色 | 路径 | 入库 | 说明 |
| --- | --- | --- | --- |
| 源 | `Machine-Max_Builtin/machine_max/docs/{en_us,zh_cn}/schemas/` | 是 | 手写源 |
| 包内副本 | 其余各包同名路径（模板包 namespace 为 `namespace`） | 仅模板包入库 | 按目录自动发现（`schema-sync.gradle#discoverTargets`），`.gitignore` 忽略非模板包副本 |
| 技能快照 | `skills/blockbench-content-pack/references/schemas/` | 是 | 取 builtin 的 `zh_cn` 全部 `*.json` |
| 清单 | `skills/blockbench-content-pack/bundle-manifest.json` 的 `schemas` 块 | 是 | 清单、字节数、LF 归一化后的 `sha256`（内容无变时不重写 `revision`/`bundled_on`） |

- 改 schema **只改 builtin**，随后执行 `.\gradlew --offline syncSchemas`，提交前核对 `git status` 中的模板包副本、技能快照与清单。
- 只同步 `*.json`，`schemas/` 下的教程 `.md` 按包保留；写盘统一 LF（`.gitattributes` 声明 `text eol=lf`）。

## 四、共享文档同步（`syncDocs`）

**唯一手写源**：`Machine-Max_Builtin/machine_max/docs/<lang>/molang/**/*.md` 与 `docs/<lang>/hud.md`。

- 仅镜像已存在同名目录/文件的目标包；各包独有教程、`Blockbench-MCP.md`、`fmod.md` 不参与同步。
- 副本入库；改共享文档只改 builtin 后运行 `.\gradlew --offline syncDocs` 并一起提交。

## 五、随包 Blockbench 插件同步

`skills/blockbench-content-pack/assets/plugins/machine_max_bb_plugin.js` 与 `syncSchemas` 为独立链路，不随 `syncSchemas` 更新：

1. 插件仓发布新版并构建 `dist/` 后，在 `../Machine-Max_BlockbenchPlugin` 运行 `node scripts/sync-skill-bundle.js --apply`。
2. 核对 `bundle-manifest.json` 的 `plugin` 块及 `SKILL.md` 中的版本与 schema 数量文案一致。
3. 独立提交仅含三文件：`assets/plugins/machine_max_bb_plugin.js`、`bundle-manifest.json`、`SKILL.md`，提交信息：`chore(skill): 随包 Blockbench 插件更新至 <version>`。

## 六、`checkContent` 全部 15 项检查判据

排查 `checkContent` 报错或新增内容包规则时，查阅 [内容包引用检查判据表](references/content-check-rules.md)。
