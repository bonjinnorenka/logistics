package com.logistics.pipe.screen;

import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RequesterOrderResultsTest extends MinecraftTestEnvironment {
    @Test
    void duplicateBatchLinesAreMatchedByResponseIndex() {
        RequesterClientData.CartLine first = line(576);
        RequesterClientData.CartLine second = line(576);
        List<RequesterClientData.CartLine> cart = new ArrayList<>(List.of(first, second));
        List<RequesterClientData.CartLine> sent = List.of(first, second);

        List<RequesterClientData.CartLine> remaining = RequesterOrderResults.removeAcceptedBatchLines(
                cart, sent, List.of(result("ACCEPTED"), result("ACCEPTED")));
        assertTrue(remaining.isEmpty());
    }

    @Test
    void partialDuplicateBatchSuccessRemovesOnlyAcceptedResponseLine() {
        RequesterClientData.CartLine first = line(576);
        RequesterClientData.CartLine second = line(576);
        List<RequesterClientData.CartLine> cart = new ArrayList<>(List.of(first, second));
        List<RequesterClientData.CartLine> sent = List.of(first, second);

        List<RequesterClientData.CartLine> remaining = RequesterOrderResults.removeAcceptedBatchLines(
                cart, sent, List.of(result("NO_SUPPLY"), result("ACCEPTED")));
        assertEquals(1, remaining.size());
        assertSame(first, remaining.get(0));
    }

    @Test
    void failedBatchLinesRemainAvailableForExplicitReorder() {
        RequesterClientData.CartLine first = line(576);
        RequesterClientData.CartLine second = line(576);
        List<RequesterClientData.CartLine> cart = new ArrayList<>(List.of(first, second));

        List<RequesterClientData.CartLine> remaining = RequesterOrderResults.removeAcceptedBatchLines(
                cart, List.of(first, second), List.of(result("NO_SUPPLY"), result("RATE_LIMITED")));
        assertEquals(2, remaining.size());
        assertSame(first, remaining.get(0));
        assertSame(second, remaining.get(1));
    }

    @Test
    void successColorUsesInternalStatusesRatherThanLocalizedText() {
        assertTrue(RequesterOrderResults.allAccepted(List.of(result("ACCEPTED"), result("ACCEPTED"))));
        assertFalse(RequesterOrderResults.allAccepted(List.of(result("ACCEPTED"), result("NO_SUPPLY"))));
        assertFalse(RequesterOrderResults.allAccepted(List.of()));
    }

    private static RequesterClientData.CartLine line(int amount) {
        return new RequesterClientData.CartLine(new ItemStack(Items.DIAMOND), amount);
    }

    private static RequesterOrderResultPacket.LineResult result(String status) {
        return new RequesterOrderResultPacket.LineResult(new ItemStack(Items.DIAMOND), 576, status, 0, List.of());
    }
}
