import { HttpClient, HttpContext, HttpContextToken } from '@angular/common/http';
import { computed, effect, inject, Injectable, signal, untracked } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, map, tap } from 'rxjs';
import { environment } from '../../environments/environment';
import { LoginResponse, ProfileUpdate, ThemeMode, UserProfile } from './models';
import { ThemeService } from './theme.service';

/** Mark a request so the error interceptor does not raise a toast for it. */
export const SILENT = new HttpContextToken<boolean>(() => false);
export const silent = () => new HttpContext().set(SILENT, true);

const TOKEN_KEY = 'dm.token';
const USER_KEY = 'dm.user';
const EXPIRES_KEY = 'dm.expiresAt';

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly theme = inject(ThemeService);
  private readonly api = environment.apiBase;

  readonly token = signal<string | null>(localStorage.getItem(TOKEN_KEY));
  readonly user = signal<UserProfile | null>(this.readUser());
  readonly isAuthenticated = computed(() => !!this.token() && !!this.user());
  readonly permissions = computed(() => new Set(this.user()?.permissions ?? []));
  readonly firstName = computed(() => {
    const u = this.user();
    return (u?.fullName || u?.username || 'there').split(' ')[0];
  });

  private syncTimer: ReturnType<typeof setTimeout> | null = null;
  private expiryTimer: ReturnType<typeof setTimeout> | null = null;

  constructor() {
    const expiresAt = Number(localStorage.getItem(EXPIRES_KEY) ?? 0);
    if (this.token() && expiresAt && Date.now() >= expiresAt) {
      this.clear();
    } else if (expiresAt) {
      this.scheduleExpiry(expiresAt);
    }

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

  login(username: string, password: string): Observable<UserProfile> {
    return this.http.post<LoginResponse>(`${this.api}/auth/login`, { username, password }, { context: silent() }).pipe(
      tap((res) => {
        const expiresAt = Date.now() + res.expiresIn * 1000;
        localStorage.setItem(TOKEN_KEY, res.accessToken);
        localStorage.setItem(EXPIRES_KEY, String(expiresAt));
        this.token.set(res.accessToken);
        this.setUser(res.user);
        this.theme.applyFromProfile(res.user);
        this.scheduleExpiry(expiresAt);
      }),
      map((res) => res.user),
    );
  }

  /** Re-read the profile (permissions may have changed since the last login). */
  refreshProfile(): void {
    if (!this.token()) return;
    this.http.get<UserProfile>(`${this.api}/auth/me`, { context: silent() }).subscribe({
      next: (u) => this.setUser(u),
      error: () => undefined,
    });
  }

  updateProfile(update: ProfileUpdate): Observable<UserProfile> {
    return this.http.put<UserProfile>(`${this.api}/auth/me`, update).pipe(tap((u) => this.setUser(u)));
  }

  changePassword(currentPassword: string, newPassword: string): Observable<void> {
    return this.http.post<void>(`${this.api}/auth/change-password`, { currentPassword, newPassword });
  }

  logout(navigate = true): void {
    this.clear();
    if (navigate) {
      const url = this.router.url;
      this.router.navigate(['/login'], {
        queryParams: url && url !== '/' && !url.startsWith('/login') ? { returnUrl: url } : undefined,
      });
    }
  }

  private clear(): void {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(USER_KEY);
    localStorage.removeItem(EXPIRES_KEY);
    this.token.set(null);
    this.user.set(null);
    if (this.expiryTimer) clearTimeout(this.expiryTimer);
  }

  private setUser(u: UserProfile): void {
    localStorage.setItem(USER_KEY, JSON.stringify(u));
    this.user.set(u);
  }

  private scheduleExpiry(expiresAt: number): void {
    if (this.expiryTimer) clearTimeout(this.expiryTimer);
    const ms = expiresAt - Date.now();
    if (ms > 0 && ms < 2 ** 31 - 1) {
      this.expiryTimer = setTimeout(() => this.logout(), ms);
    }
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
        .subscribe({ next: (saved) => this.setUser(saved), error: () => undefined });
    }, 900);
  }

  private readUser(): UserProfile | null {
    try {
      const raw = localStorage.getItem(USER_KEY);
      return raw ? (JSON.parse(raw) as UserProfile) : null;
    } catch {
      return null;
    }
  }
}
