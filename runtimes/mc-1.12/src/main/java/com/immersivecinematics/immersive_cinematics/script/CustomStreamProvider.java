package com.immersivecinematics.immersive_cinematics.script;

import java.net.URL;

/**
 * 1.12.2 自定义流式音源描述 — 供 {@link CinematicAudioInstance} 交给原版 Paulscode
 * {@code SoundSystem} 的 {@code newStreamingSource} 使用。
 *
 * <p>1.12.2 没有 1.13+ 的 SoundEngine / SoundBufferLibrary / AudioStream 自定义取流入口：
 * {@code SoundSystem} 以 URL 打开流式源、按标识扩展名从 {@code SoundSystemConfig} 选择解码器。
 * 文件源以 {@code .icvorbis} 标识交给本模组注册的 Vorbis 解码器（{@code VorbisAudioStream} 推流），
 * minecraft 源以 {@code .ogg} 标识交还原版 {@code CodecJOrbis} 读取资源包 OGG。</p>
 */
public interface CustomStreamProvider {

    /** 流式源 URL：文件源为准备后的 Vorbis 文件，minecraft 源为资源包 OGG。 */
    URL streamUrl();

    /** 解码器选择标识（以扩展名匹配 SoundSystemConfig 已注册的 codec）。 */
    String streamIdentifier();

    /** 是否循环播放（EOF 后由 SoundSystem 流式源重新打开解码器）。 */
    boolean isLooping();
}
