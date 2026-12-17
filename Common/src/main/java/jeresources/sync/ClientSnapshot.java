package jeresources.sync;

import jeresources.util.LogHelper;

import java.util.concurrent.atomic.AtomicReference;

/**
 * The bundle the current server sent, if any. Once accepted it is authoritative for this connection, even if it is
 * empty or some entries later fail to decode: JER never fills gaps from the jars. It is cleared on disconnect.
 * <p>
 * Only complete, validated bundles are ever published, in one atomic step, so readers never see a partial one.
 */
public final class ClientSnapshot {
    private static final AtomicReference<SyncSnapshot> ACCEPTED = new AtomicReference<>();

    private ClientSnapshot() {}

    /** The accepted bundle for this connection, or null if the server sent none (no JER on the server, or it was invalid). */
    public static SyncSnapshot get() {
        return ACCEPTED.get();
    }

    /** Handles a received payload. An invalid or older bundle never replaces the accepted one. */
    public static void receive(SyncPayload payload) {
        if (payload.protocol() != SyncSnapshot.PROTOCOL) {
            LogHelper.warn("Ignoring JER sync bundle with protocol {} (this JER understands {}); update JER on the client or server to match",
                payload.protocol(), SyncSnapshot.PROTOCOL);
            return;
        }
        SyncSnapshot snapshot;
        long start = System.nanoTime();
        try {
            snapshot = SyncSnapshot.fromBytes(payload.generation(), payload.data());
        } catch (SyncSnapshot.InvalidSnapshotException e) {
            LogHelper.warn("Ignoring invalid JER sync bundle {}: {}", payload.generation(), e.getMessage());
            return;
        }
        SyncSnapshot result = ACCEPTED.accumulateAndGet(snapshot,
            (current, next) -> current != null && current.generation() >= next.generation() ? current : next);
        if (result == snapshot) {
            LogHelper.info("Received JER sync bundle {}: {} loot tables, {} villager trades, {} trade sets, {} placed features, {} biomes ({} KiB, read in {} ms)",
                snapshot.generation(), snapshot.lootTables().size(), snapshot.villagerTrades().size(), snapshot.tradeSets().size(),
                snapshot.worldGen().placedFeatures().size(), snapshot.worldGen().biomes().size(),
                payload.data().length / 1024, (System.nanoTime() - start) / 1000000);
        } else {
            LogHelper.info("Ignoring JER sync bundle {}: bundle {} is newer", snapshot.generation(), result.generation());
        }
    }

    /** Forgets everything about the server, on disconnect. */
    public static void clear() {
        ACCEPTED.set(null);
    }
}
