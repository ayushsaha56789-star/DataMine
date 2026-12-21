-- Rows as DataMine 1.0.1 kept them, for UpgradeTest: a migration that ran once, with warnings, its two tables and its
-- log. 1.0 kept no history of runs: the service starts one from the migration's latest run.
insert into migration (attempt_number, created_at, created_by, description, ended_at, name, apply_foreign_keys,
        chunk_size, create_missing_tables, fetch_size, include_indexes, load_mode, max_error_rows, name_case,
        parallelism, reset_identity, validate_row_counts, run_number, source_connection_id, source_connection_name,
        source_schema, source_type, started_at, started_by, status, target_connection_id, target_connection_name,
        target_schema, target_type, warnings)
    values (1, current_timestamp, 'ed', 'Nightly copy of the sales schema', current_timestamp, 'Sales to warehouse',
        true, 1000, true, 500, true, 'TRUNCATE_INSERT', 10, 'LOWER', 2, false, true, 1,
        '3f2b8c1e-5d4a-4c7b-9e1f-0a6b2c3d4e5f', 'Sales', 'SALES', 'ORACLE', current_timestamp, 'ed',
        'COMPLETED_WITH_WARNINGS', '9a8b7c6d-1e2f-4a3b-8c4d-5e6f7a8b9c0d', 'Warehouse', 'public', 'POSTGRESQL', 1);
insert into migration_table (created_table, ended_at, large_columns, table_position, rows_at_start, rows_read,
        rows_skipped, rows_total, rows_written, source_table, started_at, status, target_count_before,
        target_row_count, target_table, validation, migration_id)
    select true, current_timestamp, false, 1, 0, 120, 0, 120, 120, 'ORDERS', current_timestamp, 'COMPLETED', 0, 120,
        'orders', 'MATCH', id from migration;
insert into migration_table (created_table, ended_at, large_columns, table_position, rows_at_start, rows_read,
        rows_skipped, rows_total, rows_written, source_table, started_at, status, target_count_before,
        target_row_count, target_table, validation, migration_id)
    select false, current_timestamp, false, 2, 0, 45, 1, 45, 44, 'CUSTOMERS', current_timestamp, 'COMPLETED', 0, 44,
        'customers', 'MISMATCH', id from migration;
insert into migration_log (log_level, message, migration_id, table_name, logged_at)
    select 'WARN', 'Row 17 skipped: value too long for column region', id, 'CUSTOMERS', current_timestamp
    from migration;
