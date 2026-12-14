import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { environment } from '../../environments/environment';
import { AuthService, SILENT } from './auth.service';
import { problemMessage } from './format';
import { ToastService } from './ui.services';

/** Adds the bearer token and turns HTTP failures into friendly toasts / logout. */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const toast = inject(ToastService);

  const token = auth.token();
  const isApi = req.url.startsWith(environment.apiBase);
  const isLogin = req.url.endsWith('/auth/login');
  if (token && isApi && !isLogin) {
    req = req.clone({ setHeaders: { Authorization: `Bearer ${token}` } });
  }

  return next(req).pipe(
    catchError((err: unknown) => {
      if (err instanceof HttpErrorResponse && isApi) {
        const quiet = req.context.get(SILENT);
        if (err.status === 401 && !isLogin) {
          if (auth.token()) toast.warn('Session expired', 'Please sign in again.');
          auth.logout();
        } else if (!quiet) {
          if (err.status === 0) {
            toast.error('Cannot reach DataMine', 'Is the API gateway running on http://localhost:8080?');
          } else if (err.status === 403) {
            toast.error('Not allowed', problemMessage(err, 'You do not have permission for this action.'));
          } else if (err.status >= 500) {
            toast.error('Server error', problemMessage(err));
          } else if (err.status === 400 && hasFieldErrors(err)) {
            // Forms show field errors next to the fields; a toast would only repeat them.
          } else if (err.status !== 401) {
            toast.warn(err.status === 404 ? 'Not found' : 'Check that', problemMessage(err));
          }
        }
      }
      return throwError(() => err);
    }),
  );
};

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
