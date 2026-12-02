package com.example.indexcopilot.agent;

import com.example.indexcopilot.lab.BenchmarkResult;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

public class AgentAnalysis {

    private final String id;
    private final String sql;
    private final Instant createdAt;
    private final List<ToolResult> steps = new CopyOnWriteArrayList<>();
    private final List<CandidateResult> candidates = new CopyOnWriteArrayList<>();

    private volatile AnalysisStatus status = AnalysisStatus.QUEUED;
    private volatile Instant finishedAt;
    private volatile BenchmarkResult before;
    private volatile BenchmarkResult after;
    private volatile String winnerIndex;
    private volatile List<String> winnerColumns = List.of();
    private volatile String productionDdl;
    private volatile String rollbackDdl;
    private volatile String summary;
    private volatile String error;

    private volatile String approvalStatus = "PENDING";
    private volatile String approver;
    private volatile String note;
    private volatile Instant approvalAt;

    private AgentAnalysis(String id, String sql, Instant createdAt) {
        this.id = id;
        this.sql = sql;
        this.createdAt = createdAt;
    }

    public static AgentAnalysis create(String sql) {
        return new AgentAnalysis(UUID.randomUUID().toString(), sql, Instant.now());
    }

    public String id() {
        return id;
    }

    public String sql() {
        return sql;
    }

    public AnalysisStatus status() {
        return status;
    }

    public void status(AnalysisStatus status) {
        this.status = status;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant finishedAt() {
        return finishedAt;
    }

    public List<ToolResult> steps() {
        return List.copyOf(steps);
    }

    public void addStep(ToolResult step) {
        steps.add(step);
    }

    public List<CandidateResult> candidates() {
        return List.copyOf(candidates);
    }

    public void addCandidate(CandidateResult candidate) {
        candidates.add(candidate);
    }

    public BenchmarkResult before() {
        return before;
    }

    public void before(BenchmarkResult before) {
        this.before = before;
    }

    public BenchmarkResult after() {
        return after;
    }

    public void after(BenchmarkResult after) {
        this.after = after;
    }

    public String winnerIndex() {
        return winnerIndex;
    }

    public void winner(String indexName, List<String> columns) {
        this.winnerIndex = indexName;
        this.winnerColumns = columns == null ? List.of() : List.copyOf(columns);
    }

    public List<String> winnerColumns() {
        return winnerColumns;
    }

    public String productionDdl() {
        return productionDdl;
    }

    public void productionDdl(String ddl) {
        this.productionDdl = ddl;
    }

    public String rollbackDdl() {
        return rollbackDdl;
    }

    public void rollbackDdl(String ddl) {
        this.rollbackDdl = ddl;
    }

    public String summary() {
        return summary;
    }

    public String error() {
        return error;
    }

    public boolean finished() {
        return status != AnalysisStatus.QUEUED && status != AnalysisStatus.RUNNING;
    }

    public synchronized void finish(AnalysisStatus status, String summary, String error) {
        this.status = status;
        this.summary = summary;
        this.error = error;
        this.finishedAt = Instant.now();
    }

    public synchronized void approve(String approver, String note) {
        if (status != AnalysisStatus.AWAITING_APPROVAL) {
            throw new IllegalStateException("当前状态不可审批: " + status);
        }
        this.status = AnalysisStatus.APPROVED;
        this.approvalStatus = "APPROVED";
        this.approver = approver;
        this.note = note;
        this.approvalAt = Instant.now();
    }

    public synchronized void reject(String approver, String note) {
        if (status != AnalysisStatus.AWAITING_APPROVAL) {
            throw new IllegalStateException("当前状态不可驳回: " + status);
        }
        this.status = AnalysisStatus.REJECTED_BY_USER;
        this.approvalStatus = "REJECTED";
        this.approver = approver;
        this.note = note;
        this.approvalAt = Instant.now();
    }

    public AnalysisView view(int seededRows) {
        ApprovalView approval = new ApprovalView(approvalStatus, approver, note, approvalAt);
        return new AnalysisView(
                id,
                status,
                sql,
                "orders",
                createdAt,
                finishedAt,
                steps(),
                candidates(),
                before,
                after,
                winnerIndex,
                winnerColumns,
                productionDdl,
                rollbackDdl,
                summary,
                error,
                approval,
                seededRows
        );
    }
}
