// Demo-mode fake backend (npm run start:mock). Answers every /api call in the browser with believable data:
// sample databases, generated rows, schema plans, live-simulated migrations and the admin area.

import { HttpErrorResponse, HttpInterceptorFn, HttpRequest, HttpResponse } from '@angular/common/http';
import { catchError, delay, from, mergeMap, Observable, of, throwError, timer } from 'rxjs';
import { environment } from '../../environments/environment';
import { DEFAULT_CONNECTION_TYPES } from '../core/db-meta';
import {
  ApplyRequest,
  CellValue,
  ColumnMapping,
  ConnectionDto,
  ConnectionRequest,
  DATABASE_TYPES,
  DatabaseType,
  MigrationDetail,
  MigrationRequest,
  MigrationSummary,
  PreviewRequest,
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
  UserProfile,
} from '../core/models';
import {
  applyCase,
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
  MockConnection,
  MockRun,
  MockSchedule,
  MockState,
  MockUser,
  PERMISSION_INFO,
  saveState,
  SimMigration,
  SimTable,
} from './state';
import { compileRule, isoInZone, Rule, upcoming } from './schedule-rules';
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

// ── Replies ────────────────────────────────────────────────────
function ok(body: Body, ms = jitter(), status = 200): Reply {
  saveState(S);
  return of(new HttpResponse<Body>({ status, body })).pipe(delay(ms));
}
const created = (body: Body) => ok(body, jitter(), 201);
const noContent = () => ok(null, jitter(), 204);

const TITLES: Record<number, string> = {
  400: 'Bad Request',
  401: 'Unauthorized',
  403: 'Forbidden',
  404: 'Not Found',
  409: 'Conflict',
  502: 'Bad Gateway',
};
function fail(status: number, detail: string, errors?: Record<string, string>): Reply {
  saveState(S);
  return timer(jitter()).pipe(
    mergeMap(() =>
      throwError(
        () =>
          new HttpErrorResponse({
            status,
            statusText: TITLES[status] ?? 'Error',
            error: { type: 'about:blank', title: TITLES[status] ?? 'Error', status, detail, errors },
          }),
      ),
    ),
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
  };
}
function userDto(u: MockUser) {
  return {
    id: u.id,
    username: u.username,
    fullName: u.fullName,
    email: u.email,
    enabled: u.enabled,
    locked: u.lockedUntil > now(),
    roles: S.roles
      .filter((r) => u.roleIds.includes(r.id))
      .sort((a, b) => a.name.localeCompare(b.name))
      .map((r) => ({ id: r.id, name: r.name, color: r.color })),
    createdAt: u.createdAt,
    lastLoginAt: u.lastLoginAt,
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
    return;
  }
  const lastEnd = Math.max(...m.tables.map((t) => t.startOffset + t.plannedMs));
  if (m.tables.every((t) => t.status === 'COMPLETED' || t.status === 'SKIPPED') && el > lastEnd + 900) {
    const created = m.tables.length;
    if (m.options.includeIndexes || m.options.applyForeignKeys)
      log(m, 'INFO', `Finish: indexes and foreign keys created on ${created} table(s)`);
    if (m.options.resetIdentity) log(m, 'INFO', 'Finish: identity counters moved past the copied ids');
    if (m.options.validateRowCounts) {
      for (const t of m.tables) {
        t.validation = 'MATCH';
        t.targetRowCount = t.targetBefore + (t.rowsInserted ?? t.rowsWritten);
      }
      log(m, 'INFO', `Finish: row counts match on ${m.tables.length} table(s)`);
    }
    const skipped = m.tables.reduce((n, t) => n + t.rowsSkipped, 0);
    m.warnings = skipped ? 1 : 0;
    m.status = skipped ? 'COMPLETED_WITH_WARNINGS' : 'COMPLETED';
    m.endedAt = iso(t0 + lastEnd + 900);
    log(
      m,
      skipped ? 'WARN' : 'INFO',
      `Finished run ${m.run}: ${fmt(m.tables.reduce((n, t) => n + t.rowsWritten, 0))} rows${skipped ? `, ${skipped} skipped` : ''}`,
    );
    audit(m.startedBy, 'migration-service', 'MIGRATION_FINISH', m.name, 'SUCCESS', m.status, t0 + lastEnd + 900);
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
      if (ACTIVE.includes(m.status)) {
        const message = `Run ${m.run} was still going at ${dueText(s.nextRunAt, s.timeZone)}, so this time was skipped`;
        handled(s, 'SKIPPED', message, next);
        runsList().push({ ...newRun(m, 'SCHEDULE', s.owner, null), startedAt: iso(), outcome: 'SKIPPED', message });
        log(m, 'WARN', `Schedule: ${message}`);
        audit(s.owner, 'migration-service', 'SCHEDULE_SKIP', m.name, 'SUCCESS', message);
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
      options: { ...defaults(), loadMode: 'UPSERT', parallelism: 2 },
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
  if (body['currentPassword'] !== user.password) throw invalid({ currentPassword: 'The current password is wrong' });
  user.password = String(body['newPassword']);
  audit(user.username, 'auth-service', 'PASSWORD_CHANGE', user.username);
  return noContent();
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
    lockedUntil: 0,
    theme: null,
    accent: null,
    lastLoginAt: null,
    createdAt: iso(),
  };
  S.users.push(u);
  audit(user.username, 'auth-service', 'USER_CREATE', username);
  return created(userDto(u));
});
on('PUT', '/users/:id', ({ user, m, body }) => {
  need(user, 'USER_MANAGE');
  const u = S.users.find((x) => x.id === Number(m[1]));
  if (!u) throw new Problem(404, 'No such user');
  if (u.id === user.id && body['enabled'] === false) throw new Problem(409, 'You cannot disable yourself');
  Object.assign(u, {
    fullName: body['fullName'],
    email: (body['email'] as string) || null,
    roleIds: body['roleIds'] ?? [],
    enabled: body['enabled'] !== false,
  });
  audit(user.username, 'auth-service', 'USER_UPDATE', u.username);
  return userDto(u);
});
on('POST', '/users/:id/reset-password', ({ user, m, body }) => {
  need(user, 'USER_MANAGE');
  const u = S.users.find((x) => x.id === Number(m[1]));
  if (!u) throw new Problem(404, 'No such user');
  Object.assign(u, { password: String(body['newPassword']), failed: 0, lockedUntil: 0 });
  audit(user.username, 'auth-service', 'USER_PASSWORD_RESET', u.username);
  return noContent();
});
on('DELETE', '/users/:id', ({ user, m }) => {
  need(user, 'USER_MANAGE');
  if (Number(m[1]) === user.id) throw new Problem(409, 'You cannot delete yourself');
  const u = S.users.find((x) => x.id === Number(m[1]));
  S.users = S.users.filter((x) => x.id !== Number(m[1]));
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
  if (!r.system) r.name = String(body['name']).trim().toUpperCase().replace(/\s+/g, '_');
  r.description = (body['description'] as string) || null;
  r.color = String(body['color']);
  if (r.name !== 'ADMIN') r.permissions = (body['permissions'] as string[]) ?? [];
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
  return page(
    S.migrations
      .map(summary)
      .filter((m) => (!q('status') || m.status === q('status')) && (!s || m.name.toLowerCase().includes(s))),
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
on('POST', '/migrations/:id/start', ({ user, m }) => {
  need(user, 'MIGRATION_RUN', 'CONNECTION_USE');
  const mig = migration(m[1]);
  tick(mig);
  if (ACTIVE.includes(mig.status)) throw new Problem(409, 'The migration is already running');
  beginRun(mig, user, true);
  mig.status = 'QUEUED';
  audit(user.username, 'migration-service', 'MIGRATION_START', mig.name);
  return detail(mig);
});
on('POST', '/migrations/:id/stop', ({ user, m }) => {
  need(user, 'MIGRATION_RUN');
  const mig = migration(m[1]);
  tick(mig);
  if (!ACTIVE.includes(mig.status)) throw new Problem(409, 'The migration is not running');
  mig.status = 'STOPPING';
  mig.stopRequestedAt = now();
  log(mig, 'WARN', `Stop requested by ${user.username}`);
  audit(user.username, 'migration-service', 'MIGRATION_STOP', mig.name);
  return detail(mig);
});
on('POST', '/migrations/:id/restart', ({ user, m }) => {
  need(user, 'MIGRATION_RUN', 'CONNECTION_USE');
  const mig = migration(m[1]);
  tick(mig);
  if (mig.status !== 'FAILED' && mig.status !== 'STOPPED')
    throw new Problem(409, 'Only a failed or stopped migration can be resumed');
  beginRun(mig, user, false);
  audit(user.username, 'migration-service', 'MIGRATION_RESTART', mig.name);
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
  tick(mig);
  if (ACTIVE.includes(mig.status)) throw new Problem(409, 'Stop the migration before deleting it');
  S.migrations = S.migrations.filter((x) => x.id !== mig.id);
  S.schedules = schedulesList().filter((x) => x.migrationId !== mig.id);
  S.runs = runsList().filter((x) => x.migrationId !== mig.id);
  audit(user.username, 'migration-service', 'MIGRATION_DELETE', mig.name);
  return noContent();
});

// ── Login & dispatch ──────────────────────────────────────────
function login(body: Record<string, unknown>): Reply {
  const username = String(body['username'] ?? '')
    .trim()
    .toLowerCase();
  const u = S.users.find((x) => x.username === username);
  if (u && u.lockedUntil > now()) {
    audit(username, 'auth-service', 'LOGIN', null, 'FAILURE', 'Locked');
    return fail(
      401,
      `Too many failed sign-in attempts. Try again in ${Math.ceil((u.lockedUntil - now()) / 60000)} minutes.`,
    );
  }
  if (!u || u.password !== body['password']) {
    if (u && ++u.failed >= 5) u.lockedUntil = now() + 15 * 60000;
    audit(username, 'auth-service', 'LOGIN', null, 'FAILURE', 'Invalid username or password');
    return fail(401, 'Invalid username or password');
  }
  if (!u.enabled) return fail(401, 'This account is disabled. Ask an administrator to enable it.');
  u.failed = 0;
  u.lastLoginAt = iso();
  audit(username, 'auth-service', 'LOGIN', null);
  return ok({ accessToken: `mock.${btoa(username)}`, tokenType: 'Bearer', expiresIn: 28800, user: profile(u) }, 500);
}

function currentUser(req: HttpRequest<unknown>): MockUser | null {
  const token = req.headers.get('Authorization')?.replace(/^Bearer /, '') ?? '';
  if (!token.startsWith('mock.')) return null;
  try {
    const name = atob(token.slice(5));
    const u = S.users.find((x) => x.username === name);
    return u && u.enabled ? u : null;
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
  runDueSchedules();
  const path = req.url.slice(API.length).split('?')[0];
  const body = (req.body ?? {}) as Record<string, unknown>;
  try {
    if (req.method === 'POST' && path === '/auth/login') return login(body);
    const user = currentUser(req);
    if (!user) return fail(401, 'Sign in first');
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
