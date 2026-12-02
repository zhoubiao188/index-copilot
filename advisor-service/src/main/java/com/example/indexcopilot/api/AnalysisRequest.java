package com.example.indexcopilot.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record AnalysisRequest(
        @NotBlank(message = "sql 不能为空")
        @Size(max = 4000, message = "sql 最多 4000 字符")
        String sql
) {
}
