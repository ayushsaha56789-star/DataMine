-- The tables DataMine 1.0.1 made for migration-service in PostgreSQL (Hibernate's ddl-auto: update), as in a
-- real database: pg_dump --schema-only without the session settings. UpgradeTest starts the service
-- on them (see OldDatabase).

CREATE TABLE public.batch_job_execution (
    job_execution_id bigint NOT NULL,
    version bigint,
    job_instance_id bigint NOT NULL,
    create_time timestamp without time zone NOT NULL,
    start_time timestamp without time zone,
    end_time timestamp without time zone,
    status character varying(10),
    exit_code character varying(2500),
    exit_message character varying(2500),
    last_updated timestamp without time zone
);

CREATE TABLE public.batch_job_execution_context (
    job_execution_id bigint NOT NULL,
    short_context character varying(2500) NOT NULL,
    serialized_context text
);

CREATE TABLE public.batch_job_execution_params (
    job_execution_id bigint NOT NULL,
    parameter_name character varying(100) NOT NULL,
    parameter_type character varying(100) NOT NULL,
    parameter_value character varying(2500),
    identifying character(1) NOT NULL
);

CREATE SEQUENCE public.batch_job_execution_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE public.batch_job_instance (
    job_instance_id bigint NOT NULL,
    version bigint,
    job_name character varying(100) NOT NULL,
    job_key character varying(32) NOT NULL
);

CREATE SEQUENCE public.batch_job_instance_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE public.batch_step_execution (
    step_execution_id bigint NOT NULL,
    version bigint NOT NULL,
    step_name character varying(100) NOT NULL,
    job_execution_id bigint NOT NULL,
    create_time timestamp without time zone NOT NULL,
    start_time timestamp without time zone,
    end_time timestamp without time zone,
    status character varying(10),
    commit_count bigint,
    read_count bigint,
    filter_count bigint,
    write_count bigint,
    read_skip_count bigint,
    write_skip_count bigint,
    process_skip_count bigint,
    rollback_count bigint,
    exit_code character varying(2500),
    exit_message character varying(2500),
    last_updated timestamp without time zone
);

CREATE TABLE public.batch_step_execution_context (
    step_execution_id bigint NOT NULL,
    short_context character varying(2500) NOT NULL,
    serialized_context text
);

CREATE SEQUENCE public.batch_step_execution_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;

CREATE TABLE public.migration (
    id bigint NOT NULL,
    attempt_number integer,
    created_at timestamp(6) with time zone NOT NULL,
    created_by character varying(100) NOT NULL,
    description character varying(1000),
    ended_at timestamp(6) with time zone,
    error_message character varying(2000),
    job_execution_id bigint,
    name character varying(100) NOT NULL,
    apply_foreign_keys boolean,
    chunk_size integer,
    create_missing_tables boolean,
    fetch_size integer,
    include_indexes boolean,
    load_mode character varying(20),
    max_error_rows bigint,
    name_case character varying(20),
    parallelism integer,
    reset_identity boolean,
    validate_row_counts boolean,
    pending_keys_json text,
    run_number integer,
    source_connection_id character varying(36) NOT NULL,
    source_connection_name character varying(100) NOT NULL,
    source_schema character varying(128) NOT NULL,
    source_type character varying(20) NOT NULL,
    started_at timestamp(6) with time zone,
    started_by character varying(100),
    status character varying(30) NOT NULL,
    target_connection_id character varying(36) NOT NULL,
    target_connection_name character varying(100) NOT NULL,
    target_schema character varying(128) NOT NULL,
    target_type character varying(20) NOT NULL,
    warnings integer NOT NULL,
    CONSTRAINT migration_load_mode_check CHECK (((load_mode)::text = ANY ((ARRAY['APPEND'::character varying, 'TRUNCATE_INSERT'::character varying])::text[]))),
    CONSTRAINT migration_name_case_check CHECK (((name_case)::text = ANY ((ARRAY['TARGET_DEFAULT'::character varying, 'PRESERVE'::character varying, 'UPPER'::character varying, 'LOWER'::character varying])::text[]))),
    CONSTRAINT migration_source_type_check CHECK (((source_type)::text = ANY ((ARRAY['ORACLE'::character varying, 'SQLSERVER'::character varying, 'POSTGRESQL'::character varying, 'DB2'::character varying])::text[]))),
    CONSTRAINT migration_status_check CHECK (((status)::text = ANY ((ARRAY['DRAFT'::character varying, 'QUEUED'::character varying, 'RUNNING'::character varying, 'STOPPING'::character varying, 'STOPPED'::character varying, 'COMPLETED'::character varying, 'COMPLETED_WITH_WARNINGS'::character varying, 'FAILED'::character varying])::text[]))),
    CONSTRAINT migration_target_type_check CHECK (((target_type)::text = ANY ((ARRAY['ORACLE'::character varying, 'SQLSERVER'::character varying, 'POSTGRESQL'::character varying, 'DB2'::character varying])::text[])))
);

ALTER TABLE public.migration ALTER COLUMN id ADD GENERATED BY DEFAULT AS IDENTITY (
    SEQUENCE NAME public.migration_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);

CREATE TABLE public.migration_log (
    id bigint NOT NULL,
    log_level character varying(10) NOT NULL,
    message character varying(4000) NOT NULL,
    migration_id bigint NOT NULL,
    table_name character varying(128),
    logged_at timestamp(6) with time zone NOT NULL,
    CONSTRAINT migration_log_log_level_check CHECK (((log_level)::text = ANY ((ARRAY['INFO'::character varying, 'WARN'::character varying, 'ERROR'::character varying])::text[])))
);

ALTER TABLE public.migration_log ALTER COLUMN id ADD GENERATED BY DEFAULT AS IDENTITY (
    SEQUENCE NAME public.migration_log_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);

CREATE TABLE public.migration_table (
    id bigint NOT NULL,
    columns_json text,
    computed_json text,
    created_table boolean NOT NULL,
    ended_at timestamp(6) with time zone,
    error_message character varying(2000),
    large_columns boolean NOT NULL,
    table_position integer,
    row_limit bigint,
    rows_at_start bigint NOT NULL,
    rows_read bigint NOT NULL,
    rows_skipped bigint NOT NULL,
    rows_total bigint NOT NULL,
    rows_written bigint NOT NULL,
    source_table character varying(128) NOT NULL,
    started_at timestamp(6) with time zone,
    status character varying(20) NOT NULL,
    target_count_before bigint NOT NULL,
    target_row_count bigint,
    target_table character varying(128) NOT NULL,
    validation character varying(10),
    where_clause character varying(4000),
    migration_id bigint NOT NULL,
    CONSTRAINT migration_table_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'RUNNING'::character varying, 'COMPLETED'::character varying, 'FAILED'::character varying, 'STOPPED'::character varying, 'SKIPPED'::character varying])::text[]))),
    CONSTRAINT migration_table_validation_check CHECK (((validation)::text = ANY ((ARRAY['MATCH'::character varying, 'MISMATCH'::character varying])::text[])))
);

ALTER TABLE public.migration_table ALTER COLUMN id ADD GENERATED BY DEFAULT AS IDENTITY (
    SEQUENCE NAME public.migration_table_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1
);

ALTER TABLE ONLY public.batch_job_execution_context
    ADD CONSTRAINT batch_job_execution_context_pkey PRIMARY KEY (job_execution_id);

ALTER TABLE ONLY public.batch_job_execution
    ADD CONSTRAINT batch_job_execution_pkey PRIMARY KEY (job_execution_id);

ALTER TABLE ONLY public.batch_job_instance
    ADD CONSTRAINT batch_job_instance_pkey PRIMARY KEY (job_instance_id);

ALTER TABLE ONLY public.batch_step_execution_context
    ADD CONSTRAINT batch_step_execution_context_pkey PRIMARY KEY (step_execution_id);

ALTER TABLE ONLY public.batch_step_execution
    ADD CONSTRAINT batch_step_execution_pkey PRIMARY KEY (step_execution_id);

ALTER TABLE ONLY public.batch_job_instance
    ADD CONSTRAINT job_inst_un UNIQUE (job_name, job_key);

ALTER TABLE ONLY public.migration_log
    ADD CONSTRAINT migration_log_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.migration
    ADD CONSTRAINT migration_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.migration_table
    ADD CONSTRAINT migration_table_pkey PRIMARY KEY (id);

CREATE INDEX ix_migration_created ON public.migration USING btree (created_at);

CREATE INDEX ix_migration_log_migration ON public.migration_log USING btree (migration_id, id);

ALTER TABLE ONLY public.migration_table
    ADD CONSTRAINT fk3o95e9hc595emti31gdpixsi4 FOREIGN KEY (migration_id) REFERENCES public.migration(id);

ALTER TABLE ONLY public.batch_job_execution_context
    ADD CONSTRAINT job_exec_ctx_fk FOREIGN KEY (job_execution_id) REFERENCES public.batch_job_execution(job_execution_id);

ALTER TABLE ONLY public.batch_job_execution_params
    ADD CONSTRAINT job_exec_params_fk FOREIGN KEY (job_execution_id) REFERENCES public.batch_job_execution(job_execution_id);

ALTER TABLE ONLY public.batch_step_execution
    ADD CONSTRAINT job_exec_step_fk FOREIGN KEY (job_execution_id) REFERENCES public.batch_job_execution(job_execution_id);

ALTER TABLE ONLY public.batch_job_execution
    ADD CONSTRAINT job_inst_exec_fk FOREIGN KEY (job_instance_id) REFERENCES public.batch_job_instance(job_instance_id);

ALTER TABLE ONLY public.batch_step_execution_context
    ADD CONSTRAINT step_exec_ctx_fk FOREIGN KEY (step_execution_id) REFERENCES public.batch_step_execution(step_execution_id);
