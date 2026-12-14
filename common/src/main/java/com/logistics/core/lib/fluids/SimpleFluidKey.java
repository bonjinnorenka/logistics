package com.logistics.core.lib.fluids;

import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A concrete, immutable {@link IFluidKey} over a vanilla {@link Fluid} and component patch.
 *
 * <p>Useful for constructing keys in common code (e.g. water, a potion-bearing water variant) without
 * a loader-specific fluid type. Equality matches any other {@link IFluidKey} with the same fluid and
 * components, consistent with the loader adapters.
 */
public record SimpleFluidKey(Fluid fluid, DataComponentPatch components) implements IFluidKey {

    public SimpleFluidKey {
        Objects.requireNonNull(fluid, "fluid");
        Objects.requireNonNull(components, "components");
    }

    public static final SimpleFluidKey BLANK = new SimpleFluidKey(Fluids.EMPTY, DataComponentPatch.EMPTY);

    private static final ConcurrentHashMap<Fluid, SimpleFluidKey> COMPONENTLESS = new ConcurrentHashMap<>();

    /** Componentless keys are interned because the same fluid token propagates through every parcel hop. */
    public static SimpleFluidKey of(Fluid fluid) {
        return COMPONENTLESS.computeIfAbsent(fluid, key -> new SimpleFluidKey(key, DataComponentPatch.EMPTY));
    }

    public static SimpleFluidKey of(Fluid fluid, DataComponentPatch components) {
        return components == DataComponentPatch.EMPTY ? of(fluid) : new SimpleFluidKey(fluid, components);
    }

    @Override
    public Fluid getFluid() {
        return fluid;
    }

    @Override
    public DataComponentPatch getComponents() {
        return components;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof IFluidKey other
                && fluid == other.getFluid()
                && (components == other.getComponents() || components.equals(other.getComponents()));
    }

    @Override
    public int hashCode() {
        return 31 * fluid.hashCode() + components.hashCode();
    }
}
