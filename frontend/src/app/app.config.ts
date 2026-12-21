import {
  ApplicationConfig,
  DOCUMENT,
  inject,
  provideAppInitializer,
  provideBrowserGlobalErrorListeners,
} from '@angular/core';
import { provideHttpClient, withFetch, withInterceptors } from '@angular/common/http';
import {
  ActivatedRouteSnapshot,
  provideRouter,
  TitleStrategy,
  withComponentInputBinding,
  withInMemoryScrolling,
  withViewTransitions,
} from '@angular/router';
import { backendInterceptors } from '../environments/backend';
import { routes } from './app.routes';
import { AuthService } from './core/auth.service';
import { authInterceptor } from './core/http';
import { UnreadTitleStrategy } from './core/title';

/** The path of the page a router state shows ("migrations/42"), without its query; null before the first page. */
function pagePath(root: ActivatedRouteSnapshot): string | null {
  let route = root;
  while (route.firstChild) route = route.firstChild;
  return route === root ? null : route.pathFromRoot.flatMap((r) => r.url.map((u) => u.path)).join('/');
}

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(
      routes,
      withComponentInputBinding(),
      withViewTransitions({
        // Only a new page cross-fades. A change of the query alone (a filter, the explorer's place) keeps the page:
        // its transition runs without animation (styles/_base.scss), so the page does not fade out and in again
        // and miss clicks while it does. (skipTransition() would also save the snapshots, but the router logs
        // every skipped transition as an error in development builds.)
        onViewTransitionCreated: ({ transition, from, to }) => {
          const path = pagePath(from);
          if (path === null || path !== pagePath(to)) return;
          const root = inject(DOCUMENT).documentElement;
          root.classList.add('vt-same-page');
          const done = () => root.classList.remove('vt-same-page');
          transition.finished.then(done, done);
        },
      }),
      withInMemoryScrolling({ scrollPositionRestoration: 'top' }),
    ),
    // backendInterceptors is empty for the real backend; demo builds add the in-browser fake backend.
    provideHttpClient(withFetch(), withInterceptors([authInterceptor, ...backendInterceptors])),
    // a reload keeps you signed in: the session cookie gets a token before the first page opens
    provideAppInitializer(() => inject(AuthService).restore()),
    // page titles carry the number of unread messages
    { provide: TitleStrategy, useExisting: UnreadTitleStrategy },
  ],
};
