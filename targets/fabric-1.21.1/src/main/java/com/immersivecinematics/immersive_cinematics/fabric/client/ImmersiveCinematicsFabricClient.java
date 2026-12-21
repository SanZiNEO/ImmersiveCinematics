package com.immersivecinematics.immersive_cinematics.fabric.client;

import com.immersivecinematics.immersive_cinematics.fabric.FabricNetwork;
import net.fabricmc.api.ClientModInitializer;

public final class ImmersiveCinematicsFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        FabricNetwork.registerClientReceivers();
        FabricClientEvents.register();
    }
}
