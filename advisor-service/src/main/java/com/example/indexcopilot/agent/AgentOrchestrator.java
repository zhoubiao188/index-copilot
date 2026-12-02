package com.example.indexcopilot.agent;

import com.example.indexcopilot.LabProperties;
import com.example.indexcopilot.guard.QueryShape;
import com.example.indexcopilot.guard.SqlGuard;
import com.example.indexcopilot.guard.SqlGuardException;
import com.example.indexcopilot.lab.BenchmarkResult;
import com.example.indexcopilot.lab.ShadowLab;
import com.example.indexcopilot.planner.IndexCandidate;
import com.example.indexcopilot.planner.IndexValidator;
import com.example.indexcopilot.planner.ProposalResult;
import com.example.indexcopilot.planner.ProposalService;
import com.example.indexcopilot.schema.SchemaRegistry;
import com.example.indexcopilot.schema.TableSchema;
import com.example.indexcopilot.store.AnalysisStore;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class AgentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(AgentOrchestrator.class);

    private final SqlGuard sqlGuard;
    private final SchemaRegistry schemaRegistry;
    private final ShadowLab shadowLab;
    private final ProposalService proposalService;
    private final IndexValidator indexValidator;
    private final AnalysisStore store;
    private final LabProperties properties;
    private final ExecutorService executor;
    private final Semaphore labPermit = new Semaphore(1);

    public AgentOrchestrator(SqlGuard sqlGuard,
                             SchemaRegistry schemaRegistry,
                             ShadowLab shadowLab,
                             ProposalService proposalService,
                             IndexValidator indexValidator,
                             AnalysisStore store,
                             LabProperties properties) {
        this.sqlGuard = sqlGuard;
        this.schemaRegistry = schemaRegistry;
        this.shadowLab = shadowLab;
        this.proposalService = proposalService;
        this.indexValidator = indexValidator;
        this.store = store;
        this.properties = properties;
        this.executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread thread = new Thread(runnable, "index-advisor-worker");
            thread.setDaemon(true);
            return thread;
        });
    }

    public String start(String sql) {
        AgentAnalysis analysis = store.create(sql);
        executor.submit(() -> execute(analysis));
        return analysis.id();
    }

    /**
     * 同步执行，供集成测试和命令行演示使用。
     */
    public AnalysisView runNow(String sql) {
        AgentAnalysis analysis = store.create(sql);
        execute(analysis);
        return analysis.view(safeSeededRows());
    }

    private void execute(AgentAnalysis analysis) {
        AtomicInteger sequence = new AtomicInteger();
        try {
            doExecute(analysis, sequence);
        } catch (Exception e) {
            log.error("analysis failed: {}", analysis.id(), e);
            record(analysis, sequence, "agent.failed", "FAILED",
                    "分析失败: " + e.getMessage(), System.nanoTime(), Map.of());
            analysis.finish(AnalysisStatus.FAILED,
                    "分析失败，未产生可执行建议。", e.getMessage());
        } finally {
            if (!analysis.finished()) {
                analysis.finish(AnalysisStatus.FAILED, "分析未正常结束", "unknown");
            }
            store.publishDone(analysis.id(), analysis.view(safeSeededRows()));
        }
    }

    private void doExecute(AgentAnalysis analysis, AtomicInteger sequence) throws InterruptedException {
        analysis.status(AnalysisStatus.RUNNING);
        TableSchema schema = schemaRegistry.orders();

        long guardStart = System.nanoTime();
        QueryShape shape;
        try {
            shape = sqlGuard.validate(analysis.sql(), schema);
        } catch (SqlGuardException e) {
            record(analysis, sequence, "sql.guard", "BLOCKED",
                    "SQL 未通过安全守卫，没有执行任何数据库操作", guardStart,
                    Map.of("reason", e.getMessage()));
            analysis.finish(AnalysisStatus.BLOCKED,
                    "SQL 未通过安全守卫。本工具只接受单表 SELECT，不碰写操作。",
                    e.getMessage());
            return;
        }
        Map<String, Object> shapeData = new LinkedHashMap<>();
        shapeData.put("table", shape.table());
        shapeData.put("equalityColumns", shape.equalityColumns());
        shapeData.put("rangeColumns", shape.rangeColumns());
        shapeData.put("orderBy", shape.orderByColumn() == null ? "" : shape.orderByColumn());
        shapeData.put("orderByDesc", shape.orderByDesc());
        record(analysis, sequence, "sql.guard", "OK",
                "单表 SELECT 校验通过，只读、无注释、无多语句", guardStart, shapeData);

        long schemaStart = System.nanoTime();
        record(analysis, sequence, "schema.inspect", "OK",
                "读取真实表结构：" + schema.columns().size() + " 列，"
                        + schema.indexes().size() + " 个现有索引",
                schemaStart,
                Map.of(
                        "columns", schema.columnNames(),
                        "indexes", schema.indexes(),
                        "seededRows", safeSeededRows()
                ));

        labPermit.acquire();
        try {
            List<String> planBefore = shadowLab.explain(shape.sql());
            long explainStart = System.nanoTime();
            record(analysis, sequence, "explain.before", "OK",
                    "修改前执行计划：" + planLabel(planBefore), explainStart,
                    Map.of("plan", String.join("\n", planBefore),
                            "usesIndex", planUsesAnyIndex(planBefore)));

            long benchStart = System.nanoTime();
            BenchmarkResult before = shadowLab.benchmark(
                    shape.sql(), properties.benchmarkWarmup(), properties.benchmarkRuns());
            analysis.before(before);
            record(analysis, sequence, "benchmark.before", "OK",
                    "修改前基线：p50 " + before.p50Ms() + " ms，p95 " + before.p95Ms()
                            + " ms，返回 " + before.rows() + " 行",
                    benchStart, benchmarkData(before));

            if (before.rows() == 0) {
                analysis.finish(AnalysisStatus.NO_IMPROVEMENT,
                        "影子库中该查询返回 0 行，基准数据不足，无法给出可靠建议。", null);
                return;
            }

            long proposeStart = System.nanoTime();
            ProposalResult proposal = proposalService.propose(shape, schema, before);
            Map<String, Object> proposalData = new LinkedHashMap<>();
            proposalData.put("source", proposal.source());
            proposalData.put("narrative", proposal.narrative());
            proposalData.put("candidates", proposal.candidates().stream()
                    .map(c -> Map.of("columns", c.columns(), "reason", c.reason()))
                    .toList());
            if (proposal.error() != null) {
                proposalData.put("fallbackError", proposal.error());
            }
            record(analysis, sequence, "llm.propose",
                    proposal.error() == null ? "OK" : "DEGRADED",
                    "提名来源 " + proposal.source() + "，共 " + proposal.candidates().size() + " 个候选",
                    proposeStart, proposalData);

            if (proposal.candidates().isEmpty()) {
                analysis.finish(AnalysisStatus.NO_IMPROVEMENT,
                        "没有生成候选索引。请检查 WHERE/ORDER BY 是否包含可索引的列。", null);
                return;
            }

            CandidateResult winner = null;
            int tested = 0;
            for (IndexCandidate candidate : proposal.candidates()) {
                tested++;
                CandidateResult result = testCandidate(analysis, sequence, schema, shape, candidate, before);
                analysis.addCandidate(result);
                if (winner == null && "ACCEPTED".equals(result.status())) {
                    winner = result;
                    break;
                }
            }

            if (winner != null) {
                for (int i = tested; i < proposal.candidates().size(); i++) {
                    IndexCandidate skipped = proposal.candidates().get(i);
                    CandidateResult skippedResult = new CandidateResult(
                            skipped.columns(), skipped.indexName(shape.table()), skipped.reason(),
                            skipped.source(), "SKIPPED",
                            "已找到通过验证的候选，未继续执行", null, null, false, 0);
                    analysis.addCandidate(skippedResult);
                }
                analysis.winner(winner.indexName(), winner.columns());
                analysis.after(winner.benchmark());
                IndexCandidate winnerCandidate = new IndexCandidate(
                        winner.columns(), winner.reason(), winner.source());
                analysis.productionDdl(shadowLab.productionDdl(winnerCandidate));
                analysis.rollbackDdl(shadowLab.rollbackDdl(winnerCandidate));

                String summary = "影子库验证通过：" + winner.indexName()
                        + " 将 p95 从 " + before.p95Ms() + " ms 降到 "
                        + winner.benchmark().p95Ms() + " ms（"
                        + round(winner.improvementPercent()) + "%）。"
                        + "索引已在影子库删除，生产 DDL 等待人工审批。";
                analysis.finish(AnalysisStatus.AWAITING_APPROVAL, summary, null);
                record(analysis, sequence, "approval.wait", "PENDING",
                        "已停在审批门：生产环境不会自动执行 DDL", System.nanoTime(),
                        Map.of("productionDdl", analysis.productionDdl(),
                                "rollbackDdl", analysis.rollbackDdl()));
            } else {
                analysis.finish(AnalysisStatus.NO_IMPROVEMENT,
                        "所有候选都没有同时满足「查询计划使用索引」和「p95 提升 ≥ "
                                + properties.minImprovementPercent() + "%」。建议先不改索引。", null);
            }
        } finally {
            labPermit.release();
        }
    }

    private CandidateResult testCandidate(AgentAnalysis analysis, AtomicInteger sequence,
                                          TableSchema schema, QueryShape shape,
                                          IndexCandidate candidate, BenchmarkResult before) {
        long validateStart = System.nanoTime();
        String invalid = indexValidator.validate(candidate, schema, properties.maxIndexColumns());
        if (invalid != null) {
            record(analysis, sequence, "index.validate", "REJECTED", invalid, validateStart,
                    Map.of("columns", candidate.columns()));
            return new CandidateResult(candidate.columns(), candidate.indexName(shape.table()),
                    candidate.reason(), candidate.source(), "REJECTED", invalid,
                    null, null, false, 0);
        }
        record(analysis, sequence, "index.validate", "OK",
                "列白名单、列数与现有索引前缀检查通过", validateStart,
                Map.of("columns", candidate.columns()));

        String indexName = candidate.indexName(shape.table());
        boolean applied = false;
        try {
            long applyStart = System.nanoTime();
            shadowLab.applyIndex(candidate);
            applied = true;
            record(analysis, sequence, "index.apply_shadow", "OK",
                    "只在影子库创建索引 " + indexName, applyStart,
                    Map.of("indexName", indexName,
                            "ddl", "CREATE INDEX " + indexName + " ON " + shape.table()
                                    + " (" + candidate.columnsCsv() + ")"));

            long explainStart = System.nanoTime();
            List<String> planAfter = shadowLab.explain(shape.sql());
            record(analysis, sequence, "explain.after", "OK",
                    "修改后执行计划：" + planLabel(planAfter), explainStart,
                    Map.of("plan", String.join("\n", planAfter),
                            "usesIndex", planUsesIndex(planAfter, indexName)));

            long benchStart = System.nanoTime();
            BenchmarkResult after = shadowLab.benchmark(
                    shape.sql(), properties.benchmarkWarmup(), properties.benchmarkRuns());
            record(analysis, sequence, "benchmark.after", "OK",
                    "候选 " + indexName + "：p50 " + after.p50Ms() + " ms，p95 "
                            + after.p95Ms() + " ms", benchStart, benchmarkData(after));

            boolean usedIndex = planUsesIndex(planAfter, indexName);
            double improvement = after.improvementPercent(before);
            boolean pass = usedIndex
                    && after.p95Ms() < before.p95Ms()
                    && improvement >= properties.minImprovementPercent();

            String detail;
            if (pass) {
                detail = "查询计划使用索引，p95 下降 " + round(improvement) + "%";
            } else if (!usedIndex) {
                detail = "查询计划没有使用该索引";
            } else if (after.p95Ms() >= before.p95Ms()) {
                detail = "p95 没有下降";
            } else {
                detail = "p95 仅下降 " + round(improvement) + "%，低于阈值 "
                        + properties.minImprovementPercent() + "%";
            }
            long decisionStart = System.nanoTime();
            record(analysis, sequence, "index.decision",
                    pass ? "ACCEPTED" : "REJECTED", detail, decisionStart,
                    Map.of("indexName", indexName,
                            "usedIndex", usedIndex,
                            "improvementPercent", round(improvement),
                            "thresholdPercent", properties.minImprovementPercent()));

            return new CandidateResult(candidate.columns(), indexName, candidate.reason(),
                    candidate.source(), pass ? "ACCEPTED" : "REJECTED", detail,
                    after, String.join("\n", planAfter), usedIndex, round(improvement));
        } catch (RuntimeException e) {
            log.warn("candidate failed: {}", candidate.columns(), e);
            record(analysis, sequence, "index.decision", "FAILED",
                    "候选执行失败: " + e.getMessage(), System.nanoTime(),
                    Map.of("columns", candidate.columns()));
            return new CandidateResult(candidate.columns(), indexName, candidate.reason(),
                    candidate.source(), "REJECTED", "执行失败: " + e.getMessage(),
                    null, null, false, 0);
        } finally {
            if (applied) {
                long dropStart = System.nanoTime();
                try {
                    shadowLab.dropIndex(indexName);
                    record(analysis, sequence, "index.drop_shadow", "OK",
                            "影子库索引已删除，实验室恢复干净状态", dropStart,
                            Map.of("indexName", indexName));
                } catch (RuntimeException e) {
                    log.error("failed to drop shadow index {}", indexName, e);
                    record(analysis, sequence, "index.drop_shadow", "FAILED",
                            "删除影子索引失败: " + e.getMessage(), dropStart,
                            Map.of("indexName", indexName));
                }
            }
        }
    }

    private void record(AgentAnalysis analysis, AtomicInteger sequence, String tool,
                        String status, String summary, long startNanos, Map<String, Object> data) {
        ToolResult result = new ToolResult(
                String.format("step-%02d", sequence.incrementAndGet()),
                tool,
                status,
                summary,
                (System.nanoTime() - startNanos) / 1_000_000,
                Instant.now(),
                data
        );
        analysis.addStep(result);
        store.publishStep(analysis.id(), result);
    }

    private Map<String, Object> benchmarkData(BenchmarkResult result) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("p50Ms", result.p50Ms());
        data.put("p95Ms", result.p95Ms());
        data.put("avgMs", result.avgMs());
        data.put("minMs", result.minMs());
        data.put("maxMs", result.maxMs());
        data.put("runs", result.runs());
        data.put("rows", result.rows());
        return data;
    }

    private boolean planUsesIndex(List<String> plan, String indexName) {
        String needle = indexName.toLowerCase();
        return plan.stream().anyMatch(line -> line.toLowerCase().contains(needle));
    }

    private boolean planUsesAnyIndex(List<String> plan) {
        String joined = String.join(" ", plan).toLowerCase();
        if (joined.contains("tablescan") || joined.contains("type=all")) {
            return false;
        }
        return joined.contains("key=") || joined.contains("index");
    }

    private String planLabel(List<String> plan) {
        String joined = String.join(" ", plan).toLowerCase();
        if (joined.contains("tablescan") || joined.contains("type=all")) {
            return "全表扫描";
        }
        if (joined.contains("key=") || joined.contains("index")) {
            return "使用索引";
        }
        return "未知计划";
    }

    private double round(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private int safeSeededRows() {
        try {
            return shadowLab.seededRows();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

}
