> **0.4.0 模块参考**
>
> 本文按 `0.4.0` 源码整理，说明入口、触发器注册与全局配置的现行实现。脚本字段以 [SCRIPT_FORMAT.md](../SCRIPT_FORMAT.md) 为准，触发类型见 [TRIGGER_TYPES.md](../TRIGGER_TYPES.md)；状态标记见 [模块索引](./README.md)。

# core（入口与配置）

对应路径：
- 模组入口与配置：`runtimes/mc-1.20-1.21/src/main/java/com/immersivecinematics/immersive_cinematics/`（`ImmersiveCinematics.java`、`Config.java`）
- 加载器入口：`targets/forge-1.20.1/src/main/java/.../forge/`、`targets/fabric-1.20.1/src/main/java/.../fabric/`
- 纯核心：`api/`、`core/`（由 target 的 `sourceSets` 挂接编译）

功能树：

- **模组入口**
  - ✅ `ImmersiveCinematics.init(ConfigProvider)` 完成初始化链：配置加载 → 网络层 `NetworkHandler.init()` → 注册 27 种触发器类型 → 注册内置前置条件（`BuiltinPrerequisites`）→ 确保内置轨道注册（`TrackRegistry.ensureBuiltins()`）；服务端/客户端事件注册与平台桥接由各平台入口完成（`ImmersiveCinematics`）
  - ✅ 定义模组 id `immersive_cinematics`（`ImmersiveCinematics`）
  - ✅ `registerTriggerTypes()` 注册 27 种具名触发器：location、biome、inventory、structure、gamestage、xp、dimension、observation、facing、all_of、any（轮询）+ advancement、entity_kill、entity_interact、dimension_change、login、item_craft、item_use、item_consume、item_release、item_instant_use、item_use_interrupt、block_interact、item_on_interact、item_pickup、item_drop、death（事件驱动）（`ImmersiveCinematics`、`TriggerRegistry`）
  - ✅ `judgment` 不在 27 种具名类型内：它由 `JudgmentRegistry` 常驻提供，第三方经 `ImmersiveCinematicsApi.registerJudgment(...)` 登记，可在触发器或规则条件树里作为条件叶子使用（`JudgmentRegistry`、`ImmersiveCinematicsApi`）
  - ✅ `closeRegistration()` 在平台完成全部模组初始化后关闭第三方注册窗口；首个脚本解析也会冻结注册（`ImmersiveCinematics`、`TrackRegistry`）
- **全局配置**
  - ✅ `Config` 静态字段集中管理运行时配置：跳过长按阈值 `skipHoldThresholdMs`（默认 3000ms）、跳过提示 HUD 开关 `showSkipHud`、跳过投票比例 `skipVoteRatio`（默认 100%）、调试日志 `debugLogging`、编辑器总开关 `editorEnabled`（默认 `true`）（`Config`）
  - ✅ 跳过 HUD 布局坐标 `skipHudX` / `skipHudY`（缺省 95/90，长按块中心）与 `voteHudX` / `voteHudY`（缺省 50/90，票数文本中心），均为 0~100 百分比，指对应元素的中心（`Config`）
  - ✅ 触发器轮询间隔配置：location / inventory / structure / gamestage（默认 20 tick）、biome（默认 40 tick）；xp 与 dimension 复用 location 间隔，observation / facing / all_of / any 固定 5 tick（`Config`、`ImmersiveCinematics`）
  - ✅ 相机中心同步：`cameraCenterReportInterval`（默认 5 tick）；位移 ≥1 格或相机模式翻转时会提前发送（`Config`、`CameraCenterReporter`）
  - ✅ 规则命令信任边界：`ruleCommandPermissionLevel`（0~4，默认 2）；只影响规则动作 `emit_command`，EVENT 轨仍为权限 4，脚本不能覆盖（`Config`）
  - ✅ 跨平台配置抽象：`ConfigProvider` 接口 + `ConfigValues` 记录，Forge 用 `ConfigSpec`、Fabric 用 JSON 文件实现，启动时 `init()` 加载并应用（`Config`）
  - ✅ 提供各配置 setter 供平台持久化；`ConfigScreen` 当前只编辑 `showSkipHud`、`skipHoldThresholdMs`、`debugLogging` 三项，`editorEnabled` 由配置文件或平台配置源设置（`Config`）
