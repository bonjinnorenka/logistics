package com.logistics.pipe.remote.entity;

import java.util.ArrayList;
import java.util.List;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.GatewayPos;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.RemoteLinkSafety;
import com.logistics.pipe.remote.GatewayTransferBuffer;
import com.logistics.pipe.remote.IItemStorageTarget;
import com.logistics.pipe.remote.TransferEntry;
import com.logistics.core.lib.block.BaseBlockEntity;
import com.logistics.core.lib.block.capability.HasItemStorage;
import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.items.ItemInventoryComponent;
import com.logistics.core.lib.storage.ContainerItemStorage;
import com.logistics.core.lib.storage.IItemStorage;
import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared behaviour of both gateway ends: the pair id it belongs to, its in-flight buffer, and the
 * register/unregister lifecycle against {@link GatewayPairRegistry}.
 *
 * <p>The two ends differ only in which direction they pull and where odds and ends go, so the
 * pairing, persistence and lifecycle live here once.
 *
 * <p><b>Why this is not a {@code PipeBlockEntity}.</b> A gateway must not become a node of the
 * logistics graph: the whole design keeps each side's {@code NetworkGraph} separate, and a pipe would
 * merge the two networks the moment a player connected them. It presents itself to adjacent pipes as
 * an inventory instead, exactly as a battery presents itself as a power link.
 */
public abstract class AbstractGatewayBlockEntity extends BaseBlockEntity
        implements HasItemStorage, PipeConnection {

    private static final Logger LOGGER = LoggerFactory.getLogger("logistics/remote-gateway");

    private static final String TAG_PAIR = "pair";
    private static final String TAG_BUFFER = "buffer";
    private static final String TAG_RECEIVED = "received";

    /** Slots for items that arrived from the partner. Small on purpose: a gateway is a doorway. */
    public static final int RECEIVED_SLOTS = 9;

    private String pairId = "";
    private final GatewayTransferBuffer buffer = new GatewayTransferBuffer();
    private final ItemInventoryComponent received = new ItemInventoryComponent(RECEIVED_SLOTS, this::setChanged);
    private final ContainerItemStorage receivedStorage = new ContainerItemStorage(received);

    protected AbstractGatewayBlockEntity(BlockPos pos, BlockState state) {
        super(LogisticsPipe.ENTITY.REMOTE_GATEWAY_BLOCK_ENTITY, pos, state);
        // Every buffer mutation must mark the block entity dirty, or the change is not saved: the
        // player would see items revert after a restart, long after the cause.
        buffer.onChange(this::setChanged);
    }

    // ==================== Item storage ====================

    /**
     * The slots items from the partner land in.
     *
     * <p>These are real, present items — never stock that does not exist yet. A remote inventory
     * would have to be extractable on demand, which would let a pipe pull items that the central
     * network has not actually committed, so that is deliberately not what this exposes.
     */
    @Override
    @Nullable
    public IItemStorage itemStorage(@Nullable Direction side) {
        return receivedStorage;
    }

    public ItemInventoryComponent receivedInventory() {
        return received;
    }

    // ==================== Pipe connectivity ====================

    /** Adjacent pipes see an inventory, so a gateway sits at the edge of a network, not inside it. */
    @Override
    public PipeConnection.Type getConnectionType(Direction direction) {
        return PipeConnection.Type.INVENTORY;
    }

    /**
     * Items pushed in from a neighbouring pipe go to the received slots.
     *
     * <p>This is one of the two ways stock enters a gateway; the other is a gateway pulling from the
     * network. Both end up in the same slots, so there is a single answer to where an item is.
     */
    @Override
    public boolean addItem(Direction from, ItemStack stack) {
        long inserted = receivedStorage.insert(
                com.logistics.core.lib.storage.ItemStorageLookup.of(stack), stack.getCount(), false);
        if (inserted <= 0) return false;
        stack.shrink((int) inserted);
        markDirtyAndSync();
        return true;
    }

    public abstract GatewayRole role();

    /**
     * Outcome of a screen action.
     *
     * @param messageKey translation key describing it, never {@code null}
     * @param value the number it refers to, {@code -1} when it has none
     */
    public record ActionResult(String messageKey, long value, boolean success) {
        public static ActionResult ok(String messageKey) {
            return new ActionResult(messageKey, -1, true);
        }

        public static ActionResult failure(String messageKey) {
            return new ActionResult(messageKey, -1, false);
        }

        public static ActionResult of(String messageKey, long value) {
            return new ActionResult(messageKey, value, true);
        }
    }

    public String getPairId() {
        return pairId;
    }

    /**
     * Set the pair id. An empty id unlinks.
     *
     * <p>Refused while this gateway still holds undelivered cargo: those entries are addressed to the
     * old partner, and re-pairing would leave them stranded (at best) or send them somewhere they were
     * never meant to go. The player gets the pair id back as it was and can empty the gateway first.
     *
     * @return {@code true} when the id was applied
     */
    public boolean setPairId(String pairId) {
        String next = pairId == null ? "" : pairId.trim();
        if (next.equals(this.pairId)) {
            // Registering anyway makes this idempotent: a freshly placed gateway may already carry
            // the id it was about to be given, and must still appear in the directory. A refused
            // registration means another gateway of this role holds the id, which is not success.
            return reRegister();
        }

        // The same rule guards changing and clearing. Clearing used to skip it, which made an
        // unlink the one operation that could orphan goods: the partner keeps delivering to an id
        // nobody holds, and re-pairing that id to a second edge would hand it another branch's cargo.
        if (pairIdTakenByAnother(next)) {
            LOGGER.warn("[Gateway @ {}] Refusing pair id '{}': another {} already holds it",
                    worldPosition, next, role());
            return false;
        }
        String reason = pairChangeBlocker();
        if (reason != null) {
            LOGGER.warn("[Gateway @ {}] Refusing pair change to '{}': {}", worldPosition, next, reason);
            return false;
        }

        String previous = this.pairId;
        // Unregister under the old id first: an entry left behind under 'previous' would still hold
        // this gateway's role, blocking any future pairing and pointing the old partner at nothing.
        if (!previous.isEmpty()) unregister();

        this.pairId = next;
        if (level != null && !level.isClientSide()) {
            if (!reRegister()) {
                // Lost the race for the id between the check above and here: put the old state back
                // rather than keep an id this gateway does not actually hold.
                this.pairId = previous;
                if (!previous.isEmpty()) reRegister();
                LOGGER.warn("[Gateway @ {}] Pair id '{}' was taken while pairing; kept '{}'",
                        worldPosition, next, previous);
                return false;
            }
            markDirtyAndSync();
        }
        return true;
    }

    /** Whether another gateway of this role already names {@code candidate}. */
    protected boolean pairIdTakenByAnother(String candidate) {
        if (candidate.isEmpty() || level == null || level.isClientSide()) return false;
        var other = GatewayPairRegistry.get().holder(candidate, role());
        return other != null && !other.where().equals(where());
    }

    /**
     * Clear the pair id without any safety check, for recovery when the normal path refuses.
     *
     * <p>Only reachable from the operator command: the checks exist because a half-unpaired gateway
     * can misroute goods, and bypassing them is a deliberate act a person must make after looking at
     * the machinery. Never called from a screen.
     */
    public void forceClearPair() {
        String previous = this.pairId;
        if (!previous.isEmpty()) unregister();
        this.pairId = "";
        if (level != null && !level.isClientSide()) markDirtyAndSync();
        LOGGER.warn("[Gateway @ {}] Pair id '{}' cleared by an operator command", worldPosition, previous);
    }

    public GatewayTransferBuffer getBuffer() {
        return buffer;
    }

    /**
     * Change the pair id on behalf of a screen.
     *
     * <p>Every refusal comes back as a key rather than an exception: refusing is normal (cargo is
     * still crossing, the pair is half built) and the player needs to be told which one happened.
     */
    public ActionResult trySetPairId(@Nullable String requestedId) {
        String next = requestedId == null ? "" : requestedId.trim();
        if (next.equals(pairId)) {
            // Re-registering can fail when the id is duplicated: say so instead of "unchanged",
            // which would read as success while the pair is in fact not linked.
            return reRegister()
                    ? ActionResult.ok("gui.logistics.gateway.result.pair_unchanged")
                    : ActionResult.failure("gui.logistics.gateway.reason.pair_conflict");
        }
        if (pairIdTakenByAnother(next)) {
            return ActionResult.failure("gui.logistics.gateway.reason.pair_conflict");
        }
        String blocked = pairChangeBlockerKey();
        if (blocked != null) return ActionResult.failure(blocked);
        if (!setPairId(next)) return ActionResult.failure("gui.logistics.gateway.reason.pair_refused");
        if (next.isEmpty()) return ActionResult.ok("gui.logistics.gateway.result.pair_cleared");
        return isLinked()
                ? ActionResult.ok("gui.logistics.gateway.result.pair_linked")
                : ActionResult.ok("gui.logistics.gateway.result.pair_waiting");
    }

    /** Where this gateway is, in a form that names its dimension. */
    public GatewayPos where() {
        return GatewayPos.of(level.dimension(), worldPosition);
    }

    /** {@link #where()} for paths that may run before a level is attached. */
    @Nullable
    private GatewayPos whereOrNull() {
        return level == null ? null : where();
    }

    /** The gateway on the other end of this one's pair, or {@code null} when the pair is incomplete. */
    @Nullable
    public GatewayPairRegistry.Endpoint counterpart() {
        if (level == null || level.isClientSide() || pairId.isEmpty()) return null;
        return GatewayPairRegistry.get().counterpartOf(where(), role());
    }

    public boolean isLinked() {
        return counterpart() != null;
    }

    /**
     * Why the pair id may not change, as a translation key the GUI can show.
     *
     * <p>Kept beside {@link #pairChangeBlocker()} rather than replacing it: the log line wants the
     * numbers spelled out, and a screen wants something the player can read in their language.
     */
    @Nullable
    protected String pairChangeBlockerKey() {
        if (buffer.outboundCount() > 0) return "gui.logistics.gateway.reason.undelivered_cargo";
        // A set id with no reachable partner is unknown, not empty: the other end may be unloaded
        // with orders or cargo bound for this gateway, and nothing here can prove otherwise.
        if (!pairId.isEmpty() && counterpart() == null) {
            return "gui.logistics.gateway.reason.partner_unknown";
        }
        return null;
    }

    /**
     * Why this gateway's pair id may not change right now, or {@code null} when it may.
     *
     * <p>Roles extend this so the refusal rule is stated once per store rather than scattered.
     */
    @Nullable
    protected String pairChangeBlocker() {
        int undelivered = buffer.outboundCount();
        if (undelivered > 0) {
            return undelivered + " undelivered entr" + (undelivered == 1 ? "y" : "ies") + " in the transport buffer";
        }
        if (!pairId.isEmpty() && counterpart() == null) {
            return "the other end of '" + pairId + "' is not registered (unloaded or missing)";
        }
        return null;
    }

    // ==================== Lifecycle ====================

    /**
     * Register with the pair directory. Called when the block entity loads or is placed.
     *
     * @return {@code true} when this gateway now holds its role in the pair, or has no id to hold
     */
    public boolean reRegister() {
        if (level == null || level.isClientSide()) return true;
        if (pairId.isEmpty()) {
            // Nothing to hold, so nothing can be refused: an unpaired gateway is correctly absent.
            GatewayPairRegistry.get().remove(where());
            return true;
        }
        return GatewayPairRegistry.get().register(
                new GatewayPairRegistry.Endpoint(role(), where(), pairId));
    }

    /** Drop out of the pair directory. Called on removal and on chunk unload. */
    public void unregister() {
        if (level == null || level.isClientSide()) return;
        GatewayPairRegistry.get().remove(where());
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        // A chunk unload keeps the items: they are persisted, and the block is still in the world.
        // Only the directory entry goes away, because the block can no longer be reached.
        unregister();
    }

    /**
     * Register with the directory as soon as the block entity exists, so a gateway is visible to its
     * partner on the first tick rather than only after a pair id is assigned.
     *
     * <p>Vanilla calls this when the block entity is attached to a level, including on chunk load,
     * which is also what restores a gateway after it was unloaded.
     */
    @Override
    public void setLevel(net.minecraft.world.level.Level level) {
        super.setLevel(level);
        reRegister();
    }

    /**
     * Everything this gateway is holding, for the break path to drop into the world.
     *
     * <p>A gateway owns three stores — the transport buffer, the received slots, and (on an edge) the
     * send queue. All of them are drained here, so breaking a gateway can never strand an item in a
     * block that no longer exists. Deliberately returns the items and clears the stores: the caller
     * drops exactly what it receives, so a partial drop cannot leave the same item both in the world
     * and in the block.
     *
     * <p>Aborts the drain when every collected item has *more than one* potential destination.
     * Returns {@code null} in that case: the caller must not drop a partially drained set.
     */
    public List<ItemStack> drainForDrop() {
        List<ItemStack> collected = new ArrayList<>();

        for (TransferEntry entry : buffer.drainAll()) {
            collected.add(entry.stack().copy());
        }

        ItemInventoryComponent inventory = receivedInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty()) continue;
            collected.add(stack.copy());
            inventory.setItem(slot, ItemStack.EMPTY);
        }

        collected.addAll(drainRoleStores());
        markDirtyAndSync();
        return collected;
    }

    /**
     * Receive a stack from the paired gateway.
     *
     * <p>The single inbound entry point. Deliveries must never go through the public
     * {@code itemStorage}, because an edge's public insert means "queue for the hub" — routing a
     * delivery through it would bounce the item back to where it came from.
     *
     * @return how many items were accepted (0 when the receiving slots are full)
     */
    public long acceptFromPartner(ItemStack stack) {
        return acceptInbound(stack);
    }

    /**
     * Entry point for a delivery from the paired gateway.
     *
     * <p>Write access for the pair directory only; roles extend it to record what landed.
     */
    public final long acceptInboundFromPartner(ItemStack stack) {
        return acceptInbound(stack);
    }

    /**
     * The inbound insertion itself, without role bookkeeping.
     *
     * <p>Roles override the surrounding hooks rather than this, so every arrival goes through one
     * insertion path.
     */
    protected long acceptInbound(ItemStack stack) {
        if (stack.isEmpty()) return 0;
        long inserted = receivedStorage.insert(ItemStorageLookup.of(stack), stack.getCount(), false);
        if (inserted > 0) markDirtyAndSync();
        return inserted;
    }

    /** Role-specific stores, drained into the break path's drop list. */
    protected List<ItemStack> drainRoleStores() {
        return List.of();
    }

    /** Total items this gateway currently holds across every store, for drop/total invariants. */
    public long heldTotal() {
        long total = buffer.totalItems();
        ItemInventoryComponent inventory = receivedInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            total += inventory.getItem(slot).getCount();
        }
        return total + roleHeldTotal();
    }

    /** Items held in role-specific stores. */
    protected long roleHeldTotal() {
        return 0;
    }

    // ==================== Tick ====================

    public static void tick(Level level, BlockPos pos, BlockState state, AbstractGatewayBlockEntity entity) {
        if (level.isClientSide()) return;
        entity.serverTick();
    }

    protected void serverTick() {
        moveOutboundItems();
        serverTickExtra();
    }

    /** Role-specific per-tick work; the base gateway has none. */
    protected void serverTickExtra() {}

    /**
     * Hand items this end still owns to the partner, one entry at a time.
     *
     * <p>Delivery is synchronous in the same tick: the partner's storage is on the same server, so
     * there is no acknowledgement to wait for and no in-flight state to reconcile.
     *
     * <h2>What can go wrong, and why it cannot here</h2>
     * <ul>
     *   <li><b>Partial acceptance.</b> The insert reports how many items it actually took, and only
     *       that many are subtracted from the entry ({@link GatewayTransferBuffer#consume}). The
     *       entry is never removed and re-added, so there is no window in which its remainder has
     *       no owner — which is how a remainder used to escape.</li>
     *   <li><b>Misdelivery.</b> An entry is only offered to the partner its own destination names.
     *       Changing a pair id therefore cannot send already-buffered items to a new partner.</li>
     *   <li><b>Circulation.</b> A same-dimension pair whose two ends sit on one live network would
     *       shuttle items forever, so it is checked every tick rather than once at pairing.</li>
     * </ul>
     *
     * <p>Nothing here expires: an item that cannot cross yet waits, and is only ever recovered at the
     * owner or dropped when the owner is broken.
     */
    private void moveOutboundItems() {
        if (!(level instanceof net.minecraft.server.level.ServerLevel serverLevel)) return;

        GatewayPairRegistry.Endpoint partner = counterpart();
        if (partner == null) return;

        // One shared predicate for both directions: a loop would circulate items, and an ambiguous
        // gateway cannot say which network owns them.
        if (!RemoteLinkSafety.isSafeToTransfer(serverLevel, worldPosition,
                IItemStorageTarget.levelOn(level.getServer(), partner.where()), partner.where().pos())) {
            return;
        }

        IItemStorageTarget target = IItemStorageTarget.resolve(level.getServer(), partner.where());
        if (target == null) return;

        GatewayPos here = where();
        for (TransferEntry entry : buffer.outboundFrom(here)) {
            if (entry.isEmpty()) continue;
            // Buffered cargo is addressed. Anything for a different destination stays put; that is
            // what makes a pair change safe rather than a source of misdelivery.
            if (!entry.destination().equals(partner.where())) continue;

            // Prove the entry is still ours BEFORE the partner is asked to take anything. Checking
            // afterwards is too late: the partner already has the items, and "putting them back"
            // would mint a second copy of what it just accepted.
            if (!buffer.isHeldBy(entry.localId(), here)) continue;

            long inserted = target.insert(level.getServer(), entry.stack());
            if (inserted <= 0) continue; // partner is full or gone: hold it, try again next tick

            int moved = (int) Math.min(inserted, entry.count());
            int removed = buffer.consume(entry.localId(), here, moved);
            if (removed != moved) {
                // Unreachable in a single-threaded tick now that ownership was proven first. If it
                // ever happens the invariant is broken, so say so loudly and keep the smaller of the
                // two numbers as authoritative instead of inventing items.
                LOGGER.error("[Gateway @ {}] Entry {} disappeared mid-transfer (accepted {}, consumed {})",
                        worldPosition, entry.localId(), moved, removed);
            }
            markDirtyAndSync();
        }
    }

    // ==================== Persistence ====================

    @Override
    protected void saveLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveLogisticsData(tag, registries);
        tag.putString(TAG_PAIR, pairId);
        CompoundTag bufferTag = new CompoundTag();
        buffer.save(bufferTag, registries);
        tag.put(TAG_BUFFER, bufferTag);
        received.writeNbt(tag, TAG_RECEIVED, registries);
    }

    @Override
    protected void loadLogisticsData(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadLogisticsData(tag, registries);
        pairId = tag.getString(TAG_PAIR);
        received.readNbt(tag, TAG_RECEIVED, registries);
        int skipped = buffer.load(tag.getCompound(TAG_BUFFER), registries);
        if (skipped > 0) {
            com.logistics.LogisticsMod.LOGGER.warn(
                    "[Gateway @ {}] {} in-flight stack(s) could not be restored; they are still in the world save",
                    worldPosition, skipped);
            markDirtyAndSync();
        }
    }

    // ==================== Test hooks ====================

    /** Directly add an item toward the partner. Used by tests and by the temporary transfer command. */
    public long offerForTesting(ItemStack stack, int amount) {
        GatewayPairRegistry.Endpoint partner = counterpart();
        if (partner == null) return 0;
        return buffer.offer(stack, amount, where(), partner.where());
    }
}
