import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { AuthService } from '../core/auth.service';
import { ConfirmService, PaletteService, ShortcutsService } from '../core/ui.services';
import { Icon } from '../shared/ui';

interface Target {
  key: string;
  label: string;
  path: string;
  query?: Record<string, string>;
  /** The permissions the page needs (all of them); null: everyone. */
  perms: string[] | null;
}

/** "g" then a letter opens a page. */
export const GO_TO: Target[] = [
  { key: 'd', label: 'Dashboard', path: '/', perms: ['DASHBOARD_VIEW'] },
  { key: 'c', label: 'Connections', path: '/connections', perms: ['CONNECTION_READ'] },
  { key: 'e', label: 'Explorer', path: '/explorer', perms: ['CONNECTION_USE'] },
  { key: 'q', label: 'SQL workspace', path: '/sql', perms: ['QUERY_RUN', 'CONNECTION_USE'] },
  { key: 's', label: 'Schema sync', path: '/schema-sync', perms: ['SCHEMA_READ'] },
  { key: 't', label: 'Type mappings', path: '/type-mappings', perms: ['SCHEMA_READ'] },
  { key: 'm', label: 'Migrations', path: '/migrations', perms: ['MIGRATION_READ'] },
  { key: 'h', label: 'Schedules', path: '/schedules', perms: ['MIGRATION_READ'] },
  { key: 'u', label: 'Users', path: '/admin/users', perms: ['USER_MANAGE'] },
  { key: 'r', label: 'Roles', path: '/admin/roles', perms: ['ROLE_MANAGE'] },
  { key: 'i', label: 'Integrations', path: '/admin/integrations', perms: ['INTEGRATION_MANAGE'] },
  { key: 'a', label: 'Audit trail', path: '/admin/audit', perms: ['AUDIT_READ'] },
  { key: 'y', label: 'System health', path: '/admin/system', perms: ['SYSTEM_MONITOR'] },
  { key: 'p', label: 'Profile', path: '/profile', perms: null },
];

/** "n" then a letter starts something new. */
export const CREATE: Target[] = [
  { key: 'm', label: 'New migration', path: '/migrations/new', perms: ['MIGRATION_RUN', 'CONNECTION_USE'] },
  { key: 'c', label: 'New connection', path: '/connections', query: { new: '1' }, perms: ['CONNECTION_WRITE'] },
];

const MAC = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform);
const MOD = MAC ? '⌘' : 'Ctrl';

const GENERAL: { keys: string[]; label: string }[] = [
  { keys: [MOD, 'K'], label: 'Search everything, or run a command' },
  { keys: ['/'], label: 'Search on this page' },
  { keys: ['?'], label: 'This list' },
  { keys: ['Esc'], label: 'Close a dialog or a panel, clear a selection' },
];

const SQL: { keys: string[]; label: string }[] = [
  { keys: [MOD, 'Enter'], label: 'Run the statement under the cursor, or the selection' },
  { keys: ['Esc'], label: 'Stop the running query' },
  { keys: [MOD, 'S'], label: 'Save the query' },
  { keys: [MOD, 'Space'], label: 'Complete a table, column or keyword' },
  { keys: [MOD, '/'], label: 'Comment or uncomment lines' },
  { keys: ['Shift', 'Alt', 'F'], label: 'Format the query' },
];

/**
 * Keyboard shortcuts for the whole app, and their list. Keys typed into a field, or while a dialog or the command
 * palette is open, are left alone; so are keys with Ctrl, Alt or ⌘ (those belong to the browser and the pages).
 */
@Component({
  selector: 'dm-shortcuts',
  imports: [Icon],
  template: `
    @if (pending(); as p) {
      <div class="seq-hint" role="status" animate.enter="a-pop-in">
        <span class="kbd">{{ p }}</span>
        {{ p === 'g' ? 'Go to…' : 'New…' }}
        @for (t of p === 'g' ? goTo() : create(); track t.key) {
          <span class="opt"
            ><span class="kbd">{{ t.key }}</span> {{ t.label }}</span
          >
        }
      </div>
    }
    @if (svc.open()) {
      <div class="overlay" animate.enter="a-fade-in" animate.leave="a-fade-out" (click)="svc.open.set(false)"></div>
      <div class="dialog-host" (click)="svc.open.set(false)">
        <div
          class="dialog keys"
          role="dialog"
          aria-modal="true"
          aria-labelledby="keys-title"
          animate.enter="a-pop-in"
          animate.leave="a-pop-out"
          (click)="$event.stopPropagation()"
        >
          <div class="row between">
            <h2 id="keys-title"><dm-icon name="keyboard" /> Keyboard shortcuts</h2>
            <button class="icon-btn" (click)="svc.open.set(false)" aria-label="Close"><dm-icon name="close" /></button>
          </div>
          <div class="cols">
            <section>
              <h3>Everywhere</h3>
              @for (s of general; track s.label) {
                <div class="line">
                  <span class="combo">
                    @for (k of s.keys; track $index) {
                      <span class="kbd">{{ k }}</span>
                    }
                  </span>
                  {{ s.label }}
                </div>
              }
              @if (create().length) {
                <h3>New</h3>
                @for (t of create(); track t.key) {
                  <div class="line">
                    <span class="combo"
                      ><span class="kbd">n</span><span class="then">then</span
                      ><span class="kbd">{{ t.key }}</span></span
                    >
                    {{ t.label }}
                  </div>
                }
              }
            </section>
            <section>
              <h3>Go to</h3>
              @for (t of goTo(); track t.key) {
                <div class="line">
                  <span class="combo"
                    ><span class="kbd">g</span><span class="then">then</span><span class="kbd">{{ t.key }}</span></span
                  >
                  {{ t.label }}
                </div>
              }
            </section>
            @if (auth.can('QUERY_RUN')) {
              <section>
                <h3>SQL workspace</h3>
                @for (s of sql; track s.label) {
                  <div class="line">
                    <span class="combo">
                      @for (k of s.keys; track $index) {
                        <span class="kbd">{{ k }}</span>
                      }
                    </span>
                    {{ s.label }}
                  </div>
                }
              </section>
            }
          </div>
        </div>
      </div>
    }
  `,
  styles: `
    .seq-hint {
      position: fixed;
      left: 50%;
      bottom: 22px;
      z-index: 970;
      transform: translateX(-50%);
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      justify-content: center;
      gap: 6px 12px;
      max-width: min(760px, calc(100vw - 32px));
      padding: 10px 16px;
      border-radius: 16px;
      background: var(--surface-solid);
      border: 1px solid var(--border-strong);
      box-shadow: var(--shadow-lg);
      font-size: 0.82rem;
      color: var(--text-2);
    }
    .seq-hint .opt {
      white-space: nowrap;
      color: var(--text-3);
    }
    .keys {
      --dialog-w: 860px;
    }
    .keys h2 {
      display: flex;
      align-items: center;
      gap: 10px;
      margin: 0;
      font-size: 1.2rem;
    }
    .cols {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
      gap: 8px 28px;
      margin-top: 14px;
    }
    h3 {
      margin: 14px 0 8px;
      font-size: 0.7rem;
      font-weight: 700;
      letter-spacing: 0.12em;
      text-transform: uppercase;
      color: var(--text-3);
    }
    .line {
      display: flex;
      align-items: center;
      gap: 12px;
      padding: 5px 0;
      font-size: 0.86rem;
      color: var(--text-2);
    }
    .combo {
      display: inline-flex;
      align-items: center;
      gap: 4px;
      min-width: 92px;
      flex-shrink: 0;
    }
    .then {
      font-size: 0.7rem;
      color: var(--text-3);
    }
  `,
  host: { '(document:keydown)': 'onKey($event)' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Shortcuts {
  protected readonly svc = inject(ShortcutsService);
  protected readonly auth = inject(AuthService);
  private readonly palette = inject(PaletteService);
  private readonly confirm = inject(ConfirmService);
  private readonly router = inject(Router);

  protected readonly general = GENERAL;
  protected readonly sql = SQL;
  protected readonly goTo = computed(() => GO_TO.filter((t) => this.allowed(t)));
  protected readonly create = computed(() => CREATE.filter((t) => this.allowed(t)));
  /** "g" or "n" was pressed: the next letter chooses. */
  protected readonly pending = signal<'g' | 'n' | null>(null);
  private timer: ReturnType<typeof setTimeout> | null = null;

  onKey(e: KeyboardEvent): void {
    if (e.defaultPrevented || e.ctrlKey || e.metaKey || e.altKey) return;
    if (!this.auth.isAuthenticated() || this.palette.open() || this.confirm.pending()) return;
    if (typing(e.target)) return;

    const p = this.pending();
    if (p) {
      this.setPending(null);
      const hit = (p === 'g' ? this.goTo() : this.create()).find((t) => t.key === e.key.toLowerCase());
      if (hit) {
        e.preventDefault();
        this.router.navigate([hit.path], { queryParams: hit.query });
      }
      return;
    }
    if (e.key === '?') {
      e.preventDefault();
      this.svc.open.update((v) => !v);
      return;
    }
    if (this.svc.open()) {
      if (e.key === 'Escape') this.svc.open.set(false);
      return;
    }
    if (e.key === 'g' || e.key === 'n') {
      if ((e.key === 'g' ? this.goTo() : this.create()).length) this.setPending(e.key);
      return;
    }
    if (e.key === '/') {
      e.preventDefault();
      const field = searchField();
      if (field) {
        field.focus();
        field.select();
      } else {
        this.palette.open.set(true);
      }
    }
  }

  private setPending(p: 'g' | 'n' | null): void {
    if (this.timer) clearTimeout(this.timer);
    this.timer = p ? setTimeout(() => this.pending.set(null), 2000) : null;
    this.pending.set(p);
  }

  private allowed(t: Target): boolean {
    return !t.perms || t.perms.every((p) => this.auth.can(p));
  }
}

/** Keys typed into a field are text, not shortcuts (a focused checkbox or button is not a field). */
function typing(t: EventTarget | null): boolean {
  if (!(t instanceof HTMLElement)) return false;
  if (t.isContentEditable || t instanceof HTMLTextAreaElement || t instanceof HTMLSelectElement) return true;
  return (
    t instanceof HTMLInputElement &&
    !['checkbox', 'radio', 'button', 'submit', 'reset', 'range', 'color', 'file'].includes(t.type)
  );
}

/** The page's own search or filter box, if it has one that can be seen. */
function searchField(): HTMLInputElement | null {
  const root = document.querySelector('main') ?? document.body;
  const fields = root.querySelectorAll<HTMLInputElement>('input[type="search"], .search-box input');
  return [...fields].find((f) => f.offsetParent !== null && !f.disabled) ?? null;
}
