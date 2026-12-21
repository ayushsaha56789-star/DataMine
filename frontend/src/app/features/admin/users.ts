import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { AdminApi } from '../../core/api.services';
import { AuthService } from '../../core/auth.service';
import { copyText, fieldErrors, problemMessage } from '../../core/format';
import { Page, RoleDto, UserDto } from '../../core/models';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { AgoPipe } from '../../shared/directives';
import { Drawer } from '../../shared/overlays';
import { Avatar, EmptyState, Icon, Pager } from '../../shared/ui';
import { generatePassword, passwordProblem, Strength } from './password';
import { PageArt } from '../../shared/page-art';

interface UserDraft {
  username: string;
  fullName: string;
  email: string;
  password: string;
  roleIds: number[];
  enabled: boolean;
}

@Component({
  selector: 'dm-users',
  imports: [PageArt, FormsModule, Icon, Avatar, EmptyState, Pager, Drawer, Strength, AgoPipe],
  templateUrl: './users.html',
  styleUrl: './admin.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class UsersPage {
  protected readonly auth = inject(AuthService);
  private readonly api = inject(AdminApi);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);

  protected readonly page = signal<Page<UserDto> | null>(null);
  protected readonly roles = signal<RoleDto[]>([]);
  protected readonly search = signal('');
  protected readonly error = signal<string | null>(null);

  protected readonly formOpen = signal(false);
  protected readonly editing = signal<UserDto | null>(null);
  protected readonly saving = signal(false);
  protected readonly errors = signal<Record<string, string>>({});
  protected readonly showPassword = signal(false);
  protected draft: UserDraft = this.emptyDraft();

  protected readonly resetFor = signal<UserDto | null>(null);
  protected resetPassword = '';
  protected readonly resetError = signal<string | null>(null);

  protected readonly me = computed(() => this.auth.user()?.username ?? '');
  private searchTimer: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    this.load(0);
    this.api.roles().subscribe({ next: (r) => this.roles.set(r), error: () => undefined });
  }

  load(page: number): void {
    this.api.users({ search: this.search() || undefined, page, size: 15 }).subscribe({
      next: (p) => {
        this.error.set(null);
        this.page.set(p);
      },
      error: (e) => this.error.set(problemMessage(e, 'Could not load users')),
    });
  }

  onSearch(v: string): void {
    this.search.set(v);
    if (this.searchTimer) clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => this.load(0), 300);
  }

  openNew(): void {
    this.editing.set(null);
    this.draft = this.emptyDraft();
    const viewer = this.roles().find((r) => r.name === 'VIEWER');
    if (viewer) this.draft.roleIds = [viewer.id];
    this.errors.set({});
    this.formOpen.set(true);
  }

  openEdit(u: UserDto): void {
    this.editing.set(u);
    this.draft = {
      username: u.username,
      fullName: u.fullName,
      email: u.email ?? '',
      password: '',
      roleIds: u.roles.map((r) => r.id),
      enabled: u.enabled,
    };
    this.errors.set({});
    this.formOpen.set(true);
  }

  toggleRole(id: number): void {
    const has = this.draft.roleIds.includes(id);
    this.draft.roleIds = has ? this.draft.roleIds.filter((x) => x !== id) : [...this.draft.roleIds, id];
  }

  generate(): void {
    this.draft.password = generatePassword();
    this.showPassword.set(true);
  }

  save(): void {
    const e: Record<string, string> = {};
    const d = this.draft;
    const editing = this.editing();
    if (!editing) {
      if (!/^[a-zA-Z0-9._-]{3,50}$/.test(d.username.trim()))
        e['username'] = '3 to 50 characters: letters, digits, . _ -';
      const p = passwordProblem(d.password);
      if (p) e['password'] = p;
    }
    if (!d.fullName.trim()) e['fullName'] = 'Enter the full name';
    if (d.email.trim() && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(d.email.trim())) e['email'] = 'Not an email address';
    this.errors.set(e);
    if (Object.keys(e).length) return;

    this.saving.set(true);
    const email = d.email.trim() || null;
    const call = editing
      ? this.api.updateUser(editing.id, { fullName: d.fullName.trim(), email, roleIds: d.roleIds, enabled: d.enabled })
      : this.api.createUser({
          username: d.username.trim().toLowerCase(),
          fullName: d.fullName.trim(),
          email,
          password: d.password,
          roleIds: d.roleIds,
          enabled: d.enabled,
        });
    call.subscribe({
      next: (u) => {
        this.saving.set(false);
        this.formOpen.set(false);
        this.toast.success(editing ? 'User updated' : 'User created', u.username);
        this.load(editing ? (this.page()?.page ?? 0) : 0);
        if (editing && u.username === this.me()) this.auth.refreshProfile();
      },
      error: (err) => {
        this.saving.set(false);
        const fe = fieldErrors(err);
        if (Object.keys(fe).length) this.errors.set(fe);
        else if (err instanceof HttpErrorResponse && err.status === 409) this.errors.set({ form: problemMessage(err) });
        else this.errors.set({ form: problemMessage(err) });
      },
    });
  }

  openReset(u: UserDto): void {
    this.resetFor.set(u);
    this.resetPassword = generatePassword();
    this.resetError.set(null);
  }

  regenerate(): void {
    this.resetPassword = generatePassword();
    this.resetError.set(null);
  }

  doReset(): void {
    const u = this.resetFor();
    if (!u) return;
    const p = passwordProblem(this.resetPassword);
    if (p) {
      this.resetError.set(p);
      return;
    }
    this.api.resetPassword(u.id, this.resetPassword).subscribe({
      next: async () => {
        const copied = await copyText(this.resetPassword);
        this.toast.success('Password reset', copied ? 'Copied to the clipboard. Share it safely.' : u.username);
        this.resetFor.set(null);
        this.load(this.page()?.page ?? 0);
      },
      error: (e) => this.resetError.set(problemMessage(e)),
    });
  }

  /** Ends every session of the user: their open pages stop working within a minute, until they sign in again. */
  async endSessions(u: UserDto): Promise<void> {
    const ok = await this.confirm.ask({
      title: `Sign ${u.username} out everywhere?`,
      message:
        `Their ${u.activeSessions === 1 ? 'session ends' : u.activeSessions + ' sessions end'}, and pages they have ` +
        'open stop working within a minute. They can sign in again.',
      confirmText: 'Sign out everywhere',
      danger: true,
      icon: 'logout',
    });
    if (!ok) return;
    this.api.endUserSessions(u.id).subscribe({
      next: (r) => {
        this.toast.success(
          'Signed out everywhere',
          `${u.username}: ${r.ended === 1 ? '1 session' : r.ended + ' sessions'} ended`,
        );
        this.load(this.page()?.page ?? 0);
      },
      error: () => undefined,
    });
  }

  async remove(u: UserDto): Promise<void> {
    const ok = await this.confirm.ask({
      title: `Delete ${u.username}?`,
      message: 'The account is removed. Their audit entries stay.',
      confirmText: 'Delete user',
      danger: true,
      icon: 'person_remove',
      requireText: u.username,
    });
    if (!ok) return;
    this.api.deleteUser(u.id).subscribe({
      next: () => {
        this.toast.success('User deleted', u.username);
        this.load(this.page()?.page ?? 0);
      },
      error: () => undefined,
    });
  }

  protected roleColor(id: number): string {
    return this.roles().find((r) => r.id === id)?.color ?? 'var(--a1)';
  }

  private emptyDraft(): UserDraft {
    return { username: '', fullName: '', email: '', password: '', roleIds: [], enabled: true };
  }
}
