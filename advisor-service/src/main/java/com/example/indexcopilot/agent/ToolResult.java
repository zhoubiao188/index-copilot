package com.example.indexcopilot.agent;

import java.time.Instant;
import java.util.Map;

public record ToolResult(
        String id,
        String tool,
        String status,
        String summary,
        long durationMs,
        Instant at,
        Map<String, Object> data
) {
    public ToolResult {
        data = data == null ? Map.of() : Map.copyOf(data);
        at = at == null ? Instant.now() : at;
    }
}
