package com.logistics.core.lib.network;

/**
 * Why an item order exists. Supplier orders additionally carry their target inventory so the
 * network can distinguish warehouse stock maintenance from ordinary machine consumption by
 * inspecting whether that inventory is provider-backed.
 */
public enum OrderPurpose {
    REQUEST,
    INGREDIENT,
    SUPPLIER
}
