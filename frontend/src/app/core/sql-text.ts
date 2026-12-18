// Text helpers of the SQL workspace: tokens for highlighting, the statement under the cursor, a small
// formatter, identifier quoting and CSV. The server checks every query again (ReadOnlySql); nothing here is
// a security boundary.

import { CellValue, DatabaseType, QueryColumn } from './models';

export type SqlTokenKind =
  'kw' | 'warn' | 'fn' | 'type' | 'str' | 'num' | 'id' | 'com' | 'punc' | 'semi' | 'word' | 'ws';

export interface SqlToken {
  kind: SqlTokenKind;
  text: string;
  start: number;
  end: number;
}

const words = (s: string) => new Set(s.split(/\s+/).filter(Boolean));

/** Words highlighted as keywords and offered by completion. */
export const SQL_KEYWORDS = words(`
  SELECT FROM WHERE AND OR NOT IN IS NULL LIKE ILIKE BETWEEN EXISTS AS ON JOIN INNER LEFT RIGHT FULL OUTER CROSS
  NATURAL USING GROUP BY ORDER HAVING LIMIT OFFSET FETCH FIRST NEXT ROWS ROW ONLY TOP DISTINCT ALL ANY SOME UNION
  INTERSECT EXCEPT MINUS WITH RECURSIVE CASE WHEN THEN ELSE END ASC DESC NULLS LAST OVER PARTITION WINDOW RANGE
  PRECEDING FOLLOWING UNBOUNDED CURRENT LATERAL VALUES TABLE EXPLAIN SHOW TRUE FALSE INTERVAL ESCAPE COLLATE FILTER
  WITHIN PERCENT TIES PIVOT UNPIVOT CONNECT START PRIOR LEVEL ROWNUM DUAL APPLY QUALIFY SIMILAR TO AT TIME ZONE
  DEFAULT FOR OF`);

/** Words the server refuses: shown in a warning colour. */
const WRITE_WORDS = words(`
  INSERT UPDATE DELETE MERGE INTO CREATE ALTER DROP TRUNCATE GRANT REVOKE COMMIT ROLLBACK CALL EXEC EXECUTE
  UPSERT REPLACE RENAME VACUUM ANALYZE COPY LOCK`);

const TYPES = words(`
  VARCHAR VARCHAR2 NVARCHAR NVARCHAR2 CHAR NCHAR NUMBER INTEGER INT BIGINT SMALLINT TINYINT DECIMAL NUMERIC CLOB
  NCLOB BLOB DATE TIMESTAMP TIMESTAMPTZ BOOLEAN BIT FLOAT REAL DOUBLE PRECISION RAW BYTEA TEXT JSONB JSON XML
  XMLTYPE UUID UNIQUEIDENTIFIER DATETIME DATETIME2 DATETIMEOFFSET VARBINARY BINARY GRAPHIC VARGRAPHIC DECFLOAT MONEY
  SERIAL BIGSERIAL`);

/** Functions offered by completion (any word followed by "(" is highlighted as a function). */
export const SQL_FUNCTIONS = words(`
  COUNT SUM AVG MIN MAX COALESCE NULLIF CAST CONVERT SUBSTRING SUBSTR UPPER LOWER TRIM LTRIM RTRIM LENGTH LEN ROUND
  FLOOR CEIL CEILING ABS MOD NOW CURRENT_DATE CURRENT_TIMESTAMP SYSDATE GETDATE DATE_TRUNC DATE_PART EXTRACT
  DATEADD DATEDIFF TO_CHAR TO_DATE TO_NUMBER NVL NVL2 ISNULL IFNULL ROW_NUMBER RANK DENSE_RANK NTILE LAG LEAD
  FIRST_VALUE LAST_VALUE STRING_AGG LISTAGG CONCAT REPLACE POSITION INSTR CHARINDEX LPAD RPAD GREATEST LEAST`);

const TOKEN =
  /(--[^\n]*)|(\/\*[\s\S]*?(?:\*\/|$))|([EeNnXxBb]?'(?:[^'\\]|''|\\.)*(?:'|$))|([Qq]'\[[\s\S]*?(?:\]'|$))|(\$([A-Za-z_]\w*)?\$[\s\S]*?(?:\$\6\$|$))|("(?:[^"]|"")*(?:"|$))|(\[[A-Za-z_ ][^\]\n]*\]?)|(0[xX][0-9A-Fa-f]+|\d+(?:\.\d*)?(?:[eE][+-]?\d+)?|\.\d+(?:[eE][+-]?\d+)?)|([A-Za-z_@#][\w$#@]*)|(;)|(\s+)|([\s\S])/g;

/** Splits SQL into tokens. Strings, comments and quoted names are single tokens. */
export function tokenize(sql: string): SqlToken[] {
  const out: SqlToken[] = [];
  TOKEN.lastIndex = 0;
  let m: RegExpExecArray | null;
  while ((m = TOKEN.exec(sql))) {
    const text = m[0];
    if (!text) break;
    const start = m.index;
    const end = start + text.length;
    let kind: SqlTokenKind;
    if (m[1] || m[2]) kind = 'com';
    else if (m[3] || m[4] || m[5]) kind = 'str';
    else if (m[7] || m[8]) kind = 'id';
    else if (m[9]) kind = 'num';
    else if (m[10]) {
      const up = text.toUpperCase();
      if (WRITE_WORDS.has(up)) kind = 'warn';
      else if (SQL_KEYWORDS.has(up)) kind = 'kw';
      else if (TYPES.has(up)) kind = 'type';
      else kind = /^\s*\(/.test(sql.slice(end, end + 40)) ? 'fn' : 'word';
    } else if (m[11]) kind = 'semi';
    else if (m[12]) kind = 'ws';
    else kind = 'punc';
    out.push({ kind, text, start, end });
  }
  return out;
}

function esc(s: string): string {
  return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

/** HTML with tk-* classes (styled in _components.scss) for the editor's highlight layer. */
export function highlight(sql: string): string {
  let out = '';
  for (const t of tokenize(sql)) {
    out += t.kind === 'ws' || t.kind === 'word' ? esc(t.text) : `<span class="tk-${t.kind}">${esc(t.text)}</span>`;
  }
  return out;
}

export interface StatementRange {
  text: string;
  start: number;
  end: number;
}

/** The statements of a text, split at semicolons outside strings and comments; blank ones are left out. */
export function statements(sql: string): StatementRange[] {
  const out: StatementRange[] = [];
  let start = 0;
  const push = (end: number) => {
    const raw = sql.slice(start, end);
    const lead = raw.length - raw.trimStart().length;
    const text = raw.trim();
    if (text && tokenize(text).some((t) => t.kind !== 'com' && t.kind !== 'ws')) {
      out.push({ text, start: start + lead, end: start + lead + text.length });
    }
  };
  for (const t of tokenize(sql)) {
    if (t.kind === 'semi') {
      push(t.start);
      start = t.end;
    }
  }
  push(sql.length);
  return out;
}

/** The statement the cursor is in, or the nearest one before it (the cursor often sits after its ";"). */
export function statementAt(sql: string, cursor: number): StatementRange | null {
  const all = statements(sql);
  if (!all.length) return null;
  let best: StatementRange | null = null;
  for (const s of all) {
    if (cursor >= s.start && cursor <= s.end + 1) return s;
    if (s.end <= cursor) best = s;
  }
  return best ?? all[0];
}

/** 1-based line of a position. */
export function lineOf(text: string, pos: number): number {
  let n = 1;
  for (let i = 0; i < pos && i < text.length; i++) if (text.charCodeAt(i) === 10) n++;
  return n;
}

const CLAUSES = words('SELECT FROM WHERE HAVING LIMIT OFFSET FETCH UNION INTERSECT EXCEPT MINUS VALUES WINDOW QUALIFY');
const JOIN_STARTS = words('JOIN INNER LEFT RIGHT FULL CROSS NATURAL');

/**
 * Lays a query out one clause per line, upper-cases keywords and puts select-list items and AND/OR conditions
 * on lines of their own. Text in strings, comments and quoted names is kept as it is; parentheses stay inline.
 */
export function formatSql(sql: string): string {
  const parts: string[] = [];
  for (const stmt of statements(sql)) parts.push(formatStatement(stmt.text));
  return parts.length ? parts.join(';\n\n') + (sql.trim().endsWith(';') ? ';' : '') : sql;
}

function formatStatement(sql: string): string {
  const tokens = tokenize(sql).filter((t) => t.kind !== 'ws');
  let out = '';
  let depth = 0;
  let clause = '';
  let lineStart = true;
  const newline = (indent = '') => {
    out = out.replace(/[ ]+$/, '');
    if (out) out += '\n';
    out += indent;
    lineStart = true;
  };
  const emit = (text: string) => {
    if (!lineStart && !/[(.]$/.test(out) && !/^[),.]/.test(text)) out += ' ';
    out += text;
    lineStart = false;
  };
  for (let i = 0; i < tokens.length; i++) {
    const t = tokens[i];
    const up = t.text.toUpperCase();
    const next = tokens[i + 1]?.text.toUpperCase();
    const word = t.kind === 'kw' || t.kind === 'warn';
    if (t.kind === 'com') {
      emit(t.text);
      if (t.text.startsWith('--')) newline(depth === 0 && clause ? '  ' : '');
      continue;
    }
    if (t.text === '(') depth++;
    if (t.text === ')') depth = Math.max(0, depth - 1);
    if (depth === 0 && word) {
      if ((up === 'GROUP' || up === 'ORDER' || up === 'PARTITION') && next === 'BY') {
        clause = up;
        newline();
        emit(up);
        continue;
      }
      if (CLAUSES.has(up) && !(up === 'FETCH' && clause === 'FETCH')) {
        clause = up;
        newline();
        emit(up);
        if (up === 'SELECT' && tokens[i + 1] && !['DISTINCT', 'TOP', 'ALL'].includes(next ?? '')) newline('  ');
        continue;
      }
      if (JOIN_STARTS.has(up) && !(up === 'JOIN' && JOIN_STARTS.has(tokens[i - 1]?.text.toUpperCase() ?? ''))) {
        const prev = tokens[i - 1]?.text.toUpperCase() ?? '';
        if (!(up === 'OUTER' || (JOIN_STARTS.has(prev) && prev !== 'JOIN'))) {
          clause = 'JOIN';
          newline();
          emit(up);
          continue;
        }
      }
      if ((up === 'AND' || up === 'OR') && (clause === 'WHERE' || clause === 'HAVING' || clause === 'JOIN')) {
        newline('  ');
        emit(up);
        continue;
      }
    }
    if (word || t.kind === 'type' || (t.kind === 'fn' && SQL_FUNCTIONS.has(up))) emit(up);
    else emit(t.text);
    if (t.text === ',' && depth === 0 && clause === 'SELECT') newline('  ');
    else if (
      depth === 0 &&
      clause === 'SELECT' &&
      (up === 'DISTINCT' || up === 'ALL') &&
      tokens[i - 1]?.text.toUpperCase() === 'SELECT'
    )
      newline('  ');
  }
  return out.trim();
}

const RESERVED = words(`
  ALL AND ANY AS ASC BETWEEN BY CASE CHECK COLUMN CONSTRAINT CREATE CROSS CURRENT DEFAULT DELETE DESC DISTINCT DROP
  ELSE END EXCEPT EXISTS FETCH FOR FOREIGN FROM FULL GRANT GROUP HAVING IN INNER INSERT INTERSECT INTO IS JOIN KEY
  LEFT LIKE LIMIT NOT NULL OFFSET ON OR ORDER OUTER PRIMARY REFERENCES RIGHT ROW ROWS SELECT SET SOME TABLE THEN TO
  UNION UNIQUE UPDATE USER USING VALUES VIEW WHEN WHERE WITH DATE LEVEL NUMBER SIZE COMMENT`);

/** A name as the engine needs it in SQL: bare when it is a plain, unreserved name in the engine's case. */
export function quoteIdent(engine: DatabaseType | null | undefined, name: string): string {
  const plain =
    engine === 'POSTGRESQL'
      ? /^[a-z_][a-z0-9_$]*$/.test(name)
      : engine === 'SQLSERVER'
        ? /^[A-Za-z_][A-Za-z0-9_@$#]*$/.test(name)
        : /^[A-Z][A-Z0-9_$#]*$/.test(name);
  if (plain && !RESERVED.has(name.toUpperCase())) return name;
  if (engine === 'SQLSERVER') return `[${name.replace(/]/g, ']]')}]`;
  return `"${name.replace(/"/g, '""')}"`;
}

export function cellString(v: CellValue | undefined): string {
  if (v === null || v === undefined) return '';
  if (typeof v === 'boolean') return v ? 'true' : 'false';
  return String(v);
}

/**
 * CSV a spreadsheet opens as it is: a BOM for Excel, quotes where needed, and text that a spreadsheet would read
 * as a formula (=, +, -, @) prefixed with an apostrophe.
 */
export function toCsv(columns: QueryColumn[], rows: CellValue[][]): string {
  const field = (s: string) => (/[",\r\n]|^\s|\s$/.test(s) ? `"${s.replace(/"/g, '""')}"` : s);
  const lines = [columns.map((c) => field(c.name)).join(',')];
  for (const r of rows) {
    lines.push(
      r
        .map((v, i) => {
          const s = cellString(v);
          const guard = typeof v === 'string' && !columns[i]?.numeric && /^[=+\-@\t\r]/.test(s);
          return field(guard ? `'${s}` : s);
        })
        .join(','),
    );
  }
  return String.fromCharCode(0xfeff) + lines.join('\r\n') + '\r\n';
}

/** Tab-separated rows for pasting into a spreadsheet. */
export function toTsv(columns: QueryColumn[], rows: CellValue[][]): string {
  const field = (v: CellValue | undefined) => cellString(v).replace(/[\t\r\n]+/g, ' ');
  return [columns.map((c) => c.name).join('\t'), ...rows.map((r) => r.map(field).join('\t'))].join('\n');
}
