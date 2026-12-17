import { ChangeDetectionStrategy, Component, computed, inject, input, OnInit, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ConnectionsApi, MigrationsApi } from '../../core/api.services';
import { silent } from '../../core/auth.service';
import { DB_META, deriveName } from '../../core/db-meta';
import { cellText, fieldErrors, problemMessage } from '../../core/format';
import {
  CellValue,
  ColumnSpec,
  COMPUTED_KINDS,
  ComputedKind,
  DatabaseType,
  NameCase,
  PORTABLE_TYPES,
  TableDetail,
  TableSpec,
  TransformParam,
  TransformPreview,
  TransformSpec,
  TransformType,
} from '../../core/models';
import { Drawer } from '../../shared/overlays';
import { Icon } from '../../shared/ui';

interface ColumnRow {
  source: string;
  sourceType: string;
  pk: boolean;
  nullable: boolean;
  include: boolean;
  target: string;
  targetDataType: string;
  transforms: TransformSpec[];
}

interface ComputedRow {
  target: string;
  dataType: string;
  kind: ComputedKind;
  value: string;
}

/** Column types an incremental copy can follow: numbers, dates and timestamps (not floats or times of day). */
const GROWING_TYPE =
  /^(tinyint|smallint|int|integer|bigint|int2|int4|int8|smallserial|serial|serial2|serial4|serial8|bigserial|number|numeric|decimal|dec|date|datetime|datetime2|smalldatetime|datetimeoffset|timestamp|timestamptz)\b/;

const KIND_HELP: Record<ComputedKind, string> = {
  CONSTANT: 'The same value in every row',
  NOW: 'The time the row is copied',
  UUID: 'A random UUID per row',
  TEMPLATE: 'Text with {COLUMN} placeholders, e.g. {FIRST_NAME} {LAST_NAME}',
};

/**
 * Optional per-table settings of a migration: target name, row filter and limit, column renames / drops / types,
 * transform chains, computed columns, and a before/after preview on real rows.
 */
@Component({
  selector: 'dm-transform-editor',
  imports: [FormsModule, Drawer, Icon],
  templateUrl: './transform-editor.html',
  styleUrl: './transform-editor.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TransformEditor implements OnInit {
  readonly connectionId = input.required<string>();
  readonly schema = input.required<string>();
  readonly spec = input.required<TableSpec>();
  readonly targetType = input<DatabaseType | null>(null);
  readonly sourceType = input<DatabaseType | null>(null);
  readonly nameCase = input<NameCase>('TARGET_DEFAULT');
  readonly catalogue = input<TransformType[]>([]);
  /** Target table names already used by the other tables of the migration. */
  readonly takenNames = input<string[]>([]);
  readonly closed = output<void>();
  readonly saved = output<TableSpec>();

  private readonly connections = inject(ConnectionsApi);
  private readonly migrations = inject(MigrationsApi);

  protected readonly portableTypes = PORTABLE_TYPES;
  protected readonly kinds = COMPUTED_KINDS;
  protected readonly kindHelp = KIND_HELP;
  protected readonly dbMeta = DB_META;

  protected readonly detail = signal<TableDetail | null>(null);
  protected readonly loadError = signal<string | null>(null);
  protected readonly rows = signal<ColumnRow[]>([]);
  protected readonly computedRows = signal<ComputedRow[]>([]);
  protected targetTable = '';
  protected whereClause = '';
  protected rowLimit: number | null = null;
  protected incrementalColumn = '';

  /** Column whose transform picker is open, and the transform being edited ("column:index"). */
  protected readonly pickerFor = signal<string | null>(null);
  protected readonly pickerSearch = signal('');
  protected readonly editing = signal<string | null>(null);
  protected readonly colSearch = signal('');
  protected readonly errors = signal<Record<string, string>>({});

  protected readonly preview = signal<TransformPreview | null>(null);
  protected readonly previewing = signal(false);
  protected readonly previewError = signal<string | null>(null);
  protected readonly previewLimit = signal(10);

  protected readonly categories = computed(() => {
    const q = this.pickerSearch().trim().toLowerCase();
    const map = new Map<string, TransformType[]>();
    for (const t of this.catalogue()) {
      if (q && !`${t.label} ${t.type} ${t.description} ${t.category}`.toLowerCase().includes(q)) continue;
      map.set(t.category, [...(map.get(t.category) ?? []), t]);
    }
    return [...map.entries()].map(([name, items]) => ({ name, items }));
  });

  protected readonly visibleRows = computed(() => {
    const q = this.colSearch().trim().toLowerCase();
    return this.rows().filter((r) => !q || r.source.toLowerCase().includes(q) || r.target.toLowerCase().includes(q));
  });

  /** Columns an incremental copy can follow (the server checks the choice again). */
  protected readonly growingColumns = computed(() =>
    (this.detail()?.columns ?? []).filter((c) => {
      const type = c.typeName.trim().toLowerCase();
      // on SQL Server, timestamp is a row version (binary), not a time
      if (this.sourceType() === 'SQLSERVER' && (type === 'timestamp' || type === 'rowversion')) return false;
      return GROWING_TYPE.test(type);
    }),
  );

  protected readonly changeCount = computed(
    () =>
      this.rows().filter((r) => !r.include || r.target.trim() || r.targetDataType.trim() || r.transforms.length)
        .length + this.computedRows().length,
  );

  ngOnInit(): void {
    const s = this.spec();
    this.targetTable = s.targetTable ?? '';
    this.whereClause = s.whereClause ?? '';
    this.rowLimit = s.rowLimit ?? null;
    this.incrementalColumn = s.incrementalColumn ?? '';
    this.computedRows.set(
      (s.computedColumns ?? []).map((c) => ({
        target: c.target,
        dataType: c.dataType,
        kind: c.kind,
        value: c.value ?? '',
      })),
    );
    this.connections.tableDetail(this.connectionId(), this.schema(), s.sourceTable).subscribe({
      next: (d) => {
        this.detail.set(d);
        const pk = new Set(d.primaryKey?.columns ?? []);
        const byName = new Map((s.columns ?? []).map((c) => [c.source.toLowerCase(), c]));
        this.rows.set(
          d.columns.map((c) => {
            const saved = byName.get(c.name.toLowerCase());
            return {
              source: c.name,
              sourceType: c.displayType,
              pk: pk.has(c.name),
              nullable: c.nullable,
              include: saved?.include !== false,
              target: saved?.target ?? '',
              targetDataType: saved?.targetDataType ?? '',
              transforms: (saved?.transforms ?? []).map((t) => ({ ...t })),
            };
          }),
        );
      },
      error: (e) => this.loadError.set(problemMessage(e, 'Could not read the table')),
    });
  }

  // ── Names ───────────────────────────────────────────────────
  protected derivedTable(): string {
    return deriveName(this.spec().sourceTable, this.targetType(), this.nameCase());
  }

  protected derived(name: string): string {
    return deriveName(name, this.targetType(), this.nameCase());
  }

  // ── Transforms ──────────────────────────────────────────────
  protected typeOf(t: TransformSpec): TransformType | undefined {
    return this.catalogue().find((c) => c.type === t.type);
  }

  openPicker(col: string): void {
    this.pickerSearch.set('');
    this.pickerFor.set(this.pickerFor() === col ? null : col);
  }

  addTransform(row: ColumnRow, type: TransformType): void {
    const spec: TransformSpec = { type: type.type };
    for (const p of type.params) {
      const v = this.defaultFor(p);
      if (v !== undefined) spec[p.name] = v;
    }
    row.transforms.push(spec);
    this.touch();
    this.pickerFor.set(null);
    this.editing.set(type.params.length ? `${row.source}:${row.transforms.length - 1}` : null);
  }

  removeTransform(row: ColumnRow, i: number): void {
    row.transforms.splice(i, 1);
    this.editing.set(null);
    this.touch();
  }

  moveTransform(row: ColumnRow, i: number, delta: number): void {
    const j = i + delta;
    if (j < 0 || j >= row.transforms.length) return;
    [row.transforms[i], row.transforms[j]] = [row.transforms[j], row.transforms[i]];
    this.editing.set(`${row.source}:${j}`);
    this.touch();
  }

  toggleEdit(row: ColumnRow, i: number): void {
    const key = `${row.source}:${i}`;
    this.editing.set(this.editing() === key ? null : key);
  }

  isEditing(row: ColumnRow, i: number): boolean {
    return this.editing() === `${row.source}:${i}`;
  }

  editingIndex(row: ColumnRow): number {
    const e = this.editing();
    if (!e || !e.startsWith(row.source + ':')) return -1;
    return Number(e.slice(row.source.length + 1));
  }

  protected summary(t: TransformSpec): string {
    const type = this.typeOf(t);
    if (!type) return t.type;
    const parts = type.params
      .filter((p) => t[p.name] !== undefined && t[p.name] !== null && t[p.name] !== '')
      .map((p) => {
        const v = t[p.name];
        if (p.kind === 'mapping' && v && typeof v === 'object') return `${Object.keys(v).length} pairs`;
        if (p.kind === 'boolean') return v ? p.label.toLowerCase() : '';
        return String(v);
      })
      .filter(Boolean);
    return parts.length ? `${type.label}: ${parts.join(', ')}` : type.label;
  }

  protected outputHint(row: ColumnRow): string | null {
    if (row.targetDataType) return null;
    for (let i = row.transforms.length - 1; i >= 0; i--) {
      const out = this.typeOf(row.transforms[i])?.outputType;
      if (out) return out;
    }
    return null;
  }

  protected setParam(t: TransformSpec, p: TransformParam, raw: string | boolean): void {
    if (p.kind === 'boolean') t[p.name] = !!raw;
    else if (p.kind === 'number') t[p.name] = raw === '' ? null : Number(raw);
    else t[p.name] = raw;
    this.touch();
  }

  protected mappingPairs(t: TransformSpec, p: TransformParam): { k: string; v: string }[] {
    const m = (t[p.name] as Record<string, string> | null | undefined) ?? {};
    return Object.entries(m).map(([k, v]) => ({ k, v }));
  }

  protected setPair(t: TransformSpec, p: TransformParam, index: number, key: string, value: string): void {
    const pairs = this.mappingPairs(t, p);
    pairs[index] = { k: key, v: value };
    this.writePairs(t, p, pairs);
  }

  protected addPair(t: TransformSpec, p: TransformParam): void {
    const pairs = this.mappingPairs(t, p);
    let key = '';
    let n = 1;
    while (pairs.some((x) => x.k === key)) key = `value${n++}`;
    pairs.push({ k: key, v: '' });
    this.writePairs(t, p, pairs);
  }

  protected removePair(t: TransformSpec, p: TransformParam, index: number): void {
    const pairs = this.mappingPairs(t, p);
    pairs.splice(index, 1);
    this.writePairs(t, p, pairs);
  }

  private writePairs(t: TransformSpec, p: TransformParam, pairs: { k: string; v: string }[]): void {
    const out: Record<string, string> = {};
    for (const x of pairs) out[x.k] = x.v;
    t[p.name] = out;
    this.touch();
  }

  private defaultFor(p: TransformParam): unknown {
    if (p.kind === 'mapping') return { A: 'Active', I: 'Inactive' };
    if (p.defaultValue == null) return undefined;
    if (p.kind === 'number') return Number(p.defaultValue);
    if (p.kind === 'boolean') return p.defaultValue === 'true';
    return p.defaultValue;
  }

  // ── Columns & computed ──────────────────────────────────────
  setAll(include: boolean): void {
    this.rows.update((rows) => rows.map((r) => ({ ...r, include: r.pk ? true : include })));
  }

  resetRow(row: ColumnRow): void {
    row.include = true;
    row.target = '';
    row.targetDataType = '';
    row.transforms = [];
    this.editing.set(null);
    this.touch();
  }

  addComputed(): void {
    this.computedRows.update((list) => [
      ...list,
      { target: '', dataType: 'VARCHAR(200)', kind: 'TEMPLATE', value: '' },
    ]);
  }

  removeComputed(i: number): void {
    this.computedRows.update((list) => list.filter((_, j) => j !== i));
  }

  insertPlaceholder(c: ComputedRow, col: string): void {
    c.value = `${c.value}{${col}}`;
    this.touch();
  }

  /** Rows are mutated in place by ngModel; re-emit so computed values refresh. */
  touch(): void {
    this.rows.update((r) => [...r]);
    this.computedRows.update((c) => [...c]);
  }

  // ── Preview & save ──────────────────────────────────────────
  runPreview(): void {
    if (!this.validate()) return;
    this.previewing.set(true);
    this.previewError.set(null);
    this.migrations
      .preview(
        {
          sourceConnectionId: this.connectionId(),
          sourceSchema: this.schema(),
          targetType: this.targetType(),
          table: this.build(),
          limit: this.previewLimit(),
        },
        { context: silent() },
      )
      .subscribe({
        next: (p) => {
          this.previewing.set(false);
          this.preview.set(p);
        },
        error: (e) => {
          this.previewing.set(false);
          const fe = fieldErrors(e);
          this.previewError.set(
            Object.keys(fe).length
              ? Object.entries(fe)
                  .map(([k, v]) => `${k.replace(/^table\./, '')}: ${v}`)
                  .join(' · ')
              : problemMessage(e, 'Preview failed'),
          );
        },
      });
  }

  protected before(row: { before: Record<string, CellValue> }, source: string | null): CellValue | undefined {
    if (!source) return undefined;
    if (source in row.before) return row.before[source];
    const key = Object.keys(row.before).find((k) => k.toLowerCase() === source.toLowerCase());
    return key ? row.before[key] : undefined;
  }

  protected changed(
    row: { before: Record<string, CellValue>; after: Record<string, CellValue> | null },
    col: { target: string; source: string | null; computed: boolean },
  ): boolean {
    if (!row.after || col.computed) return false;
    return cellText(this.before(row, col.source)) !== cellText(row.after[col.target]);
  }

  protected text(v: CellValue | undefined): string {
    return cellText(v);
  }

  protected isNull(v: CellValue | undefined): boolean {
    return v === null || v === undefined;
  }

  save(): void {
    if (!this.validate()) return;
    this.saved.emit(this.build());
  }

  private validate(): boolean {
    const e: Record<string, string> = {};
    const names = new Map<string, string>();
    const claim = (name: string, where: string) => {
      const k = name.toLowerCase();
      if (names.has(k)) e[where] = `“${name}” is used twice on the target`;
      names.set(k, where);
    };
    const included = this.rows().filter((r) => r.include);
    if (this.rows().length && included.length === 0 && this.computedRows().length === 0) {
      e['columns'] = 'Keep at least one column';
    }
    for (const r of included) {
      claim(r.target.trim() || this.derived(r.source), `col:${r.source}`);
      r.transforms.forEach((t, i) => {
        const type = this.typeOf(t);
        for (const p of type?.params ?? []) {
          const v = t[p.name];
          if (
            p.required &&
            (v === undefined || v === null || v === '' || (p.kind === 'mapping' && !Object.keys(v as object).length))
          ) {
            e[`col:${r.source}`] = `${type!.label} needs “${p.label}”`;
            this.editing.set(`${r.source}:${i}`);
          }
        }
      });
    }
    this.computedRows().forEach((c, i) => {
      if (!c.target.trim()) e[`computed:${i}`] = 'Give the column a name';
      else if (!c.dataType.trim()) e[`computed:${i}`] = 'Give the column a type';
      else if (c.kind === 'TEMPLATE' && !c.value.trim()) {
        e[`computed:${i}`] = 'Write the template, e.g. {FIRST_NAME} {LAST_NAME}';
      } else claim(c.target.trim(), `computed:${i}`);
    });
    if (this.whereClause.includes(';') || /--|\/\*/.test(this.whereClause)) {
      e['whereClause'] = 'A filter cannot contain ; or comments';
    }
    const target = (this.targetTable.trim() || this.derivedTable()).toLowerCase();
    if (this.takenNames().some((n) => n.toLowerCase() === target))
      e['targetTable'] = 'Another table of this migration already writes there';
    if (this.rowLimit != null && this.rowLimit < 1) e['rowLimit'] = 'Use 1 or more';
    if (this.incrementalColumn && this.rowLimit != null) {
      e['incrementalColumn'] = 'Remove the row limit: an incremental copy reads every new row';
    }
    this.errors.set(e);
    return Object.keys(e).length === 0;
  }

  private build(): TableSpec {
    const columns = this.rows()
      .filter((r) => !r.include || r.target.trim() || r.targetDataType.trim() || r.transforms.length)
      .map((r) => {
        const c: ColumnSpec = { source: r.source };
        if (!r.include) c.include = false;
        if (r.target.trim()) c.target = r.target.trim();
        if (r.targetDataType.trim()) c.targetDataType = r.targetDataType.trim().toUpperCase();
        if (r.transforms.length) c.transforms = r.transforms.map((t) => this.cleanTransform(t));
        return c;
      });
    const computed = this.computedRows().map((c) => ({
      target: c.target.trim(),
      dataType: c.dataType.trim().toUpperCase(),
      kind: c.kind,
      value: c.kind === 'CONSTANT' || c.kind === 'TEMPLATE' ? c.value : null,
    }));
    const limit = this.rowLimit == null ? null : Number(this.rowLimit);
    return {
      sourceTable: this.spec().sourceTable,
      targetTable: this.targetTable.trim() || null,
      whereClause: this.whereClause.trim() || null,
      rowLimit: limit,
      columns,
      computedColumns: computed,
      incrementalColumn: this.incrementalColumn || null,
    };
  }

  /** Drop empty optional parameters so the server applies its own defaults. */
  private cleanTransform(t: TransformSpec): TransformSpec {
    const out: TransformSpec = { type: t.type };
    for (const [k, v] of Object.entries(t)) {
      if (k === 'type' || v === undefined || v === null || (typeof v === 'number' && Number.isNaN(v))) continue;
      out[k] = v;
    }
    return out;
  }
}
