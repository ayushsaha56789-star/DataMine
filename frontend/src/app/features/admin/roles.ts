import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { forkJoin } from 'rxjs';
import { AdminApi } from '../../core/api.services';
import { AuthService } from '../../core/auth.service';
import { fieldErrors, problemMessage } from '../../core/format';
import { PermissionDto, RoleDto } from '../../core/models';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { Drawer } from '../../shared/overlays';
import { Icon } from '../../shared/ui';
import { PageArt } from '../../shared/page-art';

interface RoleDraft {
  name: string;
  description: string;
  color: string;
  permissions: string[];
}

const SWATCHES = [
  '#8b5cf6',
  '#ec4899',
  '#22d3ee',
  '#a3e635',
  '#fb923c',
  '#f43f5e',
  '#34d399',
  '#fbbf24',
  '#3b82f6',
  '#94a3b8',
];

/** Role cards, an editable permission matrix and a role editor. */
@Component({
  selector: 'dm-roles',
  imports: [PageArt, FormsModule, Icon, Drawer],
  templateUrl: './roles.html',
  styleUrls: ['./admin.scss', './roles.scss'],
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class RolesPage {
  private readonly auth = inject(AuthService);
  private readonly api = inject(AdminApi);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);

  protected readonly swatches = SWATCHES;
  protected readonly roles = signal<RoleDto[] | null>(null);
  protected readonly permissions = signal<PermissionDto[]>([]);
  protected readonly error = signal<string | null>(null);
  /** Matrix edits not saved yet: role id → permission codes. */
  protected readonly pending = signal<Record<number, string[]>>({});
  protected readonly savingMatrix = signal(false);

  protected readonly formOpen = signal(false);
  protected readonly editing = signal<RoleDto | null>(null);
  protected readonly saving = signal(false);
  protected readonly errors = signal<Record<string, string>>({});
  protected draft: RoleDraft = this.emptyDraft();

  protected readonly groups = computed(() => {
    const map = new Map<string, PermissionDto[]>();
    for (const p of this.permissions()) map.set(p.group, [...(map.get(p.group) ?? []), p]);
    return [...map.entries()].map(([name, items]) => ({ name, items }));
  });
  protected readonly dirtyCount = computed(() => Object.keys(this.pending()).length);

  constructor() {
    this.load();
  }

  load(): void {
    forkJoin({ roles: this.api.roles(), permissions: this.api.permissions() }).subscribe({
      next: ({ roles, permissions }) => {
        this.roles.set(roles);
        this.permissions.set(permissions);
        this.pending.set({});
        this.error.set(null);
      },
      error: (e) => this.error.set(problemMessage(e, 'Could not load roles')),
    });
  }

  // ── Matrix ──────────────────────────────────────────────────
  protected has(role: RoleDto, code: string): boolean {
    if (role.name === 'ADMIN') return true;
    const p = this.pending()[role.id];
    return (p ?? role.permissions).includes(code);
  }

  protected isDirty(role: RoleDto, code: string): boolean {
    const p = this.pending()[role.id];
    return !!p && p.includes(code) !== role.permissions.includes(code);
  }

  toggleCell(role: RoleDto, code: string): void {
    if (role.name === 'ADMIN') return;
    const current = this.pending()[role.id] ?? role.permissions;
    const next = current.includes(code) ? current.filter((c) => c !== code) : [...current, code];
    this.pending.update((m) => {
      const n = { ...m };
      const same = next.length === role.permissions.length && next.every((c) => role.permissions.includes(c));
      if (same) delete n[role.id];
      else n[role.id] = next;
      return n;
    });
  }

  discard(): void {
    this.pending.set({});
  }

  saveMatrix(): void {
    const roles = this.roles() ?? [];
    const calls = Object.entries(this.pending()).map(([id, perms]) => {
      const r = roles.find((x) => x.id === Number(id))!;
      return this.api.updateRole(r.id, {
        name: r.name,
        description: r.description ?? '',
        color: r.color ?? SWATCHES[0],
        permissions: perms,
      });
    });
    if (!calls.length) return;
    this.savingMatrix.set(true);
    forkJoin(calls).subscribe({
      next: (saved) => {
        this.savingMatrix.set(false);
        this.toast.success('Permissions saved', `${saved.length} role${saved.length === 1 ? '' : 's'} updated`);
        this.load();
        this.auth.refreshProfile();
      },
      error: () => {
        this.savingMatrix.set(false);
        this.load();
      },
    });
  }

  // ── Role editor ─────────────────────────────────────────────
  openNew(): void {
    this.editing.set(null);
    this.draft = this.emptyDraft();
    this.errors.set({});
    this.formOpen.set(true);
  }

  openEdit(r: RoleDto): void {
    this.editing.set(r);
    this.draft = {
      name: r.name,
      description: r.description ?? '',
      color: r.color ?? SWATCHES[0],
      permissions: [...r.permissions],
    };
    this.errors.set({});
    this.formOpen.set(true);
  }

  togglePerm(code: string): void {
    const has = this.draft.permissions.includes(code);
    this.draft.permissions = has ? this.draft.permissions.filter((c) => c !== code) : [...this.draft.permissions, code];
  }

  toggleGroup(items: PermissionDto[]): void {
    const all = items.every((p) => this.draft.permissions.includes(p.code));
    const codes = items.map((p) => p.code);
    this.draft.permissions = all
      ? this.draft.permissions.filter((c) => !codes.includes(c))
      : [...new Set([...this.draft.permissions, ...codes])];
  }

  protected groupAll(items: PermissionDto[]): boolean {
    return items.every((p) => this.draft.permissions.includes(p.code));
  }

  save(): void {
    const e: Record<string, string> = {};
    const name = this.draft.name.trim();
    if (!name) e['name'] = 'Give the role a name';
    else if (name.length < 2 || name.length > 40) e['name'] = 'Use 2 to 40 characters';
    if (!/^#[0-9a-fA-F]{6}$/.test(this.draft.color)) e['color'] = 'Pick a colour like #22d3ee';
    this.errors.set(e);
    if (Object.keys(e).length) return;
    const editing = this.editing();
    const req = {
      name,
      description: this.draft.description.trim(),
      color: this.draft.color,
      permissions: this.draft.permissions,
    };
    this.saving.set(true);
    (editing ? this.api.updateRole(editing.id, req) : this.api.createRole(req)).subscribe({
      next: (r) => {
        this.saving.set(false);
        this.formOpen.set(false);
        this.toast.success(editing ? 'Role updated' : 'Role created', r.name);
        this.load();
        this.auth.refreshProfile();
      },
      error: (err) => {
        this.saving.set(false);
        const fe = fieldErrors(err);
        this.errors.set(Object.keys(fe).length ? fe : { form: problemMessage(err) });
      },
    });
  }

  async remove(r: RoleDto): Promise<void> {
    const ok = await this.confirm.ask({
      title: `Delete the role ${r.name}?`,
      message: 'Only roles without users can be deleted. System roles always stay.',
      confirmText: 'Delete role',
      danger: true,
      icon: 'delete',
    });
    if (!ok) return;
    this.api.deleteRole(r.id).subscribe({
      next: () => {
        this.toast.success('Role deleted', r.name);
        this.load();
      },
      error: () => undefined,
    });
  }

  protected normalized(): string {
    return this.draft.name.trim().toUpperCase().replace(/\s+/g, '_');
  }

  private emptyDraft(): RoleDraft {
    return { name: '', description: '', color: SWATCHES[2], permissions: ['DASHBOARD_VIEW'] };
  }
}
