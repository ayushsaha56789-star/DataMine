-- Phase 22: the trace id of each run, which the run history shows as its reference and a trace collector (OTLP,
-- such as Jaeger) finds the run by: from the click (or the schedule) to each statement on the databases.
alter table migration_run add column if not exists trace_id varchar(32);
