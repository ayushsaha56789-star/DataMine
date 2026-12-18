import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Title } from '@angular/platform-browser';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { EMPTY, expand, map, Observable, reduce } from 'rxjs';
import { MigrationsApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { COMPARE_STATUS_META, DB_META, RUN_OUTCOME_META, STATUS_META, TASK_STATUS_META } from '../../core/db-meta';
import { downloadText, duration, num, problemMessage } from '../../core/format';
import {
  CellValue,
  ComparisonDetail,
  ComparisonTable,
  MigrationDetail,
  MigrationLog,
  RunRecord,
  TableTask,
} from '../../core/models';
import { toCsv } from '../../core/sql-text';
import { Icon, Logo } from '../../shared/ui';
import { optionRows, tableSettings } from './migration-text';

/** Log lines read for the report: 500 a request, at most this many requests. */
const LOG_PAGES = 40;
/** Warnings and errors shown (the newest). */
const PROBLEMS_SHOWN = 100;

type Tone = 'ok' | 'warn' | 'bad' | 'info' | '';

/** A cls of the status tables (success, warning, danger, accent, info) as a tone of the printed page. */
function tone(cls: string): Tone {
  return cls === 'success' ? 'ok' : cls === 'warning' ? 'warn' : cls === 'danger' ? 'bad' : cls ? 'info' : '';
}

/** 18 Dec 2026, 15:48 */
function fullDate(iso: string | null | undefined): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '—';
  return d.toLocaleString('en-GB', {
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  });
}

/**
 * A migration on one printable page: what it copied, the checks (row counts, the latest data compare), its options,
 * recent runs, and the warnings and errors of its latest run. "Print" saves it as a PDF; the tables also come as CSV.
 */
@Component({
  selector: 'dm-migration-report',
  imports: [RouterLink, Icon, Logo],
  templateUrl: './migration-report.html',
  styleUrl: './migration-report.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class MigrationReportPage {
  private readonly api = inject(MigrationsApi);
  private readonly auth = inject(AuthService);
  private readonly title = inject(Title);
  protected readonly id = Number(inject(ActivatedRoute).snapshot.paramMap.get('id'));

  protected readonly m = signal<MigrationDetail | null>(null);
  protected readonly runs = signal<RunRecord[] | null>(null);
  protected readonly compare = signal<ComparisonDetail | null | undefined>(undefined);
  private readonly logs = signal<MigrationLog[] | null>(null);
  /** The log could not be read whole (too long, or an error): the list may miss lines. */
  protected readonly logsPartial = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly missing = signal(false);
  protected readonly generated = signal(fullDate(new Date().toISOString()));

  protected readonly db = DB_META;
  protected readonly statusMeta = STATUS_META;
  protected readonly taskMeta = TASK_STATUS_META;
  protected readonly outcomeMeta = RUN_OUTCOME_META;
  protected readonly compareMeta = COMPARE_STATUS_META;
  protected readonly tone = tone;
  protected readonly date = fullDate;
  protected readonly num = num;
  protected readonly duration = duration;
  protected readonly settingsOf = tableSettings;

  protected readonly preparedBy = computed(() => {
    const u = this.auth.user();
    return u?.fullName || u?.username || '';
  });

  /** Everything is in: the page can be printed as it is. */
  protected readonly ready = computed(
    () => !!this.m() && this.runs() !== null && this.logs() !== null && this.compare() !== undefined,
  );

  protected readonly options = computed(() => {
    const m = this.m();
    return m ? optionRows(m.options) : [];
  });

  /** The tables of the latest data compare, by source and target table. */
  private readonly compared = computed(() => {
    const out = new Map<string, ComparisonTable>();
    for (const t of this.compare()?.tables ?? []) out.set(`${t.sourceTable}\n${t.targetTable}`, t);
    return out;
  });

  protected readonly checks = computed(() => {
    const tables = this.m()?.tables ?? [];
    return {
      checked: tables.filter((t) => t.validation).length,
      match: tables.filter((t) => t.validation === 'MATCH').length,
      mismatch: tables.filter((t) => t.validation === 'MISMATCH').length,
      failed: tables.filter((t) => t.status === 'FAILED').length,
    };
  });

  /** One sentence on how the migration went, for the top of the page. */
  protected readonly verdict = computed(() => {
    const m = this.m();
    if (!m) return '';
    const rows = `${num(m.rowsWritten)} ${m.rowsWritten === 1 ? 'row' : 'rows'}`;
    const tables = `${m.tablesCompleted} of ${m.tableCount} tables`;
    switch (m.status) {
      case 'DRAFT':
        return 'This migration has not run yet.';
      case 'QUEUED':
      case 'RUNNING':
      case 'STOPPING':
        return `Running now: ${tables} done and ${rows} written so far. The figures below will change.`;
      case 'STOPPED':
        return `Stopped after ${tables} and ${rows}. Resume it to copy the rest.`;
      case 'FAILED':
        return `Failed after ${tables}: ${m.errorMessage ?? 'see the warnings and errors below'}.`;
      default: {
        const c = this.checks();
        const parts = [`Copied ${rows} in ${duration(m.durationMs)}`];
        if (c.checked) {
          parts.push(
            c.mismatch
              ? `row counts differ on ${c.mismatch} of ${c.checked} tables`
              : `row counts match on all ${c.checked} tables checked`,
          );
        }
        const cmp = this.currentCompare();
        if (cmp?.status === 'EQUAL') parts.push('the data compare found the data equal');
        if (cmp?.status === 'DIFFERENT')
          parts.push(`the data compare found ${cmp.tablesDifferent} of ${cmp.tableCount} tables different`);
        if (cmp?.status === 'FAILED') parts.push('the data compare failed');
        if (m.warnings) parts.push(`${m.warnings} ${m.warnings === 1 ? 'warning' : 'warnings'}`);
        return parts.join('; ') + '.';
      }
    }
  });

  /** The latest data compare when it checked what the latest run left (an older one says nothing about it). */
  private readonly currentCompare = computed(() => {
    const c = this.compare()?.comparison;
    return c && c.run === this.m()?.run ? c : null;
  });

  /** The verdict's colour: a run that ended well turns amber when a check of its data disagrees. */
  protected readonly verdictTone = computed((): Tone => {
    const m = this.m();
    if (!m) return '';
    const base = tone(STATUS_META[m.status].cls);
    const doubt = this.checks().mismatch > 0 || ['DIFFERENT', 'FAILED'].includes(this.currentCompare()?.status ?? '');
    return base === 'ok' && doubt ? 'warn' : base;
  });

  protected readonly compareSentence = computed(() => {
    const c = this.compare()?.comparison;
    if (!c) return '';
    const when = c.run ? `the target as run ${c.run} left it` : 'the target';
    switch (c.status) {
      case 'EQUAL':
        return `The data of all ${c.tableCount} tables was equal on ${when} (${num(c.rowsCompared)} rows compared).`;
      case 'DIFFERENT':
        return `${c.tablesDifferent} of ${c.tableCount} tables were different on ${when}.`;
      case 'FAILED':
        return `The compare failed${c.tablesFailed ? ` on ${c.tablesFailed} tables` : ''}.`;
      case 'STOPPED':
        return `The compare was stopped after ${c.tablesDone} of ${c.tableCount} tables.`;
      default:
        return `The compare is running: ${c.tablesDone} of ${c.tableCount} tables so far.`;
    }
  });

  /** Warnings and errors of the latest run (of all its attempts), newest last. */
  private readonly problemsAll = computed(() => {
    const m = this.m();
    const logs = this.logs();
    if (!m || !logs) return [];
    const since = this.runs()?.find((r) => r.run === m.run)?.startedAt ?? m.startedAt;
    const from = since ? new Date(since).getTime() - 1000 : 0;
    return logs.filter((l) => new Date(l.timestamp).getTime() >= from);
  });
  protected readonly problems = computed(() => this.problemsAll().slice(-PROBLEMS_SHOWN));
  protected readonly problemsHidden = computed(() => Math.max(0, this.problemsAll().length - PROBLEMS_SHOWN));

  constructor() {
    this.load();
  }

  load(): void {
    this.error.set(null);
    this.api.get(this.id, { context: silent() }).subscribe({
      next: (m) => {
        this.m.set(m);
        this.title.setTitle(`${m.name} · migration report · DataMine`);
        this.generated.set(fullDate(new Date().toISOString()));
        this.loadRest(m);
      },
      error: (e: HttpErrorResponse) => {
        if (e.status === 404) this.missing.set(true);
        else this.error.set(problemMessage(e, 'Could not read the migration'));
      },
    });
  }

  private loadRest(m: MigrationDetail): void {
    this.api.runs(m.id, { size: 10 }, { context: silent() }).subscribe({
      next: (p) => this.runs.set(p.content),
      error: () => this.runs.set([]),
    });
    if (m.comparison) {
      this.api.comparison(m.id, m.comparison.id, { context: silent() }).subscribe({
        next: (c) => this.compare.set(c),
        error: () => this.compare.set(null),
      });
    } else {
      this.compare.set(null);
    }
    this.problemLines(m.id).subscribe({
      next: (lines) => this.logs.set(lines),
      error: () => {
        this.logsPartial.set(true);
        this.logs.set([]);
      },
    });
  }

  /** The warnings and errors in the log, read 500 lines at a time from the oldest. */
  private problemLines(id: number): Observable<MigrationLog[]> {
    let pages = 0;
    const page = (after: number) => this.api.logs(id, after, { context: silent() }).pipe(map((lines) => ({ lines })));
    return page(0).pipe(
      expand(({ lines }) => {
        pages++;
        if (lines.length < 500) return EMPTY;
        if (pages >= LOG_PAGES) {
          this.logsPartial.set(true);
          return EMPTY;
        }
        return page(lines[lines.length - 1].id);
      }),
      reduce((all, { lines }) => all.concat(lines.filter((l) => l.level !== 'INFO')), [] as MigrationLog[]),
    );
  }

  protected compareOf(t: TableTask): ComparisonTable | undefined {
    return this.compared().get(`${t.sourceTable}\n${t.targetTable}`);
  }

  protected print(): void {
    window.print();
  }

  /** The tables, one row each, for a spreadsheet. */
  protected downloadCsv(): void {
    const m = this.m();
    if (!m) return;
    const head = [
      'Source table',
      'Target table',
      'Status',
      'Rows in source',
      'Rows read',
      'Rows written',
      'Rows inserted',
      'Rows updated',
      'Rows skipped',
      'Rows in target',
      'Row count check',
      'Data compare',
      'Rows missing',
      'Rows different',
      'Rows extra',
      'Seconds',
      'Incremental column',
      'Settings',
      'Error',
    ];
    const numeric = new Set([3, 4, 5, 6, 7, 8, 9, 12, 13, 14, 15]);
    const rows: CellValue[][] = m.tables.map((t) => {
      const c = this.compareOf(t);
      return [
        t.sourceTable,
        t.targetTable,
        TASK_STATUS_META[t.status].label,
        t.rowsTotal,
        t.rowsRead,
        t.rowsWritten,
        t.rowsInserted ?? null,
        t.rowsUpdated ?? null,
        t.rowsSkipped,
        t.targetRowCount,
        t.validation === 'MATCH' ? 'match' : t.validation === 'MISMATCH' ? 'differ' : '',
        c ? COMPARE_STATUS_META[c.status].label : '',
        c ? c.missing : null,
        c ? c.different : null,
        c ? c.extra : null,
        t.durationMs == null ? null : Math.round(t.durationMs / 100) / 10,
        t.incrementalColumn ?? '',
        tableSettings(t).join('; '),
        t.errorMessage ?? '',
      ];
    });
    const columns = head.map((name, i) => ({ name, type: '', kind: '', numeric: numeric.has(i) }));
    const file =
      m.name
        .toLowerCase()
        .replace(/[^a-z0-9]+/g, '-')
        .replace(/^-+|-+$/g, '') || `migration-${m.id}`;
    downloadText(`${file}-report.csv`, toCsv(columns, rows), 'text/csv');
  }
}
