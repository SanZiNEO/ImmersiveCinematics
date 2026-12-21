package com.immersivecinematics.immersive_cinematics.util;

import net.minecraft.command.CommandSenderWrapper;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.text.ITextComponent;

/**
 * 只显示成功结果、吞掉失败反馈的命令源：用于脚本 EVENT 命令（ScriptEventManager，EVENT 轨）。
 *
 * 命令的正常结果（如 {@code /locate} 返回的坐标）发给玩家；失败红字丢弃。
 * 1.12.2 无 {@code CommandSourceStack} 与独立的失败回执通道，改用 {@link CommandSenderWrapper}
 * 包装执行玩家：权限强制 4（op），消息按样式过滤（见 {@link RuleCommandSource#isFailureMessage}）；
 * 构造参数保持玩家本身。
 */
public class SuccessOnlySource extends CommandSenderWrapper {

    public SuccessOnlySource(EntityPlayerMP player) {
        super(player, player.getPositionVector(), player.getPosition(), 4, player, Boolean.TRUE);
    }

    @Override
    public boolean canUseCommand(int level, String commandName) {
        return level <= 4;
    }

    @Override
    public void sendMessage(ITextComponent component) {
        // 失败消息丢弃（作者排查走 ErrorLog）
        if (RuleCommandSource.isFailureMessage(component)) return;
        super.sendMessage(component);
    }
}
