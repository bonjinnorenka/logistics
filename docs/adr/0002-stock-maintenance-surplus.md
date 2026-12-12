# Stock-maintenance replenishment may move only maintenance surplus

Suppliers that keep one inventory stocked can otherwise form a cycle when several such inventories also sit behind Providers: warehouse A orders its shortfall from warehouse B, B then orders its own shortfall back, and stock oscillates or circulates without any consumer. The network therefore treats stock-maintenance replenishment differently from player requests and machine supply.

## Decision

Orders carry a purpose (`REQUEST`, `INGREDIENT`, or `SUPPLIER`) and Supplier orders carry their destination inventory. A Supplier order is stock-maintenance only when that destination is an inventory covered by a Provider on the same network and the ordered item has a Supplier maintenance target there.

Stock maintenance must not create or enlarge another maintenance deficit. For each physical inventory and item, only this surplus can leave through another maintenance order:

```text
min(provider-extractable stock, max(0, total physical stock - maintenance target))
```

Mode-protected stock is still physically present and therefore counts toward the target, but it cannot itself leave through that Provider. Reservations and Provider dispatch-queue commitments are deducted once when calculating what remains allocatable; items already inbound are not physical stock and never count as surplus. A maintenance order can never use its destination inventory as a source. Player requests, machine/consumer supply, and production ingredient orders keep their normal semantics and may draw through a maintenance floor.

For maintenance replenishment the network tries sources in this order: ordinary unmanaged Provider stock, maintenance surplus, then Crafting/Process production. Equal-rank sources retain priority and distance ordering. When one Provider can reach both kinds of stock, extraction tries unmanaged inventories first. Multiple Suppliers targeting the same inventory and item raise the floor to the maximum configured target rather than summing targets. Ownership is per installed active Supplier module instance, so co-installed modules on one chassis pipe replace only their own targets while still sharing that maximum-floor rule. Passive Suppliers intercept existing traffic but never place replenishment orders, so they do not own a maintenance floor. Numeric Supplier modes protect their configured target; INFINITE has no finite surplus and therefore contributes no stock to maintenance replenishment. Production is still allowed as a fallback so raw-material and recursive crafting chains are not blocked by the floor rules. A PARTIAL maintenance order may ship currently available surplus even when production cannot complete the remainder; missing production inputs must not cancel that order before the available surplus ships.

The limit is enforced at order admission/allocation and checked again immediately before physical extraction, so manual withdrawal or external inventory mutation after reservation cannot turn floor stock into maintenance supply.


## Destination capacity and failed delivery

Stock-maintenance demand is separate from deliverability. A replacement order created after a failed delivery retains the original purpose and destination, but the planner probes the destination inventory immediately before dispatch. Already dispatched or provider-queue-committed cargo for the same destination is deducted before more stock is allocated, regardless of item, because inventory slots are shared. When no room exists the maintenance order remains queued without re-shipping returned surplus; when room reappears the same demand can dispatch without a manual reset.

This capacity rule applies only to stock-maintenance replenishment. Player requests, machine supply, and ingredient orders keep the existing committed-order and delivery-failure semantics. A destination can still change after dispatch or while cargo is traveling; in that race the bounded failed amount may return once, but static external state must not cause an unbounded ship/return cycle.

## Inventory identity and compatibility limits

Maintenance ownership and per-inventory provenance are keyed by the inventory's world `BlockPos`. This handles separate pipes attached to the same single-block inventory. When several Provider scan entries contain the same inventory position, maintenance planning gives that contribution to the deterministically lowest Provider position instead of counting the physical surplus once per pipe. It cannot prove that two positions are the same logical external inventory, because common storage lookups do not expose a stable cross-mod logical inventory identity. Multi-block or external storages visible through several positions may therefore be represented as several positions. The same limitation applies to sided machines whose input and output inventories share one block position: without a stable logical inventory identity, a Provider-backed position is conservatively treated as one inventory. Surplus calculation remains conservative where exact provenance cannot be established, but exact logical identity across such storages is outside the current abstraction.

Orders saved before purpose metadata existed cannot be reclassified reliably and restore as ordinary requests. New in-flight Supplier orders persist their purpose and destination across restart.

## Considered options

- **Priority changes, cooldowns, or retry limits.** Rejected: they slow a cycle but do not prove that maintenance replenishment cannot create another shortage.
- **Never moving stock from any maintained inventory.** Rejected: it prevents useful redistribution of genuine surplus and can force unnecessary crafting.
- **Per-network or per-item cycle detection only.** Rejected: topology cycles are dynamic and legitimate machine supply can look similar; the item-level floor invariant is narrower and more predictable.

## Consequences

- Cyclic replenishment is prevented structurally rather than by timing.
- Genuine surplus redistribution remains available, including through one Provider aggregating several inventories.
- Managed floor stock is less available to other maintenance orders than to normal consumers; this asymmetry is intentional because maintenance orders are speculative replenishment rather than consumption.
- Exact accounting depends on Providers being able to scan the inventories they aggregate. Storages that hide or misreport their contents retain their pre-existing Provider limitations.
