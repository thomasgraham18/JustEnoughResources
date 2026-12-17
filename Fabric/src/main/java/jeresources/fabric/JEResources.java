package jeresources.fabric;

import jeresources.fabric.config.ConfigFileHandler;
import jeresources.proxy.CommonProxy;
import jeresources.registry.MobRegistry;
import jeresources.registry.VillagerRegistry;
import jeresources.util.LogHelper;
import net.fabricmc.api.ClientModInitializer;
import jeresources.sync.ClientSnapshot;
import jeresources.sync.SyncPayload;
import jeresources.util.LootTableHelper;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

public class JEResources implements ClientModInitializer {
    public static CommonProxy PROXY = new CommonProxy();
    @Override
    public void onInitializeClient() {
        LogHelper.info("Loaded");
        ConfigFileHandler.readFromConfig();

        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((mc, clientLevel) -> {
            MobRegistry.getInstance().clearEntities();
            VillagerRegistry.getInstance().clearEntities();
        } );

        // The bundle is read here, on the thread Fabric hands it to, before the login finishes. JEI starts only
        // after the recipes arrive in the play phase, so the bundle is always ready before JER reads it.
        ClientConfigurationNetworking.registerGlobalReceiver(SyncPayload.TYPE, (payload, context) -> ClientSnapshot.receive(payload));
        // nothing from one server may carry over to the next
        ClientConfigurationConnectionEvents.DISCONNECT.register((listener, mc) -> forgetServer());
        ClientPlayConnectionEvents.DISCONNECT.register((listener, mc) -> forgetServer());
    }

    private static void forgetServer() {
        ClientSnapshot.clear();
        LootTableHelper.clearCache();
    }
}
