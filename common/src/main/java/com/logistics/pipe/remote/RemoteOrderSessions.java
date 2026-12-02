package com.logistics.pipe.remote;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

import net.minecraft.server.MinecraftServer;
import org.jetbrains.annotations.Nullable;

/**
 * Which network order ids were issued by the server that is running now.
 *
 * <h2>Why a session is needed at all</h2>
 * {@code NetworkController}'s order table lives only in memory. An order id written into a gateway's
 * save file therefore means one of two very different things:
 *
 * <ul>
 *   <li><b>Same server, chunk reloaded</b> — the order is still in the table, still being worked on.
 *       Dropping or re-issuing it would duplicate or strand the goods.</li>
 *   <li><b>Server restarted</b> — the id refers to nothing. The delivery may be half done; nobody can
 *       say. Re-ordering would duplicate it, and forgetting it would strand it.</li>
 * </ul>
 *
 * <p>Distinguishing them needs an identity for "the running server". {@link MinecraftServer} is that
 * identity: a chunk reload keeps the same instance, a restart (or leaving and re-entering a world in
 * a single player game, where the JVM survives) produces a new one. Ids are remembered per instance
 * and forgotten the moment a different one appears.
 *
 * <p>This is deliberately not persisted anywhere. A set that survived a restart would defeat the
 * whole point.
 */
public final class RemoteOrderSessions {

    /**
     * How many ids one session may remember.
     *
     * <p>Only ids whose order is still open need remembering, and those are forgotten as soon as the
     * order closes, so this is a backstop against a leak rather than a working limit. Insertion order
     * is kept so the oldest can go first if it is ever reached.
     */
    private static final int MAX_REMEMBERED = 4096;

    private static Object current;
    private static final Set<UUID> issued = new LinkedHashSet<>();

    private RemoteOrderSessions() {}

    /** Start (or keep) the session, forgetting a previous one's ids. */
    private static void use(@Nullable Object session) {
        if (session == current) return;
        current = session;
        issued.clear();
    }

    /** Remember an order id this server issued, so a later reload can recognise it. */
    public static void remember(@Nullable MinecraftServer server, @Nullable UUID orderId) {
        remember((Object) server, orderId);
    }

    /**
     * Session-identity form, so the rule can be tested without a running server.
     *
     * <p>Identity is reference equality: the same server object means the same session.
     */
    public static void remember(@Nullable Object session, @Nullable UUID orderId) {
        if (orderId == null) return;
        use(session);
        if (!issued.add(orderId)) return;
        if (issued.size() > MAX_REMEMBERED) {
            // Drop the oldest: it belongs to the order that has been open longest, which is the one a
            // player is most likely to have already resolved.
            var oldest = issued.iterator();
            if (oldest.hasNext()) {
                oldest.next();
                oldest.remove();
            }
        }
    }

    /**
     * Stop remembering {@code orderId}; its order is finished and can never be asked about again.
     *
     * <p>Without this the set grows for the life of the server, one entry per order ever placed.
     */
    public static void forget(@Nullable MinecraftServer server, @Nullable UUID orderId) {
        forget((Object) server, orderId);
    }

    /** Session-identity form of {@link #forget(MinecraftServer, UUID)}. */
    public static void forget(@Nullable Object session, @Nullable UUID orderId) {
        if (orderId == null) return;
        use(session);
        issued.remove(orderId);
    }

    /**
     * Whether {@code orderId} was issued by the server that is running now.
     *
     * <p>A {@code null} id is never current: there is nothing to still be working on.
     */
    public static boolean isFromThisSession(@Nullable MinecraftServer server, @Nullable UUID orderId) {
        return isFromThisSession((Object) server, orderId);
    }

    /** Session-identity form of {@link #isFromThisSession(MinecraftServer, UUID)}. */
    public static boolean isFromThisSession(@Nullable Object session, @Nullable UUID orderId) {
        if (orderId == null) return false;
        use(session);
        return issued.contains(orderId);
    }

    /** How many ids this session remembers, for diagnostics. */
    public static int rememberedCount(@Nullable MinecraftServer server) {
        return rememberedCount((Object) server);
    }

    /** Session-identity form of {@link #rememberedCount(MinecraftServer)}. */
    public static int rememberedCount(@Nullable Object session) {
        use(session);
        return issued.size();
    }

    /** Forget everything; only for tests that must start from a clean slate. */
    static void resetForTests() {
        current = null;
        issued.clear();
    }

    /** Whether the given server is the one whose ids are being tracked. */
    public static boolean isTracking(@Nullable MinecraftServer server) {
        use(server);
        return server != null && server == current;
    }
}
