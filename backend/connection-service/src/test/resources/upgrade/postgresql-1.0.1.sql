-- The tables DataMine 1.0.1 made for connection-service in PostgreSQL (Hibernate's ddl-auto: update), as in a
-- real database: pg_dump --schema-only without the session settings. UpgradeTest starts the service
-- on them (see OldDatabase).

CREATE TABLE public.connection_profile (
    id character varying(36) NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    created_by character varying(100) NOT NULL,
    database_name character varying(128),
    default_schema character varying(128),
    description character varying(1000),
    environment character varying(10) NOT NULL,
    host character varying(255),
    jdbc_url_override character varying(2000),
    last_test_message character varying(1000),
    last_test_status character varying(10),
    last_tested_at timestamp(6) with time zone,
    name character varying(100) NOT NULL,
    name_key character varying(100) NOT NULL,
    oracle_connect_mode character varying(20),
    password_secret character varying(2048),
    port integer,
    server_version character varying(255),
    ssl boolean NOT NULL,
    db_type character varying(20) NOT NULL,
    updated_at timestamp(6) with time zone NOT NULL,
    updated_by character varying(100),
    username character varying(128),
    version bigint NOT NULL,
    CONSTRAINT connection_profile_db_type_check CHECK (((db_type)::text = ANY ((ARRAY['ORACLE'::character varying, 'SQLSERVER'::character varying, 'POSTGRESQL'::character varying, 'DB2'::character varying])::text[]))),
    CONSTRAINT connection_profile_environment_check CHECK (((environment)::text = ANY ((ARRAY['DEV'::character varying, 'QA'::character varying, 'STAGING'::character varying, 'PROD'::character varying])::text[]))),
    CONSTRAINT connection_profile_last_test_status_check CHECK (((last_test_status)::text = ANY ((ARRAY['SUCCESS'::character varying, 'FAILED'::character varying])::text[])))
);

CREATE TABLE public.connection_property (
    connection_id character varying(36) NOT NULL,
    prop_value character varying(4000),
    prop_key character varying(200) NOT NULL
);

CREATE TABLE public.connection_tag (
    connection_id character varying(36) NOT NULL,
    tag character varying(40)
);

ALTER TABLE ONLY public.connection_profile
    ADD CONSTRAINT connection_profile_pkey PRIMARY KEY (id);

ALTER TABLE ONLY public.connection_property
    ADD CONSTRAINT connection_property_pkey PRIMARY KEY (connection_id, prop_key);

ALTER TABLE ONLY public.connection_profile
    ADD CONSTRAINT uk_connection_name UNIQUE (name_key);

ALTER TABLE ONLY public.connection_tag
    ADD CONSTRAINT ukinqaohxb757n09rl7f8rq0g9k UNIQUE (connection_id, tag);

ALTER TABLE ONLY public.connection_tag
    ADD CONSTRAINT fknmf30jpssq4533i0r9xvyux7e FOREIGN KEY (connection_id) REFERENCES public.connection_profile(id);

ALTER TABLE ONLY public.connection_property
    ADD CONSTRAINT fkplpk62bjw8i6qmx784wn5ji0v FOREIGN KEY (connection_id) REFERENCES public.connection_profile(id);
