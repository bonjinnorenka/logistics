package com.logistics.neoforge.benchmark;

import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@Mod("logistics_renderbenchmark")
public final class LogisticsRenderBenchmarkMod {
    public LogisticsRenderBenchmarkMod() {
        if (RenderBenchmarkTraffic.active()) {
            NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) ->
                    RenderBenchmarkTraffic.onServerTick(event.getServer()));
        }
    }
}
