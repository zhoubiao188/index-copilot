package com.example.indexcopilot.agent;

import com.example.indexcopilot.lab.BenchmarkResult;

import java.util.List;

public record CandidateResult(
        List<String> columns,
        String indexName,
        String reason,
        String source,
        String status,
        String detail,
        BenchmarkResult benchmark,
        String planAfter,
        boolean usedIndex,
        double improvementPercent
) {
    public CandidateResult {
        columns = columns == null ? List.of() : List.copyOf(columns);
    }
}
