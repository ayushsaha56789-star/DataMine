import { ChangeDetectionStrategy, Component, computed, inject, input, OnInit, output, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { ConnectionsApi } from '../../core/api.services';
import { silent } from '../../core/auth.service';
import { buildJdbcUrl, DB_META, ENV_META } from '../../core/db-meta';
import { fieldErrors, problemMessage } from '../../core/format';
import {
  ConnectionDto,
  ConnectionRequest,
  ConnectionTypeInfo,
  DatabaseType,
  Environment,
  ENVIRONMENTS,
  OracleConnectMode,
  TestResult,
} from '../../core/models';
import { ToastService } from '../../core/ui.services';
import { Drawer } from '../../shared/overlays';
import { DbBadge, Icon } from '../../shared/ui';

interface Draft {
  name: string;
  type: DatabaseType;
  host: string;
  port: number | null;
  database: string;
  username: string;
  password: string;
  defaultSchema: string;
  environment: Environment;
  ssl: boolean;
  oracleConnectMode: OracleConnectMode;
  jdbcUrlOverride: string;
  properties: { key: string; value: string }[];
  description: string;
  tags: string[];
}

const MASK = '********';

/** Create / edit a connection profile in a drawer, with a live JDBC URL and a "test before save" button. */
@Component({
  selector: 'dm-connection-form',
  imports: [FormsModule, Drawer, Icon, DbBadge],
  templateUrl: './connection-form.html',
  styleUrl: './connection-form.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ConnectionForm implements OnInit {
  readonly connection = input<ConnectionDto | null>(null);
  readonly types = input.required<ConnectionTypeInfo[]>();
  readonly closed = output<void>();
  readonly saved = output<ConnectionDto>();

  private readonly api = inject(ConnectionsApi);
  private readonly toast = inject(ToastService);

  protected readonly environments = ENVIRONMENTS;
  protected readonly envMeta = ENV_META;
  protected readonly dbMeta = DB_META;
  protected readonly mask = MASK;

  protected d!: Draft;
  protected tagInput = '';
  protected readonly showPassword = signal(false);
  protected readonly advanced = signal(false);
  protected readonly saving = signal(false);
  protected readonly testing = signal(false);
  protected readonly test = signal<TestResult | null>(null);
  protected readonly errors = signal<Record<string, string>>({});
  protected readonly formError = signal<string | null>(null);
  protected readonly isEdit = computed(() => !!this.connection());

  ngOnInit(): void {
    const c = this.connection();
    const first = this.types()[0];
    this.d = c
      ? {
          name: c.name,
          type: c.type,
          host: c.host ?? '',
          port: c.port,
          database: c.database ?? '',
          username: c.username,
          password: '',
          defaultSchema: c.defaultSchema ?? '',
          environment: c.environment,
          ssl: c.ssl,
          oracleConnectMode: (c.oracleConnectMode as OracleConnectMode) ?? 'SERVICE_NAME',
          jdbcUrlOverride: c.jdbcUrlOverride ?? '',
          properties: Object.entries(c.properties ?? {}).map(([key, value]) => ({ key, value })),
          description: c.description ?? '',
          tags: [...(c.tags ?? [])],
        }
      : {
          name: '',
          type: first?.type ?? 'POSTGRESQL',
          host: 'localhost',
          port: first?.defaultPort ?? 5432,
          database: first?.defaultDatabase ?? '',
          username: '',
          password: '',
          defaultSchema: '',
          environment: 'DEV',
          ssl: false,
          oracleConnectMode: 'SERVICE_NAME',
          jdbcUrlOverride: '',
          properties: [],
          description: '',
          tags: [],
        };
    if (c && (c.jdbcUrlOverride || Object.keys(c.properties ?? {}).length || c.description || c.tags?.length)) {
      this.advanced.set(true);
    }
  }

  protected info(type: DatabaseType): ConnectionTypeInfo | undefined {
    return this.types().find((t) => t.type === type);
  }

  protected pickType(type: DatabaseType): void {
    if (type === this.d.type) return;
    const before = this.info(this.d.type);
    const after = this.info(type);
    // Swap the defaults the user has not changed.
    if (this.d.port == null || this.d.port === before?.defaultPort) this.d.port = after?.defaultPort ?? null;
    if (!this.d.database || this.d.database === before?.defaultDatabase) this.d.database = after?.defaultDatabase ?? '';
    if (this.d.jdbcUrlOverride && !this.d.jdbcUrlOverride.startsWith(this.prefix(type))) this.d.jdbcUrlOverride = '';
    this.d.type = type;
    this.test.set(null);
  }

  protected jdbcUrl(): string {
    return buildJdbcUrl(this.request());
  }

  protected prefix(type: DatabaseType): string {
    return {
      ORACLE: 'jdbc:oracle:thin:',
      SQLSERVER: 'jdbc:sqlserver:',
      POSTGRESQL: 'jdbc:postgresql:',
      DB2: 'jdbc:db2:',
    }[type];
  }

  protected addProperty(): void {
    this.d.properties.push({ key: '', value: '' });
  }

  protected removeProperty(i: number): void {
    this.d.properties.splice(i, 1);
  }

  protected isSecretKey(key: string): boolean {
    return /password|secret|passphrase|token|credential/i.test(key);
  }

  protected addTag(): void {
    const parts = this.tagInput
      .split(',')
      .map((t) => t.trim().toLowerCase())
      .filter(Boolean);
    for (const t of parts) if (!this.d.tags.includes(t) && this.d.tags.length < 20) this.d.tags.push(t.slice(0, 30));
    this.tagInput = '';
  }

  protected tagKey(e: KeyboardEvent): void {
    if (e.key === 'Enter' || e.key === ',') {
      e.preventDefault();
      this.addTag();
    } else if (e.key === 'Backspace' && !this.tagInput && this.d.tags.length) {
      this.d.tags.pop();
    }
  }

  protected err(field: string): string | null {
    return this.errors()[field] ?? null;
  }

  runTest(): void {
    if (!this.validate(false)) return;
    this.testing.set(true);
    this.test.set(null);
    this.api.testDraft(this.request(), this.connection()?.id ?? null, { context: silent() }).subscribe({
      next: (r) => {
        this.testing.set(false);
        this.test.set(r);
      },
      error: (e) => {
        this.testing.set(false);
        this.applyErrors(e);
        this.test.set({
          success: false,
          message: problemMessage(e, 'The test could not run'),
          latencyMs: 0,
          databaseProduct: null,
          databaseVersion: null,
          driverVersion: null,
          jdbcUrl: this.jdbcUrl(),
        });
      },
    });
  }

  save(): void {
    if (!this.validate(true)) return;
    this.saving.set(true);
    this.formError.set(null);
    const c = this.connection();
    const call = c ? this.api.update(c.id, this.request()) : this.api.create(this.request());
    call.subscribe({
      next: (saved) => {
        this.saving.set(false);
        this.toast.success(c ? 'Connection updated' : 'Connection saved', saved.name);
        this.saved.emit(saved);
      },
      error: (e) => {
        this.saving.set(false);
        this.applyErrors(e);
      },
    });
  }

  private validate(forSave: boolean): boolean {
    const e: Record<string, string> = {};
    const d = this.d;
    if (forSave && !d.name.trim()) e['name'] = 'Give the connection a name';
    if (!d.username.trim()) e['username'] = 'Enter the database user';
    if (!d.jdbcUrlOverride.trim()) {
      if (!d.host.trim()) e['host'] = 'Enter the host';
      if (!d.database.trim())
        e['database'] = 'Enter the ' + (this.info(d.type)?.databaseLabel ?? 'database').toLowerCase();
    } else if (!d.jdbcUrlOverride.trim().startsWith(this.prefix(d.type))) {
      e['jdbcUrlOverride'] = `Must start with ${this.prefix(d.type)}`;
    }
    if (d.port != null && (d.port < 1 || d.port > 65535)) e['port'] = 'Use 1 to 65535';
    const keys = d.properties.map((p) => p.key.trim()).filter(Boolean);
    if (new Set(keys.map((k) => k.toLowerCase())).size !== keys.length) e['properties'] = 'Each property only once';
    this.errors.set(e);
    if (Object.keys(e).length && !this.advanced() && (e['jdbcUrlOverride'] || e['properties'])) this.advanced.set(true);
    return Object.keys(e).length === 0;
  }

  private applyErrors(e: unknown): void {
    const fe = fieldErrors(e);
    if (Object.keys(fe).length) {
      // Property errors come back as properties[key]; show them on the properties block.
      const mapped: Record<string, string> = {};
      for (const [k, v] of Object.entries(fe)) mapped[k.startsWith('properties') ? 'properties' : k] = v;
      this.errors.set(mapped);
      if (mapped['properties'] || mapped['jdbcUrlOverride'] || mapped['tags']) this.advanced.set(true);
      this.formError.set(null);
    } else if (e instanceof HttpErrorResponse && e.status === 409) {
      this.errors.set({ name: problemMessage(e) });
    } else {
      this.formError.set(problemMessage(e));
    }
  }

  private request(): ConnectionRequest {
    const d = this.d;
    const props: Record<string, string> = {};
    for (const p of d.properties) if (p.key.trim()) props[p.key.trim()] = p.value;
    return {
      name: d.name.trim(),
      type: d.type,
      host: d.host.trim(),
      port: d.port,
      database: d.database.trim(),
      username: d.username.trim(),
      password: d.password ? d.password : null,
      defaultSchema: d.defaultSchema.trim() || null,
      environment: d.environment,
      ssl: d.ssl,
      oracleConnectMode: d.type === 'ORACLE' ? d.oracleConnectMode : null,
      jdbcUrlOverride: d.jdbcUrlOverride.trim() || null,
      properties: props,
      description: d.description.trim() || null,
      tags: d.tags,
    };
  }
}
