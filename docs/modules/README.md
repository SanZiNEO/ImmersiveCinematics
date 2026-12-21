> **0.4.0 模块索引**
>
> 文档按四层结构组织：`api/` 契约、`core/` 纯 Java 核心、`runtimes/mc-1.20.1/` 运行时适配、`targets/{forge,fabric}-1.20.1/` 加载器工程。以下模块正文以 `1.20.1`（`runtimes/mc-1.20.1/`、`targets/{forge,fabric}-1.20.1/`）为源码基线；`1.21.1` 对应 `runtimes/mc-1.21.1/` 与 `targets/{fabric,neoforge}-1.21.1/`，目录结构相同，当前处于迁移阶段。
>
> 脚本字段以 [SCRIPT_FORMAT.md](../SCRIPT_FORMAT.md) 为准，触发类型见 [TRIGGER_TYPES.md](../TRIGGER_TYPES.md)。状态标记只表示条目在当前源码中的完成度，不代表游戏内验收结论。

# ImmersiveCinematics 模块文档索引

按模组职责组织，一个模块一份文档，用树形结构介绍功能与现行实现，不是代码讲解。

## 状态标记约定

- ✅ 可用
- ⚠️ 部分可用 / 有已知问题
- ❌ 不可用（bug 或未接入口）
- ⏳ 计划中（路线图预留，当前版本未实现）

## 文档列表

| 文档 | 对应路径 | 内容范围 |
|---|---|---|
| [camera.md](./camera.md) | `core/.../camera/`、`runtimes/mc-1.20.1/.../camera/`、`runtimes/mc-1.20.1/.../client/lane/` | 相机接管、虚拟时钟、播放调度、预览、roll、追踪、呼吸、画面 lane |
| [script.md](./script.md) | `core/.../script/`、`runtimes/mc-1.20.1/.../script/` | 脚本模型、解析/校验、Schema、7 种内置轨道、TrackPlayer；音频与视频分流 |
| [trigger.md](./trigger.md) | `core/.../trigger/server/`、`runtimes/mc-1.20.1/.../trigger/server/` | 27 种具名触发器 + `judgment` 扩展入口、引擎、状态存储、事件管理、相机锚点/实体同步 |
| [network.md](./network.md) | `core/.../trigger/network/`、`runtimes/mc-1.20.1/.../trigger/network/` | 网络包、播放/停止/暂停/投票/状态同步、播放回执解耦 |
| [editor.md](./editor.md) | `runtimes/mc-1.20.1/.../editor/` + `ImmersiveCinematicsEditor` | 编辑器宿主合同、WebSocket 协议、脚本文件服务、固定 1080p60 预览、飞控、游戏内载体接入 |
| [media.md](./media.md) | `runtimes/mc-1.20.1/.../media/`、`runtimes/mc-1.20.1/.../editor/webui/` | FFmpeg 固定目录、视频覆盖、音频解码、共享捕获、H.264/RGBA 预览及限制 |
| [overlay.md](./overlay.md) | `core/.../overlay/`、`runtimes/mc-1.20.1/.../overlay/`、`runtimes/mc-1.20.1/.../media/video/` | 黑边、fade、图片/视频与字幕；画中画由 CAMERA lane 实现 |
| [control.md](./control.md) | `core/.../control/`、`runtimes/mc-1.20.1/.../control/` | 运行时行为、跳过、投票、输入屏蔽、HUD 白名单、键位 |
| [mixin.md](./mixin.md) | `runtimes/mc-1.20.1/.../mixin/`（资源声明在 `runtimes/mc-1.20.1/src/main/resources/`） | 相机/渲染、HUD 隐藏、输入、区块/刷怪、音频听者与共享帧捕获 |
| [command.md](./command.md) | `runtimes/mc-1.20.1/.../command/` | `/icinematics` 命令 |
| [handler.md](./handler.md) | `runtimes/mc-1.20.1/.../handler/` | 服务端/客户端事件注册 |
| [client.md](./client.md) | `runtimes/mc-1.20.1/.../client/` | ConfigScreen、画面 lane、后期、规则客户端条件、维度视图 |
| [util.md](./util.md) | `core/.../util/`、`runtimes/mc-1.20.1/.../util/` | 数学、资源路径、文本资源、纹理/GIF、定位、日志 |
| [core.md](./core.md) | `runtimes/mc-1.20.1/.../`（根包）+ `targets/{forge,fabric}-1.20.1/` | 模组初始化、27 种触发器 + `judgment` 注册、全局配置、平台入口 |

路径中的 `...` 省略公共前缀 `src/main/java/com/immersivecinematics/immersive_cinematics/`；`src/main/resources/` 不套用该省略。
