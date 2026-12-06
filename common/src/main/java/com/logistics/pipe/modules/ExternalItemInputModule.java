package com.logistics.pipe.modules;

import com.logistics.core.lib.block.capability.PipeConnection;
import com.logistics.core.lib.pipe.Module;
import com.logistics.core.lib.pipe.PipeContext;
import net.minecraft.core.Direction;

/**
 * Allows the pipe carrying this module to receive items pushed in by adjacent non-pipe
 * item handlers. Insertion is still limited to directions where the pipe has a connection.
 */
public class ExternalItemInputModule implements Module {
    @Override
    public boolean canAcceptFromNonPipe(PipeContext ctx, Direction from) {
        return ctx.getConnectionType(from) != PipeConnection.Type.NONE;
    }
}
