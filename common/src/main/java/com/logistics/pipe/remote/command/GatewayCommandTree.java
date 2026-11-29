package com.logistics.pipe.remote.command;

import com.logistics.pipe.remote.GatewayPairRegistry;
import com.logistics.pipe.remote.IItemStorageTarget;
import com.logistics.pipe.remote.GatewayPos;
import com.logistics.pipe.remote.GatewayRole;
import com.logistics.pipe.remote.entity.AbstractGatewayBlockEntity;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * {@code /logistics gateway ...} — the provisional way to pair gateways until the screen exists.
 *
 * <pre>
 *   /logistics gateway pair here &lt;id&gt;          pair the gateway you are looking at
 *   /logistics gateway pair &lt;dimension&gt; &lt;x&gt; &lt;y&gt; &lt;z&gt; &lt;id&gt;   pair one by coordinate
 *   /logistics gateway unlink                    unset the pair id of the one you look at
 *   /logistics gateway status                    list registered endpoints
 * </pre>
 *
 * <p>Purely a configuration convenience: it sets the same pair id a screen eventually will, and
 * reports the same duplicate rejection the registry enforces.
 */
public final class GatewayCommandTree {

    private GatewayCommandTree() {}

    public static LiteralArgumentBuilder<CommandSourceStack> build() {
        return Commands.literal("gateway")
                .then(Commands.literal("pair")
                        .then(Commands.literal("here")
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(GatewayCommandTree::pairHere)))
                        .then(Commands.argument("dimension", StringArgumentType.string())
                                .then(Commands.argument("x", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                        .then(Commands.argument("y", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                .then(Commands.argument("z", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                                                        .then(Commands.argument("id", StringArgumentType.word())
                                                                .executes(GatewayCommandTree::pairAt)))))))
                .then(Commands.literal("unlink")
                        .executes(GatewayCommandTree::unlink))
                .then(Commands.literal("status")
                        .executes(GatewayCommandTree::status));
    }

    // ==================== Sub-commands ====================

    private static int pairHere(CommandContext<CommandSourceStack> ctx) {
        AbstractGatewayBlockEntity gateway = lookedAtGateway(ctx);
        if (gateway == null) {
            ctx.getSource().sendFailure(Component.literal(
                    "Look at a gateway block within reach, or use /logistics gateway pair <dimension> <x> <y> <z> <id>"));
            return 0;
        }
        String id = StringArgumentType.getString(ctx, "id");
        return applyPair(ctx, gateway, id);
    }

    private static int pairAt(CommandContext<CommandSourceStack> ctx) {
        String dimension = StringArgumentType.getString(ctx, "dimension");
        int x = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "x");
        int y = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "y");
        int z = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "z");
        String id = StringArgumentType.getString(ctx, "id");

        GatewayPos where = GatewayPos.tryParse(dimension + "/" + new BlockPos(x, y, z).toShortString());
        if (where == null) {
            ctx.getSource().sendFailure(Component.literal("Could not parse " + dimension + "/" + x + "," + y + "," + z));
            return 0;
        }

        ServerLevel level = IItemStorageTarget.levelOn(ctx.getSource().getServer(), where);
        if (level == null) {
            ctx.getSource().sendFailure(Component.literal("No such dimension: " + dimension));
            return 0;
        }
        BlockEntity be = level.getBlockEntity(where.pos());
        if (!(be instanceof AbstractGatewayBlockEntity gateway)) {
            ctx.getSource().sendFailure(Component.literal("No gateway at " + where.serialize()));
            return 0;
        }
        return applyPair(ctx, gateway, id);
    }

    private static int applyPair(CommandContext<CommandSourceStack> ctx, AbstractGatewayBlockEntity gateway, String id) {
        String previous = gateway.getPairId();
        gateway.setPairId(id);

        GatewayPairRegistry registry = GatewayPairRegistry.get();
        GatewayRole role = gateway.role();
        boolean accepted = registry.isLinked(gateway.where(), role);

        if (!accepted) {
            // Say why rather than leaving the player to guess: the usual cause is the same role
            // already taken in this pair, which the registry refuses on purpose.
            CommandSourceStack source = ctx.getSource();
            if (registry.counterpartOf(gateway.where(), role) == null) {
                source.sendSuccess(() -> Component.literal(
                        "Pair '" + id + "' set on this " + role.getSerializedName()
                                + " gateway, but it is not linked yet. A pair needs one hub and one edge,"
                                + " in different dimensions, with the same id."), false);
                return 1;
            }
        }

        ctx.getSource().sendSuccess(() -> Component.literal(
                "Paired " + role.getSerializedName() + " gateway " + gateway.where().serialize()
                        + " as '" + id + "'" + (previous.isEmpty() ? "" : " (was '" + previous + "')")), true);
        return 1;
    }

    private static int unlink(CommandContext<CommandSourceStack> ctx) {
        AbstractGatewayBlockEntity gateway = lookedAtGateway(ctx);
        if (gateway == null) {
            ctx.getSource().sendFailure(Component.literal("Look at a gateway block within reach."));
            return 0;
        }
        gateway.setPairId("");
        ctx.getSource().sendSuccess(() -> Component.literal(
                "Unpaired gateway " + gateway.where().serialize()), true);
        return 1;
    }

    private static int status(CommandContext<CommandSourceStack> ctx) {
        // The registry is the source of truth for what is registered; enumerate its pairs rather than
        // walking loaded chunks, which would report unloaded gateways as absent.
        List<String> lines = new ArrayList<>();
        for (String pairId : GatewayPairRegistry.get().pairIds()) {
            List<GatewayPairRegistry.Endpoint> pair = GatewayPairRegistry.get().endpointsOf(pairId);
            StringBuilder line = new StringBuilder("  ").append(pairId).append(": ");
            boolean first = true;
            for (GatewayPairRegistry.Endpoint endpoint : pair) {
                if (!first) line.append(" <-> ");
                line.append(endpoint.role().getSerializedName()).append(' ').append(endpoint.where().serialize());
                first = false;
            }
            if (pair.size() < 2) line.append("  (incomplete)");
            lines.add(line.toString());
        }

        if (lines.isEmpty()) {
            ctx.getSource().sendSuccess(() -> Component.literal("No gateways registered."), false);
        } else {
            ctx.getSource().sendSuccess(() -> Component.literal("Gateways:\n" + String.join("\n", lines)), false);
        }
        return lines.size();
    }

    // ==================== Helpers ====================

    private static AbstractGatewayBlockEntity lookedAtGateway(CommandContext<CommandSourceStack> ctx) {
        var source = ctx.getSource();
        var player = source.getPlayer();
        if (player != null) {
            HitResult hit = player.pick(8.0, 0.0f, false);
            if (hit instanceof BlockHitResult blockHit
                    && player.level().getBlockEntity(blockHit.getBlockPos()) instanceof AbstractGatewayBlockEntity gateway) {
                return gateway;
            }
        }
        // Console or non-player source: fall back to the block at the source position.
        BlockPos pos = BlockPos.containing(source.getPosition());
        if (source.getLevel().getBlockEntity(pos) instanceof AbstractGatewayBlockEntity gateway) {
            return gateway;
        }
        return null;
    }
}
