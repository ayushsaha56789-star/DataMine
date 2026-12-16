import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { PaletteService } from '../core/ui.services';
import { Icon, Logo } from '../shared/ui';

@Component({
  selector: 'dm-not-found',
  imports: [RouterLink, Icon, Logo],
  template: `
    <div class="page nf">
      <div class="card card-pad-lg nf-card">
        <div class="art" aria-hidden="true">
          <span class="ring r1"><i></i></span>
          <span class="ring r2"><i></i></span>
          <dm-logo [size]="58" class="gem" />
        </div>
        <div class="big" data-text="404">404</div>
        <h2>This page took a wrong JOIN.</h2>
        <code class="query">SELECT * FROM pages WHERE path = '{{ path }}';<span class="res">&nbsp;→ 0 rows</span></code>
        <div class="row center wrap gap-8 mt-16">
          <a class="btn btn-primary" routerLink="/"><dm-icon name="home" /> Back to safety</a>
          <button type="button" class="btn btn-outline" (click)="palette.open.set(true)">
            <dm-icon name="search" /> Find a page
          </button>
        </div>
      </div>
    </div>
  `,
  styles: `
    .nf {
      min-height: 70vh;
      display: grid;
      place-items: center;
    }
    .nf-card {
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 10px;
      text-align: center;
      max-width: 520px;
      overflow: hidden;
    }
    .art {
      position: relative;
      display: grid;
      place-items: center;
      width: 150px;
      height: 150px;
    }
    .gem {
      filter: drop-shadow(0 12px 30px rgba(var(--a-rgb), 0.6));
      animation: floaty 6s ease-in-out infinite;
    }
    .ring {
      position: absolute;
      border-radius: 50%;
      border: 1px dashed var(--border-strong);
      animation: spin 14s linear infinite;
    }
    .ring i {
      position: absolute;
      top: -4px;
      left: calc(50% - 4px);
      width: 8px;
      height: 8px;
      border-radius: 50%;
      background: var(--a1);
      box-shadow: 0 0 12px var(--a1);
    }
    .r1 {
      inset: 0;
    }
    .r2 {
      inset: 26px;
      border-style: solid;
      border-color: rgba(var(--a-rgb), 0.25);
      animation-duration: 9s;
      animation-direction: reverse;
    }
    .r2 i {
      background: var(--a2);
      box-shadow: 0 0 12px var(--a2);
    }
    .big {
      position: relative;
      font-family: var(--font-display);
      font-size: 6.2rem;
      font-weight: 700;
      letter-spacing: -0.06em;
      line-height: 1;
      background: var(--grad);
      -webkit-background-clip: text;
      background-clip: text;
      color: transparent;
    }
    /* now and then the number glitches: two coloured copies jump sideways for a moment */
    .big::before,
    .big::after {
      content: attr(data-text);
      position: absolute;
      inset: 0;
      opacity: 0;
      -webkit-background-clip: initial;
      background: none;
    }
    .big::before {
      color: var(--a1);
      animation: glitch-a 4s steps(1) infinite;
    }
    .big::after {
      color: var(--a2);
      animation: glitch-b 4s steps(1) infinite;
    }
    @keyframes glitch-a {
      0%,
      86%,
      100% {
        opacity: 0;
        transform: none;
        clip-path: inset(0);
      }
      88% {
        opacity: 0.8;
        transform: translate(-4px, 1px);
        clip-path: inset(10% 0 55% 0);
      }
      91% {
        opacity: 0.8;
        transform: translate(3px, -1px);
        clip-path: inset(60% 0 8% 0);
      }
    }
    @keyframes glitch-b {
      0%,
      87%,
      100% {
        opacity: 0;
        transform: none;
        clip-path: inset(0);
      }
      89% {
        opacity: 0.7;
        transform: translate(4px, -1px);
        clip-path: inset(35% 0 30% 0);
      }
      92% {
        opacity: 0.7;
        transform: translate(-3px, 2px);
        clip-path: inset(5% 0 70% 0);
      }
    }
    h2 {
      font-size: 1.5rem;
    }
    .query {
      max-width: 100%;
      padding: 8px 12px;
      border-radius: 10px;
      background: var(--code-bg);
      color: #c4b5fd;
      font-size: 0.8rem;
      overflow-wrap: anywhere;
    }
    .res {
      color: #fb7185;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class NotFoundPage {
  protected readonly palette = inject(PaletteService);
  /** The address that matched nothing, written as an SQL string. */
  protected readonly path = (typeof location !== 'undefined' ? location.pathname : '').replace(/'/g, "''");
}
