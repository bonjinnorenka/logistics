package com.logistics.gametest;

import com.mojang.authlib.GameProfile;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.GameType;
import io.netty.channel.embedded.EmbeddedChannel;

/**
 * Server players for GameTest bodies that are never logged in or added to the level, so they need no
 * connection, fire no login events or payloads, and leave nothing behind in the shared test level.
 *
 * <p>Use these instead of {@code makeMockServerPlayerInLevel}, whose real login sends loader payloads
 * (JEI's sync, for one) over a connection that never negotiated them.
 */
public final class GameTestPlayers {
    private GameTestPlayers() {}

    /** A server player that reports {@code mode} as its game mode and holds that mode's abilities. */
    public static ServerPlayer mockServerPlayer(GameTestHelper context, GameType mode) {
        return new MockServerPlayer(context, mode, "test-mock-player");
    }

    /**
     * A player logged in over an embedded connection. Menu opening goes through the real server-player
     * container path, which an unconnected mock cannot exercise. Callers must {@link #disconnect} it in
     * a {@code finally}.
     */
    public static ServerPlayer connectedPlayer(GameTestHelper context, GameType mode) {
        return connectedPlayer(context, mode, UUID.randomUUID(), "test-connected-player");
    }

    /** A connected player with a stable identity, for state that must match across a server restart. */
    public static ServerPlayer connectedPlayer(GameTestHelper context, GameType mode, UUID uuid, String name) {
        CommonListenerCookie cookie =
                CommonListenerCookie.createInitial(new GameProfile(uuid, name), false);
        ServerPlayer player = new ServerPlayer(
                context.getLevel().getServer(), context.getLevel(), cookie.gameProfile(), cookie.clientInformation());
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        context.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        player.setGameMode(mode);
        return player;
    }

    /** Closes the player's menu and logs it out, so it cannot affect neighbouring tests. */
    public static void disconnect(ServerPlayer player) {
        player.closeContainer();
        player.level().getServer().getPlayerList().remove(player);
    }

    /**
     * The player {@link #mockServerPlayer} builds, open for subclasses that also capture what the player
     * is sent. The game mode is fixed for the player's lifetime.
     *
     * <p>Only the overrides differ per version. 26.x and 1.21.11 override {@code gameMode()}; 1.21.1, which
     * has no {@code gameMode()}, overrides {@code isCreative()} and {@code isSpectator()}. Where it exists,
     * {@code isClientAuthoritative()} returns false, as vanilla's own mock player does from 26.2.
     */
    public static class MockServerPlayer extends ServerPlayer {
        private final GameType mode;

        public MockServerPlayer(GameTestHelper context, GameType mode, String name) {
            super(
                    context.getLevel().getServer(),
                    context.getLevel(),
                    new GameProfile(UUID.randomUUID(), name),
                    ClientInformation.createDefault());
            this.mode = mode;
            mode.updatePlayerAbilities(getAbilities());
        }

        @Override
        public boolean isCreative() {
            return mode == GameType.CREATIVE;
        }

        @Override
        public boolean isSpectator() {
            return mode == GameType.SPECTATOR;
        }
    }
}
