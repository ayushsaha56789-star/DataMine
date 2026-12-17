// Schedule rules for the demo backend: the same checks, messages and times as migration-service's ScheduleRules
// (presets and cron rules compiled to six-field cron, matched on the wall clock of a time zone; a time the clocks
// skip runs right after the jump, one that comes twice runs once).

import { LAST_DAY, SCHEDULE_HOURS, ScheduleKind, ScheduleRequest, WEEK_DAYS, WeekDay } from '../core/models';

export interface Rule {
  kind: ScheduleKind;
  everyHours: number | null;
  minute: number | null;
  time: string | null;
  days: WeekDay[];
  dayOfMonth: number | null;
  cronInput: string | null;
  cron: string;
  zone: string;
  description: string;
}

const DAY_NAMES: Record<WeekDay, string> = {
  MON: 'Monday',
  TUE: 'Tuesday',
  WED: 'Wednesday',
  THU: 'Thursday',
  FRI: 'Friday',
  SAT: 'Saturday',
  SUN: 'Sunday',
};
const MONTHS = ['JAN', 'FEB', 'MAR', 'APR', 'MAY', 'JUN', 'JUL', 'AUG', 'SEP', 'OCT', 'NOV', 'DEC'];
const DOW = ['SUN', 'MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT'];
const MACROS: Record<string, string> = {
  '@yearly': '0 0 0 1 1 *',
  '@annually': '0 0 0 1 1 *',
  '@monthly': '0 0 0 1 * *',
  '@weekly': '0 0 0 * * 0',
  '@daily': '0 0 0 * * *',
  '@midnight': '0 0 0 * * *',
  '@hourly': '0 0 * * * *',
};

/** Checks a rule like the server does; problems go into errors (field → message) and the result is then null. */
export function compileRule(r: ScheduleRequest, now: number, errors: Record<string, string>): Rule | null {
  const zone = (r.timeZone ?? '').trim() || 'UTC';
  if (!validZone(zone)) errors['timeZone'] = `Unknown time zone ${zone}: use a name such as Europe/Berlin or UTC`;
  if (!r.kind) {
    errors['kind'] = 'Choose how often the migration runs';
    return null;
  }
  let everyHours: number | null = null;
  let minute: number | null = null;
  let time: string | null = null;
  let days: WeekDay[] = [];
  let dayOfMonth: number | null = null;
  let cronInput: string | null = null;
  let cron = '';
  let description = '';
  if (r.kind === 'HOURLY') {
    everyHours = r.everyHours ?? 1;
    minute = r.minute ?? 0;
    if (!SCHEDULE_HOURS.includes(everyHours))
      errors['everyHours'] = 'Choose 1, 2, 3, 4, 6, 8 or 12 hours, so the runs are spread evenly over the day';
    if (minute < 0 || minute > 59 || !Number.isInteger(minute)) errors['minute'] = 'Choose a minute from 0 to 59';
    const mm = String(minute).padStart(2, '0');
    cron = `0 ${minute} ${everyHours === 1 ? '*' : '*/' + everyHours} * * *`;
    description = everyHours === 1 ? `Every hour at :${mm}` : `Every ${everyHours} hours at :${mm}, from 00:${mm}`;
  } else if (r.kind === 'CRON') {
    cronInput = (r.cron ?? '').trim().replace(/\s+/g, ' ');
    cron = cronExpression(cronInput, errors);
    description = `Custom rule ${cronInput}`;
  } else {
    time = parseTime(r.time ?? null, errors);
    const [h, m] = time ? time.split(':').map(Number) : [0, 0];
    const hm = `${m} ${h}`;
    if (r.kind === 'DAILY') {
      cron = `0 ${hm} * * *`;
      description = `Every day at ${time}`;
    } else if (r.kind === 'WEEKDAYS') {
      cron = `0 ${hm} * * MON-FRI`;
      description = `Monday to Friday at ${time}`;
    } else if (r.kind === 'WEEKLY') {
      days = parseDays(r.days ?? [], errors);
      cron = `0 ${hm} * * ${days.length ? days.join(',') : 'MON'}`;
      description =
        days.length === 7 ? `Every day at ${time}` : `Every ${names(days.map((d) => DAY_NAMES[d]))} at ${time}`;
    } else {
      dayOfMonth = r.dayOfMonth ?? 1;
      if (dayOfMonth !== LAST_DAY && (dayOfMonth < 1 || dayOfMonth > 28))
        errors['dayOfMonth'] = 'Choose a day from 1 to 28 (every month has it), or the last day of the month';
      cron = `0 ${hm} ${dayOfMonth === LAST_DAY ? 'L' : dayOfMonth} * *`;
      description =
        (dayOfMonth === LAST_DAY ? 'On the last day of every month' : `On day ${dayOfMonth} of every month`) +
        ` at ${time}`;
    }
  }
  if (Object.keys(errors).length) return null;
  const field = r.kind === 'CRON' ? 'cron' : 'kind';
  let matcher: Matcher;
  try {
    matcher = parseCron(cron);
  } catch (e) {
    errors[field] = `This is not a valid rule: ${(e as Error).message}`;
    return null;
  }
  const rule: Rule = {
    kind: r.kind,
    everyHours,
    minute,
    time,
    days,
    dayOfMonth,
    cronInput,
    cron,
    zone,
    description: `${description}, ${zone} time`,
  };
  matchers.set(cron, matcher);
  const next = upcoming(rule, now, 6);
  if (!next.length) {
    errors[field] = 'This rule never comes due';
    return null;
  }
  for (let i = 1; i < next.length; i++) {
    if (next[i] - next[i - 1] < 60000) {
      errors[field] = 'A migration can run at most once a minute';
      return null;
    }
  }
  return rule;
}

/** The next {@code count} times after {@code after} (epoch ms). */
export function upcoming(rule: Rule, after: number, count: number): number[] {
  const out: number[] = [];
  let t = after;
  while (out.length < count) {
    const n = nextTime(rule, t);
    if (n === null) break;
    out.push(n);
    t = n;
  }
  return out;
}

/** ISO date-time with the zone's offset, e.g. 2026-12-18T02:30:00+05:30. */
export function isoInZone(ms: number, zone: string): string {
  const w = wall(ms, zone);
  const off = Math.round((w - Math.floor(ms / 1000) * 1000) / 60000);
  const sign = off < 0 ? '-' : '+';
  const abs = Math.abs(off);
  const d = new Date(w);
  const p = (n: number, l = 2) => String(n).padStart(l, '0');
  const local = `${p(d.getUTCFullYear(), 4)}-${p(d.getUTCMonth() + 1)}-${p(d.getUTCDate())}T${p(d.getUTCHours())}:${p(d.getUTCMinutes())}:${p(d.getUTCSeconds())}`;
  return off === 0 ? `${local}Z` : `${local}${sign}${p(Math.floor(abs / 60))}:${p(abs % 60)}`;
}

// ── Next time on the wall clock of a zone ─────────────────────
interface Matcher {
  seconds: number[];
  minutes: number[];
  hours: number[];
  days: Set<number>;
  lastDay: boolean;
  months: Set<number>;
  weekDays: Set<number>;
}

const matchers = new Map<string, Matcher>();

function nextTime(rule: Rule, after: number): number | null {
  let m = matchers.get(rule.cron);
  if (!m) {
    m = parseCron(rule.cron);
    matchers.set(rule.cron, m);
  }
  let local = wall(after, rule.zone);
  // In the second pass of a repeated hour its times already came once: they are passed over, one by one (a rule
  // runs at most once a minute, so an hour holds at most 60 of them).
  for (let i = 0; i < 200; i++) {
    const match = nextWall(m, local);
    if (match === null) return null;
    const real = toInstant(match, rule.zone);
    if (real > after) return real;
    local = match;
  }
  return null;
}

/** The first wall time (as UTC fields) strictly after {@code local} that the rule matches; null within 5 years. */
function nextWall(m: Matcher, local: number): number | null {
  const start = new Date(Math.floor(local / 1000) * 1000 + 1000);
  let day = Date.UTC(start.getUTCFullYear(), start.getUTCMonth(), start.getUTCDate());
  const firstDay = day;
  const fromSecond = start.getUTCHours() * 3600 + start.getUTCMinutes() * 60 + start.getUTCSeconds();
  for (let n = 0; n < 5 * 366; n++, day += 86400000) {
    const d = new Date(day);
    const month = d.getUTCMonth() + 1;
    const dom = d.getUTCDate();
    const last = new Date(Date.UTC(d.getUTCFullYear(), month, 0)).getUTCDate();
    if (!m.months.has(month)) continue;
    if (!(m.days.has(dom) || (m.lastDay && dom === last))) continue;
    if (!m.weekDays.has(d.getUTCDay())) continue;
    const min = day === firstDay ? fromSecond : 0;
    for (const h of m.hours) {
      if (h * 3600 + 3599 < min) continue;
      for (const mi of m.minutes) {
        if (h * 3600 + mi * 60 + 59 < min) continue;
        for (const s of m.seconds) {
          if (h * 3600 + mi * 60 + s >= min) return day + (h * 3600 + mi * 60 + s) * 1000;
        }
      }
    }
  }
  return null;
}

const formats = new Map<string, Intl.DateTimeFormat>();

/** The wall clock of {@code zone} at {@code ms}, as epoch ms of the same fields in UTC. */
function wall(ms: number, zone: string): number {
  let f = formats.get(zone);
  if (!f) {
    f = new Intl.DateTimeFormat('en-US', {
      timeZone: zone,
      hourCycle: 'h23',
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
    });
    formats.set(zone, f);
  }
  const parts: Record<string, number> = {};
  for (const p of f.formatToParts(new Date(ms))) if (p.type !== 'literal') parts[p.type] = Number(p.value);
  return Date.UTC(
    parts['year'],
    parts['month'] - 1,
    parts['day'],
    parts['hour'] % 24,
    parts['minute'],
    parts['second'],
  );
}

function offset(ms: number, zone: string): number {
  return wall(ms, zone) - Math.floor(ms / 1000) * 1000;
}

/** The first instant whose wall clock shows {@code w}; a time the clocks skip moves forward by the jump. */
function toInstant(w: number, zone: string): number {
  const before = offset(w - 18 * 3600000, zone);
  const after = offset(w + 18 * 3600000, zone);
  const candidates = [w - before, w - after].filter((t) => wall(t, zone) === w).sort((a, b) => a - b);
  return candidates.length ? candidates[0] : w - before;
}

function validZone(zone: string): boolean {
  try {
    new Intl.DateTimeFormat('en', { timeZone: zone });
    return true;
  } catch {
    return false;
  }
}

// ── Parsing ───────────────────────────────────────────────────
function cronExpression(input: string, errors: Record<string, string>): string {
  if (!input) {
    errors['cron'] = 'Write the cron rule, for example 30 2 * * 1-5 (02:30 from Monday to Friday)';
    return '';
  }
  if (input.length > 120) {
    errors['cron'] = 'The rule is too long';
    return '';
  }
  if (input.startsWith('@')) return input;
  const fields = input.split(' ').length;
  if (fields === 5) return '0 ' + input;
  if (fields === 6) return input;
  errors['cron'] =
    `A cron rule has 5 fields (minute hour day month weekday) or 6 with seconds first; this one has ${fields}`;
  return '';
}

function parseCron(cron: string): Matcher {
  const expr = cron.startsWith('@') ? MACROS[cron.toLowerCase()] : cron;
  if (!expr) throw new Error(`Unknown macro ${cron}`);
  const f = expr.split(' ');
  if (f.length !== 6) throw new Error(`Cron expression must consist of 6 fields (found ${f.length} in "${cron}")`);
  const lastDay = f[3] === 'L';
  return {
    seconds: [...field(f[0], 0, 59, 'second')].sort((a, b) => a - b),
    minutes: [...field(f[1], 0, 59, 'minute')].sort((a, b) => a - b),
    hours: [...field(f[2], 0, 23, 'hour')].sort((a, b) => a - b),
    days: lastDay ? new Set<number>() : field(f[3], 1, 31, 'day of the month'),
    lastDay,
    months: field(f[4], 1, 12, 'month', MONTHS, 1),
    weekDays: new Set([...field(f[5], 0, 7, 'day of the week', DOW, 0)].map((d) => d % 7)),
  };
}

function field(text: string, min: number, max: number, what: string, names?: string[], base = 0): Set<number> {
  const out = new Set<number>();
  const value = (v: string) => {
    const named = names?.indexOf(v.toUpperCase()) ?? -1;
    const n = named >= 0 ? named + base : Number(v);
    if (!Number.isInteger(n) || n < min || n > max)
      throw new Error(`Invalid value for ${what} (valid values ${min} - ${max}): ${v}`);
    return n;
  };
  for (const part of text.split(',')) {
    const [range, stepText] = part.split('/');
    const step = stepText === undefined ? 1 : Number(stepText);
    if (!Number.isInteger(step) || step < 1) throw new Error(`Invalid step in ${what}: ${part}`);
    let from: number;
    let to: number;
    if (range === '*' || range === '?') {
      from = min;
      to = max;
    } else if (range.includes('-')) {
      const [a, b] = range.split('-');
      from = value(a);
      to = value(b);
      if (from > to) throw new Error(`Invalid range in ${what}: ${range}`);
    } else {
      from = value(range);
      to = stepText === undefined ? from : max;
    }
    for (let v = from; v <= to; v += step) out.add(v);
  }
  return out;
}

function parseTime(text: string | null, errors: Record<string, string>): string | null {
  if (!text?.trim()) {
    errors['time'] = 'Choose the time of day, for example 02:30';
    return null;
  }
  const m = /^(\d{1,2}):(\d{2})$/.exec(text.trim());
  if (!m || Number(m[1]) > 23 || Number(m[2]) > 59) {
    errors['time'] = 'Give the time as HH:mm, for example 02:30';
    return null;
  }
  return `${m[1].padStart(2, '0')}:${m[2]}`;
}

function parseDays(codes: string[], errors: Record<string, string>): WeekDay[] {
  const set = new Set<WeekDay>();
  for (const c of codes) {
    const code = String(c).trim().toUpperCase().slice(0, 3) as WeekDay;
    if (!WEEK_DAYS.includes(code)) {
      errors['days'] = `Unknown day ${c}: use MON, TUE, WED, THU, FRI, SAT or SUN`;
      return [];
    }
    set.add(code);
  }
  if (!set.size) errors['days'] = 'Choose at least one day of the week';
  return WEEK_DAYS.filter((d) => set.has(d));
}

function names(list: string[]): string {
  if (list.length <= 1) return list[0] ?? '';
  return `${list.slice(0, -1).join(', ')} and ${list[list.length - 1]}`;
}
