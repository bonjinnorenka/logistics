package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.modules.RequesterModule;
import com.logistics.pipe.requester.OrderRequestResult;
import com.logistics.pipe.requester.RequesterAmounts;
import com.logistics.pipe.ui.PipeModuleHelper;
import com.logistics.pipe.ui.RequesterScreenHandler;
import com.logistics.core.lib.platform.ServerNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Non-atomic batch order request; every line is independently validated and reported. */
public record RequestBatchOrderPacket(int containerId, BlockPos pipePos, long nonce, List<Line> lines)
        implements CustomPacketPayload {
    public static final int MAX_LINES = 32;
    public static final Type<RequestBatchOrderPacket> TYPE =
            new Type<>(LogisticsPipe.resource("request_batch_order").toIdentifier());
    public record Line(ItemStack item, int amount) {}

    public static final StreamCodec<RegistryFriendlyByteBuf, RequestBatchOrderPacket> CODEC = StreamCodec.of(
            (buf, packet) -> {
                buf.writeVarInt(packet.containerId());
                buf.writeBlockPos(packet.pipePos());
                buf.writeVarLong(packet.nonce());
                buf.writeVarInt(packet.lines().size());
                for (Line line : packet.lines()) {
                    ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, line.item());
                    buf.writeVarInt(line.amount());
                }
            },
            buf -> {
                int containerId = buf.readVarInt();
                BlockPos pos = buf.readBlockPos();
                long nonce = buf.readVarLong();
                int count = buf.readVarInt();
                if (count < 0 || count > MAX_LINES) throw new io.netty.handler.codec.DecoderException("invalid batch order line count: " + count);
                List<Line> lines = new ArrayList<>(Math.min(count, MAX_LINES));
                for (int i = 0; i < count; i++) lines.add(new Line(ItemStack.OPTIONAL_STREAM_CODEC.decode(buf), buf.readVarInt()));
                return new RequestBatchOrderPacket(containerId, pos, nonce, lines);
            });

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public void handle(ServerPlayer player) {
        RequesterScreenHandler menu = RequesterPacketSecurity.validateMenu(player, containerId, pipePos);
        if (menu == null) return;
        var intent = RequesterOrderReceipts.lines(lines);
        List<RequesterOrderResultPacket.LineResult> cached = menu.cachedOrderResult(nonce, intent);
        var receipt = RequesterOrderReceipts.lookup(menu, nonce, true, intent);
        if (cached == null && receipt.status() == com.logistics.pipe.network.LogisticsWorldData.OrderReceiptStatus.MATCH) {
            cached = receipt.results();
        }
        if (cached != null) {
            ServerNetworking.send(player, new RequesterOrderResultPacket(containerId, pipePos, nonce, cached));
            return;
        }
        boolean receiptConflict = receipt.status() == com.logistics.pipe.network.LogisticsWorldData.OrderReceiptStatus.CONFLICT;
        if (receiptConflict || lines.isEmpty() || lines.size() > MAX_LINES || !menu.allowOrderRequest(nonce, intent)) {
            OrderRequestResult.Status status = receiptConflict
                    ? OrderRequestResult.Status.DUPLICATE_REQUEST
                    : lines.isEmpty() || lines.size() > MAX_LINES
                    ? OrderRequestResult.Status.INVALID_AMOUNT
                    : menu.hasSeenOrderNonce(nonce) ? OrderRequestResult.Status.DUPLICATE_REQUEST : OrderRequestResult.Status.RATE_LIMITED;
            List<RequesterOrderResultPacket.LineResult> rejected = new ArrayList<>();
            for (Line line : lines) {
                rejected.add(RequesterPacketMapping.toLineResult(line.item(), line.amount(), OrderRequestResult.simple(status)));
            }
            if (rejected.isEmpty()) {
                rejected.add(new RequesterOrderResultPacket.LineResult(ItemStack.EMPTY, 0, status.name(), 0, List.of()));
            }
            // Validation/admission rejections have no side effect to replay, so they are not
            // persisted in the shared receipt cache. Otherwise cheap rejected floods could evict
            // genuine order receipts before their TTL.
            ServerNetworking.send(player, new RequesterOrderResultPacket(containerId, pipePos, nonce, rejected));
            return;
        }
        List<RequesterOrderResultPacket.LineResult> results = new ArrayList<>();
        PipeModuleHelper.withModule(menu.pipeEntity(), RequesterModule.class, menu.targetModuleStateKey(), (ctx, module) -> {
            for (Line line : lines) {
                OrderRequestResult result = line.amount() <= 0 || line.amount() > RequesterAmounts.maxRequest()
                        ? OrderRequestResult.simple(OrderRequestResult.Status.INVALID_AMOUNT)
                        : module.requestItem(ctx, line.item(), line.amount());
                results.add(RequesterPacketMapping.toLineResult(line.item(), line.amount(), result));
            }
        });
        if (results.isEmpty()) {
            for (Line line : lines) {
                results.add(new RequesterOrderResultPacket.LineResult(
                        line.item(), line.amount(), OrderRequestResult.Status.INVALID_REQUESTER.name(), 0, List.of()));
            }
        }
        menu.recordOrderResult(nonce, results);
        RequesterOrderReceipts.record(menu, nonce, true, intent, results);
        ServerNetworking.send(player, new RequesterOrderResultPacket(containerId, pipePos, nonce, results));
        menu.requestSyncSoon();
    }
}
