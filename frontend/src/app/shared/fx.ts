import {
  afterNextRender,
  ChangeDetectionStrategy,
  Component,
  computed,
  DestroyRef,
  Directive,
  ElementRef,
  inject,
  input,
  signal,
} from '@angular/core';
import { DB_META } from '../core/db-meta';
import { DatabaseType } from '../core/models';
import { prefersReducedMotion } from './spotlight';
import { DbBadge, Logo } from './ui';

/**
 * One word of a sentence that changes every few seconds, rolling up like a slot machine:
 * `let's <dm-word-rotator [words]="['move', 'sync']" /> some data.` The width follows the visible word.
 * Shows only the first word when the user prefers less motion. Decorative: give the sentence a text alternative.
 */
@Component({
  selector: 'dm-word-rotator',
  template: `
    <span class="slot" [style.width]="width()">
      @for (w of words(); track $index; let i = $index) {
        <span class="word" [class.on]="i === index()" [class.gone]="i === leaving()">{{ w }}</span>
      }
    </span>
  `,
  styles: `
    :host {
      display: inline-block;
      vertical-align: top;
    }
    .slot {
      display: inline-grid;
      vertical-align: top;
      overflow: hidden;
      /* room for descenders (y, g) inside the clipped box */
      padding: 0 0.05em 0.16em;
      margin: 0 -0.05em -0.16em;
      transition: width 0.55s var(--ease-out);
    }
    .word {
      grid-area: 1 / 1;
      justify-self: start;
      white-space: nowrap;
      background: var(--grad);
      -webkit-background-clip: text;
      background-clip: text;
      color: transparent;
      transform: translateY(105%);
      opacity: 0;
      transition:
        transform 0.6s var(--ease-out),
        opacity 0.45s var(--ease-out);
    }
    .word.on {
      transform: none;
      opacity: 1;
    }
    .word.gone {
      transform: translateY(-105%);
      opacity: 0;
    }
  `,
  host: { 'aria-hidden': 'true' },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class WordRotator {
  readonly words = input.required<string[]>();
  readonly intervalMs = input(2600);

  protected readonly index = signal(0);
  protected readonly leaving = signal(-1);
  protected readonly width = signal<string | null>(null);

  constructor() {
    const host = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
    const destroyRef = inject(DestroyRef);
    let widths: number[] = [];
    const measure = () => {
      widths = [...host.querySelectorAll<HTMLElement>('.word')].map((w) => w.getBoundingClientRect().width);
      if (widths[this.index()]) this.width.set(`calc(${widths[this.index()]}px + 0.1em)`);
    };
    afterNextRender(() => {
      measure();
      document.fonts?.ready.then(measure);
      if (prefersReducedMotion() || this.words().length < 2) return;
      const timer = setInterval(() => {
        if (document.hidden) return;
        const current = this.index();
        const next = (current + 1) % this.words().length;
        this.leaving.set(current);
        this.index.set(next);
        if (widths[next]) this.width.set(`calc(${widths[next]}px + 0.1em)`);
      }, this.intervalMs());
      destroyRef.onDestroy(() => clearInterval(timer));
    });
  }
}

/** A migration to show as live in the data-flow scene. */
export interface FlowRoute {
  source: DatabaseType;
  target: DatabaseType;
}

interface FlowNode {
  type: DatabaseType;
  x: number;
  y: number;
  path: string;
  color: string;
}

interface Packet {
  key: string;
  /** CSS offset-path value. */
  offset: string;
  color: string;
  dur: number;
  delay: number;
  out: boolean;
  hot: boolean;
}

const CORE = { x: 200, y: 120 };
const SPOTS: [DatabaseType, number, number][] = [
  ['ORACLE', 44, 42],
  ['POSTGRESQL', 356, 42],
  ['SQLSERVER', 44, 198],
  ['DB2', 356, 198],
];
/** Without a live migration, data enters from the left and leaves to the right. */
const AMBIENT_OUT = new Set<DatabaseType>(['POSTGRESQL', 'DB2']);

function curve(x: number, y: number): string {
  const dir = x < CORE.x ? 1 : -1;
  return `M ${x} ${y} C ${x + dir * 96} ${y}, ${CORE.x - dir * 86} ${CORE.y}, ${CORE.x} ${CORE.y}`;
}

/**
 * The four engines around the DataMine gem, with packets of data travelling along the links. With a live
 * migration its source sends into the gem and its target receives, faster and brighter; without one, a calm
 * left-to-right flow. Pure CSS motion (offset-path), so it costs no JavaScript per frame; static when the user
 * prefers less motion.
 */
@Component({
  selector: 'dm-data-flow',
  imports: [DbBadge, Logo],
  template: `
    <div class="scene" [class.live]="!!route()">
      <svg width="400" height="240" viewBox="0 0 400 240" aria-hidden="true">
        <defs>
          @for (n of nodes; track n.type) {
            <linearGradient
              [attr.id]="gid + n.type"
              gradientUnits="userSpaceOnUse"
              [attr.x1]="n.x"
              [attr.y1]="n.y"
              [attr.x2]="core.x"
              [attr.y2]="core.y"
            >
              <stop offset="0" [attr.stop-color]="n.color" />
              <stop offset="1" stop-color="var(--a1)" />
            </linearGradient>
          }
        </defs>
        @for (n of nodes; track n.type) {
          <path class="track" [attr.d]="n.path" />
          <path
            class="beam"
            [class.hot]="role(n.type) !== 'idle'"
            [class.dim]="!!route() && role(n.type) === 'idle'"
            [class.rev]="flowsOut(n.type)"
            [attr.d]="n.path"
            [attr.stroke]="'url(#' + gid + n.type + ')'"
          />
        }
      </svg>
      @if (motion) {
        @for (p of packets(); track p.key) {
          <i
            class="packet"
            [class.hot]="p.hot"
            [class.out]="p.out"
            [style.offset-path]="p.offset"
            [style.--c]="p.color"
            [style.animation-duration.s]="p.dur"
            [style.animation-delay.s]="p.delay"
          ></i>
        }
      }
      @for (n of nodes; track n.type; let i = $index) {
        <div
          class="node"
          [style.left.px]="n.x"
          [style.top.px]="n.y"
          [style.--i]="i"
          [class.on]="role(n.type) !== 'idle'"
          [class.dim]="!!route() && role(n.type) === 'idle'"
        >
          <dm-db-badge [type]="n.type" size="lg" />
        </div>
      }
      <div class="core">
        <span class="halo"></span>
        <span class="ping"></span>
        <span class="ping late"></span>
        <span class="tile"><dm-logo [size]="46" /></span>
      </div>
    </div>
  `,
  styles: `
    :host {
      display: block;
      width: 400px;
      height: 240px;
    }
    .scene {
      position: relative;
      width: 400px;
      height: 240px;
    }
    svg {
      position: absolute;
      inset: 0;
      overflow: visible;
    }
    .track {
      fill: none;
      stroke: var(--border);
      stroke-width: 7;
      stroke-linecap: round;
    }
    .beam {
      fill: none;
      stroke-width: 2;
      stroke-linecap: round;
      stroke-dasharray: 3 7;
      opacity: 0.75;
      animation: dash-flow 1.6s linear infinite;
      transition: opacity 0.4s;
    }
    .beam.rev {
      animation-direction: reverse;
    }
    .beam.hot {
      stroke-width: 3;
      stroke-dasharray: 10 6;
      opacity: 1;
      animation-duration: 0.7s;
      filter: drop-shadow(0 0 6px rgba(var(--a-rgb), 0.7));
    }
    .beam.dim {
      opacity: 0.25;
    }
    .packet {
      position: absolute;
      left: 0;
      top: 0;
      width: 9px;
      height: 9px;
      border-radius: 50%;
      background: radial-gradient(circle, #fff 0 22%, var(--c) 45%, transparent 72%);
      box-shadow: 0 0 10px 2px var(--c);
      offset-rotate: 0deg;
      offset-distance: 0%;
      animation-name: packet-in;
      animation-timing-function: cubic-bezier(0.45, 0, 0.55, 1);
      animation-iteration-count: infinite;
      opacity: 0;
    }
    .packet.out {
      animation-name: packet-out;
    }
    .packet.hot {
      width: 12px;
      height: 12px;
      box-shadow: 0 0 16px 4px var(--c);
    }
    @keyframes packet-in {
      0% {
        offset-distance: 0%;
        opacity: 0;
      }
      12%,
      85% {
        opacity: 1;
      }
      100% {
        offset-distance: 100%;
        opacity: 0;
      }
    }
    @keyframes packet-out {
      0% {
        offset-distance: 100%;
        opacity: 0;
      }
      15%,
      88% {
        opacity: 1;
      }
      100% {
        offset-distance: 0%;
        opacity: 0;
      }
    }
    .node {
      position: absolute;
      z-index: 2;
      translate: -50% -50%;
      animation: floaty-sm 5s ease-in-out infinite;
      animation-delay: calc(var(--i) * -1.25s);
      transition:
        filter 0.4s,
        opacity 0.4s;
    }
    .node.on {
      filter: drop-shadow(0 0 14px rgba(var(--a-rgb), 0.55));
    }
    .node.dim {
      opacity: 0.45;
      filter: saturate(0.6);
    }
    .core {
      position: absolute;
      z-index: 3;
      left: 200px;
      top: 120px;
      width: 76px;
      height: 76px;
      translate: -50% -50%;
    }
    .tile {
      position: absolute;
      inset: 0;
      display: grid;
      place-items: center;
      border-radius: 26px;
      background: var(--surface-solid);
      border: 1px solid var(--border-strong);
      box-shadow: var(--glow-strong);
    }
    .halo {
      position: absolute;
      inset: -10px;
      border-radius: 32px;
      background: conic-gradient(from 0deg, var(--a1), var(--a2), transparent 40%, var(--a1) 70%, var(--a2));
      filter: blur(14px);
      opacity: 0.7;
      animation: spin 7s linear infinite;
    }
    .ping {
      position: absolute;
      inset: 0;
      border-radius: 26px;
      border: 2px solid rgba(var(--a-rgb), 0.55);
      animation: core-ping 2.8s var(--ease-out) infinite;
    }
    .ping.late {
      animation-delay: -1.4s;
    }
    .live .ping {
      animation-duration: 1.6s;
      border-color: rgba(var(--a2-rgb), 0.7);
    }
    @keyframes core-ping {
      from {
        transform: scale(1);
        opacity: 0.9;
      }
      to {
        transform: scale(1.75);
        opacity: 0;
      }
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class DataFlow {
  /** The live migration to highlight, or null for the calm ambient flow. */
  readonly route = input<FlowRoute | null>(null);

  protected readonly motion = !prefersReducedMotion();
  protected readonly gid = 'flow' + Math.random().toString(36).slice(2, 8);
  protected readonly core = CORE;
  protected readonly nodes: FlowNode[] = SPOTS.map(([type, x, y]) => ({
    type,
    x,
    y,
    path: curve(x, y),
    color: DB_META[type].from,
  }));

  protected role(type: DatabaseType): 'source' | 'target' | 'both' | 'idle' {
    const r = this.route();
    if (!r) return 'idle';
    if (r.source === type && r.target === type) return 'both';
    if (r.source === type) return 'source';
    if (r.target === type) return 'target';
    return 'idle';
  }

  protected flowsOut(type: DatabaseType): boolean {
    const role = this.role(type);
    return role === 'target' || (role === 'idle' && AMBIENT_OUT.has(type));
  }

  protected readonly packets = computed<Packet[]>(() => {
    const live = this.route();
    const out: Packet[] = [];
    this.nodes.forEach((n, i) => {
      const role = this.role(n.type);
      if (role === 'idle') {
        if (live) return;
        out.push({
          key: `${n.type}-a`,
          offset: `path("${n.path}")`,
          color: n.color,
          dur: 3.4,
          delay: -i * 0.85,
          out: AMBIENT_OUT.has(n.type),
          hot: false,
        });
        return;
      }
      const directions = role === 'both' ? [false, true] : [role === 'target'];
      for (const dirOut of directions) {
        for (let k = 0; k < 3; k++) {
          out.push({
            key: `${n.type}-${dirOut ? 'o' : 'i'}${k}`,
            offset: `path("${n.path}")`,
            color: n.color,
            dur: 1.5,
            delay: -k * 0.5 - (dirOut ? 0.25 : 0),
            out: dirOut,
            hot: true,
          });
        }
      }
    });
    return out;
  });
}

/** Tilts the element a few degrees towards the mouse pointer, in 3D. Off for touch and reduced motion. */
@Directive({
  selector: '[dmTilt]',
  host: {
    '(pointermove)': 'move($event)',
    '(pointerleave)': 'reset()',
    '[style.transition]': '"transform 0.35s var(--ease-out)"',
  },
})
export class TiltDirective {
  /** Largest tilt in degrees. */
  readonly dmTilt = input<number | ''>(5);
  private readonly el = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
  private readonly enabled = !prefersReducedMotion();

  protected move(e: PointerEvent): void {
    if (!this.enabled || e.pointerType !== 'mouse') return;
    const max = Number(this.dmTilt() || 5);
    const r = this.el.getBoundingClientRect();
    const px = (e.clientX - r.left) / r.width - 0.5;
    const py = (e.clientY - r.top) / r.height - 0.5;
    this.el.style.transform = `perspective(1000px) rotateX(${(-py * max).toFixed(2)}deg) rotateY(${(px * max).toFixed(2)}deg)`;
  }

  protected reset(): void {
    this.el.style.transform = '';
  }
}
