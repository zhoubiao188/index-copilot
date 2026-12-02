package com.example.indexcopilot.guard;

import java.util.List;

/**
 * 从 SQL 中提取出的、可被索引规划器使用的结构。
 * 第一版只支持单表、AND 连接、简单比较条件，这是刻意收窄的能力边界。
 */
public record QueryShape(
        String sql,
        String table,
        List<String> equalityColumns,
        List<String> rangeColumns,
        String orderByColumn,
        boolean orderByDesc,
        List<String> selectedColumns
) {
    public boolean hasOrderBy() {
        return orderByColumn != null && !orderByColumn.isBlank();
    }
}
