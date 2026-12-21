import { HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import {
  avatarGradient,
  cellText,
  clamp,
  compact,
  copyText,
  duration,
  fieldErrors,
  initials,
  traceReference,
  knownZone,
  mark,
  num,
  pct,
  prettyEnum,
  problemMessage,
  timeAgo,
  timeUntil,
  timeZones,
  zonedTime,
} from './format';

const NOW = Date.parse('2026-12-21T12:00:00Z');
const before = (seconds: number) => new Date(NOW - seconds * 1000).toISOString();
const after = (seconds: number) => new Date(NOW + seconds * 1000).toISOString();

describe('numbers', () => {
  it('shows nothing known as a dash', () => {
    for (const f of [compact, num, pct]) {
      expect(f(null)).toBe('—');
      expect(f(undefined)).toBe('—');
      expect(f(Number.NaN)).toBe('—');
    }
  });

  it('groups thousands and rounds', () => {
    expect(num(1234567)).toBe('1,234,567');
    expect(num(2.5)).toBe('3');
    expect(num(1.5, 2)).toBe('1.50');
    expect(compact(1500)).toBe('1.5K');
    expect(compact(142300)).toBe('142.3K');
    expect(pct(12.345, 1)).toBe('12.3%');
    expect(clamp(12, 0, 10)).toBe(10);
    expect(clamp(-1, 0, 10)).toBe(0);
  });

  it('shows a high-water mark exactly, even past what a double holds', () => {
    expect(mark('12345678901234567890')).toBe('12,345,678,901,234,567,890');
    expect(mark('-42')).toBe('-42');
    expect(mark('2026-12-17T13:34:08.365')).toBe('2026-12-17 13:34:08.365');
    expect(mark('')).toBe('—');
    expect(mark(null)).toBe('—');
  });
});

describe('durations and times', () => {
  it('says how long something took in the largest sensible unit', () => {
    expect(duration(999)).toBe('999 ms');
    expect(duration(1500)).toBe('1.5 s');
    expect(duration(12_000)).toBe('12 s');
    expect(duration(61_000)).toBe('1m 01s');
    expect(duration(3_600_000)).toBe('1h 00m');
    expect(duration(25 * 3_600_000)).toBe('1d 1h');
    expect(duration(-1)).toBe('—');
    expect(duration(null)).toBe('—');
  });

  it('says how long ago something happened', () => {
    expect(timeAgo(null, NOW)).toBe('never');
    expect(timeAgo('not a date', NOW)).toBe('—');
    expect(timeAgo(after(5), NOW)).toBe('in a moment');
    expect(timeAgo(before(10), NOW)).toBe('just now');
    expect(timeAgo(before(60), NOW)).toBe('1 min ago');
    expect(timeAgo(before(25 * 60), NOW)).toBe('25 min ago');
    expect(timeAgo(before(5 * 3600), NOW)).toBe('5 h ago');
    expect(timeAgo(before(3 * 86400), NOW)).toBe('3 d ago');
    // older dates are the reader's own: noon on their clock is that day in every time zone
    const localNoon = (y: number, month: number, day: number) => new Date(y, month - 1, day, 12).toISOString();
    expect(timeAgo(localNoon(2026, 11, 1), NOW)).toBe('Nov 1');
    expect(timeAgo(localNoon(2025, 1, 5), NOW)).toBe('Jan 5, 2025');
  });

  it('says how long until something happens', () => {
    expect(timeUntil(null, NOW)).toBe('—');
    expect(timeUntil(after(20), NOW)).toBe('now');
    expect(timeUntil(before(600), NOW)).toBe('now');
    expect(timeUntil(after(60), NOW)).toBe('in 1 min');
    expect(timeUntil(after(12 * 60), NOW)).toBe('in 12 min');
    expect(timeUntil(after(3 * 3600), NOW)).toBe('in 3 h');
    expect(timeUntil(after(3 * 3600 + 20 * 60), NOW)).toBe('in 3 h 20 min');
    expect(timeUntil(after(20 * 3600), NOW)).toBe('in 20 h');
    expect(timeUntil(after(3 * 86400), NOW)).toBe('in 3 d');
  });

  it('shows a time as the clock of a time zone shows it', () => {
    expect(zonedTime('2026-12-18T02:30:00Z', 'UTC')).toBe('Fri 18 Dec, 02:30');
    expect(zonedTime('2026-12-18T02:30:00Z', 'Asia/Kolkata')).toBe('Fri 18 Dec, 08:00');
    expect(zonedTime('2026-12-18T02:30:00Z', 'UTC', true)).toBe('Fri, 18 Dec 2026, 02:30');
    expect(zonedTime(null)).toBe('—');
  });

  it('knows the time zones, UTC first and once', () => {
    const zones = timeZones();
    expect(zones[0]).toBe('UTC');
    expect(zones.filter((z) => z === 'UTC')).toHaveLength(1);
    expect(zones).toContain('Europe/Berlin');
    expect(zones).toContain('America/New_York');
    expect(knownZone('Europe/Berlin')).toBe(true);
    expect(knownZone('Mars/Olympus_Mons')).toBe(false);
  });
});

describe('names', () => {
  it('makes initials from names and user names', () => {
    expect(initials('Maya Rao')).toBe('MR');
    expect(initials('old.intern')).toBe('oi');
    expect(initials('admin')).toBe('ad');
    expect(initials('  ')).toBe('?');
    expect(initials(null)).toBe('?');
  });

  it('gives the same person the same avatar colours', () => {
    expect(avatarGradient('maya')).toBe(avatarGradient('maya'));
    expect(avatarGradient('maya')).toMatch(/^linear-gradient\(135deg, #[0-9a-f]{6}, #[0-9a-f]{6}\)$/);
  });

  it('turns enum names into words', () => {
    expect(prettyEnum('DATA_ENGINEER')).toBe('Data Engineer');
    expect(prettyEnum('PROD')).toBe('Prod');
    expect(prettyEnum(null)).toBe('');
  });

  it('shows cell values, NULL included', () => {
    expect(cellText(null)).toBe('NULL');
    expect(cellText(undefined)).toBe('NULL');
    expect(cellText(true)).toBe('true');
    expect(cellText(0)).toBe('0');
  });
});

describe('error messages', () => {
  const problem = (status: number, error: unknown, statusText = '') =>
    new HttpErrorResponse({ status, error, statusText });

  it('lists field errors, else the detail, else the title', () => {
    const fields = problem(400, {
      title: 'Bad Request',
      detail: 'Invalid',
      errors: { name: 'Required', port: 'Too big' },
    });
    expect(problemMessage(fields)).toBe('name: Required · port: Too big');
    expect(fieldErrors(fields)).toEqual({ name: 'Required', port: 'Too big' });
    expect(problemMessage(problem(409, { title: 'Conflict', detail: 'The name is taken' }))).toBe('The name is taken');
    expect(problemMessage(problem(403, { title: 'Forbidden' }))).toBe('Forbidden');
  });

  it('uses a short text body as it is, and says when the server cannot be reached', () => {
    expect(problemMessage(problem(502, 'The gateway is starting'))).toBe('The gateway is starting');
    expect(problemMessage(problem(0, null))).toBe('Cannot reach the server.');
    expect(problemMessage(problem(500, '<html>' + 'x'.repeat(400), 'Server Error'))).toBe('500 Server Error');
  });

  it('finds the reference of a failed request in its answer, else in its header', () => {
    const trace = '4bf92f3577b34da6a3ce929d0e0e4736';
    expect(traceReference(problem(500, { detail: 'Boom', traceId: trace }))).toBe(trace);
    const header = new HttpErrorResponse({
      status: 502,
      error: '<html>Bad gateway</html>',
      headers: new HttpHeaders({ 'X-Trace-Id': trace }),
    });
    expect(traceReference(header)).toBe(trace);
    // nothing that is not a trace id, and nothing without a request
    expect(traceReference(problem(500, { detail: 'Boom', traceId: '<script>' }))).toBeNull();
    expect(traceReference(problem(500, { detail: 'Boom' }))).toBeNull();
    expect(traceReference(new Error('Boom'))).toBeNull();
  });

  it('falls back to the error or the default', () => {
    expect(problemMessage(new Error('Boom'))).toBe('Boom');
    expect(problemMessage('?', 'Try again')).toBe('Try again');
    expect(fieldErrors(new Error('Boom'))).toEqual({});
  });
});

describe('copying', () => {
  it('says nothing was copied where the browser cannot copy, and leaves nothing behind', async () => {
    // the test browser has neither the Clipboard API nor the older copy command
    expect(await copyText('Secret@123')).toBe(false);
    expect(document.querySelector('textarea')).toBeNull();
  });
});
