package com.datamine.migration.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.Dialects;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.OffsetDateTime;

class ValueComparatorTest {

    private final ValueComparator pgToPg = comparator(DatabaseType.POSTGRESQL, DatabaseType.POSTGRESQL);
    private final ValueComparator pgToOracle = comparator(DatabaseType.POSTGRESQL, DatabaseType.ORACLE);
    private final ValueComparator oracleToPg = comparator(DatabaseType.ORACLE, DatabaseType.POSTGRESQL);
    private final ValueComparator pgToSqlServer = comparator(DatabaseType.POSTGRESQL, DatabaseType.SQLSERVER);

    private static ValueComparator comparator(DatabaseType source, DatabaseType target) {
        return new ValueComparator(Dialects.of(source), Dialects.of(target));
    }

    /** As the comparer uses it: the expected value converted for the column, the target value as read. */
    private static boolean same(ValueComparator c, Object expected, Object actual, CanonicalType type) {
        return c.same(c.expected(expected, type, false), c.actual(actual, type), type);
    }

    @Test
    void numbersCompareByValue() {
        CanonicalType money = CanonicalType.decimal(10, 2);
        assertThat(same(pgToPg, new BigDecimal("1.50"), new BigDecimal("1.5"), money))
                .isTrue();
        assertThat(same(pgToPg, 42, 42L, CanonicalType.of(CanonicalKind.INTEGER)))
                .isTrue();
        assertThat(same(pgToPg, new BigDecimal("42"), (short) 42, CanonicalType.of(CanonicalKind.SMALLINT)))
                .isTrue();
        assertThat(same(pgToPg, new BigDecimal("1.51"), new BigDecimal("1.5"), money))
                .isFalse();
        // the column keeps two decimals: the database rounded the value (half up, or half even)
        assertThat(same(pgToPg, new BigDecimal("1.225"), new BigDecimal("1.23"), money))
                .isTrue();
        assertThat(same(pgToPg, new BigDecimal("1.225"), new BigDecimal("1.22"), money))
                .isTrue();
        assertThat(same(pgToPg, new BigDecimal("1.225"), new BigDecimal("1.21"), money))
                .isFalse();
        // a boolean written into a number column (Oracle has no boolean before 23ai)
        assertThat(same(pgToOracle, true, new BigDecimal("1"), CanonicalType.decimal(1, 0)))
                .isTrue();
        assertThat(same(pgToPg, "Y", true, CanonicalType.of(CanonicalKind.BOOLEAN)))
                .isTrue();
        assertThatThrownBy(() -> pgToPg.expected("abc", CanonicalType.of(CanonicalKind.INTEGER), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void floatingPointWithinItsPrecision() {
        CanonicalType real = CanonicalType.of(CanonicalKind.REAL);
        CanonicalType dbl = CanonicalType.of(CanonicalKind.DOUBLE);
        assertThat(same(pgToPg, 0.1f, 0.1f, real)).isTrue();
        assertThat(same(pgToPg, new BigDecimal("0.1"), 0.1f, real)).isTrue();
        assertThat(same(pgToPg, 1.0, 1.0 + 1e-13, dbl)).isTrue();
        assertThat(same(pgToPg, 1.0, 1.000001, dbl)).isFalse();
        assertThat(same(pgToPg, Double.NaN, Double.NaN, dbl)).isTrue();
        assertThat(same(pgToPg, -0.0, 0.0, dbl)).isTrue();
        assertThat(same(pgToPg, Double.POSITIVE_INFINITY, Double.MAX_VALUE, dbl))
                .isFalse();
    }

    @Test
    void textPaddingEmptyStringsAndNulCharacters() {
        CanonicalType fixed = CanonicalType.sized(CanonicalKind.CHAR, 6);
        CanonicalType text = CanonicalType.sized(CanonicalKind.VARCHAR, 20);
        assertThat(same(pgToPg, "abc", "abc   ", fixed)).isTrue();
        assertThat(same(pgToPg, "abc", "abc ", text)).isFalse();
        assertThat(same(pgToPg, "Abc", "abc", text)).isFalse();
        assertThat(same(pgToPg, "", null, text)).isFalse();
        // Oracle stores '' as NULL, and a space in a NOT NULL column
        assertThat(pgToOracle.expected("", text, false)).isNull();
        assertThat(pgToOracle.expected("", text, true)).isEqualTo(" ");
        assertThat(same(pgToOracle, "", null, text)).isTrue();
        assertThat(oracleToPg.same(null, "", text)).isTrue();
        // PostgreSQL text cannot hold NUL: the writer drops it
        assertThat(pgToPg.expected("a\u0000b", text, false)).isEqualTo("ab");
        assertThat(same(pgToPg, new BigDecimal("1E+3"), "1000", text)).isTrue();
    }

    @Test
    void jsonByContent() {
        CanonicalType json = CanonicalType.of(CanonicalKind.JSON);
        assertThat(same(pgToPg, "{\"a\":1,\"b\":[1,2]}", "{\"b\": [1, 2], \"a\": 1}", json))
                .isTrue();
        assertThat(same(pgToPg, "{\"a\":1}", "{\"a\": 1.0}", json)).isTrue();
        assertThat(same(pgToPg, "{\"a\":1}", "{\"a\":2}", json)).isFalse();
        assertThat(same(pgToPg, "[1,2]", "[2,1]", json)).isFalse();
        assertThat(same(pgToPg, "not json ", "not json", json)).isTrue();
    }

    @Test
    void xmlByElements() {
        CanonicalType xml = CanonicalType.of(CanonicalKind.XML);
        assertThat(same(
                        pgToSqlServer,
                        "<?xml version=\"1.0\"?><a x=\"1\" y=\"2\"><b></b></a>",
                        "<a y='2' x='1'><b/></a>",
                        xml))
                .isTrue();
        assertThat(same(pgToPg, "<a>\n  <b>1</b>\n</a>", "<a><b>1</b></a>", xml))
                .isTrue();
        assertThat(same(pgToPg, "<a/><b/>", "<a></a><b></b>", xml)).isTrue();
        assertThat(same(pgToPg, "<a>1</a>", "<a>2</a>", xml)).isFalse();
        assertThat(same(pgToPg, "<a> 1</a>", "<a>1</a>", xml)).isFalse();
        // no DOCTYPE is read, so no entity can pull in a file
        assertThat(same(pgToPg, "<!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc/hostname\">]><a>&x;</a>", "<a></a>", xml))
                .isFalse();
    }

    @Test
    void bytesUuidsAndDates() {
        assertThat(same(
                        pgToPg,
                        new byte[] {1, 2},
                        new byte[] {1, 2, 0, 0},
                        CanonicalType.sized(CanonicalKind.BINARY, 4)))
                .isTrue();
        assertThat(same(
                        pgToPg,
                        new byte[] {1, 2},
                        new byte[] {1, 2, 0, 0},
                        CanonicalType.sized(CanonicalKind.VARBINARY, 4)))
                .isFalse();
        assertThat(same(
                        pgToPg,
                        "550E8400-E29B-41D4-A716-446655440000",
                        "550e8400-e29b-41d4-a716-446655440000",
                        CanonicalType.of(CanonicalKind.UUID)))
                .isTrue();
        assertThat(same(
                        pgToPg,
                        Timestamp.valueOf("2024-01-02 10:00:00"),
                        Date.valueOf("2024-01-02"),
                        CanonicalType.of(CanonicalKind.DATE)))
                .isTrue();
        assertThat(same(
                        pgToPg,
                        LocalDate.of(2024, 1, 2),
                        Date.valueOf("2024-01-03"),
                        CanonicalType.of(CanonicalKind.DATE)))
                .isFalse();
    }

    @Test
    void timesWithinTheColumnsPrecision() {
        Timestamp source = Timestamp.valueOf("2024-01-01 10:00:00.123456");
        CanonicalType micro = CanonicalType.temporal(CanonicalKind.TIMESTAMP, 6);
        CanonicalType milli = CanonicalType.temporal(CanonicalKind.TIMESTAMP, 3);
        CanonicalType datetime =
                CanonicalType.temporal(CanonicalKind.TIMESTAMP, 3).from(DatabaseType.SQLSERVER, "DATETIME");
        CanonicalType smalldatetime =
                CanonicalType.temporal(CanonicalKind.TIMESTAMP, 0).from(DatabaseType.SQLSERVER, "SMALLDATETIME");
        assertThat(same(pgToPg, source, Timestamp.valueOf("2024-01-01 10:00:00.123456"), micro))
                .isTrue();
        assertThat(same(pgToPg, source, Timestamp.valueOf("2024-01-01 10:00:00.123457"), micro))
                .isFalse();
        assertThat(same(pgToPg, source, Timestamp.valueOf("2024-01-01 10:00:00.123"), milli))
                .isTrue();
        assertThat(same(pgToPg, source, Timestamp.valueOf("2024-01-01 10:00:00.124"), milli))
                .isTrue();
        assertThat(same(pgToPg, source, Timestamp.valueOf("2024-01-01 10:00:00.125"), milli))
                .isFalse();
        // SQL Server datetime keeps 1/300 of a second
        assertThat(same(pgToSqlServer, source, Timestamp.valueOf("2024-01-01 10:00:00.123"), datetime))
                .isTrue();
        assertThat(same(pgToSqlServer, source, Timestamp.valueOf("2024-01-01 10:00:00.130"), datetime))
                .isFalse();
        assertThat(same(
                        pgToSqlServer,
                        Timestamp.valueOf("2024-01-01 10:00:29"),
                        Timestamp.valueOf("2024-01-01 10:00:00"),
                        smalldatetime))
                .isTrue();
        assertThat(same(
                        pgToSqlServer,
                        Timestamp.valueOf("2024-01-01 10:00:31"),
                        Timestamp.valueOf("2024-01-01 10:00:00"),
                        smalldatetime))
                .isFalse();
        // with an offset: the same instant
        CanonicalType tz = CanonicalType.temporal(CanonicalKind.TIMESTAMP_TZ, 6);
        assertThat(same(
                        pgToPg,
                        OffsetDateTime.parse("2024-01-01T10:00+02:00"),
                        OffsetDateTime.parse("2024-01-01T08:00Z"),
                        tz))
                .isTrue();
        assertThat(same(
                        pgToPg,
                        OffsetDateTime.parse("2024-01-01T10:00+02:00"),
                        OffsetDateTime.parse("2024-01-01T10:00Z"),
                        tz))
                .isFalse();
    }

    @Test
    void keysAndDisplay() {
        CanonicalType number = CanonicalType.decimal(10, 2);
        CanonicalType fixed = CanonicalType.sized(CanonicalKind.CHAR, 5);
        CanonicalType binary = CanonicalType.sized(CanonicalKind.BINARY, 4);
        assertThat(pgToPg.key(pgToPg.expected(new BigDecimal("1.50"), number, true), number))
                .isEqualTo(pgToPg.key(pgToPg.actual(new BigDecimal("1.5"), number), number));
        assertThat(pgToPg.key(pgToPg.actual(new BigDecimal("0.00"), number), number))
                .isEqualTo(pgToPg.key(BigDecimal.ZERO, number));
        assertThat(pgToPg.key("ab", fixed)).isEqualTo(pgToPg.key("ab   ", fixed));
        assertThat(pgToPg.key(new byte[] {7}, binary)).isEqualTo(pgToPg.key(new byte[] {7, 0, 0, 0}, binary));
        assertThat(pgToPg.key(null, fixed)).isEqualTo(pgToPg.key(null, binary));
        assertThat(pgToPg.sameKey("abc", "ABC", CanonicalType.sized(CanonicalKind.VARCHAR, 5)))
                .isTrue();

        assertThat(ValueComparator.display(null)).isNull();
        assertThat(ValueComparator.display(new byte[] {(byte) 0xAB, 1})).isEqualTo("0xAB01");
        assertThat(ValueComparator.display(new byte[40])).startsWith("0x0000").endsWith("… (40 bytes)");
        assertThat(ValueComparator.display("x".repeat(250))).hasSize(200 + "… (250 characters)".length());
        assertThat(ValueComparator.display(new BigDecimal("1E+3"))).isEqualTo("1000");
        assertThat(ValueComparator.display(Double.NaN)).isEqualTo("NaN");
    }
}
