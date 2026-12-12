package com.logistics.pipe.modules;

import com.logistics.LogisticsPipe;
import com.logistics.pipe.network.NetDbg;
import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.ILogisticsNetwork;
import com.logistics.core.lib.pipe.MenuModule;
import com.logistics.core.lib.pipe.OrderRoutingModule;
import com.logistics.core.lib.pipe.TickingModule;
import com.logistics.core.lib.resource.ResourceId;
import com.logistics.core.lib.compat.NbtCompat;
import com.logistics.core.lib.serialization.DirectionSerializer;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.pipe.PipeHud;
import com.logistics.core.lib.pipe.RoutePlan;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.ui.RequesterScreenHandler;
import com.logistics.pipe.requester.OrderRequestResult;
import com.logistics.pipe.requester.RequesterAmounts;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Requester module - creates requests for items from the network.
 * Periodically checks configured requests and creates ItemRequest objects if items are available.
 * Items delivered to this pipe are routed to the connected inventory.
 *
 * <p>Configuration: Up to 9 request slots, each with an item and amount.
 * <p>GUI: TODO (Phase 9) - For now, use NBT commands or placeholder interaction.
 *
 * <p>Energy: costs {@value #RF_PER_REQUEST} RF per order placed (drawn through the Power Junction).
 */
public class RequesterModule implements MenuModule, TickingModule, OrderRoutingModule {
    private static final String REQUESTS = "requests";
    private static final String REQUESTER_DIRECTION = "requester_direction";
    private static final String TICKS_SINCE_REQUEST = "ticks_since_request";
    private static final int REQUEST_INTERVAL = 20;
    public static final int MAX_REQUEST_SLOTS = 9;
    /** Per-slot cap for automatic top-up requests; manual GUI orders use RequesterAmounts instead. */
    public static final int AUTO_REQUEST_AMOUNT = 576;
    // Energy cost to place an order during the automatic request cycle.
    private static final long RF_PER_REQUEST = 10;

    @Override
    public void onTick(PipeContext ctx) {
        int ticks = ctx.getInt(this, TICKS_SINCE_REQUEST, 0);
        ticks++;
        ctx.saveInt(this, TICKS_SINCE_REQUEST, ticks);

        if (ticks >= REQUEST_INTERVAL) {
            processRequests(ctx);
            ctx.saveInt(this, TICKS_SINCE_REQUEST, 0);
        }
    }

    @Override
    public void onConnectionsChanged(PipeContext ctx, List<Direction> options) {
        List<Direction> inventoryFaces = ctx.getInventoryConnections();
        if (inventoryFaces.isEmpty()) {
            setRequesterDirection(ctx, null);
            return;
        }

        Direction current = getRequesterDirection(ctx);
        if (current == null || !inventoryFaces.contains(current)) {
            setRequesterDirection(ctx, inventoryFaces.getFirst());
        }
    }

    /** Common-tag wrenches keep their own use behavior (rotation/configuration) instead of opening the GUI. */
    private static final TagKey<Item> WRENCHES =
            TagKey.create(Registries.ITEM, ResourceId.in("c", "tools/wrench").toIdentifier());

    /**
     * Opens the requester GUI even when the player holds an item, mirroring vanilla chests.
     *
     * <p>Sneaking clicks pass through so block placement and other vanilla sneak-use behavior is
     * preserved, and wrench-like items pass through so their own use handlers (including the pipe's
     * wrench configuration path) keep working. Returning success here consumes the interaction
     * before the item is used, so the held item is never placed, consumed, or damaged.
     */
    @Override
    public InteractionResult onUseWithItem(PipeContext ctx, UseOnContext usage) {
        Player player = usage.getPlayer();
        if (player == null || player.isShiftKeyDown()) {
            return InteractionResult.PASS;
        }
        if (usage.getItemInHand().is(WRENCHES)) {
            return InteractionResult.PASS;
        }
        return onWrench(ctx, player);
    }

    @Override
    public InteractionResult onWrench(PipeContext ctx, Player player) {
        if (ctx.world().isClientSide()) {
            return InteractionResult.SUCCESS;
        }

        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.PASS;
        }

        Level world = ctx.world();
        BlockPos pos = ctx.pos();
        String moduleStateKey = ctx.moduleStateKey(this);
        serverPlayer.openMenu(new SimpleMenuProvider(
                (syncId, inventory, p) -> new RequesterScreenHandler(
                        syncId,
                        inventory,
                        world.getBlockEntity(pos) instanceof PipeBlockEntity entity ? entity : null,
                        moduleStateKey
                ),
                Component.translatable("screen.logistics.requester")
        ));
        return InteractionResult.SUCCESS;
    }

    @Override
    public @Nullable ResourceId getPipeArm(PipeContext ctx, Direction direction) {
        if (!isRequesterFace(ctx, direction)) {
            return null;
        }
        String suffix = ctx.isInventoryConnection(direction) ? "_feature_extended" : "_feature";
        return LogisticsPipe.model("requester_logistics_pipe" + suffix);
    }

    /**
     * Sends an item addressed to this pipe into the requester face, whatever other exits are open.
     * An inventory that refuses it is handled at the hand-off, like any other refused delivery.
     */
    @Override
    public RoutePlan route(PipeContext ctx, TravelingItem item, List<Direction> options) {
        if (!ctx.pos().equals(item.getDestination())) {
            return RoutePlan.pass();
        }
        Direction requesterDir = getRequesterDirection(ctx);
        if (requesterDir == null || !options.contains(requesterDir)) {
            return RoutePlan.pass();
        }
        NetDbg.out("[Requester @ {}] Routing {} x{} to inventory ({})",
                ctx.pos(), item.getStack().getItem(), item.getStack().getCount(), requesterDir);
        return RoutePlan.reroute(requesterDir);
    }

    /**
     * Process configured requests - check network availability and create ItemRequest objects.
     * Only processes one request per cycle to avoid flooding the network.
     */
    private void processRequests(PipeContext ctx) {
        ILogisticsNetwork network = NetworkRegistry.getOrCreateNetwork(ctx.world(), ctx.pos());
        if (network == null) {
            return;
        }

        List<RequestConfig> configs = getRequestConfigs(ctx);
        if (configs.isEmpty()) {
            return;
        }

        for (int i = 0; i < configs.size(); i++) {
            RequestConfig config = configs.get(i);
            if (config.itemId().isEmpty() || config.amount() <= 0) {
                continue;
            }

            ResourceId itemId = ResourceId.tryParse(config.itemId());
            if (itemId == null) {
                continue;
            }
            // MC 1.21.1: get() returns Item directly, not Optional<Holder<Item>>
            Item item = BuiltInRegistries.ITEM.get(itemId.toIdentifier());
            if (item == null) {
                continue;
            }

            ItemStack stack = new ItemStack(item);
            long alreadyOrdered = network.getOrderedAmountFor(ctx.pos(), stack);
            long needed = config.amount() - alreadyOrdered;

            long clamped = Math.min(needed, AUTO_REQUEST_AMOUNT);
            if (clamped > 0) {
                if (!network.consumeEnergy(RF_PER_REQUEST)) return;
                NetDbg.out("[Requester @ {}] Placed order for {}x{}", ctx.pos(), clamped, item);
                network.placeOrder(ItemStorageLookup.of(stack), clamped, ctx.pos());

                break; // Only process one request per cycle
            } else {
                NetDbg.out("[Requester @ {}] Slot {} skipped: need={}, pending={}", ctx.pos(), i, needed, alreadyOrdered);
            }
        }
    }

    /**
     * Get all configured requests from NBT.
     * @param ctx Pipe context
     * @return List of configured requests (empty if none)
     */
    public List<RequestConfig> getRequestConfigs(PipeContext ctx) {
        CompoundTag requests = ctx.getCompoundTag(this, REQUESTS);
        List<RequestConfig> configs = new ArrayList<>();

        for (int i = 0; i < MAX_REQUEST_SLOTS; i++) {
            String key = String.valueOf(i);
            if (!requests.contains(key)) {
                continue;
            }

            CompoundTag slotTag = NbtCompat.getCompoundOrEmpty(requests, key);
            String itemId = NbtCompat.getString(slotTag, "item", "");
            int amount = NbtCompat.getInt(slotTag, "amount", 0);

            if (!itemId.isEmpty() && amount > 0) {
                configs.add(new RequestConfig(itemId, amount));
            }
        }

        return configs;
    }

    @Override
    public void appendHud(PipeContext ctx, PipeHud hud) {
        List<ItemStack> stacks = getRequestConfigs(ctx).stream()
                .map(config -> ModuleHud.stack(config.itemId(), config.amount()))
                .filter(stack -> !stack.isEmpty())
                .toList();
        if (!stacks.isEmpty()) {
            hud.items(stacks);
        }
    }

    /**
     * Set a request configuration for a specific slot.
     * @param ctx Pipe context
     * @param slotIndex Request slot index (0-8)
     * @param itemId Item resource ID (empty to clear slot)
     * @param amount Amount to request (0 or negative to clear slot)
     */
    public void setRequestConfig(PipeContext ctx, int slotIndex, String itemId, int amount) {
        if (slotIndex < 0 || slotIndex >= MAX_REQUEST_SLOTS) {
            throw new IllegalArgumentException("Slot must be 0-" + (MAX_REQUEST_SLOTS - 1));
        }

        CompoundTag requests = ctx.getCompoundTag(this, REQUESTS);
        String key = String.valueOf(slotIndex);

        if (itemId.isEmpty() || amount <= 0) {
            requests.remove(key);
        } else {
            int clamped = Math.min(amount, AUTO_REQUEST_AMOUNT);
            CompoundTag slotTag = new CompoundTag();
            slotTag.putString("item", itemId);
            slotTag.putInt("amount", clamped);
            requests.put(key, slotTag);
        }

        if (!requests.isEmpty()) {
            ctx.putCompoundTag(this, REQUESTS, requests);
        } else {
            ctx.remove(this, REQUESTS);
        }

        ctx.markDirtyAndSync();
    }

    @Nullable
    private Direction getRequesterDirection(PipeContext ctx) {
        return DirectionSerializer.load(ctx, this, REQUESTER_DIRECTION);
    }

    private void setRequesterDirection(PipeContext ctx, @Nullable Direction direction) {
        DirectionSerializer.save(ctx, this, REQUESTER_DIRECTION, direction);
    }

    private boolean isRequesterFace(PipeContext ctx, Direction direction) {
        return getRequesterDirection(ctx) == direction;
    }

    @Override
    public boolean acceptsLowTierEnergyFrom(PipeContext ctx, Direction from) {
        // TODO(Phase 11): Accept energy for request costs
        return false;
    }

    /**
     * Additive/manual order — places {@code amount} as a new discrete order regardless of
     * what is already in-flight. Each call creates an independent request, so two calls
     * will result in two deliveries. Intended for GUI-triggered one-shot requests.
     *
     * <p>This differs from {@link #processRequests}, which is top-up ordering: it checks
     * how much is already ordered and only requests the shortfall to reach the slot target.
     * Do not consolidate the two — the distinct semantics are intentional.
     */
    public OrderRequestResult requestItem(PipeContext ctx, ItemStack stack, int amount) {
        if (ctx.world().isClientSide()) {
            return OrderRequestResult.simple(OrderRequestResult.Status.UNKNOWN_FAILURE);
        }
        if (amount <= 0 || amount > RequesterAmounts.maxRequest()) {
            return OrderRequestResult.simple(OrderRequestResult.Status.INVALID_AMOUNT);
        }

        ILogisticsNetwork network = NetworkRegistry.getOrCreateNetwork(ctx.world(), ctx.pos());
        if (network == null) {
            return OrderRequestResult.simple(OrderRequestResult.Status.UNKNOWN_FAILURE);
        }

        IItemKey key = ItemStorageLookup.of(stack);
        long available = network.getAvailableAmount(stack);
        if (available == 0) {
            NetDbg.out("[Requester @ {}] No supply found for {} (need={})", ctx.pos(), stack.getItem(), amount);
            sendOrderFailure(ctx, stack.getHoverName(), Component.translatable("message.logistics.order.failure.not_available"));
            return OrderRequestResult.simple(OrderRequestResult.Status.NO_SUPPLY);
        }
        if (available != Long.MAX_VALUE && available < amount) {
            sendOrderFailure(ctx, stack.getHoverName(), Component.translatable("message.logistics.order.failure.insufficient", available, amount));
            return new OrderRequestResult(
                    OrderRequestResult.Status.INSUFFICIENT_STOCK, null, available, List.of());
        }

        List<IItemKey> missing = network.getMissingIngredientsAfterQueuedOrders(key, amount);
        if (!missing.isEmpty()) {
            long orderable = network instanceof com.logistics.pipe.network.PipeNetwork pipeNetwork
                    ? pipeNetwork.maxOrderAmountAfterQueuedOrders(key, amount) : 0L;
            boolean craftable = network.getSupplyCapabilities().getOrDefault(
                    key, new com.logistics.core.lib.network.SupplyCapability(0, false)).craftable();
            if (!craftable && missing.size() == 1 && missing.getFirst().equals(key)) {
                sendOrderFailure(ctx, stack.getHoverName(), Component.translatable("message.logistics.order.failure.insufficient_pending", orderable, amount));
                return new OrderRequestResult(
                        OrderRequestResult.Status.INSUFFICIENT_STOCK, null, orderable, List.of());
            }
            net.minecraft.network.chat.MutableComponent missingNames = Component.empty();
            for (int i = 0; i < missing.size(); i++) {
                if (i > 0) missingNames.append(", ");
                missingNames.append(missing.get(i).toStack(1).getHoverName());
            }
            sendOrderFailure(ctx, stack.getHoverName(), Component.translatable("message.logistics.order.failure.missing_ingredients", missingNames));
            return new OrderRequestResult(
                    OrderRequestResult.Status.MISSING_INGREDIENTS, null, orderable,
                    missingQuantities(network, key, amount, missing));
        }

        if (!network.consumeEnergy(RF_PER_REQUEST)) {
            sendOrderFailure(ctx, stack.getHoverName(), Component.translatable("message.logistics.order.failure.insufficient_energy"));
            return OrderRequestResult.simple(OrderRequestResult.Status.INSUFFICIENT_ENERGY);
        }

        java.util.UUID orderId = network.placeOrder(key, amount, ctx.pos(), FulfillmentMode.FULL);
        return OrderRequestResult.accepted(orderId);
    }

    private List<OrderRequestResult.MissingItem> missingQuantities(
            ILogisticsNetwork network, IItemKey key, int amount, List<IItemKey> fallback) {
        if (network instanceof com.logistics.pipe.network.PipeNetwork pipeNetwork) {
            var preview = pipeNetwork.previewCraft(key, amount);
            List<OrderRequestResult.MissingItem> result = new ArrayList<>();
            for (var line : preview.missingLines()) {
                result.add(new OrderRequestResult.MissingItem(line.item().toStack(1), line.missing()));
            }
            if (!result.isEmpty()) return List.copyOf(result);
        }
        List<OrderRequestResult.MissingItem> result = new ArrayList<>();
        for (IItemKey missing : fallback) {
            result.add(new OrderRequestResult.MissingItem(missing.toStack(1), 1));
        }
        return List.copyOf(result);
    }

    /** Alerts nearby players that an order could not be filled, with the given reason. */
    private void sendOrderFailure(PipeContext ctx, Component itemName, Component reason) {
        sendAlert(ctx, Component.translatable("message.logistics.order.failure", itemName, reason));
    }

    private void sendAlert(PipeContext ctx, Component msg) {
        if (!(ctx.world() instanceof ServerLevel serverLevel)) return;
        double x = ctx.pos().getX(), y = ctx.pos().getY(), z = ctx.pos().getZ();
        for (ServerPlayer player : serverLevel.getPlayers(p -> p.distanceToSqr(x, y, z) < 64 * 64)) {
            player.sendSystemMessage(msg);
        }
    }

    /**
     * Configuration for a single request slot.
     * @param itemId Item resource ID (e.g., "minecraft:diamond")
     * @param amount Amount to request when available
     */
    public record RequestConfig(String itemId, int amount) {}
}
