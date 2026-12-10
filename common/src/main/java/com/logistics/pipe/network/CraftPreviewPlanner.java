package com.logistics.pipe.network;

import com.logistics.core.lib.network.CrafterSnapshot;
import com.logistics.core.lib.network.PlanningView;
import com.logistics.core.lib.network.RecipeIngredient;
import com.logistics.core.lib.storage.IItemKey;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Side-effect-free recursive craft preview over the same supply/crafter view used by ordering. */
public final class CraftPreviewPlanner {
    private static final int MAX_DEPTH = 32;
    private static final int MAX_NODES = 256;

    public record Line(
            IItemKey item,
            long required,
            long stockUsed,
            long craftAmount,
            long missing,
            int depth,
            boolean craftable) {}

    public record Result(
            IItemKey target,
            long requested,
            long targetStock,
            long craftNeeded,
            boolean canFulfill,
            boolean cycleDetected,
            boolean truncated,
            boolean capacityLimited,
            boolean uncertain,
            List<Line> lines) {
        public List<Line> missingLines() {
            List<Line> result = new ArrayList<>();
            for (Line line : lines) if (line.missing() > 0) result.add(line);
            return result;
        }
    }

    private static final class MutableLine {
        long required;
        long stockUsed;
        long craftAmount;
        long missing;
        int minDepth = Integer.MAX_VALUE;
        boolean craftable;
    }

    public Result preview(IItemKey target, long amount, PlanningView view) {
        return preview(target, amount, view, Map.of());
    }

    /** Preview with stock already claimed by earlier queued orders. */
    public Result preview(IItemKey target, long amount, PlanningView view, Map<IItemKey, Long> initialClaims) {
        if (amount <= 0) {
            return new Result(target, amount, 0, 0, false, false, false, false, false, List.of());
        }
        Map<IItemKey, Long> claimed = new HashMap<>(initialClaims);
        Map<IItemKey, MutableLine> lines = new LinkedHashMap<>();
        Set<IItemKey> path = new HashSet<>();
        boolean[] flags = new boolean[4]; // cycle, truncated, capacity, nodes-ok unused
        long stock = realStock(target, view);
        boolean ok = resolve(target, amount, view, claimed, path, lines, 0, flags, new int[] {0});
        List<Line> out = new ArrayList<>();
        for (Map.Entry<IItemKey, MutableLine> entry : lines.entrySet()) {
            MutableLine l = entry.getValue();
            out.add(new Line(entry.getKey(), l.required, l.stockUsed, l.craftAmount, l.missing,
                    l.minDepth == Integer.MAX_VALUE ? 0 : l.minDepth, l.craftable));
        }
        boolean uncertain = flags[0] || flags[1] || flags[3];
        long effectiveTargetStock = Math.max(0L, stock - initialClaims.getOrDefault(target, 0L));
        return new Result(target, amount, effectiveTargetStock, Math.max(0, amount - effectiveTargetStock), ok,
                flags[0], flags[1], flags[2], uncertain, List.copyOf(out));
    }

    private boolean resolve(
            IItemKey item,
            long needed,
            PlanningView view,
            Map<IItemKey, Long> claimed,
            Set<IItemKey> path,
            Map<IItemKey, MutableLine> lines,
            int depth,
            boolean[] flags,
            int[] nodes) {
        MutableLine line = lines.computeIfAbsent(item, k -> new MutableLine());
        line.required += needed;
        line.minDepth = Math.min(line.minDepth, depth);
        if (++nodes[0] > MAX_NODES || depth > MAX_DEPTH) {
            flags[1] = true;
            line.missing += needed;
            return false;
        }
        if (!path.add(item)) {
            flags[0] = true;
            line.missing += needed;
            return false;
        }
        try {
            List<PlanningView.SupplyPoint> supply = view.getSupply(item);
            long realStock = 0;
            CrafterSnapshot crafter = null;
            int crafterCount = 0;
            for (PlanningView.SupplyPoint sp : supply) {
                if (sp.available() > 0) realStock += sp.available();
                if (sp.available() == 0) {
                    CrafterSnapshot snapshot = view.getCrafterSnapshot(sp.provider());
                    if (snapshot != null && snapshot.output().equals(item)) {
                        if (crafter == null) crafter = snapshot;
                        crafterCount++;
                    } else {
                        flags[3] = true; // dynamic provider outside the preview model (Process/Remote/etc.)
                    }
                }
            }
            if (crafterCount > 1) flags[3] = true; // alternate crafter routing is not modelled exactly
            long alreadyClaimed = claimed.getOrDefault(item, 0L);
            long effective = Math.max(0L, realStock - alreadyClaimed);
            long use = Math.min(effective, needed);
            if (use > 0) {
                claimed.merge(item, use, Long::sum);
                line.stockUsed += use;
            }
            long remaining = needed - use;
            if (remaining <= 0) return true;
            if (crafter == null) {
                line.missing += remaining;
                return false;
            }
            line.craftable = true;
            line.craftAmount += remaining;
            long batches = (remaining + crafter.outputCount() - 1L) / crafter.outputCount();
            boolean ok = true;
            if (batches > crafter.availableBatchCapacity()) {
                // Informational only: a small input buffer throttles each dispatch cycle, but does
                // not reduce the amount that can eventually be produced across repeated cycles.
                flags[2] = true;
            }
            for (RecipeIngredient ingredient : crafter.ingredients()) {
                long ingredientAmount = ingredient.amountPerBatch() * batches;
                if (!resolve(ingredient.item(), ingredientAmount, view, claimed, path, lines, depth + 1, flags, nodes)) {
                    ok = false;
                }
            }
            return ok;
        } finally {
            path.remove(item);
        }
    }

    private long realStock(IItemKey item, PlanningView view) {
        long total = 0;
        for (PlanningView.SupplyPoint sp : view.getSupply(item)) {
            if (sp.available() > 0) total += sp.available();
        }
        return total;
    }
}
