package jeresources.fabric;

import jeresources.sync.ServerSnapshots;
import jeresources.sync.SyncPayload;
import jeresources.sync.SyncSnapshot;
import com.mojang.authlib.GameProfile;
import jeresources.util.LogHelper;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;

/**
 * Runs on both sides, and is the only part of JER a dedicated server uses: it sends JER clients the server's loot
 * tables and villager trades while they log in. Nothing here may touch client or JEI classes.
 */
public class JEResourcesServer implements ModInitializer {
    @Override
    public void onInitialize() {
        // Fabric splits a payload this large into parts and joins them again on the client
        PayloadTypeRegistry.clientboundConfiguration().registerLarge(SyncPayload.TYPE, SyncPayload.CODEC, SyncPayload.MAX_PAYLOAD_BYTES);

        ServerConfigurationConnectionEvents.CONFIGURE.register((handler, server) -> {
            // the singleplayer client reads the integrated server directly; only remote players need the bundle
            if (isSingleplayerOwner(handler, server) || !ServerConfigurationNetworking.canSend(handler, SyncPayload.TYPE)) return;
            ServerSnapshots.Bundle bundle = ServerSnapshots.get(server);
            if (bundle != null) {
                ServerConfigurationNetworking.send(handler, new SyncPayload(SyncSnapshot.PROTOCOL, bundle.generation(), bundle.data()));
            }
        });

        // build ahead of the first login on a dedicated server, and again after /reload
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (server.isDedicatedServer()) ServerSnapshots.get(server);
        });
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resourceManager, success) -> {
            if (success && server.isDedicatedServer()) ServerSnapshots.get(server);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> ServerSnapshots.clear());
        LogHelper.debug("Registered the JER sync payload");
    }

    /** The player whose game hosts this integrated server. Players joining over LAN still get the bundle. */
    private static boolean isSingleplayerOwner(ServerConfigurationPacketListenerImpl handler, MinecraftServer server) {
        GameProfile owner = server.getSingleplayerProfile();
        return !server.isDedicatedServer() && owner != null && owner.id().equals(handler.getOwner().id());
    }
}
