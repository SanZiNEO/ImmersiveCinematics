# AGENTS.md

本文件面向在 **ImmersiveCinematics（IC）** 仓库中工作的 AI 编码代理与协作者，提供项目定位、架构约束、常用命令和协作约定。目录地图、分层数据流与术语表见 [`docs/PROJECT_MAP.md`](docs/PROJECT_MAP.md)；用户向说明见 [`README.md`](README.md) / [`README_CN.md`](README_CN.md)；脚本与触发器的权威定义见 [`docs/SCRIPT_FORMAT.md`](docs/SCRIPT_FORMAT.md)、[`docs/TRIGGER_TYPES.md`](docs/TRIGGER_TYPES.md)。

## 先读什么

1. 本文档与 [`docs/PROJECT_MAP.md`](docs/PROJECT_MAP.md)。
2. 与任务相关的现行源码和文档。**代码是行为事实的最终依据**；文档滞后或与代码冲突时以代码为准，并在改动中同步修正文档。
3. [`targets.json`](targets.json)（当前支持的目标矩阵）与 [`docs/multi-version-architecture.md`](docs/multi-version-architecture.md)（单主干多版本/多加载器架构）。

## 项目概览

- ImmersiveCinematics 是 Minecraft 的过场动画模组：用 JSON 脚本驱动多机位镜头、宽银幕黑边、后期调色、图片/视频/文本覆盖层、空间音频、服务端命令与片段内规则。
- 仓库采用单主干 `main` 的多版本、多加载器架构：按层划分为纯 Java 契约与核心、每个 MC 版本独立的运行时目录（`runtimes/<mc版本>/`）、以及各加载器与版本独立的 Gradle target。新增 MC 版本或加载器时新增对应的 runtime/target，不按 MC 版本开长期分支，也不跨版本共用同一 runtime 目录。
- 作者/维护者负责架构、脚本格式与行为契约；编码代理与贡献者在既有契约内实现、验证并同步文档。

## 架构约束（不可破坏）

- 分层与依赖方向：`api/` → `core/` → `runtimes/<runtime>/` → `targets/<loader>-<mc>/`；上层不得反向依赖。
- `api/` 与 `core/` 保持零 Minecraft/加载器依赖：禁止引入 Minecraft、Forge、Fabric、NeoForge、Mixin、Sponge、LWJGL、JOML 等依赖（新增加载器同理）。`core` 只依赖 `:api`、Gson、SLF4J。
- `BaseCameraProvider.java` 的源码位于 `api/` 但引用 MC 类型，因此由 `api/build.gradle` 从 `:api` 编译中排除、由 target 编入平台产物；保持其路径、包名、类名与方法签名不变，不要挪进 `core/`。
- 每个 target 是独立 Gradle 工程，通过 `sourceSets` 直接挂接共享源码（`../../api/src/main/java`、`../../core/src/main/java`、`../../runtimes/mc-<版本>/src/main/java` 及对应资源）；不要使用 `includeBuild`，不要把共享源码复制进 target。
- 单一事实源：目标矩阵在 `targets.json`；版本号与模组元信息在根 `gradle.properties`；各 target 的 `gradle.properties` 只放该目标专属属性。
- `api/editor/*` 是对独立编辑器项目的稳定公开契约；改动前评估兼容性。游戏内 AUI 载体由附属模组经 `EditorCarrier` 注册，主模组不内置游戏内编辑器界面。
- 每个 MC 版本独立维护 `runtimes/mc-<版本>/`：一个版本的 API/渲染变更只改对应 runtime，不修改其它版本的 runtime；两个 target 还共享 `api/` 与 `core/`，因此公共脚本格式与核心契约必须跨版本一致。
- 脚本格式严格：无格式版本号、无总时长字段；未知字段立即报错并一次返回全部问题；顶层只允许 `meta`、`timeline`、`clips`、`rules`、`rule_bindings`、`paths`。字段级约定以 `docs/SCRIPT_FORMAT.md` 为准。

## 工作方式

- 先读相关源码与文档再动手；结论基于代码或可复现证据，不猜测实现细节；信息不足或需求、文档与代码冲突时先向维护者确认。
- 目标与条件分开：只依据已确认的需求与查实的条件实现，不把未经确认的假设、额外限制当作必需条件。
- 只做被要求的事：不顺手重构无关代码，不扩大测试/验证范围，不修改无关文件；只要求报告或调研时不要改代码。
- 复杂任务可以拆分并行，但需先对齐共享接口、契约与文件边界；每个子任务只改自己负责的范围，整合与终审由主控负责。
- 完整交付：不留桩代码、占位符、TODO、假回退或假成功；遇到阻塞或无法验证的事项要明确说明并请维护者决定。
- 产品原则：最小化入侵、最大化利用原版；尽量沿用原版算法与行为；关键值不硬编码；面向玩家的界面先分析目标玩家，不一次性堆砌信息；主题、面板、分组、按键等保持可配置，对象与插件结构保持可扩展。
- 文档写作：只保留最终有效设计与结论，不写变更原因；README 面向首次接触项目的用户，先说明项目解决什么问题，最短可运行路径放在首屏，命令完整可复制，内容与仓库现实一致。
- 沟通与命名：直接回答所问；字段、路径、配置项命名清晰准确；沿用仓库既有目录结构与术语。

## 构建、运行与验证

环境要求以 `targets.json` 各目标标注的 JDK 与仓库构建脚本为准；构建调度器需要 Node.js（20+）。以下命令在仓库根目录执行：

- `node scripts/build-target.mjs --list` — 查看目标矩阵、当前启用目标及其目录。
- `node scripts/build-target.mjs core` — 只构建纯 Java 的 `:api` 与 `:core`。
- `node scripts/build-target.mjs <target>` — 构建单个 target（名称见 `--list`）。
- `node scripts/build-target.mjs all` — 构建全部启用目标，主 JAR 收集到 `dist/`。

开发客户端：进入对应 target 目录运行其 Wrapper，例如 `cd targets/<target> && ./gradlew runClient`（Windows 用 `gradlew.bat`）。

游戏内验证常用命令：

- `/icinematics validate <script>` — 静态校验脚本并一次列出全部格式与引用问题。
- `/icinematics reload` — 重新加载脚本。
- `/icinematics play <script>` / `/icinematics stop` — 播放或停止脚本。

示例与测试夹具脚本位于 `cinematics/`。自动化实机测试工具见 `tools/devtools/README.md`（仅 Windows 11，uv 管理，`.venv/` 不入库；可运行 `cd tools/devtools && uv sync && uv run python -m icdev.server --selftest` 自检）。

验证要求：

- 仓库当前没有独立的 JUnit 测试工程、lint/format 配置或 CI；至少保证相关 target 构建通过。
- 行为改动按对应真实链路验证（脚本校验、游戏内运行、`tools/devtools` 的命令/日志/截图等）；编译通过不能代替行为验证。
- 无法运行或验证的环境项要如实说明；不要用猜测代替验证，也不要为无关改动扩大测试范围。

## 文档与计划

- [`docs/PROJECT_MAP.md`](docs/PROJECT_MAP.md)：目录地图、分层数据流、术语表与文档索引。
- 现行文档：`docs/SCRIPT_FORMAT.md`（字段级脚本格式）、`docs/TRIGGER_TYPES.md`（触发器）、`docs/AI_SCRIPTING_GUIDE.md`、`docs/LUT_WORKFLOW.md`、`docs/multi-version-architecture.md`、`docs/modules/`（模块索引见 `docs/modules/README.md`）。
- 改动影响脚本格式、触发器、默认值或玩家可见行为时，同步更新对应文档；文档与代码不一致时以代码为准并修正文档。
- 设计或调研草稿不要写进 `docs/`；计划按版本与轮次组织：一篇文档只讲一个点，每轮完整、不重叠、不遗漏，不写“本轮不接”和变更原因。已完成轮次归档到 `plans/complete/<版本>/<轮次>/` 并维护索引，已完成轮次的设计文档正文只读；调研与参考资料放在本地忽略目录，不进版本库。

## Git、PR 与发布

- 从 `main` 拉分支；PR 写清改动范围、影响与验证方式（游戏内或工具证据）。大型架构、API 或脚本格式改动先开 issue 对齐契约。
- 只提交本任务相关的代码、测试和文档；清理临时文件、构建产物和旧测试残留；提交说明清晰简洁（仓库现有历史以中文摘要为主）。
- 除非明确要求，否则不要自动 `commit` / `push`、改写历史、删除分支或操作远端仓库；不要触碰凭据与 token。是否发布由维护者决定，不能把“计划/实现”当成发布授权。
