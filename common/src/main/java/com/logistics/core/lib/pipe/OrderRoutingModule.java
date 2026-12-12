package com.logistics.core.lib.pipe;

/**
 * Routing module that defines the terminal inventory face for cargo explicitly ordered to its pipe.
 * Network-wide routers are deliberately not part of this interface: probing an order destination
 * must not create or query the network that is asking for the probe.
 */
public interface OrderRoutingModule extends RoutingModule {}
