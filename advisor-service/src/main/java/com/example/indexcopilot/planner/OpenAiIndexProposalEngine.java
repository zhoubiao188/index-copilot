package com.example.indexcopilot.planner;

import com.example.indexcopilot.LlmProperties;
import com.example.indexcopilot.guard.QueryShape;
import com.example.indexcopilot.lab.BenchmarkResult;
import com.example.indexcopilot.schema.ColumnInfo;
import com.example.indexcopilot.schema.IndexInfo;
import com.example.indexcopilot.schema.TableSchema;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容的“索引提名器”。注意：它只提名，不执行，也不能突破列白名单。
 */
@Component
public class OpenAiIndexProposalEngine {

    private static final Logger log = LoggerFactory.getLogger(OpenAiIndexProposalEngine.class);
    private static final String SYSTEM_PROMPT = """
            你是一名严谨的 MySQL 索引顾问。你只提出候选索引，不负责最终决策。
            最终是否采纳由影子库的 EXPLAIN 与基准测试决定。
            只输出 JSON，不要 Markdown，不要解释 JSON 之外的内容。
            """;

    private final LlmProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiIndexProposalEngine(LlmProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public ProposalResult propose(QueryShape shape, TableSchema schema, BenchmarkResult before) {
        try {
            String body = objectMapper.writeValueAsString(Map.of(
                    "model", properties.model(),
                    "temperature", 0,
                    "messages", List.of(
                            Map.of("role", "system", "content", SYSTEM_PROMPT),
                            Map.of("role", "user", "content", buildPrompt(shape, schema, before))
                    )
            ));

            String baseUrl = properties.baseUrl().replaceAll("/+$", "");
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .header("Authorization", "Bearer " + properties.apiKey())
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(properties.timeoutSeconds()))
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() / 100 != 2) {
                throw new IllegalStateException("LLM HTTP " + response.statusCode()
                        + ": " + truncate(response.body(), 300));
            }

            JsonNode root = objectMapper.readTree(response.body());
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            JsonNode payload = objectMapper.readTree(stripFences(content));

            List<IndexCandidate> candidates = new ArrayList<>();
            for (JsonNode node : payload.path("candidates")) {
                List<String> columns = new ArrayList<>();
                for (JsonNode column : node.path("columns")) {
                    columns.add(column.asText(""));
                }
                if (!columns.isEmpty()) {
                    candidates.add(new IndexCandidate(
                            columns,
                            node.path("reason").asText("模型提名"),
                            "openai:" + properties.model()
                    ));
                }
            }
            if (candidates.isEmpty()) {
                throw new IllegalStateException("模型没有返回可用候选");
            }
            String narrative = payload.path("narrative").asText(
                    "模型提出了 " + candidates.size() + " 个候选，仍需影子库实测。");
            return new ProposalResult(candidates.stream().limit(3).toList(),
                    "openai:" + properties.model(), narrative, null);
        } catch (Exception e) {
            throw new IllegalStateException("LLM 索引提名失败: " + e.getMessage(), e);
        }
    }

    private String buildPrompt(QueryShape shape, TableSchema schema, BenchmarkResult before) {
        StringBuilder columns = new StringBuilder();
        for (ColumnInfo column : schema.columns()) {
            columns.append("- ").append(column.name()).append(" ").append(column.type()).append('\n');
        }
        StringBuilder indexes = new StringBuilder();
        for (IndexInfo index : schema.indexes()) {
            indexes.append("- ").append(index.name())
                    .append(" (").append(String.join(", ", index.columns())).append(")")
                    .append(index.unique() ? " UNIQUE" : "").append('\n');
        }
        return """
                请为下面这条慢查询提名候选索引。

                ## 表结构
                表: %s
                列:
                %s

                ## 现有索引
                %s

                ## 查询
                %s

                ## 查询形状
                等值列: %s
                范围列: %s
                排序列: %s %s

                ## 修改前基线
                p50=%s ms, p95=%s ms, 平均=%s ms, 返回行数=%s

                ## 输出约束
                1. 只输出 JSON: {"narrative":"...","candidates":[{"columns":["..."],"reason":"..."}]}
                2. 每个候选 1~4 列，只能使用上面真实存在的列
                3. 建议顺序：等值列 -> 范围列 -> 排序列；请解释为什么
                4. 不要提名已被现有索引前缀覆盖的组合
                5. 最多 3 个候选
                """.formatted(
                schema.table(),
                columns,
                indexes,
                shape.sql(),
                shape.equalityColumns(),
                shape.rangeColumns(),
                shape.orderByColumn(),
                shape.orderByDesc() ? "DESC" : "ASC",
                before.p50Ms(), before.p95Ms(), before.avgMs(), before.rows()
        );
    }

    private String stripFences(String content) {
        String trimmed = content == null ? "" : content.trim();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            if (firstNewline >= 0) {
                trimmed = trimmed.substring(firstNewline + 1);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3);
            }
        }
        return trimmed.trim();
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "...";
    }
}
