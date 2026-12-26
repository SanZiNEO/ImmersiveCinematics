# ImmersiveCinematics 双维护线多版本架构（0.4.0）

> 状态：本分支为 `legacy-java8` 维护线。共享 `:api` 与 `:core` 已采用 Java 8 基线；`1.12.2` 的 Forge target 与 `runtimes/mc-1.12` 已接入并通过编译，后续 Java 8 旧版本（如 `1.10`）在此线上按需扩展。
> `main` 保持 Java 17 基线，继续维护 `1.20.1`、`1.21.1` 及未来现代版本。两条维护线保持相同的目录分层、公开契约与业务语义，各自使用对应的 Java 基线与构建工具链。
> 每个 MC 版本使用独立的 `runtimes/<mc版本>/` 目录，不跨版本共用运行时。
> 编辑器侧架构见 `ImmersiveCinematicsEditor` 仓库的 `docs/monorepo-architecture.md`。

---

## 一、维护线与目标版本矩阵

| 维护线 | Java 基线 | 支持范围 | 定位 |
|---|---|---|---|
| `main` | Java 17 | `1.20.1`、`1.21.1`、`26.x` | 现代版本主线 |
| `legacy-java8` | Java 8 | `1.12.2`（当前）；计划 `1.10` 等选定的 Java 8 旧版本 | Java 8 旧版本维护线 |
| 不正式支持 | — | `1.6`、`1.8` 等经典地图场景 | 不承担正式 target 与维护责任 |

> `legacy-java8` 当前仍保留 `1.20.1` / `1.21.1` 的既有 target，用于验证共享层降级没有破坏现代版本编译；它们不是该维护线的长期开发目标。现代功能开发在 `main` 进行，两个维护线按需选择性同步通用修复。

### 目标版本矩阵

| 版本 | 加载器目标 | JDK 工具链 | 维护线 | 渲染引擎代际 | 编辑器配套策略 |
|---|---|---|---|---|---|
| **`1.12.2`** | Forge | JDK 8 | `legacy-java8` | 第 1 代（LWJGL 2 / `GL11` / `Framebuffer`） | **仅独立桌面版 WebUI**（AUI 不支持 1.12.2，主模组通过本地 WebSocket 直连桌面端） |
| **`1.10.2`（计划）** | Forge | JDK 8 | `legacy-java8` | 第 1 代（LWJGL 2 / `GL11` / `Framebuffer`） | **仅独立桌面版 WebUI** |
| **`1.20.1`** | Forge / Fabric | JDK 17 | `main` | 第 2 代（LWJGL 3 / Blaze3D / `PoseStack` / Iris·Oculus） | **游戏内 AUI 编辑器 + 独立桌面版 WebUI** |
| **`1.21.1`** | NeoForge / Fabric | JDK 21 | `main` | 第 2 代（Blaze3D + DataComponents / `DeltaTracker`） | **游戏内 AUI 编辑器 + 独立桌面版 WebUI** |
| **`26.x`（最新活跃点）** | NeoForge / Fabric | JDK 25 | `main` | 第 3 代（`GpuDevice` / `RenderPipeline` / unobf） | **游戏内 AUI 编辑器 + 独立桌面版 WebUI** |

> 边界：
> - 旧版本只选择少数有实际价值的版本：当前 `legacy-java8` 以 `1.12.2` 为起点，按需扩展 `1.10` 等 Java 8 版本；`1.6`、`1.8` 仅作为经典地图场景，不承担正式 target 与维护责任。
> - 游戏内 AUI 编辑器只适配 ApricityUI 支持的版本；AUI 不支持的版本（如 `1.12.2`）不做游戏内载体，统一使用独立桌面版 WebUI 通过本地 WebSocket 直连主模组。
> - 历史过渡版（`1.9~1.11`、`1.13~1.15`、`1.17`、`1.18.2`、`1.19.2`、`1.20.2~1.20.6`）不在常规目标内；确有需求时在对应 Java 基线维护线新增 target/runtime。

---

## 二、为什么采用双维护线 + 四层结构

### 2.1 按 Java 代际划分维护线

`1.12.2` / `1.10` 与 `1.20.1` / `1.21.1` 之间的差距不仅是 Java 版本，还包括 Minecraft 内部 API、渲染管线、Forge 体系、事件机制、映射系统以及 ForgeGradle / Loom / ModDevGradle 工具链。

如果把整个项目的共享 `api/` 与 `core/` 永久限制在 Java 8，会带来长期代价：

- 无法使用 `record`、模式匹配、switch 表达式、密封类等现代语法；
- 无法直接使用现代标准库 API，增加样板代码与维护成本；
- 降级不只是语法替换，还可能引入行为兼容风险。

因此按 Java 技术代际划分两条维护线：

1. **`main`**：保持 Java 17 基线，使用现代 Java 开发；1.21.1 / 26.x target 可在各自目标中使用更高 JDK 能力。
2. **`legacy-java8`**：整条维护线采用 Java 8 基线，服务 `1.12.2` 及后续选定的 Java 8 旧版本；老版本可以在自己的分支里按 Java 8 做优化，不必受现代主线写法约束。

这是两条维护线，不是每个 Minecraft 版本各开一条分支。两条线保持相同的目录结构、四层分层、公开契约与业务语义，**统一的是架构与语义，不是每一行源码**。

### 2.2 为什么不让每条 MC 版本各自开分支

按每个 MC 版本各开一条长期分支，会让脚本 Schema、轨道插值、核心 bug 修复等需要向多条分支重复 cherry-pick，漏合并就会造成脚本与行为格式分叉。按 Java 代际分成两条线，只在真正的技术代际边界隔离，避免版本数量膨胀。

### 2.3 跨维护线同步规则

- `main` 开发新功能；`legacy-java8` 只选择性回移 bug 修复、通用算法改进、项目/脚本兼容性修复与必要性能优化，不做整分支合并。
- 适合同步的内容：时间轴语义、关键帧调度、插值/缓动、坐标与旋转数学、对象与轨道契约、序列化与项目文件兼容性、数据校验。
- 通用逻辑修复与“现代语法重构”拆成独立提交，旧分支只 cherry-pick 不依赖新语法的修复。
- 不同步的内容：Minecraft 渲染实现、加载器接入、Mixin、游戏内部类调用、版本专属优化、Gradle 配置、JDK 专属优化。
- 两边的实现可以不同（例如 `main` 用 `record`，`legacy-java8` 用手写类），但通过跨分支行为测试保持契约一致。分支隔离解决的是开发、构建与环境干扰，不会自动消除代码漂移。

---

## 三、当前目录结构（`legacy-java8`）

```text
ImmersiveCinematics/                     # legacy-java8 维护线（Java 8 基线）
├── api/                                 # 第 1 层：Java 8 兼容契约，0 MC 依赖（24 个源文件）
│   ├── build.gradle                     #   独立 :api 子模块，可单独出 jar
│   └── src/main/java/com/immersivecinematics/immersive_cinematics/
│       ├── api/                         #   PlaybackListener / PlaybackObserver / ClientScriptProvider / BaseCameraProvider
│       ├── api/editor/                  #   EditorHostApi / EditorMode / EditorSessionApi / EditorPush / EditorPlaybackControl / EditorFlightControl
│       ├── control/                     #   CompletionReason
│       └── spi/                         #   FieldDef / ObjectDef / TrackSchema / TrackTypeId / ListenStrategy / Interp / PropertyMode / PropertyType / PathCapability
│
├── core/                                # 第 2 层：Java 8 兼容核心，0 MC 依赖（96 个源文件）
│   ├── build.gradle                     #   普通 java-library，仅依赖 :api、Gson、SLF4J
│   └── src/main/java/com/immersivecinematics/immersive_cinematics/
│       ├── camera/                      #   相机过渡（camera/transition）、遮挡链（camera/cover）
│       ├── control/                     #   ExitReason / InputTarget 纯枚举
│       ├── math/                        #   自研向量、四元数、样条与路径（math/path）
│       ├── overlay/                     #   CanvasTransform / ImageGeometry 纯几何
│       ├── script/                      #   模型、对象编解码、Schema、校验、规则、路径、执行账本
│       ├── selector/                    #   选择器纯模型
│       ├── spi/                         #   MathModel / ModelParams / TriggerEvalContext
│       ├── trigger/network/             #   ScriptFingerprint
│       └── trigger/server/              #   PlaybackGrant / RuleCommandRateLimiter / continuity 等
│
├── runtimes/                            # 第 3 层：每个 MC 版本独立运行时
│   ├── mc-1.12/                         #   MC 1.12.2 运行时（Java 8，350 个源文件）
│   ├── mc-1.20.1/                       #   MC 1.20.1 运行时（Java 17）
│   └── mc-1.21.1/                       #   MC 1.21.1 运行时（Java 21）
│
├── targets/                             # 第 4 层：每个加载器/版本独立 Gradle 工程
│   ├── forge-1.12.2/                    #   Forge 1.12.2（JDK 8）
│   ├── forge-1.20.1/                    #   Forge 1.20.1（JDK 17）
│   ├── fabric-1.20.1/                   #   Fabric 1.20.1（JDK 17）
│   ├── neoforge-1.21.1/                 #   NeoForge 1.21.1（JDK 21）
│   └── fabric-1.21.1/                   #   Fabric 1.21.1（JDK 21）
│
├── targets.json                         # 统一构建目标矩阵清单
├── scripts/build-target.mjs             # 统一构建调度器
├── gradle.properties                    # 版本号与共享元信息唯一来源
└── settings.gradle                      # 根构建只 include :api 与 :core
```

`main` 分支保持同样的分层，但共享 `api/`、`core/` 为 Java 17 基线，不包含 `1.12.2` 的 runtime/target；后续 1.10 等 Java 8 旧版本的目标加入本分支。

---

## 四、已落地的工程约束

1. **`api/` 与 `core/` 保持零 MC 依赖，并以 Java 8 为基线**：
   - 根 `build.gradle` 统一设置 Java 8（`toolchain = 8`、`sourceCompatibility/targetCompatibility = 1.8`；JDK 8 javac 不支持 `--release`）；`scripts/build-target.mjs` 的 `CORE_JDK = 8`。
   - `api/` / `core/` 不使用 Java 9+ 语法与 API（`record`、switch 表达式、模式匹配、`List.of`/`Set.of`、`isBlank` 等）。
   - `core` 只依赖 `:api`、Gson 与 SLF4J，不声明 Minecraft / Forge / Fabric / NeoForge / Mixin / LWJGL / JOML。
   - `BaseCameraProvider` 源码物理位置在 `api/`，但签名引用带 MC 类型的 `CameraState`，因此 `api/build.gradle` 将该文件从 `:api` 主源码集排除，由 target 的源码挂接编入最终平台 JAR。

2. **每个 target 是独立 Gradle 工程**：
   - 每个启用的 target 各自带 `settings.gradle`、`build.gradle`、`gradle.properties` 与 Wrapper；`forge-1.12.2` 使用 JDK 8，现代 target 使用各自 JDK。
   - 共享源码通过 `sourceSets.main.java` 挂接 `../../api/src/main/java`、`../../core/src/main/java` 及对应版本的 `../../runtimes/mc-<版本>/src/main/java`。
   - 不同 JDK 与加载器插件物理隔离；`:api`、`:core` 仍可在根构建单独出 jar 与发布。

3. **`targets.json` 驱动本地构建**：
   - 每个条目包含 `enabled` / `loader` / `mc` / `jdk` / `runtime` / `auiEditor` / `dir` / `task`。
   - 当前 `legacy-java8` 分支启用的 target：`forge-1.12.2`、`forge-1.20.1`、`fabric-1.20.1`、`neoforge-1.21.1`、`fabric-1.21.1`；`26.x` 尚未启用。
   - `node scripts/build-target.mjs all` 依次构建共享层与各启用 target 并复制到 `dist/`；单目标可用 `node scripts/build-target.mjs forge-1.12.2`，`--list` 打印矩阵，`core` 只构建 `:api` 与 `:core`。
   - 调度器按 `targets.json` 的 `jdk` 查找对应 JDK（`JAVA_HOME_<jdk>`、`JAVA_HOME`、常见安装目录与 `PATH`）。

4. **版本号与产物命名统一**：
   - 版本号只在根 `gradle.properties` 定义；target 的 `gradle.properties` 只保留加载器与 MC 版本属性，`build.gradle` 读取根文件填充共享元信息。
   - 产物名为 `ImmersiveCinematics-api-<version>.jar`、`ImmersiveCinematics-core-<version>.jar`、`ImmersiveCinematics-<target>-<version>.jar`。

---

## 五、演进路线

- **阶段 1（已完成）**：四层结构落地，`api/`、`core/`、`runtimes/`、`targets/` 职责分离；`1.20.1` 与 `1.21.1` 具备独立 target。
- **阶段 2（已完成于 `main`）**：`1.21.1` 独立运行时 `runtimes/mc-1.21.1` 与 NeoForge / Fabric target 建立。
- **阶段 3（`legacy-java8`，进行中）**：共享 `api/` / `core/` 降级并固定在 Java 8 基线；`1.12.2` Forge target 与 `runtimes/mc-1.12` 已接入并能编译，后续继续实机验收与问题修复。
- **后续**：在 `legacy-java8` 按需增加 1.10 等 Java 8 旧版本 target/runtime；`1.6` / `1.8` 不列为正式支持版本。`main` 保持 Java 17 基线并独立演进，跨线只按需 cherry-pick 通用逻辑修复。
