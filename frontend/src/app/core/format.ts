import { HttpErrorResponse } from '@angular/common/http';
import { CellValue, ProblemDetail } from './models';

const compactFmt = new Intl.NumberFormat('en', { notation: 'compact', maximumFractionDigits: 1 });
const intFmt = new Intl.NumberFormat('en');

export function compact(n: number | null | undefined): string {
  if (n == null || Number.isNaN(n)) return '—';
  return compactFmt.format(n);
}

export function num(n: number | null | undefined, digits = 0): string {
  if (n == null || Number.isNaN(n)) return '—';
  return digits === 0
    ? intFmt.format(Math.round(n))
    : n.toLocaleString('en', { maximumFractionDigits: digits, minimumFractionDigits: digits });
}

/** A high-water mark of an incremental copy, for reading: 2026-12-17 13:34:08.365, or 1,000,000 for an id. */
export function mark(value: string | null | undefined): string {
  if (value == null || value === '') return '—';
  if (/^-?\d+$/.test(value)) return intFmt.format(BigInt(value)); // exact, even past 2^53
  return value.replace(/^(\d{4}-\d{2}-\d{2})T/, '$1 ');
}

export function duration(ms: number | null | undefined): string {
  if (ms == null || ms < 0) return '—';
  if (ms < 1000) return `${Math.round(ms)} ms`;
  const s = Math.floor(ms / 1000);
  if (s < 60) return `${(ms / 1000).toFixed(s < 10 ? 1 : 0)} s`;
  const m = Math.floor(s / 60);
  const rs = s % 60;
  if (m < 60) return `${m}m ${String(rs).padStart(2, '0')}s`;
  const h = Math.floor(m / 60);
  const rm = m % 60;
  if (h < 24) return `${h}h ${String(rm).padStart(2, '0')}m`;
  const d = Math.floor(h / 24);
  return `${d}d ${h % 24}h`;
}

export function timeAgo(iso: string | null | undefined, now = Date.now()): string {
  if (!iso) return 'never';
  const t = new Date(iso).getTime();
  if (Number.isNaN(t)) return '—';
  const diff = Math.round((now - t) / 1000);
  if (diff < 0) return 'in a moment';
  if (diff < 45) return 'just now';
  if (diff < 90) return '1 min ago';
  const min = Math.round(diff / 60);
  if (min < 60) return `${min} min ago`;
  const h = Math.round(min / 60);
  if (h < 24) return `${h} h ago`;
  const d = Math.round(h / 24);
  if (d < 7) return `${d} d ago`;
  return new Date(iso).toLocaleDateString('en', {
    month: 'short',
    day: 'numeric',
    year: d > 300 ? 'numeric' : undefined,
  });
}

/** "in 3 h", "in 12 min", "in 2 d" for a time to come; "now" once it is due. */
export function timeUntil(iso: string | null | undefined, now = Date.now()): string {
  if (!iso) return '—';
  const t = new Date(iso).getTime();
  if (Number.isNaN(t)) return '—';
  const diff = Math.round((t - now) / 1000);
  if (diff <= 30) return 'now';
  if (diff < 90) return 'in 1 min';
  const min = Math.round(diff / 60);
  if (min < 60) return `in ${min} min`;
  const h = Math.floor(min / 60);
  if (h < 10) return min % 60 ? `in ${h} h ${min % 60} min` : `in ${h} h`;
  if (h < 36) return `in ${Math.round(min / 60)} h`;
  return `in ${Math.round(h / 24)} d`;
}

/** The browser's time zone (IANA name), UTC if unknown. */
export function browserZone(): string {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC';
  } catch {
    return 'UTC';
  }
}

let zoneList: string[] | null = null;

/** Every IANA time zone the browser knows, UTC first. */
export function timeZones(): string[] {
  if (zoneList) return zoneList;
  let all: string[] = [];
  try {
    all = (Intl as unknown as { supportedValuesOf?: (k: string) => string[] }).supportedValuesOf?.('timeZone') ?? [];
  } catch {
    all = [];
  }
  if (!all.length) all = ['Europe/London', 'Europe/Berlin', 'America/New_York', 'Asia/Kolkata', 'Asia/Tokyo'];
  zoneList = ['UTC', ...all.filter((z) => z !== 'UTC')];
  return zoneList;
}

/** Whether the browser knows this time zone. */
export function knownZone(zone: string): boolean {
  try {
    new Intl.DateTimeFormat('en', { timeZone: zone });
    return true;
  } catch {
    return false;
  }
}

/** "Fri 18 Dec, 02:30" as the clock shows it in {@code zone} (the browser's own zone when null). */
export function zonedTime(iso: string | null | undefined, zone: string | null = null, withYear = false): string {
  if (!iso) return '—';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '—';
  try {
    return d.toLocaleString('en-GB', {
      timeZone: zone ?? undefined,
      weekday: 'short',
      day: 'numeric',
      month: 'short',
      year: withYear ? 'numeric' : undefined,
      hour: '2-digit',
      minute: '2-digit',
      hourCycle: 'h23',
    });
  } catch {
    return d.toLocaleString('en-GB');
  }
}

export function dateTime(iso: string | null | undefined): string {
  if (!iso) return '—';
  return new Date(iso).toLocaleString('en', {
    month: 'short',
    day: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  });
}

export function initials(name: string | null | undefined): string {
  if (!name) return '?';
  const parts = name
    .trim()
    .split(/[\s._-]+/)
    .filter(Boolean);
  if (parts.length === 0) return '?';
  if (parts.length === 1) return parts[0].slice(0, 2);
  return parts[0][0] + parts[parts.length - 1][0];
}

/** Stable gradient for an avatar derived from a string. */
export function avatarGradient(seed: string): string {
  const palette = [
    ['#8b5cf6', '#ec4899'],
    ['#06b6d4', '#3b82f6'],
    ['#f97316', '#ec4899'],
    ['#22c55e', '#06b6d4'],
    ['#a855f7', '#6366f1'],
    ['#f43f5e', '#f59e0b'],
    ['#14b8a6', '#a3e635'],
  ];
  let h = 0;
  for (const ch of seed) h = (h * 31 + ch.charCodeAt(0)) >>> 0;
  const [a, b] = palette[h % palette.length];
  return `linear-gradient(135deg, ${a}, ${b})`;
}

/** Best human message from an HttpErrorResponse carrying an RFC 7807 body. */
export function problemMessage(err: unknown, fallback = 'Something went wrong'): string {
  if (err instanceof HttpErrorResponse) {
    const body = err.error as ProblemDetail | string | null;
    if (body && typeof body === 'object') {
      if (body.errors && Object.keys(body.errors).length) {
        return Object.entries(body.errors)
          .map(([k, v]) => `${k}: ${v}`)
          .join(' · ');
      }
      if (body.detail) return body.detail;
      if (body.title) return body.title;
    }
    if (typeof body === 'string' && body.length < 300 && body.trim()) return body;
    if (err.status === 0) return 'Cannot reach the server.';
    return `${err.status} ${err.statusText || fallback}`;
  }
  if (err instanceof Error) return err.message;
  return fallback;
}

/**
 * An error's reference: the trace id of the request that failed (the answer's traceId, else its X-Trace-Id header).
 * An administrator finds the request with it in DataMine's logs and, with a trace collector, every step it took.
 */
export function traceReference(err: unknown): string | null {
  if (!(err instanceof HttpErrorResponse)) return null;
  const body = err.error as ProblemDetail | null;
  const id = (body && typeof body === 'object' && body.traceId) || err.headers?.get('X-Trace-Id') || null;
  return id && /^[0-9a-f]{16,32}$/.test(id) ? id : null;
}

export function fieldErrors(err: unknown): Record<string, string> {
  if (err instanceof HttpErrorResponse && err.error && typeof err.error === 'object') {
    return (err.error as ProblemDetail).errors ?? {};
  }
  return {};
}

export function cellText(v: CellValue | undefined): string {
  if (v === null || v === undefined) return 'NULL';
  if (typeof v === 'boolean') return v ? 'true' : 'false';
  return String(v);
}

export function pct(n: number | null | undefined, digits = 0): string {
  if (n == null || Number.isNaN(n)) return '—';
  return `${n.toFixed(digits)}%`;
}

export function clamp(n: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, n));
}

export function prettyEnum(s: string | null | undefined): string {
  if (!s) return '';
  return s
    .toLowerCase()
    .split('_')
    .map((w) => w.charAt(0).toUpperCase() + w.slice(1))
    .join(' ');
}

export function downloadText(filename: string, text: string, mime = 'text/plain'): void {
  const blob = new Blob([text], { type: `${mime};charset=utf-8` });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export async function copyText(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    // no Clipboard API (a page over plain HTTP from another host): the older way, where the browser still has it
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    try {
      ta.select();
      return document.execCommand('copy');
    } catch {
      // nothing copied: callers say so instead of failing
      return false;
    } finally {
      ta.remove();
    }
  }
}
