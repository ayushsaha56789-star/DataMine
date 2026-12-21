import { buildJdbcUrl, DB_META, dbGradient, DEFAULT_CONNECTION_TYPES, deriveName } from './db-meta';
import { ConnectionRequest, DatabaseType } from './models';

const at = (type: DatabaseType, more: Partial<ConnectionRequest> = {}): Partial<ConnectionRequest> => ({
  type,
  host: 'db.example.com',
  port: 1000,
  database: 'sales',
  ...more,
});

// The same URLs as the backend makes (datamine-dialect, JdbcUrls): the preview is what the service will use.
describe('the JDBC URL preview', () => {
  it('builds each engine’s URL', () => {
    expect(buildJdbcUrl(at('ORACLE'))).toBe('jdbc:oracle:thin:@//db.example.com:1000/sales');
    expect(buildJdbcUrl(at('SQLSERVER'))).toBe('jdbc:sqlserver://db.example.com:1000;databaseName=sales;encrypt=false');
    expect(buildJdbcUrl(at('POSTGRESQL'))).toBe('jdbc:postgresql://db.example.com:1000/sales');
    expect(buildJdbcUrl(at('DB2'))).toBe('jdbc:db2://db.example.com:1000/sales');
  });

  it('asks each engine for encryption in its own way', () => {
    expect(buildJdbcUrl(at('ORACLE', { ssl: true }))).toBe('jdbc:oracle:thin:@tcps://db.example.com:1000/sales');
    expect(buildJdbcUrl(at('SQLSERVER', { ssl: true }))).toBe(
      'jdbc:sqlserver://db.example.com:1000;databaseName=sales;encrypt=true;trustServerCertificate=true',
    );
    expect(buildJdbcUrl(at('POSTGRESQL', { ssl: true }))).toBe(
      'jdbc:postgresql://db.example.com:1000/sales?sslmode=require',
    );
    expect(buildJdbcUrl(at('DB2', { ssl: true }))).toBe('jdbc:db2://db.example.com:1000/sales:sslConnection=true;');
  });

  it('connects to an Oracle SID when asked', () => {
    expect(buildJdbcUrl(at('ORACLE', { oracleConnectMode: 'SID', database: 'ORCL' }))).toBe(
      'jdbc:oracle:thin:@db.example.com:1000:ORCL',
    );
  });

  it('shows what is still missing, and an override as it is', () => {
    expect(buildJdbcUrl({ type: 'POSTGRESQL', host: '  ', database: '' })).toBe(
      'jdbc:postgresql://{host}:{port}/{database}',
    );
    expect(buildJdbcUrl(at('DB2', { jdbcUrlOverride: '  jdbc:db2://other:50001/X  ' }))).toBe(
      'jdbc:db2://other:50001/X',
    );
    expect(buildJdbcUrl({})).toBe('jdbc:…');
  });

  it('offers a default port and database for every engine, filled in the same way', () => {
    expect(DEFAULT_CONNECTION_TYPES.map((t) => t.type).sort()).toEqual(['DB2', 'ORACLE', 'POSTGRESQL', 'SQLSERVER']);
    for (const t of DEFAULT_CONNECTION_TYPES) {
      const url = buildJdbcUrl({ type: t.type, host: 'h', port: t.defaultPort, database: t.defaultDatabase });
      const template = t.urlTemplate
        .replace('{host}', 'h')
        .replace('{port}', String(t.defaultPort))
        .replace('{database}', t.defaultDatabase);
      expect(url.startsWith(template), `${t.type}: ${url} starts with ${template}`).toBe(true);
    }
  });
});

describe('names on the target', () => {
  it('follows the target engine unless told otherwise', () => {
    expect(deriveName('Orders', 'ORACLE', 'TARGET_DEFAULT')).toBe('ORDERS');
    expect(deriveName('Orders', 'DB2', 'TARGET_DEFAULT')).toBe('ORDERS');
    expect(deriveName('Orders', 'POSTGRESQL', 'TARGET_DEFAULT')).toBe('orders');
    expect(deriveName('Orders', 'SQLSERVER', 'TARGET_DEFAULT')).toBe('Orders');
    expect(deriveName('Orders', 'POSTGRESQL', 'UPPER')).toBe('ORDERS');
    expect(deriveName('ORDERS', 'ORACLE', 'LOWER')).toBe('orders');
    expect(deriveName('Orders', 'ORACLE', 'PRESERVE')).toBe('Orders');
    expect(deriveName('Orders', null, 'TARGET_DEFAULT')).toBe('Orders');
  });

  it('colours each engine, and anything else with the accent', () => {
    expect(dbGradient('POSTGRESQL', 90)).toBe(
      `linear-gradient(90deg, ${DB_META.POSTGRESQL.from}, ${DB_META.POSTGRESQL.to})`,
    );
    expect(dbGradient(null)).toBe('var(--grad)');
  });
});
