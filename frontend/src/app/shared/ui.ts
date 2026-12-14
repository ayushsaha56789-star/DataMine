import { ChangeDetectionStrategy, Component, computed, inject, input, output } from '@angular/core';
import { avatarGradient, initials } from '../core/format';
import { DB_META, dbGradient, STATUS_META, TASK_STATUS_META } from '../core/db-meta';
import { DatabaseType, MigrationStatus, TableTaskStatus } from '../core/models';
import { ThemeService } from '../core/theme.service';

/** Material Symbols icon: <dm-icon name="database" /> */
@Component({
  selector: 'dm-icon',
  template: `{{ name() }}`,
  host: { 'aria-hidden': 'true', '[class.fill]': 'fill()', '[style.font-size.px]': 'size()' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Icon {
  readonly name = input.required<string>();
  readonly fill = input(false);
  readonly size = input<number | null>(null);
}

/** The DataMine gem logo. */
@Component({
  selector: 'dm-logo',
  template: `
    <svg [attr.width]="size()" [attr.height]="size()" viewBox="0 0 48 48" fill="none" aria-hidden="true">
      <defs>
        <linearGradient [attr.id]="gid + 'a'" x1="6" y1="6" x2="42" y2="44" gradientUnits="userSpaceOnUse">
          <stop offset="0" stop-color="var(--a1)" />
          <stop offset="1" stop-color="var(--a2)" />
        </linearGradient>
        <linearGradient [attr.id]="gid + 'b'" x1="24" y1="8" x2="24" y2="40" gradientUnits="userSpaceOnUse">
          <stop offset="0" stop-color="#fff" stop-opacity=".9" />
          <stop offset="1" stop-color="#fff" stop-opacity=".05" />
        </linearGradient>
      </defs>
      <path d="M14 6h20l10 12-20 26L4 18 14 6Z" [attr.fill]="'url(#' + gid + 'a)'" />
      <path
        d="M4 18h40M14 6l10 38M34 6 24 44M14 6l-2 12M34 6l2 12"
        stroke="#fff"
        stroke-opacity=".35"
        stroke-width="1.4"
        stroke-linejoin="round"
      />
      <path d="M14 6h20l-4 12H18L14 6Z" [attr.fill]="'url(#' + gid + 'b)'" opacity=".55" />
    </svg>
  `,
  host: { style: 'display:inline-flex' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Logo {
  readonly size = input(32);
  protected readonly gid = 'dmgem' + Math.random().toString(36).slice(2, 8);
}

/** Gradient badge for a database engine. */
@Component({
  selector: 'dm-db-badge',
  template: `
    <span class="b" [style.background]="grad()" [attr.title]="meta().label">{{ meta().short }}</span>
    @if (label()) {
      <span class="l">{{ meta().label }}</span>
    }
  `,
  styles: `
    :host {
      display: inline-flex;
      align-items: center;
      gap: 9px;
      min-width: 0;
    }
    .b {
      display: inline-grid;
      place-items: center;
      flex-shrink: 0;
      width: var(--s, 34px);
      height: var(--s, 34px);
      border-radius: calc(var(--s, 34px) * 0.34);
      color: #fff;
      font-family: var(--font-display);
      font-weight: 700;
      font-size: calc(var(--s, 34px) * 0.32);
      letter-spacing: -0.02em;
      box-shadow:
        0 8px 22px -10px rgba(0, 0, 0, 0.6),
        inset 0 1px 0 rgba(255, 255, 255, 0.35);
      text-shadow: 0 1px 2px rgba(0, 0, 0, 0.25);
    }
    .l {
      font-weight: 600;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }
  `,
  host: { '[style.--s]': 'px()' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DbBadge {
  readonly type = input.required<DatabaseType>();
  readonly size = input<'xs' | 'sm' | 'md' | 'lg' | 'xl'>('md');
  readonly label = input(false);
  protected readonly meta = computed(() => DB_META[this.type()] ?? DB_META.POSTGRESQL);
  protected readonly grad = computed(() => dbGradient(this.type()));
  protected readonly px = computed(() => ({ xs: '22px', sm: '28px', md: '34px', lg: '46px', xl: '64px' })[this.size()]);
}

@Component({
  selector: 'dm-avatar',
  template: `{{ text() }}`,
  host: {
    class: 'avatar',
    '[class.sm]': "size() === 'sm'",
    '[class.lg]': "size() === 'lg'",
    '[style.background]': 'bg()',
    '[attr.title]': 'name()',
  },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Avatar {
  readonly name = input<string | null | undefined>('');
  readonly size = input<'sm' | 'md' | 'lg'>('md');
  protected readonly text = computed(() => initials(this.name()));
  protected readonly bg = computed(() => avatarGradient(this.name() || '?'));
}

@Component({
  selector: 'dm-empty',
  imports: [Icon],
  template: `
    <div class="empty">
      <div class="empty-art"><dm-icon [name]="icon()" /></div>
      <h3>{{ title() }}</h3>
      @if (text()) {
        <p>{{ text() }}</p>
      }
      <div class="row wrap center mt-8"><ng-content /></div>
    </div>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class EmptyState {
  readonly icon = input('inbox');
  readonly title = input.required<string>();
  readonly text = input<string | null>(null);
}

@Component({
  selector: 'dm-status',
  imports: [Icon],
  template: `
    <span class="chip" [class]="'chip ' + meta().cls + (lg() ? ' lg' : '')">
      @if (live()) {
        <span class="dot live" [class]="'dot live ' + (meta().cls || 'info')"></span>
      } @else {
        <dm-icon [name]="meta().icon" [fill]="true" />
      }
      {{ meta().label }}
    </span>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StatusChip {
  readonly status = input.required<MigrationStatus>();
  readonly lg = input(false);
  protected readonly meta = computed(() => STATUS_META[this.status()] ?? STATUS_META.DRAFT);
  protected readonly live = computed(() => ['RUNNING', 'QUEUED', 'STOPPING'].includes(this.status()));
}

@Component({
  selector: 'dm-task-status',
  imports: [Icon],
  template: `
    <span [class]="'chip ' + meta().cls">
      @if (status() === 'RUNNING') {
        <span class="dot live accent" style="color: var(--accent-ink); background: var(--accent-ink)"></span>
      } @else {
        <dm-icon [name]="meta().icon" [fill]="true" />
      }
      {{ meta().label }}
    </span>
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class TaskStatusChip {
  readonly status = input.required<TableTaskStatus>();
  protected readonly meta = computed(() => TASK_STATUS_META[this.status()] ?? TASK_STATUS_META.PENDING);
}

@Component({
  selector: 'dm-pager',
  imports: [Icon],
  template: `
    @if (totalPages() > 1 || showAlways()) {
      <nav class="pager" aria-label="Pagination">
        <span class="text-3 small"> {{ from() }}–{{ to() }} of {{ totalElements() }} </span>
        <div class="row gap-4">
          <button
            class="icon-btn"
            [disabled]="page() === 0"
            (click)="pageChange.emit(page() - 1)"
            aria-label="Previous page"
          >
            <dm-icon name="chevron_left" />
          </button>
          @for (p of pages(); track $index) {
            @if (p === -1) {
              <span class="text-3 px">…</span>
            } @else {
              <button
                class="pg"
                [class.on]="p === page()"
                (click)="pageChange.emit(p)"
                [attr.aria-current]="p === page() ? 'page' : null"
              >
                {{ p + 1 }}
              </button>
            }
          }
          <button
            class="icon-btn"
            [disabled]="page() >= totalPages() - 1"
            (click)="pageChange.emit(page() + 1)"
            aria-label="Next page"
          >
            <dm-icon name="chevron_right" />
          </button>
        </div>
      </nav>
    }
  `,
  styles: `
    .pager {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 12px;
      flex-wrap: wrap;
      padding: 4px 2px;
    }
    .pg {
      min-width: 34px;
      height: 34px;
      border-radius: 11px;
      border: 1px solid transparent;
      background: transparent;
      color: var(--text-2);
      font-weight: 600;
      transition: all 0.2s;
    }
    .pg:hover {
      background: var(--surface-active);
      color: var(--text);
    }
    .pg.on {
      background: var(--grad);
      color: var(--on-accent);
      box-shadow: var(--glow);
    }
    .px {
      padding: 0 4px;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Pager {
  readonly page = input(0);
  readonly size = input(20);
  readonly totalPages = input(0);
  readonly totalElements = input(0);
  readonly showAlways = input(false);
  readonly pageChange = output<number>();

  protected readonly from = computed(() => (this.totalElements() === 0 ? 0 : this.page() * this.size() + 1));
  protected readonly to = computed(() => Math.min(this.totalElements(), (this.page() + 1) * this.size()));
  protected readonly pages = computed(() => {
    const total = this.totalPages();
    const cur = this.page();
    if (total <= 7) return Array.from({ length: total }, (_, i) => i);
    const set = new Set([0, total - 1, cur - 1, cur, cur + 1].filter((p) => p >= 0 && p < total));
    const sorted = [...set].sort((a, b) => a - b);
    const out: number[] = [];
    sorted.forEach((p, i) => {
      if (i > 0 && p - sorted[i - 1] > 1) out.push(-1);
      out.push(p);
    });
    return out;
  });
}

@Component({
  selector: 'dm-stepper',
  imports: [Icon],
  template: `
    <ol class="stepper" role="list">
      @for (s of steps(); track s; let i = $index) {
        @if (i > 0) {
          <span class="bar" [class.done]="i <= current()" aria-hidden="true"></span>
        }
        <li
          class="step"
          [class.done]="i < current()"
          [class.current]="i === current()"
          (click)="i < current() && stepClick.emit(i)"
          [attr.aria-current]="i === current() ? 'step' : null"
        >
          <span class="n">
            @if (i < current()) {
              <dm-icon name="check" />
            } @else {
              {{ i + 1 }}
            }
          </span>
          <span class="hide-sm">{{ s }}</span>
        </li>
      }
    </ol>
  `,
  styles: `
    ol {
      margin: 0;
      padding: 0;
      list-style: none;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Stepper {
  readonly steps = input.required<string[]>();
  readonly current = input(0);
  readonly stepClick = output<number>();
}

/** Sun ⇄ moon morphing toggle with circular theme reveal. */
@Component({
  selector: 'dm-theme-toggle',
  template: `
    <button
      class="tt"
      [class.dark]="theme.resolved() === 'dark'"
      (click)="toggle($event)"
      [attr.aria-label]="theme.resolved() === 'dark' ? 'Switch to light theme' : 'Switch to dark theme'"
      [attr.data-tip]="theme.resolved() === 'dark' ? 'Light mode' : 'Dark mode'"
    >
      <svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true">
        <mask id="dm-moon-mask">
          <rect x="0" y="0" width="24" height="24" fill="white" />
          <circle class="cut" cx="24" cy="4" r="7" fill="black" />
        </mask>
        <circle class="core" cx="12" cy="12" r="5.5" mask="url(#dm-moon-mask)" fill="currentColor" />
        <g class="rays" stroke="currentColor" stroke-width="2" stroke-linecap="round">
          <line x1="12" y1="1.5" x2="12" y2="3.5" />
          <line x1="12" y1="20.5" x2="12" y2="22.5" />
          <line x1="1.5" y1="12" x2="3.5" y2="12" />
          <line x1="20.5" y1="12" x2="22.5" y2="12" />
          <line x1="4.6" y1="4.6" x2="6" y2="6" />
          <line x1="18" y1="18" x2="19.4" y2="19.4" />
          <line x1="4.6" y1="19.4" x2="6" y2="18" />
          <line x1="18" y1="6" x2="19.4" y2="4.6" />
        </g>
      </svg>
    </button>
  `,
  styles: `
    .tt {
      display: grid;
      place-items: center;
      width: 40px;
      height: 40px;
      border-radius: 13px;
      border: 1px solid var(--border);
      background: var(--surface-hover);
      color: #f59e0b;
      transition:
        background 0.2s,
        transform 0.15s,
        color 0.4s;
    }
    .tt:hover {
      background: var(--surface-active);
    }
    .tt:active {
      transform: scale(0.92);
    }
    .tt.dark {
      color: #c4b5fd;
    }
    svg {
      overflow: visible;
    }
    .core {
      transition: r 0.5s var(--ease-spring);
      transform-origin: center;
    }
    .cut {
      transition:
        cx 0.5s var(--ease-out),
        cy 0.5s var(--ease-out);
    }
    .rays {
      transform-origin: 12px 12px;
      transition:
        transform 0.5s var(--ease-spring),
        opacity 0.3s;
    }
    .dark .core {
      r: 8.5px;
    }
    .dark .cut {
      cx: 17px;
      cy: 7px;
    }
    .dark .rays {
      transform: rotate(-90deg) scale(0.4);
      opacity: 0;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ThemeToggle {
  protected readonly theme = inject(ThemeService);
  toggle(ev: MouseEvent): void {
    const el = ev.currentTarget as HTMLElement;
    const r = el.getBoundingClientRect();
    this.theme.toggle({ x: r.left + r.width / 2, y: r.top + r.height / 2 });
  }
}

/** Animated gradient blobs + grid + noise behind everything. */
@Component({
  selector: 'dm-bg',
  template: `
    <div class="blob b1"></div>
    <div class="blob b2"></div>
    <div class="blob b3"></div>
    <div class="blob b4"></div>
    <div class="grid"></div>
    <div class="noise"></div>
  `,
  styles: `
    :host {
      position: fixed;
      inset: 0;
      z-index: 0;
      overflow: hidden;
      pointer-events: none;
    }
    .blob {
      position: absolute;
      width: 46vmax;
      height: 46vmax;
      filter: blur(70px);
      opacity: var(--blob-opacity);
      will-change: transform;
      mix-blend-mode: normal;
    }
    .b1 {
      top: -18vmax;
      left: -12vmax;
      background: radial-gradient(circle at 30% 30%, var(--a1), transparent 62%);
      animation: blob-a 26s ease-in-out infinite;
    }
    .b2 {
      top: -10vmax;
      right: -16vmax;
      background: radial-gradient(circle at 60% 40%, var(--a2), transparent 60%);
      animation: blob-b 30s ease-in-out infinite;
    }
    .b3 {
      bottom: -22vmax;
      left: 18vw;
      width: 40vmax;
      height: 40vmax;
      background: radial-gradient(circle, rgba(34, 211, 238, 0.9), transparent 60%);
      opacity: calc(var(--blob-opacity) * 0.7);
      animation: blob-c 24s ease-in-out infinite;
    }
    .b4 {
      bottom: -16vmax;
      right: -8vmax;
      width: 34vmax;
      height: 34vmax;
      background: radial-gradient(circle, rgba(var(--a-rgb), 0.9), transparent 62%);
      opacity: calc(var(--blob-opacity) * 0.6);
      animation: blob-a 34s ease-in-out infinite reverse;
    }
    .grid {
      position: absolute;
      inset: 0;
      background-image:
        linear-gradient(var(--grid-line) 1px, transparent 1px),
        linear-gradient(90deg, var(--grid-line) 1px, transparent 1px);
      background-size: 44px 44px;
      mask-image: radial-gradient(ellipse 80% 70% at 50% 20%, #000 30%, transparent 80%);
      -webkit-mask-image: radial-gradient(ellipse 80% 70% at 50% 20%, #000 30%, transparent 80%);
    }
    .noise {
      position: absolute;
      inset: -50%;
      opacity: 0.045;
      background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='160' height='160'%3E%3Cfilter id='n'%3E%3CfeTurbulence type='fractalNoise' baseFrequency='.85' numOctaves='3' stitchTiles='stitch'/%3E%3C/filter%3E%3Crect width='100%25' height='100%25' filter='url(%23n)'/%3E%3C/svg%3E");
    }
    @media (prefers-reduced-motion: reduce) {
      .blob {
        animation: none !important;
      }
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Background {}
