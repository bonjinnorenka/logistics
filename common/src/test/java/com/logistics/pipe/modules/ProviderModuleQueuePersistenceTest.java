package com.logistics.pipe.modules;

import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.compat.NbtCompat;
import com.logistics.core.lib.energy.EnergyComponent;
import com.logistics.core.lib.energy.IEnergyStorage;
import com.logistics.core.lib.network.IWorldView;
import com.logistics.core.lib.network.NetworkGraph;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.storage.ContainerItemStorage;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.core.lib.storage.ItemStorageLookup;
import com.logistics.pipe.network.PipeNetwork;
import com.logistics.test.FakePipeAccess;
import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("ProviderModule dispatch queue persistence")
class ProviderModuleQueuePersistenceTest extends MinecraftTestEnvironment {
    private static final BlockPos PIPE_POS = BlockPos.ZERO;
    private static final BlockPos CHEST_POS = PIPE_POS.relative(Direction.NORTH);
    private static final BlockPos REQUESTER = new BlockPos(10, 1, 0);

    private SimpleContainer chest;
    private FakePipeAccess access;
    private PipeContext ctx;

    @BeforeEach
    void setUp() {
        chest = new SimpleContainer(27);
        ItemStorageLookup.register((world, pos, dir) ->
                CHEST_POS.equals(pos) ? new ContainerItemStorage(chest) : null);
        access = new FakePipeAccess().setConnection(Direction.NORTH, PipeConnection.Type.INVENTORY);
        ctx = new PipeContext(null, PIPE_POS, null, access);
    }

    @AfterEach
    void tearDown() {
        ItemStorageLookup.register((world, pos, dir) -> null);
    }

    @Test
    @DisplayName("an unpowered stalled queue is not rewritten or dirtied on repeated scans")
    void stalledQueueDoesNotRewriteOrDirty() {
        access.setNetwork(networkWithCharge(0));
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
        ProviderModule provider = new ProviderModule(64, 4);
        ProviderDispatchQueue queue = new ProviderDispatchQueue();
        queue.enqueue("minecraft:iron_ingot", 32, REQUESTER, UUID.randomUUID());
        provider.saveQueue(ctx, queue);
        assertThat(access.getMarkDirtyCount()).isEqualTo(1);

        access.resetMarkDirtyCount();
        for (int i = 0; i < 5; i++) {
            provider.processDispatchQueue(ctx);
        }

        assertThat(access.getMarkDirtyCount()).isZero();
        assertThat(queueEntries(provider)).hasSize(1);
        assertThat(access.getInjectedItems()).isEmpty();
        assertThat(chest.countItem(Items.IRON_INGOT)).isEqualTo(64);
    }

    @Test
    @DisplayName("partial consumption and final removal are each persisted exactly once")
    void queueMutationsArePersisted() {
        access.setNetwork(networkWithCharge(1000));
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
        ProviderModule provider = new ProviderModule(64, 4);
        ProviderDispatchQueue queue = new ProviderDispatchQueue();
        queue.enqueue("minecraft:iron_ingot", 80, REQUESTER, UUID.randomUUID());
        provider.saveQueue(ctx, queue);
        access.resetMarkDirtyCount();

        provider.processDispatchQueue(ctx);
        assertThat(access.getMarkDirtyCount()).isEqualTo(1);
        assertThat(queueEntries(provider)).hasSize(1);
        assertThat(NbtCompat.getLong(queueEntries(provider).getCompound(0), "amount", 0)).isEqualTo(16);

        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
        provider.processDispatchQueue(ctx);
        assertThat(access.getMarkDirtyCount()).isEqualTo(2);
        assertThat(queueEntries(provider)).isEmpty();
        assertThat(access.getInjectedItems()).hasSize(2);
        assertThat(chest.countItem(Items.IRON_INGOT)).isEqualTo(48);
    }

    private net.minecraft.nbt.ListTag queueEntries(ProviderModule provider) {
        return NbtCompat.getListOrEmpty(
                access.getRawState(provider.getStateKey()), ProviderModule.DISPATCH_QUEUE);
    }

    private static PipeNetwork networkWithCharge(long charge) {
        BlockPos batteryPos = new BlockPos(0, 5, 0);
        EnergyComponent battery = new EnergyComponent(1000, 1000, 1000, () -> {});
        battery.setAmount(charge);

        IWorldView view = new IWorldView() {
            @Override public boolean isPipe(BlockPos pos) { return false; }
            @Override public List<BlockPos> getConnectedNeighbors(BlockPos pos) { return List.of(); }
            @Override public boolean matchesSinkFilter(BlockPos pos, ItemStack stack) { return false; }
            @Override public long dispatch(BlockPos p, BlockPos r, IItemKey i, long a, UUID d) { return 0; }
            @Override public boolean isClientSide() { return false; }
            @Override public void broadcastAlert(BlockPos pos, Component message) {}
            @Override public IEnergyStorage energyStorageAt(BlockPos pos) {
                return batteryPos.equals(pos) ? battery : null;
            }
            @Override public long gameTime() { return 0L; }
        };

        PipeNetwork network = new PipeNetwork(UUID.randomUUID(), new NetworkGraph(), view);
        network.registerEnergySource(batteryPos);
        return network;
    }
}
