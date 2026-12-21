package com.immersivecinematics.immersive_cinematics;

import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import org.apache.logging.log4j.Logger;

@Mod(
        modid = ModMetadata.MOD_ID,
        name = ModMetadata.MOD_NAME,
        version = ModMetadata.VERSION,
        acceptedMinecraftVersions = "[1.12,1.13)"
)
public class ImmersiveCinematics {

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        Logger log = event.getModLog();
        log.info("{} {} loaded on Minecraft 1.12.2 (skeleton entry)", ModMetadata.MOD_NAME, ModMetadata.VERSION);
    }
}
