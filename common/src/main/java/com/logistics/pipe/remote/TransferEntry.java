package com.logistics.pipe.remote;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * An item held between a gateway and its partner.
 *
 * <p>{@code stack} carries the complete item, data components included; the stack's count is the
 * amount in this entry, so there is no separate count to drift out of step with it.
 *
 * <p>{@code owner} is the {@link GatewayPos} that physically holds the item right now. It is the
 * whole concurrency guard between the two ends: only the owner may take the entry, and ownership
 * moves only after a real insert into the partner succeeded, so a double transfer cannot happen via
 * a second read of an entry still owned by the sender.
 */
public record TransferEntry(UUID localId, ItemStack stack, GatewayPos owner, GatewayPos destination) {

    public TransferEntry {
        Objects.requireNonNull(localId, "localId must not be null");
        Objects.requireNonNull(stack, "stack must not be null");
        Objects.requireNonNull(owner, "owner must not be null");
        Objects.requireNonNull(destination, "destination must not be null");
    }

    public IItemKey key() {
        return ItemStorageLookup.of(stack);
    }

    public int count() {
        return stack.getCount();
    }

    public boolean isEmpty() {
        return stack.isEmpty();
    }

    public TransferEntry withOwner(GatewayPos newOwner) {
        return new TransferEntry(localId, stack, newOwner, destination);
    }

    /** {@code true} when this entry is held by {@code here} and meant for somewhere else. */
    public boolean isOutboundFrom(GatewayPos here) {
        return owner.equals(here);
    }

    /** Same item, same components, same destination — the identity a merge is allowed to collapse. */
    public boolean mergeableWith(TransferEntry other) {
        return destination.equals(other.destination) && ItemStack.isSameItemSameComponents(stack, other.stack);
    }

    /** Same item and components as {@code candidate}, headed for {@code dest}. */
    public boolean holdsSameAs(ItemStack candidate, GatewayPos dest) {
        return destination.equals(dest) && ItemStack.isSameItemSameComponents(stack, candidate);
    }

    /** A copy holding {@code amount} items (the remainder is the caller's to re-add). */
    public TransferEntry split(int amount) {
        if (amount <= 0) throw new IllegalArgumentException("amount must be positive, got: " + amount);
        if (amount > stack.getCount()) throw new IllegalArgumentException("cannot split " + amount + " from " + stack.getCount());
        return new TransferEntry(localId, stack.copyWithCount(amount), owner, destination);
    }

    // ==================== NBT ====================

    private static final String TAG_ID = "id";
    private static final String TAG_STACK = "stack";
    private static final String TAG_OWNER = "owner";
    private static final String TAG_DEST = "dest";

    public CompoundTag save(HolderLookup.Provider registries) {
        CompoundTag tag = new CompoundTag();
        tag.putString(TAG_ID, localId.toString());
        ItemStack.CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), stack)
                .result()
                .ifPresent(encoded -> tag.put(TAG_STACK, encoded));
        tag.putString(TAG_OWNER, owner.serialize());
        tag.putString(TAG_DEST, destination.serialize());
        return tag;
    }

    /**
     * Parse one saved entry, or {@code null} when it cannot be trusted.
     *
     * <p>An unreadable item must not be dropped on the floor silently by a parse failure — the caller
     * keeps the raw tag and reports it instead. That is why this returns {@code null} rather than
     * substituting an empty stack.
     */
    @Nullable
    public static TransferEntry load(CompoundTag tag, HolderLookup.Provider registries) {
        UUID id;
        try {
            id = UUID.fromString(tag.getString(TAG_ID));
        } catch (IllegalArgumentException e) {
            return null;
        }
        GatewayPos owner = GatewayPos.tryParse(tag.getString(TAG_OWNER));
        GatewayPos destination = GatewayPos.tryParse(tag.getString(TAG_DEST));
        if (owner == null || destination == null || !tag.contains(TAG_STACK)) return null;

        ItemStack stack = ItemStack.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), tag.get(TAG_STACK))
                .result()
                .orElse(ItemStack.EMPTY);
        if (stack.isEmpty()) return null;

        return new TransferEntry(id, stack, owner, destination);
    }

    /** Pack a list of entries into a tag list; an empty list produces an empty tag list. */
    public static ListTag saveAll(List<TransferEntry> entries, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (TransferEntry entry : entries) {
            list.add(entry.save(registries));
        }
        return list;
    }

    /**
     * Read a tag list, returning only the entries that parsed. Unparsable tags are left in the world
     * save untouched by the caller's next write only if it re-saves them, so callers that care about
     * not losing data should log the count this skipped.
     */
    public static List<TransferEntry> loadAll(ListTag list, HolderLookup.Provider registries) {
        List<TransferEntry> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            Tag tag = list.get(i);
            if (!(tag instanceof CompoundTag compound)) continue;
            TransferEntry entry = load(compound, registries);
            if (entry != null) out.add(entry);
        }
        return Collections.unmodifiableList(out);
    }
}
