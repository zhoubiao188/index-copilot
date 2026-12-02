package com.example.indexcopilot;

import com.example.indexcopilot.api.DemoData;
import com.example.indexcopilot.lab.BenchmarkResult;
import com.example.indexcopilot.lab.ShadowLab;
import com.example.indexcopilot.planner.IndexCandidate;
import com.example.indexcopilot.schema.SchemaRegistry;
import com.example.indexcopilot.schema.TableSchema;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "lab.seed-rows=120000",
        "lab.benchmark-warmup=4",
        "lab.benchmark-runs=12"
})
class ShadowLabTest {

    @Autowired
    private ShadowLab lab;

    @Autowired
    private SchemaRegistry schemaRegistry;

    @Test
    void seedsDataAndReadsRealMetadata() {
        TableSchema schema = schemaRegistry.orders();

        assertThat(lab.seededRows()).isEqualTo(120000);
        assertThat(schema.columnNames()).contains("tenant_id", "status", "created_at");
        assertThat(schema.indexes()).anyMatch(i -> i.name().equalsIgnoreCase("idx_orders_user_id"));
    }

    @Test
    void explainAndBenchmarkUseTheShadowIndex() {
        List<String> beforePlan = lab.explain(DemoData.DEMO_SQL);
        assertThat(String.join(" ", beforePlan).toLowerCase()).contains("tablescan");

        BenchmarkResult before = lab.benchmark(DemoData.DEMO_SQL, 4, 12);
        assertThat(before.rows()).isGreaterThan(0);
        assertThat(before.p95Ms()).isGreaterThan(0);

        IndexCandidate candidate = new IndexCandidate(
                List.of("tenant_id", "status", "created_at"), "test", "test");
        String indexName = lab.applyIndex(candidate);
        try {
            assertThat(lab.indexExists(indexName)).isTrue();
            List<String> afterPlan = lab.explain(DemoData.DEMO_SQL);
            assertThat(String.join(" ", afterPlan).toLowerCase())
                    .contains(indexName.toLowerCase());
            BenchmarkResult after = lab.benchmark(DemoData.DEMO_SQL, 4, 12);
            assertThat(after.p95Ms()).isLessThan(before.p95Ms());
        } finally {
            lab.dropIndex(indexName);
        }
        assertThat(lab.indexExists(indexName)).isFalse();
    }
}
