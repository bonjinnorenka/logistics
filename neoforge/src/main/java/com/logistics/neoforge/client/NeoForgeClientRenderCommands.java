package com.logistics.neoforge.client;

import com.logistics.core.config.ClientRenderSettings;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

/**
 * Local client rendering controls. These are client commands rather than server/domain config so
 * every multiplayer client can choose visual quality independently without changing simulation state.
 */
public final class NeoForgeClientRenderCommands {
    private NeoForgeClientRenderCommands() {}

    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("logistics_render")
                .executes(ctx -> show(ctx.getSource()))
                .then(Commands.literal("items")
                        .then(Commands.argument("value", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    boolean value = BoolArgumentType.getBool(ctx, "value");
                                    ClientRenderSettings.setRenderTransportItems(value);
                                    ctx.getSource().sendSystemMessage(Component.literal(
                                            "Logistics pipe item rendering: " + onOff(value)));
                                    return 1;
                                })))
                .then(Commands.literal("fluids")
                        .then(Commands.argument("value", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    boolean value = BoolArgumentType.getBool(ctx, "value");
                                    ClientRenderSettings.setRenderTransportFluids(value);
                                    ctx.getSource().sendSystemMessage(Component.literal(
                                            "Logistics pipe fluid rendering: " + onOff(value)));
                                    return 1;
                                })))
                .then(Commands.literal("body")
                        .then(Commands.argument("value", BoolArgumentType.bool())
                                .executes(ctx -> {
                                    boolean value = BoolArgumentType.getBool(ctx, "value");
                                    ClientRenderSettings.setRenderPipeBodies(value);
                                    ctx.getSource().sendSystemMessage(Component.literal(
                                            "Logistics pipe body rendering: " + onOff(value)));
                                    return 1;
                                })))
                .then(Commands.literal("distance")
                        .then(Commands.argument("blocks", IntegerArgumentType.integer(8, 256))
                                .executes(ctx -> {
                                    int value = IntegerArgumentType.getInteger(ctx, "blocks");
                                    ClientRenderSettings.setDynamicRenderDistance(value);
                                    ctx.getSource().sendSystemMessage(Component.literal(
                                            "Logistics pipe dynamic render distance: " + value + " blocks"));
                                    return 1;
                                }))));
    }

    private static int show(net.minecraft.commands.CommandSourceStack source) {
        source.sendSystemMessage(currentSettings());
        return 1;
    }

    private static Component currentSettings() {
        return Component.literal("Logistics pipe rendering — items: " + onOff(ClientRenderSettings.renderTransportItems())
                + ", fluids: " + onOff(ClientRenderSettings.renderTransportFluids())
                + ", bodies: " + onOff(ClientRenderSettings.pipeBodiesConfigured())
                + ", dynamic distance: " + ClientRenderSettings.dynamicRenderDistance() + " blocks");
    }

    private static String onOff(boolean value) {
        return value ? "on" : "off";
    }
}
