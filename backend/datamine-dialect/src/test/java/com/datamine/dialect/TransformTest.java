package com.datamine.dialect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.dialect.ddl.DdlGenerator;
import com.datamine.dialect.ddl.DdlOptions;
import com.datamine.dialect.ddl.NameCase;
import com.datamine.dialect.ddl.NameMapper;
import com.datamine.dialect.ddl.TableModelBuilder;
import com.datamine.dialect.ddl.TargetTable;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.transform.ColumnMappingSpec;
import com.datamine.dialect.transform.ComputedColumnSpec;
import com.datamine.dialect.transform.RowTransformer;
import com.datamine.dialect.transform.TransformException;
import com.datamine.dialect.transform.TransformSpec;
import com.datamine.dialect.transform.TransformType;
import com.datamine.dialect.transform.Transforms;
import com.datamine.dialect.types.TypeMapper;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;

class TransformTest {

    private static TransformSpec t(String type) {
        return TransformSpec.of(type);
    }

    private static TransformSpec with(
            String type,
            String value,
            String find,
            String replace,
            Boolean regex,
            Integer start,
            Integer length,
            String side,
            String padChar,
            Integer keepFirst,
            Integer keepLast,
            String maskChar,
            String salt,
            Integer scale,
            String operator,
            String operand,
            String pattern,
            String outputType,
            String trueValues,
            Map<String, String> mapping,
            String defaultValue) {
        return new TransformSpec(
                type,
                value,
                find,
                replace,
                regex,
                start,
                length,
                side,
                padChar,
                keepFirst,
                keepLast,
                maskChar,
                salt,
                scale,
                operator,
                operand,
                pattern,
                outputType,
                trueValues,
                null,
                null,
                mapping,
                defaultValue);
    }

    private static Object run(TransformSpec spec, Object value) {
        return Transforms.compile(spec).apply(value);
    }

    @Test
    void catalogueHas23Transforms() {
        assertThat(TransformType.values()).hasSize(23);
    }

    @Test
    void textTransforms() {
        assertThat(run(t("TRIM"), "  hi  ")).isEqualTo("hi");
        assertThat(run(t("UPPERCASE"), "abc")).isEqualTo("ABC");
        assertThat(run(t("LOWERCASE"), "ABC")).isEqualTo("abc");
        assertThat(run(t("CAPITALIZE"), "jOHN o'neil-smith")).isEqualTo("John O'neil-Smith");
        assertThat(run(
                        with(
                                "REPLACE", null, "-", "", null, null, null, null, null, null, null, null, null, null,
                                null, null, null, null, null, null, null),
                        "12-34"))
                .isEqualTo("1234");
        assertThat(run(
                        with(
                                "REPLACE", null, "\\d", "#", true, null, null, null, null, null, null, null, null, null,
                                null, null, null, null, null, null, null),
                        "a1b2"))
                .isEqualTo("a#b#");
        assertThat(run(
                        with(
                                "SUBSTRING",
                                null,
                                null,
                                null,
                                null,
                                2,
                                3,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null),
                        "abcdef"))
                .isEqualTo("bcd");
        assertThat(run(
                        with(
                                "TRUNCATE",
                                null,
                                null,
                                null,
                                null,
                                null,
                                3,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null),
                        "abcdef"))
                .isEqualTo("abc");
        assertThat(run(
                        with(
                                "PAD", null, null, null, null, null, 5, "LEFT", "0", null, null, null, null, null, null,
                                null, null, null, null, null, null),
                        42))
                .isEqualTo("00042");
        assertThat(run(t("UPPERCASE"), 42)).isEqualTo(42);
    }

    @Test
    void nullHandlingAndValues() {
        assertThat(run(t("EMPTY_TO_NULL"), "  ")).isNull();
        assertThat(run(
                        with(
                                "NULL_IF", "N/A", null, null, null, null, null, null, null, null, null, null, null,
                                null, null, null, null, null, null, null, null),
                        "N/A"))
                .isNull();
        assertThat(run(
                        with(
                                "DEFAULT_IF_NULL",
                                "none",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null),
                        null))
                .isEqualTo("none");
        assertThat(run(
                        with(
                                "CONSTANT",
                                "X",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null),
                        "anything"))
                .isEqualTo("X");
        TransformSpec map = with(
                "MAP_VALUES",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                Map.of("A", "Active", "I", "Inactive"),
                "Unknown");
        assertThat(run(map, "A")).isEqualTo("Active");
        assertThat(run(map, "a")).isEqualTo("Active");
        assertThat(run(map, "Z")).isEqualTo("Unknown");
        assertThat(run(
                        with(
                                "MAP_VALUES",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                Map.of("true", "Y", "false", "N"),
                                null),
                        true))
                .isEqualTo("Y");
    }

    @Test
    void privacyTransforms() {
        assertThat(run(t("MASK"), "4111111111111234")).isEqualTo("************1234");
        assertThat(run(
                        with(
                                "MASK", null, null, null, null, null, null, null, null, 1, 0, "#", null, null, null,
                                null, null, null, null, null, null),
                        "secret"))
                .isEqualTo("s#####");
        assertThat((String) run(t("HASH"), "hello"))
                .isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824");
    }

    @Test
    void numberTransforms() {
        assertThat(run(
                        with(
                                "ROUND", null, null, null, null, null, null, null, null, null, null, null, null, 1,
                                null, null, null, null, null, null, null),
                        new BigDecimal("2.35")))
                .isEqualTo(new BigDecimal("2.4"));
        assertThat(run(
                        with(
                                "MATH",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                "MULTIPLY",
                                "100",
                                null,
                                null,
                                null,
                                null,
                                null),
                        1.5))
                .isEqualTo(new BigDecimal("150.0"));
        assertThat(run(t("TO_NUMBER"), " 12.50 ")).isEqualTo(new BigDecimal("12.50"));
        assertThatThrownBy(() -> run(t("TO_NUMBER"), "abc")).hasMessageContaining("not a number");
        assertThatThrownBy(() -> Transforms.compile(with(
                        "MATH", null, null, null, null, null, null, null, null, null, null, null, null, null, "DIVIDE",
                        "0", null, null, null, null, null)))
                .hasMessageContaining("divide by zero");
    }

    @Test
    void dateAndTypeTransforms() {
        Timestamp ts = Timestamp.valueOf("2024-03-05 14:30:00");
        assertThat(run(
                        with(
                                "FORMAT_DATE",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                "dd/MM/yyyy",
                                null,
                                null,
                                null,
                                null),
                        ts))
                .isEqualTo("05/03/2024");
        assertThat(run(
                        with(
                                "PARSE_DATE",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                "dd/MM/yyyy",
                                "DATE",
                                null,
                                null,
                                null),
                        "05/03/2024"))
                .isEqualTo(Date.valueOf("2024-03-05"));
        assertThatThrownBy(() -> run(
                        with(
                                "PARSE_DATE",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                "dd/MM/yyyy",
                                "DATE",
                                null,
                                null,
                                null),
                        "31/02/2024"))
                .isInstanceOf(TransformException.class)
                .hasMessageContaining("does not match dd/MM/yyyy");
        TransformSpec shift = new TransformSpec(
                "SHIFT_TIMEZONE",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "UTC",
                "Asia/Kolkata",
                null,
                null);
        assertThat(run(shift, ts)).isEqualTo(Timestamp.valueOf("2024-03-05 20:00:00"));
        assertThat(run(t("TO_STRING"), new BigDecimal("1.50"))).isEqualTo("1.50");
        assertThat(run(t("TO_BOOLEAN"), "y")).isEqualTo(true);
        assertThat(run(t("TO_BOOLEAN"), "N")).isEqualTo(false);
    }

    @Test
    void rowTransformerRenamesDropsTransformsAndComputes() {
        TableMeta employees = TestTables.oracleEmployees();
        TypeMapper types =
                new TypeMapper(Dialects.of(DatabaseType.ORACLE), Dialects.of(DatabaseType.POSTGRESQL), List.of());
        NameMapper names = new NameMapper(Dialects.of(DatabaseType.POSTGRESQL), NameCase.TARGET_DEFAULT);
        RowTransformer rows = new RowTransformer(
                employees.columns(),
                types::canonical,
                names::column,
                List.of(
                        new ColumnMappingSpec(
                                "EMAIL", "email_address", true, "VARCHAR(320)", List.of(t("TRIM"), t("LOWERCASE"))),
                        new ColumnMappingSpec("ACTIVE_FLAG", "is_active", true, null, List.of(t("TO_BOOLEAN"))),
                        new ColumnMappingSpec("NOTES", null, false, null, null)),
                List.of(
                        new ComputedColumnSpec("full_name", "VARCHAR(200)", "TEMPLATE", "{FIRST_NAME} {last_name}"),
                        new ComputedColumnSpec("source_system", null, "CONSTANT", "HR")));

        assertThat(rows.readColumns()).extracting(c -> c.name()).doesNotContain("NOTES");
        assertThat(rows.outputColumns())
                .extracting(RowTransformer.OutputColumn::name)
                .containsExactly(
                        "id",
                        "first_name",
                        "last_name",
                        "email_address",
                        "salary",
                        "is_active",
                        "hired",
                        "dept_id",
                        "full_name",
                        "source_system");

        Object[] in = {
            1,
            "Ann",
            "Lee",
            "  Ann.Lee@X.io ",
            new BigDecimal("10.00"),
            "Y",
            Timestamp.valueOf("2020-01-01 00:00:00"),
            7
        };
        Object[] out = rows.apply(in);
        assertThat(out[3]).isEqualTo("ann.lee@x.io");
        assertThat(out[5]).isEqualTo(true);
        assertThat(out[8]).isEqualTo("Ann Lee");
        assertThat(out[9]).isEqualTo("HR");

        TableModelBuilder builder = new TableModelBuilder(types, names, DdlOptions.all());
        TargetTable table = builder.build(employees, "public", "staff", rows, null);
        String create = new DdlGenerator(Dialects.of(DatabaseType.POSTGRESQL)).createTable(table);
        assertThat(create)
                .contains("\"public\".\"staff\"")
                .contains("\"email_address\" VARCHAR(320)")
                .contains("\"is_active\" BOOLEAN")
                .contains("\"full_name\" VARCHAR(200)")
                .doesNotContain("notes");
    }

    @Test
    void rowTransformerRejectsBadSettings() {
        TableMeta employees = TestTables.oracleEmployees();
        TypeMapper types =
                new TypeMapper(Dialects.of(DatabaseType.ORACLE), Dialects.of(DatabaseType.POSTGRESQL), List.of());
        assertThatThrownBy(() -> new RowTransformer(
                        employees.columns(),
                        types::canonical,
                        String::toLowerCase,
                        List.of(new ColumnMappingSpec("NOPE", null, true, null, null)),
                        null))
                .hasMessageContaining("does not exist");
        assertThatThrownBy(() -> new RowTransformer(
                        employees.columns(),
                        types::canonical,
                        String::toLowerCase,
                        null,
                        List.of(new ComputedColumnSpec("x", null, "TEMPLATE", "{MISSING}"))))
                .hasMessageContaining("unknown column {MISSING}");
        assertThatThrownBy(() -> new RowTransformer(
                        employees.columns(),
                        types::canonical,
                        String::toLowerCase,
                        List.of(new ColumnMappingSpec("EMAIL", null, true, null, List.of(t("FORMAT_DATE")))),
                        null))
                .hasMessageContaining("Pattern");
        assertThatThrownBy(() -> new RowTransformer(
                        employees.columns(),
                        types::canonical,
                        String::toLowerCase,
                        List.of(new ColumnMappingSpec("EMAIL", "id", true, null, null)),
                        null))
                .hasMessageContaining("appears twice");
    }
}
