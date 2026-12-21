package com.immersivecinematics.immersive_cinematics.command;

import com.immersivecinematics.immersive_cinematics.script.CinematicScript;
import com.immersivecinematics.immersive_cinematics.script.ScriptParser;
import com.immersivecinematics.immersive_cinematics.script.ScriptParser.ScriptParseException;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.EntitySelector;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * {@code /icinematics} 命令：播放 / 停止 / 重载 / 校验。
 *
 * 脚本一律从服务端游戏根目录的 {@code immersive_cinematics/scripts/} 读取。命令路径即该目录下的
 * 相对路径（{@code /} 分隔、不带 {@code .json}）；文件 → 命令路径见 {@link #toCommandPath}，
 * 命令输入 → 候选路径见 {@link #scriptPathCandidates}。
 *
 * <p>1.12.2 没有 Brigadier，本类按原版 {@link CommandBase} 重新实现同等命令树：
 * {@code /icinematics play <file> [players]}（op 2）、{@code /icinematics stop [script] [players]}（所有人）、
 * {@code /icinematics reload}（op 2）、{@code /icinematics validate <file>}（op 2）。</p>
 */
public class CinematicCommand extends CommandBase {

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("ImmersiveCinematics/Command");
    private static final String GLOBAL_SCRIPT_DIR = "immersive_cinematics/scripts";

    /** Tab 补全递归深度（与 ScriptManager 保持一致：子文件夹组织） */
    private static final int MAX_SCRIPT_DEPTH = 5;

    private static final String USAGE =
            "§6/icinematics play <script> [players] | stop [script] [players] | reload | validate <script>";

    @Override
    public String getName() {
        return "icinematics";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return USAGE;
    }

    /**
     * 命令整体对所有人可见：stop 权限等级为 0；play / reload / validate 在 execute 内单独检查等级 2。
     * 原 1.21 命令树由 Brigadier 按子节点 requires 判定，这里等价地手动检查。
     */
    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    /** 把 {@code /icinematics} 及其子命令注册到服务端命令管理器（服务端启动时调用一次）。 */
    public static void register(MinecraftServer server) {
        if (server == null || server.getCommandManager() == null) return;
        if (server.getCommandManager().getCommands().containsKey("icinematics")) return;
        if (server.getCommandManager() instanceof net.minecraft.command.CommandHandler) {
            ((net.minecraft.command.CommandHandler) server.getCommandManager())
                    .registerCommand(new CinematicCommand());
        }
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        if (args.length == 0) {
            sendUsage(sender);
            return;
        }
        String sub = args[0];
        try {
            if ("play".equals(sub)) {
                playScript(server, sender, args);
                return;
            }
            if ("stop".equals(sub)) {
                stopScript(server, sender, args);
                return;
            }
            if ("reload".equals(sub)) {
                reloadScripts(server, sender, args);
                return;
            }
            if ("validate".equals(sub)) {
                validateScriptFile(server, sender, args);
                return;
            }
            sendUsage(sender);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            LOGGER.error("命令执行失败: {}", sub, e);
            sender.sendMessage(new TextComponentString("§c内部错误: " + e.getMessage()));
        }
    }

    private static void playScript(MinecraftServer server, ICommandSender sender, String[] args) {
        if (args.length < 2 || args.length > 3) {
            sendUsage(sender);
            return;
        }
        if (!hasOperatorPermission(sender)) {
            sendNoPermission(sender);
            return;
        }
        String rawLocation = args[1];
        if (!isResourceLocationToken(rawLocation)) {
            sender.sendMessage(new TextComponentString("§c无效的脚本名: " + rawLocation));
            return;
        }
        ResourceLocation location = parseLocation(rawLocation);
        List<String> candidates = scriptPathCandidates(location);
        Path globalDir = globalDir(server);

        Path scriptPath = findScriptFile(candidates, globalDir);
        if (scriptPath == null) {
            sender.sendMessage(new TextComponentString(scriptNotFound(candidates, globalDir)));
            return;
        }

        String json;
        try {
            json = readUtf8(scriptPath);
        } catch (IOException e) {
            sender.sendMessage(new TextComponentString("§c读取脚本文件失败: " + e.getMessage()));
            return;
        }

        CinematicScript script;
        try {
            script = ScriptParser.parse(json);
        } catch (ScriptParseException e) {
            sender.sendMessage(new TextComponentString("§c脚本解析错误: " + e.getMessage()));
            return;
        }

        List<EntityPlayerMP> targets = resolveTargets(server, sender, args.length == 3 ? args[2] : null);

        // 握手：登记 ACK，超时重发（幂等：playCinematic 有打断/排队逻辑）
        final List<EntityPlayerMP> ackTargets = targets;
        String refId = com.immersivecinematics.immersive_cinematics.trigger.network.AckTracker.newRefId();
        // 传输上限预检：超限脚本给出明确提示，不再落到通用“意外错误”，也不登记 ACK 触发重发
        String sizeError = com.immersivecinematics.immersive_cinematics.trigger.network.S2CPlayScriptPacket.validate(json);
        if (sizeError != null) {
            // 命令入口是边界：拒绝播放必须留痕（脚本命令常由 EVENT 轨触发，失败反馈可能被命令源吞掉）
            LOGGER.warn("拒绝播放脚本 {}：{}", scriptPath, sizeError);
            sender.sendMessage(new TextComponentString("§c" + sizeError));
            return;
        }
        // 规则命令信任边界：动作表按即将下发的脚本版本编译；观看者授权 = 本次目标玩家。
        // 客户端播放回执只能消费这份授权，不能自证观看者或新建实例。
        com.immersivecinematics.immersive_cinematics.trigger.server.ScriptEventManager.INSTANCE
                .primeCommandTable(script);
        List<UUID> grantTargets = new ArrayList<UUID>(targets.size());
        for (EntityPlayerMP p : targets) {
            grantTargets.add(p.getUniqueID());
        }
        com.immersivecinematics.immersive_cinematics.trigger.server.ScriptEventManager.INSTANCE
                .createGrant(script.getId(), refId, grantTargets);
        com.immersivecinematics.immersive_cinematics.trigger.network.AckTracker.expect(refId, () -> {
            for (EntityPlayerMP p : ackTargets) {
                com.immersivecinematics.immersive_cinematics.trigger.network.S2CPlayScriptPacket.send(p, json, refId);
            }
        });
        for (EntityPlayerMP player : targets) {
            com.immersivecinematics.immersive_cinematics.trigger.network.S2CPlayScriptPacket.send(player, json, refId);
        }

        final int count = targets.size();
        LOGGER.info("已向 {} 名玩家推送脚本: {} (内容末端: {})",
                count, script.getMeta().getName(),
                script.hasFiniteContentEnd()
                        ? String.format("%.1fs", script.contentEnd())
                        : "无限/无有限末端");
    }

    private static void stopScript(MinecraftServer server, ICommandSender sender, String[] args) {
        if (args.length > 3) {
            sendUsage(sender);
            return;
        }
        // 可选 script / players 参数：不写 = 停全部；写了 = 只停该脚本（在播实例优先，否则取消排队项）
        String scriptArg = null;
        String playerArg = null;
        if (args.length == 2) {
            if (isResourceLocationToken(args[1])) {
                scriptArg = args[1];
            } else {
                playerArg = args[1];
            }
        } else if (args.length == 3) {
            scriptArg = args[1];
            playerArg = args[2];
        }

        String scriptId = "";
        if (scriptArg != null) {
            if (!isResourceLocationToken(scriptArg)) {
                sender.sendMessage(new TextComponentString("§c无效的脚本名: " + scriptArg));
                return;
            }
            scriptId = resolveStopScriptId(server, parseLocation(scriptArg));
        }

        List<EntityPlayerMP> targets = resolveTargets(server, sender, playerArg);

        // 握手：登记 ACK，超时重发（幂等：重复 stop 安全）
        final List<EntityPlayerMP> ackTargets = targets;
        final String stopScriptId = scriptId;
        String refId = com.immersivecinematics.immersive_cinematics.trigger.network.AckTracker.newRefId();
        com.immersivecinematics.immersive_cinematics.trigger.network.AckTracker.expect(refId, () -> {
            for (EntityPlayerMP p : ackTargets) {
                com.immersivecinematics.immersive_cinematics.trigger.network.S2CStopScriptPacket.send(p, stopScriptId, "", refId);
            }
        });
        for (EntityPlayerMP player : targets) {
            com.immersivecinematics.immersive_cinematics.trigger.network.S2CStopScriptPacket.send(player, stopScriptId, "", refId);
        }

        final int count = targets.size();
        if (stopScriptId.isEmpty()) {
            LOGGER.info("已向 {} 名玩家发送停止指令", count);
        } else {
            LOGGER.info("已向 {} 名玩家发送停止脚本指令: {}", count, stopScriptId);
        }
    }

    /**
     * stop 的 script 参数 → 网络层脚本 id（{@code meta.id}）：先按命令路径（与 play / validate 同一候选口径）
     * 定位脚本文件并解析取 meta.id；文件不存在 / 解析失败 → 原样返回参数（允许直接写已加载脚本 id）。
     */
    private static String resolveStopScriptId(MinecraftServer server, ResourceLocation location) {
        String literal = location.toString();
        Path globalDir = globalDir(server);
        Path file = findScriptFile(scriptPathCandidates(location), globalDir);
        if (file != null) {
            try {
                return ScriptParser.parse(readUtf8(file)).getId();
            } catch (Exception e) {
                LOGGER.warn("stop: 脚本文件解析失败，按字面量下发脚本 id: {} ({})", file, e.getMessage());
            }
        } else if (com.immersivecinematics.immersive_cinematics.script.ScriptManager.INSTANCE.getScript(literal) == null) {
            LOGGER.warn("stop: 既不是已加载脚本 id 也没有同名脚本文件，按字面量下发: {}", literal);
        }
        return literal;
    }

    private static void reloadScripts(MinecraftServer server, ICommandSender sender, String[] args) {
        if (args.length != 1) {
            sendUsage(sender);
            return;
        }
        if (!hasOperatorPermission(sender)) {
            sendNoPermission(sender);
            return;
        }
        Path globalDir = globalDir(server);

        // 脚本统一从游戏根目录加载，reload = 重新加载持有的脚本（不做任何文件同步）
        try {
            Files.createDirectories(globalDir);
        } catch (IOException e) {
            sender.sendMessage(new TextComponentString("§c创建脚本目录失败: " + e.getMessage()));
            return;
        }
        com.immersivecinematics.immersive_cinematics.script.ScriptManager.INSTANCE.reload(server);
        LOGGER.info("脚本重载完成，共 {} 个脚本生效",
                com.immersivecinematics.immersive_cinematics.script.ScriptManager.INSTANCE.getAllScripts().size());
    }

    /**
     * /icinematics validate &lt;file&gt; — 脚本静态校验（AI 写脚本后的自查闭环）：
     * 输出完整问题清单（结构错误/字段缺失/语义错误/缺省字段提示），一次给全。
     */
    private static void validateScriptFile(MinecraftServer server, ICommandSender sender, String[] args) {
        if (args.length != 2) {
            sendUsage(sender);
            return;
        }
        if (!hasOperatorPermission(sender)) {
            sendNoPermission(sender);
            return;
        }
        String rawLocation = args[1];
        if (!isResourceLocationToken(rawLocation)) {
            sender.sendMessage(new TextComponentString("§c无效的脚本名: " + rawLocation));
            return;
        }
        ResourceLocation location = parseLocation(rawLocation);
        List<String> candidates = scriptPathCandidates(location);
        Path globalDir = globalDir(server);

        Path scriptPath = findScriptFile(candidates, globalDir);
        if (scriptPath == null) {
            sender.sendMessage(new TextComponentString(scriptNotFound(candidates, globalDir)));
            return;
        }

        String json;
        try {
            json = readUtf8(scriptPath);
        } catch (IOException e) {
            sender.sendMessage(new TextComponentString("§c读取脚本文件失败: " + e.getMessage()));
            return;
        }

        // 附带已加载脚本 id：validator 可跨脚本检查 requires 是否指向不存在的脚本
        Set<String> knownIds = new HashSet<String>();
        for (CinematicScript loaded : com.immersivecinematics.immersive_cinematics.script.ScriptManager.INSTANCE.getAllScripts()) {
            knownIds.add(loaded.getId());
        }
        List<String> issues = com.immersivecinematics.immersive_cinematics.script.ScriptValidator.validate(json, knownIds);
        List<String> errors = com.immersivecinematics.immersive_cinematics.script.ScriptValidator.errorsOf(issues);
        if (errors.isEmpty()) {
            String suffix = issues.isEmpty() ? "" : "（" + issues.size() + " 条警告）";
            sender.sendMessage(new TextComponentString("§a校验通过: " + scriptPath.getFileName() + suffix));
            if (!issues.isEmpty()) {
                StringBuilder warn = new StringBuilder("§e警告:\n");
                for (String issue : issues) {
                    warn.append("§7  - ").append(issue).append("\n");
                }
                sender.sendMessage(new TextComponentString(warn.toString()));
            }
            return;
        }

        StringBuilder msg = new StringBuilder("§c发现 " + errors.size() + " 个问题:\n");
        for (String issue : issues) {
            msg.append("§7  - ").append(issue).append("\n");
        }
        sender.sendMessage(new TextComponentString(msg.toString()));
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args,
                                          @Nullable BlockPos targetPos) {
        if (args.length == 0) return Collections.emptyList();
        if (args.length == 1) {
            List<String> subcommands = new ArrayList<String>();
            subcommands.add("stop");
            if (hasOperatorPermission(sender)) {
                subcommands.add("play");
                subcommands.add("reload");
                subcommands.add("validate");
            }
            return getListOfStringsMatchingLastWord(args, subcommands);
        }
        String sub = args[0];
        if (args.length == 2) {
            if ("play".equals(sub) || "validate".equals(sub)) {
                if (!hasOperatorPermission(sender)) return Collections.emptyList();
                return getListOfStringsMatchingLastWord(args, scriptPathSuggestions(server));
            }
            if ("stop".equals(sub)) {
                // stop 的第二个参数既可以是 script（已加载 id / 命令路径），也可以是 players
                Set<String> suggestions = new LinkedHashSet<String>();
                for (CinematicScript loaded : com.immersivecinematics.immersive_cinematics.script.ScriptManager.INSTANCE.getAllScripts()) {
                    suggestions.add(loaded.getId());
                }
                suggestions.addAll(scriptPathSuggestions(server));
                suggestions.addAll(Arrays.asList(server.getPlayerList().getOnlinePlayerNames()));
                return getListOfStringsMatchingLastWord(args, suggestions);
            }
            return Collections.emptyList();
        }
        if (args.length == 3) {
            if ("play".equals(sub) && hasOperatorPermission(sender)) {
                return getListOfStringsMatchingLastWord(args,
                        Arrays.asList(server.getPlayerList().getOnlinePlayerNames()));
            }
            if ("stop".equals(sub)) {
                return getListOfStringsMatchingLastWord(args,
                        Arrays.asList(server.getPlayerList().getOnlinePlayerNames()));
            }
        }
        return Collections.emptyList();
    }

    @Override
    public boolean isUsernameIndex(String[] args, int index) {
        return false;
    }

    // ===== 参数 / 提示 / 路径辅助 =====

    private static boolean hasOperatorPermission(ICommandSender sender) {
        return sender.canUseCommand(2, "icinematics");
    }

    private static void sendNoPermission(ICommandSender sender) {
        sender.sendMessage(new TextComponentString("§c权限不足（需要权限等级 2）"));
    }

    private static void sendUsage(ICommandSender sender) {
        sender.sendMessage(new TextComponentString(USAGE));
    }

    private static Path globalDir(MinecraftServer server) {
        return server.getDataDirectory().toPath().toAbsolutePath().resolve(GLOBAL_SCRIPT_DIR);
    }

    private static String readUtf8(Path path) throws IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static List<String> scriptPathSuggestions(MinecraftServer server) {
        List<String> out = new ArrayList<String>();
        Path globalDir = globalDir(server);
        if (Files.isDirectory(globalDir)) {
            try (Stream<Path> files = Files.walk(globalDir, MAX_SCRIPT_DEPTH)) {
                files.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".json"))
                        .map(p -> toCommandPath(globalDir, p))
                        .sorted()
                        .forEach(out::add);
            } catch (IOException e) {
                // Tab 补全是 best-effort：目录不可读时无建议即可，但这是真实问题，报 WARN 可见
                LOGGER.warn("Tab 补全扫描脚本目录失败: {} ({})", e.getMessage(), globalDir);
            }
        }
        return out;
    }

    /** 把 globalDir 下的文件转为命令路径：scripts/ 下的相对路径，{@code /} 分隔，去掉末尾 .json。 */
    private static String toCommandPath(Path globalDir, Path p) {
        String rel = toForwardRel(globalDir, p);
        return rel.endsWith(".json") ? rel.substring(0, rel.length() - ".json".length()) : rel;
    }

    /** 把 globalDir 下的文件转为向前斜杠的相对路径 */
    private static String toForwardRel(Path globalDir, Path p) {
        return globalDir.relativize(p).toString().replace('\\', '/');
    }

    /**
     * 命令输入 → 候选相对路径（{@code scripts/} 下，{@code /} 分隔、不带 .json）：
     * {@code minecraft} namespace 用 path 本身，其余用字面 {@code namespace/path}。
     */
    private static List<String> scriptPathCandidates(ResourceLocation location) {
        String namespace = location.getNamespace();
        String path = location.getPath();
        if ("minecraft".equals(namespace)) return Collections.singletonList(path);
        return Collections.singletonList(namespace + "/" + path);
    }

    /** 1.21 ResourceLocation 的合法字符口径（namespace [a-z0-9_.-]+，path [a-z0-9/._-]+）。 */
    private static boolean isResourceLocationToken(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        int colon = raw.indexOf(':');
        if (colon == 0 || colon == raw.length() - 1) return false;
        if (colon > 0) {
            for (int i = 0; i < colon; i++) {
                char c = raw.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '_' || c == '-' || c == '.')) {
                    return false;
                }
            }
        }
        int start = colon >= 0 ? colon + 1 : 0;
        for (int i = start; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.' || c == '/')) {
                return false;
            }
        }
        return true;
    }

    private static ResourceLocation parseLocation(String raw) {
        int colon = raw.indexOf(':');
        if (colon >= 0) {
            return new ResourceLocation(raw.substring(0, colon), raw.substring(colon + 1));
        }
        return new ResourceLocation("minecraft", raw);
    }

    /**
     * 解析目标玩家：未指定 / 选择器解析失败回退全体在线玩家（1.21 命令树未匹配 players 时的默认语义）。
     */
    private static List<EntityPlayerMP> resolveTargets(MinecraftServer server, ICommandSender sender, String selector) {
        if (selector != null && !selector.isEmpty()) {
            try {
                return EntitySelector.matchEntities(sender, selector, EntityPlayerMP.class);
            } catch (CommandException e) {
                // 未指定 players 或选择器解析失败 → 回退全体在线玩家
            } catch (IllegalArgumentException e) {
                // 同上
            }
        }
        return server.getPlayerList().getPlayers();
    }

    /**
     * 定位脚本文件：候选先精确路径、再补 {@code .json}，存在的胜出。
     * 越界候选（绝对路径、{@code ../} 逃逸）被拒绝，不会读到 {@code scriptDir} 之外。
     */
    private static Path findScriptFile(List<String> candidates, Path scriptDir) {
        Path base = scriptDir.normalize();
        for (String candidate : candidates) {
            Path found = resolveScriptCandidate(candidate, base);
            if (found != null) return found;
        }
        return null;
    }

    /** 单个候选 → 存在的文件；越界返回 null。先精确、再补 .json（候选本身已带 .json 时不重复补）。 */
    private static Path resolveScriptCandidate(String relPath, Path base) {
        Path candidate = base.resolve(relPath).normalize();
        if (!candidate.startsWith(base)) return null;
        if (Files.isRegularFile(candidate)) return candidate;
        if (!relPath.endsWith(".json")) {
            Path withJson = base.resolve(relPath + ".json").normalize();
            if (!withJson.startsWith(base)) return null;
            if (Files.isRegularFile(withJson)) return withJson;
        }
        return null;
    }

    /** 文件不存在时的统一提示：列出实际尝试过的候选路径（含 .json 变体），并提示用 {@code /} 写明确路径。 */
    private static String scriptNotFound(List<String> candidates, Path scriptDir) {
        Path base = scriptDir.normalize();
        StringBuilder attempts = new StringBuilder();
        int n = 0;
        for (String candidate : candidates) {
            attempts.append("\n§7  ").append(++n).append(". ").append(base.resolve(candidate));
            if (!candidate.endsWith(".json")) {
                attempts.append("\n§7  ").append(++n).append(". ").append(base.resolve(candidate + ".json"));
            }
        }
        return "§c脚本文件不存在: " + String.join(" 或 ", candidates)
                + "\n§7已尝试的路径:" + attempts
                + "\n§7提示: 用 / 写明确路径（如 camera_center/test_x），.json 可省略"
                + "\n§7请将 .json 脚本文件放入: " + base;
    }
}
