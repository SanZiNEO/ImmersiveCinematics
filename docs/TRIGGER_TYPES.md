# Immersive Cinematics — 触发类型参考

## 内置类型与扩展入口

内置 **27 种具名触发器**：

`login`、`location`、`advancement`、`biome`、`entity_kill`、`entity_interact`、`block_interact`、`item_on_interact`、`dimension_change`、`item_craft`、`item_use`、`item_consume`、`item_release`、`item_instant_use`、`item_use_interrupt`、`item_pickup`、`item_drop`、`xp`、`dimension`、`observation`、`inventory`、`structure`、`gamestage`、`facing`、`all_of`、`any`、`death`。

另有常驻扩展入口 `judgment`：它不是第 28 种内置具名触发器，而是第三方模组通过 `ImmersiveCinematicsApi.registerJudgment(...)` 登记的判定叶子，写法见 §29。下文 §1–§28 按功能分节；§27 讲组合器内的前置条件写法，不是独立触发器类型。

## 触发器身份与连续语义

以下字段对**所有**触发器类型通用（下文各类型小节只描述各自的 `conditions`）：

| 字段 | 说明 |
|---|---|
| `triggers[].id` | 触发器在脚本内的**稳定身份**（唯一）。事实记录、去重、状态同步都按它定位；改 id = 换了一个新触发器，旧事实不再命中。 |
| `continuity.sweep` | 位置扫掠：相邻两个采样点之间补一次判定（位置取线段、朝向取最短 yaw 弧 + pitch 区间），让「扫过」也算命中。只对 `location` / `structure` / `facing` 生效。 |
| `continuity.dwell` | 持续满足时长（tick）：条件须连续为真达到该时长才算命中，中途断开重新计时。只对轮询类生效；以采样点真值为准，是保守近似。 |
| `continuity.window` | 事件窗口（tick）：事件类子条件按「最近 W tick 内发生过」求值。**只作用于 `all_of` / `any` 的事件类子条件**，顶层事件触发器不受影响；`window = 0` 时事件类子条件仍被校验拒绝。 |

`dwell` / `window` 取值 `0..1200` tick；未声明 `continuity` 走旧快速路径，行为逐位不变。事实层（「发生过什么、几次、何时」）按（播放实例、绑定/触发器身份、执行）定位：`exists` / `count` / `last` 是**累计**口径（保留集淘汰后仍成立）；`anyWithin` / `lastWithin` / `lastMatching` 受**保留深度**约束（事件类 64–512 条、触发命中 1024 条，超出即查不到）。

每个脚本的 `meta.triggers` 数组可定义多个触发条件。  
每个 trigger 包含以下通用字段：

| 字段 | 类型 | 必需 | 说明 |
|------|------|------|------|
| `id` | string | 是 | 触发器的**稳定身份**（脚本内唯一）。事实记录、去重、状态同步都按它定位，改 id 等于换了新触发器 |
| `type` | string | 是 | 触发类型，见下方各类型详情 |
| `repeatable` | boolean | 否 | 是否可重复触发，默认 `false` |
| `delay` | number | 否 | 触发后延迟执行（秒），默认 `0` |
| `conditions` | object | 否 | 各类型特有的条件，见下方 |
| `continuity` | object | 否 | `{ "sweep": bool, "dwell": tick, "window": tick }`：连续判定语义，见上文「触发器身份与连续语义」。缺省走旧快速路径 |
| `on_enter` | boolean | 否 | 仅位置类触发器有效：设为 `true` 后只在首次进入区域时触发，已在区域内不重复；离开区域后复位，可再次进入触发（0.4.0 修复）。播放期间不更新状态机，跳过镜头不会立刻重播。默认 `false` |
| `exit_buffer` | number | 否 | 配合 `on_enter` 使用：玩家离开触发区域多少格后才标记为"已离开"，防止区域边界抖动导致反复触发。外扩按 `corner1` 为最小角、`corner2` 为最大角计算，角落点写反会让该轴外扩变缩小。默认 `0` |
| `poll_interval` | int | 否 | **检测频率覆盖**（tick，`1`~`600`）：只改本触发器的轮询节奏，**仅轮询类触发器有效**。生效链 = 触发器级 `poll_interval` ?? 脚本级 `meta.trigger_poll_interval` ?? 类型级默认（`Config.triggerPollInterval_*`，见各类型小节）。事件驱动触发器写 = 无效（提示，事件驱动不轮询）。非法值（越界 / 非整数）解析期告警并按"未写"处理 |
| `requires` | array | 否 | **前置依赖（解锁条件）**：全部满足才允许触发。旧写法为前置脚本 id 字符串数组（如 `"requires": ["script_a"]`），等价于要求脚本 A **播放完成**（开始播放且结束播放，跳过/打断/自然播完都算）；也支持对象型：`{ "type": "script_played", "script": "A" }`、`{ "type": "script_started", "script": "A" }`、`{ "type": "script_completed", "script": "A" }` 以及其它模组注册的自定义前置类型。缺省 = 无前置（立即待命） |

`requires` 是**解锁门槛**（全部满足）；把前置条件当作条件参与组合（`all_of` / `any`）见 §27。

所有匹配 ID 的字段均支持三种匹配模式：

- `"minecraft:village_plains"` — 精确匹配
- `"minecraft:*"` — 命名空间通配（匹配所有 `minecraft:` 开头的 ID）
- `"village"` — 子串匹配（无冒号时，匹配任何包含 `village` 的 ID）
- `"*"` — 任意匹配

### 检测频率可配（0.4.0）

轮询类触发器的检测间隔按三级回落，只影响轮询节奏，不影响条件语义：

| 级别 | 写法 | 说明 |
|---|---|---|
| 触发器级 | `triggers[].poll_interval` | int，tick，`1`~`600`；优先级最高 |
| 脚本级 | `meta.trigger_poll_interval` | int，tick，`1`~`600`；该脚本**全部**轮询类触发器的缺省覆盖 |
| 类型级默认 | 无（`Config.triggerPollInterval_*`） | 注册时读取的全局配置值（如 `location` 20、`biome` 40、`facing` / `observation` / `all_of` / `any` 5） |

- 生效链 = 触发器级 `poll_interval` ?? 脚本级 `meta.trigger_poll_interval` ?? 类型级默认；**只对轮询类**生效，事件驱动触发器写 = 无效（`/icinematics validate` 提示）。
- 单位是 **tick**（20 tick = 1 秒）——与 `Config.triggerPollInterval_*` 一致；`delay` 用秒是既有事实，两者不统一。
- 非法值（越界 / 非整数）解析期告警 + 按"未写"处理（回落下一级）；`/icinematics validate` 同时报错。
- JSON 改动经 `/icinematics reload` 生效（重载会重建触发器索引）；全局 `Config` 改动仍需重启。
- 引擎侧兜底 `Math.max(1, 间隔)`：任何路径都不会出现 0（防 `tickCounter % interval` 除零）。

```json
{
  "meta": {
    "trigger_poll_interval": 10,
    "triggers": [
      { "id": "fast", "type": "location", "poll_interval": 2, "conditions": { "position": { "x": 0, "y": 64, "z": 0 }, "radius": 8 } },
      { "id": "script_default", "type": "location", "conditions": { "corner1": { "x": -50, "y": -64, "z": -50 }, "corner2": { "x": 50, "y": 320, "z": 50 } } }
    ]
  }
}
```

上例：`fast` 每 2 tick 检测，`script_default` 每 10 tick 检测（脚本级覆盖）；都不写则用类型级默认。

---

## 1. `login`

玩家登录时触发一次。

```json
{
  "type": "login",
  "conditions": {}
}
```

---

## 2. `location`

玩家进入指定位置/维度时触发（轮询，默认每 20 ticks ≈ 1 秒检测一次，可按触发器 / 脚本覆盖）。

支持三种检测方式，满足任一即触发：

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `dimension` | string | 否 | 维度 ID，如 `"minecraft:overworld"` |
| `position` | object | 否 | 点+半径检测 `{ "x": ..., "y": ..., "z": ... }` |
| `radius` | number | 否 | 配合 `position`，默认 `0`（精确点） |
| `corner1` | object | 否 | 方体区域对角点1 `{ "x": ..., "y": ..., "z": ... }` |
| `corner2` | object | 否 | 方体区域对角点2 `{ "x": ..., "y": ..., "z": ... }` |

**点+半径：**
```json
{
  "type": "location",
  "conditions": {
    "dimension": "minecraft:overworld",
    "position": { "x": 100, "y": 64, "z": 200 },
    "radius": 10
  }
}
```

**方体区域（需同时定义两个对角点）：**
```json
{
  "type": "location",
  "conditions": {
    "dimension": "minecraft:overworld",
    "corner1": { "x": 0, "y": 60, "z": 0 },
    "corner2": { "x": 50, "y": 80, "z": 50 }
  }
}
```

不写 `position` 或 `corner` 时只检测维度。

---

## 3. `advancement`

玩家获得指定进度时触发。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `advancement` | string | 是 | 进度 ID，支持子串匹配 |

```json
{
  "type": "advancement",
  "conditions": {
    "advancement": "minecraft:story/enter_the_nether"
  }
}
```

```json
{
  "type": "advancement",
  "conditions": {
    "advancement": "kill_a_mob"
  }
}
```

---

## 4. `biome`

玩家进入指定生物群系时触发（轮询，默认每 40 ticks ≈ 2 秒检测一次，可按触发器 / 脚本覆盖）。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `biome` | string | 是 | 群系 ID，支持子串匹配 |

```json
{
  "type": "biome",
  "conditions": { "biome": "minecraft:desert" }
}
```

```json
{
  "type": "biome",
  "conditions": { "biome": "plains" }
}
```

---

## 5. `entity_kill`

玩家击杀指定实体时触发。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `entity` | string | 是 | 实体 ID，支持子串/通配符匹配（只认单值） |
| `dimension` | string | 否 | 场景条件：击杀发生时的维度（如 `"minecraft:the_nether"`） |
| `biome` | string | 否 | 场景条件：击杀发生时的群系 |
| `position` | object | 否 | 场景条件：击杀位置点+半径 `{ "x": ..., "y": ..., "z": ... }` |
| `radius` | number | 否 | 配合 `position`，默认 `0` |
| `corner1`/`corner2` | object | 否 | 场景条件：击杀位置所在方体区域（两对角点） |

> 场景条件按**击杀时刻**的记录判定（被杀实体的位置/维度/群系），不是玩家当前位置。
> `entity` 只接受单个字符串；多项判定用组合器 `any` / `all_of` 表达（见下方示例）。

**单实体：**
```json
{ "type": "entity_kill", "conditions": { "entity": "minecraft:zombie" } }
```

**场景组合 — 下界击杀僵尸（主世界击杀不触发）：**
```json
{
  "type": "entity_kill",
  "conditions": {
    "entity": "minecraft:zombie",
    "dimension": "minecraft:the_nether"
  }
}
```

**通配：**
```json
{ "type": "entity_kill", "conditions": { "entity": "*" } }
```

**击杀一组生物（`all_of` + 多个单值子条件）：**
```json
{
  "type": "all_of",
  "continuity": { "window": 600 },
  "conditions": {
    "list": [
      { "type": "entity_kill", "conditions": { "entity": "minecraft:zombie" } },
      { "type": "entity_kill", "conditions": { "entity": "minecraft:skeleton" } },
      { "type": "entity_kill", "conditions": { "entity": "minecraft:spider" } }
    ]
  }
}
```

> 事件类子条件按「窗口内是否发生过」求值，所以组合器触发器必须声明 `continuity.window > 0`
> （上例 = 600 tick / 30s 内三只都击杀过）。任一命中即可用 `any` 组合器。

---

## 6. `entity_interact`

玩家与实体交互时触发（右键点击实体）。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `target` | string | 是 | 目标实体 ID，`"*"` 表示任意实体交互 |

```json
{
  "type": "entity_interact",
  "conditions": { "target": "minecraft:villager" }
}
```

---

## 7. `block_interact`

玩家与方块交互时触发（右键/左键点击方块）。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `target` | string | 是 | 目标方块 ID，`"*"` 表示任意方块交互 |

```json
{
  "type": "block_interact",
  "conditions": { "target": "minecraft:jukebox" }
}
```

---

## 8. `item_on_interact`

玩家手持指定物品与指定目标（方块或实体）交互时触发。需要同时满足手持物品和目标两个条件。**[0.3.2 新增]**

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `item` | string | 是 | 手持物品 ID，支持子串/通配符匹配；`""`（空字符串）表示**空手** |
| `target` | string | 是 | 目标方块/实体 ID，`"*"` 表示任意目标 |
| `target_type` | string | 否 | `"block"` 或 `"entity"` — 限定目标类型；不写则方块/实体都算 |

```json
{
  "type": "item_on_interact",
  "conditions": { "item": "minecraft:carrot", "target": "minecraft:iron_block" }
}
```

**空手交互：**
```json
{
  "type": "item_on_interact",
  "conditions": { "item": "", "target": "minecraft:sheep" }
}
```

**限定目标类型 — 手持剪刀对羊：**
```json
{
  "type": "item_on_interact",
  "conditions": {
    "item": "minecraft:shears",
    "target": "minecraft:sheep",
    "target_type": "entity"
  }
}
```

---

## 9. `dimension_change`

玩家切换维度时触发。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `dimension` | string | 是 | 目标维度 ID，支持子串匹配 |
| `from_dimension` | string | 否 | 来源维度 ID，支持子串匹配；不写 = 不限制来源（旧脚本零迁移） |

```json
{
  "type": "dimension_change",
  "conditions": {
    "dimension": "minecraft:the_nether",
    "from_dimension": "minecraft:overworld"
  }
}
```

> 触发时机不变（原版切换维度事件）；求值 = 当前维度匹配 `dimension` &&（无 `from_dimension` || 来源维度匹配 `from_dimension`）。驻留型 `dimension` 共用求值器，不写 `from_dimension` 行为不变。

---

---

## 10. `item_craft`

玩家合成指定物品时触发。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `item` | string | 是 | 物品 ID，支持子串/通配符匹配 |

```json
{
  "type": "item_craft",
  "conditions": { "item": "minecraft:leather_chestplate" }
}
```

---

## 11. `item_use`

玩家右键点击使用指定物品时触发（右键按下即触发，不等使用完成）。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `item` | string | 是 | 物品 ID，支持子串/通配符匹配 |

```json
{
  "type": "item_use",
  "conditions": { "item": "minecraft:ender_pearl" }
}
```

---

## 12. `item_consume`

玩家**用尽**指定物品时触发（食物吃完、药水喝完——`LivingEntity.completeUsingItem()` 完成路径，Mixin 注入）。  
吃一半/喝一半松手**不**触发（走 `item_use_interrupt`）；右键按下也不触发（那是 `item_use`）。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `item` | string | 是 | 物品 ID，支持子串/通配符匹配 |

```json
{
  "type": "item_consume",
  "conditions": { "item": "minecraft:golden_apple" }
}
```

---

## 13. `item_release`

玩家**松手释放**指定物品时触发（弓/弩满蓄松手射箭、三叉戟掷出、望远镜收起）。  
按 `UseAnim` 判定：BOW / CROSSBOW / SPEAR / SPYGLASS 属于"释放"；不贴合原版状态机的模组自定义 `UseAnim.CUSTOM` 一律归入 `item_use_interrupt`。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `item` | string | 是 | 物品 ID，支持子串/通配符匹配 |

```json
{
  "type": "item_release",
  "conditions": { "item": "minecraft:bow" }
}
```

---

## 14. `item_instant_use`

玩家**瞬间使用**指定物品时触发（扔雪球/鸡蛋/末影珍珠、投掷喷溅与滞留药水、经验瓶）。  
通过投掷物实体（`ThrowableItemProjectile`）加入世界判定，覆盖雪球/鸡蛋/珍珠/药水/经验瓶；**不覆盖**烟花火箭与末影之眼。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `item` | string | 是 | 物品 ID，支持子串/通配符匹配 |

```json
{
  "type": "item_instant_use",
  "conditions": { "item": "minecraft:snowball" }
}
```

---

## 15. `item_use_interrupt`

玩家**中断使用**指定物品时触发（食物/药水吃一半松手、普通物品右键后松开、模组自定义 UseAnim 物品）。  
在玩家松手时记录当前手持物品并触发，不依赖右键按下时的物品状态。  
弓/弩/三叉戟/望远镜的松手归 `item_release`，不在此列。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `item` | string | 是 | 物品 ID，支持子串/通配符匹配 |

```json
{
  "type": "item_use_interrupt",
  "conditions": { "item": "minecraft:bread" }
}
```

---

## 16. `item_pickup`

玩家拾取指定物品时触发（捡起掉落物）。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `item` | string | 是 | 物品 ID，支持子串/通配符匹配（只认单值） |

```json
{
  "type": "item_pickup",
  "conditions": { "item": "minecraft:diamond" }
}
```

**捡起一组物品中的任意一件（`any` + 多个单值子条件）：**
```json
{
  "type": "any",
  "continuity": { "window": 100 },
  "conditions": {
    "list": [
      { "type": "item_pickup", "conditions": { "item": "minecraft:iron_boots" } },
      { "type": "item_pickup", "conditions": { "item": "minecraft:ender_pearl" } }
    ]
  }
}
```

> 事件类子条件需要触发器声明 `continuity.window > 0`（上例 = 100 tick / 5s 窗口内捡到任一即触发）；
> `item` 数组与 `mode` 已删除。

---

## 17. `item_drop`

玩家丢弃指定物品时触发（Q 键丢出）。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `item` | string | 是 | 物品 ID，支持子串/通配符匹配 |

```json
{
  "type": "item_drop",
  "conditions": { "item": "minecraft:*" }
}
```

---

## 18. `xp`

玩家的经验条件达成时触发（轮询，默认每 20 ticks ≈ 1 秒检测一次，可按触发器 / 脚本覆盖）。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `level` | int | 否 | 经验等级达到该值（`experienceLevel`） |
| `total` | int | 否 | 累计总经验点达到该值（`totalExperience`，**含已花费**，非当前持有量） |

`level` 与 `total` 至少写一个，同时写则两者都满足（AND）。

```json
{
  "type": "xp",
  "conditions": { "level": 30 }
}
```

```json
{
  "type": "xp",
  "conditions": { "total": 1000 }
}
```

---

## 19. `dimension`

玩家**驻留**在指定维度时触发（轮询，默认每 20 ticks ≈ 1 秒检测一次，可按触发器 / 脚本覆盖）。  
与 `dimension_change`（切换瞬间触发一次）的区别：`dimension` 是状态型，配合 `on_enter` 可实现"进入某维度时"语义。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `dimension` | string | 是 | 维度 ID，支持子串/通配匹配（如 `"mod:*"`） |

```json
{
  "type": "dimension",
  "conditions": { "dimension": "minecraft:the_nether" }
}
```

---

## 20. `observation`

玩家准星注视指定目标时触发（轮询，默认每 5 ticks ≈ 0.25 秒检测一次，可按触发器 / 脚本覆盖，服务端射线）。  
配合 `on_enter` 即"注视进入"语义：首次注视到目标时触发一次，移开后再次注视可再触发（配合 `repeatable`）。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `target` | string | 是 | 目标方块/实体 ID |
| `target_type` | string | 否 | `"block"` 只查方块、`"entity"` 只查实体；不写两者都查、命中距离近者优先 |
| `reach` | number | 否 | 射线距离（格），默认 `4.5` |

```json
{
  "type": "observation",
  "conditions": { "target": "minecraft:sheep", "target_type": "entity" }
}
```

```json
{
  "type": "observation",
  "conditions": { "target": "minecraft:lectern", "target_type": "block", "reach": 6 }
}
```

---

## 21. `inventory`

玩家背包物品检测（轮询，默认每 20 ticks ≈ 1 秒检测一次，可按触发器 / 脚本覆盖）。

支持两类判定（存在检测 / 数量变化）：

| 判定 | 写法 | 说明 |
|------|------|------|
| 存在检测 | 不写 `change` | **全部**拥有时才触发（`items` 里每个模式都要在背包里找得到） |
| 数量增加 | `"change": "increase"` | 任一物品数量增加时触发 |
| 数量减少 | `"change": "decrease"` | 任一物品数量减少时触发 |

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `items` | string[] | 是 | 物品 ID 列表 |
| `change` | string | 否 | `"increase"` 或 `"decrease"` |

**存在检测 — 全部拥有：**
```json
{
  "type": "inventory",
  "conditions": { "items": ["minecraft:diamond", "minecraft:emerald"] }
}
```

**有任一即可 — 用 `any` 组合器 + 多个单值子条件：**
```json
{
  "type": "any",
  "conditions": {
    "list": [
      { "type": "inventory", "conditions": { "items": ["minecraft:diamond"] } },
      { "type": "inventory", "conditions": { "items": ["minecraft:emerald"] } }
    ]
  }
}
```

**数量增加 — 物品变多时触发（任一物品净增即真）：**
```json
{
  "type": "inventory",
  "conditions": { "items": ["minecraft:sponge"], "change": "increase" }
}
```

**数量减少 — 物品变少时触发（装备、放置、消耗）：**
```json
{
  "type": "inventory",
  "conditions": { "items": ["minecraft:diamond_helmet"], "change": "decrease" }
}
```

> `inventory` 的存在检测恒为「全部拥有」；`mode` 字段已删除，需要「任一」时用 `any` 组合器表达。

---

## 22. `structure`

玩家进入指定结构时触发（轮询，默认每 20 ticks ≈ 1 秒检测一次，可按触发器 / 脚本覆盖）。  
按配置级结构注册名匹配（如 `minecraft:village_plains`），支持子串匹配。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `structure` | string | 是 | 结构 ID，支持子串匹配，如 `"village"` 匹配所有村庄变体 |
| `radius` | int | 否 | 检测半径（方块），默认 `0`（仅检测玩家所在方块） |

```json
{
  "type": "structure",
  "conditions": { "structure": "village", "radius": 32 }
}
```

```json
{
  "type": "structure",
  "conditions": { "structure": "minecraft:fortress" }
}
```

常见结构：`minecraft:village_plains`、`minecraft:village_desert`、`minecraft:village_savanna`、`minecraft:village_taiga`、`minecraft:village_snowy`、`minecraft:fortress`、`minecraft:stronghold`、`minecraft:mineshaft`、`minecraft:ancient_city`。

---

## 23. `gamestage`

玩家拥有指定游戏阶段时触发（轮询，默认每 20 ticks ≈ 1 秒检测一次，可按触发器 / 脚本覆盖）。  
需要安装 [GameStages](https://www.curseforge.com/minecraft/mc-mods/gamestages) 模组，未安装时始终返回 `false`。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `stage` | string | 是 | 阶段名称 |

```json
{
  "type": "gamestage",
  "conditions": { "stage": "entered_dungeon" }
}
```

---

## 24. `facing`

玩家**视线朝向**落在指定区间内时触发（轮询，默认每 5 ticks ≈ 0.25 秒检测一次，可按触发器 / 脚本覆盖）。纯角度判定，不需要目标、不需要射线命中。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `yaw1` | number | 是 | yaw 区间起点（度，-180~180；0 = 南，正 = 顺时针） |
| `pitch1` | number | 是 | pitch 区间端点 1（度，-90~90；正 = 向下看） |
| `yaw2` | number | 是 | yaw 区间终点 |
| `pitch2` | number | 是 | pitch 区间端点 2 |

语义：

- **yaw：从 `yaw1` 顺时针扫到 `yaw2`**——跨越 ±180° 自然环绕（`170 → -170` 表示穿过正北的 20° 区间）；`yaw1` 与 `yaw2` 相同（含 `180` / `-180` 这种等价）表示整圈（不限制朝向）；
- **pitch：取 min / max**（两个端点顺序无关）；
- 判定用**玩家实体自身的朝向**（原版参数、服务端同步），与相机脚本 / 模组相机无关。

```json
{
  "type": "facing",
  "conditions": { "yaw1": -30, "pitch1": -20, "yaw2": 30, "pitch2": 20 }
}
```

（例：看向大致南方、上下各 20° 以内。）

---

## 25. `all_of`（组合器：全部满足）

**组合器：全部满足**——`conditions.list` 内每个子条件**全部满足**才触发（轮询，默认每 5 ticks ≈ 0.25 秒，可按触发器 / 脚本覆盖）。`all_of` 与 `any`（§26）同属组合器，不是世界条件类型（实现上与普通类型一样注册，便于复用求值通道）。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `list` | array | 是 | 子条件数组，元素 = `{ "type": ..., "conditions": { ... } }` |

规则：

- **每轮求值都用同一时刻的玩家状态把所有子条件重新算一遍**（无记忆、无等待、首个不满足立即短路）——不会出现“先在 A 处满足条件 1、再到 B 处满足条件 2 也判定成功”；
- 子条件可以是三类：
  - **轮询类**触发器类型：`location` / `facing` / `observation` / `structure` / `biome` / `xp` / `inventory` / `gamestage` / `dimension`（**瞬时语义**：只看此刻是否满足）；
  - **前置条件**（**锁存语义**：发生过即真）：`script_played` / `script_started` / `script_completed`，写法见 §27；
  - **另一个组合器**（`all_of` / `any`，即**嵌套**）；
- 事件类（`advancement` / `entity_kill` / `item_*` 等）不可用——它们带“最近发生过”语义，放进组合会变成“很久以前发生过也算”的误判；
- **支持嵌套**：最多 **8 层**（含顶层组合器自身为第 1 层）；超限 `validate` 报「嵌套超过 8 层」，运行时该子条件按不满足处理（防御，正常路径校验已拦）；
- 子条件数量不设上限；`exit_buffer` 无效（没有可外扩的空间条件）。

```json
{
  "type": "all_of",
  "conditions": {
    "list": [
      { "type": "location", "conditions": { "corner1": { "x": -10, "y": 60, "z": -10 }, "corner2": { "x": 10, "y": 80, "z": 10 } } },
      { "type": "facing", "conditions": { "yaw1": 160, "pitch1": -30, "yaw2": -160, "pitch2": 30 } }
    ]
  }
}
```

（例：站在区域里 **且** 朝向北面 ±20°、上下 ±30° 时才触发。）

嵌套写法（子条件里再放一个组合器）：

```json
{
  "type": "all_of",
  "conditions": {
    "list": [
      { "type": "location", "conditions": { "corner1": { "x": -10, "y": 60, "z": -10 }, "corner2": { "x": 10, "y": 80, "z": 10 } } },
      { "type": "any", "conditions": { "list": [
        { "type": "facing", "conditions": { "yaw1": 160, "pitch1": -30, "yaw2": -160, "pitch2": 30 } },
        { "type": "script_played", "conditions": { "script": "intro_cinematic" } }
      ] } }
    ]
  }
}
```

（例：站在区域里 **且**（朝向北面 ±20° **或** 播放过 `intro_cinematic`）时才触发。）

---

## 26. `any`（组合器：任一满足）

**组合器：任一满足**——`conditions.list` 内**任一**子条件满足即触发（轮询，默认每 5 ticks ≈ 0.25 秒，可按触发器 / 脚本覆盖），命中即短路。与 `all_of` **同构**：同一份 list 结构、同一套子条件求值，只有判定从“全真”改为“任一真”。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `list` | array | 是 | 子条件数组，元素 = `{ "type": ..., "conditions": { ... } }` |

规则与 `all_of` 相同：子条件允许**轮询类**触发器 + **前置条件**（锁存，见 §27）+ **另一个组合器**（嵌套，最多 8 层含顶层）；事件类不可用；`exit_buffer` 无效。

```json
{
  "type": "any",
  "conditions": {
    "list": [
      { "type": "location", "conditions": { "corner1": { "x": -10, "y": 60, "z": -10 }, "corner2": { "x": 10, "y": 80, "z": 10 } } },
      { "type": "facing", "conditions": { "yaw1": -30, "pitch1": -20, "yaw2": 30, "pitch2": 20 } }
    ]
  }
}
```

（例：站在区域里 **或** 看向大致南方 ±30° 时触发。）

---

## 27. 组合器里的前置条件（锁存语义）

前置条件（`requires` 用的 `script_played` / `script_started` / `script_completed`）也可以作为**组合器的子条件**——按条件列表元素的统一写法，数据放在 `conditions` 里：

```json
{
  "type": "any",
  "conditions": {
    "list": [
      { "type": "script_played", "conditions": { "script": "intro_cinematic" } },
      { "type": "facing", "conditions": { "yaw1": 160, "pitch1": -30, "yaw2": -160, "pitch2": 30 } }
    ]
  }
}
```

- **锁存语义**（发生过即真、之后一直为真），与轮询条件的瞬时语义分清：
  - 放进 `all_of`：前置条件解锁后持续满足，其余轮询子条件仍需**此刻**满足；
  - 放进 `any`：前置条件解锁后该子条件持续为真 → 组合在下一轮轮询即命中（这正是“发生过即真”的预期）；
- 判定口径与 `requires` 完全一致；`requires` 字段**不受影响**，两种写法可并存（`requires` 仍是“全部满足”的解锁门槛）；
- 子项里的 `script` 同样会被校验：缺失 / 不是字符串 / 指向不存在的脚本 / 自引用本脚本都会报错；
- 顺序无关：前置条件可以出现在 list 任意位置（求值按列表顺序，`any` 命中即短路、`all_of` 首个不满足即短路）。

---

## 28. `death`

玩家**死亡**时触发（事件驱动，死亡瞬间判定一次）。场景条件按**死亡时刻**记录的维度/群系/坐标判定，不是判定时玩家所在位置；字段全部可选，不写 = 任何死亡都触发。

| 条件字段 | 类型 | 必需 | 说明 |
|---------|------|------|------|
| `dimension` | string | 否 | 场景条件：死亡时的维度（如 `"minecraft:the_nether"`） |
| `biome` | string | 否 | 场景条件：死亡时的群系 |
| `position` | object | 否 | 场景条件：死亡位置点+半径 `{ "x": ..., "y": ..., "z": ... }` |
| `radius` | number | 否 | 配合 `position`，默认 `0` |
| `corner1`/`corner2` | object | 否 | 场景条件：死亡位置所在方体区域（两对角点） |

- **无死因（cause）条件**：只按场景（维度/群系/位置）过滤，不区分摔死/烧死/被谁杀；
- **死亡瞬间触发**：不做重生回调，重生不会再次触发；
- **`repeatable` 语义**：`false`（默认）= 该玩家**一生只触发一次**，触发状态跨死亡/重生持久（按玩家存档）；`true` = 每次死亡都触发；
- **`on_enter` / `exit_buffer` 无效**：事件驱动触发器没有进出区域语义（写了 `on_enter` 等于只触发一次），`validate` 会提示，重复触发请用 `repeatable`；
- **PvP**：玩家 A 击杀玩家 B 时，A 的 `entity_kill`（§5）与 B 的 `death` **各自独立触发**，互不影响。

**任意死亡：**
```json
{ "type": "death" }
```

**下界死亡（主世界死亡不触发）：**
```json
{
  "type": "death",
  "conditions": {
    "dimension": "minecraft:the_nether"
  }
}
```

**死亡位置在指定方体内：**
```json
{
  "type": "death",
  "conditions": {
    "corner1": { "x": -100, "y": 60, "z": -100 },
    "corner2": { "x": 100, "y": 80, "z": 100 }
  }
}
```

---

## 29. `judgment`（第三方判定扩展入口）

`judgment` 可出现在触发器顶层条件、`all_of` / `any` 子项，以及脚本级规则的条件树：

```json
{
  "type": "judgment",
  "conditions": { "id": "mymod:is_sneaking", "args": { "strict": true } }
}
```

- 判定 id 使用 `modid:name`，由第三方模组在初始化期经 `ImmersiveCinematicsApi.registerJudgment(id, arguments, judgment)` 登记；未登记或参数不符在解析 / 校验期报错。
- `args` 可省略；键与类型按注册方声明的 `ObjectDef` 校验，只接受静态值，不接受关键帧。
- 求值返回布尔。触发器侧在服务端轮询 / 事件线程调用，规则侧在客户端主线程调用；单个判定抛出的异常被隔离。
- `judgment` 不计入 27 种内置具名触发器，也不替代内置类型。

---

## 触发定义示例

```json
{
  "meta": {
    "id": "my_cinematic",
    "name": "示例脚本",
    "author": "ImmersiveCinematics",
    "triggers": [
      {
        "id": "on_login",
        "type": "login",
        "repeatable": false,
        "delay": 1.0
      },
      {
        "id": "enter_village",
        "type": "structure",
        "repeatable": true,
        "conditions": {
          "structure": "village",
          "radius": 32
        }
      }
    ]
  }
}
```
