-- Rows as DataMine 1.1.0 kept them, for UpgradeTest: a migration that ran once, with warnings, set to compare the
-- data after each run (1.1), its two tables (one loaded incrementally, 1.1), its log, its history of runs (1.1) and
-- a webhook (1.1).
insert into migration (attempt_number, created_at, created_by, description, ended_at, name, apply_foreign_keys,
        chunk_size, compare_after_run, create_missing_tables, fetch_size, include_indexes, load_mode,
        max_error_rows, name_case, parallelism, reset_identity, validate_row_counts, run_number,
        source_connection_id, source_connection_name, source_schema, source_type, started_at, started_by, status,
        target_connection_id, target_connection_name, target_schema, target_type, warnings)
    values (1, current_timestamp, 'ed', 'Nightly copy of the sales schema', current_timestamp, 'Sales to warehouse',
        true, 1000, true, true, 500, true, 'TRUNCATE_INSERT', 10, 'LOWER', 2, false, true, 1,
        '3f2b8c1e-5d4a-4c7b-9e1f-0a6b2c3d4e5f', 'Sales', 'SALES', 'ORACLE', current_timestamp, 'ed',
        'COMPLETED_WITH_WARNINGS', '9a8b7c6d-1e2f-4a3b-8c4d-5e6f7a8b9c0d', 'Warehouse', 'public', 'POSTGRESQL', 1);
insert into migration_table (created_table, ended_at, incremental_column, last_mark, large_columns, table_position,
        rows_at_start, rows_read, rows_skipped, rows_total, rows_updated, rows_written, source_table, started_at,
        status, target_count_before, target_row_count, target_table, validation, windowed, migration_id)
    select true, current_timestamp, 'UPDATED_AT', '2026-12-01T00:00:00Z', false, 1, 0, 120, 0, 120, 7, 120, 'ORDERS',
        current_timestamp, 'COMPLETED', 0, 120, 'orders', 'MATCH', true, id from migration;
insert into migration_table (created_table, ended_at, large_columns, table_position, rows_at_start, rows_read,
        rows_skipped, rows_total, rows_updated, rows_written, source_table, started_at, status, target_count_before,
        target_row_count, target_table, validation, windowed, migration_id)
    select false, current_timestamp, false, 2, 0, 45, 1, 45, 0, 44, 'CUSTOMERS', current_timestamp, 'COMPLETED', 0,
        44, 'customers', 'MISMATCH', false, id from migration;
insert into migration_log (log_level, message, migration_id, table_name, logged_at)
    select 'WARN', 'Row 17 skipped: value too long for column region', id, 'CUSTOMERS', current_timestamp
    from migration;
insert into migration_run (active_ms, attempt_count, ended_at, migration_id, outcome, rows_read, rows_skipped,
        rows_updated, rows_written, run_number, started_at, started_by, table_count, tables_completed, trigger,
        warnings)
    select 5400, 1, current_timestamp, id, 'COMPLETED_WITH_WARNINGS', 165, 1, 7, 164, 1, current_timestamp, 'ed', 2, 2,
        'MANUAL', 1 from migration;
-- A webhook (1.1). Its address and signing secret are encrypted with 1.1's development key, as an installation that
-- never set DATAMINE_ENCRYPTION_KEY kept them: https://hooks.example.com/datamine/fixture and fixture-signing-secret.
insert into webhook (created_at, created_by, enabled, events, failures_in_row, kind, name, secret, uid, updated_at,
        updated_by, url, url_hint, version)
    values (current_timestamp, 'ada', true, 'RUN_FAILED,RUN_STOPPED', 0, 'JSON', 'Ops alerts',
        'v1:azQcK1xl51sujTFxKZ+9b9Nrnpy5fw7Dix6OMASc0V/NBUebLmjCBlI+1ovFnDRNOpw=',
        '7d0c6a52-2f4e-4b8a-9c1d-5e6f7a8b9c0d', current_timestamp, 'ada',
        'v1:PQoQZj3o0EKk0y9bTKIKi1HnqOCBypLXdhfmHCjYXI+CEngMj1GpkfK+g9+8HczNhn3FzsVenj5+a/mVmCHkdDp11lLrdw==',
        'hooks.example.com', 2);
