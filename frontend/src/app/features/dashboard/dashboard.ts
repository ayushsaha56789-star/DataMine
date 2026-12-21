import { LowerCasePipe } from '@angular/common';
import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { AdminApi, ConnectionsApi, MigrationsApi, SchemaApi, SystemApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { DB_META } from '../../core/db-meta';
import { duration } from '../../core/format';
import {
  AdminStats,
  ConnectionStats,
  DATABASE_TYPES,
  Environment,
  MigrationDetail,
  MigrationStats,
  MigrationSummary,
  PermissionCode,
  SystemHealth,
  TableTask,
} from '../../core/models';
import { PaletteService } from '../../core/ui.services';
import { AreaChart, ChartPoint, Donut, DonutSlice, ProgressBar, ProgressRing, Sparkline } from '../../shared/charts';
import { AgoPipe, CanDirective, CompactPipe, CountUpDirective, NumPipe } from '../../shared/directives';
import { DataFlow, FlowRoute, WordRotator } from '../../shared/fx';
import { Stat } from '../../shared/stat';
import { Avatar, DbBadge, EmptyState, Icon, StatusChip } from '../../shared/ui';

/** One step of the first-run checklist. */
interface Step {
  key: string;
  title: string;
  text: string;
  done: boolean;
  link: string;
  query?: Record<string, string | number>;
  cta: string;
  icon: string;
  permission: PermissionCode;
}

const LIVE = new Set(['RUNNING', 'QUEUED', 'STOPPING']);
/** Running tables first, then waiting, then problems, then finished ones. */
const TABLE_ORDER: Record<string, number> = { RUNNING: 0, PENDING: 1, FAILED: 2, STOPPED: 2, SKIPPED: 3, COMPLETED: 4 };
const ENVIRONMENTS: { key: Environment; label: string }[] = [
  { key: 'DEV', label: 'Dev' },
  { key: 'QA', label: 'QA' },
  { key: 'STAGING', label: 'Staging' },
  { key: 'PROD', label: 'Prod' },
];
const CHECKLIST_KEY = 'dm.checklist.hidden';

@Component({
  selector: 'dm-dashboard',
  imports: [
    RouterLink,
    Icon,
    DbBadge,
    Avatar,
    StatusChip,
    EmptyState,
    Stat,
    AreaChart,
    Donut,
    ProgressBar,
    ProgressRing,
    Sparkline,
    DataFlow,
    WordRotator,
    CanDirective,
    CountUpDirective,
    AgoPipe,
    CompactPipe,
    NumPipe,
    LowerCasePipe,
  ],
  templateUrl: './dashboard.html',
  styleUrl: './dashboard.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DashboardPage {
  protected readonly auth = inject(AuthService);
  private readonly palette = inject(PaletteService);
  private readonly connectionsApi = inject(ConnectionsApi);
  private readonly migrationsApi = inject(MigrationsApi);
  private readonly schemaApi = inject(SchemaApi);
  private readonly adminApi = inject(AdminApi);
  private readonly systemApi = inject(SystemApi);

  protected readonly conn = signal<ConnectionStats | null>(null);
  protected readonly mig = signal<MigrationStats | null>(null);
  protected readonly admin = signal<AdminStats | null>(null);
  protected readonly health = signal<SystemHealth | null>(null);
  /** Details of the live migration (its tables and speed). */
  protected readonly liveDetail = signal<MigrationDetail | null>(null);
  /** Schema applies so far (first-run checklist); null until known or when not allowed. */
  protected readonly syncRuns = signal<number | null>(null);
  /** Current time, ticking every second while a migration is live (elapsed time, speed, ETA). */
  protected readonly now = signal(Date.now());
  protected readonly checklistHidden = signal(localStorage.getItem(CHECKLIST_KEY) === '1');

  protected readonly verbs = ['move', 'sync', 'reshape', 'validate', 'migrate'];

  protected readonly greeting = (() => {
    const h = new Date().getHours();
    if (h < 5) return 'Burning the midnight oil';
    if (h < 12) return 'Good morning';
    if (h < 17) return 'Good afternoon';
    return 'Good evening';
  })();
  protected readonly greetingIcon = (() => {
    const h = new Date().getHours();
    if (h < 5 || h >= 20) return 'dark_mode';
    if (h < 12) return 'wb_twilight';
    if (h < 17) return 'light_mode';
    return 'wb_twilight';
  })();
  protected readonly today = new Date().toLocaleDateString('en', { weekday: 'long', month: 'long', day: 'numeric' });

  // ── Charts and KPIs ───────────────────────────────────────────
  protected readonly rowsChart = computed<ChartPoint[]>(() =>
    (this.mig()?.rowsPerDay ?? []).map((d) => ({
      label: new Date(d.date + 'T00:00:00').toLocaleDateString('en', { month: 'short', day: 'numeric' }),
      value: d.rows,
      sub: `${d.jobs} job${d.jobs === 1 ? '' : 's'}`,
    })),
  );
  protected readonly spark = computed(() => (this.mig()?.rowsPerDay ?? []).map((d) => d.rows));
  protected readonly rows14 = computed(() => (this.mig()?.rowsPerDay ?? []).reduce((a, d) => a + d.rows, 0));
  /** Runs that ended (completed, failed or stopped): the success rate means nothing without them. */
  protected readonly finishedRuns = computed(() => {
    const m = this.mig();
    return m ? m.completed + m.failed + m.stopped : 0;
  });

  /** Rows of the last 7 days against the 7 before, in percent (null when there is nothing to compare). */
  protected readonly trend = computed<number | null>(() => {
    const days = this.mig()?.rowsPerDay ?? [];
    if (days.length < 14) return null;
    const sum = (from: number, to: number) => days.slice(from, to).reduce((a, d) => a + d.rows, 0);
    const before = sum(days.length - 14, days.length - 7);
    const recent = sum(days.length - 7, days.length);
    if (before === 0) return null; // nothing to compare with: no chip rather than a made-up +100%
    return Math.round(((recent - before) / before) * 100);
  });

  /** Days in a row, ending today or yesterday, with at least one migration job. */
  protected readonly streak = computed(() => {
    const days = this.mig()?.rowsPerDay ?? [];
    let i = days.length - 1;
    if (i >= 0 && days[i].jobs === 0) i--; // today may simply not have started yet
    let n = 0;
    for (; i >= 0 && days[i].jobs > 0; i--) n++;
    return n;
  });

  protected readonly engineSlices = computed<DonutSlice[]>(() => {
    const byType = this.conn()?.byType ?? {};
    return DATABASE_TYPES.filter((t) => (byType[t] ?? 0) > 0).map((t) => ({
      label: DB_META[t].label,
      value: byType[t] ?? 0,
      color: DB_META[t].from,
      color2: DB_META[t].to,
    }));
  });

  protected readonly targetSlices = computed<DonutSlice[]>(() => {
    const byType = this.mig()?.byTargetType ?? {};
    return DATABASE_TYPES.filter((t) => (byType[t] ?? 0) > 0).map((t) => ({
      label: DB_META[t].label,
      value: byType[t] ?? 0,
      color: DB_META[t].from,
      color2: DB_META[t].to,
    }));
  });

  protected readonly servicesUp = computed(() => this.health()?.services.filter((s) => s.status === 'UP').length ?? 0);

  protected readonly envSlices = computed(() => {
    const byEnv = this.conn()?.byEnvironment ?? {};
    return ENVIRONMENTS.filter((e) => (byEnv[e.key] ?? 0) > 0).map((e) => ({ ...e, value: byEnv[e.key] ?? 0 }));
  });

  // ── Live migration ────────────────────────────────────────────
  /** The migration to show as live: a running one first, else queued or stopping. */
  protected readonly live = computed<MigrationSummary | null>(() => {
    const recent = this.mig()?.recent ?? [];
    return recent.find((r) => r.status === 'RUNNING') ?? recent.find((r) => LIVE.has(r.status)) ?? null;
  });
  protected readonly liveRoute = computed<FlowRoute | null>(() => {
    const r = this.live();
    return r ? { source: r.sourceType, target: r.targetType } : null;
  });
  protected readonly liveElapsedMs = computed(() => {
    const r = this.live();
    return r?.startedAt ? Math.max(0, this.now() - Date.parse(r.startedAt)) : 0;
  });
  protected readonly liveRate = computed(() => {
    const r = this.live();
    const d = this.liveDetail();
    if (r && d?.id === r.id && d.rowsPerSecond) return d.rowsPerSecond;
    const secs = this.liveElapsedMs() / 1000;
    return r && secs > 1 ? r.rowsWritten / secs : 0;
  });
  /** Up to five tables of the live migration, the busy ones first. */
  protected readonly liveTables = computed<TableTask[]>(() => {
    const r = this.live();
    const d = this.liveDetail();
    if (!r || d?.id !== r.id) return [];
    return [...d.tables].sort((a, b) => (TABLE_ORDER[a.status] ?? 5) - (TABLE_ORDER[b.status] ?? 5)).slice(0, 5);
  });
  protected readonly moreTables = computed(() => Math.max(0, (this.liveDetail()?.tables.length ?? 0) - 5));
  protected readonly liveEta = computed(() => {
    const r = this.live();
    const rate = this.liveRate();
    if (!r || rate <= 0 || r.rowsTotal <= r.rowsWritten) return null;
    return duration(((r.rowsTotal - r.rowsWritten) / rate) * 1000);
  });
  protected readonly liveElapsed = computed(() => duration(this.liveElapsedMs()));
  /** The latest finished migration, for the calm state. */
  protected readonly lastFinished = computed(
    () =>
      (this.mig()?.recent ?? []).find((r) => r.status === 'COMPLETED' || r.status === 'COMPLETED_WITH_WARNINGS') ??
      null,
  );

  // ── First-run checklist ───────────────────────────────────────
  protected readonly steps = computed<Step[]>(() => {
    const c = this.conn();
    const m = this.mig();
    const all: Step[] = [
      {
        key: 'connection',
        title: 'Add a connection',
        text: 'Save a database you want to read from or write to.',
        done: (c?.total ?? 0) > 0,
        link: '/connections',
        query: { new: 1 },
        cta: 'Add connection',
        icon: 'add_link',
        permission: 'CONNECTION_WRITE',
      },
      {
        key: 'test',
        title: 'Test it',
        text: 'One click checks the login and shows the server version.',
        done: (c?.healthy ?? 0) > 0,
        link: '/connections',
        cta: 'Open connections',
        icon: 'network_check',
        permission: 'CONNECTION_WRITE',
      },
      {
        key: 'sync',
        title: 'Sync a schema',
        text: 'Compare two schemas and create what is missing on the target.',
        done: (this.syncRuns() ?? 0) > 0,
        link: '/schema-sync',
        cta: 'Schema sync',
        icon: 'account_tree',
        permission: 'SCHEMA_SYNC',
      },
      {
        key: 'migrate',
        title: 'Run a migration',
        text: 'Copy tables in parallel, cleaning the data on the way if you like.',
        done: (m?.total ?? 0) > 0,
        link: '/migrations/new',
        cta: 'New migration',
        icon: 'rocket_launch',
        permission: 'MIGRATION_RUN',
      },
      {
        key: 'finish',
        title: 'Finish one cleanly',
        text: 'Every table ends with the same row count as its source.',
        done: (m?.completed ?? 0) > 0,
        link: '/migrations',
        cta: 'Migrations',
        icon: 'verified',
        permission: 'MIGRATION_RUN',
      },
    ];
    return all.filter((s) => this.auth.can(s.permission));
  });
  protected readonly stepsDone = computed(() => this.steps().filter((s) => s.done).length);
  protected readonly nextStep = computed(() => this.steps().find((s) => !s.done) ?? null);
  /** Shown to people who can act on it, until every step is done or they hide it. */
  protected readonly showChecklist = computed(() => {
    const steps = this.steps();
    const known =
      (!this.auth.can('CONNECTION_READ') || this.conn() !== null) &&
      (!this.auth.can('MIGRATION_READ') || this.mig() !== null);
    return known && !this.checklistHidden() && steps.length >= 3 && this.stepsDone() < steps.length;
  });

  constructor() {
    this.load();
    const destroyRef = inject(DestroyRef);
    // While something runs: refresh the numbers every 3 s and tick the clock every second.
    const poll = setInterval(() => {
      if (!document.hidden && this.live()) this.loadMigrations();
    }, 3000);
    const clock = setInterval(() => {
      if (!document.hidden && this.live()) this.now.set(Date.now());
    }, 1000);
    destroyRef.onDestroy(() => {
      clearInterval(poll);
      clearInterval(clock);
    });
  }

  protected openPalette(): void {
    this.palette.open.set(true);
  }

  protected hideChecklist(): void {
    localStorage.setItem(CHECKLIST_KEY, '1');
    this.checklistHidden.set(true);
  }

  protected engineColor(label: string): string {
    const t = DATABASE_TYPES.find((x) => DB_META[x].label === label);
    return t ? `linear-gradient(135deg, ${DB_META[t].from}, ${DB_META[t].to})` : 'var(--grad)';
  }

  protected engineLabel(type: string): string {
    return DB_META[type as keyof typeof DB_META]?.label ?? type;
  }

  protected actionLabel(action: string): string {
    return action.toLowerCase().replace(/_/g, ' ');
  }

  protected shortName(service: string): string {
    return service.replace(/-(service|server)$/, '').replace(/^api-/, '');
  }

  protected actionIcon(action: string): string {
    if (action.startsWith('LOGIN')) return 'login';
    if (action === 'LOGOUT') return 'logout';
    if (action.includes('SESSION')) return 'devices';
    if (action.startsWith('CONNECTION')) return 'cable';
    if (action.startsWith('SCHEMA')) return 'account_tree';
    if (action.startsWith('MIGRATION')) return 'rocket_launch';
    if (action.startsWith('USER')) return 'person';
    if (action.startsWith('ROLE')) return 'shield_person';
    return 'bolt';
  }

  protected tableIcon(status: string): string {
    switch (status) {
      case 'COMPLETED':
        return 'check_circle';
      case 'FAILED':
        return 'error';
      case 'STOPPED':
        return 'pause_circle';
      case 'SKIPPED':
        return 'skip_next';
      case 'RUNNING':
        return 'sync';
      default:
        return 'schedule';
    }
  }

  protected tone(status: string): 'danger' | 'success' | 'warning' | 'accent' {
    if (status === 'FAILED') return 'danger';
    if (status === 'COMPLETED') return 'success';
    if (status === 'STOPPED' || status === 'COMPLETED_WITH_WARNINGS') return 'warning';
    return 'accent';
  }

  /** Each widget loads on its own and stays hidden (or a skeleton) when its service is unavailable. */
  private load(): void {
    const ctx = { context: silent() };
    const ignore = () => undefined;
    if (this.auth.can('CONNECTION_READ')) {
      this.connectionsApi.stats(ctx).subscribe({ next: (s) => this.conn.set(s), error: ignore });
    }
    if (this.auth.can('MIGRATION_READ')) {
      this.migrationsApi.stats(ctx).subscribe({
        next: (s) => {
          this.mig.set(s);
          this.loadLiveDetail();
        },
        error: ignore,
      });
    }
    if (this.auth.can('SCHEMA_READ')) {
      this.schemaApi.history(0, 1, ctx).subscribe({ next: (p) => this.syncRuns.set(p.totalElements), error: ignore });
    }
    this.adminApi.stats(ctx).subscribe({ next: (s) => this.admin.set(s), error: ignore });
    if (this.auth.can('SYSTEM_MONITOR')) {
      this.systemApi.health(ctx).subscribe({ next: (h) => this.health.set(h), error: ignore });
    }
  }

  private loadMigrations(): void {
    this.migrationsApi.stats({ context: silent() }).subscribe({
      next: (s) => {
        this.mig.set(s);
        this.now.set(Date.now());
        this.loadLiveDetail();
      },
      error: () => undefined,
    });
  }

  private loadLiveDetail(): void {
    const r = this.live();
    if (!r) {
      this.liveDetail.set(null);
      return;
    }
    this.migrationsApi
      .get(r.id, { context: silent() })
      .subscribe({ next: (d) => this.liveDetail.set(d), error: () => undefined });
  }
}
