package com.datamine.dialect;

import static com.datamine.dialect.TestTables.col;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.data.Values;
import com.datamine.dialect.data.Watermarks;
import com.datamine.dialect.jdbc.JdbcUrls;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

class SqlBuilderTest {

    private final List<ColumnMeta> cols = List.of(
            col("ID", 1, Types.INTEGER, "int", 10, 0, false, null, false),
            col("SHAPE", 2, Types.VARBINARY, "geometry", null, null, true, null, false));

    @Test
    void selectsPerEngine() {
        Dialect ms = Dialects.of(DatabaseType.SQLSERVER);
        List<CanonicalType> types = cols.stream().map(ms::toCanonical).toList();
        assertThat(SqlBuilder.select(ms, "dbo", "Shapes", cols, types, "ID > 5", List.of("ID"), 10))
                .isEqualTo(
                        "SELECT TOP (10) t.[ID], t.[SHAPE].ToString() FROM [dbo].[Shapes] t WHERE ID > 5 ORDER BY t.[ID]");
        Dialect pg = Dialects.of(DatabaseType.POSTGRESQL);
        List<ColumnMeta> pgCols = List.of(col("id", 1, Types.INTEGER, "int4", 10, 0, false, null, false));
        assertThat(SqlBuilder.select(
                        pg,
                        "public",
                        "t1",
                        pgCols,
                        pgCols.stream().map(pg::toCanonical).toList(),
                        null,
                        List.of(),
                        5))
                .isEqualTo("SELECT t.\"id\" FROM \"public\".\"t1\" t LIMIT 5");
        assertThat(SqlBuilder.count(ms, "dbo", "Shapes", null)).isEqualTo("SELECT COUNT_BIG(*) FROM [dbo].[Shapes] t");
        assertThat(SqlBuilder.insert(pg, "public", "t1", List.of("a", "b")))
                .isEqualTo("INSERT INTO \"public\".\"t1\" (\"a\", \"b\") VALUES (?, ?)");
    }

    @Test
    void keyLookups() {
        Dialect pg = Dialects.of(DatabaseType.POSTGRESQL);
        Dialect ms = Dialects.of(DatabaseType.SQLSERVER);
        assertThat(SqlBuilder.keyIn(pg, List.of("id"), 3)).isEqualTo("t.\"id\" IN (?, ?, ?)");
        assertThat(SqlBuilder.keyIn(ms, List.of("A", "B"), 2))
                .isEqualTo("(t.[A] = ? AND t.[B] = ?) OR (t.[A] = ? AND t.[B] = ?)");
        assertThat(SqlBuilder.select(
                        pg,
                        "public",
                        "t1",
                        List.of(col("id", 1, Types.INTEGER, "int4", 10, 0, false, null, false)),
                        List.of(CanonicalType.of(CanonicalKind.INTEGER)),
                        SqlBuilder.keyIn(pg, List.of("id"), 2),
                        List.of(),
                        null))
                .isEqualTo("SELECT t.\"id\" FROM \"public\".\"t1\" t WHERE t.\"id\" IN (?, ?)");
        assertThatThrownBy(() -> SqlBuilder.keyIn(pg, List.of(), 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SqlBuilder.keyIn(pg, List.of("id"), 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void upsertAndIncrementalStatements() {
        Dialect pg = Dialects.of(DatabaseType.POSTGRESQL);
        assertThat(SqlBuilder.update(pg, "public", "t1", List.of("a", "b"), List.of("id")))
                .isEqualTo("UPDATE \"public\".\"t1\" SET \"a\" = ?, \"b\" = ? WHERE \"id\" = ?");
        assertThat(SqlBuilder.exists(pg, "public", "t1", List.of("k1", "k2")))
                .isEqualTo("SELECT 1 FROM \"public\".\"t1\" t WHERE t.\"k1\" = ? AND t.\"k2\" = ?");
        assertThatThrownBy(() -> SqlBuilder.update(pg, "public", "t1", List.of(), List.of("id")))
                .isInstanceOf(IllegalArgumentException.class);

        Dialect ms = Dialects.of(DatabaseType.SQLSERVER);
        assertThat(SqlBuilder.max(ms, "dbo", "Orders", "UpdatedAt", "(Region = 'EU')"))
                .isEqualTo("SELECT MAX(t.[UpdatedAt]) FROM [dbo].[Orders] t WHERE (Region = 'EU')");
        assertThat(SqlBuilder.window(pg, "updated_at", false, false))
                .isEqualTo("(t.\"updated_at\" <= ? OR t.\"updated_at\" IS NULL)");
        assertThat(SqlBuilder.window(pg, "id", true, false)).isEqualTo("t.\"id\" > ? AND t.\"id\" <= ?");
        assertThat(SqlBuilder.window(pg, "id", true, true)).isEqualTo("t.\"id\" >= ? AND t.\"id\" <= ?");
        assertThat(SqlBuilder.and("(a = 1)", "b > 2")).isEqualTo("((a = 1)) AND (b > 2)");
        assertThat(SqlBuilder.and(null, " b > 2 ")).isEqualTo("b > 2");
        assertThat(SqlBuilder.and(" ", null)).isNull();
    }

    @Test
    void highWaterMarks() {
        assertThat(Watermarks.encode(new BigDecimal("12.500"))).isEqualTo("12.5");
        assertThat(Watermarks.encode(42L)).isEqualTo("42");
        assertThat(Watermarks.encode(Timestamp.valueOf("2026-12-17 10:15:30.123456")))
                .isEqualTo("2026-12-17T10:15:30.123456");
        assertThat(Watermarks.encode(java.sql.Date.valueOf("2026-12-17"))).isEqualTo("2026-12-17");
        assertThat(Watermarks.encode(OffsetDateTime.parse("2026-12-17T10:15:30+05:30")))
                .isEqualTo("2026-12-17T10:15:30+05:30");
        assertThatThrownBy(() -> Watermarks.encode("text")).isInstanceOf(IllegalArgumentException.class);

        // compared as values, not as text
        assertThat(Watermarks.advance("9", "10", CanonicalKind.BIGINT)).isEqualTo("10");
        assertThat(Watermarks.advance("10", "9", CanonicalKind.BIGINT)).isEqualTo("10");
        assertThat(Watermarks.advance(null, "5", CanonicalKind.INTEGER)).isEqualTo("5");
        assertThat(Watermarks.advance("5", null, CanonicalKind.INTEGER)).isEqualTo("5");
        assertThat(Watermarks.compare("2026-12-17T10:00+05:30", "2026-12-17T05:00Z", CanonicalKind.TIMESTAMP_TZ))
                .isNegative();
        assertThat(Watermarks.decode("2026-12-17T10:15", CanonicalKind.TIMESTAMP))
                .isEqualTo(LocalDateTime.of(2026, 12, 17, 10, 15));
        assertThat(Watermarks.decode("2026-12-17", CanonicalKind.DATE)).isEqualTo(LocalDate.of(2026, 12, 17));
        assertThatThrownBy(() -> Watermarks.decode("abc", CanonicalKind.INTEGER))
                .hasMessageContaining("reset it");
        assertThat(Watermarks.supports(CanonicalKind.VARCHAR)).isFalse();
        assertThat(Watermarks.supports(CanonicalKind.TIMESTAMP)).isTrue();
    }

    @Test
    void jdbcUrls() {
        assertThat(JdbcUrls.build(new ConnectionSpec(
                        DatabaseType.ORACLE, "db", null, "FREEPDB1", "u", "p", false, null, null, Map.of())))
                .isEqualTo("jdbc:oracle:thin:@//db:1521/FREEPDB1");
        assertThat(JdbcUrls.build(new ConnectionSpec(
                        DatabaseType.ORACLE, "db", 1521, "ORCL", "u", "p", false, "SID", null, Map.of())))
                .isEqualTo("jdbc:oracle:thin:@db:1521:ORCL");
        assertThat(JdbcUrls.build(new ConnectionSpec(
                        DatabaseType.SQLSERVER, "db", null, "sales", "u", "p", true, null, null, Map.of())))
                .isEqualTo("jdbc:sqlserver://db:1433;databaseName=sales;encrypt=true;trustServerCertificate=true");
        assertThat(JdbcUrls.build(new ConnectionSpec(
                        DatabaseType.DB2, "db", null, "SAMPLE", "u", "p", false, null, null, Map.of())))
                .isEqualTo("jdbc:db2://db:50000/SAMPLE");
        assertThat(JdbcUrls.build(new ConnectionSpec(
                        DatabaseType.POSTGRESQL,
                        "db",
                        5433,
                        "app",
                        "u",
                        "p",
                        false,
                        null,
                        "jdbc:postgresql://x/y",
                        Map.of())))
                .isEqualTo("jdbc:postgresql://x/y");
    }

    @Test
    void valueConversions() {
        assertThat(Values.toBoolean("yes")).isTrue();
        assertThat(Values.toBigDecimal("1_000")).isEqualTo(new BigDecimal("1000"));
        assertThat(Values.toTimestamp("2024-01-02 03:04:05")).isEqualTo(Timestamp.valueOf("2024-01-02 03:04:05"));
        assertThat(Values.asString(Timestamp.valueOf("2024-01-02 03:04:00"))).isEqualTo("2024-01-02 03:04:00");
        assertThat(Values.asString(new byte[] {1, (byte) 0xAB})).isEqualTo("0x01AB");
    }
}
