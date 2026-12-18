package com.datamine.dialect;

import static com.datamine.dialect.DatabaseType.DB2;
import static com.datamine.dialect.DatabaseType.ORACLE;
import static com.datamine.dialect.DatabaseType.POSTGRESQL;
import static com.datamine.dialect.DatabaseType.SQLSERVER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.dialect.sql.ReadOnlySql;

import org.junit.jupiter.api.Test;

class ReadOnlySqlTest {

    private static String ok(DatabaseType engine, String sql) {
        return ReadOnlySql.check(engine, sql);
    }

    private static void refused(DatabaseType engine, String sql, String why) {
        assertThatThrownBy(() -> ReadOnlySql.check(engine, sql))
                .as(sql)
                .isInstanceOf(ReadOnlySql.Refused.class)
                .hasMessageContaining(why);
    }

    @Test
    void queriesThatReadRunAsTyped() {
        for (DatabaseType engine : DatabaseType.values()) {
            assertThat(ok(engine, "select * from orders where id = 7")).isEqualTo("select * from orders where id = 7");
            assertThat(ok(engine, "  WITH t AS (SELECT 1 AS x) SELECT x FROM t  "))
                    .startsWith("WITH t AS");
            assertThat(ok(engine, "(SELECT 1) UNION ALL (SELECT 2)")).startsWith("(SELECT 1)");
            assertThat(ok(engine, "select 'DELETE; DROP TABLE x' as note")).endsWith("as note");
            assertThat(ok(engine, "select \"update\", \"Insert\" from \"delete\""))
                    .contains("\"delete\"");
            assertThat(ok(engine, "select last_update, created_by, into_stock from t"))
                    .contains("into_stock");
        }
        assertThat(ok(POSTGRESQL, "EXPLAIN (FORMAT JSON) SELECT 1")).startsWith("EXPLAIN");
        assertThat(ok(POSTGRESQL, "show search_path")).isEqualTo("show search_path");
        assertThat(ok(POSTGRESQL, "TABLE warehouse.products")).isEqualTo("TABLE warehouse.products");
        assertThat(ok(POSTGRESQL, "values (1), (2)")).isEqualTo("values (1), (2)");
        assertThat(ok(POSTGRESQL, "select data->>'x', data ? 'y', $1 from t")).contains("$1");
        assertThat(ok(DB2, "VALUES CURRENT DATE")).isEqualTo("VALUES CURRENT DATE");
        assertThat(ok(DB2, "select truncate(price, 0) from t")).contains("truncate");
        assertThat(ok(
                        SQLSERVER,
                        "SELECT TOP 10 * FROM dbo.t WITH (NOLOCK) ORDER BY id OFFSET 0 ROWS FETCH NEXT 5 ROWS ONLY"))
                .contains("FETCH NEXT 5");
        assertThat(ok(SQLSERVER, "select [update], [a]]b] from #tmp where @x = 1"))
                .contains("#tmp");
        assertThat(ok(ORACLE, "select utl_raw.cast_to_varchar2(c), seq.currval from emp@remote"))
                .contains("emp@remote");
    }

    @Test
    void oneFinalSemicolonAndSurroundingCommentsAreDropped() {
        assertThat(ok(ORACLE, "-- the busiest customers\nselect * from t; ")).isEqualTo("select * from t");
        assertThat(ok(SQLSERVER, ";WITH t AS (SELECT 1 AS x) SELECT x FROM t;;"))
                .isEqualTo("WITH t AS (SELECT 1 AS x) SELECT x FROM t");
        assertThat(ok(POSTGRESQL, "select 1 /* one */ -- done")).isEqualTo("select 1");
        assertThat(ok(ORACLE, "select /*+ FULL(t) */ * from t")).contains("/*+ FULL(t) */");
        assertThat(ok(POSTGRESQL, "select 1\r\nfrom t\rwhere 1 = 1")).isEqualTo("select 1\nfrom t\nwhere 1 = 1");
        assertThat(ok(POSTGRESQL, (char) 0xFEFF + "select 1")).isEqualTo("select 1");
    }

    @Test
    void onlyOneStatementRuns() {
        for (DatabaseType engine : DatabaseType.values()) {
            refused(engine, "select 1; select 2", "one statement at a time");
            refused(engine, "select 1; delete from t", "one statement at a time");
        }
        refused(POSTGRESQL, "", "Type a query");
        refused(POSTGRESQL, " ; -- nothing", "Type a query");
    }

    @Test
    void statementsThatDoNotReadAreRefused() {
        for (DatabaseType engine : DatabaseType.values()) {
            refused(engine, "delete from t", "start with SELECT");
            refused(engine, "update t set x = 1", "(not UPDATE)");
            refused(engine, "drop table t", "(not DROP)");
            refused(engine, "truncate table t", "(not TRUNCATE)");
            refused(engine, "lock table t in exclusive mode", "(not LOCK)");
            refused(engine, "grant select on t to public", "(not GRANT)");
            refused(engine, "'abc'", "start with SELECT");
        }
        refused(ORACLE, "begin delete from t; end;", "one statement");
        refused(ORACLE, "begin null end", "(not BEGIN)");
        refused(POSTGRESQL, "copy t to '/tmp/x'", "(not COPY)");
        refused(POSTGRESQL, "do $$ begin perform 1; end $$", "(not DO)");
        refused(POSTGRESQL, "vacuum t", "(not VACUUM)");
        refused(POSTGRESQL, "set role admin", "(not SET)");
        refused(ORACLE, "show user", "start with SELECT or WITH (not SHOW)");
        refused(SQLSERVER, "values (1)", "(not VALUES)");
        refused(DB2, "call sysproc.admin_cmd('x')", "(not CALL)");
    }

    @Test
    void writesInsideReadingStatementsAreRefused() {
        for (DatabaseType engine : DatabaseType.values()) {
            refused(engine, "with d as (delete from t returning *) select * from d", "DELETE is not allowed");
            refused(engine, "select * into copy_of_t from t", "INTO is not allowed");
            refused(engine, "select * from t for update", "UPDATE is not allowed");
            refused(engine, "select * from t /* x */ for update", "UPDATE");
            refused(engine, "select nextval('s')", "NEXTVAL is not allowed");
            refused(engine, "select \"nextval\"('s')", "NEXTVAL is not allowed");
        }
        refused(DB2, "select * from final table (insert into t values (1))", "INSERT is not allowed");
        refused(DB2, "values next value for s", "NEXT VALUE is not allowed");
        refused(ORACLE, "select s.nextval from dual", "NEXTVAL is not allowed");
        refused(POSTGRESQL, "explain analyze select 1", "ANALYZE is not allowed");
        refused(POSTGRESQL, "explain (analyse, buffers) select 1", "ANALYSE is not allowed");
        refused(POSTGRESQL, "explain delete from t", "DELETE is not allowed");
    }

    @Test
    void sqlServerStatementsNeedNoSeparatorSoTheyAreRefusedAnywhere() {
        refused(SQLSERVER, "select 1 exec xp_cmdshell 'dir'", "EXEC is not allowed");
        refused(SQLSERVER, "select 1 shutdown with nowait", "SHUTDOWN is not allowed");
        refused(SQLSERVER, "select 1 backup database x to disk = 'x'", "BACKUP is not allowed");
        refused(SQLSERVER, "select 1 truncate table t", "TRUNCATE is not allowed");
        refused(SQLSERVER, "select * from openrowset('SQLNCLI', 'x', 'select 1')", "OPENROWSET is not allowed");
        refused(SQLSERVER, "select 1 disable trigger all on t", "DISABLE TRIGGER is not allowed");
        refused(SQLSERVER, "select next value for dbo.s", "NEXT VALUE is not allowed");
        refused(SQLSERVER, "select * from t with (updlock)", "UPDLOCK is not allowed");
        refused(SQLSERVER, "select 1 {call purge()}", "CALL is not allowed");
        // a quoted name first would call a procedure
        refused(SQLSERVER, "[dbo].[purge_all] select 1", "start with SELECT or WITH");
        refused(SQLSERVER, "\"purge_all\" select 1", "start with SELECT or WITH");
    }

    @Test
    void wordsAreSplitWhereTheEngineSplitsThem() {
        // a number ends before a word: 1E0 is a number and EXEC a word
        refused(SQLSERVER, "select 1E0EXEC xp_cmdshell 'dir'", "EXEC is not allowed");
        refused(SQLSERVER, "select 1.5e+3kill 52", "KILL is not allowed");
        // 0x ends where its hexadecimal digits end
        refused(SQLSERVER, "select 0xKILL 52", "KILL is not allowed");
        refused(SQLSERVER, "select 0x1fKILL 52", "KILL is not allowed");
        // E is a hexadecimal digit, so 0x1fE is one number and XEC a word, as SQL Server reads it
        assertThat(ok(SQLSERVER, "select 0x1fEXEC")).isEqualTo("select 0x1fEXEC");
        // a ] closes a name unless doubled
        refused(SQLSERVER, "select [a]]'] exec x --']", "EXEC is not allowed");
        // SQL Server names may hold @ and # but PostgreSQL's may not
        assertThat(ok(SQLSERVER, "select a#exec from t")).contains("a#exec");
        refused(POSTGRESQL, "select 1 #delete", "DELETE is not allowed");
    }

    @Test
    void textThatEnginesReadDifferentlyIsRefused() {
        // PostgreSQL and SQL Server nest comments, Oracle does not
        refused(SQLSERVER, "select 1 /* /* */ ' */ exec x --'", "cannot contain another /* comment");
        refused(POSTGRESQL, "select /* a /* b */ */ 1", "cannot contain another /* comment");
        refused(POSTGRESQL, "select 1\u0000", "control character (code 0)");
        refused(POSTGRESQL, "select 1 --x" + (char) 0x2028 + "delete from t", "control character");
        refused(POSTGRESQL, "select 'abc", "a string that is never closed");
        refused(POSTGRESQL, "select \"abc", "a quoted name that is never closed");
        refused(POSTGRESQL, "select 1 /* abc", "a comment that is never closed");
        refused(SQLSERVER, "select [abc", "a [name] that is never closed");
        refused(POSTGRESQL, "select $x$abc", "a $x$ string that is never closed");
        refused(ORACLE, "select q'[abc' from dual", "a q'...' string that is never closed");
        // a lone \r ends a -- comment on PostgreSQL; it is read as a line break
        refused(SQLSERVER, "select 1 --x\rexec xp_cmdshell 'dir'", "EXEC is not allowed");
    }

    @Test
    void eachEnginesStringsHideWhatIsInThem() {
        assertThat(ok(POSTGRESQL, "select E'it\\'s; delete', $$; drop$$, $q$;$q$, U&'d\\0061t'"))
                .contains("$q$;$q$");
        // in E'..' a backslash escapes the quote, so all of this is one string; in '..' it does not
        assertThat(ok(POSTGRESQL, "select E'a\\' ; delete from t; --'")).endsWith("--'");
        refused(POSTGRESQL, "select 'a\\' ; delete from t; --'", "one statement");
        assertThat(ok(ORACLE, "select q'[it's; delete]', nq'{x}' from dual")).contains("nq'{x}'");
        assertThat(ok(SQLSERVER, "select N'it''s; drop' as x")).contains("drop");
        assertThat(ok(DB2, "select x'00', g'abc', ux'0041' from sysibm.sysdummy1"))
                .contains("ux'0041'");
        // only PostgreSQL has dollar quotes
        refused(ORACLE, "select $$; delete$$ from dual", "one statement");
    }

    @Test
    void functionsThatActOutsideTheQueryAreRefusedEvenInQuotes() {
        refused(POSTGRESQL, "select dblink_exec('host=x', 'drop table t')", "DBLINK_EXEC is not allowed");
        refused(POSTGRESQL, "select pg_catalog.\"pg_terminate_backend\"(42)", "PG_TERMINATE_BACKEND");
        refused(POSTGRESQL, "select pg_read_file('/etc/passwd')", "PG_READ_FILE");
        refused(POSTGRESQL, "select lo_export(1, '/tmp/x')", "LO_EXPORT");
        refused(POSTGRESQL, "select query_to_xml('select pg_reload_conf()', true, true, '')", "QUERY_TO_XML");
        refused(ORACLE, "select utl_http.request('http://x') from dual", "UTL_HTTP is not allowed");
        refused(ORACLE, "select \"UTL_INADDR\".get_host_address('x') from dual", "UTL_INADDR");
        refused(DB2, "select systools.httpgetclob('http://x', '') from sysibm.sysdummy1", "HTTPGETCLOB");
        assertThat(ok(POSTGRESQL, "select pg_sleep(1), pg_database_size('x'), current_setting('x')"))
                .contains("pg_sleep");
    }
}
