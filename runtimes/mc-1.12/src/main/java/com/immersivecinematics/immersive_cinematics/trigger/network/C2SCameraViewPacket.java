package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.server.CameraViewManager;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.ByteBufUtils;

/**
 * 跨维度视图流式加载上报（C2S）：客户端每条「目标维度 lane」一个视图。
 *
 * 字段：视图 id（{@code captureId@维度}）+ 目标维度 + 相机眼位 + 是否仍活跃 + 加载半径。
 * 服务端按 {@code (玩家, 视图 id)} 维护独立的区块 / 实体流；{@code active=false} 表示该视图已消失，
 * 服务端释放该视图的区块、实体与 ticket。位置包与 START 同包，服务端按区块变化移动 ticket。
 *
 * <p>1.12.2 适配：目标维度是整数维度 id（{@code WorldProvider#getDimension}）。</p>
 */
public class C2SCameraViewPacket implements CinematicC2SPacket {

    private String viewId;
    private int dimension;
    private double x;
    private double y;
    private double z;
    private boolean active;
    private int radius;

    /** Forge 反序列化构造器（{@code FMLIndexedMessageToMessageCodec} 反射实例化时使用）。 */
    public C2SCameraViewPacket() {}

    public C2SCameraViewPacket(String viewId, int dimension,
                               double x, double y, double z, boolean active, int radius) {
        this.viewId = viewId;
        this.dimension = dimension;
        this.x = x;
        this.y = y;
        this.z = z;
        this.active = active;
        this.radius = radius;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.viewId = ByteBufUtils.readUTF8String(buf);
        this.dimension = buf.readInt();
        this.x = buf.readDouble();
        this.y = buf.readDouble();
        this.z = buf.readDouble();
        this.active = buf.readBoolean();
        this.radius = ByteBufUtils.readVarInt(buf, 5);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        ByteBufUtils.writeUTF8String(buf, viewId == null ? "" : viewId);
        buf.writeInt(dimension);
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
        buf.writeBoolean(active);
        ByteBufUtils.writeVarInt(buf, radius, 5);
    }

    @Override
    public void handle(EntityPlayerMP player) {
        // 平台网络层保证在主线程执行（ticket / 区块 / 实体流必须主线程）
        CameraViewManager.INSTANCE.handle(this, player);
    }

    public String viewId() {
        return viewId;
    }

    public int dimension() {
        return dimension;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    public boolean active() {
        return active;
    }

    public int radius() {
        return radius;
    }
}
