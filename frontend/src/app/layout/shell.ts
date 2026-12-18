import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { filter } from 'rxjs';
import { environment } from '../../environments/environment';
import { MigrationsApi } from '../core/api.services';
import { AuthService, silent } from '../core/auth.service';
import { ACCENTS, ThemeService } from '../core/theme.service';
import { PaletteService } from '../core/ui.services';
import { CommandPalette } from '../shared/command-palette';
import { Avatar, Icon, Logo, ThemeToggle } from '../shared/ui';
import { NotificationBell } from './notification-bell';
import { Shortcuts } from './shortcuts';

interface NavItem {
  path: string;
  label: string;
  icon: string;
  perm: string | null;
  exact?: boolean;
}

interface NavGroup {
  label: string;
  items: NavItem[];
}

const NAV: NavGroup[] = [
  {
    label: 'Overview',
    items: [{ path: '/', label: 'Dashboard', icon: 'space_dashboard', perm: 'DASHBOARD_VIEW', exact: true }],
  },
  {
    label: 'Data',
    items: [
      { path: '/connections', label: 'Connections', icon: 'cable', perm: 'CONNECTION_READ' },
      { path: '/explorer', label: 'Explorer', icon: 'travel_explore', perm: 'CONNECTION_USE' },
      { path: '/sql', label: 'SQL workspace', icon: 'terminal', perm: 'QUERY_RUN' },
      { path: '/schema-sync', label: 'Schema sync', icon: 'account_tree', perm: 'SCHEMA_READ', exact: true },
      { path: '/type-mappings', label: 'Type mappings', icon: 'swap_horiz', perm: 'SCHEMA_READ' },
      { path: '/migrations', label: 'Migrations', icon: 'rocket_launch', perm: 'MIGRATION_READ' },
      { path: '/schedules', label: 'Schedules', icon: 'event_repeat', perm: 'MIGRATION_READ' },
    ],
  },
  {
    label: 'Admin',
    items: [
      { path: '/admin/users', label: 'Users', icon: 'group', perm: 'USER_MANAGE' },
      { path: '/admin/roles', label: 'Roles', icon: 'shield_person', perm: 'ROLE_MANAGE' },
      { path: '/admin/integrations', label: 'Integrations', icon: 'webhook', perm: 'INTEGRATION_MANAGE' },
      { path: '/admin/audit', label: 'Audit trail', icon: 'receipt_long', perm: 'AUDIT_READ' },
      { path: '/admin/system', label: 'System health', icon: 'monitor_heart', perm: 'SYSTEM_MONITOR' },
    ],
  },
];

const COLLAPSED_KEY = 'dm.sidebar.collapsed';

/** Signed-in layout: sidebar navigation, top bar, command palette and the routed page. */
@Component({
  selector: 'dm-shell',
  imports: [
    RouterOutlet,
    RouterLink,
    RouterLinkActive,
    Icon,
    Logo,
    Avatar,
    ThemeToggle,
    CommandPalette,
    NotificationBell,
    Shortcuts,
  ],
  templateUrl: './shell.html',
  styleUrl: './shell.scss',
  host: {
    '(document:keydown.escape)': 'menuOpen.set(false); accentOpen.set(false)',
    '(window:scroll)': 'onScroll()',
  },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Shell {
  protected readonly auth = inject(AuthService);
  protected readonly theme = inject(ThemeService);
  protected readonly palette = inject(PaletteService);
  private readonly migrations = inject(MigrationsApi);
  private readonly router = inject(Router);

  protected readonly mock = environment.mock;
  protected readonly accents = ACCENTS;
  protected readonly collapsed = signal(localStorage.getItem(COLLAPSED_KEY) === '1');
  protected readonly mobileOpen = signal(false);
  protected readonly menuOpen = signal(false);
  protected readonly accentOpen = signal(false);
  protected readonly running = signal(0);
  /** The page is scrolled: the top bar gets a frosted background so content passing under it stays readable. */
  protected readonly scrolled = signal(false);

  protected onScroll(): void {
    this.scrolled.set(window.scrollY > 8);
  }
  protected readonly isMac = /Mac|iPhone|iPad/.test(navigator.platform);

  protected readonly nav = computed(() =>
    NAV.map((g) => ({ ...g, items: g.items.filter((i) => this.auth.can(i.perm)) })).filter((g) => g.items.length),
  );
  protected readonly roleLabel = computed(() => {
    const roles = this.auth.user()?.roles ?? [];
    return roles.length ? roles.map((r) => r.replace(/_/g, ' ').toLowerCase()).join(', ') : 'no role';
  });

  private pollTimer: ReturnType<typeof setInterval> | null = null;

  constructor() {
    this.auth.refreshProfile();
    this.router.events.pipe(filter((e) => e instanceof NavigationEnd)).subscribe(() => {
      this.mobileOpen.set(false);
      this.menuOpen.set(false);
    });
    this.pollRunning();
    this.pollTimer = setInterval(() => this.pollRunning(), 15000);
    inject(DestroyRef).onDestroy(() => this.pollTimer && clearInterval(this.pollTimer));
  }

  toggleCollapsed(): void {
    this.collapsed.update((v) => !v);
    localStorage.setItem(COLLAPSED_KEY, this.collapsed() ? '1' : '0');
  }

  openPalette(): void {
    this.palette.open.set(true);
  }

  signOut(): void {
    this.auth.logout();
  }

  private pollRunning(): void {
    if (!this.auth.can('MIGRATION_READ') || document.hidden) return;
    this.migrations.stats({ context: silent() }).subscribe({
      next: (s) => this.running.set(s.running),
      error: () => undefined,
    });
  }
}
