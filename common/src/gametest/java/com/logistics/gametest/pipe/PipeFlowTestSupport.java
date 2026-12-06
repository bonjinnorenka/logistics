package com.logistics.gametest.pipe;

import com.logistics.pipe.block.PipeBlock;
import com.logistics.pipe.block.entity.PipeBlockEntity;
import com.logistics.pipe.modules.SinkModule;
import net.minecraft.core.Direction;

/** Test-only helpers for pipe GameTests. */
public final class PipeFlowTestSupport {
    private PipeFlowTestSupport() {}

    /** Force a sink face so tests do not depend on automatic inventory-face selection order. */
    public static void forceSinkDirection(PipeBlockEntity pipe, Direction direction) {
        try {
            PipeBlock pipeBlock = (PipeBlock) pipe.getBlockState().getBlock();
            SinkModule sink = pipeBlock.getPipe().getModule(SinkModule.class, pipe);
            java.lang.reflect.Method method = SinkModule.class.getDeclaredMethod(
                    "setSinkDirection", com.logistics.core.lib.pipe.PipeContext.class, Direction.class);
            method.setAccessible(true);
            method.invoke(sink, pipe.createContext(), direction);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not force test sink direction", e);
        }
    }
}
