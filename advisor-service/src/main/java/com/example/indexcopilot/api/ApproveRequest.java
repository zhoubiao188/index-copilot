package com.example.indexcopilot.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ApproveRequest(
        @NotBlank(message = "approver 不能为空")
        @Size(max = 64)
        String approver,
        @Size(max = 500)
        String note
) {
}
