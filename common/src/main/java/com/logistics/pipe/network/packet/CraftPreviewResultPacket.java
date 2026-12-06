package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.network.CraftPreviewPlanner;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Clientbound immutable snapshot of a craft preview calculation. */
public record CraftPreviewResultPacket(
        int containerId,
        BlockPos pipePos,
        long nonce,
        ItemStack target,
        long requested,
        long targetStock,
        long craftNeeded,
        boolean canFulfill,
        boolean cycleDetected,
        boolean truncated,
        boolean capacityLimited,
        boolean uncertain,
        List<Line> lines) implements CustomPacketPayload {
    public static final int MAX_LINES = 256;
    public static final Type<CraftPreviewResultPacket> TYPE =
            new Type<>(LogisticsPipe.resource("craft_preview_result").toIdentifier());

    public record Line(
            ItemStack item,
            long required,
            long stockUsed,
            long craftAmount,
            long missing,
            int depth,
            boolean craftable) {}

    public static CraftPreviewResultPacket from(
            int containerId, BlockPos pos, long nonce, ItemStack target, CraftPreviewPlanner.Result result) {
        List<Line> lines = new ArrayList<>();
        for (CraftPreviewPlanner.Line line : result.lines()) {
            if (lines.size() >= MAX_LINES) break;
            lines.add(new Line(line.item().toStack(1), line.required(), line.stockUsed(),
                    line.craftAmount(), line.missing(), line.depth(), line.craftable()));
        }
        return new CraftPreviewResultPacket(containerId, pos, nonce, target, result.requested(),
                result.targetStock(), result.craftNeeded(), result.canFulfill(), result.cycleDetected(),
                result.truncated() || result.lines().size() > MAX_LINES, result.capacityLimited(), result.uncertain(), List.copyOf(lines));
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, CraftPreviewResultPacket> CODEC = StreamCodec.of(
            (buf, packet) -> {
                buf.writeVarInt(packet.containerId());
                buf.writeBlockPos(packet.pipePos());
                buf.writeVarLong(packet.nonce());
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, packet.target());
                buf.writeVarLong(packet.requested());
                buf.writeVarLong(packet.targetStock());
                buf.writeVarLong(packet.craftNeeded());
                buf.writeBoolean(packet.canFulfill());
                buf.writeBoolean(packet.cycleDetected());
                buf.writeBoolean(packet.truncated());
                buf.writeBoolean(packet.capacityLimited());
                buf.writeBoolean(packet.uncertain());
                buf.writeVarInt(packet.lines().size());
                for (Line line : packet.lines()) writeLine(buf, line);
            },
            buf -> {
                int containerId = buf.readVarInt();
                BlockPos pos = buf.readBlockPos();
                long nonce = buf.readVarLong();
                ItemStack target = ItemStack.OPTIONAL_STREAM_CODEC.decode(buf);
                long requested = buf.readVarLong();
                long stock = buf.readVarLong();
                long craftNeeded = buf.readVarLong();
                boolean canFulfill = buf.readBoolean();
                boolean cycle = buf.readBoolean();
                boolean truncated = buf.readBoolean();
                boolean capacity = buf.readBoolean();
                boolean uncertain = buf.readBoolean();
                int count = buf.readVarInt();
                List<Line> lines = new ArrayList<>(Math.min(count, MAX_LINES));
                for (int i = 0; i < count; i++) lines.add(readLine(buf));
                return new CraftPreviewResultPacket(containerId, pos, nonce, target, requested, stock,
                        craftNeeded, canFulfill, cycle, truncated, capacity, uncertain, lines);
            });

    private static void writeLine(RegistryFriendlyByteBuf buf, Line line) {
        ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, line.item());
        buf.writeVarLong(line.required());
        buf.writeVarLong(line.stockUsed());
        buf.writeVarLong(line.craftAmount());
        buf.writeVarLong(line.missing());
        buf.writeVarInt(line.depth());
        buf.writeBoolean(line.craftable());
    }

    private static Line readLine(RegistryFriendlyByteBuf buf) {
        return new Line(ItemStack.OPTIONAL_STREAM_CODEC.decode(buf), buf.readVarLong(), buf.readVarLong(),
                buf.readVarLong(), buf.readVarLong(), buf.readVarInt(), buf.readBoolean());
    }

    @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
