package com.immersivecinematics.immersive_cinematics.trigger.server;

import com.immersivecinematics.immersive_cinematics.util.SuccessOnlySource;
import net.minecraft.command.CommandSenderWrapper;
import net.minecraft.command.EntitySelector;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 服务端实体选择器解析器：用原版 {@link EntitySelector} 解析 selector 并在服务端求值，
 * 支持 1.12.2 原版选择器（{@code @p} / {@code @a} / {@code @r} / {@code @s} / {@code @e} 及
 * {@code type=} / {@code name=} / {@code tag=} / {@code team=} / {@code r=} / {@code rm=} /
 * {@code c=} / {@code x/y/z/dx/dy/dz} / {@code rx/ry} / {@code score_*} / {@code m=} 等选项）。
 * 不引用任何客户端类；必须在服务端主线程调用。
 */
public final class EntitySelectorResolver {

    private static final int MAX_SELECTOR_LENGTH = 512;
    private static final int MAX_RESULTS = 32;

    private EntitySelectorResolver() {
    }

    /**
     * 解析并求值 selector。
     *
     * @param player   请求玩家，用于构造权限 4、带实体上下文的命令源
     * @param selector 原版选择器字符串，例如 {@code @e[type=minecraft:creeper,r=64,c=1]}
     * @param x        selector 的 origin X（供 sort=nearest / distance 使用）
     * @param y        origin Y
     * @param z        origin Z
     * @return 匹配到的实体 UUID 列表（按原版结果顺序，最多 {@link #MAX_RESULTS} 个）
     * @throws Exception 参数非法、语法错误、权限异常等
     */
    public static List<UUID> resolve(EntityPlayerMP player, String selector, double x, double y, double z) throws Exception {
        if (selector == null || isBlank(selector)) {
            throw new IllegalArgumentException("selector is empty");
        }
        if (selector.length() > MAX_SELECTOR_LENGTH) {
            throw new IllegalArgumentException("selector too long: " + selector.length());
        }
        if (player == null) {
            throw new IllegalArgumentException("player is null");
        }

        // 权限 4 的来源：避免 @e 选择器被权限检查拦掉；origin 设成相机位置，让距离 / 最近排序围绕相机求值。
        // SuccessOnlySource 吞掉失败反馈，外层再覆盖 origin 与权限。
        ICommandSender source = new CommandSenderWrapper(
                new SuccessOnlySource(player),
                new Vec3d(x, y, z),
                new BlockPos(x, y, z),
                4,
                player,
                Boolean.TRUE);

        List<Entity> entities = EntitySelector.matchEntities(source, selector, Entity.class);
        List<UUID> result = new ArrayList<UUID>();
        for (Entity entity : entities) {
            if (entity == null || entity.isDead) {
                continue;
            }
            result.add(entity.getUniqueID());
            if (result.size() >= MAX_RESULTS) {
                break;
            }
        }
        return result;
    }

    /** Java 8 等价 {@code String#isBlank()}：空串或全部字符都是空白。 */
    private static boolean isBlank(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isWhitespace(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
