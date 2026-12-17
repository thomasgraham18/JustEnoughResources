package jeresources.sync;

import jeresources.reference.Reference;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Carries one gzipped {@link SyncSnapshot} from the server to a client during login configuration.
 * Large bundles are split into parts and joined again by Fabric's large-payload support.
 * The protocol version comes first so a client can reject a bundle it doesn't understand without unpacking it.
 */
public record SyncPayload(int protocol, long generation, byte[] data) implements CustomPacketPayload {
    public static final Type<SyncPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(Reference.ID, "sync"));
    /** Largest payload accepted, including Fabric's split parts once joined: the gzipped bundle plus a small header. */
    public static final int MAX_PAYLOAD_BYTES = SyncSnapshot.MAX_COMPRESSED_BYTES + 64;

    public static final StreamCodec<FriendlyByteBuf, SyncPayload> CODEC = StreamCodec.of(
        (buf, payload) -> {
            buf.writeVarInt(payload.protocol);
            buf.writeLong(payload.generation);
            buf.writeByteArray(payload.data);
        },
        buf -> {
            int protocol = buf.readVarInt();
            long generation = buf.readLong();
            // a different protocol may lay out the rest differently: keep its bytes unread rather than guess
            byte[] data = protocol == SyncSnapshot.PROTOCOL ? buf.readByteArray(SyncSnapshot.MAX_COMPRESSED_BYTES) : new byte[0];
            buf.skipBytes(buf.readableBytes());
            return new SyncPayload(protocol, generation, data);
        });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
