import { HttpErrorResponse, HttpInterceptorFn, HttpRequest } from '@angular/common/http';
import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { catchError, switchMap, throwError } from 'rxjs';
import { environment } from '../../environments/environment';
import { AuthService, SESSION_PATHS, SILENT, sessionHasEnded } from './auth.service';
import { problemMessage, traceReference } from './format';
import { ToastService } from './ui.services';

/**
 * Adds the token to the API's requests and turns HTTP failures into friendly toasts. A request refused with 401 (its
 * token expired, or the gateway refused it after a change to its user) is sent again once with a renewed token; when
 * the session itself has ended, back to the sign-in page.
 */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const toast = inject(ToastService);

  const isApi = req.url.startsWith(environment.apiBase);
  const bySession = isApi && SESSION_PATHS.includes(apiPath(req));
  const send = (token: string | null) =>
    next(token && isApi && !bySession ? req.clone({ setHeaders: { Authorization: `Bearer ${token}` } }) : req);

  const sentWith = auth.token();
  return send(sentWith).pipe(
    catchError((err: unknown) => {
      if (!(err instanceof HttpErrorResponse) || err.status !== 401 || !isApi || bySession || !sentWith) {
        return throwError(() => err);
      }
      return auth.renew().pipe(
        catchError((renewal: unknown) => {
          // ended: this request's 401 stands; otherwise the renewal's own failure says more ("cannot reach")
          if (sessionHasEnded(renewal)) auth.sessionEnded();
          return throwError(() => (sessionHasEnded(renewal) ? err : renewal));
        }),
        switchMap((token) => send(token)),
      );
    }),
    catchError((err: unknown) => {
      if (err instanceof HttpErrorResponse && isApi) {
        const quiet = req.context.get(SILENT);
        if (err.status === 401) {
          if (!bySession) auth.sessionEnded();
        } else if (!quiet) {
          if (err.status === 0) {
            toast.error('Cannot reach DataMine', 'Is the API gateway running on http://localhost:8080?');
          } else if (err.status === 403 && problemMessage(err, '').startsWith(CHOOSE_FIRST)) {
            auth.passwordChangeRequired();
          } else if (err.status === 403) {
            toast.error('Not allowed', problemMessage(err, 'You do not have permission for this action.'));
          } else if (err.status === 429) {
            toast.warn('Slow down', problemMessage(err, 'Too many requests. Wait a moment before trying again.'));
          } else if (err.status >= 500) {
            toast.error('Server error', problemMessage(err), traceReference(err));
          } else if (err.status === 400 && hasFieldErrors(err)) {
            // Forms show field errors next to the fields; a toast would only repeat them.
          } else {
            toast.warn(err.status === 404 ? 'Not found' : 'Check that', problemMessage(err));
          }
        }
      }
      return throwError(() => err);
    }),
  );
};

/** How every service starts its answer to a sign-in that must choose a new password first. */
export const CHOOSE_FIRST = 'Choose a new password first';

/** The request's path under the API ("/auth/login"), without its query. */
function apiPath(req: HttpRequest<unknown>): string {
  return req.url.slice(environment.apiBase.length).split('?')[0];
}

function hasFieldErrors(err: HttpErrorResponse): boolean {
  const body = err.error as { errors?: Record<string, string> } | null;
  return !!body && typeof body === 'object' && !!body.errors && Object.keys(body.errors).length > 0;
}

export const authGuard: CanActivateFn = (_route, state) => {
  const auth = inject(AuthService);
  const router = inject(Router);
  if (auth.isAuthenticated()) return true;
  return router.createUrlTree(['/login'], {
    queryParams: state.url && state.url !== '/' ? { returnUrl: state.url } : undefined,
  });
};

/** Until the password is the user's own, the change-password page only. */
export const ownPasswordGuard: CanActivateFn = (_route, state) => {
  const auth = inject(AuthService);
  if (!auth.user()?.mustChangePassword) return true;
  return inject(Router).createUrlTree(['/change-password'], {
    queryParams: state.url && state.url !== '/' ? { returnUrl: state.url } : undefined,
  });
};

/** The change-password page is for a sign-in that must choose a new password; anyone else changes it on Profile. */
export const passwordToChooseGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  return auth.user()?.mustChangePassword ? true : inject(Router).createUrlTree(['/profile']);
};

export const guestGuard: CanActivateFn = () => {
  const auth = inject(AuthService);
  const router = inject(Router);
  return auth.isAuthenticated() ? router.createUrlTree(['/']) : true;
};

/** Ordered list of landing pages; the first one the user may see wins. */
export const LANDING: { path: string; perm: string | null }[] = [
  { path: '/', perm: 'DASHBOARD_VIEW' },
  { path: '/migrations', perm: 'MIGRATION_READ' },
  { path: '/connections', perm: 'CONNECTION_READ' },
  { path: '/schema-sync', perm: 'SCHEMA_READ' },
  { path: '/admin/users', perm: 'USER_MANAGE' },
  { path: '/profile', perm: null },
];

export function permissionGuard(...codes: string[]): CanActivateFn {
  return () => {
    const auth = inject(AuthService);
    const router = inject(Router);
    const toast = inject(ToastService);
    if (auth.can(codes)) return true;
    const fallback = LANDING.find((l) => auth.can(l.perm) && l.perm !== codes[0]) ?? LANDING[LANDING.length - 1];
    if (router.navigated) toast.warn('No access', 'Your role does not include that page.');
    return router.createUrlTree([fallback.path]);
  };
}
