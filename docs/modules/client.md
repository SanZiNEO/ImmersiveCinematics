> **0.4.0 模块参考**
>
> 本文按 `0.4.0` 源码整理，说明配置界面、画面 lane 与客户端子系统。脚本字段以 [SCRIPT_FORMAT.md](../SCRIPT_FORMAT.md) 为准；状态标记见 [模块索引](./README.md)。

# client（客户端）

对应路径：`runtimes/mc-1.20-1.21/src/main/java/com/immersivecinematics/immersive_cinematics/client/`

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
  - ✅ 与 Iris / Oculus 的兼容状态由 `IrisLaneState` / `ShaderCompat` 处理；剔除与视口状态由 `LaneCullBridge` / `ViewScope` 管理（`IrisLaneState`、`ShaderCompat`、`LaneCullBridge`、`ViewScope`）
- **其他客户端子系统**
  - ✅ `client/post/`：master 调色与 LUT 绑定（`ColorAdjustParams`、`ColorAdjustPass`、`MasterColorAdjust`、`LutBindGuard`）
  - ✅ `client/rule/`：规则条件树的客户端求值（`ClientConditions`、`FactSource`）
  - ✅ `client/dimension/`：跨维度目标视图（`DimensionView`、`DimensionViews`）

## 已知问题

- 配置界面只编辑 `showSkipHud`、`skipHoldThresholdMs`、`debugLogging`；`editorEnabled`、跳过投票比例、触发器轮询间隔与预加载参数需要改配置文件或平台配置源（来源：`ConfigScreen`、`Config`）
