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
import { Router } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { ThemeService } from '../core/theme.service';
import { PaletteService } from '../core/ui.services';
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
              placeholder="Jump anywhere… try “migration” or “theme”"
              aria-label="Search commands"
            />
            <span class="kbd">esc</span>
          </div>
          <div class="cp-list" role="listbox">
            @for (g of groups(); track g.name) {
              <div class="cp-group">{{ g.name }}</div>
              @for (c of g.items; track c.cmd.id) {
                <button
                  class="cp-item"
                  role="option"
                  [class.on]="c.index === active()"
                  [attr.aria-selected]="c.index === active()"
                  (mouseenter)="active.set(c.index)"
                  (click)="exec(c.cmd)"
                >
                  <span class="cp-ic"><dm-icon [name]="c.cmd.icon" /></span>
                  <span class="grow">
                    <strong>{{ c.cmd.label }}</strong>
                    <small>{{ c.cmd.hint }}</small>
                  </span>
                  <dm-icon name="keyboard_return" class="ret" />
                </button>
              }
            } @empty {
              <div class="cp-empty">No vibes match “{{ query() }}” 🫠</div>
            }
          </div>
          <div class="cp-foot">
            <span><span class="kbd">↑</span>&nbsp;<span class="kbd">↓</span> move</span>
            <span><span class="kbd">enter</span> open</span>
            <span><span class="kbd">ctrl</span>&nbsp;<span class="kbd">K</span> toggle</span>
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
      color: var(--text-3);
      font-size: 0.78rem;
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

  protected readonly query = signal('');
  protected readonly active = signal(0);
  private readonly input = viewChild<ElementRef<HTMLInputElement>>('q');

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

  protected readonly groups = computed(() => {
    const items = this.filtered();
    const order: Command['group'][] = ['Navigate', 'Create', 'Preferences'];
    let index = 0;
    const out: { name: string; items: { cmd: Command; index: number }[] }[] = [];
    for (const g of order) {
      const cmds = items.filter((c) => c.group === g);
      if (cmds.length) out.push({ name: g, items: cmds.map((cmd) => ({ cmd, index: index++ })) });
    }
    return out;
  });

  constructor() {
    effect(() => {
      if (this.palette.open()) {
        const el = this.input()?.nativeElement;
        if (el) setTimeout(() => el.focus(), 10);
      }
    });
  }

  globalKey(e: KeyboardEvent): void {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
      e.preventDefault();
      if (!this.auth.isAuthenticated()) return;
      this.query.set('');
      this.active.set(0);
      this.palette.toggle();
    } else if (e.key === 'Escape' && this.palette.open()) {
      this.close();
    }
  }

  setQuery(v: string): void {
    this.query.set(v);
    this.active.set(0);
  }

  onKey(e: KeyboardEvent): void {
    const n = this.filtered().length;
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
      if (hit) this.exec(hit.cmd);
    }
  }

  exec(c: Command): void {
    this.close();
    c.run();
  }

  close(): void {
    this.palette.open.set(false);
    this.query.set('');
  }

  private go(path: string, queryParams?: Record<string, unknown>): void {
    this.router.navigate([path], { queryParams });
  }
}
