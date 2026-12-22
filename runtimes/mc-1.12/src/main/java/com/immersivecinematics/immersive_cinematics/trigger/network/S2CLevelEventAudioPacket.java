package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.client.LevelEventAudioPlayer;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.PacketBuffer;
import net.minecraft.util.math.BlockPos;

/**
 * 服务端 → 客户端：世界事件的「仅声音 / 仅粒子」单侧分发。
 *
 * 原版世界事件包（{@code SPacketEffect}）同时携带声音和粒子；相机听者模式下两侧的可见 / 可听
 * 范围不同，不能把混合包整体重发。客户端按 {@code mode} 复用原版世界事件处理，只在调用窗口内屏蔽另一侧：
 * <ul>
 *   <li>{@link com.immersivecinematics.immersive_cinematics.util.AudioConstants#LEVEL_EVENT_SOUND_ONLY}：
 *       只保留声音，粒子入口被拦。</li>
 *   <li>{@link com.immersivecinematics.immersive_cinematics.util.AudioConstants#LEVEL_EVENT_PARTICLES_ONLY}：
 *       只保留粒子，声音入口（含延迟声音）被拦。</li>
 * </ul>
 */
public class S2CLevelEventAudioPacket implements CinematicS2CPacket {

    private int type;
    private BlockPos pos;
    private int data;
    private int mode;

    /** 1.12.2 反序列化用（SimpleNetworkWrapper 反射创建）。 */
    public S2CLevelEventAudioPacket() {
    }

    public S2CLevelEventAudioPacket(int type, BlockPos pos, int data, int mode) {
        this.type = type;
        this.pos = pos;
        this.data = data;
        this.mode = mode;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        this.type = pb.readInt();
        this.pos = pb.readBlockPos();
        this.data = pb.readInt();
        this.mode = buf.readUnsignedByte();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        PacketBuffer pb = new PacketBuffer(buf);
        pb.writeInt(type);
        pb.writeBlockPos(pos);
        pb.writeInt(data);
        pb.writeByte(mode);
    }

    @Override
    public void handle() {
        LevelEventAudioPlayer.play(type, pos, data, mode);
    }
}
