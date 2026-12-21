import { ChangeDetectionStrategy, Component, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { MigrationsApi } from '../../core/api.services';
import { silent } from '../../core/auth.service';
import { RUN_OUTCOME_META } from '../../core/db-meta';
import { dateTime, duration, num } from '../../core/format';
import { RunRecord } from '../../core/models';
import { AgoPipe, DateTimePipe, DurationPipe, NumPipe } from '../../shared/directives';
import { EmptyState, Icon } from '../../shared/ui';
import { TraceRef } from '../../shared/trace-ref';

const PAGE = 20;
const BARS = 30;

/** A migration's runs, newest first: by hand or by its schedule, with the times the schedule skipped. */
@Component({
  selector: 'dm-run-history',
  imports: [Icon, EmptyState, AgoPipe, DateTimePipe, DurationPipe, NumPipe, TraceRef],
  templateUrl: './run-history.html',
  styleUrl: './run-history.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class RunHistory {
  readonly migrationId = input.required<number>();
  /** Changes when a run begins or ends, so the history is read again. */
  readonly version = input<string>('');
  /** Insert-or-update migrations show how many rows were updated. */
  readonly upsert = input(false);

  private readonly api = inject(MigrationsApi);

  protected readonly meta = RUN_OUTCOME_META;
  protected readonly runs = signal<RunRecord[] | null>(null);
  protected readonly total = signal(0);
  protected readonly page = signal(0);
  protected readonly hasMore = signal(false);
  protected readonly loading = signal(false);
  protected readonly failed = signal(false);

  /** The latest runs as bars, oldest on the left. */
  protected readonly bars = computed(() => {
    const runs = (this.runs() ?? []).slice(0, BARS).reverse();
    const longest = Math.max(1, ...runs.map((r) => r.durationMs ?? 0));
    return runs.map((r) => ({
      run: r,
      height: r.run === null ? 14 : Math.max(8, Math.round(((r.durationMs ?? 0) / longest) * 100)),
      tip: this.tip(r),
    }));
  });
  protected readonly summary = computed(() => {
    const runs = (this.runs() ?? []).filter((r) => r.run !== null);
    const finished = runs.filter((r) => r.outcome !== 'RUNNING' && r.durationMs !== null);
    const ok = runs.filter((r) => r.outcome === 'COMPLETED' || r.outcome === 'COMPLETED_WITH_WARNINGS').length;
    const avg = finished.length ? finished.reduce((n, r) => n + (r.durationMs ?? 0), 0) / finished.length : null;
    return {
      ok,
      avg,
      scheduled: (this.runs() ?? []).filter((r) => r.trigger === 'SCHEDULE').length,
    };
  });

  constructor() {
    effect(() => {
      this.migrationId();
      this.version();
      untracked(() => this.load(0));
    });
  }

  load(page: number): void {
    this.loading.set(true);
    this.api.runs(this.migrationId(), { page, size: PAGE }, { context: silent() }).subscribe({
      next: (p) => {
        this.loading.set(false);
        this.failed.set(false);
        this.page.set(p.page);
        this.total.set(p.totalElements);
        this.hasMore.set(p.page + 1 < p.totalPages);
        this.runs.update((old) => (page === 0 || !old ? p.content : [...old, ...p.content]));
      },
      error: () => {
        this.loading.set(false);
        this.failed.set(true);
        if (this.runs() === null) this.runs.set([]);
      },
    });
  }

  protected more(): void {
    this.load(this.page() + 1);
  }

  protected tone(r: RunRecord): string {
    return this.meta[r.outcome].cls || 'muted';
  }

  private tip(r: RunRecord): string {
    const what = r.run === null ? 'Scheduled time' : `Run ${r.run}`;
    const parts = [what, this.meta[r.outcome].label, dateTime(r.startedAt)];
    if (r.run !== null) parts.push(duration(r.durationMs), `${num(r.rowsWritten)} rows`);
    return parts.join(' · ');
  }
}
