import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ConnectionsApi, MigrationsApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { DB_META, STATUS_META } from '../../core/db-meta';
import { problemMessage, timeUntil } from '../../core/format';
import {
  ACTIVE_STATUSES,
  BulkAction,
  BulkResult,
  ConnectionDto,
  DatabaseType,
  MigrationStats,
  MigrationStatus,
  MigrationSummary,
  Page,
} from '../../core/models';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { ProgressBar } from '../../shared/charts';
import { AgoPipe, CanDirective, DateTimePipe, DurationPipe, NumPipe } from '../../shared/directives';
import { Stat } from '../../shared/stat';
import { DbBadge, EmptyState, Icon, Pager, StatusChip } from '../../shared/ui';
import { PageArt } from '../../shared/page-art';

const FILTERS: (MigrationStatus | null)[] = [
  null,
  'RUNNING',
  'QUEUED',
  'COMPLETED',
  'COMPLETED_WITH_WARNINGS',
  'FAILED',
  'STOPPED',
  'DRAFT',
];

const ENGINES: DatabaseType[] = ['ORACLE', 'SQLSERVER', 'POSTGRESQL', 'DB2'];

/** The statuses each action applies to, as the server allows them. */
const APPLIES: Record<BulkAction, (s: MigrationStatus) => boolean> = {
  START: (s) => !ACTIVE_STATUSES.includes(s),
  RESUME: (s) => s === 'FAILED' || s === 'STOPPED',
  STOP: (s) => s === 'QUEUED' || s === 'RUNNING',
  DELETE: (s) => !ACTIVE_STATUSES.includes(s),
};

export const BULK_META: Record<BulkAction, { label: string; icon: string; done: string }> = {
  START: { label: 'Start', icon: 'play_arrow', done: 'started' },
  RESUME: { label: 'Resume', icon: 'redo', done: 'resumed' },
  STOP: { label: 'Stop', icon: 'stop', done: 'stopping' },
  DELETE: { label: 'Delete', icon: 'delete', done: 'deleted' },
};

/** All migrations with live progress; refreshes itself while something runs. Several can be changed at once. */
@Component({
  selector: 'dm-migrations',
  imports: [
    PageArt,
    RouterLink,
    Icon,
    DbBadge,
    EmptyState,
    Pager,
    StatusChip,
    Stat,
    ProgressBar,
    CanDirective,
    AgoPipe,
    NumPipe,
    DurationPipe,
    DateTimePipe,
  ],
  templateUrl: './migrations.html',
  styleUrl: './migrations.scss',
  host: { '(document:keydown.escape)': 'onEscape()' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class MigrationsPage {
  private readonly api = inject(MigrationsApi);
  private readonly connectionsApi = inject(ConnectionsApi);
  private readonly auth = inject(AuthService);
  private readonly confirm = inject(ConfirmService);
  private readonly toast = inject(ToastService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly filters = FILTERS;
  protected readonly engines = ENGINES;
  protected readonly dbMeta = DB_META;
  protected readonly statusMeta = STATUS_META;
  protected readonly bulkMeta = BULK_META;
  protected readonly actions: BulkAction[] = ['START', 'RESUME', 'STOP', 'DELETE'];

  private readonly params = this.route.snapshot.queryParamMap;
  protected readonly status = signal<MigrationStatus | null>((this.params.get('status') as MigrationStatus) ?? null);
  protected readonly engine = signal<DatabaseType | null>(
    ENGINES.find((e) => e === this.params.get('engine')?.toUpperCase()) ?? null,
  );
  protected readonly connection = signal<string | null>(this.params.get('connection'));
  protected readonly search = signal('');
  protected readonly page = signal<Page<MigrationSummary> | null>(null);
  protected readonly stats = signal<MigrationStats | null>(null);
  protected readonly error = signal<string | null>(null);
  /** For the connection filter; null when the user may not list connections. */
  protected readonly connections = signal<ConnectionDto[] | null>(null);

  protected readonly canRun = this.auth.can('MIGRATION_RUN');
  private readonly canUse = this.auth.can('CONNECTION_USE');

  /** Ids of the selected migrations on this page. */
  protected readonly selected = signal<ReadonlySet<number>>(new Set());
  protected readonly busy = signal<BulkAction | null>(null);
  /** The last action, kept on the page when some migrations were not changed. */
  protected readonly outcome = signal<BulkResult | null>(null);

  protected readonly anyActive = computed(() =>
    (this.page()?.content ?? []).some((m) => ACTIVE_STATUSES.includes(m.status)),
  );
  protected readonly picked = computed(() => (this.page()?.content ?? []).filter((m) => this.selected().has(m.id)));
  protected readonly allPicked = computed(() => {
    const items = this.page()?.content ?? [];
    return items.length > 0 && items.every((m) => this.selected().has(m.id));
  });
  /** The selected migrations each action would change. */
  protected readonly targets = computed(() => {
    const picked = this.picked();
    const out = {} as Record<BulkAction, MigrationSummary[]>;
    for (const a of this.actions) out[a] = picked.filter((m) => APPLIES[a](m.status));
    return out;
  });
  protected readonly filtered = computed(
    () => !!(this.status() || this.search() || this.engine() || this.connection()),
  );

  private searchTimer: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    this.load(0);
    if (this.auth.can('CONNECTION_READ')) {
      this.connectionsApi.list({}, { context: silent() }).subscribe({
        next: (list) => this.connections.set([...list].sort((a, b) => a.name.localeCompare(b.name))),
        error: () => this.connections.set(null),
      });
    }
    const timer = setInterval(() => {
      if (!document.hidden && (this.anyActive() || (this.stats()?.running ?? 0) > 0))
        this.load(this.page()?.page ?? 0, true);
    }, 3000);
    inject(DestroyRef).onDestroy(() => clearInterval(timer));
  }

  setStatus(s: MigrationStatus | null): void {
    this.status.set(s);
    this.filtersChanged();
  }

  setEngine(v: string): void {
    this.engine.set((v || null) as DatabaseType | null);
    this.filtersChanged();
  }

  setConnection(v: string): void {
    this.connection.set(v || null);
    this.filtersChanged();
  }

  clearFilters(): void {
    this.status.set(null);
    this.engine.set(null);
    this.connection.set(null);
    this.search.set('');
    this.filtersChanged();
  }

  onSearch(v: string): void {
    this.search.set(v);
    if (this.searchTimer) clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => this.goTo(0), 300);
  }

  private filtersChanged(): void {
    this.router.navigate([], {
      queryParams: { status: this.status(), engine: this.engine(), connection: this.connection() },
      replaceUrl: true,
    });
    this.goTo(0);
  }

  /** Another page or filter: the selection is of what the page showed. */
  goTo(page: number): void {
    this.selected.set(new Set());
    this.load(page);
  }

  load(page: number, quiet = false): void {
    const opts = quiet ? { context: silent() } : {};
    this.api
      .list(
        {
          status: this.status() ?? undefined,
          search: this.search() || undefined,
          engine: this.engine() ?? undefined,
          connection: this.connection() ?? undefined,
          page,
          size: 12,
        },
        opts,
      )
      .subscribe({
        next: (p) => {
          this.error.set(null);
          this.page.set(p);
        },
        error: (e) => {
          if (!quiet) this.error.set(problemMessage(e, 'Could not load migrations'));
        },
      });
    this.api.stats({ context: silent() }).subscribe({ next: (s) => this.stats.set(s), error: () => undefined });
  }

  // ------------------------------------------------------------------ selection and bulk actions

  toggle(id: number): void {
    this.selected.update((s) => {
      const next = new Set(s);
      if (!next.delete(id)) next.add(id);
      return next;
    });
  }

  toggleAll(): void {
    const items = this.page()?.content ?? [];
    this.selected.set(this.allPicked() ? new Set() : new Set(items.map((m) => m.id)));
  }

  clearSelection(): void {
    this.selected.set(new Set());
  }

  /** Esc clears the selection, unless it is closing a dialog. */
  protected onEscape(): void {
    if (this.selected().size && !this.confirm.pending()) this.clearSelection();
  }

  /** Whether the user may run an action at all (start and resume also need "use connections"). */
  protected allowed(a: BulkAction): boolean {
    return a === 'START' || a === 'RESUME' ? this.canUse : true;
  }

  async apply(action: BulkAction): Promise<void> {
    const items = this.targets()[action];
    if (!items.length || this.busy()) return;
    const n = items.length;
    const what = n === 1 ? `"${items[0].name}"` : `${n} migrations`;
    const ask: Partial<Record<BulkAction, { title: string; message: string; danger?: boolean }>> = {
      START: {
        title: `Start ${what}?`,
        message:
          'Each runs again from zero, as its own Start button would: its tables are copied into the target again.',
      },
      STOP: {
        title: `Stop ${what}?`,
        message: 'Running tables stop after their current chunk. A stopped run can be resumed where it left off.',
      },
      DELETE: {
        title: `Delete ${what}?`,
        message: 'Their run history, schedules, data compares and logs go with them. The data already copied stays.',
        danger: true,
      },
    };
    const q = ask[action];
    if (
      q &&
      !(await this.confirm.ask({
        title: q.title,
        message: q.message,
        confirmText: `${BULK_META[action].label} ${n === 1 ? '' : n}`.trim(),
        danger: q.danger,
        icon: BULK_META[action].icon,
      }))
    )
      return;
    this.busy.set(action);
    this.api
      .bulk(
        action,
        items.map((m) => m.id),
      )
      .subscribe({
        next: (r) => {
          this.busy.set(null);
          this.selected.set(new Set());
          this.outcome.set(r.failed ? r : null);
          const done = `${r.succeeded} ${BULK_META[action].done}`;
          if (!r.failed)
            this.toast.success(r.succeeded === 1 ? `"${r.results[0].name}" ${BULK_META[action].done}` : done);
          else if (!r.succeeded)
            this.toast.error(`Nothing ${BULK_META[action].done}`, r.results.find((x) => !x.ok)?.message ?? undefined);
          else this.toast.warn(`${done}, ${r.failed} not`, 'The page lists the ones that were not changed and why.');
          this.load(this.page()?.page ?? 0, true);
        },
        error: () => this.busy.set(null),
      });
  }

  // ------------------------------------------------------------------ display

  protected tone(s: MigrationStatus): 'accent' | 'success' | 'danger' | 'warning' | 'muted' {
    if (s === 'COMPLETED') return 'success';
    if (s === 'FAILED') return 'danger';
    if (s === 'STOPPED' || s === 'STOPPING' || s === 'COMPLETED_WITH_WARNINGS') return 'warning';
    if (s === 'DRAFT') return 'muted';
    return 'accent';
  }

  protected until(iso: string): string {
    return timeUntil(iso);
  }

  protected label(s: MigrationStatus | null): string {
    return s ? STATUS_META[s].label : 'All';
  }
}
