package com.immersivecinematics.immersive_cinematics;

/**
 * ImmersiveCinematics 跨平台配置。
 *
 * 静态字段存储运行时配置值；平台差异由 {@link ConfigProvider} 抽象（Forge = {@code ForgeConfigSpec}，
 * Fabric = JSON 文件，实现见各平台 {@code ForgeConfig} / {@code FabricConfig}）。
 *
 * 配置值在游戏启动时通过 {@link #init(ConfigProvider)} 从平台 provider 加载；
 * ConfigScreen 修改时经 setter 写回静态字段并写入平台持久化存储。
 */
public class Config {

    // ===== 编辑器总开关 =====

    /** 编辑器总开关（仅客户端生效）；关闭时编辑器按键/本地服务/画面捕获/消息处理全部不加载。 */
    public static boolean editorEnabled = true;

    // ===== 跳过行为配置 =====

    /** 长按跳过键的判定时间（毫秒），范围 500 ~ 10000，默认 3000 */
    public static int skipHoldThresholdMs = 3000;

    // ===== UI 配置 =====

    /** 过场动画播放时显示跳过提示 */
    public static boolean showSkipHud = true;

    // ===== 跳过投票配置 =====

    /** 跳过投票所需比例（百分比），10 ~ 100，默认 100 */
    public static int skipVoteRatio = 100;

    // ===== 跳过 HUD 布局配置 =====

    /**
     * 跳过长按块（环形 + 图标 + 文案）中心的屏幕横坐标（百分比，0 ~ 100）。
     * 指元素中心而非左上角：只有中心点能同时表达「贴右」与「居中」。
     */
    public static int skipHudX = 95;

    /** 跳过长按块中心的屏幕纵坐标（百分比，0 ~ 100） */
    public static int skipHudY = 90;

    /**
     * 票数文本中心的屏幕横坐标（百分比，0 ~ 100）。
     * 与长按块互不影响：两个元素各自按自己的中心定位。
     */
    public static int voteHudX = 50;

    /** 票数文本中心的屏幕纵坐标（百分比，0 ~ 100） */
    public static int voteHudY = 90;

    // ===== 调试配置 =====

    /** 启用调试日志输出 */
    public static boolean debugLogging = false;

    // ===== 触发器轮询间隔配置 =====

    /** location 触发器的轮询间隔（tick） */
    public static int triggerPollIntervalLocation = 20;
    /** biome 触发器的轮询间隔（tick） */
    public static int triggerPollIntervalBiome = 40;
    /** inventory 触发器的轮询间隔（tick） */
    public static int triggerPollIntervalInventory = 20;
    /** structure 触发器的轮询间隔（tick） */
    public static int triggerPollIntervalStructure = 20;
    /** gamestage 触发器的轮询间隔（tick） */
    public static int triggerPollIntervalGamestage = 20;

    // ===== 相机中心同步配置 =====

    /** 相机中心位置上报间隔（tick）；位移 ≥1 格或相机模式翻转时会提前发送 */
    public static int cameraCenterReportInterval = 5;

    // ===== 规则命令信任边界配置 =====

    /**
     * 规则动作 {@code emit_command} 的权限上限（0 ~ 4），缺省 2。
     * 只影响规则命令；EVENT 轨仍为权限 4。脚本不能覆盖。
     */
    public static int ruleCommandPermissionLevel = 2;

    private static ConfigProvider provider;

    /**
     * 平台配置提供者接口：Forge / Fabric 各自实现，读写平台对应的持久化机制
     * （ForgeConfigSpec / JSON 文件）。
     */
    public interface ConfigProvider {
        /** 读取所有配置值，返回一个填充好的 ConfigValues 对象 */
        ConfigValues load();

        /** 持久化单个 int 配置项 */
        void setInt(String key, int value);

        /** 持久化单个 boolean 配置项 */
        void setBoolean(String key, boolean value);
    }

    /**
     * 配置值容器，由 {@link ConfigProvider#load()} 返回并应用到静态字段。
     * 1.12.2 / Java 8 适配：不可变值对象（原 {@code record} 展开为普通类，访问器方法名保持不变）。
     */
    public static final class ConfigValues {
        private final int skipHoldThresholdMs;
        private final boolean showSkipHud;
        private final int skipVoteRatio;
        private final int skipHudX;
        private final int skipHudY;
        private final int voteHudX;
        private final int voteHudY;
        private final boolean debugLogging;
        private final int triggerPollIntervalLocation;
        private final int triggerPollIntervalBiome;
        private final int triggerPollIntervalInventory;
        private final int triggerPollIntervalStructure;
        private final int triggerPollIntervalGamestage;
        private final int cameraCenterReportInterval;
        private final int ruleCommandPermissionLevel;
        private final boolean editorEnabled;

        public ConfigValues(
                int skipHoldThresholdMs,
                boolean showSkipHud,
                int skipVoteRatio,
                int skipHudX,
                int skipHudY,
                int voteHudX,
                int voteHudY,
                boolean debugLogging,
                int triggerPollIntervalLocation,
                int triggerPollIntervalBiome,
                int triggerPollIntervalInventory,
                int triggerPollIntervalStructure,
                int triggerPollIntervalGamestage,
                int cameraCenterReportInterval,
                int ruleCommandPermissionLevel,
                boolean editorEnabled
        ) {
            this.skipHoldThresholdMs = skipHoldThresholdMs;
            this.showSkipHud = showSkipHud;
            this.skipVoteRatio = skipVoteRatio;
            this.skipHudX = skipHudX;
            this.skipHudY = skipHudY;
            this.voteHudX = voteHudX;
            this.voteHudY = voteHudY;
            this.debugLogging = debugLogging;
            this.triggerPollIntervalLocation = triggerPollIntervalLocation;
            this.triggerPollIntervalBiome = triggerPollIntervalBiome;
            this.triggerPollIntervalInventory = triggerPollIntervalInventory;
            this.triggerPollIntervalStructure = triggerPollIntervalStructure;
            this.triggerPollIntervalGamestage = triggerPollIntervalGamestage;
            this.cameraCenterReportInterval = cameraCenterReportInterval;
            this.ruleCommandPermissionLevel = ruleCommandPermissionLevel;
            this.editorEnabled = editorEnabled;
        }

        public int skipHoldThresholdMs() {
            return skipHoldThresholdMs;
        }

        public boolean showSkipHud() {
            return showSkipHud;
        }

        public int skipVoteRatio() {
            return skipVoteRatio;
        }

        public int skipHudX() {
            return skipHudX;
        }

        public int skipHudY() {
            return skipHudY;
        }

        public int voteHudX() {
            return voteHudX;
        }

        public int voteHudY() {
            return voteHudY;
        }

        public boolean debugLogging() {
            return debugLogging;
        }

        public int triggerPollIntervalLocation() {
            return triggerPollIntervalLocation;
        }

        public int triggerPollIntervalBiome() {
            return triggerPollIntervalBiome;
        }

        public int triggerPollIntervalInventory() {
            return triggerPollIntervalInventory;
        }

        public int triggerPollIntervalStructure() {
            return triggerPollIntervalStructure;
        }

        public int triggerPollIntervalGamestage() {
            return triggerPollIntervalGamestage;
        }

        public int cameraCenterReportInterval() {
            return cameraCenterReportInterval;
        }

        public int ruleCommandPermissionLevel() {
            return ruleCommandPermissionLevel;
        }

        public boolean editorEnabled() {
            return editorEnabled;
        }

        /** 使用默认值构造 */
        public static ConfigValues defaults() {
            return new ConfigValues(3000, true, 100, 95, 90, 50, 90, false, 20, 40, 20, 20, 20, 5, 2, true);
        }
    }

    /**
     * 初始化配置系统：从平台 provider 加载配置值填充到静态字段。
     * 游戏启动时由 {@link ImmersiveCinematics} 调用。
     */
    public static void init(ConfigProvider p) {
        provider = p;
        ConfigValues values = p.load();
        apply(values);
    }

    /** 将 ConfigValues 应用到静态字段 */
    private static void apply(ConfigValues values) {
        skipHoldThresholdMs = values.skipHoldThresholdMs();
        showSkipHud = values.showSkipHud();
        skipVoteRatio = values.skipVoteRatio();
        skipHudX = values.skipHudX();
        skipHudY = values.skipHudY();
        voteHudX = values.voteHudX();
        voteHudY = values.voteHudY();
        debugLogging = values.debugLogging();
        triggerPollIntervalLocation = values.triggerPollIntervalLocation();
        triggerPollIntervalBiome = values.triggerPollIntervalBiome();
        triggerPollIntervalInventory = values.triggerPollIntervalInventory();
        triggerPollIntervalStructure = values.triggerPollIntervalStructure();
        triggerPollIntervalGamestage = values.triggerPollIntervalGamestage();
        cameraCenterReportInterval = values.cameraCenterReportInterval();
        ruleCommandPermissionLevel = values.ruleCommandPermissionLevel();
        editorEnabled = values.editorEnabled();
    }

    // ===== ConfigScreen 写入接口 =====

    public static void setSkipHoldThresholdMs(int value) {
        skipHoldThresholdMs = value;
        if (provider != null) provider.setInt("skipHoldThresholdMs", value);
    }

    public static void setShowSkipHud(boolean value) {
        showSkipHud = value;
        if (provider != null) provider.setBoolean("showSkipHud", value);
    }

    public static void setDebugLogging(boolean value) {
        debugLogging = value;
        if (provider != null) provider.setBoolean("debugLogging", value);
    }

    public static void setEditorEnabled(boolean value) {
        editorEnabled = value;
        if (provider != null) provider.setBoolean("editorEnabled", value);
    }
}
