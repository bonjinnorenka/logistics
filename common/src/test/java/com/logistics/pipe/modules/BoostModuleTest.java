package com.logistics.pipe.modules;

import com.indemnity83.configory.Config;
import com.indemnity83.configory.ConfigRegistry;
import com.logistics.LogisticsConfigHost;
import com.logistics.LogisticsPipe;
import com.logistics.core.lib.pipe.PipeContext;
import com.logistics.pipe.PipeTypes;
import com.logistics.test.FakePipeAccess;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("BoostModule")
class BoostModuleTest {

    private BoostModule module;
    private FakePipeAccess access;
    private PipeContext ctx;

    @BeforeEach
    void setUp() {
        module = new BoostModule();
        access = new FakePipeAccess();
        ctx = new PipeContext(null, BlockPos.ZERO, null, access);
    }

    @Test
    @DisplayName("getMaxSpeed falls back to ordinary pipe speed when unpowered")
    void getMaxSpeedUnpoweredFallsBack() {
        access.setPowered(false);

        assertThat(module.getMaxSpeed(ctx)).isEqualTo(0f);
    }

    @Test
    @DisplayName("getMaxSpeed returns the powered gold speed when powered")
    void getMaxSpeedPowered() {
        access.setPowered(true);

        assertThat(module.getMaxSpeed(ctx))
                .isEqualTo(LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_GOLD_POWERED_SPEED));
    }

    @Test
    @DisplayName("switching redstone power switches the fixed speed immediately")
    void powerSwitchChangesSpeed() {
        access.setPowered(false);
        float unpowered = module.getMaxSpeed(ctx);

        access.setPowered(true);
        float powered = module.getMaxSpeed(ctx);

        assertThat(unpowered).isEqualTo(0f);
        assertThat(powered).isEqualTo(LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_GOLD_POWERED_SPEED));
    }


    @Test
    @DisplayName("gold pipe exposes ordinary speed unpowered and powered gold speed powered")
    void goldPipeFixedSpeeds() {
        access.setPowered(false);
        assertThat(PipeTypes.GOLD_TRANSPORT.getMaxSpeed(ctx))
                .isEqualTo(LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_MAX_SPEED));

        access.setPowered(true);
        assertThat(PipeTypes.GOLD_TRANSPORT.getMaxSpeed(ctx))
                .isEqualTo(LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_GOLD_POWERED_SPEED));
    }

    @Test
    @DisplayName("getMaxSpeed tracks gold_powered_speed changed after module construction")
    void getMaxSpeedTracksConfigReload() {
        access.setPowered(true);
        Config pipes = ConfigRegistry.config(LogisticsPipe.CONFIG.PIPE_GOLD_POWERED_SPEED.configId());
        float original = LogisticsConfigHost.get(LogisticsPipe.CONFIG.PIPE_GOLD_POWERED_SPEED);
        try {
            assertThat(pipes.trySet(LogisticsPipe.CONFIG.PIPE_GOLD_POWERED_SPEED, 0.8f)).isTrue();

            assertThat(module.getMaxSpeed(ctx)).isEqualTo(0.8f);
        } finally {
            pipes.set(LogisticsPipe.CONFIG.PIPE_GOLD_POWERED_SPEED, original);
        }
    }
}
