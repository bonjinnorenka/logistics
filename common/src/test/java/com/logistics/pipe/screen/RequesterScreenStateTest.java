package com.logistics.pipe.screen;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.core.lib.platform.ClientNetworking;
import com.logistics.pipe.network.packet.RequestItemPacket;
import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import com.logistics.pipe.requester.RequesterItemIdentity;
import com.logistics.pipe.ui.RequesterScreenHandler;
import com.logistics.test.MinecraftTestEnvironment;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Requester screen state")
class RequesterScreenStateTest extends MinecraftTestEnvironment {

    @Test
    @DisplayName("cache-hit browse refreshes still update the request button state")
    void cacheHitRefreshUpdatesRequestButton() throws Exception {
        RequesterScreen screen = screen(1);
        Button button = button();
        button.active = false;
        setField(screen, "requestButton", button);
        selectDiamond(screen);
        setField(screen, "browserSignature", signature(screen));

        invoke(screen, "refreshVisible(false)");
        assertThat(button.active).isTrue();

        setField(screen, "orderInFlight", true);
        invoke(screen, "refreshVisible(false)");
        assertThat(button.active).isFalse();

        setField(screen, "orderInFlight", false);
        setField(screen, "mode", mode("CART"));
        invoke(screen, "refreshVisible(false)");
        assertThat(button.active).isFalse();
    }

    @Test
    @DisplayName("single order start disables the button and a matching result re-enables it")
    void orderStartAndResultUpdateRequestButton() throws Exception {
        RequesterScreen screen = screen(1);
        Button button = button();
        button.active = true;
        setField(screen, "requestButton", button);
        setField(screen, "amountBox", amountBox("3"));
        selectDiamond(screen);
        AtomicReference<CustomPacketPayload> sent = new AtomicReference<>();
        Field senderField = ClientNetworking.class.getDeclaredField("sender");
        senderField.setAccessible(true);
        Object previousSender = senderField.get(null);
        senderField.set(null, (ClientNetworking.Sender) sent::set);
        try {
            invoke(screen, "requestSelected()");
        } finally {
            senderField.set(null, previousSender);
        }

        assertThat(sent.get()).isInstanceOf(RequestItemPacket.class);
        RequestItemPacket packet = (RequestItemPacket) sent.get();
        assertThat(packet.amount()).isEqualTo(3);
        assertThat(packet.containerId()).isEqualTo(1);
        assertThat(getBoolean(screen, "orderInFlight")).isTrue();
        assertThat(button.active).isFalse();

        screen.handleOrderResult(new RequesterOrderResultPacket(1, BlockPos.ZERO, packet.nonce(), List.of(
                new RequesterOrderResultPacket.LineResult(new ItemStack(Items.DIAMOND), 3, "INVALID_REQUESTER", 0, List.of()))));

        assertThat(getBoolean(screen, "orderInFlight")).isFalse();
        assertThat(button.active).isTrue();
    }

    @Test
    @DisplayName("order timeout re-enables the browse-mode request button")
    void orderTimeoutUpdatesRequestButton() throws Exception {
        RequesterScreen screen = screen(1);
        Button button = button();
        button.active = false;
        setField(screen, "requestButton", button);
        selectDiamond(screen);
        setField(screen, "browserSignature", signature(screen));
        setField(screen, "lastPersistedSearch", "");
        setField(screen, "orderInFlight", true);
        setField(screen, "orderSentAt", System.currentTimeMillis() - 6_000);

        screen.containerTick();

        assertThat(getBoolean(screen, "orderInFlight")).isFalse();
        assertThat(button.active).isTrue();
    }

    @Test
    @DisplayName("single-order requests are defensively limited to browse mode")
    void requestSelectedIsIgnoredOutsideBrowseMode() throws Exception {
        RequesterScreen screen = screen(1);
        selectDiamond(screen);
        setField(screen, "mode", mode("CART"));

        invoke(screen, "requestSelected()");

        assertThat(getBoolean(screen, "orderInFlight")).isFalse();
    }

    private static RequesterScreen screen(int containerId) {
        return new RequesterScreen(
                new RequesterScreenHandler(containerId, new SimpleContainer(36)),
                new Inventory(null),
                Component.empty());
    }

    private static Button button() {
        return Button.builder(Component.empty(), ignored -> {}).bounds(0, 0, 20, 16).build();
    }

    private static EditBox amountBox(String value) {
        EditBox box = new EditBox(null, 0, 0, 20, 16, Component.empty());
        box.setValue(value);
        return box;
    }

    private static void selectDiamond(RequesterScreen screen) throws Exception {
        ItemStack stack = new ItemStack(Items.DIAMOND);
        screen.getMenu().applySync(new SyncRequesterInventoryPacket(
                screen.getMenu().containerId, BlockPos.ZERO, 1, 0, 1, true,
                List.of(new SyncRequesterInventoryPacket.Entry(stack, 7, false)), List.of()));
        setField(screen, "selected", RequesterItemIdentity.of(stack));
        setField(screen, "selectedStack", stack);
    }

    private static String signature(RequesterScreen screen) throws Exception {
        RequesterClientData data = RequesterClientData.get();
        return "" + '\u0001' + getField(screen, "filter") + '\u0001' + getField(screen, "sort") + '\u0001' + getField(screen, "ascending")
                + '\u0001' + getField(screen, "cols") + '\u0001' + getField(screen, "rows")
                + '\u0001' + screen.getMenu().syncState().revision() + '\u0001' + data.mutationVersion();
    }

    private static Object mode(String name) throws Exception {
        Class<?> type = Class.forName("com.logistics.pipe.screen.RequesterScreen$Mode");
        @SuppressWarnings({"unchecked", "rawtypes"})
        Object value = Enum.valueOf((Class<? extends Enum>) type.asSubclass(Enum.class), name);
        return value;
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = RequesterScreen.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static boolean getBoolean(Object target, String name) throws Exception {
        Field field = RequesterScreen.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getBoolean(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = RequesterScreen.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static void invoke(Object target, String call) throws Exception {
        if (call.equals("refreshVisible(false)")) {
            Method method = RequesterScreen.class.getDeclaredMethod("refreshVisible", boolean.class);
            method.setAccessible(true);
            method.invoke(target, false);
            return;
        }
        if (!call.endsWith("()")) throw new IllegalArgumentException(call);
        String name = call.substring(0, call.length() - 2);
        Method method = RequesterScreen.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(target);
    }
}
