package com.example.indexcopilot.lab;

public record BenchmarkResult(
        double p50Ms,
        double p95Ms,
        double avgMs,
        double minMs,
        double maxMs,
        int runs,
        int rows
) {
    public double improvementPercent(BenchmarkResult before) {
        if (before == null || before.p95Ms <= 0) {
            return 0;
        }
        return (before.p95Ms - p95Ms) / before.p95Ms * 100.0;
    }
}
