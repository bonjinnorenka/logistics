package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.PipeNetwork;
import com.logistics.pipe.requester.RequesterAmounts;
import com.logistics.pipe.ui.RequesterScreenHandler;
import com.logistics.core.lib.platform.ServerNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/** Side-effect-free craft preview request for the open requester menu. */
public record RequestCraftPreviewPacket(int containerId, BlockPos pipePos, ItemStack item, int amount, long nonce)
        implements CustomPacketPayload {
    public static final Type<RequestCraftPreviewPacket> TYPE =
            new Type<>(LogisticsPipe.resource("request_craft_preview").toIdentifier());
    public static final StreamCodec<RegistryFriendlyByteBuf, RequestCraftPreviewPacket> CODEC = StreamCodec.of(
            (buf, packet) -> {
                buf.writeVarInt(packet.containerId());
                buf.writeBlockPos(packet.pipePos());
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, packet.item());
                buf.writeVarInt(packet.amount());
                buf.writeVarLong(packet.nonce());
            },
            buf -> new RequestCraftPreviewPacket(buf.readVarInt(), buf.readBlockPos(),
                    ItemStack.OPTIONAL_STREAM_CODEC.decode(buf), buf.readVarInt(), buf.readVarLong()));

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }

    public void handle(ServerPlayer player) {
        RequesterScreenHandler menu = RequesterPacketSecurity.validateMenu(player, containerId, pipePos);
        if (menu == null || amount <= 0 || amount > RequesterAmounts.maxRequest() || !menu.allowPreviewRequest() || menu.pipeEntity() == null) return;
        if (!(NetworkRegistry.getOrCreateNetwork(menu.pipeEntity().getLevel(), pipePos) instanceof PipeNetwork network)) return;
        var result = network.previewCraft(com.logistics.core.lib.storage.ItemStorageLookup.of(item), amount);
        ServerNetworking.send(player, CraftPreviewResultPacket.from(containerId, pipePos, nonce, item, result));
    }
}
