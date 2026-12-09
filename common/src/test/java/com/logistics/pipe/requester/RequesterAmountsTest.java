package com.logistics.pipe.requester;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RequesterAmountsTest {
    @Test
    void compactStockValues() {
        assertEquals("0", RequesterAmounts.formatStock(0));
        assertEquals("999", RequesterAmounts.formatStock(999));
        assertEquals("1K", RequesterAmounts.formatStock(1_000));
        assertEquals("1.5K", RequesterAmounts.formatStock(1_500));
        assertEquals("100K", RequesterAmounts.formatStock(100_000));
        assertEquals("1M", RequesterAmounts.formatStock(1_000_000));
        assertEquals("1.5M", RequesterAmounts.formatStock(1_500_000));
        assertEquals("1B", RequesterAmounts.formatStock(1_000_000_000));
        assertEquals("2.1B", RequesterAmounts.formatStock(2_147_483_648L));
    }

    @Test
    void amountIsClampedToProtocolCap() {
        assertEquals(1, RequesterAmounts.clamp(Integer.MIN_VALUE));
        assertEquals(1, RequesterAmounts.clamp(-5));
        assertEquals(1, RequesterAmounts.clamp(0));
        assertEquals(1, RequesterAmounts.clamp(1));
        assertEquals(575, RequesterAmounts.clamp(575));
        assertEquals(576, RequesterAmounts.clamp(576));
        assertEquals(577, RequesterAmounts.clamp(577));
        assertEquals(1_728, RequesterAmounts.clamp(1_728));
        assertEquals(3_456, RequesterAmounts.clamp(3_456));
        assertEquals(6_400, RequesterAmounts.clamp(6_400));
        assertEquals(10_000, RequesterAmounts.clamp(10_000));
        assertEquals(65_535, RequesterAmounts.clamp(65_535));
        assertEquals(65_536, RequesterAmounts.clamp(65_536));
        assertEquals(65_536, RequesterAmounts.clamp(65_537));
        assertEquals(65_536, RequesterAmounts.clamp(Integer.MAX_VALUE));
        assertEquals(999, RequesterAmounts.clamp(999));
        assertEquals(65_536, RequesterAmounts.clamp(99_999));
        assertEquals(1_000_000, RequesterAmounts.clamp(Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertEquals(10, RequesterAmounts.clamp(99, 10));
        assertEquals(64, RequesterAmounts.parse("64", 1));
        assertEquals(1, RequesterAmounts.parse("-64", 1));
        assertEquals(65_536, RequesterAmounts.parse("9999999", 1));
        assertEquals(1, RequesterAmounts.parse("not-a-number", 1));
    }

    @Test
    void stackTextUsesRealMaxStackSize() {
        assertEquals("1st", RequesterAmounts.stackText(64, 64));
        assertEquals("4st", RequesterAmounts.stackText(64, 16));
        assertEquals("9st", RequesterAmounts.stackText(9, 1));
        assertEquals("1st+5", RequesterAmounts.stackText(69, 64));
    }
}
