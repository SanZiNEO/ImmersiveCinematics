> **0.4.0 模块参考**
>
> 本文按 `0.4.0` 源码整理，说明服务端与客户端事件注册。播放回执观察者的安装点见 [camera.md](./camera.md)；状态标记见 [模块索引](./README.md)。

# handler（事件处理）

对应路径：`runtimes/mc-1.20-1.21/src/main/java/com/immersivecinematics/immersive_cinematics/handler/`

功能树：

- **服务端事件注册（`ServerEventHandler`）**
  - ✅ 服务器启动（SERVER_STARTED）：从游戏根 `immersive_cinematics/scripts` 加载全部脚本（不再复制进世界存档）→ 初始化事实账本与触发器引擎 → 批量注册触发器（`ServerEventHandler`）
  - ✅ 服务器停止（SERVER_STOPPING）与世界保存（SERVER_LEVEL_SAVE）：保存全部玩家事实并清理相机中心 / 跨维度视图状态（`ServerEventHandler`）
  - ✅ 玩家加入（PLAYER_JOIN）：清理残留音频监听状态 → 载入玩家事实 → 记录 `LOGIN` 事实 → 下发维度类型表 → 触发 `login` 事件（`ServerEventHandler`）
  - ✅ 玩家退出（PLAYER_QUIT）：释放该玩家的相机中心 / 跨维度视图状态，保存并卸载玩家状态，清理全部内存追踪器（Kill/Advancement/Interact/Craft/UseItem/PickupDrop/Inventory/Dimension）（`ServerEventHandler`）
  - ✅ 服务器 tick（SERVER_POST）：驱动轮询触发器 `TriggerEngine.onServerTick()`、脚本事件会话 `ScriptEventManager.onServerTick()`、相机中心 `CameraCenterManager.tick()`、跨维度视图 `CameraViewManager.tick()`（`ServerEventHandler`）
  - ✅ 命令注册：集成/专用服务器环境下注册 `/icinematics` 命令树（`ServerEventHandler`、`CinematicCommand`）
  - ✅ 事件驱动触发器接线：`LIVING_DEATH`→entity_kill（记录击杀含场景数据）、`PLAYER_ADVANCEMENT`→advancement、`RIGHT_CLICK_BLOCK`→block_interact+item_on_interact、`INTERACT_ENTITY`→entity_interact+item_on_interact、`CRAFT_ITEM`→item_craft、`RIGHT_CLICK_ITEM`→item_use、`PICKUP_ITEM_POST`→item_pickup、`DROP_ITEM`→item_drop、`CHANGE_DIMENSION`→dimension_change、`EntityEvent.ADD`(投掷物)→item_instant_use；`item_consume`/`item_release`/`item_use_interrupt` 由 `ItemUseMixin`（LivingEntity 使用状态机）注入（`ServerEventHandler`、`ItemUseMixin`、`Evaluators`）
- **客户端事件注册（`ClientEventHandler`）**
  - ✅ 客户端初始化（`onClientInit()`）：创建资源目录与 `immersive_cinematics/scripts` 目录，并调用 `PlaybackApi.get().registerObserver(ServerPlaybackReceiptObserver.INSTANCE)`；重复初始化按观察者身份去重，保证起播前回执观察者已安装（`ClientEventHandler`、`PlaybackApi`）
  - ✅ 按键注册：跳过键（默认 C）、编辑器打开键（默认 **F6**）与飞控相关快捷键（**F7**、FOV/缩放/滚转/模式/光学复位）注册进 KeyMappingRegistry；`Config.editorEnabled = false` 时只注册跳过键（`ClientEventHandler`、`CinematicKeyBindings`）
  - ✅ 客户端 tick（CLIENT_POST）：驱动 `CameraManager.tick()`（staged 缓冲插值）、`CinematicKeyBindings.onClientTick()`（跳过/强退/**F6** 打开编辑器/WebUI 连接提示）、`CameraCenterReporter.tick()` / `CameraViewReporter.tick()`（相机中心与跨维度视图上报）、`DimensionViews.tick()`、`AudioListenerReporter.tick()`、`AckTracker.tick()`（N1 握手 ACK 重发）（`ClientEventHandler`）
  - ✅ HUD 渲染（RENDER_HUD）：追加绘制跳过提示 HUD 与电影覆盖层（黑边等）（`ClientEventHandler`、`SkipHudRenderer`、`CinematicOverlay`）

## 已知问题

- `item_consume`/`item_release`/`item_use_interrupt` 依赖 `ItemUseMixin`（LivingEntity 注入），运行时需确认 Mixin 应用成功（defaultRequire=1，失败即启动崩溃）
