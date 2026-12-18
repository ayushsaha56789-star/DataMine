import { ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { NotificationsApi } from '../core/api.services';
import { AuthService, silent } from '../core/auth.service';
import { timeAgo } from '../core/format';
import { AppNotification, EventType, NotificationLevel, NotificationSummary } from '../core/models';
import { UnreadTitleStrategy } from '../core/title';
import { ToastKind, ToastService } from '../core/ui.services';
import { Icon } from '../shared/ui';

const DESKTOP_KEY = 'dm.notify.desktop';
/** Every 15 s; a tab in the background asks every minute, and only when desktop alerts are on. */
const POLL_MS = 15_000;
const HIDDEN_EVERY = 4;

const KIND: Record<NotificationLevel, ToastKind> = {
  SUCCESS: 'success',
  WARNING: 'warning',
  ERROR: 'error',
  INFO: 'info',
};

export const EVENT_ICONS: Record<EventType, string> = {
  RUN_COMPLETED: 'check_circle',
  RUN_COMPLETED_WITH_WARNINGS: 'warning',
  RUN_FAILED: 'error',
  RUN_STOPPED: 'stop_circle',
  SCHEDULE_SKIPPED: 'skip_next',
  SCHEDULE_NOT_STARTED: 'event_busy',
  SCHEDULE_PAUSED: 'pause_circle',
  WEBHOOK_TEST: 'webhook',
  WEBHOOK_PAUSED: 'webhook',
};

/** The page a message is about, if any. */
export function notificationLink(n: AppNotification): string | null {
  if (n.migrationId != null) return `/migrations/${n.migrationId}`;
  if (n.type === 'WEBHOOK_PAUSED') return '/admin/integrations';
  return null;
}

/**
 * The bell in the top bar: unread messages (a run of a migration you started or watch ended, a schedule had
 * trouble), a toast with a link when one arrives, the count in the tab's title, and optional desktop alerts.
 */
@Component({
  selector: 'dm-notification-bell',
  imports: [Icon],
  templateUrl: './notification-bell.html',
  styleUrl: './notification-bell.scss',
  host: {
    '(document:keydown.escape)': 'open.set(false)',
    '(document:visibilitychange)': 'onVisibility()',
  },
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class NotificationBell {
  private readonly api = inject(NotificationsApi);
  private readonly auth = inject(AuthService);
  private readonly toast = inject(ToastService);
  private readonly titles = inject(UnreadTitleStrategy);
  private readonly router = inject(Router);

  protected readonly open = signal(false);
  protected readonly unread = signal(0);
  protected readonly items = signal<AppNotification[] | null>(null);
  protected readonly onlyUnread = signal(false);
  protected readonly ringing = signal(false);
  protected readonly desktopSupported = typeof window !== 'undefined' && 'Notification' in window;
  protected readonly desktop = signal(
    this.desktopSupported && localStorage.getItem(DESKTOP_KEY) === '1' && Notification.permission === 'granted',
  );
  protected readonly badge = computed(() => (this.unread() > 99 ? '99+' : String(this.unread())));
  protected readonly label = computed(() =>
    this.unread() ? `Notifications, ${this.unread()} unread` : 'Notifications, none unread',
  );
  protected readonly icons = EVENT_ICONS;
  protected readonly ago = timeAgo;

  /** The newest id seen; undefined until the first answer (older messages are not announced). */
  private latestId: number | null | undefined = undefined;
  private ticks = 0;

  constructor() {
    this.poll(true);
    const timer = setInterval(() => this.poll(), POLL_MS);
    inject(DestroyRef).onDestroy(() => {
      clearInterval(timer);
      this.titles.setUnread(0);
    });
  }

  protected onVisibility(): void {
    if (!document.hidden) this.poll(true);
  }

  private poll(now = false): void {
    this.ticks++;
    if (!this.auth.isAuthenticated()) return;
    if (!now && document.hidden && (!this.desktop() || this.ticks % HIDDEN_EVERY !== 0)) return;
    this.api.summary({ context: silent() }).subscribe({ next: (s) => this.apply(s), error: () => undefined });
  }

  private apply(s: NotificationSummary): void {
    this.setUnread(s.unread);
    const before = this.latestId;
    this.latestId = s.latestId;
    if (before === undefined || s.latestId == null || (before != null && s.latestId <= before)) return;
    this.api.list({ unread: true, size: 5 }, { context: silent() }).subscribe({
      next: (page) => {
        const fresh = page.content.filter((n) => before == null || n.id > before).reverse();
        fresh.slice(-3).forEach((n) => this.announce(n));
        if (fresh.length) {
          this.ringing.set(true);
          setTimeout(() => this.ringing.set(false), 1200);
        }
        if (this.open()) this.load();
      },
      error: () => undefined,
    });
  }

  private announce(n: AppNotification): void {
    const link = notificationLink(n);
    // The migration's own page already says when its run ends: no second toast there.
    const onItsPage = !!link && n.type.startsWith('RUN_') && this.router.url.split(/[?#]/)[0] === link;
    if (!onItsPage) {
      const action = link ? { label: n.migrationId != null ? 'Open migration' : 'Open', link } : undefined;
      this.toast.show(KIND[n.level], n.title, n.message ?? undefined, n.level === 'ERROR' ? 9000 : 6500, action);
    }
    if (this.desktop() && document.hidden) {
      const alert = new Notification(n.title, { body: n.message ?? '', tag: `datamine-${n.id}` });
      alert.onclick = () => {
        window.focus();
        if (link) void this.router.navigateByUrl(link);
        alert.close();
      };
    }
  }

  protected toggle(): void {
    this.open.update((v) => !v);
    if (this.open()) this.load();
  }

  protected showUnread(only: boolean): void {
    this.onlyUnread.set(only);
    this.load();
  }

  private load(): void {
    this.api.list({ unread: this.onlyUnread() || undefined, size: 30 }, { context: silent() }).subscribe({
      next: (page) => this.items.set(page.content),
      error: () => this.items.set([]),
    });
  }

  protected openItem(n: AppNotification): void {
    if (!n.read) this.markRead(n);
    const link = notificationLink(n);
    this.open.set(false);
    if (link) void this.router.navigateByUrl(link);
  }

  protected markRead(n: AppNotification, event?: Event): void {
    event?.stopPropagation();
    this.api.read(n.id).subscribe({
      next: (r) => {
        this.items.update((list) => list?.map((x) => (x.id === r.id ? r : x)) ?? null);
        this.setUnread(this.unread() - 1);
      },
    });
  }

  protected readAll(): void {
    this.api.readAll().subscribe({
      next: () => {
        this.items.update((list) => (this.onlyUnread() ? [] : (list?.map((x) => ({ ...x, read: true })) ?? null)));
        this.setUnread(0);
      },
    });
  }

  protected remove(n: AppNotification, event: Event): void {
    event.stopPropagation();
    this.api.remove(n.id).subscribe({
      next: () => {
        this.items.update((list) => list?.filter((x) => x.id !== n.id) ?? null);
        if (!n.read) this.setUnread(this.unread() - 1);
      },
    });
  }

  protected async toggleDesktop(): Promise<void> {
    if (this.desktop()) {
      localStorage.removeItem(DESKTOP_KEY);
      this.desktop.set(false);
      return;
    }
    if (!this.desktopSupported) return;
    const permission = await Notification.requestPermission();
    if (permission === 'granted') {
      localStorage.setItem(DESKTOP_KEY, '1');
      this.desktop.set(true);
      this.toast.success(
        'Desktop alerts on',
        'New messages pop up on your desktop while DataMine is in the background.',
      );
    } else {
      this.toast.warn('Desktop alerts are blocked', 'Allow notifications for this site in your browser settings.');
    }
  }

  private setUnread(n: number): void {
    const count = Math.max(0, n);
    this.unread.set(count);
    this.titles.setUnread(count);
  }
}
