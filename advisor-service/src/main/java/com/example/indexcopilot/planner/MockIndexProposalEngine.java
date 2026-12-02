package com.example.indexcopilot.planner;

import com.example.indexcopilot.guard.QueryShape;
import com.example.indexcopilot.lab.BenchmarkResult;
import com.example.indexcopilot.schema.TableSchema;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 离线规则引擎：不依赖任何模型即可跑通完整链路。
 * 它只负责“提名”，不负责“拍板”；拍板永远来自影子库的实测结果。
 */
@Component
public class MockIndexProposalEngine implements IndexProposalEngine {

    private static final int MAX_CANDIDATES = 3;
    private static final int MAX_COLUMNS = 4;

    @Override
    public ProposalResult propose(QueryShape shape, TableSchema schema, BenchmarkResult before) {
        List<IndexCandidate> candidates = new ArrayList<>();

        LinkedHashSet<String> full = new LinkedHashSet<>(shape.equalityColumns());
        if (!shape.rangeColumns().isEmpty()) {
            full.add(shape.rangeColumns().get(0));
        }
        if (shape.hasOrderBy()) {
            full.add(shape.orderByColumn());
        }
        addCandidate(candidates, full, "等值列在前、范围列其次、排序列最后，兼顾过滤与 ORDER BY", schema);

        if (shape.hasOrderBy() && !shape.equalityColumns().isEmpty()) {
            LinkedHashSet<String> equalityAndOrder = new LinkedHashSet<>(shape.equalityColumns());
            equalityAndOrder.add(shape.orderByColumn());
            addCandidate(candidates, equalityAndOrder, "去掉范围列，观察 ORDER BY 是否值得单独保留", schema);
        }

        if (shape.hasOrderBy()) {
            addCandidate(candidates, new LinkedHashSet<>(List.of(shape.orderByColumn())),
                    "仅用排序列，作为覆盖不足时的保守候选", schema);
        }

        if (shape.hasOrderBy() && !shape.rangeColumns().isEmpty()) {
            LinkedHashSet<String> rangeAndOrder = new LinkedHashSet<>();
            rangeAndOrder.add(shape.rangeColumns().get(0));
            rangeAndOrder.add(shape.orderByColumn());
            addCandidate(candidates, rangeAndOrder, "范围列 + 排序列，验证是否必须带上等值列", schema);
        }

        List<IndexCandidate> limited = candidates.stream().limit(MAX_CANDIDATES).toList();
        String narrative = limited.isEmpty()
                ? "没有识别到可用于索引的过滤/排序列，建议先改写查询或补充 WHERE 条件。"
                : "规则引擎按「等值列 → 范围列 → 排序列」生成候选；每个候选都必须通过影子库实测，模型不参与最终判定。";
        return new ProposalResult(limited, "mock-rules", narrative, null);
    }

    private void addCandidate(List<IndexCandidate> candidates, LinkedHashSet<String> columns,
                              String reason, TableSchema schema) {
        List<String> filtered = columns.stream()
                .filter(schema::hasColumn)
                .limit(MAX_COLUMNS)
                .toList();
        if (filtered.isEmpty()) {
            return;
        }
        Set<String> existing = candidates.stream()
                .map(c -> String.join(",", c.columns()))
                .collect(java.util.stream.Collectors.toSet());
        if (existing.contains(String.join(",", filtered))) {
            return;
        }
        candidates.add(new IndexCandidate(filtered, reason, "mock-rules"));
    }
}
