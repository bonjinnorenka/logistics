package com.logistics.core.crash;

import com.logistics.test.MinecraftTestEnvironment;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("CrashReportNotifier")
class CrashReportNotifierTest extends MinecraftTestEnvironment {

    @Test
    @DisplayName("shows the status line only to operators who haven't silenced it")
    void gateLogic() {
        assertThat(CrashReportNotifier.shouldNotify(true, true)).isTrue();    // notices on + operator
        assertThat(CrashReportNotifier.shouldNotify(false, true)).isFalse();  // notices silenced
        assertThat(CrashReportNotifier.shouldNotify(true, false)).isFalse();  // not an operator
    }

    @Test
    @DisplayName("OFF state shows [OFF] that enables, with a More Info link")
    void inviteWhenOff() {
        Component invite = CrashReportNotifier.buildInvite(false);
        assertThat(keysOf(invite))
                .contains("message.logistics.crash_reporting.status")
                .contains("message.logistics.crash_reporting.off")
                .contains("message.logistics.crash_reporting.hide")
                .contains("message.logistics.crash_reporting.more_info");
        assertThat(commandOf(invite, "message.logistics.crash_reporting.off"))
                .isEqualTo("/logistics config reporting enabled true");
        assertThat(commandOf(invite, "message.logistics.crash_reporting.hide"))
                .isEqualTo("/logistics config reporting show_notification false");
        assertThat(infoLinkPresent(invite)).isTrue();
    }

    @Test
    @DisplayName("ON state shows [ON] that disables")
    void inviteWhenOn() {
        Component invite = CrashReportNotifier.buildInvite(true);
        assertThat(keysOf(invite)).contains("message.logistics.crash_reporting.on");
        assertThat(commandOf(invite, "message.logistics.crash_reporting.on"))
                .isEqualTo("/logistics config reporting enabled false");
    }

    /** Translation keys (or literal fallback text) of the invite's siblings, for assertions. */
    private static java.util.List<String> keysOf(Component invite) {
        java.util.List<String> keys = new java.util.ArrayList<>();
        for (Component part : invite.getSiblings()) {
            keys.add(part.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents translatable
                    ? translatable.getKey() : part.getString());
        }
        return keys;
    }

    /** Command bound to the run-command click on the sibling whose key or visible text equals {@code label}. */
    private static String commandOf(Component invite, String label) {
        for (Component part : invite.getSiblings()) {
            ClickEvent click = part.getStyle().getClickEvent();
            String text = part.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents translatable
                    ? translatable.getKey() : part.getString();
            if (text.equals(label) && click != null
                    && click.getAction() == ClickEvent.Action.RUN_COMMAND) {
                return click.getValue();
            }
        }
        return null;
    }

    private static boolean infoLinkPresent(Component invite) {
        for (Component part : invite.getSiblings()) {
            ClickEvent click = part.getStyle().getClickEvent();
            if (click != null && click.getAction() == ClickEvent.Action.OPEN_URL
                    && click.getValue().contains("CRASH_REPORTING.md")) {
                return true;
            }
        }
        return false;
    }
}
