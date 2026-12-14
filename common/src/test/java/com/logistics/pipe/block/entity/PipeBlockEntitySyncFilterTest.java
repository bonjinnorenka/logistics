package com.logistics.pipe.block.entity;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("PipeBlockEntity client sync filtering")
class PipeBlockEntitySyncFilterTest {

    @Test
    @DisplayName("provider dispatch queues are removed without mutating the persistent tag")
    void providerQueuesAreFilteredForStaticAndChassisKeys() {
        CompoundTag root = syncTagWithQueues();
        CompoundTag originalPersistentStates = root.getCompound("LogisticsData").getCompound("ModuleState");

        CompoundTag filtered = PipeBlockEntity.filterProviderDispatchQueuesForSync(root);
        CompoundTag states = filtered.getCompound("LogisticsData").getCompound("ModuleState");

        assertThat(states.getCompound("providermodule").contains("dispatch_queue")).isFalse();
        assertThat(states.getCompound("module.00000000-0000-0000-0000-000000000001.providermodule")
                .contains("dispatch_queue")).isFalse();
        assertThat(states.getCompound("providermodule").getInt("mode")).isEqualTo(2);
        assertThat(states.getCompound("othermodule").contains("dispatch_queue"))
                .as("only provider runtime queue state is filtered")
                .isTrue();

        assertThat(originalPersistentStates.getCompound("providermodule").contains("dispatch_queue"))
                .as("filtering must not erase the server-side persistent state")
                .isTrue();
    }

    @Test
    @DisplayName("tags without provider queues are returned unchanged")
    void noQueueReturnsOriginalTag() {
        CompoundTag root = new CompoundTag();
        root.put("LogisticsData", new CompoundTag());
        assertThat(PipeBlockEntity.filterProviderDispatchQueuesForSync(root)).isSameAs(root);
    }

    @Test
    @DisplayName("in-transit cargo and restore accounting are removed from client sync tags")
    void transitStateIsFilteredWithoutMutatingPersistentTag() {
        CompoundTag root = new CompoundTag();
        CompoundTag logistics = new CompoundTag();
        logistics.put("ItemsInTransit", new ListTag());
        logistics.putLong("InTransitRestoreEpoch", 42);
        logistics.putInt("PowerMask", 3);
        root.put("LogisticsData", logistics);

        CompoundTag filtered = PipeBlockEntity.filterServerOnlyTransitStateForSync(root);
        CompoundTag filteredLogistics = filtered.getCompound("LogisticsData");

        assertThat(filteredLogistics.contains("ItemsInTransit")).isFalse();
        assertThat(filteredLogistics.contains("InTransitRestoreEpoch")).isFalse();
        assertThat(filteredLogistics.getInt("PowerMask")).isEqualTo(3);
        assertThat(logistics.contains("ItemsInTransit"))
                .as("filtering must not erase persistent save data")
                .isTrue();
        assertThat(logistics.getLong("InTransitRestoreEpoch")).isEqualTo(42);
    }


    @Test
    @DisplayName("legacy sync tags explicitly encode an empty cargo snapshot")
    void legacyTagsEncodeEmptyCargoSnapshotWithoutMutatingSource() {
        CompoundTag root = new CompoundTag();
        CompoundTag logistics = new CompoundTag();
        logistics.putInt("PoweredArmMask", 3);
        root.put("LogisticsData", logistics);

        CompoundTag legacy = PipeBlockEntity.ensureLegacyTransitSnapshot(root);

        assertThat(legacy.getCompound("LogisticsData").contains("ItemsInTransit")).isTrue();
        assertThat(logistics.contains("ItemsInTransit")).isFalse();
    }

    private static CompoundTag syncTagWithQueues() {
        CompoundTag root = new CompoundTag();
        CompoundTag logistics = new CompoundTag();
        CompoundTag states = new CompoundTag();
        states.put("providermodule", providerState());
        states.put("module.00000000-0000-0000-0000-000000000001.providermodule", providerState());
        CompoundTag other = new CompoundTag();
        other.put("dispatch_queue", new ListTag());
        states.put("othermodule", other);
        logistics.put("ModuleState", states);
        root.put("LogisticsData", logistics);
        return root;
    }

    private static CompoundTag providerState() {
        CompoundTag state = new CompoundTag();
        state.putInt("mode", 2);
        ListTag queue = new ListTag();
        CompoundTag entry = new CompoundTag();
        entry.putString("item", "minecraft:iron_ingot");
        entry.putLong("amount", 64);
        queue.add(entry);
        state.put("dispatch_queue", queue);
        return state;
    }
}
