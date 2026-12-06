package com.logistics.fabric.storage;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.IItemStorage;
import com.logistics.core.lib.storage.IItemView;
import com.logistics.pipe.block.entity.PipeItemStorage;
import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.storage.SlottedStorage;
import net.fabricmc.fabric.api.transfer.v1.storage.Storage;
import net.fabricmc.fabric.api.transfer.v1.storage.StorageView;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.fabricmc.fabric.api.transfer.v1.transaction.TransactionContext;
import net.fabricmc.fabric.api.transfer.v1.transaction.base.SnapshotParticipant;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.WeakHashMap;
import java.lang.ref.WeakReference;

/**
 * Fabric adapter: wraps a Fabric {@link Storage}{@code <ItemVariant>} as an {@link IItemStorage}.
 *
 * <p>Translates {@link IItemStorage}'s simulate-boolean API into Fabric's transaction system.
 * When {@code simulate=true}, a transaction is opened and allowed to roll back on close.
 * When {@code simulate=false}, the transaction is committed.
 *
 * <p>Also provides {@link #asFabric(IItemStorage)} to wrap an {@link IItemStorage} back into
 * a Fabric {@code Storage<ItemVariant>}, used by {@code ItemStorageAccess} to expose
 * {@link com.logistics.core.lib.block.capability.HasItemStorage} block entities to Fabric's
 * capability system.
 */
public sealed class FabricItemStorage implements IItemStorage permits SlottedFabricItemStorage {

    private final Storage<ItemVariant> storage;

    FabricItemStorage(Storage<ItemVariant> storage) {
        this.storage = storage;
    }

    /**
     * Wrap a Fabric storage as an {@link IItemStorage}.
     *
     * @param storage the Fabric storage to wrap, may be {@code null}
     * @return a wrapped {@link IItemStorage}, or {@code null} if input is {@code null}
     */
    @Nullable
    public static IItemStorage wrap(@Nullable Storage<ItemVariant> storage) {
        if (storage == null) {
            return null;
        }
        // Slot identity is not part of the Storage contract, so callers that reserve particular
        // slots only get it when the underlying storage actually exposes them.
        if (storage instanceof SlottedStorage<ItemVariant> slotted) {
            return new SlottedFabricItemStorage(slotted);
        }
        return new FabricItemStorage(storage);
    }

    /** The Fabric variant for {@code item}, without a round-trip through ItemStack when avoidable. */
    static ItemVariant variantOf(IItemKey item) {
        return item instanceof FabricItemKey fk ? fk.variant() : ItemVariant.of(item.toStack(1));
    }

    /**
     * Expose an {@link IItemStorage} to Fabric's capability system as a {@code Storage<ItemVariant>}.
     *
     * <p>Used by {@code ItemStorageAccess} to bridge block entities that implement
     * {@link com.logistics.core.lib.block.capability.HasItemStorage} to Fabric's item
     * transfer lookup.
     *
     * @param storage the loader-agnostic storage to expose, may be {@code null}
     * @return a Fabric-compatible storage, or {@code null} if input is {@code null}
     */
    @Nullable
    public static Storage<ItemVariant> asFabric(@Nullable IItemStorage storage) {
        if (storage == null) return null;
        if (storage instanceof PipeItemStorage pipeStorage) {
            return new PipeStorage(pipeStorage);
        }
        return new StagedStorage(storage);
    }

    // ==================== IItemStorage implementation ====================

    @Override
    public long insert(IItemKey item, long maxAmount, boolean simulate) {
        ItemVariant variant = variantOf(item);
        if (simulate) {
            // Fabric transfer callers (notably hoppers) already run inside an outer transaction.
            // A simulate call nested inside that work must open a nested transaction rather than
            // throwing because an outer transaction is already active.
            try (Transaction t = Transaction.openNested(Transaction.getCurrentUnsafe())) {
                return storage.insert(variant, maxAmount, t);
                // t closes without commit → rollback
            }
        }
        try (Transaction t = Transaction.openOuter()) {
            long inserted = storage.insert(variant, maxAmount, t);
            t.commit();
            return inserted;
        }
    }

    @Override
    public long extract(IItemKey item, long maxAmount, boolean simulate) {
        ItemVariant variant = variantOf(item);
        if (simulate) {
            try (Transaction t = Transaction.openNested(Transaction.getCurrentUnsafe())) {
                return storage.extract(variant, maxAmount, t);
            }
        }
        try (Transaction t = Transaction.openOuter()) {
            long extracted = storage.extract(variant, maxAmount, t);
            t.commit();
            return extracted;
        }
    }

    @Override
    public Iterable<IItemView> contents() {
        return () -> new Iterator<>() {
            private final Iterator<StorageView<ItemVariant>> inner = storage.iterator();
            private StorageView<ItemVariant> pending = advance();

            private StorageView<ItemVariant> advance() {
                while (inner.hasNext()) {
                    StorageView<ItemVariant> v = inner.next();
                    if (v.getAmount() > 0) return v;
                }
                return null;
            }

            @Override
            public boolean hasNext() { return pending != null; }

            @Override
            public IItemView next() {
                if (pending == null) throw new java.util.NoSuchElementException();
                IItemView view = new FabricItemView(pending);
                pending = advance();
                return view;
            }
        };
    }

    // ==================== asFabric() inner classes ====================

    /**
     * Fabric {@code Storage<ItemVariant>} backed by an {@link IItemStorage}.
     *
     * <p>Extends {@link SnapshotParticipant} to correctly handle nested transactions:
     * {@code pendingDeltas} is snapshotted at each nesting depth, nested commits merge
     * into the parent (not into live storage), and {@link #onFinalCommit()} flushes to
     * the real storage only when the outermost transaction commits.
     *
     * <p>Positive delta = pending insert; negative delta = pending extract.
     */
    private static final class StagedStorage extends SnapshotParticipant<Map<IItemKey, Long>>
            implements Storage<ItemVariant> {

        private final IItemStorage storage;
        private Map<IItemKey, Long> pendingDeltas = new HashMap<>();

        StagedStorage(IItemStorage storage) {
            this.storage = storage;
        }

        @Override
        protected Map<IItemKey, Long> createSnapshot() {
            return new HashMap<>(pendingDeltas);
        }

        @Override
        protected void readSnapshot(Map<IItemKey, Long> snapshot) {
            pendingDeltas = snapshot;
        }

        @Override
        protected void onFinalCommit() {
            for (var e : pendingDeltas.entrySet()) {
                long delta = e.getValue();
                if (delta > 0) {
                    long inserted = storage.insert(e.getKey(), delta, false);
                    if (inserted != delta) {
                        throw new IllegalStateException("staged item insertion lost items: expected " + delta
                                + " but inserted " + inserted);
                    }
                } else if (delta < 0) {
                    long extracted = storage.extract(e.getKey(), -delta, false);
                    if (extracted != -delta) {
                        throw new IllegalStateException("staged item extraction mismatch: expected " + (-delta)
                                + " but extracted " + extracted);
                    }
                }
            }
            pendingDeltas = new HashMap<>();
        }

        /**
         * Registers this participant with {@code tx} (if not already registered at this nesting depth)
         * and returns the current pending-delta map for mutation.
         */
        Map<IItemKey, Long> deltas(TransactionContext tx) {
            updateSnapshots(tx);
            return pendingDeltas;
        }

        @Override
        public long insert(ItemVariant resource, long maxAmount, TransactionContext transaction) {
            IItemKey key = new FabricItemKey(resource);
            Map<IItemKey, Long> d = deltas(transaction);
            long alreadyStaged = storage.sharesCapacityAcrossItems()
                    ? d.values().stream().filter(delta -> delta > 0).mapToLong(Long::longValue).sum()
                    : d.getOrDefault(key, 0L);
            long effectiveCapacity = Math.max(0, storage.insert(key, Long.MAX_VALUE, true) - alreadyStaged);
            long toInsert = Math.min(maxAmount, effectiveCapacity);
            if (toInsert > 0) d.merge(key, toInsert, Long::sum);
            return toInsert;
        }

        @Override
        public long extract(ItemVariant resource, long maxAmount, TransactionContext transaction) {
            IItemKey key = new FabricItemKey(resource);
            Map<IItemKey, Long> d = deltas(transaction);
            long netDelta = d.getOrDefault(key, 0L);
            long effectiveAvailable = Math.max(0, storage.extract(key, Long.MAX_VALUE, true) + netDelta);
            long toExtract = Math.min(maxAmount, effectiveAvailable);
            if (toExtract > 0) d.merge(key, -toExtract, Long::sum);
            return toExtract;
        }

        @Override
        public Iterator<StorageView<ItemVariant>> iterator() {
            return new StagedStorageIterator(storage.contents().iterator(), this);
        }
    }


    /**
     * Transactional Fabric view of a pipe. All capability instances for one pipe share a single
     * coordinator keyed by the pipe's capacity identity, so simultaneous inserts reserve one shared
     * capacity pool instead of each wrapper optimistically promising the same free space.
     */
    private static final class PipeStorage implements Storage<ItemVariant> {
        private final PipeItemStorage storage;
        private final PipeInsertionCoordinator coordinator;

        PipeStorage(PipeItemStorage storage) {
            this.storage = storage;
            this.coordinator = PipeInsertionCoordinator.forStorage(storage);
        }

        @Override
        public long insert(ItemVariant resource, long maxAmount, TransactionContext transaction) {
            return coordinator.insert(storage, new FabricItemKey(resource), maxAmount, transaction);
        }

        @Override
        public long extract(ItemVariant resource, long maxAmount, TransactionContext transaction) {
            return 0;
        }

        @Override
        public Iterator<StorageView<ItemVariant>> iterator() {
            return Collections.emptyIterator();
        }
    }

    private record PendingInsertion(PipeItemStorage storage, IItemKey item) {}

    /**
     * Shared pipe reservation state. Reservations are applied to the pipe immediately so unrelated
     * insertion paths cannot consume space promised to an open transaction; nested aborts release
     * the difference, and final commit consumes each reservation before creating traveling items.
     */
    private static final class PipeInsertionCoordinator extends SnapshotParticipant<Map<PendingInsertion, Long>> {
        private static final Map<Object, PipeInsertionCoordinator> COORDINATORS = new WeakHashMap<>();

        private final WeakReference<PipeItemStorage> reservationHandle;
        private Map<PendingInsertion, Long> pending = new HashMap<>();

        private PipeInsertionCoordinator(PipeItemStorage reservationHandle) {
            this.reservationHandle = new WeakReference<>(reservationHandle);
        }

        private PipeItemStorage reservationHandle() {
            PipeItemStorage storage = reservationHandle.get();
            if (storage == null) {
                throw new IllegalStateException("pipe transaction coordinator outlived its pipe storage");
            }
            return storage;
        }

        static synchronized PipeInsertionCoordinator forStorage(PipeItemStorage storage) {
            return COORDINATORS.computeIfAbsent(storage.capacityIdentity(), key -> new PipeInsertionCoordinator(storage));
        }

        long insert(PipeItemStorage storage, IItemKey key, long maxAmount, TransactionContext transaction) {
            if (maxAmount <= 0) return 0;
            updateSnapshots(transaction);

            // Validate against the live pipe. Reservations are included in the pipe's remaining
            // capacity, which is what makes independently looked-up capabilities consistent.
            long accepted = storage.insert(key, maxAmount, true);
            if (accepted <= 0) return 0;

            long reserved = storage.reserveItems(accepted);
            if (reserved <= 0) return 0;
            if (reserved < accepted) {
                accepted = reserved;
            }
            pending.merge(new PendingInsertion(storage, key), accepted, Long::sum);
            return accepted;
        }

        @Override
        protected Map<PendingInsertion, Long> createSnapshot() {
            return new HashMap<>(pending);
        }

        @Override
        protected void readSnapshot(Map<PendingInsertion, Long> snapshot) {
            long currentTotal = total(pending);
            long snapshotTotal = total(snapshot);
            if (snapshotTotal > currentTotal) {
                throw new IllegalStateException("pipe transaction snapshot exceeds live reservations");
            }
            if (currentTotal > snapshotTotal) {
                reservationHandle().releaseItems(currentTotal - snapshotTotal);
            }
            pending = new HashMap<>(snapshot);
        }

        @Override
        protected void onFinalCommit() {
            for (var entry : pending.entrySet()) {
                long amount = entry.getValue();
                PipeItemStorage storage = entry.getKey().storage();
                // Consuming the reservation keeps total occupied+reserved capacity unchanged while
                // the traveling item is created. Destination probing intentionally does not run here;
                // it happened when the reservation was created and transactions cannot be opened in
                // outer-close callbacks.
                storage.releaseItems(amount);
                long inserted = storage.insertReserved(entry.getKey().item(), amount);
                if (inserted != amount) {
                    throw new IllegalStateException("reserved pipe insertion lost items: expected " + amount
                            + " but inserted " + inserted);
                }
            }
            pending = new HashMap<>();
        }

        private static long total(Map<PendingInsertion, Long> values) {
            return values.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    /** Iterates {@link IItemView}s from an {@link IItemStorage}, wrapping each as a {@link StagedStorageView}. */
    private static final class StagedStorageIterator implements Iterator<StorageView<ItemVariant>> {

        private final Iterator<IItemView> inner;
        private final StagedStorage staged;

        StagedStorageIterator(Iterator<IItemView> inner, StagedStorage staged) {
            this.inner = inner;
            this.staged = staged;
        }

        @Override
        public boolean hasNext() { return inner.hasNext(); }

        @Override
        public StorageView<ItemVariant> next() {
            return new StagedStorageView(inner.next(), staged);
        }
    }

    /** Fabric {@link StorageView} backed by an {@link IItemView}, with transaction-staged extract. */
    private static final class StagedStorageView implements StorageView<ItemVariant> {

        private final IItemView view;
        private final StagedStorage staged;

        StagedStorageView(IItemView view, StagedStorage staged) {
            this.view = view;
            this.staged = staged;
        }

        @Override
        public long extract(ItemVariant resource, long maxAmount, TransactionContext tx) {
            if (!resource.equals(getResource())) return 0;
            IItemKey key = new FabricItemKey(resource);
            Map<IItemKey, Long> d = staged.deltas(tx);
            long netDelta = d.getOrDefault(key, 0L);
            long effectiveAvailable = Math.max(0, staged.storage.extract(key, Long.MAX_VALUE, true) + netDelta);
            long toExtract = Math.min(Math.min(maxAmount, getAmount()), effectiveAvailable);
            if (toExtract > 0) d.merge(key, -toExtract, Long::sum);
            return toExtract;
        }

        @Override
        public boolean isResourceBlank() {
            return view.resource().toStack(1).isEmpty();
        }

        @Override
        public ItemVariant getResource() {
            IItemKey key = view.resource();
            if (key instanceof FabricItemKey fk) return fk.variant();
            return ItemVariant.of(key.toStack(1));
        }

        @Override
        public long getAmount() { return view.amount(); }

        @Override
        // Fabric's StorageView contract asks for the total this view could hold, not what is in it.
        // Returning the amount reported every view as exactly full, so any comparator derived from
        // our machines read 15 on the first item.
        public long getCapacity() { return view.capacity(); }
    }
}
