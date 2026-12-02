package com.logistics.pipe.network.packet;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.remote.entity.HubGatewayBlockEntity;
import com.logistics.pipe.ui.EdgeGatewayScreenHandler;
import com.logistics.pipe.ui.HubGatewayScreenHandler;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * One message from a gateway screen to the server: "the player pressed this".
 *
 * <h2>Why one packet and not seven</h2>
 * Every action is addressed the same way (a block position, the open menu, and a few arguments), so
 * splitting them into seven payload types would duplicate the same three validation steps while
 * adding seven places to register. The action tag is checked against the menu that is actually open,
 * so a hub screen can never trigger an edge action.
 *
 * <h2>Nothing is trusted</h2>
 * The position is checked for reach, the menu is re-resolved from the player rather than believed,
 * the block entity is re-fetched from the world, and the arguments are clamped or rejected by the
 * block entity. A hand-crafted packet therefore reaches exactly the same code a real click does, and
 * gets the same answer.
 */
public record GatewayActionPacket(BlockPos pos, Action action, String text, ItemStack item, long amount)
        implements CustomPacketPayload {

    /** What the player did. */
    public enum Action {
        /** {@code text} is the new pair id; empty clears it. */
        SET_PAIR,
        /** {@code item} and {@code amount} describe a manual order. */
        ORDER,
        /** {@code item} and {@code amount} set one restock target. */
        SET_RESTOCK,
        /** {@code item} names the rule to remove. */
        REMOVE_RESTOCK,
        /** Enables or disables automatic restocking for the gateway. */
        TOGGLE_RESTOCK,
        /** Clears the order {@code item}'s rule is stuck on. */
        RESOLVE_ORDER,
        /** Moves everything the hub delivered into the player's inventory. */
        COLLECT,
        /** Not a real action: what an unrecognised wire value decodes to, and is ignored. */
        INVALID
    }

    private static final Action[] ACTIONS = Action.values();

    /** Wire form: the ordinal, with anything unrecognised decoding to {@link Action#INVALID}. */
    private static final StreamCodec<net.minecraft.network.FriendlyByteBuf, Action> ACTION_CODEC =
            StreamCodec.of(
                    (buf, value) -> buf.writeVarInt(value.ordinal()),
                    buf -> {
                        int raw = buf.readVarInt();
                        return raw >= 0 && raw < ACTIONS.length ? ACTIONS[raw] : Action.INVALID;
                    });

    public static final CustomPacketPayload.Type<GatewayActionPacket> TYPE =
            new CustomPacketPayload.Type<>(LogisticsPipe.resource("gateway_action").toIdentifier());

    public static final StreamCodec<RegistryFriendlyByteBuf, GatewayActionPacket> CODEC =
            StreamCodec.composite(
                    BlockPos.STREAM_CODEC, GatewayActionPacket::pos,
                    ACTION_CODEC, GatewayActionPacket::action,
                    ByteBufCodecs.STRING_UTF8, GatewayActionPacket::text,
                    ItemStack.OPTIONAL_STREAM_CODEC, GatewayActionPacket::item,
                    ByteBufCodecs.VAR_LONG, GatewayActionPacket::amount,
                    GatewayActionPacket::new);

    public GatewayActionPacket {
        text = text == null ? "" : text;
        item = item == null ? ItemStack.EMPTY : item;
    }

    public static GatewayActionPacket setPair(BlockPos pos, String pairId) {
        return new GatewayActionPacket(pos, Action.SET_PAIR, pairId, ItemStack.EMPTY, 0);
    }

    public static GatewayActionPacket order(BlockPos pos, ItemStack item, long amount) {
        return new GatewayActionPacket(pos, Action.ORDER, "", item, amount);
    }

    public static GatewayActionPacket setRestock(BlockPos pos, ItemStack item, long target) {
        return new GatewayActionPacket(pos, Action.SET_RESTOCK, "", item, target);
    }

    public static GatewayActionPacket removeRestock(BlockPos pos, ItemStack item) {
        return new GatewayActionPacket(pos, Action.REMOVE_RESTOCK, "", item, 0);
    }

    public static GatewayActionPacket toggleRestock(BlockPos pos) {
        return new GatewayActionPacket(pos, Action.TOGGLE_RESTOCK, "", ItemStack.EMPTY, 0);
    }

    public static GatewayActionPacket resolveOrder(BlockPos pos, ItemStack item) {
        return new GatewayActionPacket(pos, Action.RESOLVE_ORDER, "", item, 0);
    }

    public static GatewayActionPacket collect(BlockPos pos) {
        return new GatewayActionPacket(pos, Action.COLLECT, "", ItemStack.EMPTY, 0);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** Runs on the server thread. */
    public void handle(ServerPlayer player) {
        if (!PacketValidation.isPlayerInRange(player, pos, com.logistics.pipe.ui.PipeMenuValidity.MAX_REACH)) {
            return;
        }
        if (!(player.level() instanceof ServerLevel level)) return;

        // The menu the player actually has open, not the one this packet claims: a payload cannot
        // conjure a screen, and closing it invalidates the action.
        if (player.containerMenu instanceof HubGatewayScreenHandler hubMenu) {
            handleHub(level, hubMenu);
            return;
        }
        if (player.containerMenu instanceof EdgeGatewayScreenHandler edgeMenu) {
            handleEdge(level, edgeMenu, player);
        }
    }

    private void handleHub(ServerLevel level, HubGatewayScreenHandler menu) {
        if (!menu.pos().equals(pos)) return;
        if (!(level.getBlockEntity(pos) instanceof HubGatewayBlockEntity hub)) return;
        if (action == Action.SET_PAIR) menu.setPairId(text);
    }

    private void handleEdge(ServerLevel level, EdgeGatewayScreenHandler menu, ServerPlayer player) {
        if (!menu.pos().equals(pos)) return;
        if (!(level.getBlockEntity(pos) instanceof com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity)) {
            return;
        }
        switch (action) {
            case SET_PAIR -> menu.setPairId(text);
            case ORDER -> menu.placeOrder(item, amount);
            case SET_RESTOCK -> menu.setRestockTarget(item, amount);
            case REMOVE_RESTOCK -> menu.removeRestockTarget(item);
            case TOGGLE_RESTOCK -> menu.toggleRestock();
            case RESOLVE_ORDER -> menu.resolveOrder(item);
            case COLLECT -> menu.collectReceived(player);
        }
    }
}
