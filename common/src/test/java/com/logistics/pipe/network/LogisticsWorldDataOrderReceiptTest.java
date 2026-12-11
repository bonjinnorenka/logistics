package com.logistics.pipe.network;

import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LogisticsWorldDataOrderReceiptTest extends MinecraftTestEnvironment {
    @Test
    @SuppressWarnings("unchecked")
    void orderReceiptSurvivesSavedDataRoundTrip() throws Exception {
        LogisticsWorldData data = new LogisticsWorldData();
        BlockPos pipe = new BlockPos(1, 2, 3);
        UUID player = UUID.randomUUID();
        ItemStack diamond = new ItemStack(Items.DIAMOND);
        ItemStack emerald = new ItemStack(Items.EMERALD);
        var intent = List.of(new LogisticsWorldData.OrderLine(diamond, 65_536));
        var result = new RequesterOrderResultPacket.LineResult(diamond, 65_536, "MISSING_INGREDIENTS", 12,
                List.of(new RequesterOrderResultPacket.Missing(emerald, 7)));
        LogisticsWorldData.OrderReceipt receipt = new LogisticsWorldData.OrderReceipt(
                pipe, Level.OVERWORLD, player, 42L, false, intent, List.of(result), System.currentTimeMillis());

        Field receiptsField = LogisticsWorldData.class.getDeclaredField("orderReceipts");
        receiptsField.setAccessible(true);
        ((LinkedHashMap<String, LogisticsWorldData.OrderReceipt>) receiptsField.get(data))
                .put("test", receipt);

        CompoundTag saved = data.save(new CompoundTag(), registries());
        Method load = LogisticsWorldData.class.getDeclaredMethod(
                "load", CompoundTag.class, net.minecraft.core.HolderLookup.Provider.class);
        load.setAccessible(true);
        LogisticsWorldData loaded = (LogisticsWorldData) load.invoke(null, saved, registries());
        var loadedReceipts = (LinkedHashMap<String, LogisticsWorldData.OrderReceipt>) receiptsField.get(loaded);

        assertEquals(1, loadedReceipts.size());
        LogisticsWorldData.OrderReceipt roundTripped = loadedReceipts.values().iterator().next();
        assertEquals(pipe, roundTripped.pipePos());
        assertEquals(Level.OVERWORLD, roundTripped.dimension());
        assertEquals(player, roundTripped.playerId());
        assertEquals(42L, roundTripped.nonce());
        assertFalse(roundTripped.batch());
        assertTrue(Math.abs(System.currentTimeMillis() - roundTripped.createdAt()) < 10_000L);
        assertEquals(65_536, roundTripped.intent().getFirst().amount());
        assertTrue(ItemStack.isSameItemSameComponents(diamond, roundTripped.intent().getFirst().item()));
        assertEquals("MISSING_INGREDIENTS", roundTripped.results().getFirst().status());
        assertEquals(12, roundTripped.results().getFirst().available());
        assertEquals(7, roundTripped.results().getFirst().missing().getFirst().amount());
        assertTrue(ItemStack.isSameItemSameComponents(
                emerald, roundTripped.results().getFirst().missing().getFirst().item()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void supplierPurposeAndDestinationSurviveSavedDataRoundTrip() throws Exception {
        LogisticsWorldData data = new LogisticsWorldData();
        UUID orderId = UUID.randomUUID();
        BlockPos destination = new BlockPos(7, 8, 9);
        LogisticsWorldData.ActiveOrder active = new LogisticsWorldData.ActiveOrder(
                orderId,
                new ItemStack(Items.IRON_INGOT),
                3,
                4,
                new BlockPos(4, 5, 6),
                Level.OVERWORLD,
                com.logistics.core.lib.network.FulfillmentMode.PARTIAL,
                false,
                com.logistics.core.lib.network.OrderPurpose.SUPPLIER,
                destination);

        Field ordersField = LogisticsWorldData.class.getDeclaredField("activeOrders");
        ordersField.setAccessible(true);
        ((LinkedHashMap<UUID, LogisticsWorldData.ActiveOrder>) ordersField.get(data)).put(orderId, active);

        CompoundTag saved = data.save(new CompoundTag(), registries());
        Method load = LogisticsWorldData.class.getDeclaredMethod(
                "load", CompoundTag.class, net.minecraft.core.HolderLookup.Provider.class);
        load.setAccessible(true);
        LogisticsWorldData loaded = (LogisticsWorldData) load.invoke(null, saved, registries());
        var loadedOrders = (LinkedHashMap<UUID, LogisticsWorldData.ActiveOrder>) ordersField.get(loaded);

        assertEquals(com.logistics.core.lib.network.OrderPurpose.SUPPLIER, loadedOrders.get(orderId).purpose());
        assertEquals(destination, loadedOrders.get(orderId).destinationInventory());
    }

    @Test
    @SuppressWarnings("unchecked")
    void missingPurposeFallsBackForLegacySavedOrders() throws Exception {
        LogisticsWorldData data = new LogisticsWorldData();
        UUID orderId = UUID.randomUUID();
        LogisticsWorldData.ActiveOrder active = new LogisticsWorldData.ActiveOrder(
                orderId,
                new ItemStack(Items.IRON_INGOT),
                3,
                0,
                new BlockPos(4, 5, 6),
                Level.OVERWORLD,
                com.logistics.core.lib.network.FulfillmentMode.PARTIAL,
                false);

        Field ordersField = LogisticsWorldData.class.getDeclaredField("activeOrders");
        ordersField.setAccessible(true);
        ((LinkedHashMap<UUID, LogisticsWorldData.ActiveOrder>) ordersField.get(data)).put(orderId, active);

        CompoundTag saved = data.save(new CompoundTag(), registries());
        var activeList = saved.getList("active_orders", net.minecraft.nbt.Tag.TAG_COMPOUND);
        activeList.getCompound(0).remove("order_purpose");
        Method load = LogisticsWorldData.class.getDeclaredMethod(
                "load", CompoundTag.class, net.minecraft.core.HolderLookup.Provider.class);
        load.setAccessible(true);
        LogisticsWorldData loaded = (LogisticsWorldData) load.invoke(null, saved, registries());
        var loadedOrders = (LinkedHashMap<UUID, LogisticsWorldData.ActiveOrder>) ordersField.get(loaded);

        assertEquals(com.logistics.core.lib.network.OrderPurpose.REQUEST, loadedOrders.get(orderId).purpose());
        assertNull(loadedOrders.get(orderId).destinationInventory());
    }

    @Test
    @SuppressWarnings("unchecked")
    void committedIngredientFlagSurvivesSavedDataRoundTrip() throws Exception {
        LogisticsWorldData data = new LogisticsWorldData();
        UUID orderId = UUID.randomUUID();
        LogisticsWorldData.ActiveOrder active = new LogisticsWorldData.ActiveOrder(
                orderId,
                new ItemStack(Items.OAK_LOG),
                7,
                0,
                new BlockPos(4, 5, 6),
                Level.OVERWORLD,
                com.logistics.core.lib.network.FulfillmentMode.PARTIAL,
                true);

        Field ordersField = LogisticsWorldData.class.getDeclaredField("activeOrders");
        ordersField.setAccessible(true);
        ((LinkedHashMap<UUID, LogisticsWorldData.ActiveOrder>) ordersField.get(data)).put(orderId, active);

        CompoundTag saved = data.save(new CompoundTag(), registries());
        Method load = LogisticsWorldData.class.getDeclaredMethod(
                "load", CompoundTag.class, net.minecraft.core.HolderLookup.Provider.class);
        load.setAccessible(true);
        LogisticsWorldData loaded = (LogisticsWorldData) load.invoke(null, saved, registries());
        var loadedOrders = (LinkedHashMap<UUID, LogisticsWorldData.ActiveOrder>) ordersField.get(loaded);

        assertTrue(loadedOrders.get(orderId).committedIngredient());
        assertEquals(7, loadedOrders.get(orderId).queued());
    }
}
