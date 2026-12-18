import {
  CompareStatus,
  ConnectionRequest,
  ConnectionTypeInfo,
  DatabaseType,
  Environment,
  MigrationStatus,
  RunOutcome,
  ScheduleKind,
  ScheduleResult,
  TableTaskStatus,
} from './models';

export interface DbMeta {
  type: DatabaseType;
  label: string;
  short: string;
  vendor: string;
  from: string;
  to: string;
  identifierCase: 'UPPER' | 'LOWER' | 'PRESERVE';
}

export const DB_META: Record<DatabaseType, DbMeta> = {
  ORACLE: {
    type: 'ORACLE',
    label: 'Oracle Database',
    short: 'ORA',
    vendor: 'Oracle',
    from: '#ff4d4d',
    to: '#ff9f43',
    identifierCase: 'UPPER',
  },
  SQLSERVER: {
    type: 'SQLSERVER',
    label: 'Microsoft SQL Server',
    short: 'SQL',
    vendor: 'Microsoft',
    from: '#e11d48',
    to: '#f472b6',
    identifierCase: 'PRESERVE',
  },
  POSTGRESQL: {
    type: 'POSTGRESQL',
    label: 'PostgreSQL',
    short: 'PG',
    vendor: 'PostgreSQL',
    from: '#3b82f6',
    to: '#22d3ee',
    identifierCase: 'LOWER',
  },
  DB2: {
    type: 'DB2',
    label: 'IBM Db2',
    short: 'DB2',
    vendor: 'IBM',
    from: '#6366f1',
    to: '#a855f7',
    identifierCase: 'UPPER',
  },
};

export function dbGradient(type: DatabaseType | null | undefined, angle = 135): string {
  const m = type ? DB_META[type] : null;
  return m ? `linear-gradient(${angle}deg, ${m.from}, ${m.to})` : 'var(--grad)';
}

/** Local fallback when GET /api/connections/types is unavailable. */
export const DEFAULT_CONNECTION_TYPES: ConnectionTypeInfo[] = [
  {
    type: 'ORACLE',
    label: 'Oracle Database',
    defaultPort: 1521,
    databaseLabel: 'Service name / SID',
    defaultDatabase: 'FREEPDB1',
    defaultSchemaHint: 'Usually the user name in UPPER CASE',
    urlTemplate: 'jdbc:oracle:thin:@//{host}:{port}/{database}',
  },
  {
    type: 'SQLSERVER',
    label: 'Microsoft SQL Server',
    defaultPort: 1433,
    databaseLabel: 'Database',
    defaultDatabase: 'master',
    defaultSchemaHint: 'Usually dbo',
    urlTemplate: 'jdbc:sqlserver://{host}:{port};databaseName={database}',
  },
  {
    type: 'POSTGRESQL',
    label: 'PostgreSQL',
    defaultPort: 5432,
    databaseLabel: 'Database',
    defaultDatabase: 'postgres',
    defaultSchemaHint: 'Usually public',
    urlTemplate: 'jdbc:postgresql://{host}:{port}/{database}',
  },
  {
    type: 'DB2',
    label: 'IBM Db2',
    defaultPort: 50000,
    databaseLabel: 'Database',
    defaultDatabase: 'SAMPLE',
    defaultSchemaHint: 'Usually the user name in UPPER CASE',
    urlTemplate: 'jdbc:db2://{host}:{port}/{database}',
  },
];

/** Client-side JDBC URL preview (mirrors the backend's URL builder). */
export function buildJdbcUrl(c: Partial<ConnectionRequest>): string {
  if (c.jdbcUrlOverride && c.jdbcUrlOverride.trim()) return c.jdbcUrlOverride.trim();
  const host = c.host?.trim() || '{host}';
  const port = c.port ?? '{port}';
  const db = c.database?.trim() || '{database}';
  switch (c.type) {
    case 'ORACLE':
      return c.oracleConnectMode === 'SID'
        ? `jdbc:oracle:thin:@${host}:${port}:${db}`
        : `jdbc:oracle:thin:@${c.ssl ? 'tcps://' : '//'}${host}:${port}/${db}`;
    case 'SQLSERVER':
      return `jdbc:sqlserver://${host}:${port};databaseName=${db}${c.ssl ? ';encrypt=true;trustServerCertificate=true' : ';encrypt=false'}`;
    case 'POSTGRESQL':
      return `jdbc:postgresql://${host}:${port}/${db}${c.ssl ? '?sslmode=require' : ''}`;
    case 'DB2':
      return `jdbc:db2://${host}:${port}/${db}${c.ssl ? ':sslConnection=true;' : ''}`;
    default:
      return 'jdbc:…';
  }
}

export function deriveName(name: string, targetType: DatabaseType | null | undefined, nameCase: string): string {
  switch (nameCase) {
    case 'UPPER':
      return name.toUpperCase();
    case 'LOWER':
      return name.toLowerCase();
    case 'PRESERVE':
      return name;
    default: {
      const c = targetType ? DB_META[targetType].identifierCase : 'PRESERVE';
      return c === 'UPPER' ? name.toUpperCase() : c === 'LOWER' ? name.toLowerCase() : name;
    }
  }
}

export const ENV_META: Record<Environment, { label: string; cls: string; icon: string }> = {
  DEV: { label: 'Dev', cls: 'info', icon: 'code' },
  QA: { label: 'QA', cls: 'accent', icon: 'science' },
  STAGING: { label: 'Staging', cls: 'warning', icon: 'construction' },
  PROD: { label: 'Prod', cls: 'danger', icon: 'local_fire_department' },
};

export const STATUS_META: Record<MigrationStatus, { label: string; cls: string; icon: string }> = {
  DRAFT: { label: 'Draft', cls: '', icon: 'edit_note' },
  QUEUED: { label: 'Queued', cls: 'info', icon: 'schedule' },
  RUNNING: { label: 'Running', cls: 'accent', icon: 'sync' },
  STOPPING: { label: 'Stopping', cls: 'warning', icon: 'pause_circle' },
  STOPPED: { label: 'Stopped', cls: 'warning', icon: 'stop_circle' },
  COMPLETED: { label: 'Completed', cls: 'success', icon: 'check_circle' },
  COMPLETED_WITH_WARNINGS: { label: 'Done · warnings', cls: 'warning', icon: 'warning' },
  FAILED: { label: 'Failed', cls: 'danger', icon: 'error' },
};

export const RUN_OUTCOME_META: Record<RunOutcome, { label: string; cls: string; icon: string }> = {
  RUNNING: { label: 'Running', cls: 'accent', icon: 'sync' },
  COMPLETED: { label: 'Completed', cls: 'success', icon: 'check_circle' },
  COMPLETED_WITH_WARNINGS: { label: 'Done · warnings', cls: 'warning', icon: 'warning' },
  FAILED: { label: 'Failed', cls: 'danger', icon: 'error' },
  STOPPED: { label: 'Stopped', cls: 'warning', icon: 'stop_circle' },
  SKIPPED: { label: 'Skipped', cls: '', icon: 'redo' },
  NOT_STARTED: { label: 'Did not start', cls: 'danger', icon: 'block' },
};

export const COMPARE_STATUS_META: Record<CompareStatus, { label: string; cls: string; icon: string }> = {
  PENDING: { label: 'Waiting', cls: '', icon: 'hourglass_empty' },
  RUNNING: { label: 'Comparing', cls: 'accent', icon: 'sync' },
  EQUAL: { label: 'Equal', cls: 'success', icon: 'check_circle' },
  DIFFERENT: { label: 'Different', cls: 'warning', icon: 'difference' },
  FAILED: { label: 'Failed', cls: 'danger', icon: 'error' },
  STOPPED: { label: 'Stopped', cls: '', icon: 'stop_circle' },
};

export const SCHEDULE_KIND_META: Record<ScheduleKind, { label: string; hint: string; icon: string }> = {
  HOURLY: { label: 'Hourly', hint: 'Every few hours', icon: 'schedule' },
  DAILY: { label: 'Daily', hint: 'Every day', icon: 'today' },
  WEEKDAYS: { label: 'Weekdays', hint: 'Monday to Friday', icon: 'work_history' },
  WEEKLY: { label: 'Weekly', hint: 'Days you pick', icon: 'date_range' },
  MONTHLY: { label: 'Monthly', hint: 'Once a month', icon: 'calendar_month' },
  CRON: { label: 'Custom', hint: 'A cron rule', icon: 'code' },
};

export const SCHEDULE_RESULT_META: Record<ScheduleResult, { label: string; cls: string; icon: string }> = {
  STARTED: { label: 'Started', cls: 'success', icon: 'play_circle' },
  SKIPPED: { label: 'Skipped', cls: 'warning', icon: 'redo' },
  NOT_STARTED: { label: 'Did not start', cls: 'danger', icon: 'block' },
};

export const TASK_STATUS_META: Record<TableTaskStatus, { label: string; cls: string; icon: string }> = {
  PENDING: { label: 'Pending', cls: '', icon: 'hourglass_empty' },
  RUNNING: { label: 'Running', cls: 'accent', icon: 'sync' },
  COMPLETED: { label: 'Done', cls: 'success', icon: 'check_circle' },
  FAILED: { label: 'Failed', cls: 'danger', icon: 'error' },
  STOPPED: { label: 'Stopped', cls: 'warning', icon: 'stop_circle' },
  SKIPPED: { label: 'Skipped', cls: '', icon: 'redo' },
};
