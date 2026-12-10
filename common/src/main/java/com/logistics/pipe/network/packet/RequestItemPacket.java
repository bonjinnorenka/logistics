package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.modules.RequesterModule;
import com.logistics.pipe.requester.OrderRequestResult;
import com.logistics.pipe.ui.PipeModuleHelper;
import com.logistics.pipe.ui.RequesterScreenHandler;
import com.logistics.core.lib.platform.ServerNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/** Client-to-server requester order packet, bound to the currently open menu. */
public record RequestItemPacket(BlockPos pipePos, ItemStack stack, int amount, int containerId, long nonce)
        implements CustomPacketPayload {

    public RequestItemPacket(BlockPos pipePos, ItemStack stack, int amount) {
        this(pipePos, stack, amount, -1, 0);
    }

    public static final CustomPacketPayload.Type<RequestItemPacket> TYPE =
            new CustomPacketPayload.Type<>(LogisticsPipe.resource("request_item").toIdentifier());

    public static final StreamCodec<RegistryFriendlyByteBuf, RequestItemPacket> CODEC = StreamCodec.of(
            (buf, packet) -> {
                buf.writeBlockPos(packet.pipePos());
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, packet.stack());
                buf.writeInt(packet.amount());
                buf.writeVarInt(packet.containerId());
                buf.writeVarLong(packet.nonce());
            },
            buf -> new RequestItemPacket(buf.readBlockPos(), ItemStack.OPTIONAL_STREAM_CODEC.decode(buf),
                    buf.readInt(), buf.readVarInt(), buf.readVarLong()));

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public void handle(ServerPlayer player) {
        // Compatibility form (containerId -1) is intentionally rejected: every real request must be
        // tied to the open menu so one player cannot target another player's or pipe's menu.
        RequesterScreenHandler menu = RequesterPacketSecurity.validateMenu(player, containerId, pipePos);
        if (menu == null) return;
        var intent = RequesterOrderReceipts.line(stack, amount);
        List<RequesterOrderResultPacket.LineResult> cached = menu.cachedOrderResult(nonce, intent);
        var receipt = RequesterOrderReceipts.lookup(menu, nonce, false, intent);
        if (cached == null && receipt.status() == com.logistics.pipe.network.LogisticsWorldData.OrderReceiptStatus.MATCH) {
            cached = receipt.results();
        }
        if (cached != null) {
            ServerNetworking.send(player, new RequesterOrderResultPacket(containerId, pipePos, nonce, cached));
            return;
        }
        if (receipt.status() == com.logistics.pipe.network.LogisticsWorldData.OrderReceiptStatus.CONFLICT) {
            OrderRequestResult rejected = OrderRequestResult.simple(OrderRequestResult.Status.DUPLICATE_REQUEST);
            ServerNetworking.send(player, new RequesterOrderResultPacket(
                    containerId, pipePos, nonce,
                    List.of(RequesterPacketMapping.toLineResult(stack, amount, rejected))));
            return;
        }
        if (!menu.allowOrderRequest(nonce, intent)) {
            OrderRequestResult rejected = OrderRequestResult.simple(
                    menu.hasSeenOrderNonce(nonce) ? OrderRequestResult.Status.DUPLICATE_REQUEST : OrderRequestResult.Status.RATE_LIMITED);
            ServerNetworking.send(player, new RequesterOrderResultPacket(
                    containerId, pipePos, nonce,
                    List.of(RequesterPacketMapping.toLineResult(stack, amount, rejected))));
            return;
        }
        OrderRequestResult result = PipeModuleHelper.withModule(
                menu.pipeEntity(), RequesterModule.class, menu.targetModuleStateKey(),
                (ctx, module) -> module.requestItem(ctx, stack, amount),
                OrderRequestResult.simple(OrderRequestResult.Status.INVALID_REQUESTER));
        List<RequesterOrderResultPacket.LineResult> results =
                List.of(RequesterPacketMapping.toLineResult(stack, amount, result));
        menu.recordOrderResult(nonce, results);
        RequesterOrderReceipts.record(menu, nonce, false, intent, results);
        ServerNetworking.send(player, new RequesterOrderResultPacket(containerId, pipePos, nonce, results));
        menu.requestSyncSoon();
    }
}
