import { computed, effect, Injectable, signal } from '@angular/core';
import { Accent, ThemeMode, UserProfile } from './models';

export const ACCENTS: { key: Accent; label: string; from: string; to: string; vibe: string }[] = [
  { key: 'violet', label: 'Violet Pop', from: '#8b5cf6', to: '#ec4899', vibe: 'main character energy' },
  { key: 'lime', label: 'Lime Soda', from: '#a3e635', to: '#22d3ee', vibe: 'fresh & fizzy' },
  { key: 'sunset', label: 'Sunset', from: '#fb923c', to: '#ec4899', vibe: 'golden hour' },
  { key: 'ocean', label: 'Ocean', from: '#06b6d4', to: '#3b82f6', vibe: 'calm deploys' },
  { key: 'mint', label: 'Mint', from: '#34d399', to: '#2dd4bf', vibe: 'zero bugs' },
];

const THEME_KEY = 'dm.theme';
const ACCENT_KEY = 'dm.accent';

function isAccent(v: unknown): v is Accent {
  return typeof v === 'string' && ACCENTS.some((a) => a.key === v);
}
function isMode(v: unknown): v is ThemeMode {
  return v === 'dark' || v === 'light' || v === 'system';
}

@Injectable({ providedIn: 'root' })
export class ThemeService {
  readonly mode = signal<ThemeMode>(this.read(THEME_KEY, isMode, 'dark'));
  readonly accent = signal<Accent>(this.read(ACCENT_KEY, isAccent, 'violet'));
  private readonly systemDark = signal(this.media()?.matches ?? true);

  readonly resolved = computed<'dark' | 'light'>(() => this.resolve(this.mode()));

  constructor() {
    this.media()?.addEventListener('change', (e) => this.systemDark.set(e.matches));
    effect(() => this.apply(this.resolved(), this.accent()));
    effect(() => {
      localStorage.setItem(THEME_KEY, this.mode());
      localStorage.setItem(ACCENT_KEY, this.accent());
    });
  }

  /** Switch theme; when an origin point is given, reveal the new theme with a circular wipe. */
  setMode(mode: ThemeMode, origin?: { x: number; y: number }): void {
    if (mode === this.mode()) return;
    const doc = document as Document & { startViewTransition?: (cb: () => void) => ViewTransition };
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const changesLook = this.resolve(mode) !== this.resolved();
    if (!origin || !doc.startViewTransition || reduce || !changesLook) {
      this.mode.set(mode);
      return;
    }
    const { x, y } = origin;
    const r = Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y));
    const root = document.documentElement;
    root.classList.add('theme-vt');
    const vt = doc.startViewTransition(() => {
      this.mode.set(mode);
      this.apply(this.resolve(mode), this.accent());
    });
    vt.ready
      .then(() =>
        root.animate(
          { clipPath: [`circle(0px at ${x}px ${y}px)`, `circle(${r}px at ${x}px ${y}px)`] },
          { duration: 680, easing: 'cubic-bezier(.65,0,.35,1)', pseudoElement: '::view-transition-new(root)' },
        ),
      )
      .catch(() => undefined);
    vt.finished.finally(() => root.classList.remove('theme-vt'));
  }

  toggle(origin?: { x: number; y: number }): void {
    this.setMode(this.resolved() === 'dark' ? 'light' : 'dark', origin);
  }

  setAccent(accent: Accent): void {
    this.accent.set(accent);
  }

  applyFromProfile(user: UserProfile): void {
    if (isMode(user.theme)) this.mode.set(user.theme);
    if (isAccent(user.accent)) this.accent.set(user.accent);
  }

  private resolve(mode: ThemeMode): 'dark' | 'light' {
    if (mode === 'system') return this.systemDark() ? 'dark' : 'light';
    return mode;
  }

  private apply(theme: 'dark' | 'light', accent: Accent): void {
    const root = document.documentElement;
    root.dataset['theme'] = theme;
    root.dataset['accent'] = accent;
    const meta = document.querySelector('meta[name="theme-color"]');
    meta?.setAttribute('content', theme === 'dark' ? '#07060e' : '#f5f3ff');
  }

  private media(): MediaQueryList | null {
    return typeof window !== 'undefined' && window.matchMedia
      ? window.matchMedia('(prefers-color-scheme: dark)')
      : null;
  }

  private read<T>(key: string, guard: (v: unknown) => v is T, fallback: T): T {
    try {
      const v = localStorage.getItem(key);
      return guard(v) ? v : fallback;
    } catch {
      return fallback;
    }
  }
}
