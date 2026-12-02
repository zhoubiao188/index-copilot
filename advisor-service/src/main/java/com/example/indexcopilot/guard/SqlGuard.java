package com.example.indexcopilot.guard;

import com.example.indexcopilot.schema.TableSchema;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SQL 安全守卫：只允许单表 SELECT，拒绝注释、多语句、写操作、子查询、JOIN/UNION/OR。
 *
 * 这不是一个通用 SQL 解析器，而是一条明确的降级边界：
 * 解析不了就不做建议，绝不把未经校验的 SQL 交给影子库执行。
 */
@Component
public class SqlGuard {

    private static final Pattern TABLE_PATTERN =
            Pattern.compile("(?i)\\bfrom\\s+([a-zA-Z_][a-zA-Z0-9_]*)");
    private static final Pattern CONDITION_PATTERN =
            Pattern.compile("(?i)^([a-zA-Z_][a-zA-Z0-9_]*)\\s*(=|>=|<=|>|<|in)\\s*(.+)$");
    private static final Pattern ORDER_PATTERN =
            Pattern.compile("(?i)^([a-zA-Z_][a-zA-Z0-9_]*)(?:\\s+(asc|desc))?$");

    private static final Set<String> FORBIDDEN_WORDS = Set.of(
            "insert", "update", "delete", "drop", "alter", "create", "truncate",
            "merge", "grant", "revoke", "call", "exec", "execute", "into",
            "outfile", "dumpfile", "load_file", "sleep", "benchmark", "join",
            "union", "or", "having", "procedure", "lock"
    );

    private static final int MAX_SQL_LENGTH = 4000;

    public QueryShape validate(String rawSql, TableSchema schema) {
        if (rawSql == null || rawSql.isBlank()) {
            throw new SqlGuardException("SQL 不能为空");
        }
        if (rawSql.length() > MAX_SQL_LENGTH) {
            throw new SqlGuardException("SQL 过长，最多 " + MAX_SQL_LENGTH + " 个字符");
        }

        String sql = rawSql.trim();
        if (sql.endsWith(";")) {
            sql = sql.substring(0, sql.length() - 1).trim();
        }
        if (sql.contains(";")) {
            throw new SqlGuardException("只允许单条语句，禁止多语句执行");
        }
        if (sql.contains("--") || sql.contains("/*") || sql.contains("#")) {
            throw new SqlGuardException("不允许 SQL 注释");
        }
        if (!sql.toLowerCase(Locale.ROOT).startsWith("select ")) {
            throw new SqlGuardException("只允许 SELECT 查询");
        }

        String lower = sql.toLowerCase(Locale.ROOT);
        if (countWord(lower, "select") > 1) {
            throw new SqlGuardException("不支持子查询，请把查询拆成单表 SELECT");
        }
        for (String word : FORBIDDEN_WORDS) {
            if (containsWord(lower, word)) {
                throw new SqlGuardException("检测到不允许的关键字: " + word.toUpperCase(Locale.ROOT));
            }
        }

        Matcher tableMatcher = TABLE_PATTERN.matcher(sql);
        if (!tableMatcher.find()) {
            throw new SqlGuardException("无法识别 FROM 后的表名");
        }
        String table = tableMatcher.group(1).toLowerCase(Locale.ROOT);
        if (!schema.table().equals(table)) {
            throw new SqlGuardException("只允许查询演示表 " + schema.table() + "，实际为 " + table);
        }

        int selectIndex = wordIndex(lower, "select");
        int fromIndex = wordIndex(lower, "from");
        if (selectIndex < 0 || fromIndex < 0) {
            throw new SqlGuardException("无法识别 SELECT/FROM 结构");
        }
        String selectPart = sql.substring(selectIndex + "select".length(), fromIndex).trim();
        List<String> selected = parseSelectedColumns(selectPart, schema);

        int whereIndex = wordIndex(lower, "where");
        int orderIndex = wordIndex(lower, "order by");
        int groupIndex = wordIndex(lower, "group by");
        int limitIndex = wordIndex(lower, "limit");
        if (groupIndex >= 0) {
            throw new SqlGuardException("第一版不支持 GROUP BY");
        }

        List<String> equality = new ArrayList<>();
        List<String> range = new ArrayList<>();
        if (whereIndex >= 0) {
            int end = firstPositive(sql.length(), orderIndex, limitIndex);
            String wherePart = sql.substring(whereIndex + "where".length(), end).trim();
            for (String condition : splitAnd(wherePart)) {
                Matcher conditionMatcher = CONDITION_PATTERN.matcher(condition.trim());
                if (!conditionMatcher.matches()) {
                    throw new SqlGuardException("只接受 col = value / col >= value 这类简单条件: " + condition);
                }
                String column = conditionMatcher.group(1).toLowerCase(Locale.ROOT);
                String operator = conditionMatcher.group(2).toLowerCase(Locale.ROOT);
                if (!schema.hasColumn(column)) {
                    throw new SqlGuardException("未知列: " + column);
                }
                if ("=".equals(operator) || "in".equals(operator)) {
                    equality.add(column);
                } else {
                    range.add(column);
                }
            }
        }

        String orderColumn = null;
        boolean orderDesc = false;
        if (orderIndex >= 0) {
            int end = firstPositive(sql.length(), limitIndex);
            String orderPart = sql.substring(orderIndex + "order by".length(), end).trim();
            Matcher orderMatcher = ORDER_PATTERN.matcher(orderPart);
            if (!orderMatcher.matches()) {
                throw new SqlGuardException("只支持单列 ORDER BY");
            }
            orderColumn = orderMatcher.group(1).toLowerCase(Locale.ROOT);
            orderDesc = "desc".equalsIgnoreCase(orderMatcher.group(2));
            if (!schema.hasColumn(orderColumn)) {
                throw new SqlGuardException("未知排序列: " + orderColumn);
            }
        }

        return new QueryShape(
                sql,
                table,
                List.copyOf(new LinkedHashSet<>(equality)),
                List.copyOf(new LinkedHashSet<>(range)),
                orderColumn,
                orderDesc,
                selected
        );
    }

    private List<String> parseSelectedColumns(String selectPart, TableSchema schema) {
        if ("*".equals(selectPart.trim())) {
            return List.of();
        }
        List<String> columns = new ArrayList<>();
        for (String part : selectPart.split(",")) {
            String expr = part.trim();
            int aliasIndex = expr.indexOf(' ');
            if (aliasIndex > 0) {
                expr = expr.substring(0, aliasIndex).trim();
            }
            if (!expr.matches("[a-zA-Z_][a-zA-Z0-9_]*")) {
                throw new SqlGuardException("SELECT 列表只支持普通列名: " + part.trim());
            }
            String column = expr.toLowerCase(Locale.ROOT);
            if (!schema.hasColumn(column)) {
                throw new SqlGuardException("未知列: " + column);
            }
            columns.add(column);
        }
        return List.copyOf(columns);
    }

    /**
     * 按 AND 拆分条件，但忽略单引号字符串里的 AND。
     */
    private List<String> splitAnd(String wherePart) {
        List<String> parts = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < wherePart.length(); i++) {
            char c = wherePart.charAt(i);
            if (c == '\'') {
                inQuote = !inQuote;
            }
            if (!inQuote && regionMatchesIgnoreCase(wherePart, i, " and ")) {
                parts.add(current.toString().trim());
                current.setLength(0);
                i += 4;
                continue;
            }
            current.append(c);
        }
        parts.add(current.toString().trim());
        return parts;
    }

    private boolean regionMatchesIgnoreCase(String value, int offset, String target) {
        return offset + target.length() <= value.length()
                && value.regionMatches(true, offset, target, 0, target.length());
    }

    private int wordIndex(String text, String word) {
        Matcher matcher = Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(word) + "(?![a-z0-9_])")
                .matcher(text);
        return matcher.find() ? matcher.start() : -1;
    }

    private int firstPositive(int fallback, int... values) {
        int result = fallback;
        for (int value : values) {
            if (value >= 0 && value < result) {
                result = value;
            }
        }
        return result;
    }

    private int countWord(String text, String word) {
        Matcher matcher = Pattern.compile("(?<![a-z0-9_])" + Pattern.quote(word) + "(?![a-z0-9_])")
                .matcher(text);
        int count = 0;
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private boolean containsWord(String text, String word) {
        return countWord(text, word) > 0;
    }
}
