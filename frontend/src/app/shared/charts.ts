import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  ElementRef,
  inject,
  input,
  signal,
} from '@angular/core';
import { clamp, compact } from '../core/format';

let uid = 0;
const nextId = (p: string) => `${p}${++uid}`;

/** Linear progress bar. tone: accent | success | danger | warning | muted */
@Component({
  selector: 'dm-progress',
  template: `
    <div
      class="progress"
      [class]="'progress ' + tone() + (striped() ? ' striped' : '') + ' ' + height()"
      role="progressbar"
      [attr.aria-valuenow]="safe()"
      aria-valuemin="0"
      aria-valuemax="100"
    >
      <div class="fill" [style.width.%]="safe()"></div>
    </div>
  `,
  host: { style: 'display:block' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ProgressBar {
  readonly value = input<number | null | undefined>(0);
  readonly tone = input<'accent' | 'success' | 'danger' | 'warning' | 'muted'>('accent');
  readonly striped = input(false);
  readonly height = input<'thin' | '' | 'thick'>('');
  protected readonly safe = computed(() => clamp(this.value() ?? 0, 0, 100));
}

/** Circular progress with gradient stroke. */
@Component({
  selector: 'dm-ring',
  template: `
    <svg
      [attr.width]="size()"
      [attr.height]="size()"
      [attr.viewBox]="'0 0 ' + size() + ' ' + size()"
      role="img"
      [attr.aria-label]="safe() + '% complete'"
    >
      <defs>
        <linearGradient [attr.id]="gid" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" [attr.stop-color]="colorA()" />
          <stop offset="1" [attr.stop-color]="colorB()" />
        </linearGradient>
      </defs>
      <circle
        [attr.cx]="c()"
        [attr.cy]="c()"
        [attr.r]="r()"
        fill="none"
        stroke="var(--surface-active)"
        [attr.stroke-width]="stroke()"
      />
      <circle
        class="arc"
        [attr.cx]="c()"
        [attr.cy]="c()"
        [attr.r]="r()"
        fill="none"
        [attr.stroke]="'url(#' + gid + ')'"
        [attr.stroke-width]="stroke()"
        stroke-linecap="round"
        [attr.stroke-dasharray]="circ()"
        [attr.stroke-dashoffset]="offset()"
        [attr.transform]="'rotate(-90 ' + c() + ' ' + c() + ')'"
        [class.spinning]="spinning()"
      />
    </svg>
    <div class="center"><ng-content /></div>
  `,
  styles: `
    :host {
      position: relative;
      display: inline-grid;
      place-items: center;
    }
    svg {
      overflow: visible;
      filter: drop-shadow(0 6px 18px rgba(var(--a-rgb), 0.35));
    }
    .arc {
      transition: stroke-dashoffset 1s var(--ease-out);
    }
    .center {
      position: absolute;
      inset: 0;
      display: grid;
      place-items: center;
      text-align: center;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ProgressRing {
  readonly value = input<number | null | undefined>(0);
  readonly size = input(120);
  readonly stroke = input(10);
  readonly tone = input<'accent' | 'success' | 'danger' | 'warning'>('accent');
  readonly spinning = input(false);
  protected readonly gid = nextId('ring');
  protected readonly safe = computed(() => Math.round(clamp(this.value() ?? 0, 0, 100)));
  protected readonly c = computed(() => this.size() / 2);
  protected readonly r = computed(() => (this.size() - this.stroke()) / 2 - 1);
  protected readonly circ = computed(() => 2 * Math.PI * this.r());
  protected readonly offset = computed(() => this.circ() * (1 - clamp(this.value() ?? 0, 0, 100) / 100));
  protected readonly colorA = computed(
    () => ({ accent: 'var(--a1)', success: '#10b981', danger: '#e11d48', warning: '#d97706' })[this.tone()],
  );
  protected readonly colorB = computed(
    () => ({ accent: 'var(--a2)', success: '#5eead4', danger: '#fb7185', warning: '#fbbf24' })[this.tone()],
  );
}

export interface ChartPoint {
  label: string;
  value: number;
  sub?: string;
}

/** Smooth area chart sized to its container (ResizeObserver). */
@Component({
  selector: 'dm-area-chart',
  template: `
    <div class="wrap" [style.height.px]="height()">
      @if (w() > 0) {
        <svg [attr.width]="w()" [attr.height]="height()" (mouseleave)="hover.set(-1)">
          <defs>
            <linearGradient [attr.id]="gid + 'f'" x1="0" y1="0" x2="0" y2="1">
              <stop offset="0" stop-color="var(--a1)" stop-opacity=".45" />
              <stop offset="1" stop-color="var(--a2)" stop-opacity="0" />
            </linearGradient>
            <linearGradient [attr.id]="gid + 's'" x1="0" y1="0" x2="1" y2="0">
              <stop offset="0" stop-color="var(--a1)" />
              <stop offset="1" stop-color="var(--a2)" />
            </linearGradient>
          </defs>
          @for (g of grid(); track g.y) {
            <line [attr.x1]="padL" [attr.x2]="w() - padR" [attr.y1]="g.y" [attr.y2]="g.y" class="gridline" />
            <text [attr.x]="padL - 8" [attr.y]="g.y + 4" text-anchor="end" class="axis">{{ g.label }}</text>
          }
          <path [attr.d]="areaPath()" [attr.fill]="'url(#' + gid + 'f)'" class="area" />
          <path
            [attr.d]="linePath()"
            fill="none"
            [attr.stroke]="'url(#' + gid + 's)'"
            stroke-width="3"
            stroke-linecap="round"
            pathLength="1"
            class="line"
          />
          @if (last(); as lp) {
            <circle [attr.cx]="lp.x" [attr.cy]="lp.y" r="5" class="end-ping" />
            <circle [attr.cx]="lp.x" [attr.cy]="lp.y" r="4.5" class="end-dot" />
          }
          @for (p of points(); track $index; let i = $index) {
            @if (labelAt().has(i)) {
              <text
                [attr.x]="p.x"
                [attr.y]="height() - 6"
                [attr.text-anchor]="i === points().length - 1 ? 'end' : i === 0 ? 'start' : 'middle'"
                class="axis"
              >
                {{ p.label }}
              </text>
            }
            <rect
              [attr.x]="p.x - step() / 2"
              y="0"
              [attr.width]="step()"
              [attr.height]="height()"
              fill="transparent"
              (mouseenter)="hover.set(i)"
            />
          }
          @if (hover() >= 0 && points()[hover()]; as hp) {
            <line [attr.x1]="hp.x" [attr.x2]="hp.x" [attr.y1]="padT" [attr.y2]="height() - padB" class="cursor" />
            <circle [attr.cx]="hp.x" [attr.cy]="hp.y" r="6" class="dot" />
          }
        </svg>
        @if (hover() >= 0 && points()[hover()]; as hp) {
          <div class="tip" [style.left.px]="hp.x" [style.top.px]="hp.y">
            <strong>{{ hp.display }}</strong>
            <span
              >{{ hp.label }}
              @if (hp.sub) {
                · {{ hp.sub }}
              }
            </span>
          </div>
        }
      }
    </div>
  `,
  styles: `
    :host {
      display: block;
      min-width: 0;
    }
    .wrap {
      position: relative;
      width: 100%;
    }
    svg {
      display: block;
      overflow: visible;
    }
    .gridline {
      stroke: var(--border);
      stroke-dasharray: 4 6;
    }
    .axis {
      fill: var(--text-3);
      font-size: 11px;
      font-family: var(--font-body);
    }
    .area {
      animation: reveal 1.5s var(--ease-out) both;
    }
    .line {
      stroke-dasharray: 1;
      stroke-dashoffset: 1;
      animation: draw 1.5s var(--ease-out) forwards;
      filter: drop-shadow(0 6px 12px rgba(var(--a-rgb), 0.45));
    }
    @keyframes draw {
      to {
        stroke-dashoffset: 0;
      }
    }
    @keyframes reveal {
      from {
        clip-path: inset(0 100% 0 0);
      }
      to {
        clip-path: inset(0 0 0 0);
      }
    }
    .end-dot {
      fill: var(--surface-solid);
      stroke: var(--a2);
      stroke-width: 3;
      animation: fade-in 0.4s 1.3s var(--ease-out) both;
    }
    .end-ping {
      fill: var(--a2);
      transform-box: fill-box;
      transform-origin: center;
      animation: ping 2.2s 1.5s var(--ease-out) infinite both;
    }
    .cursor {
      stroke: var(--border-strong);
      stroke-dasharray: 3 4;
    }
    .dot {
      fill: var(--surface-solid);
      stroke: var(--a1);
      stroke-width: 3;
    }
    .tip {
      position: absolute;
      transform: translate(-50%, calc(-100% - 14px));
      pointer-events: none;
      display: flex;
      flex-direction: column;
      gap: 1px;
      padding: 8px 12px;
      border-radius: 12px;
      white-space: nowrap;
      background: var(--surface-solid);
      border: 1px solid var(--border-strong);
      box-shadow: var(--shadow);
      font-size: 0.78rem;
      z-index: 2;
    }
    .tip strong {
      font-family: var(--font-display);
      font-size: 0.95rem;
    }
    .tip span {
      color: var(--text-3);
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AreaChart {
  readonly data = input<ChartPoint[]>([]);
  readonly height = input(220);
  readonly formatter = input<(v: number) => string>((v) => compact(v));

  protected readonly gid = nextId('area');
  protected readonly w = signal(0);
  protected readonly hover = signal(-1);
  protected readonly padL = 44;
  protected readonly padR = 12;
  protected readonly padT = 16;
  protected readonly padB = 28;

  private readonly max = computed(() => {
    const m = Math.max(0, ...this.data().map((d) => d.value));
    if (m <= 0) return 4;
    const mag = Math.pow(10, Math.floor(Math.log10(m)));
    return Math.ceil((m * 1.15) / mag) * mag;
  });

  protected readonly step = computed(() => {
    const n = this.data().length;
    return n > 1 ? (this.w() - this.padL - this.padR) / (n - 1) : this.w();
  });

  protected readonly labelEvery = computed(() => {
    const n = this.data().length;
    const fit = Math.max(1, Math.floor((this.w() - this.padL) / 64));
    return Math.max(1, Math.ceil(n / fit));
  });

  /** Which points get an x-axis label: every few, plus the last one, never two labels on top of each other. */
  protected readonly labelAt = computed(() => {
    const n = this.data().length;
    const every = this.labelEvery();
    const shown: number[] = [];
    for (let i = 0; i < n; i += every) shown.push(i);
    const last = n - 1;
    if (n > 0 && shown[shown.length - 1] !== last) {
      // The last label is right-aligned: drop the one before it when they would touch.
      if (shown.length > 1 && (last - shown[shown.length - 1]) * this.step() < 64) shown.pop();
      shown.push(last);
    }
    return new Set(shown);
  });

  protected readonly last = computed(() => {
    const pts = this.points();
    return pts.length > 1 ? pts[pts.length - 1] : null;
  });

  protected readonly points = computed(() => {
    const d = this.data();
    const h = this.height();
    const max = this.max();
    const fmt = this.formatter();
    return d.map((p, i) => ({
      x: this.padL + i * this.step(),
      y: this.padT + (1 - p.value / max) * (h - this.padT - this.padB),
      label: p.label,
      sub: p.sub,
      display: fmt(p.value),
    }));
  });

  protected readonly grid = computed(() => {
    const h = this.height();
    const max = this.max();
    return [0, 0.25, 0.5, 0.75, 1].map((f) => ({
      y: this.padT + (1 - f) * (h - this.padT - this.padB),
      label: compact(max * f),
    }));
  });

  protected readonly linePath = computed(() => smoothPath(this.points()));
  protected readonly areaPath = computed(() => {
    const pts = this.points();
    if (pts.length === 0) return '';
    const base = this.height() - this.padB;
    return `${smoothPath(pts)} L ${pts[pts.length - 1].x} ${base} L ${pts[0].x} ${base} Z`;
  });

  constructor() {
    const host = inject<ElementRef<HTMLElement>>(ElementRef);
    const destroyRef = inject(DestroyRef);
    afterNextRender(() => {
      const ro = new ResizeObserver((entries) => this.w.set(Math.floor(entries[0].contentRect.width)));
      ro.observe(host.nativeElement);
      destroyRef.onDestroy(() => ro.disconnect());
    });
  }
}

/**
 * A smooth line through the points that never overshoots them (monotone cubic interpolation, Fritsch–Carlson):
 * a day with 0 rows stays on the zero line instead of the curve dipping below it.
 */
function smoothPath(pts: { x: number; y: number }[]): string {
  const n = pts.length;
  if (n === 0) return '';
  if (n === 1) return `M ${pts[0].x} ${pts[0].y}`;
  const f = (v: number) => Math.round(v * 10) / 10;
  const dx: number[] = [];
  const slope: number[] = [];
  for (let i = 0; i < n - 1; i++) {
    dx[i] = pts[i + 1].x - pts[i].x;
    slope[i] = dx[i] ? (pts[i + 1].y - pts[i].y) / dx[i] : 0;
  }
  const tan: number[] = new Array(n);
  tan[0] = slope[0];
  tan[n - 1] = slope[n - 2];
  for (let i = 1; i < n - 1; i++) tan[i] = slope[i - 1] * slope[i] <= 0 ? 0 : (slope[i - 1] + slope[i]) / 2;
  for (let i = 0; i < n - 1; i++) {
    if (slope[i] === 0) {
      tan[i] = 0;
      tan[i + 1] = 0;
      continue;
    }
    const a = tan[i] / slope[i];
    const b = tan[i + 1] / slope[i];
    const len = a * a + b * b;
    if (len > 9) {
      const k = 3 / Math.sqrt(len);
      tan[i] = k * a * slope[i];
      tan[i + 1] = k * b * slope[i];
    }
  }
  let d = `M ${f(pts[0].x)} ${f(pts[0].y)}`;
  for (let i = 0; i < n - 1; i++) {
    const h = dx[i] / 3;
    d +=
      ` C ${f(pts[i].x + h)} ${f(pts[i].y + tan[i] * h)},` +
      ` ${f(pts[i + 1].x - h)} ${f(pts[i + 1].y - tan[i + 1] * h)}, ${f(pts[i + 1].x)} ${f(pts[i + 1].y)}`;
  }
  return d;
}

export interface DonutSlice {
  label: string;
  value: number;
  color: string;
  color2?: string;
}

/** Donut chart with animated segments and centre total. */
@Component({
  selector: 'dm-donut',
  template: `
    <div class="donut">
      <svg
        [attr.width]="size()"
        [attr.height]="size()"
        [attr.viewBox]="'0 0 ' + size() + ' ' + size()"
        role="img"
        [attr.aria-label]="ariaLabel()"
      >
        <defs>
          @for (s of arcs(); track s.label) {
            <linearGradient [attr.id]="gid + $index" x1="0" y1="0" x2="1" y2="1">
              <stop offset="0" [attr.stop-color]="s.color" />
              <stop offset="1" [attr.stop-color]="s.color2 || s.color" />
            </linearGradient>
          }
        </defs>
        <circle
          [attr.cx]="c()"
          [attr.cy]="c()"
          [attr.r]="r()"
          fill="none"
          stroke="var(--surface-active)"
          [attr.stroke-width]="thickness()"
        />
        @for (s of arcs(); track s.label) {
          <circle
            class="seg"
            [class.dim]="active() !== null && active() !== $index"
            [attr.cx]="c()"
            [attr.cy]="c()"
            [attr.r]="r()"
            fill="none"
            [attr.stroke]="'url(#' + gid + $index + ')'"
            [attr.stroke-width]="thickness()"
            [attr.stroke-dasharray]="s.len + ' ' + (circ() - s.len)"
            [attr.stroke-dashoffset]="-s.offset"
            [attr.transform]="'rotate(-90 ' + c() + ' ' + c() + ')'"
            (mouseenter)="active.set($index)"
            (mouseleave)="active.set(null)"
          />
        }
      </svg>
      <div class="mid">
        @if (active() !== null && arcs()[active()!]; as a) {
          <strong>{{ a.value }}</strong>
          <span>{{ a.label }}</span>
        } @else {
          <strong>{{ total() }}</strong>
          <span>{{ centerLabel() }}</span>
        }
      </div>
    </div>
  `,
  styles: `
    .donut {
      position: relative;
      display: inline-grid;
      place-items: center;
    }
    .seg {
      transition:
        opacity 0.25s,
        stroke-width 0.25s;
      cursor: pointer;
      animation: grow 1.2s var(--ease-out) both;
    }
    .seg.dim {
      opacity: 0.3;
    }
    @keyframes grow {
      from {
        stroke-dasharray: 0 2000;
      }
    }
    .mid {
      position: absolute;
      display: flex;
      flex-direction: column;
      align-items: center;
    }
    .mid strong {
      font-family: var(--font-display);
      font-size: 1.7rem;
      letter-spacing: -0.03em;
      line-height: 1.1;
    }
    .mid span {
      font-size: 0.74rem;
      color: var(--text-3);
      text-transform: uppercase;
      letter-spacing: 0.08em;
      font-weight: 600;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Donut {
  readonly slices = input<DonutSlice[]>([]);
  readonly size = input(180);
  readonly thickness = input(22);
  readonly centerLabel = input('total');

  protected readonly gid = nextId('donut');
  protected readonly active = signal<number | null>(null);
  protected readonly c = computed(() => this.size() / 2);
  protected readonly r = computed(() => (this.size() - this.thickness()) / 2 - 2);
  protected readonly circ = computed(() => 2 * Math.PI * this.r());
  protected readonly total = computed(() => this.slices().reduce((s, x) => s + x.value, 0));
  protected readonly ariaLabel = computed(() =>
    this.slices()
      .map((s) => `${s.label}: ${s.value}`)
      .join(', '),
  );
  protected readonly arcs = computed(() => {
    const total = this.total() || 1;
    const gap = this.slices().filter((s) => s.value > 0).length > 1 ? 4 : 0;
    let offset = 0;
    return this.slices()
      .filter((s) => s.value > 0)
      .map((s) => {
        const full = (s.value / total) * this.circ();
        const arc = { ...s, len: Math.max(0, full - gap), offset };
        offset += full;
        return arc;
      });
  });
}

/** Tiny inline trend line. */
@Component({
  selector: 'dm-sparkline',
  template: `
    <svg
      [attr.width]="width()"
      [attr.height]="height()"
      [attr.viewBox]="'0 0 ' + width() + ' ' + height()"
      aria-hidden="true"
    >
      <defs>
        <linearGradient [attr.id]="gid" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0" stop-color="var(--a1)" stop-opacity=".35" />
          <stop offset="1" stop-color="var(--a1)" stop-opacity="0" />
        </linearGradient>
      </defs>
      <path [attr.d]="area()" [attr.fill]="'url(#' + gid + ')'" />
      <path
        [attr.d]="line()"
        fill="none"
        stroke="var(--a1)"
        stroke-width="2"
        stroke-linecap="round"
        stroke-linejoin="round"
      />
    </svg>
  `,
  host: { style: 'display:inline-block' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class Sparkline {
  readonly values = input<number[]>([]);
  readonly width = input(110);
  readonly height = input(36);
  protected readonly gid = nextId('spark');
  private readonly pts = computed(() => {
    const v = this.values();
    const max = Math.max(1, ...v);
    const n = Math.max(1, v.length - 1);
    return v.map((y, i) => ({ x: (i / n) * this.width(), y: 3 + (1 - y / max) * (this.height() - 6) }));
  });
  protected readonly line = computed(() => smoothPath(this.pts()));
  protected readonly area = computed(() => {
    const p = this.pts();
    if (!p.length) return '';
    return `${smoothPath(p)} L ${this.width()} ${this.height()} L 0 ${this.height()} Z`;
  });
}
