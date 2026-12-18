import {
  ChangeDetectionStrategy,
  Component,
  computed,
  effect,
  ElementRef,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Router } from '@angular/router';
import {
  catchError,
  debounceTime,
  distinctUntilChanged,
  EMPTY,
  finalize,
  map,
  merge,
  Observable,
  of,
  shareReplay,
  Subject,
  switchMap,
} from 'rxjs';
import { ConnectionsApi, MigrationsApi, QueryApi } from '../core/api.services';
import { AuthService, silent } from '../core/auth.service';
import { DB_META, STATUS_META } from '../core/db-meta';
import { ConnectionDto, MigrationSummary, SavedQuery, ScheduleItem, TableSummary } from '../core/models';
import { RecentItem, RecentService } from '../core/recent.service';
import { ThemeService } from '../core/theme.service';
import { PaletteService, ShortcutsService } from '../core/ui.services';
import { Icon } from './ui';

interface Command {
  id: string;
  label: string;
  hint: string;
  icon: string;
  group: 'Navigate' | 'Create' | 'Preferences';
  perm?: string;
  keywords?: string;
  run: () => void;
}

/** Something found in DataMine's data: a migration, a connection, a table, a saved query or a schedule. */
interface Hit {
  key: string;
  icon: string;
  label: string;
  hint: string;
  run: () => void;
}

/** A line of the list, command or found item, with its place in the keyboard order. */
interface Entry {
  key: string;
  icon: string;
  label: string;
  hint: string;
  run: () => void;
  index: number;
}

type HitGroup = 'Migrations' | 'Connections' | 'Tables' | 'Saved queries' | 'Schedules';
const HIT_GROUPS: HitGroup[] = ['Migrations', 'Connections', 'Tables', 'Saved queries', 'Schedules'];
const RECENT_ICON: Record<RecentItem['kind'], string> = {
  migration: 'rocket_launch',
  connection: 'cable',
  table: 'table',
  query: 'bookmark',
};

@Component({
  selector: 'dm-command-palette',
  imports: [Icon],
  template: `
    @if (palette.open()) {
      <div class="overlay" animate.enter="a-fade-in" animate.leave="a-fade-out" (click)="close()"></div>
      <div class="cp-host" (click)="close()">
        <div
          class="cp"
          animate.enter="a-pop-in"
          animate.leave="a-pop-out"
          role="dialog"
          aria-modal="true"
          aria-label="Command palette"
          (click)="$event.stopPropagation()"
        >
          <div class="cp-search">
            <dm-icon name="bolt" class="text-accent" />
            <input
              #q
              [value]="query()"
              (input)="setQuery($any($event.target).value)"
              (keydown)="onKey($event)"
              placeholder="Search migrations, connections, tables, queries… or jump to a page"
              aria-label="Search DataMine"
            />
            @if (searching()) {
              <span class="spinner" aria-label="Searching"></span>
            }
            <span class="kbd">esc</span>
          </div>
          <div class="cp-list" role="listbox" aria-label="Results">
            @for (g of groups(); track g.name) {
              <div class="cp-group">{{ g.name }}</div>
              @for (e of g.items; track e.key) {
                <button
                  class="cp-item"
                  role="option"
                  [class.on]="e.index === active()"
                  [attr.aria-selected]="e.index === active()"
                  (mouseenter)="active.set(e.index)"
                  (click)="exec(e)"
                >
                  <span class="cp-ic"><dm-icon [name]="e.icon" /></span>
                  <span class="grow min0">
                    <strong class="ellipsis">{{ e.label }}</strong>
                    <small class="ellipsis">{{ e.hint }}</small>
                  </span>
                  <dm-icon name="keyboard_return" class="ret" />
                </button>
              }
            } @empty {
              <div class="cp-empty">
                {{ searching() ? 'Searching…' : 'Nothing matches “' + query() + '”' }}
              </div>
            }
          </div>
          <div class="cp-foot">
            <span><span class="kbd">↑</span>&nbsp;<span class="kbd">↓</span> move</span>
            <span><span class="kbd">enter</span> open</span>
            <span><span class="kbd">ctrl</span>&nbsp;<span class="kbd">K</span> toggle</span>
            <span class="grow"></span>
            <span><span class="kbd">?</span> all shortcuts</span>
          </div>
        </div>
      </div>
    }
  `,
  styles: `
    .cp-host {
      position: fixed;
      inset: 0;
      z-index: 960;
      display: flex;
      justify-content: center;
      align-items: flex-start;
      padding: 12vh 16px 16px;
    }
    .cp {
      width: min(620px, 100%);
      border-radius: 24px;
      overflow: hidden;
      background: var(--surface-solid);
      border: 1px solid var(--border-strong);
      box-shadow:
        var(--shadow-lg),
        0 0 0 1px rgba(var(--a-rgb), 0.15),
        0 30px 120px -30px rgba(var(--a-rgb), 0.5);
    }
    .cp-search {
      display: flex;
      align-items: center;
      gap: 12px;
      padding: 16px 18px;
      border-bottom: 1px solid var(--border);
    }
    .cp-search dm-icon {
      font-size: 22px;
    }
    .cp-search input {
      flex: 1;
      border: none;
      background: transparent;
      font-size: 1.05rem;
      color: var(--text);
      outline: none;
    }
    .cp-search input::placeholder {
      color: var(--text-3);
    }
    .cp-list {
      max-height: min(56vh, 440px);
      overflow-y: auto;
      padding: 8px;
    }
    .cp-group {
      padding: 10px 12px 6px;
      font-size: 0.7rem;
      font-weight: 700;
      letter-spacing: 0.12em;
      text-transform: uppercase;
      color: var(--text-3);
    }
    .cp-item {
      width: 100%;
      display: flex;
      align-items: center;
      gap: 12px;
      padding: 10px 12px;
      border-radius: 14px;
      border: none;
      background: transparent;
      text-align: left;
      color: var(--text);
      transition: background 0.15s;
    }
    .cp-item strong {
      display: block;
      font-size: 0.9rem;
      font-weight: 600;
    }
    .cp-item small {
      display: block;
      color: var(--text-3);
      font-size: 0.78rem;
    }
    .min0 {
      min-width: 0;
    }
    .cp-search .spinner {
      color: var(--text-3);
    }
    .cp-item .ret {
      opacity: 0;
      color: var(--text-3);
      font-size: 18px;
    }
    .cp-item.on {
      background: rgba(var(--a-rgb), 0.13);
    }
    .cp-item.on .ret {
      opacity: 1;
    }
    .cp-ic {
      display: grid;
      place-items: center;
      width: 36px;
      height: 36px;
      border-radius: 12px;
      background: var(--surface-active);
      color: var(--text-2);
      flex-shrink: 0;
    }
    .cp-item.on .cp-ic {
      background: var(--grad);
      color: var(--on-accent);
    }
    .cp-empty {
      padding: 30px;
      text-align: center;
      color: var(--text-3);
    }
    .cp-foot {
      display: flex;
      gap: 18px;
      padding: 10px 18px;
      border-top: 1px solid var(--border);
      font-size: 0.74rem;
      color: var(--text-3);
    }
  `,
  host: { '(document:keydown)': 'globalKey($event)' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CommandPalette {
  protected readonly palette = inject(PaletteService);
  private readonly router = inject(Router);
  private readonly auth = inject(AuthService);
  private readonly theme = inject(ThemeService);
  private readonly recent = inject(RecentService);
  private readonly shortcuts = inject(ShortcutsService);
  private readonly migrationsApi = inject(MigrationsApi);
  private readonly connectionsApi = inject(ConnectionsApi);
  private readonly queriesApi = inject(QueryApi);

  protected readonly query = signal('');
  protected readonly active = signal(0);
  private readonly input = viewChild<ElementRef<HTMLInputElement>>('q');

  /** What the search found, by group; filled in as each source answers. */
  private readonly found = signal<Partial<Record<HitGroup, Hit[]>>>({});
  protected readonly searching = signal(false);
  private readonly typed = new Subject<string>();
  /** Lists read once per opening of the palette. */
  private cache = new Map<string, Observable<unknown>>();

  private readonly commands: Command[] = [
    {
      id: 'dash',
      label: 'Dashboard',
      hint: 'Overview & live activity',
      icon: 'space_dashboard',
      group: 'Navigate',
      perm: 'DASHBOARD_VIEW',
      run: () => this.go('/'),
    },
    {
      id: 'conn',
      label: 'Connections',
      hint: 'Database profiles',
      icon: 'cable',
      group: 'Navigate',
      perm: 'CONNECTION_READ',
      keywords: 'database oracle db2 postgres sql server',
      run: () => this.go('/connections'),
    },
    {
      id: 'expl',
      label: 'Explorer',
      hint: 'Browse schemas, tables & data',
      icon: 'travel_explore',
      group: 'Navigate',
      perm: 'CONNECTION_USE',
      keywords: 'browse tables columns',
      run: () => this.go('/explorer'),
    },
    {
      id: 'sync',
      label: 'Schema sync',
      hint: 'Convert table structures between engines',
      icon: 'account_tree',
      group: 'Navigate',
      perm: 'SCHEMA_READ',
      keywords: 'ddl structure',
      run: () => this.go('/schema-sync'),
    },
    {
      id: 'hist',
      label: 'Schema sync history',
      hint: 'Past DDL runs',
      icon: 'history',
      group: 'Navigate',
      perm: 'SCHEMA_READ',
      run: () => this.go('/schema-sync/history'),
    },
    {
      id: 'types',
      label: 'Type mappings',
      hint: 'How types translate between engines',
      icon: 'swap_horiz',
      group: 'Navigate',
      perm: 'SCHEMA_READ',
      keywords: 'datatype matrix rules',
      run: () => this.go('/type-mappings'),
    },
    {
      id: 'migs',
      label: 'Migrations',
      hint: 'Data copy jobs & progress',
      icon: 'rocket_launch',
      group: 'Navigate',
      perm: 'MIGRATION_READ',
      keywords: 'jobs batch',
      run: () => this.go('/migrations'),
    },
    {
      id: 'schedules',
      label: 'Schedules',
      hint: 'What runs by itself, and when',
      icon: 'event_repeat',
      group: 'Navigate',
      perm: 'MIGRATION_READ',
      keywords: 'cron timer nightly hourly daily weekly monthly automatic',
      run: () => this.go('/schedules'),
    },
    {
      id: 'sql',
      label: 'SQL workspace',
      hint: 'Run read-only queries',
      icon: 'terminal',
      group: 'Navigate',
      perm: 'QUERY_RUN',
      keywords: 'query select sql console editor run statement',
      run: () => this.go('/sql'),
    },
    {
      id: 'users',
      label: 'Users',
      hint: 'Manage people & access',
      icon: 'group',
      group: 'Navigate',
      perm: 'USER_MANAGE',
      run: () => this.go('/admin/users'),
    },
    {
      id: 'roles',
      label: 'Roles & permissions',
      hint: 'Who can do what',
      icon: 'shield_person',
      group: 'Navigate',
      perm: 'ROLE_MANAGE',
      keywords: 'rbac authorization',
      run: () => this.go('/admin/roles'),
    },
    {
      id: 'integrations',
      label: 'Integrations',
      hint: 'Webhooks to Slack, Teams and more',
      icon: 'webhook',
      group: 'Navigate',
      perm: 'INTEGRATION_MANAGE',
      keywords: 'webhook slack teams notify alert hook json',
      run: () => this.go('/admin/integrations'),
    },
    {
      id: 'audit',
      label: 'Audit trail',
      hint: 'Every action, recorded',
      icon: 'receipt_long',
      group: 'Navigate',
      perm: 'AUDIT_READ',
      keywords: 'log activity',
      run: () => this.go('/admin/audit'),
    },
    {
      id: 'sys',
      label: 'System health',
      hint: 'Microservices status',
      icon: 'monitor_heart',
      group: 'Navigate',
      perm: 'SYSTEM_MONITOR',
      keywords: 'eureka services gateway',
      run: () => this.go('/admin/system'),
    },
    {
      id: 'prof',
      label: 'Profile',
      hint: 'Your account, password & vibe',
      icon: 'person',
      group: 'Navigate',
      run: () => this.go('/profile'),
    },
    {
      id: 'newconn',
      label: 'New connection',
      hint: 'Plug in a database',
      icon: 'add_link',
      group: 'Create',
      perm: 'CONNECTION_WRITE',
      run: () => this.go('/connections', { new: 1 }),
    },
    {
      id: 'newmig',
      label: 'New migration',
      hint: 'Move rows from A to B',
      icon: 'add_task',
      group: 'Create',
      perm: 'MIGRATION_RUN',
      run: () => this.go('/migrations/new'),
    },
    {
      id: 'newsync',
      label: 'New schema sync',
      hint: 'Generate a DDL plan',
      icon: 'schema',
      group: 'Create',
      perm: 'SCHEMA_READ',
      run: () => this.go('/schema-sync'),
    },
    {
      id: 'theme',
      label: 'Toggle dark / light',
      hint: 'Switch the theme',
      icon: 'contrast',
      group: 'Preferences',
      keywords: 'dark light mode',
      run: () => this.theme.toggle({ x: innerWidth / 2, y: 80 }),
    },
    {
      id: 'keys',
      label: 'Keyboard shortcuts',
      hint: 'Every key that saves a click',
      icon: 'keyboard',
      group: 'Preferences',
      keywords: 'keys hotkeys keyboard help',
      run: () => this.shortcuts.open.set(true),
    },
    {
      id: 'logout',
      label: 'Sign out',
      hint: 'See you soon 👋',
      icon: 'logout',
      group: 'Preferences',
      keywords: 'logout exit',
      run: () => this.auth.logout(),
    },
  ];

  private readonly filtered = computed(() => {
    const q = this.query().trim().toLowerCase();
    return this.commands
      .filter((c) => this.auth.can(c.perm ?? null))
      .filter((c) => !q || `${c.label} ${c.hint} ${c.keywords ?? ''}`.toLowerCase().includes(q));
  });

  /**
   * Without a query: what was opened lately, then every command. With one: the matching commands, then what the
   * search found in the data (which arrives a moment later, below them, so the keyboard choice does not jump).
   */
  protected readonly groups = computed(() => {
    const q = this.query().trim();
    const out: { name: string; items: Entry[] }[] = [];
    let index = 0;
    const add = (name: string, items: Omit<Entry, 'index'>[]) => {
      if (items.length) out.push({ name, items: items.map((e) => ({ ...e, index: index++ })) });
    };
    if (!q) {
      add(
        'Recent',
        this.recent
          .items()
          .slice(0, 6)
          .map((r) => ({
            key: `recent:${r.key}`,
            icon: RECENT_ICON[r.kind],
            label: r.label,
            hint: r.hint,
            run: () => this.router.navigate([r.link], { queryParams: r.query }),
          })),
      );
    }
    const commands = this.filtered();
    for (const g of ['Navigate', 'Create', 'Preferences'] as const) {
      add(
        g,
        commands
          .filter((c) => c.group === g)
          .map((c) => ({ key: c.id, icon: c.icon, label: c.label, hint: c.hint, run: c.run })),
      );
    }
    const found = this.found();
    for (const g of HIT_GROUPS) add(g, found[g] ?? []);
    return out;
  });

  private readonly count = computed(() => this.groups().reduce((n, g) => n + g.items.length, 0));

  constructor() {
    effect(() => {
      if (this.palette.open()) {
        const el = this.input()?.nativeElement;
        // not when it closed meanwhile: a closing box would take the keys meant for the page
        if (el) setTimeout(() => this.palette.open() && el.focus(), 10);
      }
    });
    this.typed
      .pipe(
        debounceTime(160),
        map((q) => q.trim()),
        distinctUntilChanged(),
        switchMap((q) => {
          this.found.set({});
          if (q.length < 2) return EMPTY;
          this.searching.set(true);
          return merge(...this.sources(q)).pipe(finalize(() => this.searching.set(false)));
        }),
        takeUntilDestroyed(),
      )
      .subscribe(({ group, hits }) => this.found.update((f) => ({ ...f, [group]: hits })));
  }

  // ------------------------------------------------------------------ searching the data

  /** One search per kind of thing the user may see; each answers on its own, and a failure only hides its group. */
  private sources(q: string): Observable<{ group: HitGroup; hits: Hit[] }>[] {
    const lc = q.toLowerCase();
    const has = (text: string | null | undefined) => !!text && text.toLowerCase().includes(lc);
    const out: Observable<{ group: HitGroup; hits: Hit[] }>[] = [];
    const quiet = { context: silent() };
    const found = <T>(group: HitGroup, source: Observable<T[]>, toHit: (t: T) => Hit, keep: (t: T) => boolean) =>
      source.pipe(
        map((list) => ({ group, hits: list.filter(keep).slice(0, 5).map(toHit) })),
        catchError(() => of({ group, hits: [] as Hit[] })),
      );

    if (this.auth.can('MIGRATION_READ')) {
      out.push(
        found(
          'Migrations',
          this.migrationsApi.list({ search: q, size: 5 }, quiet).pipe(map((p) => p.content)),
          (m) => this.migrationHit(m),
          () => true,
        ),
      );
      out.push(
        found(
          'Schedules',
          this.once('schedules', () => this.migrationsApi.schedules(quiet)),
          (s) => this.scheduleHit(s),
          (s) => has(s.migrationName),
        ),
      );
    }
    if (this.auth.can('CONNECTION_READ')) {
      out.push(
        found(
          'Connections',
          this.connectionsApi.list({ search: q }, quiet),
          (c) => this.connectionHit(c),
          () => true,
        ),
      );
    }
    if (this.auth.can('QUERY_RUN') && this.auth.can('CONNECTION_USE')) {
      out.push(
        found(
          'Saved queries',
          this.once('saved', () => this.queriesApi.saved(quiet)),
          (s) => this.savedHit(s),
          (s) => has(s.name) || has(s.description),
        ),
      );
    }
    if (this.auth.can('CONNECTION_USE')) {
      const places = this.places();
      if (places.length) {
        const lists = places.map((p) =>
          this.once(`tables:${p.connectionId}:${p.schema}`, () =>
            this.connectionsApi.tables(p.connectionId, p.schema!),
          ).pipe(
            map((tables) => tables.map((t) => ({ t, p }))),
            catchError(() => of([] as { t: TableSummary; p: (typeof places)[number] }[])),
          ),
        );
        out.push(
          found(
            'Tables',
            // every place's tables, gathered as they come
            merge(...lists).pipe(scanAll()),
            ({ t, p }) => this.tableHit(t, p),
            ({ t }) => has(t.name),
          ),
        );
      }
    }
    return out;
  }

  /** A list read once while the palette is open. */
  private once<T>(key: string, load: () => Observable<T>): Observable<T> {
    let o = this.cache.get(key) as Observable<T> | undefined;
    if (!o) {
      o = load().pipe(shareReplay(1));
      this.cache.set(key, o);
    }
    return o;
  }

  /** Where to search for tables: the schemas looked at lately (at most three). */
  private places(): { connectionId: string; connectionName: string; schema: string | null }[] {
    const seen = new Set<string>();
    const out: { connectionId: string; connectionName: string; schema: string | null }[] = [];
    for (const r of this.recent.items()) {
      const p = r.place;
      if (!p?.schema) continue;
      const key = `${p.connectionId}:${p.schema}`;
      if (seen.has(key)) continue;
      seen.add(key);
      out.push(p);
      if (out.length === 3) break;
    }
    return out;
  }

  private migrationHit(m: MigrationSummary): Hit {
    return {
      key: `migration:${m.id}`,
      icon: 'rocket_launch',
      label: m.name,
      hint: `${STATUS_META[m.status].label} · ${m.sourceConnectionName} → ${m.targetConnectionName}`,
      run: () => this.router.navigate(['/migrations', m.id]),
    };
  }

  private scheduleHit(s: ScheduleItem): Hit {
    return {
      key: `schedule:${s.migrationId}`,
      icon: 'event_repeat',
      label: s.migrationName,
      hint: `Schedule · ${s.schedule.description}${s.schedule.enabled ? '' : ' (off)'}`,
      run: () => this.router.navigate(['/migrations', s.migrationId]),
    };
  }

  private connectionHit(c: ConnectionDto): Hit {
    const use = this.auth.can('CONNECTION_USE');
    const edit = this.auth.can('CONNECTION_WRITE');
    return {
      key: `connection:${c.id}`,
      icon: 'cable',
      label: c.name,
      hint: `${DB_META[c.type].label} · ${c.environment} · ${use ? 'browse it' : edit ? 'edit it' : 'connections'}`,
      run: () =>
        use
          ? this.router.navigate(['/explorer'], { queryParams: { connection: c.id } })
          : this.router.navigate(['/connections'], { queryParams: edit ? { edit: c.id } : {} }),
    };
  }

  private savedHit(s: SavedQuery): Hit {
    return {
      key: `query:${s.id}`,
      icon: 'bookmark',
      label: s.name,
      hint: `Saved query${s.connectionName ? ' · ' + s.connectionName : ''}${s.mine ? '' : ' · by ' + s.owner}`,
      run: () => this.router.navigate(['/sql'], { queryParams: { saved: s.id } }),
    };
  }

  private tableHit(t: TableSummary, p: { connectionId: string; connectionName: string; schema: string | null }): Hit {
    return {
      key: `table:${p.connectionId}:${t.schema}:${t.name}`,
      icon: t.type === 'VIEW' ? 'view_compact' : 'table',
      label: t.name,
      hint: `${t.type === 'VIEW' ? 'View' : 'Table'} · ${p.connectionName} · ${t.schema}`,
      run: () =>
        this.router.navigate(['/explorer'], {
          queryParams: { connection: p.connectionId, schema: t.schema, table: t.name },
        }),
    };
  }

  globalKey(e: KeyboardEvent): void {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
      e.preventDefault();
      if (!this.auth.isAuthenticated()) return;
      if (this.palette.open()) {
        this.close();
        return;
      }
      this.query.set('');
      this.active.set(0);
      this.found.set({});
      this.cache.clear();
      this.palette.open.set(true);
    } else if (e.key === 'Escape' && this.palette.open()) {
      this.close();
    } else if (this.palette.open() && e.key.length === 1 && !e.ctrlKey && !e.metaKey && !e.altKey) {
      // typed right after Ctrl+K, before the box has the focus: the key still goes into the search
      const box = this.input()?.nativeElement;
      if (box && document.activeElement === box) return;
      e.preventDefault();
      this.setQuery(this.query() + e.key);
      if (box) {
        box.value = this.query(); // the caret goes to the end, so what is typed next follows
        box.focus();
      }
    }
  }

  setQuery(v: string): void {
    this.query.set(v);
    this.active.set(0);
    this.typed.next(v);
  }

  onKey(e: KeyboardEvent): void {
    const n = this.count();
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      this.active.update((i) => (n ? (i + 1) % n : 0));
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      this.active.update((i) => (n ? (i - 1 + n) % n : 0));
    } else if (e.key === 'Enter') {
      e.preventDefault();
      const all = this.groups().flatMap((g) => g.items);
      const hit = all.find((x) => x.index === this.active());
      if (hit) this.exec(hit);
    }
  }

  exec(e: { run: () => void }): void {
    this.close();
    e.run();
  }

  close(): void {
    // the box fades out with the palette: give the keys back to the page at once
    const box = this.input()?.nativeElement;
    if (box && document.activeElement === box) box.blur();
    this.palette.open.set(false);
    this.query.set('');
    this.typed.next('');
    this.found.set({});
    this.cache.clear();
  }

  private go(path: string, queryParams?: Record<string, unknown>): void {
    this.router.navigate([path], { queryParams });
  }
}

/** Gathers the arrays a stream sends into one growing array. */
function scanAll<T>() {
  return (source: Observable<T[]>): Observable<T[]> =>
    new Observable<T[]>((sub) => {
      let all: T[] = [];
      return source.subscribe({
        next: (part) => {
          all = all.concat(part);
          sub.next(all);
        },
        error: (e) => sub.error(e),
        complete: () => sub.complete(),
      });
    });
}
