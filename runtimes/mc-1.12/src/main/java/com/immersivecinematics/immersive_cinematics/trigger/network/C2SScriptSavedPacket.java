package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.server.ScriptSyncState;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.PacketBuffer;

/**
 * 编辑器保存成功通知 — 只带文件名，不含脚本内容。
 *
 * 服务端只做文件存在性校验 + 指纹登记 + 广播（零解析），客户端指纹变化才解析一次。
 */
public class C2SScriptSavedPacket implements CinematicC2SPacket {

    private String fileName;

    /** 1.12.2 反序列化用（SimpleNetworkWrapper 反射创建）。 */
    public C2SScriptSavedPacket() {
    }

    public C2SScriptSavedPacket(String fileName) {
        this.fileName = fileName;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.fileName = new PacketBuffer(buf).readString(32767);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        new PacketBuffer(buf).writeString(fileName);
    }

    @Override
    public void handle(EntityPlayerMP player) {
        ScriptSyncState.onScriptSaved(player, fileName);
    }

    public String getFileName() { return fileName; }
}
