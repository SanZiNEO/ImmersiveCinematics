package com.immersivecinematics.immersive_cinematics.trigger.server;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 一次服务端播放请求的观看者授权：{@code (scriptId, instanceId)} 的目标玩家集合。
 *
 * <p>授权只能由“服务端发送播放包”的路径创建（{@link ScriptEventManager#createGrant}），
 * 不能由客户端播放回执创建：回执只能确认“已开始”，{@link ScriptEventManager#addViewer} 据此
 * 在授权集合内放行观看者。授权不是动作凭证——它只决定谁能进入播放账本，命令本身仍只来自
 * 服务端脚本定义。</p>
 *
 * <p>{@link #targets()} 是服务端生命周期内可清理的内部集合（玩家退出 / 实例结束时移除），
 * 不对外暴露修改入口。</p>
 *
 * @param scriptId    脚本 id
 * @param instanceId  播放实例 id（空串 = 无实例 id 的来源）
 * @param targets     目标玩家 UUID 集合
 * @param createdTick 创建时的服务端 tick（诊断用）
 */
public final class PlaybackGrant {

    private final String scriptId;
    private final String instanceId;
    private final Set<UUID> targets;
    private final int createdTick;

    public PlaybackGrant(String scriptId, String instanceId, Set<UUID> targets, int createdTick) {
        this.scriptId = scriptId == null ? "" : scriptId;
        this.instanceId = instanceId == null ? "" : instanceId;
        this.targets = targets == null ? new HashSet<UUID>() : new HashSet<UUID>(targets);
        this.createdTick = createdTick;
    }

    public String scriptId() {
        return scriptId;
    }

    public String instanceId() {
        return instanceId;
    }

    public Set<UUID> targets() {
        return targets;
    }

    public int createdTick() {
        return createdTick;
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof PlaybackGrant)) {
            return false;
        }
        PlaybackGrant other = (PlaybackGrant) obj;
        return createdTick == other.createdTick
                && Objects.equals(scriptId, other.scriptId)
                && Objects.equals(instanceId, other.instanceId)
                && Objects.equals(targets, other.targets);
    }

    @Override
    public int hashCode() {
        int result = 0;
        result = 31 * result + Objects.hashCode(scriptId);
        result = 31 * result + Objects.hashCode(instanceId);
        result = 31 * result + Objects.hashCode(targets);
        result = 31 * result + Integer.hashCode(createdTick);
        return result;
    }

    @Override
    public String toString() {
        return "PlaybackGrant[scriptId=" + scriptId + ", instanceId=" + instanceId
                + ", targets=" + targets + ", createdTick=" + createdTick + "]";
    }
}
