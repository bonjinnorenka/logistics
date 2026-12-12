package com.logistics.pipe.screen;

import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RequesterClientDataTest extends MinecraftTestEnvironment {
    @Test
    void aggregationSplitsOverflowInsteadOfDiscardingIt() {
        int max = com.logistics.pipe.requester.RequesterAmounts.maxRequest();
        List<RequesterClientData.CartLine> aggregated = RequesterClientData.aggregate(List.of(
                new RequesterClientData.CartLine(new ItemStack(Items.DIAMOND), max),
                new RequesterClientData.CartLine(new ItemStack(Items.DIAMOND), 20)));
        assertEquals(2, aggregated.size());
        assertEquals(max, aggregated.get(0).amount());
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

    @TempDir
    Path tempDir;

    @Test
    void layoutSettingsAreSavedAndRestored() {
        Path file = tempDir.resolve("requester-client.json");
        RequesterClientData data = RequesterClientData.loadForTesting(file);
        assertEquals(RequesterLayoutSettings.Mode.STANDARD, data.layoutSettings().mode());

        data.setLayoutSettings(new RequesterLayoutSettings(RequesterLayoutSettings.Mode.CUSTOM, 500, 300));

        RequesterClientData restored = RequesterClientData.loadForTesting(file);
        assertEquals(RequesterLayoutSettings.Mode.CUSTOM, restored.layoutSettings().mode());
        assertEquals(500, restored.layoutSettings().customMaxWidth());
        assertEquals(300, restored.layoutSettings().customMaxHeight());
    }

    @Test
    void invalidLayoutSettingsFallBackAndCustomValuesAreClamped() throws Exception {
        Path file = tempDir.resolve("broken-layout.json");
        Files.writeString(file, "{\"layoutSettings\":{\"mode\":\"custom\",\"customMaxWidth\":-5,\"customMaxHeight\":99999}}");

        RequesterClientData restored = RequesterClientData.loadForTesting(file);

        assertEquals(RequesterLayoutSettings.Mode.CUSTOM, restored.layoutSettings().mode());
        assertEquals(RequesterLayoutSettings.MIN_CUSTOM_WIDTH, restored.layoutSettings().customMaxWidth());
        assertEquals(RequesterLayoutSettings.MAX_CUSTOM_HEIGHT, restored.layoutSettings().customMaxHeight());
    }

    @Test
    void unknownLayoutModeFallsBackToStandard() throws Exception {
        Path file = tempDir.resolve("unknown-mode.json");
        Files.writeString(file, "{\"layoutSettings\":{\"mode\":\"huge\",\"customMaxWidth\":500,\"customMaxHeight\":300}}");

        RequesterClientData restored = RequesterClientData.loadForTesting(file);

        assertEquals(RequesterLayoutSettings.Mode.STANDARD, restored.layoutSettings().mode());
    }

    @Test
    void corruptSettingsFileKeepsSafeDefaults() throws Exception {
        Path file = tempDir.resolve("corrupt.json");
        Files.writeString(file, "{not json");

        RequesterClientData restored = RequesterClientData.loadForTesting(file);

        assertEquals(RequesterLayoutSettings.defaults(), restored.layoutSettings());
    }

}
