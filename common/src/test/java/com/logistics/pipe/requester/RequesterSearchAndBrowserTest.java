package com.logistics.pipe.requester;

import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RequesterSearchAndBrowserTest extends MinecraftTestEnvironment {
    @Test
    void plainRegistryAndNegativeSearch() {
        assertTrue(RequesterSearchQuery.parse("iron").test(new ItemStack(Items.IRON_INGOT)));
        assertTrue(RequesterSearchQuery.parse("minecraft:iron_ingot").test(new ItemStack(Items.IRON_INGOT)));
        assertFalse(RequesterSearchQuery.parse("iron -ingot").test(new ItemStack(Items.IRON_INGOT)));
        assertTrue(RequesterSearchQuery.parse("iron -block").test(new ItemStack(Items.IRON_INGOT)));
    }

    @Test
    void filterAndStableSort() {
        RequesterItemEntry iron = new RequesterItemEntry(new ItemStack(Items.IRON_INGOT), 10, false);
        RequesterItemEntry gold = new RequesterItemEntry(new ItemStack(Items.GOLD_INGOT), 0, true);
        RequesterItemEntry diamond = new RequesterItemEntry(new ItemStack(Items.DIAMOND), 5, false);
        List<RequesterItemEntry> stock = RequesterItemBrowser.apply(
                List.of(iron, gold, diamond), "", RequesterItemBrowser.Filter.STOCK,
                RequesterItemBrowser.SortMode.STOCK, false, Set.of(), Map.of(), Map.of());
        assertEquals(List.of(iron, diamond), stock);

        List<RequesterItemEntry> craftable = RequesterItemBrowser.apply(
                List.of(iron, gold, diamond), "", RequesterItemBrowser.Filter.CRAFTABLE,
                RequesterItemBrowser.SortMode.NAME, true, Set.of(), Map.of(), Map.of());
        assertEquals(List.of(gold), craftable);
    }
}
