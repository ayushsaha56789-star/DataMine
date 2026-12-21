import { HttpClient, HttpContext, HttpParams } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { Observable } from 'rxjs';
import { environment } from '../../environments/environment';
import {
  AdminStats,
  ApplyRequest,
  ApplyResult,
  AppNotification,
  AuditEventDto,
  AuditQuery,
  BulkAction,
  BulkResult,
  ComparisonDetail,
  ComparisonSummary,
  ConnectionDto,
  ConnectionRequest,
  ConnectionStats,
  ConnectionTypeInfo,
  DatabaseType,
  DeliveryStatus,
  EncryptionStatus,
  EndedSessions,
  DialectInfo,
  EventTypeInfo,
  MappingRuleDto,
  MappingRuleRequest,
  MigrationDetail,
  MigrationLog,
  MigrationRequest,
  MigrationStats,
  MigrationSummary,
  NotificationSummary,
  Page,
  PermissionDto,
  PreviewData,
  PreviewRequest,
  QueryHistoryEntry,
  QueryRequest,
  QueryResult,
  ReEncryption,
  RetentionRun,
  RetentionStatus,
  RoleDto,
  RoleRequest,
  RunRecord,
  SavedQuery,
  SavedQueryRequest,
  Schedule,
  ScheduleItem,
  SchedulePreview,
  ScheduleRequest,
  SessionInfo,
  SyncPlan,
  SyncRequest,
  SyncRun,
  SystemHealth,
  TableDetail,
  TableSummary,
  TestResult,
  TransformPreview,
  TransformType,
  UserCreate,
  UserDto,
  UserUpdate,
  WatchState,
  Webhook,
  WebhookCreated,
  WebhookDelivery,
  WebhookRequest,
  WebhookTestResult,
} from './models';

type Params = Record<string, string | number | boolean | null | undefined>;

function toParams(p: Params = {}): HttpParams {
  let params = new HttpParams();
  for (const [k, v] of Object.entries(p)) {
    if (v !== null && v !== undefined && v !== '') params = params.set(k, String(v));
  }
  return params;
}

interface Opts {
  context?: HttpContext;
}

@Injectable({ providedIn: 'root' })
export class ConnectionsApi {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiBase}/connections`;

  types(o: Opts = {}): Observable<ConnectionTypeInfo[]> {
    return this.http.get<ConnectionTypeInfo[]>(`${this.base}/types`, o);
  }
  list(p: { search?: string; type?: string; environment?: string } = {}, o: Opts = {}): Observable<ConnectionDto[]> {
    return this.http.get<ConnectionDto[]>(this.base, { params: toParams(p), ...o });
  }
  get(id: string): Observable<ConnectionDto> {
    return this.http.get<ConnectionDto>(`${this.base}/${id}`);
  }
  create(req: ConnectionRequest): Observable<ConnectionDto> {
    return this.http.post<ConnectionDto>(this.base, req);
  }
  update(id: string, req: ConnectionRequest): Observable<ConnectionDto> {
    return this.http.put<ConnectionDto>(`${this.base}/${id}`, req);
  }
  delete(id: string): Observable<void> {
    return this.http.delete<void>(`${this.base}/${id}`);
  }
  testDraft(req: ConnectionRequest, connectionId?: string | null, o: Opts = {}): Observable<TestResult> {
    return this.http.post<TestResult>(`${this.base}/test`, req, { params: toParams({ connectionId }), ...o });
  }
  test(id: string, o: Opts = {}): Observable<TestResult> {
    return this.http.post<TestResult>(`${this.base}/${id}/test`, {}, o);
  }
  schemas(id: string, includeSystem = false): Observable<string[]> {
    return this.http.get<string[]>(`${this.base}/${id}/schemas`, { params: toParams({ includeSystem }) });
  }
  tables(id: string, schema: string): Observable<TableSummary[]> {
    return this.http.get<TableSummary[]>(`${this.base}/${id}/tables`, { params: toParams({ schema }) });
  }
  tableDetail(id: string, schema: string, table: string): Observable<TableDetail> {
    return this.http.get<TableDetail>(`${this.base}/${id}/tables/detail`, { params: toParams({ schema, table }) });
  }
  preview(id: string, schema: string, table: string, limit = 50): Observable<PreviewData> {
    return this.http.get<PreviewData>(`${this.base}/${id}/tables/preview`, {
      params: toParams({ schema, table, limit }),
    });
  }
  count(id: string, schema: string, table: string): Observable<{ rows: number }> {
    return this.http.get<{ rows: number }>(`${this.base}/${id}/tables/count`, { params: toParams({ schema, table }) });
  }
  stats(o: Opts = {}): Observable<ConnectionStats> {
    return this.http.get<ConnectionStats>(`${this.base}/stats`, o);
  }
}

/** The SQL workspace: read-only queries (QUERY_RUN with CONNECTION_USE), history and saved queries. */
@Injectable({ providedIn: 'root' })
export class QueryApi {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiBase}/queries`;

  run(connectionId: string, req: QueryRequest, o: Opts = {}): Observable<QueryResult> {
    return this.http.post<QueryResult>(`${environment.apiBase}/connections/${connectionId}/query`, req, o);
  }
  stop(runId: string, o: Opts = {}): Observable<void> {
    return this.http.post<void>(`${this.base}/running/${runId}/stop`, {}, o);
  }
  history(limit = 100, o: Opts = {}): Observable<QueryHistoryEntry[]> {
    return this.http.get<QueryHistoryEntry[]>(`${this.base}/history`, { params: toParams({ limit }), ...o });
  }
  clearHistory(): Observable<void> {
    return this.http.delete<void>(`${this.base}/history`);
  }
  saved(o: Opts = {}): Observable<SavedQuery[]> {
    return this.http.get<SavedQuery[]>(`${this.base}/saved`, o);
  }
  save(req: SavedQueryRequest, o: Opts = {}): Observable<SavedQuery> {
    return this.http.post<SavedQuery>(`${this.base}/saved`, req, o);
  }
  update(id: number, req: SavedQueryRequest, o: Opts = {}): Observable<SavedQuery> {
    return this.http.put<SavedQuery>(`${this.base}/saved/${id}`, req, o);
  }
  deleteSaved(id: number): Observable<void> {
    return this.http.delete<void>(`${this.base}/saved/${id}`);
  }
}

@Injectable({ providedIn: 'root' })
export class SchemaApi {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiBase}/schema`;

  dialects(o: Opts = {}): Observable<DialectInfo[]> {
    return this.http.get<DialectInfo[]>(`${this.base}/dialects`, o);
  }
  typeMappings(source: DatabaseType, target: DatabaseType): Observable<import('./models').TypeMappingRow[]> {
    return this.http.get<import('./models').TypeMappingRow[]>(`${this.base}/type-mappings`, {
      params: toParams({ source, target }),
    });
  }
  rules(): Observable<MappingRuleDto[]> {
    return this.http.get<MappingRuleDto[]>(`${this.base}/mapping-rules`);
  }
  createRule(r: MappingRuleRequest): Observable<MappingRuleDto> {
    return this.http.post<MappingRuleDto>(`${this.base}/mapping-rules`, r);
  }
  deleteRule(id: number): Observable<void> {
    return this.http.delete<void>(`${this.base}/mapping-rules/${id}`);
  }
  plan(req: SyncRequest): Observable<SyncPlan> {
    return this.http.post<SyncPlan>(`${this.base}/plan`, req);
  }
  apply(req: ApplyRequest): Observable<ApplyResult> {
    return this.http.post<ApplyResult>(`${this.base}/apply`, req);
  }
  history(page = 0, size = 20, o: Opts = {}): Observable<Page<SyncRun>> {
    return this.http.get<Page<SyncRun>>(`${this.base}/history`, { params: toParams({ page, size }), ...o });
  }
  historyDetail(id: number): Observable<SyncRun> {
    return this.http.get<SyncRun>(`${this.base}/history/${id}`);
  }
}

@Injectable({ providedIn: 'root' })
export class MigrationsApi {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiBase}/migrations`;

  /** `engine` and `connection` match either side of a migration. */
  list(
    p: {
      status?: string;
      search?: string;
      engine?: DatabaseType;
      connection?: string;
      page?: number;
      size?: number;
    } = {},
    o: Opts = {},
  ): Observable<Page<MigrationSummary>> {
    return this.http.get<Page<MigrationSummary>>(this.base, { params: toParams(p), ...o });
  }
  /** One action on several migrations, each as through its own button, with a result per migration. */
  bulk(action: BulkAction, ids: number[]): Observable<BulkResult> {
    return this.http.post<BulkResult>(`${this.base}/bulk`, { action, ids });
  }
  get(id: number | string, o: Opts = {}): Observable<MigrationDetail> {
    return this.http.get<MigrationDetail>(`${this.base}/${id}`, o);
  }
  create(req: MigrationRequest): Observable<MigrationDetail> {
    return this.http.post<MigrationDetail>(this.base, req);
  }
  start(id: number): Observable<MigrationDetail> {
    return this.http.post<MigrationDetail>(`${this.base}/${id}/start`, {});
  }
  stop(id: number): Observable<MigrationDetail> {
    return this.http.post<MigrationDetail>(`${this.base}/${id}/stop`, {});
  }
  restart(id: number): Observable<MigrationDetail> {
    return this.http.post<MigrationDetail>(`${this.base}/${id}/restart`, {});
  }
  /** The next run of the incremental tables (or of the one given) reads every row again. */
  resetIncremental(id: number, tableId?: number): Observable<MigrationDetail> {
    return this.http.post<MigrationDetail>(
      `${this.base}/${id}/reset-incremental`,
      {},
      { params: toParams({ tableId }) },
    );
  }
  delete(id: number): Observable<void> {
    return this.http.delete<void>(`${this.base}/${id}`);
  }
  logs(id: number, afterId = 0, o: Opts = {}): Observable<MigrationLog[]> {
    return this.http.get<MigrationLog[]>(`${this.base}/${id}/logs`, { params: toParams({ afterId }), ...o });
  }
  /** The run history, newest first (scheduled times that were skipped or did not start included). */
  runs(id: number, p: { page?: number; size?: number } = {}, o: Opts = {}): Observable<Page<RunRecord>> {
    return this.http.get<Page<RunRecord>>(`${this.base}/${id}/runs`, { params: toParams(p), ...o });
  }
  schedules(o: Opts = {}): Observable<ScheduleItem[]> {
    return this.http.get<ScheduleItem[]>(`${this.base}/schedules`, o);
  }
  /** Checks a rule and gives its next times; a 400 names the fields that are wrong. */
  previewSchedule(req: ScheduleRequest, o: Opts = {}): Observable<SchedulePreview> {
    return this.http.post<SchedulePreview>(`${this.base}/schedules/preview`, req, o);
  }
  /** Adds or changes the schedule; whoever saves it becomes its owner. */
  saveSchedule(id: number, req: ScheduleRequest): Observable<Schedule> {
    return this.http.put<Schedule>(`${this.base}/${id}/schedule`, req);
  }
  deleteSchedule(id: number): Observable<void> {
    return this.http.delete<void>(`${this.base}/${id}/schedule`);
  }
  watch(id: number): Observable<WatchState> {
    return this.http.put<WatchState>(`${this.base}/${id}/watch`, {});
  }
  unwatch(id: number): Observable<WatchState> {
    return this.http.delete<WatchState>(`${this.base}/${id}/watch`);
  }
  /** Starts a data compare in the background (202); follow it with {@link comparison}. */
  compare(id: number): Observable<ComparisonDetail> {
    return this.http.post<ComparisonDetail>(`${this.base}/${id}/compare`, {});
  }
  /** The data compares, newest first (the last 20 are kept). */
  comparisons(id: number, p: { page?: number; size?: number } = {}, o: Opts = {}): Observable<Page<ComparisonSummary>> {
    return this.http.get<Page<ComparisonSummary>>(`${this.base}/${id}/comparisons`, { params: toParams(p), ...o });
  }
  comparison(id: number, comparisonId: number, o: Opts = {}): Observable<ComparisonDetail> {
    return this.http.get<ComparisonDetail>(`${this.base}/${id}/comparisons/${comparisonId}`, o);
  }
  stopComparison(id: number, comparisonId: number): Observable<ComparisonDetail> {
    return this.http.post<ComparisonDetail>(`${this.base}/${id}/comparisons/${comparisonId}/stop`, {});
  }
  stats(o: Opts = {}): Observable<MigrationStats> {
    return this.http.get<MigrationStats>(`${this.base}/stats`, o);
  }
  transforms(o: Opts = {}): Observable<TransformType[]> {
    return this.http.get<TransformType[]>(`${this.base}/transforms`, o);
  }
  preview(req: PreviewRequest, o: Opts = {}): Observable<TransformPreview> {
    return this.http.post<TransformPreview>(`${this.base}/preview`, req, o);
  }
}

@Injectable({ providedIn: 'root' })
export class AdminApi {
  private readonly http = inject(HttpClient);
  private readonly api = environment.apiBase;

  users(p: { search?: string; page?: number; size?: number } = {}): Observable<Page<UserDto>> {
    return this.http.get<Page<UserDto>>(`${this.api}/users`, { params: toParams(p) });
  }
  createUser(u: UserCreate): Observable<UserDto> {
    return this.http.post<UserDto>(`${this.api}/users`, u);
  }
  updateUser(id: number, u: UserUpdate): Observable<UserDto> {
    return this.http.put<UserDto>(`${this.api}/users/${id}`, u);
  }
  resetPassword(id: number, newPassword: string): Observable<void> {
    return this.http.post<void>(`${this.api}/users/${id}/reset-password`, { newPassword });
  }
  deleteUser(id: number): Observable<void> {
    return this.http.delete<void>(`${this.api}/users/${id}`);
  }
  /** Signs the user out everywhere: their sessions end. */
  endUserSessions(id: number): Observable<EndedSessions> {
    return this.http.delete<EndedSessions>(`${this.api}/users/${id}/sessions`);
  }
  permissions(): Observable<PermissionDto[]> {
    return this.http.get<PermissionDto[]>(`${this.api}/permissions`);
  }
  roles(o: Opts = {}): Observable<RoleDto[]> {
    return this.http.get<RoleDto[]>(`${this.api}/roles`, o);
  }
  createRole(r: RoleRequest): Observable<RoleDto> {
    return this.http.post<RoleDto>(`${this.api}/roles`, r);
  }
  updateRole(id: number, r: RoleRequest): Observable<RoleDto> {
    return this.http.put<RoleDto>(`${this.api}/roles/${id}`, r);
  }
  deleteRole(id: number): Observable<void> {
    return this.http.delete<void>(`${this.api}/roles/${id}`);
  }
  audit(q: AuditQuery = {}): Observable<Page<AuditEventDto>> {
    return this.http.get<Page<AuditEventDto>>(`${this.api}/audit`, { params: toParams({ ...q }) });
  }
  stats(o: Opts = {}): Observable<AdminStats> {
    return this.http.get<AdminStats>(`${this.api}/admin/stats`, o);
  }
}

/** Where the signed-in user is signed in. */
@Injectable({ providedIn: 'root' })
export class SessionsApi {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiBase}/auth/sessions`;

  list(o: Opts = {}): Observable<SessionInfo[]> {
    return this.http.get<SessionInfo[]>(this.base, o);
  }
  end(id: string): Observable<void> {
    return this.http.delete<void>(`${this.base}/${encodeURIComponent(id)}`);
  }
  /** Every session but this browser's. */
  endOthers(): Observable<EndedSessions> {
    return this.http.delete<EndedSessions>(this.base);
  }
}

/** The signed-in user's messages (the bell). */
@Injectable({ providedIn: 'root' })
export class NotificationsApi {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiBase}/notifications`;

  list(p: { unread?: boolean; page?: number; size?: number } = {}, o: Opts = {}): Observable<Page<AppNotification>> {
    return this.http.get<Page<AppNotification>>(this.base, { params: toParams(p), ...o });
  }
  summary(o: Opts = {}): Observable<NotificationSummary> {
    return this.http.get<NotificationSummary>(`${this.base}/summary`, o);
  }
  read(id: number): Observable<AppNotification> {
    return this.http.post<AppNotification>(`${this.base}/${id}/read`, {});
  }
  readAll(): Observable<{ read: number }> {
    return this.http.post<{ read: number }>(`${this.base}/read-all`, {});
  }
  remove(id: number): Observable<void> {
    return this.http.delete<void>(`${this.base}/${id}`);
  }
}

/** Webhooks to Slack, Microsoft Teams or any address that takes JSON (INTEGRATION_MANAGE). */
@Injectable({ providedIn: 'root' })
export class IntegrationsApi {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiBase}/integrations`;

  events(o: Opts = {}): Observable<EventTypeInfo[]> {
    return this.http.get<EventTypeInfo[]>(`${this.base}/events`, o);
  }
  list(o: Opts = {}): Observable<Webhook[]> {
    return this.http.get<Webhook[]>(`${this.base}/webhooks`, o);
  }
  get(id: number): Observable<Webhook> {
    return this.http.get<Webhook>(`${this.base}/webhooks/${id}`);
  }
  create(req: WebhookRequest): Observable<WebhookCreated> {
    return this.http.post<WebhookCreated>(`${this.base}/webhooks`, req);
  }
  update(id: number, req: WebhookRequest): Observable<Webhook> {
    return this.http.put<Webhook>(`${this.base}/webhooks/${id}`, req);
  }
  delete(id: number): Observable<void> {
    return this.http.delete<void>(`${this.base}/webhooks/${id}`);
  }
  test(id: number): Observable<WebhookTestResult> {
    return this.http.post<WebhookTestResult>(`${this.base}/webhooks/${id}/test`, {});
  }
  regenerateSecret(id: number): Observable<{ secret: string }> {
    return this.http.post<{ secret: string }>(`${this.base}/webhooks/${id}/secret`, {});
  }
  deliveries(
    id: number,
    p: { status?: DeliveryStatus | null; page?: number; size?: number } = {},
    o: Opts = {},
  ): Observable<Page<WebhookDelivery>> {
    return this.http.get<Page<WebhookDelivery>>(`${this.base}/webhooks/${id}/deliveries`, {
      params: toParams(p),
      ...o,
    });
  }
  resend(id: number, deliveryId: number): Observable<WebhookDelivery> {
    return this.http.post<WebhookDelivery>(`${this.base}/webhooks/${id}/deliveries/${deliveryId}/resend`, {});
  }
}

@Injectable({ providedIn: 'root' })
export class SystemApi {
  private readonly http = inject(HttpClient);
  health(o: Opts = {}): Observable<SystemHealth> {
    return this.http.get<SystemHealth>(`${environment.apiBase}/system/health`, o);
  }
  /** Saved database passwords (connection-service) or webhook addresses and secrets (migration-service). */
  encryption(of: EncryptedValues, o: Opts = {}): Observable<EncryptionStatus> {
    return this.http.get<EncryptionStatus>(`${environment.apiBase}/${ENCRYPTION_PATHS[of]}`, o);
  }
  /** Encrypts again, with the current key, every value on an older one. */
  reencrypt(of: EncryptedValues): Observable<ReEncryption> {
    return this.http.post<ReEncryption>(`${environment.apiBase}/${ENCRYPTION_PATHS[of]}/re-encrypt`, {});
  }
  /** What a service keeps, how long, and its last clean-up. */
  retention(of: RetentionService, o: Opts = {}): Observable<RetentionStatus> {
    return this.http.get<RetentionStatus>(`${environment.apiBase}/${of}/retention`, o);
  }
  /** Archives, then removes, a service's records older than their setting allows. */
  cleanUp(of: RetentionService): Observable<RetentionRun> {
    return this.http.post<RetentionRun>(`${environment.apiBase}/${of}/retention/run`, {});
  }
}

/** The services that keep records, by the start of their API's path. */
export type RetentionService = 'auth' | 'connections' | 'schema' | 'migrations';

export type EncryptedValues = 'connections' | 'webhooks';

const ENCRYPTION_PATHS: Record<EncryptedValues, string> = {
  connections: 'connections/encryption',
  webhooks: 'integrations/encryption',
};
