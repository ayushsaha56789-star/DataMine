import { Injectable, signal } from '@angular/core';

// ── Toasts ────────────────────────────────────────────────────
export type ToastKind = 'success' | 'error' | 'warning' | 'info';

/** A link in a toast, e.g. to the migration a message is about. */
export interface ToastAction {
  label: string;
  link: string;
}

export interface Toast {
  id: number;
  kind: ToastKind;
  title: string;
  message?: string;
  action?: ToastAction;
  /** A failed request's trace id, shown to copy (see traceReference). */
  reference?: string;
  /** How long it stays, in ms (0: until dismissed). */
  timeout: number;
}

@Injectable({ providedIn: 'root' })
export class ToastService {
  readonly toasts = signal<Toast[]>([]);
  private seq = 0;
  private recent = new Map<string, number>();

  show(
    kind: ToastKind,
    title: string,
    message?: string,
    timeout = 4200,
    action?: ToastAction,
    reference?: string,
  ): void {
    // De-duplicate bursts of identical toasts (e.g. several widgets failing at once).
    const key = `${kind}|${title}|${message ?? ''}`;
    const last = this.recent.get(key) ?? 0;
    if (Date.now() - last < 1500) return;
    this.recent.set(key, Date.now());

    const id = ++this.seq;
    this.toasts.update((list) => [...list.slice(-4), { id, kind, title, message, action, reference, timeout }]);
    if (timeout > 0) setTimeout(() => this.dismiss(id), timeout);
  }

  success(title: string, message?: string): void {
    this.show('success', title, message);
  }
  /** With a reference, it stays longer: time to copy it. */
  error(title: string, message?: string, reference?: string | null): void {
    this.show('error', title, message, reference ? 15000 : 6500, undefined, reference ?? undefined);
  }
  warn(title: string, message?: string): void {
    this.show('warning', title, message, 5500);
  }
  info(title: string, message?: string): void {
    this.show('info', title, message);
  }

  dismiss(id: number): void {
    this.toasts.update((list) => list.filter((t) => t.id !== id));
  }
}

// ── Confirm dialog ────────────────────────────────────────────
export interface ConfirmOptions {
  title: string;
  message: string;
  confirmText?: string;
  cancelText?: string;
  danger?: boolean;
  icon?: string;
  /** When set, the user must type this exact text to enable the confirm button. */
  requireText?: string;
}

interface PendingConfirm extends ConfirmOptions {
  resolve: (ok: boolean) => void;
}

@Injectable({ providedIn: 'root' })
export class ConfirmService {
  readonly pending = signal<PendingConfirm | null>(null);

  ask(options: ConfirmOptions): Promise<boolean> {
    this.pending()?.resolve(false);
    return new Promise<boolean>((resolve) => this.pending.set({ ...options, resolve }));
  }

  close(ok: boolean): void {
    const p = this.pending();
    if (!p) return;
    this.pending.set(null);
    p.resolve(ok);
  }
}

// ── Command palette ───────────────────────────────────────────
@Injectable({ providedIn: 'root' })
export class PaletteService {
  readonly open = signal(false);
  toggle(): void {
    this.open.update((v) => !v);
  }
}

/** The list of keyboard shortcuts ("?"). */
@Injectable({ providedIn: 'root' })
export class ShortcutsService {
  readonly open = signal(false);
}

// ── Confetti (canvas burst, respects reduced motion) ──────────
@Injectable({ providedIn: 'root' })
export class ConfettiService {
  burst(originX = 0.5, originY = 0.35): void {
    if (typeof window === 'undefined') return;
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;

    const canvas = document.createElement('canvas');
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    canvas.width = window.innerWidth * dpr;
    canvas.height = window.innerHeight * dpr;
    Object.assign(canvas.style, {
      position: 'fixed',
      inset: '0',
      width: '100vw',
      height: '100vh',
      pointerEvents: 'none',
      zIndex: '2000',
    });
    document.body.appendChild(canvas);
    const ctx = canvas.getContext('2d');
    if (!ctx) {
      canvas.remove();
      return;
    }
    ctx.scale(dpr, dpr);

    const styles = getComputedStyle(document.documentElement);
    const colors = [
      styles.getPropertyValue('--a1').trim() || '#8b5cf6',
      styles.getPropertyValue('--a2').trim() || '#ec4899',
      '#22d3ee',
      '#fbbf24',
      '#34d399',
      '#ff9f43',
      '#a855f7',
    ];
    const ox = window.innerWidth * originX;
    const oy = window.innerHeight * originY;
    const parts = Array.from({ length: 170 }, () => {
      const angle = Math.random() * Math.PI * 2;
      const speed = 5 + Math.random() * 9;
      return {
        x: ox,
        y: oy,
        vx: Math.cos(angle) * speed,
        vy: Math.sin(angle) * speed - 6,
        w: 6 + Math.random() * 7,
        h: 4 + Math.random() * 6,
        rot: Math.random() * Math.PI,
        vr: (Math.random() - 0.5) * 0.35,
        color: colors[Math.floor(Math.random() * colors.length)],
        round: Math.random() < 0.3,
      };
    });

    const start = performance.now();
    const duration = 2800;
    const frame = (now: number) => {
      const t = now - start;
      ctx.clearRect(0, 0, window.innerWidth, window.innerHeight);
      const fade = Math.max(0, 1 - t / duration);
      for (const p of parts) {
        p.vy += 0.28;
        p.vx *= 0.985;
        p.x += p.vx;
        p.y += p.vy;
        p.rot += p.vr;
        ctx.save();
        ctx.globalAlpha = fade;
        ctx.translate(p.x, p.y);
        ctx.rotate(p.rot);
        ctx.fillStyle = p.color;
        if (p.round) {
          ctx.beginPath();
          ctx.arc(0, 0, p.w / 2.4, 0, Math.PI * 2);
          ctx.fill();
        } else {
          ctx.fillRect(-p.w / 2, -p.h / 2, p.w, p.h);
        }
        ctx.restore();
      }
      if (t < duration) requestAnimationFrame(frame);
      else canvas.remove();
    };
    requestAnimationFrame(frame);
  }
}
