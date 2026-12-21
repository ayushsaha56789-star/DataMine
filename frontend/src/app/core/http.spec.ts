import { HttpClient, HttpErrorResponse, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { ActivatedRouteSnapshot, provideRouter, Router, RouterStateSnapshot, UrlTree } from '@angular/router';
import { profile, signInWith, tokenFor } from '../../testing/profiles';
import { UserProfile } from './models';
import { AuthService, silent } from './auth.service';
import {
  authGuard,
  authInterceptor,
  guestGuard,
  ownPasswordGuard,
  passwordToChooseGuard,
  permissionGuard,
} from './http';
import { ToastService } from './ui.services';

describe('the sign-in interceptor', () => {
  let http: HttpClient;
  let backend: HttpTestingController;
  let toast: ToastService;

  const start = (signedIn = true) => {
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
    if (signedIn) signInWith(backend, profile('maya'));
  };

  const refused = { detail: 'Your session has expired or is not valid. Please sign in again.' };
  const ended = { detail: 'Your session has ended. Please sign in again.' };

  /** Sends a request that fails with this status and body; the caller still gets the error. */
  const failing = (status: number, body: object | string | null = null, quiet = false) => {
    let error: HttpErrorResponse | undefined;
    http.get('/api/things', quiet ? { context: silent() } : {}).subscribe({ error: (e) => (error = e) });
    backend.expectOne('/api/things').flush(body, { status, statusText: 'Failed' });
    expect(error?.status).toBe(status);
  };

  afterEach(() => backend.verify());

  it('sends the token with the API’s requests only, and never with signing in, renewing or signing out', () => {
    start();
    http.get('/api/migrations').subscribe();
    http.get('/api/auth/me').subscribe();
    http.get('https://hooks.example.com/api/x').subscribe();
    expect(backend.expectOne('/api/migrations').request.headers.get('Authorization')).toBe('Bearer token-of-maya');
    expect(backend.expectOne('/api/auth/me').request.headers.get('Authorization')).toBe('Bearer token-of-maya');
    expect(backend.expectOne('https://hooks.example.com/api/x').request.headers.has('Authorization')).toBe(false);
    for (const path of ['/api/auth/login', '/api/auth/refresh', '/api/auth/logout']) {
      http.post(path, {}).subscribe({ error: () => undefined });
      expect(backend.expectOne(path).request.headers.has('Authorization')).toBe(false);
    }
  });

  it('sends no token for someone not signed in', () => {
    start(false);
    http.get('/api/migrations').subscribe();
    expect(backend.expectOne('/api/migrations').request.headers.has('Authorization')).toBe(false);
  });

  it('renews a refused token once and sends the request again', () => {
    start();
    let answer: unknown;
    http.get('/api/things').subscribe((a) => (answer = a));
    backend.expectOne('/api/things').flush(refused, { status: 401, statusText: 'Unauthorized' });
    backend.expectOne('/api/auth/refresh').flush(tokenFor(profile('maya'), 900, 'renewed'));
    const again = backend.expectOne('/api/things');
    expect(again.request.headers.get('Authorization')).toBe('Bearer renewed');
    again.flush({ ok: true });

    expect(answer).toEqual({ ok: true });
    expect(toast.warn).not.toHaveBeenCalled();
    expect(TestBed.inject(AuthService).isAuthenticated()).toBe(true);
  });

  it('renews once for every request that was refused at the same time', () => {
    start();
    const answers: unknown[] = [];
    for (const path of ['/api/a', '/api/b', '/api/c']) http.get(path).subscribe((a) => answers.push(a));
    for (const path of ['/api/a', '/api/b', '/api/c']) {
      backend.expectOne(path).flush(refused, { status: 401, statusText: 'Unauthorized' });
    }
    backend.expectOne('/api/auth/refresh').flush(tokenFor(profile('maya'), 900, 'renewed'));
    for (const path of ['/api/a', '/api/b', '/api/c']) backend.expectOne(path).flush(path);
    expect(answers).toEqual(['/api/a', '/api/b', '/api/c']);
  });

  it('goes back to the sign-in page, once, when the session has ended', () => {
    start();
    const errors: number[] = [];
    for (const path of ['/api/a', '/api/b']) http.get(path).subscribe({ error: (e) => errors.push(e.status) });
    for (const path of ['/api/a', '/api/b']) {
      backend.expectOne(path).flush(refused, { status: 401, statusText: 'Unauthorized' });
    }
    backend.expectOne('/api/auth/refresh').flush(ended, { status: 401, statusText: 'Unauthorized' });

    expect(errors).toEqual([401, 401]);
    expect(TestBed.inject(AuthService).isAuthenticated()).toBe(false);
    expect(toast.warn).toHaveBeenCalledTimes(1);
    expect(toast.warn).toHaveBeenCalledWith('Session ended', 'Please sign in again.');
    expect(TestBed.inject(Router).navigate).toHaveBeenCalledTimes(1);
  });

  it('says so when the renewal cannot reach DataMine, and stays signed in', () => {
    start();
    let error: HttpErrorResponse | undefined;
    http.get('/api/things').subscribe({ error: (e) => (error = e) });
    backend.expectOne('/api/things').flush(refused, { status: 401, statusText: 'Unauthorized' });
    backend.expectOne('/api/auth/refresh').error(new ProgressEvent('error'));

    expect(error?.status).toBe(0);
    expect(toast.error).toHaveBeenCalledWith('Cannot reach DataMine', expect.stringContaining('API gateway'));
    expect(TestBed.inject(AuthService).isAuthenticated()).toBe(true);
  });

  it('leaves a failed sign-in to the sign-in page', () => {
    start(false);
    let error: HttpErrorResponse | undefined;
    http.post('/api/auth/login', {}).subscribe({ error: (e) => (error = e) });
    backend
      .expectOne('/api/auth/login')
      .flush({ detail: 'Invalid username or password' }, { status: 401, statusText: 'No' });
    expect(error?.status).toBe(401);
    backend.expectNone('/api/auth/refresh');
    expect(toast.warn).not.toHaveBeenCalled();
    expect(TestBed.inject(Router).navigate).not.toHaveBeenCalled();
  });

  it('turns failures into a message that says what happened', () => {
    start();
    failing(0);
    expect(toast.error).toHaveBeenLastCalledWith('Cannot reach DataMine', expect.stringContaining('API gateway'));
    failing(403, { title: 'Forbidden', detail: 'Only administrators may do this' });
    expect(toast.error).toHaveBeenLastCalledWith('Not allowed', 'Only administrators may do this');
    failing(500, { title: 'Internal Server Error', detail: 'The database did not answer' });
    expect(toast.error).toHaveBeenLastCalledWith('Server error', 'The database did not answer', null);
    // with its reference: the trace id an administrator looks the request up by
    const trace = '4bf92f3577b34da6a3ce929d0e0e4736';
    failing(502, { title: 'Bad Gateway', detail: 'connection-service did not answer', traceId: trace });
    expect(toast.error).toHaveBeenLastCalledWith('Server error', 'connection-service did not answer', trace);
    failing(404, { title: 'Not Found', detail: 'Migration 9 does not exist' });
    expect(toast.warn).toHaveBeenLastCalledWith('Not found', 'Migration 9 does not exist');
    failing(409, { title: 'Conflict', detail: 'It is running' });
    expect(toast.warn).toHaveBeenLastCalledWith('Check that', 'It is running');
  });

  it('asks to slow down when DataMine says it is too often', () => {
    start();
    failing(429, { title: 'Too Many Requests', detail: 'Too many requests. Wait 12 seconds before trying again.' });
    expect(toast.warn).toHaveBeenLastCalledWith('Slow down', 'Too many requests. Wait 12 seconds before trying again.');
  });

  it('sends a sign-in that must choose a new password to that page, and back afterwards', () => {
    start();
    failing(403, {
      title: 'Forbidden',
      detail: 'Choose a new password first: until then, your sign-in works only for changing the password.',
    });
    expect(toast.error).not.toHaveBeenCalled();
    expect(TestBed.inject(AuthService).user()?.mustChangePassword).toBe(true);
    expect(TestBed.inject(Router).navigate).toHaveBeenCalledWith(['/change-password'], { queryParams: undefined });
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

  const start = (permissions: string[] | null, more: Partial<UserProfile> = {}) => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])] });
    if (permissions) signInWith(TestBed.inject(HttpTestingController), profile('maya', permissions, more));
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

  it('keeps a sign-in that must choose a new password on that page until it has', () => {
    start(['MIGRATION_READ'], { mustChangePassword: true });
    expect(path(run(() => ownPasswordGuard(route, state('/migrations/7'))))).toBe(
      '/change-password?returnUrl=%2Fmigrations%2F7',
    );
    expect(path(run(() => ownPasswordGuard(route, state('/'))))).toBe('/change-password');
    expect(run(() => passwordToChooseGuard(route, state('/change-password')))).toBe(true);
  });

  it('lets everyone else past, and changes their password on the profile', () => {
    start(['MIGRATION_READ']);
    expect(run(() => ownPasswordGuard(route, state('/migrations')))).toBe(true);
    expect(path(run(() => passwordToChooseGuard(route, state('/change-password'))))).toBe('/profile');
  });

  it('falls back to the profile, which everyone may see', () => {
    start(['QUERY_RUN']);
    expect(path(run(() => permissionGuard('DASHBOARD_VIEW')(route, state('/'))))).toBe('/profile');
  });
});
