import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { ConnectionsApi } from '../../core/api.services';
import { AuthService, silent } from '../../core/auth.service';
import { DB_META, DEFAULT_CONNECTION_TYPES, ENV_META } from '../../core/db-meta';
import { problemMessage } from '../../core/format';
import {
  ConnectionDto,
  ConnectionStats,
  ConnectionTypeInfo,
  DATABASE_TYPES,
  DatabaseType,
  Environment,
  ENVIRONMENTS,
} from '../../core/models';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { AgoPipe, CanDirective } from '../../shared/directives';
import { Stat } from '../../shared/stat';
import { DbBadge, EmptyState, Icon } from '../../shared/ui';
import { ConnectionForm } from './connection-form';
import { PageArt } from '../../shared/page-art';

@Component({
  selector: 'dm-connections',
  imports: [PageArt, Icon, DbBadge, EmptyState, Stat, CanDirective, AgoPipe, ConnectionForm],
  templateUrl: './connections.html',
  styleUrl: './connections.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ConnectionsPage {
  protected readonly auth = inject(AuthService);
  private readonly api = inject(ConnectionsApi);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);

  protected readonly dbTypes = DATABASE_TYPES;
  protected readonly dbMeta = DB_META;
  protected readonly envs = ENVIRONMENTS;
  protected readonly envMeta = ENV_META;

  protected readonly types = signal<ConnectionTypeInfo[]>(DEFAULT_CONNECTION_TYPES);
  protected readonly connections = signal<ConnectionDto[] | null>(null);
  protected readonly stats = signal<ConnectionStats | null>(null);
  protected readonly search = signal('');
  protected readonly typeFilter = signal<DatabaseType | null>(null);
  protected readonly envFilter = signal<Environment | null>(null);
  protected readonly testing = signal<Set<string>>(new Set());
  protected readonly formOpen = signal(false);
  protected readonly editing = signal<ConnectionDto | null>(null);
  protected readonly loadError = signal<string | null>(null);

  protected readonly filtered = computed(() => {
    const q = this.search().trim().toLowerCase();
    const type = this.typeFilter();
    const env = this.envFilter();
    return (this.connections() ?? []).filter(
      (c) =>
        (!type || c.type === type) &&
        (!env || c.environment === env) &&
        (!q ||
          `${c.name} ${c.host} ${c.database} ${c.username} ${c.tags.join(' ')} ${c.description ?? ''}`
            .toLowerCase()
            .includes(q)),
    );
  });

  protected readonly countByType = computed(() => {
    const out: Partial<Record<DatabaseType, number>> = {};
    for (const c of this.connections() ?? []) out[c.type] = (out[c.type] ?? 0) + 1;
    return out;
  });

  constructor() {
    this.api
      .types({ context: silent() })
      .subscribe({ next: (t) => t.length && this.types.set(t), error: () => undefined });
    this.load();
    // ?new=1 and ?edit=<id> open the form, also when the page is open already (the command palette, n then c)
    this.route.queryParamMap.pipe(takeUntilDestroyed()).subscribe((q) => {
      if (this.formOpen() || !this.auth.can('CONNECTION_WRITE')) return;
      if (q.get('new')) this.openNew();
      else this.editFromAddress(q.get('edit'));
    });
  }

  load(): void {
    this.loadError.set(null);
    this.api.list({}, { context: silent() }).subscribe({
      next: (list) => {
        this.connections.set(list);
        this.editFromAddress(this.route.snapshot.queryParamMap.get('edit'));
      },
      error: (e) => {
        this.connections.set([]);
        this.loadError.set(problemMessage(e, 'Could not load connections'));
      },
    });
    this.api.stats({ context: silent() }).subscribe({ next: (s) => this.stats.set(s), error: () => undefined });
  }

  openNew(): void {
    this.editing.set(null);
    this.formOpen.set(true);
  }

  private editFromAddress(id: string | null): void {
    const target = id && this.connections()?.find((c) => c.id === id);
    if (target && this.auth.can('CONNECTION_WRITE') && !this.formOpen()) this.openEdit(target);
  }

  openEdit(c: ConnectionDto): void {
    this.editing.set(c);
    this.formOpen.set(true);
  }

  closeForm(): void {
    this.formOpen.set(false);
    if (this.route.snapshot.queryParamMap.keys.length) {
      this.router.navigate([], { queryParams: {}, replaceUrl: true });
    }
  }

  onSaved(saved: ConnectionDto): void {
    this.connections.update((list) => {
      const rest = (list ?? []).filter((c) => c.id !== saved.id);
      return [saved, ...rest].sort((a, b) => a.name.localeCompare(b.name));
    });
    this.closeForm();
    this.api.stats({ context: silent() }).subscribe({ next: (s) => this.stats.set(s), error: () => undefined });
  }

  isTesting(id: string): boolean {
    return this.testing().has(id);
  }

  test(c: ConnectionDto): void {
    this.testing.update((s) => new Set(s).add(c.id));
    const finish = () =>
      this.testing.update((s) => {
        const n = new Set(s);
        n.delete(c.id);
        return n;
      });
    this.api.test(c.id).subscribe({
      next: (r) => {
        finish();
        if (r.success)
          this.toast.success(
            `${c.name} is reachable`,
            `${r.databaseProduct ?? ''} ${r.databaseVersion ?? ''} · ${r.latencyMs} ms`,
          );
        else this.toast.error(`${c.name} failed`, r.message);
        // The test result is stored on the profile; re-read it so the card shows it.
        this.api.get(c.id).subscribe({
          next: (fresh) => this.connections.update((list) => (list ?? []).map((x) => (x.id === fresh.id ? fresh : x))),
          error: () => undefined,
        });
        this.api.stats({ context: silent() }).subscribe({ next: (s) => this.stats.set(s), error: () => undefined });
      },
      error: finish,
    });
  }

  async remove(c: ConnectionDto): Promise<void> {
    const ok = await this.confirm.ask({
      title: `Delete “${c.name}”?`,
      message:
        'The saved profile and its encrypted password are removed. Migrations and sync history keep their copied names.',
      confirmText: 'Delete connection',
      danger: true,
      icon: 'delete',
      requireText: c.environment === 'PROD' ? c.name : undefined,
    });
    if (!ok) return;
    this.api.delete(c.id).subscribe({
      next: () => {
        this.connections.update((list) => (list ?? []).filter((x) => x.id !== c.id));
        this.toast.success('Connection deleted', c.name);
        this.api.stats({ context: silent() }).subscribe({ next: (s) => this.stats.set(s), error: () => undefined });
      },
      error: () => undefined,
    });
  }

  explore(c: ConnectionDto): void {
    this.router.navigate(['/explorer'], { queryParams: { connection: c.id } });
  }

  protected testTone(c: ConnectionDto): 'success' | 'danger' | '' {
    return c.lastTestStatus === 'SUCCESS' ? 'success' : c.lastTestStatus === 'FAILED' ? 'danger' : '';
  }
}
