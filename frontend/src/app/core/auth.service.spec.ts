import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { profile, remember } from '../../testing/profiles';
import { AuthService, SILENT } from './auth.service';
import { ThemeService } from './theme.service';

describe('signing in', () => {
  let http: HttpTestingController;

  const start = () => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])] });
    http = TestBed.inject(HttpTestingController);
    return TestBed.inject(AuthService);
  };

  afterEach(() => {
    http.verify();
    vi.useRealTimers();
  });

  it('keeps the token and the profile, and answers what the person may do', () => {
    const auth = start();
    let user: string | undefined;
    auth.login('maya', 'Secret123').subscribe((u) => (user = u.username));
    const req = http.expectOne('/api/auth/login');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ username: 'maya', password: 'Secret123' });
    expect(req.request.context.get(SILENT)).toBe(true);
    req.flush({
      accessToken: 'abc',
      tokenType: 'Bearer',
      expiresIn: 3600,
      user: profile('maya', ['MIGRATION_READ', 'MIGRATION_RUN']),
    });

    expect(user).toBe('maya');
    expect(auth.isAuthenticated()).toBe(true);
    expect(auth.firstName()).toBe('Maya');
    expect(localStorage.getItem('dm.token')).toBe('abc');
    expect(auth.can('MIGRATION_RUN')).toBe(true);
    expect(auth.can('USER_MANAGE')).toBe(false);
    expect(auth.can(['USER_MANAGE', 'MIGRATION_READ'])).toBe(true);
    expect(auth.can(null)).toBe(true);
    expect(auth.can([])).toBe(true);
  });

  it('finds the person again after a reload, until the token expires', () => {
    remember(profile('maya'));
    expect(start().isAuthenticated()).toBe(true);
  });

  it('forgets a token that expired while the page was closed', () => {
    remember(profile('maya'), Date.now() - 1000);
    const auth = start();
    expect(auth.isAuthenticated()).toBe(false);
    expect(localStorage.getItem('dm.token')).toBeNull();
  });

  it('signs out when the token expires, and comes back to the page afterwards', () => {
    vi.useFakeTimers();
    remember(profile('maya'), Date.now() + 60_000);
    const auth = start();
    const router = TestBed.inject(Router);
    vi.spyOn(router, 'url', 'get').mockReturnValue('/migrations/7');
    const navigate = vi.spyOn(router, 'navigate').mockResolvedValue(true);
    vi.advanceTimersByTime(60_000);
    expect(auth.isAuthenticated()).toBe(false);
    expect(navigate).toHaveBeenCalledWith(['/login'], { queryParams: { returnUrl: '/migrations/7' } });
  });

  it('saves a new theme or accent with the profile, once the choice settles', () => {
    vi.useFakeTimers();
    remember(profile('maya'));
    const auth = start();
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
