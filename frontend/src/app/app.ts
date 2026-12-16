import { afterNextRender, ChangeDetectionStrategy, Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { installSpotlight } from './shared/spotlight';
import { ConfirmHost, ToastHost } from './shared/overlays';
import { Background } from './shared/ui';

/**
 * Root component: animated background, the routed page (login or the signed-in shell), toasts and dialogs.
 * Also switches on the pointer spotlight of cards for the whole app.
 */
@Component({
  selector: 'dm-root',
  imports: [RouterOutlet, Background, ToastHost, ConfirmHost],
  templateUrl: './app.html',
  styleUrl: './app.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class App {
  constructor() {
    afterNextRender(() => installSpotlight());
  }
}
