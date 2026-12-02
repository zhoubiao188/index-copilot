package com.example.indexcopilot.agent;

import java.time.Instant;

public record ApprovalView(
        String status,
        String approver,
        String note,
        Instant at
) {
}
