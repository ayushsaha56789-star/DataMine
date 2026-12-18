import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ConnectionsApi, MigrationsApi } from '../../core/api.services';
import { silent } from '../../core/auth.service';
import { DB_META, deriveName } from '../../core/db-meta';
import { fieldErrors, problemMessage } from '../../core/format';
import {
  ConnectionDto,
  LoadMode,
  MigrationOptions,
  MigrationRequest,
  NameCase,
  TableSpec,
  TransformType,
} from '../../core/models';
import { ConfettiService, ToastService } from '../../core/ui.services';
import { NumPipe } from '../../shared/directives';
import { ConnSchemaPicker, TablePicker } from '../../shared/pickers';
import { DbBadge, Icon, Stepper } from '../../shared/ui';
import { TransformEditor } from './transform-editor';
import { PageArt } from '../../shared/page-art';

const DEFAULT_OPTIONS: MigrationOptions = {
  chunkSize: 1000,
  fetchSize: 2000,
  parallelism: 4,
  loadMode: 'TRUNCATE_INSERT',
  createMissingTables: true,
  nameCase: 'TARGET_DEFAULT',
  includeIndexes: true,
  applyForeignKeys: true,
  resetIdentity: true,
  validateRowCounts: true,
  maxErrorRows: 0,
  compareAfterRun: false,
};

/** Wizard: source → target → tables → optional transforms → options → review & create. */
@Component({
  selector: 'dm-migration-wizard',
  imports: [
    PageArt,
    FormsModule,
    RouterLink,
    Icon,
    DbBadge,
    Stepper,
    ConnSchemaPicker,
    TablePicker,
    TransformEditor,
    NumPipe,
  ],
  templateUrl: './migration-wizard.html',
  styleUrl: './migration-wizard.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class MigrationWizardPage {
  private readonly connectionsApi = inject(ConnectionsApi);
  private readonly api = inject(MigrationsApi);
  private readonly toast = inject(ToastService);
  private readonly confetti = inject(ConfettiService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly steps = ['Source', 'Target', 'Tables', 'Transform', 'Options', 'Review'];
  protected readonly dbMeta = DB_META;
  protected readonly nameCases: { key: NameCase; label: string }[] = [
    { key: 'TARGET_DEFAULT', label: 'Target default' },
    { key: 'PRESERVE', label: 'Keep as is' },
    { key: 'UPPER', label: 'UPPER' },
    { key: 'LOWER', label: 'lower' },
  ];
  protected readonly chunkPresets = [500, 1000, 5000, 10000];

  protected readonly connections = signal<ConnectionDto[]>([]);
  protected readonly catalogue = signal<TransformType[]>([]);
  protected readonly step = signal(0);
  protected readonly sourceId = signal<string | null>(null);
  protected readonly sourceSchema = signal<string | null>(null);
  protected readonly targetId = signal<string | null>(null);
  protected readonly targetSchema = signal<string | null>(null);
  protected readonly selected = signal<string[]>([]);
  /** Per-table settings, keyed by source table name (only tables that were customized). */
  protected readonly specs = signal<Record<string, TableSpec>>({});
  protected readonly options = signal<MigrationOptions>({ ...DEFAULT_OPTIONS });
  protected readonly editing = signal<string | null>(null);

  protected name = '';
  protected description = '';
  protected readonly startNow = signal(true);
  protected readonly saving = signal(false);
  protected readonly errors = signal<Record<string, string>>({});
  protected readonly formError = signal<string | null>(null);
  protected readonly duplicateOf = signal<string | null>(null);

  protected readonly source = computed(() => this.connections().find((c) => c.id === this.sourceId()) ?? null);
  protected readonly target = computed(() => this.connections().find((c) => c.id === this.targetId()) ?? null);

  protected readonly tableSpecs = computed<TableSpec[]>(() =>
    this.selected().map((t) => this.specs()[t] ?? { sourceTable: t }),
  );
  protected readonly customized = computed(() => this.tableSpecs().filter((s) => this.isCustom(s)).length);
  /** Tables that copy only new or changed rows. */
  protected readonly incremental = computed(() => this.tableSpecs().filter((s) => !!s.incrementalColumn).length);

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
        return this.selected().length > 0;
      default:
        return true;
    }
  });

  constructor() {
    this.api
      .transforms({ context: silent() })
      .subscribe({ next: (t) => this.catalogue.set(t), error: () => undefined });
    this.connectionsApi.list({}, { context: silent() }).subscribe({
      next: (list) => {
        this.connections.set(list);
        const q = this.route.snapshot.queryParamMap;
        if (q.get('from')) this.prefillFrom(q.get('from')!);
        else if (q.get('source') && list.some((c) => c.id === q.get('source'))) {
          this.sourceId.set(q.get('source'));
          this.sourceSchema.set(q.get('schema'));
          const t = q.get('tables');
          if (t) this.selected.set(t.split(',').filter(Boolean));
        }
      },
      error: () => undefined,
    });
  }

  // ── Navigation ──────────────────────────────────────────────
  goTo(i: number): void {
    if (i < this.step()) this.step.set(i);
  }

  next(): void {
    if (!this.canNext()) return;
    if (this.step() === 4 && !this.name.trim()) this.name = this.suggestName();
    this.step.update((s) => Math.min(this.steps.length - 1, s + 1));
  }

  back(): void {
    this.step.update((s) => Math.max(0, s - 1));
  }

  // ── Tables & transforms ─────────────────────────────────────
  protected targetName(spec: TableSpec): string {
    return spec.targetTable || deriveName(spec.sourceTable, this.target()?.type, this.options().nameCase);
  }

  protected isCustom(s: TableSpec): boolean {
    return !!(
      s.targetTable ||
      s.whereClause ||
      s.rowLimit ||
      s.columns?.length ||
      s.computedColumns?.length ||
      s.incrementalColumn
    );
  }

  protected settingsOf(s: TableSpec): string[] {
    const out: string[] = [];
    const cols = s.columns ?? [];
    const dropped = cols.filter((c) => c.include === false).length;
    const renamed = cols.filter((c) => c.target).length;
    const retyped = cols.filter((c) => c.targetDataType).length;
    const transforms = cols.reduce((n, c) => n + (c.transforms?.length ?? 0), 0);
    if (s.targetTable) out.push(`→ ${s.targetTable}`);
    if (s.whereClause) out.push('filtered');
    if (s.rowLimit) out.push(`first ${s.rowLimit} rows`);
    if (s.incrementalColumn) out.push(`new rows by ${s.incrementalColumn}`);
    if (renamed) out.push(`${renamed} renamed`);
    if (dropped) out.push(`${dropped} dropped`);
    if (retyped) out.push(`${retyped} retyped`);
    if (transforms) out.push(`${transforms} transform${transforms === 1 ? '' : 's'}`);
    if (s.computedColumns?.length) out.push(`${s.computedColumns.length} computed`);
    return out;
  }

  protected takenNames(except: string): string[] {
    return this.tableSpecs()
      .filter((s) => s.sourceTable !== except)
      .map((s) => this.targetName(s));
  }

  protected specFor(table: string): TableSpec {
    return this.specs()[table] ?? { sourceTable: table };
  }

  saveSpec(spec: TableSpec): void {
    this.specs.update((m) => ({ ...m, [spec.sourceTable]: spec }));
    this.editing.set(null);
    this.toast.success('Settings saved', spec.sourceTable);
    if (spec.incrementalColumn && this.options().loadMode === 'TRUNCATE_INSERT') {
      // emptying the target first would throw away what the earlier runs copied
      this.setLoadMode('UPSERT');
      this.toast.info('Load mode is now “insert or update”', 'Incremental copies add to the target');
    }
  }

  resetSpec(table: string): void {
    this.specs.update((m) => {
      const n = { ...m };
      delete n[table];
      return n;
    });
  }

  removeTable(table: string): void {
    this.selected.update((s) => s.filter((t) => t !== table));
    this.resetSpec(table);
  }

  // ── Options ─────────────────────────────────────────────────
  protected setOption<K extends keyof MigrationOptions>(key: K, value: MigrationOptions[K]): void {
    this.options.update((o) => ({ ...o, [key]: value }));
  }

  protected setNumber(key: 'chunkSize' | 'fetchSize' | 'parallelism' | 'maxErrorRows', raw: string): void {
    const n = Number(raw);
    if (!Number.isNaN(n)) this.setOption(key, n);
  }

  protected setLoadMode(m: LoadMode): void {
    this.setOption('loadMode', m);
  }

  protected modeLabel(m: LoadMode): string {
    return m === 'APPEND' ? 'Append' : m === 'UPSERT' ? 'Insert or update' : 'Replace';
  }

  // ── Create ──────────────────────────────────────────────────
  create(): void {
    const e: Record<string, string> = {};
    if (!this.name.trim()) e['name'] = 'Give the migration a name';
    this.errors.set(e);
    if (Object.keys(e).length) return;
    this.saving.set(true);
    this.formError.set(null);
    const req: MigrationRequest = {
      name: this.name.trim(),
      description: this.description.trim() || null,
      sourceConnectionId: this.sourceId()!,
      sourceSchema: this.sourceSchema()!,
      targetConnectionId: this.targetId()!,
      targetSchema: this.targetSchema()!,
      tables: this.tableSpecs(),
      options: this.options(),
      startNow: this.startNow(),
    };
    this.api.create(req).subscribe({
      next: (m) => {
        this.saving.set(false);
        if (this.startNow()) {
          this.confetti.burst(0.5, 0.25);
          this.toast.success('Migration started', m.name);
        } else {
          this.toast.success('Migration saved as a draft', m.name);
        }
        this.router.navigate(['/migrations', m.id]);
      },
      error: (err) => {
        this.saving.set(false);
        const fe = fieldErrors(err);
        if (Object.keys(fe).length) {
          this.errors.set(this.readableErrors(fe));
        } else {
          this.formError.set(problemMessage(err, 'The migration could not be created'));
        }
      },
    });
  }

  /** Turns `tables[2].columns` into "ORDERS · columns" so the user knows which table to fix. */
  private readableErrors(fe: Record<string, string>): Record<string, string> {
    const out: Record<string, string> = {};
    const specs = this.tableSpecs();
    for (const [k, v] of Object.entries(fe)) {
      const m = /^tables\[(\d+)]\.?(.*)$/.exec(k);
      if (m) {
        const table = specs[Number(m[1])]?.sourceTable ?? `table ${Number(m[1]) + 1}`;
        out[`table:${table}`] = `${m[2] ? m[2] + ': ' : ''}${v}`;
      } else {
        out[k] = v;
      }
    }
    return out;
  }

  protected tableErrors(): { table: string; message: string }[] {
    return Object.entries(this.errors())
      .filter(([k]) => k.startsWith('table:'))
      .map(([k, v]) => ({ table: k.slice(6), message: v }));
  }

  protected otherErrors(): { field: string; message: string }[] {
    return Object.entries(this.errors())
      .filter(([k]) => !k.startsWith('table:') && k !== 'name')
      .map(([field, message]) => ({ field, message }));
  }

  private suggestName(): string {
    const s = this.source();
    const t = this.target();
    if (!s || !t) return '';
    const tables = this.selected();
    const what = tables.length === 1 ? tables[0] : this.sourceSchema();
    return `${what} → ${t.name}`.slice(0, 100);
  }

  /** "Duplicate": start from the settings of an existing migration. */
  private prefillFrom(id: string): void {
    this.api.get(id).subscribe({
      next: (m) => {
        this.duplicateOf.set(m.name);
        this.sourceId.set(m.sourceConnectionId);
        this.sourceSchema.set(m.sourceSchema);
        this.targetId.set(m.targetConnectionId);
        this.targetSchema.set(m.targetSchema);
        this.selected.set(m.tables.map((t) => t.sourceTable));
        const specs: Record<string, TableSpec> = {};
        for (const t of m.tables) {
          const spec: TableSpec = {
            sourceTable: t.sourceTable,
            targetTable: t.targetTable,
            whereClause: t.whereClause,
            rowLimit: t.rowLimit ?? null,
            columns: t.columns ?? [],
            computedColumns: t.computedColumns ?? [],
            incrementalColumn: t.incrementalColumn ?? null,
          };
          // The saved target name is the derived one unless it was set; keep it only when it differs.
          if (spec.targetTable === deriveName(t.sourceTable, m.targetType, m.options.nameCase)) spec.targetTable = null;
          specs[t.sourceTable] = spec;
        }
        this.specs.set(specs);
        this.options.set({ ...DEFAULT_OPTIONS, ...m.options });
        this.name = `${m.name} (copy)`.slice(0, 100);
        this.description = m.description ?? '';
        this.step.set(5);
      },
      error: () => undefined,
    });
  }
}
