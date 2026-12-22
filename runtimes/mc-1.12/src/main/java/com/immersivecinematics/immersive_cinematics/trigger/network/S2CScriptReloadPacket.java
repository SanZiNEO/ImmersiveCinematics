package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.client.ClientScriptReceiver;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.PacketBuffer;

/**
 * 服务端 → 客户端：脚本文件已保存，请对比指纹并按需重载。
 *
 * 客户端读本地全局脚本目录同名文件，指纹相同则忽略（不解析不重算）。
 */
public class S2CScriptReloadPacket implements CinematicS2CPacket {

    private String fileName;

    /** 1.12.2 反序列化用（SimpleNetworkWrapper 反射创建）。 */
    public S2CScriptReloadPacket() {
    }

    public S2CScriptReloadPacket(String fileName) {
        this.fileName = fileName;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.fileName = new PacketBuffer(buf).readString(32767);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        new PacketBuffer(buf).writeString(fileName == null ? "" : fileName);
    }

    @Override
    public void handle() {
        ClientScriptReceiver.handleScriptReload(this);
    }

    public String getFileName() { return fileName; }
}
