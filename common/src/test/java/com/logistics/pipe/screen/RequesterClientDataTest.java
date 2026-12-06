package com.logistics.pipe.screen;

import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RequesterClientDataTest extends MinecraftTestEnvironment {
    @Test
    void aggregationSplitsOverflowInsteadOfDiscardingIt() {
        List<RequesterClientData.CartLine> aggregated = RequesterClientData.aggregate(List.of(
                new RequesterClientData.CartLine(new ItemStack(Items.DIAMOND), 576),
                new RequesterClientData.CartLine(new ItemStack(Items.DIAMOND), 20)));
        assertEquals(2, aggregated.size());
        assertEquals(576, aggregated.get(0).amount());
        assertEquals(20, aggregated.get(1).amount());
    }

    @Test
    void thirtyThreeDistinctCartLinesRemainDistinct() {
        List<RequesterClientData.CartLine> lines = new java.util.ArrayList<>();
        for (int i = 0; i < 33; i++) {
            ItemStack stack = new ItemStack(Items.DIAMOND);
            stack.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                    net.minecraft.network.chat.Component.literal("line_" + i));
            lines.add(new RequesterClientData.CartLine(stack, 1));
        }
        assertEquals(33, RequesterClientData.aggregate(lines).size());
    }
}
