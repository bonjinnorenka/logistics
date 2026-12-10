package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import com.logistics.core.lib.platform.ServerNetworking;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.PipeNetwork;
import com.logistics.pipe.requester.RequesterAmounts;
import com.logistics.pipe.ui.RequesterScreenHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/** Side-effect-free request for the currently orderable maximum of one item. */
public record RequestMaxAmountPacket(
        int containerId, BlockPos pipePos, ItemStack item, long nonce, long inventoryRevision)
        implements CustomPacketPayload {
    public static final Type<RequestMaxAmountPacket> TYPE =
            new Type<>(LogisticsPipe.resource("request_max_amount").toIdentifier());

    public static final StreamCodec<RegistryFriendlyByteBuf, RequestMaxAmountPacket> CODEC = StreamCodec.of(
            (buf, packet) -> {
                buf.writeVarInt(packet.containerId());
                buf.writeBlockPos(packet.pipePos());
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, packet.item());
                buf.writeVarLong(packet.nonce());
                buf.writeVarLong(packet.inventoryRevision());
            },
            buf -> new RequestMaxAmountPacket(buf.readVarInt(), buf.readBlockPos(),
                    ItemStack.OPTIONAL_STREAM_CODEC.decode(buf), buf.readVarLong(), buf.readVarLong()));

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public void handle(ServerPlayer player) {
        RequesterScreenHandler menu = RequesterPacketSecurity.validateMenu(player, containerId, pipePos);
        if (menu == null || item.isEmpty() || !menu.allowMaxRequest() || menu.pipeEntity() == null) return;
        if (inventoryRevision != menu.serverRevision() || !menu.isKnownRequesterItem(item)) return;
        if (!(NetworkRegistry.getOrCreateNetwork(menu.pipeEntity().getLevel(), pipePos) instanceof PipeNetwork network)) return;

        int cap = RequesterAmounts.maxRequest();
        IItemKey key = ItemStorageLookup.of(item);
        long amount = network.maxOrderAmountAfterQueuedOrders(key, cap);
        String status;
        if (amount <= 0) {
            status = MaxAmountResultPacket.STATUS_UNAVAILABLE;
        } else {
            var preview = network.previewCraft(key, amount);
            status = preview.uncertain() || !preview.canFulfill()
                    ? MaxAmountResultPacket.STATUS_UNCERTAIN
                    : MaxAmountResultPacket.STATUS_EXACT;
        }
        ServerNetworking.send(player, new MaxAmountResultPacket(
                containerId, pipePos, nonce, item.copy(), amount, inventoryRevision, status));
    }
}
