package com.example.indexcopilot.agent;

import com.example.indexcopilot.lab.BenchmarkResult;

import java.time.Instant;
import java.util.List;

public record AnalysisView(
        String id,
        AnalysisStatus status,
        String sql,
        String table,
        Instant createdAt,
        Instant finishedAt,
        List<ToolResult> steps,
        List<CandidateResult> candidates,
        BenchmarkResult before,
        BenchmarkResult after,
        String winnerIndex,
        List<String> winnerColumns,
        String productionDdl,
        String rollbackDdl,
        String summary,
        String error,
        ApprovalView approval,
        int seededRows
) {
}
