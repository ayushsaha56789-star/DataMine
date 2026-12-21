-- Rows as DataMine 1.0.1 kept them, for UpgradeTest: a saved connection with a driver property and two tags.
insert into connection_profile (id, created_at, created_by, database_name, default_schema, description, environment,
        host, last_test_message, last_test_status, last_tested_at, name, name_key, password_secret, port,
        server_version, ssl, db_type, updated_at, updated_by, username, version)
    values ('3f2b8c1e-5d4a-4c7b-9e1f-0a6b2c3d4e5f', current_timestamp, 'ada', 'sales', 'public', 'Reporting copy',
        'PROD', 'sales-db.example.com', 'Connected', 'SUCCESS', current_timestamp, 'Sales', 'sales',
        'not-an-encrypted-password', 5432, 'PostgreSQL 16.4', true, 'POSTGRESQL', current_timestamp, 'ed',
        'reporter', 3);
insert into connection_property (connection_id, prop_key, prop_value)
    values ('3f2b8c1e-5d4a-4c7b-9e1f-0a6b2c3d4e5f', 'connectTimeout', '10');
insert into connection_tag (connection_id, tag) values ('3f2b8c1e-5d4a-4c7b-9e1f-0a6b2c3d4e5f', 'sales');
insert into connection_tag (connection_id, tag) values ('3f2b8c1e-5d4a-4c7b-9e1f-0a6b2c3d4e5f', 'reporting');
