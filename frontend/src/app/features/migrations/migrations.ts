import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { MigrationsApi } from '../../core/api.services';
import { silent } from '../../core/auth.service';
import { STATUS_META } from '../../core/db-meta';
import { problemMessage, timeUntil } from '../../core/format';
import { ACTIVE_STATUSES, MigrationStats, MigrationStatus, MigrationSummary, Page } from '../../core/models';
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

/** All migrations with live progress; refreshes itself while something runs. */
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
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class MigrationsPage {
  private readonly api = inject(MigrationsApi);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly filters = FILTERS;
  protected readonly statusMeta = STATUS_META;

  protected readonly status = signal<MigrationStatus | null>(
    (this.route.snapshot.queryParamMap.get('status') as MigrationStatus | null) ?? null,
  );
  protected readonly search = signal('');
  protected readonly page = signal<Page<MigrationSummary> | null>(null);
  protected readonly stats = signal<MigrationStats | null>(null);
  protected readonly error = signal<string | null>(null);

  protected readonly anyActive = computed(() =>
    (this.page()?.content ?? []).some((m) => ACTIVE_STATUSES.includes(m.status)),
  );

  private searchTimer: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    this.load(0);
    const timer = setInterval(() => {
      if (!document.hidden && (this.anyActive() || (this.stats()?.running ?? 0) > 0))
        this.load(this.page()?.page ?? 0, true);
    }, 3000);
    inject(DestroyRef).onDestroy(() => clearInterval(timer));
  }

  setStatus(s: MigrationStatus | null): void {
    this.status.set(s);
    this.router.navigate([], { queryParams: { status: s }, replaceUrl: true });
    this.load(0);
  }

  onSearch(v: string): void {
    this.search.set(v);
    if (this.searchTimer) clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => this.load(0), 300);
  }

  load(page: number, quiet = false): void {
    const opts = quiet ? { context: silent() } : {};
    this.api
      .list({ status: this.status() ?? undefined, search: this.search() || undefined, page, size: 12 }, opts)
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
