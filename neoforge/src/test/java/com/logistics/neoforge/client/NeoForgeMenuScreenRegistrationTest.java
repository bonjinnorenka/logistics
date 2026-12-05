package com.logistics.neoforge.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.LogisticsAutomation;
import com.logistics.LogisticsForestry;
import com.logistics.LogisticsPipe;
import com.logistics.LogisticsPower;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.inventory.MenuType;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Verifies the client-side menu/screen wiring itself. Server GameTests can prove that a menu was
 * created without exercising the client registry lookup that decides whether anything is displayed.
 */
@DisplayName("NeoForge menu screen registration")
class NeoForgeMenuScreenRegistrationTest {

    static {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @DisplayName("every pipe menu type has a client screen factory")
    void everyPipeMenuTypeHasScreenFactory() throws Exception {
        ensureMenuTypesRegistered();

        Map<MenuType<?>, MenuScreens.ScreenConstructor<?, ?>> registered = vanillaScreenRegistry();
        Map<MenuType<?>, MenuScreens.ScreenConstructor<?, ?>> snapshot = new HashMap<>(registered);
        try {
            RegisterMenuScreensEvent event = new RegisterMenuScreensEvent(registered);
            Method registerScreens = NeoForgeClientSetup.class.getDeclaredMethod(
                    "registerScreens", RegisterMenuScreensEvent.class);
            registerScreens.setAccessible(true);
            registerScreens.invoke(null, event);

            for (Field field : LogisticsPipe.SCREEN.class.getFields()) {
                if (!MenuType.class.isAssignableFrom(field.getType())) continue;
                MenuType<?> menuType = (MenuType<?>) field.get(null);
                assertThat(registered)
                        .as("screen registered for pipe menu %s", field.getName())
                        .containsKey(menuType);
            }
            assertThat(MenuScreens.selfTest())
                    .as("vanilla client menu registry has a screen for every registered menu type")
                    .isFalse();
        } finally {
            registered.clear();
            registered.putAll(snapshot);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<MenuType<?>, MenuScreens.ScreenConstructor<?, ?>> vanillaScreenRegistry() throws Exception {
        Field screens = MenuScreens.class.getDeclaredField("SCREENS");
        screens.setAccessible(true);
        return (Map<MenuType<?>, MenuScreens.ScreenConstructor<?, ?>>) screens.get(null);
    }

    private static void ensureMenuTypesRegistered() throws Exception {
        registerIfNull(LogisticsPipe.SCREEN.class, "ITEM_FILTER");
        registerIfNull(LogisticsPower.SCREEN.class, "STIRLING_ENGINE");
        registerIfNull(LogisticsAutomation.MENU.class, "KILN");
        registerIfNull(LogisticsForestry.MENU.class, "FARM");
    }

    private static void registerIfNull(Class<?> holder, String probeField) throws Exception {
        if (holder.getField(probeField).get(null) != null) return;
        Method register = holder.getDeclaredMethod("register");
        register.setAccessible(true);
        register.invoke(null);
    }
}
