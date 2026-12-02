package com.example.indexcopilot.planner;

import java.util.List;
import java.util.Locale;

public record IndexCandidate(List<String> columns, String reason, String source) {

    public IndexCandidate {
        columns = columns == null ? List.of() : columns.stream()
                .filter(c -> c != null && !c.isBlank())
                .map(c -> c.toLowerCase(Locale.ROOT))
                .distinct()
                .toList();
        reason = reason == null ? "" : reason;
        source = source == null ? "unknown" : source;
    }

    /**
     * 索引名由服务端生成，绝不把模型输出直接拼进 DDL。
     */
    public String indexName(String table) {
        String normalizedTable = table.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        String joined = String.join("_", columns);
        String name = "idx_" + normalizedTable + "_" + joined;
        if (name.length() > 60) {
            name = name.substring(0, 51) + "_" + Integer.toHexString(name.hashCode());
        }
        return name;
    }

    public String columnsCsv() {
        return String.join(", ", columns);
    }
}
