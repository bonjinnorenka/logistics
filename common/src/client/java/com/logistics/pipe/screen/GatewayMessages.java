package com.logistics.pipe.screen;

import com.logistics.pipe.network.packet.SyncGatewayScreenPacket;
import net.minecraft.network.chat.Component;

/**
 * Turns the server's message key into something the player can read.
 *
 * <p>The server never sends a sentence: it does not know which language the viewer reads. A value of
 * {@code -1} means the message has no number, so the same key is resolved without an argument.
 */
final class GatewayMessages {

    private GatewayMessages() {}

    static Component resolve(SyncGatewayScreenPacket.Status status) {
        String key = status.messageKey();
        if (key == null || key.isEmpty()) return Component.empty();
        return status.messageValue() >= 0
                ? Component.translatable(key, status.messageValue())
                : Component.translatable(key);
    }
}
