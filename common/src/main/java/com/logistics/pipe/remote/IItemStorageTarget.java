package com.logistics.pipe.remote;

import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jetbrains.annotations.Nullable;

/**
 * The partner end of a link, reached by dimension + position, as somewhere to insert items.
 *
 * <p>Resolution is re-done on every use and never cached. A gateway can be unloaded, broken or
 * replaced between ticks, and a cached reference would keep handing items to a block entity that is
 * no longer in the world — which loses them, because the insert would "succeed" against a detached
 * object.
 *
 * <p>No loader API is involved: {@code ServerLevel#getServer()} and
 * {@code MinecraftServer#getAllLevels()} are vanilla, so this stays in common.
 */
public final class IItemStorageTarget {

    private final GatewayPos where;

    private IItemStorageTarget(GatewayPos where) {
        this.where = where;
    }

    /**
     * Resolve the gateway at {@code where}, or {@code null} when its dimension is unknown, its chunk
     * is not loaded, or nothing is there.
     *
     * <p>A null result is normal and means "not reachable right now"; callers hold their items.
     */
    @Nullable
    public static IItemStorageTarget resolve(@Nullable MinecraftServer server, GatewayPos where) {
        ServerLevel level = levelOn(server, where);
        if (level == null || !level.hasChunkAt(where.pos())) return null;
        if (!(level.getBlockEntity(where.pos()) instanceof AbstractGatewayBlockEntity)) return null;
        return new IItemStorageTarget(where);
    }

    /**
     * Insert as much of {@code stack} as the partner will take right now.
     *
     * <p>Partial acceptance is expected: the caller keeps whatever was not taken. An unloaded or
     * removed partner returns 0 rather than throwing, because that is an everyday condition.
     */
    public long insert(MinecraftServer server, ItemStack stack) {
        ServerLevel level = levelOn(server, where);
        if (level == null || !level.hasChunkAt(where.pos())) return 0;

        BlockEntity be = level.getBlockEntity(where.pos());
        if (!(be instanceof AbstractGatewayBlockEntity gateway)) return 0;

        // Delivery goes through the partner's INBOUND entry point, never its public storage.
        // An edge's public insert queues for the hub, so using it here would send a delivery
        // straight back where it came from; the inbound path puts it in the received slots instead.
        return gateway.acceptInboundFromPartner(stack);
    }

    public GatewayPos where() {
        return where;
    }

    /**
     * The hub block entity at {@code where}, or {@code null} when it is not loaded or not a hub.
     *
     * <p>Used by the edge to hand items straight to its partner on the same thread: there is no
     * network hop, so resolving the object and calling it in one go is the whole protocol.
     */
    @Nullable
    public static com.logistics.pipe.remote.entity.HubGatewayBlockEntity hubAt(
            MinecraftServer server, GatewayPos where) {
        ServerLevel level = levelOn(server, where);
        if (level == null || !level.hasChunkAt(where.pos())) return null;
        return level.getBlockEntity(where.pos())
                instanceof com.logistics.pipe.remote.entity.HubGatewayBlockEntity hub ? hub : null;
    }

    /** The level named by {@code where}, matched on dimension key, or {@code null} when not loaded. */
    @Nullable
    public static ServerLevel levelOn(@Nullable MinecraftServer server, GatewayPos where) {
        if (server == null) return null;
        for (ServerLevel level : server.getAllLevels()) {
            if (level.dimension().location().equals(where.dimension())) return level;
        }
        return null;
    }
}
