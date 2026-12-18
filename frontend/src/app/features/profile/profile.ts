import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { AuthService } from '../../core/auth.service';
import { fieldErrors, problemMessage } from '../../core/format';
import { ThemeMode } from '../../core/models';
import { ACCENTS, ThemeService } from '../../core/theme.service';
import { ToastService } from '../../core/ui.services';
import { AgoPipe } from '../../shared/directives';
import { Avatar, Icon } from '../../shared/ui';
import { passwordProblem, Strength } from '../admin/password';
import { PageArt } from '../../shared/page-art';

const PERMISSION_TEXT: Record<string, string> = {
  DASHBOARD_VIEW: 'See the dashboard',
  CONNECTION_READ: 'View connections',
  CONNECTION_WRITE: 'Create, edit, delete and test connections',
  CONNECTION_USE: 'Browse data and use connections in sync and migrations',
  QUERY_RUN: 'Run read-only SQL in the SQL workspace',
  SCHEMA_READ: 'Compare schemas and view type mappings and history',
  SCHEMA_SYNC: 'Apply DDL and manage mapping rules',
  MIGRATION_READ: 'View migrations, progress and logs',
  MIGRATION_RUN: 'Create, start, stop, resume and delete migrations',
  USER_MANAGE: 'Manage users',
  ROLE_MANAGE: 'Manage roles and permissions',
  AUDIT_READ: 'Read the audit trail',
  SYSTEM_MONITOR: 'See microservice health',
  INTEGRATION_MANAGE: 'Manage webhooks to Slack, Teams and other tools',
};

/** Your account: name and email, appearance, password, and what your roles allow. */
@Component({
  selector: 'dm-profile',
  imports: [PageArt, FormsModule, Icon, Avatar, Strength, AgoPipe],
  templateUrl: './profile.html',
  styleUrl: './profile.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ProfilePage {
  protected readonly auth = inject(AuthService);
  protected readonly theme = inject(ThemeService);
  private readonly toast = inject(ToastService);

  protected readonly accents = ACCENTS;
  protected readonly modes: { key: ThemeMode; label: string; icon: string }[] = [
    { key: 'dark', label: 'Dark', icon: 'dark_mode' },
    { key: 'light', label: 'Light', icon: 'light_mode' },
    { key: 'system', label: 'System', icon: 'contrast' },
  ];

  protected fullName = this.auth.user()?.fullName ?? '';
  protected email = this.auth.user()?.email ?? '';
  protected readonly savingProfile = signal(false);
  protected readonly profileErrors = signal<Record<string, string>>({});

  protected current = '';
  protected next = '';
  protected confirmNext = '';
  protected readonly savingPassword = signal(false);
  protected readonly passwordErrors = signal<Record<string, string>>({});
  protected readonly show = signal(false);

  protected readonly permissions = computed(() =>
    (this.auth.user()?.permissions ?? []).map((p) => ({ code: p, text: PERMISSION_TEXT[p] ?? p })),
  );

  setMode(mode: ThemeMode, ev: MouseEvent): void {
    const r = (ev.currentTarget as HTMLElement).getBoundingClientRect();
    this.theme.setMode(mode, { x: r.left + r.width / 2, y: r.top + r.height / 2 });
  }

  saveProfile(): void {
    const e: Record<string, string> = {};
    if (!this.fullName.trim()) e['fullName'] = 'Enter your name';
    if (this.email.trim() && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(this.email.trim())) e['email'] = 'Not an email address';
    this.profileErrors.set(e);
    if (Object.keys(e).length) return;
    this.savingProfile.set(true);
    this.auth
      .updateProfile({
        fullName: this.fullName.trim(),
        email: this.email.trim() || null,
        theme: this.theme.mode(),
        accent: this.theme.accent(),
      })
      .subscribe({
        next: () => {
          this.savingProfile.set(false);
          this.toast.success('Profile saved');
        },
        error: (err) => {
          this.savingProfile.set(false);
          const fe = fieldErrors(err);
          this.profileErrors.set(Object.keys(fe).length ? fe : { form: problemMessage(err) });
        },
      });
  }

  changePassword(): void {
    const e: Record<string, string> = {};
    if (!this.current) e['currentPassword'] = 'Enter your current password';
    const p = passwordProblem(this.next);
    if (p) e['newPassword'] = p;
    else if (this.next === this.current) e['newPassword'] = 'Pick a password you have not used here';
    if (this.next !== this.confirmNext) e['confirm'] = 'The two new passwords differ';
    this.passwordErrors.set(e);
    if (Object.keys(e).length) return;
    this.savingPassword.set(true);
    this.auth.changePassword(this.current, this.next).subscribe({
      next: () => {
        this.savingPassword.set(false);
        this.current = this.next = this.confirmNext = '';
        this.toast.success('Password changed', 'Use the new one next time you sign in.');
      },
      error: (err) => {
        this.savingPassword.set(false);
        const fe = fieldErrors(err);
        this.passwordErrors.set(Object.keys(fe).length ? fe : { form: problemMessage(err) });
      },
    });
  }
}
