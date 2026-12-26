# ImmersiveCinematics 项目地图

本文件是 ImmersiveCinematics（IC）仓库的目录地图、分层数据流与术语表，面向 AI 编码代理与新贡献者。
当前支持的目标矩阵以 [`targets.json`](../targets.json) 为准；架构设计细节见 [`multi-version-architecture.md`](multi-version-architecture.md)；面向用户的介绍见 [`README.md`](../README.md) / [`README_CN.md`](../README_CN.md)。

## 目录地图

| 路径 | 层级 / 职责 |
|---|---|
| `api/` | 第 1 层：零 MC 依赖的纯 Java 契约（`api/`、`api/editor/`、`control/`、`spi/`），本分支为 Java 8 基线，可单独产出 JAR |
| `core/` | 第 2 层：零 MC 依赖的纯 Java 核心逻辑（相机过渡、数学与路径/样条、脚本模型与 Schema 校验、触发事实与连续性、覆盖层几何等），只依赖 `:api`、Gson、SLF4J；本分支为 Java 8 基线 |
| `runtimes/mc-1.12/`、`runtimes/mc-1.20.1/`、`runtimes/mc-1.21.1/` | 第 3 层：按 MC 版本独立维护的运行时，各自包含相机调度与账本、渲染合成与后期、Mixin、触发器引擎与网络、命令与事件、媒体与 FFmpeg、编辑器 WebUI/预览服务、配置界面等；`legacy-java8` 线的新增旧版本运行时放在这里 |
| `targets/forge-1.12.2/`、`targets/forge-1.20.1/`、`targets/fabric-1.20.1/`、`targets/fabric-1.21.1/`、`targets/neoforge-1.21.1/` | 第 4 层：加载器目标，各自是独立 Gradle 工程（入口、网络、配置、HUD 适配、Mixin 配置），通过 `sourceSets` 挂接 `api`、`core` 与其对应 runtime 源码 |
| `targets.json` | 目标矩阵唯一清单（loader、MC 版本、JDK、runtime、enabled、目录、task 等）；新增版本/加载器时在这里登记 |
| `scripts/build-target.mjs` | 统一构建调度入口：按 `targets.json` 构建 `:api` / `:core` 与各 target，把主 JAR 收集到 `dist/` |
| `settings.gradle`、`build.gradle`、`gradle.properties` | 根构建只 include `:api` 与 `:core`，统一 Java 编译与发布设置；根 `gradle.properties` 是版本号与模组共享元信息的唯一来源 |
| `gradle/`、`gradlew`、`gradlew.bat` | 根构建的 Gradle Wrapper |
| `docs/` | 契约、手册与模块文档（见下方“文档索引”） |
| `cinematics/` | 示范脚本、测试夹具与示例音频素材，按版本/用途分目录 |
| `plans/` | 设计计划与历史归档：`plans/complete/` 为已完成轮次，`plans/future/` 为未来计划 |
| `tools/devtools/` | Windows 11 专用游戏内测试工具包 `icdev`（MCP server + CLI，uv 管理，见 `tools/devtools/README.md`） |
| `tools/script-migrate/` | 脚本迁移辅助工具 |

> 目录现状以仓库实际为准。同一 Java 基线的新 MC 版本或加载器通过新增 `runtimes/<runtime>/`、`targets/<loader>-<mc>/` 并登记 `targets.json` 接入；跨 Java 代际的旧版本（如 Java 8 的 `1.12.2` / `1.10`）放在独立的 `legacy-java8` 维护线，不把 `main` 的 Java 17 基线降级。详见 [`multi-version-architecture.md`](multi-version-architecture.md)。

## 分层与数据流

```text
api/ (纯 Java 契约)
  → core/ (纯 Java 核心：模型、Schema 校验、数学/路径、连续性与规则)
    → runtimes/<runtime>/ (MC 适配：触发引擎、网络、相机调度、渲染与合成、媒体、编辑器 WebUI)
      → targets/<loader>-<mc>/ (加载器入口与 Gradle 打包)
```

运行时链路：

1. **脚本与资源**：JSON 脚本位于 `<gameDir>/immersive_cinematics/scripts/`，图片、音频、视频、`.cube` LUT 与译文位于 `<gameDir>/immersive_cinematics/resource/`；作者可通过独立编辑器沉浸式编辑，编辑脚本产物仍为固定格式 JSON。
2. **服务端**：加载并严格校验脚本（未知字段立即报错）；求值内置触发器与可扩展的 `judgment`，处理条件组合、前置 `requires` 与连续性采样；向匹配玩家分发脚本，执行定时 `EVENT` 命令，维护多人跳过投票与每玩家触发事实的持久化。
3. **网络**：服务端与客户端同步播放、暂停、停止、投票与状态回执；零 MC 的 `api` 中定义观察者/监听契约，`core` 处理回执与状态逻辑。
4. **客户端**：相机管理与播放账本驱动多 `CAMERA` lane，渲染合成并叠加黑边、图片/视频/字幕与音频，应用 `ADJUST` 调色；相机离开玩家已加载区域时由虚拟相机中心保持区块与实体加载，不移动玩家本体；HUD 图层、输入屏蔽与跳过由客户端处理。
5. **编辑器契约**：`api/editor/*` 定义对外稳定合同（`EditorHostApi`、`EditorSessionApi`、`EditorPush`、`EditorPlaybackControl`、`EditorFlightControl` 等），编辑器宿主独立于本仓库；主模组通过 `EditorCarrier` 调度 `WEBUI` 与已注册的 `INGAME` 载体。

## 术语表（Glossary）

| 术语 | 含义 |
|---|---|
| IC | ImmersiveCinematics，本仓库；Minecraft 过场动画模组 |
| Script（脚本） | 单个 JSON 文件；顶层只允许 `meta` / `timeline` / `clips` / `rules` / `rule_bindings` / `paths` 六个键，严格白名单校验，未知字段立即失败 |
| `meta` | 脚本元数据：`id`（`^[a-zA-Z0-9_]{1,32}$`）、`name`、`author`、`triggers`、`play_mode`、`screen_layers`、`listener` 等；无格式版本号 |
| Track（轨道） | `timeline.tracks[]` 的轨道类型：`CAMERA`、`LETTERBOX`、`OVERLAY`、`AUDIO`、`EVENT`、`MOD_EVENT`（预留占位）、`ADJUST` |
| Clip（片段） | 挂在轨道上或独立 `clips[]` 下的时间单元；播放控制字段与 `objects` 分离，`objects.<稳定路径>` 下使用 `value` 或 `keyframes` |
| Keyframes / objects | 对象属性采用稳定路径拆分（如 `position.x`）；`value` 为静态值，`keyframes` 为按时间严格递增的采样；复合值须拆叶子 |
| Trigger（触发器） | 内置触发类型（如 `login`、`advancement`、`biome`、`item_use`、`all_of`、`any` 等）加可扩展 `judgment`；支持条件组合、`delay`、`repeatable`、`requires` 等 |
| Rule（规则） | `rules` / `rule_bindings` 定义的片段内响应规则（`if` / `until`），动作如 `camera_set`、`overlay_set`、`adjust_set`、`goto_clip`、`pause`、`resume`、`exit`、`play_sound`、`emit_command` |
| Continuity / 判定 | 服务端连续采样与状态判定机制，供触发器、前置依赖等条件组合复用 |
| `api` / `core` | 零 MC 依赖的纯 Java 契约层与核心层，可单独出 JAR；不得反向依赖 MC 或加载器 |
| Runtime | `runtimes/<mc版本>/`，每个 MC 版本独立的适配层（按版本命名，不跨版本共用）；当前启用 `mc-1.20.1`（1.20.1）与 `mc-1.21.1`（1.21.1） |
| Target | `targets/<loader>-<mc>/`，独立 Gradle 工程；由 `targets.json` 驱动并产出平台 JAR |
| `BaseCameraProvider` 例外 | 源码位于 `api/` 但引用 MC 的 `CameraState`，从 `:api` 编译排除并由 target 编入平台产物；不得移位或改签名 |
| AUI | 基于 ApricityUI 的游戏内编辑器载体；主模组只调度 `WEBUI` 与通过 `EditorCarrier` 注册的 `INGAME` 载体 |
| `EditorHostApi` / `EditorCarrier` | `api/editor/*` 对编辑器的稳定宿主契约；附属模组通过 `EditorCarrier` 注册游戏内载体 |
| `icdev` / devtools | `tools/devtools/` 的 Windows 11 游戏内测试工具（MCP server + CLI），支持起停服务端/客户端、发命令、截图、日志与诊断 |
| `dist/` | 统一构建产物目录，收集各层主 JAR |

## 文档索引

| 文档 | 内容 |
|---|---|
| [`README.md`](../README.md) / [`README_CN.md`](../README_CN.md) | 项目介绍、安装、快速开始、命令与键位、兼容性 |
| [`docs/SCRIPT_FORMAT.md`](SCRIPT_FORMAT.md) | 脚本字段级格式、Schema、轨道与对象定义 |
| [`docs/TRIGGER_TYPES.md`](TRIGGER_TYPES.md) | 触发器类型与条件说明 |
| [`docs/AI_SCRIPTING_GUIDE.md`](AI_SCRIPTING_GUIDE.md) | 编写/生成脚本的常见错误与要点 |
| [`docs/LUT_WORKFLOW.md`](LUT_WORKFLOW.md) | `.cube` LUT 的制作与使用 |
| [`docs/multi-version-architecture.md`](multi-version-architecture.md) | 单主干多版本/多加载器架构与目录约束 |
| [`docs/modules/README.md`](modules/README.md) | 模块文档索引（camera、script、trigger、network、editor、media、overlay、control、mixin、command、handler、client、util、core） |
| [`tools/devtools/README.md`](../tools/devtools/README.md) | 实机测试工具/ MCP 工具与命令说明 |
| `plans/` | 设计计划与归档（`plans/complete/<版本>/<轮次>/`） |

## 扩展指引

- **新增 MC 版本或加载器**：先读 `docs/multi-version-architecture.md`；在 `runtimes/` 增加**该 MC 版本独立的** runtime 目录（按版本命名，不跨版本共用），在 `targets/` 新建独立的 `<loader>-<mc>` Gradle 工程（含自身 Wrapper、settings/build、`sourceSets` 挂接 `api`、`core` 与该版本 runtime），在 `targets.json` 登记条目并启用；不要修改其它版本的 runtime，也不要按 MC 版本开长期分支。
- **改版本号或模组元信息**：只改根 `gradle.properties`。
- **改脚本格式或触发器**：同步更新 `docs/SCRIPT_FORMAT.md` / `docs/TRIGGER_TYPES.md` 及受影响模块文档，并确保 `api`/`core`/runtime/target 全链路一致。
- **查当前支持范围**：运行 `node scripts/build-target.mjs --list` 或查看 `targets.json`。
