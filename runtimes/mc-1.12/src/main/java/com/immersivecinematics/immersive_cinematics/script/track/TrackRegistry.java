package com.immersivecinematics.immersive_cinematics.script.track;

import com.immersivecinematics.immersive_cinematics.camera.CameraManager;
import com.immersivecinematics.immersive_cinematics.overlay.OverlayManager;
import com.immersivecinematics.immersive_cinematics.script.ScriptPlayer;
import com.immersivecinematics.immersive_cinematics.script.schema.ObjectSchemaValidator;
import com.immersivecinematics.immersive_cinematics.script.schema.TrackSchemas;
import com.immersivecinematics.immersive_cinematics.script.schema.TrackTypeSchema;
import com.immersivecinematics.immersive_cinematics.spi.ObjectDef;
import com.immersivecinematics.immersive_cinematics.spi.TrackSchema;
import com.immersivecinematics.immersive_cinematics.spi.TrackTypeId;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 轨道类型注册表：id → （schema + 播放工厂 + 槽位布局 + 片段附件登记）。
 *
 * <p>插入顺序 = 编辑器 / 导出的轨道顺序。内置 7 轨在 {@link #ensureBuiltins()} 首次调用时按
 * {@link BuiltinTracks#ids()} 的顺序登记（schema 来自 {@code TrackSchemas}），并立刻跑一次
 * {@link ObjectSchemaValidator#validateOrThrow} 做声明错误的 fail-fast（与旧 {@code SchemaRegistry}
 * 静态块同一口径）。驱动类<b>不</b>在登记期解析：内置驱动的具体类型只在客户端
 * {@link #createDriver} 时加载，专用服务端仅解析 / 校验脚本时不触碰客户端类。</p>
 *
 * <p>第三方注册走 {@link #register}（完整轨道）与 {@link #registerClipType} /
 * {@link #registerObject} / {@link #registerObjectGroup}（已有轨道上的片段附件），只允许在模组初始化期
 * （{@link #freeze()} 之前）完成；注册时逐条做结构自检，失败立即抛异常（不把坏 schema 留到运行期）。</p>
 *
 * <p><b>片段附件是加法子类型</b>：带 {@code clip_type} / {@code extensions} 的片段仍是宿主轨道上的普通
 * 片段，宿主驱动按原逻辑照常驱动它（显式宿主对象走原有校验；{@code objects:{}} 表示不追加宿主对象，
 * 但宿主运行时的缺省行为仍在）。附件回调由独立的 {@link ClipExtensionDriver} 与宿主驱动并行驱动，
 * 共享同一播放头与执行事实。要在没有任何宿主行为的轨道上挂纯回调，用内联 {@code EVENT} 片段
 * （脚本级独立 {@code EVENT} 片段不建驱动，故解析期直接拒绝其附件）。</p>
 */
public final class TrackRegistry {

    /** 内置轨驱动工厂：{@code (player, originPos, cameraManager, overlayManager, trackIndex) -> TrackDriver}。 */
    @FunctionalInterface
    public interface TrackDriverFactory {
        TrackDriver create(ScriptPlayer player, Vec3d originPos, CameraManager cameraManager,
                           OverlayManager overlayManager, int trackIndex);
    }

    /** 第三方轨播放回调工厂（每段活跃期新建一个 {@code spi.TrackPlayer}）。 */
    @FunctionalInterface
    public interface TrackPlayerFactory {
        com.immersivecinematics.immersive_cinematics.spi.TrackPlayer create();
    }

    /**
     * 一条片段附件登记：播放工厂与其 schema 原子地挂在宿主轨道上。
     *
     * @param id               附件 id（{@code modid:name}；也是脚本 {@code extensions} 的键）
     * @param clipType         目标片段类型 id；{@code null} = 普通片段（不写 {@code clip_type}）
     * @param declaresClipType {@code true} = 本条是片段类型本身（脚本用 {@code clip_type} 选择）；
     *                         {@code false} = 挂在普通片段或某个片段类型上的对象 / 对象组扩展
     * @param schemaId         采样 / 解析用的私有 schema 地址（{@code 宿主id\0附件id}，不是脚本轨道 id）
     * @param schema           该附件的对象声明表（注册时的同一批 {@link ObjectDef} 实例）
     * @param factory          每段活跃期调用一次的播放回调工厂
     */
    public static final class ClipRegistration {
        private final String id;
        private final String clipType;
        private final boolean declaresClipType;
        private final TrackTypeId schemaId;
        private final TrackTypeSchema schema;
        private final TrackPlayerFactory factory;

        public ClipRegistration(String id, String clipType, boolean declaresClipType,
                                TrackTypeId schemaId, TrackTypeSchema schema, TrackPlayerFactory factory) {
            this.id = id;
            this.clipType = clipType;
            this.declaresClipType = declaresClipType;
            this.schemaId = schemaId;
            this.schema = schema;
            this.factory = factory;
        }

        public String id() {
            return id;
        }

        public String clipType() {
            return clipType;
        }

        public boolean declaresClipType() {
            return declaresClipType;
        }

        public TrackTypeId schemaId() {
            return schemaId;
        }

        public TrackTypeSchema schema() {
            return schema;
        }

        public TrackPlayerFactory factory() {
            return factory;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof ClipRegistration)) {
                return false;
            }
            ClipRegistration that = (ClipRegistration) other;
            return declaresClipType == that.declaresClipType
                    && java.util.Objects.equals(id, that.id)
                    && java.util.Objects.equals(clipType, that.clipType)
                    && java.util.Objects.equals(schemaId, that.schemaId)
                    && java.util.Objects.equals(schema, that.schema)
                    && java.util.Objects.equals(factory, that.factory);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(id, clipType, declaresClipType, schemaId, schema, factory);
        }

        @Override
        public String toString() {
            return "ClipRegistration[id=" + id + ", clipType=" + clipType
                    + ", declaresClipType=" + declaresClipType + ", schemaId=" + schemaId
                    + ", schema=" + schema + ", factory=" + factory + "]";
        }
    }

    private static final class Entry {
        private final TrackTypeSchema schema;
        private final TrackPlayerFactory playerFactory;
        private final Map<String, Integer> pathSlots;
        private final boolean builtin;
        private final Map<String, ClipRegistration> clipRegistrations;

        Entry(TrackTypeSchema schema, TrackPlayerFactory playerFactory,
              Map<String, Integer> pathSlots, boolean builtin,
              Map<String, ClipRegistration> clipRegistrations) {
            this.schema = schema;
            this.playerFactory = playerFactory;
            this.pathSlots = pathSlots;
            this.builtin = builtin;
            this.clipRegistrations = clipRegistrations;
        }

        TrackTypeSchema schema() {
            return schema;
        }

        TrackPlayerFactory playerFactory() {
            return playerFactory;
        }

        Map<String, Integer> pathSlots() {
            return pathSlots;
        }

        boolean builtin() {
            return builtin;
        }

        Map<String, ClipRegistration> clipRegistrations() {
            return clipRegistrations;
        }
    }

    private static final Map<TrackTypeId, Entry> ENTRIES = new LinkedHashMap<>();
    private static final Pattern EXTENSION_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    // A private schema address for the existing object parser and sampler. It is never a script track id.
    private static final char SCOPE_SEPARATOR = '\0';

    private static volatile boolean builtinsReady;
    private static volatile boolean frozen;

    private TrackRegistry() {}

    /**
     * 登记内置 7 轨（幂等）。首次调用时按固定顺序登记并做一次全量 schema 自检。
     * <p>Only schemas are initialized here. Driver classes are resolved on the client when playback starts.</p>
     *
     * @throws IllegalStateException 内置 schema 自检失败（声明错误在启动期暴露）
     */
    public static void ensureBuiltins() {
        if (builtinsReady) {
            return;
        }
        synchronized (TrackRegistry.class) {
            if (builtinsReady) {
                return;
            }
            Map<TrackTypeId, TrackTypeSchema> schemas = TrackSchemas.all();
            ObjectSchemaValidator.validateOrThrow(schemas);
            for (TrackTypeId id : BuiltinTracks.ids()) {
                TrackTypeSchema schema = schemas.get(id);
                if (schema == null) {
                    throw new IllegalStateException("内置轨道缺少 schema: " + id);
                }
                ENTRIES.put(id, new Entry(schema, null, compileSlots(schema.objects()), true, new LinkedHashMap<>()));
            }
            builtinsReady = true;
        }
    }

    /**
     * 登记一条第三方轨道。
     *
     * @param id      轨道类型 id（不得与已登记 id 重复）
     * @param schema  对象声明表（{@link TrackSchema#builder()} 构造）
     * @param factory 播放回调工厂（每段活跃期调用一次）
     * @return 恒 {@code true}（登记成功）
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     * @throws IllegalArgumentException id / schema / factory 非法、id 已登记、或 schema 自检不通过
     */
    public static synchronized boolean register(TrackTypeId id, TrackSchema schema, TrackPlayerFactory factory) {
        ensureBuiltins();
        if (frozen) {
            throw new IllegalStateException("轨道注册已冻结：注册必须在模组初始化期完成（当前 id: " + id + "）");
        }
        if (id == null || id.id().indexOf(SCOPE_SEPARATOR) >= 0) {
            throw new IllegalArgumentException("Invalid track type id: " + id);
        }
        if (schema == null) {
            throw new IllegalArgumentException("轨道 schema 不能为 null: " + id);
        }
        if (factory == null) {
            throw new IllegalArgumentException("轨道播放器工厂不能为 null: " + id);
        }
        Entry existing = ENTRIES.get(id);
        if (existing != null) {
            throw new IllegalArgumentException("轨道类型已登记: " + id
                    + (existing.builtin() ? "（内置轨道 id 受保护）" : ""));
        }
        TrackTypeSchema trackTypeSchema = new TrackTypeSchema(schema.objects(), Collections.emptyMap());
        validateSchema(id, trackTypeSchema);
        ENTRIES.put(id, new Entry(trackTypeSchema, factory, compileSlots(schema.objects()), false, new LinkedHashMap<>()));
        return true;
    }

    /**
     * 给已登记轨道（内置或第三方）登记一个片段类型及其专属对象声明。
     *
     * <p>片段类型与对象 / 对象组扩展共用同一 id 命名空间：同一条轨道上同一个 id 只能登记一次。
     * 脚本用 {@code clip_type} 选择本类型，载荷写在 {@code extensions.<id>} 下（可省略，按声明缺省 /
     * 必填规则校验）。本类型是宿主轨道的<b>加法子类型</b>：片段仍按宿主轨道正常播放，本回调并行驱动。</p>
     *
     * @param track   宿主轨道（必须已登记；内置轨道也可追加）
     * @param id      片段类型 id（{@code modid:name} 形态）
     * @param objects 对象声明表（可为空表；空表 = 纯计时回调）
     * @param factory 播放回调工厂（每段活跃期调用一次）
     * @throws IllegalArgumentException 宿主未知、id 形态非法、重复登记、schema 自检失败
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static synchronized void registerClipType(TrackTypeId track, String id, List<ObjectDef> objects,
                                                     TrackPlayerFactory factory) {
        registerClipContent(track, id, id, true, objects, factory);
    }

    /**
     * 给已登记轨道登记一个单对象扩展。
     *
     * <p>脚本在 {@code extensions.<id>} 下提供对象值；该键出现即启用扩展（{@code {}} = 全部取声明缺省）。
     * {@code clipType == null} 表示挂在普通片段（不写 {@code clip_type}）上；非 {@code null} 时只能挂在
     * 已登记的该片段类型上，且脚本必须先选择该 {@code clip_type}。</p>
     *
     * @param track    宿主轨道（内置或第三方）
     * @param clipType 目标片段类型 id；{@code null} = 普通片段
     * @param id       扩展 id（{@code modid:name} 形态；同轨道唯一）
     * @param object   对象声明
     * @param factory  播放回调工厂（每段活跃期调用一次）
     * @throws IllegalArgumentException 宿主未知、id 形态非法、目标片段类型未知 / 非片段类型、重复登记、schema 自检失败
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static synchronized void registerObject(TrackTypeId track, String clipType, String id, ObjectDef object,
                                                   TrackPlayerFactory factory) {
        requireRegistrationOpen();
        if (object == null) throw new IllegalArgumentException("Object declaration cannot be null: " + id);
        registerClipContent(track, clipType, id, false, Collections.singletonList(object), factory);
    }

    /**
     * 给已登记轨道登记一个对象组（多条声明共用同一扩展 id 与回调）。
     *
     * <p>脚本写法与 {@link #registerObject} 相同；组内每条声明照常做类型、缺省、范围、枚举、
     * {@code requires} 与必填校验。声明顺序 = 采样槽位顺序。</p>
     *
     * @param track    宿主轨道（内置或第三方）
     * @param clipType 目标片段类型 id；{@code null} = 普通片段
     * @param id       扩展 id（{@code modid:name} 形态；同轨道唯一）
     * @param objects  非空对象声明表
     * @param factory  播放回调工厂（每段活跃期调用一次）
     * @throws IllegalArgumentException 宿主未知、id 形态非法、目标片段类型未知 / 非片段类型、空组、重复登记、schema 自检失败
     * @throws IllegalStateException    注册表已冻结（注册必须在模组初始化期完成）
     */
    public static synchronized void registerObjectGroup(TrackTypeId track, String clipType, String id,
                                                        List<ObjectDef> objects, TrackPlayerFactory factory) {
        requireRegistrationOpen();
        if (objects == null || objects.isEmpty()) throw new IllegalArgumentException("Empty object group: " + id);
        registerClipContent(track, clipType, id, false, objects, factory);
    }

    private static void registerClipContent(TrackTypeId track, String clipType, String id, boolean declaresClipType,
                                            List<ObjectDef> objects, TrackPlayerFactory factory) {
        ensureBuiltins();
        requireRegistrationOpen();
        Entry entry = ENTRIES.get(track);
        if (entry == null) throw new IllegalArgumentException("Unknown host track: " + track);
        if (!isExtensionId(id) || factory == null || objects == null) {
            throw new IllegalArgumentException("Expected a namespaced id, object declarations and a factory: " + id);
        }
        if (entry.clipRegistrations().containsKey(id)) {
            throw new IllegalArgumentException("Clip extension already registered on " + track + ": " + id);
        }
        if (!declaresClipType && clipType != null) {
            ClipRegistration target = entry.clipRegistrations().get(clipType);
            if (target == null || !target.declaresClipType()) {
                throw new IllegalArgumentException("Unknown clip type on " + track + ": " + clipType);
            }
        }
        TrackTypeId schemaId = TrackTypeId.of(track.id() + SCOPE_SEPARATOR + id);
        TrackTypeSchema schema = new TrackTypeSchema(ObjectSchemaValidator.indexDeclarations(objects),
                Collections.emptyMap());
        validateSchema(TrackTypeId.of(track.id() + "/" + id), schema);
        entry.clipRegistrations().put(id, new ClipRegistration(id, clipType, declaresClipType, schemaId, schema, factory));
    }

    private static void validateSchema(TrackTypeId id, TrackTypeSchema schema) {
        List<String> issues = ObjectSchemaValidator.validateEntry(id, schema);
        if (!issues.isEmpty()) {
            throw new IllegalArgumentException("轨道 schema 自检失败: " + id + "\n" + String.join("\n", issues));
        }
        ObjectSchemaValidator.validateDefaults(schema.objects());
    }

    public static boolean isExtensionId(String id) {
        return id != null && EXTENSION_ID.matcher(id).matches();
    }

    public static ClipRegistration clipRegistration(TrackTypeId track, String id) {
        ensureBuiltins();
        Entry entry = ENTRIES.get(track);
        return entry == null ? null : entry.clipRegistrations().get(id);
    }

    public static List<ClipRegistration> clipRegistrations(TrackTypeId track) {
        ensureBuiltins();
        Entry entry = ENTRIES.get(track);
        return entry == null ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(entry.clipRegistrations().values()));
    }

    public static boolean hasClipRegistrations(TrackTypeId track) {
        ensureBuiltins();
        Entry entry = ENTRIES.get(track);
        return entry != null && !entry.clipRegistrations().isEmpty();
    }

    public static boolean isBuiltin(TrackTypeId track) {
        ensureBuiltins();
        Entry entry = ENTRIES.get(track);
        return entry != null && entry.builtin();
    }

    /**
     * 取轨道 schema。
     *
     * @param id 轨道类型 id
     * @return schema；未登记返回 {@link TrackTypeSchema#EMPTY}（永不 {@code null}）
     */
    public static TrackTypeSchema schema(TrackTypeId id) {
        ensureBuiltins();
        if (id == null) return TrackTypeSchema.EMPTY;
        String name = id.id();
        int separator = name.indexOf(SCOPE_SEPARATOR);
        if (separator >= 0) {
            ClipRegistration registration = clipRegistration(TrackTypeId.of(name.substring(0, separator)),
                    name.substring(separator + 1));
            return registration == null ? TrackTypeSchema.EMPTY : registration.schema();
        }
        Entry entry = ENTRIES.get(id);
        return entry != null ? entry.schema() : TrackTypeSchema.EMPTY;
    }

    /**
     * 取注册期编译好的路径 → 槽位表。
     *
     * <p>接受普通轨道 id，也接受 {@link ClipRegistration#schemaId()} 这类片段附件作用域地址
     * （与 {@link #schema(TrackTypeId)} 同一解析口径）。</p>
     *
     * @param id 轨道类型 id 或片段附件作用域地址
     * @return 不可变映射；未登记返回空表
     */
    public static Map<String, Integer> pathSlots(TrackTypeId id) {
        ensureBuiltins();
        if (id == null) return Collections.emptyMap();
        String name = id.id();
        int separator = name.indexOf(SCOPE_SEPARATOR);
        if (separator >= 0) {
            ClipRegistration registration = clipRegistration(TrackTypeId.of(name.substring(0, separator)),
                    name.substring(separator + 1));
            return registration == null ? Collections.emptyMap() : compileSlots(registration.schema().objects());
        }
        Entry entry = ENTRIES.get(id);
        return entry != null ? entry.pathSlots() : Collections.emptyMap();
    }

    /**
     * 按轨道 id 创建驱动。
     *
     * <p>内置轨：{@code EVENT} 没有宿主驱动；若该轨道登记过片段附件，则返回仅驱动<b>内联</b>附件片段的
     * {@link ClipExtensionDriver}（脚本级独立 {@code EVENT} 片段不建隐式轨道，解析期已拒绝其附件）。
     * 其余内置轨返回原有具体驱动；有附件登记时 CAMERA / AUDIO 保留具体类型（相机交接 / 逐 lane 调色 /
     * 音频控制依赖 {@code instanceof}），其它内置轨包一层 {@link ClipExtensionDriver}。</p>
     *
     * <p>第三方轨：宿主播放由 {@link ExternalTrackDriver} 驱动；有附件登记时再并行包一层附件驱动。</p>
     *
     * @param id            轨道类型 id
     * @param player        所属播放器
     * @param originPos     相对模式基准位置
     * @param cameraManager 相机管理器（CAMERA 轨需要）
     * @param overlayManager 覆盖层管理器（LETTERBOX / OVERLAY 轨需要）
     * @param trackIndex    轨道索引
     * @return 驱动；无宿主驱动且无附件登记的 {@code EVENT} 轨返回 {@code null}
     * @throws IllegalArgumentException 未登记的 id
     */
    public static TrackDriver createDriver(TrackTypeId id, ScriptPlayer player, Vec3d originPos,
                                           CameraManager cameraManager, OverlayManager overlayManager,
                                           int trackIndex) {
        ensureBuiltins();
        Entry entry = id == null ? null : ENTRIES.get(id);
        if (entry == null) {
            throw new IllegalArgumentException("未知轨道类型: " + id);
        }
        return ClientDrivers.create(entry, id, player, originPos, cameraManager, overlayManager, trackIndex);
    }

    private static final class ClientDrivers {
        static TrackDriver create(Entry entry, TrackTypeId id, ScriptPlayer player, Vec3d originPos,
                                  CameraManager cameraManager, OverlayManager overlayManager, int trackIndex) {
            ClipExtensionDriver extensions = entry.clipRegistrations().isEmpty() ? null
                    : new ClipExtensionDriver(player, trackIndex);
            if (entry.builtin()) {
                return BuiltinTrackDrivers.create(id, player, originPos, cameraManager, overlayManager,
                        trackIndex, extensions);
            }
            ExternalTrackDriver driver = new ExternalTrackDriver(id, player, trackIndex, entry.playerFactory());
            return extensions == null ? driver : ClipExtensionDriver.attach(driver, extensions);
        }
    }

    /**
     * 该 id 是否已登记（内置或第三方）。
     *
     * @param id 轨道类型 id
     * @return 已登记返回 {@code true}
     */
    public static boolean isKnown(TrackTypeId id) {
        ensureBuiltins();
        return id != null && ENTRIES.containsKey(id);
    }

    /**
     * 脚本名 → 轨道 id：先按精确 id 匹配（内置 + 第三方），未命中且大写化后命中<b>内置</b> id 时返回它
     * （兼容脚本里的小写写法）；否则 {@code null}。
     *
     * @param raw 脚本里的轨道类型名
     * @return 轨道 id；未知返回 {@code null}
     */
    public static TrackTypeId resolve(String raw) {
        ensureBuiltins();
        if (raw == null) {
            return null;
        }
        for (TrackTypeId id : ENTRIES.keySet()) {
            if (id.id().equals(raw)) {
                return id;
            }
        }
        String upper = raw.toUpperCase(Locale.ROOT);
        if (upper.equals(raw)) {
            return null;
        }
        for (Map.Entry<TrackTypeId, Entry> entry : ENTRIES.entrySet()) {
            if (entry.getValue().builtin() && entry.getKey().id().equals(upper)) {
                return entry.getKey();
            }
        }
        return null;
    }

    /**
     * 已登记轨道（不可变快照，插入顺序）。
     *
     * @return id 列表
     */
    public static List<TrackTypeId> registered() {
        ensureBuiltins();
        return Collections.unmodifiableList(new ArrayList<>(ENTRIES.keySet()));
    }

    /**
     * 内置轨道（不可变快照，插入顺序）。
     *
     * @return 内置 id 列表
     */
    public static List<TrackTypeId> builtinIds() {
        ensureBuiltins();
        List<TrackTypeId> ids = new ArrayList<>(BuiltinTracks.ids().size());
        for (Map.Entry<TrackTypeId, Entry> entry : ENTRIES.entrySet()) {
            if (entry.getValue().builtin()) {
                ids.add(entry.getKey());
            }
        }
        return Collections.unmodifiableList(ids);
    }

    /**
     * 已登记 id 的报错文案（{@code CAMERA/LETTERBOX/...}）。
     *
     * @return 以 {@code "/"} 连接的 id 清单
     */
    public static String idListForMessage() {
        List<TrackTypeId> ids = registered();
        StringBuilder sb = new StringBuilder();
        for (TrackTypeId id : ids) {
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(id.id());
        }
        return sb.toString();
    }

    /** Close registration for tracks, clip extensions, and judgments. */
    public static synchronized void freeze() {
        frozen = true;
    }

    public static void requireRegistrationOpen() {
        if (frozen) throw new IllegalStateException("注册已冻结：注册必须在模组初始化期完成（首个脚本解析前）");
    }

    /** 注册表是否已冻结。 */
    public static boolean isFrozen() {
        return frozen;
    }

    /** 注册期编译路径槽位：声明顺序 → 连续下标。 */
    private static Map<String, Integer> compileSlots(Map<String, ObjectDef> objects) {
        Map<String, Integer> slots = new LinkedHashMap<>(Math.max(16, objects.size() * 2));
        int index = 0;
        for (String path : objects.keySet()) {
            slots.put(path, index++);
        }
        return Collections.unmodifiableMap(slots);
    }
}
