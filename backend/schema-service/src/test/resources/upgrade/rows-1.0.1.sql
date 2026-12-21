-- Rows as DataMine 1.0.1 kept them, for UpgradeTest: two mapping rules of the users' own (one for any target engine)
-- and a schema sync run with its statements.
insert into mapping_rule (created_at, created_by, description, rule_key, source_db, source_type_name, target_db,
        target_definition)
    values (current_timestamp, 'ada', 'Money keeps its scale', 'ORACLE|NUMBER(19,4)|POSTGRESQL', 'ORACLE',
        'NUMBER(19,4)', 'POSTGRESQL', 'numeric(19,4)');
insert into mapping_rule (created_at, created_by, description, rule_key, source_db, source_type_name, target_db,
        target_definition)
    values (current_timestamp, 'ada', null, 'SQLSERVER|MONEY|ANY', 'SQLSERVER', 'MONEY', null, 'decimal(19,4)');
insert into sync_run (duration_ms, executed, failed, phase, skipped, source_connection_id, source_connection_name,
        source_schema, source_type, started_at, started_by, status, strategy, tables, target_connection_id,
        target_connection_name, target_schema, target_type)
    values (1250, 2, 0, 'ALL', 1, '3f2b8c1e-5d4a-4c7b-9e1f-0a6b2c3d4e5f', 'Sales', 'SALES', 'ORACLE', current_timestamp,
        'ed', 'SUCCESS', 'ALTER_ADD_COLUMNS', 3, '9a8b7c6d-1e2f-4a3b-8c4d-5e6f7a8b9c0d', 'Warehouse', 'public',
        'POSTGRESQL');
insert into sync_run_statement (duration_ms, position, sql_text, success, table_name, run_id)
    select 40, 1, 'CREATE TABLE "orders" ("id" bigint PRIMARY KEY)', true, 'ORDERS', id from sync_run;
insert into sync_run_statement (duration_ms, position, sql_text, success, table_name, run_id)
    select 35, 2, 'ALTER TABLE "customers" ADD "region" varchar(20)', true, 'CUSTOMERS', id from sync_run;
