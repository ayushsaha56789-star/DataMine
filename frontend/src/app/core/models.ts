// Types mirroring docs/API.md (the REST contract shared with the backend).

export type DatabaseType = 'ORACLE' | 'SQLSERVER' | 'POSTGRESQL' | 'DB2';
export const DATABASE_TYPES: DatabaseType[] = ['ORACLE', 'SQLSERVER', 'POSTGRESQL', 'DB2'];

export type Environment = 'DEV' | 'QA' | 'STAGING' | 'PROD';
export const ENVIRONMENTS: Environment[] = ['DEV', 'QA', 'STAGING', 'PROD'];

export type ThemeMode = 'dark' | 'light' | 'system';
export type Accent = 'violet' | 'lime' | 'sunset' | 'ocean' | 'mint';

export type PermissionCode =
  | 'DASHBOARD_VIEW'
  | 'CONNECTION_READ'
  | 'CONNECTION_WRITE'
  | 'CONNECTION_USE'
  | 'QUERY_RUN'
  | 'SCHEMA_READ'
  | 'SCHEMA_SYNC'
  | 'MIGRATION_READ'
  | 'MIGRATION_RUN'
  | 'USER_MANAGE'
  | 'ROLE_MANAGE'
  | 'AUDIT_READ'
  | 'SYSTEM_MONITOR'
  | 'INTEGRATION_MANAGE';

export interface Page<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface ProblemDetail {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  instance?: string;
  errors?: Record<string, string>;
  /** The request's trace: the reference to look it up by in DataMine's logs and in a trace viewer. */
  traceId?: string;
}

// ── Auth ──────────────────────────────────────────────────────
export interface UserProfile {
  id: number;
  username: string;
  fullName: string;
  email: string | null;
  roles: string[];
  permissions: string[];
  theme: ThemeMode | null;
  accent: string | null;
  lastLoginAt: string | null;
  createdAt: string;
  /** The password is one someone else chose: until the user chooses their own, nothing else works. */
  mustChangePassword: boolean;
}

export interface LoginResponse {
  accessToken: string;
  tokenType: string;
  expiresIn: number;
  user: UserProfile;
}

/** Where someone is signed in: one sign-in, kept going by its browser's session cookie. */
export interface SessionInfo {
  id: string;
  /** The session of this browser. */
  current: boolean;
  createdAt: string;
  lastUsedAt: string;
  /** When it ends unless it is used before: 8 hours after its last use, 24 hours after signing in at most. */
  endsAt: string;
  userAgent: string | null;
  address: string | null;
}

export interface EndedSessions {
  ended: number;
}

export interface ProfileUpdate {
  fullName: string;
  email: string | null;
  theme: ThemeMode;
  accent: string;
}

// ── Users / roles / audit ─────────────────────────────────────
export interface RoleRef {
  id: number;
  name: string;
  color: string | null;
}

export interface UserDto {
  id: number;
  username: string;
  fullName: string;
  email: string | null;
  enabled: boolean;
  /** The password is one an administrator chose: the user chooses their own at the next sign-in. */
  mustChangePassword: boolean;
  /** Addresses from which signing in as this user waits after wrong passwords (a new password clears them). */
  slowedSignIns: number;
  roles: RoleRef[];
  createdAt: string;
  lastLoginAt: string | null;
  /** Sessions that have not ended: browsers where the user is signed in. */
  activeSessions: number;
}

export interface UserCreate {
  username: string;
  fullName: string;
  email: string | null;
  password: string;
  roleIds: number[];
  enabled: boolean;
}

export interface UserUpdate {
  fullName: string;
  email: string | null;
  roleIds: number[];
  enabled: boolean;
}

export interface PermissionDto {
  code: string;
  group: string;
  label: string;
  description: string;
}

export interface RoleDto {
  id: number;
  name: string;
  description: string | null;
  color: string | null;
  system: boolean;
  permissions: string[];
  userCount: number;
  createdAt: string;
}

export interface RoleRequest {
  name: string;
  description: string;
  color: string;
  permissions: string[];
}

export type Outcome = 'SUCCESS' | 'FAILURE';

export interface AuditEventDto {
  id: number;
  timestamp: string;
  username: string;
  service: string;
  action: string;
  target: string | null;
  details: string | null;
  outcome: Outcome;
  ip: string | null;
}

export interface AuditQuery {
  search?: string;
  action?: string;
  username?: string;
  outcome?: Outcome | '';
  from?: string;
  to?: string;
  page?: number;
  size?: number;
}

export interface AdminStats {
  users: number;
  enabledUsers: number;
  roles: number;
  logins24h: number;
  failedLogins24h: number;
  recentActivity: AuditEventDto[];
}

// ── Connections ───────────────────────────────────────────────
export interface ConnectionTypeInfo {
  type: DatabaseType;
  label: string;
  defaultPort: number;
  databaseLabel: string;
  defaultDatabase: string;
  defaultSchemaHint: string;
  urlTemplate: string;
}

export type OracleConnectMode = 'SERVICE_NAME' | 'SID';

export interface ConnectionRequest {
  name: string;
  type: DatabaseType;
  host: string;
  port: number | null;
  database: string;
  username: string;
  password?: string | null;
  defaultSchema: string | null;
  environment: Environment;
  ssl: boolean;
  oracleConnectMode: OracleConnectMode | null;
  jdbcUrlOverride: string | null;
  properties: Record<string, string>;
  description: string | null;
  tags: string[];
}

export type TestStatus = 'SUCCESS' | 'FAILED';

export interface ConnectionDto extends Omit<ConnectionRequest, 'password'> {
  id: string;
  hasPassword: boolean;
  jdbcUrl: string;
  lastTestStatus: TestStatus | null;
  lastTestMessage: string | null;
  lastTestedAt: string | null;
  serverVersion: string | null;
  createdBy: string;
  createdAt: string;
  updatedBy: string | null;
  updatedAt: string;
}

export interface TestResult {
  success: boolean;
  message: string;
  latencyMs: number;
  databaseProduct: string | null;
  databaseVersion: string | null;
  driverVersion: string | null;
  jdbcUrl: string;
}

export interface TableSummary {
  schema: string;
  name: string;
  type: 'TABLE' | 'VIEW';
  remarks: string | null;
}

export interface ColumnInfo {
  name: string;
  position: number;
  typeName: string;
  size: number | null;
  scale: number | null;
  nullable: boolean;
  defaultValue: string | null;
  autoIncrement: boolean;
  remarks: string | null;
  displayType: string;
}

export type FkRule = 'NO_ACTION' | 'CASCADE' | 'SET_NULL' | 'RESTRICT' | 'SET_DEFAULT';

export interface TableDetail {
  schema: string;
  name: string;
  type: 'TABLE' | 'VIEW';
  remarks: string | null;
  columns: ColumnInfo[];
  primaryKey: { name: string | null; columns: string[] } | null;
  indexes: { name: string; unique: boolean; columns: string[] }[];
  foreignKeys: {
    name: string;
    columns: string[];
    refSchema: string;
    refTable: string;
    refColumns: string[];
    onDelete: FkRule;
  }[];
}

export type CellValue = string | number | boolean | null;

export interface PreviewData {
  columns: string[];
  rows: CellValue[][];
  truncated: boolean;
}

// ── SQL workspace ──────────────────────────────────────────────

export interface QueryRequest {
  sql: string;
  schema?: string | null;
  maxRows?: number;
  /** Chosen by the caller, to stop the query with POST /api/queries/running/{runId}/stop. */
  runId?: string;
}

export interface QueryColumn {
  name: string;
  /** The database's type name, e.g. varchar(40) or NUMBER(10,2). */
  type: string;
  /** Canonical kind: INTEGER, DECIMAL, VARCHAR, TIMESTAMP, … */
  kind: string;
  numeric: boolean;
}

export interface QueryResult {
  columns: QueryColumn[];
  rows: CellValue[][];
  rowCount: number;
  truncated: boolean;
  rowLimit: number;
  /** The rows stopped early because the result grew too large to send. */
  sizeLimited: boolean;
  durationMs: number;
}

export type QueryOutcome = 'SUCCESS' | 'FAILED' | 'REFUSED' | 'STOPPED' | 'TIMEOUT';

export interface QueryHistoryEntry {
  id: number;
  connectionId: string;
  connectionName: string | null;
  schema: string | null;
  sql: string;
  outcome: QueryOutcome;
  message: string | null;
  rowCount: number | null;
  truncated: boolean;
  durationMs: number | null;
  ranAt: string;
}

export interface SavedQueryRequest {
  name: string;
  description?: string | null;
  sql: string;
  connectionId?: string | null;
  schema?: string | null;
  shared: boolean;
}

export interface SavedQuery {
  id: number;
  name: string;
  description: string | null;
  sql: string;
  connectionId: string | null;
  /** Null when the connection was deleted. */
  connectionName: string | null;
  schema: string | null;
  shared: boolean;
  owner: string;
  /** The viewer owns it and may change or delete it. */
  mine: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface ConnectionStats {
  total: number;
  byType: Partial<Record<DatabaseType, number>>;
  byEnvironment: Partial<Record<Environment, number>>;
  healthy: number;
  failing: number;
  untested: number;
}

// ── Schema sync ───────────────────────────────────────────────
export type IdentifierCase = 'UPPER' | 'LOWER' | 'PRESERVE';
export type NameCase = 'TARGET_DEFAULT' | 'PRESERVE' | 'UPPER' | 'LOWER';
export type ExistingTableStrategy = 'SKIP' | 'ALTER_ADD_COLUMNS' | 'DROP_AND_CREATE';

export interface DialectInfo {
  type: DatabaseType;
  label: string;
  maxIdentifierLength: number;
  identifierCase: IdentifierCase;
}

export interface TypeMappingRow {
  sourceType: string;
  canonical: string;
  targetType: string;
  lossy: boolean;
  note: string | null;
  ruleApplied: boolean;
}

export interface MappingRuleDto {
  id: number;
  sourceDb: DatabaseType | null;
  sourceTypeName: string;
  targetDb: DatabaseType | null;
  targetDefinition: string;
  description: string | null;
  createdBy: string;
  createdAt: string;
}

export interface MappingRuleRequest {
  sourceDb: DatabaseType | null;
  sourceTypeName: string;
  targetDb: DatabaseType | null;
  targetDefinition: string;
  description: string | null;
}

export interface SyncOptions {
  nameCase: NameCase;
  includePrimaryKeys: boolean;
  includeIndexes: boolean;
  includeForeignKeys: boolean;
  includeDefaults: boolean;
  includeIdentity: boolean;
  existingTableStrategy: ExistingTableStrategy;
}

export interface SyncRequest {
  sourceConnectionId: string;
  sourceSchema: string;
  targetConnectionId: string;
  targetSchema: string;
  tables: string[];
  options: SyncOptions;
}

export type ApplyPhase = 'ALL' | 'TABLES' | 'FOREIGN_KEYS';

export interface ApplyRequest extends SyncRequest {
  phase: ApplyPhase;
  continueOnError: boolean;
  /** Target names of every table the plan recreates (drop + create); required to run a plan that drops tables. */
  confirmDropTables: string[];
}

export interface EndpointRef {
  connectionId: string;
  connectionName: string;
  type: DatabaseType;
  schema: string;
}

export type TargetStatus = 'MISSING' | 'EXISTS_MATCH' | 'EXISTS_DIFF';
export type PlanAction = 'CREATE' | 'ALTER' | 'RECREATE' | 'SKIP' | 'NONE';

export interface ColumnMapping {
  sourceName: string;
  targetName: string;
  sourceType: string;
  targetType: string;
  nullable: boolean;
  primaryKey: boolean;
  identity: boolean;
  defaultValue: string | null;
  warning: string | null;
  ruleApplied: boolean;
}

export interface TablePlan {
  sourceTable: string;
  targetTable: string;
  targetStatus: TargetStatus;
  action: PlanAction;
  columns: ColumnMapping[];
  statements: string[];
  warnings: string[];
  differences: string[];
}

export interface SyncPlan {
  source: EndpointRef;
  target: EndpointRef;
  generatedAt: string;
  summary: {
    tables: number;
    create: number;
    alter: number;
    recreate: number;
    skip: number;
    unchanged: number;
    warnings: number;
    statements: number;
  };
  tables: TablePlan[];
  /** Foreign keys of other tables that point to a recreated table; dropped before the tables run. */
  foreignKeyDropStatements: string[];
  foreignKeyStatements: string[];
}

export type RunStatus = 'SUCCESS' | 'PARTIAL' | 'FAILED';

export interface StatementResult {
  table: string | null;
  sql: string;
  success: boolean;
  error: string | null;
  durationMs: number;
}

export interface ApplyResult {
  runId: number;
  status: RunStatus;
  executed: number;
  failed: number;
  skipped: number;
  durationMs: number;
  statements: StatementResult[];
}

export interface SyncRun {
  id: number;
  sourceConnectionName: string;
  sourceType: DatabaseType;
  sourceSchema: string;
  targetConnectionName: string;
  targetType: DatabaseType;
  targetSchema: string;
  phase: ApplyPhase;
  strategy: ExistingTableStrategy | null;
  tables: number;
  executed: number;
  failed: number;
  skipped: number;
  status: RunStatus;
  startedBy: string;
  startedAt: string;
  durationMs: number;
  statements?: StatementResult[];
}

// ── Migrations ────────────────────────────────────────────────
export type MigrationStatus =
  'DRAFT' | 'QUEUED' | 'RUNNING' | 'STOPPING' | 'STOPPED' | 'COMPLETED' | 'COMPLETED_WITH_WARNINGS' | 'FAILED';

export const ACTIVE_STATUSES: MigrationStatus[] = ['QUEUED', 'RUNNING', 'STOPPING'];
/** `restart` resumes these where they stopped. */
export const RESUMABLE_STATUSES: MigrationStatus[] = ['FAILED', 'STOPPED'];

export type TableTaskStatus = 'PENDING' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'STOPPED' | 'SKIPPED';
/**
 * TRUNCATE_INSERT empties each target table first; APPEND adds rows; UPSERT updates the rows whose primary key is on
 * the target and inserts the others.
 */
export type LoadMode = 'APPEND' | 'TRUNCATE_INSERT' | 'UPSERT';

export interface MigrationOptions {
  chunkSize: number;
  fetchSize: number;
  parallelism: number;
  loadMode: LoadMode;
  createMissingTables: boolean;
  nameCase: NameCase;
  includeIndexes: boolean;
  applyForeignKeys: boolean;
  resetIdentity: boolean;
  validateRowCounts: boolean;
  maxErrorRows: number;
  /** After every run, compare the copied rows with the source (differences make the run "with warnings"). */
  compareAfterRun?: boolean;
}

// Transformations (per table, optional) ────────────────────────
/** Flat transform object: `{ type: 'MASK', keepLast: 4, maskChar: '*' }` */
export interface TransformSpec {
  type: string;
  [param: string]: unknown;
}

export interface ColumnSpec {
  source: string;
  target?: string | null;
  include?: boolean;
  targetDataType?: string | null;
  transforms?: TransformSpec[];
}

export type ComputedKind = 'CONSTANT' | 'NOW' | 'UUID' | 'TEMPLATE';
export const COMPUTED_KINDS: ComputedKind[] = ['CONSTANT', 'NOW', 'UUID', 'TEMPLATE'];

export interface ComputedColumnSpec {
  target: string;
  dataType: string;
  kind: ComputedKind;
  value?: string | null;
}

export interface TableSpec {
  sourceTable: string;
  targetTable?: string | null;
  whereClause?: string | null;
  rowLimit?: number | null;
  columns?: ColumnSpec[];
  computedColumns?: ComputedColumnSpec[];
  /**
   * Copy only rows whose value in this source column (a growing number, date or timestamp) is above where the last
   * completed copy stopped. Needs the load mode APPEND or UPSERT and no row limit.
   */
  incrementalColumn?: string | null;
}

export const PORTABLE_TYPES = [
  'BOOLEAN',
  'SMALLINT',
  'INTEGER',
  'BIGINT',
  'DECIMAL(p,s)',
  'DECIMAL',
  'REAL',
  'DOUBLE',
  'CHAR(n)',
  'VARCHAR(n)',
  'NCHAR(n)',
  'NVARCHAR(n)',
  'CLOB',
  'NCLOB',
  'BINARY(n)',
  'VARBINARY(n)',
  'BLOB',
  'DATE',
  'TIME',
  'TIMESTAMP',
  'TIMESTAMP_TZ',
  'UUID',
  'JSON',
  'XML',
];

export type TransformParamKind = 'text' | 'number' | 'boolean' | 'select' | 'mapping';

export interface TransformParam {
  name: string;
  label: string;
  kind: TransformParamKind;
  required: boolean;
  defaultValue: string | null;
  options: string[] | null;
}

export interface TransformType {
  type: string;
  label: string;
  category: string;
  description: string;
  outputType: string | null;
  params: TransformParam[];
}

export interface PreviewRequest {
  sourceConnectionId: string;
  sourceSchema: string;
  targetType: DatabaseType | null;
  table: TableSpec;
  limit: number;
}

export interface PreviewColumn {
  target: string;
  source: string | null;
  computed: boolean;
  transforms: string[];
  targetType: string | null;
}

export interface PreviewRow {
  before: Record<string, CellValue>;
  after: Record<string, CellValue> | null;
  error: string | null;
}

export interface TransformPreview {
  sourceTable: string;
  targetTable: string;
  columns: PreviewColumn[];
  rows: PreviewRow[];
}

export interface MigrationRequest {
  name: string;
  description: string | null;
  sourceConnectionId: string;
  sourceSchema: string;
  targetConnectionId: string;
  targetSchema: string;
  tables: TableSpec[];
  options: MigrationOptions;
  startNow: boolean;
}

export interface MigrationSummary {
  id: number;
  name: string;
  status: MigrationStatus;
  sourceType: DatabaseType;
  sourceConnectionName: string;
  sourceSchema: string;
  targetType: DatabaseType;
  targetConnectionName: string;
  targetSchema: string;
  tableCount: number;
  tablesCompleted: number;
  rowsTotal: number;
  rowsWritten: number;
  progress: number;
  attempt: number;
  createdBy: string;
  createdAt: string;
  startedAt: string | null;
  endedAt: string | null;
  durationMs: number | null;
  /** When its schedule starts it next (null: no schedule, or switched off). */
  nextRunAt?: string | null;
}

/** One action on several migrations: START a fresh run, RESUME a failed or stopped one, STOP, DELETE. */
export type BulkAction = 'START' | 'RESUME' | 'STOP' | 'DELETE';

export interface BulkItem {
  id: number;
  /** Null when there is no migration with this id. */
  name: string | null;
  ok: boolean;
  /** Its status afterwards; null once deleted. */
  status: MigrationStatus | null;
  /** Why it was not changed. */
  message: string | null;
}

export interface BulkResult {
  action: BulkAction;
  succeeded: number;
  failed: number;
  results: BulkItem[];
}

export interface TableTask {
  id: number;
  sourceTable: string;
  targetTable: string;
  whereClause: string | null;
  rowLimit?: number | null;
  columns?: ColumnSpec[] | null;
  computedColumns?: ComputedColumnSpec[] | null;
  incrementalColumn?: string | null;
  /** Where the next incremental copy starts (the highest value copied so far), null before the first. */
  lastMark?: string | null;
  /** The rows this run reads: above windowFrom (null: from the start) up to windowTo. */
  windowFrom?: string | null;
  windowTo?: string | null;
  status: TableTaskStatus;
  rowsTotal: number;
  rowsRead: number;
  rowsWritten: number;
  rowsSkipped: number;
  /** Rows of rowsWritten that were new on the target; the others updated existing rows (UPSERT). */
  rowsInserted?: number;
  rowsUpdated?: number;
  progress: number;
  rowsPerSecond: number | null;
  startedAt: string | null;
  endedAt: string | null;
  durationMs: number | null;
  errorMessage: string | null;
  validation: 'MATCH' | 'MISMATCH' | null;
  targetRowCount: number | null;
}

export interface MigrationDetail extends MigrationSummary {
  description: string | null;
  sourceConnectionId: string;
  targetConnectionId: string;
  options: MigrationOptions;
  /** Run number: start begins run N+1 from zero; restart continues the same run (attempt + 1). */
  run: number;
  startedBy: string | null;
  rowsRead: number;
  rowsSkipped: number;
  /** Rows that updated an existing target row (UPSERT). */
  rowsUpdated?: number;
  rowsPerSecond: number | null;
  /** Problems found by the finishing step (indexes, keys, identity, row counts). */
  warnings: number;
  errorMessage: string | null;
  tables: TableTask[];
  /** Its schedule, if it has one. */
  schedule?: Schedule | null;
  /** Whether the signed-in user gets a message whenever a run of it ends. */
  watching?: boolean;
  /** How many people watch it. */
  watchers?: number;
  /** Its newest data compare, if it has one. */
  comparison?: ComparisonSummary | null;
}

// ── Data compare ──────────────────────────────────────────────
export type CompareStatus = 'PENDING' | 'RUNNING' | 'EQUAL' | 'DIFFERENT' | 'FAILED' | 'STOPPED';
/** KEYS: row by row, matched on the primary key. COUNT: numbers of rows only (no primary key). */
export type CompareMethod = 'KEYS' | 'COUNT';

/** A data compare without its tables; while it runs, totals add up the tables compared so far. */
export interface ComparisonSummary {
  id: number;
  migrationId: number;
  /** The run the target was left by (0: never run). */
  run: number;
  /** Part of a run (compare after every run), not started by hand. */
  afterRun: boolean;
  status: CompareStatus;
  startedBy: string | null;
  startedAt: string;
  endedAt: string | null;
  durationMs: number | null;
  tableCount: number;
  tablesDone: number;
  tablesEqual: number;
  tablesDifferent: number;
  tablesFailed: number;
  rowsCompared: number;
  rowsMatching: number;
  rowsMissing: number;
  rowsDifferent: number;
  rowsExtra: number;
  rowsSkipped: number;
  /** 0 to 100. */
  progress: number;
  message: string | null;
}

/** A row the compare found wrong. Without CONNECTION_USE, key and values are null. */
export interface CompareSample {
  kind: 'MISSING' | 'DIFFERENT' | 'EXTRA';
  key: string | null;
  columns: { column: string; source: string | null; target: string | null }[];
}

export interface ComparisonTable {
  id: number;
  sourceTable: string;
  targetTable: string;
  method: CompareMethod | null;
  status: CompareStatus;
  sourceRows: number;
  targetRows: number;
  rowsRead: number;
  matching: number;
  missing: number;
  different: number;
  extra: number;
  skipped: number;
  progress: number;
  /** Differences per target column. */
  columns: Record<string, number>;
  samples: CompareSample[];
  message: string | null;
  startedAt: string | null;
  endedAt: string | null;
  durationMs: number | null;
}

export interface ComparisonDetail {
  comparison: ComparisonSummary;
  tables: ComparisonTable[];
  /** Sample keys and values are left out (seeing them needs CONNECTION_USE). */
  valuesHidden: boolean;
}

// ── Schedules and run history ─────────────────────────────────
export type ScheduleKind = 'HOURLY' | 'DAILY' | 'WEEKDAYS' | 'WEEKLY' | 'MONTHLY' | 'CRON';
export type ScheduleResult = 'STARTED' | 'SKIPPED' | 'NOT_STARTED';
export type WeekDay = 'MON' | 'TUE' | 'WED' | 'THU' | 'FRI' | 'SAT' | 'SUN';
export const WEEK_DAYS: WeekDay[] = ['MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT', 'SUN'];
/** Every few hours, spread evenly over the day. */
export const SCHEDULE_HOURS = [1, 2, 3, 4, 6, 8, 12];
/** dayOfMonth of a monthly schedule that runs on the last day. */
export const LAST_DAY = -1;

export interface ScheduleRequest {
  enabled?: boolean;
  kind: ScheduleKind;
  everyHours?: number | null;
  minute?: number | null;
  /** HH:mm, in timeZone. */
  time?: string | null;
  days?: WeekDay[] | null;
  dayOfMonth?: number | null;
  /** Five fields (minute hour day month weekday), six with seconds, or a macro such as @daily. */
  cron?: string | null;
  /** IANA name, e.g. Europe/Berlin; UTC when empty. */
  timeZone?: string | null;
}

export interface Schedule {
  enabled: boolean;
  kind: ScheduleKind;
  everyHours: number | null;
  minute: number | null;
  time: string | null;
  days: WeekDay[];
  dayOfMonth: number | null;
  cron: string | null;
  /** The rule as a six-field cron expression. */
  expression: string;
  timeZone: string;
  description: string;
  /** Runs start as this user, with their permissions at that moment: whoever saved the schedule last. */
  owner: string;
  nextRunAt: string | null;
  /** The next times, ISO with the zone's offset. */
  nextRuns: string[];
  lastRunAt: string | null;
  lastResult: ScheduleResult | null;
  lastMessage: string | null;
  /** Why DataMine switched it off (the owner cannot run it any more, or it kept failing to start). */
  pausedReason: string | null;
  updatedBy: string;
  updatedAt: string;
}

export interface SchedulePreview {
  expression: string;
  description: string;
  timeZone: string;
  nextRuns: string[];
}

export interface ScheduleItem {
  migrationId: number;
  migrationName: string;
  status: MigrationStatus;
  sourceType: DatabaseType;
  sourceConnectionName: string;
  targetType: DatabaseType;
  targetConnectionName: string;
  schedule: Schedule;
}

export type RunTrigger = 'MANUAL' | 'SCHEDULE';
export type RunOutcome =
  'RUNNING' | 'COMPLETED' | 'COMPLETED_WITH_WARNINGS' | 'FAILED' | 'STOPPED' | 'SKIPPED' | 'NOT_STARTED';

/** One run in a migration's history; a time its schedule skipped or could not start has no run number. */
export interface RunRecord {
  id: number;
  run: number | null;
  attempts: number;
  trigger: RunTrigger;
  startedBy: string | null;
  startedAt: string;
  endedAt: string | null;
  durationMs: number | null;
  outcome: RunOutcome;
  rowsRead: number;
  rowsWritten: number;
  rowsInserted: number;
  rowsUpdated: number;
  rowsSkipped: number;
  tables: number;
  tablesCompleted: number;
  warnings: number;
  message: string | null;
  /** The trace of the click (or schedule) that started the run's latest attempt. */
  traceId?: string | null;
}

export type LogLevel = 'INFO' | 'WARN' | 'ERROR';

export interface MigrationLog {
  id: number;
  timestamp: string;
  level: LogLevel;
  table: string | null;
  message: string;
}

export interface MigrationStats {
  total: number;
  running: number;
  completed: number;
  failed: number;
  stopped: number;
  rowsMigrated: number;
  successRate: number;
  rowsPerDay: { date: string; rows: number; jobs: number }[];
  byTargetType: Partial<Record<DatabaseType, number>>;
  recent: MigrationSummary[];
}

// ── Notifications and webhooks ────────────────────────────────
export type EventType =
  | 'RUN_COMPLETED'
  | 'RUN_COMPLETED_WITH_WARNINGS'
  | 'RUN_FAILED'
  | 'RUN_STOPPED'
  | 'SCHEDULE_SKIPPED'
  | 'SCHEDULE_NOT_STARTED'
  | 'SCHEDULE_PAUSED'
  | 'WEBHOOK_TEST'
  | 'WEBHOOK_PAUSED';
export type NotificationLevel = 'INFO' | 'SUCCESS' | 'WARNING' | 'ERROR';

/** A message for the signed-in user (the bell). */
export interface AppNotification {
  id: number;
  type: EventType;
  level: NotificationLevel;
  title: string;
  message: string | null;
  migrationId: number | null;
  run: number | null;
  createdAt: string;
  read: boolean;
}

export interface NotificationSummary {
  unread: number;
  /** The newest message's id: a higher one than last time means something new arrived. */
  latestId: number | null;
}

export interface WatchState {
  watching: boolean;
  watchers: number;
}

export type WebhookKind = 'SLACK' | 'TEAMS' | 'JSON';
export type DeliveryStatus = 'PENDING' | 'RETRYING' | 'DELIVERED' | 'FAILED';

/** An event a webhook can subscribe to. */
export interface EventTypeInfo {
  type: EventType;
  /** As webhooks name it, e.g. run.failed. */
  code: string;
  level: NotificationLevel;
  label: string;
  description: string;
}

export interface WebhookRequest {
  name: string;
  kind: WebhookKind;
  /** Required to add one; blank when editing keeps the saved address. */
  url?: string | null;
  events: EventType[];
  enabled?: boolean;
}

/** A webhook: its address only as a hint, never its secret. */
export interface Webhook {
  id: number;
  name: string;
  kind: WebhookKind;
  urlHint: string;
  events: EventType[];
  enabled: boolean;
  /** Why DataMine switched it off (its deliveries kept failing). */
  pausedReason: string | null;
  failuresInRow: number;
  lastDeliveryAt: string | null;
  lastDeliveryStatus: DeliveryStatus | null;
  /** Deliveries waiting to be sent or tried again. */
  openDeliveries: number;
  createdBy: string;
  createdAt: string;
  updatedBy: string;
  updatedAt: string;
}

/** A new webhook and its signing secret: the only time the secret is shown. */
export interface WebhookCreated {
  webhook: Webhook;
  secret: string;
}

export interface WebhookDelivery {
  id: number;
  webhookId: number;
  eventId: string;
  eventType: EventType;
  eventCode: string;
  title: string | null;
  status: DeliveryStatus;
  attempts: number;
  createdAt: string;
  nextAttemptAt: string | null;
  lastAttemptAt: string | null;
  deliveredAt: string | null;
  responseStatus: number | null;
  error: string | null;
  durationMs: number | null;
  /** DataMine's JSON for the event (Slack and Teams get a message made from it). */
  payload: string;
}

export interface WebhookTestResult {
  ok: boolean;
  responseStatus: number | null;
  error: string | null;
  durationMs: number | null;
  delivery: WebhookDelivery;
}

// ── System ────────────────────────────────────────────────────
export type HealthStatus = 'UP' | 'DOWN' | 'UNKNOWN' | 'OUT_OF_SERVICE';

export interface ServiceInstance {
  instanceId: string;
  host: string;
  port: number;
  status: HealthStatus;
  uri: string;
}

export interface ServiceHealth {
  name: string;
  status: HealthStatus;
  instances: ServiceInstance[];
}

export interface SystemHealth {
  status: HealthStatus;
  checkedAt: string;
  services: ServiceHealth[];
}

/** Where a service's encrypted values stand, counted by what holds them (connections, webhooks). */
export interface EncryptionStatus {
  /** The current key's id, which new values record. */
  keyId: string;
  /** Older keys that still decrypt. */
  olderKeys: number;
  current: number;
  older: number;
  unreadable: number;
  /** The first 50 of those no key opens. */
  unreadableNames: string[];
}

export interface ReEncryption {
  moved: number;
  status: EncryptionStatus;
}

/** One kind of record a service removes when it is old enough (Settings > System). */
export interface RetentionRule {
  name: string;
  label: string;
  /** The environment variable that sets how long it is kept. */
  setting: string;
  /** For people: "365 days", "forever". */
  keep: string;
  /** The same in seconds; null when kept for ever. */
  keepSeconds: number | null;
}

/** What one clean-up did for one rule. */
export interface RetentionResult {
  rule: string;
  label: string;
  keep: string;
  /** Records from before this were removed; null when kept for ever. */
  cutoff: string | null;
  removed: number;
  /** Rows removed from each table. */
  tables: Record<string, number>;
  /** The archive file, in the service's archive folder; null when nothing was archived. */
  archive: string | null;
  error: string | null;
}

export interface RetentionRun {
  started: string;
  ended: string;
  /** schedule (each night), start (after the service starts) or admin (Clean up now). */
  trigger: string;
  by: string | null;
  results: RetentionResult[];
}

/** A service's clean-ups: its rules, when it next runs and what it did last. */
export interface RetentionStatus {
  service: string;
  /** The time of day of the nightly clean-up ("03:30"), or null when it is off. */
  at: string | null;
  zone: string;
  next: string | null;
  archive: boolean;
  /** Where its archives go; null when nothing is archived. */
  archiveFolder: string | null;
  running: boolean;
  rules: RetentionRule[];
  last: RetentionRun | null;
}
