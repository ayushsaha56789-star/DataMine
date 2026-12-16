import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { SystemApi } from '../../core/api.services';
import { silent } from '../../core/auth.service';
import { problemMessage } from '../../core/format';
import { HealthStatus, ServiceHealth, SystemHealth } from '../../core/models';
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

  constructor() {
    this.refresh();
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
