package com.datamine.dialect;

import static com.datamine.dialect.TestTables.col;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.dialect.types.MappedType;
import com.datamine.dialect.types.TypeMapper;
import com.datamine.dialect.types.TypeMappingRule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.sql.Types;
import java.util.List;

class TypeMappingTest {

    private static MappedType map(DatabaseType from, DatabaseType to, ColumnMeta column) {
        return new TypeMapper(Dialects.of(from), Dialects.of(to), List.of()).map(column);
    }

    @ParameterizedTest(name = "Oracle {0}({1},{2}) -> PostgreSQL {3}")
    @CsvSource({
        "NUMBER, 1, 0, SMALLINT",
        "NUMBER, 9, 0, INTEGER",
        "NUMBER, 18, 0, BIGINT",
        "NUMBER, 38, 0, NUMERIC(38)",
        "NUMBER, 10, 2, 'NUMERIC(10,2)'",
        "NUMBER, 0, -127, NUMERIC",
        "VARCHAR2, 100, 0, VARCHAR(100)",
        "CLOB, 0, 0, TEXT",
        "DATE, 7, 0, TIMESTAMP(0)",
        "RAW, 16, 0, BYTEA",
        "BINARY_DOUBLE, 8, 0, DOUBLE PRECISION"
    })
    void oracleToPostgres(String type, int size, int scale, String expected) {
        assertThat(map(
                                DatabaseType.ORACLE,
                                DatabaseType.POSTGRESQL,
                                col("C", 1, Types.OTHER, type, size, scale, true, null, false))
                        .definition())
                .isEqualTo(expected);
    }

    @Test
    void oracleDateStaysDateOnOracleButBecomesDatetime2OnSqlServer() {
        ColumnMeta date = col("D", 1, Types.TIMESTAMP, "DATE", 7, null, true, null, false);
        assertThat(map(DatabaseType.ORACLE, DatabaseType.ORACLE, date).definition())
                .isEqualTo("DATE");
        assertThat(map(DatabaseType.ORACLE, DatabaseType.SQLSERVER, date).definition())
                .isEqualTo("DATETIME2(0)");
        assertThat(map(DatabaseType.ORACLE, DatabaseType.DB2, date).definition())
                .isEqualTo("TIMESTAMP(0)");
    }

    @Test
    void sqlServerTypesToOtherEngines() {
        ColumnMeta bit = col("B", 1, Types.BIT, "bit", 1, null, true, null, false);
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.ORACLE, bit).definition())
                .isEqualTo("NUMBER(1)");
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.POSTGRESQL, bit).definition())
                .isEqualTo("BOOLEAN");
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.DB2, bit).definition())
                .isEqualTo("BOOLEAN");

        ColumnMeta varcharMax = col("V", 1, Types.VARCHAR, "varchar", 2147483647, null, true, null, false);
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.DB2, varcharMax).definition())
                .isEqualTo("CLOB(1G)");
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.SQLSERVER, varcharMax)
                        .definition())
                .isEqualTo("NVARCHAR(MAX)");

        ColumnMeta identity = col("ID", 1, Types.INTEGER, "int identity", 10, 0, false, null, true);
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.POSTGRESQL, identity)
                        .definition())
                .isEqualTo("INTEGER");

        ColumnMeta guid = col("G", 1, Types.CHAR, "uniqueidentifier", 36, null, true, null, false);
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.POSTGRESQL, guid).definition())
                .isEqualTo("UUID");
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.ORACLE, guid).definition())
                .isEqualTo("VARCHAR2(36 CHAR)");
    }

    @Test
    void textIsAlwaysUnicodeOnSqlServer() {
        ColumnMeta varchar = col("V", 1, Types.VARCHAR, "varchar", 80, null, true, null, false);
        for (DatabaseType source : DatabaseType.values()) {
            assertThat(map(source, DatabaseType.SQLSERVER, varchar).definition())
                    .as("VARCHAR(80) from %s", source)
                    .isEqualTo("NVARCHAR(80)");
        }
        ColumnMeta msChar = col("C", 1, Types.CHAR, "char", 10, null, true, null, false);
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.SQLSERVER, msChar).definition())
                .isEqualTo("NCHAR(10)");
        ColumnMeta msVarchar8000 = col("V", 1, Types.VARCHAR, "varchar", 8000, null, true, null, false);
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.SQLSERVER, msVarchar8000)
                        .definition())
                .isEqualTo("NVARCHAR(MAX)");
        ColumnMeta msText = col("T", 1, Types.LONGVARCHAR, "text", 2147483647, null, true, null, false);
        assertThat(map(DatabaseType.SQLSERVER, DatabaseType.SQLSERVER, msText).definition())
                .isEqualTo("NVARCHAR(MAX)");
    }

    @Test
    void db2TextLengthsCountCharactersForOtherEngines() {
        ColumnMeta pgVarchar = col("V", 1, Types.VARCHAR, "varchar", 100, null, true, null, false);
        assertThat(map(DatabaseType.POSTGRESQL, DatabaseType.DB2, pgVarchar).definition())
                .isEqualTo("VARCHAR(100 CODEUNITS32)");
        ColumnMeta pgChar = col("C", 1, Types.CHAR, "bpchar", 10, null, true, null, false);
        assertThat(map(DatabaseType.POSTGRESQL, DatabaseType.DB2, pgChar).definition())
                .isEqualTo("CHAR(10 CODEUNITS32)");
        ColumnMeta pgChar100 = col("C", 1, Types.CHAR, "bpchar", 100, null, true, null, false);
        assertThat(map(DatabaseType.POSTGRESQL, DatabaseType.DB2, pgChar100).definition())
                .isEqualTo("VARCHAR(100 CODEUNITS32)");
        ColumnMeta oraVarchar = col("V", 1, Types.VARCHAR, "VARCHAR2", 4000, null, true, null, false);
        assertThat(map(DatabaseType.ORACLE, DatabaseType.DB2, oraVarchar).definition())
                .isEqualTo("VARCHAR(4000 CODEUNITS32)");
        ColumnMeta pgLong = col("V", 1, Types.VARCHAR, "varchar", 10000, null, true, null, false);
        assertThat(map(DatabaseType.POSTGRESQL, DatabaseType.DB2, pgLong).definition())
                .isEqualTo("CLOB(1G)");

        ColumnMeta db2Varchar = col("V", 1, Types.VARCHAR, "VARCHAR", 100, null, true, null, false);
        assertThat(map(DatabaseType.DB2, DatabaseType.DB2, db2Varchar).definition())
                .isEqualTo("VARCHAR(100)");
        ColumnMeta db2Char = col("C", 1, Types.CHAR, "CHAR", 10, null, true, null, false);
        assertThat(map(DatabaseType.DB2, DatabaseType.DB2, db2Char).definition())
                .isEqualTo("CHAR(10)");
    }

    @Test
    void lossyMappingsAreFlagged() {
        ColumnMeta unbounded = col("N", 1, Types.NUMERIC, "NUMBER", 0, -127, true, null, false);
        MappedType ms = map(DatabaseType.ORACLE, DatabaseType.SQLSERVER, unbounded);
        assertThat(ms.definition()).isEqualTo("DECIMAL(38,10)");
        assertThat(ms.lossy()).isTrue();
        assertThat(map(DatabaseType.ORACLE, DatabaseType.DB2, unbounded).definition())
                .isEqualTo("DECFLOAT(34)");

        ColumnMeta tstz = col("T", 1, Types.TIMESTAMP, "timestamptz", 35, 6, true, null, false);
        assertThat(map(DatabaseType.POSTGRESQL, DatabaseType.DB2, tstz).lossy()).isTrue();
        assertThat(map(DatabaseType.POSTGRESQL, DatabaseType.ORACLE, tstz).definition())
                .isEqualTo("TIMESTAMP(6) WITH TIME ZONE");
    }

    @Test
    void db2SpecificTypes() {
        assertThat(map(
                                DatabaseType.DB2,
                                DatabaseType.POSTGRESQL,
                                col("G", 1, Types.NCHAR, "GRAPHIC", 10, null, true, null, false))
                        .definition())
                .isEqualTo("CHAR(10)");
        assertThat(map(
                                DatabaseType.DB2,
                                DatabaseType.SQLSERVER,
                                col("B", 1, Types.BINARY, "CHAR () FOR BIT DATA", 16, null, true, null, false))
                        .definition())
                .isEqualTo("BINARY(16)");
        assertThat(map(
                                DatabaseType.POSTGRESQL,
                                DatabaseType.DB2,
                                col("N", 1, Types.NUMERIC, "numeric", 40, 2, true, null, false))
                        .definition())
                .isEqualTo("DECFLOAT(34)");
    }

    @Test
    void customRuleWins() {
        TypeMapper mapper = new TypeMapper(
                Dialects.of(DatabaseType.ORACLE),
                Dialects.of(DatabaseType.POSTGRESQL),
                List.of(new TypeMappingRule(DatabaseType.ORACLE, "number", null, "NUMERIC({precision},{scale})")));
        MappedType mapped = mapper.map(col("N", 1, Types.NUMERIC, "NUMBER", 10, 0, true, null, false));
        assertThat(mapped.definition()).isEqualTo("NUMERIC(10,0)");
        assertThat(mapped.ruleApplied()).isTrue();
    }

    @Test
    void everySampleTypeMapsToEveryEngine() {
        for (DatabaseType from : DatabaseType.values()) {
            for (Dialect.SampleType sample : Dialects.of(from).sampleTypes()) {
                for (DatabaseType to : DatabaseType.values()) {
                    MappedType mapped = map(from, to, sample.column());
                    assertThat(mapped.definition())
                            .as("%s %s -> %s", from, sample.label(), to)
                            .isNotBlank();
                }
            }
        }
    }

    @Test
    void portableTypeSyntax() {
        assertThat(CanonicalType.parse("varchar(200)")).isEqualTo(CanonicalType.sized(CanonicalKind.VARCHAR, 200));
        assertThat(CanonicalType.parse("DECIMAL(12, 2)").display()).isEqualTo("DECIMAL(12,2)");
        assertThat(CanonicalType.parse("timestamp").kind()).isEqualTo(CanonicalKind.TIMESTAMP);
        assertThat(CanonicalType.parse("int").kind()).isEqualTo(CanonicalKind.INTEGER);
        assertThatThrownBy(() -> CanonicalType.parse("WHATEVER(3)")).isInstanceOf(IllegalArgumentException.class);
    }
}
