package com.datamine.dialect;

import static com.datamine.dialect.TestTables.col;
import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.dialect.ddl.NameCase;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.ForeignKeyMeta;
import com.datamine.dialect.model.IndexMeta;
import com.datamine.dialect.model.PrimaryKeyMeta;
import com.datamine.dialect.model.ReferencingKey;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.sync.ExistingTable;
import com.datamine.dialect.sync.ExistingTableStrategy;
import com.datamine.dialect.sync.KeyStatement;
import com.datamine.dialect.sync.PlanAction;
import com.datamine.dialect.sync.SchemaPlan;
import com.datamine.dialect.sync.SyncOptions;
import com.datamine.dialect.sync.SyncPlanner;
import com.datamine.dialect.sync.TablePlan;
import com.datamine.dialect.sync.TargetStatus;
import com.datamine.dialect.types.TypeMappingRule;

import org.junit.jupiter.api.Test;

import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

class SyncPlannerTest {

    private static final Dialect PG = Dialects.of(DatabaseType.POSTGRESQL);

    // ------------------------------------------------------------------ PostgreSQL fixtures

    private static final ColumnMeta ID = col("id", 1, Types.INTEGER, "int4", 10, 0, false, null, true);
    private static final ColumnMeta NAME = col("name", 2, Types.VARCHAR, "varchar", 50, null, false, null, false);
    private static final ColumnMeta SALARY = col("salary", 3, Types.NUMERIC, "numeric", 10, 2, true, null, false);
    private static final ColumnMeta DEPT_ID = col("dept_id", 4, Types.INTEGER, "int4", 10, 0, true, null, false);

    private static TableMeta pgTable(String name, List<ColumnMeta> columns, List<ForeignKeyMeta> fks) {
        return new TableMeta(
                "app",
                name,
                "TABLE",
                null,
                columns,
                new PrimaryKeyMeta(name + "_pkey", List.of("id")),
                List.of(new IndexMeta("ix_" + name + "_name", false, List.of("name"), List.of(false))),
                fks);
    }

    private static TableMeta emp() {
        return pgTable(
                "emp",
                List.of(ID, NAME, SALARY, DEPT_ID),
                List.of(new ForeignKeyMeta(
                        "fk_emp_dept", List.of("dept_id"), "app", "dept", List.of("id"), "CASCADE")));
    }

    private static TableMeta dept() {
        return pgTable("dept", List.of(ID, NAME), List.of());
    }

    private static SchemaPlan plan(
            ExistingTableStrategy strategy, List<TableMeta> source, Map<String, ExistingTable> existing) {
        SyncOptions options = new SyncOptions(NameCase.TARGET_DEFAULT, true, true, true, true, true, strategy);
        return new SyncPlanner(PG, PG, List.of(), options).plan(source, "public", existing.keySet(), existing);
    }

    private static TablePlan table(SchemaPlan plan, String sourceName) {
        return plan.tables().stream()
                .filter(t -> t.sourceTable().equals(sourceName))
                .findFirst()
                .orElseThrow();
    }

    private static List<String> sql(List<KeyStatement> statements) {
        return statements.stream().map(KeyStatement::sql).toList();
    }

    // ------------------------------------------------------------------ tests

    @Test
    void keysReferencingADecimalIdentityGetItsBigintType() {
        // Oracle: an identity in plain NUMBER is stored as BIGINT on PostgreSQL; the NUMBER(19) column that
        // references it must be BIGINT too, or PostgreSQL refuses the foreign key ("incompatible types").
        Dialect ora = Dialects.of(DatabaseType.ORACLE);
        TableMeta orders = new TableMeta(
                "SHOP",
                "ORDERS",
                "TABLE",
                null,
                List.of(col("ID", 1, Types.NUMERIC, "NUMBER", 0, -127, false, null, true)),
                new PrimaryKeyMeta("PK_ORDERS", List.of("ID")),
                List.of(),
                List.of());
        TableMeta items = new TableMeta(
                "SHOP",
                "ORDER_ITEMS",
                "TABLE",
                null,
                List.of(
                        col("ORDER_ID", 1, Types.NUMERIC, "NUMBER", 19, 0, false, null, false),
                        col("LINE_TOTAL", 2, Types.NUMERIC, "NUMBER", 19, 0, true, null, false)),
                null,
                List.of(),
                List.of(new ForeignKeyMeta(
                        "FK_ITEMS_ORDER", List.of("ORDER_ID"), "SHOP", "ORDERS", List.of("ID"), "CASCADE")));
        SyncOptions options = SyncOptions.defaults();
        SchemaPlan plan =
                new SyncPlanner(ora, PG, List.of(), options).plan(List.of(items, orders), "public", Set.of(), Map.of());
        assertThat(table(plan, "ORDERS").columns().getFirst().targetType()).isEqualTo("BIGINT");
        TablePlan itemPlan = table(plan, "ORDER_ITEMS");
        assertThat(itemPlan.columns().get(0).targetType()).isEqualTo("BIGINT");
        assertThat(itemPlan.columns().get(0).warning()).contains("like the identity key it references");
        assertThat(itemPlan.columns().get(1).targetType()).isEqualTo("NUMERIC(19)"); // not a key: exact type kept
    }

    @Test
    void missingTablesAreCreatedWithIndexesAndTheirKeysComeLast() {
        SchemaPlan plan = plan(ExistingTableStrategy.ALTER_ADD_COLUMNS, List.of(emp(), dept()), Map.of());
        TablePlan emp = table(plan, "emp");
        assertThat(emp.targetStatus()).isEqualTo(TargetStatus.MISSING);
        assertThat(emp.action()).isEqualTo(PlanAction.CREATE);
        assertThat(emp.statements().getFirst()).startsWith("CREATE TABLE \"public\".\"emp\" (");
        assertThat(emp.statements()).anyMatch(s -> s.startsWith("CREATE INDEX \"ix_emp_name\""));
        assertThat(emp.columns().getFirst().identity()).isTrue();
        assertThat(emp.columns().getFirst().targetType()).isEqualTo("INTEGER");
        assertThat(emp.warnings()).isEmpty();
        assertThat(sql(plan.foreignKeys()))
                .containsExactly(
                        "ALTER TABLE \"public\".\"emp\" ADD CONSTRAINT \"fk_emp_dept\" FOREIGN KEY (\"dept_id\")"
                                + " REFERENCES \"public\".\"dept\" (\"id\") ON DELETE CASCADE");
        assertThat(plan.foreignKeyDrops()).isEmpty();
        assertThat(plan.count(PlanAction.CREATE)).isEqualTo(2);
        assertThat(plan.statementCount()).isEqualTo(5);
    }

    @Test
    void anIdenticalTableNeedsNothingButMissingKeysAreStillAdded() {
        Map<String, ExistingTable> existing = Map.of(
                "emp", new ExistingTable(pgTable("emp", List.of(ID, NAME, SALARY, DEPT_ID), List.of()), null),
                "dept", new ExistingTable(dept(), null));
        SchemaPlan plan = plan(ExistingTableStrategy.DROP_AND_CREATE, List.of(emp(), dept()), existing);
        TablePlan emp = table(plan, "emp");
        assertThat(emp.targetStatus()).isEqualTo(TargetStatus.EXISTS_MATCH);
        assertThat(emp.action())
                .as("a missing foreign key is never a reason to recreate")
                .isEqualTo(PlanAction.NONE);
        assertThat(emp.statements()).isEmpty();
        assertThat(emp.differences()).isEmpty();
        assertThat(plan.foreignKeys()).hasSize(1);

        // once the key exists too, nothing at all is left to do
        Map<String, ExistingTable> complete =
                Map.of("emp", new ExistingTable(emp(), null), "dept", new ExistingTable(dept(), null));
        SchemaPlan again = plan(ExistingTableStrategy.DROP_AND_CREATE, List.of(emp(), dept()), complete);
        assertThat(again.statementCount()).isZero();
    }

    @Test
    void missingColumnsAreAddedByDefaultAndOtherDifferencesAreReported() {
        ColumnMeta narrowName = col("name", 2, Types.VARCHAR, "varchar", 20, null, true, null, false);
        ColumnMeta legacy = col("legacy", 3, Types.VARCHAR, "varchar", 10, null, true, null, false);
        TableMeta old = pgTable("emp", List.of(ID, narrowName, legacy), List.of());
        SchemaPlan plan = plan(
                ExistingTableStrategy.ALTER_ADD_COLUMNS, List.of(emp()), Map.of("emp", new ExistingTable(old, null)));
        TablePlan emp = table(plan, "emp");
        assertThat(emp.targetStatus()).isEqualTo(TargetStatus.EXISTS_DIFF);
        assertThat(emp.action()).isEqualTo(PlanAction.ALTER);
        assertThat(emp.statements())
                .containsExactly(
                        "ALTER TABLE \"public\".\"emp\" ADD COLUMN \"salary\" NUMERIC(10,2)",
                        "ALTER TABLE \"public\".\"emp\" ADD COLUMN \"dept_id\" INTEGER");
        assertThat(emp.differences())
                .contains(
                        "Column name: type is VARCHAR(20) here, the source needs VARCHAR(50)",
                        "Column name: allows NULL here, the source does not",
                        "Column salary is missing",
                        "Column legacy exists only on the target (it is kept)");
        assertThat(sql(plan.foreignKeys())).hasSize(1).first().asString().contains("REFERENCES \"public\".\"dept\"");
        assertThat(emp.warnings())
                .contains("Foreign key fk_emp_dept points to dept, which is not part of this sync: it must already"
                        + " exist on the target");

        // only type differences: nothing can be fixed by adding columns
        TableMeta onlyTypes = pgTable("emp", List.of(ID, narrowName, SALARY, DEPT_ID), List.of());
        TablePlan typesOnly = table(
                plan(
                        ExistingTableStrategy.ALTER_ADD_COLUMNS,
                        List.of(emp()),
                        Map.of("emp", new ExistingTable(onlyTypes, null))),
                "emp");
        assertThat(typesOnly.targetStatus()).isEqualTo(TargetStatus.EXISTS_DIFF);
        assertThat(typesOnly.action()).isEqualTo(PlanAction.NONE);
    }

    @Test
    void notNullAndIdentityColumnsAreAddedSafely() {
        TableMeta old = pgTable(
                "dept", List.of(col("name", 1, Types.VARCHAR, "varchar", 50, null, false, null, false)), List.of());
        TableMeta oldNoPk = new TableMeta("app", "dept", "TABLE", null, old.columns(), null, List.of(), List.of());
        TablePlan dept = table(
                plan(
                        ExistingTableStrategy.ALTER_ADD_COLUMNS,
                        List.of(dept()),
                        Map.of("dept", new ExistingTable(oldNoPk, null))),
                "dept");
        assertThat(dept.statements()).containsExactly("ALTER TABLE \"public\".\"dept\" ADD COLUMN \"id\" INTEGER");
        assertThat(dept.warnings())
                .contains(
                        "Column id is added as nullable because the table may already hold rows",
                        "Column id is added without identity because the table already exists");
        assertThat(dept.differences()).contains("Primary key: () here, the source has (id)");
    }

    @Test
    void recreatingDropsAndRestoresKeysFromOtherTables() {
        TableMeta old = pgTable(
                "dept", List.of(ID, col("label", 2, Types.VARCHAR, "varchar", 10, null, true, null, false)), List.of());
        ReferencingKey fromAudit = new ReferencingKey(
                "public",
                "audit_log",
                new ForeignKeyMeta("fk_log_dept", List.of("dept_ref"), "public", "dept", List.of("id"), "NO_ACTION"));
        ReferencingKey fromEmp = new ReferencingKey(
                "public",
                "emp",
                new ForeignKeyMeta(
                        "fk_emp_dept_old", List.of("dept_id"), "public", "dept", List.of("id"), "NO_ACTION"));
        ReferencingKey self = new ReferencingKey(
                "public",
                "dept",
                new ForeignKeyMeta("fk_parent", List.of("parent"), "public", "dept", List.of("id"), "NO_ACTION"));
        Map<String, ExistingTable> existing = Map.of("dept", new ExistingTable(old, List.of(fromAudit, fromEmp, self)));

        SchemaPlan plan = plan(ExistingTableStrategy.DROP_AND_CREATE, List.of(emp(), dept()), existing);
        TablePlan dept = table(plan, "dept");
        assertThat(dept.action()).isEqualTo(PlanAction.RECREATE);
        assertThat(dept.statements().get(0)).isEqualTo("DROP TABLE \"public\".\"dept\" CASCADE");
        assertThat(dept.statements().get(1)).startsWith("CREATE TABLE \"public\".\"dept\"");
        assertThat(dept.warnings()).contains("Recreating dept deletes all of its rows");
        assertThat(dept.warnings()).anyMatch(w -> w.contains("(audit_log.fk_log_dept)"));

        // both outside keys are dropped first; the self-reference goes with the table
        assertThat(sql(plan.foreignKeyDrops()))
                .containsExactly(
                        "ALTER TABLE \"public\".\"audit_log\" DROP CONSTRAINT \"fk_log_dept\"",
                        "ALTER TABLE \"public\".\"emp\" DROP CONSTRAINT \"fk_emp_dept_old\"");
        // emp is created in this plan with its own key, so only audit_log's key is restored
        assertThat(sql(plan.foreignKeys()))
                .containsExactlyInAnyOrder(
                        "ALTER TABLE \"public\".\"emp\" ADD CONSTRAINT \"fk_emp_dept\" FOREIGN KEY (\"dept_id\")"
                                + " REFERENCES \"public\".\"dept\" (\"id\") ON DELETE CASCADE",
                        "ALTER TABLE \"public\".\"audit_log\" ADD CONSTRAINT \"fk_log_dept\" FOREIGN KEY (\"dept_ref\")"
                                + " REFERENCES \"public\".\"dept\" (\"id\")");
    }

    @Test
    void skipLeavesDifferingTablesAlone() {
        TableMeta old = pgTable("dept", List.of(ID), List.of());
        TablePlan dept = table(
                plan(ExistingTableStrategy.SKIP, List.of(dept()), Map.of("dept", new ExistingTable(old, null))),
                "dept");
        assertThat(dept.targetStatus()).isEqualTo(TargetStatus.EXISTS_DIFF);
        assertThat(dept.action()).isEqualTo(PlanAction.SKIP);
        assertThat(dept.statements()).isEmpty();
    }

    @Test
    void namesDifferingOnlyInCaseAreSeparateTablesExceptOnSqlServer() {
        SyncPlanner pg = new SyncPlanner(PG, PG, List.of(), SyncOptions.defaults());
        SchemaPlan plan = pg.plan(List.of(dept()), "public", Set.of("DEPT"), Map.of());
        TablePlan dept = table(plan, "dept");
        assertThat(dept.action()).isEqualTo(PlanAction.CREATE);
        assertThat(dept.warnings()).anyMatch(w -> w.contains("already has a table named DEPT (different case)"));

        Dialect mssql = Dialects.of(DatabaseType.SQLSERVER);
        SyncPlanner ss = new SyncPlanner(PG, mssql, List.of(), SyncOptions.defaults());
        assertThat(ss.match("dept", Set.of("DEPT"))).isEqualTo("DEPT");
        assertThat(pg.match("dept", Set.of("DEPT"))).isNull();
    }

    @Test
    void oracleTablesArePlannedForEveryEngine() {
        TableMeta employees = TestTables.oracleEmployees();
        Map<DatabaseType, String> expectedStart = Map.of(
                DatabaseType.POSTGRESQL, "CREATE TABLE \"public\".\"employees\" (",
                DatabaseType.SQLSERVER, "CREATE TABLE [dbo].[EMPLOYEES] (",
                DatabaseType.DB2, "CREATE TABLE \"APP\".\"EMPLOYEES\" (",
                DatabaseType.ORACLE, "CREATE TABLE \"APP\".\"EMPLOYEES\" (");
        Map<DatabaseType, String> schema = Map.of(
                DatabaseType.POSTGRESQL,
                "public",
                DatabaseType.SQLSERVER,
                "dbo",
                DatabaseType.DB2,
                "APP",
                DatabaseType.ORACLE,
                "APP");
        Dialect oracle = Dialects.of(DatabaseType.ORACLE);
        for (DatabaseType type : DatabaseType.values()) {
            SyncPlanner planner = new SyncPlanner(oracle, Dialects.of(type), List.of(), SyncOptions.defaults());
            SchemaPlan plan = planner.plan(List.of(employees), schema.get(type), List.of(), Map.of());
            TablePlan t = plan.tables().getFirst();
            assertThat(t.statements().getFirst()).as(type.name()).startsWith(expectedStart.get(type));
            assertThat(t.warnings())
                    .as(type.name())
                    .anyMatch(w -> w.contains("DEPARTMENTS, which is not part of this sync"));
            assertThat(plan.foreignKeys()).as(type.name()).hasSize(1);
        }
    }

    @Test
    void customRulesShowInTheColumnPlan() {
        Dialect oracle = Dialects.of(DatabaseType.ORACLE);
        TypeMappingRule rule = new TypeMappingRule(
                DatabaseType.ORACLE, "NUMBER", DatabaseType.POSTGRESQL, "NUMERIC({precision},{scale})");
        SyncPlanner planner = new SyncPlanner(oracle, PG, List.of(rule), SyncOptions.defaults());
        TablePlan t = planner.plan(List.of(TestTables.oracleEmployees()), "public", List.of(), Map.of())
                .tables()
                .getFirst();
        var salary = t.columns().stream()
                .filter(c -> c.sourceName().equals("SALARY"))
                .findFirst()
                .orElseThrow();
        assertThat(salary.targetType()).isEqualTo("NUMERIC(10,2)");
        assertThat(salary.ruleApplied()).isTrue();
        List<String> names = new ArrayList<>();
        t.columns().forEach(c -> names.add(c.targetName()));
        assertThat(names).startsWith("id", "first_name");
    }
}
