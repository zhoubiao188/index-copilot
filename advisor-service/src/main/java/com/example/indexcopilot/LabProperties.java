package com.example.indexcopilot;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 影子库与基准测试参数。默认值面向本地演示，测试环境会覆盖为更小的数据集。
 */
@ConfigurationProperties(prefix = "lab")
public record LabProperties(
        int seedRows,
        int benchmarkWarmup,
        int benchmarkRuns,
        int benchmarkInnerIterations,
        int maxIndexColumns,
        double minImprovementPercent
) {
    public LabProperties {
        if (seedRows < 0) {
            seedRows = 0;
        }
        if (benchmarkWarmup < 0) {
            benchmarkWarmup = 5;
        }
        if (benchmarkRuns < 1) {
            benchmarkRuns = 20;
        }
        if (benchmarkInnerIterations < 1) {
            benchmarkInnerIterations = 10;
        }
        if (maxIndexColumns < 1) {
            maxIndexColumns = 4;
        }
        if (minImprovementPercent <= 0) {
            minImprovementPercent = 30;
        }
    }
}
