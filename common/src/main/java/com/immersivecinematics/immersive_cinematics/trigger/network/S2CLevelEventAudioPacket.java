package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.client.LevelEventAudioPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;

/**
 * 服务端 → 客户端：世界事件的「仅声音 / 仅粒子」单侧分发。
 *
 * 原版 {@code ClientboundLevelEventPacket} 同时携带声音和粒子；相机听者模式下两侧的可见 / 可听
 * 范围不同，不能把混合包整体重发。客户端按 {@code mode} 复用原版 {@code Level.levelEvent} 处理，
 * 只在调用窗口内屏蔽另一侧：
 * <ul>
 *   <li>{@link com.immersivecinematics.immersive_cinematics.util.AudioConstants#LEVEL_EVENT_SOUND_ONLY}：
 *       只保留声音，粒子入口被拦。</li>
 *   <li>{@link com.immersivecinematics.immersive_cinematics.util.AudioConstants#LEVEL_EVENT_PARTICLES_ONLY}：
 *       只保留粒子，声音入口（含延迟声音）被拦。</li>
 * </ul>
 */
public class S2CLevelEventAudioPacket implements CinematicS2CPacket {

    private final int type;
    private final BlockPos pos;
    private final int data;
    private final int mode;

    public S2CLevelEventAudioPacket(int type, BlockPos pos, int data, int mode) {
        this.type = type;
        this.pos = pos;
        this.data = data;
        this.mode = mode;
    }

    public S2CLevelEventAudioPacket(FriendlyByteBuf buf) {
        this.type = buf.readInt();
        this.pos = buf.readBlockPos();
        this.data = buf.readInt();
        this.mode = buf.readUnsignedByte();
    }

    @Override
    public void write(FriendlyByteBuf buf) {
        buf.writeInt(type);
        buf.writeBlockPos(pos);
        buf.writeInt(data);
        buf.writeByte(mode);
    }

    @Override
    public void handle() {
        LevelEventAudioPlayer.play(type, pos, data, mode);
    }
}
