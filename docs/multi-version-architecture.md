# ImmersiveCinematics 单主干多版本架构设计（组合 B）

> 状态：设计定稿（待启动跨版本时按分波计划实施）  
> 目标仓库：`ImmersiveCinematics`（主模组本体）  
> 配套文档：编辑器侧单主干架构见 `ImmersiveCinematicsEditor/docs/monorepo-architecture.md`

---

## 一、目标版本矩阵（组合 B：主流市场四大里程碑）

不为冷门过渡版本分散精力，主模组聚焦覆盖 90%+ 活跃剧情/拍片/重度整合包用户的四个主流里程碑版本：

| 版本 | 加载器目标 | JDK 工具链 | 渲染引擎代际 | 编辑器配套策略 |
|---|---|---|---|---|
| **`1.12.2`** | Forge | JDK 8 | 第 1 代（LWJGL 2 / `GL11` / `Framebuffer`） | **仅独立桌面版 WebUI**（AUI 不支持 1.12.2，主模组 `core/` 通过 WebSocket 直连桌面端） |
| **`1.20.1`** | Forge / Fabric | JDK 17 | 第 2 代（LWJGL 3 / Blaze3D / `PoseStack` / Iris·Oculus） | **游戏内 AUI 编辑器 + 独立桌面版 WebUI** |
| **`1.21.1`** | NeoForge / Fabric | JDK 21 | 第 2 代（Blaze3D + DataComponents / `DeltaTracker`） | **游戏内 AUI 编辑器 + 独立桌面版 WebUI** |
| **`26.x`（最新活跃点）** | NeoForge / Fabric | JDK 25 | 第 3 代（`GpuDevice` / `RenderPipeline` / unobf） | **游戏内 AUI 编辑器 + 独立桌面版 WebUI** |

> 明确边界：
> - **游戏内 AUI 编辑器只适配 ApricityUI 支持的版本**；AUI 不支持的版本（如 `1.12.2`）不做游戏内 AUI 壳，统一使用独立桌面版 WebUI 通过 WebSocket 协议直连主模组。
> - 历史过渡版（`1.8.9`、`1.9~1.11`、`1.13~1.15`、`1.17`、`1.18.2`、`1.19.2`、`1.20.2~1.20.6`）不在主干常规目标内；若未来确有明确需求（如 `1.16.5`），可在既有分层上平滑新增对应 target。

---

## 二、为什么放弃“一版本一分支”，采用单主干四层结构

对当前 `1.20.1` 源码的实测扫描显示：`common/` 下 506 个 Java 文件中已有 **267 个（约 53%）完全不导入 `net.minecraft.*` / `com.mojang.*`**（覆盖 `script` 115/144、`api` 16/22、`spi` 16/21、`camera` 26/42、`editor` 15/24、`math` 20/40 等核心能力）。

如果按传统 MC 模组习惯开 `1.12.2` / `1.20.1` / `1.21.1` / `26.x` 四条长期分支：
1. 每次改脚本 Schema、轨道插值、编辑器协议或核心 bug 都要向多分支逐个 cherry-pick；
2. 任意一次漏合并都会导致不同 MC 版本的脚本 JSON 格式与 WebUI 编辑器发生漂移。

反过来，如果把四个时代的 MC 代码强塞进单个根 Gradle 或全靠预处理器 `//#if` 揉成一团：
1. JDK 8 / 17 / 21 / 25 与 ForgeGradle / RetroFuturaGradle / Fabric Loom / ModDevGradle 会在同一个 Gradle 构建里互相冲突；
2. 跨三代渲染引擎的嵌套 `#if/#else` 会迅速让代码失去可读性，不利于人工和 AI 外包维护。

因此采用 **「单主干 `main` + 纯 Java 8 核心层 + 按渲染代际隔离的运行时层 + AUI 式独立 Gradle `targets/`」**。

---

## 三、目标目录结构

```text
ImmersiveCinematics/                     # 单主干 main（不按 MC 版本开长期分支）
├── api/                                 # 【第 1 层｜纯 Java 8，0 MC 依赖】
│   └── build.gradle                     #   对外 SPI 与 api/editor 契约（options.release = 8）
│                                        #   → 全 MC 版本与编辑器模组共同依赖此纯接口包
│
├── core/                                # 【第 2 层｜纯 Java 8，0 MC 依赖，核心业务逻辑】
│   ├── script/                          #   脚本 AST / Codec / Schema / 校验 / 版本迁移
│   ├── math/                            #   自研 Vec3d / Quatd / 样条 / 缓动（脱离 MC Vec3）
│   ├── camera/                          #   相机轨道求值器 / 多机位状态机 / 播放调度
│   ├── editor/                          #   WebSocket 服务 / Session 管理 / 协议编解码
│   └── build.gradle                     #   普通 java-library（options.release = 8）+ 纯 JUnit 单测
│
├── runtimes/                            # 【第 3 层｜按渲染/MC 时代隔离的共享适配层】
│   ├── mc-1.12/                         #   第 1 代：LWJGL 2 + GL11 + Framebuffer（Java 8）
│   ├── mc-1.20-1.21/                    #   第 2 代：Blaze3D + PoseStack + Iris/Oculus（Java 17+）
│   │                                    #     1.20.1 与 1.21.1 在此共享大部分 MC 适配逻辑，
│   │                                    #     差异处通过薄 VersionBridge 或 Stonecutter 隔开
│   └── mc-26/                           #   第 3 代：GpuDevice + RenderPipeline + unobf（Java 25）
│
├── targets/                             # 【第 4 层｜借鉴 AUI：每个可发布目标独立 Gradle 工程】
│   ├── forge-1.12.2/                    #   JDK 8  + RetroFuturaGradle → 引用 api + core + mc-1.12
│   ├── forge-1.20.1/                    #   JDK 17 + ForgeGradle       → 引用 api + core + mc-1.20-1.21
│   ├── fabric-1.20.1/                   #   JDK 17 + Fabric Loom       → 引用 api + core + mc-1.20-1.21
│   ├── neoforge-1.21.1/                 #   JDK 21 + ModDevGradle      → 引用 api + core + mc-1.20-1.21
│   ├── fabric-1.21.1/                   #   JDK 21 + Fabric Loom       → 引用 api + core + mc-1.20-1.21
│   ├── neoforge-26.x/                   #   JDK 25 + ModDevGradle      → 引用 api + core + mc-26
│   └── fabric-26.x/                     #   JDK 25 + Fabric Loom       → 引用 api + core + mc-26
│
├── targets.json                         # 唯一版本矩阵清单（每个 target 的 JDK / runtime / loader）
├── scripts/                             # 统一构建调度器（按 targets.json 自动切 JDK 编译并收集 jar）
├── docs/                                # 架构、协议、渲染与发布文档
└── .github/workflows/                   # 矩阵 CI：读 targets.json 分 JDK 8/17/21/25 并行构建
```

---

## 四、关键工程约束

1. **编译器看门狗守住 `api/` 与 `core/` 纯净性**：
   - `api/build.gradle` 和 `core/build.gradle` 显式配置 `options.release = 8`，且不声明任何 Minecraft / Forge / Fabric / NeoForge 依赖；
   - 任何误引入 Java 17+ 语法（如 `record`、`switch ->`）或 `net.minecraft.*` import 的代码在编译期直接失败，保证核心层永远跨 1.12.2 ~ 26.x 通用。
2. **每个 target 独立 Gradle 工程（借鉴 AUI `targets/`）**：
   - 各 `targets/<loader>-<mc>/` 拥有独立的 `settings.gradle`、`build.gradle` 与 `gradle.properties`，通过 `includeBuild('../../api')` / `includeBuild('../../core')` 挂接共享核心；
   - 不同 JDK 与加载器插件物理隔离，绝不互相牵制。
3. **统一 `targets.json` 驱动本地脚本与 GitHub Actions 矩阵**：
   ```json
   {
     "forge-1.12.2":    { "jdk": 8,  "runtime": "mc-1.12",      "auiEditor": false },
     "forge-1.20.1":    { "jdk": 17, "runtime": "mc-1.20-1.21", "auiEditor": true  },
     "fabric-1.20.1":   { "jdk": 17, "runtime": "mc-1.20-1.21", "auiEditor": true  },
     "neoforge-1.21.1": { "jdk": 21, "runtime": "mc-1.20-1.21", "auiEditor": true  },
     "fabric-1.21.1":   { "jdk": 21, "runtime": "mc-1.20-1.21", "auiEditor": true  },
     "neoforge-26.x":   { "jdk": 25, "runtime": "mc-26",        "auiEditor": true  },
     "fabric-26.x":     { "jdk": 25, "runtime": "mc-26",        "auiEditor": true  }
   }
   ```
4. **版本号与脚本格式全版本统一**：
   - 同一主模组发布 tag（如 `v0.4.0`）产出全部启用 target 的 jar，命名规范为 `ImmersiveCinematics-<loader>-<mc>-<version>.jar`；
   - 全版本打包同一份 `core.jar`，确保同一份脚本 JSON 在 `1.12.2` / `1.20.1` / `1.21.1` / `26.x` 和 WebUI 编辑器中行为完全一致。
5. **与编辑器仓库解耦对接**：
   - `api/` 独立产出纯 Java 8 契约包（含 `api/editor/*`），供 `ImmersiveCinematicsEditor` 的 `hosts/minecraft/common` 直接依赖，不再依赖混淆后的 MC 版本特定主模组 jar。

---

## 五、分阶段演进路线（避免过早重构）

- **阶段 0（当下 1.20.1 开发期）**：不急于大搬家；新写 `script`、`api`、`spi`、`editor` 与纯数学逻辑时主动守住“零 `net.minecraft.*` 依赖”红线，避免继续扩大 MC 耦合面。
- **阶段 1（启动跨版本前奏）**：把当前 `common/` 中已零 MC 依赖的 ~267 个核心类抽离为 `api/` + `core/`（切换为 Java 8 兼容编译目标），将现有 `1.20.1` Forge/Fabric 接入 `runtimes/mc-1.20-1.21` + `targets/{forge,fabric}-1.20.1`，确保 1.20.1 行为 100% 等价。
- **阶段 2（现代主力扩展）**：基于 `mc-1.20-1.21` 扩展 `neoforge-1.21.1` 与 `fabric-1.21.1`；随后建立 `runtimes/mc-26` 与 `targets/{neoforge,fabric}-26.x`。
- **阶段 3（复古主力补齐）**：建立 `runtimes/mc-1.12` 与 `targets/forge-1.12.2`，直接复用现成 Java 8 `core/` 与独立桌面版 WebUI 编辑器。
