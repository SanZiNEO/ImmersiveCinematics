package com.immersivecinematics.immersive_cinematics.trigger.network;

import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;

/**
 * 平台无关网络包（1.12.2 Forge 载体：{@link IMessage}）。
 * 由 {@link NetworkHandler} 注册的 {@code SimpleNetworkWrapper} 负责编码/解码/分发。
 *
 * <p>1.12.2 适配：{@code SimpleNetworkWrapper} 经反射用 <b>public 无参构造</b> 创建消息实例，再调用
 * {@link #fromBytes(ByteBuf)} 填字段；实现类必须保留 public 无参构造。字符串统一走 1.12 的
 * {@code PacketBuffer#writeString / readString}。</p>
 */
public interface CinematicPacket extends IMessage {

    @Override
    void fromBytes(ByteBuf buf);

    @Override
    void toBytes(ByteBuf buf);
}
