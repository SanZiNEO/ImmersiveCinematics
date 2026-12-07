package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.client.SoundEntityAudioPlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;

/**
 * 服务端 → 客户端：相机听者模式下的实体音效单发包。
 *
 * <p>原版 {@code ClientboundSoundEntityPacket} 只带实体 id，客户端 {@code ClientLevel.getEntity(id)}
 * 查不到时直接丢弃；玩家远离、镜头接近时实体可能尚未被客户端追踪。这里在发原包字段的同时携带
 * 发包时声源坐标：客户端优先按实体解析并走原版 {@code EntityBoundSoundInstance} 跟随语义，
 * 解析失败则用坐标 + 相同的 sound / source / volume / pitch / seed 走原版坐标音效。两条路径只发一次。
 *
 * <p>非相机听者的广播仍使用原版 {@code ClientboundSoundEntityPacket}，不经过本包。
 */
public class S2CSoundEntityAudioPacket implements CinematicS2CPacket {

    private final Holder<SoundEvent> sound;
    private final SoundSource source;
    private final int entityId;
    private final double x;
    private final double y;
    private final double z;
    private final float volume;
    private final float pitch;
    private final long seed;

    public S2CSoundEntityAudioPacket(Holder<SoundEvent> sound, SoundSource source, int entityId,
                                     double x, double y, double z,
                                     float volume, float pitch, long seed) {
        this.sound = sound;
        this.source = source;
        this.entityId = entityId;
        this.x = x;
        this.y = y;
        this.z = z;
        this.volume = volume;
        this.pitch = pitch;
        this.seed = seed;
    }

    public S2CSoundEntityAudioPacket(FriendlyByteBuf buf) {
        this.sound = buf.readById(BuiltInRegistries.SOUND_EVENT.asHolderIdMap(), SoundEvent::readFromNetwork);
        this.source = buf.readEnum(SoundSource.class);
        this.entityId = buf.readVarInt();
        this.x = buf.readDouble();
        this.y = buf.readDouble();
        this.z = buf.readDouble();
        this.volume = buf.readFloat();
        this.pitch = buf.readFloat();
        this.seed = buf.readLong();
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeId(BuiltInRegistries.SOUND_EVENT.asHolderIdMap(), sound,
                (buffer, event) -> event.writeToNetwork(buffer));
        buf.writeEnum(source);
        buf.writeVarInt(entityId);
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
        buf.writeFloat(volume);
        buf.writeFloat(pitch);
        buf.writeLong(seed);
    }

    @Override
    public void handle() {
        SoundEntityAudioPlayer.play(sound, source, entityId, x, y, z, volume, pitch, seed);
    }
}
