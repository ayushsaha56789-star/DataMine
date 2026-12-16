import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { Icon } from './ui';

/**
 * Decoration for a page header (`header.page-head`, styled in _components.scss): drifting aurora colours, a large
 * faded watermark of the page's icon, and the icon itself in a glowing gradient tile. Put it first in the header:
 *
 *   <header class="page-head"><dm-page-art icon="cable" /><div class="titles">…</div>…</header>
 *
 * Purely decorative (hidden from screen readers); every motion stops with the reduced-motion setting.
 */
@Component({
  selector: 'dm-page-art',
  imports: [Icon],
  template: `
    <span class="aurora" aria-hidden="true"><i class="au1"></i><i class="au2"></i></span>
    <span class="watermark" aria-hidden="true"><dm-icon [name]="icon()" /></span>
    <span class="orb" aria-hidden="true">
      <span class="halo"></span>
      <span class="tile"><dm-icon [name]="icon()" [fill]="true" /></span>
    </span>
  `,
  styles: `
    :host {
      display: contents;
    }
    .aurora {
      position: absolute;
      inset: 0;
      z-index: -1;
      overflow: hidden;
      border-radius: inherit;
      pointer-events: none;
    }
    .aurora i {
      position: absolute;
      width: 46%;
      aspect-ratio: 1;
      border-radius: 50%;
      filter: blur(46px);
      will-change: transform;
    }
    .au1 {
      left: -12%;
      top: -95%;
      background: radial-gradient(circle, rgba(var(--a-rgb), 0.45), transparent 66%);
      animation: drift-1 17s ease-in-out infinite alternate;
    }
    .au2 {
      right: -6%;
      bottom: -120%;
      background: radial-gradient(circle, rgba(var(--a2-rgb), 0.34), transparent 66%);
      animation: drift-2 21s ease-in-out infinite alternate;
    }
    @keyframes drift-1 {
      to {
        transform: translate(30%, 22%) scale(1.15);
      }
    }
    @keyframes drift-2 {
      to {
        transform: translate(-28%, -18%) scale(0.92);
      }
    }
    .watermark {
      position: absolute;
      right: -18px;
      bottom: -58px;
      z-index: -1;
      pointer-events: none;
      color: var(--accent-ink);
      opacity: 0.07;
      rotate: -14deg;
    }
    .watermark dm-icon {
      font-size: 200px;
      animation: floaty-sm 8s ease-in-out infinite;
    }
    .orb {
      position: relative;
      width: 60px;
      height: 60px;
      flex-shrink: 0;
      animation: floaty-sm 5s ease-in-out infinite;
    }
    .halo {
      position: absolute;
      inset: -8px;
      border-radius: 26px;
      background: conic-gradient(from var(--spin), var(--a1), var(--a2), transparent 55%, var(--a1));
      filter: blur(12px);
      opacity: 0.55;
      animation: spin-angle 6s linear infinite;
    }
    .tile {
      position: absolute;
      inset: 0;
      display: grid;
      place-items: center;
      border-radius: 20px;
      background: var(--grad);
      color: var(--on-accent);
      box-shadow:
        var(--glow),
        inset 0 1px 0 rgba(255, 255, 255, 0.35);
    }
    .tile dm-icon {
      font-size: 30px;
    }
    @media (max-width: 600px) {
      .orb {
        width: 48px;
        height: 48px;
      }
      .tile {
        border-radius: 16px;
      }
      .tile dm-icon {
        font-size: 24px;
      }
      .watermark {
        display: none;
      }
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class PageArt {
  /** Material Symbols name of the page's icon. */
  readonly icon = input.required<string>();
}
