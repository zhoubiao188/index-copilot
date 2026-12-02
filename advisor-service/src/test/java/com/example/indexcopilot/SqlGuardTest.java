package com.example.indexcopilot;

import com.example.indexcopilot.api.DemoData;
import com.example.indexcopilot.guard.QueryShape;
import com.example.indexcopilot.guard.SqlGuard;
import com.example.indexcopilot.guard.SqlGuardException;
import com.example.indexcopilot.schema.ColumnInfo;
import com.example.indexcopilot.schema.IndexInfo;
import com.example.indexcopilot.schema.TableSchema;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqlGuardTest {

    private final TableSchema schema = new TableSchema(
            "orders",
            List.of(
                    new ColumnInfo("id", "BIGINT"),
                    new ColumnInfo("tenant_id", "BIGINT"),
                    new ColumnInfo("user_id", "BIGINT"),
                    new ColumnInfo("status", "VARCHAR"),
                    new ColumnInfo("channel", "VARCHAR"),
                    new ColumnInfo("amount", "DECIMAL"),
                    new ColumnInfo("created_at", "TIMESTAMP"),
                    new ColumnInfo("updated_at", "TIMESTAMP"),
                    new ColumnInfo("remark", "VARCHAR")
            ),
            List.of(new IndexInfo("idx_orders_user_id", List.of("user_id"), false))
    );

    private final SqlGuard guard = new SqlGuard();

    @Test
    void acceptsDemoQueryAndExtractsShape() {
        QueryShape shape = guard.validate(DemoData.DEMO_SQL, schema);

        assertThat(shape.table()).isEqualTo("orders");
        assertThat(shape.equalityColumns()).containsExactly("tenant_id", "status");
        assertThat(shape.rangeColumns()).containsExactly("created_at");
        assertThat(shape.orderByColumn()).isEqualTo("created_at");
        assertThat(shape.orderByDesc()).isTrue();
        assertThat(shape.selectedColumns()).containsExactly("id", "user_id", "amount", "created_at");
    }

    @Test
    void acceptsTrailingSemicolon() {
        QueryShape shape = guard.validate("SELECT id FROM orders WHERE tenant_id = 1;", schema);
        assertThat(shape.table()).isEqualTo("orders");
    }

    @Test
    void rejectsWriteStatements() {
        assertThatThrownBy(() -> guard.validate("UPDATE orders SET status = 'PAID' WHERE id = 1", schema))
                .isInstanceOf(SqlGuardException.class)
                .hasMessageContaining("SELECT");
    }

    @Test
    void rejectsMultipleStatements() {
        assertThatThrownBy(() -> guard.validate(
                "SELECT id FROM orders; DELETE FROM orders", schema))
                .isInstanceOf(SqlGuardException.class)
                .hasMessageContaining("单条语句");
    }

    @Test
    void rejectsComments() {
        assertThatThrownBy(() -> guard.validate(
                "SELECT id FROM orders -- drop table", schema))
                .isInstanceOf(SqlGuardException.class)
                .hasMessageContaining("注释");
    }

    @Test
    void rejectsSubquery() {
        assertThatThrownBy(() -> guard.validate(
                "SELECT id FROM orders WHERE tenant_id IN (SELECT tenant_id FROM orders)", schema))
                .isInstanceOf(SqlGuardException.class)
                .hasMessageContaining("子查询");
    }

    @Test
    void rejectsJoin() {
        assertThatThrownBy(() -> guard.validate(
                "SELECT o.id FROM orders o JOIN orders x ON o.id = x.id", schema))
                .isInstanceOf(SqlGuardException.class)
                .hasMessageContaining("JOIN");
    }

    @Test
    void rejectsOrCondition() {
        assertThatThrownBy(() -> guard.validate(
                "SELECT id FROM orders WHERE tenant_id = 1 OR tenant_id = 2", schema))
                .isInstanceOf(SqlGuardException.class)
                .hasMessageContaining("OR");
    }

    @Test
    void rejectsUnknownColumn() {
        assertThatThrownBy(() -> guard.validate(
                "SELECT id FROM orders WHERE not_a_column = 1", schema))
                .isInstanceOf(SqlGuardException.class)
                .hasMessageContaining("未知列");
    }

    @Test
    void rejectsGroupBy() {
        assertThatThrownBy(() -> guard.validate(
                "SELECT status FROM orders WHERE tenant_id = 1 GROUP BY status", schema))
                .isInstanceOf(SqlGuardException.class)
                .hasMessageContaining("GROUP BY");
    }

    @Test
    void supportsInOperatorAsEquality() {
        QueryShape shape = guard.validate(
                "SELECT id FROM orders WHERE tenant_id = 1 AND status IN ('PAID', 'SHIPPED')", schema);
        assertThat(shape.equalityColumns()).containsExactly("tenant_id", "status");
    }

    @Test
    void ignoresAndInsideStringLiteral() {
        QueryShape shape = guard.validate(
                "SELECT id FROM orders WHERE remark = 'a and b' AND tenant_id = 1", schema);
        assertThat(shape.equalityColumns()).containsExactly("remark", "tenant_id");
    }
}
