import { computed, inject, Injectable, signal } from '@angular/core';
import { AuthService } from './auth.service';

/** Something a person opened, offered again first in the command palette. */
export interface RecentItem {
  kind: 'migration' | 'connection' | 'table' | 'query';
  /** Unique per item: its kind and its id. */
  key: string;
  label: string;
  hint: string;
  /** Where it opens: a path in the app and its query. */
  link: string;
  query?: Record<string, string>;
  /** For tables and connections: where its tables are, to search them from the palette. */
  place?: { connectionId: string; connectionName: string; schema: string | null };
  /** When it was opened last (ms since 1970). */
  at: number;
}

const KEPT = 12;

/** The last things each person opened, kept in this browser per user name; nothing goes to the server. */
@Injectable({ providedIn: 'root' })
export class RecentService {
  private readonly auth = inject(AuthService);
  private readonly version = signal(0);

  readonly items = computed<RecentItem[]>(() => {
    this.version();
    const key = this.storageKey();
    if (!key) return [];
    try {
      const v: unknown = JSON.parse(localStorage.getItem(key) ?? '[]');
      return Array.isArray(v) ? v.filter(valid) : [];
    } catch {
      return [];
    }
  });

  add(item: Omit<RecentItem, 'at'>): void {
    const key = this.storageKey();
    if (!key) return;
    const next = [{ ...item, at: Date.now() }, ...this.items().filter((i) => i.key !== item.key)].slice(0, KEPT);
    this.write(key, next);
  }

  /** Forgets an item that no longer exists. */
  remove(itemKey: string): void {
    const key = this.storageKey();
    if (key)
      this.write(
        key,
        this.items().filter((i) => i.key !== itemKey),
      );
  }

  private write(key: string, items: RecentItem[]): void {
    try {
      localStorage.setItem(key, JSON.stringify(items));
    } catch {
      // storage full or blocked: the list is a convenience
    }
    this.version.update((n) => n + 1);
  }

  private storageKey(): string | null {
    const user = this.auth.user()?.username;
    return user ? `dm.recent.${user}` : null;
  }
}

function valid(x: unknown): x is RecentItem {
  const i = x as RecentItem;
  return (
    !!i &&
    typeof i.key === 'string' &&
    typeof i.label === 'string' &&
    typeof i.hint === 'string' &&
    typeof i.link === 'string' &&
    i.link.startsWith('/') &&
    ['migration', 'connection', 'table', 'query'].includes(i.kind)
  );
}
