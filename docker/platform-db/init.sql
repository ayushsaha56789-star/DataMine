-- DataMine's own database in Docker (compose.yml, service platform-db): one database per service.
-- The postgres image creates datamine_auth itself (POSTGRES_DB) and runs this once, on an empty volume.
CREATE DATABASE datamine_connections OWNER datamine;
CREATE DATABASE datamine_schema OWNER datamine;
CREATE DATABASE datamine_migrations OWNER datamine;
