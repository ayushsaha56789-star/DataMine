import { ApplicationConfig, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideHttpClient, withFetch, withInterceptors } from '@angular/common/http';
import {
  provideRouter,
  TitleStrategy,
  withComponentInputBinding,
  withInMemoryScrolling,
  withViewTransitions,
} from '@angular/router';
import { backendInterceptors } from '../environments/backend';
import { routes } from './app.routes';
import { authInterceptor } from './core/http';
import { UnreadTitleStrategy } from './core/title';

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(
      routes,
      withComponentInputBinding(),
      withViewTransitions(),
      withInMemoryScrolling({ scrollPositionRestoration: 'top' }),
    ),
    // backendInterceptors is empty for the real backend; demo builds add the in-browser fake backend.
    provideHttpClient(withFetch(), withInterceptors([authInterceptor, ...backendInterceptors])),
    // page titles carry the number of unread messages
    { provide: TitleStrategy, useExisting: UnreadTitleStrategy },
  ],
};
