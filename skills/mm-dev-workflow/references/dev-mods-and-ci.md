# 开发期 mod 目录、测试车道与 CI/打包细节

## 一、开发期 mod 目录（仓库根）

| 目录 | 内容 | 落点 | 加载范围 |
| --- | --- | --- | --- |
| `mods/` | 双端：Curios、SuperbWarfare | 私有配置 `devServerMods` → main 的 `runtimeClasspath` | `runClient`、`runServer`、`runGameTestServer`、`runData` |
| `mods-client/` | 客户端专用：DistantHorizons、Iris、Sodium、AutoJS | 私有配置 `devClientMods` → `runClient` 的 `classpathProvider` | 仅 `runClient` |

- **jar 不入库**：只提交 `README.md`，`.gitignore` 忽略 `*.jar`。AutoJS 通过 `autojs_version` 由 Gradle 从 Sighs Maven 解析进 `devClientMods`。
- **顺序要求**：两个私有配置须先在 `build.gradle` 中声明，`repositories.gradle` 由 `apply from` 在其后填充。
- **JVM 类路径判据**：moddev 的 `RunGameTask.exec()` 使用 `classpathProvider`（由 `ModDevRunWorkflow#setupRunInGradle` 填自 `sourceSet.runtimeClasspath`），FML 的 `UserdevLocator` 通过 `DevEnvUtils` 在 `java.class.path` 枚举 `META-INF/neoforge.mods.toml`。
- **禁止挂 `<run>AdditionalRuntimeClasspath`**：它只写进 `build/moddev/<run>LegacyClasspath.txt`，由 `BootstrapLauncher` 建 MC-BOOTSTRAP 模块层并取代 `java.class.path`，不会被当作 mod 扫描，重复出现还会报包双层导出冲突。
- **禁止写进 `runtimeOnly`**：文件依赖无坐标，进入 `runtimeElements` 后会随复合构建传给下游（如 ARMS-Core），DistantHorizons 会在 `ServerAboutToStart` 强转 `DedicatedServer` 导致下游 `GameTestServer` 抛 `ClassCastException`。
- **仅客户端 mod 只能挂 `runClient`**：四个 run 共用 main `runtimeClasspath`。从 IDE 发起的 run 与 `createClientLaunchScript` 只带 `mods/`，仅 `gradlew runClient` 带 `mods-client/`。
- **GeckoLib 与 Spark 禁止放 `mods/`**：与 Maven/上游传递模块重名会触发 ModLauncher `ResolutionException`。GeckoLib 在源码模式由 Spark-Core 提供、二进制模式由 MM `repositories.gradle` 提供；Spark 性能分析器在源码模式可能随 Spark-Core `mods/` 传递，加载前核对 Mod List；`mods-disabled/` 不参与任何 run。
- **核对最终生效列表**：以 `run/logs/latest.log` 的 `ModDiscoverer` Mod List 为准。

## 二、测试车道

- `.\gradlew --offline test`：纯逻辑 JUnit 回归（`src/test`）。
- `.\gradlew --offline probeTest`：`src/test/.../probe/` 下的手工探针（引擎行为标定、一次性实验、GPU/native 测量），不参与常规 `test`。
- `.\gradlew --offline runGameTestServer`：`src/main/.../common/gametest/` 下的服务端 GameTest（全部必需，失败即非零退出）。GameTest 必须放 `src/main` 供 GameTestServer 扫描 classes；发布 `jar` / `sourcesJar` 自动排除 `common/gametest/` 与 `*.bbmodel`。

## 三、CI 与发布打包

- **CI 复合构建**：GitHub Actions（`build.yml` 负责 push/PR 构建，`pages.yml` 负责文档部署到 GitHub Pages）显式启用 `-PmmUseUpstreamSources=true`，将 Spark-Core 与 BallisticsFramework 检出至 `_deps/` 并通过 `ORG_GRADLE_PROJECT_spark_core_dir` / `ORG_GRADLE_PROJECT_ballistics_framework_dir` 传入，分支名写死在 workflow 中，改分支须同步。
- **JDK**：CI 运行 JDK 17，构建目标 Java 21 字节码。
- **AUI 内嵌**：`com.sighs:ApricityUI-neoforge-1.21.1` 经 `jarJar` 内嵌，`metadata.json` 声明 `[1.3.0,)`；若玩家另装独立 AUI，FML 按 mod id 优先使用独立包（不比版本），低于 1.3.0 会使内嵌版失效。
- **内容包随 jar 打包**：`SparkPackResourceLoader` 启动时将 `src/main/resources/spark_modules/` 下第一方包打包为 `<gamedir>/spark_modules/<目录名>.zip`，退役旧名由 `MMRetiredPackCleanup` 清理。
- **服务端依赖说明**：`runServer` 只加载 `mods/`，但编译期 `implementation` 的 JEI、AUI、加速渲染、KubeJS 等会随类路径出现，不影响专用服务器启动。
