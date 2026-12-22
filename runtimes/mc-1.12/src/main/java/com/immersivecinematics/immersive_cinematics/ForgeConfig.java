package com.immersivecinematics.immersive_cinematics;

import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;
import net.minecraftforge.fml.common.Loader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;

/**
 * Forge 1.12.2 平台配置实现。
 *
 * 配置文件为 {@code config/immersivecinematics.cfg}，所有配置项位于 {@code general} 分类；
 * 键名、默认值与取值范围与高版本 Forge / NeoForge 配置保持一致。
 * 配置值由 Forge 自带的 {@link Configuration} 读写，修改后立即落盘。
 */
public class ForgeConfig implements Config.ConfigProvider {

    public static final ForgeConfig INSTANCE = new ForgeConfig();

    /** 日志通道名固定为 {@code ImmersiveCinematics/Config}。 */
    private static final Logger LOGGER = LoggerFactory.getLogger("ImmersiveCinematics/Config");

    private static final String CATEGORY = Configuration.CATEGORY_GENERAL;
    private static final String FILE_NAME = "immersivecinematics.cfg";

    private final File configFile;
    private final Configuration config;

    private final Property editorEnabled;
    private final Property skipHoldThresholdMs;
    private final Property showSkipHud;
    private final Property skipVoteRatio;
    private final Property skipHudX;
    private final Property skipHudY;
    private final Property voteHudX;
    private final Property voteHudY;
    private final Property debugLogging;
    private final Property triggerPollIntervalLocation;
    private final Property triggerPollIntervalBiome;
    private final Property triggerPollIntervalInventory;
    private final Property triggerPollIntervalStructure;
    private final Property triggerPollIntervalGamestage;
    private final Property cameraCenterReportInterval;
    private final Property ruleCommandPermissionLevel;

    private ForgeConfig() {
        this.configFile = new File(Loader.instance().getConfigDir(), FILE_NAME);
        this.config = new Configuration(this.configFile);

        this.editorEnabled = config.get(CATEGORY, "editorEnabled", true,
                "编辑器总开关（仅客户端生效；关闭后编辑器按键/本地服务/画面捕获全部不加载）");
        this.skipHoldThresholdMs = config.get(CATEGORY, "skipHoldThresholdMs", 3000,
                "长按跳过键的判定时间（毫秒），范围 500 ~ 10000，默认 3000", 500, 10000);
        this.showSkipHud = config.get(CATEGORY, "showSkipHud", true,
                "过场动画播放时显示跳过提示（长按进度环 + 按键提示）");
        this.skipVoteRatio = config.get(CATEGORY, "skipVoteRatio", 100,
                "跳过投票所需比例（百分比），10 ~ 100，默认 100", 10, 100);
        this.skipHudX = config.get(CATEGORY, "skipHudX", 95,
                "跳过长按块中心的屏幕横坐标（百分比，0 ~ 100）", 0, 100);
        this.skipHudY = config.get(CATEGORY, "skipHudY", 90,
                "跳过长按块中心的屏幕纵坐标（百分比，0 ~ 100）", 0, 100);
        this.voteHudX = config.get(CATEGORY, "voteHudX", 50,
                "票数文本中心的屏幕横坐标（百分比，0 ~ 100）", 0, 100);
        this.voteHudY = config.get(CATEGORY, "voteHudY", 90,
                "票数文本中心的屏幕纵坐标（百分比，0 ~ 100）", 0, 100);
        this.debugLogging = config.get(CATEGORY, "debugLogging", false,
                "启用调试日志输出");
        this.triggerPollIntervalLocation = config.get(CATEGORY, "triggerPollInterval_location", 20,
                "location 触发器的轮询间隔（tick，20 tick = 1 秒）", 1, 600);
        this.triggerPollIntervalBiome = config.get(CATEGORY, "triggerPollInterval_biome", 40,
                "biome 触发器的轮询间隔（tick）", 1, 600);
        this.triggerPollIntervalInventory = config.get(CATEGORY, "triggerPollInterval_inventory", 20,
                "inventory 触发器的轮询间隔（tick）", 1, 600);
        this.triggerPollIntervalStructure = config.get(CATEGORY, "triggerPollInterval_structure", 20,
                "structure 触发器的轮询间隔（tick）", 1, 600);
        this.triggerPollIntervalGamestage = config.get(CATEGORY, "triggerPollInterval_gamestage", 20,
                "gamestage 触发器的轮询间隔（tick）", 1, 600);
        this.cameraCenterReportInterval = config.get(CATEGORY, "cameraCenterReportInterval", 5,
                "相机中心位置上报间隔（tick），范围 1 ~ 600，默认 5", 1, 600);
        this.ruleCommandPermissionLevel = config.get(CATEGORY, "ruleCommandPermissionLevel", 2,
                "规则动作 emit_command 的权限上限（0 ~ 4），默认 2", 0, 4);
    }

    @Override
    public Config.ConfigValues load() {
        try {
            Config.ConfigValues values = new Config.ConfigValues(
                    boundedInt(skipHoldThresholdMs, 3000),
                    showSkipHud.getBoolean(true),
                    boundedInt(skipVoteRatio, 100),
                    boundedInt(skipHudX, 95),
                    boundedInt(skipHudY, 90),
                    boundedInt(voteHudX, 50),
                    boundedInt(voteHudY, 90),
                    debugLogging.getBoolean(false),
                    boundedInt(triggerPollIntervalLocation, 20),
                    boundedInt(triggerPollIntervalBiome, 40),
                    boundedInt(triggerPollIntervalInventory, 20),
                    boundedInt(triggerPollIntervalStructure, 20),
                    boundedInt(triggerPollIntervalGamestage, 20),
                    boundedInt(cameraCenterReportInterval, 5),
                    boundedInt(ruleCommandPermissionLevel, 2),
                    editorEnabled.getBoolean(true)
            );
            // 新生成配置或补齐缺失键后落盘，保证配置文件可直接编辑。
            config.save();
            return values;
        } catch (Exception e) {
            LOGGER.warn("Forge 配置读取失败，使用默认值: {}", configFile, e);
            return Config.ConfigValues.defaults();
        }
    }

    @Override
    public void setInt(String key, int value) {
        Property prop = intProperty(key);
        if (prop == null) return;
        prop.setValue(clampToBounds(prop, value));
        config.save();
    }

    @Override
    public void setBoolean(String key, boolean value) {
        Property prop = booleanProperty(key);
        if (prop == null) return;
        prop.setValue(value);
        config.save();
    }

    /** 读取并钳制到配置项声明的取值范围。 */
    private static int boundedInt(Property prop, int defaultValue) {
        return clampToBounds(prop, prop.getInt(defaultValue));
    }

    private static int clampToBounds(Property prop, int value) {
        try {
            int min = Integer.parseInt(prop.getMinValue());
            int max = Integer.parseInt(prop.getMaxValue());
            if (value < min) return min;
            if (value > max) return max;
        } catch (NumberFormatException ignored) {
            // 无边界信息时保持原值
        }
        return value;
    }

    private Property intProperty(String key) {
        if (key == null) return null;
        switch (key) {
            case "skipHoldThresholdMs":
                return skipHoldThresholdMs;
            case "skipVoteRatio":
                return skipVoteRatio;
            case "skipHudX":
                return skipHudX;
            case "skipHudY":
                return skipHudY;
            case "voteHudX":
                return voteHudX;
            case "voteHudY":
                return voteHudY;
            case "cameraCenterReportInterval":
                return cameraCenterReportInterval;
            case "ruleCommandPermissionLevel":
                return ruleCommandPermissionLevel;
            // 落盘键名为下划线形式（与高版本 Forge / NeoForge 一致）；
            // ConfigProvider 调用方按字段名传 camelCase，两种写法都接受。
            case "triggerPollInterval_location":
            case "triggerPollIntervalLocation":
                return triggerPollIntervalLocation;
            case "triggerPollInterval_biome":
            case "triggerPollIntervalBiome":
                return triggerPollIntervalBiome;
            case "triggerPollInterval_inventory":
            case "triggerPollIntervalInventory":
                return triggerPollIntervalInventory;
            case "triggerPollInterval_structure":
            case "triggerPollIntervalStructure":
                return triggerPollIntervalStructure;
            case "triggerPollInterval_gamestage":
            case "triggerPollIntervalGamestage":
                return triggerPollIntervalGamestage;
            default:
                return null;
        }
    }

    private Property booleanProperty(String key) {
        if (key == null) return null;
        switch (key) {
            case "editorEnabled":
                return editorEnabled;
            case "showSkipHud":
                return showSkipHud;
            case "debugLogging":
                return debugLogging;
            default:
                return null;
        }
    }
}
