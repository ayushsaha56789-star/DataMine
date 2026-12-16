import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { CountUpDirective } from './directives';
import { Icon } from './ui';

export type Tone = 'accent' | 'success' | 'danger' | 'warning' | 'info';

const TONES: Record<Tone, string> = {
  accent: 'var(--grad)',
  success: 'linear-gradient(135deg, #10b981, #5eead4)',
  danger: 'linear-gradient(135deg, #e11d48, #fb7185)',
  warning: 'linear-gradient(135deg, #f59e0b, #fbbf24)',
  info: 'linear-gradient(135deg, #3b82f6, #22d3ee)',
};

/** KPI tile: gradient icon, label, animated number and a hint line. */
@Component({
  selector: 'dm-stat',
  imports: [Icon, CountUpDirective],
  template: `
    <span class="si" [style.background]="bg()"><dm-icon [name]="icon()" [fill]="true" /></span>
    <div class="body">
      <span class="stat-label">{{ label() }}</span>
      @if (value() === null || value() === undefined) {
        <span class="stat-value skeleton-text">—</span>
      } @else {
        <span class="stat-value" [dmCountUp]="value()" [format]="format()"></span>
      }
      @if (hint()) {
        <small>{{ hint() }}</small>
      }
      <ng-content />
    </div>
  `,
  styles: `
    :host {
      position: relative;
      isolation: isolate;
      display: flex;
      align-items: flex-start;
      gap: 14px;
      padding: 18px;
      border-radius: var(--radius-lg);
      background: var(--surface);
      border: 1px solid var(--border);
      box-shadow: var(--shadow);
      backdrop-filter: blur(18px) saturate(150%);
      -webkit-backdrop-filter: blur(18px) saturate(150%);
      transition:
        transform 0.35s var(--ease-out),
        border-color 0.35s;
      min-width: 0;
    }
    :host(:hover) {
      transform: translateY(-3px);
      border-color: rgba(var(--a-rgb), 0.35);
    }
    /* pointer spotlight, as on .card (see installSpotlight) */
    :host::before,
    :host::after {
      content: '';
      position: absolute;
      pointer-events: none;
      border-radius: inherit;
      opacity: 0;
      transition: opacity 0.45s var(--ease-out);
    }
    :host::before {
      inset: 0;
      z-index: -1;
      background: radial-gradient(
        360px circle at var(--mx, 50%) var(--my, 0%),
        rgba(var(--a-rgb), 0.12),
        transparent 60%
      );
    }
    :host::after {
      inset: -1px;
      padding: 1px;
      background: radial-gradient(
        200px circle at var(--mx, 50%) var(--my, 0%),
        rgba(var(--a-rgb), 0.85),
        rgba(var(--a2-rgb), 0.35) 45%,
        transparent 75%
      );
      -webkit-mask:
        linear-gradient(#000 0 0) content-box,
        linear-gradient(#000 0 0);
      -webkit-mask-composite: xor;
      mask:
        linear-gradient(#000 0 0) content-box,
        linear-gradient(#000 0 0);
      mask-composite: exclude;
    }
    @media (hover: hover) {
      :host(:hover)::before,
      :host(:hover)::after {
        opacity: 1;
      }
    }
    :host(:hover) .si {
      transform: rotate(-8deg) scale(1.06);
    }
    .si {
      display: grid;
      place-items: center;
      width: 46px;
      height: 46px;
      border-radius: 15px;
      color: #fff;
      flex-shrink: 0;
      box-shadow: 0 10px 26px -12px rgba(0, 0, 0, 0.6);
      transition: transform 0.4s var(--ease-spring);
    }
    .body {
      display: flex;
      flex-direction: column;
      gap: 2px;
      min-width: 0;
      flex: 1;
    }
    small {
      color: var(--text-3);
      font-size: 0.78rem;
    }
    .skeleton-text {
      color: var(--text-3);
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Stat {
  readonly label = input.required<string>();
  readonly value = input<number | null | undefined>(null);
  readonly icon = input('insights');
  readonly hint = input<string | null>(null);
  readonly tone = input<Tone>('accent');
  readonly format = input<'int' | 'compact' | 'percent' | 'decimal'>('int');
  protected readonly bg = computed(() => TONES[this.tone()]);
}
