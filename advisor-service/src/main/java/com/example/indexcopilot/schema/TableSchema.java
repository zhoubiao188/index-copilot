package com.example.indexcopilot.schema;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

public record TableSchema(String table, List<ColumnInfo> columns, List<IndexInfo> indexes) {

    public boolean hasColumn(String name) {
        if (name == null) {
            return false;
        }
        String normalized = name.toLowerCase(Locale.ROOT);
        return columns.stream().anyMatch(c -> c.name().equals(normalized));
    }

    public List<String> columnNames() {
        return columns.stream().map(ColumnInfo::name).toList();
    }

    /**
     * 判断候选索引是否已被现有索引的前缀覆盖。
     */
    public Optional<IndexInfo> findCovering(List<String> candidateColumns) {
        if (candidateColumns == null || candidateColumns.isEmpty()) {
            return Optional.empty();
        }
        return indexes.stream()
                .filter(i -> i.columns().size() >= candidateColumns.size())
                .filter(i -> i.columns().subList(0, candidateColumns.size()).equals(candidateColumns))
                .findFirst();
    }
}
