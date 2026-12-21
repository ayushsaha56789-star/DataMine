import { ChangeDetectionStrategy, Component, computed, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ConfirmService, ToastService } from '../core/ui.services';
import { AutofocusDirective } from './directives';
import { Icon } from './ui';
import { TraceRef } from './trace-ref';

/**
 * Slide-over drawer. Render it inside an @if in the parent:
 *   @if (open()) { <dm-drawer title="…" (closed)="open.set(false)">…<div drawer-foot>…</div></dm-drawer> }
 */
@Component({
  selector: 'dm-drawer',
  imports: [Icon],
  template: `
    <div class="overlay" (click)="closed.emit()"></div>
    <aside class="drawer" role="dialog" aria-modal="true" [attr.aria-label]="title()" [style.--drawer-w]="width()">
      <header class="drawer-head">
        <div class="row-start gap-12 grow">
          @if (icon()) {
            <span class="head-icon"><dm-icon [name]="icon()!" /></span>
          }
          <div class="grow">
            <h2>{{ title() }}</h2>
            @if (subtitle()) {
              <p>{{ subtitle() }}</p>
            }
          </div>
        </div>
        <button class="icon-btn" (click)="closed.emit()" aria-label="Close panel"><dm-icon name="close" /></button>
      </header>
      <div class="drawer-body"><ng-content /></div>
      <footer class="drawer-foot"><ng-content select="[drawer-foot]" /></footer>
    </aside>
  `,
  styles: `
    :host {
      position: fixed;
      inset: 0;
      z-index: 900;
      display: block;
      animation: fade-in 0.2s var(--ease-out) both;
    }
    :host(.dm-leave) {
      animation: fade-out 0.28s var(--ease-out) both;
    }
    :host(.dm-leave) .drawer {
      animation: slide-out-right 0.28s var(--ease-in-out) both;
    }
    .drawer {
      animation: slide-in-right 0.45s var(--ease-out) both;
    }
    .head-icon {
      display: grid;
      place-items: center;
      width: 42px;
      height: 42px;
      border-radius: 14px;
      background: var(--grad);
      color: var(--on-accent);
      box-shadow: var(--glow);
      flex-shrink: 0;
    }
    footer:empty {
      display: none;
    }
  `,
  host: {
    'animate.leave': 'dm-leave',
    '(document:keydown.escape)': 'closed.emit()',
  },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Drawer {
  readonly title = input.required<string>();
  readonly subtitle = input<string | null>(null);
  readonly icon = input<string | null>(null);
  readonly width = input('560px');
  readonly closed = output<void>();
}

/** Bottom-right toast stack. */
@Component({
  selector: 'dm-toasts',
  imports: [Icon, RouterLink, TraceRef],
  template: `
    <div class="stack" aria-live="polite">
      @for (t of toast.toasts(); track t.id) {
        <div
          class="toast"
          [class]="'toast ' + t.kind"
          animate.enter="a-toast-in"
          animate.leave="a-toast-out"
          role="status"
        >
          <span class="ti"><dm-icon [name]="icons[t.kind]" [fill]="true" /></span>
          <div class="grow">
            <strong>{{ t.title }}</strong>
            @if (t.message) {
              <p>{{ t.message }}</p>
            }
            @if (t.action; as a) {
              <a class="toast-link" [routerLink]="a.link" (click)="toast.dismiss(t.id)">
                {{ a.label }} <dm-icon name="arrow_forward" [size]="15" />
              </a>
            }
            @if (t.reference) {
              <dm-trace-ref class="toast-ref" [id]="t.reference" />
            }
          </div>
          <button class="icon-btn" (click)="toast.dismiss(t.id)" aria-label="Dismiss"><dm-icon name="close" /></button>
          @if (t.timeout > 0) {
            <span class="timer" [style.animation-duration.ms]="t.timeout"></span>
          }
        </div>
      }
    </div>
  `,
  styles: `
    .stack {
      position: fixed;
      right: 20px;
      bottom: 20px;
      z-index: 1000;
      display: flex;
      flex-direction: column;
      gap: 10px;
      width: min(380px, calc(100vw - 40px));
    }
    .toast {
      position: relative;
      display: flex;
      align-items: flex-start;
      gap: 12px;
      padding: 14px 10px 14px 14px;
      border-radius: 18px;
      background: var(--surface-solid);
      border: 1px solid var(--border-strong);
      box-shadow: var(--shadow-lg);
      overflow: hidden;
    }
    .toast strong {
      display: block;
      font-size: 0.9rem;
    }
    .toast p {
      color: var(--text-2);
      font-size: 0.82rem;
      margin-top: 2px;
      word-break: break-word;
    }
    .toast-link {
      display: inline-flex;
      align-items: center;
      gap: 4px;
      margin-top: 6px;
      color: var(--accent-ink);
      font-size: 0.82rem;
      font-weight: 600;
      text-decoration: none;
    }
    .toast-link:hover {
      text-decoration: underline;
    }
    .toast-ref {
      display: block;
      margin-top: 8px;
    }
    .ti {
      display: grid;
      place-items: center;
      width: 34px;
      height: 34px;
      border-radius: 12px;
      flex-shrink: 0;
    }
    .success .ti {
      background: var(--success-bg);
      color: var(--success);
    }
    .error .ti {
      background: var(--danger-bg);
      color: var(--danger);
    }
    .warning .ti {
      background: var(--warning-bg);
      color: var(--warning);
    }
    .info .ti {
      background: rgba(var(--a-rgb), 0.16);
      color: var(--accent-ink);
    }
    .timer {
      position: absolute;
      left: 0;
      bottom: 0;
      height: 3px;
      width: 100%;
      background: var(--grad);
      transform-origin: left;
      animation: drain 4.2s linear forwards;
      opacity: 0.7;
    }
    .error .timer {
      background: var(--danger);
    }
    .warning .timer {
      background: var(--warning);
    }
    @keyframes drain {
      to {
        transform: scaleX(0);
      }
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ToastHost {
  protected readonly toast = inject(ToastService);
  protected readonly icons = { success: 'check_circle', error: 'error', warning: 'warning', info: 'info' } as const;
}

/** Global confirm dialog (driven by ConfirmService). */
@Component({
  selector: 'dm-confirm-host',
  imports: [Icon, FormsModule, AutofocusDirective],
  template: `
    @if (svc.pending(); as p) {
      <div class="overlay" animate.enter="a-fade-in" animate.leave="a-fade-out" (click)="svc.close(false)"></div>
      <div class="dialog-host" (click)="svc.close(false)">
        <div
          class="dialog"
          animate.enter="a-pop-in"
          animate.leave="a-pop-out"
          role="alertdialog"
          aria-modal="true"
          (click)="$event.stopPropagation()"
        >
          <div class="dialog-icon" [class.danger]="p.danger">
            <dm-icon [name]="p.icon || (p.danger ? 'warning' : 'help')" [fill]="true" />
          </div>
          <h2>{{ p.title }}</h2>
          <p class="dialog-text">{{ p.message }}</p>
          @if (p.requireText) {
            <div class="field mt-16">
              <label
                >Type <code class="text-accent">{{ p.requireText }}</code> to confirm</label
              >
              <input
                class="input mono"
                [ngModel]="typed()"
                (ngModelChange)="typed.set($event)"
                dmAutofocus
                (keydown.enter)="canConfirm() && done(true)"
              />
            </div>
          }
          <div class="dialog-actions">
            <button class="btn btn-ghost" (click)="done(false)">{{ p.cancelText || 'Cancel' }}</button>
            <button
              class="btn"
              [class.btn-danger]="p.danger"
              [class.btn-primary]="!p.danger"
              [disabled]="!canConfirm()"
              (click)="done(true)"
            >
              {{ p.confirmText || 'Confirm' }}
            </button>
          </div>
        </div>
      </div>
    }
  `,
  host: { '(document:keydown.escape)': 'svc.pending() && done(false)' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ConfirmHost {
  protected readonly svc = inject(ConfirmService);
  protected readonly typed = signal('');
  protected readonly canConfirm = computed(() => {
    const p = this.svc.pending();
    return !p?.requireText || this.typed().trim() === p.requireText;
  });
  done(ok: boolean): void {
    this.typed.set('');
    this.svc.close(ok);
  }
}
