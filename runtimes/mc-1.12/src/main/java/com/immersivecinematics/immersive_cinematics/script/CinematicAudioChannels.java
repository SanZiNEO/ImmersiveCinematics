package com.immersivecinematics.immersive_cinematics.script;

import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import net.minecraft.client.audio.ISound;
import net.minecraft.client.audio.SoundHandler;
import net.minecraft.client.audio.SoundManager;
import paulscode.sound.SoundSystem;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 单条声音的精确暂停 / 恢复（1.12.2 适配）。
 *
 * <p>1.12.2 没有 1.13+ 的 {@code SoundEngine.instanceToChannel} / {@code ChannelAccess}：
 * 原版 {@link SoundManager} 把每条声音交给内部 Paulscode {@link SoundSystem} 的独立源
 * （{@code playingSounds} 的随机 UUID 源名，反向表为 {@code invPlayingSounds}）。
 * 本类通过字段类型反射取得 {@code SoundSystem} 与声音源名，调用 {@code SoundSystem.pause}
 * / {@code SoundSystem.play} 只操作该声音自己的源，<b>不</b>调用
 * {@code SoundHandler#pauseSounds} / {@code SoundSystem#pause()}（全局）——环境音与其它播放轮次不受影响。</p>
 *
 * <p>一次性声音（{@code play_sound}）在交给 {@link SoundManager#playSound} 之前先用
 * {@link #control(ISound)} 登记身份；暂停 / 恢复时从 {@code invPlayingSounds} 查到它自己的源名。
 * {@code CinematicAudioInstance} 拥有自己的流式源，不经过 {@link SoundManager} 登记，直接以源名
 * 操作 {@link SoundSystem}。停止不走本类：各实例 / {@link SoundHandler#stopSound} 精确停止自己的源。</p>
 */
public final class CinematicAudioChannels {

    private static final String LOG_CATEGORY = "Audio";
    private static final long ACCESS_FAIL_INTERVAL_MS = 30_000L;

    /**
     * 本模组要按源控制的一次性声音身份（弱引用，播放结束 / 清理后自动消失）。
     * 暂停只处理已登记声音，避免误伤原版复用实例。
     */
    private static final Set<ISound> CONTROLLED =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<ISound, Boolean>()));

    private CinematicAudioChannels() {
    }

    /** 登记一条本模组要按源控制的一次性声音（必须在交给 {@code SoundHandler#playSound} 之前调用）。 */
    public static void control(ISound sound) {
        if (sound != null) {
            CONTROLLED.add(sound);
        }
    }

    /** 冻结该声音自己在 SoundSystem 中的源（幂等）。 */
    public static void pause(SoundHandler manager, ISound sound) {
        if (sound == null) {
            return;
        }
        CONTROLLED.add(sound);
        SoundSystem system = soundSystem(manager);
        if (system == null) {
            return;
        }
        String sourceName = channelName(manager, sound);
        if (sourceName != null) {
            system.pause(sourceName);
        }
    }

    /** 恢复该声音自己在 SoundSystem 中的源（幂等，原地继续，不重播）。 */
    public static void resume(SoundHandler manager, ISound sound) {
        if (sound == null || !CONTROLLED.contains(sound)) {
            return;
        }
        SoundSystem system = soundSystem(manager);
        if (system == null) {
            return;
        }
        String sourceName = channelName(manager, sound);
        if (sourceName != null) {
            system.play(sourceName);
        }
    }

    /** 停止 / 清理时摘下控制记录（不触碰任何声音源本身）。 */
    public static void forget(ISound sound) {
        if (sound != null) {
            CONTROLLED.remove(sound);
        }
    }

    /**
     * 取原版 {@link SoundManager} 内部的 {@link SoundSystem}。
     *
     * <p>1.12.2 的 {@code SoundHandler.sndManager} 与 {@code SoundManager.sndSystem} 都是私有字段，
     * 按字段类型反射查找，不依赖混淆后的字段名；不可用（未初始化 / 字段缺失）时返回 {@code null}。</p>
     */
    static SoundSystem soundSystem(SoundHandler manager) {
        if (manager == null) {
            return null;
        }
        try {
            Object soundManager = readFieldByType(manager, SoundHandler.class, SoundManager.class);
            if (soundManager == null) {
                return null;
            }
            Object system = readFieldByType(soundManager, SoundManager.class, SoundSystem.class);
            return system instanceof SoundSystem ? (SoundSystem) system : null;
        } catch (IllegalAccessException | RuntimeException e) {
            ErrorLog.logRateLimited(LOG_CATEGORY, "channel:soundSystem", ACCESS_FAIL_INTERVAL_MS,
                    "读取原版声音系统失败（本次暂停/恢复未下发）", e);
            return null;
        }
    }

    /**
     * 在 {@link SoundManager} 的映射字段里查该声音的 SoundSystem 源名：
     * {@code invPlayingSounds} 是 {@code Map<ISound, String>}，其 {@code get(sound)} 返回源名；
     * 按字段类型遍历全部 {@link Map} 实例，不依赖字段名与泛型签名。
     */
    private static String channelName(SoundHandler manager, ISound sound) {
        if (manager == null || sound == null) {
            return null;
        }
        try {
            Object soundManager = readFieldByType(manager, SoundHandler.class, SoundManager.class);
            if (soundManager == null) {
                return null;
            }
            for (Field field : SoundManager.class.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (!Map.class.isAssignableFrom(field.getType())) {
                    continue;
                }
                field.setAccessible(true);
                Object value = field.get(soundManager);
                if (!(value instanceof Map)) {
                    continue;
                }
                Object sourceName = ((Map<?, ?>) value).get(sound);
                if (sourceName instanceof String) {
                    return (String) sourceName;
                }
            }
        } catch (IllegalAccessException | RuntimeException e) {
            ErrorLog.logRateLimited(LOG_CATEGORY, "channel:name", ACCESS_FAIL_INTERVAL_MS,
                    "定位声音源名失败（本次暂停/恢复未下发）", e);
        }
        return null;
    }

    /** 按字段类型读取私有实例字段（1.12.2 客户端运行于 Java 8，允许 setAccessible）。 */
    private static Object readFieldByType(Object target, Class<?> owner, Class<?> valueType)
            throws IllegalAccessException {
        for (Field field : owner.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            if (valueType.isAssignableFrom(field.getType())) {
                field.setAccessible(true);
                return field.get(target);
            }
        }
        return null;
    }
}
