package com.logistics.pipe.screen;

import com.logistics.pipe.network.packet.RequesterOrderResultPacket;

import java.util.ArrayList;
import java.util.List;

/** Client-side interpretation of order result lines. */
final class RequesterOrderResults {
    private RequesterOrderResults() {}

    static boolean allAccepted(List<RequesterOrderResultPacket.LineResult> results) {
        return !results.isEmpty() && results.stream().allMatch(result -> "ACCEPTED".equals(result.status()));
    }

    /** Batch responses are emitted in request-line order, so pair lines by index before removing them. */
    static List<RequesterClientData.CartLine> removeAcceptedBatchLines(
            List<RequesterClientData.CartLine> cart,
            List<RequesterClientData.CartLine> sentLines,
            List<RequesterOrderResultPacket.LineResult> results) {
        List<RequesterClientData.CartLine> remaining = new ArrayList<>(cart);
        int count = Math.min(sentLines.size(), results.size());
        for (int i = 0; i < count; i++) {
            if (!"ACCEPTED".equals(results.get(i).status())) continue;
            RequesterClientData.CartLine sentLine = sentLines.get(i);
            for (int j = 0; j < remaining.size(); j++) {
                if (remaining.get(j) == sentLine) {
                    remaining.remove(j);
                    break;
                }
            }
        }
        return remaining;
    }
}
