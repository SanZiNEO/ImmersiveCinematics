> **0.4.0 模块参考**
>
> 本文按 `0.4.0` 源码整理，说明触发器引擎、注册模型与事实层的现行实现。每个类型的字段与示例见 [TRIGGER_TYPES.md](../TRIGGER_TYPES.md)；状态标记见 [模块索引](./README.md)。

# trigger（触发器系统）

对应路径：
- 纯数据与门控：`core/src/main/java/com/immersivecinematics/immersive_cinematics/trigger/server/`（`continuity/`、`fact/`）
- 引擎与求值：`runtimes/mc-1.20-1.21/src/main/java/com/immersivecinematics/immersive_cinematics/trigger/server/`（`evaluator/`、`prereq/`、`action/`）
- 客户端回执：`runtimes/mc-1.20-1.21/src/main/java/com/immersivecinematics/immersive_cinematics/trigger/client/`

## 触发器身份、连续语义与事实层

| 项 | 口径 |
|---|---|
| `triggers[].id` | 触发器在脚本内的**稳定身份**（唯一）。事实记录、去重、状态同步都按它定位；改 id = 换了一个新触发器，旧事实不再命中。 |
| `continuity.sweep` | 位置扫掠：相邻两个采样点之间补一次判定（位置取线段、朝向取最短 yaw 弧 + pitch 区间），让「扫过」也算命中。只对 `location` / `structure` / `facing` 生效，其余类型写了在校验期告警。 |
| `continuity.dwell` | 持续满足时长（tick）：条件须连续为真达到该时长才算命中，中途断开重新计时。只对轮询类生效；判定以采样点真值为准，是保守近似（不知道两次采样之间的短暂离开）。 |
| `continuity.window` | 事件窗口（tick）：事件类子条件按「最近 W tick 内发生过」求值。**只作用于 `all_of` / `any` 的事件类子条件**；顶层事件触发器不受 `window` 影响；`window = 0` 时事件类子条件仍被校验拒绝。 |
| 取值范围 | `ContinuitySpec(sweep, dwellTicks, windowTicks)`，`dwell` / `window` 均为 `0..1200` tick；未声明 `continuity` 走旧快速路径，行为逐位不变。 |

事实层是「发生过什么、几次、何时」的记账，按（播放实例、绑定/触发器身份、执行）定位，不按玩家全局合并：

| 查询面 | 口径 |
|---|---|
| `exists` / `count` / `last` | 走常驻索引，**累计**口径：保留集淘汰之后仍然成立 |
| `anyWithin` / `lastWithin` / `lastMatching` | 扫保留集，受**保留深度**约束：事件类保留 64–512 条、触发命中保留 1024 条，超出范围查不到 |

跳过投票的分母是该实例**当前在场**观众数（不含已离开者），计票细节见 [network.md](./network.md#跳过投票)。

## 功能树

- **27 种触发器类型 + `judgment` 扩展入口**
  - ✅ 入口类 `ImmersiveCinematics.registerTriggerTypes()` 注册 27 种具名触发器：location、biome、inventory、structure、gamestage、xp、dimension、observation、facing、all_of、any（轮询）+ advancement、entity_kill、entity_interact、dimension_change、login、item_craft、item_use、item_consume、item_release、item_instant_use、item_use_interrupt、block_interact、item_on_interact、item_pickup、item_drop、death（事件驱动）（`TriggerRegistry`、`TriggerType`）
  - ✅ `judgment` 常驻但不计入 27 种具名类型：`JudgmentRegistry` 保存第三方经 `ImmersiveCinematicsApi.registerJudgment(...)` 登记的判定，脚本在触发器或规则条件树里写 `{ "type": "judgment", "conditions": { "id": "modid:name", "args": { ... } } }` 使用；参数按声明校验，求值结果只返回布尔（`JudgmentRegistry`、`ImmersiveCinematicsApi`）
  - ✅ `TriggerType` 定义触发器元数据：id、监听策略（轮询/事件驱动）、轮询间隔、条件求值器（`TriggerType`）
  - ✅ `TriggerRegistry` 提供注册/查询/清空触发器类型（`TriggerRegistry`）
- **双通道触发引擎**
  - ✅ `TriggerEngine` 单例管理全部注册项，按策略建立索引：事件驱动按类型 id 建 `eventIndex`，轮询按间隔建 `pollBuckets`（`TriggerEngine`）
  - ✅ 事件驱动入口 `onGameEvent()` 由服务端事件回调调用，对匹配注册项求值并触发（`TriggerEngine`）
  - ✅ 轮询入口 `onServerTick()` 按 tick 间隔分桶遍历所有在线玩家并求值（`TriggerEngine`）
  - ✅ 支持延迟触发：`delay`（秒）转换为 tick 数，到期后执行动作（`TriggerEngine`）
  - ✅ 去重与防重：播放同一脚本的玩家跳过触发；非 repeatable 触发器已触发过则不再触发（`TriggerEngine`、`FactLedger`）
  - ✅ 支持 `on_enter` 进入检测：只在玩家从区域外进入时触发，配合 `exit_buffer` 扩展离开判定，防止区域边界抖动反复触发；状态机**每次轮询都更新**（含区域外复位），离开后再次进入可再触发；播放期间 `shouldSkip` 跳过、状态机不更新（跳过镜头不会立刻重播）（`TriggerEngine`、`Evaluators.expandConditions`）
  - ✅ 支持**前置依赖 `requires`**：旧写法为前置脚本 id 字符串数组，AND 语义，要求前置脚本**播放完成**（开始播放且结束播放，跳过/打断/自然播完都算）；也支持对象型 `{ "type": "script_played"/"script_started"/"script_completed", "script": "id" }` 与自定义前置类型。依赖检查在 shouldSkip 之前（未解锁时连去重都不碰）；解锁后 repeatable 语义照旧（`TriggerEngine.prerequisitesMet`、`PrerequisiteRegistry`、`BuiltinPrerequisites`、`FactLedger`）
  - ✅ 触发后标记状态并依次执行注册的动作列表（`TriggerEngine`）
- **触发器注册模型**
  - ✅ `TriggerRegistration` 封装一次注册：脚本 id、触发器 id、类型、条件、退出条件、动作列表、repeatable/delay/on_enter/exit_buffer、生效轮询间隔（`TriggerRegistration`）
  - ✅ 检测频率单列可配：触发器级 `poll_interval` ?? 脚本级 `meta.trigger_poll_interval` ?? 类型级默认（`TriggerType.resolvePollInterval`，钳 ≥ 1 防 `%0`）；轮询按**生效间隔**分桶，事件驱动不入桶（`TriggerRegistration.getEffectivePollInterval`、`TriggerEngine.rebuildIndex`）
  - ✅ `ScriptManager.registerAllTriggers()` 将脚本内嵌触发器批量转成注册项，动作统一为 `StartPlaybackAction`（`ScriptManager`）
- **相机中心同步与相机区实体**
  - ✅ `CameraCenterManager`：服务端按客户端 `C2SCameraCenterRequestPacket` 的 START / END 与 `sessionId` 维护虚拟相机中心；在 `ChunkMap.move` 前由 `ServerChunkCacheCameraMixin` 临时替换玩家的位置视图，让原版 ticket 加载、发送与遗忘围绕相机中心运转，不自建区块差集（`CameraCenterManager`、`ServerChunkCacheCameraMixin`）
  - ✅ 客户端 `CameraCenterReporter` 在有活跃 CAMERA 片段时上报相机位置，空档或无镜头时上报玩家位置；脚本没有 CAMERA 轨道时不启用相机中心（`CameraCenterReporter`、`CameraCenterManager`）
  - ✅ `CameraViewManager`：跨维度视图按 `(玩家, 视图 id)` 独立维护 ticket、区块差集与实体配对，玩家本体留在原维度（`CameraViewManager`、`CameraViewReporter`）
  - ✅ `CameraAnchorManager` 是纯坐标锚点，不创建世界实体；`CameraAnchorVirtualPlayer` 仅作自然刷怪距离计算；相机区实体由 `CameraEntityStream` 与 `ChunkMapCameraEntityMirrorMixin` 转发，不使用实体假人（`CameraAnchorManager`、`CameraEntityStream`）
- **条件求值器**
  - ✅ `Evaluators` 为每种触发器提供静态求值方法（`Evaluators`）
  - ✅ location：维度匹配 + 方块区域（corner1/corner2）或 圆心+半径 判断（`Evaluators`）
  - ✅ biome/structure：按注册 id 模式匹配当前群系/所处结构，structure 支持半径范围扫描（`Evaluators`）
  - ✅ inventory：物品列表匹配（存在检测恒为「全部拥有」，「任一」用 `any` 组合器），支持 `change=increase/decrease` 快照对比检测数量变化（`Evaluators`）
  - ✅ gamestage：通过反射调用 `GameStageHelper.hasStage` 判断游戏阶段（模组未装时返回 false）（`Evaluators`）
  - ✅ advancement：检测玩家是否已完成指定进度（`Evaluators`）
  - ✅ entity_kill：最近击杀匹配（单值 `entity`；多项判定走 `any` / `all_of` 组合器）（`Evaluators`）
  - ✅ entity_interact/block_interact/item_on_interact：匹配最近一次交互目标（实体/方块）与手持物品（`Evaluators`）
  - ✅ item_craft/item_use/item_consume：匹配最近一次合成/使用/消耗的物品（`Evaluators`）
  - ✅ dimension_change：匹配玩家当前所在维度（`Evaluators`）
  - ✅ login：恒为真，由登录事件驱动（`Evaluators`）
  - ✅ 提供 per-player 内存追踪器：KillTracker、InteractTracker、CraftTracker、UseItemTracker、InventoryTracker，玩家退出时清理（`Evaluators`）
  - ✅ id 模式匹配支持 `*` 通配、`mod:*` 前缀、裸名包含匹配（`Evaluators.matchesId`）
- **触发器动作**
  - ✅ `TriggerAction` 动作接口，动作在玩家上下文执行（`TriggerAction`）
  - ✅ 内置触发器动作只有 `StartPlaybackAction`：取脚本原始 JSON 通过 `S2CPlayScriptPacket` 发送给玩家开始播放（`StartPlaybackAction`）
  - ✅ 停止播放由命令 `/icinematics stop`、`ServerPlaybackApi` 与跳过投票达标广播发送 `S2CStopScriptPacket`；音效与命令改由脚本规则动作 `play_sound` / `emit_command` 等承担，不再是触发器动作类（`CinematicCommand`、`ServerPlaybackApiImpl`、`RuleActionRunner`）
- **脚本事件管理（服务端播放会话）**
  - ✅ `ScriptEventManager` 单例按脚本 id 维护播放会话（观看者集合、跳过投票集合、已触发关键帧集合）（`ScriptEventManager`）
  - ✅ 播放开始时登记观看者，支持多玩家同播一个脚本（`ScriptEventManager`）
  - ✅ 每 tick 推进会话时间：有效流逝时间扣除暂停累计，按 EVENT 轨道关键帧时间多点触发命令（已触发关键帧去重）（`ScriptEventManager`）
  - ✅ 命令以观看者身份执行，支持 `&&` 命令链、权限等级 4、抑制输出（`ScriptEventManager`）
  - ✅ 支持暂停/恢复信号：记录暂停起止 tick，恢复时累计暂停时长，暂停期间不触发关键帧（`ScriptEventManager`）
  - ✅ 跳过投票：长按跳过键发 `C2SSkipVotePacket`（脚本 id + 播放实例 id），**只计票**，投票者本人继续播放；分母为该实例**当前在场**观众数（不含已离开者），重复投票被吞掉；票数达 `neededVotes(viewers, ratio)` 时对该批**全部在场者**发 `S2CStopScriptPacket` 统一停止并清账本（不产生 `SKIPPED`），未达标时逐人发 `S2CSkipVoteUpdatePacket`（`ScriptEventManager`、`Config`）
  - ✅ 提供会话状态查询：isScriptActive/isPlayerPlayingScript/isFullyComplete/getRemainingViewers（`ScriptEventManager`）
- **事实账本（触发器状态）**
  - ✅ `FactLedger` 按玩家分片维护事实，持久化到世界存档 `immersive_cinematics/trigger_state/<uuid>.snbt`（SNBT v2：`{version:2, facts:[...]}`；只写 `PERSISTENT` 事实，临时文件 + `ATOMIC_MOVE`）（`FactLedger`）
  - ✅ 玩家登录 `loadForPlayer`、退出 `unloadForPlayer`、服务端停止 `saveAll`；维度卸载与关服同时清理相机中心、跨维度视图与音频监听状态（`ServerEventHandler`、`FactLedger`）
  - ✅ `PlayerFacts` 按 `FactType` 分片：常驻索引提供累计口径 `exists` / `count` / `last`，保留集提供 `anyWithin` / `lastWithin` / `lastMatching`；脏位只由持久事实置起（`PlayerFacts`、`FactType`）
  - ✅ 跳过票实例索引（script → instance → 投票者）与事实同步维护，供幂等判定与票数统计（`FactLedger`）

## 新增触发器类型的注册清单

加一个新类型 = 改下面 5 处（前 4 处是逻辑本身所在，第 5 处是文档）：

| # | 位置 | 改什么 |
|---|------|--------|
| 1 | `trigger/server/evaluator/Evaluators.java` | 求值器 `evaluateXxx(player, conditions)`；需要跨 tick 记忆的再加 per-player tracker（玩家退出时清理） |
| 2 | `ImmersiveCinematics.registerTriggerTypes()` | 一行注册：id / `ListenStrategy` / 轮询间隔（事件驱动填 0）/ 求值器方法引用 |
| 3 | `handler/ServerEventHandler.java` | **仅事件型**：事件入口先写事实（`recordEvent`），再调 `TriggerEngine.INSTANCE.onGameEvent("<type>", player)` |
| 4 | `script/schema/TriggerSchemas.java` | `typeList()` 加 id（编辑器下拉顺序）+ `all()` 登记 conditions 字段表（`FieldDef`：type / default / required / enum） |
| 5 | `docs/TRIGGER_TYPES.md`（表格 + 示例）、`docs/AI_SCRIPTING_GUIDE.md` | 类型详情 |

**`ScriptValidator` 不用为新类型加分支**：conditions 的必填缺失 / 类型不符 / enum 越值 / 非有限数值由通用层
（`ScriptValidator.validateConditionsBySchema`）按 `TriggerSchemas.all()` 的字段表自动校验。
只有 schema 表达不了的**跨字段语义**才要加专用分支，现有三类：`facing`（两对端点成套 + pitch 端点钳制）、
`all_of` / `any`（`list` 的 `{ type, conditions }` 结构与嵌套深度）、`death`（场景组字段互相配合，文案带场景语义）；
加这类类型时在 `validateTriggerConditions` 的分发处补一条 `else if` 并注明 schema 为什么表达不了。

## 已知问题

- `item_consume`/`item_release`/`item_use_interrupt` 依赖 `ItemUseMixin`（LivingEntity 注入），运行时需确认 Mixin 应用成功（defaultRequire=1，失败即启动崩溃）
