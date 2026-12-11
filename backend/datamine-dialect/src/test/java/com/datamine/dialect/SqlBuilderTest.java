package com.datamine.dialect;

import static com.datamine.dialect.TestTables.col;
import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.data.Values;
import com.datamine.dialect.jdbc.JdbcUrls;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.types.CanonicalType;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.sql.Types;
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
