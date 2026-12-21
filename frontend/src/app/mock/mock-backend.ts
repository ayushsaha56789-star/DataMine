// Demo-mode fake backend (npm run start:mock). Answers every /api call in the browser with believable data:
// sample databases, generated rows, schema plans, live-simulated migrations and the admin area.

import { HttpErrorResponse, HttpHeaders, HttpInterceptorFn, HttpRequest, HttpResponse } from '@angular/common/http';
import { catchError, delay, from, mergeMap, Observable, of, throwError, timer } from 'rxjs';
import { environment } from '../../environments/environment';
import { DEFAULT_CONNECTION_TYPES } from '../core/db-meta';
import {
  AppNotification,
  ApplyRequest,
  BulkAction,
  BulkItem,
  BulkResult,
  CellValue,
  ColumnMapping,
  CompareSample,
  CompareStatus,
  ComparisonDetail,
  ComparisonSummary,
  ComparisonTable,
  ConnectionDto,
  ConnectionRequest,
  DATABASE_TYPES,
  DatabaseType,
  DeliveryStatus,
  EventType,
  EventTypeInfo,
  MigrationDetail,
  MigrationRequest,
  MigrationSummary,
  PreviewRequest,
  QueryOutcome,
  RetentionRun,
  RetentionStatus,
  RunOutcome,
  RunTrigger,
  Schedule,
  ScheduleItem,
  SchedulePreview,
  ScheduleRequest,
  SyncPlan,
  SyncRequest,
  TablePlan,
  TableSpec,
  SavedQuery,
  SessionInfo,
  UserProfile,
  Webhook,
  WebhookDelivery,
  WebhookKind,
} from '../core/models';
import {
  applyCase,
  cell,
  ColDef,
  lossyTarget,
  MATRIX,
  nativeName,
  nativeType,
  portableToTarget,
  row,
  TableDef,
  TABLES,
  tableDetail,
  targetType,
  uuidFrom,
} from './catalog';
import {
  ALL_PERMISSIONS,
  CreatedColumn,
  CreatedTable,
  loadState,
  seed,
  MockComparison,
  MockCompareTable,
  MockConnection,
  MockDrift,
  MockNotification,
  MockQueryRun,
  MockRun,
  MockSavedQuery,
  MockSchedule,
  MockSession,
  MockState,
  MockUser,
  MockWebhook,
  PERMISSION_INFO,
  saveState,
  SimMigration,
  SimTable,
} from './state';
import { compileRule, isoInZone, Rule, upcoming } from './schedule-rules';
import { EngineContext, EngineResult, EngineTable, guard, runQuery, SqlFailed, SqlRefused } from './sql-engine';
import { applyTransform, CATALOGUE, TransformError } from './transforms';

type Body = unknown;
type Reply = Observable<HttpResponse<Body>>;
interface Ctx {
  req: HttpRequest<unknown>;
  m: RegExpExecArray;
  user: MockUser;
  q: (name: string) => string | null;
  body: Record<string, unknown>;
}

const S: MockState = loadState();
const API = environment.apiBase;
const now = () => Date.now();
const iso = (ms = now()) => new Date(ms).toISOString();
const jitter = (min = 120, max = 380) => min + Math.floor(Math.random() * (max - min));
const nextId = () => ++S.seq;

/**
 * Back to the demo as it starts. The unit tests begin each test with it: the Angular builder runs Vitest without
 * isolation, so test files that share a worker share this module, and its state, too.
 */
export function resetDemo(): void {
  const fresh = seed();
  for (const key of Object.keys(S)) delete (S as unknown as Record<string, unknown>)[key];
  Object.assign(S, fresh);
  runningQueries.clear();
}

// ── Replies ────────────────────────────────────────────────────
/** The demo answers after a moment, as a server would; the unit tests set the scale to 0 to answer at once. */
export const demoLatency = { scale: 1 };

function ok(body: Body, ms = jitter(), status = 200): Reply {
  saveState(S);
  return of(new HttpResponse<Body>({ status, body })).pipe(delay(ms * demoLatency.scale));
}
const created = (body: Body) => ok(body, jitter(), 201);
const noContent = () => ok(null, jitter(), 204);

const TITLES: Record<number, string> = {
  400: 'Bad Request',
  401: 'Unauthorized',
  403: 'Forbidden',
  404: 'Not Found',
  409: 'Conflict',
  429: 'Too Many Requests',
  502: 'Bad Gateway',
  504: 'Gateway Timeout',
};
/** A trace id as the services make them (32 hexadecimal digits): each answer's, and each run's reference. */
function newTraceId(): string {
  return Array.from({ length: 32 }, () => '0123456789abcdef'[Math.floor(Math.random() * 16)]).join('');
}
function httpError(
  status: number,
  detail: string,
  errors?: Record<string, string>,
  retryAfterSeconds?: number,
): HttpErrorResponse {
  const traceId = newTraceId();
  const headers: Record<string, string> = { 'X-Trace-Id': traceId };
  if (retryAfterSeconds) headers['Retry-After'] = String(retryAfterSeconds);
  return new HttpErrorResponse({
    status,
    statusText: TITLES[status] ?? 'Error',
    headers: new HttpHeaders(headers),
    error: {
      type: 'about:blank',
      title: TITLES[status] ?? 'Error',
      status,
      detail,
      errors,
      retryAfterSeconds,
      traceId,
    },
  });
}
function fail(status: number, detail: string, errors?: Record<string, string>, retryAfterSeconds?: number): Reply {
  saveState(S);
  return timer(jitter() * demoLatency.scale).pipe(
    mergeMap(() => throwError(() => httpError(status, detail, errors, retryAfterSeconds))),
  );
}
class Problem extends Error {
  constructor(
    readonly status: number,
    detail: string,
    readonly errors?: Record<string, string>,
  ) {
    super(detail);
  }
}
const invalid = (errors: Record<string, string>) => new Problem(400, 'Some fields are not valid', errors);

/** DataMine's built-in first password: everyone can look it up, so nobody may choose it. */
const BUILT_IN_PASSWORD = 'Admin@123';
/** Wrong passwords in a row before signing in from there waits. */
const SIGN_IN_FREE_TRIES = 3;
/** What every service answers to a sign-in that must choose a new password first. */
const CHOOSE_FIRST = 'Choose a new password first: until then, your sign-in works only for changing the password.';

// ── Users & permissions ───────────────────────────────────────
function permissionsOf(u: MockUser): string[] {
  const set = new Set<string>();
  for (const r of S.roles.filter((x) => u.roleIds.includes(x.id))) {
    (r.name === 'ADMIN' ? ALL_PERMISSIONS : r.permissions).forEach((p) => set.add(p));
  }
  return ALL_PERMISSIONS.filter((p) => set.has(p));
}
function profile(u: MockUser): UserProfile {
  return {
    id: u.id,
    username: u.username,
    fullName: u.fullName,
    email: u.email,
    roles: S.roles
      .filter((r) => u.roleIds.includes(r.id))
      .map((r) => r.name)
      .sort(),
    permissions: permissionsOf(u),
    theme: (u.theme as UserProfile['theme']) ?? null,
    accent: u.accent,
    lastLoginAt: u.lastLoginAt,
    createdAt: u.createdAt,
    mustChangePassword: !!u.mustChangePassword,
  };
}
function userDto(u: MockUser) {
  return {
    id: u.id,
    username: u.username,
    fullName: u.fullName,
    email: u.email,
    enabled: u.enabled,
    mustChangePassword: !!u.mustChangePassword,
    slowedSignIns: (u.failed >= SIGN_IN_FREE_TRIES ? 1 : 0) + (u.slowedElsewhere ?? 0),
    roles: S.roles
      .filter((r) => u.roleIds.includes(r.id))
      .sort((a, b) => a.name.localeCompare(b.name))
      .map((r) => ({ id: r.id, name: r.name, color: r.color })),
    createdAt: u.createdAt,
    lastLoginAt: u.lastLoginAt,
    activeSessions: sessionsList().filter((x) => x.username === u.username && sessionEnds(x) > now()).length,
  };
}
function roleDto(r: MockState['roles'][number]) {
  return {
    ...r,
    permissions: r.name === 'ADMIN' ? [...ALL_PERMISSIONS] : [...r.permissions].sort(),
    userCount: S.users.filter((u) => u.roleIds.includes(r.id)).length,
  };
}
function need(u: MockUser, ...perms: string[]): void {
  const have = permissionsOf(u);
  if (!perms.every((p) => have.includes(p)))
    throw new Problem(403, `This needs the permission ${perms.filter((p) => !have.includes(p)).join(', ')}`);
}
// ── Sign-in sessions ──────────────────────────────────────────
/** The demo's stand-in for the HttpOnly session cookie: kept per tab, as the demo's data is. */
const COOKIE = 'dm.mock.session';
const SESSION_IDLE = 8 * 3_600_000;
const SESSION_MAX = 24 * 3_600_000;
const sessionsList = () => (S.sessions ??= []);
const sessionEnds = (x: MockSession) => Math.min(x.lastUsedAt + SESSION_IDLE, x.createdAt + SESSION_MAX);
const sessionCount = (n: number) => (n === 1 ? '1 session' : `${n} sessions`);
const cookie = {
  get: () => sessionStorage.getItem(COOKIE),
  set: (id: string) => sessionStorage.setItem(COOKIE, id),
  clear: () => sessionStorage.removeItem(COOKIE),
};
/** The session that has this id and has not ended; an ended one goes. */
function liveSession(id: string | null): MockSession | null {
  const found = id ? sessionsList().find((x) => x.id === id) : undefined;
  if (!found) return null;
  if (sessionEnds(found) > now()) return found;
  endSessions((x) => x.id === found.id);
  return null;
}
function endSessions(which: (x: MockSession) => boolean): number {
  const before = sessionsList().length;
  S.sessions = sessionsList().filter((x) => !which(x));
  return before - S.sessions.length;
}
/** A token for this session, at the user's token version: valid 15 minutes, never past the session's end. */
function tokenReply(u: MockUser, x: MockSession, ms?: number): Reply {
  const expiresIn = Math.max(1, Math.min(900, Math.floor((x.createdAt + SESSION_MAX - now()) / 1000)));
  const accessToken = `mock.${btoa(u.username)}.${x.id}.${u.tokenVersion ?? 0}`;
  return ok({ accessToken, tokenType: 'Bearer', expiresIn, user: profile(u) }, ms);
}
function sessionDto(x: MockSession): SessionInfo {
  return {
    id: x.id,
    current: x.id === mySession,
    createdAt: iso(x.createdAt),
    lastUsedAt: iso(x.lastUsedAt),
    endsAt: iso(sessionEnds(x)),
    userAgent: x.userAgent,
    address: x.address,
  };
}
/** A change the user's tokens must not outlive: the next request with an older one is refused, and renewed. */
function raiseTokenVersion(u: MockUser): void {
  u.tokenVersion = (u.tokenVersion ?? 0) + 1;
}

function audit(
  user: string | null,
  service: string,
  action: string,
  target: string | null,
  outcome: 'SUCCESS' | 'FAILURE' = 'SUCCESS',
  details: string | null = null,
  at = now(),
): void {
  S.audit.unshift({
    id: nextId(),
    timestamp: iso(at),
    username: user ?? '',
    service,
    action,
    target,
    details,
    outcome,
    ip: '127.0.0.1',
  });
  if (at < now() - 1000) S.audit.sort((a, b) => b.timestamp.localeCompare(a.timestamp));
  if (S.audit.length > 600) S.audit.length = 600;
}
function page<T>(items: T[], q: Ctx['q']) {
  const size = Math.min(100, Math.max(1, Number(q('size') ?? 20)));
  const p = Math.max(0, Number(q('page') ?? 0));
  return {
    content: items.slice(p * size, p * size + size),
    page: p,
    size,
    totalElements: items.length,
    totalPages: Math.ceil(items.length / size),
  };
}

// ── Connections & schemas ─────────────────────────────────────
function conn(id: string): MockConnection {
  const c = S.connections.find((x) => x.id === id);
  if (!c) throw new Problem(404, `No connection with id ${id}`);
  return c;
}
function dto(c: MockConnection): ConnectionDto {
  const { password: _p, unreachable: _u, schemas: _s, ...rest } = c;
  return { ...rest, properties: { ...rest.properties }, tags: [...rest.tags] };
}
function reachable(c: MockConnection): void {
  if (c.unreachable) throw new Problem(502, c.unreachable);
}
function schemaOf(c: MockConnection, name: string) {
  const key = Object.keys(c.schemas).find((k) => k.toLowerCase() === name.toLowerCase());
  if (!key) throw new Problem(404, `Schema ${name} does not exist on ${c.name}`);
  return { key, state: c.schemas[key] };
}

/** A table as the fake database knows it: a sample definition or a table created by sync/migration. */
interface Found {
  name: string;
  def: TableDef | null;
  made: CreatedTable | null;
}
function tablesIn(c: MockConnection, schema: string): Found[] {
  const { state } = schemaOf(c, schema);
  return [
    ...state.sample.map((n) => ({ name: nativeName(n, c.type), def: TABLES[n], made: null })),
    ...state.created.map((t) => ({ name: t.name, def: null, made: t })),
  ];
}
function findTable(c: MockConnection, schema: string, table: string): Found | null {
  const all = tablesIn(c, schema);
  return all.find((t) => t.name === table) ?? all.find((t) => t.name.toLowerCase() === table.toLowerCase()) ?? null;
}
function mustTable(c: MockConnection, schema: string, table: string): Found {
  const t = findTable(c, schema, table);
  if (!t) throw new Problem(404, `Table ${schema}.${table} does not exist`);
  return t;
}
function detailOf(c: MockConnection, schema: string, t: Found) {
  if (t.def) return tableDetail(t.def, schemaOf(c, schema).key, c.type);
  const m = t.made!;
  const pk = m.columns.filter((x) => x.pk).map((x) => x.name);
  return {
    schema: schemaOf(c, schema).key,
    name: m.name,
    type: 'TABLE' as const,
    remarks: m.sourceTable ? `Created by DataMine from ${m.sourceTable}` : null,
    columns: m.columns.map((x, i) => ({
      name: x.name,
      position: i + 1,
      typeName: x.displayType.replace(/\(.*$/, ''),
      size: null,
      scale: null,
      nullable: x.nullable,
      defaultValue: null,
      autoIncrement: false,
      remarks: null,
      displayType: x.displayType,
    })),
    primaryKey: pk.length ? { name: `pk_${m.name}`, columns: pk } : null,
    indexes: [],
    foreignKeys: [],
  };
}
function rowsOf(t: Found): number {
  return t.def ? t.def.rows : t.made!.rows;
}
function previewRows(c: MockConnection, t: Found, limit: number): CellValue[][] {
  const n = Math.min(limit, rowsOf(t));
  if (t.def) return Array.from({ length: n }, (_, i) => row(t.def!, i, c.type));
  const src = t.made!.sourceTable ? TABLES[t.made!.sourceTable] : null;
  return Array.from({ length: n }, (_, i) =>
    t.made!.columns.map((col) => {
      const g = src?.columns.find((x) => x.name === col.sourceCol);
      return g ? g.gen(i) : col.displayType.startsWith('TIMESTAMP') ? iso().replace('T', ' ').slice(0, 23) : null;
    }),
  );
}

// ── Type mapping & DDL ────────────────────────────────────────
function ruleFor(sourceDb: DatabaseType, typeName: string, targetDb: DatabaseType) {
  const base = typeName.replace(/\(.*$/, '').trim().toUpperCase();
  const score = (r: (typeof S.rules)[number]) => (r.sourceDb ? 2 : 0) + (r.targetDb ? 1 : 0);
  return S.rules
    .filter(
      (r) =>
        r.sourceTypeName === base &&
        (!r.sourceDb || r.sourceDb === sourceDb) &&
        (!r.targetDb || r.targetDb === targetDb),
    )
    .sort((a, b) => score(b) - score(a) || a.id - b.id)[0];
}
function applyRule(def: string, length?: number, precision?: number, scale?: number): string {
  return def
    .replace(/\{length\}/g, String(length ?? 255))
    .replace(/\{precision\}/g, String(precision ?? 38))
    .replace(/\{scale\}/g, String(scale ?? 0));
}
function quote(name: string, type: DatabaseType): string {
  return type === 'SQLSERVER' ? `[${name}]` : `"${name}"`;
}
function identity(type: DatabaseType): string {
  return {
    ORACLE: 'GENERATED BY DEFAULT ON NULL AS IDENTITY',
    SQLSERVER: 'IDENTITY(1,1)',
    POSTGRESQL: 'GENERATED BY DEFAULT AS IDENTITY',
    DB2: 'GENERATED BY DEFAULT AS IDENTITY',
  }[type];
}
interface PlannedCol {
  mapping: ColumnMapping;
  def: TableDef['columns'][number] | null;
}
function planColumns(
  def: TableDef,
  source: DatabaseType,
  target: DatabaseType,
  nameCase: SyncRequest['options']['nameCase'],
  includeIdentity = true,
): PlannedCol[] {
  return def.columns.map((c) => {
    const rule = ruleFor(source, nativeType(c, source), target);
    const precision = c.p ?? { int: 10, bigint: 19, bool: 1 }[c.kind as 'int' | 'bigint' | 'bool'];
    const tType = rule ? applyRule(rule.targetDefinition, c.len, precision, c.s ?? 0) : targetType(c, source, target);
    let warning: string | null = null;
    if (c.kind === 'bool' && target === 'ORACLE') warning = 'Stored as NUMBER(1): 1 = true, 0 = false';
    if (c.kind === 'uuid' && (target === 'ORACLE' || target === 'DB2')) warning = 'UUIDs are stored as 16 raw bytes';
    if (c.kind === 'text' && target === 'DB2') warning = 'CLOB(1M) holds at most 1 MB per value';
    return {
      def: c,
      mapping: {
        sourceName: nativeName(c.name, source),
        targetName: applyCase(nativeName(c.name, source), target, nameCase),
        sourceType: nativeType(c, source),
        targetType: tType,
        nullable: !!c.nullable,
        primaryKey: !!c.pk,
        identity: !!c.identity && includeIdentity,
        defaultValue: null,
        warning,
        ruleApplied: !!rule,
      },
    };
  });
}
function createSql(schema: string, table: string, cols: ColumnMapping[], type: DatabaseType, withPk: boolean): string {
  const q = (n: string) => quote(n, type);
  const parts = cols.map(
    (c) =>
      `${q(c.targetName)} ${c.targetType}${c.identity ? ' ' + identity(type) : ''}${c.nullable ? '' : ' NOT NULL'}`,
  );
  const pk = cols.filter((c) => c.primaryKey).map((c) => q(c.targetName));
  if (withPk && pk.length)
    parts.push(`CONSTRAINT ${q(applyCase('pk_' + table, type, 'TARGET_DEFAULT'))} PRIMARY KEY (${pk.join(', ')})`);
  return `CREATE TABLE ${q(schema)}.${q(table)} (${parts.join(', ')})`;
}
function asCreated(name: string, sourceTable: string | null, cols: PlannedCol[], rows = 0): CreatedTable {
  return {
    name,
    sourceTable,
    rows,
    columns: cols.map(({ mapping: c, def }) => ({
      name: c.targetName,
      displayType: c.targetType,
      nullable: c.nullable,
      pk: c.primaryKey,
      sourceCol: def?.name ?? null,
    })),
  };
}
/** Turns a sample table into a "created" one so it can be altered or dropped. */
function materialize(c: MockConnection, schemaKey: string, t: Found): CreatedTable {
  const state = c.schemas[schemaKey];
  if (t.made) return t.made;
  const d = tableDetail(t.def!, schemaKey, c.type);
  const made: CreatedTable = {
    name: d.name,
    sourceTable: t.def!.name,
    rows: t.def!.rows,
    columns: d.columns.map((x, i) => ({
      name: x.name,
      displayType: x.displayType,
      nullable: x.nullable,
      pk: (d.primaryKey?.columns ?? []).includes(x.name),
      sourceCol: t.def!.columns[i]?.name ?? null,
    })),
  };
  state.sample = state.sample.filter((n) => nativeName(n, c.type) !== d.name);
  state.created.push(made);
  return made;
}

const SYNC_DEFAULTS: SyncRequest['options'] = {
  nameCase: 'TARGET_DEFAULT',
  includePrimaryKeys: true,
  includeIndexes: true,
  includeForeignKeys: true,
  includeDefaults: true,
  includeIdentity: true,
  existingTableStrategy: 'ALTER_ADD_COLUMNS',
};

function buildPlan(r: SyncRequest): SyncPlan & { _cols: Record<string, { def: TableDef; cols: PlannedCol[] }> } {
  const src = conn(r.sourceConnectionId);
  const tgt = conn(r.targetConnectionId);
  reachable(src);
  reachable(tgt);
  const sSchema = schemaOf(src, r.sourceSchema);
  const tSchema = schemaOf(tgt, r.targetSchema);
  if (src.id === tgt.id && sSchema.key === tSchema.key)
    throw invalid({ targetSchema: 'Source and target are the same schema' });
  const o: SyncRequest['options'] = { ...SYNC_DEFAULTS, ...(r.options ?? {}) };
  const all = tablesIn(src, sSchema.key);
  const wanted = r.tables?.length ? r.tables : all.filter((t) => !t.def?.view).map((t) => t.name);
  const missing = wanted.filter((w) => !findTable(src, sSchema.key, w));
  if (missing.length) throw invalid({ tables: `Not found in ${sSchema.key}: ${missing.join(', ')}` });

  const tables: TablePlan[] = [];
  const fkStatements: string[] = [];
  const cols: Record<string, { def: TableDef; cols: PlannedCol[] }> = {};
  const q = (n: string) => quote(n, tgt.type);
  const plannedNames = new Set<string>();
  for (const w of wanted) {
    const t = findTable(src, sSchema.key, w)!;
    const def = t.def ?? TABLES[t.made?.sourceTable ?? ''] ?? null;
    if (!def) continue;
    const targetName = applyCase(t.name, tgt.type, o.nameCase);
    plannedNames.add(targetName.toLowerCase());
    const plannedCols = planColumns(def, src.type, tgt.type, o.nameCase, o.includeIdentity);
    const planned = plannedCols.map((x) => x.mapping);
    cols[t.name] = { def, cols: plannedCols };
    const existing =
      tgt.type === 'SQLSERVER'
        ? findTable(tgt, tSchema.key, targetName)
        : (tablesIn(tgt, tSchema.key).find((x) => x.name === targetName) ?? null);
    const statements: string[] = [];
    const warnings = planned.filter((c) => c.warning).map((c) => `Column ${c.sourceName}: ${c.warning}`);
    const differences: string[] = [];
    let status: TablePlan['targetStatus'] = 'MISSING';
    let action: TablePlan['action'] = 'CREATE';
    const create = () => {
      statements.push(createSql(tSchema.key, targetName, planned, tgt.type, o.includePrimaryKeys));
      if (o.includeIndexes) {
        for (const ix of def.indexes ?? []) {
          const name = applyCase(nativeName(ix.name, src.type), tgt.type, o.nameCase);
          statements.push(
            `CREATE ${ix.unique ? 'UNIQUE ' : ''}INDEX ${q(name)} ON ${q(tSchema.key)}.${q(targetName)} (${ix.columns.map((c) => q(applyCase(nativeName(c, src.type), tgt.type, o.nameCase))).join(', ')})`,
          );
        }
      }
      if (o.includeForeignKeys) {
        for (const fk of def.fks ?? []) {
          const refName = applyCase(nativeName(fk.refTable, src.type), tgt.type, o.nameCase);
          fkStatements.push(
            `ALTER TABLE ${q(tSchema.key)}.${q(targetName)} ADD CONSTRAINT ${q(applyCase(nativeName(fk.name, src.type), tgt.type, o.nameCase))} FOREIGN KEY (${fk.columns.map((c) => q(applyCase(nativeName(c, src.type), tgt.type, o.nameCase))).join(', ')}) REFERENCES ${q(tSchema.key)}.${q(refName)} (${fk.refColumns.map((c) => q(applyCase(nativeName(c, src.type), tgt.type, o.nameCase))).join(', ')})`,
          );
        }
      }
    };
    if (existing) {
      if (existing.name !== targetName) warnings.push(`The target already has ${existing.name}, matched ignoring case`);
      const d = detailOf(tgt, tSchema.key, existing);
      const have = new Map(d.columns.map((c) => [c.name.toLowerCase(), c]));
      const add = planned.filter((c) => !have.has(c.targetName.toLowerCase()));
      for (const c of add) differences.push(`Column ${c.targetName} is missing on the target`);
      for (const c of planned) {
        const h = have.get(c.targetName.toLowerCase());
        if (h && h.displayType.toUpperCase() !== c.targetType.toUpperCase())
          differences.push(`Column ${c.targetName}: ${h.displayType} on the target, ${c.targetType} planned`);
      }
      for (const h of d.columns)
        if (!planned.some((c) => c.targetName.toLowerCase() === h.name.toLowerCase()))
          differences.push(`Column ${h.name} exists only on the target`);
      status = differences.length ? 'EXISTS_DIFF' : 'EXISTS_MATCH';
      if (!differences.length) action = 'NONE';
      else if (o.existingTableStrategy === 'SKIP') action = 'SKIP';
      else if (o.existingTableStrategy === 'DROP_AND_CREATE') {
        action = 'RECREATE';
        statements.push(`DROP TABLE ${q(tSchema.key)}.${q(existing.name)}`);
        create();
      } else if (add.length) {
        action = 'ALTER';
        for (const c of add)
          statements.push(`ALTER TABLE ${q(tSchema.key)}.${q(existing.name)} ADD ${q(c.targetName)} ${c.targetType}`);
      } else action = 'NONE';
    } else {
      create();
    }
    tables.push({
      sourceTable: t.name,
      targetTable: targetName,
      targetStatus: status,
      action,
      columns: planned,
      statements,
      warnings,
      differences,
    });
  }
  // Keys pointing at tables that are neither planned nor on the target cannot be added.
  const fks = fkStatements.filter((s) => {
    const ref = /REFERENCES \S+\.["[]([^"\]]+)["\]]/.exec(s)?.[1] ?? '';
    return plannedNames.has(ref.toLowerCase()) || !!findTable(tgt, tSchema.key, ref);
  });
  const count = (a: TablePlan['action']) => tables.filter((t) => t.action === a).length;
  const statementCount = tables.reduce((n, t) => n + t.statements.length, 0) + fks.length;
  return {
    source: { connectionId: src.id, connectionName: src.name, type: src.type, schema: sSchema.key },
    target: { connectionId: tgt.id, connectionName: tgt.name, type: tgt.type, schema: tSchema.key },
    generatedAt: iso(),
    summary: {
      tables: tables.length,
      create: count('CREATE'),
      alter: count('ALTER'),
      recreate: count('RECREATE'),
      skip: count('SKIP'),
      unchanged: count('NONE'),
      warnings: tables.reduce((n, t) => n + t.warnings.length, 0),
      statements: statementCount,
    },
    tables,
    foreignKeyDropStatements: [],
    foreignKeyStatements: fks,
    _cols: cols,
  };
}

function applyPlan(r: ApplyRequest, user: MockUser) {
  const plan = buildPlan(r);
  const phase = r.phase ?? 'ALL';
  const tgt = conn(r.targetConnectionId);
  const key = schemaOf(tgt, r.targetSchema).key;
  if (phase !== 'FOREIGN_KEYS') {
    const drops = plan.tables.filter((t) => t.action === 'RECREATE').map((t) => t.targetTable);
    const confirmed = new Set((r.confirmDropTables ?? []).map((x) => x.toLowerCase()));
    const unconfirmed = drops.filter((d) => !confirmed.has(d.toLowerCase()));
    if (unconfirmed.length)
      throw invalid({
        confirmDropTables: `These tables would be dropped: ${unconfirmed.join(', ')}. To go ahead, list these tables in confirmDropTables`,
      });
  }
  const statements: {
    table: string | null;
    sql: string;
    success: boolean;
    error: string | null;
    durationMs: number;
  }[] = [];
  const run = (table: string | null, sql: string) =>
    statements.push({ table, sql, success: true, error: null, durationMs: 8 + Math.floor(Math.random() * 120) });
  if (phase !== 'FOREIGN_KEYS') {
    for (const t of plan.tables) {
      for (const sql of t.statements) run(t.targetTable, sql);
      const state = tgt.schemas[key];
      const { def: srcDef, cols } = plan._cols[t.sourceTable];
      if (t.action === 'CREATE') state.created.push(asCreated(t.targetTable, srcDef.name, cols));
      if (t.action === 'RECREATE') {
        state.created = state.created.filter((x) => x.name.toLowerCase() !== t.targetTable.toLowerCase());
        state.sample = state.sample.filter(
          (n) => nativeName(n, tgt.type).toLowerCase() !== t.targetTable.toLowerCase(),
        );
        state.created.push(asCreated(t.targetTable, srcDef.name, cols));
      }
      if (t.action === 'ALTER') {
        const made = materialize(tgt, key, findTable(tgt, key, t.targetTable)!);
        for (const { mapping: c, def } of cols)
          if (!made.columns.some((x) => x.name.toLowerCase() === c.targetName.toLowerCase()))
            made.columns.push({
              name: c.targetName,
              displayType: c.targetType,
              nullable: true,
              pk: false,
              sourceCol: def?.name ?? null,
            });
      }
    }
  }
  if (phase !== 'TABLES')
    for (const sql of plan.foreignKeyStatements) run(/ALTER TABLE \S+\.["[]([^"\]]+)/.exec(sql)?.[1] ?? null, sql);
  const durationMs = statements.reduce((n, s) => n + s.durationMs, 0);
  const runId = nextId();
  S.history.unshift({
    id: runId,
    sourceConnectionName: plan.source.connectionName,
    sourceType: plan.source.type,
    sourceSchema: plan.source.schema,
    targetConnectionName: plan.target.connectionName,
    targetType: plan.target.type,
    targetSchema: plan.target.schema,
    phase,
    strategy: r.options?.existingTableStrategy ?? 'ALTER_ADD_COLUMNS',
    tables: plan.tables.length,
    executed: statements.length,
    failed: 0,
    skipped: 0,
    status: 'SUCCESS',
    startedBy: user.username,
    startedAt: iso(),
    durationMs,
    statements,
  });
  audit(
    user.username,
    'schema-service',
    'SCHEMA_APPLY',
    `${plan.source.connectionName}.${plan.source.schema} → ${plan.target.connectionName}.${plan.target.schema}`,
    'SUCCESS',
    `${statements.length} statements`,
  );
  return { runId, status: 'SUCCESS', executed: statements.length, failed: 0, skipped: 0, durationMs, statements };
}

// ── Migrations: a time-based simulation ───────────────────────
const ACTIVE = ['QUEUED', 'RUNNING', 'STOPPING'];
const fmt = (n: number) => n.toLocaleString('en');

function log(
  m: SimMigration,
  level: 'INFO' | 'WARN' | 'ERROR',
  message: string,
  table: string | null = null,
  at = now(),
): void {
  m.logs.push({ id: nextId(), timestamp: iso(at), level, table, message });
  if (m.logs.length > 2000) m.logs.splice(0, m.logs.length - 2000);
}
function once(m: SimMigration, key: string): boolean {
  if (m.emitted.includes(key)) return false;
  m.emitted.push(key);
  return true;
}
function sourceDef(m: SimMigration, table: string): TableDef | null {
  const c = conn(m.sourceConnectionId);
  const t = findTable(c, m.sourceSchema, table);
  return t?.def ?? (t?.made?.sourceTable ? TABLES[t.made.sourceTable] : null) ?? null;
}
function rowsFor(m: SimMigration, spec: Pick<TableSpec, 'sourceTable' | 'whereClause' | 'rowLimit'>): number {
  const c = conn(m.sourceConnectionId);
  const t = findTable(c, m.sourceSchema, spec.sourceTable);
  let n = t ? rowsOf(t) : 0;
  if (spec.whereClause) n = Math.round(n * 0.62);
  if (spec.rowLimit) n = Math.min(n, spec.rowLimit);
  return n;
}
/** Column types an incremental copy can follow (as the server accepts them). */
const GROWING_TYPE =
  /^(tinyint|smallint|int|integer|bigint|int2|int4|int8|smallserial|serial|bigserial|number|numeric|decimal|dec|date|datetime|datetime2|smalldatetime|datetimeoffset|timestamp|timestamptz)\b/;

function targetRows(m: SimMigration, t: SimTable): number {
  const tgt = conn(m.targetConnectionId);
  const key = Object.keys(tgt.schemas).find((k) => k.toLowerCase() === m.targetSchema.toLowerCase());
  const found = key ? findTable(tgt, key, t.targetTable) : null;
  return found ? rowsOf(found) : 0;
}
/** Fixes what a new run reads: every row, or for an incremental table the rows past the last mark. */
function planRun(m: SimMigration, t: SimTable): void {
  const all = rowsFor(m, t);
  t.targetBefore = m.options.loadMode === 'TRUNCATE_INSERT' ? 0 : targetRows(m, t);
  if (t.incrementalColumn) {
    t.windowFrom = t.lastMark ?? null;
    t.rowsTotal = t.lastMark ? Math.max(1, Math.round(all * (t.markIsTime ? 0.04 : 0.012))) : all;
    t.windowTo = t.markIsTime ? iso().slice(0, 23) : String(t.lastMark ? Number(t.lastMark) + t.rowsTotal : all);
  } else {
    t.windowFrom = t.windowTo = null;
    t.rowsTotal = all;
  }
  t.updateShare =
    m.options.loadMode !== 'UPSERT' || t.targetBefore === 0 ? 0 : t.incrementalColumn && t.lastMark ? 0.7 : 0.98;
}
/** Rows a transform chain refuses (date and number parsing hit a few bad values in the sample data). */
function badRowsFor(spec: TableSpec): number {
  return (spec.columns ?? []).some((c) =>
    (c.transforms ?? []).some((t) => t.type === 'PARSE_DATE' || t.type === 'TO_NUMBER'),
  )
    ? 3
    : 0;
}
/** Plans when each table runs: at most `parallelism` at a time, in order. */
function schedule(m: SimMigration, offset = 900): void {
  const slots = Array.from({ length: Math.max(1, m.options.parallelism) }, () => offset);
  for (const t of m.tables) {
    if (t.status === 'COMPLETED' || t.status === 'SKIPPED') continue;
    const def = sourceDef(m, t.sourceTable);
    const pace = m.pace ?? 1;
    const rps =
      Math.max(9000, 52000 - (def?.columns.length ?? 6) * 3200) * (m.options.chunkSize >= 5000 ? 1.25 : 1) * pace;
    const remaining = Math.max(0, t.rowsTotal - t.rowsWritten);
    const i = slots.indexOf(Math.min(...slots));
    t.startOffset = slots[i];
    t.plannedMs = Math.round(Math.min(48000 / pace, Math.max(1400, (remaining / rps) * 1000)));
    t.base = t.rowsWritten;
    slots[i] += t.plannedMs + 250;
  }
}
function prepare(m: SimMigration): void {
  const tgt = conn(m.targetConnectionId);
  const key = schemaOf(tgt, m.targetSchema).key;
  for (const t of m.tables) {
    const exists =
      tgt.type === 'SQLSERVER'
        ? findTable(tgt, key, t.targetTable)
        : tablesIn(tgt, key).find((x) => x.name === t.targetTable);
    if (!exists && m.options.createMissingTables) {
      const def = sourceDef(m, t.sourceTable);
      if (!def) continue;
      const planned = planColumns(def, m.sourceType, m.targetType, m.options.nameCase);
      const byName = new Map((t.columns ?? []).map((c) => [c.source.toLowerCase(), c]));
      const cols: CreatedColumn[] = [];
      for (const { mapping: p, def: colDef } of planned) {
        const s = byName.get(p.sourceName.toLowerCase());
        if (s?.include === false) continue;
        const outType = [...(s?.transforms ?? [])]
          .reverse()
          .map((x) => CATALOGUE.find((c) => c.type === x.type)?.outputType)
          .find(Boolean);
        cols.push({
          name: s?.target || p.targetName,
          displayType: s?.targetDataType
            ? portableToTarget(s.targetDataType, m.targetType)
            : outType
              ? portableToTarget(outType, m.targetType)
              : p.targetType,
          nullable: p.nullable,
          pk: p.primaryKey,
          sourceCol: colDef?.name ?? null,
        });
      }
      for (const c of t.computedColumns ?? [])
        cols.push({
          name: c.target,
          displayType: portableToTarget(c.dataType, m.targetType),
          nullable: true,
          pk: false,
          sourceCol: null,
        });
      tgt.schemas[key].created.push({ name: t.targetTable, sourceTable: def.name, rows: 0, columns: cols });
      log(m, 'INFO', `Created table ${key}.${t.targetTable} (${cols.length} columns)`, t.sourceTable);
    } else if (exists && m.options.loadMode === 'TRUNCATE_INSERT' && t.rowsWritten === 0) {
      log(m, 'INFO', `Emptied ${key}.${exists.name} (TRUNCATE)`, t.sourceTable);
      if (exists.made) exists.made.rows = 0;
    }
  }
}
function beginRun(m: SimMigration, user: MockUser, fresh: boolean, trigger: RunTrigger = 'MANUAL'): void {
  m.stoppedBy = null;
  if (fresh) {
    // The run before keeps how it ended.
    syncRun(m);
    m.run += 1;
    m.attempt = 1;
    m.emitted = [];
    m.errorMessage = null;
    m.warnings = 0;
    for (const t of m.tables)
      Object.assign(t, {
        status: 'PENDING',
        rowsRead: 0,
        rowsWritten: 0,
        rowsSkipped: 0,
        progress: 0,
        rowsPerSecond: null,
        startedAt: null,
        endedAt: null,
        durationMs: null,
        errorMessage: null,
        validation: null,
        targetRowCount: null,
        failAt: t.badRows && m.options.maxErrorRows < t.badRows ? 0.37 : null,
      });
    log(
      m,
      'INFO',
      trigger === 'SCHEDULE'
        ? `Run ${m.run} started by its schedule, as ${user.username}`
        : `Run ${m.run} started by ${user.username}`,
    );
    for (const t of m.tables) {
      if (!t.drift) continue;
      if (m.options.loadMode === 'TRUNCATE_INSERT') t.drift = null;
      else if (m.options.loadMode === 'UPSERT' && !t.incrementalColumn)
        t.drift = { ...t.drift, changed: [], deleted: [] };
    }
    log(m, 'INFO', `Prepare: checking ${m.tables.length} table(s) on ${m.targetConnectionName}.${m.targetSchema}`);
    for (const t of m.tables) planRun(m, t);
    prepare(m);
    for (const t of m.tables) {
      if (t.incrementalColumn) {
        const after = m.options.loadMode === 'UPSERT' ? 'from' : 'after';
        log(
          m,
          'INFO',
          t.windowFrom
            ? `Incremental by ${t.incrementalColumn}: rows ${after} ${t.windowFrom} up to ${t.windowTo} (${fmt(t.rowsTotal)} rows)`
            : `Incremental by ${t.incrementalColumn}: first copy, every row up to ${t.windowTo} (${fmt(t.rowsTotal)} rows)`,
          t.sourceTable,
        );
      } else log(m, 'INFO', `Counted ${fmt(t.rowsTotal)} rows to copy`, t.sourceTable);
    }
  } else {
    m.attempt += 1;
    m.emitted = m.emitted.filter((k) => k.startsWith('done:'));
    m.errorMessage = null;
    for (const t of m.tables) {
      if (t.status === 'FAILED' || t.status === 'STOPPED') {
        t.status = 'PENDING';
        t.errorMessage = null;
        // Failures caused by the data happen again; a network failure does not.
        t.failAt = t.badRows && m.options.maxErrorRows < t.badRows ? 0.37 : null;
      }
    }
    log(m, 'INFO', `Resuming run ${m.run} (attempt ${m.attempt}), started by ${user.username}`);
    for (const t of m.tables)
      if (t.status === 'PENDING' && t.rowsWritten > 0)
        log(m, 'INFO', `Continues after ${fmt(t.rowsWritten)} rows already written`, t.sourceTable);
  }
  m.status = 'RUNNING';
  m.startedBy = user.username;
  m.startedAt = fresh || !m.startedAt ? iso() : m.startedAt;
  m.endedAt = null;
  m.stopRequestedAt = null;
  m.runStartedAt = now();
  schedule(m);
  if (fresh) runsList().push(newRun(m, trigger, user.username));
  syncRun(m);
}
function setRows(m: SimMigration, t: SimTable): void {
  const tgt = conn(m.targetConnectionId);
  const key = Object.keys(tgt.schemas).find((k) => k.toLowerCase() === m.targetSchema.toLowerCase());
  if (!key) return;
  const made = tgt.schemas[key].created.find((x) => x.name.toLowerCase() === t.targetTable.toLowerCase());
  if (made) made.rows = t.targetBefore + (t.rowsWritten - Math.round(t.rowsWritten * t.updateShare));
}
/** Moves a running migration forward to "now". */
function tick(m: SimMigration): void {
  playCompares(m);
  if (!ACTIVE.includes(m.status)) return;
  const t0 = m.runStartedAt;
  const nowMs = now();
  const stopAt = m.stopRequestedAt && nowMs - m.stopRequestedAt > 1500 ? m.stopRequestedAt + 1500 : null;
  const at = stopAt ?? nowMs;
  const el = at - t0;
  for (const t of m.tables) {
    if (t.status === 'COMPLETED' || t.status === 'FAILED' || t.status === 'SKIPPED') continue;
    if (el < t.startOffset) {
      t.status = 'PENDING';
      continue;
    }
    const frac = Math.min(1, (el - t.startOffset) / t.plannedMs);
    const startMs = t0 + t.startOffset;
    if (!t.startedAt || t.status === 'PENDING') {
      if (!t.startedAt) t.startedAt = iso(startMs);
      if (once(m, `start:${t.id}:${m.attempt}`))
        log(
          m,
          'INFO',
          `Copying into ${m.targetSchema}.${t.targetTable}${t.base ? ` from row ${fmt(t.base + 1)}` : ''} (${fmt(t.rowsTotal - t.base)} rows, chunks of ${fmt(m.options.chunkSize)})`,
          t.sourceTable,
          startMs,
        );
    }
    const chunk = Math.max(1, Math.min(m.options.chunkSize, 100000));
    if (t.failAt !== null && frac >= t.failAt) {
      t.rowsWritten = Math.floor((t.base + (t.rowsTotal - t.base) * t.failAt) / chunk) * chunk;
      t.status = 'FAILED';
      t.errorMessage = t.badRows
        ? `PARSE_DATE on SIGNUP_DATE: '31/02/2024' does not match dd/MM/yyyy (row ${fmt(t.rowsWritten + 17)})`
        : 'SQLCODE=-30081, SQLSTATE=08001: a communication error was detected (connection reset by peer)';
      t.endedAt = iso(startMs + t.plannedMs * t.failAt);
      setRows(m, t); // the chunks written before stay
      log(m, 'ERROR', `Failed: ${t.errorMessage}`, t.sourceTable, startMs + t.plannedMs * t.failAt);
      continue;
    }
    const written = t.base + Math.floor(((t.rowsTotal - t.base) * frac) / chunk) * chunk;
    t.rowsWritten =
      frac >= 1 ? t.rowsTotal - Math.min(t.badRows, m.options.maxErrorRows) : Math.min(written, t.rowsTotal);
    t.rowsRead = t.rowsWritten;
    t.rowsPerSecond = Math.round(((t.rowsTotal - t.base) / t.plannedMs) * 1000 * 10) / 10;
    t.status = 'RUNNING';
    for (const q of [25, 50, 75]) {
      if (frac * 100 >= q && once(m, `p${q}:${t.id}:${m.attempt}`))
        log(
          m,
          'INFO',
          `${fmt(t.base + Math.floor(((t.rowsTotal - t.base) * q) / 100 / chunk) * chunk)} rows written (${q}%), ${fmt(Math.round(t.rowsPerSecond))} rows/s`,
          t.sourceTable,
          startMs + (t.plannedMs * q) / 100,
        );
    }
    if (t.badRows && m.options.maxErrorRows >= t.badRows && frac > 0.4 && once(m, `skip:${t.id}:${m.attempt}`)) {
      t.rowsSkipped = t.badRows;
      for (let k = 0; k < t.badRows; k++)
        log(
          m,
          'WARN',
          `Skipped row ${fmt(1204 + k * 3171)}: PARSE_DATE on SIGNUP_DATE: '3${k}/02/2024' does not match dd/MM/yyyy`,
          t.sourceTable,
        );
    }
    if (frac >= 1) {
      t.status = 'COMPLETED';
      t.progress = 100;
      t.endedAt = iso(startMs + t.plannedMs);
      t.durationMs = t.plannedMs;
      t.rowsRead = t.rowsWritten + t.rowsSkipped;
      setRows(m, t);
      if (once(m, `done:${t.id}`)) {
        const updated = Math.round(t.rowsWritten * t.updateShare);
        const split =
          m.options.loadMode === 'UPSERT' ? ` (${fmt(updated)} updated, ${fmt(t.rowsWritten - updated)} inserted)` : '';
        log(
          m,
          'INFO',
          `Done: ${fmt(t.rowsWritten)} rows written${split} in ${(t.plannedMs / 1000).toFixed(1)} s`,
          t.sourceTable,
          startMs + t.plannedMs,
        );
        if (t.incrementalColumn && t.windowTo) {
          t.lastMark = t.windowTo;
          log(
            m,
            'INFO',
            `The next incremental copy reads rows with ${t.incrementalColumn} ${m.options.loadMode === 'UPSERT' ? '≥' : '>'} ${t.lastMark}`,
            t.sourceTable,
            startMs + t.plannedMs,
          );
        }
      }
    }
  }
  for (const t of m.tables) {
    t.rowsUpdated = Math.round(t.rowsWritten * t.updateShare);
    t.rowsInserted = t.rowsWritten - t.rowsUpdated;
    t.progress = t.rowsTotal
      ? Math.min(100, Math.round(((t.rowsWritten + t.rowsSkipped) / t.rowsTotal) * 1000) / 10)
      : t.status === 'COMPLETED'
        ? 100
        : 0;
    if (t.status !== 'RUNNING' && t.status !== 'COMPLETED')
      t.rowsPerSecond = t.status === 'PENDING' ? null : t.rowsPerSecond;
  }
  if (m.status === 'QUEUED' && el > 600) m.status = 'RUNNING';
  if (stopAt) {
    // A stop during the compare after the run stops the compare too.
    const c = comparesOf(m).find((x) => x.afterRun && x.run === m.run && x.startedAt >= m.runStartedAt);
    if (c && m.stopRequestedAt !== null && !finishedCompare(playCompare(m, c, m.stopRequestedAt).status)) {
      c.stopAt = Math.max(c.startedAt, m.stopRequestedAt + 1000);
      c.stoppedBy = m.stoppedBy ?? null;
      playCompare(m, c);
    }
    for (const t of m.tables)
      if (t.status === 'RUNNING') {
        t.status = 'STOPPED';
        t.rowsPerSecond = null;
        setRows(m, t);
      }
    m.status = 'STOPPED';
    m.endedAt = iso(stopAt);
    log(
      m,
      'WARN',
      `Stopped after the current chunks: ${fmt(m.tables.reduce((n, t) => n + t.rowsWritten, 0))} rows are on the target`,
      null,
      stopAt,
    );
    runEnded(m);
    return;
  }
  const failed = m.tables.filter((t) => t.status === 'FAILED');
  const running = m.tables.some((t) => t.status === 'RUNNING');
  if (failed.length && !running) {
    for (const t of m.tables) if (t.status === 'PENDING') t.status = 'STOPPED';
    m.status = 'FAILED';
    m.errorMessage = `${failed.length} table(s) failed. ${failed[0].sourceTable}: ${failed[0].errorMessage}`;
    m.endedAt = iso();
    log(m, 'ERROR', `Run ${m.run} failed: ${failed.map((t) => t.sourceTable).join(', ')}`);
    runEnded(m);
    return;
  }
  const lastEnd = Math.max(...m.tables.map((t) => t.startOffset + t.plannedMs));
  if (m.tables.every((t) => t.status === 'COMPLETED' || t.status === 'SKIPPED') && el > lastEnd + 900) {
    const finishAt = t0 + lastEnd + 900;
    if (once(m, `finish:${m.attempt}`)) {
      const created = m.tables.length;
      if (m.options.includeIndexes || m.options.applyForeignKeys)
        log(m, 'INFO', `Finish: indexes and foreign keys created on ${created} table(s)`, null, finishAt - 400);
      if (m.options.resetIdentity)
        log(m, 'INFO', 'Finish: identity counters moved past the copied ids', null, finishAt - 300);
      if (m.options.validateRowCounts) {
        for (const t of m.tables) {
          t.validation = 'MATCH';
          t.targetRowCount = t.targetBefore + (t.rowsInserted ?? t.rowsWritten);
        }
        log(m, 'INFO', `Finish: row counts match on ${m.tables.length} table(s)`, null, finishAt - 200);
      }
    }
    // The compare after the run is its last step: the run ends with it, differences are a warning.
    let endAt = finishAt;
    let compareWarning = false;
    if (m.options.compareAfterRun) {
      const p = playCompare(m, afterRunCompare(m, finishAt));
      if (!finishedCompare(p.status)) return;
      endAt = p.endedAt! + 150;
      compareWarning = p.status === 'DIFFERENT' || p.status === 'FAILED';
    }
    const skipped = m.tables.reduce((n, t) => n + t.rowsSkipped, 0);
    m.warnings = (skipped ? 1 : 0) + (compareWarning ? 1 : 0);
    m.status = m.warnings ? 'COMPLETED_WITH_WARNINGS' : 'COMPLETED';
    m.endedAt = iso(endAt);
    log(
      m,
      m.warnings ? 'WARN' : 'INFO',
      `Finished run ${m.run}: ${fmt(m.tables.reduce((n, t) => n + t.rowsWritten, 0))} rows${skipped ? `, ${skipped} skipped` : ''}${compareWarning ? ', the data compare found differences' : ''}`,
      null,
      endAt,
    );
    audit(m.startedBy, 'migration-service', 'MIGRATION_FINISH', m.name, 'SUCCESS', m.status, endAt);
    runEnded(m);
  }
}
function totals(m: SimMigration) {
  const rowsTotal = m.tables.reduce((n, t) => n + t.rowsTotal, 0);
  const rowsWritten = m.tables.reduce((n, t) => n + t.rowsWritten, 0);
  const rowsSkipped = m.tables.reduce((n, t) => n + t.rowsSkipped, 0);
  const rowsUpdated = m.tables.reduce((n, t) => n + (t.rowsUpdated ?? 0), 0);
  const running = m.tables.filter((t) => t.status === 'RUNNING');
  const start = m.startedAt ? new Date(m.startedAt).getTime() : null;
  const end = m.endedAt ? new Date(m.endedAt).getTime() : now();
  return {
    rowsTotal,
    rowsWritten,
    rowsSkipped,
    rowsUpdated,
    rowsRead: rowsWritten + rowsSkipped,
    progress: rowsTotal
      ? Math.min(100, Math.round(((rowsWritten + rowsSkipped) / rowsTotal) * 1000) / 10)
      : m.status.startsWith('COMPLETED')
        ? 100
        : 0,
    tablesCompleted: m.tables.filter((t) => t.status === 'COMPLETED' || t.status === 'SKIPPED').length,
    rowsPerSecond: running.length
      ? Math.round(running.reduce((n, t) => n + (t.rowsPerSecond ?? 0), 0))
      : start && m.endedAt
        ? Math.round((rowsWritten / Math.max(1, end - start)) * 1000)
        : null,
    durationMs: start ? end - start : null,
  };
}
function summary(m: SimMigration): MigrationSummary {
  tick(m);
  const t = totals(m);
  return {
    id: m.id,
    name: m.name,
    status: m.status,
    sourceType: m.sourceType,
    sourceConnectionName: m.sourceConnectionName,
    sourceSchema: m.sourceSchema,
    targetType: m.targetType,
    targetConnectionName: m.targetConnectionName,
    targetSchema: m.targetSchema,
    tableCount: m.tables.length,
    tablesCompleted: t.tablesCompleted,
    rowsTotal: t.rowsTotal,
    rowsWritten: t.rowsWritten,
    progress: t.progress,
    attempt: m.attempt,
    createdBy: m.createdBy,
    createdAt: m.createdAt,
    startedAt: m.startedAt,
    endedAt: m.endedAt,
    durationMs: t.durationMs,
    nextRunAt: nextRunOf(m),
  };
}
function detail(m: SimMigration): MigrationDetail {
  const s = summary(m);
  const t = totals(m);
  return {
    ...s,
    description: m.description,
    sourceConnectionId: m.sourceConnectionId,
    targetConnectionId: m.targetConnectionId,
    options: { ...m.options },
    run: m.run,
    startedBy: m.startedBy,
    rowsRead: t.rowsRead,
    rowsSkipped: t.rowsSkipped,
    rowsUpdated: t.rowsUpdated,
    rowsPerSecond: t.rowsPerSecond,
    warnings: m.warnings,
    errorMessage: m.errorMessage,
    schedule: scheduleOf(m) ? scheduleView(scheduleOf(m)!) : null,
    watching: watchesList().some((w) => w.migrationId === m.id && w.username === me),
    watchers: watchesList().filter((w) => w.migrationId === m.id).length,
    comparison: latestComparison(m),
    tables: m.tables.map(
      ({
        startOffset: _a,
        plannedMs: _b,
        base: _c,
        badRows: _d,
        failAt: _e,
        updateShare: _f,
        targetBefore: _g,
        markIsTime: _h,
        drift: _i,
        ...task
      }) => ({ ...task }),
    ),
  };
}
// ── Schedules & run history ───────────────────────────────────
const runsList = () => (S.runs ??= []);
const schedulesList = () => (S.schedules ??= []);
const NEEDED = ['MIGRATION_RUN', 'CONNECTION_USE'];

function newRun(m: SimMigration, trigger: RunTrigger, by: string | null, run: number | null = m.run): MockRun {
  return {
    id: nextId(),
    migrationId: m.id,
    run,
    attempts: 1,
    trigger,
    startedBy: by,
    startedAt: m.startedAt ?? iso(),
    endedAt: null,
    durationMs: null,
    outcome: 'RUNNING',
    rowsRead: 0,
    rowsWritten: 0,
    rowsInserted: 0,
    rowsUpdated: 0,
    rowsSkipped: 0,
    tables: m.tables.length,
    tablesCompleted: 0,
    warnings: 0,
    message: null,
    traceId: newTraceId(),
  };
}
/** Copies the migration's state into the record of its current run (created for runs older than the history). */
function syncRun(m: SimMigration): void {
  if (m.run < 1) return;
  let r = runsList().find((x) => x.migrationId === m.id && x.run === m.run);
  if (!r) {
    r = newRun(m, 'MANUAL', m.startedBy);
    runsList().push(r);
  }
  // a restart is a request of its own: the run takes its trace id, as migration-service does
  if (r.attempts !== m.attempt) r.traceId = newTraceId();
  const t = totals(m);
  const active = ACTIVE.includes(m.status);
  Object.assign(r, {
    attempts: m.attempt,
    startedBy: m.startedBy ?? r.startedBy,
    startedAt: m.startedAt ?? r.startedAt,
    endedAt: active ? null : m.endedAt,
    durationMs: t.durationMs,
    outcome: (active || m.status === 'DRAFT' ? 'RUNNING' : m.status) as RunOutcome,
    rowsRead: t.rowsRead,
    rowsWritten: t.rowsWritten,
    rowsUpdated: t.rowsUpdated,
    rowsInserted: t.rowsWritten - t.rowsUpdated,
    rowsSkipped: t.rowsSkipped,
    tables: m.tables.length,
    tablesCompleted: t.tablesCompleted,
    warnings: m.warnings,
    message: m.errorMessage,
  });
}
function scheduleOf(m: SimMigration): MockSchedule | undefined {
  return schedulesList().find((x) => x.migrationId === m.id);
}
function nextRunOf(m: SimMigration): string | null {
  const s = scheduleOf(m);
  return s?.enabled && s.nextRunAt !== null ? iso(s.nextRunAt) : null;
}
function ruleOf(s: MockSchedule): Rule | null {
  return compileRule(
    {
      kind: s.kind,
      everyHours: s.everyHours,
      minute: s.minute,
      time: s.time,
      days: s.days,
      dayOfMonth: s.dayOfMonth,
      cron: s.cronInput,
      timeZone: s.timeZone,
    },
    now(),
    {},
  );
}
function compileOrFail(body: Record<string, unknown>): Rule {
  const errors: Record<string, string> = {};
  const rule = compileRule(body as unknown as ScheduleRequest, now(), errors);
  if (!rule) throw invalid(errors);
  return rule;
}
function scheduleView(s: MockSchedule): Schedule {
  const rule = ruleOf(s);
  return {
    enabled: s.enabled,
    kind: s.kind,
    everyHours: s.everyHours,
    minute: s.minute,
    time: s.time,
    days: s.days,
    dayOfMonth: s.dayOfMonth,
    cron: s.cronInput,
    expression: s.cron,
    timeZone: s.timeZone,
    description: rule ? rule.description : 'The rule is no longer valid: save the schedule again',
    owner: s.owner,
    nextRunAt: s.enabled && s.nextRunAt !== null ? iso(s.nextRunAt) : null,
    nextRuns: rule && s.enabled ? upcoming(rule, now(), 5).map((t) => isoInZone(t, s.timeZone)) : [],
    lastRunAt: s.lastRunAt,
    lastResult: s.lastResult,
    lastMessage: s.lastMessage,
    pausedReason: s.pausedReason,
    updatedBy: s.updatedBy,
    updatedAt: s.updatedAt,
  };
}
/** "2026-12-18 02:30" on the schedule's clock. */
function dueText(ms: number, zone: string): string {
  return isoInZone(ms, zone).slice(0, 16).replace('T', ' ');
}
function handled(s: MockSchedule, result: MockSchedule['lastResult'], message: string, next: number | null): void {
  s.lastResult = result;
  s.lastMessage = message;
  s.lastRunAt = iso();
  s.nextRunAt = s.enabled ? next : null;
  s.failuresInRow = result === 'NOT_STARTED' ? s.failuresInRow + 1 : 0;
}
function pauseSchedule(s: MockSchedule, m: SimMigration, reason: string): void {
  const message = `${reason}. The schedule was switched off; saving it again makes you its owner and switches it back on.`;
  handled(s, 'NOT_STARTED', message, null);
  s.enabled = false;
  s.pausedReason = message;
  runsList().push({ ...newRun(m, 'SCHEDULE', s.owner, null), startedAt: iso(), outcome: 'NOT_STARTED', message });
  log(m, 'ERROR', `Schedule: ${message}`);
  audit(s.owner, 'migration-service', 'SCHEDULE_PAUSE', m.name, 'FAILURE', message);
  scheduleEvent('SCHEDULE_PAUSED', s, m, message);
}
let checkingSchedules = false;
/** What migration-service's scheduler does every 15 s, done here at each request of the demo. */
function runDueSchedules(): void {
  if (checkingSchedules) return;
  checkingSchedules = true;
  try {
    const t = now();
    for (const s of schedulesList()) {
      if (!s.enabled || s.nextRunAt === null || s.nextRunAt > t) continue;
      const m = S.migrations.find((x) => x.id === s.migrationId);
      if (!m) continue;
      const rule = ruleOf(s);
      if (!rule) {
        pauseSchedule(s, m, `The schedule's rule is no longer valid (time zone ${s.timeZone})`);
        continue;
      }
      const next = upcoming(rule, t, 1)[0] ?? null;
      tick(m);
      // A run would change the target underneath a running compare: that time is skipped too.
      const busy = ACTIVE.includes(m.status)
        ? `Run ${m.run} was still going`
        : compareRunning(m)
          ? 'A data compare was running'
          : null;
      if (busy) {
        const message = `${busy} at ${dueText(s.nextRunAt, s.timeZone)}, so this time was skipped`;
        handled(s, 'SKIPPED', message, next);
        runsList().push({ ...newRun(m, 'SCHEDULE', s.owner, null), startedAt: iso(), outcome: 'SKIPPED', message });
        log(m, 'WARN', `Schedule: ${message}`);
        audit(s.owner, 'migration-service', 'SCHEDULE_SKIP', m.name, 'SUCCESS', message);
        scheduleEvent('SCHEDULE_SKIPPED', s, m, message);
        continue;
      }
      const owner = S.users.find((u) => u.username === s.owner);
      if (!owner) {
        pauseSchedule(s, m, `The user ${s.owner} no longer exists`);
        continue;
      }
      if (!owner.enabled) {
        pauseSchedule(s, m, `The user ${s.owner} is disabled`);
        continue;
      }
      const missing = NEEDED.filter((p) => !permissionsOf(owner).includes(p));
      if (missing.length) {
        const labels = missing.map((p) => `"${PERMISSION_INFO[p]?.[1] ?? p}"`).join(' and ');
        pauseSchedule(
          s,
          m,
          `The user ${s.owner} no longer has the permission${missing.length > 1 ? 's' : ''} ${labels}`,
        );
        continue;
      }
      beginRun(m, owner, true, 'SCHEDULE');
      m.status = 'QUEUED';
      audit(
        owner.username,
        'migration-service',
        'MIGRATION_START',
        m.name,
        'SUCCESS',
        `run ${m.run}, attempt 1, by its schedule`,
      );
      handled(s, 'STARTED', `Run ${m.run} started as ${owner.username}`, next);
    }
  } finally {
    checkingSchedules = false;
  }
}
/** Schedules for a few sample migrations, and a history that shows each kind of entry. */
function seedSchedules(): void {
  if (S.schedules) return;
  quiet = true;
  try {
    seedSampleSchedules();
  } finally {
    quiet = false;
  }
}
function seedSampleSchedules(): void {
  S.schedules = [];
  for (const m of S.migrations) syncRun(m);
  const t = now();
  const find = (name: string) => S.migrations.find((m) => m.name === name);
  const add = (m: SimMigration, req: ScheduleRequest, owner: string, extra: Partial<MockSchedule> = {}) => {
    const rule = compileRule(req, t, {})!;
    const s: MockSchedule = {
      migrationId: m.id,
      enabled: true,
      kind: rule.kind,
      everyHours: rule.everyHours,
      minute: rule.minute,
      time: rule.time,
      days: rule.days,
      dayOfMonth: rule.dayOfMonth,
      cronInput: rule.cronInput,
      cron: rule.cron,
      timeZone: rule.zone,
      owner,
      nextRunAt: upcoming(rule, t, 1)[0] ?? null,
      lastRunAt: null,
      lastResult: null,
      lastMessage: null,
      pausedReason: null,
      updatedBy: owner,
      updatedAt: iso(t - 16 * 86400000),
      failuresInRow: 0,
      ...extra,
    };
    if (!s.enabled) s.nextRunAt = null;
    schedulesList().push(s);
    return { s, rule };
  };
  const past = (m: SimMigration, r: Partial<MockRun> & Pick<MockRun, 'startedAt' | 'outcome'>) =>
    runsList().push({ ...newRun(m, 'SCHEDULE', 'maya', null), ...r });

  const hr = find('HR nightly to analytics');
  if (hr) {
    const { s, rule } = add(hr, { kind: 'DAILY', time: '02:00', timeZone: 'Europe/Berlin' }, 'maya');
    const nights = upcoming(rule, t - 15 * 86400000, 16).filter((x) => x < t - 3 * 86400000);
    const rows = Math.max(
      1000,
      hr.tables.reduce((n, x) => n + x.rowsTotal, 0),
    );
    const took = runsList().find((x) => x.migrationId === hr.id && x.run === hr.run)?.durationMs ?? 3200;
    nights.forEach((at, i) => {
      const failed = i === nights.length - 5;
      const ms = Math.round(took * (failed ? 0.45 : 0.82 + ((i * 37) % 36) / 100));
      past(hr, {
        run: i + 1,
        startedAt: iso(at),
        endedAt: iso(at + ms),
        durationMs: ms,
        outcome: failed ? 'FAILED' : 'COMPLETED',
        rowsRead: failed ? Math.round(rows * 0.4) : rows + i * 37,
        rowsWritten: failed ? Math.round(rows * 0.4) : rows + i * 37,
        rowsInserted: failed ? Math.round(rows * 0.4) : rows + i * 37,
        tablesCompleted: failed ? Math.max(0, hr.tables.length - 1) : hr.tables.length,
        message: failed
          ? '1 table(s) failed. EMPLOYEES: ORA-03113: end-of-file on communication channel (the network dropped)'
          : null,
      });
    });
    // The current run is the latest night's; renumber it after the history.
    const latest = nights.length + 1;
    const cur = runsList().find((x) => x.migrationId === hr.id && x.run === hr.run);
    for (const l of hr.logs)
      l.message = l.message
        .replace(/\b([Rr]un) 1\b/, `$1 ${latest}`)
        .replace(/^(Run \d+ started by) (\S+)$/, '$1 its schedule, as $2');
    if (cur) Object.assign(cur, { run: latest, trigger: 'SCHEDULE' });
    hr.run = latest;
    const missed = upcoming(rule, t - 2 * 86400000, 1)[0];
    if (missed < t) {
      const message =
        'The scheduled run did not start: connection-service is not running or not reachable, so the connection details cannot be read (waited 10 minutes)';
      past(hr, { startedAt: iso(missed + 600000), outcome: 'NOT_STARTED', message });
      Object.assign(s, { lastResult: 'NOT_STARTED', lastMessage: message, lastRunAt: iso(missed + 600000) });
    }
  }

  const ledger = find('Ledger sync (incremental)');
  if (ledger) {
    const { s } = add(ledger, { kind: 'HOURLY', everyHours: 6, minute: 20, timeZone: 'UTC' }, 'admin');
    for (const r of runsList().filter((x) => x.migrationId === ledger.id && x.run !== null && x.run > 1))
      Object.assign(r, { trigger: 'SCHEDULE', startedBy: 'admin' });
    past(ledger, {
      startedBy: 'admin',
      startedAt: iso(t - 18 * 3600000),
      outcome: 'SKIPPED',
      message: `Run 2 was still going at ${dueText(t - 18 * 3600000, 'UTC')}, so this time was skipped`,
    });
    Object.assign(s, {
      lastResult: 'STARTED',
      lastMessage: `Run ${ledger.run} started as admin`,
      lastRunAt: iso(t - 40 * 60000),
    });
  }

  const fin = find('Finance ledger to SQL Server');
  if (fin) {
    const reason =
      'The user omar no longer has the permission "Use connections". The schedule was switched off; saving it again makes you its owner and switches it back on.';
    add(fin, { kind: 'WEEKDAYS', time: '06:30', timeZone: 'America/New_York' }, 'omar', {
      enabled: false,
      pausedReason: reason,
      lastResult: 'NOT_STARTED',
      lastMessage: reason,
      lastRunAt: iso(t - 26 * 3600000),
    });
    past(fin, { startedBy: 'omar', startedAt: iso(t - 26 * 3600000), outcome: 'NOT_STARTED', message: reason });
  }

  const masking = find('Customer masking test');
  if (masking)
    add(masking, { kind: 'WEEKLY', days: ['MON', 'THU'], time: '22:00', timeZone: 'UTC' }, 'maya', { enabled: false });
}
function migration(id: string): SimMigration {
  const m = S.migrations.find((x) => x.id === Number(id));
  if (!m) throw new Problem(404, `No migration with id ${id}`);
  return m;
}

function createMigration(r: MigrationRequest, user: MockUser, startNow: boolean): SimMigration {
  const errors: Record<string, string> = {};
  if (!r.name?.trim()) errors['name'] = 'Give the migration a name';
  if (S.migrations.some((x) => x.name.toLowerCase() === r.name?.trim().toLowerCase()))
    errors['name'] = 'Another migration already has this name';
  const src = conn(r.sourceConnectionId);
  const tgt = conn(r.targetConnectionId);
  reachable(src);
  reachable(tgt);
  const sKey = schemaOf(src, r.sourceSchema).key;
  const tKey = schemaOf(tgt, r.targetSchema).key;
  if (src.id === tgt.id && sKey === tKey) errors['targetSchema'] = 'Source and target are the same schema';
  const o: MigrationRequest['options'] = { ...defaults(), ...(r.options ?? {}) };
  const specs: TableSpec[] = r.tables?.length
    ? r.tables
    : tablesIn(src, sKey)
        .filter((t) => !t.def?.view)
        .map((t) => ({ sourceTable: t.name }));
  const names = new Set<string>();
  const tables: SimTable[] = specs.map((spec, i) => {
    const found = findTable(src, sKey, spec.sourceTable);
    if (!found) errors[`tables[${i}].sourceTable`] = `${spec.sourceTable} does not exist in ${sKey}`;
    const d = found ? detailOf(src, sKey, found) : null;
    const colNames = new Set((d?.columns ?? []).map((c) => c.name.toLowerCase()));
    for (const c of spec.columns ?? []) {
      if (!colNames.has(c.source.toLowerCase())) errors[`tables[${i}].columns`] = `Unknown column ${c.source}`;
      for (const t of c.transforms ?? [])
        if (!CATALOGUE.some((x) => x.type === t.type)) errors[`tables[${i}].columns`] = `Unknown transform ${t.type}`;
    }
    for (const c of spec.computedColumns ?? []) {
      for (const ph of c.value?.match(/\{([^}]+)\}/g) ?? [])
        if (c.kind === 'TEMPLATE' && !colNames.has(ph.slice(1, -1).toLowerCase()))
          errors[`tables[${i}].computedColumns`] =
            `The template uses ${ph}, which is not a column of ${spec.sourceTable}`;
    }
    if (spec.whereClause && /;|--|\/\*/.test(spec.whereClause))
      errors[`tables[${i}].whereClause`] = 'A filter cannot contain ; or comments';
    let incrementalColumn: string | null = null;
    let markIsTime = false;
    if (spec.incrementalColumn?.trim()) {
      const key = `tables[${i}].incrementalColumn`;
      const col = d?.columns.find((c) => c.name.toLowerCase() === spec.incrementalColumn!.trim().toLowerCase());
      const type = col?.typeName.trim().toLowerCase() ?? '';
      if (!col) errors[key] = `${spec.sourceTable} has no column ${spec.incrementalColumn.trim()}`;
      else if (!GROWING_TYPE.test(type))
        errors[key] = `${col.name} is ${col.displayType}: choose a number, date or timestamp column whose values grow`;
      else if (o.loadMode === 'TRUNCATE_INSERT')
        errors[key] =
          'An incremental copy adds to the target: choose the load mode "append" or "insert or update" instead of emptying the target first';
      else if (spec.rowLimit) errors[key] = 'An incremental copy cannot have a row limit: remove one of the two';
      if (col) {
        incrementalColumn = col.name;
        markIsTime = /date|time/.test(type);
      }
    }
    const target = spec.targetTable?.trim() || applyCase(found?.name ?? spec.sourceTable, tgt.type, o.nameCase);
    if (names.has(target.toLowerCase())) errors[`tables[${i}].targetTable`] = `Two tables would write to ${target}`;
    names.add(target.toLowerCase());
    const t: SimTable = {
      id: nextId(),
      sourceTable: found?.name ?? spec.sourceTable,
      targetTable: target,
      whereClause: spec.whereClause ?? null,
      rowLimit: spec.rowLimit ?? null,
      columns: spec.columns ?? [],
      computedColumns: spec.computedColumns ?? [],
      incrementalColumn,
      lastMark: null,
      windowFrom: null,
      windowTo: null,
      status: 'PENDING',
      rowsTotal: 0,
      rowsRead: 0,
      rowsWritten: 0,
      rowsSkipped: 0,
      rowsInserted: 0,
      rowsUpdated: 0,
      progress: 0,
      rowsPerSecond: null,
      startedAt: null,
      endedAt: null,
      durationMs: null,
      errorMessage: null,
      validation: null,
      targetRowCount: null,
      startOffset: 0,
      plannedMs: 0,
      base: 0,
      badRows: badRowsFor(spec),
      failAt: null,
      updateShare: 0,
      targetBefore: 0,
      markIsTime,
    };
    return t;
  });
  if (Object.keys(errors).length) throw invalid(errors);
  const m: SimMigration = {
    id: nextId(),
    name: r.name.trim(),
    description: r.description ?? null,
    status: 'DRAFT',
    sourceConnectionId: src.id,
    targetConnectionId: tgt.id,
    sourceType: src.type,
    targetType: tgt.type,
    sourceConnectionName: src.name,
    targetConnectionName: tgt.name,
    sourceSchema: sKey,
    targetSchema: tKey,
    options: o,
    run: 0,
    attempt: 0,
    createdBy: user.username,
    createdAt: iso(),
    startedBy: null,
    startedAt: null,
    endedAt: null,
    runStartedAt: 0,
    stopRequestedAt: null,
    errorMessage: null,
    warnings: 0,
    tables,
    logs: [],
    emitted: [],
  };
  for (const t of m.tables) t.rowsTotal = rowsFor(m, t);
  log(
    m,
    'INFO',
    `Created by ${user.username}: ${tables.length} table(s), ${fmt(tables.reduce((n, t) => n + t.rowsTotal, 0))} rows`,
  );
  if (startNow) beginRun(m, user, true);
  return m;
}

// ── Preview ───────────────────────────────────────────────────
async function preview(r: PreviewRequest) {
  const src = conn(r.sourceConnectionId);
  reachable(src);
  const key = schemaOf(src, r.sourceSchema).key;
  const found = mustTable(src, key, r.table.sourceTable);
  const d = detailOf(src, key, found);
  const target = r.targetType;
  const spec = r.table;
  const byName = new Map((spec.columns ?? []).map((c) => [c.source.toLowerCase(), c]));
  const errors: Record<string, string> = {};
  for (const c of spec.columns ?? [])
    if (!d.columns.some((x) => x.name.toLowerCase() === c.source.toLowerCase()))
      errors['table.columns'] = `Unknown column ${c.source}`;
  if (spec.whereClause && /;|--|\/\*/.test(spec.whereClause))
    errors['table.whereClause'] = 'A filter cannot contain ; or comments';
  if (Object.keys(errors).length) throw invalid(errors);
  const nameCase = 'TARGET_DEFAULT' as const;
  const columns = d.columns
    .filter((c) => byName.get(c.name.toLowerCase())?.include !== false)
    .map((c) => {
      const s = byName.get(c.name.toLowerCase());
      const out = [...(s?.transforms ?? [])]
        .reverse()
        .map((x) => CATALOGUE.find((k) => k.type === x.type)?.outputType)
        .find(Boolean);
      const def = found.def?.columns.find((x) => nativeName(x.name, src.type) === c.name);
      const tt = s?.targetDataType
        ? target
          ? portableToTarget(s.targetDataType, target)
          : s.targetDataType
        : out
          ? target
            ? portableToTarget(out, target)
            : out
          : target && def
            ? targetType(def, src.type, target)
            : c.displayType;
      return {
        target: s?.target || (target ? applyCase(c.name, target, nameCase) : c.name),
        source: c.name,
        computed: false,
        transforms: (s?.transforms ?? []).map((t) => t.type),
        targetType: tt,
        spec: s,
      };
    });
  const computedCols = (spec.computedColumns ?? []).map((c) => ({
    target: c.target,
    source: null,
    computed: true,
    transforms: [] as string[],
    targetType: target ? portableToTarget(c.dataType, target) : c.dataType,
    spec: c,
  }));
  const limit = Math.min(100, Math.max(1, r.limit ?? 20));
  const raw = previewRows(src, found, limit);
  const rows = [];
  for (let i = 0; i < raw.length; i++) {
    const before: Record<string, CellValue> = {};
    d.columns.forEach((c, j) => (before[c.name] = raw[i][j]));
    try {
      const after: Record<string, CellValue> = {};
      for (const col of columns) {
        let v = before[col.source];
        for (const t of col.spec?.transforms ?? []) v = await applyTransform(t, v, col.source);
        after[col.target] = v;
      }
      for (const c of computedCols) {
        const k = c.spec.kind;
        after[c.target] =
          k === 'NOW'
            ? iso().replace('T', ' ').slice(0, 23)
            : k === 'UUID'
              ? uuidFrom(i + Math.floor(Math.random() * 1e6))
              : k === 'CONSTANT'
                ? (c.spec.value ?? null)
                : (c.spec.value ?? '').replace(/\{([^}]+)\}/g, (_, name: string) => {
                    const key2 = Object.keys(before).find((x) => x.toLowerCase() === name.toLowerCase());
                    return key2 ? String(before[key2] ?? '') : '';
                  });
      }
      rows.push({ before, after, error: null });
    } catch (e) {
      if (!(e instanceof TransformError)) throw e;
      rows.push({ before, after: null, error: e.message });
    }
  }
  return {
    sourceTable: found.name,
    targetTable: spec.targetTable || (target ? applyCase(found.name, target, nameCase) : found.name),
    columns: [...columns, ...computedCols].map(({ spec: _s, ...c }) => c),
    rows,
  };
}

// ── Seeded migrations (first visit only) ──────────────────────
function seedMigrations(): void {
  if (S.seeded) return;
  quiet = true;
  try {
    seedSampleMigrations();
  } finally {
    quiet = false;
  }
}
function seedSampleMigrations(): void {
  S.seeded = true;
  const list: SimMigration[] = [];
  const admin = S.users[0];
  const maya = S.users[1];
  const omar = S.users[2];
  const make = (
    r: Partial<MigrationRequest> &
      Pick<
        MigrationRequest,
        'name' | 'sourceConnectionId' | 'sourceSchema' | 'targetConnectionId' | 'targetSchema' | 'tables'
      >,
    by: MockUser,
  ) => {
    const m = createMigration({ description: null, options: defaults(), startNow: false, ...r }, by, false);
    list.push(m);
    return m;
  };
  /** Rows of a copied table changed on the target by hand (the target's row count follows). */
  const drift = (m: SimMigration, table: string, d: MockDrift) => {
    const t = m.tables.find((x) => x.sourceTable === table)!;
    t.drift = d;
    const made = findTable(conn(m.targetConnectionId), m.targetSchema, t.targetTable)?.made;
    if (made) made.rows += d.added.length - d.deleted.length;
  };
  const sample = (table: string, row: number, column: string) =>
    TABLES[table].columns.find((c) => c.name === column)!.gen(row);
  const raised = (row: number) => (Number(sample('EMPLOYEES', row, 'SALARY')) + 2500).toFixed(2);
  /** Moves a run that just began back in time, logs included. */
  const backdate = (m: SimMigration, agoMs: number) => {
    m.runStartedAt = now() - agoMs;
    m.startedAt = iso(m.runStartedAt);
    for (const l of m.logs) l.timestamp = m.startedAt;
  };
  const finishAll = (m: SimMigration, by: MockUser, agoMs: number, status: 'COMPLETED' | 'COMPLETED_WITH_WARNINGS') => {
    beginRun(m, by, true);
    backdate(m, agoMs);
    for (const t of m.tables) t.failAt = null;
    tick(m);
    if (m.status !== status) m.status = status;
  };

  const hr = make(
    {
      name: 'HR nightly to analytics',
      description: 'Copies the HR schema for the people dashboards',
      sourceConnectionId: 'c-ora-hr',
      sourceSchema: 'HR',
      targetConnectionId: 'c-pg-analytics',
      targetSchema: 'hr_copy',
      tables: ['EMPLOYEES', 'DEPARTMENTS', 'LOCATIONS', 'JOBS'].map((t) => ({ sourceTable: t })),
      options: { ...defaults(), loadMode: 'TRUNCATE_INSERT' },
    },
    maya,
  );
  finishAll(hr, maya, 2 * 86400000, 'COMPLETED');
  // Someone fixed a few rows of the copy by hand since: the compare a day later found them.
  drift(hr, 'EMPLOYEES', {
    changed: [
      { row: 1041, column: 'SALARY', target: raised(1041) },
      { row: 2209, column: 'STATUS', target: sample('EMPLOYEES', 2209, 'STATUS') === 'L' ? 'A' : 'L' },
      { row: 2209, column: 'PHONE', target: '+49 30 5550100' },
      { row: 7730, column: 'SALARY', target: raised(7730) },
    ],
    deleted: [7],
    added: [10735, 10736],
  });
  drift(hr, 'DEPARTMENTS', { changed: [{ row: 4, column: 'BUDGET', target: '0.00' }], deleted: [], added: [] });
  playCompare(hr, startCompare(hr, maya.username, false, now() - 20 * 3600000));

  const masking = make(
    {
      name: 'Customer masking test',
      description: 'Anonymised customers for the QA team',
      sourceConnectionId: 'c-mss-sales',
      sourceSchema: 'sales',
      targetConnectionId: 'c-pg-local',
      targetSchema: 'public',
      tables: [
        {
          sourceTable: 'Customers',
          targetTable: 'customers_masked',
          columns: [
            { source: 'Email', transforms: [{ type: 'MASK', keepFirst: 2, keepLast: 8, maskChar: '*' }] },
            { source: 'Name', target: 'display_name', transforms: [{ type: 'CAPITALIZE' }] },
            {
              source: 'SignupDate',
              target: 'signed_up_on',
              targetDataType: 'DATE',
              transforms: [{ type: 'PARSE_DATE', pattern: 'dd/MM/yyyy', outputType: 'DATE' }],
            },
            {
              source: 'Segment',
              transforms: [{ type: 'MAP_VALUES', mapping: { B: 'Business', C: 'Consumer', E: 'Enterprise' } }],
            },
          ],
          computedColumns: [{ target: 'migrated_at', dataType: 'TIMESTAMP', kind: 'NOW', value: null }],
        },
        { sourceTable: 'Products', rowLimit: 500 },
      ],
      options: { ...defaults(), maxErrorRows: 50, parallelism: 2 },
    },
    maya,
  );
  finishAll(masking, maya, 26 * 3600000, 'COMPLETED_WITH_WARNINGS');

  const fin = make(
    {
      name: 'Finance ledger to SQL Server',
      sourceConnectionId: 'c-db2-fin',
      sourceSchema: 'FIN',
      targetConnectionId: 'c-mss-sales',
      targetSchema: 'staging',
      tables: ['ACCOUNTS', 'CURRENCIES', 'LEDGER_ENTRIES'].map((t) => ({ sourceTable: t })),
      options: { ...defaults(), parallelism: 2, chunkSize: 5000 },
    },
    admin,
  );
  beginRun(fin, admin, true);
  backdate(fin, 5 * 3600000);
  const ledger = fin.tables[2];
  ledger.failAt = 0.41;
  tick(fin);
  ledger.failAt = null;

  const archive = make(
    {
      name: 'HR archive copy',
      sourceConnectionId: 'c-ora-hr',
      sourceSchema: 'SALES_ARCHIVE',
      targetConnectionId: 'c-pg-analytics',
      targetSchema: 'staging',
      tables: [{ sourceTable: 'CUSTOMERS' }, { sourceTable: 'ORDERS', whereClause: "STATUS <> 'CANCELLED'" }],
      options: { ...defaults(), parallelism: 1 },
    },
    omar,
  );
  beginRun(archive, omar, true);
  backdate(archive, 9 * 3600000);
  archive.stopRequestedAt = archive.runStartedAt + archive.tables[1].startOffset + archive.tables[1].plannedMs * 0.37;
  log(archive, 'WARN', 'Stop requested by omar', null, archive.stopRequestedAt);
  tick(archive);

  const ledgerSync = make(
    {
      name: 'Ledger sync (incremental)',
      description: 'Keeps the ledger copy current: each run reads only entries booked or changed since the last one',
      sourceConnectionId: 'c-db2-fin',
      sourceSchema: 'FIN',
      targetConnectionId: 'c-pg-analytics',
      targetSchema: 'staging',
      tables: [
        { sourceTable: 'LEDGER_ENTRIES', incrementalColumn: 'BOOKED_AT' },
        { sourceTable: 'ACCOUNTS', incrementalColumn: 'ID' },
      ],
      options: { ...defaults(), loadMode: 'UPSERT', parallelism: 2, compareAfterRun: true },
    },
    admin,
  );
  for (const ago of [30 * 3600000, 6 * 3600000, 40 * 60000]) {
    finishAll(ledgerSync, admin, ago, 'COMPLETED');
    // the marks are times of the (backdated) runs, as the source would have them
    for (const t of ledgerSync.tables)
      if (t.markIsTime && t.lastMark) t.lastMark = t.windowTo = iso(ledgerSync.runStartedAt).slice(0, 23);
  }

  make(
    {
      name: 'Products to Db2 (draft)',
      description: 'Waiting for the Db2 team to approve the column types',
      sourceConnectionId: 'c-pg-analytics',
      sourceSchema: 'public',
      targetConnectionId: 'c-db2-fin',
      targetSchema: 'AUDIT',
      tables: [{ sourceTable: 'products' }],
      options: defaults(),
    },
    maya,
  );

  const live = make(
    {
      name: 'Sales orders to Postgres',
      description: 'Full copy of the order pipeline for analytics',
      sourceConnectionId: 'c-mss-sales',
      sourceSchema: 'dbo',
      targetConnectionId: 'c-pg-analytics',
      targetSchema: 'staging',
      tables: [
        {
          sourceTable: 'Customers',
          columns: [{ source: 'Email', transforms: [{ type: 'TRIM', side: 'BOTH' }, { type: 'LOWERCASE' }] }],
          computedColumns: [{ target: 'migrated_at', dataType: 'TIMESTAMP', kind: 'NOW', value: null }],
        },
        { sourceTable: 'Orders' },
        { sourceTable: 'OrderItems' },
        { sourceTable: 'Products' },
      ],
      options: { ...defaults(), parallelism: 2 },
    },
    maya,
  );
  live.pace = 0.1;
  beginRun(live, maya, true);
  backdate(live, 9000);

  // Seeded runs were simulated out of order: sort each log by time and number it again.
  for (const m of list) {
    m.logs.sort((a, b) => a.timestamp.localeCompare(b.timestamp));
    for (const l of m.logs) l.id = nextId();
  }
  S.migrations = list.sort((a, b) => b.id - a.id);
  saveState(S);
}
function defaults(): MigrationRequest['options'] {
  return {
    chunkSize: 1000,
    fetchSize: 2000,
    parallelism: 4,
    loadMode: 'TRUNCATE_INSERT',
    createMissingTables: true,
    nameCase: 'TARGET_DEFAULT',
    includeIndexes: true,
    applyForeignKeys: true,
    resetIdentity: true,
    validateRowCounts: true,
    maxErrorRows: 0,
  };
}

// ── Data compare ──────────────────────────────────────────────
const comparisonsList = () => (S.comparisons ??= []);
/** Compares kept per migration (the oldest go first), as migration-service keeps them. */
const COMPARES_KEPT = 20;
/** Rows listed per table: rows with differences, and keys missing on or extra on the target. */
const DIFFERENT_SAMPLES = 50;
const KEY_SAMPLES = 20;

const comparesOf = (m: SimMigration) => comparisonsList().filter((c) => c.migrationId === m.id);
const finishedCompare = (s: CompareStatus) => s !== 'PENDING' && s !== 'RUNNING';

/** A value as the compare shows it: decimals with the column's scale. */
function shown(col: ColDef | undefined, v: CellValue | undefined): string | null {
  if (v === null || v === undefined) return null;
  if (col?.kind === 'decimal' && typeof v === 'number' && col.s !== undefined) return v.toFixed(col.s);
  return String(v);
}

/** How a table compares now (the target as the runs and the hand-made changes left it); played out over time. */
function planCompareTable(m: SimMigration, t: SimTable): Omit<MockCompareTable, 'id' | 'startOffset'> {
  const empty = {
    sourceTable: t.sourceTable,
    targetTable: t.targetTable,
    sourceRows: 0,
    targetRows: 0,
    matching: 0,
    missing: 0,
    different: 0,
    extra: 0,
    skipped: 0,
    columns: {},
    samples: [],
    message: null,
  };
  const tgt = conn(m.targetConnectionId);
  const target = findTable(tgt, m.targetSchema, t.targetTable);
  const def = sourceDef(m, t.sourceTable);
  if (!target || !def)
    return {
      ...empty,
      method: null,
      failure: def
        ? `The target table ${m.targetSchema}.${t.targetTable} does not exist`
        : `The source table ${m.sourceSchema}.${t.sourceTable} does not exist`,
      plannedMs: 350,
    };
  const targetRows = rowsOf(target);
  let sourceRows = rowsFor(m, t);
  const specOf = (name: string) => (t.columns ?? []).find((c) => c.source.toLowerCase() === name.toLowerCase());
  const keyCols = def.columns.filter((c) => c.pk);
  if (!keyCols.length || keyCols.some((c) => specOf(c.name)?.include === false))
    return {
      ...empty,
      method: 'COUNT',
      failure: null,
      sourceRows,
      targetRows,
      missing: Math.max(0, sourceRows - targetRows),
      extra: Math.max(0, targetRows - sourceRows),
      message: keyCols.length
        ? 'The primary key is not copied in full: only the numbers of rows are compared'
        : 'No primary key: only the numbers of rows are compared',
      plannedMs: 500,
    };

  const drift = t.drift ?? { changed: [], deleted: [], added: [] };
  const skipped = t.badRows;
  let expected = Math.max(0, sourceRows - skipped);
  // Rows the copies wrote (the hand-made changes aside).
  const fromSource = targetRows - drift.added.length + drift.deleted.length;
  // Incremental and UPSERT copies also brought rows added to the source since: they are on both sides.
  if (m.options.loadMode === 'UPSERT' || t.incrementalColumn) {
    expected = Math.max(expected, fromSource);
    sourceRows = expected + skipped;
  }
  const copied = Math.min(expected, Math.max(0, fromSource));
  const deleted = drift.deleted.filter((r) => r < copied);
  const changedRows = [...new Set(drift.changed.map((c) => c.row))]
    .filter((r) => r < copied && !deleted.includes(r))
    .sort((a, b) => a - b);
  const missing = expected - copied + deleted.length;
  const different = changedRows.length;
  const extra = drift.added.length + Math.max(0, fromSource - expected);

  const targetName = (c: ColDef) =>
    target.made?.columns.find((x) => x.sourceCol === c.name)?.name ?? nativeName(c.name, tgt.type);
  const keyOf = (row: number) => keyCols.map((c) => `${targetName(c)}=${shown(c, c.gen(row))}`).join(', ');
  const columns: Record<string, number> = {};
  const samples: CompareSample[] = [];
  for (const row of changedRows) {
    const diffs = drift.changed
      .filter((c) => c.row === row)
      .map((c) => {
        const col = def.columns.find((x) => x.name === c.column);
        const column = col ? targetName(col) : c.column;
        columns[column] = (columns[column] ?? 0) + 1;
        return { column, source: shown(col, col?.gen(row)), target: c.target };
      });
    if (samples.length < DIFFERENT_SAMPLES) samples.push({ kind: 'DIFFERENT', key: keyOf(row), columns: diffs });
  }
  const notCopied = Array.from({ length: Math.min(KEY_SAMPLES, expected - copied) }, (_, k) => copied + k);
  for (const row of [...deleted, ...notCopied].sort((a, b) => a - b).slice(0, KEY_SAMPLES))
    samples.push({ kind: 'MISSING', key: keyOf(row), columns: [] });

  const notes: string[] = [];
  const keyTransformed = keyCols.some((c) => (specOf(c.name)?.transforms ?? []).length > 0);
  if (extra > 0 && (t.rowLimit || keyTransformed))
    notes.push(
      t.rowLimit
        ? 'Extra rows are counted, not listed, because the table has a row limit'
        : 'Extra rows are counted, not listed, because a key column is transformed',
    );
  else
    for (const key of drift.added.slice(0, KEY_SAMPLES))
      samples.push({
        kind: 'EXTRA',
        key: keyCols.map((c, k) => `${targetName(c)}=${k === 0 ? key : 1}`).join(', '),
        columns: [],
      });
  if (skipped > 0)
    notes.push(
      `${skipped} source ${skipped === 1 ? 'row is' : 'rows are'} rejected by the column settings; the copy skips them too`,
    );
  return {
    ...empty,
    method: 'KEYS',
    failure: null,
    sourceRows,
    targetRows,
    matching: expected - missing - different,
    missing,
    different,
    extra,
    skipped,
    columns,
    samples,
    message: notes.length ? notes.join('. ') : null,
    // about 90,000 rows a second, watchable in the demo
    plannedMs: Math.round(Math.min(12000, Math.max(700, (sourceRows / 90000) * 1000))),
  };
}

/** Starts a compare of the migration's tables; after a run (`afterRun`) it is part of that run. */
function startCompare(m: SimMigration, by: string | null, afterRun: boolean, at = now()): MockComparison {
  let offset = 300; // reading the tables' layout first
  const tables = m.tables.map((t) => {
    const p: MockCompareTable = { ...planCompareTable(m, t), id: nextId(), startOffset: offset };
    offset += p.plannedMs + 120;
    return p;
  });
  const c: MockComparison = {
    id: nextId(),
    migrationId: m.id,
    run: m.run,
    afterRun,
    startedBy: by,
    startedAt: at,
    stopAt: null,
    stoppedBy: null,
    tables,
    logged: [],
  };
  const older = comparesOf(m).sort((a, b) => a.id - b.id);
  const drop = new Set(older.slice(0, Math.max(0, older.length + 1 - COMPARES_KEPT)).map((x) => x.id));
  S.comparisons = [...comparisonsList().filter((x) => !drop.has(x.id)), c];
  return c;
}

interface ComparePlay {
  status: CompareStatus;
  endedAt: number | null;
  tables: ComparisonTable[];
}

/** The log line of a compared table, worded as migration-service words it. */
function compareLine(t: ComparisonTable, p: MockCompareTable): string {
  const note = t.message ? `. ${t.message}` : '';
  const rows = (n: number) => `${fmt(n)} ${n === 1 ? 'row' : 'rows'}`;
  if (t.status === 'FAILED') return `Data compare failed: ${t.message}`;
  if (t.status === 'STOPPED') return `Data compare stopped after ${rows(t.rowsRead)}`;
  if (t.method === 'COUNT')
    return t.status === 'EQUAL'
      ? `Data compare: ${rows(t.sourceRows)} on both sides${note}`
      : `Data compare: the source has ${rows(t.sourceRows)}, the target ${fmt(t.targetRows)}${note}`;
  if (t.status === 'EQUAL')
    return t.matching === 0
      ? `Data compare: no rows on either side${note}`
      : t.matching === 1
        ? `Data compare: the one row matches the source${note}`
        : `Data compare: all ${fmt(t.matching)} rows match the source${note}`;
  const cols = Object.keys(p.columns);
  const parts = [
    t.missing && `${fmt(t.missing)} missing on the target`,
    t.different && `${fmt(t.different)} different (${cols.slice(0, 5).join(', ')}${cols.length > 5 ? ', …' : ''})`,
    t.extra && `${fmt(t.extra)} extra on the target`,
  ].filter(Boolean);
  return `Data compare: ${rows(t.matching)} ${t.matching === 1 ? 'matches' : 'match'}, ${parts.join(', ')}${note}`;
}

/** Where a compare is at `at`; writes its log lines once they are due. */
function playCompare(m: SimMigration, c: MockComparison, at = now()): ComparePlay {
  const stop = c.stopAt !== null && c.stopAt <= at ? c.stopAt : null;
  const clock = stop ?? at;
  let stopped = false;
  let lastEnd = c.startedAt;
  const lines: { key: string; at: number; level: 'INFO' | 'WARN'; table: string | null; text: string }[] = [];
  const tables = c.tables.map((p): ComparisonTable => {
    const start = c.startedAt + p.startOffset;
    const end = start + p.plannedMs;
    const v: ComparisonTable = {
      id: p.id,
      sourceTable: p.sourceTable,
      targetTable: p.targetTable,
      method: null,
      status: 'PENDING',
      sourceRows: 0,
      targetRows: 0,
      rowsRead: 0,
      matching: 0,
      missing: 0,
      different: 0,
      extra: 0,
      skipped: 0,
      progress: 0,
      columns: {},
      samples: [],
      message: null,
      startedAt: null,
      endedAt: null,
      durationMs: null,
    };
    if (stopped || (stop !== null && start >= stop)) {
      stopped = true;
      return { ...v, status: 'STOPPED', message: 'Not compared: stopped', endedAt: iso(stop!) };
    }
    if (clock < start) return v;
    Object.assign(v, { startedAt: iso(start), sourceRows: p.sourceRows, targetRows: p.targetRows });
    const frac = Math.min(1, (clock - start) / p.plannedMs);
    if (frac < 1) {
      const read = p.failure ? 0 : Math.floor((p.sourceRows * frac) / 500) * 500;
      const share = p.sourceRows ? read / p.sourceRows : 0;
      Object.assign(v, {
        method: p.failure ? null : p.method,
        status: 'RUNNING',
        rowsRead: read,
        matching: Math.floor(p.matching * share),
        missing: Math.floor(p.missing * share),
        different: Math.floor(p.different * share),
        skipped: Math.floor(p.skipped * share),
        progress: Math.round(share * 1000) / 10,
      });
      if (stop === null) return v;
      stopped = true;
      Object.assign(v, {
        status: 'STOPPED',
        progress: 100,
        message: `Stopped after ${fmt(read)} ${read === 1 ? 'row' : 'rows'}`,
        endedAt: iso(stop),
        durationMs: stop - start,
      });
      lines.push({ key: `t${p.id}`, at: stop, level: 'WARN', table: p.sourceTable, text: compareLine(v, p) });
      return v;
    }
    lastEnd = end;
    Object.assign(v, { endedAt: iso(end), durationMs: p.plannedMs, progress: 100 });
    if (p.failure) Object.assign(v, { status: 'FAILED', message: p.failure });
    else
      Object.assign(v, {
        method: p.method,
        status: p.missing || p.different || p.extra ? 'DIFFERENT' : 'EQUAL',
        rowsRead: p.sourceRows,
        matching: p.matching,
        missing: p.missing,
        different: p.different,
        extra: p.extra,
        skipped: p.skipped,
        columns: { ...p.columns },
        samples: p.samples.map((s) => ({ ...s, columns: s.columns.map((d) => ({ ...d })) })),
        message: p.message,
      });
    lines.push({
      key: `t${p.id}`,
      at: end,
      level: v.status === 'EQUAL' ? 'INFO' : 'WARN',
      table: p.sourceTable,
      text: compareLine(v, p),
    });
    return v;
  });
  const done = tables.every((t) => finishedCompare(t.status));
  const count = (s: CompareStatus) => tables.filter((t) => t.status === s).length;
  const status: CompareStatus = !done
    ? 'RUNNING'
    : stopped
      ? 'STOPPED'
      : count('FAILED')
        ? 'FAILED'
        : count('DIFFERENT')
          ? 'DIFFERENT'
          : 'EQUAL';
  const endedAt = !done ? null : stopped ? stop! : lastEnd + 100;

  const n = c.tables.length;
  const who = c.afterRun ? ' after the run' : c.startedBy ? ` by ${c.startedBy}` : '';
  lines.unshift({
    key: 'start',
    at: c.startedAt,
    level: 'INFO',
    table: null,
    text: `Data compare started${who}: ${n} ${n === 1 ? 'table' : 'tables'}, source rows (after the column settings) against the target rows with the same key`,
  });
  if (endedAt !== null) {
    const took = ` ${((endedAt - c.startedAt) / 1000).toFixed(1)} s`;
    const sum = (f: (t: ComparisonTable) => number) => tables.reduce((k, t) => k + f(t), 0);
    const counts =
      `${count('EQUAL')} of ${n} ${n === 1 ? 'table' : 'tables'} equal` +
      (count('DIFFERENT') ? `, ${count('DIFFERENT')} different` : '') +
      (count('FAILED') ? `, ${count('FAILED')} not compared (failed)` : '');
    lines.push({
      key: 'end',
      at: endedAt,
      level: status === 'EQUAL' ? 'INFO' : 'WARN',
      table: null,
      text:
        status === 'EQUAL'
          ? `Data compare finished in${took}: ${counts}`
          : status === 'DIFFERENT'
            ? `Data compare finished in${took}: ${counts} (${fmt(sum((t) => t.missing))} ${sum((t) => t.missing) === 1 ? 'row' : 'rows'} missing, ${fmt(sum((t) => t.different))} different, ${fmt(sum((t) => t.extra))} extra)`
            : status === 'STOPPED'
              ? `Data compare stopped${c.stoppedBy ? ` by ${c.stoppedBy}` : ''} after${took}`
              : `Data compare failed in${took}: ${counts}`,
    });
  }
  for (const l of lines)
    if (l.at <= at && !c.logged.includes(l.key)) {
      c.logged.push(l.key);
      log(m, l.level, l.text, l.table, l.at);
    }
  return { status, endedAt, tables };
}

/** Moves the migration's unfinished compares to now (their log lines included). */
function playCompares(m: SimMigration): void {
  for (const c of comparesOf(m)) if (!c.logged.includes('end')) playCompare(m, c);
}

function compareRunning(m: SimMigration): MockComparison | null {
  return comparesOf(m).find((c) => !finishedCompare(playCompare(m, c).status)) ?? null;
}

function comparisonSummary(m: SimMigration, c: MockComparison, p = playCompare(m, c)): ComparisonSummary {
  const sum = (f: (t: ComparisonTable) => number) => p.tables.reduce((k, t) => k + f(t), 0);
  const count = (s: CompareStatus) => p.tables.filter((t) => t.status === s).length;
  const running = !finishedCompare(p.status);
  return {
    id: c.id,
    migrationId: m.id,
    run: c.run,
    afterRun: c.afterRun,
    status: p.status,
    startedBy: c.startedBy,
    startedAt: iso(c.startedAt),
    endedAt: p.endedAt === null ? null : iso(p.endedAt),
    durationMs: (p.endedAt ?? now()) - c.startedAt,
    tableCount: c.tables.length,
    tablesDone: p.tables.filter((t) => finishedCompare(t.status)).length,
    tablesEqual: count('EQUAL'),
    tablesDifferent: count('DIFFERENT'),
    tablesFailed: count('FAILED'),
    rowsCompared: sum((t) => t.rowsRead),
    rowsMatching: sum((t) => t.matching),
    rowsMissing: sum((t) => t.missing),
    rowsDifferent: sum((t) => t.different),
    rowsExtra: sum((t) => t.extra),
    rowsSkipped: sum((t) => t.skipped),
    progress: running ? Math.round((sum((t) => t.progress) / Math.max(1, p.tables.length)) * 10) / 10 : 100,
    message: p.status === 'STOPPED' && c.stoppedBy ? `Stopped by ${c.stoppedBy}` : null,
  };
}

function comparisonDetail(m: SimMigration, c: MockComparison, user: MockUser): ComparisonDetail {
  const p = playCompare(m, c);
  const hidden = !permissionsOf(user).includes('CONNECTION_USE');
  return {
    comparison: comparisonSummary(m, c, p),
    tables: hidden
      ? p.tables.map((t) => ({
          ...t,
          samples: t.samples.map((s) => ({
            ...s,
            key: null,
            columns: s.columns.map((d) => ({ column: d.column, source: null, target: null })),
          })),
        }))
      : p.tables,
    valuesHidden: hidden,
  };
}

function latestComparison(m: SimMigration): ComparisonSummary | null {
  const c = comparesOf(m).sort((a, b) => b.id - a.id)[0];
  return c ? comparisonSummary(m, c) : null;
}

function compareOf(m: SimMigration, id: string): MockComparison {
  const c = comparesOf(m).find((x) => x.id === Number(id));
  if (!c) throw new Problem(404, `Data compare ${id} was not found`);
  return c;
}

/** The compare that is part of the migration's current run (made when its tables are copied). */
function afterRunCompare(m: SimMigration, at: number): MockComparison {
  return (
    comparesOf(m).find((c) => c.afterRun && c.run === m.run && c.startedAt >= m.runStartedAt) ??
    startCompare(m, m.startedBy, true, at)
  );
}

function checkNoCompare(m: SimMigration, doing: string): void {
  if (compareRunning(m)) throw new Problem(409, `A data compare of this migration is running; ${doing}`);
}

// ── Notifications, watching and webhooks ──────────────────────
const DAY_MS = 86_400_000;
const notificationsList = () => (S.notifications ??= []);
const watchesList = () => (S.watches ??= []);
const webhooksList = () => (S.webhooks ??= []);
const deliveriesList = () => (S.deliveries ??= []);
/** Who is asking in the request being answered (the detail page shows whether they watch). */
let me: string | null = null;
/** The session of the request being answered. */
let mySession: string | null = null;
/** Seeding replays old runs: they are not news. */
let quiet = false;

const EVENTS: Record<EventType, Omit<EventTypeInfo, 'type'>> = {
  RUN_COMPLETED: {
    code: 'run.completed',
    level: 'SUCCESS',
    label: 'Run completed',
    description: 'A run finished without warnings.',
  },
  RUN_COMPLETED_WITH_WARNINGS: {
    code: 'run.completed_with_warnings',
    level: 'WARNING',
    label: 'Run completed with warnings',
    description: 'A run finished, but skipped rows or found counts that do not match.',
  },
  RUN_FAILED: {
    code: 'run.failed',
    level: 'ERROR',
    label: 'Run failed',
    description: 'A run stopped because of an error.',
  },
  RUN_STOPPED: { code: 'run.stopped', level: 'WARNING', label: 'Run stopped', description: 'Someone stopped a run.' },
  SCHEDULE_SKIPPED: {
    code: 'schedule.skipped',
    level: 'WARNING',
    label: 'Scheduled run skipped',
    description: 'A scheduled time came while the migration was still running.',
  },
  SCHEDULE_NOT_STARTED: {
    code: 'schedule.not_started',
    level: 'ERROR',
    label: 'Scheduled run did not start',
    description: 'A scheduled time came, but the run could not start.',
  },
  SCHEDULE_PAUSED: {
    code: 'schedule.paused',
    level: 'ERROR',
    label: 'Schedule switched off',
    description: 'DataMine switched a schedule off: its owner can no longer run it, or it kept failing to start.',
  },
  WEBHOOK_TEST: {
    code: 'webhook.test',
    level: 'INFO',
    label: 'Test message',
    description: "Sent by a webhook's test button.",
  },
  WEBHOOK_PAUSED: {
    code: 'webhook.paused',
    level: 'ERROR',
    label: 'Webhook switched off',
    description: 'DataMine switched a webhook off because its deliveries kept failing.',
  },
};
const SUBSCRIBABLE: EventType[] = (Object.keys(EVENTS) as EventType[]).filter(
  (t) => t !== 'WEBHOOK_TEST' && t !== 'WEBHOOK_PAUSED',
);
const RETRIES_MS = [15_000, 60_000, 300_000, 1_800_000, 7_200_000];
const FAILURES_BEFORE_PAUSE = 10;

interface NotifyEvent {
  type: EventType;
  title: string;
  message: string | null;
  m: SimMigration | null;
  run: number | null;
  facts?: { run?: Record<string, unknown>; schedule?: Record<string, unknown> };
  at: number;
}

function tookText(ms: number): string {
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)} s`;
  const s = Math.floor(ms / 1000);
  if (s < 3600) return `${Math.floor(s / 60)} min ${String(s % 60).padStart(2, '0')} s`;
  return `${Math.floor(s / 3600)} h ${String(Math.floor((s % 3600) / 60)).padStart(2, '0')} min`;
}

/** DataMine's JSON for an event (what a JSON webhook receives). */
function eventJson(e: NotifyEvent, id: string): string {
  const info = EVENTS[e.type];
  const base = location.origin;
  return JSON.stringify({
    id,
    type: info.code,
    occurredAt: iso(e.at),
    level: info.level,
    title: e.title,
    message: e.message,
    link: base + (e.m ? `/migrations/${e.m.id}` : '/admin/integrations'),
    migration: e.m
      ? {
          id: e.m.id,
          name: e.m.name,
          source: `${e.m.sourceConnectionName} · ${e.m.sourceSchema}`,
          target: `${e.m.targetConnectionName} · ${e.m.targetSchema}`,
        }
      : null,
    run: e.facts?.run ?? null,
    schedule: e.facts?.schedule ?? null,
  });
}

function newDelivery(w: MockWebhook, e: NotifyEvent, eventId: string): WebhookDelivery {
  const info = EVENTS[e.type];
  return {
    id: nextId(),
    webhookId: w.id,
    eventId,
    eventType: e.type,
    eventCode: info.code,
    title: e.title,
    status: 'PENDING',
    attempts: 0,
    createdAt: iso(e.at),
    nextAttemptAt: iso(e.at + 1200),
    lastAttemptAt: null,
    deliveredAt: null,
    responseStatus: null,
    error: null,
    durationMs: null,
    payload: eventJson(e, eventId),
  };
}

function message(recipient: string, e: NotifyEvent, readAt: string | null = null): MockNotification {
  return {
    id: nextId(),
    recipient,
    type: e.type,
    level: EVENTS[e.type].level,
    title: e.title,
    message: e.message,
    migrationId: e.m?.id ?? null,
    run: e.run,
    createdAt: iso(e.at),
    readAt,
  };
}

/** Messages for the people concerned and a delivery for every webhook that wants the event. */
function publish(e: NotifyEvent, recipients: Iterable<string>): void {
  if (quiet) return;
  for (const r of new Set(recipients)) notificationsList().unshift(message(r, e));
  if (notificationsList().length > 400) notificationsList().length = 400;
  const eventId = uuidFrom(nextId());
  for (const w of webhooksList()) {
    if (w.enabled && w.events.includes(e.type)) deliveriesList().unshift(newDelivery(w, e, eventId));
  }
  if (deliveriesList().length > 400) deliveriesList().length = 400;
}

/** The event for the end of a migration's current run, and who hears about it. */
function runEvent(m: SimMigration): { event: NotifyEvent; to: Set<string> } {
  const type: EventType =
    m.status === 'COMPLETED'
      ? 'RUN_COMPLETED'
      : m.status === 'COMPLETED_WITH_WARNINGS'
        ? 'RUN_COMPLETED_WITH_WARNINGS'
        : m.status === 'FAILED'
          ? 'RUN_FAILED'
          : 'RUN_STOPPED';
  const t = totals(m);
  const rows = `${fmt(t.rowsWritten)} rows`;
  const took = t.durationMs ? ` in ${tookText(t.durationMs)}` : '';
  const title = {
    RUN_COMPLETED: `${m.name} completed`,
    RUN_COMPLETED_WITH_WARNINGS: `${m.name} completed with warnings`,
    RUN_FAILED: `${m.name} failed`,
    RUN_STOPPED: `${m.name} was stopped`,
  }[type as 'RUN_COMPLETED'];
  const text =
    type === 'RUN_COMPLETED'
      ? `Run ${m.run} wrote ${rows}${took}.`
      : type === 'RUN_COMPLETED_WITH_WARNINGS'
        ? `Run ${m.run} wrote ${rows}${took}${t.rowsSkipped ? `; ${fmt(t.rowsSkipped)} rows skipped` : ''}. The log has the details.`
        : type === 'RUN_FAILED'
          ? `Run ${m.run}: ${m.errorMessage ?? 'it did not finish'}`
          : `Run ${m.run} was stopped${m.stoppedBy ? ` by ${m.stoppedBy}` : ''} after ${t.tablesCompleted} of ${m.tables.length} tables; ${rows} are on the target.`;
  const to = new Set<string>();
  if (m.startedBy) to.add(m.startedBy);
  for (const w of watchesList()) if (w.migrationId === m.id) to.add(w.username);
  if (type === 'RUN_STOPPED' && m.stoppedBy) to.delete(m.stoppedBy);
  const record = runsList().find((x) => x.migrationId === m.id && x.run === m.run);
  const event: NotifyEvent = {
    type,
    title,
    message: text,
    m,
    run: m.run,
    at: m.endedAt ? Date.parse(m.endedAt) : now(),
    facts: {
      run: {
        number: m.run,
        trigger: record?.trigger ?? 'MANUAL',
        startedBy: m.startedBy,
        status: m.status,
        startedAt: m.startedAt,
        endedAt: m.endedAt,
        durationMs: t.durationMs,
        rowsRead: t.rowsRead,
        rowsWritten: t.rowsWritten,
        rowsInserted: t.rowsWritten - t.rowsUpdated,
        rowsUpdated: t.rowsUpdated,
        rowsSkipped: t.rowsSkipped,
        tables: m.tables.length,
        tablesCompleted: t.tablesCompleted,
        warnings: m.warnings,
      },
    },
  };
  return { event, to };
}

function runEnded(m: SimMigration): void {
  if (quiet) return;
  const { event, to } = runEvent(m);
  publish({ ...event, at: now() }, to);
}

function scheduleEvent(type: EventType, s: MockSchedule, m: SimMigration, text: string): void {
  const title = {
    SCHEDULE_SKIPPED: `${m.name}: scheduled run skipped`,
    SCHEDULE_NOT_STARTED: `${m.name}: scheduled run did not start`,
    SCHEDULE_PAUSED: `${m.name}: schedule switched off`,
  }[type as 'SCHEDULE_SKIPPED'];
  const to = new Set<string>([s.owner]);
  for (const w of watchesList()) if (w.migrationId === m.id) to.add(w.username);
  const rule = ruleOf(s);
  publish(
    {
      type,
      title,
      message: text,
      m,
      run: null,
      at: now(),
      facts: {
        schedule: {
          description: rule ? rule.description : `${s.cron}, ${s.timeZone} time`,
          owner: s.owner,
          dueAt: s.nextRunAt ? iso(s.nextRunAt) : null,
        },
      },
    },
    to,
  );
}

/** The demo's receivers: an address with "down" in it answers 503, every other one 200. */
function receive(w: MockWebhook): { ok: boolean; status: number; error: string | null; ms: number } {
  const ms = 60 + Math.floor(Math.random() * 340);
  return /down/i.test(w.url)
    ? { ok: false, status: 503, error: 'HTTP 503: Service Unavailable', ms }
    : { ok: true, status: 200, error: null, ms };
}

/** One attempt's result; a finished delivery (not a test) updates the webhook and may switch it off. */
function recordAttempt(d: WebhookDelivery, w: MockWebhook, r: ReturnType<typeof receive>, mayRetry: boolean): void {
  const t = now();
  d.attempts += 1;
  d.lastAttemptAt = iso(t);
  d.durationMs = r.ms;
  d.responseStatus = r.status;
  d.error = r.error;
  if (r.ok) {
    Object.assign(d, { status: 'DELIVERED', deliveredAt: iso(t), nextAttemptAt: null });
  } else if (mayRetry && d.attempts <= RETRIES_MS.length) {
    Object.assign(d, { status: 'RETRYING', nextAttemptAt: iso(t + RETRIES_MS[d.attempts - 1]) });
  } else {
    Object.assign(d, { status: 'FAILED', nextAttemptAt: null });
  }
  if (!mayRetry || d.eventType === 'WEBHOOK_TEST' || d.status === 'RETRYING') return;
  w.lastDeliveryAt = iso(t);
  w.lastDeliveryStatus = d.status;
  if (d.status === 'DELIVERED') {
    w.failuresInRow = 0;
    return;
  }
  w.failuresInRow += 1;
  if (w.enabled && w.failuresInRow >= FAILURES_BEFORE_PAUSE) {
    w.enabled = false;
    w.pausedReason = `${w.failuresInRow} deliveries in a row failed, so DataMine switched this webhook off. The last: ${d.error}`;
    audit('datamine', 'migration-service', 'WEBHOOK_PAUSE', w.name, 'FAILURE', w.pausedReason);
    notificationsList().unshift(
      message(w.updatedBy, {
        type: 'WEBHOOK_PAUSED',
        title: `Webhook ${w.name} switched off`,
        message: w.pausedReason,
        m: null,
        run: null,
        at: t,
      }),
    );
  }
}

/** What migration-service's webhook sender does every 3 s, done here at each request of the demo. */
function sendDueDeliveries(): void {
  const t = now();
  for (const d of deliveriesList()) {
    if ((d.status !== 'PENDING' && d.status !== 'RETRYING') || !d.nextAttemptAt) continue;
    if (Date.parse(d.nextAttemptAt) > t) continue;
    const w = webhooksList().find((x) => x.id === d.webhookId);
    if (!w || !w.enabled) {
      Object.assign(d, {
        status: 'FAILED',
        error: w ? 'The webhook is switched off' : 'The webhook was removed',
        lastAttemptAt: iso(t),
        nextAttemptAt: null,
      });
      continue;
    }
    recordAttempt(d, w, receive(w), true);
  }
}

function webhookView(w: MockWebhook): Webhook {
  const { url: _url, secret: _secret, ...view } = w;
  return {
    ...view,
    openDeliveries: deliveriesList().filter(
      (d) => d.webhookId === w.id && (d.status === 'PENDING' || d.status === 'RETRYING'),
    ).length,
  };
}

function hookOf(id: string): MockWebhook {
  const w = webhooksList().find((x) => x.id === Number(id));
  if (!w) throw new Problem(404, `Webhook ${id} not found`);
  return w;
}

function urlHint(url: string): string {
  const u = new URL(url);
  const start = `${u.protocol}//${u.host}`;
  const rest = url.slice(start.length);
  if (rest.length <= 1) return start + rest;
  return `${start}/…${rest.length > 8 ? rest.slice(-4) : ''}`;
}

/** The checks of migration-service's UrlGuard that a browser can make. */
function checkUrl(raw: string): string | null {
  const text = raw.trim();
  if (!/^https?:\/\//i.test(text)) return 'Use an address that starts with https:// (or http://)';
  let u: URL;
  try {
    u = new URL(text);
  } catch {
    return 'This is not a valid address';
  }
  if (u.username || u.password) return 'Leave the user name and password out of the address';
  const host = u.hostname.replace(/^\[|\]$/g, '').toLowerCase();
  const blocked =
    host === 'localhost' ||
    host.endsWith('.localhost') ||
    /^(0|10|127)\./.test(host) ||
    /^169\.254\./.test(host) ||
    /^192\.168\./.test(host) ||
    /^172\.(1[6-9]|2\d|3[01])\./.test(host) ||
    /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(host) ||
    host === '::1' ||
    /^f[cd]/.test(host) ||
    /^fe80:/.test(host);
  return blocked
    ? `The address ${host} is on a private or local network, which webhooks may not reach. An administrator can allow it with DATAMINE_WEBHOOK_ALLOWED_HOSTS`
    : null;
}

function webhookRequest(body: Record<string, unknown>, editing: MockWebhook | null) {
  const errors: Record<string, string> = {};
  const name = String(body['name'] ?? '').trim();
  const kind = body['kind'] as WebhookKind | undefined;
  const url = String(body['url'] ?? '').trim();
  const events = ((body['events'] as EventType[] | undefined) ?? []).filter(Boolean);
  if (!name) errors['name'] = 'Enter a name';
  else if (name.length > 100) errors['name'] = 'Use at most 100 characters';
  else if (webhooksList().some((w) => w.name.toLowerCase() === name.toLowerCase() && w.id !== editing?.id))
    errors['name'] = 'Another webhook has this name';
  if (!kind || !['SLACK', 'TEAMS', 'JSON'].includes(kind)) errors['kind'] = 'Choose Slack, Microsoft Teams or JSON';
  if (!url && !editing) errors['url'] = 'Enter the address to send to';
  else if (url) {
    const problem = checkUrl(url);
    if (problem) errors['url'] = problem;
  }
  const wrong = events.find((t) => !SUBSCRIBABLE.includes(t));
  if (wrong) errors['events'] = `${wrong} cannot be chosen`;
  else if (!events.length) errors['events'] = 'Choose at least one event';
  if (Object.keys(errors).length) throw invalid(errors);
  return { name, kind: kind!, url, events: [...new Set(events)], enabled: body['enabled'] !== false };
}

function newSecret(): string {
  const bytes = new Uint8Array(32);
  crypto.getRandomValues(bytes);
  return (
    'whsec_' +
    btoa(String.fromCharCode(...bytes))
      .replace(/\+/g, '-')
      .replace(/\//g, '_')
      .replace(/=+$/, '')
  );
}

/** A few webhooks, deliveries and messages, as if DataMine had been running for a while. */
function seedNotify(): void {
  if (S.webhooks) return;
  quiet = true;
  try {
    for (const m of S.migrations) tick(m); // settle the seeded runs first: their ends are not news
  } finally {
    quiet = false;
  }
  S.webhooks = [];
  const t = now();
  const find = (name: string) => S.migrations.find((m) => m.name === name);
  const hr = find('HR nightly to analytics');
  const fin = find('Finance ledger to SQL Server');
  const masking = find('Customer masking test');
  const ledger = find('Ledger sync (incremental)');
  const live = find('Sales orders to Postgres');
  for (const [m, who, agoMs] of [
    [hr, 'admin', 6 * DAY_MS],
    [live, 'admin', 40 * 60_000],
    [fin, 'maya', 3 * DAY_MS],
  ] as [SimMigration | undefined, string, number][]) {
    if (m) watchesList().push({ migrationId: m.id, username: who, since: iso(t - agoMs) });
  }

  const hook = (
    name: string,
    kind: WebhookKind,
    url: string,
    events: EventType[],
    agoMs: number,
    extra: Partial<MockWebhook> = {},
  ): MockWebhook => {
    const w: MockWebhook = {
      id: nextId(),
      name,
      kind,
      url,
      urlHint: urlHint(url),
      secret: newSecret(),
      events,
      enabled: true,
      pausedReason: null,
      failuresInRow: 0,
      lastDeliveryAt: null,
      lastDeliveryStatus: null,
      openDeliveries: 0,
      createdBy: 'admin',
      createdAt: iso(t - agoMs),
      updatedBy: 'admin',
      updatedAt: iso(t - agoMs),
      ...extra,
    };
    webhooksList().push(w);
    return w;
  };
  const slack = hook(
    '#data-alerts',
    'SLACK',
    'https://hooks.slack.com/services/T0DEMO000/B0DEMO0000/demo-only-o9fA',
    ['RUN_FAILED', 'RUN_COMPLETED_WITH_WARNINGS', 'SCHEDULE_NOT_STARTED', 'SCHEDULE_PAUSED'],
    9 * DAY_MS,
  );
  const teams = hook(
    'Ops on-call',
    'TEAMS',
    'https://prod-42.westeurope.logic.azure.com/workflows/3f9a1c/triggers/manual/paths/invoke?sig=demo7f3e',
    ['RUN_FAILED', 'SCHEDULE_PAUSED'],
    7 * DAY_MS,
  );
  const loader = hook(
    'Warehouse loader',
    'JSON',
    'https://etl.example.com/hooks/datamine-down',
    ['RUN_COMPLETED'],
    5 * DAY_MS,
    {
      enabled: false,
      failuresInRow: 10,
      pausedReason:
        '10 deliveries in a row failed, so DataMine switched this webhook off. The last: HTTP 503: Service Unavailable',
    },
  );

  /** A run that ended before the demo: its messages, read or not, and its deliveries. */
  const past = (m: SimMigration | undefined, unread: string[], sent: [MockWebhook, DeliveryStatus][]) => {
    if (!m || ACTIVE.includes(m.status) || m.status === 'DRAFT') return;
    const { event, to } = runEvent(m);
    for (const r of to)
      notificationsList().push(message(r, event, unread.includes(r) ? null : iso(event.at + 25 * 60_000)));
    const eventId = uuidFrom(nextId());
    for (const [w, status] of sent) {
      const d = newDelivery(w, event, eventId);
      const ok = status === 'DELIVERED';
      const last = event.at + (ok ? 900 : RETRIES_MS.reduce((a, b) => a + b, 0) + 900);
      Object.assign(d, {
        status,
        attempts: ok ? 1 : RETRIES_MS.length + 1,
        lastAttemptAt: iso(last),
        deliveredAt: ok ? iso(last) : null,
        nextAttemptAt: null,
        responseStatus: ok ? 200 : 503,
        error: ok ? null : 'HTTP 503: Service Unavailable',
        durationMs: 90 + Math.floor(Math.random() * 300),
      });
      deliveriesList().push(d);
      if (!w.lastDeliveryAt || w.lastDeliveryAt < d.lastAttemptAt!) {
        w.lastDeliveryAt = d.lastAttemptAt;
        w.lastDeliveryStatus = status;
      }
    }
  };
  // The loader failed long ago and was switched off, so later runs send it nothing.
  past(hr, [], [[loader, 'FAILED']]);
  past(masking, [], [[slack, 'DELIVERED']]);
  past(ledger, [], []);
  past(
    fin,
    ['admin', 'maya'],
    [
      [slack, 'DELIVERED'],
      [teams, 'DELIVERED'],
    ],
  );
  S.notifications = notificationsList().sort((a, b) => b.createdAt.localeCompare(a.createdAt) || b.id - a.id);
  S.deliveries = deliveriesList().sort((a, b) => b.createdAt.localeCompare(a.createdAt) || b.id - a.id);
  saveState(S);
}

// ── Routes ────────────────────────────────────────────────────
type Handler = (c: Ctx) => Reply | Body | Promise<Body>;
const routes: [string, RegExp, Handler][] = [];
const on = (method: string, path: string, h: Handler) =>
  routes.push([method, new RegExp('^' + path.replace(/:\w+/g, '([^/]+)') + '$'), h]);

// Auth
on('GET', '/auth/me', ({ user }) => profile(user));
on('PUT', '/auth/me', ({ user, body }) => {
  if (!String(body['fullName'] ?? '').trim()) throw invalid({ fullName: 'must not be blank' });
  user.fullName = String(body['fullName']).trim();
  user.email = (body['email'] as string | null) || null;
  user.theme = (body['theme'] as string) ?? user.theme;
  user.accent = (body['accent'] as string) ?? user.accent;
  return profile(user);
});
on('POST', '/auth/change-password', ({ user, body }) => {
  const next = String(body['newPassword'] ?? '');
  if (body['currentPassword'] !== user.password) {
    throw invalid({ currentPassword: 'Your current password is not this one' });
  }
  if (next === user.password) throw invalid({ newPassword: 'The new password must be different from the current one' });
  if (next.length < 8 || next.length > 128 || !/\p{L}/u.test(next) || !/\d/.test(next)) {
    throw new Problem(400, 'Password must be 8 to 128 characters and contain a letter and a number');
  }
  if (next === BUILT_IN_PASSWORD) {
    throw invalid({ newPassword: "This is DataMine's built-in password, which everyone can look up. Choose another." });
  }
  if ((user.history ?? []).includes(next)) {
    throw invalid({ newPassword: 'You have used this password recently. Choose one that is not among your last 5.' });
  }
  user.history = [user.password, ...(user.history ?? [])].slice(0, 4);
  user.password = next;
  user.mustChangePassword = false;
  raiseTokenVersion(user);
  const ended = endSessions((x) => x.username === user.username && x.id !== mySession);
  audit(
    user.username,
    'auth-service',
    'PASSWORD_CHANGE',
    user.username,
    'SUCCESS',
    ended ? `Signed out of ${ended === 1 ? '1 other session' : `${ended} other sessions`}` : null,
  );
  return noContent();
});
on('GET', '/auth/sessions', ({ user }) => {
  endSessions((x) => sessionEnds(x) <= now());
  return sessionsList()
    .filter((x) => x.username === user.username)
    .sort((a, b) => b.lastUsedAt - a.lastUsedAt)
    .map(sessionDto);
});
on('DELETE', '/auth/sessions/:id', ({ user, m }) => {
  const id = decodeURIComponent(m[1]);
  const x = sessionsList().find((y) => y.id === id && y.username === user.username);
  if (!x) throw new Problem(404, `Session ${id} not found`);
  endSessions((y) => y.id === id);
  audit(
    user.username,
    'auth-service',
    'SESSION_END',
    user.username,
    'SUCCESS',
    `From ${x.address ?? 'an unknown address'}`,
  );
  return noContent();
});
on('DELETE', '/auth/sessions', ({ user }) => {
  const ended = endSessions((x) => x.username === user.username && x.id !== mySession);
  audit(user.username, 'auth-service', 'SESSIONS_END_OTHERS', user.username, 'SUCCESS', sessionCount(ended));
  return { ended };
});

// Users, roles, audit, stats
on('GET', '/users', ({ user, q }) => {
  need(user, 'USER_MANAGE');
  const s = (q('search') ?? '').toLowerCase();
  return page(
    S.users.filter((u) => !s || `${u.username} ${u.fullName} ${u.email ?? ''}`.toLowerCase().includes(s)).map(userDto),
    q,
  );
});
on('POST', '/users', ({ user, body }) => {
  need(user, 'USER_MANAGE');
  const username = String(body['username'] ?? '')
    .trim()
    .toLowerCase();
  if (S.users.some((u) => u.username === username)) throw new Problem(409, `The username ${username} is taken`);
  const u: MockUser = {
    id: nextId(),
    username,
    fullName: String(body['fullName']),
    email: (body['email'] as string) || null,
    password: String(body['password']),
    enabled: body['enabled'] !== false,
    roleIds: (body['roleIds'] as number[]) ?? [],
    failed: 0,
    // the administrator knows this password: the user chooses their own at the first sign-in
    mustChangePassword: true,
    theme: null,
    accent: null,
    lastLoginAt: null,
    createdAt: iso(),
  };
  S.users.push(u);
  audit(user.username, 'auth-service', 'USER_CREATE', username, 'SUCCESS', 'Must choose a new password');
  return created(userDto(u));
});
on('PUT', '/users/:id', ({ user, m, body }) => {
  need(user, 'USER_MANAGE');
  const u = S.users.find((x) => x.id === Number(m[1]));
  if (!u) throw new Problem(404, 'No such user');
  if (u.id === user.id && body['enabled'] === false) throw new Problem(409, 'You cannot disable yourself');
  const roleIds = (body['roleIds'] as number[] | undefined) ?? [];
  const disabling = u.enabled && body['enabled'] === false;
  const rolesChange = [...roleIds].sort().join() !== [...u.roleIds].sort().join();
  Object.assign(u, {
    fullName: body['fullName'],
    email: (body['email'] as string) || null,
    roleIds,
    enabled: body['enabled'] !== false,
  });
  if (disabling || rolesChange) raiseTokenVersion(u);
  const ended = disabling ? endSessions((x) => x.username === u.username) : 0;
  audit(
    user.username,
    'auth-service',
    'USER_UPDATE',
    u.username,
    'SUCCESS',
    disabling ? `Disabled; signed out of ${sessionCount(ended)}` : null,
  );
  return userDto(u);
});
on('POST', '/users/:id/reset-password', ({ user, m, body }) => {
  need(user, 'USER_MANAGE');
  const u = S.users.find((x) => x.id === Number(m[1]));
  if (!u) throw new Problem(404, 'No such user');
  const slowed = (u.failed >= SIGN_IN_FREE_TRIES ? 1 : 0) + (u.slowedElsewhere ?? 0);
  Object.assign(u, {
    history: [u.password, ...(u.history ?? [])].slice(0, 4),
    password: String(body['newPassword']),
    mustChangePassword: true,
    failed: 0,
    waitUntil: 0,
    slowedElsewhere: 0,
  });
  raiseTokenVersion(u);
  const ended = endSessions((x) => x.username === u.username);
  audit(
    user.username,
    'auth-service',
    'USER_PASSWORD_RESET',
    u.username,
    'SUCCESS',
    'New password set; must choose their own at the next sign-in' +
      (ended ? `; signed out of ${sessionCount(ended)}` : '') +
      (slowed ? `; sign-in no longer waits at ${slowed === 1 ? '1 address' : `${slowed} addresses`}` : ''),
  );
  return noContent();
});
on('DELETE', '/users/:id/sessions', ({ user, m }) => {
  need(user, 'USER_MANAGE');
  const u = S.users.find((x) => x.id === Number(m[1]));
  if (!u) throw new Problem(404, 'No such user');
  const ended = endSessions((x) => x.username === u.username);
  audit(user.username, 'auth-service', 'USER_SESSIONS_END', u.username, 'SUCCESS', sessionCount(ended));
  return { ended };
});
on('DELETE', '/users/:id', ({ user, m }) => {
  need(user, 'USER_MANAGE');
  if (Number(m[1]) === user.id) throw new Problem(409, 'You cannot delete yourself');
  const u = S.users.find((x) => x.id === Number(m[1]));
  S.users = S.users.filter((x) => x.id !== Number(m[1]));
  if (u) endSessions((x) => x.username === u.username);
  audit(user.username, 'auth-service', 'USER_DELETE', u?.username ?? m[1]);
  return noContent();
});
on('GET', '/permissions', ({ user }) => {
  need(user, 'ROLE_MANAGE');
  return ALL_PERMISSIONS.map((code) => ({
    code,
    group: PERMISSION_INFO[code][0],
    label: PERMISSION_INFO[code][1],
    description: PERMISSION_INFO[code][2],
  }));
});
on('GET', '/roles', () => S.roles.map(roleDto));
on('POST', '/roles', ({ user, body }) => {
  need(user, 'ROLE_MANAGE');
  const name = String(body['name']).trim().toUpperCase().replace(/\s+/g, '_');
  if (S.roles.some((r) => r.name === name)) throw new Problem(409, `A role named ${name} exists`);
  const r = {
    id: nextId(),
    name,
    description: (body['description'] as string) || null,
    color: String(body['color']),
    system: false,
    permissions: (body['permissions'] as string[]) ?? [],
    createdAt: iso(),
  };
  S.roles.push(r);
  audit(user.username, 'auth-service', 'ROLE_CREATE', name);
  return created(roleDto(r));
});
on('PUT', '/roles/:id', ({ user, m, body }) => {
  need(user, 'ROLE_MANAGE');
  const r = S.roles.find((x) => x.id === Number(m[1]));
  if (!r) throw new Problem(404, 'No such role');
  const before = `${r.name} ${[...r.permissions].sort().join()}`;
  if (!r.system) r.name = String(body['name']).trim().toUpperCase().replace(/\s+/g, '_');
  r.description = (body['description'] as string) || null;
  r.color = String(body['color']);
  if (r.name !== 'ADMIN') r.permissions = (body['permissions'] as string[]) ?? [];
  if (`${r.name} ${[...r.permissions].sort().join()}` !== before) {
    S.users.filter((u) => u.roleIds.includes(r.id)).forEach(raiseTokenVersion);
  }
  audit(user.username, 'auth-service', 'ROLE_UPDATE', r.name);
  return roleDto(r);
});
on('DELETE', '/roles/:id', ({ user, m }) => {
  need(user, 'ROLE_MANAGE');
  const r = S.roles.find((x) => x.id === Number(m[1]));
  if (!r) throw new Problem(404, 'No such role');
  if (r.system) throw new Problem(409, 'System roles cannot be deleted');
  if (S.users.some((u) => u.roleIds.includes(r.id))) throw new Problem(409, 'The role is still assigned to users');
  S.roles = S.roles.filter((x) => x.id !== r.id);
  audit(user.username, 'auth-service', 'ROLE_DELETE', r.name);
  return noContent();
});
on('GET', '/audit', ({ user, q }) => {
  need(user, 'AUDIT_READ');
  const s = (q('search') ?? '').toLowerCase();
  const from = q('from') ? Date.parse(q('from')!) : 0;
  const to = q('to') ? Date.parse(q('to')!) : Infinity;
  return page(
    S.audit.filter((e) => {
      const t = Date.parse(e.timestamp);
      return (
        (!s || `${e.target ?? ''} ${e.details ?? ''}`.toLowerCase().includes(s)) &&
        (!q('action') || e.action === q('action')) &&
        (!q('username') || e.username.toLowerCase().includes(q('username')!.toLowerCase())) &&
        (!q('outcome') || e.outcome === q('outcome')) &&
        t >= from &&
        t <= to
      );
    }),
    q,
  );
});
on('GET', '/admin/stats', ({ user }) => {
  need(user, 'DASHBOARD_VIEW');
  const day = now() - 86400000;
  const logins = S.audit.filter((e) => e.action === 'LOGIN' && Date.parse(e.timestamp) > day);
  return {
    users: S.users.length,
    enabledUsers: S.users.filter((u) => u.enabled).length,
    roles: S.roles.length,
    logins24h: logins.filter((e) => e.outcome === 'SUCCESS').length,
    failedLogins24h: logins.filter((e) => e.outcome === 'FAILURE').length,
    recentActivity: permissionsOf(user).includes('AUDIT_READ') ? S.audit.slice(0, 8) : [],
  };
});
on('GET', '/system/health', ({ user }) => {
  need(user, 'SYSTEM_MONITOR');
  const ports: Record<string, number> = {
    'discovery-server': 8761,
    'api-gateway': 8080,
    'auth-service': 8081,
    'connection-service': 8082,
    'schema-service': 8083,
    'migration-service': 8084,
  };
  return {
    status: 'UP',
    checkedAt: iso(),
    services: Object.entries(ports).map(([name, port]) => ({
      name,
      status: 'UP',
      instances: [
        { instanceId: `demo:${name}:${port}`, host: 'localhost', port, status: 'UP', uri: `http://localhost:${port}` },
      ],
    })),
  };
});

// Encryption keys (Settings > System). The demo's values are all on its one key; registered before
// /connections/:id so that "encryption" is not read as a connection id.
const DEMO_KEY_ID = 'dEmO4kEy';
const keyStatus = (items: number) => ({
  keyId: DEMO_KEY_ID,
  olderKeys: 0,
  current: items,
  older: 0,
  unreadable: 0,
  unreadableNames: [],
});
on('GET', '/connections/encryption', ({ user }) => {
  need(user, 'SYSTEM_MONITOR');
  return keyStatus(S.connections.length);
});
on('POST', '/connections/encryption/re-encrypt', ({ user }) => {
  need(user, 'SYSTEM_MONITOR');
  audit(
    user.username,
    'connection-service',
    'ENCRYPTION_REENCRYPT',
    'connections',
    'SUCCESS',
    `0 connections moved to key ${DEMO_KEY_ID}`,
  );
  return { moved: 0, status: keyStatus(S.connections.length) };
});
on('GET', '/integrations/encryption', ({ user }) => {
  need(user, 'SYSTEM_MONITOR');
  return keyStatus(webhooksList().length);
});
on('POST', '/integrations/encryption/re-encrypt', ({ user }) => {
  need(user, 'SYSTEM_MONITOR');
  audit(
    user.username,
    'migration-service',
    'ENCRYPTION_REENCRYPT',
    'webhooks',
    'SUCCESS',
    `0 webhooks moved to key ${DEMO_KEY_ID}`,
  );
  return { moved: 0, status: keyStatus(webhooksList().length) };
});

// Retention (Settings > System): each service's rules with the services' default settings. The demo's records are
// all recent, so its clean-ups find nothing old enough to remove, and so, like the services, audit nothing.
const RETENTION: Record<string, { service: string; rules: [name: string, label: string, days: number][] }> = {
  auth: { service: 'auth-service', rules: [['audit', 'Audit trail', 365]] },
  connections: { service: 'connection-service', rules: [['queries', 'SQL workspace history', 90]] },
  schema: { service: 'schema-service', rules: [['runs', 'Schema sync history', 365]] },
  migrations: {
    service: 'migration-service',
    rules: [
      ['logs', 'Migration logs', 90],
      ['runs', 'Run history and data compares', 365],
      ['batch', 'Spring Batch records', 30],
      ['deliveries', 'Webhook deliveries', 30],
      ['notifications', 'Notifications', 90],
    ],
  },
};
const CLEANUP_AT = '03:30';
const days = (n: number) => `${n} days`;
/** Today's 03:30 here, or tomorrow's when it has passed (back = true: the last one that passed). */
function cleanupTime(back: boolean): number {
  const d = new Date();
  d.setHours(3, 30, 0, 0);
  if (!back && d.getTime() <= now()) d.setDate(d.getDate() + 1);
  if (back && d.getTime() > now()) d.setDate(d.getDate() - 1);
  return d.getTime();
}
function cleanup(of: string, trigger: string, by: string | null, at: number): RetentionRun {
  return {
    started: iso(at),
    ended: iso(at + 180),
    trigger,
    by,
    results: RETENTION[of].rules.map(([rule, label, n]) => ({
      rule,
      label,
      keep: days(n),
      cutoff: iso(at - n * DAY_MS),
      removed: 0,
      tables: {},
      archive: null,
      error: null,
    })),
  };
}
for (const of of Object.keys(RETENTION)) {
  const { service, rules } = RETENTION[of];
  on('GET', `/${of}/retention`, ({ user }): RetentionStatus => {
    need(user, 'SYSTEM_MONITOR');
    return {
      service,
      at: CLEANUP_AT,
      zone: Intl.DateTimeFormat().resolvedOptions().timeZone,
      next: iso(cleanupTime(false)),
      archive: true,
      archiveFolder: `/app/archive/${service}`,
      running: false,
      rules: rules.map(([name, label, n]) => ({
        name,
        label,
        setting: `DATAMINE_KEEP_${name.toUpperCase()}`,
        keep: days(n),
        keepSeconds: n * 86_400,
      })),
      last: S.cleanups?.[of] ?? cleanup(of, 'schedule', null, cleanupTime(true)),
    };
  });
  on('POST', `/${of}/retention/run`, ({ user }) => {
    need(user, 'SYSTEM_MONITOR');
    const run = cleanup(of, 'admin', user.username, now());
    (S.cleanups ??= {})[of] = run;
    return run;
  });
}

// Connections & explorer
on('GET', '/connections/types', () => DEFAULT_CONNECTION_TYPES);
on('GET', '/connections/stats', ({ user }) => {
  need(user, 'CONNECTION_READ');
  const byType: Record<string, number> = {};
  const byEnvironment: Record<string, number> = {};
  for (const c of S.connections) {
    byType[c.type] = (byType[c.type] ?? 0) + 1;
    byEnvironment[c.environment] = (byEnvironment[c.environment] ?? 0) + 1;
  }
  return {
    total: S.connections.length,
    byType,
    byEnvironment,
    healthy: S.connections.filter((c) => c.lastTestStatus === 'SUCCESS').length,
    failing: S.connections.filter((c) => c.lastTestStatus === 'FAILED').length,
    untested: S.connections.filter((c) => !c.lastTestStatus).length,
  };
});
on('GET', '/connections', ({ user, q }) => {
  need(user, 'CONNECTION_READ');
  const s = (q('search') ?? '').toLowerCase();
  return S.connections
    .filter(
      (c) =>
        (!s || `${c.name} ${c.host} ${c.database}`.toLowerCase().includes(s)) &&
        (!q('type') || c.type === q('type')) &&
        (!q('environment') || c.environment === q('environment')),
    )
    .sort((a, b) => a.name.localeCompare(b.name))
    .map(dto);
});
function validateConnection(b: ConnectionRequest, exceptId: string | null, forSave: boolean): void {
  const e: Record<string, string> = {};
  if (forSave && !b.name?.trim()) e['name'] = 'must not be blank';
  if (!b.username?.trim()) e['username'] = 'must not be blank';
  if (!b.jdbcUrlOverride) {
    if (!b.host?.trim()) e['host'] = 'Enter the host';
    else if (!/^[A-Za-z0-9.-]+(\\[A-Za-z0-9_$#-]+)?$|^\[[0-9a-fA-F:.]+\]$/.test(b.host.trim()))
      e['host'] = 'Use a plain host name or IP address';
    if (!b.database?.trim()) e['database'] = 'Enter the database';
  }
  for (const k of Object.keys(b.properties ?? {}))
    if (/factory|jndi|class|callback|verifier|plugin|logger|logfile|logwriter|trace|^user$|^password$/i.test(k))
      e[`properties[${k}]`] = `${k} is not allowed: it could load code or write files on the server`;
  if (Object.keys(e).length) throw invalid(e);
  if (forSave && S.connections.some((c) => c.id !== exceptId && c.name.toLowerCase() === b.name.trim().toLowerCase()))
    throw new Problem(409, `A connection named ${b.name} exists`);
}
function applyConnection(c: MockConnection, b: ConnectionRequest): void {
  const port = b.port ?? DEFAULT_CONNECTION_TYPES.find((t) => t.type === b.type)!.defaultPort;
  Object.assign(c, {
    name: b.name.trim(),
    type: b.type,
    host: b.host,
    port,
    database: b.database,
    username: b.username,
    defaultSchema: b.defaultSchema,
    environment: b.environment ?? 'DEV',
    ssl: !!b.ssl,
    oracleConnectMode: b.type === 'ORACLE' ? (b.oracleConnectMode ?? 'SERVICE_NAME') : null,
    jdbcUrlOverride: b.jdbcUrlOverride,
    properties: { ...(b.properties ?? {}) },
    description: b.description,
    tags: [...new Set((b.tags ?? []).map((t) => t.toLowerCase()))].sort(),
    updatedAt: iso(),
  });
  if (b.password) {
    c.password = b.password;
    c.hasPassword = true;
  }
  c.jdbcUrl =
    b.jdbcUrlOverride ||
    {
      ORACLE: `jdbc:oracle:thin:@//${b.host}:${port}/${b.database}`,
      SQLSERVER: `jdbc:sqlserver://${b.host}:${port};databaseName=${b.database};encrypt=${b.ssl}`,
      POSTGRESQL: `jdbc:postgresql://${b.host}:${port}/${b.database}`,
      DB2: `jdbc:db2://${b.host}:${port}/${b.database}`,
    }[b.type];
}
on('POST', '/connections/test', ({ user, body }) => {
  need(user, 'CONNECTION_WRITE');
  const b = body as unknown as ConnectionRequest;
  validateConnection(b, null, false);
  const success = !/^(bad|down|offline)/i.test(b.host ?? '') && !!(b.password || true);
  const product = {
    ORACLE: ['Oracle', '23.0.0.0.0'],
    SQLSERVER: ['Microsoft SQL Server', '16.00.4165'],
    POSTGRESQL: ['PostgreSQL', '17.2'],
    DB2: ['DB2/LINUXX8664', 'SQL12010'],
  }[b.type];
  return ok(
    success
      ? {
          success: true,
          message: 'Connected',
          latencyMs: 40 + Math.floor(Math.random() * 200),
          databaseProduct: product[0],
          databaseVersion: product[1],
          driverVersion: 'demo',
          jdbcUrl: b.jdbcUrlOverride ?? `jdbc:${b.type.toLowerCase()}://${b.host}:${b.port}`,
        }
      : {
          success: false,
          message: `Connection to ${b.host}:${b.port} refused. Check that the host is right and the database accepts TCP connections.`,
          latencyMs: 3001,
          databaseProduct: null,
          databaseVersion: null,
          driverVersion: null,
          jdbcUrl: '',
        },
    900,
  );
});
on('POST', '/connections', ({ user, body }) => {
  need(user, 'CONNECTION_WRITE');
  const b = body as unknown as ConnectionRequest;
  validateConnection(b, null, true);
  const c = {
    id: `c-${nextId()}`,
    hasPassword: false,
    password: null,
    lastTestStatus: null,
    lastTestMessage: null,
    lastTestedAt: null,
    serverVersion: null,
    createdBy: user.username,
    createdAt: iso(),
    updatedBy: user.username,
    unreachable: /^(bad|down|offline)/i.test(b.host ?? '') ? `Connection to ${b.host} refused` : null,
    schemas: {
      [b.defaultSchema ||
      (b.type === 'POSTGRESQL' ? 'public' : b.type === 'SQLSERVER' ? 'dbo' : b.username.toUpperCase())]: {
        sample: [],
        created: [],
      },
    },
  } as unknown as MockConnection;
  applyConnection(c, b);
  S.connections.push(c);
  audit(user.username, 'connection-service', 'CONNECTION_CREATE', c.name);
  return created(dto(c));
});
on('GET', '/connections/:id', ({ user, m }) => {
  need(user, 'CONNECTION_READ');
  return dto(conn(m[1]));
});
on('PUT', '/connections/:id', ({ user, m, body }) => {
  need(user, 'CONNECTION_WRITE');
  const c = conn(m[1]);
  const b = body as unknown as ConnectionRequest;
  validateConnection(b, c.id, true);
  applyConnection(c, b);
  c.updatedBy = user.username;
  audit(user.username, 'connection-service', 'CONNECTION_UPDATE', c.name);
  return dto(c);
});
on('DELETE', '/connections/:id', ({ user, m }) => {
  need(user, 'CONNECTION_WRITE');
  const c = conn(m[1]);
  S.connections = S.connections.filter((x) => x.id !== c.id);
  audit(user.username, 'connection-service', 'CONNECTION_DELETE', c.name);
  return noContent();
});
on('POST', '/connections/:id/test', ({ user, m }) => {
  need(user, 'CONNECTION_USE');
  const c = conn(m[1]);
  const success = !c.unreachable;
  const latency = 40 + Math.floor(Math.random() * 220);
  c.lastTestStatus = success ? 'SUCCESS' : 'FAILED';
  c.lastTestMessage = success ? `Connected in ${latency} ms` : c.unreachable;
  c.lastTestedAt = iso();
  if (success && !c.serverVersion)
    c.serverVersion = {
      ORACLE: 'Oracle Database 23ai Free',
      SQLSERVER: 'Microsoft SQL Server 2022',
      POSTGRESQL: 'PostgreSQL 17.2',
      DB2: 'DB2/LINUXX8664 12.1',
    }[c.type];
  audit(
    user.username,
    'connection-service',
    'CONNECTION_TEST',
    c.name,
    success ? 'SUCCESS' : 'FAILURE',
    success ? null : c.unreachable,
  );
  return ok(
    {
      success,
      message: c.lastTestMessage,
      latencyMs: success ? latency : 10000,
      databaseProduct: success ? c.serverVersion : null,
      databaseVersion: null,
      driverVersion: success ? 'demo' : null,
      jdbcUrl: c.jdbcUrl,
    },
    700,
  );
});
on('GET', '/connections/:id/schemas', ({ user, m, q }) => {
  need(user, 'CONNECTION_USE');
  const c = conn(m[1]);
  reachable(c);
  const sys = {
    ORACLE: ['SYS', 'SYSTEM'],
    SQLSERVER: ['sys', 'INFORMATION_SCHEMA'],
    POSTGRESQL: ['pg_catalog', 'information_schema'],
    DB2: ['SYSIBM', 'SYSCAT'],
  }[c.type];
  return [...Object.keys(c.schemas), ...(q('includeSystem') === 'true' ? sys : [])].sort();
});
on('GET', '/connections/:id/tables', ({ user, m, q }) => {
  need(user, 'CONNECTION_USE');
  const c = conn(m[1]);
  reachable(c);
  const key = schemaOf(c, q('schema') ?? '').key;
  return tablesIn(c, key)
    .map((t) => ({ schema: key, name: t.name, type: t.def?.view ? 'VIEW' : 'TABLE', remarks: t.def?.remarks ?? null }))
    .sort((a, b) => a.name.localeCompare(b.name));
});
on('GET', '/connections/:id/tables/detail', ({ user, m, q }) => {
  need(user, 'CONNECTION_USE');
  const c = conn(m[1]);
  reachable(c);
  return detailOf(c, q('schema') ?? '', mustTable(c, q('schema') ?? '', q('table') ?? ''));
});
on('GET', '/connections/:id/tables/preview', ({ user, m, q }) => {
  need(user, 'CONNECTION_USE');
  const c = conn(m[1]);
  reachable(c);
  const t = mustTable(c, q('schema') ?? '', q('table') ?? '');
  const d = detailOf(c, q('schema') ?? '', t);
  const limit = Math.min(500, Number(q('limit') ?? 50));
  return { columns: d.columns.map((x) => x.name), rows: previewRows(c, t, limit), truncated: rowsOf(t) > limit };
});
on('GET', '/connections/:id/tables/count', ({ user, m, q }) => {
  need(user, 'CONNECTION_USE');
  const c = conn(m[1]);
  reachable(c);
  return ok({ rows: rowsOf(mustTable(c, q('schema') ?? '', q('table') ?? '')) }, 600);
});

// SQL workspace (QUERY_RUN): read-only queries on the sample tables, run by ./sql-engine
const SQL_TIMEOUT_S = 60;
const SQL_DEFAULT_ROWS = 1000;
const SQL_MAX_ROWS = 10000;
const SQL_MAX_LENGTH = 100000;
const SQL_PER_USER = 2;
const SQL_HISTORY_KEPT = 100;
const SQL_SAVED_PER_USER = 200;
const runningQueries = new Map<string, { user: string; stop: () => void }>();

function queryRuns(): MockQueryRun[] {
  if (!S.queryRuns) {
    S.queryRuns = [];
    seedQueryRuns();
  }
  return S.queryRuns;
}
function savedQueries(): MockSavedQuery[] {
  return (S.savedQueries ??= seedSavedQueries());
}

/** The SQL of an audit entry: on one line, at most 500 characters (QueryService.forAudit). */
function sqlForAudit(schema: string | null, sql: string): string {
  const flat = sql.trim().replace(/\s+/g, ' ');
  return (schema ? `schema ${schema}: ` : '') + (flat.length > 500 ? `${flat.slice(0, 499)}…` : flat);
}

function rememberQuery(
  username: string,
  c: MockConnection,
  schema: string | null,
  sql: string,
  outcome: QueryOutcome,
  message: string | null,
  result: { rows: number; truncated: boolean } | null,
  durationMs: number | null,
  at = now(),
): void {
  const list = queryRuns();
  list.unshift({
    id: nextId(),
    username,
    connectionId: c.id,
    connectionName: c.name,
    schema,
    sql,
    outcome,
    message,
    rowCount: result?.rows ?? null,
    truncated: result?.truncated ?? false,
    durationMs,
    ranAt: iso(at),
  });
  let kept = 0;
  S.queryRuns = list.filter((r) => r.username !== username || ++kept <= SQL_HISTORY_KEPT);
}

/** A table as the engine reads it: cell by cell, so a query touches only the columns it needs. */
function engineTable(c: MockConnection, schema: string, t: Found): EngineTable {
  const d = detailOf(c, schema, t);
  const columns = d.columns.map((x) => ({ name: x.name, type: x.displayType }));
  if (t.def) {
    const def = t.def;
    return { name: d.name, columns, rows: rowsOf(t), cell: (i, k) => cell(def, i, k, c.type) };
  }
  const made = t.made!;
  const src = made.sourceTable ? TABLES[made.sourceTable] : null;
  const gens = made.columns.map((col) => src?.columns.find((x) => x.name === col.sourceCol)?.gen ?? null);
  const stamp = iso().replace('T', ' ').slice(0, 23);
  return {
    name: d.name,
    columns,
    rows: rowsOf(t),
    cell: (i, k) => gens[k]?.(i) ?? (/^timestamp/i.test(made.columns[k].displayType) ? stamp : null),
  };
}

function queryContext(c: MockConnection, schema: string): EngineContext {
  return {
    engine: c.type,
    schema,
    login: c.username,
    version: c.serverVersion,
    table: (s, name) => {
      const key = Object.keys(c.schemas).find((k) => k.toLowerCase() === (s ?? schema).toLowerCase());
      const t = key ? findTable(c, key, name) : null;
      return key && t ? engineTable(c, key, t) : null;
    },
  };
}

/** A query's way to the database: the read-only check, then the connection and the schema. */
type Placed = { statement: string; ctx: EngineContext } | { status: number; outcome: QueryOutcome; message: string };
function placeQuery(c: MockConnection, schema: string | null, sql: string): Placed {
  let statement: string;
  try {
    statement = guard(c.type, sql);
  } catch (e) {
    if (e instanceof SqlRefused) return { status: 400, outcome: 'REFUSED', message: e.message };
    throw e;
  }
  if (c.unreachable)
    return { status: 502, outcome: 'FAILED', message: `Could not connect to ${c.name}: ${c.unreachable}` };
  // SQL Server keeps the login's default schema; the others switch to the one asked for
  let current = c.type === 'SQLSERVER' ? c.defaultSchema || 'dbo' : (schema ?? c.defaultSchema ?? '');
  if (schema && c.type !== 'SQLSERVER') {
    const key = Object.keys(c.schemas).find((k) => k.toLowerCase() === schema.toLowerCase());
    if (!key) return { status: 404, outcome: 'FAILED', message: `Schema ${schema} was not found in ${c.name}` };
    current = key;
  }
  return { statement, ctx: queryContext(c, current) };
}

function refuseQuery(
  user: string,
  c: MockConnection,
  schema: string | null,
  sql: string,
  p: Extract<Placed, { status: number }>,
): never {
  rememberQuery(user, c, schema, sql, p.outcome, p.message, null, null);
  const why = p.outcome === 'REFUSED' ? `Refused: ${p.message}` : `${p.outcome}: ${p.message}`;
  audit(user, 'connection-service', 'QUERY_RUN', c.name, 'FAILURE', `${why} | ${sqlForAudit(schema, sql)}`);
  throw new Problem(p.status, p.message);
}

on('POST', '/connections/:id/query', ({ user, m, body }) => {
  need(user, 'QUERY_RUN', 'CONNECTION_USE');
  const sql = typeof body['sql'] === 'string' ? body['sql'] : '';
  const askedSchema = body['schema'];
  const askedRows = body['maxRows'];
  const runId = typeof body['runId'] === 'string' ? body['runId'] : null;
  if (!sql.trim()) throw invalid({ sql: 'Type a query to run' });
  if (typeof askedRows === 'number' && askedRows < 1) throw invalid({ maxRows: 'Ask for at least 1 row' });
  if (runId !== null && !/^[A-Za-z0-9-]{8,64}$/.test(runId))
    throw invalid({ runId: 'Use 8 to 64 letters, digits or dashes' });
  if (sql.length > SQL_MAX_LENGTH) throw invalid({ sql: `A query can have at most ${SQL_MAX_LENGTH} characters` });
  const c = conn(m[1]);
  const schema = typeof askedSchema === 'string' && askedSchema.trim() ? askedSchema.trim() : null;
  const limit = typeof askedRows === 'number' ? Math.min(Math.floor(askedRows), SQL_MAX_ROWS) : SQL_DEFAULT_ROWS;
  const who = user.username;

  const placed = placeQuery(c, schema, sql);
  if ('status' in placed && placed.outcome === 'REFUSED') refuseQuery(who, c, schema, sql, placed);
  if (runId && runningQueries.has(runId)) throw new Problem(409, 'A query with this id is running already');
  if ([...runningQueries.values()].filter((r) => r.user === who).length >= SQL_PER_USER) {
    throw new Problem(429, `You have ${SQL_PER_USER} queries running already: wait for one to finish or stop it`);
  }
  if ('status' in placed) refuseQuery(who, c, schema, sql, placed);
  const { statement, ctx } = placed as Extract<Placed, { statement: string }>;

  const id = runId ?? `demo-${nextId()}`;
  const started = now();
  return new Observable<HttpResponse<Body>>((sub) => {
    let stopped = false;
    let result: EngineResult | null = null;
    let wait: ReturnType<typeof setTimeout> | null = null;
    const failRun = (status: number, outcome: QueryOutcome, message: string) => {
      runningQueries.delete(id);
      rememberQuery(who, c, schema, sql, outcome, message, null, Math.round(now() - started));
      audit(
        who,
        'connection-service',
        'QUERY_RUN',
        c.name,
        'FAILURE',
        `${outcome}: ${message} | ${sqlForAudit(schema, sql)}`,
      );
      saveState(S);
      sub.error(httpError(status, message));
    };
    const finish = () => {
      if (stopped) return failRun(409, 'STOPPED', 'The query was stopped');
      const r = result!;
      if (r.sleep > SQL_TIMEOUT_S) {
        return failRun(
          504,
          'TIMEOUT',
          `The query ran longer than ${SQL_TIMEOUT_S} seconds on ${c.name} and was stopped`,
        );
      }
      runningQueries.delete(id);
      const truncated = r.rows.length > limit;
      const rows = truncated ? r.rows.slice(0, limit) : r.rows;
      const took = Math.round(now() - started);
      rememberQuery(who, c, schema, sql, 'SUCCESS', null, { rows: rows.length, truncated }, took);
      audit(
        who,
        'connection-service',
        'QUERY_RUN',
        c.name,
        'SUCCESS',
        `${sqlForAudit(schema, sql)} | ${rows.length}${truncated ? '+' : ''} rows in ${took} ms`,
      );
      saveState(S);
      sub.next(
        new HttpResponse<Body>({
          status: 200,
          body: {
            columns: r.columns,
            rows,
            rowCount: rows.length,
            truncated,
            rowLimit: limit,
            sizeLimited: false,
            durationMs: took,
          },
        }),
      );
      sub.complete();
    };
    runningQueries.set(id, {
      user: who,
      stop: () => {
        stopped = true;
        if (wait) clearTimeout(wait);
        wait = setTimeout(finish, 40);
      },
    });
    // the "database" starts a moment later, so the page shows the query running first
    wait = setTimeout(() => {
      try {
        result = runQuery(ctx, statement, limit + 1);
      } catch (e) {
        if (e instanceof SqlFailed) return failRun(400, 'FAILED', e.message);
        console.error('[demo backend]', e);
        return failRun(500, 'FAILED', (e as Error).message);
      }
      const ms =
        90 + Math.min(1500, result.scanned / 2000) + Math.min(SQL_TIMEOUT_S, result.sleep) * 1000 + jitter(0, 120);
      wait = setTimeout(finish, ms);
    }, 60);
    return () => {
      if (wait) clearTimeout(wait);
      runningQueries.delete(id);
    };
  });
});
on('POST', '/queries/running/:runId/stop', ({ user, m }) => {
  need(user, 'QUERY_RUN');
  const run = runningQueries.get(decodeURIComponent(m[1]));
  if (!run || run.user !== user.username) throw new Problem(404, 'This query is not running: it may have finished');
  run.stop();
  return noContent();
});
on('GET', '/queries/history', ({ user, q }) => {
  need(user, 'QUERY_RUN');
  const limit = Math.max(1, Math.min(Number(q('limit') ?? 50) || 50, SQL_HISTORY_KEPT));
  return queryRuns()
    .filter((r) => r.username === user.username)
    .slice(0, limit)
    .map(({ username: _u, ...r }) => r);
});
on('DELETE', '/queries/history', ({ user }) => {
  need(user, 'QUERY_RUN');
  S.queryRuns = queryRuns().filter((r) => r.username !== user.username);
  return noContent();
});

function savedView(s: MockSavedQuery, me: string): SavedQuery {
  const c = s.connectionId ? S.connections.find((x) => x.id === s.connectionId) : undefined;
  return { ...s, connectionName: c?.name ?? null, mine: s.owner === me };
}
function ownSaved(id: number, me: string): MockSavedQuery {
  const s = savedQueries().find((x) => x.id === id);
  if (!s || (s.owner !== me && !s.shared)) throw new Problem(404, `Saved query ${id} was not found`);
  if (s.owner !== me) throw new Problem(403, `Only ${s.owner}, who saved this query, can change or delete it`);
  return s;
}
function savedFields(body: Record<string, unknown>, me: string, id: number | null) {
  const text = (k: string) => (typeof body[k] === 'string' ? (body[k] as string).trim() : '');
  const name = text('name');
  const description = text('description');
  const sql = typeof body['sql'] === 'string' ? body['sql'] : '';
  const connectionId = text('connectionId') || null;
  const schema = text('schema') || null;
  const errors: Record<string, string> = {};
  if (!name) errors['name'] = 'Give the query a name';
  else if (name.length > 100) errors['name'] = 'Use at most 100 characters';
  else if (savedQueries().some((x) => x.owner === me && x.id !== id && x.name.toLowerCase() === name.toLowerCase())) {
    errors['name'] = `You already have a saved query named ${name}`;
  }
  if (description.length > 500) errors['description'] = 'Use at most 500 characters';
  if (!sql.trim()) errors['sql'] = 'The query is empty';
  else if (sql.length > SQL_MAX_LENGTH) errors['sql'] = `A query can have at most ${SQL_MAX_LENGTH} characters`;
  if (connectionId && !S.connections.some((x) => x.id === connectionId))
    errors['connectionId'] = 'This connection does not exist';
  if (schema && schema.length > 128) errors['schema'] = 'Use at most 128 characters';
  if (Object.keys(errors).length) throw invalid(errors);
  return { name, description: description || null, sql, connectionId, schema, shared: body['shared'] === true };
}
on('GET', '/queries/saved', ({ user }) => {
  need(user, 'QUERY_RUN');
  return savedQueries()
    .filter((x) => x.owner === user.username || x.shared)
    .sort((a, b) => a.name.toLowerCase().localeCompare(b.name.toLowerCase()) || a.owner.localeCompare(b.owner))
    .map((x) => savedView(x, user.username));
});
on('POST', '/queries/saved', ({ user, body }) => {
  need(user, 'QUERY_RUN');
  if (savedQueries().filter((x) => x.owner === user.username).length >= SQL_SAVED_PER_USER) {
    throw new Problem(409, `You have ${SQL_SAVED_PER_USER} saved queries, the most one person can keep: delete one`);
  }
  const fields = savedFields(body, user.username, null);
  const saved: MockSavedQuery = { id: nextId(), ...fields, owner: user.username, createdAt: iso(), updatedAt: iso() };
  savedQueries().push(saved);
  audit(
    user.username,
    'connection-service',
    'SAVED_QUERY_CREATE',
    saved.name,
    'SUCCESS',
    saved.shared ? 'Shared with everyone who runs queries' : null,
  );
  return created(savedView(saved, user.username));
});
on('PUT', '/queries/saved/:id', ({ user, m, body }) => {
  need(user, 'QUERY_RUN');
  const saved = ownSaved(Number(m[1]), user.username);
  const fields = savedFields(body, user.username, saved.id);
  const wasShared = saved.shared;
  Object.assign(saved, fields, { updatedAt: iso() });
  const change = wasShared === saved.shared ? null : saved.shared ? 'Now shared' : 'No longer shared';
  audit(user.username, 'connection-service', 'SAVED_QUERY_UPDATE', saved.name, 'SUCCESS', change);
  return savedView(saved, user.username);
});
on('DELETE', '/queries/saved/:id', ({ user, m }) => {
  need(user, 'QUERY_RUN');
  const saved = ownSaved(Number(m[1]), user.username);
  S.savedQueries = savedQueries().filter((x) => x !== saved);
  audit(user.username, 'connection-service', 'SAVED_QUERY_DELETE', saved.name);
  return noContent();
});

function seedSavedQueries(): MockSavedQuery[] {
  const at = (ms: number) => iso(now() - ms);
  const query = (
    name: string,
    description: string | null,
    sql: string,
    connectionId: string,
    schema: string,
    owner: string,
    shared: boolean,
    age: number,
  ): MockSavedQuery => ({
    id: nextId(),
    name,
    description,
    sql,
    connectionId,
    schema,
    shared,
    owner,
    createdAt: at(age),
    updatedAt: at(age / 3),
  });
  const DAY = DAY_MS;
  return [
    query(
      'Headcount by department',
      'People and average salary per department, largest first',
      "SELECT DEPT_ID, COUNT(*) AS HEADCOUNT, ROUND(AVG(SALARY), 2) AS AVG_SALARY\nFROM EMPLOYEES\nWHERE STATUS = 'A'\nGROUP BY DEPT_ID\nORDER BY HEADCOUNT DESC",
      'c-ora-hr',
      'HR',
      'admin',
      true,
      9 * DAY,
    ),
    query(
      'Orders and revenue by status',
      'How many orders sit in each status, and what they are worth',
      'SELECT STATUS, COUNT(*) AS orders, SUM(TOTAL) AS revenue\nFROM ORDERS\nGROUP BY STATUS\nORDER BY revenue DESC',
      'c-mss-sales',
      'dbo',
      'maya',
      true,
      6 * DAY,
    ),
    query(
      'Largest ledger bookings',
      'The 100 biggest amounts booked, both ways',
      'SELECT ID, ACCOUNT_ID, BOOKED_AT, AMOUNT, MEMO\nFROM LEDGER_ENTRIES\nWHERE ABS(AMOUNT) > 8990\nORDER BY ABS(AMOUNT) DESC\nFETCH FIRST 100 ROWS ONLY',
      'c-db2-fin',
      'FIN',
      'maya',
      true,
      4 * DAY,
    ),
    query(
      'Customers per country',
      null,
      'SELECT country, COUNT(*) AS customers\nFROM customers\nGROUP BY country\nORDER BY customers DESC',
      'c-pg-analytics',
      'public',
      'admin',
      false,
      2 * DAY,
    ),
  ];
}

/** A short history for the first users, made by running the queries, so a re-run shows the same numbers. */
function seedQueryRuns(): void {
  const MIN = 60000;
  const runs: [string, string, string | null, string, number][] = [
    ['admin', 'c-pg-analytics', 'public', 'SELECT pg_sleep(90)', 2 * 24 * 60 * MIN],
    ['admin', 'c-db2-fin', 'FIN', 'SELECT * FROM CURRENCIES', 26 * 60 * MIN],
    ['admin', 'c-pg-analytics', 'public', 'SELECT * FROM order_items LIMIT 50', 3 * 60 * MIN],
    ['admin', 'c-mss-sales', 'dbo', "DELETE FROM ORDERS WHERE STATUS = 'CANCELLED'", 70 * MIN],
    ['admin', 'c-ora-hr', 'HR', 'SELECT * FROM EMPLOYEES\nWHERE DEPT_ID = 12\nORDER BY HIRE_DATE DESC', 25 * MIN],
    ['maya', 'c-mss-sales', 'dbo', "SELECT TOP 20 * FROM ORDERS WHERE STATUS = 'NEW' ORDER BY TOTAL DESC", 50 * MIN],
    ['maya', 'c-ora-hr', 'HR', 'SELECT COUNT(*) FROM V_EMP_DIRECTORY', 15 * MIN],
  ];
  for (const [username, id, schema, sql, ago] of runs) {
    const c = S.connections.find((x) => x.id === id);
    if (!c) continue;
    const placed = placeQuery(c, schema, sql);
    if ('status' in placed) {
      rememberQuery(username, c, schema, sql, placed.outcome, placed.message, null, null, now() - ago);
      continue;
    }
    try {
      const r = runQuery(placed.ctx, placed.statement, SQL_DEFAULT_ROWS + 1);
      if (r.sleep > SQL_TIMEOUT_S) {
        const message = `The query ran longer than ${SQL_TIMEOUT_S} seconds on ${c.name} and was stopped`;
        rememberQuery(username, c, schema, sql, 'TIMEOUT', message, null, SQL_TIMEOUT_S * 1000 + 12, now() - ago);
      } else {
        const truncated = r.rows.length > SQL_DEFAULT_ROWS;
        const rows = Math.min(r.rows.length, SQL_DEFAULT_ROWS);
        rememberQuery(username, c, schema, sql, 'SUCCESS', null, { rows, truncated }, 40 + (rows % 170), now() - ago);
      }
    } catch (e) {
      if (!(e instanceof SqlFailed)) throw e;
      rememberQuery(username, c, schema, sql, 'FAILED', e.message, null, 18, now() - ago);
    }
  }
}

// Schema sync
on('GET', '/schema/dialects', () =>
  DATABASE_TYPES.map((t) => ({
    type: t,
    label: DEFAULT_CONNECTION_TYPES.find((x) => x.type === t)!.label,
    maxIdentifierLength: t === 'DB2' ? 128 : t === 'POSTGRESQL' ? 63 : 128,
    identifierCase: { ORACLE: 'UPPER', SQLSERVER: 'PRESERVE', POSTGRESQL: 'LOWER', DB2: 'UPPER' }[t],
  })),
);
on('GET', '/schema/type-mappings', ({ user, q }) => {
  need(user, 'SCHEMA_READ');
  const source = q('source') as DatabaseType;
  const target = q('target') as DatabaseType;
  return MATRIX[source].map(([native, portable, note]) => {
    const m = /\((\d+)(?:,(\d+))?/.exec(native);
    const rule = ruleFor(source, native, target);
    const tt = rule
      ? applyRule(rule.targetDefinition, m ? +m[1] : undefined, m ? +m[1] : undefined, m?.[2] ? +m[2] : 0)
      : portableToTarget(portable, target);
    const lossy = note ?? lossyTarget(portable.replace(/\(.*$/, ''), target);
    return {
      sourceType: native,
      canonical: portable,
      targetType: tt,
      lossy: !!lossy && !rule,
      note: rule ? `Custom rule #${rule.id}` : lossy,
      ruleApplied: !!rule,
    };
  });
});
on('GET', '/schema/mapping-rules', ({ user }) => {
  need(user, 'SCHEMA_READ');
  return S.rules;
});
on('POST', '/schema/mapping-rules', ({ user, body }) => {
  need(user, 'SCHEMA_SYNC');
  const r = {
    id: nextId(),
    sourceDb: (body['sourceDb'] as DatabaseType) || null,
    sourceTypeName: String(body['sourceTypeName']).toUpperCase(),
    targetDb: (body['targetDb'] as DatabaseType) || null,
    targetDefinition: String(body['targetDefinition']),
    description: (body['description'] as string) || null,
    createdBy: user.username,
    createdAt: iso(),
  };
  if (
    S.rules.some((x) => x.sourceDb === r.sourceDb && x.targetDb === r.targetDb && x.sourceTypeName === r.sourceTypeName)
  )
    throw new Problem(409, 'A rule for this source type and these engines exists');
  S.rules.push(r);
  audit(user.username, 'schema-service', 'MAPPING_RULE_CREATE', `${r.sourceTypeName} → ${r.targetDefinition}`);
  return created(r);
});
on('DELETE', '/schema/mapping-rules/:id', ({ user, m }) => {
  need(user, 'SCHEMA_SYNC');
  S.rules = S.rules.filter((r) => r.id !== Number(m[1]));
  audit(user.username, 'schema-service', 'MAPPING_RULE_DELETE', `rule ${m[1]}`);
  return noContent();
});
on('POST', '/schema/plan', ({ user, body }) => {
  need(user, 'SCHEMA_READ', 'CONNECTION_USE');
  const { _cols, ...plan } = buildPlan(body as unknown as SyncRequest);
  return ok(plan, 900);
});
on('POST', '/schema/apply', ({ user, body }) => {
  need(user, 'SCHEMA_SYNC', 'CONNECTION_USE');
  return ok(applyPlan(body as unknown as ApplyRequest, user), 1200);
});
on('GET', '/schema/history', ({ user, q }) => {
  need(user, 'SCHEMA_READ');
  return page(
    S.history.map(({ statements: _s, ...h }) => h),
    q,
  );
});
on('GET', '/schema/history/:id', ({ user, m }) => {
  need(user, 'SCHEMA_READ');
  const h = S.history.find((x) => x.id === Number(m[1]));
  if (!h) throw new Problem(404, 'No such run');
  return h;
});

// Migrations
on('GET', '/migrations/transforms', () => CATALOGUE);
on('GET', '/migrations/schedules', ({ user }) => {
  need(user, 'MIGRATION_READ');
  const items: ScheduleItem[] = [];
  for (const s of schedulesList()) {
    const m = S.migrations.find((x) => x.id === s.migrationId);
    if (!m) continue;
    tick(m);
    items.push({
      migrationId: m.id,
      migrationName: m.name,
      status: m.status,
      sourceType: m.sourceType,
      sourceConnectionName: m.sourceConnectionName,
      targetType: m.targetType,
      targetConnectionName: m.targetConnectionName,
      schedule: scheduleView(s),
    });
  }
  const far = Number.MAX_SAFE_INTEGER;
  const at = (i: ScheduleItem) => (i.schedule.nextRunAt ? Date.parse(i.schedule.nextRunAt) : far);
  return items.sort(
    (a, b) =>
      Number(b.schedule.enabled) - Number(a.schedule.enabled) ||
      at(a) - at(b) ||
      a.migrationName.localeCompare(b.migrationName),
  );
});
on('POST', '/migrations/schedules/preview', ({ user, body }): SchedulePreview => {
  need(user, 'MIGRATION_READ');
  const rule = compileOrFail(body);
  return {
    expression: rule.cron,
    description: rule.description,
    timeZone: rule.zone,
    nextRuns: upcoming(rule, now(), 5).map((t) => isoInZone(t, rule.zone)),
  };
});
on('PUT', '/migrations/:id/schedule', ({ user, m, body }) => {
  need(user, 'MIGRATION_RUN', 'CONNECTION_USE');
  const mig = migration(m[1]);
  const rule = compileOrFail(body);
  const enabled = body['enabled'] !== false;
  let s = scheduleOf(mig);
  const created = !s;
  if (!s) {
    s = { migrationId: mig.id, lastRunAt: null, lastResult: null, lastMessage: null } as MockSchedule;
    schedulesList().push(s);
  }
  Object.assign(s, {
    enabled,
    kind: rule.kind,
    everyHours: rule.everyHours,
    minute: rule.minute,
    time: rule.time,
    days: rule.days,
    dayOfMonth: rule.dayOfMonth,
    cronInput: rule.cronInput,
    cron: rule.cron,
    timeZone: rule.zone,
    owner: user.username,
    updatedBy: user.username,
    updatedAt: iso(),
    nextRunAt: enabled ? (upcoming(rule, now(), 1)[0] ?? null) : null,
    pausedReason: null,
    failuresInRow: 0,
  });
  const when = !enabled
    ? ' (switched off)'
    : s.nextRunAt
      ? `; next run ${dueText(s.nextRunAt, rule.zone)} ${rule.zone}`
      : '';
  log(
    mig,
    'INFO',
    `Schedule ${created ? 'added' : 'saved'} by ${user.username}: ${rule.description}${when}. Its runs start as ${user.username}.`,
  );
  audit(
    user.username,
    'migration-service',
    'SCHEDULE_SAVE',
    mig.name,
    'SUCCESS',
    rule.description + (enabled ? '' : ' (switched off)'),
  );
  return scheduleView(s);
});
on('DELETE', '/migrations/:id/schedule', ({ user, m }) => {
  need(user, 'MIGRATION_RUN');
  const mig = migration(m[1]);
  if (!scheduleOf(mig)) throw new Problem(404, `Schedule of migration ${mig.id} was not found`);
  S.schedules = schedulesList().filter((x) => x.migrationId !== mig.id);
  log(mig, 'INFO', `Schedule removed by ${user.username}`);
  audit(user.username, 'migration-service', 'SCHEDULE_DELETE', mig.name);
  return noContent();
});
on('GET', '/migrations/:id/runs', ({ user, m, q }) => {
  need(user, 'MIGRATION_READ');
  const mig = migration(m[1]);
  tick(mig);
  syncRun(mig);
  const list = runsList()
    .filter((r) => r.migrationId === mig.id)
    .sort((a, b) => b.startedAt.localeCompare(a.startedAt) || b.id - a.id)
    .map(({ migrationId: _m, ...r }) => r);
  return page(list, q);
});
on('GET', '/migrations/stats', ({ user }) => {
  need(user, 'MIGRATION_READ');
  const list = S.migrations.map(summary);
  const done = list.filter((m) => m.status.startsWith('COMPLETED')).length;
  const failed = list.filter((m) => m.status === 'FAILED').length;
  const stopped = list.filter((m) => m.status === 'STOPPED').length;
  const days = S.pastDays.map((d) => ({ ...d }));
  for (const m of list) {
    if (!m.endedAt) continue;
    const day = days.find((d) => d.date === m.endedAt!.slice(0, 10));
    if (day) {
      day.rows += m.rowsWritten;
      day.jobs += 1;
    }
  }
  const byTargetType: Record<string, number> = {};
  for (const m of list) byTargetType[m.targetType] = (byTargetType[m.targetType] ?? 0) + 1;
  return {
    total: list.length,
    running: list.filter((m) => ACTIVE.includes(m.status)).length,
    completed: done,
    failed,
    stopped,
    rowsMigrated: list.reduce((n, m) => n + m.rowsWritten, 0) + S.pastDays.reduce((n, d) => n + d.rows, 0),
    successRate: done + failed + stopped ? Math.round((done * 1000) / (done + failed + stopped)) / 10 : 0,
    rowsPerDay: days,
    byTargetType,
    recent: list.slice(0, 5),
  };
});
on('GET', '/migrations', ({ user, q }) => {
  need(user, 'MIGRATION_READ');
  const s = (q('search') ?? '').toLowerCase();
  const engine = q('engine')?.toUpperCase() || null;
  if (engine && !['ORACLE', 'SQLSERVER', 'POSTGRESQL', 'DB2'].includes(engine))
    throw new Problem(400, `Unknown engine '${q('engine')}': use ORACLE, SQLSERVER, POSTGRESQL or DB2`);
  const conn = q('connection') || null;
  return page(
    S.migrations
      .filter(
        (m) =>
          (!engine || m.sourceType === engine || m.targetType === engine) &&
          (!conn || m.sourceConnectionId === conn || m.targetConnectionId === conn),
      )
      .map(summary)
      .filter(
        (m) =>
          (!q('status') || m.status === q('status')) &&
          (!s ||
            [m.name, m.sourceConnectionName, m.targetConnectionName, m.sourceSchema, m.targetSchema].some((v) =>
              v.toLowerCase().includes(s),
            )),
      ),
    q,
  );
});
on('POST', '/migrations/preview', async ({ user, body }) => {
  need(user, 'MIGRATION_READ', 'CONNECTION_USE');
  return preview(body as unknown as PreviewRequest);
});
on('POST', '/migrations', ({ user, body }) => {
  need(user, 'MIGRATION_RUN', 'CONNECTION_USE');
  const r = body as unknown as MigrationRequest;
  const m = createMigration(r, user, r.startNow !== false);
  S.migrations.unshift(m);
  audit(user.username, 'migration-service', 'MIGRATION_CREATE', m.name, 'SUCCESS', `${m.tables.length} tables`);
  if (r.startNow !== false) audit(user.username, 'migration-service', 'MIGRATION_START', m.name);
  return ok(detail(m), 1100, 201);
});
on('GET', '/migrations/:id', ({ user, m }) => {
  need(user, 'MIGRATION_READ');
  return detail(migration(m[1]));
});
on('GET', '/migrations/:id/logs', ({ user, m, q }) => {
  need(user, 'MIGRATION_READ');
  const mig = migration(m[1]);
  tick(mig);
  const after = Number(q('afterId') ?? 0);
  return mig.logs.filter((l) => l.id > after).slice(0, 500);
});
// Start, stop, resume and delete: one migration each, shared by their own routes and the bulk action.
function startOne(mig: SimMigration, user: MockUser): void {
  tick(mig);
  if (ACTIVE.includes(mig.status)) throw new Problem(409, 'The migration is already running');
  checkNoCompare(mig, 'wait for it or stop it');
  beginRun(mig, user, true);
  mig.status = 'QUEUED';
  audit(user.username, 'migration-service', 'MIGRATION_START', mig.name);
}
function stopOne(mig: SimMigration, user: MockUser): void {
  tick(mig);
  if (mig.status !== 'QUEUED' && mig.status !== 'RUNNING')
    throw new Problem(409, `Only a queued or running migration can be stopped (this one is ${mig.status})`);
  mig.status = 'STOPPING';
  mig.stopRequestedAt = now();
  mig.stoppedBy = user.username;
  log(mig, 'WARN', `Stop requested by ${user.username}`);
  audit(user.username, 'migration-service', 'MIGRATION_STOP', mig.name);
}
function resumeOne(mig: SimMigration, user: MockUser): void {
  tick(mig);
  if (mig.status !== 'FAILED' && mig.status !== 'STOPPED')
    throw new Problem(
      409,
      `Only a failed or stopped run can be resumed (this one is ${mig.status}); use start for a fresh run`,
    );
  checkNoCompare(mig, 'wait for it or stop it');
  beginRun(mig, user, false);
  audit(user.username, 'migration-service', 'MIGRATION_RESTART', mig.name);
}
function deleteOne(mig: SimMigration, user: MockUser): void {
  tick(mig);
  if (ACTIVE.includes(mig.status))
    throw new Problem(409, `Stop the migration before deleting it (it is ${mig.status})`);
  checkNoCompare(mig, 'stop it before deleting');
  S.migrations = S.migrations.filter((x) => x.id !== mig.id);
  S.comparisons = comparisonsList().filter((x) => x.migrationId !== mig.id);
  S.schedules = schedulesList().filter((x) => x.migrationId !== mig.id);
  S.runs = runsList().filter((x) => x.migrationId !== mig.id);
  S.watches = watchesList().filter((x) => x.migrationId !== mig.id);
  audit(user.username, 'migration-service', 'MIGRATION_DELETE', mig.name);
}

on('POST', '/migrations/bulk', ({ user, body }) => {
  need(user, 'MIGRATION_RUN');
  const action = String(body['action'] ?? '') as BulkAction;
  const ids = body['ids'];
  const errors: Record<string, string> = {};
  if (!['START', 'RESUME', 'STOP', 'DELETE'].includes(action))
    errors['action'] = 'Choose start, resume, stop or delete';
  if (!Array.isArray(ids) || ids.length < 1 || ids.length > 100) errors['ids'] = 'Choose 1 to 100 migrations';
  if (Object.keys(errors).length) throw invalid(errors);
  if ((action === 'START' || action === 'RESUME') && !permissionsOf(user).includes('CONNECTION_USE'))
    throw new Problem(403, 'Starting or resuming migrations also needs the permission to use connections');
  const run = { START: startOne, RESUME: resumeOne, STOP: stopOne, DELETE: deleteOne }[action];
  const results: BulkItem[] = [...new Set((ids as unknown[]).map(Number))].map((id) => {
    const mig = S.migrations.find((x) => x.id === id);
    if (!mig) return { id, name: null, ok: false, status: null, message: `Migration ${id} was not found` };
    try {
      run(mig, user);
      return { id, name: mig.name, ok: true, status: action === 'DELETE' ? null : mig.status, message: null };
    } catch (e) {
      if (!(e instanceof Problem)) throw e;
      return { id, name: mig.name, ok: false, status: mig.status, message: e.message };
    }
  });
  const succeeded = results.filter((r) => r.ok).length;
  const result: BulkResult = { action, succeeded, failed: results.length - succeeded, results };
  return ok(result, 500);
});
on('POST', '/migrations/:id/start', ({ user, m }) => {
  need(user, 'MIGRATION_RUN', 'CONNECTION_USE');
  const mig = migration(m[1]);
  startOne(mig, user);
  return detail(mig);
});
on('POST', '/migrations/:id/stop', ({ user, m }) => {
  need(user, 'MIGRATION_RUN');
  const mig = migration(m[1]);
  stopOne(mig, user);
  return detail(mig);
});
on('POST', '/migrations/:id/restart', ({ user, m }) => {
  need(user, 'MIGRATION_RUN', 'CONNECTION_USE');
  const mig = migration(m[1]);
  resumeOne(mig, user);
  return detail(mig);
});
on('POST', '/migrations/:id/reset-incremental', ({ user, m, q }) => {
  need(user, 'MIGRATION_RUN');
  const mig = migration(m[1]);
  tick(mig);
  if (ACTIVE.includes(mig.status))
    throw new Problem(409, `Wait until the run has finished (the migration is ${mig.status})`);
  const tableId = q('tableId');
  const chosen = mig.tables.filter((t) => t.incrementalColumn && (!tableId || t.id === Number(tableId)));
  if (!chosen.length)
    throw tableId
      ? new Problem(404, `No incremental table with id ${tableId}`)
      : new Problem(409, 'This migration has no incremental tables');
  for (const t of chosen) t.lastMark = null;
  const one = tableId ? chosen[0].sourceTable : null;
  log(
    mig,
    'INFO',
    `Incremental copy reset by ${user.username}: the next run reads ${one ? 'this table' : 'every incremental table'} from the start`,
    one,
  );
  audit(
    user.username,
    'migration-service',
    'MIGRATION_RESET_INCREMENTAL',
    mig.name,
    'SUCCESS',
    one ?? `${chosen.length} table(s)`,
  );
  return detail(mig);
});
on('DELETE', '/migrations/:id', ({ user, m }) => {
  need(user, 'MIGRATION_RUN');
  const mig = migration(m[1]);
  deleteOne(mig, user);
  return noContent();
});

// Notifications (every signed-in user has their own) and watching
const mine = (user: MockUser) => notificationsList().filter((n) => n.recipient === user.username);
const notificationView = ({ recipient: _r, readAt, ...n }: MockNotification): AppNotification => ({
  ...n,
  read: readAt !== null,
});
function myMessage(user: MockUser, id: string): MockNotification {
  const n = notificationsList().find((x) => x.id === Number(id) && x.recipient === user.username);
  if (!n) throw new Problem(404, `Message ${id} not found`);
  return n;
}
on('GET', '/notifications', ({ user, q }) => {
  const list = mine(user).filter((n) => q('unread') !== 'true' || n.readAt === null);
  return page(list.map(notificationView), q);
});
on('GET', '/notifications/summary', ({ user }) => {
  const list = mine(user);
  return {
    unread: list.filter((n) => n.readAt === null).length,
    latestId: list.reduce<number | null>((max, n) => (max === null || n.id > max ? n.id : max), null),
  };
});
on('POST', '/notifications/:id/read', ({ user, m }) => {
  const n = myMessage(user, m[1]);
  n.readAt ??= iso();
  return notificationView(n);
});
on('POST', '/notifications/read-all', ({ user }) => {
  const unread = mine(user).filter((n) => n.readAt === null);
  for (const n of unread) n.readAt = iso();
  return { read: unread.length };
});
on('DELETE', '/notifications/:id', ({ user, m }) => {
  const n = myMessage(user, m[1]);
  S.notifications = notificationsList().filter((x) => x !== n);
  return noContent();
});
function watchState(mig: SimMigration, user: MockUser) {
  const list = watchesList().filter((w) => w.migrationId === mig.id);
  return { watching: list.some((w) => w.username === user.username), watchers: list.length };
}
on('PUT', '/migrations/:id/watch', ({ user, m }) => {
  need(user, 'MIGRATION_READ');
  const mig = migration(m[1]);
  if (!watchState(mig, user).watching)
    watchesList().push({ migrationId: mig.id, username: user.username, since: iso() });
  return watchState(mig, user);
});
on('DELETE', '/migrations/:id/watch', ({ user, m }) => {
  need(user, 'MIGRATION_READ');
  const mig = migration(m[1]);
  S.watches = watchesList().filter((w) => !(w.migrationId === mig.id && w.username === user.username));
  return watchState(mig, user);
});

// Data compare
on('POST', '/migrations/:id/compare', ({ user, m }) => {
  need(user, 'MIGRATION_RUN', 'CONNECTION_USE');
  const mig = migration(m[1]);
  tick(mig);
  if (ACTIVE.includes(mig.status))
    throw new Problem(409, `Wait until the run has finished: the target changes while the migration is ${mig.status}`);
  if (compareRunning(mig)) throw new Problem(409, 'A data compare of this migration is already running');
  if (!mig.tables.length) throw new Problem(409, 'This migration has no tables to compare');
  const c = startCompare(mig, user.username, false);
  audit(user.username, 'migration-service', 'MIGRATION_COMPARE', mig.name, 'SUCCESS', `${mig.tables.length} tables`);
  return ok(comparisonDetail(mig, c, user), jitter(), 202);
});
on('GET', '/migrations/:id/comparisons', ({ user, m, q }) => {
  need(user, 'MIGRATION_READ');
  const mig = migration(m[1]);
  tick(mig);
  const list = comparesOf(mig)
    .sort((a, b) => b.id - a.id)
    .map((c) => comparisonSummary(mig, c));
  return page(list, q);
});
on('GET', '/migrations/:id/comparisons/:cid', ({ user, m }) => {
  need(user, 'MIGRATION_READ');
  const mig = migration(m[1]);
  tick(mig);
  return comparisonDetail(mig, compareOf(mig, m[2]), user);
});
on('POST', '/migrations/:id/comparisons/:cid/stop', ({ user, m }) => {
  need(user, 'MIGRATION_RUN');
  const mig = migration(m[1]);
  tick(mig);
  const c = compareOf(mig, m[2]);
  const status = playCompare(mig, c).status;
  if (finishedCompare(status)) throw new Problem(409, `This data compare is not running (it is ${status})`);
  if (c.afterRun) throw new Problem(409, `This data compare is part of run ${c.run}; stop the migration to stop it`);
  c.stopAt = now() + 400;
  c.stoppedBy = user.username;
  log(mig, 'WARN', `Data compare stop requested by ${user.username}`);
  audit(user.username, 'migration-service', 'MIGRATION_COMPARE_STOP', mig.name, 'SUCCESS', `comparison ${c.id}`);
  return comparisonDetail(mig, c, user);
});

// Webhooks (INTEGRATION_MANAGE)
on('GET', '/integrations/events', ({ user }) => {
  need(user, 'INTEGRATION_MANAGE');
  return SUBSCRIBABLE.map((type) => ({ type, ...EVENTS[type] }));
});
on('GET', '/integrations/webhooks', ({ user }) => {
  need(user, 'INTEGRATION_MANAGE');
  return [...webhooksList()].sort((a, b) => a.name.localeCompare(b.name) || a.id - b.id).map(webhookView);
});
on('POST', '/integrations/webhooks', ({ user, body }) => {
  need(user, 'INTEGRATION_MANAGE');
  const r = webhookRequest(body, null);
  const at = iso();
  const w: MockWebhook = {
    id: nextId(),
    ...r,
    urlHint: urlHint(r.url),
    secret: newSecret(),
    pausedReason: null,
    failuresInRow: 0,
    lastDeliveryAt: null,
    lastDeliveryStatus: null,
    openDeliveries: 0,
    createdBy: user.username,
    createdAt: at,
    updatedBy: user.username,
    updatedAt: at,
  };
  webhooksList().push(w);
  audit(user.username, 'migration-service', 'WEBHOOK_CREATE', w.name, 'SUCCESS', `${w.kind} ${w.urlHint}`);
  return created({ webhook: webhookView(w), secret: w.secret });
});
on('GET', '/integrations/webhooks/:id', ({ user, m }) => {
  need(user, 'INTEGRATION_MANAGE');
  return webhookView(hookOf(m[1]));
});
on('PUT', '/integrations/webhooks/:id', ({ user, m, body }) => {
  need(user, 'INTEGRATION_MANAGE');
  const w = hookOf(m[1]);
  const r = webhookRequest(body, w);
  if (r.enabled && !w.enabled) {
    w.pausedReason = null;
    w.failuresInRow = 0;
  }
  Object.assign(w, { name: r.name, kind: r.kind, events: r.events, enabled: r.enabled });
  if (r.url) Object.assign(w, { url: r.url, urlHint: urlHint(r.url) });
  Object.assign(w, { updatedBy: user.username, updatedAt: iso() });
  audit(user.username, 'migration-service', 'WEBHOOK_UPDATE', w.name, 'SUCCESS', w.enabled ? 'on' : 'off');
  return webhookView(w);
});
on('DELETE', '/integrations/webhooks/:id', ({ user, m }) => {
  need(user, 'INTEGRATION_MANAGE');
  const w = hookOf(m[1]);
  S.webhooks = webhooksList().filter((x) => x !== w);
  S.deliveries = deliveriesList().filter((d) => d.webhookId !== w.id);
  audit(user.username, 'migration-service', 'WEBHOOK_DELETE', w.name);
  return noContent();
});
on('POST', '/integrations/webhooks/:id/test', ({ user, m }) => {
  need(user, 'INTEGRATION_MANAGE');
  const w = hookOf(m[1]);
  const event: NotifyEvent = {
    type: 'WEBHOOK_TEST',
    title: 'Test message from DataMine',
    message: `Sent by ${user.username} with the test button of the webhook "${w.name}". If you can read this, the webhook works.`,
    m: null,
    run: null,
    at: now(),
  };
  const d = newDelivery(w, event, uuidFrom(nextId()));
  deliveriesList().unshift(d);
  recordAttempt(d, w, receive(w), false);
  audit(user.username, 'migration-service', 'WEBHOOK_TEST', w.name, d.status === 'DELIVERED' ? 'SUCCESS' : 'FAILURE');
  return {
    ok: d.status === 'DELIVERED',
    responseStatus: d.responseStatus,
    error: d.error,
    durationMs: d.durationMs,
    delivery: d,
  };
});
on('POST', '/integrations/webhooks/:id/secret', ({ user, m }) => {
  need(user, 'INTEGRATION_MANAGE');
  const w = hookOf(m[1]);
  w.secret = newSecret();
  audit(user.username, 'migration-service', 'WEBHOOK_SECRET', w.name, 'SUCCESS', 'New signing secret');
  return { secret: w.secret };
});
on('GET', '/integrations/webhooks/:id/deliveries', ({ user, m, q }) => {
  need(user, 'INTEGRATION_MANAGE');
  const w = hookOf(m[1]);
  const status = q('status');
  return page(
    deliveriesList().filter((d) => d.webhookId === w.id && (!status || d.status === status)),
    q,
  );
});
on('POST', '/integrations/webhooks/:id/deliveries/:did/resend', ({ user, m }) => {
  need(user, 'INTEGRATION_MANAGE');
  const w = hookOf(m[1]);
  const d = deliveriesList().find((x) => x.id === Number(m[2]) && x.webhookId === w.id);
  if (!d) throw new Problem(404, `Delivery ${m[2]} not found`);
  if (!w.enabled) throw new Problem(409, 'Switch the webhook on first: it is off');
  if (d.status === 'PENDING' || d.status === 'RETRYING') throw new Problem(409, 'This delivery is still being sent');
  if (d.eventType === 'WEBHOOK_TEST') throw new Problem(409, 'Use the test button to send a new test message');
  const at = now();
  const copy: WebhookDelivery = {
    ...d,
    id: nextId(),
    status: 'PENDING',
    attempts: 0,
    createdAt: iso(at),
    nextAttemptAt: iso(at + 1200),
    lastAttemptAt: null,
    deliveredAt: null,
    responseStatus: null,
    error: null,
    durationMs: null,
  };
  deliveriesList().unshift(copy);
  audit(user.username, 'migration-service', 'WEBHOOK_RESEND', d.title, 'SUCCESS', `Delivery ${d.id} sent again`);
  return ok(copy, jitter(), 202);
});

// ── Login & dispatch ──────────────────────────────────────────
function login(body: Record<string, unknown>): Reply {
  const username = String(body['username'] ?? '')
    .trim()
    .toLowerCase();
  const u = S.users.find((x) => x.username === username);
  // Unlike auth-service, signing in with the built-in password does not ask for a new one: the demo's admin has it,
  // and every visitor would have to change it first. Users made or reset in the demo do have to.
  // As auth-service: after a few wrong passwords, each attempt from here waits twice as long as the one before.
  if (u && (u.waitUntil ?? 0) > now()) {
    const seconds = Math.ceil(((u.waitUntil ?? 0) - now()) / 1000);
    return fail(
      429,
      `Too many wrong passwords. Wait ${describeWait(seconds)} before trying again.`,
      undefined,
      seconds,
    );
  }
  if (!u || u.password !== body['password']) {
    let details = u ? 'Wrong password' : 'Unknown user';
    if (u) {
      u.failed = (u.failed ?? 0) + 1;
      const wait = u.failed >= SIGN_IN_FREE_TRIES ? Math.min(2 ** (u.failed - SIGN_IN_FREE_TRIES), 900) : 0;
      u.waitUntil = now() + wait * 1000;
      if (u.failed > 1) {
        details += `; ${u.failed} in a row from this address${wait ? `; the next attempt waits ${describeWait(wait)}` : ''}`;
      }
    }
    audit(username, 'auth-service', 'LOGIN', null, 'FAILURE', details);
    return fail(401, 'Invalid username or password');
  }
  u.failed = 0;
  u.waitUntil = 0;
  if (!u.enabled) return fail(401, 'This account is disabled. Ask an administrator to enable it.');
  u.lastLoginAt = iso();
  const session: MockSession = {
    id: `demo-${nextId()}-${Math.random().toString(36).slice(2, 8)}`,
    username,
    createdAt: now(),
    lastUsedAt: now(),
    userAgent: typeof navigator === 'undefined' ? null : navigator.userAgent.slice(0, 400) || null,
    address: '127.0.0.1',
  };
  sessionsList().push(session);
  cookie.set(session.id);
  audit(
    username,
    'auth-service',
    'LOGIN',
    null,
    'SUCCESS',
    u.mustChangePassword ? 'Must choose a new password first' : null,
  );
  return tokenReply(u, session, 500);
}

/** "1 second", "40 seconds", "2 minutes": as auth-service words a wait. */
function describeWait(seconds: number): string {
  if (seconds < 60) return seconds === 1 ? '1 second' : `${seconds} seconds`;
  const minutes = Math.ceil(seconds / 60);
  return minutes === 1 ? '1 minute' : `${minutes} minutes`;
}

/** A new token for the session of the "cookie", as long as the session and its user are on. */
function refresh(): Reply {
  const id = cookie.get();
  const session = liveSession(id);
  const u = session && S.users.find((x) => x.username === session.username);
  if (!session || !u || !u.enabled) {
    if (session) endSessions((x) => x.id === session.id);
    cookie.clear();
    return fail(401, id ? 'Your session has ended. Please sign in again.' : 'Please sign in to continue');
  }
  session.lastUsedAt = now();
  return tokenReply(u, session);
}

function logout(): Reply {
  const session = liveSession(cookie.get());
  if (session) {
    endSessions((x) => x.id === session.id);
    audit(session.username, 'auth-service', 'LOGOUT', session.username);
  }
  cookie.clear();
  return noContent();
}

/** The user of a token whose session is on, at the user's token version (as the gateway checks). */
function currentUser(req: HttpRequest<unknown>): { user: MockUser; session: string } | null {
  const token = req.headers.get('Authorization')?.replace(/^Bearer /, '') ?? '';
  const [kind, name64, sid, version] = token.split('.');
  if (kind !== 'mock' || !sid) return null;
  try {
    const name = atob(name64);
    const session = liveSession(sid);
    const u = S.users.find((x) => x.username === name);
    if (!session || session.username !== name || !u || !u.enabled) return null;
    return Number(version) === (u.tokenVersion ?? 0) ? { user: u, session: sid } : null;
  } catch {
    return null;
  }
}

function toReply(result: Reply | Body | Promise<Body>): Reply {
  if (result instanceof Observable) return result as Reply;
  if (result instanceof Promise) {
    return from(result).pipe(
      mergeMap((b) => ok(b, jitter(400, 800))),
      catchError((e: unknown) =>
        e instanceof Problem ? fail(e.status, e.message, e.errors) : fail(500, (e as Error).message),
      ),
    );
  }
  return ok(result);
}

export const mockBackend: HttpInterceptorFn = (req, next) => {
  if (!req.url.startsWith(API)) return next(req);
  seedMigrations();
  seedSchedules();
  seedNotify();
  runDueSchedules();
  sendDueDeliveries();
  const path = req.url.slice(API.length).split('?')[0];
  const body = (req.body ?? {}) as Record<string, unknown>;
  try {
    if (req.method === 'POST' && path === '/auth/login') return login(body);
    if (req.method === 'POST' && path === '/auth/refresh') return refresh();
    if (req.method === 'POST' && path === '/auth/logout') return logout();
    const signedIn = currentUser(req);
    if (!signedIn) return fail(401, 'Your session has expired or is not valid. Please sign in again.');
    const user = signedIn.user;
    me = user.username;
    mySession = signedIn.session;
    // as every service: until the password is the user's own, only who-am-I and changing it
    const own =
      (req.method === 'GET' && path === '/auth/me') || (req.method === 'POST' && path === '/auth/change-password');
    if (user.mustChangePassword && !own) return fail(403, CHOOSE_FIRST);
    for (const [method, re, handler] of routes) {
      const m = re.exec(path);
      if (m && method === req.method) {
        return toReply(handler({ req, m, user, body, q: (name) => req.params.get(name) }));
      }
    }
    return fail(404, `No demo answer for ${req.method} ${path}`);
  } catch (e) {
    if (e instanceof Problem) return fail(e.status, e.message, e.errors);
    console.error('[demo backend]', e);
    return fail(500, (e as Error).message);
  }
};
