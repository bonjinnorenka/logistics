package com.logistics.core.lib.network;

/**
 * Independent supply facts for one item.
 *
 * @param stock physical stock currently advertised by real providers
 * @param craftable whether a dynamic provider can produce the item on demand
 */
public record SupplyCapability(long stock, boolean craftable) {}
