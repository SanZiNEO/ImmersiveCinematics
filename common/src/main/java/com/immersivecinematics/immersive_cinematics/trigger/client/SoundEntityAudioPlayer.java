package com.immersivecinematics.immersive_cinematics.trigger.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;

/**
 * 客户端实体音效单发包（{@code S2CSoundEntityAudioPacket}）的接收端。
 *
 * <p>客户端能按实体 id 解析时走原版 {@code ClientLevel.playSeededSound(player, entity, ...)}，
 * 保留 {@code EntityBoundSoundInstance} 的位置跟随语义；解析不到（玩家远离、实体未追踪）时，
 * 用发包时记录的声源坐标走原版坐标音效，字段（sound / source / volume / pitch / seed）原样保留。
 * 两条路径二选一，绝不双播。
 */
public final class SoundEntityAudioPlayer {

    private SoundEntityAudioPlayer() {}

    public static void play(Holder<SoundEvent> sound, SoundSource source, int entityId,
                            double x, double y, double z,
                            float volume, float pitch, long seed) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return;
        }
        Entity entity = mc.level.getEntity(entityId);
        if (entity != null) {
            mc.level.playSeededSound(mc.player, entity, sound, source, volume, pitch, seed);
        } else {
            mc.level.playSeededSound(mc.player, x, y, z, sound, source, volume, pitch, seed);
        }
    }
}
