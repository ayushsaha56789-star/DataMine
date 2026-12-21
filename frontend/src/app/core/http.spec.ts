import { HttpClient, HttpErrorResponse, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ActivatedRouteSnapshot, provideRouter, Router, RouterStateSnapshot, UrlTree } from '@angular/router';
import { profile, remember } from '../../testing/profiles';
import { AuthService, silent } from './auth.service';
import { authGuard, authInterceptor, guestGuard, permissionGuard } from './http';
import { ToastService } from './ui.services';

describe('the sign-in interceptor', () => {
  let http: HttpClient;
  let backend: HttpTestingController;
  let toast: ToastService;

  const start = (signedIn = true) => {
    if (signedIn) remember(profile('maya'));
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([authInterceptor])),
        provideHttpClientTesting(),
        provideRouter([]),
      ],
    });
    http = TestBed.inject(HttpClient);
    backend = TestBed.inject(HttpTestingController);
    toast = TestBed.inject(ToastService);
    vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    for (const kind of ['success', 'error', 'warn', 'info'] as const) vi.spyOn(toast, kind);
  };

  /** Sends a request that fails with this status and body; the caller still gets the error. */
  const failing = (status: number, body: object | string | null = null, quiet = false) => {
    let error: HttpErrorResponse | undefined;
    http.get('/api/things', quiet ? { context: silent() } : {}).subscribe({ error: (e) => (error = e) });
    backend.expectOne('/api/things').flush(body, { status, statusText: 'Failed' });
    expect(error?.status).toBe(status);
  };

  afterEach(() => backend.verify());

  it('sends the token with the API’s requests only', () => {
    start();
    http.get('/api/migrations').subscribe();
    http.post('/api/auth/login', {}).subscribe();
    http.get('https://hooks.example.com/api/x').subscribe();
    expect(backend.expectOne('/api/migrations').request.headers.get('Authorization')).toBe('Bearer token-of-maya');
    expect(backend.expectOne('/api/auth/login').request.headers.has('Authorization')).toBe(false);
    expect(backend.expectOne('https://hooks.example.com/api/x').request.headers.has('Authorization')).toBe(false);
  });

  it('sends no token for someone not signed in', () => {
    start(false);
    http.get('/api/migrations').subscribe();
    expect(backend.expectOne('/api/migrations').request.headers.has('Authorization')).toBe(false);
  });

  it('signs out when the server no longer accepts the token', () => {
    start();
    failing(401);
    expect(TestBed.inject(AuthService).isAuthenticated()).toBe(false);
    expect(toast.warn).toHaveBeenCalledWith('Session expired', 'Please sign in again.');
  });

  it('turns failures into a message that says what happened', () => {
    start();
    failing(0);
    expect(toast.error).toHaveBeenLastCalledWith('Cannot reach DataMine', expect.stringContaining('API gateway'));
    failing(403, { title: 'Forbidden', detail: 'Only administrators may do this' });
    expect(toast.error).toHaveBeenLastCalledWith('Not allowed', 'Only administrators may do this');
    failing(500, { title: 'Internal Server Error', detail: 'The database did not answer' });
    expect(toast.error).toHaveBeenLastCalledWith('Server error', 'The database did not answer');
    failing(404, { title: 'Not Found', detail: 'Migration 9 does not exist' });
    expect(toast.warn).toHaveBeenLastCalledWith('Not found', 'Migration 9 does not exist');
    failing(409, { title: 'Conflict', detail: 'It is running' });
    expect(toast.warn).toHaveBeenLastCalledWith('Check that', 'It is running');
  });

  it('leaves field errors to the form, and quiet requests to their caller', () => {
    start();
    failing(400, { title: 'Bad Request', errors: { name: 'Required' } });
    failing(500, { detail: 'Boom' }, true);
    expect(toast.error).not.toHaveBeenCalled();
    expect(toast.warn).not.toHaveBeenCalled();
  });
});

describe('the page guards', () => {
  const state = (url: string) => ({ url }) as RouterStateSnapshot;
  const route = {} as ActivatedRouteSnapshot;
  const run = <T>(guard: () => T) => TestBed.runInInjectionContext(guard);
  const path = (result: unknown) => TestBed.inject(Router).serializeUrl(result as UrlTree);

  const start = (permissions: string[] | null) => {
    if (permissions) remember(profile('maya', permissions));
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])] });
  };

  it('sends someone not signed in to the sign-in page, and back afterwards', () => {
    start(null);
    expect(path(run(() => authGuard(route, state('/migrations/7'))))).toBe('/login?returnUrl=%2Fmigrations%2F7');
    expect(path(run(() => authGuard(route, state('/'))))).toBe('/login');
    expect(run(() => guestGuard(route, state('/login')))).toBe(true);
  });

  it('lets a signed-in person in, and away from the sign-in page', () => {
    start([]);
    expect(run(() => authGuard(route, state('/migrations')))).toBe(true);
    expect(path(run(() => guestGuard(route, state('/login'))))).toBe('/');
  });

  it('sends someone without the permission to the first page they may see', () => {
    start(['MIGRATION_READ', 'CONNECTION_READ']);
    expect(run(() => permissionGuard('MIGRATION_READ')(route, state('/migrations')))).toBe(true);
    expect(path(run(() => permissionGuard('USER_MANAGE')(route, state('/admin/users'))))).toBe('/migrations');
    // several permissions: any one of them will do
    expect(run(() => permissionGuard('USER_MANAGE', 'CONNECTION_READ')(route, state('/connections')))).toBe(true);
    expect(path(run(() => permissionGuard('DASHBOARD_VIEW')(route, state('/'))))).toBe('/migrations');
  });

  it('falls back to the profile, which everyone may see', () => {
    start(['QUERY_RUN']);
    expect(path(run(() => permissionGuard('DASHBOARD_VIEW')(route, state('/'))))).toBe('/profile');
  });
});
