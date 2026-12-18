import {
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  effect,
  inject,
  input,
  output,
  signal,
  untracked,
} from '@angular/core';
import { MigrationsApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { COMPARE_STATUS_META } from '../../core/db-meta';
import { num } from '../../core/format';
import { CompareSample, ComparisonDetail, ComparisonSummary, ComparisonTable } from '../../core/models';
import { ToastService } from '../../core/ui.services';
import { ProgressBar } from '../../shared/charts';
import { AgoPipe, DateTimePipe, DurationPipe, NumPipe } from '../../shared/directives';
import { EmptyState, Icon } from '../../shared/ui';

const POLL_MS = 1500;
const HISTORY = 6;

/**
 * A migration's data compare: its source rows (after the column settings) checked against the target rows with the
 * same key. Shows the newest compare live while it runs, every table with what differs, and the earlier compares.
 */
@Component({
  selector: 'dm-data-compare',
  imports: [Icon, EmptyState, ProgressBar, AgoPipe, DateTimePipe, DurationPipe, NumPipe],
  templateUrl: './data-compare.html',
  styleUrl: './data-compare.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DataCompare {
  readonly migrationId = input.required<number>();
  /** The migration's newest compare (it changes when a run compares after itself). */
  readonly latest = input<ComparisonSummary | null>(null);
  /** The migration is queued, running or stopping: the target changes, so no compare starts. */
  readonly migrationActive = input(false);
  /** A compare started or ended: the migration (and its log) is worth reading again. */
  readonly changed = output<void>();

  private readonly api = inject(MigrationsApi);
  private readonly toast = inject(ToastService);
  private readonly auth = inject(AuthService);

  protected readonly meta = COMPARE_STATUS_META;
  protected readonly detail = signal<ComparisonDetail | null>(null);
  protected readonly history = signal<ComparisonSummary[]>([]);
  /** The compare shown, when an earlier one was picked (null: the newest). */
  protected readonly picked = signal<number | null>(null);
  protected readonly starting = signal(false);
  protected readonly stopping = signal(false);
  protected readonly open = signal<Set<number>>(new Set());
  /** Compares whose end was already announced. */
  private readonly announced = new Set<number>();

  protected readonly canCompare = computed(() => this.auth.can('MIGRATION_RUN') && this.auth.can('CONNECTION_USE'));
  protected readonly canStop = computed(() => this.auth.can('MIGRATION_RUN'));
  protected readonly summary = computed(() => this.detail()?.comparison ?? null);
  protected readonly running = computed(() => this.summary()?.status === 'RUNNING');
  protected readonly anyRunning = computed(() => this.running() || this.latest()?.status === 'RUNNING');
  protected readonly current = computed(() => this.detail()?.tables.find((t) => t.status === 'RUNNING') ?? null);
  protected readonly verdict = computed(() => {
    const s = this.summary();
    if (!s) return null;
    const tables = (n: number) => `${num(n)} ${n === 1 ? 'table' : 'tables'}`;
    switch (s.status) {
      case 'EQUAL':
        return {
          title: 'Source and target match',
          text: s.rowsMatching
            ? `${num(s.rowsMatching)} rows in ${tables(s.tableCount)} have the same values on both sides.`
            : `The numbers of rows match in ${tables(s.tableCount)}.`,
        };
      case 'DIFFERENT': {
        const parts = [
          s.rowsDifferent && `${num(s.rowsDifferent)} different`,
          s.rowsMissing && `${num(s.rowsMissing)} missing on the target`,
          s.rowsExtra && `${num(s.rowsExtra)} extra on the target`,
        ].filter(Boolean);
        return {
          title: `${tables(s.tablesDifferent)} of ${s.tableCount} differ`,
          text: parts.length ? `Rows: ${parts.join(', ')}.` : 'The numbers of rows differ.',
        };
      }
      case 'FAILED': {
        const failed = this.detail()?.tables.filter((t) => t.status === 'FAILED' && t.message) ?? [];
        const more = failed.length > 1 ? ` (and ${tables(failed.length - 1)} more)` : '';
        return {
          title: s.tablesFailed ? `${tables(s.tablesFailed)} could not be compared` : 'The compare did not finish',
          text: s.message ?? (failed.length ? `${failed[0].sourceTable}: ${failed[0].message}${more}` : ''),
        };
      }
      case 'STOPPED':
        return { title: 'Stopped', text: s.message ?? 'The compare was stopped before the end.' };
      default:
        return null;
    }
  });

  constructor() {
    // Follow the newest compare unless an earlier one is shown.
    effect(() => {
      const latest = this.latest();
      untracked(() => {
        if (this.picked() !== null) return;
        const shown = this.summary();
        if (!latest) {
          if (shown) this.detail.set(null);
          this.history.set([]);
          return;
        }
        if (!shown || shown.id !== latest.id || shown.status !== latest.status) this.load(latest.id);
        if (!this.history().some((h) => h.id === latest.id && h.status === latest.status)) this.loadHistory();
      });
    });
    const poll = setInterval(() => {
      if (!document.hidden && this.running()) this.load(this.summary()!.id);
    }, POLL_MS);
    inject(DestroyRef).onDestroy(() => clearInterval(poll));
  }

  private load(comparisonId: number): void {
    const before = this.summary();
    this.api.comparison(this.migrationId(), comparisonId, { context: silent() }).subscribe({
      next: (d) => {
        this.detail.set(d);
        const s = d.comparison;
        if (before?.id === s.id && before.status === 'RUNNING' && s.status !== 'RUNNING' && !this.announced.has(s.id)) {
          this.announced.add(s.id);
          this.ended(s);
        }
      },
    });
  }

  private loadHistory(): void {
    this.api.comparisons(this.migrationId(), { size: HISTORY }, { context: silent() }).subscribe({
      next: (p) => this.history.set(p.content),
    });
  }

  /** A compare shown live has ended. */
  private ended(s: ComparisonSummary): void {
    this.loadHistory();
    if (s.afterRun) return; // the run's own end says it
    this.changed.emit();
    if (s.status === 'EQUAL') this.toast.success('Source and target match', `${num(s.rowsMatching)} rows compared`);
    else if (s.status === 'DIFFERENT') this.toast.warn('Differences found', this.verdict()?.text ?? '');
    else if (s.status === 'FAILED') this.toast.error('Data compare failed', this.verdict()?.text ?? '');
  }

  compare(): void {
    if (this.starting()) return;
    this.starting.set(true);
    this.api.compare(this.migrationId()).subscribe({
      next: (d) => {
        this.starting.set(false);
        this.picked.set(null);
        this.detail.set(d);
        this.open.set(new Set());
        this.toast.info('Data compare started', 'Every row is checked; this page follows it.');
        this.loadHistory();
        this.changed.emit();
      },
      error: () => this.starting.set(false),
    });
  }

  stop(): void {
    const s = this.summary();
    if (!s || this.stopping()) return;
    this.stopping.set(true);
    this.api.stopComparison(this.migrationId(), s.id).subscribe({
      next: (d) => {
        this.stopping.set(false);
        this.detail.set(d);
      },
      error: () => this.stopping.set(false),
    });
  }

  /** Shows an earlier compare (or the newest again). */
  pick(h: ComparisonSummary): void {
    const newest = this.history()[0];
    this.picked.set(newest && h.id === newest.id ? null : h.id);
    this.open.set(new Set());
    this.load(h.id);
  }

  toggle(t: ComparisonTable): void {
    this.open.update((s) => {
      const n = new Set(s);
      if (n.has(t.id)) n.delete(t.id);
      else n.add(t.id);
      return n;
    });
  }

  isOpen(t: ComparisonTable): boolean {
    return this.open().has(t.id);
  }

  /** Something to unfold: differing columns, rows found wrong or a note (a failure shows in the row itself). */
  protected expandable(t: ComparisonTable): boolean {
    return t.samples.length > 0 || Object.keys(t.columns).length > 0 || (!!t.message && t.status !== 'FAILED');
  }

  protected columns(t: ComparisonTable): { name: string; count: number }[] {
    return Object.entries(t.columns)
      .map(([name, count]) => ({ name, count }))
      .sort((a, b) => b.count - a.count);
  }

  protected samples(t: ComparisonTable, kind: CompareSample['kind']): CompareSample[] {
    return t.samples.filter((s) => s.kind === kind);
  }

  protected tone(t: ComparisonTable): string {
    return this.meta[t.status].cls || 'muted';
  }

  protected tip(h: ComparisonSummary): string {
    const by = h.afterRun ? `after run ${h.run}` : `by ${h.startedBy ?? 'someone'}`;
    return `${this.meta[h.status].label} · ${by}`;
  }
}
