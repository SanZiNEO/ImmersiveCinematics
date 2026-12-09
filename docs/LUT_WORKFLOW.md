# Immersive Cinematics — LUT 工作流（创作者向）

如何得到适配本模组的 `.cube`：从捕获游戏帧、在专业调色工具里调色、导出 LUT，到在脚本里引用它。

脚本字段的完整参考见 [SCRIPT_FORMAT.md](./SCRIPT_FORMAT.md)；媒体工具的定位与失败行为见 [media.md](./modules/media.md)。

---

## 一、总原则：运行时只读只执行

- **调配在专业工具，模组只做应用**：模组运行时对 `.cube` 只做两件事——解析（读文件、建表）与查表（逐像素查表、插值、强度混合）。它不生成 LUT、不编辑 LUT，也不做智能补偿。
- **对游戏画面直接调出来的 cube，输入域天然匹配**：捕获帧就是游戏自己的输出画面，在它上面调色导出的 cube，输入域与游戏内画面一致。
- **这是解决“现成 cube 错位”的根本方法**：别人的 cube（为电影素材或别的游戏调的）输入域与游戏画面不一致，套上后效果容易错位。例如远景的绿色不变黄，说明该 LUT 的映射在当前画面分布上不生效。从游戏帧出发调色、导出的 cube 不存在这个问题。
- 运行时管线：`v = pow(c, lut_input_gamma)`（输入域修正，缺省不改）→ 查 3D 表 → `c = mix(c, lut(c), lut_strength)`（强度混合）。

---

## 二、制作步骤

### 1. 捕获游戏帧

在 `targets/fabric-1.20.1/` 下启动开发客户端：

```bash
cd targets/fabric-1.20.1
ICINEMATICS_CAPTURE=1 ./gradlew runClient --args='--quickPlaySingleplayer MyWorld'
```

Windows：

```bat
cd targets\fabric-1.20.1
set ICINEMATICS_CAPTURE=1
gradlew.bat runClient --args="--quickPlaySingleplayer MyWorld"
```

- 把 `MyWorld` 换成开发环境里的存档名。进入世界后按存档内的触发条件播放；没有 `login` 触发时，用 `/icinematics play <脚本相对路径>` 手动起播。
- 产物在 `targets/fabric-1.20.1/run/lane-captures/`：`frame[-rK].png` 是窗口终帧，也就是调色要导入的原画。首轮无后缀，之后每轮带 `-r2`、`-r3` 等；挑一张构图与光照合适的即可。

### 2. 导入调色工具

把捕获帧导入 **DaVinci Resolve** 或同类调色工具，在它上面调曝光、对比、色轮、曲线。

### 3. 导出 `.cube`

调色满意后，用工具里的 **Generate 3D LUT**（导出 3D LUT）功能导出 `.cube` 文件：

- **33³ 最常用**；解析器兼容 Adobe / IRIDAS `.cube` 规格与 DaVinci Resolve 的变体。
- 需要 1D shaper + 3D 组合的 cube 也支持，解析器同时识别 `DOMAIN_MIN` / `DOMAIN_MAX`。

### 4. 放入资源目录

开发环境：

```text
targets/fabric-1.20.1/run/immersive_cinematics/resource/
```

正式安装：

```text
<游戏目录>/immersive_cinematics/resource/
```

文件名就是脚本里的引用名，起一个能认出来的名字。

### 5. 在脚本里引用（ADJUST 轨）

LUT 是 master 级处理，只写在 **ADJUST 轨道**的片段上，作用于整个世界画面；相机片段上写 `lut` 无效（会被校验拦下）。字段全部放进片段的 `objects`：

```json
{
  "type": "ADJUST",
  "clips": [
    {
      "start_time": 6,
      "duration": 6,
      "objects": {
        "lut": { "value": "Teal and Orange.cube" },
        "lut_input_gamma": { "value": 1.0 },
        "lut_strength": {
          "keyframes": [
            { "time": 0, "value": 0 },
            { "time": 1, "value": 1 },
            { "time": 5, "value": 1 },
            { "time": 6, "value": 0 }
          ]
        }
      }
    }
  ]
}
```

三个字段：

| 字段 | 对象路径 | 类型 | 缺省 | 说明 |
|---|---|---|---|---|
| `lut` | `objects.lut` | string | 不写 = 无 LUT | `resource/` 目录下的 `.cube` 文件名，不是路径 |
| `lut_strength` | `objects.lut_strength` | float | `1` | 混合强度 `0~1`；可打关键帧，写回 `0` 即该 LUT 淡出 |
| `lut_input_gamma` | `objects.lut_input_gamma` | float | `1.0` | 输入域修正，必须大于 `0`；查表前 `v = pow(c, gamma)` |

- **关键帧时间**是片段局部秒，从 `0` 开始，不是时间线绝对秒。
- **`lut_strength`**：`0` 完全不生效、`1` 全量生效，中间值按比例混合；写了 `lut` 而未写 `lut_strength` 时按全量生效。做渐入渐出就在关键帧上拉它。
- **`lut_input_gamma`**：给现成 cube 准备的纠偏口。现成 cube 套上后整体偏亮或偏色时，试 `0.45` 或 `2.2` 两个方向，取观感正确的一边。自制的、从游戏帧调的 cube 一般保持 `1.0`。

---

## 三、注意事项

1. **商业版权 LUT 不入库**：仓库只带解析代码，不含商业 LUT。需要 `.cube` 时自行准备，并放进 `resource/` 目录。
2. **文件形式**：只接受 `.cube`（扩展名大小写不敏感）；文件名不能含路径分隔符（`/`、`\`、`:`），只能放在 `resource/` 下，不存在路径穿越。
3. **只动 RGB**：调色只作用于颜色通道，alpha 直通。透明度由合成层的 `opacity` 管理，和 LUT 无关。
4. **不影响 GUI**：LUT 作用于世界画面（master 级，合成之后、GUI 之前）；黑边、字幕、跳过提示等 GUI 层内容不会被套色。
5. **解析实现**：纯解析在 `core/src/main/java/com/immersivecinematics/immersive_cinematics/script/CubeLut.java`，运行时加载与缓存由 `runtimes/mc-1.20-1.21/.../script/CubeLutLoader.java` 负责；F3+T 资源重载会清空解析缓存。

---

## 四、微调的两条路

1. **外部工具调 cube（本文档路线）**：回到调色工具修改，重新导出 `.cube` 覆盖旧文件或换个文件名。
2. **编辑器内的 LUT 微调（路线图预留，尚未实现）**：曲线手柄、模板、预设这类调色微调计划放在编辑器阶段。当前版本没有该入口，使用外部工具即可。
