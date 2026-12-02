package com.example.indexcopilot;

import com.example.indexcopilot.agent.AgentAnalysis;
import com.example.indexcopilot.agent.AgentOrchestrator;
import com.example.indexcopilot.agent.AnalysisStatus;
import com.example.indexcopilot.agent.AnalysisView;
import com.example.indexcopilot.agent.ToolResult;
import com.example.indexcopilot.api.DemoData;
import com.example.indexcopilot.lab.ShadowLab;
import com.example.indexcopilot.store.AnalysisStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "lab.seed-rows=120000",
        "lab.benchmark-warmup=4",
        "lab.benchmark-runs=12"
})
class AgentFlowTest {

    @Autowired
    private AgentOrchestrator orchestrator;

    @Autowired
    private AnalysisStore store;

    @Autowired
    private ShadowLab lab;

    @Test
    void runsFullAnalysisAndStopsAtApprovalGate() {
        AnalysisView view = orchestrator.runNow(DemoData.DEMO_SQL);

        assertThat(view.status()).isEqualTo(AnalysisStatus.AWAITING_APPROVAL);
        assertThat(view.before()).isNotNull();
        assertThat(view.after()).isNotNull();
        assertThat(view.before().rows()).isGreaterThan(0);
        assertThat(view.after().p95Ms()).isLessThan(view.before().p95Ms());
        assertThat(view.winnerColumns()).containsExactly("tenant_id", "status", "created_at");
        assertThat(view.productionDdl()).contains("CREATE INDEX");
        assertThat(view.rollbackDdl()).contains("DROP INDEX");
        assertThat(view.summary()).contains("影子库验证通过");
        assertThat(view.steps()).extracting(ToolResult::tool)
                .contains("sql.guard", "schema.inspect", "explain.before", "benchmark.before",
                        "llm.propose", "index.validate", "index.apply_shadow",
                        "explain.after", "benchmark.after", "index.decision",
                        "index.drop_shadow", "approval.wait");
        assertThat(lab.seededRows()).isEqualTo(120000);
        assertThat(lab.indexExists("idx_orders_tenant_id_status_created_at")).isFalse();
    }

    @Test
    void approvesOnceAndRejectsDoubleApproval() {
        AnalysisView view = orchestrator.runNow(DemoData.DEMO_SQL);
        org.assertj.core.api.Assertions.assertThat(view.status())
                .isIn(AnalysisStatus.AWAITING_APPROVAL, AnalysisStatus.NO_IMPROVEMENT);
        if (view.status() != AnalysisStatus.AWAITING_APPROVAL) {
            return;
        }
        AgentAnalysis analysis = store.find(view.id()).orElseThrow();

        analysis.approve("dba-oncall", "looks good");
        AnalysisView approved = analysis.view(lab.seededRows());
        assertThat(approved.status()).isEqualTo(AnalysisStatus.APPROVED);
        assertThat(approved.approval().status()).isEqualTo("APPROVED");
        assertThat(approved.approval().approver()).isEqualTo("dba-oncall");

        assertThatThrownBy(() -> analysis.approve("dba-oncall", "again"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不可审批");
    }

    @Test
    void blocksDangerousSqlBeforeTouchingTheShadowLab() {
        AnalysisView view = orchestrator.runNow("UPDATE orders SET status = 'PAID' WHERE id = 1");

        assertThat(view.status()).isEqualTo(AnalysisStatus.BLOCKED);
        assertThat(view.steps()).extracting(ToolResult::tool).contains("sql.guard");
        assertThat(view.steps()).extracting(ToolResult::tool).doesNotContain("index.apply_shadow");
        assertThat(view.before()).isNull();
        assertThat(view.productionDdl()).isNull();
    }

}
