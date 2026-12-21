> **0.4.0 模块参考**
>
> 本文按 `0.4.0` 源码整理，说明配置界面、画面 lane 与客户端子系统。脚本字段以 [SCRIPT_FORMAT.md](../SCRIPT_FORMAT.md) 为准；状态标记见 [模块索引](./README.md)。

# client（客户端）

对应路径：`runtimes/mc-1.20.1/src/main/java/com/immersivecinematics/immersive_cinematics/client/`（1.21.1 对应 `runtimes/mc-1.21.1/` 同路径，迁移状态见下）

功能树：

- **配置界面**
  - ✅ `ConfigScreen` 提供配置界面（3 个配置项 + 完成按钮）。Forge 经 `ConfigScreenHandler` 扩展点从 mods 列表的 **Config** 按钮打开；Fabric 在暂停菜单右侧追加 **配置** 按钮（`ScreenEvents.AFTER_INIT`，非标准暂停菜单没有网格按钮时跳过）（`ConfigScreen`、`ForgeClientEvents`、`FabricClientEvents`）
  - ✅ `showSkipHud`：跳过提示 HUD 开关（点击切换 ON/OFF，带悬浮提示）（`ConfigScreen`、`Config`）
  - ✅ `skipHoldThresholdMs`：跳过键长按时长阈值，点击按 +500 ms 步进循环（500 ms→10000 ms 后回绕到 500 ms）（`ConfigScreen`、`Config`）
  - ✅ `debugLogging`：调试日志开关（`ConfigScreen`、`Config`）
  - ✅ 返回父界面：关闭时恢复上一界面（`ConfigScreen`）
- **画面 lane（`client/lane/`）**
  - ✅ 多相机渲染、合成与遮罩：`LaneRenderer` 渲染各条 lane，`LaneCompositor` 按 `dest` / `source` / 遮罩 / `opacity` 上屏，`LaneMask` 逐帧采样遮罩几何（`LaneRenderer`、`LaneCompositor`、`LaneMask`、`ScriptLaneDriver`）
  - ✅ 调试捕获：`ICINEMATICS_CAPTURE` / `-Dicinematics.capture` 门控，输出 `lane-captures/`（`LaneDebugCapture`）
  - 1.20.1 中每条 lane 还有独立的剔除状态与光影视角状态：`LaneCullSlot`/`LaneCullSlots`/`LaneCullStateMixin`/`LaneCullBridge` 管理 per-lane 候选集、可见集合与门闩（共享区块网格与编译产物）；`ViewScope`/`IrisLaneState`/`ShaderCompat` 管理 Iris/Oculus 的每视角历史、阴影颜色与深度（`LaneCullBridge`、`LaneCullStateMixin`、`ViewScope`、`IrisLaneState`、`ShaderCompat`）
  - 1.21.1 迁移阶段先按原版路径收敛：`LaneCullStateMixin` 降为 no-op，光影兼容暂不移植；原版多 lane 编译/基础渲染验证通过后，再按 1.20.1 的能力补齐 per-lane 剔除与光影隔离
- **其他客户端子系统**
  - ✅ `client/post/`：master 调色与 LUT 绑定（`ColorAdjustParams`、`ColorAdjustPass`、`MasterColorAdjust`、`LutBindGuard`）
  - ✅ `client/rule/`：规则条件树的客户端求值（`ClientConditions`、`FactSource`）
  - ✅ `client/dimension/`：跨维度目标视图（`DimensionView`、`DimensionViews`）

## 设计原理（为什么是 lane）

- **为什么需要 lane**：原版一帧只渲染玩家一个视角；分屏、画中画、多机位叠化需要同一帧内由多个相机各自产出一张完整世界画面。lane 就是“一条相机画面”的运行时单位：每条活跃 CAMERA clip 产出一条 lane，按自己的相机、投影与视锥调用原版 `LevelRenderer.renderLevel` 渲染进共享离屏 FBO，再由 `LaneCompositor` 按取材/目标区域、不透明度和遮罩合成到屏幕。复用的仍是原版管线（雾、光照、天空、实体与发光描边），不是自建区块渲染器；同一时刻只保留一张共享 FBO，顺序渲染、顺序合成，因此显存不随 lane 数线性增长。详见历史设计 [多相机渲染](../../plans/complete/0.3.6/F-playback/multi-camera-rendering.md) §2/§4/§5 与 [并行播放](../../plans/complete/0.3.6/F-playback/parallel-playback.md)。
- **为什么不是普通覆盖层**：OVERLAY 的图片/视频/字幕只绘制二维素材，无法生成另一台相机的世界画面；画中画/分屏必须重新走一遍世界渲染，这正是 lane 与 OVERLAY 的分工（`camera.md` 中画中画由 CAMERA lane 实现）。
- **为什么需要独立剔除状态**：`LevelRenderer` 的候选集、可见集合、视锥门闩与相机移动判定原本是整帧单份共享状态；多条 lane 的相机位姿不同，共用一份会让后一条 lane 的结果覆盖前一条，导致副画面缺块或闪烁。1.20.1 用 `LaneCullSlot` 在每条 lane pass 换入/换出这份状态，编译出的区块网格与可见性数据仍跨 lane 共享；这不等于为每条 lane 重造一套网格。
- **光影兼容的边界**：Iris/Oculus 的跨视角历史、阴影颜色、深度与 `Previous` 矩阵属于光影管线状态，由 `ViewScope`/`ShaderCompat` 在 1.20.1 单独做视角隔离，不是 lane 概念本身；1.21.1 迁移当前只要求原版路径，先不移植这层。

## 已知问题

- 配置界面只编辑 `showSkipHud`、`skipHoldThresholdMs`、`debugLogging`；`editorEnabled`、跳过投票比例、触发器轮询间隔与预加载参数需要改配置文件或平台配置源（来源：`ConfigScreen`、`Config`）
- `1.21.1` 当前 `LaneCullStateMixin` 为原版 no-op 兼容实现，`Iris*` / Oculus 视角兼容未在 1.21.1 验证；相关验证范围见 [iris-oculus-compat](../../plans/complete/0.3.6/F-playback/iris-oculus-compat.md)。
