---
name: mm-dev-workflow
description: Machine-Max 多工作树构建、Maven Local 发布、Spark-Core/BallisticsFramework 源码联调、Windows JAR 文件锁与 AutoJS 端口冲突排查、开发期 mods 目录挂载及技能目录联接的操作手册。适用于跨仓联调、多工作树并行 runClient、排查打包锁错与配置本地技能入口。
---

# Machine-Max 构建、联调与并发排障手册

## 一、二进制模式、源码联调与 Maven Local 发布

- **日常并行开发默认使用固定版本二进制依赖**（版本锁定在 `gradle.properties`），各工作树独立使用自己的 `build/` 与 `run/`，共享本机 Maven Local。默认模式下任务列表不应出现 `:Spark-Core:` 或 `:BallisticsFramework:`。AUI 始终经 Maven（`maven.sighs.cc`）解析并经 `jarJar` 内嵌进发布 jar。
- **源码联调上游**：修改影响 Spark-Core 或 BallisticsFramework 时，在 MM 根目录传 `-PmmUseUpstreamSources=true`（缺少上游目录直接报错，不静默回退）：
  ```powershell
  .\gradlew --offline -PmmUseUpstreamSources=true check
  ```
- **与 ARMS-Core 联调**：在 `../ARMS-Core` 根目录运行 `.\gradlew --offline -ParmsUseUpstreamSources=true :Machine-Max:check check`（客户端或 GameTest 将末尾任务换为 `runClient` / `runGameTestServer`）。
- **版本与 Maven Local 发布纪律**：仅在用户明确要求时修改 `gradle.properties#mod_version` 或下游版本；目标版本未对外发布且获用户允许覆盖时，可按原版本号覆盖发布到本机 Maven Local（已对外发布版本禁止同坐标覆写，多工作树避免并发写入同一坐标）。发布命令：
  ```powershell
  .\gradlew --offline publishToMavenLocal
  .\gradlew --offline -PmmUseUpstreamSources=true :Spark-Core:publishToMavenLocal
  .\gradlew --offline -PmmUseUpstreamSources=true :BallisticsFramework:publishToMavenLocal
  ```
  发布后在下游默认二进制模式运行 `.\gradlew --offline check`（涉及客户端再跑 `runClient`）验证加载生效。
- **可选临时仓库隔离**（仅在需要隔离上游仓库时使用）：
  ```powershell
  $upstream = 'D:/Files/Project_MinecraftMods/Machine-Max/repo/mm-upstream-01'
  .\gradlew --offline "-PmmUpstreamRepo=$upstream" build
  ```

## 二、Windows JAR 文件锁排查（源码模式）

当 `:Spark-Core:jar` 或 `:BallisticsFramework:jar` 报 `Unable to delete file '…\build\libs\*.jar'` 时，属于并发占用（Windows 不允许删除已被 JVM 映射的 JAR）：

1. **先判进程类型再决定**：
   ```powershell
   Get-CimInstance Win32_Process -Filter "ProcessId=<pid>" | Select-Object CommandLine
   ```
   含 `clientRunProgramArgs` 是开发客户端（**勿为构建而杀用户测试现场**），含 `runGameTestServer` 是测试服务端。客户端命令行里不出现 `net.minecraft.client.main.Main`（主类在 `build/moddev/clientRunProgramArgs.txt`）。
2. **处置**：等待占用进程退出后重跑；若上游源码未改动且只需跑单测或校验，跳过重打包：
   ```powershell
   .\gradlew --offline -PmmUseUpstreamSources=true test -x :Spark-Core:jar -x :BallisticsFramework:jar
   ```
   `checkContent` / `checkSchemas` / `checkDocs` 不碰这两个 JAR，随时可运行。

## 三、多工作树并发 AutoJS 端口隔离

`runClient` 内的 AutoJS 默认绑 `127.0.0.1:25585`，后启动的客户端会绑定失败并静默无脚本，所有 MCP 调用会落到先占端口的那个客户端。多工作树并跑时为每个客户端指定独立端口（或设 `0` 随机分配）：

```powershell
$env:AUTOJS_PORT = '25586'; .\gradlew --offline runClient
```

发脚本前核对端口归属当前工作树：

```powershell
$pid = (Get-NetTCPConnection -LocalPort 25586 -State Listen).OwningProcess
Get-CimInstance Win32_Process -Filter "ProcessId=$pid" | Select-Object CommandLine
```

使用 AutoJS 前先阅读 [skills/autojs/SKILL.md](../autojs/SKILL.md) 第 3 节（`AutoJS.*` 封装）与第 5 节（Rhino 限制）及 [skills/autojs/SOURCE.md](../autojs/SOURCE.md) 末尾项目踩坑记录（`/mm` 命令根、玩家输入走客户端 `AutoJS.move`）。`autojs/SKILL.md` 为上游原件，随 `autojs_version` 按 `SOURCE.md` 脚本同步，不手工编辑。

## 四、本地技能目录联接（`.agents/skills`）

技能源文件唯一真源在 `skills/<name>/`（frontmatter `name` 与目录名一致），`.agents/` 已列入 `.gitignore`。克隆或 `git clean -xdf` 后重建目录联接：

```powershell
New-Item -ItemType Directory .agents -Force
New-Item -ItemType Junction -Path .agents\skills -Target .\skills
```

核对：`ls .agents/skills` 与 `skills/` 目录一致，且 `git check-ignore -v .agents/skills` 命中。禁止提交 `.agents/skills`（避免把目录复制进索引或因 Windows 符号链接权限失效）。

## 五、开发期 `mods/` 挂载、测试车道与 CI/打包细节

详见 [开发期 mod 目录、测试与 CI 说明](references/dev-mods-and-ci.md)。
