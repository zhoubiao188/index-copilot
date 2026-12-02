package com.example.indexcopilot.agent;

public enum AnalysisStatus {
    QUEUED,
    RUNNING,
    AWAITING_APPROVAL,
    APPROVED,
    REJECTED_BY_USER,
    NO_IMPROVEMENT,
    BLOCKED,
    FAILED
}
