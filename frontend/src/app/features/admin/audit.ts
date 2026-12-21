import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { AdminApi } from '../../core/api.services';
import { downloadText, problemMessage } from '../../core/format';
import { AuditEventDto, Outcome, Page } from '../../core/models';
import { AgoPipe, DateTimePipe } from '../../shared/directives';
import { Avatar, EmptyState, Icon, Pager } from '../../shared/ui';
import { PageArt } from '../../shared/page-art';

/** Every action the services record (see the backend's audit calls), for the filter. */
const ACTIONS = [
  'LOGIN',
  'LOGOUT',
  'SESSION_END',
  'SESSIONS_END_OTHERS',
  'SESSION_REUSE',
  'PASSWORD_CHANGE',
  'USER_CREATE',
  'USER_UPDATE',
  'USER_DELETE',
  'USER_PASSWORD_RESET',
  'USER_SESSIONS_END',
  'ROLE_CREATE',
  'ROLE_UPDATE',
  'ROLE_DELETE',
  'CONNECTION_CREATE',
  'CONNECTION_UPDATE',
  'CONNECTION_DELETE',
  'CONNECTION_TEST',
  'QUERY_RUN',
  'SAVED_QUERY_CREATE',
  'SAVED_QUERY_UPDATE',
  'SAVED_QUERY_DELETE',
  'MAPPING_RULE_CREATE',
  'MAPPING_RULE_DELETE',
  'SCHEMA_APPLY',
  'MIGRATION_CREATE',
  'MIGRATION_START',
  'MIGRATION_STOP',
  'MIGRATION_RESTART',
  'MIGRATION_FINISH',
  'MIGRATION_DELETE',
  'MIGRATION_RESET_INCREMENTAL',
  'MIGRATION_COMPARE',
  'MIGRATION_COMPARE_STOP',
  'SCHEDULE_SAVE',
  'SCHEDULE_PAUSE',
  'SCHEDULE_DELETE',
  'SCHEDULE_SKIP',
  'SCHEDULE_NOT_STARTED',
  'RUN_AS_TOKEN',
  'WEBHOOK_CREATE',
  'WEBHOOK_UPDATE',
  'WEBHOOK_DELETE',
  'WEBHOOK_PAUSE',
  'WEBHOOK_SECRET',
  'WEBHOOK_TEST',
  'WEBHOOK_RESEND',
  'ENCRYPTION_REENCRYPT',
];

@Component({
  selector: 'dm-audit',
  imports: [PageArt, FormsModule, Icon, Avatar, EmptyState, Pager, AgoPipe, DateTimePipe],
  templateUrl: './audit.html',
  styleUrls: ['./admin.scss', './audit.scss'],
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AuditPage {
  private readonly api = inject(AdminApi);

  protected readonly actions = ACTIONS;
  protected search = '';
  protected action = '';
  protected username = '';
  protected outcome: Outcome | '' = '';
  protected from = '';
  protected to = '';

  protected readonly page = signal<Page<AuditEventDto> | null>(null);
  protected readonly error = signal<string | null>(null);
  protected readonly loading = signal(false);
  protected readonly expanded = signal<number | null>(null);
  private timer: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    this.load(0);
  }

  load(page: number): void {
    this.loading.set(true);
    this.api
      .audit({
        search: this.search.trim() || undefined,
        action: this.action || undefined,
        username: this.username.trim() || undefined,
        outcome: this.outcome || undefined,
        from: this.from ? new Date(this.from + 'T00:00:00').toISOString() : undefined,
        to: this.to ? new Date(this.to + 'T23:59:59.999').toISOString() : undefined,
        page,
        size: 25,
      })
      .subscribe({
        next: (p) => {
          this.loading.set(false);
          this.error.set(null);
          this.page.set(p);
        },
        error: (e) => {
          this.loading.set(false);
          this.error.set(problemMessage(e, 'Could not load the audit trail'));
        },
      });
  }

  changed(debounce = false): void {
    if (this.timer) clearTimeout(this.timer);
    if (debounce) this.timer = setTimeout(() => this.load(0), 300);
    else this.load(0);
  }

  setOutcome(o: Outcome | ''): void {
    this.outcome = o;
    this.load(0);
  }

  clear(): void {
    this.search = '';
    this.action = '';
    this.username = '';
    this.outcome = '';
    this.from = '';
    this.to = '';
    this.load(0);
  }

  protected hasFilters(): boolean {
    return !!(this.search || this.action || this.username || this.outcome || this.from || this.to);
  }

  exportCsv(): void {
    const rows = this.page()?.content ?? [];
    const esc = (v: unknown) => `"${String(v ?? '').replace(/"/g, '""')}"`;
    const head = ['timestamp', 'username', 'service', 'action', 'target', 'details', 'outcome', 'ip'];
    const lines = rows.map((e) =>
      [e.timestamp, e.username, e.service, e.action, e.target, e.details, e.outcome, e.ip].map(esc).join(','),
    );
    downloadText(
      `datamine_audit_page${(this.page()?.page ?? 0) + 1}.csv`,
      [head.join(','), ...lines].join('\n') + '\n',
      'text/csv',
    );
  }

  protected label(a: string): string {
    return a.toLowerCase().replace(/_/g, ' ');
  }

  protected tone(a: string): string {
    if (a.endsWith('DELETE') || a === 'SESSION_REUSE') return 'danger';
    if (a.endsWith('CREATE')) return 'success';
    if (a.startsWith('LOGIN') || a.startsWith('PASSWORD') || a === 'LOGOUT' || a.includes('SESSION')) return 'info';
    if (a.startsWith('MIGRATION') || a === 'SCHEMA_APPLY') return 'accent';
    return '';
  }

  protected icon(a: string): string {
    if (a.startsWith('LOGIN')) return 'login';
    if (a === 'LOGOUT') return 'logout';
    if (a === 'SESSION_REUSE') return 'gpp_bad';
    if (a.includes('SESSION')) return 'devices';
    if (a.startsWith('PASSWORD') || a.endsWith('PASSWORD_RESET')) return 'key';
    if (a.startsWith('USER')) return 'person';
    if (a.startsWith('ROLE')) return 'shield_person';
    if (a.startsWith('CONNECTION')) return 'cable';
    if (a.startsWith('MAPPING')) return 'rule';
    if (a.startsWith('SCHEMA')) return 'account_tree';
    if (a.startsWith('MIGRATION')) return 'rocket_launch';
    return 'bolt';
  }
}
