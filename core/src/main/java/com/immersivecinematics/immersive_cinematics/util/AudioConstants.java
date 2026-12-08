package com.immersivecinematics.immersive_cinematics.util;

/**
 * 音频协议常量（服务端与客户端共用）。
 *
 * <p>相机听者模式不再放宽任何衰减 / 广播距离：服务端按发包原半径筛选，客户端按原版
 * {@code Sound#getAttenuationDistance()} 衰减。这里的模式值只用于世界事件「仅声音 / 仅粒子」
 * 的分发，避免把混合包整体重发给镜头侧而导致粒子漂移。
 */
public final class AudioConstants {

    /** 仅声音：执行原版世界事件处理，但屏蔽其粒子产生。 */
    public static final int LEVEL_EVENT_SOUND_ONLY = 0;

    /** 仅粒子：执行原版世界事件处理，但屏蔽其声音入口（含延迟声音）。 */
    public static final int LEVEL_EVENT_PARTICLES_ONLY = 1;

    private AudioConstants() {}
}
