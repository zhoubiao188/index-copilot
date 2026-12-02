package com.example.indexcopilot.api;

public final class DemoData {

    public static final String DEMO_SQL = """
            SELECT id, user_id, amount, created_at
            FROM orders
            WHERE tenant_id = 42
              AND status = 'PAID'
              AND created_at >= '2026-06-01 00:00:00'
            ORDER BY created_at DESC
            LIMIT 20
            """.trim();

    private DemoData() {
    }
}
