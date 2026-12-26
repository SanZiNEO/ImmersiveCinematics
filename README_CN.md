# ImmersiveCinematics

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Version](https://img.shields.io/badge/version-0.4.0-blue.svg)](CHANGELOG.md)
[![Minecraft](https://img.shields.io/badge/Minecraft-1.20.1-green.svg)](https://www.minecraft.net/)
[![Loaders](https://img.shields.io/badge/loaders-Forge%20%7C%20Fabric-orange.svg)](https://github.com/SanZiNEO/ImmersiveCinematics/releases)

[English](README.md)

面向 Minecraft 1.20.1 整合包与地图作者的脚本驱动过场动画模组，支持 Forge 与 Fabric 双端一致运行。用一份 JSON 脚本就能编排多机位镜头、宽银幕黑边、电影级调色、图文与视频覆盖层、多语言字幕、空间音频、服务端命令和片段内条件规则；由服务端触发器按条件自动向目标玩家播放，全程不依赖指令方块或红石。

> **开发方式说明**：本项目的架构设计、脚本格式、行为契约与验收由作者主导，代码实现由 AI 编程助手协助完成。

## 实机演示

<p align="center">
  <img src="docs/media/four-seasons-honey-trigger.gif" alt="喝下蜂蜜瓶后触发过场动画，镜头从河边小屋平滑掠过河面" width="720" />
  <br />
  <em>由物品食用触发器（<code>item_consume</code>）启动的镜头推拉演示。</em>
</p>

<p align="center">
  <img src="docs/media/end-portal-trigger.gif" alt="激活并进入末地传送门后自动触发黑曜石柱群飞行巡览" width="720" />
  <br />
  <em>由维度切换触发器（<code>dimension_change</code>）衔接的末地开场巡览镜头。</em>
</p>

<p align="center">
  <img src="docs/media/end-multicamera.gif" alt="末地多机位演出：画中画同步展示末影龙与末影人，随后切入黑曜石柱群主镜头" width="720" />
  <br />
  <em>多机位画中画合成与镜头切换效果。</em>
</p>

---

## 目录

- [工作原理](#工作原理)
- [核心能力](#核心能力)
- [环境要求](#环境要求)
- [安装与构建](#安装与构建)
- [快速开始](#快速开始)
- [可视化编辑器与实时预览](#可视化编辑器与实时预览)
- [命令与快捷键](#命令与快捷键)
- [配置项](#配置项)
- [文档导航与开发者 API](#文档导航与开发者-api)
- [兼容性](#兼容性)
- [项目结构](#项目结构)
- [常见问题](#常见问题)
- [相关链接与反馈](#相关链接与反馈)
- [参与贡献](#参与贡献)
- [许可证](#许可证)

## 工作原理

整个演出链路分成清晰的三段，整合包作者按任务接入即可：

1. **编写脚本与素材**：把过场剧本写成 JSON 放进 `<游戏目录>/immersive_cinematics/scripts/`，把图片、音频、视频、`.cube` LUT 和多语言译文放进 `<游戏目录>/immersive_cinematics/resource/`；如果不想手写 JSON，可以用配套的可视化时间轴编辑器 [ImmersiveCinematicsEditor](https://github.com/SanZiNEO/ImmersiveCinematicsEditor) 编辑并实时预览。
2. **服务端判触发与下发**：服务端加载并静态校验全部脚本，持续监听 27 种触发条件与前置依赖；条件命中时把脚本分发给对应玩家，并在服务端按时间轴同步推进 `EVENT` 命令、多人跳过投票与持久化触发记录。
3. **客户端接管镜头与渲染**：客户端按轨道驱动多机位相机、后处理调色、覆盖层与空间音频；当镜头飞离玩家所在区块时，模组在不移动玩家、也不生成假人的前提下，通过原版虚拟相机中心维持镜头周围的区块与实体加载。

## 核心能力

### 统一脚本模型与七类轨道

每个过场动画对应一份 JSON 文件，顶层最多包含 `meta`、`timeline`、`clips`、`rules`、`rule_bindings`、`paths` 六个区块。脚本不设格式版本号，解析器按严格白名单校验字段形状，遇到未知字段或类型错误会一次报出全部问题。

| 轨道类型 | 职责 |
|---|---|
| `CAMERA` | 控制位置、朝向、光学参数、多机位合成与单路调色；每条轨道产出独立画面 lane。 |
| `LETTERBOX` | 宽银幕黑边，支持 `aspect_ratio` 画幅比与 `opacity` 透明度关键帧。 |
| `OVERLAY` | 颜色遮罩（纯色、线性/径向渐变、矩形/圆形裁切与五种混合模式）、PNG/GIF/JPG 图片、MP4/WebM/MKV 视频与 `@lang:` 多语言字幕。 |
| `AUDIO` | 播放原版声音事件或本地音频（支持 `ogg`、`wav`、`mp3`、`aac`、`flac`、`m4a`、`opus`、`wma`、`oga`、`ogx` 十种格式）。 |
| `EVENT` | 在时间轴指定时刻于服务端执行命令，支持 `&&` 命令链，执行权限为 4 级。 |
| `MOD_EVENT` | 为第三方模组预留的事件轨道；内置驱动为占位实现，不产生内置效果。 |
| `ADJUST` | 作用于最终合成画面的全局电影级调色轨道。 |

- 同轨片段允许重叠（后排片段叠在上方），单片段支持 `repeat` 与 `pingpong` 循环，脚本级宏循环支持 `repeat` 与 `pingpong`。
- 演出结束按**实际内容播完**判定（含分支跳转与有限循环次数），不再依赖固定 `total_duration`。
- 脚本支持最多 5 层子目录递归组织（路径用 `/` 分隔，命令中 `.json` 后缀可省略）。

### 镜头运镜、多机位与调色

- **六通道独立运镜**：`position`、`yaw`、`pitch`、`roll`、`fov`、`zoom` 各自打关键帧，按字段语义选用线性、角度、几何或阶跃插值。
- **路径与运动模型**：内置 11 种弧长参数化路径曲线与 11 种可组合数学运动模型（含阻尼弹簧 `spring`、惯性跟随 `inertia`、`cubic_bezier` 及 `chain` / `blend` 组合），附带 4 种可复现手持抖动模型。
- **统一点源与目标锁定**：位置基准、朝向基准与注视点统一支持玩家、固定坐标、就近方块、带 `type=` / NBT 过滤的实体选择器与结构中心，支持 `live` 实时跟随或 `snapshot` 首次定格，以及 `look_at_part` 部位瞄准与 `yaw_lock` / `pitch_lock` 单轴锁角。
- **非破坏覆盖链与逐通道过渡**：用 `modifier`（`add` / `multiply` / `replace`）按优先级给主相机叠加微调，或用 `suppress_modifiers` 整段跳过；镜头切换支持 `cut`、`morph`、逐通道 `transition_params` 与 `meta.camera_handoff`。
- **多机位与跨维度合成**：每条 `CAMERA` 轨道渲染为独立 lane，可组合 `opacity`、`source` / `dest` 裁切放置与矩形/圆形划像实现分屏和画中画；片段声明 `dimension` 后可在不传送玩家的情况下渲染另一维度画面。
- **电影级调色管线**：可挂载在 `ADJUST` 全局轨道或单个 `CAMERA` 片段上，全部参数支持关键帧动画。

<details>
<summary>展开查看完整路径曲线、运动模型与调色参数清单</summary>

- **11 种路径曲线**：`linear`、`bezier`、`rational_bezier`、`arc`、`ellipse`、`bspline`、`nurbs`、`catmull_rom`、`hermite`、`clothoid`、`fourier`。
- **11 种运动模型**：`linear`、`smoothstep`、`ease_in`、`ease_out`、`ease_in_out`、`cubic_bezier`、`exponential_smooth`、`spring`、`inertia`，以及 `chain` / `blend`（嵌套上限 8 层、单定义上限 32 节点）。
- **4 种手持抖动**：`perlin`、`perlin_axis`、`sine`、`trauma`。
- **完整调色项**：曝光、对比度、高光/阴影、白场/黑场、饱和度、自然饱和度、色温/色调、灰度、反相；R/G/B 通道增益与 3×3 通道混合矩阵（`mix_rr`–`mix_bb`）；完整 HSL、RGB 复合曲线、R/G/B 分通道曲线、六条达芬奇式色相/明暗/饱和曲线（`hv_h` / `hv_s` / `hv_l` / `lv_s` / `sv_s` / `sv_l`）、六色带微调；Lift / Gamma / Gain 三组逐通道色轮；`.cube` 3D LUT（含 `lut_strength` 与 `lut_input_gamma`）；`ADJUST` 混合模式（`normal` / `multiply` / `screen` / `soft_light` / `overlay`）与 `blend_amount`。

</details>

### 覆盖层、多语言字幕与空间音频

- **分辨率无关排版**：覆盖层位置和尺寸以 `meta.base_resolution`（默认 `1920×1080`）为基准缩放，切换窗口分辨率时构图保持一致。
- **文本本地化**：字幕 `text` 与 `meta.description` 支持 `@lang:<key>` 引用，译文统一存放在 `<游戏目录>/immersive_cinematics/resource/lang/<语言>.json`（回退顺序：当前语言 → `en_us` → 原样显示键名）。
- **视频与多格式流式音频**：在 `<游戏目录>/ffmpeg/` 放置 `ffmpeg` 与 `ffprobe` 后，即可播放 MP4/WebM/MKV 视频覆盖层，并将非 OGG 音频自动转码缓存为 Vorbis 流式播放。
- **相机听者模式**：设置 `meta.listener` 为 `camera` 时，世界环境音、生物声与相对定位音轨会按镜头位置与朝向遵循原版距离衰减规则采样。

### 服务端触发器、片段规则与播放控制

- **27 种内置触发器 + `judgment` 扩展点**：全部在服务端判定，支持 `all_of` / `any` 最多 8 层嵌套组合，支持 `delay`、`repeatable`、`on_enter`、`exit_buffer`、`poll_interval`、`continuity`（`sweep` / `dwell` / `window`）以及 `requires` 前置脚本条件。玩家持久化触发记录保存在 `<存档目录>/immersive_cinematics/trigger_state/<uuid>.snbt`。
- **片段内条件规则（`rules`）**：支持 `if` 持续监听与 `until` 挂起等待（可配 `once`、`cooldown`、`dwell`、`timeout`），触发 `camera_set`、`overlay_set`、`adjust_set`、`goto_clip`、`pause`、`resume`、`exit`、`play_sound` 及受限频与权限上限约束的 `emit_command`。
- **多脚本协调与观影体验**：`meta.play_mode` 控制跨脚本并发关系（`parallel` / `exclusive` / `interruptible`），搭配优先级队列接播；支持长按 **C** 跳过投票、**Ctrl+P** 强制退出、键鼠与生物 AI 屏蔽、单人暂停同步，以及 Forge / Fabric 行为一致的 15 个规范 `meta.screen_layers` HUD 白名单控制。

<details>
<summary>展开查看 27 种内置触发器列表</summary>

`login` · `advancement` · `xp` · `observation` · `inventory` · `location` · `biome` · `dimension_change` · `dimension` · `structure` · `entity_kill` · `entity_interact` · `block_interact` · `item_on_interact` · `item_craft` · `item_use` · `item_consume` · `item_release` · `item_instant_use` · `item_use_interrupt` · `item_pickup` · `item_drop` · `gamestage` · `death` · `facing` · `all_of` · `any`（外加常驻第三方扩展类型 `judgment`）。

</details>

## 环境要求

- **Minecraft**：`1.20.1`
- **Java**：`17` 及以上
- **模组加载器**：
  - **Forge**：`47.x` 及以上（基于 `47.4.16` 构建，无其他必选模组依赖）
  - **Fabric**：Fabric Loader `0.16.10` 及以上，并安装 **Fabric API**（`0.92.9+1.20.1` 或兼容版本）
- **多人联机**：客户端与服务端均需安装本模组。
- **可选 FFmpeg**：如果脚本使用 MP4/WebM/MKV 视频覆盖、非 OGG 音频格式或 H.264 实时预览编码，将 `ffmpeg.exe` 与 `ffprobe.exe`（或对应系统可执行文件）直接放入 `<游戏目录>/ffmpeg/`；模组不会读取系统 `PATH`。
- **源码构建工具**（仅开发构建需要）：JDK `17` 与 Node.js `20` 及以上（用于运行统一构建调度脚本 `scripts/build-target.mjs`）。

## 安装与构建

### 从发布包安装

1. 前往 [GitHub Releases](https://github.com/SanZiNEO/ImmersiveCinematics/releases)、[Modrinth](https://modrinth.com/mod/immersivecinematics) 或 [CurseForge](https://www.curseforge.com/minecraft/mc-mods/immersive-cinematics) 下载对应加载器的 `1.20.1` JAR 文件（`ImmersiveCinematics-forge-1.20.1-0.4.0.jar` 或 `ImmersiveCinematics-fabric-1.20.1-0.4.0.jar`）。
2. 将 JAR 放入客户端与服务端的 `mods/` 目录；如果使用 Fabric，同时放入 Fabric API。
3. 启动一次游戏生成目录后，把 JSON 脚本放入 `<游戏目录>/immersive_cinematics/scripts/`，把媒体与翻译资源放入 `<游戏目录>/immersive_cinematics/resource/`。

> **从 `0.3.5` 升级说明**：`0.4.0` 移除了旧字段 `position.up_axis`、`position.relative_origin` 与 `look_at_target` 对象形态，以及 `meta.version` 与 `timeline.total_duration`。升级后执行 `/icinematics validate <脚本>` 即可一次性定位所有需迁移的旧字段，写法参考 [`docs/SCRIPT_FORMAT.md`](docs/SCRIPT_FORMAT.md)。

### 从源码构建

仓库采用统一目标矩阵 [`targets.json`](targets.json) 与构建调度器 [`scripts/build-target.mjs`](scripts/build-target.mjs)。在装有 JDK 17 与 Node.js 20+ 的环境中运行：

```text
git clone https://github.com/SanZiNEO/ImmersiveCinematics.git
cd ImmersiveCinematics
node scripts/build-target.mjs --list
node scripts/build-target.mjs all
```

如果系统默认 `JAVA_HOME` 不是 JDK 17，先设置环境变量 `JAVA_HOME_17`（或 `JAVA_HOME`）指向 JDK 17 安装目录再执行。构建完成后，全部主 JAR 会收集至 `dist/`：

- `dist/ImmersiveCinematics-api-0.4.0.jar`（零 MC 依赖契约包）
- `dist/ImmersiveCinematics-core-0.4.0.jar`（零 MC 依赖核心包）
- `dist/ImmersiveCinematics-forge-1.20.1-0.4.0.jar`（Forge 1.20.1 模组包）
- `dist/ImmersiveCinematics-fabric-1.20.1-0.4.0.jar`（Fabric 1.20.1 模组包）

你也可以按需单独构建某一层或进入具体 target 目录启动开发客户端：

```text
# 只构建纯 Java :api 与 :core
node scripts/build-target.mjs core

# 只构建 Forge 或 Fabric 1.20.1
node scripts/build-target.mjs forge-1.20.1
node scripts/build-target.mjs fabric-1.20.1

# 启动对应 target 的开发环境客户端（示例：Fabric 1.20.1）
cd targets/fabric-1.20.1
./gradlew runClient
```

## 快速开始

将下面的最小脚本保存为 `<游戏目录>/immersive_cinematics/scripts/welcome.json`：

```json
{
  "meta": {
    "id": "welcome",
    "name": "Welcome",
    "author": "Your Name",
    "triggers": [
      { "id": "on_login", "type": "login", "delay": 1.0, "conditions": {} }
    ]
  },
  "timeline": {
    "tracks": [
      {
        "type": "CAMERA",
        "clips": [
          {
            "start_time": 0.0,
            "duration": 6.0,
            "objects": {
              "position.x": { "keyframes": [ { "time": 0.0, "value": 5 }, { "time": 6.0, "value": 0 } ] },
              "position.y": { "value": 2 },
              "position.z": { "keyframes": [ { "time": 0.0, "value": 3 }, { "time": 6.0, "value": -5 } ] },
              "yaw":        { "keyframes": [ { "time": 0.0, "value": 90 }, { "time": 6.0, "value": 0 } ] },
              "pitch":      { "keyframes": [ { "time": 0.0, "value": 5 }, { "time": 6.0, "value": 10 } ] }
            }
          }
        ]
      }
    ]
  }
}
```

进入世界后在聊天栏依次运行重载、校验与播放：

```text
/icinematics reload
/icinematics validate welcome
/icinematics play welcome
```

预期结果：`/icinematics validate welcome` 提示校验通过且无错误；`/icinematics play welcome` 会在 6 秒内驱动镜头从玩家相对位置 `(5, 2, 3)` 平滑推进至 `(0, 2, -5)`；重新登录世界 1 秒后也会自动触发该过场。更多完整示例脚本见 [`cinematics/`](cinematics/) 目录。

## 可视化编辑器与实时预览

如果不想手写 JSON，可以搭配独立仓库 [ImmersiveCinematicsEditor](https://github.com/SanZiNEO/ImmersiveCinematicsEditor) 使用。该仓库基于同一套 WebUI 源码提供两种宿主形态，主模组 JAR 本身不捆绑编辑器界面：

- **独立桌面版 WebUI 编辑器（推荐）**：独立的 Windows 桌面应用。在游戏内按 **F6** 启动主模组的本机 WebSocket 预览服务（仅监听 `127.0.0.1:8765`，带 Origin 白名单与单次会话随机 token），桌面编辑器连上后即可获得 1920×1080 60fps 实时画面推流（装有 FFmpeg 时走 H.264，否则自动回退 RGBA）、时间轴逐帧同步、注册表与附近实体查询、脚本即时推送及 **F7** 飞行取景。
- **游戏内 WebView2 编辑器附属模组（可选）**：针对 ApricityUI 支持的 MC 版本（当前为 Forge 1.20.1）提供的可选附属模组，经 `EditorHostApi` / `EditorCarrier` 接口直接接入主模组进程内端点（需 Windows x64 与 WebView2 Runtime）；未安装或环境不支持时可直接使用独立桌面版。

在实时预览中，`EVENT` 轨道命令按当前玩家自身权限执行；正式播放时由服务端按 4 级权限执行。

## 命令与快捷键

### 服务端命令

命令中的 `<脚本>` 为 `immersive_cinematics/scripts/` 下的相对路径（`/` 分隔，`.json` 后缀可省略）；`stop` 同时也接受脚本的 `meta.id`。

| 命令 | 权限 | 说明 |
|---|---|---|
| `/icinematics play <脚本> [玩家]` | op 2 | 为自己或目标玩家（支持 `@a`、`@p` 与玩家名）播放脚本。 |
| `/icinematics stop [脚本] [玩家]` | 0 | 停止指定脚本或全部活跃演出。 |
| `/icinematics reload` | op 2 | 从磁盘重新加载脚本并重建服务端触发器。 |
| `/icinematics validate <脚本>` | op 2 | 静态校验脚本并一次输出全部格式与引用错误。 |

### 客户端命令

| 命令 | 说明 |
|---|---|
| `/icinematics_export_schema` | 导出当前版本的完整脚本 Schema 至 `<游戏目录>/immersive_cinematics/exports/schema.json`。 |

### 快捷键

| 按键 | 功能 |
|---|---|
| 长按 **C** | 演出播放期间投出跳过票（长按时长由 `skipHoldThresholdMs` 控制）。 |
| **Ctrl+P** | 强制退出当前演出。 |
| **F6** | 打开编辑器入口（未装游戏内编辑器时启动本地 WebSocket 服务并进入实时预览屏）。 |
| **F7** | 退出飞行取景模式。 |
| **=** / **-** | 飞行取景模式下调节 FOV。 |
| **]** / **[** | 飞行取景模式下调节缩放（Zoom）。 |
| **Q** / **E** | 飞行取景模式下左右滚转（Roll）。 |
| **R** / **C** | 飞行取景模式下切换模式或重置光学参数（FOV、Zoom、Roll）。 |

## 配置项

可在游戏内配置界面（Forge 模组列表配置入口或 Fabric 暂停菜单入口）修改常用项，或直接编辑配置文件：

- **Forge**：`config/immersive_cinematics-common.toml`
- **Fabric**：`config/immersive_cinematics.json`

| 字段 | 默认值 | 说明 |
|---|---|---|
| `editorEnabled` | `true` | 客户端编辑器总开关；关闭后不加载预览服务、快捷键与画面捕获。 |
| `skipHoldThresholdMs` | `3000` | 长按跳过键的判定时长（毫秒，范围 `500`–`10000`）。 |
| `showSkipHud` | `true` | 播放期间是否显示跳过提示 HUD。 |
| `skipVoteRatio` | `100` | 多人观看时跳过演出所需投票比例（`10`–`100`）。 |
| `skipHudX` / `skipHudY` | `95` / `90` | 跳过长按提示中心在屏幕上的坐标百分比（`0`–`100`）。 |
| `voteHudX` / `voteHudY` | `50` / `90` | 跳过票数文本中心在屏幕上的坐标百分比（`0`–`100`）。 |
| `ruleCommandPermissionLevel` | `2` | 规则动作 `emit_command` 的权限上限（`0`–`4`），脚本不可突破。 |
| `cameraCenterReportInterval` | `5` | 虚拟相机区块加载中心的上报间隔（tick）。 |
| `triggerPollIntervalLocation` | `20` | `location` 触发器默认轮询间隔（tick）。 |
| `triggerPollIntervalBiome` | `40` | `biome` 触发器默认轮询间隔（tick）。 |
| `triggerPollIntervalInventory` | `20` | `inventory` 触发器默认轮询间隔（tick）。 |
| `triggerPollIntervalStructure` | `20` | `structure` 触发器默认轮询间隔（tick）。 |
| `triggerPollIntervalGamestage` | `20` | `gamestage` 触发器默认轮询间隔（tick）。 |
| `debugLogging` | `false` | 是否输出详细调试日志。 |

## 文档导航与开发者 API

### 专题文档

| 文档 | 适用对象与内容 |
|---|---|
| [`docs/SCRIPT_FORMAT.md`](docs/SCRIPT_FORMAT.md) | 完整脚本 `objects` 格式参考、全字段类型、默认值与移除字段对照。 |
| [`docs/TRIGGER_TYPES.md`](docs/TRIGGER_TYPES.md) | 27 种内置触发器与 `judgment` 条件参数、连续性判定与前置依赖说明。 |
| [`docs/AI_SCRIPTING_GUIDE.md`](docs/AI_SCRIPTING_GUIDE.md) | 面向自动化工具或 AI 生成脚本的避坑指南与校验口径。 |
| [`docs/LUT_WORKFLOW.md`](docs/LUT_WORKFLOW.md) | 截图取样、达芬奇调色与导出 `.cube` 3D LUT 的工作流。 |
| [`docs/multi-version-architecture.md`](docs/multi-version-architecture.md) | 双维护线（`main` Java 17 + `legacy-java8` Java 8）多版本架构设计与版本演进路线。 |
| [`docs/modules/README.md`](docs/modules/README.md) | 按代码模块整理的内部能力索引与源码位置对照。 |

### 模组扩展接口

`api/` 模块提供零 MC 依赖的稳定契约，配合运行时入口向第三方模组开放四组能力：

- **脚本播放与观察（`PlaybackApi` / `ServerPlaybackApi`）**：服务端可通过 `ServerPlaybackApi` 向玩家分发并触发脚本；客户端除 `play(scriptId, instanceId)` 外，还提供 `playJson(scriptJson, instanceId)` 直接用本地 JSON 起播、`registerScriptProvider(ClientScriptProvider)` 注册自定义脚本源，以及 `registerObserver(PlaybackObserver)` 监听包含编辑器预览在内的完整播放生命周期。
- **核心扩展 SPI（`ImmersiveCinematicsApi`）**：支持注册自定义轨道类型与播放器（`TrackSchema` / `TrackPlayer`）、路径曲线、数学运动模型、自定义触发判定（`Judgment`）以及自定义相机底盘与修改器（`BaseCameraProvider` / `CameraModifier`）。
- **服务端事实查询（`ServerFactsApi`）**：读取或写入玩家持久化的触发器与播放历史事实。
- **编辑器宿主契约（`api/editor/*`）**：`EditorHostApi`、`EditorSessionApi`、`EditorFrameSource` 与 `EditorCarrier` 供外部编辑器或附属模组接入实时预览与飞控。

## 兼容性

| 维度 | 支持情况 |
|---|---|
| Forge 与 Fabric | 共用同一套 `api/`、`core/` 与 `runtimes/mc-1.20.1/`，播放行为与 `screen_layers` 在两端一致。 |
| 1.12.2 Forge（`legacy-java8`） | 位于 `legacy-java8` 维护线，共享 `api/`、`core/` 以 Java 8 为基线；`main` 主线保持 Java 17，不包含 1.12.2 target。 |
| Sodium / Rubidium / Embeddium | 单机位、多机位与跨维度演出均由优化模组自身的渲染管线处理；仅 **极佳（Fabulous）** 画质下会跳过跨维度相机 lane。 |
| Iris / Oculus 光影 | 每路相机的光影状态与时域历史独立隔离，游戏内切换光影包后无需重启客户端。 |
| 单人暂停 | 游戏暂停时演出时钟自动冻结，恢复后从原位继续播放。 |

## 项目结构

```text
ImmersiveCinematics/
├── api/                     Java 8 兼容零 MC 依赖对外契约（SPI、播放与编辑器接口；legacy-java8 分支基线）
├── core/                    Java 8 兼容零 MC 依赖核心逻辑（数学、过渡、脚本模型、Schema、触发连续性）
├── runtimes/
│   ├── mc-1.12/             MC 1.12.2 运行时（相机、渲染、Mixin、触发器、媒体、本地预览服务）
│   ├── mc-1.20.1/           MC 1.20.1 运行时（相机、渲染、Mixin、触发器、媒体、本地预览服务）
│   └── mc-1.21.1/           MC 1.21.1 运行时（相机、渲染、Mixin、触发器、媒体、本地预览服务）
├── targets/
│   ├── forge-1.12.2/        独立 Forge 1.12.2 Gradle 工程（加载器入口、网络、配置与 HUD 适配）
│   ├── forge-1.20.1/        独立 Forge 1.20.1 Gradle 工程（加载器入口、网络、配置与 HUD 适配）
│   ├── fabric-1.20.1/       独立 Fabric 1.20.1 Gradle 工程（加载器入口、网络、配置与 HUD 适配）
│   ├── neoforge-1.21.1/     独立 NeoForge 1.21.1 Gradle 工程（加载器入口、网络、配置与 HUD 适配）
│   └── fabric-1.21.1/       独立 Fabric 1.21.1 Gradle 工程（加载器入口、网络、配置与 HUD 适配）
├── targets.json             统一构建目标矩阵清单（加载器、MC 版本、JDK 与启用状态）
├── scripts/                 统一构建调度器（build-target.mjs，按矩阵编译并收集主 JAR 至 dist/）
├── docs/                    脚本手册、触发器参考、AI 编写指南、LUT 工作流、架构与模块文档
├── cinematics/              演示脚本、测试夹具与示例音频素材
└── tools/                   内部开发调试工具（不打包进模组 JAR）
```

## 常见问题

| 问题 | 原因 | 解决方法 |
|---|---|---|
| 视频覆盖层不显示、非 OGG 音频报错或预览回退为 RGBA | `<游戏目录>/ffmpeg/` 下缺少 FFmpeg 可执行文件。 | 将 `ffmpeg.exe` 与 `ffprobe.exe`（或对应系统可执行文件）直接放到 `<游戏目录>/ffmpeg/`。 |
| 跨维度相机画面空白或被跳过 | 游戏画质设为 **极佳（Fabulous）**，或目标维度尚未就绪。 | 将画质切为 **高品质（Fancy）**；若目标维度尚未就绪，等待其加载完成。 |
| 从 `0.3.5` 升级后旧脚本加载失败 | 脚本包含已移除字段（`position.up_axis`、`position.relative_origin`、`look_at_target` 对象形态、`meta.version` 或 `timeline.total_duration`）。 | 运行 `/icinematics validate <脚本>` 查看精确报错字段，按 [`docs/SCRIPT_FORMAT.md`](docs/SCRIPT_FORMAT.md) 替换为新写法。 |
| 按下 **F6** 没有反应 | 配置项 `editorEnabled` 已关闭，或正处于关闭预览屏后的 500 毫秒冷却期。 | 在配置界面或配置文件中开启 `editorEnabled`，关闭预览屏后稍等半秒再按。 |
| 规则动作 `emit_command` 提示权限不足 | 规则命令受服务端 `ruleCommandPermissionLevel`（默认 `2`）上限约束。 | 调高服务端配置中的 `ruleCommandPermissionLevel`，或改用 4 级权限的 `EVENT` 轨道。 |

## 相关链接与反馈

- [配套编辑器仓库（桌面版 WebUI 与游戏内附属模组）](https://github.com/SanZiNEO/ImmersiveCinematicsEditor)
- [更新日志](CHANGELOG.md)
- [问题反馈（Issues）](https://github.com/SanZiNEO/ImmersiveCinematics/issues)

## 参与贡献

1. Fork 本仓库并从 `main` 创建新分支。
2. 完成修改后，在本地执行 `node scripts/build-target.mjs all` 确认 `:api`、`:core`、Forge 1.20.1 与 Fabric 1.20.1 全部编译通过。
3. 提交 Pull Request，说明改动内容、影响范围与实机验证方式。
4. 涉及较大架构调整、公开 API 或脚本格式变更时，先提交 Issue 对齐方案。

## 许可证

MIT License，详见 [`LICENSE`](LICENSE)。
