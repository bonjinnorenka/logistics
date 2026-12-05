package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.ItemStack;

import java.util.List;

/**
 * Server-to-client snapshot of one gateway screen.
 *
 * <h2>One payload for both ends</h2>
 * The hub and the edge show the same header (pair id, partner, link, buffers, network) and the same
 * kind of list, so they share a payload: the hub simply sends empty stock and restock sections. Two
 * payload types would have duplicated the codec for no behaviour.
 *
 * <p>{@code containerId} addresses the snapshot to one open menu, so a stale payload can never
 * replace the contents of a different screen.
 *
 * <p>Labels are translation keys, not sentences: the server does not know which language the player
 * reads, and sending the key lets the client resolve it.
 */
public record SyncGatewayScreenPacket(
        int containerId, BlockPos pos, Header header, Status status, Sections sections)
        implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<SyncGatewayScreenPacket> TYPE =
            new CustomPacketPayload.Type<>(LogisticsPipe.resource("sync_gateway_screen").toIdentifier());

    /**
     * The shared upper part of every gateway screen.
     *
     * @param pairId the id both ends must share, empty when unset
     * @param partner the partner's dimension and coordinates, empty when unpaired
     * @param linked whether the pair currently resolves to a real block
     * @param buffer transport buffer usage, pre-formatted because it is purely numeric
     * @param network translation key describing the neighbouring logistics network
     */
    public record Header(
            String pairId, String partner, boolean linked, String buffer, String network) {

        public static final Header EMPTY = new Header("", "", false, "", "");

        public static final StreamCodec<RegistryFriendlyByteBuf, Header> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, Header::pairId,
                ByteBufCodecs.STRING_UTF8, Header::partner,
                ByteBufCodecs.BOOL, Header::linked,
                ByteBufCodecs.STRING_UTF8, Header::buffer,
                ByteBufCodecs.STRING_UTF8, Header::network,
                Header::new);
    }

    /**
     * The stateful bits that change when the player does something.
     *
     * @param restockEnabled edge only; the hub always sends {@code false}
     * @param messageKey translation key of the last action's outcome, empty when none
     * @param messageValue the number that outcome refers to, {@code -1} when it has none
     */
    public record Status(boolean restockEnabled, String messageKey, long messageValue) {

        public static final Status NONE = new Status(false, "", -1);

        public static final StreamCodec<RegistryFriendlyByteBuf, Status> CODEC = StreamCodec.composite(
                ByteBufCodecs.BOOL, Status::restockEnabled,
                ByteBufCodecs.STRING_UTF8, Status::messageKey,
                ByteBufCodecs.VAR_LONG, Status::messageValue,
                Status::new);
    }

    /**
     * The four lists a screen can show. The hub leaves the last two empty.
     *
     * <p>Grouped so the outer codec stays within the six components
     * {@code StreamCodec.composite} supports.
     */
    public record Sections(List<Row> orders, List<Row> stock, List<Row> restock, List<Row> received) {

        public static final Sections EMPTY = new Sections(List.of(), List.of(), List.of(), List.of());

        public static final StreamCodec<RegistryFriendlyByteBuf, Sections> CODEC = StreamCodec.composite(
                Row.CODEC.apply(ByteBufCodecs.list()), Sections::orders,
                Row.CODEC.apply(ByteBufCodecs.list()), Sections::stock,
                Row.CODEC.apply(ByteBufCodecs.list()), Sections::restock,
                Row.CODEC.apply(ByteBufCodecs.list()), Sections::received,
                Sections::new);
    }

    /**
     * One line of a gateway list.
     *
     * @param item the icon, always count 1
     * @param primary the number the line is mainly about (stock, requested, target, received)
     * @param secondary the second number (delivered, current stock), {@code -1} when unused
     * @param tertiary the third number (in-flight quantity), {@code -1} when unused
     * @param label translation key for the state, empty when the line has no state
     * @param craftable whether the hub could make this item rather than having it
     */
    public record Row(
            ItemStack item,
            long primary,
            long secondary,
            long tertiary,
            String label,
            boolean craftable) {

        public static final Row EMPTY = new Row(ItemStack.EMPTY, 0, 0, 0, "", false);

        public static final StreamCodec<RegistryFriendlyByteBuf, Row> CODEC = StreamCodec.composite(
                ItemStack.OPTIONAL_STREAM_CODEC, Row::item,
                ByteBufCodecs.VAR_LONG, Row::primary,
                ByteBufCodecs.VAR_LONG, Row::secondary,
                ByteBufCodecs.VAR_LONG, Row::tertiary,
                ByteBufCodecs.STRING_UTF8, Row::label,
                ByteBufCodecs.BOOL, Row::craftable,
                Row::new);
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncGatewayScreenPacket> CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.VAR_INT, SyncGatewayScreenPacket::containerId,
                    BlockPos.STREAM_CODEC, SyncGatewayScreenPacket::pos,
                    Header.CODEC, SyncGatewayScreenPacket::header,
                    Status.CODEC, SyncGatewayScreenPacket::status,
                    Sections.CODEC, SyncGatewayScreenPacket::sections,
                    SyncGatewayScreenPacket::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
