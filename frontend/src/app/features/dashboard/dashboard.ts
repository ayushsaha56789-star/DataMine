import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { AdminApi, ConnectionsApi, MigrationsApi, SystemApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { DB_META } from '../../core/db-meta';
import { AdminStats, ConnectionStats, DATABASE_TYPES, MigrationStats, SystemHealth } from '../../core/models';
import { AreaChart, ChartPoint, Donut, DonutSlice, ProgressBar, ProgressRing } from '../../shared/charts';
import { AgoPipe, CanDirective, CompactPipe, NumPipe } from '../../shared/directives';
import { Stat } from '../../shared/stat';
import { Avatar, DbBadge, EmptyState, Icon, StatusChip } from '../../shared/ui';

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
    CanDirective,
    AgoPipe,
    CompactPipe,
    NumPipe,
  ],
  templateUrl: './dashboard.html',
  styleUrl: './dashboard.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DashboardPage {
  protected readonly auth = inject(AuthService);
  private readonly connectionsApi = inject(ConnectionsApi);
  private readonly migrationsApi = inject(MigrationsApi);
  private readonly adminApi = inject(AdminApi);
  private readonly systemApi = inject(SystemApi);

  protected readonly conn = signal<ConnectionStats | null>(null);
  protected readonly mig = signal<MigrationStats | null>(null);
  protected readonly admin = signal<AdminStats | null>(null);
  protected readonly health = signal<SystemHealth | null>(null);

  protected readonly greeting = (() => {
    const h = new Date().getHours();
    if (h < 5) return 'Burning the midnight oil';
    if (h < 12) return 'Good morning';
    if (h < 17) return 'Good afternoon';
    return 'Good evening';
  })();

  protected readonly rowsChart = computed<ChartPoint[]>(() =>
    (this.mig()?.rowsPerDay ?? []).map((d) => ({
      label: new Date(d.date + 'T00:00:00').toLocaleDateString('en', { month: 'short', day: 'numeric' }),
      value: d.rows,
      sub: `${d.jobs} job${d.jobs === 1 ? '' : 's'}`,
    })),
  );
  protected readonly rows14 = computed(() => (this.mig()?.rowsPerDay ?? []).reduce((a, d) => a + d.rows, 0));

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

  private timer: ReturnType<typeof setInterval> | null = null;

  constructor() {
    this.load();
    // Refresh while something is running so progress moves on its own.
    this.timer = setInterval(() => {
      if (!document.hidden && (this.mig()?.running ?? 0) > 0) this.loadMigrations();
    }, 5000);
    inject(DestroyRef).onDestroy(() => this.timer && clearInterval(this.timer));
  }

  protected engineColor(label: string): string {
    const t = DATABASE_TYPES.find((x) => DB_META[x].label === label);
    return t ? `linear-gradient(135deg, ${DB_META[t].from}, ${DB_META[t].to})` : 'var(--grad)';
  }

  protected actionLabel(action: string): string {
    return action.toLowerCase().replace(/_/g, ' ');
  }

  protected shortName(service: string): string {
    return service.replace(/-(service|server)$/, '').replace(/^api-/, '');
  }

  protected actionIcon(action: string): string {
    if (action.startsWith('LOGIN')) return 'login';
    if (action.startsWith('CONNECTION')) return 'cable';
    if (action.startsWith('SCHEMA')) return 'account_tree';
    if (action.startsWith('MIGRATION')) return 'rocket_launch';
    if (action.startsWith('USER')) return 'person';
    if (action.startsWith('ROLE')) return 'shield_person';
    return 'bolt';
  }

  /** Each widget loads on its own and stays hidden (or a skeleton) when its service is unavailable. */
  private load(): void {
    const ctx = { context: silent() };
    const ignore = () => undefined;
    if (this.auth.can('CONNECTION_READ')) {
      this.connectionsApi.stats(ctx).subscribe({ next: (s) => this.conn.set(s), error: ignore });
    }
    if (this.auth.can('MIGRATION_READ')) {
      this.migrationsApi.stats(ctx).subscribe({ next: (s) => this.mig.set(s), error: ignore });
    }
    this.adminApi.stats(ctx).subscribe({ next: (s) => this.admin.set(s), error: ignore });
    if (this.auth.can('SYSTEM_MONITOR')) {
      this.systemApi.health(ctx).subscribe({ next: (h) => this.health.set(h), error: ignore });
    }
  }

  private loadMigrations(): void {
    this.migrationsApi.stats({ context: silent() }).subscribe({ next: (s) => this.mig.set(s), error: () => undefined });
  }
}
