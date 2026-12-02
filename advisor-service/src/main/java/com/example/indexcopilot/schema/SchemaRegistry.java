package com.example.indexcopilot.schema;

import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 通过 JDBC 元数据读取真实表结构，而不是把 schema 写死在提示词里。
 * 这样换成 MySQL 影子库时，同一套代码仍然成立。
 */
@Component
public class SchemaRegistry {

    private final DataSource dataSource;
    private volatile TableSchema cached;

    public SchemaRegistry(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public TableSchema orders() {
        TableSchema local = cached;
        if (local == null) {
            synchronized (this) {
                local = cached;
                if (local == null) {
                    local = load("orders");
                    cached = local;
                }
            }
        }
        return local;
    }

    public void clearCache() {
        cached = null;
    }

    private TableSchema load(String logicalTable) {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            String actualTable = resolveTable(meta, logicalTable);

            List<ColumnInfo> columns = new ArrayList<>();
            try (ResultSet rs = meta.getColumns(null, null, actualTable, null)) {
                while (rs.next()) {
                    columns.add(new ColumnInfo(
                            rs.getString("COLUMN_NAME").toLowerCase(Locale.ROOT),
                            rs.getString("TYPE_NAME")
                    ));
                }
            }

            Map<String, List<String>> indexColumns = new LinkedHashMap<>();
            Map<String, Boolean> uniqueFlags = new LinkedHashMap<>();
            try (ResultSet rs = meta.getIndexInfo(null, null, actualTable, false, false)) {
                while (rs.next()) {
                    String indexName = rs.getString("INDEX_NAME");
                    String columnName = rs.getString("COLUMN_NAME");
                    if (indexName == null || columnName == null) {
                        continue;
                    }
                    indexColumns.computeIfAbsent(indexName, k -> new ArrayList<>())
                            .add(columnName.toLowerCase(Locale.ROOT));
                    uniqueFlags.putIfAbsent(indexName, !rs.getBoolean("NON_UNIQUE"));
                }
            }

            List<IndexInfo> indexes = indexColumns.entrySet().stream()
                    .map(e -> new IndexInfo(e.getKey(), List.copyOf(e.getValue()),
                            Boolean.TRUE.equals(uniqueFlags.get(e.getKey()))))
                    .toList();

            if (columns.isEmpty()) {
                throw new IllegalStateException("表 " + logicalTable + " 不存在或没有列");
            }
            return new TableSchema(logicalTable, List.copyOf(columns), indexes);
        } catch (SQLException e) {
            throw new IllegalStateException("读取表结构失败: " + logicalTable, e);
        }
    }

    private String resolveTable(DatabaseMetaData meta, String logicalTable) throws SQLException {
        try (ResultSet rs = meta.getTables(null, null, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                String tableName = rs.getString("TABLE_NAME");
                if (tableName != null && tableName.equalsIgnoreCase(logicalTable)) {
                    return tableName;
                }
            }
        }
        throw new IllegalStateException("找不到表: " + logicalTable);
    }
}
