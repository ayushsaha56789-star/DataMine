import { ChangeDetectionStrategy, Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import { Icon } from '../shared/ui';

@Component({
  selector: 'dm-not-found',
  imports: [RouterLink, Icon],
  template: `
    <div class="page nf">
      <div class="card card-pad-lg nf-card">
        <div class="big grad-text">404</div>
        <h2>This page took a wrong JOIN.</h2>
        <p class="text-2">The address does not match any page in DataMine.</p>
        <a class="btn btn-primary mt-16" routerLink="/"><dm-icon name="home" /> Back to safety</a>
      </div>
    </div>
  `,
  styles: `
    .nf {
      min-height: 60vh;
      display: grid;
      place-items: center;
    }
    .nf-card {
      text-align: center;
      max-width: 460px;
    }
    .big {
      font-family: var(--font-display);
      font-size: 6rem;
      font-weight: 700;
      letter-spacing: -0.06em;
      line-height: 1;
      animation: floaty 6s ease-in-out infinite;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class NotFoundPage {}
