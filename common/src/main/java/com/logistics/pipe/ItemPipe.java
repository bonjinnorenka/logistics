package com.logistics.pipe;

import com.logistics.LogisticsConfigHost;
import com.logistics.LogisticsPipe;

import com.logistics.core.lib.pipe.DispatchableModule;
import com.logistics.core.lib.pipe.FluidDispatchableModule;
import com.logistics.core.lib.pipe.IModuleHost;
import com.logistics.core.lib.pipe.ItemAcceptingModule;
import com.logistics.core.lib.pipe.Module;
import com.logistics.core.lib.pipe.OrderCapacityModule;
import com.logistics.core.lib.pipe.NetworkRoutingModule;
import com.logistics.core.lib.pipe.OrderRoutingModule;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.core.lib.pipe.RoutePlan;
import com.logistics.core.lib.pipe.RoutingModule;
import com.logistics.core.lib.pipe.TickingModule;
import com.logistics.core.lib.pipe.TransferHandlerModule;
import com.logistics.core.lib.pipe.TravelingItem;
import com.logistics.core.lib.storage.IItemKey;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import org.jetbrains.annotations.Nullable;

/**
 * An item transport pipe: a {@link Pipe} that routes {@link TravelingItem}s, dispatches network orders,
 * and applies item physics (acceleration/drag/max-speed). Item-transport behavior is composed from
 * {@link Module}s (routing, dispatch, ticking, transfer handling); {@link ChassisPipe} extends this to
 * support runtime-installed modules.
 */
public class ItemPipe extends Pipe {
    private static final ConcurrentHashMap<Class<?>, Boolean> CAN_ACCEPT_OVERRIDE_CACHE = new ConcurrentHashMap<>();

    private boolean staticFiltersPipeIngressComputed;
    private boolean staticFiltersPipeIngress;
    private boolean staticTickingModulesComputed;
    private boolean staticTickingModules;

    public ItemPipe(Module... modules) {
        super(modules);
    }

    @Override
    public ItemPipe withEnergy() {
        super.withEnergy();
        return this;
    }

    /**
     * Returns a module of the given type, considering dynamic modules when a block entity is available.
     * Subclasses (e.g. {@link ChassisPipe}) override this to support runtime-installed modules.
     */
    public <T extends Module> T getModule(Class<T> moduleClass, PipeBlockEntity entity) {
        return getModule(moduleClass);
    }

    @Override
    public <T extends Module> T getModule(Class<T> moduleClass, IModuleHost host) {
        if (host instanceof PipeBlockEntity pbe) {
            return getModule(moduleClass, pbe);
        }
        return getModule(moduleClass);
    }

    public <T extends Module> T getModule(Class<T> moduleClass, PipeBlockEntity entity, @Nullable String stateKey) {
        if (stateKey == null) {
            return getModule(moduleClass, entity);
        }
        for (Module module : getModules(entity)) {
            if (moduleClass.isInstance(module) && stateKey.equals(module.getStateKey())) {
                return moduleClass.cast(module);
            }
        }
        return null;
    }

    /**
     * Returns all modules for this pipe. For chassis pipes, includes dynamically-installed modules.
     */
    public List<Module> getModules(PipeBlockEntity entity) {
        return getStaticModules();
    }

    /** Run detach lifecycle for every module when the pipe block itself is removed. */
    public void detachModules(PipeBlockEntity entity) {
        PipeContext ctx = entity.createContext();
        for (Module module : getModules(entity)) {
            module.onDetach(ctx);
        }
    }

    /**
     * Dispatches polymorphically so chassis-pipe overrides are respected in all base-class methods.
     */
    @Override
    protected List<Module> getModules(PipeContext ctx) {
        if (ctx.blockEntity() instanceof PipeBlockEntity pbe) {
            return getModules(pbe);
        }
        return getStaticModules();
    }

    /**
     * Fixed item speed for this pipe. The first module override wins; ordinary transport pipes
     * fall back to the configured normal transport speed.
     */
    public float getMaxSpeed(PipeContext ctx) {
        List<Module> modules = getModules(ctx);
        for (int i = 0, size = modules.size(); i < size; i++) {
            float max = modules.get(i).getMaxSpeed(ctx);
            if (max > 0f) {
                return max;
            }
        }
        return LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_MAX_SPEED);
    }

    public RoutePlan route(PipeContext ctx, TravelingItem item, List<Direction> options) {
        List<Module> modules = getModules(ctx);
        for (int i = 0, size = modules.size(); i < size; i++) {
            if (modules.get(i) instanceof RoutingModule router) {
                RoutePlan plan = router.route(ctx, item, options);
                if (plan.getType() != RoutePlan.Type.PASS) {
                    return plan;
                }
            }
        }
        return RoutePlan.pass();
    }

    /** Whether an order-terminal module runs before the network-wide router in this pipe. */
    public boolean orderDestinationPrecedesNetworkRouting(PipeContext ctx) {
        for (Module module : getModules(ctx)) {
            if (module instanceof OrderRoutingModule) return true;
            if (module instanceof NetworkRoutingModule) return false;
        }
        return false;
    }

    /**
     * Resolve the endpoint face chosen by order-terminal modules only. Unlike {@link #route},
     * this excludes network-wide routers so capacity probing cannot recursively ask for the
     * network currently being constructed.
     */
    public RoutePlan routeOrderDestination(PipeContext ctx, TravelingItem item, List<Direction> options) {
        for (Module module : getModules(ctx)) {
            if (module instanceof OrderRoutingModule router) {
                RoutePlan plan = router.route(ctx, item, options);
                if (plan.getType() != RoutePlan.Type.PASS) {
                    return plan;
                }
            }
        }
        return RoutePlan.pass();
    }

    /**
     * Give modules a chance to handle transfer of a TravelingItem into an adjacent non-pipe storage.
     * Returns null if a module fully handled the transfer, or the item (possibly modified) otherwise.
     */
    @Nullable
    public TravelingItem handleTransfer(PipeContext ctx, TravelingItem item, Direction direction) {
        TravelingItem current = item;
        for (Module module : getModules(ctx)) {
            if (module instanceof TransferHandlerModule handler) {
                current = handler.onTransferToStorage(ctx, current, direction);
                if (current == null) return null;
            }
        }
        return current;
    }

    /**
     * Called when an item is inserted from an external (non-pipe) source before the default single
     * TravelingItem is created. Stops at the first module that returns true (handled).
     */
    public boolean onExternalInsert(PipeContext ctx, ItemStack stack, Direction from) {
        for (Module module : getModules(ctx)) {
            if (module.onExternalInsert(ctx, stack, from)) return true;
        }
        return false;
    }

    /** Whether any installed module can reject pipe-to-pipe ingress for {@code entity}. */
    /** Whether any installed module requires the pipe's cargo-processing tick while empty. */
    public boolean hasTickingModules(PipeBlockEntity entity) {
        List<Module> modules = getModules(entity);
        if (modules == getStaticModules()) {
            if (!staticTickingModulesComputed) {
                staticTickingModules = scansTickingModules(modules);
                staticTickingModulesComputed = true;
            }
            return staticTickingModules;
        }
        return scansTickingModules(modules);
    }

    private static boolean scansTickingModules(List<Module> modules) {
        for (int i = 0, size = modules.size(); i < size; i++) {
            if (modules.get(i) instanceof TickingModule) {
                return true;
            }
        }
        return false;
    }

    public boolean filtersPipeIngress(PipeBlockEntity entity) {
        List<Module> modules = getModules(entity);
        if (modules == getStaticModules()) {
            if (!staticFiltersPipeIngressComputed) {
                staticFiltersPipeIngress = scansPipeIngress(modules);
                staticFiltersPipeIngressComputed = true;
            }
            return staticFiltersPipeIngress;
        }
        return scansPipeIngress(modules);
    }

    private static boolean scansPipeIngress(List<Module> modules) {
        for (int i = 0, size = modules.size(); i < size; i++) {
            Module module = modules.get(i);
            if (module.filtersPipeIngress() || overridesCanAcceptFrom(module)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Fail closed when a module overrides the ingress predicate but forgets to advertise it. This keeps
     * the saturated-network fast path from diverging when a future module adds directional rejection.
     */
    private static boolean overridesCanAcceptFrom(Module module) {
        return CAN_ACCEPT_OVERRIDE_CACHE.computeIfAbsent(module.getClass(), type -> {
            try {
                return type.getMethod("canAcceptFrom", PipeContext.class, Direction.class, ItemStack.class)
                        .getDeclaringClass() != Module.class;
            } catch (NoSuchMethodException e) {
                return true;
            }
        });
    }

    public boolean canAcceptFrom(PipeContext ctx, Direction from, ItemStack stack) {
        // Default behavior: pipes only accept items from other pipes (not from inventories/hoppers),
        // preserving the extraction energy cost. Modules may explicitly permit non-pipe insertion.
        List<Module> modules = getModules(ctx);
        if (!ctx.isNeighborPipe(from)) {
            boolean allowed = false;
            for (int i = 0, size = modules.size(); i < size; i++) {
                if (modules.get(i).canAcceptFromNonPipe(ctx, from)) {
                    allowed = true;
                    break;
                }
            }
            if (!allowed) return false;
        }

        for (int i = 0, size = modules.size(); i < size; i++) {
            if (!modules.get(i).canAcceptFrom(ctx, from, stack)) {
                return false;
            }
        }
        return true;
    }

    public void onConnectionsChanged(PipeContext ctx, List<Direction> connected) {
        for (Module module : getModules(ctx)) {
            module.onConnectionsChanged(ctx, connected);
        }
    }

    public void onTick(PipeContext ctx) {
        if (ctx.world().isClientSide()) return;
        for (Module module : getModules(ctx)) {
            if (module instanceof TickingModule ticking) {
                ticking.onTick(ctx);
            }
        }
    }

    public boolean matchesSinkFilter(PipeContext ctx, ItemStack stack) {
        for (Module module : getModules(ctx)) {
            if (module instanceof ItemAcceptingModule sink && sink.acceptsItem(ctx, stack)) {
                return true;
            }
        }
        return false;
    }

    /** The face the first module accepting {@code stack} would unload it to, if it has one. */
    @Nullable
    public Direction unloadFaceFor(PipeContext ctx, ItemStack stack) {
        for (Module module : getModules(ctx)) {
            if (module instanceof ItemAcceptingModule sink && sink.acceptsItem(ctx, stack)) {
                return sink.unloadFace(ctx);
            }
        }
        return null;
    }

    /**
     * Destination insertion capacity after module-specific transfer semantics. {@code fallback}
     * is the generic capability simulation and is used when no module overrides it.
     */
    public long insertableForOrder(
            PipeContext ctx, ItemStack stack, Direction direction, long fallback) {
        for (Module module : getModules(ctx)) {
            if (module instanceof OrderCapacityModule capacity) {
                long exact = capacity.insertableForOrder(ctx, stack, direction);
                if (exact >= 0) return exact;
            }
        }
        return fallback;
    }

    /**
     * Dispatch items to a requester by asking the first module that can fulfill to extract.
     *
     * @return actual amount dispatched (&gt;0), -1 if the provider is temporarily busy (deferred),
     *         or 0 if no module could fulfill
     */
    public long dispatch(PipeContext ctx, BlockPos requester, IItemKey item, long amount, UUID deliveryId) {
        if (ctx.world().isClientSide()) return 0;
        for (Module module : getModules(ctx)) {
            if (module instanceof DispatchableModule dispatchable) {
                long dispatched = dispatchable.onDispatch(ctx, requester, item, amount, deliveryId);
                if (dispatched != 0) return dispatched; // propagate both success (>0) and deferred (<0)
            }
        }
        return 0;
    }

    /**
     * Dispatch fluid to a requester by asking the first module that can fulfill to extract — the fluid
     * analogue of {@link #dispatch}.
     *
     * @return actual mB dispatched (0 if no module could fulfill)
     */
    public long dispatchFluid(PipeContext ctx, BlockPos requester, Fluid fluid, long amountMb, UUID deliveryId) {
        if (ctx.world().isClientSide()) return 0;
        for (Module module : getModules(ctx)) {
            if (module instanceof FluidDispatchableModule dispatchable) {
                long dispatched = dispatchable.onFluidDispatch(ctx, requester, fluid, amountMb, deliveryId);
                if (dispatched != 0) return dispatched;
            }
        }
        return 0;
    }

    // Energy capability check for low-tier energy sources.
    public boolean acceptsLowTierEnergyFrom(PipeContext ctx, Direction from) {
        if (!hasEnergy()) {
            return false;
        }
        for (Module module : getModules(ctx)) {
            if (module.acceptsLowTierEnergyFrom(ctx, from)) {
                return true;
            }
        }
        return false;
    }
}
