> **0.4.0 模块参考**
>
> 本文按 `0.4.0` 源码整理，说明相机、渲染、HUD、输入、区块刷怪与音频注入。脚本字段以 [SCRIPT_FORMAT.md](../SCRIPT_FORMAT.md) 为准；状态标记见 [模块索引](./README.md)。

# mixin（注入层）

对应路径：
- 共享注入：`runtimes/mc-1.20.1/src/main/java/com/immersivecinematics/immersive_cinematics/mixin/`（声明于 `runtimes/mc-1.20.1/src/main/resources/immersive_cinematics.mixins.json`）；`1.21.1` 对应 `runtimes/mc-1.21.1/` 同路径（迁移状态见下行）
- 加载器注入：`targets/forge-1.20.1/src/main/java/com/immersivecinematics/immersive_cinematics/forge/mixin/`、`targets/fabric-1.20.1/src/main/java/com/immersivecinematics/immersive_cinematics/fabric/mixin/`

功能树：

- **相机接管与渲染**
  - ✅ `CameraMixin`（注入 `Camera`）：HEAD 拦截 lane 相机的 `setup()`，把该 lane 的 `CameraState` 直接写入（无 partialTick 插值；帧驱动 `CameraManager.onRenderFrame()` 挂在 `GameRendererMixin` 的 `GameRenderer.render` HEAD）；手动设置 initialized/level/entity/detached 字段保证声音系统与渲染管线正常（`CameraMixin`）
  - ✅ `CameraMixin`：`getEntity()` 返回玩家实体防止渲染管线 NPE；`isDetached()` 按 `player_model` 层判定返回，控制玩家身体模型是否渲染（`CameraMixin`）
  - ✅ `CameraMixin` 仅在相机激活且存在活跃 CAMERA clip 时接管，退场动画结束的当帧放弃接管避免白模闪烁（`CameraMixin`）
  - ✅ `GameRendererMixin`（注入 `GameRenderer`）：`getFov()` RETURN 时按关键帧 FOV/zoom 覆盖视场角；`renderItemInHand()` 按 `viewmodel` 层隐藏手臂与手持物品；`bobHurt()`/`bobView()` 按 `view_bobbing` 层抑制视角摆动（`GameRendererMixin`）
  - ✅ `GameRendererMixin`（捕获出口，J-4）：原版 `Gui.render` 调用之后（注入 `INVOKE` + `AFTER`）调 `CaptureHub.INSTANCE.onHudRendered` —— 此刻世界 → lane 合成 → 原版后处理 → master 调色 → GUI 已画完，主 framebuffer 即最终画面。是否捕获按消费者 `needsFrame` 决定（无人需要时零 GL 调用、零分配），规格由消费者提供（预览固定 1920×1080@60），异常只限频记日志、不打断渲染帧（`GameRendererMixin`、`CaptureHub`；捕获层细节见 [media 模块](media.md) §5）
  - ⚠️ 捕获点依赖 `Gui.render`：该调用未执行时就没有捕获回调；F1 隐藏 HUD 且没有打开 Screen 是源码注释指出的受限场景。当前没有录像导出入口，不能将此限制描述为已有导出器会补帧或校验兜底；本轮未做该场景实机验收。
  - ✅ roll 不由 `GameRendererMixin` 注入：lane 的 roll 在 `LaneRenderer.renderLane` 里施加到该 lane 自己的 `PoseStack`（绕相机视线轴，roll>0 = 屏幕空间顺时针）；本 mixin 只保留 lane 相机 `getMainCamera` 覆盖、帧首驱动、FOV / 手持物 / 视角摆动等钩子（`GameRendererMixin`、`LaneRenderer`）
  - ✅ 画面扭曲抑制（反胃/传送门旋转）不在此包：由 `CinematicController` 按 `screen_effects` 层判定，在脚本 apply/revert 时临时修改原版 `screenEffectScale` 实现（`CinematicController`）
  - ✅ `LevelRendererVanillaMixin`（注入 `LevelRenderer.setupRender`）：把 `setupRender` 中玩家坐标局部变量替换为**本帧视图中心**——lane pass 用本 lane 相机，非 lane pass 取合成顺序末位且不跨维度的 lane 相机；无 lane / 跨维度 lane 时回落到玩家坐标。检测到 Sodium / Rubidium / Embeddium 时由 MixinPlugin 跳过它，改走优化模组基于 `Camera`/`Frustum` 的路径（`LevelRendererVanillaMixin`、`ImmersiveCinematicsMixinPlugin`）
  - ✅ `LevelRendererMixin`（注入 `LevelRenderer`）：lane 描边屏蔽、lane pass 清屏 alpha、天空/云/天气/实体内容开关，以及按本 pass 相机是否在实心方块内重定向 `setupRender` 的 `isSpectator()` 参数，关闭该 pass 的遮挡剪枝（`LevelRendererMixin`）
  - ✅ `LaneCullStateMixin`（注入 `LevelRenderer`）：1.20.1 中把单份剔除字段（候选集/可见集合/编译队列/门闩/相机移动判定/透明排序基准）在 lane pass 前后换入换出，使每条 lane 有独立剔除状态而共享区块网格（`LaneCullStateMixin`、`LaneCullSlots`、`LaneCullSlot`）；1.21.1 迁移阶段该 mixin 降为原版 no-op 的 `LaneCullBridge` 实现，per-lane 剔除与光影状态隔离待后续迁移
  - ✅ `LaneRendererMixin`（注入 `GameRenderer.renderLevel` RETURN）：在主世界渲染之后、原版后处理与 GUI 之前触发 `LaneRenderer.INSTANCE.render(...)` 做 lane 合成；`GameRendererMixin` 负责帧首驱动、帧尾捕获/诊断、master 调色挂点与各渲染钩子（`LaneRendererMixin`、`GameRendererMixin`）
- **HUD 画面层控制（不在本包）**
  - ✅ HUD 由**整帧接管 + 白名单重画**实现：Forge 在 `RenderGuiEvent.Pre` 取消整帧后按 `GuiOverlayManager` 逐层重画（`ForgeClientEvents`），Fabric 由 `FabricGuiTakeoverMixin` 取消 `Gui.render` 并在同一帧重画；本包不再有 HUD 逐层抑制的注入
  - ✅ 隐藏判定统一：`CinematicController.isLayerHidden(layerName, categoryKey)` —— 先查 `screen_layers[layerName]`，再查 `screen_layers[categoryKey]`，未声明回落派生值 `hudAllHidden`；**仅判断当前是否处于电影播放状态，不要求存在活跃 CAMERA clip**
- **输入拦截与播放控制**
  - ✅ `KeyboardHandlerMixin`（注入 `KeyboardHandler`）：HEAD 拦截 `keyPress()`，经 `InputRouter` 路由——GAME 放行、SELF 仅更新跳过键状态、BLOCK 取消事件（`KeyboardHandlerMixin`）
  - ✅ `MouseHandlerMixin`（注入 `MouseHandler`）：HEAD 拦截 `onPress()`/`onScroll()`/`turnPlayer()`，按路由结果取消鼠标按键、滚轮与视角移动（`MouseHandlerMixin`）；`MouseHandlerAccessor`（接口型 Accessor）暴露 `accumulatedDX/DY` 直写，播放退出时由 `syncInputStateAfterExit()` 清零视角累积量（`MouseHandlerAccessor`）
  - ✅ `LocalPlayerMixin`（注入 `LocalPlayer`）：脚本激活且 `PlayerMoveController` 有目标时，在 `serverAiStep` HEAD 注入假移动冲量，走原版 `travel()` 完整链路（`LocalPlayerMixin`、`PlayerMoveController`）
  - ✅ `LivingEntityMixin`（注入 `LivingEntity`）：`canAttack()` 在 block_mob_ai 开启且目标为玩家时返回 false，阻止生物攻击玩家（`LivingEntityMixin`）
  - ✅ `ItemUseMixin`（注入 `LivingEntity`）：`completeUsingItem`→item_consume；`releaseUsingItem` 按 UseAnim 分流 item_release（BOW/SPEAR/CROSSBOW/SPYGLASS）与 item_use_interrupt（其余，松手时记录当前手持物品）（`ItemUseMixin`、`Evaluators`）
- **区块预加载与相机区刷怪/实体**
  - ✅ `ChunkMapMixin`（注入 `ChunkMap`）：`anyPlayerCloseEnoughForSpawning` 在相机锚点附近返回 true，让原版刷怪判定认为相机区也有刷怪中心（`ChunkMapMixin`、`CameraAnchorManager`）
  - ✅ `NaturalSpawnerMixin`（注入 `NaturalSpawner`）：附近无真实玩家时，用相机锚点提供的纯坐标虚拟玩家引用计算刷怪距离（`NaturalSpawnerMixin`、`CameraAnchorManager`）
  - ✅ `ClientChunkCacheMixin`（注入 `ClientChunkCache`）：调试用日志——打印客户端区块包、缓存中心变化与被丢弃区块（`ClientChunkCacheMixin`）
- **音频听者跟随相机**
  - ✅ `SoundManagerMixin`（注入 `SoundManager`）：脚本 listener=player 时把原版 SoundEngine 的 listener 覆盖为玩家视角代理（`SoundManagerMixin`、`AudioListenerController`）
  - ✅ `BiomeAmbientSoundsHandlerMixin` / `UnderwaterAmbientSoundHandlerMixin` / `BubbleColumnAmbientSoundHandlerMixin`：听者=相机时，把群系环境音采样点、水下判定、气泡柱环境音判定改到相机位置（`BiomeAmbientSoundsHandlerMixin`、`UnderwaterAmbientSoundHandlerMixin`、`BubbleColumnAmbientSoundHandlerMixin`）
  - ✅ `MinecraftMixin`（注入 `Minecraft`）：听者=相机时，环境粒子/方块音采样中心从玩家改为相机（`MinecraftMixin`、`AudioListenerController`）

> 事实基线：`0.4.0` 源码。捕获条目只按源码核对，未做游戏内实机验收。
