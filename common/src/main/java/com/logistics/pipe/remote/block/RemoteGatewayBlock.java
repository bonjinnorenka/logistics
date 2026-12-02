package com.logistics.pipe.remote.block;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.remote.GatewayPos;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import com.logistics.pipe.remote.entity.EdgeGatewayBlockEntity;
import com.logistics.pipe.ui.EdgeGatewayScreenHandler;
import com.logistics.pipe.ui.HubGatewayScreenHandler;
import com.logistics.pipe.remote.entity.HubGatewayBlockEntity;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootParams;
import org.jetbrains.annotations.Nullable;

/**
 * The two gateway blocks. One class, parameterised by {@link GatewayRole}, because they differ only
 * in which block entity they create and which way their paired traffic runs.
 *
 * <p>An empty-hand right-click opens the matching screen; a click with an item in hand reports the
 * pairing state instead, so placing a pipe against a gateway still works. Breaking drops everything
 * the gateway holds, whatever state that is in.
 */
public abstract class RemoteGatewayBlock extends BaseEntityBlock {

    // Left abstract: each concrete end supplies its own codec, so a round-trip cannot rebuild a hub
    // as an edge (or vice versa).
    private final GatewayRole role;

    protected RemoteGatewayBlock(Properties properties, GatewayRole role) {
        super(properties);
        this.role = role;
    }

    public GatewayRole role() {
        return role;
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Nullable
    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return role == GatewayRole.HUB
                ? new HubGatewayBlockEntity(pos, state)
                : new EdgeGatewayBlockEntity(pos, state);
    }

    /**
     * Scatter everything the gateway was holding into the world.
     *
     * <p>Every store is drained before anything is dropped: the transport buffer, the received slots
     * and — on an edge — the send queue. The block entity is still present here, which is why the
     * drain happens now rather than in {@code setRemoved}; that also fires on a plain chunk unload,
     * where the items must stay put.
     */
    @Override
    public void onRemove(BlockState state, net.minecraft.world.level.Level level, BlockPos pos,
            BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock())
                && level.getBlockEntity(pos) instanceof AbstractGatewayBlockEntity gateway) {
            for (ItemStack stack : gateway.drainForDrop()) {
                dropStack(level, pos, stack);
            }
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    private static void dropStack(net.minecraft.world.level.Level level, BlockPos pos, ItemStack stack) {
        if (level.isClientSide() || stack.isEmpty()) return;
        net.minecraft.world.entity.item.ItemEntity entity = new net.minecraft.world.entity.item.ItemEntity(
                level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, stack.copy());
        entity.setDefaultPickUpDelay();
        level.addFreshEntity(entity);
    }

    /**
     * Block entities never drop vanilla container contents on their own: everything a gateway holds
     * lives in its buffer or its slots, and both are dropped here so a broken gateway never eats an
     * in-flight stack.
     */
    @Override
    protected List<ItemStack> getDrops(BlockState state, LootParams.Builder params) {
        return List.of(new ItemStack(this));
    }

    @Nullable
    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide()) return null;
        return createTickerHelper(type, LogisticsPipe.ENTITY.REMOTE_GATEWAY_BLOCK_ENTITY,
                AbstractGatewayBlockEntity::tick);
    }

    /**
     * Report pairing when right-clicked with an item in hand.
     *
     * <p>Deliberately not the path that opens the screen: a held block item must still be able to be
     * placed against this block, so the screen is bound to an empty hand instead.
     */
    @Override
    protected ItemInteractionResult useItemOn(
            ItemStack stack, BlockState state, Level level, BlockPos pos, Player player,
            InteractionHand hand, net.minecraft.world.phys.BlockHitResult hit) {
        if (level.isClientSide()) return ItemInteractionResult.SUCCESS;
        if (level.getBlockEntity(pos) instanceof AbstractGatewayBlockEntity gateway) {
            GatewayPos where = GatewayPos.of(level.dimension(), pos);
            String pair = gateway.getPairId().isEmpty() ? "(unset)" : gateway.getPairId();
            boolean linked = gateway.isLinked();
            player.displayClientMessage(Component.literal(
                    "[Logistics] " + role.getSerializedName() + " gateway " + where.serialize()
                            + " pair=" + pair + (linked ? " [linked]" : " [unlinked]")), false);
        }
        return ItemInteractionResult.SUCCESS;
    }

    /**
     * Open the gateway's screen on an empty-hand right-click.
     *
     * <p>The server builds the menu, so the client cannot open one against a block that is not there;
     * {@code SimpleMenuProvider} reads the block entity again on the server thread.
     */
    @Override
    protected InteractionResult useWithoutItem(
            BlockState state, Level level, BlockPos pos, Player player,
            net.minecraft.world.phys.BlockHitResult hit) {
        if (level.isClientSide()) return InteractionResult.SUCCESS;
        if (!(player instanceof net.minecraft.server.level.ServerPlayer serverPlayer)) {
            return InteractionResult.SUCCESS;
        }
        if (level.getBlockEntity(pos) instanceof HubGatewayBlockEntity hub) {
            serverPlayer.openMenu(new net.minecraft.world.SimpleMenuProvider(
                    (syncId, inventory, p) -> HubGatewayScreenHandler.create(syncId, inventory, hub),
                    Component.translatable("screen.logistics.hub_gateway")));
            return InteractionResult.SUCCESS;
        }
        if (level.getBlockEntity(pos) instanceof EdgeGatewayBlockEntity edge) {
            serverPlayer.openMenu(new net.minecraft.world.SimpleMenuProvider(
                    (syncId, inventory, p) -> EdgeGatewayScreenHandler.create(syncId, inventory, edge),
                    Component.translatable("screen.logistics.edge_gateway")));
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.SUCCESS;
    }

    /**
     * Announce the gateway's coordinate on placement, so the player can copy it into the pair command
     * without guessing.
     */
    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level.isClientSide() || !(placer instanceof Player player)) return;
        GatewayPos where = GatewayPos.of(level.dimension(), pos);
        player.displayClientMessage(Component.literal(
                "[Logistics] " + role.getSerializedName() + " gateway at " + where.serialize()
                        + " — set a pair with /logistics gateway pair here <id>"), false);
    }
}
