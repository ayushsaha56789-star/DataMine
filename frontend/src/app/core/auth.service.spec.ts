import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { profile, signInWith, tokenFor } from '../../testing/profiles';
import { AuthService, SILENT } from './auth.service';
import { ThemeService } from './theme.service';
import { ToastService } from './ui.services';

describe('signing in', () => {
  let http: HttpTestingController;

  const start = () => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])] });
    http = TestBed.inject(HttpTestingController);
    return TestBed.inject(AuthService);
  };

  /** The renewal the service sends now, answered with this status (or a new token). */
  const renewal = () => {
    const req = http.expectOne('/api/auth/refresh');
    expect(req.request.method).toBe('POST');
    expect(req.request.withCredentials).toBe(true);
    expect(req.request.headers.has('Authorization')).toBe(false);
    return req;
  };

  afterEach(() => {
    http.verify();
    vi.useRealTimers();
  });

  it('keeps the token in memory only, and answers what the person may do', () => {
    localStorage.setItem('dm.token', 'left by DataMine 1.1');
    const auth = start();
    expect(localStorage.getItem('dm.token')).toBeNull();

    let user: string | undefined;
    auth.login('maya', 'Secret123').subscribe((u) => (user = u.username));
    const req = http.expectOne('/api/auth/login');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ username: 'maya', password: 'Secret123' });
    expect(req.request.context.get(SILENT)).toBe(true);
    expect(req.request.withCredentials).toBe(true); // the session cookie comes back with the answer
    req.flush(tokenFor(profile('maya', ['MIGRATION_READ', 'MIGRATION_RUN']), 900, 'abc'));

    expect(user).toBe('maya');
    expect(auth.isAuthenticated()).toBe(true);
    expect(auth.token()).toBe('abc');
    expect(auth.firstName()).toBe('Maya');
    expect(Object.values({ ...localStorage })).not.toContain('abc');
    expect(auth.can('MIGRATION_RUN')).toBe(true);
    expect(auth.can('USER_MANAGE')).toBe(false);
    expect(auth.can(['USER_MANAGE', 'MIGRATION_READ'])).toBe(true);
    expect(auth.can(null)).toBe(true);
    expect(auth.can([])).toBe(true);
  });

  it('finds the session again after a reload, with a new token from the session cookie', async () => {
    localStorage.setItem('dm.signedIn', '1');
    const auth = start();
    const restored = auth.restore();
    renewal().flush(tokenFor(profile('maya'), 900, 'fresh'));
    await restored;
    expect(auth.isAuthenticated()).toBe(true);
    expect(auth.token()).toBe('fresh');
  });

  it('asks nothing in a browser that never signed in, and forgets a session that ended', async () => {
    await start().restore();
    http.expectNone('/api/auth/refresh');

    localStorage.setItem('dm.signedIn', '1');
    const auth = TestBed.inject(AuthService);
    const restored = auth.restore();
    renewal().flush({ detail: 'Your session has ended. Please sign in again.' }, { status: 401, statusText: 'No' });
    await restored;
    expect(auth.isAuthenticated()).toBe(false);
    expect(localStorage.getItem('dm.signedIn')).toBeNull();
  });

  it('renews the token a minute before it expires, quietly', () => {
    vi.useFakeTimers();
    const auth = start();
    signInWith(http, profile('maya'), 900);

    vi.advanceTimersByTime(839_999);
    http.expectNone('/api/auth/refresh');
    vi.advanceTimersByTime(1);
    const req = renewal();
    expect(req.request.context.get(SILENT)).toBe(true);
    req.flush(tokenFor(profile('maya', ['QUERY_RUN']), 900, 'next'));
    expect(auth.token()).toBe('next');
    expect(auth.can('QUERY_RUN')).toBe(true); // the profile comes with it: changed permissions show at once

    vi.advanceTimersByTime(840_000);
    renewal().flush(tokenFor(profile('maya'), 900, 'after'));
    expect(auth.token()).toBe('after');
  });

  it('signs out when the session has ended, and comes back to the page afterwards', () => {
    vi.useFakeTimers();
    const auth = start();
    const router = TestBed.inject(Router);
    const toast = vi.spyOn(TestBed.inject(ToastService), 'warn');
    signInWith(http, profile('maya'), 900);
    vi.spyOn(router, 'url', 'get').mockReturnValue('/migrations/7');
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);

    vi.advanceTimersByTime(840_000);
    renewal().flush({ detail: 'Your session has ended.' }, { status: 401, statusText: 'No' });

    expect(auth.isAuthenticated()).toBe(false);
    expect(toast).toHaveBeenCalledWith('Session ended', 'Please sign in again.');
    expect(navigate).toHaveBeenCalledWith(['/login'], { queryParams: { returnUrl: '/migrations/7' } });
  });

  it('tries a renewal again when DataMine could not be reached, without signing out', () => {
    vi.useFakeTimers();
    const auth = start();
    signInWith(http, profile('maya'), 900);
    vi.advanceTimersByTime(840_000);
    renewal().error(new ProgressEvent('error'));
    expect(auth.isAuthenticated()).toBe(true);

    vi.advanceTimersByTime(15_000);
    renewal().flush(tokenFor(profile('maya'), 900, 'later'));
    expect(auth.token()).toBe('later');
  });

  it('does not renew early a token that ends with its session', () => {
    vi.useFakeTimers();
    start();
    vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    signInWith(http, profile('maya'), 30); // the session reaches its 24 hours in 30 seconds
    vi.advanceTimersByTime(29_999);
    http.expectNone('/api/auth/refresh');
    vi.advanceTimersByTime(1);
    renewal().flush({ detail: 'Your session has ended.' }, { status: 401, statusText: 'No' });
  });

  it('asks once however many want a new token at the same time', () => {
    const auth = start();
    signInWith(http, profile('maya'));
    const tokens: string[] = [];
    auth.renew().subscribe((t) => tokens.push(t));
    auth.renew().subscribe((t) => tokens.push(t));
    renewal().flush(tokenFor(profile('maya'), 900, 'shared'));
    expect(tokens).toEqual(['shared', 'shared']);
  });

  it('ends the session on the server when signing out, and takes no renewal that answers after', () => {
    const auth = start();
    signInWith(http, profile('maya'));
    auth.renew().subscribe({ error: () => undefined });
    vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

    auth.logout();
    const out = http.expectOne('/api/auth/logout');
    expect(out.request.method).toBe('POST');
    expect(out.request.withCredentials).toBe(true);
    expect(out.request.headers.has('Authorization')).toBe(false);
    out.flush(null, { status: 204, statusText: 'No Content' });

    renewal().flush(tokenFor(profile('maya'), 900, 'too late'));
    expect(auth.isAuthenticated()).toBe(false);
    expect(localStorage.getItem('dm.signedIn')).toBeNull();
  });

  it.runIf(typeof BroadcastChannel !== 'undefined')('signs out in every tab when one signs out', async () => {
    const auth = start();
    signInWith(http, profile('maya'));
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    const otherTab = new BroadcastChannel('dm.auth');
    try {
      const heard: unknown[] = [];
      otherTab.onmessage = (e) => heard.push(e.data);

      otherTab.postMessage('signed-out');
      await vi.waitUntil(() => !auth.isAuthenticated());
      expect(navigate).toHaveBeenCalled();

      signInWith(http, profile('maya'));
      auth.logout();
      http.expectOne('/api/auth/logout').flush(null);
      await vi.waitUntil(() => heard.length > 0);
      expect(heard).toEqual(['signed-out']);
    } finally {
      otherTab.close();
    }
  });

  it('fetches the next token at once after a new password', () => {
    const auth = start();
    signInWith(http, profile('maya'));
    auth.changePassword('Old@12345', 'New@12345').subscribe();
    http.expectOne('/api/auth/change-password').flush(null, { status: 204, statusText: 'No Content' });
    renewal().flush(tokenFor(profile('maya'), 900, 'after the change'));
    expect(auth.token()).toBe('after the change');
  });

  it('keeps the password of a sign-in that must choose a new one for the change page, once', () => {
    const auth = start();
    auth.login('priya', 'Given1234').subscribe();
    http.expectOne('/api/auth/login').flush(tokenFor(profile('priya', [], { mustChangePassword: true })));
    expect(auth.takeGivenPassword()).toBe('Given1234');
    expect(auth.takeGivenPassword()).toBeNull();

    // an ordinary sign-in keeps nothing
    auth.login('maya', 'Secret123').subscribe();
    http.expectOne('/api/auth/login').flush(tokenFor(profile('maya')));
    expect(auth.takeGivenPassword()).toBeNull();
  });

  it('finishes a new password once the next token is in, with the profile that no longer asks for one', () => {
    const auth = start();
    signInWith(http, profile('priya', [], { mustChangePassword: true }));
    let done = false;
    auth.changePassword('Given1234', 'Mine@12345').subscribe(() => (done = true));
    http.expectOne('/api/auth/change-password').flush(null, { status: 204, statusText: 'No Content' });
    expect(done).toBe(false);

    renewal().flush(tokenFor(profile('priya'), 900, 'own'));
    expect(done).toBe(true);
    expect(auth.token()).toBe('own');
    expect(auth.user()?.mustChangePassword).toBe(false);
  });

  it('saves a new theme or accent with the profile, once the choice settles', () => {
    vi.useFakeTimers();
    const auth = start();
    signInWith(http, profile('maya'));
    const theme = TestBed.inject(ThemeService);
    TestBed.tick();
    theme.setAccent('lime');
    TestBed.tick();
    theme.setAccent('mint');
    TestBed.tick();
    vi.advanceTimersByTime(899);
    http.expectNone('/api/auth/me');
    vi.advanceTimersByTime(1);
    const req = http.expectOne('/api/auth/me');
    expect(req.request.method).toBe('PUT');
    expect(req.request.body).toMatchObject({ theme: 'dark', accent: 'mint' });
    req.flush(profile('maya', [], { accent: 'mint' }));
    expect(auth.user()?.accent).toBe('mint');
  });
});
