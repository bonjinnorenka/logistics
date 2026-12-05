package com.logistics.pipe.remote;

/**
 * Which end of a gateway pair a block is.
 *
 * <p>Persisted by ordinal-free name in NBT, so a save keeps its meaning if this enum is reordered.
 */
public enum GatewayRole {
    /** Central side: shares the main logistics network's stock with its paired edge. */
    HUB("hub"),
    /** Branch side: the remote site that orders from its paired hub. */
    EDGE("edge");

    private final String serializedName;

    GatewayRole(String serializedName) {
        this.serializedName = serializedName;
    }

    public String getSerializedName() {
        return serializedName;
    }

    /** Resolve by serialized name, or {@code null} when the name is unknown. */
    public static GatewayRole byName(String name) {
        for (GatewayRole role : values()) {
            if (role.serializedName.equals(name)) return role;
        }
        return null;
    }

    /** The role this one is paired with. */
    public GatewayRole other() {
        return this == HUB ? EDGE : HUB;
    }
}
