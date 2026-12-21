package com.immersivecinematics.immersive_cinematics.handler;

import com.immersivecinematics.immersive_cinematics.ModMetadata;
import com.immersivecinematics.immersive_cinematics.command.CinematicCommand;
import com.immersivecinematics.immersive_cinematics.script.ScriptManager;
import com.immersivecinematics.immersive_cinematics.trigger.server.AudioListenerServerState;
import com.immersivecinematics.immersive_cinematics.trigger.server.CameraCenterManager;
import com.immersivecinematics.immersive_cinematics.trigger.server.CameraViewManager;
import com.immersivecinematics.immersive_cinematics.trigger.server.ScriptEventManager;
import com.immersivecinematics.immersive_cinematics.trigger.server.TriggerEngine;
import com.immersivecinematics.immersive_cinematics.trigger.server.continuity.PlayerMotion;
import com.immersivecinematics.immersive_cinematics.trigger.server.evaluator.Evaluators;
import com.immersivecinematics.immersive_cinematics.trigger.server.fact.Fact;
import com.immersivecinematics.immersive_cinematics.trigger.server.fact.FactLedger;
import com.immersivecinematics.immersive_cinematics.trigger.server.fact.FactScene;
import com.immersivecinematics.immersive_cinematics.trigger.server.fact.FactType;
import com.immersivecinematics.immersive_cinematics.util.ErrorLog;
import com.immersivecinematics.immersive_cinematics.util.FatalErrors;
import net.minecraft.advancements.Advancement;
import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityEnderPearl;
import net.minecraft.entity.item.EntityExpBottle;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.projectile.EntityEgg;
import net.minecraft.entity.projectile.EntityPotion;
import net.minecraft.entity.projectile.EntitySnowball;
import net.minecraft.entity.projectile.EntityThrowable;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.DamageSource;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.EnumHand;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.biome.Biome;
import net.minecraftforge.event.entity.EntityJoinWorldEvent;
import net.minecraftforge.event.entity.item.ItemTossEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.AdvancementEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLServerStartedEvent;
import net.minecraftforge.fml.common.event.FMLServerStartingEvent;
import net.minecraftforge.fml.common.event.FMLServerStoppingEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

import java.util.UUID;

/**
 * 服务端事件处理：把 Forge 1.12 服务端事件翻译成事实记账 / 触发引擎的调用。
 *
 * 事件类状态一律写进 {@code FactLedger}（先记账后派发），求值侧只读事实；本类不再维护进程内镜像。
 *
 * <p>1.12.2 适配：类通过 {@link Mod.EventBusSubscriber} 注册到 {@code MinecraftForge.EVENT_BUS}，订阅
 * Forge / FML 事件并做服务端过滤（仅处理 {@link EntityPlayerMP} 与非远程 {@link WorldServer}）。
 * FML 生命周期事件（开服命令注册 / 初始化）提供 {@link #onServerStarting(FMLServerStartingEvent)} 等
 * 入口；若主类未接 @Mod.EventHandler，首个服务端 tick / 玩家登录会自动补做一次初始化与命令注册。</p>
 */
@Mod.EventBusSubscriber(modid = ModMetadata.MOD_ID)
public final class ServerEventHandler {

    /** 已完成 {@link #onServerStarted(MinecraftServer)} 初始化的服务端实例（单机换档 / 重开服按实例识别）。 */
    private static MinecraftServer initializedServer;

    private ServerEventHandler() {}

    // ===== 生命周期（主类 @Mod.EventHandler 或首个服务端 tick 惰性触发） =====

    /** FML 开服事件：注册 {@code /icinematics} 命令。 */
    public static void onServerStarting(FMLServerStartingEvent event) {
        registerCommand(event.getServer());
    }

    /** FML 开服完成事件（主类 @Mod.EventHandler 转发用）。 */
    public static void onServerStarted(FMLServerStartedEvent event) {
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server != null) onServerStarted(server);
    }

    /** FML 停服事件（主类 @Mod.EventHandler 转发用）。 */
    public static void onServerStopping(FMLServerStoppingEvent event) {
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server != null) onServerStopping(server);
    }

    /**
     * 服务端启动：初始化顺序不可交换。
     *
     * 先 loadAll 才有脚本可供引用；再 initialize 状态存储与引擎；
     * 最后 registerAllTriggers 才能把已加载脚本的触发器挂到引擎上。
     */
    public static void onServerStarted(MinecraftServer server) {
        registerCommand(server);
        // 单机同进程换存档：静态相机中心 / 锚点 / 虚拟中心 / 音频听者不得继承上一份存档的玩家
        CameraCenterManager.INSTANCE.clearAll();
        CameraViewManager.INSTANCE.clearAll();
        AudioListenerServerState.clearAll();
        ScriptManager.INSTANCE.loadAll(server);
        FactLedger.INSTANCE.initialize(server);
        TriggerEngine.INSTANCE.initialize();
        ScriptManager.INSTANCE.registerAllTriggers();
        initializedServer = server;
    }

    /** 服务端停止：把全部玩家事实落盘（关服前最后一次持久化），再清空相机中心（不做 move）。 */
    public static void onServerStopping(MinecraftServer server) {
        FactLedger.INSTANCE.saveAll();
        CameraCenterManager.INSTANCE.clearAll();
        CameraViewManager.INSTANCE.clearAll();
        AudioListenerServerState.clearAll();
        if (initializedServer == server) {
            initializedServer = null;
        }
    }

    /** 1.12 命令注册：直接登记到服务端命令管理器；重复调用幂等。 */
    public static void registerCommand(MinecraftServer server) {
        CinematicCommand.register(server);
    }

    /**
     * 惰性补做服务端初始化：主类暂未接 FML 生命周期事件时，由首个服务端 tick / 玩家登录触发。
     * 若主类已调用 {@link #onServerStarted(MinecraftServer)}，这里因实例已初始化直接跳过。
     */
    private static void ensureServerRuntime(MinecraftServer server) {
        if (server == null || initializedServer == server) return;
        registerCommand(server);
        onServerStarted(server);
    }

    // ===== Forge / FML 事件订阅（服务端过滤） =====

    @SubscribeEvent
    public static void onServerTickEvent(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        MinecraftServer server = FMLCommonHandler.instance().getMinecraftServerInstance();
        if (server == null) return;
        try {
            ensureServerRuntime(server);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Server", "init:lazy", 5000L,
                    "服务端惰性初始化异常（本 tick 跳过初始化，后续 tick 重试）", e);
        }
        onServerTick(server);
    }

    @SubscribeEvent
    public static void onPlayerLoggedInEvent(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) return;
        EntityPlayerMP serverPlayer = (EntityPlayerMP) event.player;
        try {
            ensureServerRuntime(serverPlayer.server);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Server", "init:lazy-login", 5000L,
                    "玩家登录时服务端惰性初始化异常（继续处理登录事件）", e);
        }
        onPlayerJoin(serverPlayer);
    }

    @SubscribeEvent
    public static void onPlayerLoggedOutEvent(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) return;
        onPlayerQuit((EntityPlayerMP) event.player);
    }

    @SubscribeEvent
    public static void onPlayerChangedDimensionEvent(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) return;
        onChangeDimension((EntityPlayerMP) event.player, event.fromDim, event.toDim);
    }

    @SubscribeEvent
    public static void onAdvancementEvent(AdvancementEvent event) {
        if (!(event.getEntityPlayer() instanceof EntityPlayerMP)) return;
        onPlayerAdvancement((EntityPlayerMP) event.getEntityPlayer(), event.getAdvancement());
    }

    @SubscribeEvent
    public static void onLivingDeathEvent(LivingDeathEvent event) {
        EntityLivingBase entity = event.getEntityLiving();
        if (entity == null || entity.world == null || entity.world.isRemote) return;
        onLivingDeath(entity, event.getSource());
    }

    @SubscribeEvent
    public static void onRightClickBlockEvent(PlayerInteractEvent.RightClickBlock event) {
        if (event.getSide() != net.minecraftforge.fml.relauncher.Side.SERVER) return;
        if (!(event.getEntityPlayer() instanceof EntityPlayerMP)) return;
        onRightClickBlock(event.getEntityPlayer(), event.getHand(), event.getPos(), event.getFace());
    }

    @SubscribeEvent
    public static void onLeftClickBlockEvent(PlayerInteractEvent.LeftClickBlock event) {
        if (event.getSide() != net.minecraftforge.fml.relauncher.Side.SERVER) return;
        if (!(event.getEntityPlayer() instanceof EntityPlayerMP)) return;
        onLeftClickBlock(event.getEntityPlayer(), event.getHand(), event.getPos(), event.getFace());
    }

    @SubscribeEvent
    public static void onEntityInteractEvent(PlayerInteractEvent.EntityInteract event) {
        if (event.getSide() != net.minecraftforge.fml.relauncher.Side.SERVER) return;
        if (!(event.getEntityPlayer() instanceof EntityPlayerMP)) return;
        onInteractEntity(event.getEntityPlayer(), event.getTarget(), event.getHand());
    }

    @SubscribeEvent
    public static void onRightClickItemEvent(PlayerInteractEvent.RightClickItem event) {
        if (event.getSide() != net.minecraftforge.fml.relauncher.Side.SERVER) return;
        if (!(event.getEntityPlayer() instanceof EntityPlayerMP)) return;
        onRightClickItem((EntityPlayerMP) event.getEntityPlayer(), event.getHand());
    }

    @SubscribeEvent
    public static void onItemCraftedEvent(PlayerEvent.ItemCraftedEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) return;
        onCraftItem((EntityPlayerMP) event.player, event.crafting);
    }

    @SubscribeEvent
    public static void onItemTossEvent(ItemTossEvent event) {
        if (!(event.getPlayer() instanceof EntityPlayerMP)) return;
        if (event.getEntityItem() == null) return;
        onDropItem((EntityPlayerMP) event.getPlayer(), event.getEntityItem().getItem());
    }

    @SubscribeEvent
    public static void onItemPickupEvent(PlayerEvent.ItemPickupEvent event) {
        if (!(event.player instanceof EntityPlayerMP)) return;
        onPickupItem((EntityPlayerMP) event.player, event.getStack());
    }

    @SubscribeEvent
    public static void onEntityJoinWorldEvent(EntityJoinWorldEvent event) {
        if (event.getWorld() == null || event.getWorld().isRemote
                || !(event.getWorld() instanceof WorldServer)) return;
        onEntityAdded(event.getEntity());
    }

    @SubscribeEvent
    public static void onWorldUnloadEvent(WorldEvent.Unload event) {
        if (event.getWorld() == null || event.getWorld().isRemote
                || !(event.getWorld() instanceof WorldServer)) return;
        onLevelUnload((WorldServer) event.getWorld());
    }

    @SubscribeEvent
    public static void onWorldSaveEvent(WorldEvent.Save event) {
        if (event.getWorld() == null || event.getWorld().isRemote
                || !(event.getWorld() instanceof WorldServer)) return;
        // 1.12 每个维度的 saveAllChunks 都会 post 一次 Save；事实落盘按存档一次即可（取主世界）
        if (((WorldServer) event.getWorld()).provider.getDimension() != 0) return;
        onLevelSave();
    }

    // ===== 业务逻辑（与平台无关的静态入口） =====

    /** 维度卸载：清掉该维度的相机中心 / 锚点 / 虚拟中心、音频听者与跨维度视图，不做 move。 */
    public static void onLevelUnload(WorldServer level) {
        CameraCenterManager.INSTANCE.onLevelUnload(level);
        CameraViewManager.INSTANCE.onLevelUnload(level);
        AudioListenerServerState.clearDimension(level.provider.getDimension());
    }

    /** 玩家加入：清空残留音频监听状态，载入事实，记 login 事实，再补发 login 事件。 */
    public static void onPlayerJoin(EntityPlayerMP serverPlayer) {
        AudioListenerServerState.clear(serverPlayer.getUniqueID());
        FactLedger.INSTANCE.loadForPlayer(serverPlayer.getUniqueID());
        recordEvent(serverPlayer, FactType.LOGIN, "");
        // 跨维度视图建客户端世界需要「维度 id → 维度类型」表；加入时下发一次
        CameraViewManager.INSTANCE.sendDimensionInfo(serverPlayer);
        TriggerEngine.INSTANCE.onGameEvent("login", serverPlayer);
    }

    /** 玩家退出：清理该 UUID 的相机中心 / 音频 / 事实与库存采样基线，避免重连后读到上一轮状态。 */
    public static void onPlayerQuit(EntityPlayerMP serverPlayer) {
        UUID uuid = serverPlayer.getUniqueID();
        CameraCenterManager.INSTANCE.onDisconnect(uuid, serverPlayer);
        CameraViewManager.INSTANCE.onPlayerQuit(serverPlayer);
        AudioListenerServerState.clear(uuid);
        FactLedger.INSTANCE.unloadForPlayer(uuid);
        // 事件类状态全部在事实层，随 unloadForPlayer 一起移除；只剩库存采样基线（不是历史事实）
        Evaluators.InventoryTracker.clear(uuid);
        // 运动采样与区域边沿是进程内状态：重连后从零开始（否则会把断线前后的两点连成一段扫掠）。
        PlayerMotion.INSTANCE.remove(uuid);
        TriggerEngine.INSTANCE.clearPlayer(uuid);
    }

    /** 每 tick 驱动触发引擎、脚本事件队列与相机中心超时清理。 */
    public static void onServerTick(MinecraftServer server) {
        try {
            TriggerEngine.INSTANCE.onServerTick(server);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Server", "tick:trigger-engine", 5000L,
                    "服务端 tick 触发器引擎异常（本 tick 跳过该子系统，其余子系统继续）", e);
        }
        try {
            ScriptEventManager.INSTANCE.onServerTick(server);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Server", "tick:script-event", 5000L,
                    "服务端 tick 脚本事件时间线异常（本 tick 跳过该子系统，其余子系统继续）", e);
        }
        try {
            CameraCenterManager.INSTANCE.tick(server);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Server", "tick:camera-center", 5000L,
                    "服务端 tick 相机中心超时清理异常（本 tick 跳过该子系统，其余子系统继续）", e);
        }
        try {
            CameraViewManager.INSTANCE.tick(server);
        } catch (Exception e) {
            FatalErrors.rethrowIfFatal(e);
            ErrorLog.logRateLimited("Server", "tick:camera-view", 5000L,
                    "服务端 tick 跨维度视图流异常（本 tick 跳过该子系统，其余子系统继续）", e);
        }
    }

    /** 成就达成：记 ADVANCEMENT 事实后派发 advancement 事件。 */
    public static void onPlayerAdvancement(EntityPlayerMP player, Advancement advancement) {
        recordEvent(player, FactType.ADVANCEMENT, advancement.getId().toString());
        TriggerEngine.INSTANCE.onGameEvent("advancement", player);
    }

    /** 实体死亡：击杀者记 ENTITY_KILL、死者记 DEATH；两条分支独立判定（PvP 双方都触发）。 */
    public static void onLivingDeath(EntityLivingBase entity, DamageSource source) {
        if (entity == null || entity.world == null || entity.world.isRemote) return;
        WorldServer level = (WorldServer) entity.world;
        Entity attacker = source != null ? source.getTrueSource() : null;
        if (attacker instanceof EntityPlayerMP) {
            EntityPlayerMP player = (EntityPlayerMP) attacker;
            FactLedger.INSTANCE.record(player.getUniqueID(), Fact.scene(FactType.ENTITY_KILL,
                    entityTypeId(entity),
                    sceneOf(level, entity.posX, entity.posY, entity.posZ),
                    player.server.getTickCounter()));
            TriggerEngine.INSTANCE.onGameEvent("entity_kill", player);
        }
        // PvP 双触发：击杀者走上面的 entity_kill、死者走下面的 death，两条分支独立（不是 else-if）
        if (entity instanceof EntityPlayerMP) {
            EntityPlayerMP victim = (EntityPlayerMP) entity;
            FactLedger.INSTANCE.record(victim.getUniqueID(), Fact.scene(FactType.DEATH, "",
                    sceneOf(level, victim.posX, victim.posY, victim.posZ),
                    victim.server.getTickCounter()));
            TriggerEngine.INSTANCE.onGameEvent("death", victim);
        }
    }

    /** 右键方块：记 INTERACT_BLOCK（方块 id + 手持物）后派发 block_interact / item_on_interact。 */
    public static void onRightClickBlock(EntityPlayer player, EnumHand hand, BlockPos pos, EnumFacing face) {
        if (!(player instanceof EntityPlayerMP)) return;
        EntityPlayerMP serverPlayer = (EntityPlayerMP) player;
        if (serverPlayer.world.isRemote) return;
        recordEvent(serverPlayer, FactType.INTERACT_BLOCK,
                blockId(serverPlayer.world.getBlockState(pos).getBlock()),
                itemId(serverPlayer.getHeldItem(hand)));
        TriggerEngine.INSTANCE.onGameEvent("block_interact", serverPlayer);
        TriggerEngine.INSTANCE.onGameEvent("item_on_interact", serverPlayer);
    }

    /** 左键方块：与右键同口径记账，但只派发 block_interact（左键不构成 item_on_interact）。 */
    public static void onLeftClickBlock(EntityPlayer player, EnumHand hand, BlockPos pos, EnumFacing face) {
        if (!(player instanceof EntityPlayerMP)) return;
        EntityPlayerMP serverPlayer = (EntityPlayerMP) player;
        if (serverPlayer.world.isRemote) return;
        recordEvent(serverPlayer, FactType.INTERACT_BLOCK,
                blockId(serverPlayer.world.getBlockState(pos).getBlock()),
                itemId(serverPlayer.getHeldItem(hand)));
        TriggerEngine.INSTANCE.onGameEvent("block_interact", serverPlayer);
    }

    /** 右键实体：记 INTERACT_ENTITY（实体类型 id + 手持物）后派发 entity_interact / item_on_interact。 */
    public static void onInteractEntity(EntityPlayer player, Entity entity, EnumHand hand) {
        if (!(player instanceof EntityPlayerMP)) return;
        EntityPlayerMP serverPlayer = (EntityPlayerMP) player;
        if (serverPlayer.world.isRemote) return;
        recordEvent(serverPlayer, FactType.INTERACT_ENTITY,
                entityTypeId(entity),
                itemId(serverPlayer.getHeldItem(hand)));
        TriggerEngine.INSTANCE.onGameEvent("entity_interact", serverPlayer);
        TriggerEngine.INSTANCE.onGameEvent("item_on_interact", serverPlayer);
    }

    /** 合成物品：记 ITEM_CRAFT 后派发 item_craft。 */
    public static void onCraftItem(EntityPlayerMP serverPlayer, ItemStack stack) {
        recordEvent(serverPlayer, FactType.ITEM_CRAFT, itemId(stack));
        TriggerEngine.INSTANCE.onGameEvent("item_craft", serverPlayer);
    }

    /** 右键物品（未命中方块）：记 ITEM_USE 后派发 item_use。 */
    public static void onRightClickItem(EntityPlayerMP serverPlayer, EnumHand hand) {
        recordEvent(serverPlayer, FactType.ITEM_USE, itemId(serverPlayer.getHeldItem(hand)));
        TriggerEngine.INSTANCE.onGameEvent("item_use", serverPlayer);
    }

    /** 维度切换：记 DIMENSION_CHANGE（来源维度）后派发 dimension_change。 */
    public static void onChangeDimension(EntityPlayerMP serverPlayer, int oldDimension, int newDimension) {
        // 换维度 = 一次跳变：代次自增，跨维度的那一段不参与扫掠。
        PlayerMotion.INSTANCE.reset(serverPlayer.getUniqueID());
        recordEvent(serverPlayer, FactType.DIMENSION_CHANGE, dimensionIdString(oldDimension));
        TriggerEngine.INSTANCE.onGameEvent("dimension_change", serverPlayer);
    }

    /** 拾取物品：记 ITEM_PICKUP 后派发 item_pickup。 */
    public static void onPickupItem(EntityPlayerMP sp, ItemStack stack) {
        recordEvent(sp, FactType.ITEM_PICKUP, itemId(stack));
        TriggerEngine.INSTANCE.onGameEvent("item_pickup", sp);
    }

    /** 丢弃物品：记 ITEM_DROP 后派发 item_drop。 */
    public static void onDropItem(EntityPlayerMP sp, ItemStack stack) {
        recordEvent(sp, FactType.ITEM_DROP, itemId(stack));
        TriggerEngine.INSTANCE.onGameEvent("item_drop", sp);
    }

    /**
     * 实体加入世界：玩家投出的投掷物按「瞬时使用」记 ITEM_INSTANT_USE 并派发 item_instant_use。
     * 投掷物不产生右键使用事件，只能在这里补记。
     * 1.12 对应 1.21 的 {@code ThrowableItemProjectile} 为 {@link EntityThrowable} 及其子类
     * （雪球 / 鸡蛋 / 末影珍珠 / 经验瓶 / 喷溅药水），物品 id 按具体子类还原。
     */
    public static void onEntityAdded(Entity entity) {
        if (entity == null || entity.world == null || entity.world.isRemote) return;
        if (!(entity instanceof EntityThrowable)) return;
        EntityThrowable proj = (EntityThrowable) entity;
        if (proj.getThrower() instanceof EntityPlayerMP) {
            EntityPlayerMP sp = (EntityPlayerMP) proj.getThrower();
            recordEvent(sp, FactType.ITEM_INSTANT_USE, thrownItemId(proj));
            TriggerEngine.INSTANCE.onGameEvent("item_instant_use", sp);
        }
    }

    // ===== 事实记账 =====

    /** 记一条无详情的事件事实（tick = 当前服务端 tick）。 */
    private static void recordEvent(EntityPlayerMP player, FactType type, String object) {
        FactLedger.INSTANCE.record(player.getUniqueID(),
                Fact.event(type, object, player.server.getTickCounter()));
    }

    /** 记一条带 detail 的事件事实（交互目标 + 手持物）。 */
    private static void recordEvent(EntityPlayerMP player, FactType type, String object, String detail) {
        FactLedger.INSTANCE.record(player.getUniqueID(),
                Fact.event(type, object, detail, player.server.getTickCounter()));
    }

    /** 事件时刻场景快照：维度 / 群系 / 事件坐标（与旧击杀记录逐字同口径）。 */
    private static FactScene sceneOf(WorldServer level, double x, double y, double z) {
        String dimension = dimensionIdString(level.provider.getDimension());
        Biome biome = level.getBiome(new BlockPos(x, y, z));
        ResourceLocation biomeKey = biome != null ? Biome.REGISTRY.getNameForObject(biome) : null;
        String biomeId = biomeKey != null ? biomeKey.toString() : "";
        return new FactScene(dimension, biomeId, x, y, z);
    }

    /**
     * 1.12 数字维度 → 字符串口径（与 {@code DimensionViews} 一致：
     * 0 / -1 / 1 对应原版三维，其余 {@code dim:<数字>}）。
     */
    private static String dimensionIdString(int dimension) {
        if (dimension == 0) return "minecraft:overworld";
        if (dimension == -1) return "minecraft:the_nether";
        if (dimension == 1) return "minecraft:the_end";
        return "dim:" + dimension;
    }

    /** 实体类型 id（{@code namespace:path}）；未注册返回空串。 */
    private static String entityTypeId(Entity entity) {
        if (entity == null) return "";
        ResourceLocation key = EntityList.getKey(entity);
        return key != null ? key.toString() : "";
    }

    /** 物品 id；空手 / 空堆 → 空串。 */
    private static String itemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        ResourceLocation key = Item.REGISTRY.getNameForObject(stack.getItem());
        return key != null ? key.toString() : "";
    }

    /** 方块 id；未注册 → 空串。 */
    private static String blockId(Block block) {
        if (block == null) return "";
        ResourceLocation key = Block.REGISTRY.getNameForObject(block);
        return key != null ? key.toString() : "";
    }

    /** 1.12 投掷物 → 物品 id（对应 1.21 {@code ThrowableItemProjectile.getItem()}）。 */
    private static String thrownItemId(EntityThrowable proj) {
        if (proj instanceof EntityPotion) {
            return itemId(((EntityPotion) proj).getPotion());
        }
        if (proj instanceof EntityEnderPearl) {
            return itemId(new ItemStack(Items.ENDER_PEARL));
        }
        if (proj instanceof EntityExpBottle) {
            return itemId(new ItemStack(Items.EXPERIENCE_BOTTLE));
        }
        if (proj instanceof EntityEgg) {
            return itemId(new ItemStack(Items.EGG));
        }
        if (proj instanceof EntitySnowball) {
            return itemId(new ItemStack(Items.SNOWBALL));
        }
        return "";
    }

    /** 世界保存：事实跟随存档节奏一并落盘（不只依赖关服时的持久化）。 */
    public static void onLevelSave() {
        FactLedger.INSTANCE.saveAll();
    }
}
