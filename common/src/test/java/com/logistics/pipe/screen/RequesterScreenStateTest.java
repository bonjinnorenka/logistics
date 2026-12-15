package com.logistics.pipe.screen;

import static org.assertj.core.api.Assertions.assertThat;

import com.logistics.core.lib.platform.ClientNetworking;
import com.logistics.pipe.network.packet.MaxAmountResultPacket;
import com.logistics.pipe.network.packet.RequestBatchOrderPacket;
import com.logistics.pipe.network.packet.RequestItemPacket;
import com.logistics.pipe.network.packet.RequesterOrderResultPacket;
import com.logistics.pipe.network.packet.SyncRequesterInventoryPacket;
import com.logistics.pipe.requester.RequesterItemIdentity;
import com.logistics.pipe.ui.RequesterScreenHandler;
import com.logistics.test.MinecraftTestEnvironment;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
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
        assertThat(button.active).isFalse(); // the post-order cooldown still applies
        setField(screen, "orderCooldownUntil", 0L);
        setField(screen, "browserSignature", signature(screen));
        invoke(screen, "refreshVisible(false)");
        assertThat(button.active).isTrue();
    }

    @Test
    @DisplayName("order timeout retransmits the same nonce instead of placing a new order")
    void orderTimeoutRetransmitsSameNonce() throws Exception {
        RequesterScreen screen = screen(1);
        Button button = button();
        button.active = false;
        setField(screen, "requestButton", button);
        selectDiamond(screen);
        setField(screen, "browserSignature", signature(screen));
        setField(screen, "lastPersistedSearch", "");
        setField(screen, "orderInFlight", true);
        setField(screen, "orderSentAt", System.currentTimeMillis() - 6_000);
        setField(screen, "orderNonce", 123456789L);
        setField(screen, "pendingOrderItem", new ItemStack(Items.DIAMOND));
        setField(screen, "pendingOrderAmount", 3);
        AtomicReference<CustomPacketPayload> sent = new AtomicReference<>();
        Field senderField = ClientNetworking.class.getDeclaredField("sender");
        senderField.setAccessible(true);
        Object previousSender = senderField.get(null);
        senderField.set(null, (ClientNetworking.Sender) sent::set);
        try {
            screen.containerTick();
        } finally {
            senderField.set(null, previousSender);
        }

        assertThat(getBoolean(screen, "orderInFlight")).isTrue();
        assertThat(sent.get()).isInstanceOf(RequestItemPacket.class);
        RequestItemPacket retransmitted = (RequestItemPacket) sent.get();
        assertThat(retransmitted.nonce()).isEqualTo(123456789L);
        assertThat(retransmitted.amount()).isEqualTo(3);
        assertThat(retransmitted.stack().is(Items.DIAMOND)).isTrue();
        assertThat(button.active).isFalse();
    }


    @Test
    @DisplayName("unknown single-order outcome unlocks input and manual retry reuses the original nonce")
    void unknownSingleOrderUnlocksAndManualRetryReusesNonce() throws Exception {
        RequesterScreen screen = screen(1);
        Button button = button();
        button.active = false;
        setField(screen, "requestButton", button);
        setField(screen, "amountBox", amountBox("3"));
        selectDiamond(screen);
        setField(screen, "browserSignature", signature(screen));
        setField(screen, "lastPersistedSearch", "");
        setField(screen, "orderInFlight", true);
        setField(screen, "orderSentAt", System.currentTimeMillis() - 6_000);
        setField(screen, "orderRetransmits", 3);
        setField(screen, "orderNonce", 123456789L);
        setField(screen, "pendingOrderItem", new ItemStack(Items.DIAMOND));
        setField(screen, "pendingOrderAmount", 3);

        screen.containerTick();

        assertThat(getBoolean(screen, "orderInFlight")).isFalse();
        setField(screen, "orderCooldownUntil", 0L);
        invoke(screen, "refreshVisible(false)");
        assertThat(button.active).isTrue();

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
        assertThat(((RequestItemPacket) sent.get()).nonce()).isEqualTo(123456789L);
    }


    @Test
    @DisplayName("quantity step buttons use item counts and the specified one-value transitions")
    void quantityStepButtonsMatchSpecifiedArithmetic() throws Exception {
        RequesterScreen screen = screen(1);
        EditBox box = amountBox("1");
        setField(screen, "amountBox", box);

        invokeAdjust(screen, 10);
        assertThat(box.getValue()).isEqualTo("10");
        box.setValue("1");
        invokeAdjust(screen, 64);
        assertThat(box.getValue()).isEqualTo("64");
        box.setValue("10");
        invokeAdjust(screen, 64);
        assertThat(box.getValue()).isEqualTo("74");
        box.setValue("64");
        invokeAdjust(screen, 10);
        assertThat(box.getValue()).isEqualTo("74");
        box.setValue("64");
        invokeAdjust(screen, -64);
        assertThat(box.getValue()).isEqualTo("1");
        box.setValue("1");
        invokeAdjust(screen, -64);
        assertThat(box.getValue()).isEqualTo("1");
        box.setValue("1000000");
        invokeAdjust(screen, 1);
        assertThat(box.getValue()).isEqualTo("65536");
    }


    @Test
    @DisplayName("mouse wheel steps are item-count based")
    void mouseWheelStepsAreItemCounts() {
        assertThat(RequesterScreen.wheelStep(false, false)).isEqualTo(1);
        assertThat(RequesterScreen.wheelStep(false, true)).isEqualTo(10);
        assertThat(RequesterScreen.wheelStep(true, false)).isEqualTo(64);
        assertThat(RequesterScreen.wheelStep(true, true)).isEqualTo(64);
    }


    @Test
    @DisplayName("matching MAX result fills the calculated amount and unlocks the button")
    void matchingMaxResultFillsCalculatedAmount() throws Exception {
        RequesterScreen screen = screen(1);
        EditBox box = amountBox("1");
        setField(screen, "amountBox", box);
        selectDiamond(screen);
        long revision = screen.getMenu().syncState().revision();
        setField(screen, "maxInFlight", true);
        setField(screen, "maxNonce", 42L);
        setField(screen, "maxTarget", new ItemStack(Items.DIAMOND));
        setField(screen, "maxInventoryRevision", revision);

        screen.handleMaxAmount(new MaxAmountResultPacket(1, BlockPos.ZERO, 42L,
                new ItemStack(Items.DIAMOND), 65_536L, revision, MaxAmountResultPacket.STATUS_EXACT));

        assertThat(box.getValue()).isEqualTo("65536");
        assertThat(getBoolean(screen, "maxInFlight")).isFalse();
    }

    @Test
    @DisplayName("stale or mismatched MAX results are ignored")
    void staleOrMismatchedMaxResultsAreIgnored() throws Exception {
        RequesterScreen screen = screen(1);
        EditBox box = amountBox("1");
        setField(screen, "amountBox", box);
        selectDiamond(screen);
        long revision = screen.getMenu().syncState().revision();
        setField(screen, "maxInFlight", true);
        setField(screen, "maxNonce", 42L);
        setField(screen, "maxTarget", new ItemStack(Items.DIAMOND));
        setField(screen, "maxInventoryRevision", revision);

        screen.handleMaxAmount(new MaxAmountResultPacket(1, BlockPos.ZERO, 43L,
                new ItemStack(Items.DIAMOND), 65_536L, revision, MaxAmountResultPacket.STATUS_EXACT));
        screen.handleMaxAmount(new MaxAmountResultPacket(1, BlockPos.ZERO, 42L,
                new ItemStack(Items.EMERALD), 65_536L, revision, MaxAmountResultPacket.STATUS_EXACT));
        screen.handleMaxAmount(new MaxAmountResultPacket(1, BlockPos.ZERO, 42L,
                new ItemStack(Items.DIAMOND), 65_536L, revision + 1, MaxAmountResultPacket.STATUS_EXACT));

        assertThat(box.getValue()).isEqualTo("1");
        assertThat(getBoolean(screen, "maxInFlight")).isTrue();
    }

    @Test
    @DisplayName("unknown single-order intent survives screen close and is reused after reopening")
    void unknownSingleOrderIntentSurvivesScreenCloseAndReopen() throws Exception {
        BlockPos pos = new BlockPos(931, 1, 0);
        RequesterScreen first = screen(1);
        first.getMenu().setPipePos(pos);
        setField(first, "amountBox", amountBox("3"));
        selectDiamond(first);
        AtomicReference<CustomPacketPayload> firstSent = new AtomicReference<>();
        Field senderField = ClientNetworking.class.getDeclaredField("sender");
        senderField.setAccessible(true);
        Object previousSender = senderField.get(null);
        senderField.set(null, (ClientNetworking.Sender) firstSent::set);
        try {
            invoke(first, "requestSelected()");
        } finally {
            senderField.set(null, previousSender);
        }
        long originalNonce = ((RequestItemPacket) firstSent.get()).nonce();

        // The first screen is discarded without a result, as happens when the GUI is closed while
        // the response is missing. A new screen instance must not mint a fresh nonce for the same intent.
        RequesterScreen reopened = screen(2);
        reopened.getMenu().setPipePos(pos);
        setField(reopened, "amountBox", amountBox("3"));
        selectDiamond(reopened);
        AtomicReference<CustomPacketPayload> reopenedSent = new AtomicReference<>();
        senderField.set(null, (ClientNetworking.Sender) reopenedSent::set);
        try {
            invoke(reopened, "requestSelected()");
        } finally {
            senderField.set(null, previousSender);
        }

        RequestItemPacket replayed = (RequestItemPacket) reopenedSent.get();
        assertThat(replayed.nonce()).isEqualTo(originalNonce);
        assertThat(replayed.containerId()).isEqualTo(2);

        reopened.handleOrderResult(new RequesterOrderResultPacket(2, pos, originalNonce, List.of(
                new RequesterOrderResultPacket.LineResult(new ItemStack(Items.DIAMOND), 3, "INVALID_REQUESTER", 0, List.of()))));
        RequesterScreen afterKnownResult = screen(3);
        afterKnownResult.getMenu().setPipePos(pos);
        setField(afterKnownResult, "amountBox", amountBox("3"));
        selectDiamond(afterKnownResult);
        AtomicReference<CustomPacketPayload> intentionalSent = new AtomicReference<>();
        senderField.set(null, (ClientNetworking.Sender) intentionalSent::set);
        try {
            invoke(afterKnownResult, "requestSelected()");
        } finally {
            senderField.set(null, previousSender);
        }
        assertThat(((RequestItemPacket) intentionalSent.get()).nonce()).isNotEqualTo(originalNonce);
        RequesterPendingOrders.clearForTests();
    }

    @Test
    @DisplayName("unknown batch intent survives screen close and is reused after reopening")
    void unknownBatchIntentSurvivesScreenCloseAndReopen() throws Exception {
        BlockPos pos = new BlockPos(932, 1, 0);
        List<RequesterClientData.CartLine> cartLines = List.of(
                new RequesterClientData.CartLine(new ItemStack(Items.DIAMOND), 3),
                new RequesterClientData.CartLine(new ItemStack(Items.EMERALD), 2));
        RequesterScreen first = screen(1);
        first.getMenu().setPipePos(pos);
        setField(first, "cart", new ArrayList<>(cartLines));
        AtomicReference<CustomPacketPayload> firstSent = new AtomicReference<>();
        Field senderField = ClientNetworking.class.getDeclaredField("sender");
        senderField.setAccessible(true);
        Object previousSender = senderField.get(null);
        senderField.set(null, (ClientNetworking.Sender) firstSent::set);
        try {
            invoke(first, "submitCart()");
        } finally {
            senderField.set(null, previousSender);
        }
        long originalNonce = ((RequestBatchOrderPacket) firstSent.get()).nonce();

        RequesterScreen reopened = screen(2);
        reopened.getMenu().setPipePos(pos);
        setField(reopened, "cart", new ArrayList<>(cartLines));
        AtomicReference<CustomPacketPayload> reopenedSent = new AtomicReference<>();
        senderField.set(null, (ClientNetworking.Sender) reopenedSent::set);
        try {
            invoke(reopened, "submitCart()");
        } finally {
            senderField.set(null, previousSender);
        }

        RequestBatchOrderPacket replayed = (RequestBatchOrderPacket) reopenedSent.get();
        assertThat(replayed.nonce()).isEqualTo(originalNonce);
        assertThat(replayed.containerId()).isEqualTo(2);
        RequesterPendingOrders.clearForTests();
    }

    @Test
    @DisplayName("pending intent memory is bounded per pipe and globally")
    void pendingIntentMemoryIsBounded() {
        RequesterPendingOrders.clearForTests();
        try {
            BlockPos pos = new BlockPos(933, 1, 0);
            for (int i = 0; i < 20; i++) {
                RequesterPendingOrders.remember(pos, false, i + 1,
                        RequesterPendingOrders.singleIntent(new ItemStack(Items.DIAMOND), i + 1));
            }
            assertThat(RequesterPendingOrders.sizeForTests()).isEqualTo(8);
            for (int i = 0; i < 100; i++) {
                RequesterPendingOrders.remember(new BlockPos(1_000 + i, 1, 0), false, 10_000 + i,
                        RequesterPendingOrders.singleIntent(new ItemStack(Items.EMERALD), 1));
            }
            assertThat(RequesterPendingOrders.sizeForTests()).isLessThanOrEqualTo(64);
        } finally {
            RequesterPendingOrders.clearForTests();
        }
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

    @Test
    @DisplayName("closing and reopening restores browse selection quantity and cart")
    void closeAndReopenRestoresBrowseState() throws Exception {
        Field statesField = RequesterScreen.class.getDeclaredField("BROWSE_STATES");
        statesField.setAccessible(true);
        java.util.Map<?, ?> states = (java.util.Map<?, ?>) statesField.get(null);
        states.clear();
        try {
            RequesterScreen first = screen(91);
            selectDiamond(first);
            setField(first, "amountBox", amountBox("10"));
            setField(first, "filter", com.logistics.pipe.requester.RequesterItemBrowser.Filter.STOCK);
            setField(first, "sort", com.logistics.pipe.requester.RequesterItemBrowser.SortMode.RECENT);
            setField(first, "ascending", false);
            setField(first, "scrollRow", 3);
            setField(first, "popupOpen", true);
            setField(first, "cart", List.of(new RequesterClientData.CartLine(new ItemStack(Items.DIAMOND), 5)));

            invoke(first, "rememberBrowseState()");
            RequesterScreen second = screen(92);
            second.handleInventorySync(new SyncRequesterInventoryPacket(
                    second.getMenu().containerId, BlockPos.ZERO, 1, 0, 1, true,
                    List.of(new SyncRequesterInventoryPacket.Entry(new ItemStack(Items.DIAMOND), 7, false)), List.of()));

            assertThat(getField(second, "selected")).isEqualTo(RequesterItemIdentity.of(new ItemStack(Items.DIAMOND)));
            assertThat((ItemStack) getField(second, "selectedStack")).matches(stack -> stack.is(Items.DIAMOND));
            assertThat(getField(second, "initialAmount")).isEqualTo("10");
            assertThat(getField(second, "filter")).isEqualTo(com.logistics.pipe.requester.RequesterItemBrowser.Filter.STOCK);
            assertThat(getField(second, "sort")).isEqualTo(com.logistics.pipe.requester.RequesterItemBrowser.SortMode.RECENT);
            assertThat(getBoolean(second, "ascending")).isFalse();
            assertThat(getField(second, "scrollRow")).isEqualTo(3);
            assertThat(getBoolean(second, "popupOpen")).isTrue();
            @SuppressWarnings("unchecked")
            List<RequesterClientData.CartLine> cart = (List<RequesterClientData.CartLine>) getField(second, "cart");
            assertThat(cart).hasSize(1);
            assertThat(cart.get(0).amount()).isEqualTo(5);
            assertThat(cart.get(0).item().is(Items.DIAMOND)).isTrue();
        } finally {
            states.clear();
        }
    }

    @Test
    @DisplayName("browse state is scoped by pipe position and cleared on logout")
    void browseStateDoesNotLeakAcrossRequestersOrWorldSessions() throws Exception {
        Field statesField = RequesterScreen.class.getDeclaredField("BROWSE_STATES");
        statesField.setAccessible(true);
        java.util.Map<?, ?> states = (java.util.Map<?, ?>) statesField.get(null);
        states.clear();
        try {
            RequesterScreen first = screen(93);
            selectDiamond(first);
            setField(first, "amountBox", amountBox("10"));
            invoke(first, "rememberBrowseState()");

            RequesterScreen differentPipe = screen(94);
            differentPipe.handleInventorySync(new SyncRequesterInventoryPacket(
                    differentPipe.getMenu().containerId, new BlockPos(8, -60, 8), 1, 0, 1, true,
                    List.of(new SyncRequesterInventoryPacket.Entry(new ItemStack(Items.DIAMOND), 7, false)), List.of()));
            assertThat(getField(differentPipe, "selected")).isNull();
            assertThat(getField(differentPipe, "initialAmount")).isEqualTo("1");

            RequesterScreen clearBeforeLogout = screen(95);
            selectDiamond(clearBeforeLogout);
            setField(clearBeforeLogout, "amountBox", amountBox("10"));
            invoke(clearBeforeLogout, "rememberBrowseState()");
            RequesterScreen.clearBrowseStates();
            RequesterScreen afterLogout = screen(96);
            afterLogout.handleInventorySync(new SyncRequesterInventoryPacket(
                    afterLogout.getMenu().containerId, BlockPos.ZERO, 1, 0, 1, true,
                    List.of(new SyncRequesterInventoryPacket.Entry(new ItemStack(Items.DIAMOND), 7, false)), List.of()));
            assertThat(getField(afterLogout, "selected")).isNull();
            assertThat(getField(afterLogout, "initialAmount")).isEqualTo("1");
        } finally {
            states.clear();
        }
    }

    @Test
    @DisplayName("JEI item acceptance selects stocked items without ordering them")
    void jeiAcceptedStockedItemSelectsWithoutOrdering() throws Exception {
        RequesterScreen screen = screen(1);
        selectDiamond(screen);
        setField(screen, "cols", 9);
        setField(screen, "rows", 6);
        Button button = button();
        setField(screen, "requestButton", button);
        setField(screen, "amountBox", amountBox("1"));

        screen.acceptJeiItem(new ItemStack(Items.DIAMOND));

        assertThat(getField(screen, "selected")).isEqualTo(RequesterItemIdentity.of(new ItemStack(Items.DIAMOND)));
        assertThat(getBoolean(screen, "selectedUnavailable")).isFalse();
        assertThat(getBoolean(screen, "orderInFlight")).isFalse();
        assertThat(button.active).isTrue();
    }

    @Test
    @DisplayName("JEI item acceptance keeps unavailable items visible as unavailable and disables ordering")
    void jeiUnavailableItemIsSelectedButNotOrderable() throws Exception {
        RequesterScreen screen = screen(1);
        selectDiamond(screen);
        setField(screen, "cols", 9);
        setField(screen, "rows", 6);
        Button button = button();
        button.active = true;
        setField(screen, "requestButton", button);

        screen.acceptJeiItem(new ItemStack(Items.EMERALD));

        assertThat(getField(screen, "selected")).isEqualTo(RequesterItemIdentity.of(new ItemStack(Items.EMERALD)));
        assertThat(getBoolean(screen, "selectedUnavailable")).isTrue();
        assertThat((String) getField(screen, "status")).isNotEmpty();
        assertThat(button.active).isFalse();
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

    private static void invokeAdjust(Object target, int delta) throws Exception {
        Method method = RequesterScreen.class.getDeclaredMethod("adjust", int.class);
        method.setAccessible(true);
        method.invoke(target, delta);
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
