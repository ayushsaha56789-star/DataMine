import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  computed,
  effect,
  inject,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ConnectionsApi, QueryApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { copyText, downloadText, problemMessage } from '../../core/format';
import {
  CellValue,
  ColumnInfo,
  ConnectionDto,
  QueryHistoryEntry,
  QueryOutcome,
  QueryResult,
  SavedQuery,
  TableSummary,
} from '../../core/models';
import { cellString, quoteIdent, toCsv, toTsv } from '../../core/sql-text';
import { RecentService } from '../../core/recent.service';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { AgoPipe, AutofocusDirective, NumPipe } from '../../shared/directives';
import { Drawer } from '../../shared/overlays';
import { PageArt } from '../../shared/page-art';
import { DbBadge, EmptyState, Icon } from '../../shared/ui';
import { Completion, SqlEditor } from './sql-editor';

type Tab = 'results' | 'history' | 'saved';

/** A result with what produced it. */
interface Ran extends QueryResult {
  sql: string;
  connectionName: string;
  schema: string | null;
}

type ErrorKind = 'readonly' | 'invalid' | 'stopped' | 'timeout' | 'busy' | 'unreachable' | 'error';

interface RunError {
  message: string;
  kind: ErrorKind;
  sql: string;
}

const ERROR_META: Record<ErrorKind, { title: string; icon: string; tone: 'warning' | 'danger' | 'info' }> = {
  readonly: { title: 'Only reading is allowed here', icon: 'lock', tone: 'warning' },
  invalid: { title: 'The query was not sent', icon: 'rule', tone: 'warning' },
  stopped: { title: 'Stopped', icon: 'stop_circle', tone: 'info' },
  timeout: { title: 'The query took too long', icon: 'timer_off', tone: 'warning' },
  busy: { title: 'Too many queries at once', icon: 'hourglass_top', tone: 'info' },
  unreachable: { title: 'The database could not be reached', icon: 'cloud_off', tone: 'danger' },
  error: { title: 'The database answered with an error', icon: 'error', tone: 'danger' },
};

/** What went wrong, from the status and the server's message (see QueryService and ReadOnlySql). */
function errorKind(status: number, message: string): ErrorKind {
  if (status === 409 && message === 'The query was stopped') return 'stopped';
  if (status === 504) return 'timeout';
  if (status === 429) return 'busy';
  if (status === 502) return 'unreachable';
  if (status === 400 && message.startsWith('Only queries that read')) return 'readonly';
  if (status === 400 && /^(Run one statement|The query has |Type a query)/.test(message)) return 'invalid';
  return 'error';
}

interface SaveForm {
  id: number | null;
  name: string;
  description: string;
  shared: boolean;
  attach: boolean;
}

const DRAFT_KEY = 'dm.sql.draft';
const PLACE_KEY = 'dm.sql.place';
const LIMIT_KEY = 'dm.sql.limit';
const PAGE = 500;

const OUTCOME_META: Record<QueryOutcome, { label: string; icon: string; tone: string }> = {
  SUCCESS: { label: 'Ran', icon: 'check_circle', tone: 'success' },
  FAILED: { label: 'Error', icon: 'error', tone: 'danger' },
  REFUSED: { label: 'Refused', icon: 'block', tone: 'warning' },
  STOPPED: { label: 'Stopped', icon: 'stop_circle', tone: 'muted' },
  TIMEOUT: { label: 'Timed out', icon: 'timer_off', tone: 'danger' },
};

function newRunId(): string {
  const c = globalThis.crypto as Crypto | undefined;
  if (c?.randomUUID) return c.randomUUID();
  return 'r' + Date.now().toString(36) + '-' + Math.random().toString(36).slice(2, 12);
}

/**
 * The SQL workspace: read-only queries on any connection, with an object browser, completion, a results grid
 * (sort, filter, CSV), history and saved queries. The server runs one statement at a time, in a read-only
 * transaction that is rolled back, with a time limit, and records every query in the audit trail.
 */
@Component({
  selector: 'dm-sql-workspace',
  imports: [PageArt, RouterLink, Icon, DbBadge, EmptyState, NumPipe, AgoPipe, AutofocusDirective, Drawer, SqlEditor],
  templateUrl: './sql-workspace.html',
  styleUrl: './sql-workspace.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { '(document:keydown)': 'globalKey($event)' },
})
export class SqlWorkspacePage {
  protected readonly auth = inject(AuthService);
  private readonly connectionsApi = inject(ConnectionsApi);
  private readonly api = inject(QueryApi);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly recent = inject(RecentService);

  protected readonly editor = viewChild.required(SqlEditor);
  protected readonly outcomeMeta = OUTCOME_META;
  protected readonly errorMeta = ERROR_META;
  protected readonly limits = [100, 1000, 5000, 10000];
  protected readonly isMac = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform);

  // where queries run
  protected readonly connections = signal<ConnectionDto[] | null>(null);
  protected readonly connectionId = signal<string | null>(null);
  protected readonly schemas = signal<string[] | null>(null);
  protected readonly schema = signal<string | null>(null);
  protected readonly tables = signal<TableSummary[] | null>(null);
  protected readonly tableFilter = signal('');
  protected readonly expanded = signal<string | null>(null);
  protected readonly columns = signal<Record<string, ColumnInfo[]>>({});
  protected readonly loadError = signal<string | null>(null);
  protected readonly limit = signal(Number(localStorage.getItem(LIMIT_KEY)) || 1000);

  // the editor and runs
  protected readonly sql = signal(localStorage.getItem(DRAFT_KEY) ?? '');
  protected readonly running = signal<{ runId: string; started: number; stopping: boolean } | null>(null);
  protected readonly elapsed = signal(0);
  protected readonly result = signal<Ran | null>(null);
  protected readonly error = signal<RunError | null>(null);
  protected readonly tab = signal<Tab>('results');

  // the results grid
  protected readonly filter = signal('');
  protected readonly sort = signal<{ col: number; dir: 1 | -1 } | null>(null);
  protected readonly shown = signal(PAGE);
  protected readonly picked = signal<{ row: number; col: number } | null>(null);

  // history and saved queries
  protected readonly history = signal<QueryHistoryEntry[] | null>(null);
  protected readonly saved = signal<SavedQuery[] | null>(null);
  protected readonly savedFilter = signal('');
  protected readonly openedSaved = signal<SavedQuery | null>(null);
  protected readonly saveForm = signal<SaveForm | null>(null);
  protected readonly saving = signal(false);
  protected readonly saveError = signal<string | null>(null);

  protected readonly connection = computed(() => this.connections()?.find((c) => c.id === this.connectionId()) ?? null);
  protected readonly engine = computed(() => this.connection()?.type ?? null);
  protected readonly filteredTables = computed(() => {
    const q = this.tableFilter().trim().toLowerCase();
    return (this.tables() ?? []).filter((t) => !q || t.name.toLowerCase().includes(q));
  });
  protected readonly target = computed(() => this.editor().target());
  protected readonly runLabel = computed(() => {
    const t = this.target();
    if (t.kind === 'selection') return 'Run selection';
    if (t.count > 1) return `Run statement (line ${t.fromLine})`;
    return 'Run';
  });

  /** Tables, views and the columns of tables the query names, for completion. */
  protected readonly completions = computed<Completion[]>(() => {
    const schema = this.schema()?.toLowerCase();
    const engine = this.engine();
    const out: Completion[] = (this.tables() ?? []).map((t) => ({
      label: t.name,
      insert: quoteIdent(engine, t.name),
      kind: t.type === 'VIEW' ? 'view' : 'table',
      detail: t.type === 'VIEW' ? 'view' : 'table',
      parent: schema,
    }));
    for (const [table, cols] of Object.entries(this.columns())) {
      for (const c of cols) {
        out.push({
          label: c.name,
          insert: quoteIdent(engine, c.name),
          kind: 'column',
          detail: c.displayType,
          parent: table.toLowerCase(),
        });
      }
    }
    return out;
  });

  protected readonly rows = computed(() => {
    const r = this.result();
    if (!r) return [];
    const q = this.filter().trim().toLowerCase();
    let rows = r.rows.map((cells, i) => ({ cells, n: i + 1 }));
    if (q) rows = rows.filter((row) => row.cells.some((v) => cellString(v).toLowerCase().includes(q)));
    const s = this.sort();
    if (s) {
      const numeric = r.columns[s.col]?.numeric;
      rows = [...rows].sort((a, b) => s.dir * compare(a.cells[s.col], b.cells[s.col], numeric));
    }
    return rows;
  });
  protected readonly visibleRows = computed(() => this.rows().slice(0, this.shown()));
  protected readonly visibleSaved = computed(() => {
    const q = this.savedFilter().trim().toLowerCase();
    return (this.saved() ?? []).filter(
      (s) =>
        !q ||
        s.name.toLowerCase().includes(q) ||
        (s.description ?? '').toLowerCase().includes(q) ||
        s.sql.toLowerCase().includes(q),
    );
  });

  private timer: ReturnType<typeof setInterval> | null = null;
  private columnsWanted = new Set<string>();
  private mentionTimer: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    const q = this.route.snapshot.queryParamMap;
    const place = this.readPlace();
    const savedId = Number(q.get('saved')) || null;
    this.connectionsApi.list({}, { context: silent() }).subscribe({
      next: (list) => {
        this.connections.set(list);
        const start = () => {
          const wanted = q.get('connection') ?? place.connection;
          const pick = list.find((c) => c.id === wanted) ?? (list.length === 1 ? list[0] : null);
          if (pick)
            this.pickConnection(
              pick.id,
              q.get('schema') ?? (wanted === place.connection ? place.schema : null),
              q.get('table'),
            );
        };
        if (savedId) this.openSavedById(savedId, start);
        else start();
      },
      error: (e) => {
        this.connections.set([]);
        this.loadError.set(problemMessage(e, 'Could not load connections'));
      },
    });

    // the draft survives reloads
    effect(() => {
      const v = this.sql();
      localStorage.setItem(DRAFT_KEY, v);
      untracked(() => this.loadColumnsMentioned(v));
    });
    inject(DestroyRef).onDestroy(() => {
      this.stopTimer();
      if (this.mentionTimer) clearTimeout(this.mentionTimer);
    });
  }

  // ------------------------------------------------------------------ connection, schema, objects

  pickConnection(id: string, schema?: string | null, table?: string | null): void {
    if (this.connectionId() === id && !schema && !table) return;
    this.connectionId.set(id);
    this.schemas.set(null);
    this.schema.set(null);
    this.tables.set(null);
    this.columns.set({});
    this.columnsWanted.clear();
    this.expanded.set(null);
    this.loadError.set(null);
    this.connectionsApi.schemas(id).subscribe({
      next: (list) => {
        if (this.connectionId() !== id) return;
        this.schemas.set(list);
        const want = schema ?? this.connection()?.defaultSchema;
        const match = want && list.find((s) => s.toLowerCase() === want.toLowerCase());
        const pick = match || (list.length === 1 ? list[0] : null);
        if (pick) this.pickSchema(pick, table);
        else this.remember();
      },
      error: (e) => {
        this.schemas.set([]);
        this.loadError.set(problemMessage(e, 'Could not read the schemas'));
      },
    });
  }

  pickSchema(schema: string, table?: string | null): void {
    const id = this.connectionId();
    if (!id) return;
    this.schema.set(schema);
    this.tables.set(null);
    this.columns.set({});
    this.columnsWanted.clear();
    this.expanded.set(null);
    this.remember();
    this.connectionsApi.tables(id, schema).subscribe({
      next: (list) => {
        if (this.schema() !== schema || this.connectionId() !== id) return;
        this.tables.set(list);
        this.loadColumnsMentioned(this.sql());
        const match = table && list.find((t) => t.name.toLowerCase() === table.toLowerCase());
        if (match) {
          this.router.navigate([], { queryParams: { table: null }, queryParamsHandling: 'merge', replaceUrl: true });
          setTimeout(() => this.queryTable(match));
        }
      },
      error: (e) => {
        this.tables.set([]);
        this.loadError.set(problemMessage(e, 'Could not list the tables'));
      },
    });
  }

  toggleTable(t: TableSummary): void {
    const open = this.expanded() === t.name ? null : t.name;
    this.expanded.set(open);
    if (open) this.loadColumns(t.name);
  }

  insertName(name: string): void {
    this.editor().insert(quoteIdent(this.engine(), name));
  }

  insertTable(t: TableSummary): void {
    this.editor().insert(this.qualified(t.name));
  }

  /** Adds SELECT * FROM the table as a new statement and runs it. */
  queryTable(t: TableSummary): void {
    const top = this.engine() === 'SQLSERVER' ? 'TOP 100 ' : '';
    this.editor().appendStatement(`SELECT ${top}* FROM ${this.qualified(t.name)}`);
    this.run();
  }

  private qualified(table: string): string {
    const s = this.schema();
    const e = this.engine();
    return s ? `${quoteIdent(e, s)}.${quoteIdent(e, table)}` : quoteIdent(e, table);
  }

  private loadColumns(table: string): void {
    const id = this.connectionId();
    const schema = this.schema();
    if (!id || !schema || this.columnsWanted.has(table)) return;
    this.columnsWanted.add(table);
    this.connectionsApi.tableDetail(id, schema, table).subscribe({
      next: (d) => {
        if (this.connectionId() !== id || this.schema() !== schema) return;
        this.columns.update((all) => ({ ...all, [table]: d.columns }));
      },
      error: () => this.columnsWanted.delete(table),
    });
  }

  /** Loads the columns of tables the query names, a moment after typing stops. */
  private loadColumnsMentioned(sql: string): void {
    if (this.mentionTimer) clearTimeout(this.mentionTimer);
    this.mentionTimer = setTimeout(() => {
      const tables = this.tables();
      if (!tables?.length || !sql) return;
      const words = new Set((sql.match(/[A-Za-z_][\w$#]*/g) ?? []).map((w) => w.toLowerCase()));
      tables
        .filter((t) => words.has(t.name.toLowerCase()))
        .slice(0, 8)
        .forEach((t) => this.loadColumns(t.name));
    }, 500);
  }

  setLimit(n: number): void {
    this.limit.set(n);
    localStorage.setItem(LIMIT_KEY, String(n));
  }

  // ------------------------------------------------------------------ running

  run(text?: string): void {
    if (this.running()) return;
    const t = this.editor().target();
    const sql = (text ?? (t.kind === 'none' ? this.sql() : t.text)).trim();
    const id = this.connectionId();
    if (!sql) {
      this.editor().focus();
      return;
    }
    if (!id) {
      this.toast.info('Choose a connection first', 'Queries run on the connection picked at the top.');
      return;
    }
    const runId = newRunId();
    const conn = this.connection();
    const schema = this.schema();
    this.running.set({ runId, started: Date.now(), stopping: false });
    this.startTimer();
    this.error.set(null);
    this.tab.set('results');
    this.api.run(id, { sql, schema, maxRows: this.limit(), runId }, { context: silent() }).subscribe({
      next: (r) => {
        this.finish();
        this.result.set({ ...r, sql, connectionName: conn?.name ?? '', schema });
        this.filter.set('');
        this.sort.set(null);
        this.shown.set(PAGE);
        this.picked.set(null);
        this.refreshHistory();
      },
      error: (e: HttpErrorResponse) => {
        this.finish();
        const message = problemMessage(e, 'The query failed');
        this.error.set({ message, kind: errorKind(e.status, message), sql });
        this.refreshHistory();
      },
    });
  }

  stop(): void {
    const r = this.running();
    if (!r || r.stopping) return;
    this.running.set({ ...r, stopping: true });
    this.api.stop(r.runId, { context: silent() }).subscribe({ error: () => undefined });
  }

  private finish(): void {
    this.running.set(null);
    this.stopTimer();
  }

  private startTimer(): void {
    this.stopTimer();
    this.elapsed.set(0);
    this.timer = setInterval(() => {
      const r = this.running();
      if (r) this.elapsed.set(Date.now() - r.started);
    }, 100);
  }

  private stopTimer(): void {
    if (this.timer) clearInterval(this.timer);
    this.timer = null;
  }

  protected globalKey(e: KeyboardEvent): void {
    // Ctrl/Cmd+Enter runs even when the focus is outside the editor; Escape stops a running query
    if ((e.ctrlKey || e.metaKey) && e.key === 'Enter' && !(e.target instanceof HTMLTextAreaElement)) {
      if (this.saveForm()) return;
      e.preventDefault();
      this.run();
    } else if (e.key === 'Escape' && this.running() && !this.saveForm()) {
      this.stop();
    }
  }

  // ------------------------------------------------------------------ results

  protected sortBy(col: number): void {
    const s = this.sort();
    if (!s || s.col !== col) this.sort.set({ col, dir: 1 });
    else if (s.dir === 1) this.sort.set({ col, dir: -1 });
    else this.sort.set(null);
  }

  protected showMore(): void {
    this.shown.update((n) => n + PAGE);
  }

  protected kindOf(v: CellValue): string {
    if (v === null || v === undefined) return 'null';
    if (typeof v === 'number') return 'num';
    if (typeof v === 'boolean') return 'bool';
    return 'str';
  }

  protected cell(v: CellValue): string {
    return cellString(v);
  }

  protected async copyCell(v: CellValue): Promise<void> {
    if (await copyText(v === null ? 'NULL' : cellString(v))) this.toast.success('Copied the value');
  }

  protected async copyRows(): Promise<void> {
    const r = this.result();
    if (!r) return;
    const rows = this.rows().map((x) => x.cells);
    if (await copyText(toTsv(r.columns, rows))) {
      this.toast.success(`Copied ${rows.length} rows`, 'Paste them into a spreadsheet.');
    }
  }

  protected downloadCsv(): void {
    const r = this.result();
    if (!r) return;
    downloadText(
      this.fileName('csv'),
      toCsv(
        r.columns,
        this.rows().map((x) => x.cells),
      ),
      'text/csv',
    );
  }

  protected downloadJson(): void {
    const r = this.result();
    if (!r) return;
    const names = r.columns.map((c) => c.name);
    const data = this.rows().map((x) => Object.fromEntries(names.map((n, i) => [n, x.cells[i]])));
    downloadText(this.fileName('json'), JSON.stringify(data, null, 2) + '\n', 'application/json');
  }

  private fileName(ext: string): string {
    const r = this.result();
    const base = (r?.connectionName || 'query').replace(/[^\w.-]+/g, '-').replace(/^-+|-+$/g, '') || 'query';
    const stamp = new Date().toISOString().slice(0, 19).replace(/[-:T]/g, '');
    return `${base}-${stamp}.${ext}`;
  }

  // ------------------------------------------------------------------ history

  protected openTab(t: Tab): void {
    this.tab.set(t);
    if (t === 'history' && this.history() === null) this.refreshHistory(true);
    if (t === 'saved' && this.saved() === null) this.loadSaved();
  }

  private refreshHistory(force = false): void {
    if (!force && this.history() === null) return;
    this.api.history(100, { context: silent() }).subscribe({
      next: (list) => this.history.set(list),
      error: () => this.history.set(this.history() ?? []),
    });
  }

  protected openEntry(h: { sql: string; connectionId: string | null; schema: string | null }, run = false): void {
    this.editor().setText(h.sql);
    const sameConnection = !h.connectionId || h.connectionId === this.connectionId();
    if (!sameConnection && this.connections()?.some((c) => c.id === h.connectionId)) {
      this.pickConnection(h.connectionId!, h.schema);
    } else if (h.schema && h.schema !== this.schema() && this.schemas()?.includes(h.schema)) {
      this.pickSchema(h.schema);
    }
    if (run) setTimeout(() => this.run(h.sql));
    else this.editor().focus();
  }

  protected async clearHistory(): Promise<void> {
    const ok = await this.confirm.ask({
      title: 'Clear your query history?',
      message: 'Your last queries are removed from this list. The audit trail keeps its own record.',
      confirmText: 'Clear history',
      danger: true,
      icon: 'delete_sweep',
    });
    if (!ok) return;
    this.api.clearHistory().subscribe(() => {
      this.history.set([]);
      this.toast.success('History cleared');
    });
  }

  // ------------------------------------------------------------------ saved queries

  private loadSaved(): void {
    this.api.saved({ context: silent() }).subscribe({
      next: (list) => this.saved.set(list),
      error: (e) => {
        this.saved.set([]);
        this.toast.error('Could not load saved queries', problemMessage(e));
      },
    });
  }

  protected openSaved(s: SavedQuery, run = false): void {
    this.openedSaved.set(s);
    this.recent.add({
      kind: 'query',
      key: `query:${s.id}`,
      label: s.name,
      hint: `Saved query${s.connectionName ? ' · ' + s.connectionName : ''}`,
      link: '/sql',
      query: { saved: String(s.id) },
    });
    this.openEntry({ sql: s.sql, connectionId: s.connectionId, schema: s.schema }, run);
  }

  /** A saved query named in the address (the command palette links to it): opened, not run. */
  private openSavedById(id: number, otherwise: () => void): void {
    this.router.navigate([], { queryParams: { saved: null }, queryParamsHandling: 'merge', replaceUrl: true });
    this.api.saved({ context: silent() }).subscribe({
      next: (list) => {
        this.saved.set(list);
        const s = list.find((x) => x.id === id);
        if (!s) {
          this.recent.remove(`query:${id}`);
          this.toast.warn('That saved query is gone', 'It was deleted, or it is no longer shared.');
          otherwise();
          return;
        }
        if (!s.connectionId || !this.connections()?.some((c) => c.id === s.connectionId)) otherwise();
        this.openSaved(s);
      },
      error: () => otherwise(),
    });
  }

  /** Ctrl/Cmd+S: updates the saved query that is open (when it is yours), or asks for a name. */
  protected quickSave(): void {
    const open = this.openedSaved();
    if (open?.mine) {
      this.save({
        id: open.id,
        name: open.name,
        description: open.description ?? '',
        shared: open.shared,
        attach: true,
      });
    } else {
      this.askSave();
    }
  }

  protected askSave(asNew = false): void {
    const open = this.openedSaved();
    const mine = open?.mine && !asNew;
    this.saveError.set(null);
    this.saveForm.set({
      id: mine ? open!.id : null,
      name: mine ? open!.name : asNew && open ? open.name + ' (copy)' : '',
      description: mine ? (open!.description ?? '') : '',
      shared: mine ? open!.shared : false,
      attach: true,
    });
  }

  protected editSaved(s: SavedQuery): void {
    this.openedSaved.set(s);
    this.editor().setText(s.sql);
    this.saveError.set(null);
    this.saveForm.set({
      id: s.id,
      name: s.name,
      description: s.description ?? '',
      shared: s.shared,
      attach: !!s.connectionId,
    });
  }

  protected patchForm(patch: Partial<SaveForm>): void {
    const f = this.saveForm();
    if (f) this.saveForm.set({ ...f, ...patch });
  }

  protected save(form = this.saveForm()): void {
    if (!form) return;
    const sql = this.sql().trim();
    if (!form.name.trim()) {
      this.saveError.set('Give the query a name');
      return;
    }
    if (!sql) {
      this.saveError.set('The editor is empty');
      return;
    }
    this.saving.set(true);
    const req = {
      name: form.name.trim(),
      description: form.description.trim() || null,
      sql,
      connectionId: form.attach ? this.connectionId() : null,
      schema: form.attach ? this.schema() : null,
      shared: form.shared,
    };
    const call = form.id
      ? this.api.update(form.id, req, { context: silent() })
      : this.api.save(req, { context: silent() });
    call.subscribe({
      next: (s) => {
        this.saving.set(false);
        this.saveForm.set(null);
        this.openedSaved.set(s);
        this.saved.update((list) => (list ? [...list.filter((x) => x.id !== s.id), s].sort(bySavedName) : list));
        this.toast.success(
          form.id ? `Saved “${s.name}”` : `Saved as “${s.name}”`,
          s.shared ? 'Shared with everyone who runs queries.' : undefined,
        );
      },
      error: (e) => {
        this.saving.set(false);
        const message = problemMessage(e, 'Could not save the query');
        if (this.saveForm()) this.saveError.set(message.replace(/^name: /, ''));
        else this.toast.error('Could not save the query', message);
      },
    });
  }

  protected async deleteSaved(s: SavedQuery): Promise<void> {
    const ok = await this.confirm.ask({
      title: `Delete “${s.name}”?`,
      message: s.shared ? 'It is shared: it disappears for everyone.' : 'The saved query is removed.',
      confirmText: 'Delete',
      danger: true,
      icon: 'delete',
    });
    if (!ok) return;
    this.api.deleteSaved(s.id).subscribe(() => {
      this.saved.update((list) => list?.filter((x) => x.id !== s.id) ?? null);
      if (this.openedSaved()?.id === s.id) this.openedSaved.set(null);
      this.toast.success('Saved query deleted');
    });
  }

  // ------------------------------------------------------------------ helpers

  private remember(): void {
    localStorage.setItem(PLACE_KEY, JSON.stringify({ connection: this.connectionId(), schema: this.schema() }));
  }

  private readPlace(): { connection: string | null; schema: string | null } {
    try {
      const p = JSON.parse(localStorage.getItem(PLACE_KEY) ?? '{}');
      return {
        connection: typeof p.connection === 'string' ? p.connection : null,
        schema: typeof p.schema === 'string' ? p.schema : null,
      };
    } catch {
      return { connection: null, schema: null };
    }
  }

  protected firstLine(sql: string): string {
    const line = sql.split('\n').find((l) => l.trim() && !l.trim().startsWith('--')) ?? sql;
    return line.trim();
  }

  protected seconds(ms: number): string {
    return ms < 1000 ? `${ms} ms` : `${(ms / 1000).toFixed(ms < 10_000 ? 2 : 1)} s`;
  }
}

function bySavedName(a: SavedQuery, b: SavedQuery): number {
  return a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }) || a.owner.localeCompare(b.owner);
}

/** Nulls last; numbers by value; text with numbers in it in natural order. */
function compare(a: CellValue, b: CellValue, numeric: boolean): number {
  if (a === b) return 0;
  if (a === null || a === undefined) return 1;
  if (b === null || b === undefined) return -1;
  if (numeric || (typeof a === 'number' && typeof b === 'number')) {
    const x = Number(a);
    const y = Number(b);
    if (!Number.isNaN(x) && !Number.isNaN(y)) return x - y;
  }
  return String(a).localeCompare(String(b), undefined, { numeric: true, sensitivity: 'base' });
}
