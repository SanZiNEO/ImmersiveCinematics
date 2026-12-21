package com.immersivecinematics.immersive_cinematics.api;

import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.camera.cover.CameraModifier;
import com.immersivecinematics.immersive_cinematics.script.schema.JudgmentRegistry;
import com.immersivecinematics.immersive_cinematics.script.schema.MathModelRegistry;
import com.immersivecinematics.immersive_cinematics.script.schema.PathCurveRegistry;
import com.immersivecinematics.immersive_cinematics.script.track.TrackRegistry;
import com.immersivecinematics.immersive_cinematics.spi.FieldDef;
import com.immersivecinematics.immersive_cinematics.spi.Judgment;
import com.immersivecinematics.immersive_cinematics.spi.MathModel;
import com.immersivecinematics.immersive_cinematics.spi.ModelParams;
import com.immersivecinematics.immersive_cinematics.spi.ObjectDef;
import com.immersivecinematics.immersive_cinematics.spi.PathCapability;
import com.immersivecinematics.immersive_cinematics.spi.PathParamDef;
import com.immersivecinematics.immersive_cinematics.spi.PathParams;
import com.immersivecinematics.immersive_cinematics.spi.PathSpec;
import com.immersivecinematics.immersive_cinematics.spi.TrackSchema;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;
import com.immersivecinematics.immersive_cinematics.spi.TriggerPrerequisite;
import com.immersivecinematics.immersive_cinematics.spi.TriggerType;
import com.immersivecinematics.immersive_cinematics.trigger.server.TriggerRegistry;
import com.immersivecinematics.immersive_cinematics.trigger.server.prereq.PrerequisiteRegistry;
import net.minecraft.util.ResourceLocation;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 统一注册门面（对外稳定面）：第三方模组只通过本类一个入口登记全部扩展点
 * （轨道 / 片段类型 / 对象与对象组 / 触发器 / 判定 / 数学模型 / 路径曲线 / 前置条件 /
 * Base 相机 / 相机 Modifier / HUD 层）。
 *
 * <p><b>不建表</b>：本类<b>不持有任何注册表</b>，每个方法都转发到既有注册表
 * （{@link TrackRegistry}、{@link TriggerRegistry}、{@link MathModelRegistry}、{@link PathCurveRegistry}、
 * {@link PrerequisiteRegistry}、{@link HudLayerRegistry}、{@code CameraManager} 持有的覆盖链）。
 * 冲突检查全部落在本层，内部注册表的既有语义不变。</p>
 *
 * <p><b>注册时机</b>：注册只能在模组初始化期完成，即<b>所有模组初始化完成、首个脚本解析之前</b>。
 * 平台入口在所有初始化器结束后显式冻结（Fabric = 服务端启动前 / 客户端启动完成；Forge = 模组加载完成），
 * 且 {@code ScriptParser.parse} 的首行仍按既有契约兜底冻结；此后本类的一切注册 / 注销调用抛
 * {@link IllegalStateException}，消息含「注册必须在模组初始化期完成」。冻结是进程内一次性的：
 * 跨存档 / 资源重载不重置。{@link #isRegistrationFrozen()} 供第三方自查。</p>
 *
 * <p><b>id 冲突</b>：不静默覆盖。内置轨道 id 受注册表保护；第三方之间的重复登记一律抛
 * {@link IllegalArgumentException}（{@link #registerPathCurve} 的重复判定由 {@link PathCurveRegistry}
 * 自己完成，异常原样上抛）。唯一例外是 HUD 层：后注册覆盖先注册是既定语义，不报错。</p>
 *
 * <p><b>线程契约</b>：注册调用与各自目标注册表的主线程一致——客户端主线程：相机（Base / Modifier）、
 * HUD 层；服务端主线程：触发器、前置条件（事实只读面见 {@link ServerFactsApi}）。轨道 / 片段 / 对象
 * 扩展与判定在 {@link TrackRegistry} 的初始化期完成，不承诺运行期跨线程安全。</p>
 *
 * <p><b>执行契约类型</b>：{@link #registerMathModel} / {@link #registerPathCurve} 的工厂入参仍是既有类型，
 * 位于 {@code math} / {@code math.path} / {@code script.schema} 包（本轮未重编包名，不提供镜像类型）。</p>
 *
 * <p><b>稳定性</b>：本包（{@code api}）内的类型与方法<b>只增不删</b>，语义不变；破坏性变更只允许发生在
 * {@code spi} 包与内部实现。</p>
 */
public final class ImmersiveCinematicsApi {

    private ImmersiveCinematicsApi() {
    }

    // ========== 轨道 ==========

    /**
     * 登记一条第三方轨道类型。
     *
     * <p>内置保护 / id 重复 / schema 自检 / 冻结判定全部由 {@link TrackRegistry#register} 完成：
     * 失败抛 {@link IllegalArgumentException}；已冻结抛 {@link IllegalStateException}。</p>
     *
     * @param id      轨道类型 id（区分大小写；不得与已登记 id 重复）
     * @param schema  对象声明表（{@link TrackSchema#builder()} 构造）
     * @param factory 播放回调工厂（每段活跃期调用一次）
     * @return 原样返回 {@code id}
     * @throws IllegalArgumentException id / schema / factory 非法、id 已登记或 schema 自检不通过
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static TrackTypeId registerTrack(TrackTypeId id, TrackSchema schema,
                                            TrackRegistry.TrackPlayerFactory factory) {
        TrackRegistry.register(id, schema, factory);
        return id;
    }

    /**
     * 给已登记轨道（内置或第三方）追加一个<b>片段类型</b>及其专属对象声明。
     *
     * <p>脚本侧选择该片段类型：{@code clip_type} 写成注册 {@code id}；对象载荷放在
     * {@code extensions.<id>} 下（键 = 对象路径，值 = {@code {"value": ...}} 或
     * {@code {"keyframes": [...]}}）。载荷可省略；省略时按声明默认值 / 必填规则校验。</p>
     *
     * <pre>{@code
     * {
     *   "start_time": 0, "duration": 5, "objects": {},
     *   "clip_type": "mymod:handheld",
     *   "extensions": { "mymod:handheld": { "shake": { "value": 0.4 } } }
     * }
     * }</pre>
     *
     * <p>片段类型声明本身也是该载荷的键：同一个 {@code id} 在一条轨道上只能登记一次（片段类型与
     * 对象扩展共用 id 命名空间）。{@code objects} 仍必须是对象；当片段选择了该 {@code clip_type} 且
     * {@code objects: {}} 时表示不追加宿主对象——宿主对象的必填检查不再阻挡该片段，片段类型 / 扩展
     * 声明照常校验。显式写出的宿主对象保持原有轨道检查。</p>
     *
     * @param track   宿主轨道（必须已登记；内置轨道也可追加）
     * @param id      片段类型 id（{@code modid:name} 形态，不得与同轨道已登记扩展重复）
     * @param objects 该片段类型的对象声明表（{@link ObjectDef#builder} 构造；可为空表）
     * @param factory 播放回调工厂（每段活跃期调用一次；必须返回非 {@code null} 的 {@link
     *                com.immersivecinematics.immersive_cinematics.spi.TrackPlayer}）
     * @return 原样返回 {@code id}
     * @throws IllegalArgumentException 宿主未知、id 形态非法、重复登记、schema 自检失败
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static String registerClipType(TrackTypeId track, String id, List<ObjectDef> objects,
                                          TrackRegistry.TrackPlayerFactory factory) {
        TrackRegistry.registerClipType(track, id, objects, factory);
        return id;
    }

    /**
     * 给已登记轨道追加一个<b>对象扩展</b>（单条对象声明）。
     *
     * <p>脚本侧在 {@code extensions.<id>} 下给该扩展提供对象值：该键<b>出现即启用</b>扩展（值为
     * {@code {}} 表示全部取声明默认值；未出现的扩展 id 不启用）。{@code clipType == null} 表示挂到
     * 该轨道的普通片段（不写 {@code clip_type} 的片段）；非 {@code null} 时只能用于同名片段类型，
     * 脚本需先选择该 {@code clip_type}。</p>
     *
     * <pre>{@code
     * // clipType = null：普通片段
     * { "start_time": 0, "duration": 5, "objects": {},
     *   "extensions": { "mymod:shake": { "shake": { "value": 0.2 } } } }
     *
     * // clipType = "mymod:handheld"：仅该片段类型
     * { "start_time": 0, "duration": 5, "objects": {},
     *   "clip_type": "mymod:handheld",
     *   "extensions": { "mymod:handheld": {}, "mymod:shake": { "shake": { "value": 0.2 } } } }
     * }</pre>
     *
     * <p>示例省略了宿主对象：没有 {@code clip_type} 的普通片段仍照常校验宿主 schema 的必填对象
     * （如 AUDIO 的 {@code sound}）；只有选择了 {@code clip_type} 且 {@code objects:{}} 的命名片段
     * 可以完全省略宿主对象。</p>
     *
     * @param track    宿主轨道（内置或第三方）
     * @param clipType 目标片段类型 id；{@code null} = 普通片段
     * @param id       扩展 id（{@code modid:name} 形态，不得与同轨道已登记扩展重复）
     * @param object   对象声明（{@link ObjectDef#builder} 构造）
     * @param factory  播放回调工厂（每段活跃期调用一次；必须返回非 {@code null} 的 {@link com.immersivecinematics.immersive_cinematics.spi.TrackPlayer}）
     * @return 原样返回 {@code id}
     * @throws IllegalArgumentException 宿主未知、id 形态非法、目标片段类型未知 / 未声明 clip_type、重复登记、schema 自检失败
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static String registerObject(TrackTypeId track, String clipType, String id, ObjectDef object,
                                        TrackRegistry.TrackPlayerFactory factory) {
        TrackRegistry.registerObject(track, clipType, id, object, factory);
        return id;
    }

    /**
     * 给已登记轨道追加一个<b>对象组</b>（多条对象声明共用同一扩展 id 与回调）。
     *
     * <p>脚本写法与 {@link #registerObject} 相同：{@code extensions.<id>} 的值是对象表
     * （对象路径 → {@code {"value": ...}} / {@code {"keyframes": [...]}}）；键出现即启用，{@code {}}
     * 表示全部取声明默认值。组内每条声明照常做类型、默认值、范围、枚举、{@code requires} 与必填校验。</p>
     *
     * @param track    宿主轨道（内置或第三方）
     * @param clipType 目标片段类型 id；{@code null} = 普通片段
     * @param id       扩展 id（{@code modid:name} 形态；一条轨道内唯一）
     * @param objects  对象声明表（非空；声明顺序 = 导出 / 槽位顺序）
     * @param factory  播放回调工厂（每段活跃期调用一次；必须返回非 {@code null} 的 {@link com.immersivecinematics.immersive_cinematics.spi.TrackPlayer}）
     * @return 原样返回 {@code id}
     * @throws IllegalArgumentException 宿主未知、id 形态非法、目标片段类型未知 / 未声明 clip_type、空组、重复登记、schema 自检失败
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static String registerObjectGroup(TrackTypeId track, String clipType, String id,
                                             List<ObjectDef> objects, TrackRegistry.TrackPlayerFactory factory) {
        TrackRegistry.registerObjectGroup(track, clipType, id, objects, factory);
        return id;
    }

    // ========== 触发器 ==========

    /**
     * 登记一个触发器类型。同 id 重复登记抛 {@link IllegalArgumentException}，不静默覆盖。
     *
     * @param type 触发器类型定义（非 null）
     * @throws IllegalArgumentException {@code type == null} 或 id 已登记
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void registerTrigger(TriggerType type) {
        ensureNotFrozen();
        if (type == null) {
            throw new IllegalArgumentException("触发器类型不能为 null");
        }
        String id = type.getId();
        if (id == null || isBlank(id)) {
            throw new IllegalArgumentException("触发器类型 id 不能为空");
        }
        if (TriggerRegistry.get(id) != null) {
            throw new IllegalArgumentException("触发器 id 已登记: " + id);
        }
        TriggerRegistry.register(type);
    }

    // ========== 数学模型 ==========

    /**
     * 登记一个数学模型类型。同 id 重复登记抛 {@link IllegalArgumentException}，不静默覆盖。
     *
     * @param id      注册名（snake_case，与 JSON 的 {@code type} 一致；不得为空白）
     * @param params  参数 schema（键顺序 = 编辑器表单顺序）
     * @param factory 归一参数 → 模型定义
     * @throws IllegalArgumentException id 为空白或已登记
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void registerMathModel(String id, Map<String, FieldDef> params,
                                         Function<ModelParams, MathModel> factory) {
        ensureNotFrozen();
        if (id == null || isBlank(id)) {
            throw new IllegalArgumentException("数学模型类型名不能为空");
        }
        if (MathModelRegistry.types().contains(id)) {
            throw new IllegalArgumentException("数学模型类型已登记: " + id);
        }
        MathModelRegistry.register(id, params, factory);
    }

    // ========== 路径曲线 ==========

    /**
     * 登记一个路径曲线类型。重复登记由 {@link PathCurveRegistry} 判定，
     * 其 {@link IllegalArgumentException} 原样上抛（不静默覆盖）。
     *
     * @param id           注册名（与 JSON 的 {@code type} 一致；不得为空白）
     * @param capabilities 该曲线声明具备的能力
     * @param params       参数 schema（键顺序 = 编辑器表单顺序）
     * @param factory      归一参数 → 路径定义
     * @throws IllegalArgumentException id 为空白；或注册表判定重复 / 参数非法
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void registerPathCurve(String id, Set<PathCapability> capabilities,
                                         List<PathParamDef> params,
                                         Function<PathParams, PathSpec> factory) {
        ensureNotFrozen();
        if (id == null || isBlank(id)) {
            throw new IllegalArgumentException("曲线类型名不能为空");
        }
        PathCurveRegistry.register(id, capabilities, params, factory);
    }

    // ========== 前置条件 ==========

    /**
     * 登记一个触发器前置条件类型。同 id 重复登记抛 {@link IllegalArgumentException}，不静默覆盖。
     *
     * @param id           类型标识（建议 {@code modid:name}）
     * @param prerequisite 求值器
     * @throws IllegalArgumentException id 为空白或已登记
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void registerPrerequisite(String id, TriggerPrerequisite prerequisite) {
        ensureNotFrozen();
        if (id == null || isBlank(id)) {
            throw new IllegalArgumentException("前置条件类型名不能为空");
        }
        if (prerequisite == null) {
            throw new IllegalArgumentException("前置条件求值器不能为 null: " + id);
        }
        if (PrerequisiteRegistry.has(id)) {
            throw new IllegalArgumentException("前置条件类型已登记: " + id);
        }
        PrerequisiteRegistry.register(id, prerequisite);
    }

    // ========== 相机（客户端） ==========

    /**
     * 登记一层 Base 相机。线程 = 客户端主线程；注册 / 注销与每帧求值同线程。
     *
     * @param provider Base 层实现（非 null）
     * @throws IllegalArgumentException {@code provider == null}
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void registerBaseCamera(BaseCameraProvider provider) {
        ensureNotFrozen();
        if (provider == null) {
            throw new IllegalArgumentException("Base 相机层不能为 null");
        }
        CameraManager.INSTANCE.registerBaseCamera(provider);
    }

    /**
     * 注销一层 Base 相机；未注册过时为无操作。线程 = 客户端主线程。
     *
     * @param provider 先前登记的 Base 层（非 null）
     * @throws IllegalArgumentException {@code provider == null}
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void unregisterBaseCamera(BaseCameraProvider provider) {
        ensureNotFrozen();
        if (provider == null) {
            throw new IllegalArgumentException("Base 相机层不能为 null");
        }
        CameraManager.INSTANCE.unregisterBaseCamera(provider);
    }

    /**
     * 登记一条相机 Modifier。线程 = 客户端主线程；注册 / 注销与每帧求值同线程。
     *
     * @param modifier Modifier 实现（非 null）
     * @throws IllegalArgumentException {@code modifier == null}
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void registerCameraModifier(CameraModifier modifier) {
        ensureNotFrozen();
        if (modifier == null) {
            throw new IllegalArgumentException("相机 Modifier 不能为 null");
        }
        CameraManager.INSTANCE.registerCameraModifier(modifier);
    }

    /**
     * 注销一条相机 Modifier；未注册过时为无操作。线程 = 客户端主线程。
     *
     * @param modifier 先前登记的 Modifier（非 null）
     * @throws IllegalArgumentException {@code modifier == null}
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void unregisterCameraModifier(CameraModifier modifier) {
        ensureNotFrozen();
        if (modifier == null) {
            throw new IllegalArgumentException("相机 Modifier 不能为 null");
        }
        CameraManager.INSTANCE.unregisterCameraModifier(modifier);
    }

    // ========== HUD 层（客户端） ==========

    /**
     * 注册一个 overlay 到指定分类。转发到唯一注册表 {@link HudLayerRegistry}；后注册覆盖先注册
     * 是既定语义（不报错）。线程 = 客户端主线程。
     *
     * @param overlayId overlay 资源 ID（null 由注册表静默忽略）
     * @param category  分类名（空串按「未指定分类」处理）
     * @throws IllegalStateException 注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void registerHudLayer(ResourceLocation overlayId, String category) {
        ensureNotFrozen();
        HudLayerRegistry.register(overlayId, category);
    }

    /**
     * 注册一个 overlay，分类 = 资源 ID 字符串。转发到 {@link HudLayerRegistry}。线程 = 客户端主线程。
     *
     * @param overlayId overlay 资源 ID（null 由注册表静默忽略）
     * @throws IllegalStateException 注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void registerHudLayer(ResourceLocation overlayId) {
        ensureNotFrozen();
        HudLayerRegistry.register(overlayId);
    }

    // ========== 判定 ==========

    /**
     * 登记一个触发器与规则条件共用的<b>判定</b>。
     *
     * <p>脚本侧在触发器或规则的条件树里写判定叶子（顶层或 {@code all_of} / {@code any} 子项均可）：</p>
     *
     * <pre>{@code
     * { "type": "judgment",
     *   "conditions": { "id": "mymod:is_sneaking", "args": { "strict": true } } }
     * }</pre>
     *
     * <p>{@code args} 可省略：缺省 / 可选参数按 {@code arguments} 声明处理（有默认值取默认值，无默认值且
     * 非必填则不传给判定）。每个参数的键 = {@link ObjectDef#path()}，值类型 / 枚举 / 范围按声明校验；
     * 参数是静态值，不参与关键帧采样。触发器与规则各自传入自己的上下文，判定实现只返回布尔结果。</p>
     *
     * @param id        判定 id（{@code modid:name} 形态；全局唯一，不得重复登记）
     * @param arguments 参数声明表（按声明顺序；可为空表）
     * @param judgment  求值实现（非 null；调用线程 = 对应的服务端轮询 / 客户端规则求值线程）
     * @throws IllegalArgumentException id 非法 / 已登记、参数声明自检失败、{@code judgment == null}
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static void registerJudgment(String id, List<ObjectDef> arguments, Judgment judgment) {
        ensureNotFrozen();
        if (id == null || isBlank(id)) {
            throw new IllegalArgumentException("判定 id 不能为空");
        }
        JudgmentRegistry.register(id, arguments, judgment);
    }

    // ========== 状态 ==========

    /**
     * 注册表是否已冻结（= 平台入口已关闭注册窗口，或首个脚本已开始解析）。
     *
     * @return {@code true} = 此后一切注册 / 注销调用都会失败
     */
    public static boolean isRegistrationFrozen() {
        return TrackRegistry.isFrozen();
    }

    private static void ensureNotFrozen() {
        if (TrackRegistry.isFrozen()) {
            throw new IllegalStateException("注册已冻结：注册必须在模组初始化期完成（首个脚本解析前）");
        }
    }

    /** Java 8 等价 {@code String#isBlank()}：空串或全部字符都是空白（{@link Character#isWhitespace(int)}）。 */
    private static boolean isBlank(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isWhitespace(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
