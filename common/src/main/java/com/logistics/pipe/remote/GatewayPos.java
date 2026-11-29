package com.logistics.pipe.remote;

import java.util.Objects;

import net.minecraft.core.BlockPos;
import com.logistics.core.lib.resource.ResourceId;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

/**
 * Identifies one gateway block across the whole server.
 *
 * <p>A {@link BlockPos} alone is not enough: every dimension shares the same coordinate space, so
 * {@code (10, 64, 10)} in the overworld and in the nether are two different gateways. Pairing them
 * by position alone would join a gateway to itself.
 *
 * @param dimension the dimension's registry id, e.g. {@code minecraft:overworld}
 * @param pos       the block position inside that dimension
 */
public record GatewayPos(ResourceLocation dimension, BlockPos pos) {

    public GatewayPos {
        Objects.requireNonNull(dimension, "dimension must not be null");
        Objects.requireNonNull(pos, "pos must not be null");
    }

    public static GatewayPos of(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> key, BlockPos pos) {
        return new GatewayPos(key.location(), pos);
    }

    @Nullable
    public static GatewayPos tryParse(@Nullable String value) {
        if (value == null || value.isEmpty()) return null;
        int slash = value.indexOf('/');
        if (slash <= 0 || slash == value.length() - 1) return null;
        ResourceId parsed =
                ResourceId.tryParse(value.substring(0, slash));
        int[] xyz = parsePos(value.substring(slash + 1));
        if (parsed == null || xyz == null) return null;
        return new GatewayPos(parsed.toIdentifier(), new BlockPos(xyz[0], xyz[1], xyz[2]));
    }

    /** {@code minecraft:overworld/10,64,10}. */
    public String serialize() {
        return dimension + "/" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    private static int @Nullable [] parsePos(String text) {
        String[] parts = text.split(",");
        if (parts.length != 3) return null;
        int[] out = new int[3];
        for (int i = 0; i < 3; i++) {
            try {
                out[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return out;
    }

    @Override
    public String toString() {
        return serialize();
    }
}
