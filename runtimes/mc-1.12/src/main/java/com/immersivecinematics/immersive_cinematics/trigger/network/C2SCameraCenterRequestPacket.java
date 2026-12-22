package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.server.CameraCenterManager;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.ByteBufUtils;

/**
 * 相机中心同步请求（C2S）：模式 START(0) / END(1)，携带脚本 id、会话 id、相机眼位（方块，含 y）
 * 与是否相机模式。END 复用本包，sessionId 必须与 START 相同。
 */
public class C2SCameraCenterRequestPacket implements CinematicC2SPacket {

    public static final int MODE_START = 0;
    public static final int MODE_END = 1;

    private int mode;
    private String scriptId;
    private long sessionId;
    private double x;
    private double y;
    private double z;
    private boolean cameraMode;

    /** Forge 反序列化构造器（{@code FMLIndexedMessageToMessageCodec} 反射实例化时使用）。 */
    public C2SCameraCenterRequestPacket() {}

    public C2SCameraCenterRequestPacket(int mode, String scriptId, long sessionId,
                                        double x, double y, double z, boolean cameraMode) {
        this.mode = mode;
        this.scriptId = scriptId;
        this.sessionId = sessionId;
        this.x = x;
        this.y = y;
        this.z = z;
        this.cameraMode = cameraMode;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.mode = buf.readByte();
        this.scriptId = ByteBufUtils.readUTF8String(buf);
        this.sessionId = buf.readLong();
        this.x = buf.readDouble();
        this.y = buf.readDouble();
        this.z = buf.readDouble();
        this.cameraMode = buf.readBoolean();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeByte(mode);
        ByteBufUtils.writeUTF8String(buf, scriptId == null ? "" : scriptId);
        buf.writeLong(sessionId);
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
        buf.writeBoolean(cameraMode);
    }

    @Override
    public void handle(EntityPlayerMP player) {
        // 平台网络层保证在主线程执行（ChunkMap.move / ticket 变更必须主线程）
        try {
            CameraCenterManager.INSTANCE.handleRequest(player, mode, scriptId, sessionId, x, y, z, cameraMode);
        } catch (RuntimeException e) {
            // 半更新状态（虚拟中心 / 锚点 / PlayerState）必须释放，异常继续交给 PacketGuard 记录
            CameraCenterManager.INSTANCE.releaseOnFailure(player);
            throw e;
        }
    }
}
