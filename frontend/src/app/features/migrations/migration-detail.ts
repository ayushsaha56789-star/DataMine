import {
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  ElementRef,
  inject,
  input,
  OnInit,
  signal,
  viewChild,
} from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Router, RouterLink } from '@angular/router';
import { MigrationsApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { DB_META, STATUS_META } from '../../core/db-meta';
import { downloadText, mark, num, problemMessage, prettyEnum, timeUntil, zonedTime } from '../../core/format';
import {
  ACTIVE_STATUSES,
  LogLevel,
  MigrationDetail,
  MigrationLog,
  MigrationStatus,
  RESUMABLE_STATUSES,
  Schedule,
  TableTask,
} from '../../core/models';
import { ConfettiService, ConfirmService, ToastService } from '../../core/ui.services';
import { ProgressBar, ProgressRing } from '../../shared/charts';
import { AgoPipe, CanDirective, DateTimePipe, DurationPipe, NumPipe } from '../../shared/directives';
import { DbBadge, EmptyState, Icon, StatusChip, TaskStatusChip } from '../../shared/ui';
import { PageArt } from '../../shared/page-art';
import { DataCompare } from './data-compare';
import { RunHistory } from './run-history';
import { ScheduleEditor } from './schedule-editor';

const MAX_LOG_LINES = 3000;

/** One migration: live progress, per-table status, the job log and the run controls. */
@Component({
  selector: 'dm-migration-detail',
  imports: [
    PageArt,
    RouterLink,
    Icon,
    DbBadge,
    EmptyState,
    StatusChip,
    TaskStatusChip,
    ProgressBar,
    ProgressRing,
    CanDirective,
    AgoPipe,
    NumPipe,
    DurationPipe,
    DateTimePipe,
    RunHistory,
    DataCompare,
    ScheduleEditor,
  ],
  templateUrl: './migration-detail.html',
  styleUrl: './migration-detail.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class MigrationDetailPage implements OnInit {
  /** Route parameter (component input binding). */
  readonly id = input.required<string>();

  protected readonly mark = mark;
  protected readonly auth = inject(AuthService);
  private readonly api = inject(MigrationsApi);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);
  private readonly confetti = inject(ConfettiService);
  private readonly router = inject(Router);

  protected readonly dbMeta = DB_META;
  protected readonly statusMeta = STATUS_META;

  protected readonly m = signal<MigrationDetail | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly logs = signal<MigrationLog[]>([]);
  protected readonly levelFilter = signal<LogLevel | null>(null);
  protected readonly tableFilter = signal<string | null>(null);
  protected readonly follow = signal(true);
  protected readonly busy = signal<string | null>(null);
  protected readonly open = signal<Set<number>>(new Set());
  protected readonly now = signal(Date.now());
  protected readonly editingSchedule = signal(false);
  protected readonly watchBusy = signal(false);

  private readonly logBox = viewChild<ElementRef<HTMLElement>>('logBox');
  private lastLogId = 0;
  private loadingLogs = false;
  private previousStatus: MigrationStatus | null = null;

  protected readonly active = computed(() => !!this.m() && ACTIVE_STATUSES.includes(this.m()!.status));
  protected readonly resumable = computed(() => !!this.m() && RESUMABLE_STATUSES.includes(this.m()!.status));
  protected readonly elapsed = computed(() => {
    const m = this.m();
    if (!m?.startedAt) return null;
    if (m.endedAt || !this.active()) return m.durationMs;
    return Math.max(0, this.now() - new Date(m.startedAt).getTime());
  });
  protected readonly visibleLogs = computed(() => {
    const lvl = this.levelFilter();
    const table = this.tableFilter();
    return this.logs().filter((l) => (!lvl || l.level === lvl) && (!table || l.table === table));
  });
  protected readonly logCounts = computed(() => {
    const c = { INFO: 0, WARN: 0, ERROR: 0 };
    for (const l of this.logs()) c[l.level]++;
    return c;
  });
  /** Saving a schedule needs what a run needs: its runs start as whoever saves it. */
  protected readonly canSchedule = computed(() => this.auth.can('MIGRATION_RUN') && this.auth.can('CONNECTION_USE'));
  /** Read the run history again when a run begins, resumes or ends. */
  protected readonly historyVersion = computed(() => {
    const m = this.m();
    return m ? `${m.run}:${m.attempt}:${this.active()}` : '';
  });
  protected readonly tableNames = computed(() => (this.m()?.tables ?? []).map((t) => t.sourceTable));
  protected readonly ringTone = computed(() => {
    const s = this.m()?.status;
    return s === 'COMPLETED'
      ? 'success'
      : s === 'FAILED'
        ? 'danger'
        : s === 'STOPPED' || s === 'COMPLETED_WITH_WARNINGS'
          ? 'warning'
          : 'accent';
  });
  protected readonly eta = computed(() => {
    const m = this.m();
    if (!m || m.status !== 'RUNNING' || !m.rowsPerSecond || m.rowsPerSecond <= 0) return null;
    const left = m.rowsTotal - m.rowsWritten;
    return left > 0 ? (left / m.rowsPerSecond) * 1000 : null;
  });

  constructor() {
    const destroy = inject(DestroyRef);
    const poll = setInterval(() => {
      if (document.hidden) return;
      if (this.active()) {
        this.reload(true);
        this.loadLogs();
      }
    }, 2000);
    const tick = setInterval(() => this.active() && this.now.set(Date.now()), 1000);
    destroy.onDestroy(() => {
      clearInterval(poll);
      clearInterval(tick);
    });
  }

  ngOnInit(): void {
    this.reload(false);
    this.loadLogs();
  }

  reload(quiet: boolean): void {
    this.api.get(this.id(), quiet ? { context: silent() } : {}).subscribe({
      next: (m) => {
        const before = this.previousStatus;
        this.previousStatus = m.status;
        this.m.set(m);
        this.error.set(null);
        if (before && ACTIVE_STATUSES.includes(before) && !ACTIVE_STATUSES.includes(m.status)) {
          this.loadLogs();
          if (m.status === 'COMPLETED') {
            this.confetti.burst();
            this.toast.success('Migration completed', `${num(m.rowsWritten)} rows copied`);
          } else if (m.status === 'COMPLETED_WITH_WARNINGS') {
            this.toast.warn('Completed with warnings', m.name);
          } else if (m.status === 'FAILED') {
            this.toast.error('Migration failed', m.errorMessage ?? m.name);
          }
        }
      },
      error: (e) => {
        if (!quiet)
          this.error.set(
            e instanceof HttpErrorResponse && e.status === 404
              ? 'This migration does not exist (any more).'
              : problemMessage(e),
          );
      },
    });
  }

  loadLogs(): void {
    if (this.loadingLogs) return;
    this.loadingLogs = true;
    this.api.logs(Number(this.id()), this.lastLogId, { context: silent() }).subscribe({
      next: (batch) => {
        this.loadingLogs = false;
        if (!batch.length) return;
        this.lastLogId = batch[batch.length - 1].id;
        this.logs.update((l) => [...l, ...batch].slice(-MAX_LOG_LINES));
        if (this.follow()) setTimeout(() => this.scrollLogs(), 20);
        // A full page means there is more to read.
        if (batch.length >= 500) this.loadLogs();
      },
      error: () => (this.loadingLogs = false),
    });
  }

  toggleTable(t: TableTask): void {
    this.open.update((s) => {
      const n = new Set(s);
      if (n.has(t.id)) n.delete(t.id);
      else n.add(t.id);
      return n;
    });
  }

  isOpen(t: TableTask): boolean {
    return this.open().has(t.id);
  }

  protected upsert(m: MigrationDetail): boolean {
    return m.options.loadMode === 'UPSERT';
  }

  /** Tables that copy only new or changed rows. */
  protected readonly incremental = computed(() => (this.m()?.tables ?? []).filter((t) => !!t.incrementalColumn));

  // ── Schedule ────────────────────────────────────────────────
  protected zoned(iso: string | null, zone: string): string {
    return zonedTime(iso, zone);
  }

  protected until(iso: string | null): string {
    this.now();
    return timeUntil(iso);
  }

  /** Watching: a message in the bell whenever a run of this migration ends. */
  toggleWatch(): void {
    const m = this.m();
    if (!m || this.watchBusy()) return;
    this.watchBusy.set(true);
    (m.watching ? this.api.unwatch(m.id) : this.api.watch(m.id)).subscribe({
      next: (w) => {
        this.watchBusy.set(false);
        this.m.update((x) => (x ? { ...x, watching: w.watching, watchers: w.watchers } : x));
        if (w.watching) this.toast.success('Watching', 'You get a message in the bell whenever a run of it ends.');
        else this.toast.info('Stopped watching', m.name);
      },
      error: (e) => {
        this.watchBusy.set(false);
        this.toast.error('Could not change watching', problemMessage(e));
      },
    });
  }

  /** A data compare started or ended: its log lines and the migration's newest compare are new. */
  protected compareChanged(): void {
    this.reload(true);
    this.loadLogs();
  }

  protected scheduleSaved(s: Schedule | null): void {
    this.editingSchedule.set(false);
    this.m.update((m) => (m ? { ...m, schedule: s } : m));
    this.loadLogs();
  }

  /** Switches the schedule on or off as it is; whoever does it becomes the owner. */
  async toggleSchedule(): Promise<void> {
    const m = this.m();
    const s = m?.schedule;
    if (!m || !s) return;
    const me = this.auth.user()?.username;
    if (s.owner !== me) {
      const ok = await this.confirm.ask({
        title: s.enabled ? 'Switch the schedule off?' : 'Switch the schedule on?',
        message: `You become its owner: its runs start as ${me} instead of ${s.owner}, with your permissions.`,
        confirmText: s.enabled ? 'Switch off' : 'Switch on',
        icon: 'event_repeat',
      });
      if (!ok) return;
    }
    this.busy.set('schedule');
    this.api
      .saveSchedule(m.id, {
        enabled: !s.enabled,
        kind: s.kind,
        everyHours: s.everyHours,
        minute: s.minute,
        time: s.time,
        days: s.days,
        dayOfMonth: s.dayOfMonth,
        cron: s.cron,
        timeZone: s.timeZone,
      })
      .subscribe({
        next: (saved) => {
          this.busy.set(null);
          this.toast.success(saved.enabled ? 'Schedule switched on' : 'Schedule switched off', saved.description);
          this.scheduleSaved(saved);
        },
        error: () => this.busy.set(null),
      });
  }

  // ── Actions ─────────────────────────────────────────────────
  async start(): Promise<void> {
    const m = this.m();
    if (!m) return;
    if (m.status !== 'DRAFT') {
      const ok = await this.confirm.ask({ ...this.runAgainText(m), confirmText: 'Run again', icon: 'replay' });
      if (!ok) return;
    }
    this.act('start', this.api.start(m.id), 'Migration started');
  }

  /** What "Run again" does, by load mode and incremental tables. */
  private runAgainText(m: MigrationDetail): { title: string; message: string; danger: boolean } {
    const run = `Run ${m.run + 1}`;
    const incremental = this.incremental().length;
    const all = incremental === m.tables.length;
    const changed = all
      ? ' It reads only rows that are new or changed since the last run.'
      : incremental
        ? ` ${incremental} of the tables read only rows that are new or changed since the last run.`
        : '';
    switch (m.options.loadMode) {
      case 'TRUNCATE_INSERT':
        return {
          title: 'Run it again from zero?',
          message: `${run} empties the target tables and copies every row again.`,
          danger: false,
        };
      case 'UPSERT':
        return {
          title: all ? 'Copy what changed?' : 'Run it again?',
          message: `${run} updates the rows already on the target and adds the others.${changed}`,
          danger: false,
        };
      default:
        return all
          ? {
              title: 'Copy what is new?',
              message: `${run} adds the rows that are new since the last run.`,
              danger: false,
            }
          : {
              title: 'Run it again?',
              message: `${run} appends every row again: the target may end up with duplicates.${changed}`,
              danger: true,
            };
    }
  }

  /** The next run reads every row of this table (or of all incremental tables) again. */
  async resetIncremental(t?: TableTask): Promise<void> {
    const m = this.m();
    if (!m) return;
    const ok = await this.confirm.ask({
      title: t ? `Read all of ${t.sourceTable} again?` : 'Read every row again?',
      message:
        (t ? 'The next run of this table' : 'The next run of the incremental tables') +
        ' starts from the beginning instead of where the last run stopped.' +
        (m.options.loadMode === 'APPEND' ? ' With “append”, rows already on the target are added again.' : ''),
      confirmText: 'Start over',
      icon: 'restart_alt',
      danger: m.options.loadMode === 'APPEND',
    });
    if (ok) {
      this.act('reset', this.api.resetIncremental(m.id, t?.id), 'The next run reads every row');
    }
  }

  async stop(): Promise<void> {
    const m = this.m();
    if (!m) return;
    const ok = await this.confirm.ask({
      title: 'Stop this migration?',
      message:
        'Running tables finish their current chunk and stop. Everything written stays; Resume continues from there.',
      confirmText: 'Stop',
      icon: 'stop_circle',
      danger: true,
    });
    if (ok) this.act('stop', this.api.stop(m.id), 'Stopping after the current chunks');
  }

  resume(): void {
    const m = this.m();
    if (m) this.act('restart', this.api.restart(m.id), 'Resuming where it left off');
  }

  duplicate(): void {
    this.router.navigate(['/migrations/new'], { queryParams: { from: this.id() } });
  }

  async remove(): Promise<void> {
    const m = this.m();
    if (!m) return;
    const ok = await this.confirm.ask({
      title: `Delete “${m.name}”?`,
      message:
        'The migration, its tables, logs and history are removed. Data already copied stays on the target. Foreign keys removed for the load are added back first.',
      confirmText: 'Delete',
      icon: 'delete',
      danger: true,
    });
    if (!ok) return;
    this.busy.set('delete');
    this.api.delete(m.id).subscribe({
      next: () => {
        this.busy.set(null);
        this.toast.success('Migration deleted', m.name);
        this.router.navigate(['/migrations']);
      },
      error: () => this.busy.set(null),
    });
  }

  private act(kind: string, call: ReturnType<MigrationsApi['start']>, message: string): void {
    this.busy.set(kind);
    call.subscribe({
      next: (m) => {
        this.busy.set(null);
        this.previousStatus = m.status;
        this.m.set(m);
        this.toast.success(message, m.name);
        this.loadLogs();
      },
      error: () => {
        this.busy.set(null);
        this.reload(true);
      },
    });
  }

  // ── Logs ────────────────────────────────────────────────────
  setFollow(on: boolean): void {
    this.follow.set(on);
    if (on) this.scrollLogs();
  }

  onLogScroll(): void {
    const el = this.logBox()?.nativeElement;
    if (!el) return;
    const atBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 30;
    if (atBottom !== this.follow()) this.follow.set(atBottom);
  }

  downloadLogs(): void {
    const m = this.m();
    const text = this.logs()
      .map((l) => `${l.timestamp}  ${l.level.padEnd(5)}  ${l.table ?? '-'}  ${l.message}`)
      .join('\n');
    downloadText(`migration_${m?.id ?? this.id()}_log.txt`, text + '\n');
  }

  protected time(iso: string): string {
    return new Date(iso).toLocaleTimeString('en', { hour12: false });
  }

  protected taskTone(t: TableTask): 'accent' | 'success' | 'danger' | 'warning' | 'muted' {
    switch (t.status) {
      case 'COMPLETED':
        return t.rowsSkipped > 0 || t.validation === 'MISMATCH' ? 'warning' : 'success';
      case 'FAILED':
        return 'danger';
      case 'STOPPED':
        return 'warning';
      case 'PENDING':
      case 'SKIPPED':
        return 'muted';
      default:
        return 'accent';
    }
  }

  protected settingsOf(t: TableTask): string[] {
    const out: string[] = [];
    const cols = t.columns ?? [];
    if (t.whereClause) out.push('filter');
    if (t.rowLimit) out.push(`first ${num(t.rowLimit)} rows`);
    const dropped = cols.filter((c) => c.include === false).length;
    const renamed = cols.filter((c) => c.target).length;
    const transforms = cols.reduce((n, c) => n + (c.transforms?.length ?? 0), 0);
    if (renamed) out.push(`${renamed} renamed`);
    if (dropped) out.push(`${dropped} dropped`);
    if (transforms) out.push(`${transforms} transforms`);
    if (t.computedColumns?.length) out.push(`${t.computedColumns.length} computed`);
    return out;
  }

  protected optionRows(m: MigrationDetail): { label: string; value: string }[] {
    const o = m.options;
    const yes = (b: boolean) => (b ? 'yes' : 'no');
    return [
      {
        label: 'Load mode',
        value:
          o.loadMode === 'APPEND' ? 'Append' : o.loadMode === 'UPSERT' ? 'Insert or update' : 'Replace (empty first)',
      },
      { label: 'Tables in parallel', value: String(o.parallelism) },
      { label: 'Rows per commit', value: num(o.chunkSize) },
      { label: 'Fetch size', value: num(o.fetchSize) },
      { label: 'Create missing tables', value: yes(o.createMissingTables) },
      { label: 'Name case', value: prettyEnum(o.nameCase) },
      { label: 'Indexes', value: yes(o.includeIndexes) },
      { label: 'Foreign keys', value: yes(o.applyForeignKeys) },
      { label: 'Move identity', value: yes(o.resetIdentity) },
      { label: 'Check row counts', value: yes(o.validateRowCounts) },
      { label: 'Compare data after each run', value: yes(!!o.compareAfterRun) },
      { label: 'Bad rows allowed', value: o.maxErrorRows ? `${num(o.maxErrorRows)} per table` : 'none (strict)' },
    ];
  }

  private scrollLogs(): void {
    const el = this.logBox()?.nativeElement;
    if (el) el.scrollTop = el.scrollHeight;
  }
}
