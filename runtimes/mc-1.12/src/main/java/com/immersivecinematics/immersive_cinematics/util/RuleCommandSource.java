package com.immersivecinematics.immersive_cinematics.util;

import net.minecraft.command.CommandSenderWrapper;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.Style;
import net.minecraft.util.text.TextFormatting;

/**
 * 规则动作 {@code emit_command} 的受限命令源：保留玩家身份与成功结果回执，权限由服务端配置决定。
 *
 * <p>与 EVENT 轨的 {@link SuccessOnlySource}（权限恒 4）分开：EVENT 命令由服务端事件时间线触发，
 * 脚本属于服务端信任域；规则命令随客户端规则请求而来，权限上限必须由服务端配置控制
 * （{@code Config.ruleCommandPermissionLevel}，缺省 2），脚本与客户端都不能提高它。</p>
 *
 * <p>失败反馈静默：失败原因由 {@code RuleCommandAudit} 走 {@link ErrorLog} 限频记录，
 * 不把服务端命令错误刷给玩家（与 EVENT 轨同一口径）。</p>
 *
 * <p>1.12.2 适配：无 {@code CommandSourceStack}，改用 {@link CommandSenderWrapper} 包装执行玩家：
 * 权限判定直接取服务端配置上限（不读玩家自身 op 等级）；1.12 命令失败统一经
 * {@code ICommandSender#sendMessage} 发送 RED 样式消息，故按样式过滤失败反馈，成功结果照常转发。</p>
 */
public class RuleCommandSource extends CommandSenderWrapper {

    private final int permissionLevel;

    /**
     * @param player          命令执行身份（权限主体）
     * @param permissionLevel 服务端配置的权限上限（不读玩家自身 op 等级）
     */
    public RuleCommandSource(EntityPlayerMP player, int permissionLevel) {
        super(player, player.getPositionVector(), player.getPosition(), permissionLevel, player, Boolean.TRUE);
        this.permissionLevel = permissionLevel;
    }

    @Override
    public boolean canUseCommand(int level, String commandName) {
        return level <= this.permissionLevel;
    }

    @Override
    public void sendMessage(ITextComponent component) {
        // 失败消息丢弃：失败原因进 RuleCommandAudit 的限频日志
        if (isFailureMessage(component)) return;
        super.sendMessage(component);
    }

    /**
     * 1.12.2 无独立成功 / 失败回执通道：命令失败红字（{@code CommandHandler} 统一设置 RED）
     * 视为失败反馈，其余消息（含 {@code /locate} 坐标等成功结果）放行。
     */
    static boolean isFailureMessage(ITextComponent component) {
        if (component == null) return false;
        Style style = component.getStyle();
        return style != null && TextFormatting.RED.equals(style.getColor());
    }
}
