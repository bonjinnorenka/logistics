package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Server-to-client requester inventory synchronization. Full snapshots are chunked; later
 * revisions carry only changed entries plus removals. Item counts stay out of ItemStack so large
 * network stock is represented exactly as a long.
 */
public record SyncRequesterInventoryPacket(
        int containerId,
        BlockPos pipePos,
        long revision,
        int chunkIndex,
        int chunkCount,
        boolean full,
        List<Entry> entries,
        List<ItemStack> removed) implements CustomPacketPayload {

    public static final int MAX_CHUNK_ENTRIES = 64;

    public static final CustomPacketPayload.Type<SyncRequesterInventoryPacket> TYPE =
            new CustomPacketPayload.Type<>(LogisticsPipe.resource("sync_requester_inventory").toIdentifier());

    public record Entry(ItemStack item, long stock, boolean craftable) {}

    private static void writeEntry(RegistryFriendlyByteBuf buf, Entry entry) {
        ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, entry.item());
        buf.writeVarLong(entry.stock());
        buf.writeBoolean(entry.craftable());
    }

    private static Entry readEntry(RegistryFriendlyByteBuf buf) {
        return new Entry(ItemStack.OPTIONAL_STREAM_CODEC.decode(buf), buf.readVarLong(), buf.readBoolean());
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncRequesterInventoryPacket> CODEC =
            StreamCodec.of(
                    (buf, packet) -> {
                        buf.writeVarInt(packet.containerId());
                        buf.writeBlockPos(packet.pipePos());
                        buf.writeVarLong(packet.revision());
                        buf.writeVarInt(packet.chunkIndex());
                        buf.writeVarInt(packet.chunkCount());
                        buf.writeBoolean(packet.full());
                        buf.writeVarInt(packet.entries().size());
                        for (Entry entry : packet.entries()) writeEntry(buf, entry);
                        buf.writeVarInt(packet.removed().size());
                        for (ItemStack stack : packet.removed()) ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, stack);
                    },
                    buf -> {
                        int containerId = buf.readVarInt();
                        BlockPos pipePos = buf.readBlockPos();
                        long revision = buf.readVarLong();
                        int chunkIndex = buf.readVarInt();
                        int chunkCount = buf.readVarInt();
                        boolean full = buf.readBoolean();
                        int count = buf.readVarInt();
                        if (count > MAX_CHUNK_ENTRIES) throw new DecoderException("requester sync chunk too large: " + count);
                        List<Entry> entries = new ArrayList<>(count);
                        for (int i = 0; i < count; i++) entries.add(readEntry(buf));
                        int removedCount = buf.readVarInt();
                        if (removedCount > MAX_CHUNK_ENTRIES) throw new DecoderException("requester removals too large: " + removedCount);
                        List<ItemStack> removed = new ArrayList<>(removedCount);
                        for (int i = 0; i < removedCount; i++) removed.add(ItemStack.OPTIONAL_STREAM_CODEC.decode(buf));
                        return new SyncRequesterInventoryPacket(
                                containerId, pipePos, revision, chunkIndex, chunkCount, full, entries, removed);
                    });

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
