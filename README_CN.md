# ImmersiveCinematics

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Minecraft](https://img.shields.io/badge/Minecraft-1.20.1-green.svg)](https://www.minecraft.net/)
[![Loaders](https://img.shields.io/badge/loaders-Forge%20%7C%20Fabric-orange.svg)](https://github.com/SanZiNEO/ImmersiveCinematics/releases)

[English](README.md)

面向 Minecraft 1.20.1 整合包与地图作者的脚本驱动过场动画模组。编写 JSON 脚本，即可编排多机位镜头、宽银幕黑边、电影级调色、画面覆盖层、空间音频、服务端命令和片段内条件规则，由服务端触发器按条件自动向对应玩家播放，全程不需要指令方块或红石。

> **开发方式说明**：本项目的架构设计、脚本格式、行为约定与验收由作者主导，代码实现由 AI 编程助手协助完成。

## 实机演示

<p align="center">
  <img src="docs/media/four-seasons-honey-trigger.gif" alt="喝下蜂蜜瓶后触发过场动画，镜头从河边小屋平滑掠过河面" width="720" />
  <br />
  <em>由物品食用触发器（<code>item_consume</code>）启动的镜头推拉演示。</em>
</p>

<p align="center">
  <img src="docs/media/end-portal-trigger.gif" alt="激活并进入末地传送门后自动触发黑曜石柱群飞行巡览" width="720" />
  <br />
  <em>通过维度切换触发器衔接的末地开场巡览镜头。</em>
</p>

<p align="center">
  <img src="docs/media/end-multicamera.gif" alt="末地多机位演出：画中画同步展示末影龙与末影人，随后切入黑曜石柱群主镜头" width="720" />
  <br />
  <em>多机位画中画合成与镜头切换效果。</em>
</p>

---

## 目录

- [核心特性](#核心特性)
- [环境要求](#环境要求)
- [安装与构建](#安装与构建)
- [快速开始](#快速开始)
- [命令与快捷键](#命令与快捷键)
- [配置项](#配置项)
- [独立编辑器与实时预览](#独立编辑器与实时预览)
- [兼容性](#兼容性)
- [项目结构](#项目结构)
- [构建与测试](#构建与测试)
- [常见问题](#常见问题)
- [相关链接与反馈](#相关链接与反馈)
- [参与贡献](#参与贡献)
- [许可证](#许可证)

## 核心特性

### 脚本结构与七类轨道

每个过场动画对应一个 JSON 文件，顶层包含 `meta`、`timeline`、`clips`、`rules`、`rule_bindings`、`paths` 六个区块。脚本不设格式版本号，遇到未定义字段会直接报错拦截。

模组内置七种轨道类型（并开放 `TrackRegistry` 供其他模组扩展）：

| 轨道 | 用途 |
|---|---|
| `CAMERA` | 控制相机位置、朝向、光学参数、多机位合成与单路调色；每条轨道独立产出一条画面 lane。 |
| `LETTERBOX` | 宽银幕黑边，支持对画幅比（`aspect_ratio`）和透明度（`opacity`）打关键帧。 |
| `OVERLAY` | 颜色覆盖（纯色、线性/径向渐变、矩形/圆形遮罩与五种混合模式）、PNG/GIF/JPG 图片、MP4/WebM/MKV 视频层及多语言字幕。 |
| `AUDIO` | 播放原版声音事件或本地音频文件（支持 `ogg`、`wav`、`mp3`、`aac`、`flac`、`m4a`、`opus`、`wma`、`oga`、`ogx` 十种格式）。 |
| `EVENT` | 在时间轴指定时刻于服务端执行命令，支持 `&&` 命令链，执行权限为 4 级。 |
| `MOD_EVENT` | 为第三方模组预留的事件轨道格式；内置播放器目前为占位实现，不产生内置效果。 |
| `ADJUST` | 作用于最终合成画面的全局调色轨道。 |

同一轨道允许片段重叠，后排列的片段叠在上方。单个片段支持 `repeat` 与 `pingpong` 循环，脚本级宏循环支持 `repeat`。脚本结束按实际内容播完判定，不再依赖固定的 `total_duration` 字段。

脚本从 `<游戏目录>/immersive_cinematics/scripts/` 递归加载（最多 5 层子目录，路径使用 `/` 分隔，`.json` 后缀可省）；图片、音频、视频、`.cube` LUT 和译文文件统一从 `<游戏目录>/immersive_cinematics/resource/` 加载。

### 相机、路径与运动模型

- **六通道独立关键帧**：`position`、`yaw`、`pitch`、`roll`、`fov`、`zoom`，按字段类型使用 `LINEAR`、`ANGLE`、`GEOMETRIC`、`STEP` 插值。
- **十一种路径曲线**：支持 `linear`、`bezier`、`rational_bezier`、`arc`、`ellipse`、`bspline`、`nurbs`、`catmull_rom`、`hermite`、`clothoid`、`fourier`，结合弧长参数化保证过弯速度均匀。
- **十一种运动模型**：`linear`、`smoothstep`、`ease_in`、`ease_out`、`ease_in_out`、`cubic_bezier`、`exponential_smooth`、`spring`、`inertia`，并可通过 `chain` 与 `blend` 自由组合（最多嵌套 8 层、单定义上限 32 节点）。
- **统一点源与坐标偏移**：位置基准、朝向基准和连线端点均支持玩家、固定坐标、就近方块（`block:<方块ID>[:<半径>]`）、实体选择器（`@…` / `uuid:…`）及结构中心五种来源，支持 `live` 逐帧跟随或 `snapshot` 首次定格，并可叠加世界轴或基准坐标系偏移。
- **注视目标与轴向锁定**：可注视玩家、实体（支持 `look_at_part` 瞄准包围盒百分比部位）、坐标、方块或结构；支持用 `yaw_lock` 和 `pitch_lock` 锁定单轴世界角。
- **精细实体选择器**：支持 `@a`、`@p`、`@r`、`@e[…]` 搭配 `type=` 与 NBT 过滤，可配置刷新间隔、目标存活切换策略、参考锚点（`camera`、`player`、`target`、`origin`）以及按调用点单独覆盖。
- **覆盖链与逐通道过渡**：通过 `modifier`（`add` / `multiply` / `replace`，按优先级叠加）非破坏性微调主相机，或用 `suppress_modifiers` 整段跳过；镜头切换支持 `cut`、`morph`、逐通道 `transition_params`（`blend` / `hold` / `cut`）、`transition_curve`、`transition_interrupt` 与 `meta.camera_handoff`。
- **手持镜头抖动**：内置 `perlin`、`perlin_axis`、`sine` 与冲击型 `trauma` 四种可复现噪声模型。

### 多机位合成与跨维度画面

每条 `CAMERA` 轨道都会渲染为独立画面 lane。你可以通过每路透明度（`opacity`）、取材/落位区域（`source` / `dest`）以及矩形或圆形划像遮罩（`mask_shape`），将多个视角合成为分屏或画中画。

相机片段还可以指定 `dimension`，在不传送玩家的前提下将另一个维度的地形与初始实体渲染进次级画面。

### 电影级调色

调色既可写在 `ADJUST` 轨道上作用于整幅合成画面，也可直接写在 `CAMERA` 片段上单独修饰某一路画面。所有参数均支持关键帧动画：

- 曝光、对比度、高光与阴影、白场与黑场、饱和度、自然饱和度、色温、色调、灰度与反相。
- R/G/B 通道增益与 3×3 通道混合矩阵（`mix_rr` 至 `mix_bb`）。
- 完整 HSL、RGB 复合曲线、R/G/B 分通道曲线、六条达芬奇式色相/明暗/饱和曲线（`hv_h`、`hv_s`、`hv_l`、`lv_s`、`sv_s`、`sv_l`）以及六色带微调。
- Lift / Gamma / Gain 三组逐通道色轮（`lift_r` 至 `gain_b`）。
- `.cube` 3D LUT 导入，支持 `lut_strength` 强度渐变与 `lut_input_gamma` 输入域纠偏。
- `ADJUST` 混合模式（`normal`、`multiply`、`screen`、`soft_light`、`overlay`）与关键帧混合强度 `blend_amount`。

### 覆盖层、多语言字幕与空间音频

- **分辨率无关排版**：覆盖层位置与尺寸以 `meta.base_resolution`（默认 `1920×1080`）为基准缩放，不同窗口分辨率下构图一致。
- **字幕与描述本地化**：字幕 `text` 与脚本 `meta.description` 支持 `@lang:<key>` 引用，译文集中存放在 `<游戏目录>/immersive_cinematics/resource/lang/<语言>.json`（缺失时按当前语言 → `en_us` → 原样显示键名回退）。
- **视频层与多格式流式音频**：在 `<游戏目录>/ffmpeg/` 放入 `ffmpeg` 与 `ffprobe` 后，即可在 `OVERLAY` 中播放 MP4/WebM/MKV 视频，并将非 OGG 音频自动转码缓存为 Vorbis 流式播放，避免大音频整段占满内存。
- **相机听者模式**：设置 `meta.listener` 为 `camera` 后，环境音、生物声与脚步声按镜头位置、朝向及原版距离衰减规则采样。

### 服务端触发器与片段规则

触发器全部在服务端判定，内置 **27 种具名类型**，并常驻 `judgment` 供第三方模组扩展判定条件：

`login` · `advancement` · `xp` · `observation` · `inventory` · `location` · `biome` · `dimension_change` · `dimension` · `structure` · `entity_kill` · `entity_interact` · `block_interact` · `item_on_interact` · `item_craft` · `item_use` · `item_consume` · `item_release` · `item_instant_use` · `item_use_interrupt` · `item_pickup` · `item_drop` · `gamestage` · `death` · `facing` · `all_of` · `any`（以及 `judgment`）

- 支持 `all_of` 与 `any` 多层嵌套组合（最多 8 层）。
- 支持 `delay`、`repeatable`、`on_enter`、`exit_buffer`、`poll_interval`（按触发器 → 脚本 → 类型默认逐级回落）、`continuity`（`sweep` / `dwell` / `window` 连续性判定）以及 `requires` 前置脚本条件（`script_started`、`script_completed`、`script_played` 等）。
- 每位玩家的持久化触发记录由服务端写入 `<存档目录>/immersive_cinematics/trigger_state/<uuid>.snbt`。
- 支持在脚本/片段上挂载 `rules`（`if` 持续监听与 `until` 挂起等待，支持 `once`、`cooldown`、`dwell`、`timeout`），在演出中途触发 `camera_set`、`overlay_set`、`adjust_set`、`goto_clip`、`pause`、`resume`、`exit`、`play_sound` 及受限频与权限上限保护的 `emit_command`。

### 播放控制与虚拟相机世界加载

- **并发与排队**：`meta.play_mode` 支持 `parallel`（默认并行）、`exclusive`（独占并让其他脚本排队）和 `interruptible`（允许被新脚本顶替）；`meta.interruptible`（默认 `true`）控制同一脚本重复触发时的打断行为。排队脚本按 `priority` 降序及先来先服务依次接播。
- **观看体验控制**：长按 **C** 发起跳过投票、**Ctrl+P** 强制退出；支持键鼠输入屏蔽、生物 AI 目标清理、单人暂停同步，以及 Forge/Fabric 行为一致的 15 个规范 `meta.screen_layers` HUD 层显隐控制。
- **远离玩家的区域加载**：镜头飞离玩家所在区块时，模组不移动玩家、也不生成假玩家，而是将相机坐标作为虚拟区块中心交给原版区块追踪系统加载区块与实体，演出结束后自动归位。

## 环境要求

- **Minecraft**：`1.20.1`
- **Java**：`17` 及以上
- **加载器**：
  - **Forge**：`47.x` 及以上（基于 `47.4.16` 构建，无额外必选模组依赖）
  - **Fabric**：Fabric Loader `0.16.10` 及以上，需安装 **Fabric API**（`0.92.9+1.20.1` 或兼容版本）
- **多人联机**：客户端与服务端均需安装本模组。
- **可选 FFmpeg**：仅在使用 MP4/WebM/MKV 视频覆盖、非 OGG 格式音频或 H.264 编辑器预览流时需要。将 `ffmpeg.exe` 与 `ffprobe.exe`（或对应系统可执行文件）直接放入 `<游戏目录>/ffmpeg/`；模组不会读取系统 `PATH`。

## 安装与构建

### 从发布包安装

1. 前往 [GitHub Releases](https://github.com/SanZiNEO/ImmersiveCinematics/releases)、[Modrinth](https://modrinth.com/mod/immersivecinematics) 或 [CurseForge](https://www.curseforge.com/minecraft/mc-mods/immersive-cinematics) 下载对应加载器的 `1.20.1` jar 文件。
2. 将 jar 放入客户端与服务端的 `mods/` 目录（Fabric 端同时放入 Fabric API）。
3. 启动一次游戏后，把脚本放入 `<游戏目录>/immersive_cinematics/scripts/`，把媒体与翻译资源放入 `<游戏目录>/immersive_cinematics/resource/`。

### 从源码构建

需要 JDK 17 环境：

```text
git clone https://github.com/SanZiNEO/ImmersiveCinematics.git
cd ImmersiveCinematics
./gradlew build
```

构建产物位于 `fabric/build/libs/` 和 `forge/build/libs/`。

## 快速开始

将下面的最小示例保存为 `<游戏目录>/immersive_cinematics/scripts/welcome.json`：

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

进入游戏后依次执行重载、校验与播放测试：

```text
/icinematics reload
/icinematics validate welcome
/icinematics play welcome
```

预期结果：`/icinematics validate welcome` 提示校验通过且无错误，`/icinematics play welcome` 会驱动镜头在 6 秒内从玩家相对偏移 `(5, 2, 3)` 平滑移动至 `(0, 2, -5)`；玩家登录世界 1 秒后也会自动触发该动画。

更多演示脚本与测试样例可参考仓库内的 [`cinematics/`](cinematics/) 目录。

## 命令与快捷键

### 服务端命令

脚本路径相对 `immersive_cinematics/scripts/`，`.json` 后缀可省略。

| 命令 | 权限 | 说明 |
|---|---|---|
| `/icinematics play <脚本> [玩家]` | op 2 | 为自己或指定目标（支持 `@a`、`@p` 与玩家名）播放脚本。 |
| `/icinematics stop [脚本] [玩家]` | 0 | 停止播放；省略 `<脚本>` 时停止当前所有演出。 |
| `/icinematics reload` | op 2 | 从磁盘重新加载脚本并重建服务端触发器。 |
| `/icinematics validate <脚本>` | op 2 | 静态校验脚本并一次输出全部格式与引用问题。 |

### 客户端命令

| 命令 | 说明 |
|---|---|
| `/icinematics_export_schema` | 将当前版本的脚本 schema 导出至 `<游戏目录>/immersive_cinematics/exports/schema.json`。 |

### 快捷键

| 按键 | 功能 |
|---|---|
| 长按 **C** | 演出播放期间投出跳过票（长按时长由 `skipHoldThresholdMs` 控制）。 |
| **Ctrl+P** | 强制退出当前演出。 |
| **F6** | 启动本地编辑器 WebSocket 服务并打开实时预览屏。 |
| **F7** | 退出飞行取景模式。 |
| **=** / **-** | 飞行取景模式下调节 FOV。 |
| **]** / **[** | 飞行取景模式下调节缩放（Zoom）。 |
| **Q** / **E** | 飞行取景模式下左右滚转（Roll）。 |
| **R** / **C** | 飞行取景模式下切换模式或重置光学参数（FOV、Zoom、Roll）。 |

## 配置项

你可以在游戏内配置界面（Forge 模组列表配置入口或 Fabric 暂停菜单按钮）修改常用项，或直接编辑配置文件：

- **Forge**：`config/immersive_cinematics-common.toml`
- **Fabric**：`config/immersive_cinematics.json`

| 字段 | 默认值 | 说明 |
|---|---|---|
| `editorEnabled` | `true` | 客户端编辑器总开关；关闭后不加载预览服务、快捷键与画面捕获。 |
| `skipHoldThresholdMs` | `3000` | 长按跳过键判定时长（毫秒，范围 `500`–`10000`）。 |
| `showSkipHud` | `true` | 播放期间是否显示跳过提示 HUD。 |
| `skipVoteRatio` | `100` | 多人观看时跳过演出所需的投票比例（`10`–`100`）。 |
| `skipHudX` / `skipHudY` | `95` / `90` | 跳过长按提示中心在屏幕上的坐标百分比（`0`–`100`）。 |
| `voteHudX` / `voteHudY` | `50` / `90` | 跳过票数文本中心在屏幕上的坐标百分比（`0`–`100`）。 |
| `ruleCommandPermissionLevel` | `2` | 规则动作 `emit_command` 允许的最高权限等级（`0`–`4`），脚本不可突破。 |
| `cameraCenterReportInterval` | `5` | 虚拟相机加载中心的上报间隔（tick）。 |
| `triggerPollIntervalLocation` | `20` | `location` 触发器默认轮询间隔（tick）。 |
| `triggerPollIntervalBiome` | `40` | `biome` 触发器默认轮询间隔（tick）。 |
| `triggerPollIntervalInventory` | `20` | `inventory` 触发器默认轮询间隔（tick）。 |
| `triggerPollIntervalStructure` | `20` | `structure` 触发器默认轮询间隔（tick）。 |
| `triggerPollIntervalGamestage` | `20` | `gamestage` 触发器默认轮询间隔（tick）。 |
| `debugLogging` | `false` | 是否输出详细调试日志。 |

## 独立编辑器与实时预览

如果你希望使用可视化时间轴来编排脚本，可以配合独立的桌面编辑器仓库 [ImmersiveCinematicsEditor](https://github.com/SanZiNEO/ImmersiveCinematicsEditor) 使用。编辑器本体独立维护与分发，不包含在模组 jar 中。

在模组端，按下 **F6** 即可启动仅监听本机的 WebSocket 服务（`127.0.0.1:8765`，启用 Origin 白名单与启动随机 token 校验）并进入预览屏。模组提供固定 1920×1080 60fps 的实时画面推流（存在 FFmpeg 时走 H.264，否则自动回退 RGBA）、编辑器时钟同步与逐帧停帧、注册表快照与附近实体查询、带修订校验的脚本推送，以及 **F7** 飞行取景。预览中的 `EVENT` 命令按当前玩家自身权限执行（正式播放由服务端按 4 级权限执行）。

旧版游戏内 Java 编辑器已经退役；游戏内编辑器模式（`EditorMode.INGAME`）目前仅作为扩展接口名保留，本仓库不包含游戏内编辑器界面实现。

## 兼容性

| 维度 | 支持情况 |
|---|---|
| Forge 与 Fabric | 共用同一份 `common` 核心代码，功能行为与 `screen_layers` 在两端一致。 |
| Sodium / Rubidium / Embeddium | 常规单机位与多机位演出均可兼容；跨维度相机 lane 在 Sodium 系渲染器下不受支持，在 **极佳（Fabulous）** 画质下也会跳过。 |
| Iris / Oculus 光影 | 每路相机的光影状态与时域历史独立隔离，游戏内切换光影包后无需重启客户端。 |
| 单人暂停 | 游戏暂停时演出时钟自动冻结，恢复游戏后继续播放。 |

## 项目结构

```text
ImmersiveCinematics/
├── common/      跨平台核心运行时、相机、触发器、脚本校验、音视频与本地预览服务
├── fabric/      Fabric 1.20.1 入口、网络通道、渲染适配与配置实现
├── forge/       Forge 1.20.1 入口、网络通道、渲染适配、配置实现与单元测试
├── docs/        脚本格式手册、触发器参考、AI 脚本编写指南与演示素材
├── cinematics/  演示脚本、功能测试夹具、示例音频与 .cube LUT 资源
└── tools/       内部开发调试装置（Windows 11 命令行与 MCP 工具，不打包进模组 jar）
```

## 构建与测试

构建双平台产物：

```text
./gradlew build
```

单独构建某一平台：

```text
./gradlew :fabric:build
./gradlew :forge:build
```

运行单元测试：

```text
./gradlew :forge:test
```

打包结果输出在 `fabric/build/libs/` 与 `forge/build/libs/`。

## 常见问题

| 问题 | 原因 | 解决方法 |
|---|---|---|
| 视频覆盖层不显示、非 OGG 音频报错，或预览画质回退为 RGBA | `<游戏目录>/ffmpeg/` 下缺少 FFmpeg 可执行文件。 | 将 `ffmpeg.exe` 与 `ffprobe.exe`（或对应系统版本）直接放到 `<游戏目录>/ffmpeg/`。 |
| 跨维度相机画面空白或被跳过 | 当前使用了 Sodium 系渲染器，或游戏画质设为 **极佳（Fabulous）**。 | 将画质切为 **高品质（Fancy）**，或在非 Sodium 渲染环境下使用跨维度 lane。 |
| 脚本未生效或加载失败 | JSON 中存在未知字段或参数格式不合法。 | 执行 `/icinematics validate <脚本>` 查看完整报错与字段路径。 |
| 按下 **F6** 没有反应 | 配置项 `editorEnabled` 被关闭，或处于关闭预览屏后的 500 毫秒冷却期。 | 在配置界面或配置文件中开启 `editorEnabled`，关闭预览屏后稍等半秒再按。 |
| 规则动作 `emit_command` 提示权限不足 | 规则命令受服务端 `ruleCommandPermissionLevel`（默认 `2`）上限约束。 | 调高服务端配置中的 `ruleCommandPermissionLevel`，或改用 4 级权限的 `EVENT` 轨道。 |

## 相关链接与反馈

- [独立桌面编辑器仓库](https://github.com/SanZiNEO/ImmersiveCinematicsEditor)
- [问题反馈（Issues）](https://github.com/SanZiNEO/ImmersiveCinematics/issues)

## 参与贡献

1. Fork 本仓库并创建新分支。
2. 完成修改后，在本地跑通 `./gradlew build` 与 `./gradlew :forge:test`。
3. 提交 Pull Request，写明改动内容与验证方式。
4. 涉及较大架构调整或脚本格式变更时，先提交 Issue 讨论方案。

## 许可证

MIT License，详见 [`LICENSE`](LICENSE)。
