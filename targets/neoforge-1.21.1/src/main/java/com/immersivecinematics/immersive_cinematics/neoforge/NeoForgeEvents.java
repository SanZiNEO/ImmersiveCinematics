package com.immersivecinematics.immersive_cinematics.neoforge;

import com.immersivecinematics.immersive_cinematics.handler.ServerEventHandler;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.item.ItemTossEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.AdvancementEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * NeoForge 事件注册：把 game 总线事件接到平台无关的 {@link ServerEventHandler}。
 */
public final class NeoForgeEvents {

    private NeoForgeEvents() {}

    public static void registerServer(IEventBus modBus, IEventBus gameBus) {
        gameBus.addListener(NeoForgeEvents::onServerStarted);
        gameBus.addListener(NeoForgeEvents::onServerStopping);
        gameBus.addListener(NeoForgeEvents::onPlayerJoin);
        gameBus.addListener(NeoForgeEvents::onPlayerQuit);
        gameBus.addListener(NeoForgeEvents::onServerTick);
        gameBus.addListener(NeoForgeEvents::onRegisterCommands);
        gameBus.addListener(NeoForgeEvents::onAdvancement);
        gameBus.addListener(NeoForgeEvents::onLivingDeath);
        gameBus.addListener(NeoForgeEvents::onRightClickBlock);
        gameBus.addListener(NeoForgeEvents::onLeftClickBlock);
        gameBus.addListener(NeoForgeEvents::onInteractEntity);
        gameBus.addListener(NeoForgeEvents::onRightClickItem);
        gameBus.addListener(NeoForgeEvents::onItemCrafted);
        gameBus.addListener(NeoForgeEvents::onItemPickup);
        gameBus.addListener(NeoForgeEvents::onItemToss);
        gameBus.addListener(NeoForgeEvents::onChangedDimension);
        gameBus.addListener(NeoForgeEvents::onEntityJoinLevel);
        gameBus.addListener(NeoForgeEvents::onLevelSave);
        gameBus.addListener(NeoForgeEvents::onLevelUnload);
    }

    private static void onServerStarted(ServerStartedEvent event) {
        ServerEventHandler.onServerStarted(event.getServer());
    }

    private static void onServerStopping(ServerStoppingEvent event) {
        ServerEventHandler.onServerStopping(event.getServer());
    }

    private static void onPlayerJoin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) ServerEventHandler.onPlayerJoin(sp);
    }

    private static void onPlayerQuit(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) ServerEventHandler.onPlayerQuit(sp);
    }

    private static void onServerTick(ServerTickEvent.Post event) {
        ServerEventHandler.onServerTick(event.getServer());
    }

    private static void onRegisterCommands(RegisterCommandsEvent event) {
        ServerEventHandler.onRegisterCommands(event.getDispatcher());
    }

    private static void onAdvancement(AdvancementEvent.AdvancementEarnEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            ServerEventHandler.onPlayerAdvancement(sp, event.getAdvancement());
        }
    }

    private static void onLivingDeath(LivingDeathEvent event) {
        ServerEventHandler.onLivingDeath(event.getEntity(), event.getSource());
    }

    private static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        ServerEventHandler.onRightClickBlock(event.getEntity(), event.getHand(), event.getPos(), event.getFace());
    }

    private static void onLeftClickBlock(PlayerInteractEvent.LeftClickBlock event) {
        ServerEventHandler.onLeftClickBlock(event.getEntity(), event.getHand(), event.getPos(), event.getFace());
    }

    private static void onInteractEntity(PlayerInteractEvent.EntityInteract event) {
        ServerEventHandler.onInteractEntity(event.getEntity(), event.getTarget(), event.getHand());
    }

    private static void onRightClickItem(PlayerInteractEvent.RightClickItem event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            ServerEventHandler.onRightClickItem(sp, event.getHand());
        }
    }

    private static void onItemCrafted(PlayerEvent.ItemCraftedEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            ServerEventHandler.onCraftItem(sp, event.getCrafting());
        }
    }

    private static void onItemPickup(ItemEntityPickupEvent.Post event) {
        if (event.getPlayer() instanceof ServerPlayer sp) {
            ServerEventHandler.onPickupItem(sp, event.getOriginalStack());
        }
    }

    private static void onItemToss(ItemTossEvent event) {
        if (event.getPlayer() instanceof ServerPlayer sp) {
            ServerEventHandler.onDropItem(sp, event.getEntity().getItem());
        }
    }

    private static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            ServerEventHandler.onChangeDimension(sp, event.getFrom(), event.getTo());
        }
    }

    private static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        ServerEventHandler.onEntityAdded(event.getEntity());
    }

    private static void onLevelSave(LevelEvent.Save event) {
        ServerEventHandler.onLevelSave();
    }

    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            ServerEventHandler.onLevelUnload(level);
        }
    }
}
