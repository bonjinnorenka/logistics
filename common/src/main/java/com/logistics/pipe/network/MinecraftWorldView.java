package com.logistics.pipe.network;

import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.energy.IEnergyStorage;
import com.logistics.core.lib.power.NetworkEnergySupplier;
import com.logistics.core.lib.network.DestinationCapacity;
import com.logistics.core.lib.network.IWorldView;
import com.logistics.core.lib.network.NetworkDispatchHandler;
import com.logistics.core.lib.network.NetworkDeliveryTerminal;
import com.logistics.core.lib.network.NetworkSinkHandler;
import com.logistics.core.lib.network.NetworkOrderDispatchObserver;
import com.logistics.pipe.ItemPipe;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.pipe.RoutePlan;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.core.lib.pipe.Module;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.IItemStorage;
import com.logistics.core.lib.storage.ISlottedItemStorage;
import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Minecraft implementation of IWorldView.
 * Provides access to the actual Level for pipe and module queries.
 */
public class MinecraftWorldView implements IWorldView {
    private final Level level;

    public MinecraftWorldView(Level level) {
        this.level = level;
    }

    public Level level() {
        return level;
    }

    @Override
    public boolean isPipe(BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getBlock() instanceof PipeBlock;
    }

    @Override
    public List<BlockPos> getConnectedNeighbors(BlockPos pos) {
        List<BlockPos> neighbors = new ArrayList<>();

        // Ask *this* pipe whether it connects each way — see NetworkRegistry.getNeighbors.
        if (!(level.getBlockState(pos).getBlock() instanceof PipeBlock pipeBlock)) {
            return neighbors;
        }

        for (Direction direction : Direction.values()) {
            BlockPos neighborPos = pos.relative(direction);
            if (pipeBlock.getConnectionType(level, pos, direction) != PipeConnection.Type.NONE
                    && isPipe(neighborPos)) {
                neighbors.add(neighborPos);
            }
        }

        return neighbors;
    }

    @Nullable
    public <T extends Module> T getModule(BlockPos pos, Class<T> moduleClass) {
        if (!(level.getBlockEntity(pos) instanceof PipeBlockEntity pipeEntity)) {
            return null;
        }

        PipeBlock block = (PipeBlock) pipeEntity.getBlockState().getBlock();
        ItemPipe pipe = block.getPipe();
        return pipe.getModule(moduleClass, pipeEntity);
    }

    @Override
    public boolean matchesSinkFilter(BlockPos pos, ItemStack stack) {
        if (!(level.getBlockEntity(pos) instanceof PipeBlockEntity pipeEntity)) {
            return false;
        }
        PipeBlock block = (PipeBlock) pipeEntity.getBlockState().getBlock();
        ItemPipe pipe = block.getPipe();
        PipeContext ctx = pipeEntity.createContext();

        if (pipe.matchesSinkFilter(ctx, stack)) return true;

        // A fallback sink is not a pipe module. The pipe is only the graph endpoint; the accepting
        // inventory-like block adjacent to it decides whether the cargo may come in.
        for (Direction direction : Direction.values()) {
            if (level.getBlockEntity(pos.relative(direction)) instanceof NetworkSinkHandler handler
                    && handler.acceptsNetworkSink(pos, stack)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean hasFallbackSinkHandlerAt(BlockPos pos, ItemStack stack) {
        for (Direction direction : Direction.values()) {
            if (level.getBlockEntity(pos.relative(direction)) instanceof NetworkSinkHandler handler
                    && handler.acceptsNetworkSink(pos, stack)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean sinkHasRoomFor(BlockPos pos, ItemStack stack) {
        if (!(level.getBlockEntity(pos) instanceof PipeBlockEntity pipeEntity)) {
            return false;
        }
        PipeBlock block = (PipeBlock) pipeEntity.getBlockState().getBlock();
        ItemPipe pipe = block.getPipe();
        PipeContext ctx = pipeEntity.createContext();

        Direction face = pipe.unloadFaceFor(ctx, stack);
        if (face == null) {
            // A fallback sink has no sink module whose unload face can be queried. Ask the adjacent
            // non-pipe receiver directly before falling back to the historical permissive answer.
            boolean externalSeen = false;
            boolean externalHasRoom = false;
            for (Direction direction : Direction.values()) {
                if (level.getBlockEntity(pos.relative(direction)) instanceof NetworkSinkHandler handler
                        && handler.acceptsNetworkSink(pos, stack)) {
                    externalSeen = true;
                    externalHasRoom |= handler.hasRoomForNetworkSink(pos, stack);
                }
            }
            if (externalSeen) return externalHasRoom;
            // Unloads through a module rather than a capability on one face. Left alone: excluding
            // it would remove a route that works today.
            return true;
        }
        IItemStorage storage = ItemStorageLookup.find(level, pos.relative(face), face.getOpposite());
        if (storage == null) {
            return true;
        }
        return storage.insert(ItemStorageLookup.of(stack), stack.getCount(), true) >= stack.getCount();
    }

    @Override
    public long insertableAmountAt(BlockPos inventoryPos, Direction face, IItemKey item) {
        if (!level.hasChunkAt(inventoryPos)) return 0;
        IItemStorage storage = ItemStorageLookup.find(level, inventoryPos, face);
        if (storage == null) return 0;
        return storage.insert(item, Long.MAX_VALUE, true);
    }

    @Override
    public long minimumSlotCapacityAt(BlockPos inventoryPos, Direction face) {
        if (!level.hasChunkAt(inventoryPos)) return 0;
        if (!(ItemStorageLookup.find(level, inventoryPos, face) instanceof ISlottedItemStorage slotted)) return 0;
        long minimum = Long.MAX_VALUE;
        for (int slot = 0; slot < slotted.slotCount(); slot++) {
            long capacity = slotted.slotCapacity(slot);
            if (capacity > 0) minimum = Math.min(minimum, capacity);
        }
        return minimum == Long.MAX_VALUE ? 0 : minimum;
    }

    @Override
    public DestinationCapacity orderedDestinationCapacity(BlockPos requester, IItemKey item) {
        if (!level.hasChunkAt(requester)) return new DestinationCapacity(requester, 0);
        if (!(level.getBlockEntity(requester) instanceof PipeBlockEntity pipeEntity)) {
            return DestinationCapacity.unknown(null);
        }
        BlockState state = level.getBlockState(requester);
        if (!(state.getBlock() instanceof PipeBlock pipeBlock) || pipeBlock.getPipe() == null) {
            return DestinationCapacity.unknown(null);
        }

        ItemPipe pipe = pipeBlock.getPipe();
        PipeContext ctx = pipeEntity.createContext();
        List<Direction> inventoryFaces = ctx.getInventoryConnections();
        if (inventoryFaces.isEmpty()) {
            // A disconnected endpoint has no physical delivery path. Blocking dispatch is
            // quiescent backpressure; reconnecting the endpoint makes the next probe pass.
            return new DestinationCapacity(requester, 0);
        }

        ItemStack probeStack = item.toStack(1);
        if (probeStack.isEmpty()) return DestinationCapacity.unknown(null);
        ItemStack terminalProbeStack = probeStack.copy();
        terminalProbeStack.setCount(probeStack.getMaxStackSize());

        Direction terminalFace = null;
        NetworkDeliveryTerminal terminal = null;
        for (Direction direction : inventoryFaces) {
            if (level.getBlockEntity(requester.relative(direction)) instanceof NetworkDeliveryTerminal candidate
                    && candidate.acceptsNetworkDelivery(requester, terminalProbeStack)) {
                terminalFace = direction;
                terminal = candidate;
                break;
            }
        }

        TravelingItem probeItem = new TravelingItem(probeStack, Direction.NORTH, 0.0f, requester);
        RoutePlan plan = pipe.routeOrderDestination(ctx, probeItem, inventoryFaces);
        Direction planFace = plan.getType() == RoutePlan.Type.REROUTE && plan.getDirections().size() == 1
                ? plan.getDirections().getFirst() : null;
        Direction face = pipe.orderDestinationPrecedesNetworkRouting(ctx) && planFace != null
                ? planFace
                : terminalFace != null ? terminalFace : planFace;
        if (face == null) {
            return new DestinationCapacity(requester, 0);
        }

        BlockPos inventoryPos = requester.relative(face);
        long insertable;
        IItemStorage storage = ItemStorageLookup.find(level, inventoryPos, face.getOpposite());
        if (storage != null) {
            insertable = storage.insert(item, Long.MAX_VALUE, true);
        } else if (terminal != null && requester.relative(terminalFace).equals(inventoryPos)) {
            insertable = terminal.hasRoomForNetworkDelivery(requester, terminalProbeStack)
                    ? probeStack.getMaxStackSize() : 0;
        } else {
            insertable = 0;
        }
        insertable = pipe.insertableForOrder(ctx, probeStack, face, insertable);
        return new DestinationCapacity(
                inventoryPos, insertable, minimumSlotCapacityAt(inventoryPos, face.getOpposite()));
    }

    @Override
    public long dispatch(BlockPos provider, BlockPos requester, IItemKey item, long amount, UUID deliveryId) {
        // A remote access point registers supply at its own block position even though it is not a
        // pipe. Give such a provider first refusal before falling back to the normal pipe modules.
        if (level.getBlockEntity(provider) instanceof NetworkDispatchHandler external) {
            return external.onNetworkDispatch(requester, item, amount, deliveryId);
        }
        if (!(level.getBlockEntity(provider) instanceof PipeBlockEntity pipeEntity)) return 0;
        BlockState state = level.getBlockState(provider);
        if (!(state.getBlock() instanceof PipeBlock pipeBlock)) return 0;

        ItemPipe pipe = pipeBlock.getPipe();
        PipeContext ctx = pipeEntity.createContext();
        return pipe.dispatch(ctx, requester, item, amount, deliveryId);
    }

    @Override
    public long dispatchFluid(BlockPos provider, BlockPos requester, Fluid fluid, long amountMb, UUID deliveryId) {
        if (!(level.getBlockEntity(provider) instanceof PipeBlockEntity pipeEntity)) return 0;
        BlockState state = level.getBlockState(provider);
        if (!(state.getBlock() instanceof PipeBlock pipeBlock)) return 0;

        ItemPipe pipe = pipeBlock.getPipe();
        PipeContext ctx = pipeEntity.createContext();
        return pipe.dispatchFluid(ctx, requester, fluid, amountMb, deliveryId);
    }

    @Override
    public void orderDispatched(BlockPos requester, IItemKey item, long amount, UUID orderId) {
        if (amount <= 0) return;
        for (Direction direction : Direction.values()) {
            if (level.getBlockEntity(requester.relative(direction))
                    instanceof NetworkOrderDispatchObserver observer) {
                observer.onNetworkOrderDispatched(orderId, item, amount);
            }
        }
    }

    @Override
    public boolean isClientSide() {
        return level.isClientSide();
    }

    @Override
    public void broadcastAlert(BlockPos pos, Component message) {
        if (!(level instanceof ServerLevel serverLevel)) return;
        serverLevel.players().forEach(p -> {
            if (p.blockPosition().distSqr(pos) < 64 * 64) {
                p.sendSystemMessage(message);
            }
        });
    }

    @Override
    @Nullable
    public IEnergyStorage energyStorageAt(BlockPos pos) {
        // Deliberately not the world-facing energy capability: that is insert-only, so RF inside a
        // machine cannot be pulled back out over a cable. Only the logistics network may extract,
        // and only from a block that opts in.
        if (level.getBlockEntity(pos) instanceof NetworkEnergySupplier supplier) {
            return supplier.networkEnergyStorage();
        }
        return null;
    }

    @Override
    public long gameTime() {
        return level.getGameTime();
    }

    /**
     * Get the underlying Level.
     * This is a temporary bridge method for code that still needs Level access.
     * @deprecated Prefer using IWorldView methods instead
     */
    @Deprecated
    public Level getLevel() {
        return level;
    }
}
