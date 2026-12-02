package com.example.indexcopilot.planner;

import java.util.List;

public record ProposalResult(
        List<IndexCandidate> candidates,
        String source,
        String narrative,
        String error
) {
    public ProposalResult {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        source = source == null ? "unknown" : source;
        narrative = narrative == null ? "" : narrative;
    }
}
