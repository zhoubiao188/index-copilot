package com.example.indexcopilot.lab;

import com.example.indexcopilot.LabProperties;
import com.example.indexcopilot.planner.IndexCandidate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * 影子库。所有 CREATE INDEX / DROP INDEX 只发生在这里，生产连接永远不会被打开。
 */
@Component
public class ShadowLab {

    private static final Logger log = LoggerFactory.getLogger(ShadowLab.class);
    private static final String TABLE = "orders";
    private static final List<String> STATUSES =
            List.of("PAID", "CREATED", "SHIPPED", "CANCELLED", "REFUNDED", "CLOSED");
    private static final List<String> CHANNELS = List.of("APP", "WEB", "MINI", "H5", "API");
    private static final LocalDateTime BASE_TIME = LocalDateTime.of(2025, 7, 1, 0, 0);

    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    private final LabProperties properties;
    private final boolean h2;

    public ShadowLab(JdbcTemplate jdbc, DataSource dataSource, LabProperties properties) {
        this.jdbc = jdbc;
        this.dataSource = dataSource;
        this.properties = properties;
        this.h2 = detectH2(dataSource);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seedOnReady() {
        seed();
    }

    public synchronized void seed() {
        try {
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS orders (
                        id BIGINT PRIMARY KEY,
                        tenant_id BIGINT NOT NULL,
                        user_id BIGINT NOT NULL,
                        status VARCHAR(16) NOT NULL,
                        channel VARCHAR(16) NOT NULL,
                        amount DECIMAL(12, 2) NOT NULL,
                        created_at TIMESTAMP NOT NULL,
                        updated_at TIMESTAMP NOT NULL,
                        remark VARCHAR(128)
                    )
                    """);

            Long existing = jdbc.queryForObject("SELECT COUNT(*) FROM orders", Long.class);
            if (existing != null && existing > 0) {
                log.info("shadow lab already seeded: {} rows", existing);
                return;
            }

            int rows = properties.seedRows();
            if (rows <= 0) {
                log.info("lab.seed-rows=0, skip seeding");
                return;
            }

            long start = System.currentTimeMillis();
            Random random = new Random(42);
            int batchSize = 10_000;
            String insert = """
                    INSERT INTO orders
                        (id, tenant_id, user_id, status, channel, amount, created_at, updated_at, remark)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;

            for (int offset = 0; offset < rows; offset += batchSize) {
                int size = Math.min(batchSize, rows - offset);
                int base = offset;
                jdbc.batchUpdate(insert, new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement ps, int i) throws SQLException {
                        long id = base + i + 1L;
                        LocalDateTime createdAt = BASE_TIME.plusSeconds(random.nextInt(550 * 24 * 3600));
                        ps.setLong(1, id);
                        ps.setLong(2, 1 + random.nextInt(200));
                        ps.setLong(3, 1 + random.nextInt(100_000));
                        ps.setString(4, STATUSES.get(random.nextInt(STATUSES.size())));
                        ps.setString(5, CHANNELS.get(random.nextInt(CHANNELS.size())));
                        ps.setBigDecimal(6, BigDecimal.valueOf(1 + random.nextInt(500_000), 2));
                        ps.setObject(7, createdAt);
                        ps.setObject(8, createdAt.plusMinutes(random.nextInt(120)));
                        ps.setString(9, "order-" + id);
                    }

                    @Override
                    public int getBatchSize() {
                        return size;
                    }
                });
                if ((offset / batchSize) % 5 == 4) {
                    log.info("seeded {}/{} rows", Math.min(offset + batchSize, rows), rows);
                }
            }

            if (!indexExists("idx_orders_user_id")) {
                jdbc.execute("CREATE INDEX idx_orders_user_id ON orders(user_id)");
            }
            log.info("shadow lab seeded {} rows in {} ms", rows, System.currentTimeMillis() - start);
        } catch (RuntimeException e) {
            throw new IllegalStateException("初始化影子库失败", e);
        }
    }

    public List<String> explain(String sql) {
        return jdbc.query("EXPLAIN " + sql, rs -> {
            List<String> lines = new ArrayList<>();
            int columnCount = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                if (columnCount == 1) {
                    lines.add(rs.getString(1));
                } else {
                    StringBuilder line = new StringBuilder();
                    for (int i = 1; i <= columnCount; i++) {
                        line.append(rs.getMetaData().getColumnLabel(i))
                                .append('=')
                                .append(rs.getString(i))
                                .append(' ');
                    }
                    lines.add(line.toString().trim());
                }
            }
            return lines;
        });
    }

    public BenchmarkResult benchmark(String sql, int warmup, int runs) {
        int inner = Math.max(1, properties.benchmarkInnerIterations());
        for (int i = 0; i < warmup; i++) {
            executeAndCount(sql);
        }

        long[] samples = new long[runs];
        int rows = 0;
        for (int i = 0; i < runs; i++) {
            long start = System.nanoTime();
            for (int j = 0; j < inner; j++) {
                rows = executeAndCount(sql);
            }
            samples[i] = (System.nanoTime() - start) / inner;
        }
        Arrays.sort(samples);

        double p50 = percentile(samples, 0.50);
        double p95 = percentile(samples, 0.95);
        double avg = Arrays.stream(samples).average().orElse(0);
        return new BenchmarkResult(
                round(p50 / 1_000_000.0),
                round(p95 / 1_000_000.0),
                round(avg / 1_000_000.0),
                round(samples[0] / 1_000_000.0),
                round(samples[samples.length - 1] / 1_000_000.0),
                runs,
                rows
        );
    }

    public String applyIndex(IndexCandidate candidate) {
        if (candidate.columns().isEmpty()) {
            throw new IllegalArgumentException("索引列不能为空");
        }
        String name = candidate.indexName(TABLE);
        assertSafeIdentifier(name);
        candidate.columns().forEach(ShadowLab::assertSafeIdentifier);
        String ddl = "CREATE INDEX " + name + " ON " + TABLE
                + " (" + String.join(", ", candidate.columns()) + ")";
        jdbc.execute(ddl);
        log.info("shadow index created: {}", ddl);
        return name;
    }

    public void dropIndex(String indexName) {
        assertSafeIdentifier(indexName);
        String sql = h2
                ? "DROP INDEX IF EXISTS " + indexName
                : "DROP INDEX " + indexName + " ON " + TABLE;
        jdbc.execute(sql);
        log.info("shadow index dropped: {}", indexName);
    }

    public boolean indexExists(String indexName) {
        try (var connection = dataSource.getConnection()) {
            var meta = connection.getMetaData();
            try (ResultSet rs = meta.getIndexInfo(null, null, TABLE.toUpperCase(Locale.ROOT), false, false)) {
                while (rs.next()) {
                    if (indexName.equalsIgnoreCase(rs.getString("INDEX_NAME"))) {
                        return true;
                    }
                }
            }
            try (ResultSet rs = meta.getIndexInfo(null, null, TABLE, false, false)) {
                while (rs.next()) {
                    if (indexName.equalsIgnoreCase(rs.getString("INDEX_NAME"))) {
                        return true;
                    }
                }
            }
            return false;
        } catch (SQLException e) {
            throw new IllegalStateException("检查索引是否存在失败: " + indexName, e);
        }
    }

    public String productionDdl(IndexCandidate candidate) {
        return "CREATE INDEX " + candidate.indexName(TABLE) + " ON " + TABLE
                + " (" + candidate.columnsCsv() + ");";
    }

    public String rollbackDdl(IndexCandidate candidate) {
        return "DROP INDEX " + candidate.indexName(TABLE) + " ON " + TABLE + ";";
    }

    public int seededRows() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM orders", Long.class);
        return count == null ? 0 : count.intValue();
    }

    private int executeAndCount(String sql) {
        return jdbc.query(sql, rs -> {
            int count = 0;
            while (rs.next()) {
                rs.getObject(1);
                count++;
            }
            return count;
        });
    }

    private double percentile(long[] sorted, double percentile) {
        if (sorted.length == 0) {
            return 0;
        }
        int index = (int) Math.ceil(percentile * sorted.length) - 1;
        index = Math.max(0, Math.min(sorted.length - 1, index));
        return sorted[index];
    }

    private double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    private static void assertSafeIdentifier(String value) {
        if (value == null || !value.matches("[a-zA-Z_][a-zA-Z0-9_]{0,63}")) {
            throw new IllegalArgumentException("非法标识符: " + value);
        }
    }

    private static boolean detectH2(DataSource dataSource) {
        try (var connection = dataSource.getConnection()) {
            return connection.getMetaData().getDatabaseProductName()
                    .toLowerCase(Locale.ROOT).contains("h2");
        } catch (SQLException e) {
            return false;
        }
    }
}
