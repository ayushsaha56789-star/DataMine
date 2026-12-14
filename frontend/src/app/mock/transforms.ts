// Demo-mode transforms: the same catalogue as the engine's TransformType enum, implemented in TypeScript
// so the preview works without a server. The Java engine (Transforms.java) is the real implementation.

import { CellValue, TransformParam, TransformSpec, TransformType } from '../core/models';

const text = (name: string, label: string, required: boolean, defaultValue: string | null): TransformParam => ({
  name,
  label,
  kind: 'text',
  required,
  defaultValue,
  options: null,
});
const number = (name: string, label: string, required: boolean, defaultValue: string | null): TransformParam => ({
  name,
  label,
  kind: 'number',
  required,
  defaultValue,
  options: null,
});
const bool = (name: string, label: string, defaultValue: string): TransformParam => ({
  name,
  label,
  kind: 'boolean',
  required: false,
  defaultValue,
  options: null,
});
const select = (name: string, label: string, defaultValue: string, ...options: string[]): TransformParam => ({
  name,
  label,
  kind: 'select',
  required: false,
  defaultValue,
  options,
});
const t = (
  type: string,
  label: string,
  category: string,
  description: string,
  outputType: string | null,
  ...params: TransformParam[]
): TransformType => ({
  type,
  label,
  category,
  description,
  outputType,
  params,
});

export const CATALOGUE: TransformType[] = [
  t(
    'TRIM',
    'Trim spaces',
    'Text',
    'Remove leading and/or trailing whitespace',
    null,
    select('side', 'Side', 'BOTH', 'BOTH', 'LEFT', 'RIGHT'),
  ),
  t('UPPERCASE', 'UPPER CASE', 'Text', 'Convert text to upper case', null),
  t('LOWERCASE', 'lower case', 'Text', 'Convert text to lower case', null),
  t('CAPITALIZE', 'Capitalize Words', 'Text', 'Upper-case the first letter of every word, lower-case the rest', null),
  t(
    'REPLACE',
    'Find & replace',
    'Text',
    'Replace text, optionally with a regular expression',
    null,
    text('find', 'Find', true, null),
    text('replace', 'Replace with', false, ''),
    bool('regex', 'Regular expression', 'false'),
  ),
  t(
    'SUBSTRING',
    'Substring',
    'Text',
    'Keep part of the text (positions start at 1)',
    null,
    number('start', 'Start position', true, '1'),
    number('length', 'Length', false, null),
  ),
  t('TRUNCATE', 'Truncate', 'Text', 'Cut text to a maximum length', null, number('length', 'Max length', true, null)),
  t(
    'PAD',
    'Pad',
    'Text',
    'Pad text to a fixed length, e.g. 42 → 00042',
    null,
    number('length', 'Length', true, null),
    text('padChar', 'Pad character', false, '0'),
    select('side', 'Side', 'LEFT', 'LEFT', 'RIGHT'),
  ),
  t('EMPTY_TO_NULL', 'Empty → NULL', 'Null handling', 'Turn empty or blank text into NULL', null),
  t(
    'NULL_IF',
    'NULL if equals',
    'Null handling',
    "Turn a specific value into NULL (e.g. 'N/A')",
    null,
    text('value', 'Value', true, null),
  ),
  t(
    'DEFAULT_IF_NULL',
    'Default if NULL',
    'Null handling',
    'Replace NULL with a value',
    null,
    text('value', 'Default value', true, null),
  ),
  t('CONSTANT', 'Constant', 'Values', 'Write the same value in every row', null, text('value', 'Value', false, null)),
  t(
    'MAP_VALUES',
    'Map values',
    'Values',
    'Translate codes, e.g. A → Active, I → Inactive',
    null,
    { name: 'mapping', label: 'Mapping', kind: 'mapping', required: true, defaultValue: null, options: null },
    text('defaultValue', 'Value when not mapped (empty = keep original)', false, null),
  ),
  t(
    'MASK',
    'Mask characters',
    'Privacy',
    'Hide all but the first/last characters, e.g. ****1234',
    null,
    number('keepFirst', 'Keep first', false, '0'),
    number('keepLast', 'Keep last', false, '4'),
    text('maskChar', 'Mask character', false, '*'),
  ),
  t(
    'HASH',
    'Hash (SHA-256)',
    'Privacy',
    'One-way SHA-256 hash (hex), optional salt',
    'VARCHAR(64)',
    text('salt', 'Salt', false, null),
  ),
  t(
    'ROUND',
    'Round',
    'Numbers',
    'Round to a number of decimal places (half up)',
    null,
    number('scale', 'Decimal places', true, '2'),
  ),
  t(
    'MATH',
    'Arithmetic',
    'Numbers',
    'Add, subtract, multiply or divide by a number',
    'DECIMAL',
    select('operator', 'Operator', 'MULTIPLY', 'ADD', 'SUBTRACT', 'MULTIPLY', 'DIVIDE'),
    number('operand', 'Number', true, null),
  ),
  t('TO_NUMBER', 'Text → number', 'Numbers', 'Parse text into a decimal number', 'DECIMAL'),
  t(
    'FORMAT_DATE',
    'Format date',
    'Dates',
    'Write a date/time as text with a pattern, e.g. dd/MM/yyyy',
    'VARCHAR(64)',
    text('pattern', 'Pattern', true, 'yyyy-MM-dd'),
  ),
  t(
    'PARSE_DATE',
    'Parse date',
    'Dates',
    'Read text into a date/time with a pattern, e.g. dd/MM/yyyy',
    'TIMESTAMP',
    text('pattern', 'Pattern', true, 'dd/MM/yyyy'),
    select('outputType', 'Result', 'DATE', 'DATE', 'TIMESTAMP'),
  ),
  t(
    'SHIFT_TIMEZONE',
    'Shift time zone',
    'Dates',
    'Convert timestamps from one zone to another',
    null,
    text('fromZone', 'From zone', true, 'UTC'),
    text('toZone', 'To zone', true, 'Asia/Kolkata'),
  ),
  t('TO_STRING', 'To text', 'Types', 'Convert any value to text', 'VARCHAR(255)'),
  t(
    'TO_BOOLEAN',
    'To boolean',
    'Types',
    'Turn flags such as Y/N or 1/0 into true/false',
    'BOOLEAN',
    text('trueValues', 'Values meaning true (comma separated)', false, 'Y,YES,TRUE,T,1,ON'),
  ),
];

export class TransformError extends Error {}

const str = (v: CellValue): string => (v === null ? '' : String(v));
const p = (spec: TransformSpec, name: string): unknown => spec[name];
const ps = (spec: TransformSpec, name: string, def = ''): string => {
  const v = spec[name];
  return v === undefined || v === null ? def : String(v);
};
const pn = (spec: TransformSpec, name: string, def: number): number => {
  const v = spec[name];
  return v === undefined || v === null || v === '' ? def : Number(v);
};

/** Parses "2024-01-02 03:04:05.678" / "2024-01-02" into a UTC Date. */
function asDate(v: CellValue): Date | null {
  if (v === null) return null;
  const m = /^(\d{4})-(\d{2})-(\d{2})(?:[ T](\d{2}):(\d{2})(?::(\d{2}))?)?/.exec(String(v));
  if (!m) return null;
  return new Date(Date.UTC(+m[1], +m[2] - 1, +m[3], +(m[4] ?? 0), +(m[5] ?? 0), +(m[6] ?? 0)));
}

function format(d: Date, pattern: string): string {
  const pad = (n: number, w = 2) => String(n).padStart(w, '0');
  const months = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
  return pattern.replace(/yyyy|yy|MMM|MM|dd|HH|mm|ss|SSS/g, (tok) => {
    switch (tok) {
      case 'yyyy':
        return String(d.getUTCFullYear());
      case 'yy':
        return pad(d.getUTCFullYear() % 100);
      case 'MMM':
        return months[d.getUTCMonth()];
      case 'MM':
        return pad(d.getUTCMonth() + 1);
      case 'dd':
        return pad(d.getUTCDate());
      case 'HH':
        return pad(d.getUTCHours());
      case 'mm':
        return pad(d.getUTCMinutes());
      case 'ss':
        return pad(d.getUTCSeconds());
      default:
        return pad(d.getUTCMilliseconds(), 3);
    }
  });
}

function parse(textValue: string, pattern: string): Date {
  const order: string[] = [];
  const re = new RegExp(
    '^' +
      pattern.replace(/[.*+?^${}()|[\]\\]/g, '\\$&').replace(/yyyy|MM|dd|HH|mm|ss/g, (tok) => {
        order.push(tok);
        return tok === 'yyyy' ? '(\\d{4})' : '(\\d{1,2})';
      }) +
      '$',
  );
  const m = re.exec(textValue.trim());
  if (!m) throw new TransformError(`'${textValue}' does not match ${pattern}`);
  const part = (tok: string, def: number) => (order.includes(tok) ? Number(m[order.indexOf(tok) + 1]) : def);
  const y = part('yyyy', 1970);
  const mo = part('MM', 1);
  const d = part('dd', 1);
  const date = new Date(Date.UTC(y, mo - 1, d, part('HH', 0), part('mm', 0), part('ss', 0)));
  if (date.getUTCMonth() !== mo - 1 || date.getUTCDate() !== d)
    throw new TransformError(`'${textValue}' does not match ${pattern}`);
  return date;
}

function zoneOffsetMinutes(zone: string, at: Date): number {
  try {
    const parts = new Intl.DateTimeFormat('en-US', {
      timeZone: zone,
      hourCycle: 'h23',
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit',
    }).formatToParts(at);
    const get = (t: string) => Number(parts.find((x) => x.type === t)?.value);
    const asUtc = Date.UTC(get('year'), get('month') - 1, get('day'), get('hour'), get('minute'), get('second'));
    return Math.round((asUtc - at.getTime()) / 60000);
  } catch {
    throw new TransformError(`Unknown time zone ${zone}`);
  }
}

async function sha256(textValue: string): Promise<string> {
  if (globalThis.crypto?.subtle) {
    const buf = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(textValue));
    return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, '0')).join('');
  }
  let h = 2166136261;
  for (const ch of textValue) h = Math.imul(h ^ ch.charCodeAt(0), 16777619) >>> 0;
  return h.toString(16).padStart(8, '0').repeat(8);
}

/** Runs one transform on a value; throws TransformError for a value it cannot handle. */
export async function applyTransform(spec: TransformSpec, v: CellValue, column: string): Promise<CellValue> {
  const fail = (why: string): never => {
    throw new TransformError(`${spec.type} on ${column}: ${why}`);
  };
  switch (spec.type) {
    case 'TRIM': {
      if (v === null) return null;
      const side = ps(spec, 'side', 'BOTH');
      const s = str(v);
      return side === 'LEFT' ? s.trimStart() : side === 'RIGHT' ? s.trimEnd() : s.trim();
    }
    case 'UPPERCASE':
      return v === null ? null : str(v).toUpperCase();
    case 'LOWERCASE':
      return v === null ? null : str(v).toLowerCase();
    case 'CAPITALIZE':
      return v === null
        ? null
        : str(v)
            .toLowerCase()
            .replace(/(^|\s)(\p{L})/gu, (_, a: string, b: string) => a + b.toUpperCase());
    case 'REPLACE': {
      if (v === null) return null;
      const find = ps(spec, 'find');
      const rep = ps(spec, 'replace');
      if (p(spec, 'regex') === true) {
        try {
          return str(v).replace(new RegExp(find, 'g'), rep);
        } catch {
          return fail('invalid regular expression');
        }
      }
      return str(v).split(find).join(rep);
    }
    case 'SUBSTRING': {
      if (v === null) return null;
      const start = Math.max(1, pn(spec, 'start', 1)) - 1;
      const len = spec['length'] == null || spec['length'] === '' ? undefined : pn(spec, 'length', 0);
      return len === undefined ? str(v).slice(start) : str(v).slice(start, start + len);
    }
    case 'TRUNCATE':
      return v === null ? null : str(v).slice(0, pn(spec, 'length', 255));
    case 'PAD': {
      if (v === null) return null;
      const len = pn(spec, 'length', 0);
      const ch = ps(spec, 'padChar', '0').charAt(0) || ' ';
      return ps(spec, 'side', 'LEFT') === 'RIGHT' ? str(v).padEnd(len, ch) : str(v).padStart(len, ch);
    }
    case 'EMPTY_TO_NULL':
      return v === null || str(v).trim() === '' ? null : v;
    case 'NULL_IF':
      return v !== null && str(v) === ps(spec, 'value') ? null : v;
    case 'DEFAULT_IF_NULL':
      return v === null ? ps(spec, 'value') : v;
    case 'CONSTANT':
      return spec['value'] == null ? null : ps(spec, 'value');
    case 'MAP_VALUES': {
      if (v === null) return null;
      const mapping = (p(spec, 'mapping') as Record<string, string> | undefined) ?? {};
      const key = str(v);
      if (key in mapping) return mapping[key];
      const def = ps(spec, 'defaultValue');
      return def ? def : v;
    }
    case 'MASK': {
      if (v === null) return null;
      const s = str(v);
      const first = pn(spec, 'keepFirst', 0);
      const last = pn(spec, 'keepLast', 4);
      const ch = ps(spec, 'maskChar', '*').charAt(0) || '*';
      if (first + last >= s.length) return s;
      return s.slice(0, first) + ch.repeat(s.length - first - last) + (last ? s.slice(-last) : '');
    }
    case 'HASH':
      return v === null ? null : sha256(ps(spec, 'salt') + str(v));
    case 'ROUND': {
      if (v === null) return null;
      const n = Number(v);
      if (Number.isNaN(n)) fail(`'${v}' is not a number`);
      const f = 10 ** pn(spec, 'scale', 2);
      return Math.round(n * f) / f;
    }
    case 'MATH': {
      if (v === null) return null;
      const n = Number(v);
      const o = pn(spec, 'operand', 0);
      if (Number.isNaN(n)) fail(`'${v}' is not a number`);
      switch (ps(spec, 'operator', 'MULTIPLY')) {
        case 'ADD':
          return n + o;
        case 'SUBTRACT':
          return n - o;
        case 'DIVIDE':
          return o === 0 ? fail('division by zero') : Math.round((n / o) * 1e10) / 1e10;
        default:
          return Math.round(n * o * 1e10) / 1e10;
      }
    }
    case 'TO_NUMBER': {
      if (v === null || str(v).trim() === '') return null;
      const n = Number(str(v).trim().replace(/,/g, ''));
      return Number.isNaN(n) ? fail(`'${v}' is not a number`) : n;
    }
    case 'FORMAT_DATE': {
      if (v === null) return null;
      const d = asDate(v);
      return d ? format(d, ps(spec, 'pattern', 'yyyy-MM-dd')) : fail(`'${v}' is not a date`);
    }
    case 'PARSE_DATE': {
      if (v === null || str(v).trim() === '') return null;
      try {
        const d = parse(str(v), ps(spec, 'pattern', 'dd/MM/yyyy'));
        return ps(spec, 'outputType', 'DATE') === 'DATE'
          ? format(d, 'yyyy-MM-dd')
          : format(d, 'yyyy-MM-dd HH:mm:ss.SSS');
      } catch (e) {
        return fail((e as Error).message);
      }
    }
    case 'SHIFT_TIMEZONE': {
      if (v === null) return null;
      const d = asDate(v);
      if (!d) return fail(`'${v}' is not a timestamp`);
      const shifted = new Date(
        d.getTime() -
          zoneOffsetMinutes(ps(spec, 'fromZone', 'UTC'), d) * 60000 +
          zoneOffsetMinutes(ps(spec, 'toZone', 'UTC'), d) * 60000,
      );
      return format(shifted, 'yyyy-MM-dd HH:mm:ss.SSS');
    }
    case 'TO_STRING':
      return v === null ? null : str(v);
    case 'TO_BOOLEAN': {
      if (v === null || str(v).trim() === '') return null;
      const trues = ps(spec, 'trueValues', 'Y,YES,TRUE,T,1,ON')
        .split(',')
        .map((x) => x.trim().toUpperCase());
      return trues.includes(str(v).trim().toUpperCase());
    }
    default:
      return fail('unknown transform');
  }
}
