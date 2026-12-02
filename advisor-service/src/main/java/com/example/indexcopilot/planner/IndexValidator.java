package com.example.indexcopilot.planner;

import com.example.indexcopilot.schema.IndexInfo;
import com.example.indexcopilot.schema.TableSchema;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * 模型/规则输出的最后一道静态校验。DDL 只由服务端根据通过校验的列名生成。
 */
@Component
public class IndexValidator {

    public String validate(IndexCandidate candidate, TableSchema schema, int maxColumns) {
        if (candidate == null || candidate.columns().isEmpty()) {
            return "候选索引没有列";
        }
        List<String> columns = candidate.columns();
        if (columns.size() > maxColumns) {
            return "候选索引列数 " + columns.size() + " 超过上限 " + maxColumns;
        }
        for (String column : columns) {
            if (!column.matches("[a-z_][a-z0-9_]*")) {
                return "非法列名: " + column;
            }
            if (!schema.hasColumn(column)) {
                return "列不存在: " + column;
            }
        }
        Optional<IndexInfo> covering = schema.findCovering(columns);
        if (covering.isPresent()) {
            IndexInfo index = covering.get();
            return "已存在覆盖索引 " + index.name() + " (" + String.join(", ", index.columns()) + ")";
        }
        return null;
    }
}
