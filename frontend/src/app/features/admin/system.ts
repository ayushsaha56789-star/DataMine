import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { forkJoin, map } from 'rxjs';
import { EncryptedValues, SystemApi } from '../../core/api.services';
import { silent } from '../../core/auth.service';
import { problemMessage } from '../../core/format';
import { EncryptionStatus, HealthStatus, ServiceHealth, SystemHealth } from '../../core/models';
import { ToastService } from '../../core/ui.services';
import { DateTimePipe } from '../../shared/directives';
import { Icon } from '../../shared/ui';
import { PageArt } from '../../shared/page-art';

interface ServiceInfo {
  label: string;
  icon: string;
  port: number;
  role: string;
}

const SERVICES: Record<string, ServiceInfo> = {
  'discovery-server': {
    label: 'Discovery',
    icon: 'hub',
    port: 8761,
    role: 'Eureka registry: services find each other here',
  },
  'api-gateway': {
    label: 'API gateway',
    icon: 'router',
    port: 8080,
    role: 'The only door for the browser: routing, JWT checks, CORS',
  },
  'auth-service': {
    label: 'Auth',
    icon: 'shield_person',
    port: 8081,
    role: 'Sign-in, users, roles, permissions, audit trail',
  },
  'connection-service': {
    label: 'Connections',
    icon: 'cable',
    port: 8082,
    role: 'Encrypted profiles, tests, metadata explorer',
  },
  'schema-service': {
    label: 'Schema sync',
    icon: 'account_tree',
    port: 8083,
    role: 'Type matrix, rules, DDL plans and applies',
  },
  'migration-service': {
    label: 'Migration',
    icon: 'rocket_launch',
    port: 8084,
    role: 'Spring Batch jobs, transforms, progress, logs',
  },
};

const REFRESH_SECONDS = 15;

interface KeyRow {
  of: EncryptedValues;
  label: string;
  icon: string;
  /** One item, for names in messages. */
  item: string;
}

/** What each service keeps encrypted. */
const KEY_ROWS: KeyRow[] = [
  { of: 'connections', label: 'Saved database passwords', icon: 'password', item: 'connection' },
  { of: 'webhooks', label: 'Webhook addresses and secrets', icon: 'webhook', item: 'webhook' },
];

/** Microservice health as the gateway sees it, refreshed every few seconds. */
@Component({
  selector: 'dm-system',
  imports: [PageArt, Icon, DateTimePipe],
  templateUrl: './system.html',
  styleUrl: './system.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SystemPage {
  private readonly api = inject(SystemApi);
  private readonly toast = inject(ToastService);

  protected readonly health = signal<SystemHealth | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly loading = signal(false);
  protected readonly countdown = signal(REFRESH_SECONDS);
  protected readonly refreshSeconds = REFRESH_SECONDS;

  protected readonly byName = computed(() => {
    const m = new Map<string, ServiceHealth>();
    for (const s of this.health()?.services ?? []) m.set(s.name, s);
    return m;
  });
  protected readonly down = computed(() => (this.health()?.services ?? []).filter((s) => s.status !== 'UP'));
  protected readonly backends = ['auth-service', 'connection-service', 'schema-service', 'migration-service'];

  protected readonly keyRows = KEY_ROWS;
  protected readonly keys = signal<Partial<Record<EncryptedValues, EncryptionStatus>>>({});
  protected readonly keyErrors = signal<Partial<Record<EncryptedValues, string>>>({});
  protected readonly moving = signal(false);
  /** The statuses known: a service that did not answer has none. */
  private readonly keyStatuses = computed(() =>
    Object.values(this.keys()).filter((s): s is EncryptionStatus => s !== undefined),
  );
  protected readonly anyOlder = computed(() => this.keyStatuses().some((s) => s.older > 0));
  /** Both services must use the same key; different ids mean different settings or key files. */
  protected readonly keyIds = computed(() => [...new Set(this.keyStatuses().map((s) => s.keyId))]);
  protected readonly unreadable = computed(() =>
    KEY_ROWS.flatMap((r) => (this.keys()[r.of]?.unreadableNames ?? []).map((n) => `${n} (${r.item})`)),
  );
  /** Every value is on the current key while older keys are still configured: they can go. */
  protected readonly olderKeysUnused = computed(() => {
    const all = this.keyStatuses();
    return (
      all.length === KEY_ROWS.length && all.some((s) => s.olderKeys > 0) && all.every((s) => !s.older && !s.unreadable)
    );
  });

  constructor() {
    this.refresh();
    this.loadKeys();
    const t = setInterval(() => {
      if (document.hidden) return;
      const n = this.countdown() - 1;
      if (n <= 0) this.refresh();
      else this.countdown.set(n);
    }, 1000);
    inject(DestroyRef).onDestroy(() => clearInterval(t));
  }

  refresh(): void {
    this.countdown.set(REFRESH_SECONDS);
    this.loading.set(true);
    this.api.health({ context: silent() }).subscribe({
      next: (h) => {
        this.loading.set(false);
        this.error.set(null);
        this.health.set(h);
      },
      error: (e) => {
        this.loading.set(false);
        this.error.set(problemMessage(e, 'The gateway did not answer'));
      },
    });
  }

  /** The Refresh button: health and keys (the timer refreshes health only). */
  protected refreshAll(): void {
    this.refresh();
    this.loadKeys();
  }

  protected loadKeys(): void {
    for (const r of KEY_ROWS) {
      this.api.encryption(r.of, { context: silent() }).subscribe({
        next: (s) => {
          this.keys.update((k) => ({ ...k, [r.of]: s }));
          this.keyErrors.update((e) => ({ ...e, [r.of]: undefined }));
        },
        error: (e) => {
          this.keys.update((k) => ({ ...k, [r.of]: undefined }));
          this.keyErrors.update((k) => ({ ...k, [r.of]: problemMessage(e, 'The service did not answer') }));
        },
      });
    }
  }

  /** Moves every value on an older key to the current one; nothing else changes. */
  protected reencrypt(): void {
    const due = KEY_ROWS.filter((r) => (this.keys()[r.of]?.older ?? 0) > 0);
    if (!due.length) return;
    this.moving.set(true);
    forkJoin(due.map((r) => this.api.reencrypt(r.of).pipe(map((result) => ({ r, result }))))).subscribe({
      next: (done) => {
        this.moving.set(false);
        for (const { r, result } of done) this.keys.update((k) => ({ ...k, [r.of]: result.status }));
        const moved = done.reduce((n, d) => n + d.result.moved, 0);
        this.toast.success(
          'Moved to the current key',
          done.map(({ r, result }) => `${result.moved} ${r.item}${result.moved === 1 ? '' : 's'}`).join(', ') +
            (moved ? '' : ': nothing was left to move'),
        );
      },
      error: (e) => {
        this.moving.set(false);
        this.toast.error('Not re-encrypted', problemMessage(e, 'The service did not answer'));
        this.loadKeys();
      },
    });
  }

  protected coreIcon(): string {
    const h = this.health();
    return !h ? 'hourglass_empty' : h.status === 'UP' ? 'favorite' : 'heart_broken';
  }

  protected info(name: string): ServiceInfo {
    return SERVICES[name] ?? { label: name, icon: 'dns', port: 0, role: '' };
  }

  protected status(name: string): HealthStatus {
    return this.byName().get(name)?.status ?? (this.health() ? 'DOWN' : 'UNKNOWN');
  }

  protected tone(s: HealthStatus): string {
    return s === 'UP' ? 'success' : s === 'UNKNOWN' ? 'warning' : 'danger';
  }
}
