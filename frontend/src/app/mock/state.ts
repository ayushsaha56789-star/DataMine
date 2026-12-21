// Demo-mode state: users, roles, connections, schemas, migrations… kept in sessionStorage so a reload keeps it.

import {
  AppNotification,
  AuditEventDto,
  CompareMethod,
  CompareSample,
  ConnectionDto,
  DatabaseType,
  MappingRuleDto,
  MigrationLog,
  MigrationOptions,
  MigrationStatus,
  QueryHistoryEntry,
  RetentionRun,
  RoleDto,
  RunRecord,
  ScheduleKind,
  ScheduleResult,
  SyncRun,
  TableTask,
  Webhook,
  WebhookDelivery,
  WeekDay,
} from '../core/models';
import { nativeType, TABLES } from './catalog';

export const ALL_PERMISSIONS = [
  'DASHBOARD_VIEW',
  'CONNECTION_READ',
  'CONNECTION_WRITE',
  'CONNECTION_USE',
  'QUERY_RUN',
  'SCHEMA_READ',
  'SCHEMA_SYNC',
  'MIGRATION_READ',
  'MIGRATION_RUN',
  'USER_MANAGE',
  'ROLE_MANAGE',
  'AUDIT_READ',
  'SYSTEM_MONITOR',
  'INTEGRATION_MANAGE',
];

export const PERMISSION_INFO: Record<string, [string, string, string]> = {
  DASHBOARD_VIEW: ['Dashboard', 'View dashboard', 'See the dashboard and summary statistics'],
  CONNECTION_READ: ['Connections', 'View connections', 'List and view connection profiles'],
  CONNECTION_WRITE: ['Connections', 'Manage connections', 'Create, edit, delete and test connection profiles'],
  CONNECTION_USE: [
    'Connections',
    'Use connections',
    'Browse metadata and data, use a connection in schema sync and migrations',
  ],
  QUERY_RUN: [
    'Connections',
    'Run queries',
    'Run read-only SQL on a connection in the SQL workspace (with Use connections)',
  ],
  SCHEMA_READ: ['Schema', 'View schema sync', 'View type mappings, generate sync plans and view history'],
  SCHEMA_SYNC: ['Schema', 'Apply schema sync', 'Apply DDL to a target and manage custom type-mapping rules'],
  MIGRATION_READ: ['Migrations', 'View migrations', 'View migration jobs, progress and logs'],
  MIGRATION_RUN: ['Migrations', 'Run migrations', 'Create, start, stop, restart and delete migration jobs'],
  USER_MANAGE: ['Administration', 'Manage users', 'Create, edit, disable and delete users'],
  ROLE_MANAGE: ['Administration', 'Manage roles', 'Create, edit and delete roles and their permissions'],
  AUDIT_READ: ['Administration', 'Read audit trail', 'Read the audit trail of every service'],
  SYSTEM_MONITOR: ['Administration', 'Monitor system', 'See the health of every microservice'],
  INTEGRATION_MANAGE: [
    'Administration',
    'Manage integrations',
    'Create, edit, test and delete webhooks, and read their delivery log',
  ],
};

export interface MockUser {
  id: number;
  username: string;
  fullName: string;
  email: string | null;
  password: string;
  enabled: boolean;
  roleIds: number[];
  /** Wrong passwords in a row from this browser. */
  failed: number;
  /** Until when signing in from this browser waits after them (release 1.2; before, an account was locked). */
  waitUntil?: number;
  /** Other addresses where signing in as this user waits, as the users list counts them (demo data). */
  slowedElsewhere?: number;
  /** The password is one an administrator chose: the user must choose their own first (release 1.2). */
  mustChangePassword?: boolean;
  /** The passwords before the current one, the latest first: these cannot come back (release 1.2). */
  history?: string[];
  theme: string | null;
  accent: string | null;
  lastLoginAt: string | null;
  createdAt: string;
  /** Raised by a change its tokens must not outlive (roles, password, disabled); absent before release 1.2. */
  tokenVersion?: number;
}

/**
 * A sign-in session (release 1.2). Its id stands in for the session cookie, which the demo keeps in sessionStorage
 * as a browser keeps the real one.
 */
export interface MockSession {
  id: string;
  username: string;
  /** Epoch ms. */
  createdAt: number;
  lastUsedAt: number;
  userAgent: string | null;
  address: string | null;
}

export interface CreatedColumn {
  name: string;
  displayType: string;
  nullable: boolean;
  pk: boolean;
  /** Sample column the values come from (null for computed or added columns). */
  sourceCol: string | null;
}

export interface CreatedTable {
  name: string;
  sourceTable: string | null;
  columns: CreatedColumn[];
  rows: number;
}

export interface SchemaState {
  sample: string[];
  created: CreatedTable[];
}

export interface MockConnection extends ConnectionDto {
  password: string | null;
  /** Explorer calls fail with this message (an unreachable server). */
  unreachable: string | null;
  schemas: Record<string, SchemaState>;
}

export interface SimTable extends TableTask {
  startOffset: number;
  plannedMs: number;
  base: number;
  badRows: number;
  failAt: number | null;
  /** Share of the written rows that update an existing target row (UPSERT). */
  updateShare: number;
  /** Rows on the target table before this run. */
  targetBefore: number;
  /** The incremental column holds a time (else a growing number). */
  markIsTime: boolean;
  /** Rows changed on the target by hand since the copy (a data compare finds them). */
  drift?: MockDrift | null;
}

/** Changes made to a target table outside DataMine: rows are numbered as in the sample data (0 = the first). */
export interface MockDrift {
  /** A value someone changed on the target. */
  changed: { row: number; column: string; target: string | null }[];
  /** Rows deleted from the target. */
  deleted: number[];
  /** Keys of rows added to the target that the source does not have. */
  added: number[];
}

/** A data compare the demo plays out over time: how each table ends is decided when it starts. */
export interface MockComparison {
  id: number;
  migrationId: number;
  run: number;
  afterRun: boolean;
  startedBy: string | null;
  /** Epoch ms. */
  startedAt: number;
  /** Epoch ms when the stop lands. */
  stopAt: number | null;
  stoppedBy: string | null;
  tables: MockCompareTable[];
  /** Log lines already written (each is written once). */
  logged: string[];
}

export interface MockCompareTable {
  id: number;
  sourceTable: string;
  targetTable: string;
  method: CompareMethod | null;
  /** Why the table cannot be compared (it ends FAILED). */
  failure: string | null;
  sourceRows: number;
  targetRows: number;
  matching: number;
  missing: number;
  different: number;
  extra: number;
  skipped: number;
  columns: Record<string, number>;
  samples: CompareSample[];
  message: string | null;
  /** Ms after the compare's start. */
  startOffset: number;
  plannedMs: number;
}

export interface SimMigration {
  id: number;
  name: string;
  description: string | null;
  status: MigrationStatus;
  sourceConnectionId: string;
  targetConnectionId: string;
  sourceType: DatabaseType;
  targetType: DatabaseType;
  sourceConnectionName: string;
  targetConnectionName: string;
  sourceSchema: string;
  targetSchema: string;
  options: MigrationOptions;
  run: number;
  attempt: number;
  createdBy: string;
  createdAt: string;
  startedBy: string | null;
  startedAt: string | null;
  endedAt: string | null;
  runStartedAt: number;
  stopRequestedAt: number | null;
  errorMessage: string | null;
  warnings: number;
  /** Speed factor of the simulation (the seeded live run is slowed down so it can be watched). */
  pace?: number;
  /** Who asked the current run to stop (they get no message about it). */
  stoppedBy?: string | null;
  tables: SimTable[];
  logs: MigrationLog[];
  emitted: string[];
}

/** A migration's schedule as migration-service keeps it. */
export interface MockSchedule {
  migrationId: number;
  enabled: boolean;
  kind: ScheduleKind;
  everyHours: number | null;
  minute: number | null;
  time: string | null;
  days: WeekDay[];
  dayOfMonth: number | null;
  cronInput: string | null;
  cron: string;
  timeZone: string;
  owner: string;
  /** Epoch ms; null when switched off. */
  nextRunAt: number | null;
  lastRunAt: string | null;
  lastResult: ScheduleResult | null;
  lastMessage: string | null;
  pausedReason: string | null;
  updatedBy: string;
  updatedAt: string;
  failuresInRow: number;
}

export type MockRun = RunRecord & { migrationId: number };

/** A message in the bell: AppNotification plus whose it is. */
export interface MockNotification extends Omit<AppNotification, 'read'> {
  recipient: string;
  readAt: string | null;
}

export interface MockWatch {
  migrationId: number;
  username: string;
  since: string;
}

/** The demo keeps the address and secret in clear: there is nothing real behind them. */
export interface MockWebhook extends Webhook {
  url: string;
  secret: string;
}

export interface MockQueryRun extends QueryHistoryEntry {
  username: string;
}

export interface MockSavedQuery {
  id: number;
  name: string;
  description: string | null;
  sql: string;
  connectionId: string | null;
  schema: string | null;
  shared: boolean;
  owner: string;
  createdAt: string;
  updatedAt: string;
}

export interface MockState {
  seq: number;
  /** Sample migrations are added on the first request. */
  seeded?: boolean;
  users: MockUser[];
  roles: (Omit<RoleDto, 'userCount'> & { permissions: string[] })[];
  audit: AuditEventDto[];
  connections: MockConnection[];
  rules: MappingRuleDto[];
  history: SyncRun[];
  migrations: SimMigration[];
  /** Added later than the rest: absent in a demo session that began before schedules existed. */
  schedules?: MockSchedule[];
  runs?: MockRun[];
  /** Added in release 1.1 (absent in older demo sessions). */
  notifications?: MockNotification[];
  watches?: MockWatch[];
  webhooks?: MockWebhook[];
  deliveries?: WebhookDelivery[];
  comparisons?: MockComparison[];
  /** Added in release 1.2: where people are signed in. */
  sessions?: MockSession[];
  /** SQL workspace: everyone's query history, newest first, and saved queries. */
  queryRuns?: MockQueryRun[];
  savedQueries?: MockSavedQuery[];
  /** Each service's last clean-up when someone cleaned up in the demo (Settings > System). */
  cleanups?: Partial<Record<string, RetentionRun>>;
  /** The newest release defaults the system roles have had (see upgrade). */
  defaultsVersion?: number;
  /** Rows migrated per day before the demo started (for the dashboard chart). */
  pastDays: { date: string; rows: number; jobs: number }[];
}

const KEY = 'dm.mock.v1';
const ago = (ms: number) => new Date(Date.now() - ms).toISOString();
const MIN = 60000;
const HOUR = 60 * MIN;
const DAY = 24 * HOUR;

/** Default permissions a release added to a system role, as the auth service's SystemRoles.UPGRADES. */
const UPGRADES: [number, string, string[]][] = [[2, 'DATA_ENGINEER', ['QUERY_RUN']]];
const DEFAULTS_VERSION = Math.max(...UPGRADES.map((u) => u[0]));

export function loadState(): MockState {
  try {
    const raw = sessionStorage.getItem(KEY);
    if (raw) return upgrade(JSON.parse(raw) as MockState);
  } catch {
    /* fall through to a fresh state */
  }
  return seed();
}

/** A demo session from before a release gets that release's new role defaults once, as a real install does. */
function upgrade(s: MockState): MockState {
  const from = s.defaultsVersion ?? 1;
  for (const [version, name, permissions] of UPGRADES) {
    const role = s.roles.find((r) => r.name === name && r.system);
    if (version > from && role) role.permissions = [...new Set([...role.permissions, ...permissions])];
  }
  s.defaultsVersion = DEFAULTS_VERSION;
  return s;
}

export function saveState(s: MockState): void {
  try {
    sessionStorage.setItem(KEY, JSON.stringify(s));
  } catch {
    /* storage full: the demo keeps working in memory */
  }
}

function conn(
  id: string,
  name: string,
  type: DatabaseType,
  host: string,
  port: number,
  database: string,
  username: string,
  defaultSchema: string,
  environment: ConnectionDto['environment'],
  schemas: Record<string, SchemaState>,
  test: { ok: boolean | null; message: string; version: string | null; at: number },
  tags: string[],
  description: string | null,
): MockConnection {
  const jdbc = {
    ORACLE: `jdbc:oracle:thin:@//${host}:${port}/${database}`,
    SQLSERVER: `jdbc:sqlserver://${host}:${port};databaseName=${database};encrypt=false`,
    POSTGRESQL: `jdbc:postgresql://${host}:${port}/${database}`,
    DB2: `jdbc:db2://${host}:${port}/${database}`,
  }[type];
  return {
    id,
    name,
    type,
    host,
    port,
    database,
    username,
    hasPassword: true,
    password: 'secret',
    defaultSchema,
    environment,
    ssl: false,
    oracleConnectMode: type === 'ORACLE' ? 'SERVICE_NAME' : null,
    jdbcUrlOverride: null,
    jdbcUrl: jdbc,
    properties: {},
    description,
    tags,
    lastTestStatus: test.ok === null ? null : test.ok ? 'SUCCESS' : 'FAILED',
    lastTestMessage: test.ok === null ? null : test.message,
    lastTestedAt: test.ok === null ? null : ago(test.at),
    serverVersion: test.version,
    createdBy: 'admin',
    createdAt: ago(20 * DAY),
    updatedBy: 'admin',
    updatedAt: ago(3 * DAY),
    unreachable: null,
    schemas,
  };
}

const sample = (...names: string[]): SchemaState => ({ sample: names, created: [] });

function created(def: keyof typeof TABLES, target: DatabaseType, rows: number, drop: string[] = []): CreatedTable {
  const d = TABLES[def];
  const name = target === 'POSTGRESQL' ? d.name.toLowerCase() : d.name;
  return {
    name,
    sourceTable: d.name,
    rows,
    columns: d.columns
      .filter((c) => !drop.includes(c.name))
      .map((c) => ({
        name: target === 'POSTGRESQL' ? c.name.toLowerCase() : c.name,
        displayType: nativeType(c, target),
        nullable: !!c.nullable,
        pk: !!c.pk,
        sourceCol: c.name,
      })),
  };
}

/** The demo as it starts: a new object each time. */
export function seed(): MockState {
  const roles: MockState['roles'] = [
    {
      id: 1,
      name: 'ADMIN',
      description: 'Full access to everything',
      color: '#a78bfa',
      system: true,
      permissions: [...ALL_PERMISSIONS],
      createdAt: ago(30 * DAY),
    },
    {
      id: 2,
      name: 'DATA_ENGINEER',
      description: 'Manages connections, applies schema sync and runs migrations',
      color: '#22d3ee',
      system: true,
      permissions: [
        'DASHBOARD_VIEW',
        'CONNECTION_READ',
        'CONNECTION_WRITE',
        'CONNECTION_USE',
        'QUERY_RUN',
        'SCHEMA_READ',
        'SCHEMA_SYNC',
        'MIGRATION_READ',
        'MIGRATION_RUN',
      ],
      createdAt: ago(30 * DAY),
    },
    {
      id: 3,
      name: 'OPERATOR',
      description: 'Uses existing connections, views schema plans, runs and stops migrations',
      color: '#fbbf24',
      system: true,
      permissions: [
        'DASHBOARD_VIEW',
        'CONNECTION_READ',
        'CONNECTION_USE',
        'SCHEMA_READ',
        'MIGRATION_READ',
        'MIGRATION_RUN',
      ],
      createdAt: ago(30 * DAY),
    },
    {
      id: 4,
      name: 'VIEWER',
      description: 'Read-only: dashboard, connections, schema plans and migration progress',
      color: '#34d399',
      system: true,
      permissions: ['DASHBOARD_VIEW', 'CONNECTION_READ', 'SCHEMA_READ', 'MIGRATION_READ'],
      createdAt: ago(30 * DAY),
    },
    {
      id: 5,
      name: 'AUDITOR',
      description: 'Reads the audit trail and system health',
      color: '#f472b6',
      system: false,
      permissions: ['DASHBOARD_VIEW', 'AUDIT_READ', 'SYSTEM_MONITOR'],
      createdAt: ago(9 * DAY),
    },
  ];
  const user = (
    id: number,
    username: string,
    fullName: string,
    roleIds: number[],
    extra: Partial<MockUser> = {},
  ): MockUser => ({
    id,
    username,
    fullName,
    email: `${username.replace(/\W/g, '')}@datamine.local`,
    password: username === 'admin' ? 'Admin@123' : 'Demo@1234',
    enabled: true,
    roleIds,
    failed: 0,
    theme: null,
    accent: null,
    lastLoginAt: ago(Math.floor(Math.random() * 3 * DAY)),
    createdAt: ago(28 * DAY - id * DAY),
    ...extra,
  });
  const users = [
    user(1, 'admin', 'Platform Admin', [1]),
    user(2, 'maya', 'Maya Rao', [2]),
    user(3, 'omar', 'Omar Haddad', [3]),
    user(4, 'lena', 'Lena Weber', [4]),
    // an administrator set Priya a new password, to be replaced by one of Priya's own at the next sign-in
    user(5, 'priya', 'Priya Nair', [2, 5], { mustChangePassword: true }),
    // someone keeps guessing Sam's password, from two places: only those slow down, Sam signs in as usual
    user(6, 'sam', 'Sam Okafor', [3], { slowedElsewhere: 2 }),
    user(7, 'old.intern', 'Former Intern', [4], { enabled: false, lastLoginAt: ago(40 * DAY) }),
  ];

  const connections: MockConnection[] = [
    conn(
      'c-ora-hr',
      'HR prod (Oracle)',
      'ORACLE',
      'ora-hr.corp.local',
      1521,
      'HRPDB',
      'HR',
      'HR',
      'PROD',
      {
        HR: sample('EMPLOYEES', 'DEPARTMENTS', 'LOCATIONS', 'JOBS', 'V_EMP_DIRECTORY'),
        SALES_ARCHIVE: sample('CUSTOMERS', 'ORDERS'),
      },
      {
        ok: true,
        message: 'Connected in 182 ms',
        version: 'Oracle Database 23ai Free Release 23.0.0.0.0',
        at: 2 * HOUR,
      },
      ['hr', 'core'],
      'Main HR system, read-only account',
    ),
    conn(
      'c-mss-sales',
      'Sales OLTP (SQL Server)',
      'SQLSERVER',
      'sql-sales.corp.local',
      1433,
      'SalesDB',
      'app_sales',
      'dbo',
      'STAGING',
      {
        dbo: sample('CUSTOMERS', 'ORDERS', 'ORDER_ITEMS', 'PRODUCTS'),
        sales: sample('CUSTOMERS', 'PRODUCTS'),
        staging: sample(),
      },
      {
        ok: true,
        message: 'Connected in 96 ms',
        version: 'Microsoft SQL Server 2022 (RTM-CU16) 16.0.4165.4',
        at: 5 * HOUR,
      },
      ['sales'],
      null,
    ),
    conn(
      'c-pg-analytics',
      'Analytics warehouse',
      'POSTGRESQL',
      'pg-analytics.corp.local',
      5432,
      'analytics',
      'etl',
      'public',
      'PROD',
      {
        public: {
          sample: [],
          created: [
            created('CUSTOMERS', 'POSTGRESQL', 48210, ['SEGMENT', 'SIGNUP_DATE']),
            created('PRODUCTS', 'POSTGRESQL', 1840),
          ],
        },
        staging: sample(),
        hr_copy: {
          sample: [],
          created: [
            created('EMPLOYEES', 'POSTGRESQL', 10734),
            created('DEPARTMENTS', 'POSTGRESQL', 27),
            created('LOCATIONS', 'POSTGRESQL', 23),
            created('JOBS', 'POSTGRESQL', 19),
          ],
        },
      },
      { ok: true, message: 'Connected in 41 ms', version: 'PostgreSQL 17.2', at: 30 * MIN },
      ['warehouse', 'bi'],
      'Reporting copy for dashboards',
    ),
    conn(
      'c-db2-fin',
      'Finance ledger (Db2)',
      'DB2',
      'db2-fin.corp.local',
      50000,
      'FINDB',
      'FINREAD',
      'FIN',
      'QA',
      { FIN: sample('ACCOUNTS', 'LEDGER_ENTRIES', 'CURRENCIES'), AUDIT: sample() },
      { ok: true, message: 'Connected in 230 ms', version: 'DB2/LINUXX8664 12.1.0.0', at: 1 * DAY },
      ['finance'],
      null,
    ),
    conn(
      'c-pg-local',
      'Local dev Postgres',
      'POSTGRESQL',
      'localhost',
      5432,
      'postgres',
      'postgres',
      'public',
      'DEV',
      { public: sample() },
      { ok: null, message: '', version: null, at: 0 },
      ['local'],
      'Scratch database on my laptop',
    ),
    conn(
      'c-ora-crm',
      'Legacy CRM (Oracle)',
      'ORACLE',
      'crm-old.corp.local',
      1521,
      'CRM',
      'CRM_RO',
      'CRM',
      'DEV',
      { CRM: sample() },
      {
        ok: false,
        message: 'IO Error: The Network Adapter could not establish the connection',
        version: null,
        at: 6 * HOUR,
      },
      ['legacy'],
      'Being retired in Q1',
    ),
  ];
  connections[5].unreachable =
    'IO Error: The Network Adapter could not establish the connection (CONNECTION_ID=Qm9vbQ==)';

  const s: MockState = {
    seq: 100,
    defaultsVersion: DEFAULTS_VERSION,
    users,
    roles,
    audit: [],
    connections,
    rules: [
      {
        id: 1,
        sourceDb: 'ORACLE',
        sourceTypeName: 'NUMBER',
        targetDb: 'POSTGRESQL',
        targetDefinition: 'NUMERIC({precision},{scale})',
        description: 'Keep exact precision for money columns',
        createdBy: 'maya',
        createdAt: ago(6 * DAY),
      },
    ],
    history: [],
    migrations: [],
    // Other browsers people are signed in on, for the profile's and the users page's session lists
    sessions: [
      {
        id: 'demo-mac',
        username: 'admin',
        createdAt: Date.now() - 3 * HOUR,
        lastUsedAt: Date.now() - 25 * MIN,
        userAgent:
          'Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15',
        address: '10.20.4.17',
      },
      {
        id: 'demo-phone',
        username: 'admin',
        createdAt: Date.now() - 6 * HOUR,
        lastUsedAt: Date.now() - 2 * HOUR,
        userAgent:
          'Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1',
        address: '10.20.9.88',
      },
      {
        id: 'demo-maya',
        username: 'maya',
        createdAt: Date.now() - HOUR,
        lastUsedAt: Date.now() - 5 * MIN,
        userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0',
        address: '10.20.4.31',
      },
    ],
    pastDays: Array.from({ length: 14 }, (_, i) => {
      const d = new Date(Date.now() - (13 - i) * DAY);
      const jobs = [0, 2, 1, 3, 0, 1, 2, 4, 1, 0, 2, 3, 1, 0][i];
      return { date: d.toISOString().slice(0, 10), rows: jobs * (180000 + ((i * 7919) % 260000)), jobs };
    }),
  };

  // A little history so the dashboard and the audit trail have something to show.
  const actions: [string, string, string, string | null, 'SUCCESS' | 'FAILURE'][] = [
    ['admin', 'auth-service', 'LOGIN', null, 'SUCCESS'],
    ['maya', 'auth-service', 'LOGIN', null, 'SUCCESS'],
    ['maya', 'connection-service', 'CONNECTION_TEST', 'HR prod (Oracle)', 'SUCCESS'],
    ['maya', 'schema-service', 'SCHEMA_APPLY', 'HR prod (Oracle).HR → Analytics warehouse.hr_copy', 'SUCCESS'],
    ['maya', 'migration-service', 'MIGRATION_START', 'HR nightly to analytics', 'SUCCESS'],
    ['maya', 'migration-service', 'MIGRATION_FINISH', 'HR nightly to analytics', 'SUCCESS'],
    ['omar', 'auth-service', 'LOGIN', null, 'FAILURE'],
    ['omar', 'auth-service', 'LOGIN', null, 'SUCCESS'],
    ['admin', 'auth-service', 'ROLE_CREATE', 'AUDITOR', 'SUCCESS'],
    ['admin', 'auth-service', 'USER_UPDATE', 'priya', 'SUCCESS'],
    ['sam', 'auth-service', 'LOGIN', null, 'FAILURE'],
    ['sam', 'auth-service', 'LOGIN', null, 'FAILURE'],
    ['maya', 'connection-service', 'CONNECTION_TEST', 'Legacy CRM (Oracle)', 'FAILURE'],
    ['maya', 'schema-service', 'MAPPING_RULE_CREATE', 'NUMBER → NUMERIC({precision},{scale})', 'SUCCESS'],
    ['omar', 'migration-service', 'MIGRATION_STOP', 'HR archive copy', 'SUCCESS'],
    ['admin', 'connection-service', 'CONNECTION_CREATE', 'Local dev Postgres', 'SUCCESS'],
  ];
  actions.forEach(([username, service, action, target, outcome], i) =>
    s.audit.unshift({
      id: i + 1,
      timestamp: ago((actions.length - i) * 3.1 * HOUR),
      username,
      service,
      action,
      target,
      details: action === 'LOGIN' && outcome === 'FAILURE' ? 'Invalid username or password' : null,
      outcome,
      ip: '10.0.4.' + (20 + i),
    }),
  );
  s.seq = 200;
  return s;
}
