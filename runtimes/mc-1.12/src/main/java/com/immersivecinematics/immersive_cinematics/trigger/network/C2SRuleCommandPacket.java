package com.immersivecinematics.immersive_cinematics.trigger.network;

import com.immersivecinematics.immersive_cinematics.trigger.server.ScriptEventManager;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.ByteBufUtils;

/**
 * 客户端 → 服务端：规则动作 {@code emit_command} 的动作引用。
 *
 * <p><b>不携带命令原文</b>。客户端只说明“执行我这条脚本里这个实例的这个动作”，服务端按自己加载的
 * 脚本解析出命令（{@code RuleCommandTable}），再以服务端配置的权限上限执行：伪造 / 猜中一个动作引用
 * 不等于获得执行权限，也不能引入脚本外命令。</p>
 *
 * <p>动作引用 = 规则绑定 id（{@code bindingId}）+ 该绑定动作列表下标（{@code actionIndex}）。</p>
 *
 * <p>授权：服务端在发送播放包时按 {@code (scriptId, instanceId)} 签发观看者授权
 * （{@link ScriptEventManager#createGrant}）；本包只在授权集合内的玩家手里才被处理。</p>
 *
 * {@code instanceId} 为 {@link S2CPlayScriptPacket#getInstanceId()} 的原样回传；
 * 无实例 id 的来源（本地播放）回传空串。
 */
public class C2SRuleCommandPacket implements CinematicC2SPacket {

    private String scriptId;
    /** 播放实例 id；空串=无实例 id 的来源 */
    private String instanceId;
    /** 规则绑定 id */
    private String bindingId;
    /** 动作列表下标 */
    private int actionIndex;

    /** Forge 反序列化构造器（{@code FMLIndexedMessageToMessageCodec} 反射实例化时使用）。 */
    public C2SRuleCommandPacket() {}

    public C2SRuleCommandPacket(String scriptId, String instanceId, String bindingId, int actionIndex) {
        this.scriptId = scriptId == null ? "" : scriptId;
        this.instanceId = instanceId == null ? "" : instanceId;
        this.bindingId = bindingId == null ? "" : bindingId;
        this.actionIndex = actionIndex;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        this.scriptId = ByteBufUtils.readUTF8String(buf);
        this.instanceId = ByteBufUtils.readUTF8String(buf);
        this.bindingId = ByteBufUtils.readUTF8String(buf);
        this.actionIndex = buf.readInt();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        ByteBufUtils.writeUTF8String(buf, scriptId == null ? "" : scriptId);
        ByteBufUtils.writeUTF8String(buf, instanceId == null ? "" : instanceId);
        ByteBufUtils.writeUTF8String(buf, bindingId == null ? "" : bindingId);
        buf.writeInt(actionIndex);
    }

    @Override
    public void handle(EntityPlayerMP player) {
        ScriptEventManager.INSTANCE.handleRuleCommand(
                player, scriptId, instanceId, bindingId, actionIndex);
    }

    public String getScriptId() { return scriptId; }
    public String getInstanceId() { return instanceId; }
}
