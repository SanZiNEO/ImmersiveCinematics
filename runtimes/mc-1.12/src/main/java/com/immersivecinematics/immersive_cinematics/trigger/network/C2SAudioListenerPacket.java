package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.server.AudioListenerServerState;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.math.Vec3d;

/**
 * 客户端 → 服务端：上报/释放音频听者位置。
 *
 * 相机听者模式激活期间，客户端在位置变化、换维度或连接换代时发送；离开相机听者（脚本结束、
 * 没有活跃 CAMERA clip）时发送 active=false 释放，服务端回落到只按玩家位置广播。
 *
 * <p>新格式在坐标后附带客户端捕获的玩家真实维度：服务端处理时与实际玩家维度比对，不匹配的
 * 在途包（换维度前发出、换维度后才到）直接丢弃，不会把旧维度镜头坐标写成新维度记录。
 * 旧格式没有该字段（缓冲区已读完），只接受其中的释放包；旧格式的激活包无法核验维度，
 * 一律忽略，避免幽灵启用旧镜头状态。</p>
 *
 * <p>1.12.2 适配：维度是整数维度 id（{@code WorldProvider#getDimension}），由 Forge
 * {@code IMessage} 的 {@link #fromBytes}/{@link #toBytes} 承载载荷。</p>
 */
public class C2SAudioListenerPacket implements CinematicC2SPacket {

    private boolean active;
    private double x;
    private double y;
    private double z;
    /** 客户端捕获的玩家真实维度；{@code null} = 旧格式未携带。 */
    private Integer dimension;

    /** Forge 反序列化构造器（{@code FMLIndexedMessageToMessageCodec} 反射实例化时使用）。 */
    public C2SAudioListenerPacket() {}

    public C2SAudioListenerPacket(boolean active, double x, double y, double z, int dimension) {
        this(active, x, y, z, Integer.valueOf(dimension));
    }

    /** {@code dimension == null} = 旧格式未携带维度（不写维度字段，与 1.21 版传 null 同语义）。 */
    public C2SAudioListenerPacket(boolean active, double x, double y, double z, Integer dimension) {
        this.active = active;
        this.x = x;
        this.y = y;
        this.z = z;
        this.dimension = dimension;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.active = buf.readBoolean();
        this.x = buf.readDouble();
        this.y = buf.readDouble();
        this.z = buf.readDouble();
        this.dimension = buf.isReadable() ? Integer.valueOf(buf.readInt()) : null;
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeBoolean(active);
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
        if (dimension != null) {
            buf.writeInt(dimension.intValue());
        }
    }

    @Override
    public void handle(EntityPlayerMP player) {
        if (!active) {
            // 释放不看维度：迟到 / 旧格式的释放也必须能清掉服务端记录
            AudioListenerServerState.clear(player.getUniqueID());
            return;
        }
        if (dimension == null) {
            // 旧格式激活包没有捕获维度，无法核验：忽略而不是按当前维度启用旧镜头状态
            return;
        }
        int playerDimension = player.world.provider.getDimension();
        if (dimension.intValue() != playerDimension) {
            // 换维度前发出、到达时玩家已在新维度的在途报告：丢弃，等新维度的下一次上报
            return;
        }
        AudioListenerServerState.set(player.getUniqueID(), new Vec3d(x, y, z), playerDimension);
    }
}
