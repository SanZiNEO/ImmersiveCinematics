# ImmersiveCinematics 单主干多版本架构（0.4.0）

> 状态：阶段 1 已在 `0.4.0` 完成——四层结构落地，`1.20.1` 的 Forge / Fabric 由独立 target 产出现行 JAR；`1.21.1` 的 NeoForge / Fabric 目标已建立并接入独立运行时 `runtimes/mc-1.21.1`（待实机验收）。
> 每个 MC 版本使用独立的 `runtimes/<mc版本>/` 目录，不跨版本共用运行时。
> 当前 `:api` 与 `:core` 使用 Java 17；Java 8 降级留到实际启动 `1.12.2` 适配时执行。
> 编辑器侧单主干架构见 `ImmersiveCinematicsEditor` 仓库的 `docs/monorepo-architecture.md`。

---

## 一、目标版本矩阵（组合 B：主流市场四大里程碑）

主模组聚焦覆盖 90%+ 活跃剧情、拍片与重度整合包用户的四个主流版本：

| 版本 | 加载器目标 | JDK 工具链 | 渲染引擎代际 | 编辑器配套策略 |
|---|---|---|---|---|
| **`1.12.2`** | Forge | JDK 8 | 第 1 代（LWJGL 2 / `GL11` / `Framebuffer`） | **仅独立桌面版 WebUI**（AUI 不支持 1.12.2，主模组通过本地 WebSocket 直连桌面端） |
| **`1.20.1`** | Forge / Fabric | JDK 17 | 第 2 代（LWJGL 3 / Blaze3D / `PoseStack` / Iris·Oculus） | **游戏内 AUI 编辑器 + 独立桌面版 WebUI** |
| **`1.21.1`** | NeoForge / Fabric | JDK 21 | 第 2 代（Blaze3D + DataComponents / `DeltaTracker`） | **游戏内 AUI 编辑器 + 独立桌面版 WebUI** |
| **`26.x`（最新活跃点）** | NeoForge / Fabric | JDK 25 | 第 3 代（`GpuDevice` / `RenderPipeline` / unobf） | **游戏内 AUI 编辑器 + 独立桌面版 WebUI** |

> 边界：
> - 游戏内 AUI 编辑器只适配 ApricityUI 支持的版本；AUI 不支持的版本（如 `1.12.2`）不做游戏内载体，统一使用独立桌面版 WebUI 通过本地 WebSocket 直连主模组。
> - 历史过渡版（`1.8.9`、`1.9~1.11`、`1.13~1.15`、`1.17`、`1.18.2`、`1.19.2`、`1.20.2~1.20.6`）不在主干常规目标内；确有需求时可在既有分层上新增对应 target。

---

## 二、为什么采用单主干四层结构

按 MC 版本开四条长期分支会带来两类漂移：

1. 每次改脚本 Schema、轨道插值、编辑器协议或核心 bug 都要向多分支逐个 cherry-pick；
2. 任意一次漏合并都会让不同 MC 版本的脚本 JSON 格式与编辑器行为分叉。

把四个时代的代码强塞进单个根 Gradle 或预处理器分支同样不可行：JDK 8 / 17 / 21 / 25 与 ForgeGradle / RetroFuturaGradle / Fabric Loom / ModDevGradle 会互相冲突，跨三代渲染引擎的 `#if` 嵌套也会失去可读性。

因此采用 **单主干 `main` + 纯 Java 核心层 + 每个 MC 版本独立的运行时层 + 独立 Gradle `targets/`**。

---

## 三、当前目录结构（`0.4.0`）

```text
ImmersiveCinematics/                     # 单主干 main（不按 MC 版本开长期分支）
├── api/                                 # 第 1 层：纯 Java 17 契约，0 MC 依赖（24 个源文件）
│   ├── build.gradle                     #   独立 :api 子模块，可单独出 jar
│   └── src/main/java/com/immersivecinematics/immersive_cinematics/
│       ├── api/                         #   PlaybackListener / PlaybackObserver / ClientScriptProvider / BaseCameraProvider（PlaybackApi 门面在 runtimes/api）
│       ├── api/editor/                  #   EditorHostApi / EditorMode / EditorSessionApi / EditorPush / EditorPlaybackControl / EditorFlightControl
│       ├── control/                     #   CompletionReason
│       └── spi/                         #   FieldDef / ObjectDef / TrackSchema / TrackTypeId / ListenStrategy / Interp / PropertyMode / PropertyType / PathCapability
│
├── core/                                # 第 2 层：纯 Java 17 核心，0 MC 依赖（96 个源文件）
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
│       ├── trigger/server/              #   PlaybackGrant / RuleCommandRateLimiter / continuity / fact
│       └── util/                        #   Clock / ErrorLog / MathUtil / AudioConstants
│
├── runtimes/                            # 第 3 层：每个 MC 版本一个独立适配层（不跨版本共用）
│   ├── mc-1.20.1/                       #   MC 1.20.1 运行时（Java 17），目录结构同下
│   └── mc-1.21.1/                       #   MC 1.21.1 运行时（Java 21）
│       ├── src/main/java/com/immersivecinematics/immersive_cinematics/
│       │   ├── api/                     #   PlaybackApi、ImmersiveCinematicsApi 等 MC 侧门面
│       │   ├── camera/                  #   CameraManager / PlaybackLedger / 运行时相机调度
│       │   ├── client/                  #   配置界面、lane 渲染与合成、后期、规则客户端条件
│       │   ├── command/ handler/        #   命令与平台事件转发
│       │   ├── editor/                  #   editor/shared 协议路由、editor/webui 本地服务与预览流
│       │   ├── media/                   #   FFmpeg、视频、音频、共享捕获
│       │   ├── mixin/                   #   相机、渲染、输入、区块、音频注入
│       │   ├── overlay/ script/         #   覆盖层运行时与轨道播放器
│       │   └── trigger/                 #   触发引擎、网络包、客户端回执
│       └── src/main/resources/          #   mixins 声明、assets、accesswidener
│
├── targets/                             # 第 4 层：每个可发布目标独立 Gradle 工程
│   ├── forge-1.20.1/                    #   JDK 17 + ForgeGradle，挂接 api + core + mc-1.20.1
│   ├── fabric-1.20.1/                   #   JDK 17 + Fabric Loom，挂接 api + core + mc-1.20.1
│   ├── neoforge-1.21.1/                 #   JDK 21 + ModDevGradle，挂接 api + core + mc-1.21.1
│   └── fabric-1.21.1/                   #   JDK 21 + Fabric Loom，挂接 api + core + mc-1.21.1
│
├── targets.json                         # 唯一版本矩阵清单（loader / mc / jdk / runtime / dir）
├── scripts/build-target.mjs             # 统一构建调度入口
├── gradle.properties                    # 版本号与共享元信息唯一来源
└── settings.gradle                      # 根构建只 include :api 与 :core
```

未启用的 target（`forge-1.12.2`、`neoforge-26.x`、`fabric-26.x`）只在 `targets.json` 中保留矩阵条目，目录与构建在启动对应版本适配时再建立。

---

## 四、已落地的工程约束

1. **`api/` 与 `core/` 保持零 MC 依赖**：
   - 根 `build.gradle` 统一设置 Java 17（`options.release = 17`）；`api` / `core` 是根构建的 `java-library` 子模块。
   - `core` 只依赖 `:api`、Gson 与 SLF4J，不声明 Minecraft / Forge / Fabric / NeoForge / Mixin / LWJGL / JOML。
   - `BaseCameraProvider` 的源码物理位置在 `api/`，但签名引用带 MC 类型的 `CameraState`，因此 `api/build.gradle` 将该文件从 `:api` 主源码集排除，由 target 的源码挂接编入最终平台 JAR；`api/` 的纯净性不被破坏。
   - Java 8 降级不属于 `0.4.0`：`record`、`switch ->` 等 17 语法仍在使用，等实际启动 `1.12.2` 适配时再统一改写并把 `options.release` 降到 8。

2. **每个 target 是独立 Gradle 工程**：
   - 每个启用的 target（`forge-1.20.1`、`fabric-1.20.1`、`neoforge-1.21.1`、`fabric-1.21.1`）各自带 `settings.gradle`、`build.gradle`、`gradle.properties` 与 Wrapper。
   - 共享源码不用 `includeBuild`，而是在 `sourceSets.main.java` 直接挂接 `../../api/src/main/java`、`../../core/src/main/java` 及对应版本的 `../../runtimes/mc-<版本>/src/main/java`；资源挂接对应 runtime 的 `src/main/resources`（Forge 另加 `src/generated/resources`）。
   - 不同 JDK 与加载器插件因此物理隔离；`api/`、`core/` 仍可在根构建单独出 jar 与发布。

3. **`targets.json` 驱动本地构建**：
   - 每个条目包含 `enabled` / `loader` / `mc` / `jdk` / `runtime` / `auiEditor` / `dir` / `task`。
   - `node scripts/build-target.mjs all` 依次构建 `:api`、`:core` 以及各启用 target（当前含 `forge-1.20.1`、`fabric-1.20.1`、`neoforge-1.21.1`、`fabric-1.21.1`），把主 JAR 复制到 `dist/`。
   - 单目标可用 `node scripts/build-target.mjs forge-1.20.1`；`--list` 打印矩阵，`core` 只构建 `:api` 与 `:core`。
   - 调度器按 `targets.json` 的 `jdk` 查找对应 JDK（`JAVA_HOME_<jdk>`、`JAVA_HOME`、常见安装目录与 `PATH`），并以该 JDK 的 `JAVA_HOME` 运行对应 Wrapper。

4. **版本号与产物命名统一**：
   - 版本号只在根 `gradle.properties` 定义；target 的 `gradle.properties` 只保留加载器与 MC 版本属性，`build.gradle` 读取根文件填充共享元信息。
   - 产物名为 `ImmersiveCinematics-api-<version>.jar`、`ImmersiveCinematics-core-<version>.jar`、`ImmersiveCinematics-<target>-<version>.jar`（target 名含 MC 版本，如 `forge-1.20.1`）。
   - 全版本共享同一份 `api` / `core` 源码，同一脚本 JSON 在不同 target 上由同一套解析与 Schema 处理。

5. **与编辑器仓库解耦**：
   - `api/editor/*` 是对外稳定合同，独立仓库的编辑器宿主直接依赖；主模组通过 `EditorHostApi` 暴露开关、模式、会话、推送、播放与飞控。
   - 游戏内载体由附属模组经 `EditorCarrier` 注册，主模组只调度 `WEBUI` 与已注册的 `INGAME`，不在主仓库内含游戏内界面实现。

---

## 五、演进路线

- **阶段 0（`0.3.5` 及之前）**：新写的 `script`、`api`、`spi`、`editor` 与纯数学逻辑主动守住“零 `net.minecraft.*` 依赖”红线。
- **阶段 1（`0.4.0`，已完成）**：把零 MC 依赖的核心抽成 `api/` + `core/`；现有 `1.20.1` Forge / Fabric 接入 `runtimes/mc-1.20.1` + `targets/{forge,fabric}-1.20.1`；`targets.json` 与 `scripts/build-target.mjs` 成为统一构建入口。`1.20.1` 行为保持等价。
- **阶段 2（进行中）**：已建立 `runtimes/mc-1.21.1` 与 `targets/{neoforge,fabric}-1.21.1`；后续建立 `runtimes/mc-26` 与 `targets/{neoforge,fabric}-26.x`。
- **阶段 3（路线图预留，未实现）**：建立 `runtimes/mc-1.12` 与 `targets/forge-1.12.2`；先把 `api/` / `core/` 降级到 Java 8，再复用独立桌面版 WebUI。
- **CI（路线图预留，未实现）**：当前仓库没有 `.github/workflows/`；矩阵构建目前由 `scripts/build-target.mjs` 在本地驱动。
