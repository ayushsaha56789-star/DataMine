import {
  ChangeDetectionStrategy,
  Component,
  computed,
  effect,
  inject,
  input,
  model,
  output,
  signal,
  untracked,
} from '@angular/core';
import { ConnectionsApi } from '../core/api.services';
import { ENV_META } from '../core/db-meta';
import { ConnectionDto, TableSummary } from '../core/models';
import { DbBadge, EmptyState, Icon } from './ui';

/** Pick a connection (tiles) and one of its schemas (chips). */
@Component({
  selector: 'dm-conn-picker',
  imports: [DbBadge, Icon, EmptyState],
  template: `
    @if (connections().length === 0) {
      <dm-empty icon="cable" title="No connections yet" text="Add a database connection first — then come back here." />
    } @else {
      @if (connections().length > 6) {
        <div class="search-box mb-12">
          <dm-icon name="search" />
          <input
            class="input"
            placeholder="Filter connections…"
            [value]="search()"
            (input)="search.set($any($event.target).value)"
          />
        </div>
      }
      <div class="tiles stagger">
        @for (c of filtered(); track c.id; let i = $index) {
          <button
            class="tile"
            [class.on]="c.id === connectionId()"
            (click)="pick(c)"
            [style.--i]="i"
            [attr.aria-pressed]="c.id === connectionId()"
          >
            <dm-db-badge [type]="c.type" size="md" />
            <span class="grow tinfo">
              <strong class="ellipsis">{{ c.name }}</strong>
              <small class="ellipsis mono">{{ c.host }}:{{ c.port }}/{{ c.database }}</small>
            </span>
            <span class="chip {{ env(c).cls }}">{{ env(c).label }}</span>
            @if (c.id === otherId()) {
              <span class="chip outline" data-tip="Also used on the other side">{{ otherLabel() }}</span>
            }
            <span class="tick"><dm-icon name="check" /></span>
          </button>
        }
      </div>

      @if (connectionId()) {
        <div class="schemas mt-16" animate.enter="a-fade-up">
          <div class="row between mb-8">
            <span class="stat-label">Schema</span>
            @if (schemas().length > 12) {
              <input
                class="input sm"
                style="max-width: 220px"
                placeholder="Find schema…"
                [value]="schemaSearch()"
                (input)="schemaSearch.set($any($event.target).value)"
              />
            }
          </div>
          @if (loading()) {
            <div class="row wrap gap-8">
              @for (s of [1, 2, 3, 4, 5]; track s) {
                <span class="skeleton" style="width: 90px; height: 32px; border-radius: 99px"></span>
              }
            </div>
          } @else if (error()) {
            <div class="callout danger">
              <dm-icon name="error" />
              <div class="callout-body">{{ error() }}</div>
            </div>
          } @else {
            <div class="row wrap gap-8">
              @for (s of filteredSchemas(); track s) {
                <button class="chip clickable" [class.on]="s === schema()" (click)="schema.set(s)">
                  <dm-icon name="folder" [fill]="s === schema()" /> {{ s }}
                </button>
              } @empty {
                <span class="text-3 small">No schemas found.</span>
              }
            </div>
          }
        </div>
      }
    }
  `,
  styles: `
    .tiles {
      display: grid;
      gap: 10px;
      grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
    }
    .tile {
      position: relative;
      display: flex;
      align-items: center;
      gap: 12px;
      padding: 12px 14px;
      border-radius: 18px;
      border: 1px solid var(--border);
      background: var(--surface-hover);
      text-align: left;
      color: var(--text);
      transition:
        border-color 0.2s,
        background 0.2s,
        transform 0.25s var(--ease-out),
        box-shadow 0.3s;
    }
    .tile:hover {
      border-color: var(--border-strong);
      transform: translateY(-2px);
    }
    .tile.on {
      border-color: rgba(var(--a-rgb), 0.65);
      background: rgba(var(--a-rgb), 0.09);
      box-shadow: var(--glow);
    }
    .tinfo {
      display: flex;
      flex-direction: column;
      min-width: 0;
    }
    .tinfo strong {
      font-size: 0.9rem;
    }
    .tinfo small {
      color: var(--text-3);
      font-size: 0.74rem;
    }
    .tick {
      position: absolute;
      top: -7px;
      right: -7px;
      display: grid;
      place-items: center;
      width: 22px;
      height: 22px;
      border-radius: 50%;
      background: var(--grad);
      color: var(--on-accent);
      transform: scale(0);
      transition: transform 0.3s var(--ease-spring);
      box-shadow: var(--glow);
    }
    .tick dm-icon {
      font-size: 15px;
    }
    .tile.on .tick {
      transform: scale(1);
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ConnSchemaPicker {
  readonly connections = input<ConnectionDto[]>([]);
  readonly connectionId = model<string | null>(null);
  readonly schema = model<string | null>(null);
  readonly otherId = input<string | null>(null);
  readonly otherLabel = input('source');

  private readonly api = inject(ConnectionsApi);
  protected readonly search = signal('');
  protected readonly schemaSearch = signal('');
  protected readonly schemas = signal<string[]>([]);
  protected readonly loading = signal(false);
  protected readonly error = signal<string | null>(null);
  private loadedFor: string | null = null;

  protected readonly filtered = computed(() => {
    const q = this.search().toLowerCase();
    return this.connections().filter(
      (c) => !q || `${c.name} ${c.host} ${c.type} ${c.database}`.toLowerCase().includes(q),
    );
  });
  protected readonly filteredSchemas = computed(() => {
    const q = this.schemaSearch().toLowerCase();
    return this.schemas().filter((s) => !q || s.toLowerCase().includes(q));
  });

  constructor() {
    effect(() => {
      const id = this.connectionId();
      untracked(() => this.loadSchemas(id));
    });
  }

  protected env(c: ConnectionDto) {
    return ENV_META[c.environment] ?? ENV_META.DEV;
  }

  pick(c: ConnectionDto): void {
    if (c.id === this.connectionId()) return;
    this.schema.set(null);
    this.connectionId.set(c.id);
  }

  private loadSchemas(id: string | null): void {
    if (!id || id === this.loadedFor) return;
    this.loadedFor = id;
    this.loading.set(true);
    this.error.set(null);
    this.schemas.set([]);
    this.api.schemas(id).subscribe({
      next: (list) => {
        if (this.loadedFor !== id) return;
        this.schemas.set(list);
        this.loading.set(false);
        const conn = this.connections().find((c) => c.id === id);
        const cur = this.schema();
        if (!cur || !list.includes(cur)) {
          const def = conn?.defaultSchema && list.find((s) => s.toLowerCase() === conn.defaultSchema!.toLowerCase());
          this.schema.set(def || (list.length === 1 ? list[0] : null));
        }
      },
      error: () => {
        if (this.loadedFor !== id) return;
        this.loading.set(false);
        this.error.set('Could not load schemas — check the connection in Connections.');
        this.loadedFor = null;
      },
    });
  }
}

/** Searchable multi-select list of tables in a schema. */
@Component({
  selector: 'dm-table-picker',
  imports: [Icon],
  template: `
    <div class="tp">
      <div class="row wrap gap-8 mb-12">
        <div class="search-box grow">
          <dm-icon name="search" />
          <input
            class="input"
            placeholder="Search {{ tables().length }} tables…"
            [value]="search()"
            (input)="search.set($any($event.target).value)"
          />
        </div>
        @if (allowViews()) {
          <label class="row gap-8 small text-2" style="cursor: pointer">
            <input
              type="checkbox"
              class="switch"
              [checked]="showViews()"
              (change)="showViews.set($any($event.target).checked)"
            />
            Views
          </label>
        }
        <button class="btn btn-sm btn-outline" (click)="selectFiltered()">
          <dm-icon name="done_all" /> Select {{ search() ? 'matches' : 'all' }}
        </button>
        <button class="btn btn-sm btn-ghost" (click)="selected.set([])" [disabled]="selected().length === 0">
          Clear
        </button>
      </div>

      <div class="row between mb-8 small">
        <span class="text-2"
          ><strong class="text-accent">{{ selected().length }}</strong> of {{ visible().length }} selected</span
        >
        @if (loading()) {
          <span class="row gap-6 text-3"><span class="spinner"></span> loading tables…</span>
        }
      </div>

      <div class="list" role="listbox" aria-multiselectable="true">
        @if (loading()) {
          @for (s of [1, 2, 3, 4, 5, 6]; track s) {
            <div class="skeleton" style="height: 40px; margin: 4px 0"></div>
          }
        } @else {
          @for (t of filtered(); track t.name) {
            <label class="item" [class.on]="isSel(t.name)">
              <input type="checkbox" class="check" [checked]="isSel(t.name)" (change)="toggle(t.name)" />
              <dm-icon [name]="t.type === 'VIEW' ? 'visibility' : 'table'" class="text-3" [size]="18" />
              <span class="grow ellipsis mono">{{ t.name }}</span>
              @if (t.type === 'VIEW') {
                <span class="chip info">view</span>
              }
              @if (t.remarks) {
                <span class="text-3 xs ellipsis hide-sm" style="max-width: 40%">{{ t.remarks }}</span>
              }
            </label>
          } @empty {
            <div class="text-3 small" style="padding: 18px; text-align: center">
              {{ error() ?? (search() ? 'Nothing matches “' + search() + '”.' : 'This schema has no tables.') }}
            </div>
          }
        }
      </div>
    </div>
  `,
  styles: `
    .list {
      max-height: 380px;
      overflow-y: auto;
      border: 1px solid var(--border);
      border-radius: 16px;
      padding: 6px;
      background: var(--surface-hover);
    }
    .item {
      display: flex;
      align-items: center;
      gap: 12px;
      padding: 9px 12px;
      border-radius: 12px;
      cursor: pointer;
      transition: background 0.15s;
      font-size: 0.86rem;
    }
    .item:hover {
      background: var(--surface-active);
    }
    .item.on {
      background: rgba(var(--a-rgb), 0.1);
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TablePicker {
  readonly connectionId = input<string | null>(null);
  readonly schema = input<string | null>(null);
  readonly selected = model<string[]>([]);
  readonly allowViews = input(false);
  readonly loaded = output<TableSummary[]>();

  private readonly api = inject(ConnectionsApi);
  protected readonly tables = signal<TableSummary[]>([]);
  protected readonly loading = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly search = signal('');
  protected readonly showViews = signal(false);
  private key = '';

  protected readonly visible = computed(() =>
    this.tables().filter((t) => t.type === 'TABLE' || (this.allowViews() && this.showViews())),
  );
  protected readonly filtered = computed(() => {
    const q = this.search().toLowerCase();
    return this.visible().filter((t) => !q || t.name.toLowerCase().includes(q));
  });
  private readonly selectedSet = computed(() => new Set(this.selected()));

  constructor() {
    effect(() => {
      const id = this.connectionId();
      const schema = this.schema();
      untracked(() => this.load(id, schema));
    });
  }

  isSel(name: string): boolean {
    return this.selectedSet().has(name);
  }

  toggle(name: string): void {
    this.selected.update((s) => (s.includes(name) ? s.filter((x) => x !== name) : [...s, name]));
  }

  selectFiltered(): void {
    const add = this.filtered().map((t) => t.name);
    this.selected.update((s) => [...new Set([...s, ...add])]);
  }

  private load(id: string | null, schema: string | null): void {
    const key = `${id}|${schema}`;
    if (!id || !schema || key === this.key) return;
    this.key = key;
    this.loading.set(true);
    this.error.set(null);
    this.api.tables(id, schema).subscribe({
      next: (list) => {
        if (this.key !== key) return;
        this.tables.set(list);
        this.loading.set(false);
        const names = new Set(list.map((t) => t.name));
        this.selected.update((s) => s.filter((n) => names.has(n)));
        this.loaded.emit(list);
      },
      error: () => {
        this.loading.set(false);
        this.error.set('Could not load tables.');
        this.key = '';
      },
    });
  }
}
