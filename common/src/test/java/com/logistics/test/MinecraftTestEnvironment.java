package com.logistics.test;

import com.logistics.core.lib.storage.ItemStorageLookup;
import net.minecraft.SharedConstants;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;

/**
 * Base class for tests that require Minecraft's registry system.
 * Bootstraps the game environment once before all tests run.
 */
public abstract class MinecraftTestEnvironment {
    private static volatile boolean bootstrapped = false;

    @BeforeAll
    public static void bootstrapMinecraft() {
        // Double-checked locking with synchronization to prevent race conditions
        if (bootstrapped) {
            return;
        }

        synchronized (MinecraftTestEnvironment.class) {
            // Re-check inside synchronized block (double-checked locking pattern)
            if (bootstrapped) {
                return;
            }

            try {
                // Initialize Minecraft's shared constants (game version, protocol version, etc.)
                SharedConstants.tryDetectVersion();

                // Bootstrap registries (blocks, items, entities, etc.)
                // This is equivalent to what Minecraft does on startup
                Bootstrap.bootStrap();
                unfreezeRegistriesForContentRegistration();

                // Register the test-environment key factory so ItemStorageLookup.of() works
                // without a loader-specific implementation (Fabric/NeoForge).
                ItemStorageLookup.registerKeyFactory(TestItemKey::of);
            } catch (Exception e) {
                throw new RuntimeException("Failed to bootstrap Minecraft test environment", e);
            }

            // Verify registries are initialized (outside try block so IllegalStateException isn't wrapped).
            // Must run before `bootstrapped` is set: every later test class returns at the top, so
            // marking success first would leave them all reading an empty registry and passing vacuously.
            if (BuiltInRegistries.ITEM.size() == 0) {
                throw new IllegalStateException("Item registry not initialized");
            }

            bootstrapped = true;
        }
    }

    /**
     * Vanilla Bootstrap freezes every built-in registry, while these unit tests intentionally
     * register the mod's real content so they exercise production registration data. Loader test
     * frameworks normally hide this implementation detail; in loader-free vanilla tests reflection
     * is confined to this one bootstrap hook.
     */
    private static void unfreezeRegistriesForContentRegistration() throws Exception {
        java.lang.reflect.Field frozen = MappedRegistry.class.getDeclaredField("frozen");
        frozen.setAccessible(true);
        java.lang.reflect.Field intrusiveHolders = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
        intrusiveHolders.setAccessible(true);
        @SuppressWarnings("unchecked")
        Registry<Registry<?>> root = (Registry<Registry<?>>) BuiltInRegistries.REGISTRY;
        if (root instanceof MappedRegistry<?> mapped) {
            frozen.setBoolean(mapped, false);
        }
        for (Registry<?> registry : root) {
            if (registry instanceof MappedRegistry<?> mapped) {
                frozen.setBoolean(mapped, false);
                // Blocks, items and block entity types allocate their holders in their constructors.
                // freeze() discards the empty pending-holder map, so restore it only for those registries.
                if ((mapped.key() == Registries.BLOCK || mapped.key() == Registries.ITEM
                                || mapped.key() == Registries.BLOCK_ENTITY_TYPE)
                        && intrusiveHolders.get(mapped) == null) {
                    intrusiveHolders.set(mapped, new java.util.IdentityHashMap<>());
                }
            }
        }
    }

    /**
     * Registry access for codecs that need it (e.g. {@code ItemStack.CODEC}).
     *
     * <p>Built from the bootstrapped built-in registries, so a test can serialize an item with its
     * data components exactly as a live save does.
     */
    public static RegistryAccess registries() {
        bootstrapMinecraft();
        return RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
    }

    /**
     * Verifies that a registry has been populated.
     * Useful for debugging test setup issues.
     */
    protected static void assertRegistryPopulated(Registry<?> registry, String name) {
        if (registry.size() == 0) {
            throw new AssertionError(name + " registry is empty - bootstrap may have failed");
        }
    }
}
