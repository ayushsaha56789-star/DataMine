import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { SchemaApi } from '../../core/api.services';
import { AuthService } from '../../core/auth.service';
import { DB_META } from '../../core/db-meta';
import { fieldErrors, problemMessage } from '../../core/format';
import { DATABASE_TYPES, DatabaseType, MappingRuleDto, MappingRuleRequest, TypeMappingRow } from '../../core/models';
import { ConfirmService, ToastService } from '../../core/ui.services';
import { AgoPipe, CanDirective } from '../../shared/directives';
import { Drawer } from '../../shared/overlays';
import { DbBadge, EmptyState, Icon } from '../../shared/ui';
import { PageArt } from '../../shared/page-art';

interface RuleDraft {
  sourceDb: DatabaseType | '';
  sourceTypeName: string;
  targetDb: DatabaseType | '';
  targetDefinition: string;
  description: string;
}

/** The type matrix between two engines, and the custom rules that override it. */
@Component({
  selector: 'dm-type-mappings',
  imports: [PageArt, FormsModule, Icon, DbBadge, EmptyState, Drawer, CanDirective, AgoPipe],
  templateUrl: './type-mappings.html',
  styleUrl: './type-mappings.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TypeMappingsPage {
  protected readonly auth = inject(AuthService);
  private readonly api = inject(SchemaApi);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);

  protected readonly types = DATABASE_TYPES;
  protected readonly dbMeta = DB_META;
  protected readonly placeholders = ['{length}', '{precision}', '{scale}'];

  protected readonly source = signal<DatabaseType>('ORACLE');
  protected readonly target = signal<DatabaseType>('POSTGRESQL');
  protected readonly rows = signal<TypeMappingRow[] | null>(null);
  protected readonly search = signal('');
  protected readonly onlyLossy = signal(false);
  protected readonly rules = signal<MappingRuleDto[] | null>(null);
  protected readonly error = signal<string | null>(null);

  protected readonly formOpen = signal(false);
  protected readonly saving = signal(false);
  protected readonly errors = signal<Record<string, string>>({});
  protected draft: RuleDraft = this.emptyDraft();

  protected readonly filtered = computed(() => {
    const q = this.search().trim().toLowerCase();
    return (this.rows() ?? []).filter(
      (r) =>
        (!this.onlyLossy() || r.lossy) &&
        (!q || `${r.sourceType} ${r.canonical} ${r.targetType} ${r.note ?? ''}`.toLowerCase().includes(q)),
    );
  });
  protected readonly stats = computed(() => {
    const all = this.rows() ?? [];
    return {
      total: all.length,
      lossy: all.filter((r) => r.lossy).length,
      rules: all.filter((r) => r.ruleApplied).length,
    };
  });

  constructor() {
    this.loadMatrix();
    this.loadRules();
  }

  setSource(t: DatabaseType): void {
    this.source.set(t);
    this.loadMatrix();
  }

  setTarget(t: DatabaseType): void {
    this.target.set(t);
    this.loadMatrix();
  }

  swap(): void {
    const s = this.source();
    this.source.set(this.target());
    this.target.set(s);
    this.loadMatrix();
  }

  loadMatrix(): void {
    this.rows.set(null);
    this.error.set(null);
    const s = this.source();
    const t = this.target();
    this.api.typeMappings(s, t).subscribe({
      next: (rows) => this.source() === s && this.target() === t && this.rows.set(rows),
      error: (e) => {
        this.rows.set([]);
        this.error.set(problemMessage(e, 'Could not load the type matrix'));
      },
    });
  }

  loadRules(): void {
    this.api.rules().subscribe({ next: (r) => this.rules.set(r), error: () => this.rules.set([]) });
  }

  openForm(prefill?: TypeMappingRow): void {
    this.draft = this.emptyDraft();
    if (prefill) {
      this.draft.sourceDb = this.source();
      this.draft.targetDb = this.target();
      this.draft.sourceTypeName = prefill.sourceType.replace(/\(.*$/, '').trim().toUpperCase();
      this.draft.targetDefinition = prefill.targetType;
    }
    this.errors.set({});
    this.formOpen.set(true);
  }

  addPlaceholder(p: string): void {
    this.draft.targetDefinition = (this.draft.targetDefinition || '') + p;
  }

  save(): void {
    const e = this.validate();
    this.errors.set(e);
    if (Object.keys(e).length) return;
    const req: MappingRuleRequest = {
      sourceDb: this.draft.sourceDb || null,
      sourceTypeName: this.draft.sourceTypeName.trim().toUpperCase(),
      targetDb: this.draft.targetDb || null,
      targetDefinition: this.draft.targetDefinition.trim(),
      description: this.draft.description.trim() || null,
    };
    this.saving.set(true);
    this.api.createRule(req).subscribe({
      next: (rule) => {
        this.saving.set(false);
        this.formOpen.set(false);
        this.rules.update((list) => [...(list ?? []), rule]);
        this.toast.success('Rule added', `${rule.sourceTypeName} → ${rule.targetDefinition}`);
        this.loadMatrix();
      },
      error: (err) => {
        this.saving.set(false);
        const fe = fieldErrors(err);
        this.errors.set(Object.keys(fe).length ? fe : { form: problemMessage(err) });
      },
    });
  }

  async remove(r: MappingRuleDto): Promise<void> {
    const ok = await this.confirm.ask({
      title: 'Delete this rule?',
      message: `${r.sourceTypeName} → ${r.targetDefinition}. Plans and migrations go back to the built-in mapping.`,
      confirmText: 'Delete rule',
      danger: true,
      icon: 'delete',
    });
    if (!ok) return;
    this.api.deleteRule(r.id).subscribe({
      next: () => {
        this.rules.update((list) => (list ?? []).filter((x) => x.id !== r.id));
        this.toast.success('Rule deleted');
        this.loadMatrix();
      },
      error: () => undefined,
    });
  }

  protected preview(): string {
    return this.draft.targetDefinition
      .replace(/\{length\}/g, '255')
      .replace(/\{precision\}/g, '12')
      .replace(/\{scale\}/g, '2');
  }

  private validate(): Record<string, string> {
    const e: Record<string, string> = {};
    const name = this.draft.sourceTypeName.trim();
    const def = this.draft.targetDefinition.trim();
    if (!name) e['sourceTypeName'] = 'Enter the source type name, e.g. NUMBER';
    else if (!/^[A-Za-z][A-Za-z0-9_ ]*$/.test(name))
      e['sourceTypeName'] = 'Only the type name, without size: e.g. VARCHAR2';
    if (!def) e['targetDefinition'] = 'Enter the target type, e.g. NUMERIC({precision},{scale})';
    else {
      const withoutPh = def.replace(/\{(length|precision|scale)\}/g, '');
      if (!/^[A-Za-z0-9 _,()]+$/.test(withoutPh)) {
        e['targetDefinition'] = 'Letters, digits, spaces, _ , ( ) and the three placeholders only';
      } else {
        let depth = 0;
        for (const ch of def) {
          if (ch === '(') depth++;
          if (ch === ')' && --depth < 0) break;
        }
        if (depth !== 0) e['targetDefinition'] = 'Parentheses do not match';
      }
    }
    return e;
  }

  private emptyDraft(): RuleDraft {
    return { sourceDb: '', sourceTypeName: '', targetDb: '', targetDefinition: '', description: '' };
  }
}
