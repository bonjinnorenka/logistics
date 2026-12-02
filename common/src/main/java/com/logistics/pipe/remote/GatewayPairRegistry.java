package com.logistics.pipe.remote;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/**
 * Server-wide directory of gateway endpoints, keyed by pair id.
 *
 * <p>The rule this exists to enforce: <b>each pair id names at most one hub and at most one edge</b>.
 * A pair that would end up with two hubs (or two edges) is left unlinked rather than choosing a
 * winner, because "which one did the player mean" has no safe answer and a guess silently moves
 * items to the wrong place.
 *
 * <p>Endpoints register themselves while their chunk is loaded and unregister on removal or unload;
 * this directory is therefore a live index, not persisted state. A gateway re-registers from its own
 * NBT on load, the same lazy-reconstruction model {@code NetworkRegistry} uses.
 *
 * <p>Pure bookkeeping over {@link GatewayPos}/{@link BlockPos} — no world access, so it is
 * unit-testable directly.
 */
public final class GatewayPairRegistry {

    /** One registered gateway block. */
    public record Endpoint(GatewayRole role, GatewayPos where, String pairId) {
        public Endpoint {
            Objects.requireNonNull(role, "role must not be null");
            Objects.requireNonNull(where, "where must not be null");
            pairId = pairId == null ? "" : pairId;
        }
    }

    private static final GatewayPairRegistry INSTANCE = new GatewayPairRegistry();

    public static GatewayPairRegistry get() {
        return INSTANCE;
    }

    // pairId -> role -> endpoint. One slot per role is what makes a duplicate detectable.
    private final Map<String, Map<GatewayRole, Endpoint>> byPair = new HashMap<>();
    // endpoint -> its pair id, so unregistering does not need the pair id to still be correct.
    private final Map<GatewayPos, String> pairOf = new HashMap<>();

    private GatewayPairRegistry() {}

    /**
     * Register a gateway endpoint.
     *
     * @return {@code true} when the endpoint is now the live holder of its role in the pair;
     *         {@code false} when it was rejected because that role is already taken by another
     *         gateway (the newcomer is not recorded at all, so the incumbent keeps working)
     */
    public boolean register(Endpoint endpoint) {
        if (endpoint.pairId().isEmpty()) return false;

        String previousPair = pairOf.get(endpoint.where());
        if (previousPair != null && !previousPair.equals(endpoint.pairId())) {
            // The block moved to another pair; drop the stale slot first, or it would block its own
            // role in the new pair and leave the old pair holding a ghost.
            removeEndpoint(endpoint.where());
        }

        Map<GatewayRole, Endpoint> slots = byPair.computeIfAbsent(endpoint.pairId(), k -> new HashMap<>());
        Endpoint incumbent = slots.get(endpoint.role());
        if (incumbent != null && !incumbent.where().equals(endpoint.where())) {
            return false;
        }

        slots.put(endpoint.role(), endpoint);
        pairOf.put(endpoint.where(), endpoint.pairId());
        return true;
    }

    /**
     * The gateway currently holding {@code role} in {@code pairId}, or {@code null}.
     *
     * <p>Used to refuse a duplicate <em>before</em> the change is applied, so the player is told the
     * id is taken instead of seeing "waiting" on a pair that can never complete.
     */
    @Nullable
    public Endpoint holder(String pairId, GatewayRole role) {
        Map<GatewayRole, Endpoint> slots = byPair.get(pairId);
        return slots == null ? null : slots.get(role);
    }

    /** Remove whatever endpoint sits at {@code where}, if any. Safe to call for unknown positions. */
    public void remove(GatewayPos where) {
        removeEndpoint(where);
    }

    private void removeEndpoint(GatewayPos where) {
        String pairId = pairOf.remove(where);
        if (pairId == null) return;

        Map<GatewayRole, Endpoint> slots = byPair.get(pairId);
        if (slots != null) {
            slots.entrySet().removeIf(e -> e.getValue().where().equals(where));
            if (slots.isEmpty()) byPair.remove(pairId);
        }
    }

    /**
     * The counterpart of {@code here}, or {@code null} when the pair is incomplete.
     *
     * <p>A complete pair is a hub and an edge with the same id; anything else (no id, only one end,
     * or a duplicate that was rejected) resolves to nothing and the caller must stop transferring.
     *
     * <p>Ends in one <em>dimension</em> are allowed here: a branch base in the same world as the
     * central base is a normal setup. What must not happen is both ends sitting on one live logistics
     * network, which is a property of the pipes rather than of the coordinates, so it is judged by
     * {@link GatewayNetworkResolver} on every transfer attempt instead of being refused at pairing.
     */
    @Nullable
    public Endpoint counterpartOf(GatewayPos here, GatewayRole myRole) {
        String pairId = pairOf.get(here);
        if (pairId == null) return null;

        Map<GatewayRole, Endpoint> slots = byPair.get(pairId);
        if (slots == null) return null;

        Endpoint otherEnd = slots.get(myRole.other());
        Endpoint thisEnd = slots.get(myRole);
        if (otherEnd == null || thisEnd == null) return null;
        if (!thisEnd.where().equals(here)) return null;
        return otherEnd;
    }

    /** All pair ids with at least one registered endpoint, for status reporting. */
    public java.util.Set<String> pairIds() {
        return Collections.unmodifiableSet(new java.util.HashSet<>(byPair.keySet()));
    }

    /** Both endpoints of a pair id, or an empty list when either side is missing. */
    public List<Endpoint> endpointsOf(String pairId) {
        Map<GatewayRole, Endpoint> slots = byPair.get(pairId);
        if (slots == null) return List.of();
        return Collections.unmodifiableList(new ArrayList<>(new LinkedHashMap<>(slots).values()));
    }

    @Nullable
    public Endpoint endpoint(GatewayPos where) {
        String pairId = pairOf.get(where);
        if (pairId == null) return null;
        Map<GatewayRole, Endpoint> slots = byPair.get(pairId);
        if (slots == null) return null;
        for (Endpoint candidate : slots.values()) {
            if (candidate.where().equals(where)) return candidate;
        }
        return null;
    }

    public boolean isLinked(GatewayPos where, GatewayRole role) {
        return counterpartOf(where, role) != null;
    }

    /** Factory turning a live block entity position into a registry key. */
    public static GatewayPos posOf(Level level, BlockPos pos) {
        return GatewayPos.of(level.dimension(), pos);
    }

    /**
     * Forget everything. Called when the server stops, so a stale directory cannot outlive the world
     * it described and be read by the next one loaded in the same JVM.
     */
    public void clear() {
        byPair.clear();
        pairOf.clear();
    }

    public int size() {
        return pairOf.size();
    }
}
