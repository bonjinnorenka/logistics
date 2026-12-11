package com.logistics.gametest.network;

import com.logistics.LogisticsAutomation;
import com.logistics.LogisticsPipe;
import com.logistics.pipe.ChassisPipe;
import com.logistics.automation.macerator.MaceratorBlockEntity;
import com.logistics.core.lib.energy.IEnergyStorage;
import com.logistics.core.lib.network.FulfillmentMode;
import com.logistics.core.lib.network.OrderSnapshot;
import com.logistics.pipe.block.entity.PowerJunctionBlockEntity;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.modules.ProviderModule;
import com.logistics.pipe.modules.RequesterModule;
import com.logistics.pipe.modules.SinkModule;
import com.logistics.pipe.network.LogisticsWorldData;
import com.logistics.pipe.network.NetworkRegistry;
import com.logistics.pipe.network.PipeNetwork;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.pipe.item.ModuleItem;
import com.logistics.pipe.ui.ChassisInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.AABB;

import java.util.UUID;

/**
 * Shared network-integration GameTest bodies (see {@code common/build.gradle}). The original
 * Fabric test used Fabric's transfer API purely as test-setup plumbing (filling/counting a chest);
 * {@link #testProviderDeliversItemToRequester} below uses vanilla {@link ChestBlockEntity} access
 * instead, which behaves identically on both loaders.
 */
public class NetworkIntegrationGameTestBody {

    private static final int MACERATOR_INPUT_SLOT = 0;

    /** Place a filled Power Junction so the network can pay module energy costs. */
    private static void placeChargedPowerJunction(GameTestHelper context, BlockPos pos) {
        context.setBlock(pos, LogisticsPipe.BLOCK.POWER_JUNCTION);
        PowerJunctionBlockEntity junction = (PowerJunctionBlockEntity) context.getBlockEntity(pos);
        IEnergyStorage es = junction.energyStorage(null);
        long remaining = PowerJunctionBlockEntity.CAPACITY;
        while (remaining > 0) {
            long inserted = es.insert(remaining, false);
            if (inserted <= 0) break;
            remaining -= inserted;
        }
    }

    /** Total unextracted amount in the first chassis module's provider dispatch queue. */
    private static long providerQueueAmount(PipeBlockEntity chassis) {
        ChassisInventory inventory = new ChassisInventory(chassis);
        ItemStack installed = inventory.getItem(0);
        if (!(installed.getItem() instanceof ModuleItem moduleItem)) return 0;
        var module = moduleItem.createModule();
        CompoundTag state = chassis.existingModuleState(ChassisPipe.moduleStateKey(installed, module));
        if (state == null) return 0;
        long total = 0;
        ListTag queue = state.getList("dispatch_queue", Tag.TAG_COMPOUND);
        for (int i = 0; i < queue.size(); i++) {
            total += queue.getCompound(i).getLong("amount");
        }
        return total;
    }

    private static int travelingCount(GameTestHelper context, Item item, BlockPos... positions) {
        int total = 0;
        for (BlockPos pos : positions) {
            if (context.getLevel().getBlockEntity(context.absolutePos(pos)) instanceof PipeBlockEntity pipe) {
                total += pipe.getTravelingItems().stream()
                        .filter(traveling -> traveling.getStack().is(item))
                        .mapToInt(traveling -> traveling.getStack().getCount())
                        .sum();
            }
        }
        return total;
    }

    private static long looseCount(GameTestHelper context, Item item, BlockPos center, double radius) {
        AABB box = new AABB(context.absolutePos(center)).inflate(radius);
        return context.getLevel().getEntitiesOfClass(ItemEntity.class, box).stream()
                .filter(entity -> entity.getItem().is(item))
                .mapToInt(entity -> entity.getItem().getCount())
                .sum();
    }

    private static int chestCount(GameTestHelper context, BlockPos pos, Item item) {
        if (!(context.getLevel().getBlockEntity(context.absolutePos(pos)) instanceof ChestBlockEntity chest)) return 0;
        return chest.countItem(item);
    }

    /** Leave exactly one stack of item-specific space in slot zero. */
    private static void fillChestExceptFirst(ChestBlockEntity chest) {
        for (int slot = 1; slot < chest.getContainerSize(); slot++) {
            chest.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
        }
    }

    private static OrderSnapshot snapshotFor(PipeNetwork network, UUID orderId) {
        if (network == null || orderId == null) return null;
        for (OrderSnapshot snapshot : network.snapshotOrders(100, false)) {
            if (orderId.equals(snapshot.orderId())) return snapshot;
        }
        return null;
    }

    /**
     * Verifies that placing connected logistics pipes causes a PipeNetwork to form.
     *
     * <p>Layout (y=1): [basic_logistics_pipe] [basic_logistics_pipe] [basic_logistics_pipe]
     * After a few ticks (pipes tick and register with NetworkRegistry), all three positions
     * should belong to the same network.
     *
     * <p>Run in-game: /test run logistics-gametest.networkintegrationgametest.testlogisticsnetworkforms
     */
    public static void testLogisticsNetworkForms(GameTestHelper context) {
        BlockPos pos1 = new BlockPos(0, 1, 0);
        BlockPos pos2 = new BlockPos(1, 1, 0);
        BlockPos pos3 = new BlockPos(2, 1, 0);

        context.setBlock(pos1, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(pos2, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(pos3, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

        // Wait for pipes to tick and form their network (SinkModule re-syncs every 20 ticks)
        context.runAfterDelay(25, () -> {
            PipeNetwork net1 = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(pos1));
            PipeNetwork net2 = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(pos2));
            PipeNetwork net3 = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(pos3));

            if (net1 == null) {
                context.fail("No network found at pipe position 1 after 25 ticks");
                return;
            }
            if (net2 == null) {
                context.fail("No network found at pipe position 2 after 25 ticks");
                return;
            }
            if (net3 == null) {
                context.fail("No network found at pipe position 3 after 25 ticks");
                return;
            }
            if (net1 != net2 || net1 != net3) {
                context.fail("Connected pipes should all belong to the same network object, but got distinct instances");
                return;
            }
            context.succeed();
        });
    }

    /**
     * Verifies that an insertion pipe delivers an injected item to an adjacent chest.
     *
     * <p>Layout (y=1): [item_insertion_pipe] → [chest]
     * The InsertionModule prefers to route items toward adjacent inventories, so a diamond
     * injected from the west should arrive in the chest without any network or energy setup.
     *
     * <p>Run in-game: /test run logistics-gametest.networkintegrationgametest.testinsertionpipedeliverstochest
     */
    public static void testInsertionPipeDeliversToChest(GameTestHelper context) {
        BlockPos pipePos = new BlockPos(0, 1, 0);
        BlockPos chestPos = new BlockPos(1, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(pipePos, LogisticsPipe.BLOCK.ITEM_INSERTION_PIPE);

        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
        if (pipe == null) {
            context.fail("Insertion pipe should have a block entity");
            return;
        }

        // Inject from the west using forceAddItem (bypasses ingress check).
        // InsertionModule should route east into the chest.
        TravelingItem diamond = new TravelingItem(new ItemStack(Items.DIAMOND), Direction.WEST, 0.5f);
        boolean accepted = pipe.forceAddItem(diamond, Direction.WEST);
        if (!accepted) {
            context.fail("Insertion pipe should accept the injected diamond");
            return;
        }

        context.succeedWhen(() -> context.assertContainerContains(chestPos, Items.DIAMOND));
    }

    /**
     * Verifies that a basic logistics pipe (default-route sink) routes an incoming item to an
     * adjacent inventory.
     *
     * <p>Layout (y=1): [basic_logistics_pipe] → [chest]
     * The default-route flag must be enabled explicitly (it is off by default, matching the
     * in-game behaviour where a player must toggle it via the wrench GUI). Once enabled,
     * any item arriving at the pipe will be deposited into the adjacent chest.
     *
     * <p>Run in-game: /test run logistics-gametest.networkintegrationgametest.testbasicsinkdeliverstoadjacentchest
     */
    public static void testBasicSinkDeliveresToAdjacentChest(GameTestHelper context) {
        BlockPos sinkPos = new BlockPos(0, 1, 0);
        BlockPos chestPos = new BlockPos(1, 1, 0);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(sinkPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeChargedPowerJunction(context, sinkPos.above()); // power the network so routing can pay its cost

        PipeBlockEntity pipeEntity = (PipeBlockEntity) context.getBlockEntity(sinkPos);
        if (pipeEntity == null) {
            context.fail("Basic logistics pipe should have a block entity");
            return;
        }

        // Enable default route (off by default — must be toggled like a player would via wrench GUI).
        // This registers the pipe as a generic-interest sink so the NetworkRouterModule can route
        // items to it without a specific filter match.
        if (!(pipeEntity.getBlockState().getBlock() instanceof PipeBlock pipeBlock)) {
            throw new IllegalStateException("Block at sinkPos is not a PipeBlock");
        }
        if (pipeBlock.getPipe() == null) {
            throw new IllegalStateException("Pipe missing for block entity at sinkPos");
        }
        SinkModule sink = pipeBlock.getPipe().getModule(SinkModule.class, pipeEntity);
        if (sink == null) {
            throw new IllegalStateException("SinkModule missing from pipe at sinkPos");
        }
        PipeContext pipeCtx = pipeEntity.createContext();
        sink.setDefaultRoute(pipeCtx, true);

        // Wait 2 ticks for the connection cache to update so the SinkModule sets sinkDirection=EAST.
        context.runAfterDelay(2, () -> {
            PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(sinkPos);
            if (pipe == null) {
                context.fail("Basic logistics pipe should have a block entity");
                return;
            }

            // Inject from the west using forceAddItem (bypasses ingress check).
            // NetworkRouterModule routes to this pipe (default-route sink), then SinkModule
            // deposits the item into the adjacent chest.
            TravelingItem ingot = new TravelingItem(new ItemStack(Items.IRON_INGOT), Direction.WEST, 0.5f);
            boolean accepted = pipe.forceAddItem(ingot, Direction.WEST);
            if (!accepted) {
                context.fail("Basic logistics pipe should accept the force-injected iron ingot");
                return;
            }

            context.succeedWhen(() -> context.assertContainerContains(chestPos, Items.IRON_INGOT));
        });
    }

    /**
     * Regression test for the ghost-delivery lifecycle: a provider module carrying a persisted
     * dispatch queue must not resume physical extraction when neither the queued requester nor the
     * delivery order exists in the current network. Such a queue can be carried on a removed chassis
     * module and copied back into the chassis when the module is reinserted.
     */
    public static void testReinsertedProviderDoesNotDrainOrphanedDispatchQueue(GameTestHelper context) {
        BlockPos sourceChestPos = new BlockPos(0, 1, 0);
        BlockPos chassisPos = new BlockPos(1, 1, 0);

        context.setBlock(sourceChestPos, Blocks.CHEST);
        context.setBlock(chassisPos, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
        placeChargedPowerJunction(context, chassisPos.above());

        ChestBlockEntity sourceChest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
        if (sourceChest == null) {
            context.fail("Expected source chest block entity");
            return;
        }
        sourceChest.setItem(0, new ItemStack(Items.SPRUCE_LOG, 64));

        PipeBlockEntity chassis = (PipeBlockEntity) context.getBlockEntity(chassisPos);
        if (chassis == null) {
            context.fail("Chassis pipe should have a block entity");
            return;
        }

        ItemStack module = new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII);
        CompoundTag moduleState = new CompoundTag();
        moduleState.putString(ModuleItem.MODULE_ID_KEY, UUID.randomUUID().toString());

        BlockPos missingRequester = context.absolutePos(new BlockPos(5, 1, 0));
        CompoundTag queueEntry = new CompoundTag();
        queueEntry.putString("item", "minecraft:spruce_log");
        queueEntry.putLong("amount", 64L);
        queueEntry.putIntArray("requester", new int[] {
                missingRequester.getX(), missingRequester.getY(), missingRequester.getZ()});
        queueEntry.putString("delivery_id", UUID.randomUUID().toString());
        ListTag queue = new ListTag();
        queue.add(queueEntry);
        moduleState.put("dispatch_queue", queue);
        module.set(DataComponents.CUSTOM_DATA, CustomData.of(moduleState));

        new ChassisInventory(chassis).setItem(0, module);

        context.runAfterDelay(30, () -> {
            ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
            long remaining = 0;
            if (chest != null) {
                for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                    ItemStack stack = chest.getItem(slot);
                    if (stack.is(Items.SPRUCE_LOG)) remaining += stack.getCount();
                }
            }
            if (remaining != 64) {
                context.fail("Orphaned provider dispatch queue extracted " + (64 - remaining)
                        + " spruce logs even though its requester and order do not exist");
                return;
            }
            context.succeed();
        });
    }

    /** A replacement pipe at an old requester coordinate must not inherit that requester's orphaned work. */
    public static void testReplacementRequesterAtSameCoordinateDoesNotInheritOrphanedQueue(GameTestHelper context) {
        BlockPos sourceChestPos = new BlockPos(0, 1, 0);
        BlockPos chassisPos = new BlockPos(1, 1, 0);
        BlockPos replacementRequesterPos = new BlockPos(2, 1, 0);

        context.setBlock(sourceChestPos, Blocks.CHEST);
        context.setBlock(chassisPos, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
        context.setBlock(replacementRequesterPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeChargedPowerJunction(context, chassisPos.above());

        ChestBlockEntity sourceChest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
        PipeBlockEntity chassis = (PipeBlockEntity) context.getBlockEntity(chassisPos);
        if (sourceChest == null || chassis == null) {
            context.fail("Replacement-requester test setup is missing a block entity");
            return;
        }
        sourceChest.setItem(0, new ItemStack(Items.SPRUCE_LOG, 64));

        ItemStack module = new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII);
        CompoundTag moduleState = new CompoundTag();
        ListTag queue = new ListTag();
        CompoundTag queueEntry = new CompoundTag();
        queueEntry.putString("item", "minecraft:spruce_log");
        queueEntry.putLong("amount", 64L);
        BlockPos absoluteRequester = context.absolutePos(replacementRequesterPos);
        queueEntry.putIntArray("requester", new int[] {
                absoluteRequester.getX(), absoluteRequester.getY(), absoluteRequester.getZ()});
        queueEntry.putString("delivery_id", UUID.randomUUID().toString());
        queue.add(queueEntry);
        moduleState.put("dispatch_queue", queue);
        module.set(DataComponents.CUSTOM_DATA, CustomData.of(moduleState));
        new ChassisInventory(chassis).setItem(0, module);

        context.runAfterDelay(30, () -> {
            int remaining = sourceChest.countItem(Items.SPRUCE_LOG);
            if (remaining != 64) {
                context.fail("Replacement requester inherited orphaned extraction: " + (64 - remaining) + " spruce logs");
                return;
            }
            context.succeed();
        });
    }

    /**
     * End-to-end lifecycle: a live supplier order is committed to a chassis provider, the module is
     * removed before its queued stock is extracted, the supplier is removed, and the module is then
     * reinserted. The unextracted portion must not resume, while already physical cargo must remain
     * conserved and re-home to the default-route sink.
     */
    public static void testProviderModuleRemovalSupplierRemovalAndReinsertionLifecycle(GameTestHelper context) {
        BlockPos sourceChestPos = new BlockPos(0, 1, 0);
        BlockPos chassisPos = new BlockPos(1, 1, 0);
        BlockPos transportPos = new BlockPos(2, 1, 0);
        BlockPos supplierPos = new BlockPos(3, 1, 0);
        BlockPos destChestPos = new BlockPos(4, 1, 0);
        BlockPos defaultSinkPos = new BlockPos(2, 1, 1);
        BlockPos defaultChestPos = new BlockPos(2, 1, 2);

        context.setBlock(destChestPos, Blocks.CHEST);
        context.setBlock(defaultChestPos, Blocks.CHEST);
        context.setBlock(defaultSinkPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(supplierPos, LogisticsPipe.BLOCK.SUPPLIER_LOGISTICS_PIPE);
        context.setBlock(transportPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(chassisPos, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
        context.setBlock(sourceChestPos, Blocks.CHEST);
        placeChargedPowerJunction(context, transportPos.above());

        ChestBlockEntity sourceChest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
        PipeBlockEntity chassis = (PipeBlockEntity) context.getBlockEntity(chassisPos);
        PipeBlockEntity supplierEntity = (PipeBlockEntity) context.getBlockEntity(supplierPos);
        PipeBlockEntity defaultSinkEntity = (PipeBlockEntity) context.getBlockEntity(defaultSinkPos);
        if (sourceChest == null || chassis == null || supplierEntity == null || defaultSinkEntity == null) {
            context.fail("Lifecycle test setup is missing a block entity");
            return;
        }
        for (int slot = 0; slot < 8; slot++) {
            sourceChest.setItem(slot, new ItemStack(Items.DIAMOND, 64));
        }

        if (!(supplierEntity.getBlockState().getBlock() instanceof PipeBlock supplierBlock)
                || supplierBlock.getPipe() == null) {
            context.fail("Supplier pipe is not a logistics pipe");
            return;
        }
        com.logistics.pipe.modules.SupplierModule supplier =
                supplierBlock.getPipe().getModule(com.logistics.pipe.modules.SupplierModule.class, supplierEntity);
        if (supplier == null) {
            context.fail("SupplierModule missing from supplier pipe");
            return;
        }
        supplier.setSupplyConfig(supplierEntity.createContext(), 0, "minecraft:diamond", 512);

        if (!(defaultSinkEntity.getBlockState().getBlock() instanceof PipeBlock defaultSinkBlock)
                || defaultSinkBlock.getPipe() == null) {
            context.fail("Default sink is not a logistics pipe");
            return;
        }
        SinkModule defaultSink = defaultSinkBlock.getPipe().getModule(SinkModule.class, defaultSinkEntity);
        if (defaultSink == null) {
            context.fail("SinkModule missing from default sink pipe");
            return;
        }
        defaultSink.setDefaultRoute(defaultSinkEntity.createContext(), true);

        ChassisInventory inventory = new ChassisInventory(chassis);
        inventory.setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII));

        boolean[] removed = {false};
        boolean[] supplierRemoved = {false};
        boolean[] reinserted = {false};
        int[] ticksAfterRemoval = {0};
        int[] sourceAtRemoval = {-1};
        ItemStack[] removedModule = {ItemStack.EMPTY};

        context.onEachTick(() -> {
            if (!removed[0]) {
                ItemStack installed = inventory.getItem(0);
                if (!(installed.getItem() instanceof ModuleItem moduleItem)) return;
                var module = moduleItem.createModule();
                String stateKey = ChassisPipe.moduleStateKey(installed, module);
                CompoundTag state = chassis.existingModuleState(stateKey);
                if (state == null || !state.contains("dispatch_queue")) return;

                ItemStack outgoing = inventory.removeItem(0, 1);
                CustomData outgoingData = outgoing.get(DataComponents.CUSTOM_DATA);
                if (outgoingData != null && outgoingData.copyTag().contains("dispatch_queue")) {
                    context.fail("Removed provider module item still carries dispatch_queue runtime state");
                    return;
                }
                removedModule[0] = outgoing;
                sourceAtRemoval[0] = sourceChest.countItem(Items.DIAMOND);
                removed[0] = true;
                return;
            }

            ticksAfterRemoval[0]++;
            if (!supplierRemoved[0] && ticksAfterRemoval[0] >= 3) {
                context.setBlock(supplierPos, Blocks.AIR);
                supplierRemoved[0] = true;
            }
            if (!reinserted[0] && ticksAfterRemoval[0] >= 8) {
                inventory.setItem(0, removedModule[0]);
                reinserted[0] = true;
            }
        });

        context.runAfterDelay(130, () -> {
            if (!removed[0] || !supplierRemoved[0] || !reinserted[0]) {
                context.fail("Lifecycle did not reach removal/supplier-removal/reinsertion stages");
                return;
            }

            int sourceNow = sourceChest.countItem(Items.DIAMOND);
            if (sourceNow != sourceAtRemoval[0]) {
                context.fail("Reinserted provider extracted " + (sourceAtRemoval[0] - sourceNow)
                        + " diamonds after its supplier was removed");
                return;
            }

            ChestBlockEntity destChest = (ChestBlockEntity) context.getBlockEntity(destChestPos);
            ChestBlockEntity defaultChest = (ChestBlockEntity) context.getBlockEntity(defaultChestPos);
            int chests = sourceNow
                    + (destChest == null ? 0 : destChest.countItem(Items.DIAMOND))
                    + (defaultChest == null ? 0 : defaultChest.countItem(Items.DIAMOND));
            int traveling = 0;
            for (BlockPos pipePos : new BlockPos[] {chassisPos, transportPos, supplierPos, defaultSinkPos}) {
                if (context.getLevel().getBlockEntity(context.absolutePos(pipePos)) instanceof PipeBlockEntity pipe) {
                    traveling += pipe.getTravelingItems().stream()
                            .filter(item -> item.getStack().is(Items.DIAMOND))
                            .mapToInt(item -> item.getStack().getCount()).sum();
                }
            }
            AABB box = new AABB(context.absolutePos(transportPos)).inflate(6);
            long loose = context.getLevel().getEntitiesOfClass(ItemEntity.class, box).stream()
                    .filter(entity -> entity.getItem().is(Items.DIAMOND))
                    .mapToInt(entity -> entity.getItem().getCount()).sum();
            if (loose != 0 || chests + traveling != 512) {
                context.fail("Lifecycle conservation failed: chests=" + chests + ", traveling=" + traveling
                        + ", loose=" + loose + ", expectedTotal=512");
                return;
            }
            context.succeed();
        });
    }

    /**
     * A pre-fix module item may carry the same scale of orphaned execution state seen in the
     * affected world. Migration must strip that runtime state, preserve user configuration, and
     * never turn the stale promises into physical extraction.
     */
    public static void testLegacyProviderModuleMigratesWorldScaleDispatchQueue(GameTestHelper context) {
        BlockPos sourceChestPos = new BlockPos(0, 1, 0);
        BlockPos chassisPos = new BlockPos(1, 1, 0);

        context.setBlock(sourceChestPos, Blocks.CHEST);
        context.setBlock(chassisPos, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK2);
        placeChargedPowerJunction(context, chassisPos.above());

        ChestBlockEntity sourceChest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
        if (sourceChest == null) {
            context.fail("Expected source chest block entity");
            return;
        }
        sourceChest.setItem(0, new ItemStack(Items.SPRUCE_LOG, 64));

        PipeBlockEntity chassis = (PipeBlockEntity) context.getBlockEntity(chassisPos);
        if (chassis == null) {
            context.fail("Chassis pipe should have a block entity");
            return;
        }

        ItemStack module = new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE_MKII);
        CompoundTag moduleState = new CompoundTag();
        moduleState.putString(ModuleItem.MODULE_ID_KEY, UUID.randomUUID().toString());
        moduleState.putInt("mode", ProviderModule.ProviderMode.RESERVE.ordinal());

        ListTag queue = new ListTag();
        BlockPos missingRequester = context.absolutePos(new BlockPos(5, 1, 0));
        for (int i = 0; i < 1056; i++) {
            CompoundTag queueEntry = new CompoundTag();
            queueEntry.putString("item", "minecraft:spruce_log");
            queueEntry.putLong("amount", 64L);
            queueEntry.putIntArray("requester", new int[] {
                    missingRequester.getX(), missingRequester.getY(), missingRequester.getZ()});
            queueEntry.putString("delivery_id", UUID.randomUUID().toString());
            queue.add(queueEntry);
        }
        moduleState.put("dispatch_queue", queue);
        module.set(DataComponents.CUSTOM_DATA, CustomData.of(moduleState));

        ChassisInventory inventory = new ChassisInventory(chassis);
        inventory.setItem(0, module);

        context.runAfterDelay(30, () -> {
            ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
            long remaining = chest == null ? 0 : chest.countItem(Items.SPRUCE_LOG);
            if (remaining != 64) {
                context.fail("World-scale orphaned provider queue extracted " + (64 - remaining) + " spruce logs");
                return;
            }

            CustomData migrated = inventory.getItem(0).get(DataComponents.CUSTOM_DATA);
            if (migrated == null || migrated.copyTag().contains("dispatch_queue")) {
                context.fail("Migrated provider module item must not carry dispatch_queue runtime state");
                return;
            }
            if (migrated.copyTag().getInt("mode") != ProviderModule.ProviderMode.RESERVE.ordinal()) {
                context.fail("Provider mode configuration was lost during legacy migration");
                return;
            }

            AABB box = new AABB(context.absolutePos(chassisPos)).inflate(4);
            long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, box).stream()
                    .filter(entity -> entity.getItem().is(Items.SPRUCE_LOG))
                    .mapToInt(entity -> entity.getItem().getCount()).sum();
            if (dropped != 0) {
                context.fail("World-scale orphaned queue spawned " + dropped + " loose spruce logs");
                return;
            }
            context.succeed();
        });
    }

    /**
     * Ordered cargo whose original destination disappeared should fall back to a default-route
     * sink instead of being dropped. Ordered cargo is minted with a requester destination, so it
     * has never gone through the fresh-item sink lookup that the current re-homing logic assumes.
     */
    public static void testUnreachableOrderedCargoFallsBackToDefaultSink(GameTestHelper context) {
        BlockPos entryPos = new BlockPos(0, 1, 0);
        BlockPos sinkPos = new BlockPos(1, 1, 0);
        BlockPos sinkChestPos = new BlockPos(2, 1, 0);

        context.setBlock(sinkChestPos, Blocks.CHEST);
        context.setBlock(sinkPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(entryPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeChargedPowerJunction(context, entryPos.above());

        PipeBlockEntity sinkEntity = (PipeBlockEntity) context.getBlockEntity(sinkPos);
        if (sinkEntity == null) {
            context.fail("Sink pipe should have a block entity");
            return;
        }
        if (!(sinkEntity.getBlockState().getBlock() instanceof PipeBlock sinkBlock)
                || sinkBlock.getPipe() == null) {
            context.fail("Sink pipe is not a logistics pipe");
            return;
        }
        SinkModule sink = sinkBlock.getPipe().getModule(SinkModule.class, sinkEntity);
        if (sink == null) {
            context.fail("SinkModule missing from sink pipe");
            return;
        }
        sink.setDefaultRoute(sinkEntity.createContext(), true);

        context.runAfterDelay(25, () -> {
            PipeBlockEntity entryPipe = (PipeBlockEntity) context.getBlockEntity(entryPos);
            if (entryPipe == null) {
                context.fail("Entry pipe should have a block entity");
                return;
            }

            BlockPos missingDestination = context.absolutePos(new BlockPos(6, 1, 0));
            TravelingItem cargo = new TravelingItem(
                    new ItemStack(Items.SPRUCE_LOG, 16), Direction.WEST, 0.5f, missingDestination);
            cargo.setDeliveryId(UUID.randomUUID());
            if (!entryPipe.forceAddItem(cargo, Direction.WEST)) {
                context.fail("Entry pipe should accept the injected cargo");
                return;
            }

            context.runAfterDelay(70, () -> {
                try {
                    ChestBlockEntity deliveredChest = (ChestBlockEntity) context.getBlockEntity(sinkChestPos);
                    int traveling = 0;
                    for (BlockPos pipePos : new BlockPos[] {entryPos, sinkPos}) {
                        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
                        if (pipe != null) {
                            traveling += pipe.getTravelingItems().stream()
                                    .mapToInt(item -> item.getStack().getCount()).sum();
                        }
                    }
                    AABB conservationBox = new AABB(context.absolutePos(entryPos)).inflate(4);
                    long loose = context.getLevel().getEntitiesOfClass(ItemEntity.class, conservationBox).stream()
                            .filter(entity -> entity.getItem().is(Items.SPRUCE_LOG))
                            .mapToInt(entity -> entity.getItem().getCount()).sum();
                    context.assertTrue(deliveredChest != null && deliveredChest.countItem(Items.SPRUCE_LOG) == 16
                                    && traveling == 0 && loose == 0,
                            "Default sink should conserve exactly 16 spruce logs");
                    context.succeed();
                } catch (GameTestAssertException ignored) {
                    PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(entryPos));
                    StringBuilder details = new StringBuilder();
                    details.append("network=").append(network != null);
                    if (network != null) {
                        details.append(" sinkChoice=").append(network.findSinkFor(new ItemStack(Items.SPRUCE_LOG), context.absolutePos(entryPos)));
                    }
                    for (BlockPos pipePos : new BlockPos[] {entryPos, sinkPos}) {
                        PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pipePos);
                        details.append(" pipe").append(pipePos.getX()).append("=");
                        if (pipe == null) {
                            details.append("missing");
                        } else {
                            for (TravelingItem item : pipe.getTravelingItems()) {
                                details.append('[').append(item.getStack().getCount()).append('x')
                                        .append(" dir=").append(item.getDirection())
                                        .append(" dest=").append(item.getDestination())
                                        .append(" progress=").append(item.getProgress()).append(']');
                            }
                        }
                    }
                    AABB box = new AABB(context.absolutePos(entryPos)).inflate(4);
                    long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, box).stream()
                            .filter(entity -> entity.getItem().is(Items.SPRUCE_LOG))
                            .mapToInt(entity -> entity.getItem().getCount()).sum();
                    details.append(" dropped=").append(dropped);
                    ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(sinkChestPos);
                    int chestCount = 0;
                    if (chest != null) {
                        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
                            ItemStack stack = chest.getItem(slot);
                            if (stack.is(Items.SPRUCE_LOG)) chestCount += stack.getCount();
                        }
                    }
                    details.append(" chest=").append(chestCount);
                    PipeBlockEntity sinkPipe = (PipeBlockEntity) context.getBlockEntity(sinkPos);
                    if (sinkPipe != null) {
                        details.append(" sinkFace=").append(sink.unloadFace(sinkPipe.createContext()))
                                .append(" eastType=").append(sinkPipe.getCachedConnectionType(Direction.EAST))
                                .append(" westType=").append(sinkPipe.getCachedConnectionType(Direction.WEST));
                    }
                    context.fail("Ordered cargo did not reach the default sink: " + details);
                }
            });
        });
    }


    /**
     * Two provider-backed warehouses, each with its supplier on a separate pipe attached to the same
     * chest. Warehouse B has 68 iron and maintains 64, so warehouse A may receive only the 4-item
     * surplus. Before purpose/floor-aware routing this drained B to 4 iron, after which B ordered
     * replenishment back from A and the pair circulated stock indefinitely.
     */
    public static void testMaintenanceWarehousesTransferOnlySurplusAcrossSeparatePipes(GameTestHelper context) {
        BlockPos chestA = new BlockPos(1, 1, 1);
        BlockPos providerA = new BlockPos(0, 1, 1);
        BlockPos supplierA = new BlockPos(1, 1, 0);
        BlockPos connectorA = new BlockPos(0, 1, 0);
        BlockPos chestB = new BlockPos(3, 1, 1);
        BlockPos providerB = new BlockPos(4, 1, 1);
        BlockPos supplierB = new BlockPos(3, 1, 0);
        BlockPos connectorB = new BlockPos(4, 1, 0);
        BlockPos bridge = new BlockPos(2, 1, 0);

        // Configure the suppliers while their pipe segments are still isolated. This mirrors normal
        // gameplay (configuration of existing pipes) and lets the later pipe-line merge carry both
        // maintenance registrations instead of racing the first post-placement supplier tick.
        context.setBlock(chestA, Blocks.CHEST);
        context.setBlock(chestB, Blocks.CHEST);
        context.setBlock(supplierA, LogisticsPipe.BLOCK.SUPPLIER_LOGISTICS_PIPE);
        context.setBlock(supplierB, LogisticsPipe.BLOCK.SUPPLIER_LOGISTICS_PIPE);

        ChestBlockEntity inventoryA = (ChestBlockEntity) context.getBlockEntity(chestA);
        ChestBlockEntity inventoryB = (ChestBlockEntity) context.getBlockEntity(chestB);
        PipeBlockEntity supplierEntityA = (PipeBlockEntity) context.getBlockEntity(supplierA);
        PipeBlockEntity supplierEntityB = (PipeBlockEntity) context.getBlockEntity(supplierB);
        if (inventoryA == null || inventoryB == null || supplierEntityA == null || supplierEntityB == null) {
            context.fail("maintenance warehouse setup is missing a block entity");
            return;
        }

        configureIronMaintenanceSupplier(context, supplierEntityA);
        configureIronMaintenanceSupplier(context, supplierEntityB);

        context.setBlock(providerA, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK1);
        context.setBlock(providerB, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK1);
        context.setBlock(connectorA, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(connectorB, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(bridge, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        placeChargedPowerJunction(context, new BlockPos(2, 2, 0));
        PipeBlockEntity providerEntityA = (PipeBlockEntity) context.getBlockEntity(providerA);
        PipeBlockEntity providerEntityB = (PipeBlockEntity) context.getBlockEntity(providerB);
        if (providerEntityA == null || providerEntityB == null) {
            context.fail("maintenance warehouse setup is missing a provider after placement");
            return;
        }

        inventoryB.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
        inventoryB.setItem(1, new ItemStack(Items.IRON_INGOT, 4));
        new ChassisInventory(providerEntityA).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE));
        new ChassisInventory(providerEntityB).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE));

        int[] stableTicks = {0};
        boolean[] succeeded = {false};
        context.onEachTick(() -> {
            int inA = inventoryA.countItem(Items.IRON_INGOT);
            int inB = inventoryB.countItem(Items.IRON_INGOT);
            if (inA == 4 && inB == 64) {
                stableTicks[0]++;
                if (stableTicks[0] >= 20 && !succeeded[0]) {
                    succeeded[0] = true;
                    context.succeed();
                }
            } else {
                stableTicks[0] = 0;
            }
        });
        context.runAfterDelay(200, () -> {
            if (!succeeded[0]) {
                context.fail("maintenance transfer did not settle at exactly warehouse A=4, warehouse B=64: A="
                        + inventoryA.countItem(Items.IRON_INGOT) + ", B="
                        + inventoryB.countItem(Items.IRON_INGOT) + ", inTransit="
                        + travelingCount(context, Items.IRON_INGOT,
                                providerA, providerB, supplierA, supplierB, connectorA, connectorB, bridge)
                        + ", loose=" + looseCount(context, Items.IRON_INGOT, bridge, 5.0));
            }
        });
    }

    private static void configureIronMaintenanceSupplier(GameTestHelper context, PipeBlockEntity entity) {
        if (!(entity.getBlockState().getBlock() instanceof PipeBlock pipeBlock) || pipeBlock.getPipe() == null) {
            context.fail("supplier pipe is not a logistics pipe");
            return;
        }
        com.logistics.pipe.modules.SupplierModule supplier =
                pipeBlock.getPipe().getModule(com.logistics.pipe.modules.SupplierModule.class, entity);
        if (supplier == null) {
            context.fail("SupplierModule missing from supplier pipe");
            return;
        }
        supplier.setSupplyConfig(entity.createContext(), 0, "minecraft:iron_ingot", 64);
    }

    private record SplitReconciliationLayout(
            BlockPos sourceOne,
            BlockPos providerOne,
            BlockPos transport,
            BlockPos bridge,
            BlockPos providerTwo,
            BlockPos supplier,
            BlockPos destChest,
            BlockPos sourceTwo,
            BlockPos fallbackPipe,
            BlockPos fallbackChest,
            PipeBlockEntity chassisOne,
            PipeBlockEntity chassisTwo) {}

    /** Build a provider and supplier lane whose middle bridge can isolate the two halves. */
    private static SplitReconciliationLayout buildSplitReconciliationLayout(GameTestHelper context) {
        BlockPos sourceOne = new BlockPos(0, 1, 0);
        BlockPos providerOne = new BlockPos(1, 1, 0);
        BlockPos transport = new BlockPos(2, 1, 0);
        BlockPos bridge = new BlockPos(3, 1, 0);
        BlockPos providerTwo = new BlockPos(4, 1, 0);
        BlockPos supplier = new BlockPos(5, 1, 0);
        BlockPos destChest = new BlockPos(6, 1, 0);
        BlockPos sourceTwo = new BlockPos(4, 1, 1);
        BlockPos fallbackPipe = new BlockPos(2, 1, 1);
        BlockPos fallbackChest = new BlockPos(2, 1, 2);

        context.setBlock(destChest, Blocks.CHEST);
        context.setBlock(fallbackChest, Blocks.CHEST);
        context.setBlock(fallbackPipe, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(supplier, LogisticsPipe.BLOCK.SUPPLIER_LOGISTICS_PIPE);
        context.setBlock(providerTwo, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK1);
        context.setBlock(bridge, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(transport, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(providerOne, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK1);
        context.setBlock(sourceTwo, Blocks.CHEST);
        context.setBlock(sourceOne, Blocks.CHEST);

        ChestBlockEntity sourceChestOne = (ChestBlockEntity) context.getBlockEntity(sourceOne);
        ChestBlockEntity sourceChestTwo = (ChestBlockEntity) context.getBlockEntity(sourceTwo);
        ChestBlockEntity destination = (ChestBlockEntity) context.getBlockEntity(destChest);
        PipeBlockEntity chassisOne = (PipeBlockEntity) context.getBlockEntity(providerOne);
        PipeBlockEntity chassisTwo = (PipeBlockEntity) context.getBlockEntity(providerTwo);
        PipeBlockEntity supplierEntity = (PipeBlockEntity) context.getBlockEntity(supplier);
        PipeBlockEntity fallbackEntity = (PipeBlockEntity) context.getBlockEntity(fallbackPipe);
        if (sourceChestOne == null || sourceChestTwo == null || destination == null || chassisOne == null
                || chassisTwo == null || supplierEntity == null || fallbackEntity == null) {
            context.fail("Split reconciliation setup is missing a block entity");
            return null;
        }
        sourceChestOne.setItem(0, new ItemStack(Items.DIAMOND, 64));
        sourceChestTwo.setItem(0, new ItemStack(Items.DIAMOND, 64));
        fillChestExceptFirst(destination);

        if (!(supplierEntity.getBlockState().getBlock() instanceof PipeBlock supplierBlock)
                || supplierBlock.getPipe() == null) {
            context.fail("Supplier pipe is not a logistics pipe");
            return null;
        }
        com.logistics.pipe.modules.SupplierModule supplierModule =
                supplierBlock.getPipe().getModule(com.logistics.pipe.modules.SupplierModule.class, supplierEntity);
        if (supplierModule == null) {
            context.fail("SupplierModule missing from supplier pipe");
            return null;
        }
        PipeContext supplierCtx = supplierEntity.createContext();
        supplierModule.setMode(supplierCtx, com.logistics.pipe.modules.SupplierModule.SupplyMode.INFINITE);
        supplierModule.setSupplyConfig(supplierCtx, 0, "minecraft:diamond", 64);

        if (!(fallbackEntity.getBlockState().getBlock() instanceof PipeBlock fallbackBlock)
                || fallbackBlock.getPipe() == null) {
            context.fail("Fallback pipe is not a logistics pipe");
            return null;
        }
        SinkModule fallbackSink = fallbackBlock.getPipe().getModule(SinkModule.class, fallbackEntity);
        if (fallbackSink == null) {
            context.fail("SinkModule missing from fallback pipe");
            return null;
        }
        fallbackSink.setDefaultRoute(fallbackEntity.createContext(), true);

        new ChassisInventory(chassisOne).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE));
        return new SplitReconciliationLayout(sourceOne, providerOne, transport, bridge, providerTwo, supplier,
                destChest, sourceTwo, fallbackPipe, fallbackChest, chassisOne, chassisTwo);
    }

    private static long openAmountForRequester(PipeNetwork network, BlockPos requester) {
        if (network == null) return 0;
        long total = 0;
        for (OrderSnapshot snapshot : network.snapshotOrders(100, false)) {
            if (requester.equals(snapshot.requester())) {
                total += snapshot.queued() + snapshot.inTransit();
            }
        }
        return total;
    }

    /**
     * Shared split reconciliation scenario. When {@code waitForPhysicalExtraction} is true the bridge
     * is broken only after the first physical packet exists, leaving both physical cargo and an
     * unextracted provider queue; otherwise the split happens while the whole accepted order is still
     * unextracted provider state.
     */
    private static void runSplitReconciliationScenario(GameTestHelper context, boolean waitForPhysicalExtraction) {
        runSplitReconciliationScenario(context, waitForPhysicalExtraction, false);
    }

    private static void runSplitReconciliationScenario(GameTestHelper context, boolean waitForPhysicalExtraction,
            boolean detachProviderAfterSplit) {
        SplitReconciliationLayout layout = buildSplitReconciliationLayout(context);
        if (layout == null) return;
        BlockPos absoluteSupplier = context.absolutePos(layout.supplier());

        UUID[] orderId = {null};
        boolean[] split = {false};
        boolean[] replacementInserted = {false};
        boolean[] rejoined = {false};
        long[] queueAtSplit = {0};

        // Keep the network unpowered during the supplier's first automatic scan, then power both
        // halves just before the controlled order so INFINITE cannot create an earlier duplicate.
        context.runAfterDelay(29, () -> {
            placeChargedPowerJunction(context, layout.transport().above());
            placeChargedPowerJunction(context, layout.providerTwo().above());
        });

        context.runAfterDelay(30, () -> {
            PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(layout.providerOne()));
            if (network == null) {
                context.fail("Initial split reconciliation network did not form");
                return;
            }
            orderId[0] = network.placeOrder(ItemStorageLookup.of(new ItemStack(Items.DIAMOND)),
                    64, absoluteSupplier, FulfillmentMode.PARTIAL);
            network.tick(context.getLevel().getGameTime());
            if (providerQueueAmount(layout.chassisOne()) != 64) {
                context.fail("Provider did not accept the controlled 64-item dispatch before the split");
                return;
            }
            if (!waitForPhysicalExtraction) {
                queueAtSplit[0] = 64;
                context.setBlock(layout.bridge(), Blocks.AIR);
                if (detachProviderAfterSplit) {
                    new ChassisInventory(layout.chassisOne()).setItem(0, ItemStack.EMPTY);
                }
                split[0] = true;
            }
        });

        context.onEachTick(() -> {
            if (orderId[0] == null) return;
            if (waitForPhysicalExtraction && !split[0]) {
                int physical = travelingCount(context, Items.DIAMOND, layout.providerOne(), layout.transport());
                if (physical > 0) {
                    queueAtSplit[0] = providerQueueAmount(layout.chassisOne());
                    context.setBlock(layout.bridge(), Blocks.AIR);
                    split[0] = true;
                }
                return;
            }

            if (!split[0] || replacementInserted[0]) {
                if (replacementInserted[0] && !rejoined[0]) {
                    int delivered = chestCount(context, layout.destChest(), Items.DIAMOND);
                    if (delivered > 0 && delivered < 64) {
                        context.setBlock(layout.bridge(), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
                        rejoined[0] = true;
                    }
                }
                return;
            }

            if (providerQueueAmount(layout.chassisOne()) != 0) return;
            PipeNetwork requesterNetwork = NetworkRegistry.getNetwork(context.getLevel(), absoluteSupplier);
            OrderSnapshot original = snapshotFor(requesterNetwork, orderId[0]);
            if (original != null && original.queued() == queueAtSplit[0]
                    && openAmountForRequester(requesterNetwork, absoluteSupplier) == 64) {
                new ChassisInventory(layout.chassisTwo()).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE));
                replacementInserted[0] = true;
            }
        });

        context.runAfterDelay(220, () -> {
            if (!split[0]) {
                context.fail("Split scenario never reached the controlled bridge split");
                return;
            }
            if (!replacementInserted[0]) {
                OrderSnapshot original = snapshotFor(
                        NetworkRegistry.getNetwork(context.getLevel(), absoluteSupplier), orderId[0]);
                context.fail("Unextracted cross-component dispatch was not returned to the requester network: "
                        + (original == null ? "order missing" : "queued=" + original.queued()
                        + ", inTransit=" + original.inTransit()) + ", expectedQueued=" + queueAtSplit[0]);
                return;
            }

            int delivered = chestCount(context, layout.destChest(), Items.DIAMOND);
            int sourceItems = chestCount(context, layout.sourceOne(), Items.DIAMOND)
                    + chestCount(context, layout.sourceTwo(), Items.DIAMOND);
            int fallbackItems = chestCount(context, layout.fallbackChest(), Items.DIAMOND);
            int traveling = travelingCount(context, Items.DIAMOND, layout.providerOne(), layout.transport(),
                    layout.bridge(), layout.providerTwo(), layout.supplier(), layout.fallbackPipe());
            long loose = looseCount(context, Items.DIAMOND, layout.transport(), 8);
            PipeNetwork mergedProvider = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(layout.providerOne()));
            PipeNetwork mergedRequester = NetworkRegistry.getNetwork(context.getLevel(), absoluteSupplier);
            long open = openAmountForRequester(mergedRequester, absoluteSupplier);
            long ordered = mergedRequester == null ? -1 : mergedRequester.getOrderedAmountFor(
                    absoluteSupplier, new ItemStack(Items.DIAMOND));
            long conserved = delivered + sourceItems + fallbackItems + traveling + loose;

            if (!rejoined[0] || mergedProvider == null || mergedProvider != mergedRequester) {
                context.fail("Split network did not rejoin while replenishment was in progress");
                return;
            }
            if (delivered != 64 || open != 0 || ordered != 0) {
                context.fail("Split replenishment did not settle: delivered=" + delivered
                        + ", open=" + open + ", ordered=" + ordered);
                return;
            }
            if (traveling != 0 || loose != 0 || conserved != 128) {
                context.fail("Split conservation failed: delivered=" + delivered + ", sources=" + sourceItems
                        + ", fallback=" + fallbackItems + ", traveling=" + traveling + ", loose=" + loose
                        + ", total=" + conserved);
                return;
            }
            long expectedFallback = waitForPhysicalExtraction ? 64 - queueAtSplit[0] : 0;
            if (fallbackItems != expectedFallback) {
                context.fail("Physical cargo and unextracted dispatch were conflated: fallback=" + fallbackItems
                        + ", expectedPhysical=" + expectedFallback + ", unextractedAtSplit=" + queueAtSplit[0]);
                return;
            }
            context.succeed();
        });
    }

    /**
     * Destroying a pipe that physically carries ordered cargo must settle that cargo's in-flight
     * amount before the item entity is dropped. The unextracted provider queue remains separate and
     * is reallocated through the surviving requester-side network after the split.
     */
    public static void testPipeRemovalSettlesInTransitOrderAndReorders(GameTestHelper context) {
        SplitReconciliationLayout layout = buildSplitReconciliationLayout(context);
        if (layout == null) return;
        BlockPos absoluteSupplier = context.absolutePos(layout.supplier());

        UUID[] orderId = {null};
        boolean[] destroyed = {false};
        boolean[] replacementInserted = {false};
        boolean[] rejoined = {false};
        int[] droppedAtRemoval = {0};

        context.runAfterDelay(29, () -> {
            placeChargedPowerJunction(context, layout.transport().above());
            placeChargedPowerJunction(context, layout.providerTwo().above());
        });
        context.runAfterDelay(30, () -> {
            PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(layout.providerOne()));
            if (network == null) {
                context.fail("Pipe-removal test network did not form");
                return;
            }
            orderId[0] = network.placeOrder(ItemStorageLookup.of(new ItemStack(Items.DIAMOND)),
                    64, absoluteSupplier, FulfillmentMode.PARTIAL);
            network.tick(context.getLevel().getGameTime());
            if (providerQueueAmount(layout.chassisOne()) != 64) {
                context.fail("Provider did not accept the controlled pipe-removal dispatch");
            }
        });

        context.onEachTick(() -> {
            if (orderId[0] == null) return;
            if (!destroyed[0]) {
                int inMiddlePipe = travelingCount(context, Items.DIAMOND, layout.transport());
                if (inMiddlePipe > 0) {
                    droppedAtRemoval[0] = inMiddlePipe;
                    context.setBlock(layout.transport(), Blocks.AIR);
                    destroyed[0] = true;
                }
                return;
            }

            if (!replacementInserted[0]) {
                PipeNetwork requesterNetwork = NetworkRegistry.getNetwork(context.getLevel(), absoluteSupplier);
                OrderSnapshot original = snapshotFor(requesterNetwork, orderId[0]);
                if (providerQueueAmount(layout.chassisOne()) == 0 && original != null
                        && original.queued() == 64 - droppedAtRemoval[0]
                        && openAmountForRequester(requesterNetwork, absoluteSupplier) == 64) {
                    new ChassisInventory(layout.chassisTwo()).setItem(0, new ItemStack(LogisticsPipe.ITEM.PROVIDER_MODULE));
                    replacementInserted[0] = true;
                }
                return;
            }

            if (!rejoined[0] && chestCount(context, layout.destChest(), Items.DIAMOND) > 0) {
                context.setBlock(layout.transport(), LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
                rejoined[0] = true;
            }
        });

        context.runAfterDelay(220, () -> {
            if (!destroyed[0]) {
                context.fail("Ordered cargo never entered the middle pipe scheduled for removal");
                return;
            }
            if (!replacementInserted[0]) {
                PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), absoluteSupplier);
                OrderSnapshot original = snapshotFor(network, orderId[0]);
                context.fail("Pipe removal did not release and reorder the dropped in-transit amount: "
                        + (original == null ? "order missing" : "queued=" + original.queued()
                        + ", inTransit=" + original.inTransit())
                        + ", droppedAtRemoval=" + droppedAtRemoval[0]);
                return;
            }

            int delivered = chestCount(context, layout.destChest(), Items.DIAMOND);
            int sourceItems = chestCount(context, layout.sourceOne(), Items.DIAMOND)
                    + chestCount(context, layout.sourceTwo(), Items.DIAMOND);
            int fallbackItems = chestCount(context, layout.fallbackChest(), Items.DIAMOND);
            int traveling = travelingCount(context, Items.DIAMOND, layout.providerOne(), layout.transport(),
                    layout.bridge(), layout.providerTwo(), layout.supplier(), layout.fallbackPipe());
            long loose = looseCount(context, Items.DIAMOND, layout.transport(), 8);
            PipeNetwork mergedProvider = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(layout.providerOne()));
            PipeNetwork mergedRequester = NetworkRegistry.getNetwork(context.getLevel(), absoluteSupplier);
            long open = openAmountForRequester(mergedRequester, absoluteSupplier);
            long ordered = mergedRequester == null ? -1 : mergedRequester.getOrderedAmountFor(
                    absoluteSupplier, new ItemStack(Items.DIAMOND));
            long conserved = delivered + sourceItems + fallbackItems + traveling + loose;
            boolean originalActive = LogisticsWorldData.activeOrderSnapshot(context.getLevel()).stream()
                    .anyMatch(order -> order.orderId().equals(orderId[0]));

            if (!rejoined[0] || mergedProvider == null || mergedProvider != mergedRequester) {
                context.fail("Pipe-removal network did not rejoin after replacement");
                return;
            }
            if (delivered != 64 || open != 0 || ordered != 0 || originalActive
                    || !LogisticsWorldData.isTerminalOrder(context.getLevel(), orderId[0])) {
                context.fail("Pipe-removal order accounting did not settle: delivered=" + delivered
                        + ", open=" + open + ", ordered=" + ordered + ", originalActiveInLedger=" + originalActive
                        + ", originalTerminal=" + LogisticsWorldData.isTerminalOrder(context.getLevel(), orderId[0]));
                return;
            }
            if (traveling != 0 || loose != droppedAtRemoval[0] || conserved != 128) {
                context.fail("Pipe-removal conservation failed: delivered=" + delivered + ", sources=" + sourceItems
                        + ", fallback=" + fallbackItems + ", traveling=" + traveling + ", loose=" + loose
                        + ", droppedAtRemoval=" + droppedAtRemoval[0] + ", total=" + conserved);
                return;
            }
            context.succeed();
        });
    }

    /** A split must return a wholly unextracted cross-component provider queue to the requester network. */
    public static void testSplitReturnsUnextractedCrossComponentDispatch(GameTestHelper context) {
        runSplitReconciliationScenario(context, false);
    }

    /** A split must settle physical cargo and unextracted provider queue state independently. */
    public static void testSplitReconcilesPartiallyExtractedCrossComponentDispatch(GameTestHelper context) {
        runSplitReconciliationScenario(context, true);
    }

    /** Detaching a split-off provider must still return its unextracted queue to the requester network. */
    public static void testSplitProviderDetachReturnsCrossComponentDispatch(GameTestHelper context) {
        runSplitReconciliationScenario(context, false, true);
    }

    /**
     * Verifies that the logistics network can be split and re-formed.
     *
     * <p>Layout (y=1): [basic_logistics_pipe] [basic_logistics_pipe] [basic_logistics_pipe]
     * After the initial network forms, the middle pipe is removed (network splits into two),
     * then replaced (network merges back into one). The final state should be a single network.
     *
     * <p>Run in-game: /test run logistics-gametest.networkintegrationgametest.testnetworksplitsandrejoins
     */
    public static void testNetworkSplitsAndRejoins(GameTestHelper context) {
        BlockPos pos1 = new BlockPos(0, 1, 0);
        BlockPos pos2 = new BlockPos(1, 1, 0);
        BlockPos pos3 = new BlockPos(2, 1, 0);

        context.setBlock(pos1, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(pos2, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(pos3, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

        // Let the initial network form, then remove the middle pipe
        context.runAfterDelay(25, () -> {
            PipeNetwork initialNet = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(pos1));
            if (initialNet == null) {
                context.fail("Initial network should have formed by tick 25");
                return;
            }
            // Remove the middle pipe to split the network into two isolated segments
            context.setBlock(pos2, Blocks.AIR);
        });

        // Re-place the middle pipe to trigger a network merge
        context.runAfterDelay(50, () ->
                context.setBlock(pos2, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE));

        // After enough time for re-sync (SinkModule syncs every 20 ticks), the three pipes
        // should all belong to the same network again
        context.runAfterDelay(80, () -> {
            PipeNetwork net1 = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(pos1));
            PipeNetwork net3 = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(pos3));

            if (net1 == null || net3 == null) {
                context.fail("Pipes at pos1 and pos3 should both have a network after rejoining");
                return;
            }
            if (net1 != net3) {
                context.fail("pos1 and pos3 should be in the same network after the middle pipe was restored, but got distinct network instances");
                return;
            }
            context.succeed();
        });
    }

    /**
     * Verifies the end-to-end provider→requester delivery flow.
     *
     * <p>A provider pipe scans a source chest and registers supply; a requester pipe is
     * configured to request 4 diamonds; the network dispatches the order; the provider
     * extracts the items and injects them into the pipe; they travel through the transport
     * pipe and arrive in the destination chest.
     *
     * <p>Timing: provider scans at tick 6, requester fires at tick 20, provider drains
     * dispatch queue at tick 24, items arrive in dest chest around tick 40.
     *
     * <p>Layout (y=1):
     * [source_chest] ← [provider_pipe] → [transport_pipe] → [requester_pipe] → [dest_chest]
     *   (0,1,0)            (1,1,0)           (2,1,0)             (3,1,0)          (4,1,0)
     *
     * <p>Run in-game: /test run logistics-gametest.networkintegrationgametest.testproviderdeliversitemtorequester
     */
    public static void testProviderDeliversItemToRequester(GameTestHelper context) {
        BlockPos sourceChestPos = new BlockPos(0, 1, 0);
        BlockPos providerPos = new BlockPos(1, 1, 0);
        BlockPos transportPos = new BlockPos(2, 1, 0);
        BlockPos requesterPos = new BlockPos(3, 1, 0);
        BlockPos destChestPos = new BlockPos(4, 1, 0);

        // Place dest chest first so the requester auto-selects EAST toward it on placement
        context.setBlock(destChestPos, Blocks.CHEST);
        context.setBlock(requesterPos, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(transportPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(providerPos, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(sourceChestPos, Blocks.CHEST);
        placeChargedPowerJunction(context, transportPos.above()); // power the network so modules can pay their costs

        // Pre-fill source chest with 4 diamonds
        ChestBlockEntity sourceChest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
        if (sourceChest == null) {
            context.fail("Expected source chest block entity");
            return;
        }
        sourceChest.setItem(0, new ItemStack(Items.DIAMOND, 4));

        // Configure requester to request 4 diamonds
        PipeBlockEntity requesterEntity = (PipeBlockEntity) context.getBlockEntity(requesterPos);
        if (requesterEntity == null) {
            context.fail("Requester pipe should have a block entity");
            return;
        }
        if (!(requesterEntity.getBlockState().getBlock() instanceof PipeBlock requesterBlock)) {
            throw new IllegalStateException("Block at requesterPos is not a PipeBlock");
        }
        if (requesterBlock.getPipe() == null) {
            throw new IllegalStateException("Pipe missing for block entity at requesterPos");
        }
        RequesterModule requester = requesterBlock.getPipe().getModule(RequesterModule.class, requesterEntity);
        if (requester == null) {
            throw new IllegalStateException("RequesterModule missing from pipe at requesterPos");
        }
        PipeContext ctx = requesterEntity.createContext();
        requester.setRequestConfig(ctx, 0, "minecraft:diamond", 4);

        context.succeedWhen(() -> {
            ChestBlockEntity destChest = (ChestBlockEntity) context.getBlockEntity(destChestPos);
            long count = 0;
            if (destChest != null) {
                for (int slot = 0; slot < destChest.getContainerSize(); slot++) {
                    ItemStack stack = destChest.getItem(slot);
                    if (stack.is(Items.DIAMOND)) {
                        count += stack.getCount();
                    }
                }
            }
            if (count < 4) {
                context.assertTrue(false, "Expected >= 4 diamonds in dest chest, found: " + count);
            }
        });
    }

    /**
     * A Provider beside a machine must not offer the machine's input slot.
     *
     * <p>The same layout as {@link #testProviderDeliversItemToRequester}, which is the positive
     * control, but the source is a Macerator holding diamonds in its input slot. Its side face lists
     * that slot and refuses to extract it, so the network must never see the diamonds as supply and
     * the requester must receive none.
     *
     * <p>Layout (y=1):
     * [macerator] &#8592; [provider_pipe] &#8594; [transport_pipe] &#8594; [requester_pipe] &#8594; [dest_chest]
     *  (0,1,0)          (1,1,0)           (2,1,0)             (3,1,0)          (4,1,0)
     */
    public static void testProviderSkipsMachineInputSlot(GameTestHelper context) {
        BlockPos maceratorPos = new BlockPos(0, 1, 0);
        BlockPos providerPos = new BlockPos(1, 1, 0);
        BlockPos transportPos = new BlockPos(2, 1, 0);
        BlockPos requesterPos = new BlockPos(3, 1, 0);
        BlockPos destChestPos = new BlockPos(4, 1, 0);

        context.setBlock(destChestPos, Blocks.CHEST);
        context.setBlock(requesterPos, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(transportPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(providerPos, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(maceratorPos, LogisticsAutomation.BLOCK.MACERATOR);
        placeChargedPowerJunction(context, transportPos.above());

        MaceratorBlockEntity macerator = (MaceratorBlockEntity) context.getBlockEntity(maceratorPos);
        if (macerator == null) {
            context.fail("Expected macerator block entity");
            return;
        }
        macerator.setItem(MACERATOR_INPUT_SLOT, new ItemStack(Items.DIAMOND, 16));

        PipeBlockEntity requesterEntity = (PipeBlockEntity) context.getBlockEntity(requesterPos);
        if (requesterEntity == null) {
            context.fail("Requester pipe should have a block entity");
            return;
        }
        if (!(requesterEntity.getBlockState().getBlock() instanceof PipeBlock requesterBlock)
                || requesterBlock.getPipe() == null) {
            throw new IllegalStateException("Pipe missing for block entity at requesterPos");
        }
        RequesterModule requester = requesterBlock.getPipe().getModule(RequesterModule.class, requesterEntity);
        if (requester == null) {
            throw new IllegalStateException("RequesterModule missing from pipe at requesterPos");
        }
        requester.setRequestConfig(requesterEntity.createContext(), 0, "minecraft:diamond", 4);

        context.onEachTick(() -> {
            PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(providerPos));
            if (network == null) return;
            long advertised = network.getAvailableAmount(new ItemStack(Items.DIAMOND));
            if (advertised > 0) {
                throw new GameTestAssertException(
                        "The network was offered " + advertised + " diamonds from the macerator's input slot");
            }
        });

        // Long enough for several provider scans and requester cycles (the positive control
        // delivers in about 40 ticks).
        context.runAfterDelay(80, () -> {
            PipeBlockEntity providerEntity = (PipeBlockEntity) context.getBlockEntity(providerPos);
            if (providerEntity == null
                    || !providerEntity.createContext().getInventoryConnections().contains(Direction.WEST)) {
                context.fail("Provider should treat the macerator as an inventory connection");
                return;
            }
            ItemStack input = macerator.getItem(MACERATOR_INPUT_SLOT);
            if (!input.is(Items.DIAMOND) || input.getCount() != 16) {
                context.fail("The macerator's input slot should be untouched but held: " + input);
                return;
            }
            int delivered = countItems(context, destChestPos, Items.DIAMOND);
            if (delivered != 0) {
                context.fail("Expected no diamonds delivered from a machine input slot, found: " + delivered);
                return;
            }
            context.succeed();
        });
    }

    /**
     * A requester with a pipe continuing past it must keep every delivery addressed to it.
     *
     * <p>Each of the {@code requests} one-diamond orders travels as its own item and reaches the
     * requester pipe with two exits open: its chest and the onward pipe. Every one has to end up in
     * the requester's chest; any diamond in the onward chest was carried past its destination.
     *
     * <p>Layout (y=1):
     * <pre>
     * [source chest] [provider] [transport] [requester] [onward pipe] [onward chest]
     *    (0,1,0)       (1,1,0)    (2,1,0)     (3,1,0)      (4,1,0)       (5,1,0)
     *                                       [requester chest]
     *                                           (3,1,1)
     * </pre>
     */
    public static void testMidLineRequesterKeepsItsDeliveries(GameTestHelper context) {
        int requests = 8;
        BlockPos sourceChestPos = new BlockPos(0, 1, 0);
        BlockPos providerPos = new BlockPos(1, 1, 0);
        BlockPos transportPos = new BlockPos(2, 1, 0);
        BlockPos requesterPos = new BlockPos(3, 1, 0);
        BlockPos requesterChestPos = new BlockPos(3, 1, 1);
        BlockPos onwardPipePos = new BlockPos(4, 1, 0);
        BlockPos onwardChestPos = new BlockPos(5, 1, 0);

        context.setBlock(requesterChestPos, Blocks.CHEST);
        context.setBlock(onwardChestPos, Blocks.CHEST);
        context.setBlock(requesterPos, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(onwardPipePos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(transportPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(providerPos, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(sourceChestPos, Blocks.CHEST);
        placeChargedPowerJunction(context, transportPos.above());

        ((ChestBlockEntity) context.getBlockEntity(sourceChestPos))
                .setItem(0, new ItemStack(Items.DIAMOND, requests));

        PipeBlockEntity requesterEntity = (PipeBlockEntity) context.getBlockEntity(requesterPos);
        if (!(requesterEntity.getBlockState().getBlock() instanceof PipeBlock requesterBlock)
                || requesterBlock.getPipe() == null) {
            throw new IllegalStateException("Pipe missing for block entity at requesterPos");
        }
        RequesterModule requester = requesterBlock.getPipe().getModule(RequesterModule.class, requesterEntity);
        if (requester == null) {
            throw new IllegalStateException("RequesterModule missing from pipe at requesterPos");
        }

        context.onEachTick(() -> {
            int strayed = countItems(context, onwardChestPos, Items.DIAMOND);
            if (strayed > 0) {
                throw new GameTestAssertException(
                        strayed + " diamond(s) ordered by the requester went past it into the onward chest");
            }
        });

        // Once the provider has advertised its stock, place each order separately, as a player
        // clicking Request repeatedly would.
        context.runAfterDelay(20, () -> {
            PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(requesterPos));
            if (network == null || network.getAvailableAmount(new ItemStack(Items.DIAMOND)) < requests) {
                context.fail("Provider should advertise " + requests + " diamonds by tick 20");
                return;
            }
            PipeContext requesterCtx = ((PipeBlockEntity) context.getBlockEntity(requesterPos)).createContext();
            for (int i = 0; i < requests; i++) {
                requester.requestItem(requesterCtx, new ItemStack(Items.DIAMOND), 1);
            }

            context.succeedWhen(() -> {
                int delivered = countItems(context, requesterChestPos, Items.DIAMOND);
                if (delivered < requests) {
                    throw new GameTestAssertException(
                            "Expected " + requests + " diamonds in the requester's chest, found: " + delivered);
                }
            });
        });
    }


    /** External additions to a Provider inventory must become visible to the network after the
     * normal scan cycle; this protects the Requester Refresh path from stale supply snapshots. */
    public static void testProviderExternalInventoryIncreaseRefreshesSupply(GameTestHelper context) {
        BlockPos sourceChestPos = new BlockPos(0, 1, 0);
        BlockPos providerPos = new BlockPos(1, 1, 0);
        BlockPos transportPos = new BlockPos(2, 1, 0);
        BlockPos requesterPos = new BlockPos(3, 1, 0);
        BlockPos destChestPos = new BlockPos(4, 1, 0);

        context.setBlock(destChestPos, Blocks.CHEST);
        context.setBlock(requesterPos, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(transportPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(providerPos, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(sourceChestPos, Blocks.CHEST);
        placeChargedPowerJunction(context, transportPos.above());
        ((ChestBlockEntity) context.getBlockEntity(sourceChestPos)).setItem(0, new ItemStack(Items.DIAMOND, 64));

        context.runAfterDelay(20, () -> {
            PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(providerPos));
            if (network == null || network.getAvailableAmount(new ItemStack(Items.DIAMOND)) < 64) {
                context.fail("Provider should advertise the initial 64 diamonds");
                return;
            }
            PipeBlockEntity requesterEntity = (PipeBlockEntity) context.getBlockEntity(requesterPos);
            PipeBlock requesterBlock = (PipeBlock) requesterEntity.getBlockState().getBlock();
            RequesterModule requester = requesterBlock.getPipe().getModule(RequesterModule.class, requesterEntity);
            var result = requester.requestItem(requesterEntity.createContext(), new ItemStack(Items.DIAMOND), 4);
            if (result.status() != com.logistics.pipe.requester.OrderRequestResult.Status.ACCEPTED) {
                context.fail("control order should be accepted, got " + result.status());
                return;
            }

            context.runAfterDelay(80, () -> {
                ChestBlockEntity source = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
                source.setItem(1, new ItemStack(Items.DIAMOND, 20));
                source.setChanged();
                context.runAfterDelay(20, () -> {
                    PipeNetwork updated = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(providerPos));
                    long available = updated == null ? -1 : updated.getAvailableAmount(new ItemStack(Items.DIAMOND));
                    if (available != 80) {
                        context.fail("external addition should advertise 80 diamonds (60 remaining + 20 new), got " + available);
                        return;
                    }
                    context.succeed();
                });
            });
        });
    }


    /**
     * High-volume conservation through real logistics pipes: 9 full stacks (576 individual
     * diamonds) move provider → basic logistics pipe → requester. After delivery settles, the exact
     * source/destination/transit/world-drop/order-reservation accounting must close with zero residue.
     */
    public static void testLogisticsPipeHighVolumeConservation(GameTestHelper context) {
        final int totalItems = 576;
        BlockPos sourceChestPos = new BlockPos(0, 1, 0);
        BlockPos providerPos = new BlockPos(1, 1, 0);
        BlockPos transportPos = new BlockPos(2, 1, 0);
        BlockPos requesterPos = new BlockPos(3, 1, 0);
        BlockPos destChestPos = new BlockPos(4, 1, 0);

        context.setBlock(destChestPos, Blocks.CHEST);
        context.setBlock(requesterPos, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(transportPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(providerPos, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(sourceChestPos, Blocks.CHEST);
        placeChargedPowerJunction(context, transportPos.above());

        ChestBlockEntity sourceChest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
        for (int slot = 0; slot < 9; slot++) {
            sourceChest.setItem(slot, new ItemStack(Items.DIAMOND, 64));
        }
        PipeBlockEntity requesterEntity = (PipeBlockEntity) context.getBlockEntity(requesterPos);
        PipeBlock requesterBlock = (PipeBlock) requesterEntity.getBlockState().getBlock();
        RequesterModule requester = requesterBlock.getPipe().getModule(RequesterModule.class, requesterEntity);
        final PipeContext requesterContext = requesterEntity.createContext();
        final RequesterModule finalRequester = requester;
        boolean[] orderedOnce = {false};
        context.runAfterDelay(20, () -> {
            var result = finalRequester.requestItem(requesterContext, new ItemStack(Items.DIAMOND), totalItems);
            if (result.status() != com.logistics.pipe.requester.OrderRequestResult.Status.ACCEPTED) {
                context.fail("High-volume manual order should be accepted, got " + result.status());
                return;
            }
            orderedOnce[0] = true;
        });

        int[] maxTravelingObjects = {0};
        int[] maxInTransitItems = {0};
        context.onEachTick(() -> {
            int objects = 0;
            int items = 0;
            for (BlockPos pos : new BlockPos[] {providerPos, transportPos, requesterPos}) {
                PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);
                if (pipe == null) continue;
                objects += pipe.getTravelingItems().size();
                for (TravelingItem item : pipe.getTravelingItems()) {
                    items += item.getStack().getCount();
                }
            }
            maxTravelingObjects[0] = Math.max(maxTravelingObjects[0], objects);
            maxInTransitItems[0] = Math.max(maxInTransitItems[0], items);
        });

        context.runAfterDelay(800, () -> {
            if (!orderedOnce[0]) {
                context.fail("High-volume manual order was never accepted");
                return;
            }
            int source = countItems(context, sourceChestPos, Items.DIAMOND);
            int delivered = countItems(context, destChestPos, Items.DIAMOND);
            int inTransitItems = 0;
            int travelingObjects = 0;
            for (BlockPos pos : new BlockPos[] {providerPos, transportPos, requesterPos}) {
                PipeBlockEntity pipe = (PipeBlockEntity) context.getBlockEntity(pos);
                travelingObjects += pipe.getTravelingItems().size();
                for (TravelingItem item : pipe.getTravelingItems()) {
                    if (item.getStack().is(Items.DIAMOND)) {
                        inTransitItems += item.getStack().getCount();
                    }
                }
            }
            AABB bounds = new AABB(context.absolutePos(sourceChestPos)).minmax(
                    new AABB(context.absolutePos(destChestPos))).inflate(2.0);
            long dropped = context.getLevel().getEntitiesOfClass(ItemEntity.class, bounds,
                    entity -> entity.getItem().is(Items.DIAMOND)).stream()
                    .mapToLong(entity -> entity.getItem().getCount()).sum();
            PipeNetwork network = NetworkRegistry.getNetwork(context.getLevel(), context.absolutePos(requesterPos));
            long ordered = network == null ? -1 : network.getOrderedAmountFor(
                    context.absolutePos(requesterPos), new ItemStack(Items.DIAMOND));
            long accounted = source + delivered + inTransitItems + dropped;
            if (source != 0 || delivered != totalItems || inTransitItems != 0 || dropped != 0
                    || ordered != 0 || accounted != totalItems) {
                context.fail("Logistics high-volume conservation mismatch: inputItems=" + totalItems
                        + ", source=" + source + ", delivered=" + delivered
                        + ", inTransitItems=" + inTransitItems + ", travelingObjects=" + travelingObjects
                        + ", dropped=" + dropped + ", orderedReservation=" + ordered
                        + ", accounted=" + accounted + ", maxInTransitItems=" + maxInTransitItems[0]
                        + ", maxTravelingObjects=" + maxTravelingObjects[0]);
                return;
            }
            context.succeed();
        });
    }

    private static int countItems(GameTestHelper context, BlockPos chestPos, Item item) {
        ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(chestPos);
        int total = 0;
        for (int slot = 0; slot < chest.getContainerSize(); slot++) {
            ItemStack stack = chest.getItem(slot);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    /**
     * Build the shared split-recovery layout and return the position of the pipe the player breaks.
     *
     * <p>Layout (y=1):
     * <pre>
     *   z=0:  [injector] [sink pipe] [chest]      (0,1,0) (1,1,0) (2,1,0)
     *   z=1:  [bridge]                            (0,1,1)  &#8592; broken to force the split
     *   z=2:  [leaf]                              (0,1,2)
     * </pre>
     * Breaking the bridge strands the leaf, so the network splits and both components get
     * brand-new {@code PipeNetwork} instances with empty sink registries. The sink pipe's own
     * connections never change, so nothing about its physical state tells it to re-register.
     */
    private static BlockPos buildSplitRecoveryLayout(GameTestHelper context) {
        BlockPos injectorPos = new BlockPos(0, 1, 0);
        BlockPos bridgePos = new BlockPos(0, 1, 1);
        BlockPos leafPos = new BlockPos(0, 1, 2);

        context.setBlock(leafPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(bridgePos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        context.setBlock(injectorPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);
        placeChargedPowerJunction(context, injectorPos.above());

        return bridgePos;
    }

    /** Force-inject an item into the injector pipe from the west, as an upstream pipe would. */
    private static void injectFromWest(GameTestHelper context, ItemStack stack) {
        PipeBlockEntity injector = (PipeBlockEntity) context.getBlockEntity(new BlockPos(0, 1, 0));
        if (injector == null) {
            context.fail("Injector pipe should have a block entity");
            return;
        }
        if (!injector.forceAddItem(new TravelingItem(stack, Direction.WEST, 0.5f), Direction.WEST)) {
            context.fail("Injector pipe should accept the force-injected " + stack.getItem());
        }
    }

    /**
     * An Enchantment Sink chassis must still be a routing target after the network splits.
     *
     * <p>Regression test: the module registers as a sink only from {@code onConnectionsChanged},
     * and a split elsewhere in the component leaves this pipe's own connections untouched. Before
     * the fix the rebuilt network had an empty sink registry, so the router found no destination
     * for the enchanted sword and dropped it on the floor instead of delivering it.
     */
    public static void testEnchantmentSinkStillReceivesAfterNetworkSplit(GameTestHelper context) {
        BlockPos chassisPos = new BlockPos(1, 1, 0);
        BlockPos chestPos = new BlockPos(2, 1, 0);
        BlockPos bridgePos = buildSplitRecoveryLayout(context);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(chassisPos, LogisticsPipe.BLOCK.CHASSIS_LOGISTICS_PIPE_MK1);

        PipeBlockEntity chassis = (PipeBlockEntity) context.getBlockEntity(chassisPos);
        if (chassis == null) {
            context.fail("Chassis pipe should have a block entity");
            return;
        }
        // Insert the module the way a player does — through the chassis inventory.
        new ChassisInventory(chassis).setItem(0, new ItemStack(LogisticsPipe.ITEM.ENCHANTMENT_SINK_MODULE));

        ItemStack enchantedSword = new ItemStack(Items.DIAMOND_SWORD);
        enchantedSword.enchant(
                context.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(Enchantments.SHARPNESS),
                1);

        // Let the network form and the sink register, then break the bridge to split it.
        context.runAfterDelay(25, () -> context.setBlock(bridgePos, Blocks.AIR));

        // Inject well after the split: the Power Junction rescans every 20 ticks, so by now the
        // rebuilt network can pay the routing cost. Anything still missing is a sink-registry gap.
        context.runAfterDelay(50, () -> {
            injectFromWest(context, enchantedSword);
            context.succeedWhen(() -> context.assertContainerContains(chestPos, Items.DIAMOND_SWORD));
        });
    }

    /**
     * The plain Sink module must keep recovering from a split exactly as it does today.
     *
     * <p>Guards the modules that already work against a regression from changing how split
     * recovery is driven. Same layout as
     * {@link #testEnchantmentSinkStillReceivesAfterNetworkSplit}, with a default-route Basic
     * Logistics Pipe in place of the Enchantment Sink chassis.
     */
    public static void testBasicSinkStillReceivesAfterNetworkSplit(GameTestHelper context) {
        BlockPos sinkPos = new BlockPos(1, 1, 0);
        BlockPos chestPos = new BlockPos(2, 1, 0);
        BlockPos bridgePos = buildSplitRecoveryLayout(context);

        context.setBlock(chestPos, Blocks.CHEST);
        context.setBlock(sinkPos, LogisticsPipe.BLOCK.BASIC_LOGISTICS_PIPE);

        PipeBlockEntity sinkEntity = (PipeBlockEntity) context.getBlockEntity(sinkPos);
        if (sinkEntity == null) {
            context.fail("Sink pipe should have a block entity");
            return;
        }
        if (!(sinkEntity.getBlockState().getBlock() instanceof PipeBlock sinkBlock)
                || sinkBlock.getPipe() == null) {
            throw new IllegalStateException("Pipe missing for block entity at sinkPos");
        }
        SinkModule sink = sinkBlock.getPipe().getModule(SinkModule.class, sinkEntity);
        if (sink == null) {
            throw new IllegalStateException("SinkModule missing from pipe at sinkPos");
        }
        // Enable default route, as a player would through the wrench GUI.
        sink.setDefaultRoute(sinkEntity.createContext(), true);

        context.runAfterDelay(25, () -> context.setBlock(bridgePos, Blocks.AIR));

        context.runAfterDelay(50, () -> {
            injectFromWest(context, new ItemStack(Items.IRON_INGOT));
            context.succeedWhen(() -> context.assertContainerContains(chestPos, Items.IRON_INGOT));
        });
    }

    // testSinkPriorityRoutesItemToHigherPrioritySink:
    //   Two basic logistics pipes connected to separate chests, one with higher priority.
    //   Items injected into the network should be routed to the higher-priority sink first.

    /**
     * A Provider set to "Leave First Slot" must not drain the slot it promises to leave.
     *
     * <p>The same layout as {@link #testProviderDeliversItemToRequester}, but the source chest
     * holds diamonds in slots 0 and 1 and the Provider is in RESERVE mode. Only slot 1 is in
     * scope, so the requester's 4 diamonds must come out of slot 1 and slot 0 must be untouched.
     *
     * <p>This runs through a real chest, so it covers the loader storage adapter as well as the
     * module: a resource-scoped extract always drains from slot 0 regardless of the crop.
     *
     * <p>Layout (y=1):
     * [source_chest] &#8592; [provider_pipe] &#8594; [transport_pipe] &#8594; [requester_pipe] &#8594; [dest_chest]
     *   (0,1,0)            (1,1,0)           (2,1,0)             (3,1,0)          (4,1,0)
     */
    public static void testProviderReserveModeLeavesFirstSlot(GameTestHelper context) {
        BlockPos sourceChestPos = new BlockPos(0, 1, 0);
        BlockPos providerPos = new BlockPos(1, 1, 0);
        BlockPos transportPos = new BlockPos(2, 1, 0);
        BlockPos requesterPos = new BlockPos(3, 1, 0);
        BlockPos destChestPos = new BlockPos(4, 1, 0);

        context.setBlock(destChestPos, Blocks.CHEST);
        context.setBlock(requesterPos, LogisticsPipe.BLOCK.REQUESTER_LOGISTICS_PIPE);
        context.setBlock(transportPos, LogisticsPipe.BLOCK.COPPER_TRANSPORT_PIPE);
        context.setBlock(providerPos, LogisticsPipe.BLOCK.PROVIDER_LOGISTICS_PIPE);
        context.setBlock(sourceChestPos, Blocks.CHEST);
        placeChargedPowerJunction(context, transportPos.above());

        ChestBlockEntity sourceChest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
        if (sourceChest == null) {
            context.fail("Expected source chest block entity");
            return;
        }
        sourceChest.setItem(0, new ItemStack(Items.DIAMOND, 4)); // the slot RESERVE protects
        sourceChest.setItem(1, new ItemStack(Items.DIAMOND, 4)); // the only slot in scope

        PipeBlockEntity providerEntity = (PipeBlockEntity) context.getBlockEntity(providerPos);
        if (providerEntity == null) {
            context.fail("Provider pipe should have a block entity");
            return;
        }
        if (!(providerEntity.getBlockState().getBlock() instanceof PipeBlock providerBlock)
                || providerBlock.getPipe() == null) {
            throw new IllegalStateException("Pipe missing for block entity at providerPos");
        }
        ProviderModule provider = providerBlock.getPipe().getModule(ProviderModule.class, providerEntity);
        if (provider == null) {
            throw new IllegalStateException("ProviderModule missing from pipe at providerPos");
        }
        provider.setMode(providerEntity.createContext(), ProviderModule.ProviderMode.RESERVE);

        PipeBlockEntity requesterEntity = (PipeBlockEntity) context.getBlockEntity(requesterPos);
        if (requesterEntity == null) {
            context.fail("Requester pipe should have a block entity");
            return;
        }
        if (!(requesterEntity.getBlockState().getBlock() instanceof PipeBlock requesterBlock)
                || requesterBlock.getPipe() == null) {
            throw new IllegalStateException("Pipe missing for block entity at requesterPos");
        }
        RequesterModule requester = requesterBlock.getPipe().getModule(RequesterModule.class, requesterEntity);
        if (requester == null) {
            throw new IllegalStateException("RequesterModule missing from pipe at requesterPos");
        }
        requester.setRequestConfig(requesterEntity.createContext(), 0, "minecraft:diamond", 4);

        context.succeedWhen(() -> {
            ChestBlockEntity chest = (ChestBlockEntity) context.getBlockEntity(sourceChestPos);
            if (chest == null) {
                context.assertTrue(false, "Source chest disappeared");
            }
            ItemStack reserved = chest.getItem(0);
            if (!reserved.is(Items.DIAMOND) || reserved.getCount() != 4) {
                context.assertTrue(false, "Slot 0 is reserved by Leave First Slot but held: " + reserved);
            }
            ChestBlockEntity destChest = (ChestBlockEntity) context.getBlockEntity(destChestPos);
            long delivered = 0;
            if (destChest != null) {
                for (int slot = 0; slot < destChest.getContainerSize(); slot++) {
                    ItemStack stack = destChest.getItem(slot);
                    if (stack.is(Items.DIAMOND)) {
                        delivered += stack.getCount();
                    }
                }
            }
            if (delivered < 4) {
                context.assertTrue(false, "Expected >= 4 diamonds delivered from slot 1, found: " + delivered);
            }
        });
    }
}
