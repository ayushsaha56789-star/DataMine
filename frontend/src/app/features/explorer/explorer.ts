import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ConnectionsApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { DB_META } from '../../core/db-meta';
import { cellText, problemMessage } from '../../core/format';
import { CellValue, ConnectionDto, PreviewData, TableDetail, TableSummary } from '../../core/models';
import { RecentService } from '../../core/recent.service';
import { CanDirective, NumPipe } from '../../shared/directives';
import { DbBadge, EmptyState, Icon } from '../../shared/ui';
import { PageArt } from '../../shared/page-art';

type Tab = 'columns' | 'keys' | 'data';

/** Browse a connection: schemas → tables → columns, keys, indexes and sample rows. */
@Component({
  selector: 'dm-explorer',
  imports: [PageArt, RouterLink, Icon, DbBadge, EmptyState, CanDirective, NumPipe],
  templateUrl: './explorer.html',
  styleUrl: './explorer.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ExplorerPage {
  protected readonly auth = inject(AuthService);
  private readonly api = inject(ConnectionsApi);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly recent = inject(RecentService);

  protected readonly dbMeta = DB_META;
  protected readonly limits = [25, 50, 100, 200, 500];

  protected readonly connections = signal<ConnectionDto[] | null>(null);
  protected readonly connectionId = signal<string | null>(null);
  protected readonly schemas = signal<string[] | null>(null);
  protected readonly schema = signal<string | null>(null);
  protected readonly includeSystem = signal(false);
  protected readonly tables = signal<TableSummary[] | null>(null);
  protected readonly tableSearch = signal('');
  protected readonly table = signal<string | null>(null);
  protected readonly detail = signal<TableDetail | null>(null);
  protected readonly preview = signal<PreviewData | null>(null);
  protected readonly rowCount = signal<number | null>(null);
  protected readonly counting = signal(false);
  protected readonly loadingDetail = signal(false);
  protected readonly loadingPreview = signal(false);
  protected readonly tab = signal<Tab>('columns');
  protected readonly limit = signal(50);
  protected readonly error = signal<string | null>(null);
  protected readonly previewError = signal<string | null>(null);

  protected readonly connection = computed(() => this.connections()?.find((c) => c.id === this.connectionId()) ?? null);
  protected readonly filteredTables = computed(() => {
    const q = this.tableSearch().trim().toLowerCase();
    return (this.tables() ?? []).filter((t) => !q || t.name.toLowerCase().includes(q));
  });
  protected readonly tableCounts = computed(() => {
    const all = this.tables() ?? [];
    return { tables: all.filter((t) => t.type === 'TABLE').length, views: all.filter((t) => t.type === 'VIEW').length };
  });
  protected readonly pkSet = computed(() => new Set(this.detail()?.primaryKey?.columns ?? []));
  protected readonly fkSet = computed(() => new Set((this.detail()?.foreignKeys ?? []).flatMap((f) => f.columns)));

  constructor() {
    const q = this.route.snapshot.queryParamMap;
    this.api.list({}, { context: silent() }).subscribe({
      next: (list) => {
        this.connections.set(list);
        const wanted = q.get('connection');
        const first = list.find((c) => c.id === wanted) ?? (list.length === 1 ? list[0] : null);
        if (first) this.pickConnection(first.id, q.get('schema'), q.get('table'));
      },
      error: (e) => {
        this.connections.set([]);
        this.error.set(problemMessage(e, 'Could not load connections'));
      },
    });
  }

  pickConnection(id: string, schema?: string | null, table?: string | null): void {
    this.connectionId.set(id);
    this.schemas.set(null);
    this.schema.set(null);
    this.tables.set(null);
    this.clearTable();
    this.error.set(null);
    this.api.schemas(id, this.includeSystem()).subscribe({
      next: (list) => {
        if (this.connectionId() !== id) return;
        this.schemas.set(list);
        const conn = this.connection();
        const want = schema ?? conn?.defaultSchema;
        const match = want && list.find((s) => s.toLowerCase() === want.toLowerCase());
        const pick = match || (list.length === 1 ? list[0] : null);
        if (pick) this.pickSchema(pick, table);
        else this.syncUrl();
      },
      error: (e) => {
        this.schemas.set([]);
        this.error.set(problemMessage(e, 'Could not read the schemas'));
      },
    });
  }

  toggleSystem(on: boolean): void {
    this.includeSystem.set(on);
    const id = this.connectionId();
    if (id) this.pickConnection(id, this.schema());
  }

  pickSchema(schema: string, table?: string | null): void {
    const id = this.connectionId();
    if (!id) return;
    this.schema.set(schema);
    this.tables.set(null);
    this.clearTable();
    this.api.tables(id, schema).subscribe({
      next: (list) => {
        if (this.schema() !== schema) return;
        this.tables.set(list);
        this.remember(null);
        const match = table && list.find((t) => t.name.toLowerCase() === table.toLowerCase());
        if (match) this.pickTable(match.name);
        else this.syncUrl();
      },
      error: (e) => {
        this.tables.set([]);
        this.error.set(problemMessage(e, 'Could not list the tables'));
      },
    });
  }

  pickTable(name: string): void {
    const id = this.connectionId();
    const schema = this.schema();
    if (!id || !schema) return;
    this.table.set(name);
    this.remember(name);
    this.detail.set(null);
    this.preview.set(null);
    this.rowCount.set(null);
    this.previewError.set(null);
    this.loadingDetail.set(true);
    this.syncUrl();
    this.api.tableDetail(id, schema, name).subscribe({
      next: (d) => {
        if (this.table() !== name) return;
        this.detail.set(d);
        this.loadingDetail.set(false);
      },
      error: () => this.loadingDetail.set(false),
    });
    if (this.tab() === 'data') this.loadPreview();
  }

  setTab(tab: Tab): void {
    this.tab.set(tab);
    if (tab === 'data' && !this.preview() && !this.loadingPreview()) this.loadPreview();
  }

  setLimit(limit: number): void {
    this.limit.set(limit);
    this.loadPreview();
  }

  loadPreview(): void {
    const id = this.connectionId();
    const schema = this.schema();
    const table = this.table();
    if (!id || !schema || !table) return;
    this.loadingPreview.set(true);
    this.previewError.set(null);
    this.api.preview(id, schema, table, this.limit()).subscribe({
      next: (p) => {
        if (this.table() !== table) return;
        this.preview.set(p);
        this.loadingPreview.set(false);
      },
      error: (e) => {
        this.loadingPreview.set(false);
        this.previewError.set(problemMessage(e, 'Could not read rows'));
      },
    });
  }

  count(): void {
    const id = this.connectionId();
    const schema = this.schema();
    const table = this.table();
    if (!id || !schema || !table) return;
    this.counting.set(true);
    this.api.count(id, schema, table).subscribe({
      next: (r) => {
        this.counting.set(false);
        if (this.table() === table) this.rowCount.set(r.rows);
      },
      error: () => this.counting.set(false),
    });
  }

  migrate(): void {
    this.router.navigate(['/migrations/new'], {
      queryParams: { source: this.connectionId(), schema: this.schema(), tables: this.table() },
    });
  }

  sync(): void {
    this.router.navigate(['/schema-sync'], {
      queryParams: { source: this.connectionId(), schema: this.schema(), tables: this.table() },
    });
  }

  protected cell(v: CellValue | undefined): string {
    return cellText(v);
  }

  protected isNull(v: CellValue | undefined): boolean {
    return v === null || v === undefined;
  }

  protected typeOf(v: CellValue): string {
    return typeof v === 'number' ? 'num' : typeof v === 'boolean' ? 'bool' : '';
  }

  private clearTable(): void {
    this.table.set(null);
    this.detail.set(null);
    this.preview.set(null);
    this.rowCount.set(null);
    this.tableSearch.set('');
  }

  /** The connection and schema (or the table) in the command palette's recent items, to find them again. */
  private remember(table: string | null): void {
    const c = this.connection();
    const schema = this.schema();
    if (!c || !schema) return;
    const place = { connectionId: c.id, connectionName: c.name, schema };
    if (table) {
      this.recent.add({
        kind: 'table',
        key: `table:${c.id}:${schema}:${table}`,
        label: table,
        hint: `Table · ${c.name} · ${schema}`,
        link: '/explorer',
        query: { connection: c.id, schema, table },
        place,
      });
    } else {
      this.recent.add({
        kind: 'connection',
        key: `connection:${c.id}`,
        label: c.name,
        hint: `${DB_META[c.type].label} · ${schema}`,
        link: '/explorer',
        query: { connection: c.id, schema },
        place,
      });
    }
  }

  private syncUrl(): void {
    this.router.navigate([], {
      queryParams: { connection: this.connectionId(), schema: this.schema(), table: this.table() },
      replaceUrl: true,
    });
  }
}
