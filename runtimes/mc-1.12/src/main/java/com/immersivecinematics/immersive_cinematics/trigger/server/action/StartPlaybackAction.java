package com.immersivecinematics.immersive_cinematics.trigger.server.action;

import com.google.gson.JsonObject;
import com.immersivecinematics.immersive_cinematics.script.CinematicScript;
import com.immersivecinematics.immersive_cinematics.script.ScriptManager;
import com.immersivecinematics.immersive_cinematics.trigger.network.S2CPlayScriptPacket;
import com.immersivecinematics.immersive_cinematics.trigger.server.ScriptEventManager;
import net.minecraft.entity.player.EntityPlayerMP;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 播放脚本动作：按 {@code target} 决定收包人——缺省 / {@code "player"} 只发触发者本人，
 * {@code "all"} 发全体在线玩家（含触发者），{@code "all_except_trigger"} 发除触发者外的所有人。
 */
public class StartPlaybackAction implements TriggerAction {

    private static final Logger LOGGER = LoggerFactory.getLogger(StartPlaybackAction.class);

    private final String scriptId;
    private final String target;

    public StartPlaybackAction(String scriptId) {
        this(scriptId, "player");
    }

    public StartPlaybackAction(String scriptId, String target) {
        this.scriptId = scriptId;
        this.target = target == null || target.isEmpty() ? "player" : target;
    }

    public static StartPlaybackAction fromJson(JsonObject obj) {
        String target = obj.has("target") ? obj.get("target").getAsString() : "player";
        return new StartPlaybackAction(obj.get("script_id").getAsString(), target);
    }

    @Override
    public void execute(EntityPlayerMP player) {
        CinematicScript script = ScriptManager.INSTANCE.getScript(scriptId);
        if (script == null || script.getRawJson() == null) {
            LOGGER.warn("Cannot play script '{}': script={} rawJson={}", scriptId, script, script != null ? "present" : "null");
            return;
        }
        // 直接下发脚本原始 JSON：结构 / 方块来源由客户端按本地世界解析。
        final String json = script.getRawJson();
        List<EntityPlayerMP> recipients;
        if ("all".equals(target)) {
            recipients = new ArrayList<>(player.server.getPlayerList().getPlayers());
        } else if ("all_except_trigger".equals(target)) {
            List<EntityPlayerMP> others = new ArrayList<>();
            for (EntityPlayerMP p : player.server.getPlayerList().getPlayers()) {
                if (p != player) others.add(p);
            }
            recipients = others;
        } else {
            recipients = Collections.singletonList(player);
        }
        // 规则命令信任边界：动作表按本脚本编译；观看者授权 = 本次实际收包的目标玩家。
        // 实例 id 为空串（本路径无 refId，与 S2CPlayScriptPacket 的退化键一致）。
        ScriptEventManager.INSTANCE.primeCommandTable(script);
        List<UUID> grantTargets = new ArrayList<>(recipients.size());
        for (EntityPlayerMP p : recipients) {
            grantTargets.add(p.getUniqueID());
        }
        ScriptEventManager.INSTANCE.createGrant(script.getId(), "", grantTargets);
        for (EntityPlayerMP p : recipients) {
            sendTo(p, json);
        }
    }

    private void sendTo(EntityPlayerMP p, String json) {
        LOGGER.info("Sending play packet for script '{}' to player {}", scriptId, p.getName());
        if (!S2CPlayScriptPacket.send(p, json, "")) {
            LOGGER.warn("脚本 '{}' 过大，未发送给 {}", scriptId, p.getName());
        }
    }
}
