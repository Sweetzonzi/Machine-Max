# `autojs` 技能的来源

本目录的 [`SKILL.md`](SKILL.md) **不是本项目撰写的**，它是 AutoJS 模组发布 jar 里自带的文档，原样入库，
供 agent 在使用 AutoJS MCP 端点之前直接读，不必每次从 jar 里解压。`skills/` 下其余四个技能的来源是本仓库自身。

| 项 | 值 |
| --- | --- |
| 制品 | `com.sighs.autojs:AutoJS-neoforge-1.21.1` |
| 版本 | `1.0.1`（与本仓库 `gradle.properties` 的 `autojs_version` 一致） |
| jar 内路径 | `SKILL.md`（jar 根目录，与 `kubejs.plugins.txt`、`META-INF/neoforge.mods.toml` 同级） |
| 字节数 | `27768` |
| `sha256` | `0aa694e2448e449c7c733722620b184b58b6f347388a64d5c6e9e5781c28bca2` |
| 版权 | 模组作者 `MerrySnow`；许可证 `GPL-3.0`（见 jar 的 `META-INF/neoforge.mods.toml`） |

## 何时重新导出

`gradle.properties` 的 `autojs_version` 变化时。文档描述的是那一版的实际能力与坑，版本不动就不要改它；
改了内容就不再是「发布版原文」，下一轮核对会分不清是本项目的补充还是上游的改动。

## 怎么重新导出

jar 由 `devClientMods` 从 Sighs Maven 解析，落在 Gradle 缓存里，不在仓库内。**不要**把它拷进
`mods-client/`——那个目录只放「下载来的第三方 jar」并由 `.gitignore` 忽略 `*.jar`，AutoJS 由 Gradle 提供。

```powershell
$jar = Get-ChildItem "$env:USERPROFILE\.gradle\caches\modules-2\files-2.1\com.sighs.autojs" -Recurse -Filter '*.jar' |
       Sort-Object LastWriteTime -Descending | Select-Object -First 1
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($jar.FullName)
[System.IO.Compression.ZipFileExtensions]::ExtractToFile(
    ($zip.Entries | Where-Object { $_.FullName -eq 'SKILL.md' }), "$PWD\skills\autojs\SKILL.md", $true)
$zip.Dispose()
Get-FileHash 'skills\autojs\SKILL.md' -Algorithm SHA256   # 把新值抄回上表
```

导出后核对两件事：文件仍是 LF、无 BOM（jar 里就是 LF），以及上面表格的字节数与 `sha256` 已同步。

## 项目侧的补充（不在上游文档里）

- `run/config/autojs.json` 默认已是 `unrestricted: true`，类过滤与路径限制是关的；撞到「读不到某个方法」
  先看是不是 KubeJS 的 Rhino 不暴露它，而不是去改这份配置。
- 玩家输入只能在客户端侧驱动；服务端改 `ServerPlayer` 的位置基本不动。
- 本模组的命令根是 `/mm`（`/mm vehicle summon`、`/mm debug`…），`AutoJS.command()` 与手工构造
  `CommandSourceStack` 都要带这一层。
