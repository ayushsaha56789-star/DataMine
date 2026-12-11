# datamine-dialect — the conversion engine

Plain Java 21 + JDBC (no Spring). The connection, schema and migration services all use it.

```
com.datamine.dialect
├── DatabaseType, ConnectionSpec, Dialect, Dialects     engine registry and per-engine rules
├── OracleDialect, SqlServerDialect, PostgresDialect, Db2Dialect
├── jdbc/        JdbcUrls, DriverProperties, DataSources (Hikari), ConnectionTester
├── metadata/    MetadataReader: schemas, tables, columns, PKs, indexes, FKs
├── model/       TableMeta, ColumnMeta, ... (what the source looks like)
├── types/       CanonicalType (portable types), MappedType, TypeMapper, TypeMappingRule
├── ddl/         NameMapper, DefaultTranslator, TableModelBuilder, TargetTable, DdlGenerator
├── data/        SqlBuilder, ValueReader, ValueBinder, Values (moving the rows)
└── transform/   TransformType (catalogue), Transforms, RowTransformer, specs
```

## How a column travels

```
source column ──toCanonical()──▶ CanonicalType ──transforms / override──▶ CanonicalType ──fromCanonical()──▶ target DDL type
source value  ──ValueReader────▶ Java value    ──RowTransformer─────────▶ Java value    ──ValueBinder────▶ INSERT parameter
```

## Tests

```bash
./mvnw -pl datamine-dialect test                                   # unit tests
DATAMINE_IT_PG_HOST=localhost DATAMINE_IT_PG_USER=postgres \
DATAMINE_IT_PG_PASSWORD=secret ./mvnw -pl datamine-dialect test    # + real PostgreSQL copy test
```
