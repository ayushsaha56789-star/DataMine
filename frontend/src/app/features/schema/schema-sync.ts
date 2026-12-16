import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ConnectionsApi, SchemaApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { DB_META, deriveName } from '../../core/db-meta';
import { fieldErrors, problemMessage } from '../../core/format';
import {
  ApplyPhase,
  ApplyResult,
  ConnectionDto,
  ExistingTableStrategy,
  NameCase,
  PlanAction,
  SyncOptions,
  SyncPlan,
  SyncRequest,
  TablePlan,
} from '../../core/models';
import { ConfettiService, ConfirmService, ToastService } from '../../core/ui.services';
import { CanDirective, DurationPipe } from '../../shared/directives';
import { ConnSchemaPicker, TablePicker } from '../../shared/pickers';
import { SqlViewer } from '../../shared/sql-viewer';
import { DbBadge, EmptyState, Icon, Stepper } from '../../shared/ui';
import { ACTION_META, RUN_STATUS_META, TARGET_STATUS_LABEL } from './plan-meta';
import { PageArt } from '../../shared/page-art';

type Filter = 'ALL' | PlanAction | 'WARN';

const DEFAULT_OPTIONS: SyncOptions = {
  nameCase: 'TARGET_DEFAULT',
  includePrimaryKeys: true,
  includeIndexes: true,
  includeForeignKeys: true,
  includeDefaults: true,
  includeIdentity: true,
  existingTableStrategy: 'ALTER_ADD_COLUMNS',
};

/** Wizard: source → target → tables → options → reviewed plan → apply. */
@Component({
  selector: 'dm-schema-sync',
  imports: [
    PageArt,
    FormsModule,
    RouterLink,
    Icon,
    DbBadge,
    EmptyState,
    Stepper,
    ConnSchemaPicker,
    TablePicker,
    SqlViewer,
    CanDirective,
    DurationPipe,
  ],
  templateUrl: './schema-sync.html',
  styleUrl: './schema-sync.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SchemaSyncPage {
  protected readonly auth = inject(AuthService);
  private readonly connectionsApi = inject(ConnectionsApi);
  private readonly api = inject(SchemaApi);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);
  private readonly confetti = inject(ConfettiService);
  private readonly route = inject(ActivatedRoute);

  protected readonly steps = ['Source', 'Target', 'Tables', 'Options', 'Review & apply'];
  protected readonly actionMeta = ACTION_META;
  protected readonly actions: PlanAction[] = ['CREATE', 'ALTER', 'RECREATE', 'SKIP', 'NONE'];
  protected readonly statusLabel = TARGET_STATUS_LABEL;
  protected readonly runMeta = RUN_STATUS_META;
  protected readonly dbMeta = DB_META;
  protected readonly nameCases: { key: NameCase; label: string }[] = [
    { key: 'TARGET_DEFAULT', label: 'Target default' },
    { key: 'PRESERVE', label: 'Keep as is' },
    { key: 'UPPER', label: 'UPPER' },
    { key: 'LOWER', label: 'lower' },
  ];
  protected readonly strategies: { key: ExistingTableStrategy; title: string; icon: string; desc: string }[] = [
    {
      key: 'ALTER_ADD_COLUMNS',
      title: 'Add missing columns',
      icon: 'playlist_add',
      desc: 'Safe default. Never changes or drops anything.',
    },
    { key: 'SKIP', title: 'Leave them alone', icon: 'redo', desc: 'Only create tables that are missing.' },
    {
      key: 'DROP_AND_CREATE',
      title: 'Drop & recreate',
      icon: 'delete_forever',
      desc: 'Rebuild from the source. Their rows are lost.',
    },
  ];

  protected readonly connections = signal<ConnectionDto[]>([]);
  protected readonly step = signal(0);
  protected readonly sourceId = signal<string | null>(null);
  protected readonly sourceSchema = signal<string | null>(null);
  protected readonly targetId = signal<string | null>(null);
  protected readonly targetSchema = signal<string | null>(null);
  protected readonly tables = signal<string[]>([]);
  protected readonly options = signal<SyncOptions>({ ...DEFAULT_OPTIONS });

  protected readonly plan = signal<SyncPlan | null>(null);
  protected readonly planning = signal(false);
  protected readonly planError = signal<string | null>(null);
  protected readonly filter = signal<Filter>('ALL');
  protected readonly open = signal<Set<string>>(new Set());

  protected readonly phase = signal<ApplyPhase>('ALL');
  protected readonly continueOnError = signal(false);
  protected readonly dropAck = signal(false);
  protected readonly applying = signal(false);
  protected readonly result = signal<ApplyResult | null>(null);
  protected readonly applyError = signal<string | null>(null);

  protected readonly source = computed(() => this.connections().find((c) => c.id === this.sourceId()) ?? null);
  protected readonly target = computed(() => this.connections().find((c) => c.id === this.targetId()) ?? null);

  protected readonly canNext = computed(() => {
    switch (this.step()) {
      case 0:
        return !!this.sourceId() && !!this.sourceSchema();
      case 1:
        return (
          !!this.targetId() &&
          !!this.targetSchema() &&
          !(this.targetId() === this.sourceId() && this.targetSchema() === this.sourceSchema())
        );
      case 2:
        return this.tables().length > 0;
      default:
        return true;
    }
  });

  protected readonly recreates = computed(() => (this.plan()?.tables ?? []).filter((t) => t.action === 'RECREATE'));
  protected readonly needsDropAck = computed(() => this.recreates().length > 0 && this.phase() !== 'FOREIGN_KEYS');

  protected readonly visibleTables = computed(() => {
    const f = this.filter();
    return (this.plan()?.tables ?? []).filter((t) =>
      f === 'ALL' ? true : f === 'WARN' ? t.warnings.length > 0 || t.columns.some((c) => c.warning) : t.action === f,
    );
  });

  protected readonly allStatements = computed(() => {
    const p = this.plan();
    if (!p) return [];
    const phase = this.phase();
    const tables =
      phase === 'FOREIGN_KEYS' ? [] : [...p.foreignKeyDropStatements, ...p.tables.flatMap((t) => t.statements)];
    return phase === 'TABLES' ? tables : [...tables, ...p.foreignKeyStatements];
  });

  protected readonly scriptName = computed(() => {
    const p = this.plan();
    return p
      ? `sync_${p.source.schema}_to_${p.target.type.toLowerCase()}_${p.target.schema}.sql`.toLowerCase()
      : 'sync.sql';
  });

  constructor() {
    this.connectionsApi.list({}, { context: silent() }).subscribe({
      next: (list) => {
        this.connections.set(list);
        const q = this.route.snapshot.queryParamMap;
        const src = q.get('source');
        if (src && list.some((c) => c.id === src)) {
          this.sourceId.set(src);
          if (q.get('schema')) this.sourceSchema.set(q.get('schema'));
          const t = q.get('tables');
          if (t) this.tables.set(t.split(',').filter(Boolean));
        }
      },
      error: () => undefined,
    });
  }

  protected setOption<K extends keyof SyncOptions>(key: K, value: SyncOptions[K]): void {
    this.options.update((o) => ({ ...o, [key]: value }));
  }

  protected example(name: string): string {
    return deriveName(name, this.target()?.type, this.options().nameCase);
  }

  goTo(i: number): void {
    if (i < this.step()) this.step.set(i);
  }

  next(): void {
    if (!this.canNext()) return;
    if (this.step() === 3) {
      this.step.set(4);
      this.makePlan();
    } else {
      this.step.update((s) => s + 1);
    }
  }

  back(): void {
    this.step.update((s) => Math.max(0, s - 1));
  }

  makePlan(): void {
    this.planning.set(true);
    this.planError.set(null);
    this.plan.set(null);
    this.result.set(null);
    this.applyError.set(null);
    this.dropAck.set(false);
    this.api.plan(this.request()).subscribe({
      next: (p) => {
        this.planning.set(false);
        this.plan.set(p);
        // Open the first table that changes something, so the SQL is one glance away.
        const first = p.tables.find((t) => t.action !== 'NONE');
        this.open.set(new Set(first ? [first.sourceTable] : []));
        this.filter.set('ALL');
      },
      error: (e) => {
        this.planning.set(false);
        const fe = fieldErrors(e);
        this.planError.set(
          Object.keys(fe).length ? Object.values(fe).join(' · ') : problemMessage(e, 'Could not build the plan'),
        );
      },
    });
  }

  toggle(t: TablePlan): void {
    this.open.update((s) => {
      const n = new Set(s);
      if (n.has(t.sourceTable)) n.delete(t.sourceTable);
      else n.add(t.sourceTable);
      return n;
    });
  }

  isOpen(t: TablePlan): boolean {
    return this.open().has(t.sourceTable);
  }

  expandAll(on: boolean): void {
    this.open.set(new Set(on ? (this.plan()?.tables ?? []).map((t) => t.sourceTable) : []));
  }

  count(action: PlanAction): number {
    return (this.plan()?.tables ?? []).filter((t) => t.action === action).length;
  }

  async apply(): Promise<void> {
    const p = this.plan();
    if (!p) return;
    const drops = this.needsDropAck() ? this.recreates().map((t) => t.targetTable) : [];
    if (drops.length && !this.dropAck()) {
      this.toast.warn('Confirm the drops first', 'Tick the box under the list of tables that will be recreated.');
      return;
    }
    const n = this.allStatements().length;
    const ok = await this.confirm.ask({
      title: `Run ${n} statement${n === 1 ? '' : 's'} on ${p.target.connectionName}?`,
      message: drops.length
        ? `${drops.length} table(s) will be dropped and created again, losing their rows: ${drops.join(', ')}. The server rebuilds the plan before running, so only what you reviewed runs.`
        : 'DDL changes the target schema right away. The server rebuilds the plan before running, so only what you reviewed runs.',
      confirmText: 'Apply now',
      danger: drops.length > 0,
      icon: 'play_circle',
      requireText: drops.length ? 'DROP' : undefined,
    });
    if (!ok) return;
    this.applying.set(true);
    this.applyError.set(null);
    this.api
      .apply({
        ...this.request(),
        phase: this.phase(),
        continueOnError: this.continueOnError(),
        confirmDropTables: drops,
      })
      .subscribe({
        next: (r) => {
          this.applying.set(false);
          this.result.set(r);
          if (r.status === 'SUCCESS') {
            this.confetti.burst();
            this.toast.success('Schema synced', `${r.executed} statements in ${(r.durationMs / 1000).toFixed(1)} s`);
          } else {
            this.toast.warn(
              r.status === 'PARTIAL' ? 'Partly applied' : 'Apply failed',
              `${r.failed} statement(s) failed`,
            );
          }
        },
        error: (e) => {
          this.applying.set(false);
          const fe = fieldErrors(e);
          if (fe['confirmDropTables']) {
            this.applyError.set(
              `The target changed since this plan was made: ${fe['confirmDropTables']}. Refresh the plan and review it again.`,
            );
          } else if (e instanceof HttpErrorResponse && e.status === 403) {
            this.applyError.set('Your role cannot apply DDL (needs the "Apply schema changes" permission).');
          } else {
            this.applyError.set(problemMessage(e, 'Apply failed'));
          }
        },
      });
  }

  restart(): void {
    this.plan.set(null);
    this.result.set(null);
    this.step.set(0);
  }

  private request(): SyncRequest {
    return {
      sourceConnectionId: this.sourceId()!,
      sourceSchema: this.sourceSchema()!,
      targetConnectionId: this.targetId()!,
      targetSchema: this.targetSchema()!,
      tables: this.tables(),
      options: this.options(),
    };
  }
}
