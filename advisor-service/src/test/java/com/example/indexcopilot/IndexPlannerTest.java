package com.example.indexcopilot;

import com.example.indexcopilot.guard.QueryShape;
import com.example.indexcopilot.lab.BenchmarkResult;
import com.example.indexcopilot.planner.IndexCandidate;
import com.example.indexcopilot.planner.IndexValidator;
import com.example.indexcopilot.planner.MockIndexProposalEngine;
import com.example.indexcopilot.planner.ProposalResult;
import com.example.indexcopilot.schema.ColumnInfo;
import com.example.indexcopilot.schema.IndexInfo;
import com.example.indexcopilot.schema.TableSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IndexPlannerTest {

    private final TableSchema schema = new TableSchema(
            "orders",
            List.of(
                    new ColumnInfo("id", "BIGINT"),
                    new ColumnInfo("tenant_id", "BIGINT"),
                    new ColumnInfo("user_id", "BIGINT"),
                    new ColumnInfo("status", "VARCHAR"),
                    new ColumnInfo("created_at", "TIMESTAMP")
            ),
            List.of(new IndexInfo("idx_orders_user_id", List.of("user_id"), false))
    );

    private final MockIndexProposalEngine planner = new MockIndexProposalEngine();
    private final IndexValidator validator = new IndexValidator();
    private final BenchmarkResult before = new BenchmarkResult(20, 25, 21, 18, 30, 10, 20);

    @Test
    void proposesEqualityThenRangeThenOrder() {
        ProposalResult result = planner.propose(shape(), schema, before);

        assertThat(result.candidates()).isNotEmpty();
        assertThat(result.candidates().get(0).columns())
                .containsExactly("tenant_id", "status", "created_at");
        assertThat(result.candidates().get(0).source()).isEqualTo("mock-rules");
    }

    @Test
    void deduplicatesCandidates() {
        ProposalResult result = planner.propose(shape(), schema, before);
        List<String> signatures = result.candidates().stream()
                .map(c -> String.join(",", c.columns()))
                .toList();
        assertThat(signatures).doesNotHaveDuplicates();
    }

    @Test
    void validatorRejectsExistingCoveringIndex() {
        TableSchema withIndex = new TableSchema(
                "orders",
                schema.columns(),
                List.of(new IndexInfo("idx_orders_tenant_status_created",
                        List.of("tenant_id", "status", "created_at"), false))
        );
        IndexCandidate candidate = new IndexCandidate(
                List.of("tenant_id", "status", "created_at"), "test", "test");

        String error = validator.validate(candidate, withIndex, 4);

        assertThat(error).contains("已存在覆盖索引");
    }

    @Test
    void validatorRejectsTooManyColumns() {
        IndexCandidate candidate = new IndexCandidate(
                List.of("tenant_id", "status", "created_at", "user_id", "id"), "test", "test");
        assertThat(validator.validate(candidate, schema, 4)).contains("超过上限");
    }

    @Test
    void validatorRejectsUnknownColumn() {
        IndexCandidate candidate = new IndexCandidate(List.of("not_exist"), "test", "test");
        assertThat(validator.validate(candidate, schema, 4)).contains("列不存在");
    }

    @Test
    void validatorAcceptsValidCandidate() {
        IndexCandidate candidate = new IndexCandidate(
                List.of("tenant_id", "status", "created_at"), "test", "test");
        assertThat(validator.validate(candidate, schema, 4)).isNull();
    }

    @Test
    void orderOnlyQueryStillGetsCandidate() {
        QueryShape orderOnly = new QueryShape(
                "SELECT id FROM orders ORDER BY created_at DESC LIMIT 20",
                "orders", List.of(), List.of(), "created_at", true, List.of("id"));
        ProposalResult result = planner.propose(orderOnly, schema, before);
        assertThat(result.candidates()).isNotEmpty();
        assertThat(result.candidates().get(0).columns()).containsExactly("created_at");
    }

    private QueryShape shape() {
        return new QueryShape(
                "SELECT id FROM orders WHERE tenant_id = 1 AND status = 'PAID' "
                        + "AND created_at >= '2026-01-01' ORDER BY created_at DESC LIMIT 20",
                "orders",
                List.of("tenant_id", "status"),
                List.of("created_at"),
                "created_at",
                true,
                List.of("id")
        );
    }
}
