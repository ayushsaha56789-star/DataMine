import { HttpClient, HttpContext, HttpContextToken, HttpErrorResponse } from '@angular/common/http';
import { computed, DestroyRef, effect, inject, Injectable, signal, untracked } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, catchError, finalize, firstValueFrom, map, of, shareReplay, switchMap, tap } from 'rxjs';
import { environment } from '../../environments/environment';
import { LoginResponse, ProfileUpdate, ThemeMode, UserProfile } from './models';
import { ThemeService } from './theme.service';
import { ToastService } from './ui.services';

/** Mark a request so the error interceptor does not raise a toast for it. */
export const SILENT = new HttpContextToken<boolean>(() => false);
export const silent = () => new HttpContext().set(SILENT, true);

/** The API paths that go by the session cookie instead of a token: signing in, renewing and signing out. */
export const SESSION_PATHS: readonly string[] = ['/auth/login', '/auth/refresh', '/auth/logout'];

/** Set while this browser has a session, so a reload knows to ask for a token (no secret: that is in the cookie). */
const SIGNED_IN_KEY = 'dm.signedIn';
/** Where DataMine 1.1 kept the token itself; 1.2 keeps it in memory only. */
const OLD_KEYS = ['dm.token', 'dm.user', 'dm.expiresAt'];
/** A token is renewed this long before it expires. */
const RENEW_EARLY_MS = 60_000;
/** A renewal that failed for another reason than an ended session is tried again after this. */
const RETRY_MS = 15_000;
/** The tabs of this browser tell each other when one signs out. */
const CHANNEL = 'dm.auth';
const SIGNED_OUT = 'signed-out';

/** The answer to a renewal when the session has ended (signed out, ended elsewhere, too old). */
export const sessionHasEnded = (err: unknown) => err instanceof HttpErrorResponse && err.status === 401;

/**
 * The signed-in person and their access token. The token lives in this page's memory only and lasts 15 minutes:
 * the session cookie (HttpOnly, sent to /api/auth only) gets the next one a minute before it expires, when a request
 * finds it refused, and when the page loads, which is how a reload keeps you signed in. Signing out ends the session
 * on the server and in every tab.
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly theme = inject(ThemeService);
  private readonly toast = inject(ToastService);
  private readonly api = environment.apiBase;
  private readonly channel = typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel(CHANNEL);

  readonly token = signal<string | null>(null);
  readonly user = signal<UserProfile | null>(null);
  readonly isAuthenticated = computed(() => !!this.token() && !!this.user());
  readonly permissions = computed(() => new Set(this.user()?.permissions ?? []));
  readonly firstName = computed(() => {
    const u = this.user();
    return (u?.fullName || u?.username || 'there').split(' ')[0];
  });

  /** The renewal on its way: every request that needs one waits for the same. */
  private renewal: Observable<string> | null = null;
  /**
   * The password of a sign-in that must choose a new one, so the change page need not ask for it again. Kept in
   * memory until that page takes it, and forgotten on signing out.
   */
  private givenPassword: string | null = null;
  /** Counts sign-outs, so a renewal that answers after one is not taken. */
  private epoch = 0;
  private renewTimer: ReturnType<typeof setTimeout> | null = null;
  private syncTimer: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    for (const key of OLD_KEYS) localStorage.removeItem(key);

    this.channel?.addEventListener('message', (e: MessageEvent) => {
      if (e.data !== SIGNED_OUT || !this.token()) return;
      this.forget();
      this.toast.info('Signed out', 'You signed out in another tab.');
      this.toLogin();
    });
    inject(DestroyRef).onDestroy(() => {
      this.channel?.close();
      this.stopTimers();
    });

    // Keep theme/accent choices in sync with the user profile (debounced).
    effect(() => {
      const mode = this.theme.mode();
      const accent = this.theme.accent();
      untracked(() => this.queuePreferenceSync(mode, accent));
    });
  }

  can(code: string | readonly string[] | null | undefined): boolean {
    if (!code || (Array.isArray(code) && code.length === 0)) return true;
    const set = this.permissions();
    return typeof code === 'string' ? set.has(code) : code.some((c) => set.has(c));
  }

  /** When the page loads: a session this browser still has gives a token. Resolves either way. */
  restore(): Promise<void> {
    if (!localStorage.getItem(SIGNED_IN_KEY)) return Promise.resolve();
    return firstValueFrom(
      this.renew().pipe(
        map(() => undefined),
        catchError((err: unknown) => {
          if (sessionHasEnded(err)) localStorage.removeItem(SIGNED_IN_KEY);
          return of(undefined);
        }),
      ),
    );
  }

  login(username: string, password: string): Observable<UserProfile> {
    return this.http
      .post<LoginResponse>(
        `${this.api}/auth/login`,
        { username, password },
        { context: silent(), withCredentials: true },
      )
      .pipe(
        tap((res) => {
          this.accept(res);
          this.givenPassword = res.user.mustChangePassword ? password : null;
          this.theme.applyFromProfile(res.user);
        }),
        map((res) => res.user),
      );
  }

  /** The password just signed in with, once, when it must be replaced (for the change page). */
  takeGivenPassword(): string | null {
    const given = this.givenPassword;
    this.givenPassword = null;
    return given;
  }

  /**
   * The API says the password must be replaced first (an administrator set it while this page was open): the change
   * page, and back here afterwards.
   */
  passwordChangeRequired(): void {
    const u = this.user();
    if (!u || !this.token()) return;
    if (!u.mustChangePassword) this.user.set({ ...u, mustChangePassword: true });
    const url = this.router.url;
    if (url.startsWith('/change-password')) return;
    this.router.navigate(['/change-password'], {
      queryParams: url && url !== '/' && !url.startsWith('/login') ? { returnUrl: url } : undefined,
    });
  }

  /**
   * The next token, from the session cookie; it comes with the profile as it is now, so changed permissions show at
   * once. Fails with 401 when the session has ended ({@link sessionHasEnded}), and with any other error when DataMine
   * cannot say.
   */
  renew(): Observable<string> {
    if (!this.renewal) {
      const epoch = this.epoch;
      this.renewal = this.http
        .post<LoginResponse>(`${this.api}/auth/refresh`, null, { context: silent(), withCredentials: true })
        .pipe(
          tap((res) => {
            if (epoch === this.epoch) this.accept(res);
          }),
          map((res) => res.accessToken),
          finalize(() => (this.renewal = null)),
          shareReplay({ bufferSize: 1, refCount: false }),
        );
    }
    return this.renewal;
  }

  /** The session ended on the server: back to the sign-in page, once however many requests find out. */
  sessionEnded(): void {
    if (!this.token()) return;
    this.forget();
    this.toast.warn('Session ended', 'Please sign in again.');
    this.toLogin();
  }

  /** Re-read the profile (permissions may have changed since the last login). */
  refreshProfile(): void {
    if (!this.token()) return;
    this.http.get<UserProfile>(`${this.api}/auth/me`, { context: silent() }).subscribe({
      next: (u) => this.user.set(u),
      error: () => undefined,
    });
  }

  updateProfile(update: ProfileUpdate): Observable<UserProfile> {
    return this.http.put<UserProfile>(`${this.api}/auth/me`, update).pipe(tap((u) => this.user.set(u)));
  }

  /**
   * Other sessions end, and this one's token is too old from now on: the next one is fetched before this completes,
   * and with it the profile, which no longer asks for a new password.
   */
  changePassword(currentPassword: string, newPassword: string): Observable<void> {
    return this.http.post<void>(`${this.api}/auth/change-password`, { currentPassword, newPassword }).pipe(
      switchMap(() =>
        this.renew().pipe(
          map(() => undefined),
          // the next request renews again if this one could not
          catchError(() => of(undefined)),
        ),
      ),
    );
  }

  /** Signs out: the session ends on the server, and in every tab of this browser. */
  logout(navigate = true): void {
    this.http
      .post<void>(`${this.api}/auth/logout`, null, { context: silent(), withCredentials: true })
      .subscribe({ error: () => undefined });
    this.channel?.postMessage(SIGNED_OUT);
    this.forget();
    if (navigate) this.toLogin();
  }

  private accept(res: LoginResponse): void {
    localStorage.setItem(SIGNED_IN_KEY, '1');
    this.token.set(res.accessToken);
    this.user.set(res.user);
    this.scheduleRenewal(res.expiresIn * 1000);
  }

  private forget(): void {
    this.epoch++;
    this.givenPassword = null;
    localStorage.removeItem(SIGNED_IN_KEY);
    this.token.set(null);
    this.user.set(null);
    this.stopTimers();
  }

  private toLogin(): void {
    const url = this.router.url;
    this.router.navigate(['/login'], {
      queryParams: url && url !== '/' && !url.startsWith('/login') ? { returnUrl: url } : undefined,
    });
  }

  /**
   * A minute before the token expires. A token that ends with its session (24 hours after signing in) is not renewed
   * early: its renewal finds the session ended.
   */
  private scheduleRenewal(lifetimeMs: number): void {
    if (this.renewTimer) clearTimeout(this.renewTimer);
    const delay = lifetimeMs > 2 * RENEW_EARLY_MS ? lifetimeMs - RENEW_EARLY_MS : lifetimeMs;
    this.renewTimer = setTimeout(() => this.renewInBackground(), Math.min(delay, 2 ** 31 - 1));
  }

  private renewInBackground(): void {
    this.renew().subscribe({
      error: (err: unknown) => {
        if (sessionHasEnded(err)) this.sessionEnded();
        else if (this.token()) this.renewTimer = setTimeout(() => this.renewInBackground(), RETRY_MS);
      },
    });
  }

  private stopTimers(): void {
    if (this.renewTimer) clearTimeout(this.renewTimer);
    if (this.syncTimer) clearTimeout(this.syncTimer);
    this.renewTimer = this.syncTimer = null;
  }

  private queuePreferenceSync(mode: ThemeMode, accent: string): void {
    const u = this.user();
    if (!this.token() || !u) return;
    if (u.theme === mode && u.accent === accent) return;
    if (this.syncTimer) clearTimeout(this.syncTimer);
    this.syncTimer = setTimeout(() => {
      const cur = this.user();
      if (!cur) return;
      this.http
        .put<UserProfile>(
          `${this.api}/auth/me`,
          { fullName: cur.fullName, email: cur.email, theme: mode, accent } satisfies ProfileUpdate,
          { context: silent() },
        )
        .subscribe({ next: (saved) => this.user.set(saved), error: () => undefined });
    }, 900);
  }
}
